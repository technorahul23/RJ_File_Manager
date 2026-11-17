package com.familyvault.web.server

import familyvault.core.HoldingArea
import familyvault.core.JunkFinder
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
import kotlinx.serialization.Serializable
import java.io.File

// The junk finder (Prompt 8). Names and folders go to the owner's own screen only; the status
// holds counts only (rule 5).

@Serializable
data class JunkCountsDto(
    val emptyFolders: Int,
    val emptyFiles: Int,
    val temp: Int,
    val broken: Int,
    val wrongExtension: Int,
    val bytes: Long,
    val ticked: Int,
    val tickedBytes: Long,
    /** Files looked at by the last search. */
    val files: Int,
    val finishedAt: Long,
    val removed: Int,
    val removedBytes: Long,
)

@Serializable
data class JunkRemovalDto(val at: Long, val files: Int, val folders: Int, val bytes: Long)

@Serializable
data class JunkStatusDto(
    /** IDLE, LISTING, CHECKING, DONE, STOPPED or FAILED. */
    val phase: String,
    val running: Boolean,
    val removing: Boolean,
    val done: Int,
    val total: Int,
    val problem: String,
    val counts: JunkCountsDto,
    val lastRemoval: JunkRemovalDto? = null,
)

@Serializable
data class JunkItemDto(
    val path: String,
    val name: String,
    val folder: String,
    /** EMPTY_FOLDER, EMPTY_FILE, TEMP, BROKEN or WRONG_EXTENSION. */
    val kind: String,
    val size: Long,
    val modified: Long,
    /** For a wrong extension: what the file really is ("PDF", "PNG"). */
    val detail: String,
    val protected: Boolean,
    val ticked: Boolean,
)

@Serializable
data class JunkListDto(val items: List<JunkItemDto>, val total: Int, val page: Int, val pages: Int)

@Serializable
data class JunkSelectionDto(val paths: List<String>)

@Serializable
data class JunkSummaryDto(
    /** Handed back to /api/junk/remove; empty when nothing can be removed. */
    val token: String,
    val files: Int,
    val folders: Int,
    val bytes: Long,
    val destinations: List<DupDestinationDto>,
    val refused: List<DupRefusalDto>,
    val keptDays: Int,
)

@Serializable
data class JunkRemovedDto(val refused: String, val files: Int = 0, val folders: Int = 0, val bytes: Long = 0, val blocked: List<DupRefusalDto> = emptyList())

@Serializable
data class JunkUndoneDto(val refused: String, val files: Int = 0, val folders: Int = 0, val left: Int = 0)

/**
 * The junk finder's routes, all under /api/junk/, behind the same Host, Origin and token checks
 * as the rest (rule 7). Removing takes two steps, as for duplicates: /summary answers with the
 * numbers and a token, and only /remove with that token moves anything.
 */
class JunkApi(private val ctx: ServerContext) {
    private val finder: JunkFinder get() = ctx.sorting.junk

    private fun status(): JunkStatusDto {
        val c = finder.counts()
        fun of(k: JunkFinder.Kind) = c.byKind[k] ?: 0
        return JunkStatusDto(
            finder.phase.name, finder.isFinding, finder.isRemoving, finder.done, finder.total, finder.problem,
            JunkCountsDto(
                of(JunkFinder.Kind.EMPTY_FOLDER), of(JunkFinder.Kind.EMPTY_FILE), of(JunkFinder.Kind.TEMP), of(JunkFinder.Kind.BROKEN),
                of(JunkFinder.Kind.WRONG_EXTENSION), c.bytes, c.ticked, c.tickedBytes, c.files, c.finishedAt, c.removed, c.removedBytes,
            ),
            finder.lastRemoval()?.let { JunkRemovalDto(it.at, it.files, it.folders, it.bytes) },
        )
    }

    private fun item(r: JunkFinder.Row): JunkItemDto {
        val f = File(r.item.path)
        return JunkItemDto(r.item.path, f.name, f.parent.orEmpty(), r.item.kind.name, r.item.size, r.item.modified, r.item.detail, r.protected, r.ticked)
    }

    fun install(route: Route) = with(route) {
        get("/api/junk/status") { call.send(io { status() }) }
        get("/api/junk/items") {
            val kind = call.request.queryParameters["kind"]?.let { k -> JunkFinder.Kind.entries.firstOrNull { it.name == k } }
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
            call.send(
                io {
                    val all = finder.rows().filter { kind == null || it.item.kind == kind }
                    val range = Paging.range(all.size, page)
                    JunkListDto(all.slice(range).map { item(it) }, all.size, Paging.clamp(all.size, page), Paging.pages(all.size))
                },
            )
        }
        post("/api/junk/find") {
            val refused = io { finder.start() }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/junk/stop") {
            finder.stop()
            call.send(OkDto(true))
        }
        post("/api/junk/summary") {
            val body = call.body<JunkSelectionDto>() ?: return@post
            val s = io { finder.prepare(body.paths) }
            call.send(
                JunkSummaryDto(
                    s.token, s.files, s.folders, s.bytes, s.destinations.map { DupDestinationDto(it.key, it.value) },
                    s.refused.map { DupRefusalDto(it.path, it.reason) }, HoldingArea.KEEP_DAYS,
                ),
            )
        }
        post("/api/junk/remove") {
            val body = call.body<DupTokenDto>() ?: return@post
            val r = try {
                io { finder.remove(body.token) }
            } catch (e: Exception) {
                JunkFinder.Removed(JunkFinder.FAILED)
            }
            call.send(JunkRemovedDto(r.refused, r.files, r.folders, r.bytes, r.blocked.map { DupRefusalDto(it.path, it.reason) }))
        }
        post("/api/junk/undo") {
            val u = io { finder.undoLast() }
            call.send(JunkUndoneDto(u.refused, u.files, u.folders, u.left))
        }
    }

    private suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }

    private suspend inline fun <reified T : Any> ApplicationCall.body(): T? = try {
        receive<T>()
    } catch (e: Exception) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
        null
    }
}
