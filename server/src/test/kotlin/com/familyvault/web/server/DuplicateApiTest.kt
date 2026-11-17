package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import familyvault.core.DocumentReader
import familyvault.core.DpapiBox
import familyvault.core.DuplicateSamples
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
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.coroutines.delay
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The duplicate finder's routes (Prompt 5), driven as the screens will drive them: find, look
 * at the groups with their scores, reasons and ticks, ask for the summary, confirm, undo.
 * Made-up files in a temporary folder with a Holding folder of its own.
 */
class DuplicateApiTest {
    private val port = 41_236
    private val ownHost = "127.0.0.1:$port"
    private val token = SessionToken.create()
    private val cookie = "fv_session_$port=${token.reveal()}"
    private val json = Json { ignoreUnknownKeys = true }

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private class World {
        val root: File = Files.createTempDirectory("fv-dup-api").toRealPath().toFile()
        val docs = File(root, "docs").apply { mkdirs() }
        val safe = File(root, "Safe").apply { mkdirs() }
        val holding = File(root, "Holding")
        var nextPick: File? = null
    }

    private fun dupApp(block: suspend ApplicationTestBuilder.(World) -> Unit) = testApplication {
        val world = World()
        val paths = AppPaths(world.root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
        val ctx = ServerContext(
            paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") },
            pickFolder = { world.nextPick },
            makeSorting = { app ->
                val keys = File(app.dataDir, "keys/dpapi")
                SortService(
                    app.dataDir, KeyRing(KeyRing.fileFor(app)) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                    makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { world.holding },
                )
            },
        )
        application { familyVaultModule(ctx) }
        try {
            block(world)
        } finally {
            ctx.close()
            KeyRing.forget(KeyRing.fileFor(familyvault.core.AppContext(paths.root.toFile())))
            world.root.deleteRecursively()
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

    private suspend fun ApplicationTestBuilder.send(path: String, body: String): HttpResponse = client.post(path) {
        header(HttpHeaders.Host, ownHost)
        header(HttpHeaders.Origin, "http://$ownHost")
        header(HttpHeaders.Cookie, cookie)
        contentType(ContentType.Application.Json)
        setBody(body)
    }

    private suspend fun ApplicationTestBuilder.ok(path: String, body: String): OkDto {
        val r = send(path, body)
        assertEquals(HttpStatusCode.OK, r.status, path)
        return json.decodeFromString(r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.status(): DupStatusDto = json.decodeFromString(read("/api/duplicates/status"))

    private suspend fun ApplicationTestBuilder.groups(kind: String = ""): DupGroupsDto =
        json.decodeFromString(read("/api/duplicates/groups" + if (kind.isEmpty()) "" else "?kind=$kind"))

    private suspend fun ApplicationTestBuilder.waitForSearch(): DupStatusDto {
        repeat(600) {
            val s = status()
            if (!s.running && s.phase in setOf("DONE", "FAILED", "STOPPED")) return s
            delay(100)
        }
        error("timed out waiting for the search")
    }

    @Test
    fun `find, groups with scores reasons and ticks, summary, remove and undo through the routes`() = dupApp { world ->
        assertEquals("NO_FOLDER", ok("/api/duplicates/find", "{}").reason, "no folder is assumed")
        world.nextPick = world.docs
        assertTrue(ok("/api/sort/pick", """{"kind":"scan"}""").ok)
        world.nextPick = world.safe
        assertTrue(ok("/api/sort/pick", """{"kind":"scan"}""").ok)
        assertTrue(ok("/api/sort/pick", """{"kind":"protected"}""").ok)

        // Settings: the defaults, one limit per kind, "exact copies only", the Selection assistant.
        val first: DupSettingsDto = json.decodeFromString(read("/api/duplicates/settings"))
        assertEquals(90, first.imageLimit)
        assertEquals(95, first.textLimit)
        assertFalse(first.exactOnly)
        assertEquals(70 to 100, first.minLimit to first.maxLimit)
        assertEquals(listOf("LARGEST", "HIGHEST_RESOLUTION", "NEWEST", "OLDEST", "IN_FOLDER"), first.preferChoices)
        assertEquals("OUT_OF_RANGE", ok("/api/duplicates/settings", """{"imageLimit":50}""").reason)
        assertEquals("UNKNOWN", ok("/api/duplicates/settings", """{"prefer":["SMALLEST"]}""").reason)
        assertTrue(ok("/api/duplicates/settings", """{"imageLimit":85,"exactOnly":true,"prefer":["NEWEST"]}""").ok)
        val changed: DupSettingsDto = json.decodeFromString(read("/api/duplicates/settings"))
        assertEquals(Triple(85, 95, true), Triple(changed.imageLimit, changed.textLimit, changed.exactOnly))
        assertEquals(listOf("NEWEST"), changed.prefer)
        assertTrue(ok("/api/duplicates/settings", """{"imageLimit":90,"exactOnly":false,"prefer":[]}""").ok)
        // "In folder X" is picked on the PC; a folder sent by the page is refused.
        assertEquals(HttpStatusCode.BadRequest, send("/api/duplicates/prefer-folder/pick", """{"path":"C:\\somewhere"}""").status)
        world.nextPick = world.docs
        assertTrue(ok("/api/duplicates/prefer-folder/pick", "{}").ok)
        assertEquals(world.docs.absolutePath, json.decodeFromString<DupSettingsDto>(read("/api/duplicates/settings")).preferFolder)
        assertTrue(ok("/api/duplicates/settings", """{"clearPreferFolder":true}""").ok)

        // One picture at two sizes and in two formats, a paper three times (one copy protected), two bills.
        val picture = DuplicateSamples.picture(1, 800, 600)
        DuplicateSamples.write(picture, File(world.docs, "trip.png"), "png")
        DuplicateSamples.write(DuplicateSamples.scaled(picture, 400, 300), File(world.docs, "trip-small.jpg"), "jpg")
        val paper = DuplicateSamples.text(DuplicateSamples.paper(3, 150))
        File(world.docs, "paper.txt").writeText(paper)
        File(world.docs, "paper-again.txt").apply { writeText(paper); setLastModified(System.currentTimeMillis() - 86_400_000L) }
        File(world.safe, "paper-kept.txt").apply { writeText(paper); setLastModified(System.currentTimeMillis() - 2 * 86_400_000L) }
        File(world.docs, "bill-may.txt").writeText(DuplicateSamples.bill(48213, "May", 5, 312, 2145).joinToString("\n"))
        File(world.docs, "bill-june.txt").writeText(DuplicateSamples.bill(48377, "June", 7, 298, 1980).joinToString("\n"))

        assertTrue(ok("/api/duplicates/find", "{}").ok)
        val found = waitForSearch()
        assertEquals("DONE", found.phase, found.problem)
        assertEquals(7, found.counts.files)
        assertEquals(2, found.counts.groups)
        assertEquals(1 to 1, found.counts.exact to found.counts.images)
        assertEquals(5, found.counts.inGroups, "the two bills are in no group")
        val statusBody = read("/api/duplicates/status")
        assertFalse(statusBody.contains("trip") || statusBody.contains("paper") || statusBody.contains(":\\"), "counts only: $statusBody")

        // Groups: scores, reasons and ticks.
        val all = groups()
        assertEquals(2, all.total)
        val pictures = groups("IMAGE").groups.single()
        assertEquals("LOOKS_SAME", pictures.reason)
        assertEquals("MOST_PIXELS", pictures.keepReason)
        assertEquals(listOf("trip.png", "trip-small.jpg"), pictures.files.map { it.name })
        assertEquals(listOf(true, false), pictures.files.map { it.keep })
        assertEquals(listOf(false, true), pictures.files.map { it.ticked })
        assertEquals(100, pictures.files[0].percent)
        assertTrue(pictures.files[1].percent in 90..100)
        assertEquals(800 to 600, pictures.files[0].width to pictures.files[0].height)
        assertEquals(pictures.files[1].size, pictures.freeable)
        val papers = groups("EXACT").groups.single()
        assertEquals("SAME_CONTENT", papers.reason)
        assertEquals("NEWEST", papers.keepReason)
        assertEquals("paper.txt", papers.files.first().name)
        val kept = papers.files.first { it.name == "paper-kept.txt" }
        assertTrue(kept.protected)
        assertFalse(kept.ticked)
        assertEquals("PROTECTED", kept.why)
        assertTrue(papers.files.first { it.name == "paper-again.txt" }.ticked)

        // Removing: never without the summary, never a protected file, never the last copy.
        val noSummary: DupRemovedDto = json.decodeFromString(send("/api/duplicates/remove", """{"token":"guess"}""").bodyAsText())
        assertEquals("NO_SUMMARY", noSummary.refused)
        fun selection(vararg g: Pair<DupGroupDto, List<DupFileDto>>) =
            json.encodeToString(DupSelectionDto(g.map { (group, files) -> DupChoiceDto(group.id, files.map { it.path }) }))
        val everything: DupSummaryDto = json.decodeFromString(send("/api/duplicates/summary", selection(papers to papers.files)).bodyAsText())
        assertEquals(0, everything.files)
        assertEquals("", everything.token)
        assertEquals(setOf("LAST_COPY", "PROTECTED"), everything.refused.map { it.reason }.toSet())

        val ticked = selection(pictures to pictures.files.filter { it.ticked }, papers to papers.files.filter { it.ticked })
        val summary: DupSummaryDto = json.decodeFromString(send("/api/duplicates/summary", ticked).bodyAsText())
        assertEquals(2, summary.files)
        assertEquals(pictures.files[1].size + paper.length, summary.bytes)
        assertEquals(listOf(DupDestinationDto(world.holding.path, 2)), summary.destinations)
        assertEquals(30, summary.keptDays)
        assertEquals(7, (world.docs.listFiles()!! + world.safe.listFiles()!!).size, "the summary moves nothing")

        val removed: DupRemovedDto = json.decodeFromString(send("/api/duplicates/remove", json.encodeToString(DupTokenDto(summary.token))).bodyAsText())
        assertEquals(DupRemovedDto("", moved = 2, freed = summary.bytes), removed)
        assertFalse(File(world.docs, "trip-small.jpg").exists() || File(world.docs, "paper-again.txt").exists())
        assertEquals(2, world.holding.walkTopDown().count { it.isFile }, "moved to the Holding area, not deleted")
        val after = status()
        assertEquals(2, after.counts.removed)
        assertEquals(2, after.counts.held)
        assertEquals(0, after.counts.heldExpired)
        assertEquals(2, assertNotNull(after.lastRemoval).moved)
        val holding: HeldListDto = json.decodeFromString(read("/api/duplicates/holding"))
        assertEquals(setOf("trip-small.jpg", "paper-again.txt"), holding.files.map { it.name }.toSet())
        assertTrue(holding.files.all { it.reason == "duplicate" && it.expiresAt > it.heldAt })
        // Nothing is 30 days old: emptying moves nothing.
        val emptied: HoldingEmptiedDto = json.decodeFromString(send("/api/duplicates/holding/empty", "{}").bodyAsText())
        assertEquals(HoldingEmptiedDto(0, 0, 0, 0), emptied)

        val undone: DupUndoneDto = json.decodeFromString(send("/api/duplicates/undo", "{}").bodyAsText())
        assertEquals(DupUndoneDto("", restored = 2, left = 0), undone)
        assertTrue(File(world.docs, "trip-small.jpg").isFile && File(world.docs, "paper-again.txt").isFile)
        assertEquals(0, world.holding.walkTopDown().count { it.isFile })
        assertEquals(2, groups().total)
        assertNull(status().lastRemoval)
    }

    @Test
    fun `duplicate routes need the app's own page and token`() = dupApp { _ ->
        val noToken = client.post("/api/duplicates/find") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://$ownHost")
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Unauthorized, noToken.status)
        val otherSite = client.post("/api/duplicates/remove") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "https://attacker.example")
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody("""{"token":"x"}""")
        }
        assertEquals(HttpStatusCode.Forbidden, otherSite.status)
        assertEquals(HttpStatusCode.BadRequest, send("/api/duplicates/summary", "not json").status)
        assertEquals(HttpStatusCode.BadRequest, send("/api/duplicates/remove", "{}").status)
        assertEquals(HttpStatusCode.NotFound, send("/api/duplicates/nothing-here", "{}").status)
    }
}
