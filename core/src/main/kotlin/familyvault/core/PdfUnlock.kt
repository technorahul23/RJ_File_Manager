// Copied from Family Vault vault/src/main/java/com/familyvault/app/PdfUnlock.kt at commit ae75b70;
// changes: see the PR; shims only (AppContext, java.util.Base64, DpapiBox, PDFBox 3, kxml2, Folders).
package familyvault.core

import org.apache.pdfbox.pdmodel.PDDocument
import java.io.File

/**
 * How the reader opens a password PDF (spec section 4): which saved passwords to try, and
 * where the unlocked copy goes. Passwords pass through here in memory only.
 */
interface PdfUnlock {
    /** Saved passwords to try on [file], best first (the same issuer first). */
    fun passwords(file: File): List<String>

    /** True when [password] was saved by the owner for this very file; false when reused from another. */
    fun enteredFor(file: File, password: String): Boolean

    /** [password] opened [file]: counted, so the most useful passwords are tried first. */
    fun opened(file: File, password: String)

    /** Saves the unlocked copy of [file] unless an up-to-date one exists. True when one exists afterwards. */
    fun saveCopy(file: File, doc: PDDocument): Boolean
}

/** The app's own: passwords from [PdfPasswords], copies into [UnlockedCopies]. */
class StoredUnlock(private val passwords: PdfPasswords, private val copies: UnlockedCopies) : PdfUnlock {

    override fun passwords(file: File): List<String> = passwords.candidates(file).map { it.password }

    override fun enteredFor(file: File, password: String): Boolean =
        passwords.entries().any { it.password == password && it.firstPath == file.path }

    override fun opened(file: File, password: String) = passwords.markUsed(password)

    override fun saveCopy(file: File, doc: PDDocument): Boolean = copies.copyOf(file) != null || copies.save(file, doc)

    /** Changes whenever a password is added, so locked files are tried again. */
    fun version(): Int = passwords.version()

    companion object {
        fun forApp(context: AppContext) = StoredUnlock(PdfPasswords.forApp(context), UnlockedCopies.forApp(context))
    }
}
