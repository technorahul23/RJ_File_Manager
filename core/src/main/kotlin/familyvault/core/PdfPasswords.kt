// Copied from Family Vault vault/src/main/java/com/familyvault/app/PdfPasswords.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; PdfBox-Android -> PDFBox 3 (Loader.loadPDF
// with PdfScratch streamCache); temp.renameTo(file) -> file.replaceFrom(temp).
package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * Passwords for locked PDFs (spec section 4), each linked to an issuer (the bank or sender,
 * as the owner names it) and a member (empty until members exist, T9). Until the encrypted
 * SQLCipher database exists, they are kept in one file in app storage that is excluded from
 * backup and transfer, sealed with a Keystore key ([DpapiBox]). Never in logs or reports:
 * only counts leave this class.
 *
 * A file that cannot be opened (a changed or missing Keystore key, a damaged file) is
 * reported as [isUnreadable] and never deleted or saved over. When the owner saves a new
 * password, that file is first set aside under a new name (kept, in case the key comes back)
 * and a new list is started, so the owner can type the passwords again.
 *
 * T7: sealed with a [RecoverableBox], so the recovery passphrase opens the list too (rule 5),
 * and it goes into the vault backup. A list sealed before T7 still opens and is sealed again.
 */
class PdfPasswords(private val file: File, private val box: SecretBox) {

    /** One saved password. [pattern] is the issuer guess from the file it opened first. */
    class Entry(
        val issuer: String,
        val member: String,
        val password: String,
        val pattern: String,
        val firstPath: String,
        val added: Long,
        val uses: Int
    )

    /** A changed list, so locked files are tried again. Counts entries added, never decreases. */
    fun version(): Int = load()?.optInt(VERSION) ?: 0

    fun count(): Int = load()?.optJSONArray(ENTRIES)?.length() ?: 0

    /** The file is there but cannot be opened. Nothing is deleted; reading treats it as empty. */
    fun isUnreadable(): Boolean = file.exists() && load() == null

    fun entries(): List<Entry> {
        val list = load()?.optJSONArray(ENTRIES) ?: return emptyList()
        return (0 until list.length()).map { entryOf(list.getJSONObject(it)) }
    }

    /**
     * Saved passwords to try on [pdf], best first: the same issuer (by file-name pattern)
     * first, then the most used. At most [MAX_TRIES], so a locked file never takes long.
     */
    fun candidates(pdf: File): List<Entry> {
        val pattern = issuerGuess(pdf.name)
        // The password typed for this very file always comes first, so it is never cut off.
        return entries()
            .sortedWith(
                compareByDescending<Entry> { it.firstPath == pdf.path }
                    .thenByDescending { pattern.isNotEmpty() && it.pattern == pattern }
                    .thenByDescending { it.uses }
            )
            .distinctBy { it.password }
            .take(MAX_TRIES)
    }

    /**
     * Saves [password] for [issuer], after [check] opened [pdf] with it. False when the file
     * cannot be opened (nothing is written over it then) or saving failed.
     */
    fun add(issuer: String, password: String, pdf: File, member: String = ""): Boolean = synchronized(lock) {
        // An unreadable list is set aside (renamed, never deleted), then a new one is started.
        if (file.exists() && load() == null && !setAside()) return false
        val state = if (file.exists()) load() ?: return false else JSONObject().put(ENTRIES, JSONArray())
        val list = state.getJSONArray(ENTRIES)
        val pattern = issuerGuess(pdf.name)
        // The same password for the same issuer replaces the earlier entry.
        val kept = JSONArray()
        for (i in 0 until list.length()) {
            val e = list.getJSONObject(i)
            if (!(e.optString("password") == password && e.optString("issuer") == issuer)) kept.put(e)
        }
        kept.put(
            JSONObject().put("issuer", issuer.trim()).put("member", member).put("password", password)
                .put("pattern", pattern).put("firstPath", pdf.path).put("added", System.currentTimeMillis()).put("uses", 0)
        )
        state.put(ENTRIES, kept).put(VERSION, state.optInt(VERSION) + 1)
        save(state)
    }

