package com.familyvault.web.server

import familyvault.core.DuplicateService
import familyvault.core.DuplicateSettings
import familyvault.core.HoldingArea
import familyvault.core.Paging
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
 * The duplicate finder's routes (Prompt 5), all under /api/duplicates/. Every one passes the
 * same Host, Origin and token checks as the rest (rule 7).
 *
 * Removing takes two steps, so a file is never moved without the owner having seen the
 * summary: /summary answers with the numbers and a token, and only /remove with that token
 * moves anything (docs/SPEC.md section 7). Nothing here deletes a file.
 */
class DuplicateApi(private val ctx: ServerContext) {
    private val finder: DuplicateService get() = ctx.sorting.duplicates
    private val picking = AtomicBoolean(false)

    /** The groups are worked out from a sealed file: kept for a moment, dropped on every change. */
    private val lock = Any()
    private var cached: List<DuplicateService.View>? = null
    private var cachedAt = 0L
    private var wasBusy = false

    private fun views(): List<DuplicateService.View> = synchronized(lock) {
        val now = System.currentTimeMillis()
        val busy = finder.isFinding || finder.isRemoving
        if (wasBusy && !busy) cached = null
        wasBusy = busy
        cached?.takeIf { now - cachedAt < KEPT_MS } ?: finder.groups().also { cached = it; cachedAt = now }
    }

    private fun changed() = synchronized(lock) { cached = null }

    private fun status(): DupStatusDto {
        // "Still working?" is read before the counts: a search that ends while the counts are
        // worked out is then still shown as running, never as finished with old counts.
        val phase = finder.phase.name
        val running = finder.isFinding
        val removing = finder.isRemoving
        val c = finder.counts(views())
        return DupStatusDto(
            phase = phase,
            running = running,
            removing = removing,
            done = finder.done,
            total = finder.total,
            onlineOnlySkipped = finder.onlineOnlySkipped,
            problem = finder.problem,
            counts = DupCountsDto(
                c.groups, c.exact, c.images, c.documents, c.versions, c.files, c.inGroups, c.freeable, c.removed, c.freed,
                c.held, c.heldBytes, c.heldExpired, c.finishedAt,
            ),
            lastRemoval = finder.lastRemoval()?.let { DupRemovalDto(it.at, it.moved, it.freed) },
        )
    }

    private fun settings(): DupSettingsDto {
        val s = finder.settings
        return DupSettingsDto(
            s.imageLimit, s.textLimit, s.exactOnly, s.prefer.map { it.name }, s.preferFolder,
            DuplicateSettings.MIN, DuplicateSettings.MAX, DuplicateSettings.Prefer.entries.map { it.name },
        )
    }

    private fun group(v: DuplicateService.View) = DupGroupDto(
        id = v.group.id, kind = v.group.kind.name, reason = v.group.reason, keepReason = v.keepReason, freeable = v.freeable,
        files = v.rows.mapIndexed { n, r ->
            val file = File(r.item.path)
            DupFileDto(
                path = r.item.path, name = file.name, folder = file.parent.orEmpty(), size = r.item.size, modified = r.item.modified,
                percent = r.item.percent, ticked = r.ticked, keep = n == 0, why = r.why, protected = r.protected,
                inDestination = r.inDestination, width = r.item.width, height = r.item.height, format = r.item.format, dpi = r.item.dpi,
                hasPhotoDate = r.item.takenAt > 0, pages = r.item.pages, allPagesReadable = r.item.allPages, textLayer = r.item.textLayer,
            )
        },
    )

    private fun refusals(list: List<DuplicateService.Refusal>) = list.map { DupRefusalDto(it.path, it.reason) }

    private fun held(e: HoldingArea.Entry) = HeldDto(
        e.id, File(e.original).name, File(e.original).parent.orEmpty(), e.size, e.heldAt, e.reason,
        e.heldAt + HoldingArea.KEEP_DAYS * DAY_MS,
    )

