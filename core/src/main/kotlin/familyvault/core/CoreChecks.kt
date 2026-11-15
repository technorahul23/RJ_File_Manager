package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.nio.file.Files

/**
 * Diagnostics checks for the code copied from the Android app (Settings › Diagnostics).
 * Synthetic text only; results are counts only (rule 5).
 */
object CoreChecks {

    /** The copied sorting rules: a synthetic book and a synthetic statement are told apart; sound-alike keys match. */
    fun copiedRules(): SelfTest = selfTest("copiedRules") {
        val checks = listOf(
            BookCheck.verdict("ISBN 000 Contents Chapter 1") == BookCheck.Verdict.BOOK,
            BookCheck.verdict("Debit Rs 50 · Credit Rs 70 · Dr · Cr") == BookCheck.Verdict.DOCUMENT,
            SearchWords.key("bijli") == SearchWords.key("बिजली"),
            Categories.UNSORTED.other,
        )
        val ok = checks.count { it }.toLong()
        SelfTestResult("copiedRules", ok == checks.size.toLong(), ok, checks.size.toLong())
    }

    /** Windows key protection (DPAPI): a synthetic secret is sealed and opened in a temporary folder, then removed. */
    fun windowsKeys(): SelfTest = selfTest("windowsKeys") {
        val dir = Files.createTempDirectory("fv-diag-keys").toFile()
        try {
            val box = DpapiBox("diagnostics", dir)
            val sealed = box.seal("synthetic".toByteArray())
            val ok = String(box.open(sealed)) == "synthetic" && !String(sealed, Charsets.ISO_8859_1).contains("synthetic")
            SelfTestResult("windowsKeys", ok, if (ok) 1 else 0, 1)
        } finally {
            dir.deleteRecursively()
        }
    }
}
