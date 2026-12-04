package familyvault.core

import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The recovery passphrase, "Unlock with recovery passphrase" and the backup file on the PC
 * (Prompt 9, rule 4). New on the PC; it drives the copied [KeyRing], [Recovery] and
 * [VaultBackup].
 *
 * - **Passphrase.** 16 or more characters, or 5 or more words ([problem]). Never stored: only
 *   a key made from it (PBKDF2-SHA256, 600,000 rounds) wraps every data key, next to the
 *   Windows (DPAPI) wrap.
 * - **Unlock.** On a new Windows account, or after Windows lost its keys, the DPAPI wraps no
 *   longer open. The passphrase opens every key again and wraps it for this account.
 * - **Backup file.** One `.fvb` file (FVB1, the phone app's format) with every store and key,
 *   openable on any PC with the passphrase alone.
 *
 * Every answer is a short code or a count; the passphrase is wiped from memory after use.
 */
class RecoveryService(
    private val dataDir: File,
    private val ring: KeyRing,
    private val recovery: Recovery,
    private val now: () -> Long = System::currentTimeMillis
) {
    private val settings = VaultSettings(AppContext(dataDir))

    /** What the Backup and recovery page shows. Counts and times only. */
    class Status(
        val hasPassphrase: Boolean,
        /** Windows can no longer open some keys: the passphrase is needed on this PC. */
        val needsUnlock: Boolean,
        /** The key list itself cannot be read (it is never written over). */
        val unreadable: Boolean,
        val keys: Int,
        val recoverable: Int,
        val passphraseSetAt: Long,
        val lastBackupAt: Long
    ) {
        /** No backup since the passphrase was set or changed. */
        val backupBehind: Boolean get() = hasPassphrase && lastBackupAt < passphraseSetAt
    }

    fun status(): Status {
        val coverage = ring.coverage()
        return Status(
            hasPassphrase = ring.hasPassphrase(),
            needsUnlock = runCatching { ring.needsUnlock() }.getOrDefault(false),
            unreadable = ring.isUnreadable(),
            keys = coverage.keys,
            recoverable = coverage.recoverable,
            passphraseSetAt = ring.passphraseSetAt(),
            lastBackupAt = settings.lastBackupAt
        )
    }

    /** What a change did: null code when it worked, with counts. */
    class Outcome(val code: String?, val count: Int = 0, val left: Int = 0) {
        val ok: Boolean get() = code == null
    }

    /**
     * Sets the passphrase, or changes it when one is set ([current] must then be the one in use).
     * Every data key is wrapped for it before this returns. Slow (600,000 rounds).
     */
    fun setPassphrase(new: CharArray, current: CharArray?): Outcome = try {
        changePassphrase(new, current)
    } finally {
        new.fill(' ')
        current?.fill(' ')
    }

    private fun changePassphrase(new: CharArray, current: CharArray?): Outcome {
        problem(String(new))?.let { return Outcome(it) }
        if (ring.isUnreadable()) return Outcome(UNREADABLE)
        if (ring.hasPassphrase()) {
            if (current == null || !ring.checkPassphrase(current)) return Outcome(WRONG_PASSPHRASE)
            if (current.contentEquals(new)) return Outcome(SAME_PASSPHRASE)
        }
        val done = try {
            recovery.setPassphrase(new, current?.takeIf { ring.hasPassphrase() })
        } catch (e: Recovery.KeysLocked) {
            return Outcome(KEYS_LOCKED)
        }
        return when {
            done == null -> Outcome(NOT_SAVED)
            !done.coverage.complete -> Outcome(PARTLY, done.coverage.recoverable, done.coverage.keys - done.coverage.recoverable)
            else -> Outcome(null, done.coverage.recoverable)
        }
    }

    /** "Unlock with recovery passphrase": every key Windows lost is opened and wrapped for this account again. */
    fun unlock(passphrase: CharArray): Outcome = try {
        if (!ring.hasPassphrase()) Outcome(NO_PASSPHRASE)
        else {
            val done = try {
                recovery.unlock(passphrase)
            } catch (e: KeyRing.NotSaved) {
                null
            }
            when {
                done == null && ring.checkPassphrase(passphrase) -> Outcome(NOT_SAVED)
                done == null -> Outcome(WRONG_PASSPHRASE)
                else -> Outcome(null, done.keys + done.files, done.stillLocked)
            }
        }
    } finally {
        passphrase.fill(' ')
    }

    /** What [backup] made: its file name (screen only) and counts. */
    class Backup(val code: String?, val file: File? = null, val stores: Int = 0, val keys: Int = 0)

    /** Writes a new backup file into [folder] (never over a file already there) and reads it back. */
    fun backup(folder: File, passphrase: CharArray): Backup = try {
        if (!ring.hasPassphrase()) Backup(NO_PASSPHRASE)
        else if (!folder.isDirectory) Backup(NO_FOLDER)
        else if (SaveJob.isInside(folder, dataDir)) Backup(INSIDE_APP_DATA)
        else {
            // Keys made since the last change get their recovery wrap first.
            ring.rewrapAll()
            val target = freeName(folder, "RJ File Manager backup ${SimpleDateFormat("yyyy-MM-dd HHmm", Locale.US).format(Date(now()))}")
            try {
                val made = VaultBackup(dataDir, ring).write(target, passphrase)
                settings.lastBackupAt = made.createdAt
                Backup(null, made.file, made.stores, made.keys)
            } catch (e: VaultBackup.Problem) {
                Backup(e.code)
            }
        }
    } finally {
        passphrase.fill(' ')
    }

    companion object {
        const val MIN_LENGTH = Recovery.MIN_LENGTH
        const val MIN_WORDS = 5

        // Codes (the screens turn them into words).
        const val TOO_SHORT = "TOO_SHORT"
        const val TOO_SIMPLE = "TOO_SIMPLE"
        const val WRONG_PASSPHRASE = VaultBackup.WRONG_PASSPHRASE
        const val SAME_PASSPHRASE = "SAME_PASSPHRASE"
        const val NO_PASSPHRASE = VaultBackup.NO_PASSPHRASE
        const val NOT_SAVED = "NOT_SAVED"
        const val KEYS_LOCKED = "KEYS_LOCKED"
        const val PARTLY = "PARTLY"
        const val UNREADABLE = "UNREADABLE"
        const val NO_FOLDER = "NOT_A_FOLDER"
        const val INSIDE_APP_DATA = "INSIDE_APP_DATA"

        /** Words of 2 or more letters or digits, as typed with spaces between them. */
        fun words(text: String): Int = text.trim().split(Regex("\\s+")).count { w -> w.count { it.isLetterOrDigit() } >= 2 }

        /**
         * Why [passphrase] is not good enough, or null. Rule (said plainly on screen): 16 or more
         * characters, or 5 or more words. Also refused: fewer than 6 different characters
         * ("aaaaaaaaaaaaaaaa", "1212121212121212").
         */
        fun problem(passphrase: String): String? {
            val long = passphrase.length >= MIN_LENGTH
            if (!long && words(passphrase) < MIN_WORDS) return TOO_SHORT
            if (passphrase.filterNot { it.isWhitespace() }.toSet().size < 6) return TOO_SIMPLE
            return null
        }

        /** `<base>.fvb`, or `<base> 2.fvb` and so on: never an existing name. */
        fun freeName(folder: File, base: String): File {
            var f = File(folder, base + VaultBackup.EXTENSION)
            var n = 2
            while (f.exists()) f = File(folder, "$base ${n++}${VaultBackup.EXTENSION}")
            return f
        }

        /** Backup files in [folder], newest first (names for the screen only). */
        fun backupsIn(folder: File): List<File> =
            folder.listFiles()?.filter { it.isFile && it.name.endsWith(VaultBackup.EXTENSION, ignoreCase = true) }
                ?.sortedByDescending { it.lastModified() }.orEmpty()
    }
}
