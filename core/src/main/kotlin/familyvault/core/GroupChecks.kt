package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics checks for grouping and the optional AI step (Prompt 6). Made-up documents
 * ([GroupSamples]) are grouped in a temporary folder with keys of its own, with key words alone
 * and with a tiny ONNX model made in memory; outside addresses are offered to the AI settings;
 * and the AI step runs against a stand-in model server on 127.0.0.1. Everything is removed
 * after. The lines show counts only: never a name, a path or text (rule 5).
 */
object GroupChecks {

    class Run(
        /** Documents placed right by key words (group, Unsorted, never grouped), of those checked. */
        val wordsRight: Int,
        val wordsExpected: Int,
        /** Of 2: the travel papers apart without the model, together with it. */
        val modelRight: Int,
        /** Outside addresses refused by the AI settings, of those offered. */
        val outsideRefused: Int,
        val outsideTotal: Int,
        /** Of 3: filed with the member found by code; a failing document set aside after 2 tries; a stranger not filed. */
        val aiRight: Int,
        val aiExpected: Int
    )

    /** Addresses that are not this PC, or not plainly written: every one must be refused. */
    val OUTSIDE = listOf(
        "http://192.168.1.20:11434", "http://10.0.0.5:8080", "http://example.com:11434", "https://127.0.0.1:8080",
        "http://127.0.0.1@example.com:80", "http://0x7f.0.0.1:8080", "http://2130706433:8080", "http://[::2]:8080",
        "http://0.0.0.0:8080", "http://localhost.example.com:8080", "http://127.1:8080"
    )

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-group").toFile()
        val services = mutableListOf<Pair<SortService, File>>()
        fun service(name: String): SortService {
            val dir = File(root, name)
            val ringFile = File(dir, "app/keys/keyring.json")
            val keys = File(dir, "app/keys/dpapi")
            val s = SortService(
                File(dir, "app"), KeyRing(ringFile) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                makeReader = { error("the samples are handed in as text") }, holdingRootFor = { File(dir, "Holding") }
            )
            services += s to ringFile
            return s
        }
        fun write(s: SortService, docs: List<GroupSamples.Doc>, dir: File): Map<String, String> =
            docs.associate { d -> d.name to d.write(dir).also { s.sortText(it, d.text) }.path }
        try {
            // 1. Key words alone.
            val words = service("words")
            val w = write(words, GroupSamples.WORDS_ONLY, File(root, "words/docs"))
            words.grouping.run()
            val (views, unsorted) = words.grouping.views()
            fun together(docs: List<GroupSamples.Doc>): Int {
                val paths = docs.map { w.getValue(it.name) }.toSet()
                return if (views.any { it.docs.toSet() == paths }) docs.size else 0
            }
            val wordsRight = together(GroupSamples.BAKERY) + together(GroupSamples.YOGA) +
                (if (w.getValue(GroupSamples.LONE.name) in unsorted) 1 else 0) +
                (if (views.none { w.getValue(GroupSamples.ADVERT.name) in it.docs }) 1 else 0)
            val wordsExpected = GroupSamples.BAKERY.size + GroupSamples.YOGA.size + 2

            // 2. With the embedding model (ONNX Runtime really runs here, also in the installed app).
            val model = service("model")
            write(model, GroupSamples.TRAVEL, File(root, "model/docs"))
            model.grouping.run()
            val apart = model.grouping.views().first.isEmpty()
            val folder = File(root, "model/onnx").apply {
                mkdirs()
                File(this, EmbedModel.MODEL_FILE).writeBytes(TinyModel.bytes())
                File(this, EmbedModel.VOCAB_FILE).writeText(TinyModel.vocab.joinToString("\n"))
            }
            model.ai.setEmbedFolder(folder)
            val withModel = model.grouping.run()
            val joined = withModel.byModel == 2 && model.grouping.views().first.singleOrNull()?.docs?.size == 2
            val modelRight = (if (apart) 1 else 0) + (if (joined) 1 else 0)

            // 3. The AI step refuses every address that is not this PC.
            val ai = service("ai")
            val refused = OUTSIDE.count { ai.ai.setServer(it, "local") != null } +
                (if (!ai.ai.setOn(true)) 0 else -1)

            // 4. The AI step against a stand-in server on 127.0.0.1.
            SortSamples.addMembers(ai)
            var aiRight = 0
            FakeModelServer(GroupSamples::aiReply).use { server ->
                check(ai.ai.setServer(server.address, "local") == null && ai.ai.setOn(true)) { "AI settings not saved" }
                val a = write(ai, listOf(GroupSamples.AI_GARBLED, GroupSamples.AI_REPAIR, GroupSamples.AI_STRANGER), File(root, "ai/docs"))
                ai.askAi()
                val results = ai.plan().associateBy { it.path }
                val repair = results[a.getValue(GroupSamples.AI_REPAIR.name)]?.result
                if (repair?.settled == Classifier.Settled.GEMMA && repair.memberIds.isNotEmpty()) aiRight++
                val garbled = results[a.getValue(GroupSamples.AI_GARBLED.name)]?.result
                val tries = server.requests.count { it.second.contains("XQZT") }
                if (garbled?.negatives?.contains(SortService.AI_FAILED) == true && tries == AiFailures.MAX_FAILS) aiRight++
                if (results[a.getValue(GroupSamples.AI_STRANGER.name)]?.result?.filed == false) aiRight++
            }
            return Run(wordsRight, wordsExpected, modelRight, refused, OUTSIDE.size, aiRight, 3)
        } finally {
            for ((s, ring) in services) {
                runCatching { s.close() }
                KeyRing.forget(ring)
            }
            root.deleteRecursively()
        }
    }

    /** The grouping and AI lines of Diagnostics. Run once for all of them, when the first line runs. */
    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("groupWords") { it.wordsRight to it.wordsExpected },
            line("groupModel") { it.modelRight to 2 },
            line("aiLoopbackOnly") { it.outsideRefused to it.outsideTotal },
            line("aiFakeServer") { it.aiRight to it.aiExpected }
        )
    }
}
