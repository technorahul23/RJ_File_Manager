package com.familyvault.web.server

import familyvault.core.EmbedModel
import familyvault.core.Grouper
import familyvault.core.Paging
import familyvault.core.SortService
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Grouping and the optional local AI (Prompt 6): /api/groups/… and /api/ai/…. Every route passes
 * the same Host, Origin and token checks as the rest (rule 7).
 *
 * The AI server's address is refused unless it is on this PC (rule 1): the page may type one,
 * but only 127.x.x.x, localhost or [::1] is ever saved. The embedding model's folder is never sent
 * by the page: it is chosen in the folder dialog on the PC, like every other folder.
 */
class GroupApi(private val ctx: ServerContext) {
    private val sorting: SortService get() = ctx.sorting
    private val picking = AtomicBoolean(false)

    private fun file(path: String) = File(path).let { GroupFileDto(path, it.name, it.parent.orEmpty()) }

    private fun groups(page: Int): GroupsDto {
        val work = sorting.grouping
        val (views, unsorted) = work.views()
        val range = Paging.range(unsorted.size, page)
        val folder = sorting.ai.embedFolder
        val last = work.last
        return GroupsDto(
            groups = views.map { v -> GroupDto(v.id, v.name, v.folder, v.byOwner, v.docs.map(::file), v.shared, v.rulePhrase) },
            unsorted = unsorted.slice(range).map(::file),
            unsortedTotal = unsorted.size,
            page = Paging.clamp(unsorted.size, page),
            pages = Paging.pages(unsorted.size),
            waiting = work.unmatched().size,
            running = sorting.isFinding && sorting.phase == SortService.Phase.GROUPING,
            phase = sorting.phase.name,
            done = work.done,
            total = work.total,
            last = last?.let { GroupRunDto(it.refused, it.documents, it.groups, it.grouped, it.single, it.byModel) },
            problem = work.problem,
            percent = sorting.ai.groupPercent,
            minPercent = Grouper.MIN_PERCENT,
            maxPercent = Grouper.MAX_PERCENT,
            model = ModelDto(folder != null, folder?.path, folder?.let { EmbedModel.check(it)?.name }.orEmpty()),
            canPick = ctx.pickFolder != null,
        )
    }

    private fun ai(): AiDto {
        val last = sorting.lastAi
        return AiDto(
            on = sorting.ai.on,
            address = sorting.ai.address?.toString().orEmpty(),
            model = sorting.ai.model,
            running = sorting.isFinding && sorting.phase == SortService.Phase.ASKING_AI,
            phase = sorting.phase.name,
            done = sorting.aiDone,
            total = sorting.aiTotal,
            last = last?.let { AiRunDto(it.refused, it.asked, it.filed, it.notPersonal, it.toCheck, it.gaveUp, it.byRules) },
            problem = sorting.aiProblem,
        )
    }

    /** Opens the folder dialog on the PC; keeps the folder only when it holds a usable model. */
    private suspend fun pickModel(): OkDto {
        val dialog = ctx.pickFolder ?: return OkDto(false, "NO_PICKER")
        if (!picking.compareAndSet(false, true)) return OkDto(false, "BUSY")
        try {
            val folder = withContext(Dispatchers.IO) { dialog() } ?: return OkDto(false, "CANCELLED")
            EmbedModel.check(folder)?.let { return OkDto(false, it.name) }
            return OkDto(sorting.ai.setEmbedFolder(folder))
        } finally {
            picking.set(false)
        }
    }

    fun install(route: Route) = with(route) {
        // ---- groups
        get("/api/groups") {
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
            call.send(io { groups(page) })
        }
        post("/api/groups/run") {
            val refused = io { sorting.startStep(SortService.Step.GROUPS) }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/groups/rename") { call.change<GroupRenameDto> { OkDto(sorting.renameGroup(it.id, it.name)) } }
        post("/api/groups/merge") { call.change<GroupMergeDto> { OkDto(sorting.mergeGroups(it.from, it.into)) } }
        post("/api/groups/split") { call.change<GroupSplitDto> { OkDto(sorting.splitGroup(it.id, it.paths.toSet())) } }
        post("/api/groups/move") {
            call.change<GroupMoveDto> { m ->
                val done = sorting.moveGroup(m.id, m.memberId, m.head, m.addRule)
                OkDto(done.name.startsWith("OK"), done.name)
            }
        }
        post("/api/groups/percent") { call.change<PercentDto> { OkDto(sorting.grouping.setPercent(it.percent)) } }
        post("/api/groups/model/pick") {
            val answer = try {
                pickModel()
            } catch (e: Exception) {
                OkDto(false, "FAILED")
            }
            call.send(answer)
        }
        post("/api/groups/model/remove") { call.send(OkDto(io { sorting.ai.setEmbedFolder(null) })) }

        // ---- the optional AI step
        get("/api/ai") { call.send(io { ai() }) }
        post("/api/ai/server") {
            call.change<AiServerDto> { s ->
                val refused = sorting.ai.setServer(s.address, s.model)
                OkDto(refused == null, refused?.name.orEmpty())
            }
        }
        post("/api/ai/on") {
            call.change<OnDto> { o ->
                if (o.on && sorting.ai.address == null) OkDto(false, "NO_ADDRESS") else OkDto(sorting.ai.setOn(o.on))
            }
        }
        post("/api/ai/check") {
            val code = io { sorting.checkAi() }
            call.send(OkDto(code.isEmpty(), code))
        }
        post("/api/ai/run") {
            val refused = io { sorting.startStep(SortService.Step.AI) }
            call.send(OkDto(refused.isEmpty(), refused))
        }
    }

    private suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }

    /** A change: read the JSON (400 for anything else), do [work] off the request thread, answer. */
    private suspend inline fun <reified T : Any> ApplicationCall.change(crossinline work: suspend (T) -> OkDto) {
        val body = try {
            receive<T>()
        } catch (e: Exception) {
            response.header(HttpHeaders.CacheControl, "no-store")
            respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            return
        }
        val answer = try {
            io { work(body) }
        } catch (e: Exception) {
            // Never the error's own text: it could hold a path or a name (rule 5).
            OkDto(false, "FAILED")
        }
        send(answer)
    }
}
