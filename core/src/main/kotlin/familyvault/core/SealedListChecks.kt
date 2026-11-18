package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import org.apache.pdfbox.Loader
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics "listsSealed" (Prompt 9): the reading job's lists and the unlocked copies' index
 * hold paths, so each line is sealed. On made-up files in a temporary folder with keys of its
 * own. Counts only, 5 steps:
 * 1. after a find-and-read run, no made-up folder or file name is in the lists on disk;
 * 2. the app still knows the file (the plan lists it);
 * 3. a line written before sealing (plain) is still read;
 * 4. a sealed line that does not open (another key) is skipped, and the file is not changed;
 * 5. the unlocked copies' index has no path on disk, and the copy is still found.
 */
object SealedListChecks {
    private const val FOLDER = "Privatefolderxyz"
    private const val NAME = "Secretnameabc"

    fun run(): Int {
        val root = Files.createTempDirectory("fv-diag-lists").toRealPath().toFile()
        val app = File(root, "app")
        val keys = File(app, "keys/dpapi")
        val ringFile = KeyRing.fileFor(AppContext(app))
        val ring = KeyRing(ringFile) { DpapiBox(it, keys) }
        val s = SortService(
            app, ring, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(WatchChecks.NoOcr)) }, holdingRootFor = { File(root, "Holding") }
        )
        try {
            var steps = 0
            val docs = File(root, FOLDER).apply { mkdirs() }
            check(s.settings.addScanFolder(docs) == null) { "folder not saved" }
            val file = File(docs, "$NAME.txt").apply { writeText("A made-up note with a few plain words in it.") }
            val reading = File(app, "jobs/reading")
            // A line from before sealing: the plain form, for a file that is no longer looked at.
            val old = ReadRecord(ReadStatus.READ, DocType.TXT, ReadTally(), 10, 20, "", File(root, "old/plain-old.txt").path)
            reading.mkdirs()
            File(reading, "reads.jsonl").writeText(ReadJob.toLine(old), Charsets.UTF_8)

            s.runQuietly()
            val raw = reading.walkTopDown().filter { it.isFile }.joinToString("\n") { it.readText(Charsets.ISO_8859_1) }
            if (!raw.contains(FOLDER) && !raw.contains(NAME) && raw.contains(LineSeal.MARK)) steps++
            if (s.plan().any { it.path == file.path }) steps++

            val reads = File(reading, "reads.jsonl")
            val lines = LineSeal.Sealed(RecoverableBox(LineSeal.READ_LISTS_ALIAS, ring))
            if (ReadJob.readRecords(reads, lines).containsKey(old.path)) steps++

            val other = LineSeal.Sealed(RecoverableBox("fv_some_other_key", ring))
            val before = reads.readBytes()
            val withOtherKey = ReadJob.readRecords(reads, other)
            if (!withOtherKey.containsKey(file.path) && withOtherKey.containsKey(old.path) && reads.readBytes().contentEquals(before)) steps++

            val copies = UnlockedCopies(File(app, "unlocked"), RecoverableBox(UnlockedCopies.KEY_ALIAS, ring), LineSeal.Sealed(RecoverableBox(UnlockedCopies.KEY_ALIAS, ring)))
            val locked = File(docs, "$NAME-locked.pdf").also { ReadSamples.textPdf(it, 1, "made-up-pw") { listOf("A made-up page.") } }
            val saved = Loader.loadPDF(locked, "made-up-pw").use { copies.save(locked, it) }
            val index = File(app, "unlocked/index.txt").readText(Charsets.ISO_8859_1)
            if (saved && !index.contains(NAME) && !index.contains(FOLDER) && copies.copyOf(locked) != null) steps++
            return steps
        } finally {
            s.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> = listOf(
        selfTest("listsSealed") {
            val n = runCatching { run() }.getOrDefault(0)
            SelfTestResult("listsSealed", n == 5, n.toLong(), 5)
        }
    )
}
