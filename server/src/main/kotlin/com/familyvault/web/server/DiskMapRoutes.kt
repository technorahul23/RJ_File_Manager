package com.familyvault.web.server

import familyvault.core.DiskMap
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.serialization.Serializable

// The disk map (Prompt 8). Folder names and paths go to the owner's own screen only.

@Serializable
data class DiskMapStatusDto(
    /** IDLE, LISTING, DONE, STOPPED or FAILED. */
    val phase: String,
    val running: Boolean,
    val counted: Int,
    val ready: Boolean,
    val finishedAt: Long,
    val onlineOnly: Int,
    val folders: Int,
    val problem: String,
    /** The kinds of file, in the order of [DiskMapNodeDto.types]. */
    val typeNames: List<String>,
)

@Serializable
data class DiskMapChildDto(val path: String, val name: String, val bytes: Long, val files: Int, val types: List<Long>, val hasChildren: Boolean)

@Serializable
data class DiskMapNodeDto(
    /** Empty for the top: every folder to scan. */
    val path: String,
    val name: String,
    /** From the top down to this folder: paths and names, for the way back. */
    val trail: List<DiskMapChildDto>,
    val bytes: Long,
    val files: Int,
    val types: List<Long>,
    /** Files directly in this folder. */
    val ownBytes: Long,
    val ownFiles: Int,
    /** The biggest folders inside, biggest first. */
    val children: List<DiskMapChildDto>,
    /** Folders inside that are not listed (smallest ones), and their bytes. */
    val moreFolders: Int,
    val moreBytes: Long,
)

/** Routes under /api/diskmap. A path the page sends is only looked up in the map in memory; the disk is not read for it. */
class DiskMapApi(private val ctx: ServerContext) {
    private val map: DiskMap get() = ctx.sorting.diskMap

    private fun child(n: DiskMap.Node) = DiskMapChildDto(n.path, n.name, n.bytes, n.files, n.types.toList(), n.children.isNotEmpty())

    private fun status(): DiskMapStatusDto {
        val d = map
        val m = d.map
        return DiskMapStatusDto(
            d.phase.name, d.isRunning, d.counted, m != null, m?.finishedAt ?: 0, m?.onlineOnly ?: 0, m?.folders ?: 0, d.problem,
            DiskMap.Type.entries.map { it.name },
        )
    }

    private fun node(path: String?): DiskMapNodeDto? {
        val m = map.map ?: return null
        val n = m.node(path) ?: return null
        val trail = mutableListOf<DiskMapChildDto>()
        if (n !== m.root) {
            // Up through the folders the map knows, to a chosen folder.
            var p: java.io.File? = java.io.File(n.path).parentFile
            while (p != null) {
                val up = m.node(p.path) ?: break
                trail.add(0, child(up))
                p = p.parentFile
            }
        }
        val shown = n.children.take(MAX_CHILDREN)
        val rest = n.children.drop(MAX_CHILDREN)
        return DiskMapNodeDto(
            n.path, n.name, trail, n.bytes, n.files, n.types.toList(), n.ownBytes, n.ownFiles, shown.map { child(it) }, rest.size, rest.sumOf { it.bytes },
        )
    }

    fun install(route: Route) = with(route) {
        get("/api/diskmap/status") { call.send(status()) }
        get("/api/diskmap/node") {
            val n = node(call.request.queryParameters["path"])
            if (n == null) call.send(ErrorDto("notFound")) else call.send(n)
        }
        post("/api/diskmap/build") {
            val refused = map.start()
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/diskmap/stop") {
            map.stop()
            call.send(OkDto(true))
        }
    }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }

    private companion object {
        const val MAX_CHILDREN = 60
    }
}