    fun install(route: Route) = with(route) {
        // ---- reading the state
        get("/api/duplicates/status") { call.send(io { status() }) }
        get("/api/duplicates/settings") { call.send(io { settings() }) }
        get("/api/duplicates/groups") {
            val kind = call.request.queryParameters["kind"]?.let { k -> DuplicateService.Kind.entries.firstOrNull { it.name == k } }
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
            call.send(
                io {
                    // Prompt 7: the groups that free the most space first.
                    val all = views().filter { kind == null || it.group.kind == kind }.sortedByDescending { it.freeable }
                    val range = Paging.range(all.size, page)
                    DupGroupsDto(all.slice(range).map { group(it) }, all.size, Paging.clamp(all.size, page), Paging.pages(all.size))
                },
            )
        }
        get("/api/duplicates/holding") {
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
            call.send(
                io {
                    val all = finder.held().sortedBy { it.heldAt }
                    val range = Paging.range(all.size, page)
                    HeldListDto(all.slice(range).map { held(it) }, all.size, Paging.clamp(all.size, page), Paging.pages(all.size))
                },
            )
        }

        // ---- settings
        post("/api/duplicates/settings") {
            call.change<DupSettingsChangeDto> { c ->
                val s = finder.settings
                var ok = true
                if (c.imageLimit != null || c.textLimit != null) {
                    val image = c.imageLimit ?: s.imageLimit
                    val text = c.textLimit ?: s.textLimit
                    // Outside 70 to 100 is refused, not quietly changed.
                    if (image !in DuplicateSettings.MIN..DuplicateSettings.MAX || text !in DuplicateSettings.MIN..DuplicateSettings.MAX) {
                        return@change OkDto(false, "OUT_OF_RANGE")
                    }
                    ok = s.setLimits(image, text) && ok
                }
                c.exactOnly?.let { ok = s.setExactOnly(it) && ok }
                c.prefer?.let { names ->
                    val order = names.map { n -> DuplicateSettings.Prefer.entries.firstOrNull { it.name == n } ?: return@change OkDto(false, "UNKNOWN") }
                    ok = s.setPrefer(order) && ok
                }
                if (c.clearPreferFolder) ok = s.setPreferFolder(null) && ok
                OkDto(ok, if (ok) "" else "NOT_SAVED")
            }
        }
        // "In folder X" for the Selection assistant: picked in the dialog on the PC, like every folder.
        post("/api/duplicates/prefer-folder/pick") {
            call.change<DupEmptyDto> {
                val dialog = ctx.pickFolder ?: return@change OkDto(false, "NO_PICKER")
                if (!picking.compareAndSet(false, true)) return@change OkDto(false, "BUSY")
                try {
                    val folder = dialog() ?: return@change OkDto(false, "CANCELLED")
                    OkDto(finder.settings.setPreferFolder(folder))
                } finally {
                    picking.set(false)
                }
            }
        }

        // ---- find
        post("/api/duplicates/find") {
            changed()
            val refused = io { finder.start() }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/duplicates/stop") {
            finder.stop()
            call.send(OkDto(true))
        }

        // ---- remove: the summary first, then the owner's confirmation
        post("/api/duplicates/summary") {
            val body = call.body<DupSelectionDto>() ?: return@post
            val s = io { finder.prepare(body.groups.map { DuplicateService.Choice(it.id, it.paths) }) }
            call.send(
                DupSummaryDto(
                    s.token, s.files, s.bytes, s.destinations.map { DupDestinationDto(it.key, it.value) }, refusals(s.refused), HoldingArea.KEEP_DAYS,
                ),
            )
        }
        post("/api/duplicates/remove") {
            val body = call.body<DupTokenDto>() ?: return@post
            val r = try {
                io { finder.remove(body.token) }
            } catch (e: Exception) {
                DuplicateService.Removed(DuplicateService.FAILED)
            }
            changed()
            call.send(DupRemovedDto(r.refused, r.moved, r.freed, refusals(r.blocked)))
        }
        post("/api/duplicates/undo") {
            val u = io { finder.undoLast() }
            changed()
            call.send(DupUndoneDto(u.refused, u.restored, u.left))
        }

        // ---- the Holding area
        post("/api/duplicates/holding/restore") { call.change<IdDto> { OkDto(finder.restoreHeld(it.id)) } }
        post("/api/duplicates/holding/empty") {
            val e = io { finder.emptyHolding() }
            changed()
            call.send(HoldingEmptiedDto(e.recycled, e.bytes, e.keptNoOtherCopy, e.keptNoRecycleBin))
        }
    }

    private suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }

    /** The request's JSON, or null after answering 400 for anything else. */
    private suspend inline fun <reified T : Any> ApplicationCall.body(): T? = try {
        receive<T>()
    } catch (e: Exception) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
        null
    }

    /** A change: read the JSON, do [work] off the request thread, drop the kept groups, answer. */
    private suspend inline fun <reified T : Any> ApplicationCall.change(crossinline work: suspend (T) -> OkDto) {
        val body = body<T>() ?: return
        val answer = try {
            io { work(body) }
        } catch (e: Exception) {
            // Never the error's own text: it could hold a path or a name (rule 5).
            OkDto(false, "FAILED")
        }
        changed()
        send(answer)
    }

    private companion object {
        const val KEPT_MS = 1_500L
        const val DAY_MS = 24L * 60 * 60 * 1000
    }
}
