package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import familyvault.core.AppContext
import familyvault.core.DocumentReader
import familyvault.core.DpapiBox
import familyvault.core.KeyRing
import familyvault.core.Ocr
import familyvault.core.OcrEngine
import familyvault.core.OcrText
import familyvault.core.SaveJob
import familyvault.core.SortService
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Prompt 7: search, previews and "Load demo data", driven as the screens drive them. The demo
 * is made-up data in a temporary app data folder; text recognition is a stand-in (reads nothing).
 */
class ScreenApiTest {
    private val port = 41_239
    private val ownHost = "127.0.0.1:$port"
    private val token = SessionToken.create()
    private val cookie = "fv_session_$port=${token.reveal()}"
    private val json = Json { ignoreUnknownKeys = true }

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private fun service(app: AppContext, holding: File): SortService {
        val keys = File(app.dataDir, "keys/dpapi")
        return SortService(
            app.dataDir, KeyRing(KeyRing.fileFor(app)) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { holding },
        )
    }

    private fun screenApp(block: suspend ApplicationTestBuilder.(File) -> Unit) = testApplication {
        val root = Files.createTempDirectory("fv-screen-api").toRealPath().toFile()
        val paths = AppPaths(root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
        val ctx = ServerContext(
            paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") },
            makeSorting = { service(it, File(root, "Holding")) },
            makeDemo = { app, holding -> service(app, holding) },
        )
        application { familyVaultModule(ctx) }
        try {
            block(root)
        } finally {
            ctx.close()
            KeyRing.forget(KeyRing.fileFor(AppContext(paths.root.toFile())))
            KeyRing.forget(KeyRing.fileFor(AppContext(paths.root.resolve("demo/data").toFile())))
            root.deleteRecursively()
        }
    }

    private suspend fun ApplicationTestBuilder.read(path: String): String {
        val r = client.get(path) {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.OK, r.status, path)
        return r.bodyAsText()
    }

    private suspend fun ApplicationTestBuilder.post(path: String, body: String = "{}"): String {
        val r = client.post(path) {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://$ownHost")
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.OK, r.status, path)
        return r.bodyAsText()
    }

    private suspend fun ApplicationTestBuilder.search(q: String): SearchPageDto =
        json.decodeFromString(post("/api/search", """{"q":${Json.encodeToString(q)}}"""))

    @Test
    fun `previews only for files in the chosen folders, and an empty search finds nothing`() = screenApp { root ->
        val outside = File(root, "outside.txt").apply { writeText("made up") }
        val p: PreviewDto = json.decodeFromString(post("/api/preview", """{"path":${Json.encodeToString(outside.path)}}"""))
        assertEquals("NOT_ALLOWED", p.reason)
        val s = search("anything")
        assertEquals(0, s.total)
        assertTrue(s.usable)
        val demo: DemoDto = json.decodeFromString(read("/api/demo"))
        assertFalse(demo.on)
    }

    @Test
    fun `demo data fills every screen and leaving it goes back`() = screenApp { root ->
        assertTrue(json.decodeFromString<OkDto>(post("/api/demo/load")).ok)
        var demo: DemoDto = json.decodeFromString(read("/api/demo"))
        val until = System.currentTimeMillis() + 240_000
        while (demo.phase != "READY" && demo.phase != "FAILED" && System.currentTimeMillis() < until) {
            Thread.sleep(250)
            demo = json.decodeFromString(read("/api/demo"))
        }
        assertEquals("READY", demo.phase, demo.problem)
        assertTrue(demo.on)

        // Review: a plan, with files to check (the password PDF and the book among them).
        val counts = json.parseToJsonElement(read("/api/sort/status")).jsonObject["counts"]!!.jsonObject
        assertTrue(counts["ready"]!!.jsonPrimitive.int > 10, "ready")
        assertTrue(counts["waiting"]!!.jsonPrimitive.int > 2, "waiting")

        // Duplicates and the Holding area.
        val dup = json.parseToJsonElement(read("/api/duplicates/status")).jsonObject["counts"]!!.jsonObject
        assertTrue(dup["groups"]!!.jsonPrimitive.int >= 3, "duplicate groups")
        assertEquals(1, dup["held"]!!.jsonPrimitive.int, "held")

        // Search: Hindi and English, sound-alike.
        assertTrue(search("bijlee").total >= 1, "bijli")
        assertTrue(search("testw").total > 10, "unfinished word")
        val facets: SearchFacetsDto = json.decodeFromString(read("/api/search/facets"))
        assertTrue(facets.members.size == 2 && facets.years.isNotEmpty())

        // A preview of a demo photo, made in memory.
        val photo = File(root, "FamilyVaultWeb/demo/Files/Pictures/holiday-small.jpg")
        val p: PreviewDto = json.decodeFromString(post("/api/preview", """{"path":${Json.encodeToString(photo.path)}}"""))
        assertEquals("image", p.kind)
        assertTrue(p.image!!.startsWith("data:image/jpeg;base64,"))

        assertTrue(json.decodeFromString<OkDto>(post("/api/demo/leave")).ok)
        demo = json.decodeFromString(read("/api/demo"))
        assertFalse(demo.on)
        assertEquals(0, search("").total)
    }
}
