package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.options
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.http.ContentType
import io.ktor.http.contentType
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Rule 7: Host, Origin and token checks. */
class LocalhostGuardTest {
    private val port = 41_234
    private val ownHost = "127.0.0.1:$port"
    private val token = SessionToken.create()
    private val cookie = "fv_session_$port=${token.reveal()}"

    private lateinit var ctx: ServerContext

    private fun guardedApp(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val paths = AppPaths(Files.createTempDirectory("fv-server-test")).ensureCreated()
        ctx = ServerContext(paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") })
        application { familyVaultModule(ctx) }
        block()
    }

    @Test
    fun `good request with the session cookie is allowed`() = guardedApp {
        val r = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.OK, r.status)
        assertTrue(r.bodyAsText().contains("\"ok\""))
        assertNotNull(r.headers["Content-Security-Policy"])
    }

    @Test
    fun `wrong Host is rejected (DNS rebinding)`() = guardedApp {
        val r = client.get("/api/health") {
            header(HttpHeaders.Host, "attacker.example:$port")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        val r2 = client.get("/api/health") {
            header(HttpHeaders.Host, "localhost:$port")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, r2.status, "only the exact address the app opened is allowed")
    }

    @Test
    fun `wrong Origin is rejected (another website)`() = guardedApp {
        val r = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "https://attacker.example")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, r.status)
        val r2 = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://127.0.0.1:1")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, r2.status, "another local port is another website")
        val r3 = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header("Sec-Fetch-Site", "cross-site")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, r3.status)
    }

    @Test
    fun `missing or wrong token is rejected`() = guardedApp {
        val none = client.get("/api/health") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, none.status)
        val page = client.get("/") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, page.status)
        assertFalse(page.bodyAsText().contains("<script"), "no app code without the token")
        val wrong = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, "fv_session_$port=not-the-token")
        }
        assertEquals(HttpStatusCode.Unauthorized, wrong.status)
        val wrongQuery = client.get("/?t=not-the-token") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, wrongQuery.status)
        val apiQuery = client.get("/api/health?t=${token.reveal()}") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, apiQuery.status, "the API accepts the cookie only")
    }

    @Test
    fun `a launch code in the address sets a strict cookie, works once and never holds the token`() = guardedApp {
        val noRedirects = createClient { followRedirects = false }
        val code = ctx.launch.issue()
        assertFalse(code == token.reveal())
        val r = noRedirects.get("/?t=$code") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Found, r.status)
        assertEquals("/", r.headers[HttpHeaders.Location])
        val setCookie = r.headers[HttpHeaders.SetCookie].orEmpty()
        assertTrue(setCookie.startsWith("fv_session_$port=${token.reveal()}"))
        assertTrue(setCookie.contains("HttpOnly"))
        assertTrue(setCookie.contains("SameSite=Strict"))
        val again = noRedirects.get("/?t=$code") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, again.status, "an address from the browser's history opens nothing")
        val tokenInAddress = noRedirects.get("/?t=${token.reveal()}") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, tokenInAddress.status, "the token itself is never accepted in an address")
    }

    @Test
    fun `launch codes expire and only the newest few are kept`() {
        var now = 1_000L
        val codes = LaunchCodes { now }
        val old = codes.issue()
        now += LaunchCodes.LIFETIME_MILLIS
        assertFalse(codes.redeem(old), "expired")
        val many = (1..LaunchCodes.MAX_OPEN + 2).map { codes.issue() }
        assertEquals(LaunchCodes.MAX_OPEN, codes.openCount())
        assertFalse(codes.redeem(many.first()))
        assertTrue(codes.redeem(many.last()))
        assertFalse(codes.redeem(null))
    }

    @Test
    fun `another local program's page, preflights and plain forms are refused`() = guardedApp {
        val sameSite = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header("Sec-Fetch-Site", "same-site")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, sameSite.status, "a page on another 127.0.0.1 port")
        val typedApi = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header("Sec-Fetch-Site", "none")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.Forbidden, typedApi.status, "the API answers the app's own page only")
        val preflight = client.options("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://127.0.0.1:1")
            header("Access-Control-Request-Method", "POST")
        }
        assertEquals(HttpStatusCode.Forbidden, preflight.status)
        assertTrue(preflight.headers.names().none { it.startsWith("Access-Control", ignoreCase = true) }, "no CORS")
        val options = client.options("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.MethodNotAllowed, options.status)
        val noOrigin = client.post("/api/sort/apply") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Forbidden, noOrigin.status, "a change needs the app's own Origin")
        val form = client.post("/api/sort/apply") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://$ownHost")
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Text.Plain)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.UnsupportedMediaType, form.status, "a plain form cannot send a change")
        val good = client.get("/api/health") {
            header(HttpHeaders.Host, ownHost)
            header("Sec-Fetch-Site", "same-origin")
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.OK, good.status)
        assertEquals("no-store", good.headers[HttpHeaders.CacheControl])
        assertTrue(good.headers.names().none { it.startsWith("Access-Control", ignoreCase = true) }, "no CORS")
    }

    @Test
    fun `web app is served and unknown pages fall back to it`() = guardedApp {
        for (path in listOf("/", "/review", "/settings/diagnostics")) {
            val r = client.get(path) {
                header(HttpHeaders.Host, ownHost)
                header(HttpHeaders.Cookie, cookie)
            }
            assertEquals(HttpStatusCode.OK, r.status, path)
            assertTrue(r.bodyAsText().contains("<div id=\"root\">"), path)
        }
        val missing = client.get("/assets/missing.js") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.NotFound, missing.status)
        val apiMissing = client.get("/api/nothing-here") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.NotFound, apiMissing.status)
    }

    @Test
    fun `diagnostics show counts only and all pass`() = guardedApp {
        val r = client.get("/api/diagnostics") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.OK, r.status)
        val body = r.bodyAsText()
        // Ktor's test client is on the classpath in these tests only, and the check must spot
        // it. Every other check passes. (The shipped app is checked in the app module.)
        val failed = Regex("""\{"id":"(\w+)","passed":false""").findAll(body).map { it.groupValues[1] }.toList()
        assertEquals(listOf("noInternetLibraries"), failed, body)
        assertFalse(body.contains(":\\") || body.contains("/tmp") || body.contains("Temp"), "no paths: $body")
        assertFalse(body.contains(token.reveal()), "no token in the report")
    }
}
