package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for watch folders (Prompt 8). Made-up text documents in a temporary folder
 * with keys of its own; text recognition is not needed. Counts only (rule 5):
 * - watchAdded: two new documents in watched folders are read and planned by one look (2 of 2);
 * - watchNotApplied: in a watched folder without "Apply automatically", nothing is copied (0);
 * - watchAutoApply: in a folder with it, the new document is copied and its original stays,
 *   even with Move mode on (2 of 2);
 * - watchSettling: a file still being written is not copied by "Apply automatically" (0).
 */
object WatchChecks {

    class Run(val added: Int, val copiedManual: Int, val autoApplied: Int, val copiedFresh: Int, val notes: List<String> = emptyList())

    /** No text recognition: the samples are plain text. */
    object NoOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-watch").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(NoOcr)) }, holdingRootFor = { File(root, "Holding") }
        )
        try {
            val inbox = File(root, "inbox").apply { mkdirs() }
            val scans = File(root, "scanner").apply { mkdirs() }
            val destination = File(root, "Sorted").apply { mkdirs() }
            SortSamples.addMembers(service)
            check(
                service.settings.addScanFolder(inbox) == null && service.settings.addScanFolder(scans) == null &&
                    service.settings.setDestination(destination) == null && service.settings.setMode(SortSettings.Mode.MOVE)
            ) { "folders not saved" }
            check(service.watch.settings.set(inbox.path, watched = true, autoApply = false) && service.watch.settings.set(scans.path, watched = true, autoApply = true)) { "not saved" }

            val old = System.currentTimeMillis() - 60_000
            val bank = SortSamples.FILED.first { it.name == "bank" }.write(inbox).apply { setLastModified(old) }
            val power = SortSamples.FILED.first { it.name == "power" }.write(scans).apply { setLastModified(old) }
            val sha = sha256Of(power)
            // The first look notes the files; the second takes those that have not changed.
            service.watch.look()
            val fresh = SortSamples.FILED.first { it.name == "water" }.write(scans)
            service.watch.look()
            val notes = mutableListOf<String>()
            val rows = service.plan().associateBy { it.path }
            val added = listOf(bank, power).count { rows[it.path] != null }
            if (added < 2) notes += "added:${rows.keys.size}:${service.phase}"
            fun copiesOf(f: File) = destination.walkTopDown().count { it.isFile && it.name.endsWith(".txt") && runCatching { sha256Of(it) == sha256Of(f) }.getOrDefault(false) }
            val manual = copiesOf(bank)
            val auto = listOf(copiesOf(power) == 1, power.isFile && sha256Of(power) == sha).count { it }
            if (auto < 2) notes += "auto:${rows[power.path]?.state}:${service.watch.status.lastApplied}"
            val freshCopies = if (fresh.isFile) copiesOf(fresh) else 0
            return Run(added, manual, auto, freshCopies, notes)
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
            line("watchAdded") { it.added to 2 },
            line("watchNotApplied") { it.copiedManual to 0 },
            line("watchAutoApply") { it.autoApplied to 2 },
            line("watchSettling") { it.copiedFresh to 0 }
        )
    }
}
