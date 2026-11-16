package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import familyvault.core.DocumentReader
import familyvault.core.DpapiBox
import familyvault.core.EmbedModel
import familyvault.core.FakeModelServer
import familyvault.core.GroupSamples
import familyvault.core.KeyRing
import familyvault.core.Ocr
import familyvault.core.OcrEngine
import familyvault.core.OcrText
import familyvault.core.SaveJob
import familyvault.core.SortSamples
import familyvault.core.SortService
import familyvault.core.TinyModel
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
import kotlinx.serialization.json.Json
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * The grouping and AI routes (Prompt 6), driven as the screens drive them. Made-up documents in
 * a temporary folder; the model server is a stand-in on 127.0.0.1.
 */
class GroupApiTest {
    private val port = 41_237
    private val ownHost = "127.0.0.1:$port"
    private val token = SessionToken.create()
    private val cookie = "fv_session_$port=${token.reveal()}"
    private val json = Json { ignoreUnknownKeys = true }

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private class World {
        val root: File = Files.createTempDirectory("fv-group-api").toRealPath().toFile()
        val docs = File(root, "docs").apply { mkdirs() }
        val dest = File(root, "Sorted").apply { mkdirs() }
        var nextPick: File? = null
        lateinit var sorting: SortService
    }

    private fun groupApp(block: suspend ApplicationTestBuilder.(World) -> Unit) = testApplication {
        val world = World()
        val paths = AppPaths(world.root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
        val ctx = ServerContext(
            paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") },
            pickFolder = { world.nextPick },
            makeSorting = { app ->
                val keys = File(app.dataDir, "keys/dpapi")
                SortService(
                    app.dataDir, KeyRing(KeyRing.fileFor(app)) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                    makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { File(world.root, "Holding") },
                ).also { world.sorting = it }
            },
        )
        application { familyVaultModule(ctx) }
        try {
            ctx.sorting.settings.addScanFolder(world.docs)
            ctx.sorting.settings.setDestination(world.dest)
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

    private suspend fun ApplicationTestBuilder.ok(path: String, body: String = "{}"): OkDto {
        val r = send(path, body)
        assertEquals(HttpStatusCode.OK, r.status, path)
        return json.decodeFromString(r.bodyAsText())
    }

    private suspend fun ApplicationTestBuilder.groups(): GroupsDto = json.decodeFromString(read("/api/groups"))

    private suspend fun ApplicationTestBuilder.ai(): AiDto = json.decodeFromString(read("/api/ai"))

    private suspend fun ApplicationTestBuilder.waitUntilIdle(world: World) {
        repeat(600) {
            if (!world.sorting.isFinding) return
            delay(50)
        }
        error("still running")
    }

    @Test
    fun `the AI routes accept only this PC's address and run the step`() = groupApp { world ->
        assertFalse(ai().on)
        assertEquals("NOT_LOOPBACK", ok("/api/ai/server", """{"address":"http://192.168.1.20:11434","model":"x"}""").reason)
        assertEquals("NO_ADDRESS", ok("/api/ai/on", """{"on":true}""").reason)
        assertEquals("AI_OFF", ok("/api/ai/run").reason)
        assertEquals(HttpStatusCode.BadRequest, send("/api/ai/server", """{"nope":1}""").status)
        FakeModelServer(GroupSamples::aiReply).use { server ->
            assertTrue(ok("/api/ai/server", """{"address":"localhost:${server.port}","model":"llama3"}""").ok)
            assertTrue(ok("/api/ai/on", """{"on":true}""").ok)
            val state = ai()
            assertTrue(state.on)
            assertEquals("http://127.0.0.1:${server.port}", state.address)
            assertTrue(ok("/api/ai/check").ok)
            SortSamples.addMembers(world.sorting)
            GroupSamples.AI_REPAIR.write(world.docs).also { world.sorting.sortText(it, GroupSamples.AI_REPAIR.text) }
            assertTrue(ok("/api/ai/run").ok)
            waitUntilIdle(world)
            val after = ai()
            assertEquals(1, after.last?.filed)
            assertEquals(1, json.decodeFromString<StatusDto>(read("/api/sort/status")).counts.byAi)
        }
    }

    @Test
    fun `the group routes group, rename, split and move`() = groupApp { world ->
        SortSamples.addMembers(world.sorting)
        val files = GroupSamples.WORDS_ONLY.associate { d -> d.name to d.write(world.docs).also { world.sorting.sortText(it, d.text) } }
        assertTrue(ok("/api/groups/run").ok)
        waitUntilIdle(world)
        var g = groups()
        assertEquals(2, g.groups.size)
        assertEquals(1, g.unsortedTotal)
        assertEquals(70, g.percent)
        assertEquals(2, g.last?.groups)
        val bakery = g.groups.single { it.files.size == 3 }
        assertTrue(bakery.folder.startsWith("Other/"))

        // The plan lists the grouped files as ready for Other/<group>.
        val plan = json.decodeFromString<PlanDto>(read("/api/sort/plan?state=READY"))
        assertEquals(5, plan.total)
        assertTrue(plan.rows.all { it.group != null && it.confidence == "GROUP" })

        assertTrue(ok("/api/groups/rename", """{"id":"${bakery.id}","name":"Bread and cakes"}""").ok)
        val july = files.getValue("bakery-july").path.replace("\\", "\\\\")
        assertTrue(ok("/api/groups/split", """{"id":"${bakery.id}","paths":["$july"]}""").ok)
        g = groups()
        assertEquals(2, g.groups.single { it.name == "Bread and cakes" }.files.size)
        assertEquals(2, g.unsortedTotal)

        val member = world.sorting.members.active().first().id
        val moved = ok("/api/groups/move", """{"id":"${bakery.id}","memberId":"$member","head":"Home (shared)/Warranties & Receipts/Other","addRule":true}""")
        assertEquals("OK_RULE_SAVED", moved.reason)
        assertTrue(groups().groups.none { it.id == bakery.id })

        assertTrue(ok("/api/groups/percent", """{"percent":85}""").ok)
        assertEquals(85, groups().percent)
    }

    @Test
    fun `the model folder is chosen on the PC and checked`() = groupApp { world ->
        world.nextPick = File(world.root, "empty").apply { mkdirs() }
        assertEquals("NO_MODEL", ok("/api/groups/model/pick").reason)
        assertFalse(groups().model.chosen)
        world.nextPick = File(world.root, "model").apply {
            mkdirs()
            File(this, EmbedModel.MODEL_FILE).writeBytes(TinyModel.bytes())
            File(this, EmbedModel.VOCAB_FILE).writeText(TinyModel.vocab.joinToString("\n"))
        }
        assertTrue(ok("/api/groups/model/pick").ok)
        val model = groups().model
        assertTrue(model.chosen)
        assertEquals("", model.refused)
        assertTrue(ok("/api/groups/model/remove").ok)
        assertFalse(groups().model.chosen)
        // The page cannot send a folder of its own.
        assertEquals(HttpStatusCode.BadRequest, send("/api/groups/percent", """{"folder":"C:\\\\x"}""").status)
    }

    @Test
    fun `the group routes need the session token`() = groupApp {
        val r = client.get("/api/groups") { header(HttpHeaders.Host, ownHost) }
        assertEquals(HttpStatusCode.Unauthorized, r.status)
        val p = client.post("/api/ai/server") {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://$ownHost")
            contentType(ContentType.Application.Json)
            setBody("""{"address":"127.0.0.1:1"}""")
        }
        assertEquals(HttpStatusCode.Unauthorized, p.status)
    }
}
