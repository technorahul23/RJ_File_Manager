// Copied from Family Vault vault/src/main/java/com/familyvault/app/Originals.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; Originals.forApp and Recovery.forApp take
// the SaveJob as a parameter; Recovery.forApp takes the later Medical/Money stores as a parameter.
package familyvault.core

import java.io.File

/**
 * "Originals ready to delete" (T7, rule 4). After a document is saved and verified, its
 * original is a duplicate. The owner reviews each one (original location, saved location, both
 * sizes, fingerprint match, pages read) and approves the delete. Nothing is ever deleted
 * automatically, and never a saved copy: only an original the owner selected and confirmed.
 *
 * A delete is blocked unless the saved copy is there and still matches, a recovery passphrase
 * is set (and protects this copy's key), and a vault backup was made after the copy was saved
 * (and after the passphrase was last set). Just before deleting, the saved copy is read again in
 * full (decrypted, if encrypted) and the original is fingerprinted again.
 */
class Originals(
    private val job: SaveJob,
    private val ring: KeyRing,
    private val lastBackupAt: () -> Long,
    /** Deletes an original. The self-tests and the app both use [File.delete]. */
    private val remove: (File) -> Boolean = { it.delete() }
) {

    enum class Block(val label: String) {
        NO_PASSPHRASE("no recovery passphrase yet"),
        KEY_NOT_PROTECTED("its key is not protected by the passphrase yet"),
        NO_BACKUP("no vault backup made since it was saved"),
        COPY_MISSING("saved copy is missing"),
        COPY_DAMAGED("saved copy is damaged or changed"),
        ORIGINAL_GONE("original is already gone"),
        ORIGINAL_CHANGED("original changed since it was saved"),
        NOT_DELETED("Android did not delete it"),
        /** Not a block: no longer waiting (already deleted, or unknown). Nothing is done or counted. */
        NOT_WAITING("no longer waiting")
    }

    class Row(val record: SavedFiles.Record, val blocks: List<Block>) {
        val ready: Boolean get() = blocks.isEmpty()
    }

    class Outcome(val deleted: Int, val blocked: Map<Block, Int>)

    /** Every saved copy whose original is still to be deleted, with what blocks it now (quick checks, no reading). */
    fun rows(): List<Row> = job.saved.latest().first.values
        .filter { it.state == SavedFiles.State.SAVED }
        .sortedBy { it.path }
        .map { Row(it, quickBlocks(it)) }

    /** Checks that need no reading of whole files: passphrase, backup, both files there and the same size and time. */
    fun quickBlocks(r: SavedFiles.Record): List<Block> = buildList {
        if (!ring.hasPassphrase()) add(Block.NO_PASSPHRASE)
        else if (!job.keyRecovers(r) || !ring.coverage().complete) add(Block.KEY_NOT_PROTECTED)
        val backup = lastBackupAt()
        // The same backup timing as SaveJob.backupHolds (F1 review of #39).
        if (backup <= r.savedAt || backup < ring.passphraseSetAt()) add(Block.NO_BACKUP)
        val copy = File(r.saved)
        when {
            !copy.isFile -> add(Block.COPY_MISSING)
            copy.length() != r.savedSize -> add(Block.COPY_DAMAGED)
        }
        val original = File(r.path)
        when {
            !original.exists() -> add(Block.ORIGINAL_GONE)
            original.length() != r.originalSize || original.lastModified() != r.originalModified -> add(Block.ORIGINAL_CHANGED)
        }
    }

    /**
     * Deletes the originals of the saved copies [ids], which the owner selected and confirmed.
     * Each one is checked again first, in full; anything that fails a check is left as it is.
     */
    fun delete(ids: Collection<String>): Outcome {
        var deleted = 0
        val blocked = linkedMapOf<Block, Int>()
        for (id in ids.distinct()) {
            when (val block = synchronized(SaveJob.lock()) { deleteOne(id) }) {
                null -> deleted++
                Block.NOT_WAITING -> Unit
                else -> blocked.merge(block, 1, Int::plus)
            }
        }
        return Outcome(deleted, blocked)
    }

    /** Null when the original was deleted; else why not. */
    private fun deleteOne(id: String): Block? {
        val r = job.saved.latest().first[id]?.takeIf { it.state == SavedFiles.State.SAVED } ?: return Block.NOT_WAITING
        quickBlocks(r).firstOrNull()?.let { return it }
        // The saved copy, read in full: it must still have the recorded fingerprint.
        if (!job.verifySaved(r)) return Block.COPY_DAMAGED
        val original = File(r.path)
        val same = try {
            r.originalSha.isNotEmpty() && sha256Of(original) == r.originalSha
        } catch (e: Exception) {
            false
        }
        if (!same) return Block.ORIGINAL_CHANGED
        if (!remove(original) || original.exists()) return Block.NOT_DELETED
        job.saved.add(r.copy(state = SavedFiles.State.DELETED, deletedAt = System.currentTimeMillis()))
        return null
    }

    companion object {
        /** PC: the save job is passed in (its factory needs the destination folder, see SaveJob.forApp). */
        fun forApp(context: AppContext, saveJob: SaveJob): Originals {
            val settings = VaultSettings(context)
            return Originals(saveJob, KeyRing.forApp(context), { settings.lastBackupAt })
        }
    }
}

