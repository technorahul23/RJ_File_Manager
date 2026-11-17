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
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: the junk finder driven as the screen drives it: find, list, summary, remove, undo. */
class JunkApiTest {
    private val port = 41_241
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
    fun `find, review, remove into the Holding area and undo`() = testApplication {
        val root = Files.createTempDirectory("fv-junk-api").toRealPath().toFile()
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
            val docs = File(root, "docs").apply { mkdirs() }
            assertEquals(null, ctx.sorting.settings.addScanFolder(docs))
            val blank = File(docs, "blank.txt").apply { writeBytes(ByteArray(0)) }
            val empty = File(docs, "nothing here").apply { mkdirs() }

            assertTrue(json.decodeFromString<OkDto>(post("/api/junk/find")).ok)
            var status: JunkStatusDto = json.decodeFromString(read("/api/junk/status"))
            val until = System.currentTimeMillis() + 60_000
            while (status.running && System.currentTimeMillis() < until) {
                Thread.sleep(100)
                status = json.decodeFromString(read("/api/junk/status"))
            }
            assertEquals("DONE", status.phase, status.problem)
            assertEquals(1, status.counts.emptyFiles)
            assertEquals(1, status.counts.emptyFolders)

            val list: JunkListDto = json.decodeFromString(read("/api/junk/items?kind=&page=0"))
            assertEquals(2, list.total)
            assertTrue(list.items.all { it.ticked })

            val paths1 = list.items.joinToString(",") { Json.encodeToString(it.path) }
            val summary: JunkSummaryDto = json.decodeFromString(post("/api/junk/summary", """{"paths":[$paths1]}"""))
            assertEquals(1, summary.files)
            assertEquals(1, summary.folders)
            assertTrue(blank.isFile && empty.isDirectory, "nothing moves before the owner confirms")

            val removed: JunkRemovedDto = json.decodeFromString(post("/api/junk/remove", """{"token":"${summary.token}"}"""))
            assertEquals("", removed.refused)
            assertFalse(blank.exists())
            assertFalse(empty.exists())
            // The same token never works twice.
            val again: JunkRemovedDto = json.decodeFromString(post("/api/junk/remove", """{"token":"${summary.token}"}"""))
            assertEquals("NO_SUMMARY", again.refused)

            val undone: JunkUndoneDto = json.decodeFromString(post("/api/junk/undo"))
            assertEquals(1, undone.files)
            assertEquals(1, undone.folders)
            assertTrue(blank.isFile && empty.isDirectory)
        } finally {
            ctx.close()
            KeyRing.forget(KeyRing.fileFor(AppContext(paths.root.toFile())))
            root.deleteRecursively()
        }
    }
}
