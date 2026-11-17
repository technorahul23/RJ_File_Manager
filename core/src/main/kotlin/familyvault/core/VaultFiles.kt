// Copied from Family Vault vault/src/main/java/com/familyvault/app/VaultFiles.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; KeystoreBox -> DpapiBox;
// Grouper.OTHER/UNSORTED -> Folders; SaveJob.forApp takes the destination folder and read records
// as parameters (were FolderSources and FilterJob) and has no share inbox (was SharedInbox).
// Prompt 4 (PC): SaveJob.step can save a chosen part of the plan (`only`); a failed copy is tried
// again after the owner asks; SavedFiles.State.UNDONE ("Undo last run"); no `.nomedia` files.
// Prompt 9 (PC, owner 17 Nov 2026): sorted copies are never encrypted, so the F1/H1 rule "an
// unlocked password PDF is always encrypted" is replaced by the owner's choice ([saveUnlocked]):
// the unlocked copy is saved as a normal PDF (default), or the locked original is copied as it is.
package familyvault.core

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The FVT1 format of Phase 0 (`VaultCrypto.kt` in :app), for files saved in encrypted
 * categories: "FVT1", a 12-byte nonce, then the file encrypted whole with AES-256-GCM under
 * its own random data key. A single changed byte makes it fail to open.
 */
object Fvt1 {
    private val MAGIC = byteArrayOf(0x46, 0x56, 0x54, 0x31) // "FVT1"
    private val random = SecureRandom()

    fun newKey(): ByteArray = ByteArray(32).also { random.nextBytes(it) }

    /** Encrypts [input] into [output]. Returns the SHA-256 of the plain content. */
    fun encrypt(input: InputStream, output: OutputStream, key: ByteArray): String {
        val iv = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        output.write(MAGIC)
        output.write(iv)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            cipher.update(buffer, 0, read)?.let { if (it.isNotEmpty()) output.write(it) }
        }
        output.write(cipher.doFinal())
        output.flush()
        return digest.digest().hex()
    }

    /**
     * Decrypts [input], writing the plain content to [output] when given. Returns its SHA-256.
     * Throws if the key is wrong or a byte was changed. Android checks the whole file before
     * giving any of it back, so a very large file needs as much memory as its size.
     */
    fun decrypt(input: InputStream, output: OutputStream?, key: ByteArray): String {
        val magic = ByteArray(4)
        readFully(input, magic)
        if (!magic.contentEquals(MAGIC)) throw IOException("not a vault file")
        val iv = ByteArray(12)
        readFully(input, iv)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            cipher.update(buffer, 0, read)?.let {
                digest.update(it)
                output?.write(it)
            }
        }
        val last = cipher.doFinal()
        digest.update(last)
        output?.write(last)
        output?.flush()
        return digest.digest().hex()
    }

    fun isFvt1(file: File): Boolean = try {
        FileInputStream(file).use { input -> ByteArray(4).also { readFully(input, it) }.contentEquals(MAGIC) }
    } catch (e: Exception) {
        false
    }

    private fun readFully(input: InputStream, target: ByteArray) {
        var offset = 0
        while (offset < target.size) {
            val read = input.read(target, offset, target.size - offset)
            if (read <= 0) throw IOException("file is too short")
            offset += read
        }
    }
}

fun ByteArray.hex(): String = joinToString("") { "%02x".format(it) }

fun sha256Of(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
    }
    return digest.digest().hex()
}

fun sha256Of(file: File): String = FileInputStream(file).use { sha256Of(it) }

/**
 * What was saved into the vault (T7), one sealed record per saved copy ([SealedLog], sealed
 * with a [RecoverableBox]); for an id that appears more than once, the last record wins.
 * Paths stay sealed and are shown on screen only. The report gets counts only.
 *
 * An encrypted copy's data key is kept here wrapped twice (rule 5): by an Android Keystore key
 * ([keyKs]) and by the recovery key ([keyRec], once a recovery passphrase is set).
 */
class SavedFiles(private val log: SealedLog) {

    /**
     * DELETED: the original was deleted (the vault copy stays). T9: TRASHED, the copy was
     * removed from the vault into its Trash; ERASED, 30 days later, the copy was erased.
     * PC (Prompt 4): DELETED also means the original was moved to the Holding area (Move mode);
     * UNDONE, the copy was taken back by "Undo last run" (or the owner asked to try a failed copy
     * again): the document counts as not saved and may be saved again.
     */
    enum class State { PENDING, SAVED, FAILED, DELETED, TRASHED, ERASED, UNDONE }