/**
 * Recovery first (T7, rule 5): seals every store again under a recoverable data key and adds
 * the recovery wrap to every key, so the passphrase alone opens everything: encrypted files,
 * the password list (T5), unlocked copies, members, identifiers and rules (T6), sorting
 * results and the list of saved files.
 */
class Recovery(
    private val ring: KeyRing,
    private val members: Members,
    private val rules: OwnerRules,
    private val results: ClassResults,
    private val passwords: PdfPasswords,
    private val copies: UnlockedCopies,
    private val job: SaveJob,
    /** Stores added later (M1 medical values), each sealed again with the rest. */
    private val laterStores: List<() -> Boolean> = emptyList()
) {

    /** What [protectAll] did. Counts only. */
    class Protected(val storesFailed: Int, val copiesResealed: Int, val copiesFailed: Int, val fileKeys: Int, val fileKeysFailed: Int, val coverage: KeyRing.Coverage) {
        val complete: Boolean get() = storesFailed == 0 && copiesFailed == 0 && fileKeysFailed == 0 && coverage.complete
    }

    /** F1/M1: a key the current passphrase protects does not open now, so the passphrase was not changed. */
    class KeysLocked : Exception("some keys cannot be opened")

    /**
     * Sets the passphrase (slow: 600,000 rounds), then protects everything stored so far. Null when
     * it could not be set. F1/M1: when it replaces one, [current] (already checked by the caller)
     * first repairs keys the Keystore lost ([unlock]); if any key still does not open, nothing is
     * changed and [KeysLocked] is thrown, so no key is left with a wrap no passphrase opens.
     */
    fun setPassphrase(passphrase: CharArray, current: CharArray? = null): Protected? {
        if (current != null && ring.needsUnlock()) unlock(current)
        if (ring.hasPassphrase()) job.repairFileKeys()
        // F1/A5: every encrypted copy's key is wrapped for the new passphrase before the key list changes,
        // while the old one still opens it; a copy that cannot be wrapped stops the change. Copies no key
        // opens now cannot be helped by any passphrase: they do not block it (counted by protectAll).
        // The save lock first, then the key list's own, as everywhere else.
        val set = synchronized(SaveJob.lock()) {
            ring.setPassphrase(passphrase, before = { wrapNew -> job.wrapFileKeysFor(wrapNew).first == 0 })
        }
        if (!set) {
            // Review of #41: the hook may have written wraps for a key that was never saved. Each copy gets a
            // wrap for the passphrase that is still current again, so Unlock and the delete gates see it.
            runCatching { job.rewrapKeys() }
            if (ring.isUnreadable()) return null
            throw KeysLocked()
        }
        return protectAll()
    }

    /** What [unlock] did: store keys and encrypted copies' keys wrapped for this phone again, and those still locked. */
    class Unlocked(val keys: Int, val files: Int, val stillLocked: Int)

    /**
     * F1/H2: "Unlock with recovery passphrase" on this phone after its Keystore keys were lost.
     * Null when the passphrase is wrong or the key list cannot be read. Nothing is deleted.
     */
    fun unlock(passphrase: CharArray): Unlocked? {
        val ring = ring.unlock(passphrase) ?: return null
        val (files, stranded) = job.repairFileKeys()
        return Unlocked(ring.repaired, files, ring.failed + stranded)
    }

    fun protectAll(): Protected {
        val stores = listOf(members.reseal(), rules.reseal(), results.reseal(), passwords.reseal(), job.saved.reseal()) + laterStores.map { it() }
        val (copiesDone, copiesFailed) = copies.reseal()
        ring.rewrapAll()
        val (keys, keysFailed) = job.rewrapKeys()
        return Protected(stores.count { !it }, copiesDone, copiesFailed, keys, keysFailed, ring.coverage())
    }

    companion object {
        /** PC: the save job is passed in; the Medical and Money stores come with those modules later. */
        fun forApp(context: AppContext, saveJob: SaveJob, laterStores: List<() -> Boolean> = emptyList()): Recovery {
            val ring = KeyRing.forApp(context)
            return Recovery(
                ring, Members.forApp(context), OwnerRules.forApp(context), ClassResults.forApp(context),
                PdfPasswords.forApp(context), UnlockedCopies.forApp(context), saveJob, laterStores
            )
        }

        /** A strength hint for a passphrase being typed: 0 too short, 1 weak, 2 good, 3 strong. Never stored. */
        fun strength(passphrase: CharSequence): Int {
            if (passphrase.length < MIN_LENGTH) return 0
            val kinds = listOf(
                passphrase.any { it.isLowerCase() }, passphrase.any { it.isUpperCase() },
                passphrase.any { it.isDigit() }, passphrase.any { !it.isLetterOrDigit() }
            ).count { it }
            val words = passphrase.split(' ').count { it.length >= 3 }
            var score = 1
            if (passphrase.length >= 16 || words >= 4) score++
            if (kinds >= 3 || (passphrase.length >= 20 && words >= 4)) score++
            return score.coerceAtMost(3)
        }

        /** F1/A10: the backup file holds everything and may sit on a USB stick or laptop: 16, not 12. */
        const val MIN_LENGTH = 16
    }
}
