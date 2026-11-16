package familyvault.core

import familyvault.core.LoopbackAddress.Refused
import familyvault.core.SortService.RowState
import org.json.JSONObject
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The optional local AI (Prompt 6): loopback addresses only, the client against a stand-in model
 * server on 127.0.0.1 ([FakeModelServer]), and the AI step in sorting: plain code decides the
 * member, two failures set a document aside, one failure never stops the queue, rules first.
 */
class LocalAiTest {

    // ---------------------------------------------------------------- addresses

    @Test
    fun `only this PC's own address is accepted`() {
        val ok = mapOf(
            "http://127.0.0.1:11434" to "http://127.0.0.1:11434",
            "127.0.0.1:8080" to "http://127.0.0.1:8080",
            "localhost:11434" to "http://127.0.0.1:11434",
            "HTTP://LocalHost:8080/" to "http://127.0.0.1:8080",
            "http://[::1]:8080" to "http://[::1]:8080",
            " http://127.5.6.7:9000/v1 " to "http://127.5.6.7:9000",
        )
        for ((text, normal) in ok) assertEquals(normal, LoopbackAddress.of(text)?.toString(), text)
        val refused = mapOf(
            "" to Refused.EMPTY,
            "http://192.168.1.20:11434" to Refused.NOT_LOOPBACK,
            "10.0.0.5:8080" to Refused.NOT_LOOPBACK,
            "http://example.com:80" to Refused.NOT_LOOPBACK,
            "http://localhost.example.com:80" to Refused.NOT_LOOPBACK,
            "http://127.0.0.1@example.com:80" to Refused.NOT_LOOPBACK,
            "http://user@127.0.0.1:80" to Refused.NOT_LOOPBACK,
            "http://0x7f.0.0.1:80" to Refused.NOT_LOOPBACK,
            "http://2130706433:80" to Refused.NOT_LOOPBACK,
            "http://127.1:80" to Refused.NOT_LOOPBACK,
            "http://127.000.0.1:80" to Refused.NOT_LOOPBACK,
            "http://0.0.0.0:80" to Refused.NOT_LOOPBACK,
            "http://[::2]:80" to Refused.NOT_LOOPBACK,
            "http://127.0.0.1%2e:80" to Refused.NOT_LOOPBACK,
            "https://127.0.0.1:8080" to Refused.NOT_HTTP,
            "ftp://127.0.0.1:21" to Refused.NOT_HTTP,
            "http://127.0.0.1" to Refused.NO_PORT,
            "http://127.0.0.1:0" to Refused.BAD_PORT,
            "127.0.0.1:70000" to Refused.BAD_PORT,
            "127.0.0.1:80a" to Refused.BAD_PORT,
            "http://127.0.0.1:8080/api/other" to Refused.HAS_PATH,
        )
        for ((text, why) in refused) {
            val (address, reason) = LoopbackAddress.parse(text)
            assertNull(address, text)
            assertEquals(why, reason, text)
        }
        assertTrue(GroupChecks.OUTSIDE.all { LoopbackAddress.of(it) == null })
    }