    data class Record(
        val id: String,
        /** The original file. */
        val path: String,
        /** The original's size and time when it was sorted ([ReadRecord.keyOf]). */
        val key: String,
        val state: State,
        /** Why it failed or was blocked: a short code, never a name. */
        val reason: String = "",
        val saved: String = "",
        val temp: String = "",
        val encrypted: Boolean = false,
        /** Saved from the unlocked copy of a password PDF (T5). */
        val unlocked: Boolean = false,
        /** Size of the saved content once opened, and of the file on disk. */
        val plainSize: Long = 0,
        val savedSize: Long = 0,
        /** SHA-256 of the saved content (decrypted for an encrypted copy). */
        val sha256: String = "",
        val originalSize: Long = 0,
        val originalModified: Long = 0,
        /** SHA-256 of the original file itself (for a password PDF, of the locked file). */
        val originalSha: String = "",
        val pagesRead: Int = 0,
        val pageCount: Int = 0,
        val keyKs: String = "",
        val keyRec: String = "",
        val savedAt: Long = 0,
        val deletedAt: Long = 0,
        /** T9: when it went into the vault Trash, where it was then, and its state before (SAVED or DELETED). */
        val trashedAt: Long = 0,
        val trashedFrom: String = "",
        val before: String = "",
        /**
         * F1/M2: the plain copy left in place when this copy was encrypted and it was the only one,
         * with its fingerprint. Removed once a backup made after [savedAt] holds the new key.
         */
        val leftover: String = "",
        val leftoverSha: String = "",
        /**
         * F1/A5: the recovery wrap from before a passphrase change, kept while the change is written,
         * so the key opens whichever passphrase the key list ends up with.
         */
        val keyRecPrev: String = ""
    ) {
        /** A copy is in the vault (in its folder): the original may or may not still be there. */
        val inVault: Boolean get() = state == State.SAVED || state == State.DELETED

        /** The saved content matched the original (or the checked unlocked copy) when it was saved. */
        val fingerprintMatch: Boolean get() = (state == State.SAVED || state == State.DELETED) && sha256.isNotEmpty() &&
            (unlocked || sha256 == originalSha)

        fun toJson(): JSONObject = JSONObject().put("id", id).put("path", path).put("key", key).put("state", state.name)
            .put("reason", reason).put("saved", saved).put("temp", temp).put("encrypted", encrypted).put("unlocked", unlocked)
            .put("plainSize", plainSize).put("savedSize", savedSize).put("sha256", sha256).put("originalSize", originalSize)
            .put("originalModified", originalModified).put("originalSha", originalSha).put("pagesRead", pagesRead)
            .put("pageCount", pageCount).put("keyKs", keyKs).put("keyRec", keyRec).put("savedAt", savedAt)
            .put("deletedAt", deletedAt).put("trashedAt", trashedAt).put("trashedFrom", trashedFrom).put("before", before)
            .put("leftover", leftover).put("leftoverSha", leftoverSha).put("keyRecPrev", keyRecPrev)

        companion object {
            fun fromJson(o: JSONObject): Record? {
                val state = runCatching { State.valueOf(o.optString("state")) }.getOrNull() ?: return null
                val id = o.optString("id").ifEmpty { return null }
                return Record(
                    id, o.optString("path"), o.optString("key"), state, o.optString("reason"), o.optString("saved"),
                    o.optString("temp"), o.optBoolean("encrypted"), o.optBoolean("unlocked"), o.optLong("plainSize"),
                    o.optLong("savedSize"), o.optString("sha256"), o.optLong("originalSize"), o.optLong("originalModified"),
                    o.optString("originalSha"), o.optInt("pagesRead"), o.optInt("pageCount"), o.optString("keyKs"),
                    o.optString("keyRec"), o.optLong("savedAt"), o.optLong("deletedAt"), o.optLong("trashedAt"),
                    o.optString("trashedFrom"), o.optString("before"), o.optString("leftover"), o.optString("leftoverSha"),
                    o.optString("keyRecPrev")
                )
            }
        }
    }

    fun add(record: Record): Boolean = log.append(record.toJson())

    /** The latest record per saved copy, and how many records could not be opened. */
    fun latest(): Pair<Map<String, Record>, Int> {
        val (records, bad) = log.readAll()
        val out = linkedMapOf<String, Record>()
        for (r in records) Record.fromJson(r)?.let { out[it.id] = it }
        return out to bad
    }

    fun reseal(): Boolean = log.reseal()

    companion object {
        const val KEY_ALIAS = "fv_vault_saved"

        fun forApp(context: AppContext, ring: KeyRing = KeyRing.forApp(context)) =
            SavedFiles(SealedLog(File(context.noBackupFilesDir, "secrets/vault-saved.log"), RecoverableBox(KEY_ALIAS, ring), sync = true))
    }
}

/**
 * Saves every filed document into its folder in the vault (T7, spec sections 1 and 2):
 * `<vault>/<Member>/<Category>/<Sub>/<Year>/<file name>`. Plain categories get a plain copy;
 * encrypted ones (Identity, Medical, Tax, Bank Statements, Demat & Investments by default) an
 * FVT1 file with its own data key. A password PDF is saved from its unlocked copy (T5).
 *
 * Copy, verify, record: the saved copy is read back from the disk and its SHA-256 (of the
 * decrypted content, for an encrypted copy) must equal the source's. Only then is it recorded
 * as saved, which makes the original "ready to delete" for the owner's review ([Originals]).
 * The original is never moved, changed or deleted here.
 *
 * Resumable like the reading job: each document is one small step. A record is written before
 * copying; a copy cut off by a crash is noticed on the next run, its own half-written file is
 * removed, and it is tried again (at most [MAX_TRIES] times).
 */
