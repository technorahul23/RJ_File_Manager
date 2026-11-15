package familyvault.core

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.Closeable
import java.io.File
import java.nio.file.Files

/**
 * Test helpers for the checks ported from the Android self-tests. Everything is synthetic and
 * lives in a temporary folder that is removed afterwards. Keys: real Windows DPAPI on Windows
 * (the PC's Keystore), a stand-in elsewhere.
 */
object TestKeys {
    private val isWindows = System.getProperty("os.name").lowercase().contains("windows")

    /** Not secure; only so the tests also run off Windows. */
    private object StandIn : DpapiBox.Protector {
        override fun protect(plain: ByteArray) = byteArrayOf(1) + plain.map { (it.toInt() xor 0x5A).toByte() }
        override fun unprotect(sealed: ByteArray) = sealed.drop(1).map { (it.toInt() xor 0x5A).toByte() }.toByteArray()
    }

    val protector: DpapiBox.Protector = if (isWindows) DpapiBox.WindowsDpapi else StandIn

    fun box(alias: String, dir: File) = DpapiBox(alias, dir, protector)
}

/** One test vault, like the Android `SaveChecks.Env`: app storage, a vault folder and a downloads folder. */
class TestVault(name: String) : Closeable {
    val root: File = Files.createTempDirectory("fv-$name").toFile()
    val appDir = File(root, "app")
    val keyDir = File(appDir, "keys/dpapi")
    val vault = File(root, "Family Vault")
    val docs = File(root, "Download").apply { mkdirs() }
    val ringFile = File(appDir, "keys/keyring.json")
    val ring = KeyRing(ringFile) { TestKeys.box(it, keyDir) }
    val members = Members(SealedJson(File(appDir, "secrets/members.bin"), box(Members.KEY_ALIAS)))
    val rules = OwnerRules(SealedJson(File(appDir, "secrets/owner-rules.bin"), box(OwnerRules.KEY_ALIAS)))
    val results = ClassResults(SealedLog(File(appDir, "secrets/class-results.log"), box(ClassResults.KEY_ALIAS)))
    val passwords = PdfPasswords(File(appDir, "secrets/pdf-passwords.bin"), box(PdfPasswords.KEY_ALIAS))
    val copies = UnlockedCopies(File(appDir, "unlocked"), box(UnlockedCopies.KEY_ALIAS))
    val saved = SavedFiles(SealedLog(File(appDir, "secrets/vault-saved.log"), box(SavedFiles.KEY_ALIAS)))
    val reads = linkedMapOf<String, ReadRecord>()
    var lastBackup = 0L
    val job = SaveJob(
        { vault }, results, { reads }, copies, saved, ring, TestKeys.box(SaveJob.FILE_KEY_ALIAS, keyDir), lastBackupAt = { lastBackup },
    ) { VaultSettings.encryptedIn(VaultSettings.DEFAULT_ENCRYPTED, it) }
    val recovery = Recovery(ring, members, rules, results, passwords, copies, job)

    fun box(alias: String) = RecoverableBox(alias, ring)

    /** A synthetic document, filed by the rules to [folder]/[fileName], read in full. */
    fun filed(name: String, category: String, folder: String, fileName: String, pages: Int = 2): Classifier.Result {
        val f = File(docs, name)
        if (!f.exists()) SyntheticPdf.text(f, pages, name)
        val r = Classifier.Result(
            f.path, ReadRecord.keyOf(f), Classifier.Settled.RULES, listOf("m1"), "identifier", category, "Sample Bank", "SB",
            "2025-10-31", "100", 3, listOf("issuer identifier", "amount", "document date"), emptyList(), folder, fileName,
        )
        results.add(r)
        reads[f.path] = ReadRecord(ReadStatus.READ, DocType.PDF, ReadTally().apply { units = pages; unitsRead = pages }, f.length(), f.lastModified(), "Download", f.path)
        return r
    }

