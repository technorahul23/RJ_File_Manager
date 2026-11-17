package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for "Make searchable copy" (Prompt 8), with real text recognition on a
 * made-up scanned page in a temporary folder. Counts only (rule 5):
 * - searchableWords: the copy's text layer holds the made-up words (4 of 4);
 * - searchableOriginal: the original is unchanged and the copy has as many pages (2 of 2);
 * - searchableNoOverwrite: files written over (should be none).
 */
object SearchableChecks {

    class Run(val words: Int, val original: Int, val overwritten: Int, val notes: List<String> = emptyList())

    val WORDS = listOf("NAVRANG", "ELECTRICITY", "CONSUMER", "PAYABLE")

    fun run(tessdata: File): Run {
        val root = Files.createTempDirectory("fv-diag-searchable").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val ring = KeyRing(ringFile) { DpapiBox(it, File(root, "app/keys/dpapi")) }
        val engine = TessEngine(OcrData.ensure(tessdata))
        try {
            val folders = SortSettings(SealedJson(File(root, "app/secrets/sort-settings.bin"), RecoverableBox(SortSettings.KEY_ALIAS, ring)))
            val docs = File(root, "scans").apply { mkdirs() }
            val out = File(root, "copies").apply { mkdirs() }
            val scan = File(docs, "bill.pdf")
            ReadSamples.scanPdf(scan, ReadSamples.textImage(listOf("NAVRANG POWER", "ELECTRICITY BILL", "CONSUMER NUMBER", "AMOUNT PAYABLE")))
            val sha = sha256Of(scan)
            // A file already there with the copy's name: it must be left as it is.
            val taken = File(out, "bill (searchable).pdf").apply { writeText("already here") }
            val tool = SearchableCopies(
                File(root, "app"), { RecoverableBox(it, ring) }, folders, { emptyMap() },
                words = { image, language -> engine.words(image, language) }, dpi = 200f
            )
            val made = tool.make(scan, out)
            val notes = mutableListOf<String>()
            if (made.refused.isNotEmpty()) notes += "refused:${made.refused}"
            val text = made.copy?.let { c -> Loader.loadPDF(c).use { PDFTextStripper().getText(it) } }.orEmpty().uppercase()
            val found = WORDS.count { text.contains(it) }
            if (found < WORDS.size) notes += "words:$found:${made.words}"
            val pages = made.copy?.let { c -> Loader.loadPDF(c).use { it.numberOfPages } } ?: 0
            val original = listOf(sha256Of(scan) == sha, pages == 1).count { it }
            val overwritten = if (taken.readText() == "already here" && made.copy != taken) 0 else 1
            return Run(found, original, overwritten, notes)
        } finally {
            runCatching { engine.close() }
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(tessdata: File): List<SelfTest> {
        val run: Run? by lazy { runCatching { run(tessdata) }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("searchableWords") { it.words to WORDS.size },
            line("searchableOriginal") { it.original to 2 },
            line("searchableNoOverwrite") { it.overwritten to 0 }
        )
    }
}
