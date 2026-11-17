package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.routing.get
import io.ktor.server.routing.routing
import io.ktor.server.testing.testApplication
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** Prompt 9: an error inside a route reaches the page as "failed", never with its message. */
class RequestErrorTest {
    @Test
    fun `an error in a route answers failed with no path in it`() = testApplication {
        val port = 41_240
        val token = SessionToken.create()
        val paths = AppPaths(Files.createTempDirectory("fv-server-test")).ensureCreated()
        application {
            familyVaultModule(ServerContext(paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") }))
            routing {
                get("/api/test-only/boom") {
                    throw java.io.FileNotFoundException("C:\\Users\\Test Person\\card 4111 1111 1111 1111.pdf (Access is denied)")
                }
            }
        }
        val r = client.get("/api/test-only/boom") {
            header(HttpHeaders.Host, "127.0.0.1:$port")
            header(HttpHeaders.Cookie, "fv_session_$port=${token.reveal()}")
        }
        assertEquals(HttpStatusCode.InternalServerError, r.status)
        val body = r.bodyAsText()
        assertEquals("""{"error":"failed"}""", body.replace(" ", ""))
        assertFalse(body.contains("4111") || body.contains("Users"))
        assertEquals("no-store", r.headers[HttpHeaders.CacheControl])
    }
}