    fun saveAll(): Boolean {
        repeat(50) { if (job.step(100, System.currentTimeMillis() + 60_000) { false }) return true }
        return false
    }

    fun record(path: String): SavedFiles.Record? =
        saved.latest().first.values.lastOrNull { it.path == path && it.state != SavedFiles.State.FAILED && it.state != SavedFiles.State.PENDING }

    /** Every DPAPI key of this vault gone, as on another PC or Windows user (Android: Keystore lost). */
    fun loseKeys() {
        for (alias in ALIASES) runCatching { TestKeys.box(alias, keyDir).deleteKey() }
        KeyRing.forget(ringFile)
    }

    override fun close() {
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }

    companion object {
        val ALIASES = listOf(
            Members.KEY_ALIAS, OwnerRules.KEY_ALIAS, ClassResults.KEY_ALIAS, PdfPasswords.KEY_ALIAS, UnlockedCopies.KEY_ALIAS,
            SavedFiles.KEY_ALIAS, SaveJob.FILE_KEY_ALIAS, KeyRing.RECOVERY_ALIAS,
        )

        /** True when [secret] appears nowhere in the bytes of the files under [dir] (Android absentFrom). */
        fun absentFrom(dir: File, secret: String): Boolean =
            dir.walkTopDown().filter { it.isFile }.none { f ->
                val bytes = String(f.readBytes(), Charsets.ISO_8859_1)
                bytes.contains(secret) || bytes.contains(String(secret.toByteArray(Charsets.UTF_16LE), Charsets.ISO_8859_1))
            }
    }
}

/** Synthetic PDFs made with PDFBox 3 (Android: PdfBox-Android). */
object SyntheticPdf {
    private val font get() = PDType1Font(Standard14Fonts.FontName.HELVETICA)

    fun text(file: File, pages: Int, label: String) {
        PDDocument().use { doc ->
            for (i in 1..pages) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { c ->
                    c.beginText()
                    c.setFont(font, 12f)
                    c.newLineAtOffset(72f, 770f)
                    c.showText("Synthetic test document ${label.substringBefore('.')}, page $i of $pages")
                    c.endText()
                }
            }
            doc.save(file)
        }
    }

    /** A synthetic password PDF: RC4 128-bit, or AES-256. Made-up passwords, test only. */
    fun locked(file: File, password: String, aes: Boolean, pages: Int) {
        PDDocument().use { doc ->
            for (i in 1..pages) {
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { c ->
                    c.beginText()
                    c.setFont(font, 12f)
                    c.newLineAtOffset(72f, 770f)
                    c.showText("Synthetic locked statement, page $i of $pages")
                    c.endText()
                }
            }
            val policy = StandardProtectionPolicy("synthetic-owner-$password", password, AccessPermission())
            policy.encryptionKeyLength = if (aes) 256 else 128
            policy.isPreferAES = aes
            doc.protect(policy)
            doc.save(file)
        }
    }
}

/** Synthetic values from the Android self-tests (SelfTests.kt, SaveChecks.kt, GroupChecks.kt). Made up. */
object Samples {
    const val TEST_PASSPHRASE = "violet harbour 47 lantern steps"
    const val WRONG_PASSPHRASE = "violet harbour 47 lantern stops"
    const val SAMPLE_MEMBER = "Sample Member"
    const val MARKER = "SYNTHETIC-PLAIN-TEXT-MARKER"

    const val RC4_PASSWORD = "Synthetic-rc4-0001"
    const val AES_PASSWORD = "Synthetic-aes-0002"
    const val WRONG_PASSWORD = "Synthetic-wrong-0003"

