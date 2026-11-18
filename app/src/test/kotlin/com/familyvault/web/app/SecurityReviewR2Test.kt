package com.familyvault.web.app

import com.familyvault.web.core.AppPaths
import org.junit.jupiter.api.Disabled
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Review R2 (security), docs/SECURITY_REVIEW.md. Runs the real server (Netty) on 127.0.0.1 with a
 * made-up data folder. A test named "R2-Fn" proves a finding: it fails while the finding is open,
 * so it is switched off with @Disabled until the fix; remove @Disabled in the fixing PR.
 */
class SecurityReviewR2Test {

    private fun <T> withApp(block: (rt: AppRuntime, cookie: String) -> T): T {
        val paths = AppPaths(Files.createTempDirectory("fv-r2").resolve("FamilyVaultWeb"))
        val rt = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        return rt.use {
            val port = rt.port
            val first = LoopbackHttp.get(port, rt.browserAddress().removePrefix("http://127.0.0.1:$port"))
            assertEquals(302, first.status)
            block(rt, first.header("Set-Cookie")!!.substringBefore(';'))
        }
    }

    @Disabled("R2-F1 open: remove in the fixing PR")
    @Test
    fun `R2-F1 a locked app answers no API route, however the address is written`() = withApp { rt, cookie ->
        val lock = rt.server.context.appLock
        assertEquals(null, lock.change(true, 10, "481937".toCharArray(), null))
        assertEquals(null, lock.lockNow())
        val port = rt.port
        // The plain address is refused while locked (this part holds today).
        assertEquals(423, LoopbackHttp.get(port, "/api/sort/setup", cookie).status, "/api/sort/setup")
        // The same route, written with an empty segment or an encoded letter, must be refused too.
        val other = mutableMapOf<String, Int>()
        for (path in listOf("//api/sort/setup", "/%61pi/sort/setup", "//api/recovery", "/%61pi/recovery")) {
            other[path] = LoopbackHttp.get(port, path, cookie).status
        }
        assertEquals(emptyMap(), other.filterValues { it != 423 }, "routes answered while the app is locked")
    }

    @Disabled("R2-F1 open: remove in the fixing PR")
    @Test
    fun `R2-F1 the request checks treat every spelling of an API address as the API`() {
        val token = com.familyvault.web.core.SessionToken.forTest("t0k3n")
        val guard = com.familyvault.web.server.LocalhostGuard(token, { 5555 })
        val host = guard.ownHost
        val origin = guard.ownOrigin
        val wrong = mutableListOf<String>()
        for (path in listOf("/api/sort/apply", "//api/sort/apply", "/%61pi/sort/apply")) {
            // An API POST must be JSON (rule against plain forms) ...
            val post = guard.decide("POST", path, host, origin, "same-origin", null, "t0k3n", "text/plain")
            if (post !is com.familyvault.web.server.LocalhostGuard.Decision.Reject) wrong += "POST text/plain $path"
            // ... and an API GET is never a page the owner typed (Sec-Fetch-Site: none).
            val get = guard.decide("GET", path, host, null, "none", null, "t0k3n")
            if (get !is com.familyvault.web.server.LocalhostGuard.Decision.Reject) wrong += "GET none $path"
        }
        assertEquals(emptyList(), wrong, "allowed")
    }
}