    @Test
    fun `the AI settings never hold an outside address and are off by default`() {
        val dir = Files.createTempDirectory("fv-ai-settings").toFile()
        try {
            val box = TestKeys.box("t", File(dir, "keys"))
            val settings = AiSettings(SealedJson(File(dir, "ai.bin"), box))
            assertFalse(settings.on)
            assertEquals(Grouper.DEFAULT_PERCENT, settings.groupPercent)
            assertNull(settings.embedFolder)
            assertFalse(settings.setOn(true), "no address yet")
            assertEquals(Refused.NOT_LOOPBACK, settings.setServer("http://192.168.1.20:11434", "llama3"))
            assertEquals("", settings.addressText)
            assertNull(settings.setServer("localhost:11434", "llama3.2:3b"))
            assertTrue(settings.setOn(true))
            assertTrue(settings.on)
            assertEquals("llama3.2:3b", settings.model)
            // The file edited by hand to point elsewhere: the step is off and no address is used.
            val raw = SealedJson(File(dir, "ai.bin"), box)
            raw.save(raw.load()!!.put("aiAddress", "http://10.0.0.5:11434"))
            assertFalse(settings.on)
            assertNull(settings.address)
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- the client

    private fun client(server: FakeModelServer, timeoutMs: Int = 5_000) = LocalModel(LoopbackAddress.of(server.address)!!, "local", timeoutMs)

    private val answer = FakeModelServer.fields("Bills/Mobile recharge", "Skyline Telecom", "02/06/2025", "Rs 299", "Meera Testwal; A. Person", "9876543210", "yes")

    @Test
    fun `the client reads the seven fields and sends a short prompt`() {
        FakeModelServer { _, _ -> FakeModelServer.Reply(200, FakeModelServer.chat(answer)) }.use { server ->
            val long = buildString {
                append("SKYLINE TELECOM\nPrepaid plan details\n")
                repeat(800) { append("Terms and general information line number ").append(it).append('\n') }
                append("Account holder: Meera Testwal IFSC HDFC0001234\n")
            }
            val a = client(server).ask(long, listOf("Bills/Mobile recharge", "Bank Statements", "Other/Unsorted"))
            assertEquals("Bills/Mobile recharge", a.category)
            assertEquals("Skyline Telecom", a.issuer)
            assertEquals("02/06/2025", a.date)
            assertEquals(listOf("Meera Testwal", "A. Person"), a.names)
            assertEquals(listOf("9876543210"), a.identifiers)
            assertEquals(true, a.personal)
            val (path, body) = server.requests.single()
            assertEquals(LocalModel.CHAT, path)
            val prompt = JSONObject(body).getJSONArray("messages").getJSONObject(0).getString("content")
            val document = prompt.substringAfter("\nDocument:\n")
            assertTrue(AiPrompt.tokensOf(document) <= AiPrompt.DOC_TOKENS, "at most ~1,500 tokens: ${AiPrompt.tokensOf(document)}")
            assertTrue(document.startsWith("SKYLINE TELECOM"), "the start of page 1")
            assertTrue(document.contains("HDFC0001234"), "the line with the IFSC code")
            assertTrue(prompt.contains("- Bank Statements") && !prompt.contains("- Other/Unsorted"), "the heads, not Unsorted")
        }
    }

    @Test
    fun `chunked answers and Ollama's own answer shape are read too`() {
        FakeModelServer { _, _ -> FakeModelServer.Reply(200, FakeModelServer.chat(answer), chunked = true) }.use { server ->
            assertEquals("Skyline Telecom", client(server).ask("Recharge", listOf("Bills/Mobile recharge")).issuer)
        }
        val ollama = JSONObject().put("message", JSONObject().put("role", "assistant").put("content", answer)).toString()
        FakeModelServer { _, _ -> FakeModelServer.Reply(200, ollama) }.use { server ->
            assertEquals("Skyline Telecom", client(server).ask("Recharge", listOf("Bills/Mobile recharge")).issuer)
        }
    }

    @Test
    fun `every kind of failure is a short code, never the server's words`() {
        fun failure(reply: FakeModelServer.Reply, timeoutMs: Int = 5_000): String =
            FakeModelServer { _, _ -> reply }.use { server ->
                assertFailsWith<LocalHttp.Failed> { client(server, timeoutMs).ask("Some text", listOf("Bank Statements")) }.code
            }
        assertEquals("HTTP_500", failure(FakeModelServer.Reply(500, "{\"error\":\"secret path C:\\\\x\"}")))
        assertEquals(LocalModel.NOT_JSON, failure(FakeModelServer.Reply(200, "<html>not json</html>")))
        assertEquals(LocalModel.EMPTY, failure(FakeModelServer.Reply(200, FakeModelServer.chat(""))))
        assertEquals(LocalModel.NO_FIELDS, failure(FakeModelServer.Reply(200, FakeModelServer.chat("I am not sure what this is."))))
        assertEquals(LocalHttp.BROKEN, failure(FakeModelServer.Reply(200, "", hangUp = true)))
        assertEquals(LocalHttp.NO_ANSWER, failure(FakeModelServer.Reply(200, FakeModelServer.chat(answer), delayMs = 3_000), timeoutMs = 500))
        // Nothing listening there.
        val port = ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { it.localPort }
        val e = assertFailsWith<LocalHttp.Failed> { LocalModel(LoopbackAddress.of("127.0.0.1:$port")!!, "").ask("x", emptyList()) }
        assertEquals(LocalHttp.NOT_RUNNING, e.code)
        assertEquals(LocalHttp.NOT_RUNNING, LocalModel(LoopbackAddress.of("127.0.0.1:$port")!!, "").check())
    }

    @Test
    fun `check says whether a model server answers`() {
        FakeModelServer(GroupSamples::aiReply).use { server ->
            assertEquals("", client(server).check())
            assertEquals(LocalModel.MODELS, server.requests.single().first)
        }
        FakeModelServer { _, _ -> FakeModelServer.Reply(404, "{}") }.use { server -> assertEquals("HTTP_404", client(server).check()) }
    }

    // ---------------------------------------------------------------- the AI step in sorting

    private fun GroupEnv.turnOn(server: FakeModelServer) {
        assertNull(service.ai.setServer(server.address, "local"))
        assertTrue(service.ai.setOn(true))
    }

    @Test
    fun `the AI step files a waiting document, and code decides the member`() = GroupEnv("ai-step").use { env ->
        FakeModelServer(GroupSamples::aiReply).use { server ->
            env.turnOn(server)
            val repair = env.sort(GroupSamples.AI_REPAIR)
            val stranger = env.sort(GroupSamples.AI_STRANGER)
            assertEquals(Classifier.Settled.WAITING, env.result(repair)!!.settled)
            val run = env.service.askAi()
            assertEquals("", run.refused)
            assertEquals(2, run.asked)
            assertEquals(1, run.filed)
            val r = env.result(repair)!!
            assertEquals(Classifier.Settled.GEMMA, r.settled)
            assertEquals(listOf(env.a), r.memberIds)
            assertEquals(GroupSamples.AI_HEAD, r.category)
            assertEquals("2025-06-05", r.date)
            assertTrue(r.rule.startsWith(SortService.AI_RULE))
            assertEquals(RowState.READY, env.row(repair)!!.state)
            assertEquals(1, env.service.counts().byAi)
            // The model named a head and a date, but nobody in the family: not filed.
            val s = env.result(stranger)!!
            assertFalse(s.filed)
            assertTrue(s.memberIds.isEmpty())
            assertEquals(RowState.CHECK, env.row(stranger)!!.state)
            // Not sent again: the rules tried once more leave the AI's answer, and the next step has nothing to ask.
            env.service.reclassify()
            assertTrue(env.result(stranger)!!.rule.startsWith(SortService.AI_RULE))
            val asked = server.requests.size
            assertEquals(0, env.service.askAi().asked)
            assertEquals(asked, server.requests.size)
        }
    }

    @Test
    fun `a number the model finds is matched by code to the member`() = GroupEnv("ai-number").use { env ->
        val reply = FakeModelServer.fields("Bank Statements", "North River Bank", "30/04/2025", "9400", "none", SortSamples.ACCOUNT_A, "yes")
        FakeModelServer { _, _ -> FakeModelServer.Reply(200, FakeModelServer.chat(reply)) }.use { server ->
            env.turnOn(server)
            val paper = env.sort("passbook-page", "NORTH RIVER BANK", "Passbook page", "Closing balance Rs 9,400.00")
            env.service.askAi()
            val r = env.result(paper)!!
            assertEquals(Classifier.Settled.GEMMA, r.settled)
            assertEquals(listOf(env.a), r.memberIds)
            assertEquals("identifier", r.memberBy)
        }
    }

    @Test
    fun `two failures set a document aside and the queue goes on`() = GroupEnv("ai-fail").use { env ->
        FakeModelServer(GroupSamples::aiReply).use { server ->
            env.turnOn(server)
            val garbled = env.sort(GroupSamples.AI_GARBLED)
            val repair = env.sort(GroupSamples.AI_REPAIR)
            val run = env.service.askAi()
            assertEquals("", run.refused)
            assertEquals(1, run.gaveUp)
            assertEquals(1, run.filed, "the document after the failing one was still read")
            assertEquals(AiFailures.MAX_FAILS, server.requests.count { it.second.contains("XQZT") })
            val g = env.result(garbled)!!
            assertEquals(Classifier.Settled.CHECK, g.settled)
            assertTrue(SortService.AI_FAILED in g.negatives)
            assertEquals("AI_FAILED", env.row(garbled)!!.check)
            assertEquals(Classifier.Settled.GEMMA, env.result(repair)!!.settled)
            assertEquals("HTTP_500", env.service.aiProblem)
            // Set aside, it is not asked again.
            val before = server.requests.size
            env.service.askAi()
            assertEquals(before, server.requests.size)
        }
    }

    @Test
    fun `one failure is tried again in the same step`() = GroupEnv("ai-flaky").use { env ->
        var calls = 0
        FakeModelServer { path, body ->
            if (body.contains("kitchen wiring") && calls++ == 0) FakeModelServer.Reply(503, "{}") else GroupSamples.aiReply(path, body)
        }.use { server ->
            env.turnOn(server)
            val repair = env.sort(GroupSamples.AI_REPAIR)
            val run = env.service.askAi()
            assertEquals(0, run.gaveUp)
            assertEquals(1, run.filed)
            assertEquals(2, server.requests.size)
            assertEquals(Classifier.Settled.GEMMA, env.result(repair)!!.settled)
        }
    }

    @Test
    fun `a server that is not running stops the step and nothing is set aside`() = GroupEnv("ai-down").use { env ->
        val port = ServerSocket(0, 1, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).use { it.localPort }
        assertNull(env.service.ai.setServer("127.0.0.1:$port", ""))
        assertTrue(env.service.ai.setOn(true))
        val files = listOf(GroupSamples.AI_REPAIR, GroupSamples.AI_GARBLED).map { env.sort(it) }
        val run = env.service.askAi()
        assertEquals(LocalHttp.NOT_RUNNING, run.refused)
        for (f in files) {
            val r = env.result(f)!!
            assertEquals(Classifier.Settled.WAITING, r.settled)
            assertFalse(SortService.AI_FAILED in r.negatives)
        }
    }

    @Test
    fun `the AI step is off by default and asks nothing`() = GroupEnv("ai-off").use { env ->
        FakeModelServer(GroupSamples::aiReply).use { server ->
            val repair = env.sort(GroupSamples.AI_REPAIR)
            assertEquals(SortService.AI_OFF, env.service.askAi().refused)
            assertEquals(SortService.AI_OFF, env.service.startStep(SortService.Step.AI))
            assertTrue(server.requests.isEmpty())
            assertEquals(Classifier.Settled.WAITING, env.result(repair)!!.settled)
        }
    }

    @Test
    fun `when people change, waiting files are tried with the rules first`() = GroupEnv("ai-rules-first").use { env ->
        FakeModelServer(GroupSamples::aiReply).use { server ->
            env.turnOn(server)
            val statement = env.sort(
                "kavya-statement", "NORTH RIVER BANK", "Statement of account", "Account holder: Kavya Testwal",
                "Statement date: 31/05/2025", "Opening balance Rs 1,000.00 Closing balance Rs 1,500.00"
            )
            assertEquals(Classifier.Settled.WAITING, env.result(statement)!!.settled)
            assertTrue(env.service.addMember("Kavya Testwal", emptyList()))
            val r = env.result(statement)!!
            assertEquals(Classifier.Settled.RULES, r.settled)
            assertEquals("Bank Statements", r.category)
            env.service.askAi()
            assertTrue(server.requests.isEmpty(), "settled by the rules, never sent to the AI")
        }
    }

    @Test
    fun `find and sort runs the AI step after reading, then groups`() = GroupEnv("ai-run").use { env ->
        FakeModelServer(GroupSamples::aiReply).use { server ->
            env.turnOn(server)
            val repair = GroupSamples.AI_REPAIR.write(env.docs)
            GroupSamples.BAKERY.forEach { it.write(env.docs) }
            assertEquals(SortService.Phase.DONE, env.service.findReadSort())
            assertEquals(Classifier.Settled.GEMMA, env.result(repair)!!.settled)
            assertNotNull(env.service.lastAi)
            // The bakery receipts were asked about too (no head, no member), then grouped.
            assertEquals(1, env.groupsByName().size)
            assertEquals(3, env.groupsByName().values.single().size)
        }
    }
}
