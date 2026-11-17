package com.familyvault.web.server

import familyvault.core.Paging
import familyvault.core.SearchableCopies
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
import java.util.concurrent.atomic.AtomicBoolean

// "Make searchable copy" (Prompt 8). Names and folders go to the owner's own screen only.

@Serializable
data class SearchableStatusDto(
    val running: Boolean,
    val done: Int,
    val total: Int,
    val pages: Int,
    val made: Int,
    /** Why some were not made: a reason code and how many. */
    val refused: Map<String, Int>,
    val finishedAt: Long,
)

@Serializable
data class SearchableRowDto(val path: String, val name: String, val folder: String, val size: Long, val pages: Int, val scannedPages: Int, val copy: String? = null)

@Serializable
data class SearchableListDto(val rows: List<SearchableRowDto>, val total: Int, val page: Int, val pages: Int)

/** Routes under /api/searchable. The folder for the copies is picked on the PC with the folder window, never sent by the page. */
class SearchableApi(private val ctx: ServerContext) {
    private val tool: SearchableCopies get() = ctx.sorting.searchable
    private val picking = AtomicBoolean(false)

    fun install(route: Route) = with(route) {
        get("/api/searchable/status") {
            val s = tool.status
            call.send(SearchableStatusDto(s.running, s.done, s.total, s.pages, s.made, s.refused, s.finishedAt))
        }
        get("/api/searchable/list") {
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
            call.send(
                withContext(Dispatchers.IO) {
                    val all = tool.rows()
                    val range = Paging.range(all.size, page)
                    SearchableListDto(
                        all.slice(range).map { r ->
                            val f = File(r.path)
                            SearchableRowDto(r.path, f.name, f.parent.orEmpty(), r.size, r.pages, r.scannedPages, r.copy)
                        },
                        all.size, Paging.clamp(all.size, page), Paging.pages(all.size),
                    )
                },
            )
        }
        post("/api/searchable/make") {
            val body = try {
                call.receive<JunkSelectionDto>()
            } catch (e: Exception) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
                return@post
            }
            if (tool.isRunning) return@post call.send(OkDto(false, SearchableCopies.RUNNING))
            if (body.paths.isEmpty()) return@post call.send(OkDto(false, SearchableCopies.NOTHING))
            val dialog = ctx.pickFolder ?: return@post call.send(OkDto(false, "NO_PICKER"))
            if (!picking.compareAndSet(false, true)) return@post call.send(OkDto(false, "BUSY"))
            val answer = try {
                val folder = withContext(Dispatchers.IO) { dialog() }
                if (folder == null) OkDto(false, "CANCELLED") else withContext(Dispatchers.IO) { tool.start(body.paths, folder) }.let { OkDto(it.isEmpty(), it) }
            } finally {
                picking.set(false)
            }
            call.send(answer)
        }
        post("/api/searchable/stop") {
            tool.stop()
            call.send(OkDto(true))
        }
    }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }
}