    const val TEST_MEMBER = "Ritu Testwal"
    const val TEST_MEMBER_HINDI = "रितु टेस्टवाल"
    const val TEST_ACCOUNT = "000111222333"
    const val TEST_CONSUMER = "4455667788"
    val STATEMENT_TEXT = listOf(
        "KESAR BANK LIMITED", "Account Statement", "Account holder: $TEST_MEMBER",
        "Account No: $TEST_ACCOUNT    IFSC: SBIN0004321", "Statement period 01/10/2025 to 31/10/2025",
        "Statement date: 31/10/2025", "01/10/2025 Opening balance Rs 10,000.00 Cr",
        "05/10/2025 Transfer Rs 1,450.00 Dr", "Closing balance Rs 8,550.00",
    ).joinToString("\n")
    val ADVERT_TEXT = listOf(
        "KESAR BANK LIMITED    IFSC: SBIN0004321", "Open a savings account today! Zero balance account with a special offer.",
        "Earn more interest on your balance. Apply now. T&C apply.", "Visit your nearest branch.",
    ).joinToString("\n")
    val BLANK_FORM_TEXT = listOf(
        "KESAR BANK LIMITED    IFSC: SBIN0004321", "Statement of account request form", "Name: ______________",
        "Date of birth: __________", "Account number: ______________", "Signature: ____________", "For: $TEST_MEMBER",
    ).joinToString("\n")
    val UNCLEAR_TEXT = listOf(
        "Dear $TEST_MEMBER,", "Thank you for visiting us on 12/09/2025.", "Please take the tablets twice a day after meals.",
        "We hope to see you again soon.",
    ).joinToString("\n")
    val BILL_TEXT_OCT = listOf(
        "NAVRANG POWER DISTRIBUTION CO", "Consumer No: $TEST_CONSUMER", "Bill date: 05/10/2025", "Bill amount Rs 1,200.00",
    ).joinToString("\n")
    val BILL_TEXT_NOV = listOf(
        "NAVRANG POWER DISTRIBUTION CO", "Consumer No: $TEST_CONSUMER", "Bill date: 05/11/2025", "Bill amount Rs 1,180.00",
    ).joinToString("\n")

    // GroupChecks: a made-up pharmacy and school on a made-up street.
    private fun pharmacy(date: String, bill: Int, items: List<String>) = (
        listOf(
            "SUNRISE HEALTH PHARMACY", "Shop 4, Lake View Road, Sample Nagar", "Cash Memo",
            "Date: $date   Bill No: $bill", "Patient: Test Patient   Dr. Kiran Sample",
        ) + items + listOf("Total Rs ${items.size * 100}.00", "Medicines once sold will not be taken back. Get well soon.")
        ).joinToString("\n")

    val PHARMACY_1 = pharmacy("02/09/2025", 1041, listOf("Paracetamol tablets strip 1 Rs 30.00", "Cough syrup bottle 1 Rs 95.00"))
    val PHARMACY_2 = pharmacy("19/09/2025", 1187, listOf("Amoxicillin capsules strip 2 Rs 140.00", "Vitamin tablets bottle 1 Rs 210.00"))
    val PHARMACY_3 = pharmacy("07/10/2025", 1302, listOf("Antacid gel bottle 1 Rs 120.00", "Bandage roll 2 Rs 60.00"))
    val SCHOOL = listOf(
        "GREEN VALLEY PUBLIC SCHOOL", "Lake View Road, Sample Nagar", "Fee Receipt", "Date: 05/09/2025   Receipt No: 2207",
        "Student: Test Child   Class: 5 B", "Tuition fee for the term   Rs 12,000.00", "Total Rs 12,000.00",
        "Fees once paid will not be refunded.",
    ).joinToString("\n")
    val PHARMACY_PATHS = listOf("/test/receipt-a.pdf", "/test/receipt-b.pdf", "/test/receipt-c.pdf")
    const val SCHOOL_PATH = "/test/fee.pdf"
    val GROUP_SAMPLES = listOf(
        PHARMACY_PATHS[0] to PHARMACY_1, PHARMACY_PATHS[1] to PHARMACY_2, PHARMACY_PATHS[2] to PHARMACY_3, SCHOOL_PATH to SCHOOL,
    )
}
