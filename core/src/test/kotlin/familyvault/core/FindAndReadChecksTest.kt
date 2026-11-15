package familyvault.core

import familyvault.core.Samples.AES_PASSWORD
import familyvault.core.Samples.RC4_PASSWORD
import familyvault.core.Samples.WRONG_PASSWORD
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Sections 3, 5, 6 and 16 of the Android SelfTests.kt: finding files, book check, password PDFs, search words. */
class FindAndReadChecksTest {

    // Ported from SelfTests.kt scannerOnSyntheticFolder ("Scanner finds PDFs, photos and spreadsheets").
    // Changes: the vault folder is a plain test folder (Android FolderSources.VAULT_FOLDER); the
    // folder-loop part is left out, because making a link on Windows needs extra rights.
    @Test
    fun `scanner finds PDFs, photos and spreadsheets`() {
        val root = Files.createTempDirectory("fv-scan").toFile()
        try {
            val vault = File(root, "Family Vault")
            for (path in listOf(
                "bill.pdf", "REPORT.PDF", "photo.jpg", "scan.JPEG", "screen.png", "sticker.webp",
                "notes.txt", "song.mp3", ".hidden.pdf", "statement.csv", "Sub/book.xlsx", "old.XLS",
                "Sub/deeper/receipt.pdf", "Sub/deeper/card.heic",
                ".Statuses/status.jpg", "Family Vault/saved.pdf",
            )) {
                File(root, path).apply { parentFile?.mkdirs(); writeText("synthetic") }
            }
            val before = root.walkTopDown().map { Triple(it.path, it.length(), it.lastModified()) }.toList()
            val result = FolderScanner(skip = setOf(vault)).scan(root)
            assertEquals(3, result.all.pdfs)
            assertEquals(5, result.all.photos)
            assertEquals(3, result.all.sheets)
            // PC (Prompt 4): the text file is listed too; the song is not.
            assertEquals(1, result.all.documents)
            assertTrue(result.hiddenFoldersSkipped >= 1 && result.candidates.none { it.path.startsWith(vault.path) }, "a hidden or vault file was counted")
            assertEquals(before, root.walkTopDown().map { Triple(it.path, it.length(), it.lastModified()) }.toList(), "the scan changed a file")
        } finally {
            root.deleteRecursively()
        }
    }

    // Ported from SelfTests.kt skipBooks ("Skip books"), the word-rule part ("Book and document signs").
    // The reading part comes with PdfReader in Prompt 3.
    @Test
    fun `book and document signs`() {
        assertEquals(BookCheck.Verdict.BOOK, BookCheck.verdict("ISBN 000 Contents Chapter 1"))
        assertEquals(BookCheck.Verdict.DOCUMENT, BookCheck.verdict("Chapter 1 · Closing balance Rs 1,200"))
        assertEquals(BookCheck.Verdict.BOOK, BookCheck.verdict("Chapter 3 · the annual report"))
        assertEquals(BookCheck.Verdict.BOOK, BookCheck.verdict("अध्याय एक, प्रस्तावना"))
        assertEquals(BookCheck.Verdict.DOCUMENT, BookCheck.verdict("अध्याय एक · खाता विवरण"))
        assertEquals(BookCheck.Verdict.DOCUMENT, BookCheck.verdict("Statement: 01/10/2026 then 05/10/2026 and 12/10/2026"))
        assertEquals(BookCheck.Verdict.UNCLEAR, BookCheck.verdict("01/10/2026 then 05/10/2026 and 12/10/2026"))
        assertEquals(BookCheck.Verdict.UNCLEAR, BookCheck.verdict("Account no 1 · A/c holder · account"))
        assertEquals(BookCheck.Verdict.DOCUMENT, BookCheck.verdict("Debit Rs 50 · Credit Rs 70 · Dr · Cr"))
        assertEquals(BookCheck.Verdict.UNCLEAR, BookCheck.verdict("The river ran past the mill."))
    }

    // Ported from SelfTests.kt wrongPassword ("Wrong password"), the password-check part, plus the
    // right passwords for RC4 and AES-256 from unlockOne. Reading the locked file comes in Prompt 3.
    @Test
    fun `password check accepts the right password and refuses a wrong one`() {
        val dir = Files.createTempDirectory("fv-pw").toFile()
        try {
            val rc4 = File(dir, "samplebank_statement_oct2026.pdf").also { SyntheticPdf.locked(it, RC4_PASSWORD, aes = false, pages = 1) }
            val aes = File(dir, "samplebank_statement_nov2026.pdf").also { SyntheticPdf.locked(it, AES_PASSWORD, aes = true, pages = 1) }
            val before = sha256Of(aes)
            assertTrue(PdfPasswords.check(rc4, RC4_PASSWORD))
            assertTrue(PdfPasswords.check(aes, AES_PASSWORD))
            assertTrue(!PdfPasswords.check(aes, WRONG_PASSWORD) && !PdfPasswords.check(aes, ""))
            assertEquals(before, sha256Of(aes), "the original changed")
        } finally {
            dir.deleteRecursively()
        }
    }

    // Ported from SelfTests.kt damagedPasswordFile ("Damaged password file kept").
    @Test
    fun `damaged password file kept`() = TestVault("pw-damaged").use { env ->
        val pdf = File(env.docs, "samplebank_statement_oct2026.pdf").also { SyntheticPdf.locked(it, AES_PASSWORD, aes = true, pages = 1) }
        env.passwords.add("Sample Bank", AES_PASSWORD, pdf)
        val store = File(env.appDir, "secrets/pdf-passwords.bin")
        val damaged = store.readBytes().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 0x55).toByte() }
        store.writeBytes(damaged)
        assertTrue(env.passwords.isUnreadable() && env.passwords.entries().isEmpty(), "not reported")
        assertTrue(env.passwords.add("Sample Bank", AES_PASSWORD, pdf))
        val kept = File(env.appDir, "secrets").listFiles().orEmpty().filter { it.name.startsWith("pdf-passwords.bin.unreadable-") }
        assertEquals(1, kept.size)
        assertTrue(kept[0].readBytes().contentEquals(damaged), "the damaged file was changed")
        assertTrue(env.passwords.setAsideCount() == 1 && !env.passwords.isUnreadable() && env.passwords.count() == 1)
        assertTrue(TestVault.absentFrom(File(env.appDir, "secrets"), AES_PASSWORD), "password readable")
    }

    // Ported from SearchChecks.kt hindiAndSoundAlike ("Search: Hindi and sound-alike spellings"), the
    // key part. The index part comes with SearchIndex.
    @Test
    fun `hindi and sound-alike search keys`() {
        assertEquals(SearchWords.key("बिजली"), SearchWords.key("bijli"))
        assertEquals(SearchWords.key("बिजली"), SearchWords.key("bijlee"))
        assertEquals(SearchWords.key("उपभोक्ता"), SearchWords.key("upbhokta"))
        assertEquals(SearchWords.key("1450.00"), SearchWords.key("1,450.00"))
    }
}