    /** Counts one more file opened with [password]; used to try the most useful passwords first. */
    fun markUsed(password: String) {
        synchronized(lock) {
            val state = load() ?: return
            val list = state.getJSONArray(ENTRIES)
            for (i in 0 until list.length()) {
                val e = list.getJSONObject(i)
                if (e.optString("password") == password) e.put("uses", e.optInt("uses") + 1)
            }
            save(state)
        }
    }

    /** T7: a list sealed before the key ring existed is sealed again. False when it cannot be opened. */
    fun reseal(): Boolean = synchronized(lock) {
        if (!file.exists() || box.isCurrent(file.readBytes())) return true
        val state = load() ?: return false
        save(state)
    }

    /** Lists set aside because they could not be opened. Kept for the owner; counted in the report. */
    fun setAsideCount(): Int =
        file.parentFile?.listFiles()?.count { it.name.startsWith(file.name + SET_ASIDE) } ?: 0

    private fun setAside(): Boolean {
        val target = File(file.parentFile, "${file.name}$SET_ASIDE${System.currentTimeMillis()}")
        return file.renameTo(target)
    }

    private fun entryOf(o: JSONObject) = Entry(
        o.optString("issuer"), o.optString("member"), o.optString("password"), o.optString("pattern"),
        o.optString("firstPath"), o.optLong("added"), o.optInt("uses")
    )

    private fun load(): JSONObject? = try {
        if (file.exists()) JSONObject(String(box.open(file.readBytes()), Charsets.UTF_8)) else null
    } catch (e: Exception) {
        null
    }

    private fun save(state: JSONObject): Boolean = try {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        FileOutputStream(temp).use {
            it.write(box.seal(state.toString().toByteArray(Charsets.UTF_8)))
            it.fd.sync()
        }
        file.replaceFrom(temp)
    } catch (e: Exception) {
        false
    }

    private val lock: Any = locks.computeIfAbsent(file.absolutePath) { Any() }

    companion object {
        private const val ENTRIES = "entries"
        private const val VERSION = "version"
        private const val SET_ASIDE = ".unreadable-"
        /** Saved passwords tried on one locked file before asking the owner. */
        const val MAX_TRIES = 20
        const val KEY_ALIAS = "fv_pdf_passwords"

        private val locks = java.util.concurrent.ConcurrentHashMap<String, Any>()

        fun forApp(context: AppContext): PdfPasswords =
            PdfPasswords(File(context.noBackupFilesDir, "secrets/pdf-passwords.bin"), RecoverableBox(KEY_ALIAS, KeyRing.forApp(context)))

        /** True when [password] opens [pdf]. Read-only; the password is never logged. */
        fun check(pdf: File, password: String): Boolean = try {
            Loader.loadPDF(pdf, password, PdfScratch.memory().streamCache).use { true }
        } catch (e: InvalidPasswordException) {
            false
        } catch (e: Exception) {
            false
        } catch (e: LinkageError) {
            false
        } catch (e: OutOfMemoryError) {
            false
        }

        /**
         * A guess at the sender from a file name, to try the right password first: the first
         * word of letters that is not a common word such as "statement", a month or "pdf".
         * "SampleBank_Statement_Oct2026.pdf" gives "samplebank". Stays in app storage only.
         */
        fun issuerGuess(name: String): String {
            val words = name.substringBeforeLast('.').lowercase()
                .split(Regex("[^a-z]+")).filter { it.length >= 2 && it !in COMMON }
            return words.firstOrNull().orEmpty()
        }

        private val COMMON = setOf(
            "statement", "stmt", "estatement", "account", "acct", "ac", "acc", "pdf", "copy", "file", "document", "doc",
            "monthly", "annual", "yearly", "summary", "details", "detail", "report", "my", "new", "final", "scan", "img",
            "jan", "january", "feb", "february", "mar", "march", "apr", "april", "may", "jun", "june", "jul", "july",
            "aug", "august", "sep", "sept", "september", "oct", "october", "nov", "november", "dec", "december",
            "fy", "ay", "to", "from", "for", "of", "the", "and", "xx", "xxx", "xxxx"
        )
    }
}
