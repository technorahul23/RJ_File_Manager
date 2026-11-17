package com.familyvault.web.server

import familyvault.core.FolderWatch
import familyvault.core.SortSettings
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
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// Watch folders (Prompt 8). Folder paths go to the owner's own screen only; counts otherwise.

@Serializable
data class WatchFolderDto(val path: String, val watched: Boolean, val autoApply: Boolean)

@Serializable
data class WatchDto(
    /** Every folder to scan, with whether it is watched and applied automatically. */
    val folders: List<WatchFolderDto>,
    val lastLookAt: Long,
    val waiting: Int,
    val lastAdded: Int,
    val lastAddedAt: Long,
    val lastApplied: Int,
    val appliedSinceStart: Int,
    /** Why the last look could not sort: a reason code, or empty. */
    val held: String,
    /** True when sorting is set to Move: "Apply automatically" still only copies. */
    val moveMode: Boolean,
    val everySeconds: Long,
    val looking: Boolean,
)

@Serializable
data class WatchSetDto(val path: String, val watched: Boolean, val autoApply: Boolean = false)

/**
 * Routes under /api/watch. A folder can be watched only if it is already one of the folders to
 * scan (chosen with "Select folder" on the PC); a path the page sends is only compared with
 * that list, never added to it.
 */
class WatchApi(private val ctx: ServerContext) {
    private val looking = AtomicBoolean(false)

    private fun state(): WatchDto {
        val sorting = ctx.sorting
        val watch = sorting.watch
        val chosen = watch.settings.folders()
        val s = watch.status
        return WatchDto(
            sorting.settings.scanFolders.map { p ->
                val w = chosen.firstOrNull { it.path.equals(p, ignoreCase = true) }
                WatchFolderDto(p, w != null, w?.autoApply == true)
            },
            s.lastLookAt, s.waiting, s.lastAdded, s.lastAddedAt, s.lastApplied, s.appliedSinceStart, s.held,
            sorting.settings.mode == SortSettings.Mode.MOVE, FolderWatch.INTERVAL_MS / 1000, looking.get(),
        )
    }

    fun install(route: Route) = with(route) {
        get("/api/watch") { call.send(io { state() }) }
        post("/api/watch/set") {
            val body = call.body<WatchSetDto>() ?: return@post
            val ok = io {
                val sorting = ctx.sorting
                val path = sorting.settings.scanFolders.firstOrNull { it.equals(body.path, ignoreCase = true) }
                if (path == null) OkDto(false, "NOT_A_SCAN_FOLDER")
                else OkDto(sorting.watch.settings.set(path, body.watched, body.watched && body.autoApply))
            }
            call.send(ok)
        }
        // "Look now": one look in the background, instead of waiting for the next minute.
        post("/api/watch/look") {
            val watch = ctx.sorting.watch
            if (!looking.compareAndSet(false, true)) {
                call.send(OkDto(false, "LOOKING"))
                return@post
            }
            thread(isDaemon = true, name = "watch-look") {
                try {
                    runCatching { watch.look() }
                } finally {
                    looking.set(false)
                }
            }
            call.send(OkDto(true))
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
