package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for rename templates (Prompt 8), on made-up documents in a temporary folder
 * with keys of its own. Counts only (rule 5):
 * - renamePattern: under a pattern, and back under the standard one, the planned names are the
 *   ones expected (2 of 2);
 * - renameNoNumbers: names holding 6 or more digits in a row, from a file named with an account
 *   number, or a pattern that types one (should be none);
 * - renameKeepsCopied: a file copied before the pattern changed keeps its copy's name (1 of 1).
 */
object RenameChecks {

    class Run(val pattern: Int, val numbers: Int, val kept: Int, val notes: List<String> = emptyList())

    private val LONG_NUMBER = Regex("\\d{6,}")

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-rename").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { error("the samples are handed in as text") }, holdingRootFor = { File(root, "Holding") }
        )
        try {
            val notes = mutableListOf<String>()
            val docs = File(root, "docs").apply { mkdirs() }
            val destination = File(root, "Sorted").apply { mkdirs() }
            SortSamples.addMembers(service)
            check(service.settings.addScanFolder(docs) == null && service.settings.setDestination(destination) == null) { "folders not saved" }
            val power = SortSamples.FILED.first { it.name == "power" }
            val bank = SortSamples.FILED.first { it.name == "bank" }
            val lab = SortSamples.FILED.first { it.name == "lab" }
            // A file named with an account number (made up).
            val bankFile = File(docs, "statement ${SortSamples.ACCOUNT_A}.txt").apply { writeText(bank.text) }
            for ((file, text) in listOf(power.write(docs) to power.text, bankFile to bank.text, lab.write(docs) to lab.text)) service.sortText(file, text)

            // One file copied before the pattern changes.
            val labPath = File(docs, "lab.txt").path
            service.apply(setOf(labPath))
            val copiedName = service.plan().firstOrNull { it.path == labPath }?.to?.let { File(it).name }

            fun names() = service.plan().filter { it.state == SortService.RowState.READY }.associate { it.path to File(it.to.orEmpty()).name }
            val standard = names()
            check(service.settings.setNamePattern("{year} {head} {sender} {name}")) { "pattern not saved" }
            val custom = names()
            val year = service.plan().first { it.path == bankFile.path }.result?.date?.take(4).orEmpty()
            val customOk = custom[bankFile.path]?.let { it.startsWith("$year Bank-Statements") && it.contains("statement") } == true
            val refused = !service.settings.setNamePattern("acct ${SortSamples.ACCOUNT_A} {date}")
            check(service.settings.setNamePattern("")) { "pattern not saved" }
            val back = names() == standard
            if (!customOk || !back) notes += "pattern:${custom[bankFile.path]}:$back"

            val numbers = (standard.values + custom.values).count { LONG_NUMBER.containsMatchIn(it) } + if (refused) 0 else 1
            val keptNow = service.plan().firstOrNull { it.path == labPath }?.to?.let { File(it).name }
            val kept = if (copiedName != null && copiedName == keptNow && File(destination.walkTopDown().first { it.name == copiedName }.path).isFile) 1 else 0
            if (kept == 0) notes += "kept:$copiedName:$keptNow"
            return Run(listOf(customOk, back).count { it }, numbers, kept, notes)
        } finally {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("renamePattern") { it.pattern to 2 },
            line("renameNoNumbers") { it.numbers to 0 },
            line("renameKeepsCopied") { it.kept to 1 }
        )
    }
}
