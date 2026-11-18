package com.familyvault.web.server

import familyvault.core.FirstRunGuide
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

// Prompt 10: the first-run guide on Home and the "Start with Windows" switch in Settings.

@Serializable
data class GuideStepDto(val id: String, val done: Boolean, val needed: Boolean)

@Serializable
data class GuideDto(val steps: List<GuideStepDto>, val hidden: Boolean, val allDone: Boolean)

@Serializable
data class GuideHideDto(val hidden: Boolean)

@Serializable
data class StartupDto(val on: Boolean, val pointsHere: Boolean, val canSet: Boolean)

@Serializable
data class StartupSetDto(val on: Boolean)

/** Routes under /api/guide and /api/startup. They pass the same request checks as every other route (rule 7). */
class GuideApi(private val ctx: ServerContext) {

    /** Always the owner's own data, also while the demo is shown. */
    private fun guide(): GuideDto {
        val s = ctx.ownSorting
        val facts = FirstRunGuide.Facts(
            scanFolders = s.settings.scanFolders.size,
            hasDestination = s.settings.destination != null,
            template = s.settings.template,
            members = s.members.active().size,
            hasPassphrase = runCatching { s.recovery.status().hasPassphrase }.getOrDefault(false),
            runFinished = s.phase == familyvault.core.SortService.Phase.DONE,
        )
        val steps = ctx.guide.steps(facts)
        return GuideDto(
            steps.map { GuideStepDto(it.step.name, it.done, it.needed) },
            ctx.guide.isHidden(),
            steps.all { it.done },
        )
    }

    private fun startup(): StartupDto = ctx.startup.state().let { StartupDto(it.on, it.pointsHere, it.canSet) }

    fun install(route: Route) = with(route) {
        get("/api/guide") { call.send(io { guide() }) }
        post("/api/guide/hide") {
            val body = call.body<GuideHideDto>() ?: return@post
            call.send(OkDto(io { ctx.guide.setHidden(body.hidden) }))
        }
        get("/api/startup") { call.send(io { startup() }) }
        post("/api/startup") {
            val body = call.body<StartupSetDto>() ?: return@post
            val refused = io { ctx.startup.set(body.on) }
            call.send(OkDto(refused.isEmpty(), refused))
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
