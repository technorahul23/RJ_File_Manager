package com.familyvault.web.server

import familyvault.core.AppLock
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

// "Lock after idle" (Prompt 9; owner, 17 Nov 2026: a short app PIN opens it). While the app is
// locked, the server answers only these routes (see [LOCK_OPEN_ROUTES]); every other API route
// answers 423 "locked", so a page left open shows nothing.

/** API routes that still answer while the app is locked. */
val LOCK_OPEN_ROUTES = setOf("/api/health", "/api/lock", "/api/lock/unlock", "/api/lock/unlock-passphrase", "/api/lock/activity")

@Serializable
data class LockDto(val enabled: Boolean, val locked: Boolean, val minutes: Int, val waitSeconds: Int, val hasPin: Boolean, val minPin: Int, val maxPin: Int)

@Serializable
data class PinDto(val pin: String = "")

@Serializable
data class LockSettingsDto(val enabled: Boolean? = null, val minutes: Int? = null, val pin: String? = null, val currentPin: String? = null)

class LockApi(private val ctx: ServerContext) {
    private fun dto(): LockDto {
        val s = ctx.appLock.status()
        return LockDto(s.enabled, s.locked, s.minutes, s.waitSeconds, s.hasPin, AppLock.MIN_PIN, AppLock.MAX_PIN)
    }

    fun install(route: Route) = with(route) {
        get("/api/lock") { call.send(withContext(Dispatchers.IO) { dto() }) }
        post("/api/lock/activity") {
            ctx.appLock.activity()
            call.send(OkDto(true))
        }
        post("/api/lock/now") {
            val why = ctx.appLock.lockNow()
            call.send(OkDto(why == null, why ?: ""))
        }
        post("/api/lock/unlock") {
            val body = runCatching { call.receive<PinDto>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            val why = withContext(Dispatchers.IO) { ctx.appLock.unlock(body.pin.toCharArray()) }
            call.send(OkDto(why == null, why ?: ""))
        }
        post("/api/lock/unlock-passphrase") {
            val body = runCatching { call.receive<PassphraseBody>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            val why = withContext(Dispatchers.IO) { ctx.appLock.unlockWithPassphrase(body.passphrase.toCharArray()) }
            call.send(OkDto(why == null, why ?: ""))
        }
        post("/api/lock/settings") {
            val body = runCatching { call.receive<LockSettingsDto>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            val why = withContext(Dispatchers.IO) {
                ctx.appLock.change(body.enabled, body.minutes, body.pin?.takeIf { it.isNotEmpty() }?.toCharArray(), body.currentPin?.takeIf { it.isNotEmpty() }?.toCharArray())
            }
            call.send(OkDto(why == null, why ?: ""))
        }
    }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }
}
