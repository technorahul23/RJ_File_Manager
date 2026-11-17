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
import familyvault.core.PhotoChecks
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
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: the photo clean-up routes: the limit, find, list, summary, remove, undo. */
class PhotoApiTest {
    private val port = 41_243
    private val ownHost = "127.0.0.1:$port"
    private val token = SessionToken.create()
    private val cookie = "fv_session_$port=${token.reveal()}"
    private val json = Json { ignoreUnknownKeys = true }

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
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

    @Test
    fun `limit, find, remove a forwarded copy and undo`() = testApplication {
        val root = Files.createTempDirectory("fv-photo-api").toRealPath().toFile()
        val paths = AppPaths(root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
        val holding = File(root, "Holding")
        val ctx = ServerContext(
            paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") },
            makeSorting = { app ->
                val keys = File(app.dataDir, "keys/dpapi")
                SortService(
                    app.dataDir, KeyRing(KeyRing.fileFor(app)) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                    makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { holding },
                )
            },
        )
        application { familyVaultModule(ctx) }
        try {
            val l = PhotoChecks.write(root)
            assertEquals(null, ctx.sorting.settings.addScanFolder(l.photos))
            assertEquals(null, ctx.sorting.settings.addScanFolder(l.kept))

            assertFalse(json.decodeFromString<OkDto>(post("/api/photos/settings", """{"blurLimit":5}""")).ok)
            assertTrue(json.decodeFromString<OkDto>(post("/api/photos/settings", """{"blurLimit":80}""")).ok)

            assertTrue(json.decodeFromString<OkDto>(post("/api/photos/find")).ok)
            var status: PhotoStatusDto = json.decodeFromString(read("/api/photos/status"))
            val until = System.currentTimeMillis() + 120_000
            while (status.running && System.currentTimeMillis() < until) {
                Thread.sleep(100)
                status = json.decodeFromString(read("/api/photos/status"))
            }
            assertEquals("DONE", status.phase, status.problem)
            assertEquals(80, status.blurLimit)
            assertEquals(1, status.counts.whatsApp)
            assertEquals(1, status.counts.screenshots)
            assertEquals(1, status.counts.ticked)

            val list: PhotoListDto = json.decodeFromString(read("/api/photos/items?kind=WHATSAPP&page=0"))
            val fwd = list.items.single()
            assertEquals(l.original.name, fwd.twinName)
            val summary: JunkSummaryDto = json.decodeFromString(post("/api/photos/summary", """{"paths":[${Json.encodeToString(fwd.path)}]}"""))
            assertEquals(1, summary.files)
            assertTrue(l.forwarded.isFile, "nothing moves before the owner confirms")
            val removed: PhotoRemovedDto = json.decodeFromString(post("/api/photos/remove", """{"token":"${summary.token}"}"""))
            assertEquals(1, removed.files)
            assertFalse(l.forwarded.exists())
            assertTrue(l.original.isFile)
            val undone: PhotoUndoneDto = json.decodeFromString(post("/api/photos/undo"))
            assertEquals(1, undone.files)
            assertTrue(l.forwarded.isFile)
        } finally {
            ctx.close()
            KeyRing.forget(KeyRing.fileFor(AppContext(paths.root.toFile())))
            root.deleteRecursively()
        }
    }
}