class SaveJob(
    private val vaultRoot: () -> File,
    private val results: ClassResults,
    private val reads: () -> Map<String, ReadRecord>,
    private val copies: UnlockedCopies,
    val saved: SavedFiles,
    private val ring: KeyRing,
    /** Wraps each encrypted copy's data key with the Keystore. */
    private val fileBox: DpapiBox,
    /** T8: the groups of documents that fit no category; their documents are copied into `Other/<group>`. */
    private val groups: () -> GroupStore.State? = { null },
    /** S2: the [SharedInbox] folder; a copy there is removed once its vault copy is saved and verified. */
    private val inbox: File? = null,
    /**
     * F1/M2, L4: when the last checked vault backup was made (0: never). A copy that is the only one
     * left is removed only once a backup made after the new copy holds its key.
     */
    private val lastBackupAt: () -> Long = { 0L },
    /**
     * Prompt 9 (owner, 17 Nov 2026): true saves a password PDF from its unlocked copy, as a normal
     * PDF that opens without the password; false copies the locked original as it is.
     */
    private val saveUnlocked: () -> Boolean = { true },
    /** True when a category label is kept encrypted (null: a grouped document, see [Catalog.isEncrypted]). */
    private val encrypted: (String?) -> Boolean
) {

    class Counts(
        val copied: Int,
        val verified: Int,
        val encrypted: Int,
        val deleted: Int,
        val waiting: Int,
        /** Password PDFs filed but with no unlocked copy yet: saved once the owner types the password. */
        val waitingForPassword: Int,
        val failed: Map<String, Int>,
        val unreadable: Int
    )

    /** Filed documents not saved yet, oldest decision first. */
    fun waiting(): List<Classifier.Result> = unsaved(reads()).filter { !needsPassword(it.first, it.second) }.map { it.first }

    /**
     * Filed documents with no saved copy and tries left, with their reading record. A document
     * changed since it was sorted is left out: it is read and sorted again first.
     */
    private fun unsaved(pages: Map<String, ReadRecord>): List<Pair<Classifier.Result, ReadRecord?>> {
        val records = saved.latest().first.values
        return plans().filter { r ->
            val original = File(r.path)
            if (!original.isFile || ReadRecord.keyOf(original) != r.key) return@filter false
            val mine = records.filter { it.path == r.path && it.key == r.key }
            // A copy the owner removed to the Trash (T9) is not saved again.
            // PC (Prompt 4): only the failures since the last undo or "try again" count.
            mine.none { it.state in HANDLED } && mine.takeLastWhile { it.state == SavedFiles.State.FAILED }.size < MAX_TRIES
        }.map { it to pages[it.path] }
    }

    /**
     * Where each document belongs in the vault now: filed documents in their folders and (T8)
     * grouped documents in `Other/<group name>`, each with its file name.
     */
    fun plans(): List<Classifier.Result> {
        val groupOf = groups()?.groups.orEmpty().flatMap { g -> g.docs.map { it to g.name } }.toMap()
        return results.latest().first.values.mapNotNull { r ->
            when {
                r.filed -> r
                r.path in groupOf -> Classifier.inGroup(r, groupOf.getValue(r.path))
                else -> null
            }
        }.filter { it.folder != null && it.fileName != null }
    }

    /** A password PDF without its unlocked copy: it waits (never saved still locked) and uses no tries. */
    private fun needsPassword(r: Classifier.Result, read: ReadRecord?): Boolean {
        val original = File(r.path)
        return (read?.tally?.unlocked == true || copies.indexed(original) != null) && copies.copyOf(original) == null
    }

    /**
     * Saves up to [maxItems] documents. True when nothing is left to save. PC (Prompt 4): [only]
     * picks the documents of the plan the owner pressed Apply for.
     */
    fun step(maxItems: Int, deadlineMillis: Long, only: (Classifier.Result) -> Boolean = { true }, isStopped: () -> Boolean): Boolean {
        tidyCutOff()
        val todo = waiting().filter(only)
        if (todo.isEmpty()) return true
        val pages = reads()
        for ((n, r) in todo.withIndex()) {
            if (n >= maxItems || System.currentTimeMillis() >= deadlineMillis || isStopped()) return false
            // The list of saved files cannot be written: stop instead of trying again and again.
            // Nothing is half-saved; the report shows the records that could not be opened.
            if (!synchronized(LOCK) { saveOne(r, pages[r.path]) }) return true
        }
        return waiting().none(only)
    }

    /**
     * Copies left half-done by a crash (a PENDING record is the last one for its id): the
     * attempt counts as failed, so it is tried again, and only its hidden `.fv-…part` file is
     * removed. A file at the target name is kept: it may be a finished copy whose record was
     * lost, or one brought back from a backup, so it is never deleted (the next try picks
     * another name).
     */
    private fun tidyCutOff() = synchronized(LOCK) {
        for (r in saved.latest().first.values.filter { it.state == SavedFiles.State.PENDING }) {
            File(r.temp).takeIf { r.temp.isNotEmpty() && it.name.startsWith(".fv-") && it.name.endsWith(".part") }?.delete()
            saved.add(r.copy(state = SavedFiles.State.FAILED, reason = "cut off", temp = "", saved = ""))
        }
    }

    /** Saves one document. False only when its record could not be written. */
    private fun saveOne(r: Classifier.Result, read: ReadRecord?): Boolean {
        val original = File(r.path)
        val id = UUID.randomUUID().toString()
        val base = SavedFiles.Record(
            id = id, path = r.path, key = r.key, state = SavedFiles.State.FAILED,
            originalSize = original.length(), originalModified = original.lastModified(),
            pagesRead = read?.tally?.unitsRead ?: 0, pageCount = read?.tally?.units ?: 0
        )
        // Owner's choice (Prompt 9): a password PDF is saved from its unlocked copy, and without one it
        // waits (never saved still locked); or, with "keep locked", the locked original is copied as it is.
        val unlockedWanted = saveUnlocked()
        if (unlockedWanted && needsPassword(r, read)) return true
        val copy = if (unlockedWanted) copies.copyOf(original) else null
        // PC: sorted copies are never encrypted (owner, 16 and 17 Nov 2026), unlocked ones included.
        val enc = encrypted(r.category)
        val root = vaultRoot()
        val dir = File(root, safePath(r.folder!!))
        val name = safeName(r.fileName!!) + if (enc) ENCRYPTED_EXT else ""
        val temp = File(dir, ".fv-$id.part")
        var target: File? = null
        var renamed = false
        val key = if (enc) Fvt1.newKey() else null
        try {
            if (!dir.isDirectory && !dir.mkdirs()) return fail(base, "folder not made")
            if (!isInside(dir, root)) return fail(base, "outside the vault")
            if (dir.usableSpace < original.length() * 2 + MIN_FREE) return fail(base, "not enough space")
            noMedia(root, dir)
            target = freeName(dir, name)
            if (!saved.add(base.copy(state = SavedFiles.State.PENDING, temp = temp.path, saved = target.path))) {
                return fail(base, "record not saved")
            }
            val originalSha = sha256Of(original)
            val counted = CountingInput(if (copy != null) copies.open(copy.id) else FileInputStream(original))
            val contentSha = counted.use { input ->
                FileOutputStream(temp).use { out ->
                    val sha = if (key != null) Fvt1.encrypt(input, out, key) else copyHashing(input, out)
                    out.fd.sync()
                    sha
                }
            }
            // The source must be what was checked: the unlocked copy's fingerprint, or the original unchanged.
            val sourceOk = if (copy != null) contentSha == copy.sha256 else contentSha == originalSha
            if (!sourceOk || ReadRecord.keyOf(original) != r.key) return fail(base, "original changed", temp)
            if (target.exists() || !temp.renameTo(target)) return fail(base, "name taken", temp)
            renamed = true
            val keyKs = key?.let { KeyRing.b64(fileBox.seal(it)) }.orEmpty()
            val keyRec = key?.let { ring.wrapForRecovery(it) }.orEmpty()
            val record = base.copy(
                state = SavedFiles.State.SAVED, saved = target.path, encrypted = enc, unlocked = copy != null,
                plainSize = counted.count, savedSize = target.length(), sha256 = contentSha, originalSha = originalSha,
                keyKs = keyKs, keyRec = keyRec, savedAt = System.currentTimeMillis(), pageCount = copy?.pages ?: base.pageCount
            )
            // Verify from the disk, with the key as it is stored (Keystore wrap, and the recovery wrap if there is one).
            val checked = verifySaved(record) && (keyRec.isEmpty() || ring.openWithRecovery(keyRec)?.contentEquals(key) == true)
            if (!checked) return fail(base, "did not verify", temp, target)
            if (saved.add(record)) {
                releaseShared(record, original)
                return true
            }
            fail(base, "record not saved", temp, target)
            return false
        } catch (e: OutOfMemoryError) {
            return fail(base, "too big to check", temp, target?.takeIf { renamed })
        } catch (e: Exception) {
            return fail(base, "could not copy", temp, target?.takeIf { renamed })
        } finally {
            key?.fill(0)
        }
    }

    /**
     * S2: a shared or scanned document's copy in the [SharedInbox] is not kept beyond the vault
     * copy, which was just saved and verified. It is the app's own copy (the sending app keeps
     * its file), so it is removed without the review the owner's originals get; checked first to
     * be the very file that was saved. Left for "Ready to delete" if Android does not remove it.
     */
    private fun releaseShared(record: SavedFiles.Record, original: File) {
        val dir = inbox ?: return
        if (!isInside(original, dir)) return
        // F1/L4: for a camera scan this copy is the only original. Kept until the vault copy is safe
        // without this phone's keys; [tidy] tries again on every saving run.
        if (!backedUp(record)) return
        val same = runCatching { ReadRecord.keyOf(original) == record.key && sha256Of(original) == record.originalSha }.getOrDefault(false)
        if (!same || !original.delete() || original.exists()) return
        saved.add(record.copy(state = SavedFiles.State.DELETED, deletedAt = System.currentTimeMillis()))
    }

    /**
     * F1/M2, L4: [record]'s copy is safe without this phone's keys: a recovery passphrase protects its
     * key and a vault backup made after it was saved holds that key.
     */
    private fun backedUp(record: SavedFiles.Record): Boolean =
        backupHolds(ring, record, lastBackupAt()) && keyRecovers(record) && verifySaved(record)

    /**
     * Records the failure. Only this attempt's own new files are removed ([temp], and a
     * [target] it wrote that did not verify); the original is never touched.
     */
    private fun fail(base: SavedFiles.Record, reason: String, temp: File? = null, target: File? = null): Boolean {
        temp?.delete()
        target?.delete()
        return saved.add(base.copy(state = SavedFiles.State.FAILED, reason = reason))
    }

    /** The saved copy is there and its content (decrypted, if encrypted) has the recorded fingerprint. */
    fun verifySaved(record: SavedFiles.Record): Boolean = try {
        val file = File(record.saved)
        if (!file.isFile) {
            false
        } else if (record.encrypted) {
            val key = fileKey(record) ?: return false
            try {
                FileInputStream(file).use { Fvt1.decrypt(it, null, key) } == record.sha256
            } finally {
                key.fill(0)
            }
        } else {
            sha256Of(file) == record.sha256
        }
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /** An encrypted copy's data key: Keystore first, then the recovery key. Null when neither opens. */
    fun fileKey(record: SavedFiles.Record): ByteArray? {
        if (record.keyKs.isNotEmpty()) {
            try {
                return fileBox.open(KeyRing.unb64(record.keyKs))
            } catch (e: Exception) {
                // The Keystore key is gone (another phone, or a reset): try the recovery wrap.
            }
        }
        return record.keyRec.takeIf { it.isNotEmpty() }?.let { ring.openWithRecovery(it) }
            ?: record.keyRecPrev.takeIf { it.isNotEmpty() }?.let { ring.openWithRecovery(it) }
    }

    /**
     * F1/A5: before a passphrase change is saved, wraps every encrypted copy's key with [wrapNew] (the
     * new recovery key) while the current passphrase still opens it. The old wrap is kept as
     * [SavedFiles.Record.keyRecPrev], so the key opens whether or not the change is then saved.
     * Returns (copies whose new wrap could not be written, copies no key opens now). Only the first
     * blocks a change: the second cannot be helped by any passphrase and is counted instead.
     */
    fun wrapFileKeysFor(wrapNew: (ByteArray) -> String): Pair<Int, Int> = synchronized(LOCK) {
        var failed = 0
        var unopenable = 0
        for (r in saved.latest().first.values) {
            if (!r.encrypted || (!r.inVault && r.state != SavedFiles.State.TRASHED)) continue
            val key = fileKey(r)
            if (key == null) {
                unopenable++
                continue
            }
            try {
                // Review of #41: keep the wrap the CURRENT passphrase opens (not blindly keyRec, which after a
                // failed change may be a wrap for a key that was never saved).
                val current = listOf(r.keyRec, r.keyRecPrev).firstOrNull { w ->
                    w.isNotEmpty() && ring.openWithRecovery(w)?.also { it.fill(0) } != null
                }.orEmpty()
                val next = r.copy(keyRec = wrapNew(key), keyRecPrev = current)
                if (!saved.add(next)) failed++
            } catch (e: Exception) {
                failed++
            } finally {
                key.fill(0)
            }
        }
        failed to unopenable
    }

    /** True when the recovery wrap of an encrypted copy's key opens, with the current passphrase, to the same key. */
    fun keyRecovers(record: SavedFiles.Record): Boolean {
        if (!record.encrypted) return true
        val rec = record.keyRec.takeIf { it.isNotEmpty() }?.let { ring.openWithRecovery(it) } ?: return false
        val key = fileKey(record)
        return try {
            key != null && rec.contentEquals(key)
        } finally {
            rec.fill(0)
            key?.fill(0)
        }
    }

    /**
     * Wraps every encrypted copy's key for the current recovery passphrase (rule 5), deleted
     * originals' copies included: those with no recovery wrap yet, and those still wrapped for
     * an earlier passphrase. Returns (wrapped now, could not).
     */
    fun rewrapKeys(): Pair<Int, Int> = synchronized(LOCK) {
        var done = 0
        var failed = 0
        for (r in saved.latest().first.values) {
            if (!r.encrypted || (!r.inVault && r.state != SavedFiles.State.TRASHED) || keyRecovers(r)) continue
            // Review of #41, finding 6: a copy no key opens cannot be helped by any passphrase; it is not
            // counted as failed, so it does not block every backup.
            val key = fileKey(r) ?: continue
            val rec = ring.wrapForRecovery(key)
            key.fill(0)
            if (rec != null && saved.add(r.copy(keyRec = rec))) done++ else failed++
        }
        done to failed
    }

    /**
     * F1/H2: encrypted copies whose Keystore wrap no longer opens get a new one from their recovery
     * wrap (after [KeyRing.unlock]). Returns (repaired, still not opening with either wrap).
     */
    fun repairFileKeys(): Pair<Int, Int> = synchronized(LOCK) {
        var repaired = 0
        var stranded = 0
        val copies = saved.latest().first.values.filter { it.encrypted && (it.inVault || it.state == SavedFiles.State.TRASHED) }
        val broken = copies.filter { r -> r.keyKs.isEmpty() || runCatching { fileBox.open(KeyRing.unb64(r.keyKs)).fill(0) }.isFailure }
        // The file key is shared by every copy: it may be replaced only when no copy still opens with it
        // and none depends on it alone (no recovery wrap). Else a seal error just counts the copy (rule 8).
        val mayReplace = broken.size == copies.size && copies.all { it.keyRec.isNotEmpty() }
        for (r in broken) {
            val key = r.keyRec.takeIf { it.isNotEmpty() }?.let { ring.openWithRecovery(it) }
                ?: r.keyRecPrev.takeIf { it.isNotEmpty() }?.let { ring.openWithRecovery(it) }
            if (key == null) {
                stranded++
                continue
            }
            try {
                val sealed = if (mayReplace) fileBox.sealReplacingDeadKey(key)
                else fileBox.seal(key).also { if (!fileBox.open(it).contentEquals(key)) throw IllegalStateException("the new wrap did not open") }
                if (saved.add(r.copy(keyKs = KeyRing.b64(sealed)))) repaired++ else stranded++
            } catch (e: Exception) {
                stranded++
            } finally {
                key.fill(0)
            }
        }
        repaired to stranded
    }

    /** Encrypted copies whose key opens with neither wrap now. Counts only; reads no file. */
    fun strandedFileKeys(): Int = synchronized(LOCK) {
        saved.latest().first.values.count { r ->
            r.encrypted && (r.inVault || r.state == SavedFiles.State.TRASHED) && (fileKey(r)?.also { it.fill(0) } == null)
        }
    }

    // ---------------------------------------------------------------- T9: moving, re-saving and the Trash

    enum class Moved { SAME, MOVED, RESAVED, FAILED }

    /** What [tidy] did: copies moved to their new folder or name, re-saved in the other form, or left as they were. */
    class Tidy(val moved: Int, val resaved: Int, val failed: Int, val unfinished: Boolean = false) {
        operator fun plus(o: Tidy) = Tidy(moved + o.moved, resaved + o.resaved, failed + o.failed, unfinished || o.unfinished)
    }

    /**
     * Puts every saved copy where it belongs now (after a Settings change: a member or category
     * renamed or removed, a category's "Encrypted" switch, a document moved or renamed, a group
     * renamed, merged or filed). A copy in a group that was split up goes to `Other/Unsorted`.
     * Copies outside the current vault folder are left alone. Nothing is ever lost: see [relocate].
     */
    fun tidy(deadlineMillis: Long = Long.MAX_VALUE, isStopped: () -> Boolean = { false }): Tidy {
        val plans = plans().associateBy { it.path to it.key }
        val unsorted = groups()?.unsorted.orEmpty().toSet()
        val root = vaultRoot()
        releaseKept(root)
        var moved = 0
        var resaved = 0
        var failed = 0
        for (r in saved.latest().first.values) {
            if (!r.inVault || !isInside(File(r.saved), root)) continue
            if (System.currentTimeMillis() >= deadlineMillis || isStopped()) return Tidy(moved, resaved, failed, unfinished = true)
            val plan = plans[r.path to r.key]
            val (folder, name, enc) = when {
                plan != null -> Triple(plan.folder!!, plan.fileName!!, encrypted(plan.category))
                r.path in unsorted && File(r.saved).parentFile?.parentFile?.name == Folders.OTHER && File(r.saved).parentFile?.name != Folders.UNSORTED ->
                    Triple("${Folders.OTHER}/${Folders.UNSORTED}", File(r.saved).name.removeSuffix(ENCRYPTED_EXT), encrypted(null))
                else -> continue
            }
            when (relocate(r, folder, name, enc)) {
                Moved.MOVED -> moved++
                Moved.RESAVED -> resaved++
                Moved.FAILED -> failed++
                Moved.SAME -> Unit
            }
        }
        return Tidy(moved, resaved, failed)
    }

    /**
     * F1/M2, L4: copies kept until a backup held the new key are removed once one does: a plain
     * copy left when its category became encrypted (still in the vault, same fingerprint), and a
     * shared or scanned document's inbox copy.
     */
    fun releaseKept(root: File = vaultRoot()) = synchronized(LOCK) {
        val records = saved.latest().first.values
        // Audit hardening: a path that is now some record's saved copy is never removed as a leftover.
        val savedPaths = records.filter { it.inVault || it.state == SavedFiles.State.TRASHED }.map { it.saved }.toSet()
        for (r in records) {
            if (r.leftover.isNotEmpty() && r.inVault && backedUp(r)) {
                val old = File(r.leftover)
                val same = old.isFile && isInside(old, root) && old.path != r.saved && old.path !in savedPaths &&
                    runCatching { sha256Of(old) == r.leftoverSha }.getOrDefault(false)
                // Gone already, or no longer the same file: nothing to remove, the mark is cleared.
                if (!old.exists() || !same || old.delete()) saved.add(r.copy(leftover = "", leftoverSha = ""))
            } else if (r.state == SavedFiles.State.SAVED && inbox != null && isInside(File(r.path), inbox)) {
                releaseShared(r, File(r.path))
            }
        }
    }

    /**
     * Moves one saved copy to [folder]/[fileName], encrypted or not. In the same form it is one
     * rename on the same storage. In the other form it is written anew (decrypted, or encrypted
     * under a new data key wrapped twice), read back and checked against the recorded
     * fingerprint, recorded, and only then is the old copy removed. On any failure the old copy
     * stays exactly as it was. PC (Prompt 9): a copy saved from an unlocked password PDF is a
     * normal file like every other (owner, 17 Nov 2026), so it is not encrypted when it moves.
     */
    fun relocate(record: SavedFiles.Record, folder: String, fileName: String, encrypt: Boolean): Moved {
        val root = vaultRoot()
        val dir = File(root, safePath(folder))
        val wanted = safeName(fileName) + if (encrypt) ENCRYPTED_EXT else ""
        if (record.encrypted == encrypt && fits(File(record.saved), dir, wanted)) return Moved.SAME
        return synchronized(LOCK) {
            val r = saved.latest().first[record.id]?.takeIf { it.inVault } ?: return Moved.FAILED
            if (r.encrypted == encrypt && fits(File(r.saved), dir, wanted)) return Moved.SAME
            try {
                moveOne(r, root, dir, wanted, encrypt)
            } catch (e: Exception) {
                Moved.FAILED
            } catch (e: OutOfMemoryError) {
                Moved.FAILED
            }
        }
    }

    private fun moveOne(r: SavedFiles.Record, root: File, dir: File, wanted: String, encrypt: Boolean): Moved {
        val old = File(r.saved)
        if (!old.isFile || old.length() != r.savedSize) return Moved.FAILED
        if (!dir.isDirectory && !dir.mkdirs()) return Moved.FAILED
        if (!isInside(dir, root)) return Moved.FAILED
        noMedia(root, dir)
        val target = freeName(dir, wanted)
        val now = System.currentTimeMillis()
        if (r.encrypted == encrypt) {
            if (!moveRaw(old, target)) return Moved.FAILED
            // savedAt moves on: a backup made before this move still points at the old place.
            if (saved.add(r.copy(saved = target.path, savedAt = now))) return Moved.MOVED
            moveRaw(target, old)
            return Moved.FAILED
        }
        if (dir.usableSpace < r.plainSize * 2 + MIN_FREE) return Moved.FAILED
        val temp = File(dir, ".fv-${UUID.randomUUID()}.part")
        val oldKey = if (r.encrypted) fileKey(r) ?: return Moved.FAILED else null
        val newKey = if (encrypt) Fvt1.newKey() else null
        try {
            FileOutputStream(temp).use { out ->
                if (oldKey != null) {
                    // Android checks the whole file before giving any of it back: it is in memory anyway.
                    val plain = ByteArrayOutputStream()
                    FileInputStream(old).use { Fvt1.decrypt(it, plain, oldKey) }
                    ByteArrayInputStream(plain.toByteArray()).use { copyHashing(it, out) }
                } else {
                    FileInputStream(old).use { Fvt1.encrypt(it, out, newKey!!) }
                }
                out.fd.sync()
            }
            if (target.exists() || !temp.renameTo(target)) return Moved.FAILED
            val keyKs = newKey?.let { KeyRing.b64(fileBox.seal(it)) }.orEmpty()
            val keyRec = newKey?.let { ring.wrapForRecovery(it) }.orEmpty()
            // F1/M2: a plain copy whose original was deleted is the only copy that opens without a key.
            // It stays until a backup holds the new key ([tidy] removes it then); otherwise it goes now.
            // Also when the original was removed outside the app, or changed since (review of #39).
            val original = File(r.path)
            val keepOld = encrypt && !r.encrypted &&
                (r.state == SavedFiles.State.DELETED || !original.isFile || original.length() != r.originalSize)
            // F1/A27: an earlier kept plain copy is never forgotten. Going back to plain, it is the same content
            // as the new, checked plain copy, so it goes once that is recorded; otherwise its mark carries on.
            val earlier = File(r.leftover).takeIf { r.leftover.isNotEmpty() }
            val dropEarlier = !encrypt && earlier != null && earlier.isFile && isInside(earlier, root) && earlier.path != target.path &&
                r.leftoverSha == r.sha256 && runCatching { sha256Of(earlier) == r.leftoverSha }.getOrDefault(false)
            val next = r.copy(
                saved = target.path, encrypted = encrypt, savedSize = target.length(), keyKs = keyKs, keyRec = keyRec, savedAt = now,
                leftover = when {
                    keepOld -> old.path
                    dropEarlier -> ""
                    else -> r.leftover
                },
                leftoverSha = when {
                    keepOld -> r.sha256
                    dropEarlier -> ""
                    else -> r.leftoverSha
                }
            )
            val checked = verifySaved(next) && (keyRec.isEmpty() || ring.openWithRecovery(keyRec)?.contentEquals(newKey) == true)
            if (!checked || !saved.add(next)) {
                target.delete()
                return Moved.FAILED
            }
            // The new copy is checked and recorded: the old one (this app's own copy) goes, unless kept above.
            if (!keepOld) old.delete()
            if (dropEarlier) earlier?.delete()
            return Moved.RESAVED
        } finally {
            temp.delete()
            oldKey?.fill(0)
            newKey?.fill(0)
        }
    }

    /** Removes a saved copy from its folder into `<vault>/Trash` for [TRASH_DAYS] days. The original is not touched. */
    fun trash(id: String): Boolean = synchronized(LOCK) {
        val r = saved.latest().first[id]?.takeIf { it.inVault } ?: return false
        val old = File(r.saved)
        if (!old.isFile) return false
        val root = vaultRoot()
        val dir = File(root, TRASH)
        if (!dir.isDirectory && !dir.mkdirs()) return false
        noMedia(root, dir)
        val target = freeName(dir, old.name)
        if (!moveRaw(old, target)) return false
        // F1/A26: a plain copy still kept for this document goes into the Trash with it (same fingerprint).
        val kept = File(r.leftover).takeIf {
            r.leftover.isNotEmpty() && it.isFile && isInside(it, root) && runCatching { sha256Of(it) == r.leftoverSha }.getOrDefault(false)
        }
        val keptTarget = kept?.let { k -> freeName(dir, k.name).takeIf { k.renameTo(it) } }
        val ok = saved.add(
            r.copy(
                state = SavedFiles.State.TRASHED, saved = target.path, trashedAt = System.currentTimeMillis(), trashedFrom = old.path,
                before = r.state.name, leftover = keptTarget?.path ?: r.leftover
            )
        )
        if (!ok) {
            moveRaw(target, old)
            if (keptTarget != null && kept != null) keptTarget.renameTo(kept)
        }
        ok
    }

    /** "Put back": the copy returns to the folder it was removed from, in the state it had. */
    fun putBack(id: String): Boolean = synchronized(LOCK) {
        val r = saved.latest().first[id]?.takeIf { it.state == SavedFiles.State.TRASHED } ?: return false
        val inTrash = File(r.saved)
        if (!inTrash.isFile) return false
        val from = File(r.trashedFrom)
        val dir = from.parentFile ?: return false
        if (!dir.isDirectory && !dir.mkdirs()) return false
        val target = freeName(dir, from.name)
        if (!moveRaw(inTrash, target)) return false
        val state = runCatching { SavedFiles.State.valueOf(r.before) }.getOrNull()?.takeIf { it == SavedFiles.State.DELETED } ?: SavedFiles.State.SAVED
        // Review of #46: a kept plain copy that went into the Trash with it comes back beside it (same fingerprint).
        val kept = File(r.leftover).takeIf {
            r.leftover.isNotEmpty() && it.isFile && isInside(it, File(vaultRoot(), TRASH)) &&
                runCatching { sha256Of(it) == r.leftoverSha }.getOrDefault(false)
        }
        val keptBack = kept?.let { k -> freeName(dir, k.name).takeIf { k.renameTo(it) } }
        val ok = saved.add(
            r.copy(state = state, saved = target.path, trashedAt = 0, trashedFrom = "", before = "", leftover = keptBack?.path ?: r.leftover)
        )
        if (!ok) {
            moveRaw(target, inTrash)
            if (keptBack != null && kept != null) keptBack.renameTo(kept)
        }
        ok
    }

    /** Copies in the Trash for [TRASH_DAYS] days or more are erased. Returns how many. */
    fun eraseExpired(now: Long = System.currentTimeMillis()): Int = synchronized(LOCK) {
        var erased = 0
        val trash = File(vaultRoot(), TRASH)
        for (r in saved.latest().first.values) {
            if (r.state != SavedFiles.State.TRASHED || now - r.trashedAt < TRASH_DAYS * DAY_MS) continue
            val file = File(r.saved)
            // F1/L5: only the very file put in the Trash: inside it, and the size recorded then.
            if (file.exists() && (!isInside(file, trash) || file.length() != r.savedSize)) continue
            if (file.exists() && !file.delete()) continue
            // F1/A26: and its kept plain copy, when it is in the Trash with the same fingerprint.
            File(r.leftover).takeIf {
                r.leftover.isNotEmpty() && it.isFile && isInside(it, trash) && runCatching { sha256Of(it) == r.leftoverSha }.getOrDefault(false)
            }?.delete()
            if (saved.add(r.copy(state = SavedFiles.State.ERASED))) erased++
        }
        erased
    }

    /** One rename on the same storage; else a copy whose bytes are compared before the old file goes. */
    private fun moveRaw(from: File, to: File): Boolean {
        if (to.exists()) return false
        if (from.renameTo(to)) return true
        return try {
            FileInputStream(from).use { input -> FileOutputStream(to).use { out -> copyHashing(input, out); out.fd.sync() } }
            if (to.length() == from.length() && sha256Of(to) == sha256Of(from)) {
                from.delete()
                true
            } else {
                to.delete()
                false
            }
        } catch (e: Exception) {
            to.delete()
            false
        }
    }

    fun counts(): Counts {
        val (latest, bad) = saved.latest()
        val records = latest.values
        val kept = records.filter { it.state == SavedFiles.State.SAVED || it.state == SavedFiles.State.DELETED }
        // A failure that was later saved is not counted as failed.
        val savedKeys = kept.map { it.path to it.key }.toSet()
        val failed = records.filter { it.state == SavedFiles.State.FAILED && (it.path to it.key) !in savedKeys }
            .distinctBy { it.path to it.key }.groupingBy { it.reason.ifEmpty { "unknown" } }.eachCount()
        return Counts(
            copied = kept.size,
            verified = kept.count { it.sha256.isNotEmpty() },
            encrypted = kept.count { it.encrypted },
            deleted = records.count { it.state == SavedFiles.State.DELETED },
            waiting = waiting().size,
            waitingForPassword = reads().let { pages -> unsaved(pages).count { needsPassword(it.first, it.second) } },
            failed = failed,
            unreadable = bad
        )
    }

    private class CountingInput(private val input: InputStream) : InputStream() {
        var count = 0L
        override fun read(): Int = input.read().also { if (it >= 0) count++ }

        override fun read(b: ByteArray, off: Int, len: Int): Int = input.read(b, off, len).also { if (it > 0) count += it }

        override fun close() = input.close()
    }

    private fun copyHashing(input: InputStream, output: OutputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) break
            digest.update(buffer, 0, read)
            output.write(buffer, 0, read)
        }
        output.flush()
        return digest.digest().hex()
    }

    companion object {
        const val FILE_KEY_ALIAS = "fv_vault_files"
        /** PC: never true. */
        private const val ANDROID_GALLERY = false
        const val ENCRYPTED_EXT = ".fvt"
        /** Attempts per document before it is left for the owner (shown in the report by reason). */
        const val MAX_TRIES = 3
        private const val MIN_FREE = 50L * 1024 * 1024
        private val LOCK = Any()
        /** T9: the vault Trash folder and how long a removed copy stays there. */
        const val TRASH = "Trash"
        const val TRASH_DAYS = 30L
        const val DAY_MS = 24 * 60 * 60 * 1000L
        /** A copy is (or was) in the vault for these: not saved again. */
        private val HANDLED = setOf(SavedFiles.State.SAVED, SavedFiles.State.DELETED, SavedFiles.State.TRASHED, SavedFiles.State.ERASED)

        /** [file] is in [dir] under [wanted], or `wanted_2`, `wanted_3`… ([freeName]'s clash names). */
        fun fits(file: File, dir: File, wanted: String): Boolean {
            if (file.parentFile?.absolutePath != dir.absolutePath) return false
            if (file.name == wanted) return true
            val tail = if (wanted.endsWith(ENCRYPTED_EXT)) ENCRYPTED_EXT else ""
            val core = wanted.removeSuffix(tail)
            val dot = core.lastIndexOf('.')
            val stem = if (dot > 0) core.substring(0, dot) else core
            val ext = if (dot > 0) core.substring(dot) else ""
            return Regex(Regex.escape(stem) + "_\\d+" + Regex.escape(ext + tail)).matches(file.name)
        }

        /**
         * F1 review of #39: the one backup gate shared with [Originals.quickBlocks]. A passphrase covers
         * every key, and a backup was made after [record] was saved and after the passphrase was last set
         * (an older backup opens only with the old passphrase).
         */
        fun backupHolds(ring: KeyRing, record: SavedFiles.Record, lastBackupAt: Long): Boolean =
            ring.hasPassphrase() && ring.coverage().complete && lastBackupAt > record.savedAt && lastBackupAt >= ring.passphraseSetAt()

        /** Held while one document is saved, an original deleted, or keys wrapped again, so they never overlap. */
        fun lock(): Any = LOCK

        /**
         * PC: the destination folder is the one the owner selected (was FolderSources.vaultFolder())
         * and the read records come from the reading job (was FilterJob, ported in Prompt 3), so both
         * are passed in. There is no share inbox on the PC (was SharedInbox.dirFor).
         */
        fun forApp(context: AppContext, vaultRoot: () -> File, reads: () -> Map<String, ReadRecord>): SaveJob {
            val ring = KeyRing.forApp(context)
            val lists = VaultLists.forApp(context, ring)
            val groups = GroupStore.forApp(context, ring)
            return SaveJob(
                vaultRoot, ClassResults.forApp(context), reads,
                UnlockedCopies.forApp(context), SavedFiles.forApp(context, ring), ring, DpapiBox(FILE_KEY_ALIAS),
                { groups.load() }, null, { VaultSettings(context).lastBackupAt }
            ) { lists.catalog().isEncrypted(it) }
        }

        /**
         * Android: puts an empty `.nomedia` in [dir] and every folder above it up to [root], so the
         * gallery skips the vault. PC (Prompt 4): Windows has no such gallery, and the destination is
         * the owner's own folder, so nothing is written there besides the copies.
         */
        fun noMedia(root: File, dir: File) {
            if (!ANDROID_GALLERY) return
            var at: File? = dir
            val stop = root.absoluteFile.parentFile
            while (at != null && at.absoluteFile != stop) {
                File(at, ".nomedia").takeIf { !it.exists() }?.let { runCatching { it.createNewFile() } }
                if (at.absoluteFile == root.absoluteFile) break
                at = at.parentFile
            }
        }

        /** [name], or `name_2.ext`, `name_3.ext`… when taken (spec section 2). An encrypted copy keeps `.ext.fvt`. */
        fun freeName(dir: File, name: String): File {
            val first = File(dir, name)
            if (!first.exists()) return first
            val tail = if (name.endsWith(ENCRYPTED_EXT)) ENCRYPTED_EXT else ""
            val core = name.removeSuffix(tail)
            val dot = core.lastIndexOf('.')
            val stem = if (dot > 0) core.substring(0, dot) else core
            val ext = if (dot > 0) core.substring(dot) else ""
            var n = 2
            while (true) {
                val f = File(dir, "${stem}_$n$ext$tail")
                if (!f.exists()) return f
                n++
            }
        }

        /** Each folder name made safe: no characters Android or a computer refuses, never "." or "..". */
        fun safePath(path: String): String =
            path.split('/').filter { it.isNotBlank() }.joinToString("/") { safeName(it) }

        fun safeName(name: String): String =
            name.replace(Regex("[\\\\/:*?\"<>|\\x00-\\x1F]"), "-").trim().trim('.').ifEmpty { "_" }

        fun isInside(file: File, root: File): Boolean = try {
            val f = file.canonicalPath
            val r = root.canonicalPath
            f == r || f.startsWith(r + File.separator)
        } catch (e: IOException) {
            false
        }
    }
}
