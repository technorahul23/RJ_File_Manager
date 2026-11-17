package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics for password PDFs (Prompt 9, owner 17 Nov 2026), on two made-up locked statements
 * in a temporary folder with keys of its own. Counts only. "pdfPasswordSorted", six steps:
 * 1. both are found and wait as "needs a password";
 * 2. a wrong password is refused;
 * 3. the right passwords are saved;
 * 4. both are read again and planned;
 * 5. with the default setting, the sorted copy opens without its password and has the text;
 * 6. with "keep locked", the sorted copy is the locked original, byte for byte.
 */
object PdfPasswordChecks {
    private const val PASSWORD_A = "made-up-1"
    private const val PASSWORD_B = "made-up-2"

    fun run(): Int {
        val root = Files.createTempDirectory("fv-diag-pdfpw").toRealPath().toFile()
        val app = File(root, "app")
        val keys = File(app, "keys/dpapi")
        val ringFile = KeyRing.fileFor(AppContext(app))
        val s = SortService(
            app, KeyRing(ringFile) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(WatchChecks.NoOcr)) }, holdingRootFor = { File(root, "Holding") }
        )
        try {
            var steps = 0
            val docs = File(root, "docs").apply { mkdirs() }
            val sorted = File(root, "sorted").apply { mkdirs() }
            check(s.settings.addScanFolder(docs) == null && s.settings.setDestination(sorted) == null) { "folders not saved" }
            SortSamples.addMembers(s)
            val bank = SortSamples.FILED.first { it.name == "bank" }
            val demat = SortSamples.FILED.first { it.name == "demat" }
            val a = File(docs, "bank-statement.pdf").also { ReadSamples.textPdf(it, 1, PASSWORD_A) { bank.lines } }
            val b = File(docs, "demat-statement.pdf").also { ReadSamples.textPdf(it, 1, PASSWORD_B) { demat.lines } }

            s.runQuietly()
            val waiting = s.plan().filter { it.path == a.path || it.path == b.path }
            if (waiting.size == 2 && waiting.all { it.check == "LOCKED" }) steps++
            if (s.addPdfPassword(a.path, "not-it", readAgain = false) == SortService.WRONG_PASSWORD) steps++
            if (s.addPdfPassword(a.path, PASSWORD_A, readAgain = false) == null && s.addPdfPassword(b.path, PASSWORD_B, readAgain = false) == null) steps++

            s.runQuietly()
            val ready = s.plan().filter { (it.path == a.path || it.path == b.path) && it.state == SortService.RowState.READY }
            if (ready.size == 2) steps++

            fun copies() = sorted.walkTopDown().filter { it.isFile && it.name.endsWith(".pdf") }.toSet()
            check(s.settings.setKeepPdfsLocked(false))
            val before = copies()
            s.apply(setOf(a.path))
            val unlocked = (copies() - before).singleOrNull()
            val opens = unlocked != null && runCatching {
                Loader.loadPDF(unlocked).use { !it.isEncrypted && PDFTextStripper().getText(it).contains("NORTH RIVER BANK") }
            }.getOrDefault(false)
            if (opens) steps++

            check(s.settings.setKeepPdfsLocked(true))
            val before2 = copies()
            s.apply(setOf(b.path))
            val locked = (copies() - before2).singleOrNull()
            if (locked != null && locked.readBytes().contentEquals(b.readBytes())) steps++
            return steps
        } finally {
            s.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> = listOf(
        selfTest("pdfPasswordSorted") {
            val n = runCatching { run() }.getOrDefault(0)
            SelfTestResult("pdfPasswordSorted", n == 6, n.toLong(), 6)
        }
    )
}
