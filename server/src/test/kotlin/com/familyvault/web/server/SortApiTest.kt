package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import familyvault.core.DocumentReader
import familyvault.core.DpapiBox
import familyvault.core.KeyRing
import familyvault.core.Ocr
import familyvault.core.OcrEngine
import familyvault.core.OcrText
import familyvault.core.SaveJob
import familyvault.core.SortSamples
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
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The sorting routes (Prompt 4), driven as the screens will drive them: select folders, add a
 * member, find and sort, look at the plan, Apply, Undo, correct a file. Made-up documents in a
 * temporary folder; the "Select folder" dialog is a stand-in that hands over the next folder.
 */
class SortApiTest {
    private val port = 41_235
    private val ownHost = "127.0.0.1:$port"
    private val token = SessionToken.create()
    private val cookie = "fv_session_$port=${token.reveal()}"
    private val json = Json { ignoreUnknownKeys = true }

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private class World {
        val root: File = Files.createTempDirectory("fv-sort-api").toFile()
        val docs = File(root, "docs").apply { mkdirs() }
        val dest = File(root, "Sorted").apply { mkdirs() }
        /** What the stand-in dialog hands over next; null is "Cancel". */
        var nextPick: File? = null
        var dialogsShown = 0
    }

    private fun sortApp(block: suspend ApplicationTestBuilder.(World) -> Unit) = testApplication {
        val world = World()
        val paths = AppPaths(world.root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
        val ctx = ServerContext(
            paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") },
            pickFolder = { world.dialogsShown++; world.nextPick },
            makeSorting = { app ->
                val keys = File(app.dataDir, "keys/dpapi")
                SortService(
                    app.dataDir, KeyRing(KeyRing.fileFor(app)) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                    makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { File(world.root, "Holding") },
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

    private suspend fun ApplicationTestBuilder.status(): StatusDto = json.decodeFromString(read("/api/sort/status"))

    private suspend fun ApplicationTestBuilder.plan(state: String): PlanDto = json.decodeFromString(read("/api/sort/plan?state=$state"))

    private suspend fun ApplicationTestBuilder.waitFor(what: String, done: (StatusDto) -> Boolean): StatusDto {
        repeat(600) {
            val s = status()
            if (done(s)) return s
            delay(100)
        }
        error("timed out waiting for $what")
    }

    @Test
    fun `select folders, sort, apply, undo and correct through the routes`() = sortApp { world ->
        // Nothing is assumed: no folder, no destination, no template, Copy mode.
        val first: SetupDto = json.decodeFromString(read("/api/sort/setup"))
        assertEquals(emptyList(), first.scanFolders)
        assertNull(first.destination)
        assertEquals("", first.template)
        assertEquals("COPY", first.mode)
        assertTrue(first.canPick)
        assertEquals("NO_FOLDER", ok("/api/sort/start", "{}").reason, "greyed out until a folder is selected")

        // "Select folder": the dialog on the PC decides, never the page.
        assertEquals("CANCELLED", ok("/api/sort/pick", """{"kind":"scan"}""").reason)
        world.nextPick = world.docs
        assertTrue(ok("/api/sort/pick", """{"kind":"scan"}""").ok)
        world.nextPick = world.dest
        assertTrue(ok("/api/sort/pick", """{"kind":"destination"}""").ok)
        val smuggled = send("/api/sort/pick", """{"kind":"scan","path":${json.encodeToString(world.root.path)}}""")
        assertEquals(HttpStatusCode.BadRequest, smuggled.status, "a folder sent by the page is refused")
        assertEquals(3, world.dialogsShown)
        val setup: SetupDto = json.decodeFromString(read("/api/sort/setup"))
        assertEquals(listOf(world.docs.absolutePath), setup.scanFolders)
        assertEquals(world.dest.absolutePath, setup.destination)

        assertTrue(ok("/api/sort/template", """{"id":"family"}""").ok)
        assertTrue(ok("/api/sort/member/add", """{"name":"${SortSamples.MEMBER_A}","spellings":["${SortSamples.MEMBER_A_HINDI}"]}""").ok)
        val memberId = json.decodeFromString<ListsDto>(read("/api/sort/lists")).members.single().id
        assertTrue(ok("/api/sort/member/number/add", """{"id":"$memberId","type":"ACCOUNT","value":"${SortSamples.ACCOUNT_A}"}""").ok)
        val listsBody = read("/api/sort/lists")
        val lists: ListsDto = json.decodeFromString(listsBody)
        assertEquals(listOf(NumberDto("ACCOUNT", "0300")), lists.members.single().numbers)
        assertFalse(listsBody.contains(SortSamples.ACCOUNT_A), "only the last 4 of a number ever come back")
        assertTrue(lists.heads.any { it.label == "Bank Statements" } && lists.heads.any { it.label == "Other/Unsorted" && it.fixed })
        assertTrue(ok("/api/sort/head/add", """{"name":"Pets","shared":false}""").ok)
        assertFalse(ok("/api/sort/head/add", """{"name":"Pets","shared":false}""").ok)

        // Find and sort: three papers that belong to the member, one advert, one for the owner to place.
        val mine = SortSamples.FILED.filter { it.name in setOf("bank", "lab", "rx") }
        for (s in mine + SortSamples.NOT_FILED.first() + SortSamples.BY_HAND.first()) s.write(world.docs)
        assertTrue(ok("/api/sort/start", "{}").ok)
        val sorted = waitFor("the run") { it.phase == "DONE" && !it.running }
        assertEquals(5, sorted.found)
        assertEquals(CountsDto(byRules = 3, byAi = 0, byOwner = 0, waiting = 2, ready = 3, done = 0, notDocuments = 0), sorted.counts)
        val statusBody = read("/api/sort/status")
        assertFalse(statusBody.contains("docs") || statusBody.contains("Testwal") || statusBody.contains(":\\"), "counts only: $statusBody")

        val ready = plan("READY")
        assertEquals(3, ready.total)
        val bank = ready.rows.first { it.name == "bank.txt" }
        assertEquals("Bank Statements", bank.head)
        assertEquals(listOf(SortSamples.MEMBER_A), bank.members)
        assertEquals("HIGH", bank.confidence)
        assertEquals("EXACT:statement of account", bank.rule)
        assertTrue(bank.to!!.startsWith(world.dest.path))
        val check = plan("CHECK")
        assertEquals(setOf("ADVERT", "NO_HEAD"), check.rows.map { it.check }.toSet())
        assertEquals(0, world.dest.walkTopDown().count { it.isFile }, "a plan alone copies nothing")

        // Apply, only after the owner asks.
        assertTrue(ok("/api/sort/apply", "{}").ok)
        val applied = waitFor("apply") { !it.applying && it.lastApplied != null }
        assertEquals(AppliedDto("", copied = 3, moved = 0, failed = 0, keptInPlace = 0), applied.lastApplied)
        assertEquals(3, world.dest.walkTopDown().count { it.isFile })
        assertEquals(3, applied.counts.done)
        assertEquals("COPY", applied.lastRun?.mode)

        val undone: UndoneDto = json.decodeFromString(send("/api/sort/undo", "{}").bodyAsText())
        assertEquals(UndoneDto("", copiesRemoved = 3, originalsRestored = 0, leftInPlace = 0), undone)
        assertEquals(0, world.dest.walkTopDown().count { it.isFile })
        assertEquals(5, world.docs.listFiles()!!.size, "every original is where it was")
        assertNull(status().lastRun)

        // The owner places the club card by hand.
        val card = check.rows.first { it.check == "NO_HEAD" }
        val hint: HintDto = json.decodeFromString(send("/api/sort/hint", """{"path":${json.encodeToString(card.path)}}""").bodyAsText())
        assertEquals("RIVERSIDE SPORTS CLUB", hint.issuer)
        val corrected = ok("/api/sort/correct", """{"path":${json.encodeToString(card.path)},"memberId":"$memberId","head":"Identity/Other ID"}""")
        assertEquals("OK", corrected.reason)
        assertEquals(1, status().counts.byOwner)
        assertEquals(4, plan("READY").total)
    }

    @Test
    fun `sorting routes need the app's own page and token`() = sortApp { _ ->
        val noToken = client.post("/api/sort/start") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://$ownHost")
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Unauthorized, noToken.status)
        val otherSite = client.post("/api/sort/apply") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "https://attacker.example")
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody("{}")
        }
        assertEquals(HttpStatusCode.Forbidden, otherSite.status)
        assertEquals(HttpStatusCode.BadRequest, send("/api/sort/mode", "not json").status)
        assertEquals("UNKNOWN", ok("/api/sort/mode", """{"mode":"SHRED"}""").reason)
        assertTrue(ok("/api/sort/mode", """{"mode":"MOVE"}""").ok)
        assertEquals("MOVE", json.decodeFromString<SetupDto>(read("/api/sort/setup")).mode)
        assertEquals(HttpStatusCode.NotFound, send("/api/sort/nothing-here", "{}").status)
    }
}
