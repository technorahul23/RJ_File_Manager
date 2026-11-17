package com.familyvault.web.server

import familyvault.core.HoldingArea
import familyvault.core.Paging
import familyvault.core.PhotoCleanup
import familyvault.core.PhotoSettings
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

// Photo clean-up suggestions (Prompt 8). Names and folders go to the owner's own screen only;
// the status holds counts only (rule 5).

@Serializable
data class PhotoCountsDto(
    val blurry: Int,
    val screenshots: Int,
    val whatsApp: Int,
    val bytes: Long,
    val ticked: Int,
    val tickedBytes: Long,
    /** Pictures looked at by the last search. */
    val pictures: Int,
    val finishedAt: Long,
    val removed: Int,
    val removedBytes: Long,
)

@Serializable
data class PhotoStatusDto(
    /** IDLE, LISTING, LOOKING, DONE, STOPPED or FAILED. */
    val phase: String,
    val running: Boolean,
    val removing: Boolean,
    val done: Int,
    val total: Int,
    val problem: String,
    val counts: PhotoCountsDto,
    val blurLimit: Int,
    val minBlur: Int,
    val maxBlur: Int,
    val lastRemoval: JunkRemovalDto? = null,
)

@Serializable
data class PhotoItemDto(
    val path: String,
    val name: String,
    val folder: String,
    /** BLURRY, SCREENSHOT or WHATSAPP. */
    val kind: String,
    val size: Long,
    val modified: Long,
    /** Blurry: the sharpness measured. WhatsApp: % alike to the copy that stays. */
    val score: Int,
    /** WhatsApp: the copy that stays (name and folder), shown on screen only. */
    val twinName: String? = null,
    val twinFolder: String? = null,
    val protected: Boolean,
    val ticked: Boolean,
)

@Serializable
data class PhotoListDto(val items: List<PhotoItemDto>, val total: Int, val page: Int, val pages: Int)

@Serializable
data class PhotoLimitDto(val blurLimit: Int)

@Serializable
data class PhotoRemovedDto(val refused: String, val files: Int = 0, val bytes: Long = 0, val blocked: List<DupRefusalDto> = emptyList())

@Serializable
data class PhotoUndoneDto(val refused: String, val files: Int = 0, val left: Int = 0)

/** Routes under /api/photos/. Removing takes a summary and its token, as for duplicates and junk. */
class PhotoApi(private val ctx: ServerContext) {
    private val tool: PhotoCleanup get() = ctx.sorting.photos

    private fun status(): PhotoStatusDto {
        val c = tool.counts()
        fun of(k: PhotoCleanup.Kind) = c.byKind[k] ?: 0
        return PhotoStatusDto(
            tool.phase.name, tool.isFinding, tool.isRemoving, tool.done, tool.total, tool.problem,
            PhotoCountsDto(
                of(PhotoCleanup.Kind.BLURRY), of(PhotoCleanup.Kind.SCREENSHOT), of(PhotoCleanup.Kind.WHATSAPP), c.bytes, c.ticked, c.tickedBytes,
                c.pictures, c.finishedAt, c.removed, c.removedBytes,
            ),
            tool.settings.blurLimit, PhotoSettings.MIN_BLUR, PhotoSettings.MAX_BLUR,
            tool.lastRemoval()?.let { JunkRemovalDto(it.at, it.files, 0, it.bytes) },
        )
    }

    private fun item(r: PhotoCleanup.Row): PhotoItemDto {
        val f = File(r.item.path)
        val twin = r.item.twin?.let { File(it) }
        return PhotoItemDto(
            r.item.path, f.name, f.parent.orEmpty(), r.item.kind.name, r.item.size, r.item.modified, r.item.score,
            twin?.name, twin?.parent, r.protected, r.ticked,
        )
    }

    fun install(route: Route) = with(route) {
        get("/api/photos/status") { call.send(io { status() }) }
        get("/api/photos/items") {
            val kind = call.request.queryParameters["kind"]?.let { k -> PhotoCleanup.Kind.entries.firstOrNull { it.name == k } }
            val page = call.request.queryParameters["page"]?.toIntOrNull() ?: 0
            call.send(
                io {
                    val all = tool.rows().filter { kind == null || it.item.kind == kind }
                    val range = Paging.range(all.size, page)
                    PhotoListDto(all.slice(range).map { item(it) }, all.size, Paging.clamp(all.size, page), Paging.pages(all.size))
                },
            )
        }
        post("/api/photos/find") {
            val refused = io { tool.start() }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/photos/stop") {
            tool.stop()
            call.send(OkDto(true))
        }
        post("/api/photos/settings") {
            val body = call.body<PhotoLimitDto>() ?: return@post
            val ok = io { tool.settings.setBlurLimit(body.blurLimit) }
            call.send(OkDto(ok, if (ok) "" else "OUT_OF_RANGE_BLUR"))
        }
        post("/api/photos/summary") {
            val body = call.body<JunkSelectionDto>() ?: return@post
            val s = io { tool.prepare(body.paths) }
            call.send(
                JunkSummaryDto(
                    s.token, s.files, 0, s.bytes, s.destinations.map { DupDestinationDto(it.key, it.value) },
                    s.refused.map { DupRefusalDto(it.path, it.reason) }, HoldingArea.KEEP_DAYS,
                ),
            )
        }
        post("/api/photos/remove") {
            val body = call.body<DupTokenDto>() ?: return@post
            val r = io { tool.remove(body.token) }
            call.send(PhotoRemovedDto(r.refused, r.files, r.bytes, r.blocked.map { DupRefusalDto(it.path, it.reason) }))
        }
        post("/api/photos/undo") {
            val u = io { tool.undoLast() }
            call.send(PhotoUndoneDto(u.refused, u.files, u.left))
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
