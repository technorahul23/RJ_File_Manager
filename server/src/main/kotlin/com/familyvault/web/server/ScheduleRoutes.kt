package com.familyvault.web.server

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

// The scheduled scan (Prompt 8). The program path in the summary goes to the owner's screen only.

@Serializable
data class ScheduleDto(
    val exists: Boolean,
    val hour: Int,
    val pointsHere: Boolean,
    /** False when this is not the installed app (no program for Windows to start). */
    val canCreate: Boolean,
    val idleMinutes: Int,
    val running: Boolean,
    val lastRunAt: Long,
    val lastFound: Int,
    val lastDuplicateGroups: Int,
    val lastProblem: String,
)

@Serializable
data class ScheduleHourDto(val hour: Int)

@Serializable
data class SchedulePlanDto(val token: String, val name: String, val hour: Int, val command: String, val idleMinutes: Int, val refused: String)

/**
 * Routes under /api/schedule. The Windows task is made only in two steps: /prepare shows what
 * will be created and gives a token; /create with that token makes it (the owner's OK).
 */
class ScheduleApi(private val ctx: ServerContext) {

    private fun state(): ScheduleDto {
        val s = ctx.schedule.state()
        return ScheduleDto(
            s.exists, s.hour, s.pointsHere, s.canCreate, familyvault.core.ScheduledScan.IDLE_MINUTES, ctx.isScheduledScanRunning,
            s.lastRunAt, s.lastFound, s.lastDuplicateGroups, s.lastProblem,
        )
    }

    fun install(route: Route) = with(route) {
        get("/api/schedule") { call.send(io { state() }) }
        post("/api/schedule/prepare") {
            val body = call.body<ScheduleHourDto>() ?: return@post
            val p = io { ctx.schedule.prepare(body.hour) }
            call.send(SchedulePlanDto(p.token, p.name, p.hour, p.command, familyvault.core.ScheduledScan.IDLE_MINUTES, p.refused))
        }
        post("/api/schedule/create") {
            val body = call.body<DupTokenDto>() ?: return@post
            val refused = io { ctx.schedule.create(body.token) }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/schedule/remove") {
            val refused = io { ctx.schedule.remove() }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        // "Scan now the same way": the scheduled scan at once, on the owner's own data.
        post("/api/schedule/run") {
            if (ctx.inDemo) {
                call.send(OkDto(false, "IN_DEMO"))
                return@post
            }
            ctx.startScheduledScan()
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
