package com.familyvault.web.server

import familyvault.core.NamePattern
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

// Rename templates (Prompt 8). File names in the preview go to the owner's own screen only.

@Serializable
data class RenameStateDto(val pattern: String, val standard: String, val parts: List<String>)

@Serializable
data class RenamePatternDto(val pattern: String)

@Serializable
data class RenameRowDto(val path: String, val now: String, val next: String, val copied: Boolean, val owner: Boolean)

@Serializable
data class RenamePreviewDto(val problem: String, val rows: List<RenameRowDto>)

/** Routes under /api/rename: the pattern, a preview that changes nothing, and saving it. */
class RenameApi(private val ctx: ServerContext) {

    fun install(route: Route) = with(route) {
        get("/api/rename") {
            val p = ctx.sorting.settings.namePattern.ifEmpty { NamePattern.DEFAULT }
            call.send(RenameStateDto(p, NamePattern.DEFAULT, NamePattern.TOKENS))
        }
        post("/api/rename/preview") {
            val body = call.body<RenamePatternDto>() ?: return@post
            val (problem, rows) = withContext(Dispatchers.IO) { ctx.sorting.namePreview(body.pattern) }
            call.send(RenamePreviewDto(problem?.name.orEmpty(), rows.map { RenameRowDto(it.path, it.now, it.next, it.copied, it.ownerNamed) }))
        }
        post("/api/rename/save") {
            val body = call.body<RenamePatternDto>() ?: return@post
            val answer = withContext(Dispatchers.IO) {
                val p = body.pattern.trim()
                val problem = if (p.isEmpty() || p == NamePattern.DEFAULT) null else NamePattern.check(p)
                when {
                    problem != null -> OkDto(false, "NAME_${problem.name}")
                    !ctx.sorting.settings.setNamePattern(p) -> OkDto(false, "NOT_SAVED")
                    else -> {
                        ctx.sorting.applyNamePattern()
                        OkDto(true)
                    }
                }
            }
            call.send(answer)
        }
    }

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
