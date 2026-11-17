// Copied from Family Vault vault/src/main/java/com/familyvault/app/VaultBackup.kt at commit fecaf51;
// changes: package name; KeystoreBox -> DpapiBox; the search index is not in a PC backup (the
// PC's index is rebuilt from the documents) and a phone backup's index (`.db`) is skipped on
// restore; names outside `secrets/` are refused as before; the set-aside list holds the PC's
// own folders (secrets, duplicates, unlocked, holding-index, junk, photos, search);
// isFresh() no longer looks for the phone's index; renameTo -> replaceFrom / Files.move;
// an OutOfMemoryError while making or reading a backup becomes a Problem (review A13).
package familyvault.core

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom

/**
 * "Make a backup file" (rule 4): one encrypted file holding the sealed stores (members and
 * identifiers, the owner's rules, sorting results, PDF passwords, settings, the list of copies
 * made) and every store's data key, all wrapped with the recovery key. Not the documents
 * themselves: sorted copies are ordinary files in the owner's folder.
 *
 * Restorable on another PC, or another Windows account, with the passphrase alone ([restore]);
 * no DPAPI key is needed.
 *
 * Layout (FVB1, the same as the phone app's): "FVB1" | iterations | salt | time made | wrapped
 * backup key | encrypted contents. The first four are bound into both encryptions, so a changed
 * header is noticed.
 */
class VaultBackup(
    /** The app's data folder, holding `secrets/`. */
    private val appDir: File,
    private val ring: KeyRing
) {

    class Made(val file: File, val createdAt: Long, val stores: Int, val keys: Int)

    class Contents(val createdAt: Long, val files: Map<String, ByteArray>, val keys: JSONObject, val recoveryKey: ByteArray)

    /** A plain reason, as a code the screens turn into words. Nothing was deleted. */
    class Problem(val code: String) : Exception(code)

    /**
     * Writes the backup to [target] after checking [passphrase], reads it back, and checks every
     * store came back the same. Throws [Problem]; nothing is deleted.
     */
    fun write(target: File, passphrase: CharArray): Made {
        if (!ring.hasPassphrase()) throw Problem(NO_PASSPHRASE)
        try {
            // One snapshot while no copy is being made, so every record written before [createdAt]
            // is in it. Stores first, then keys: keys are only ever added, so none a store needs is missed.
            val (files, keys, createdAt) = synchronized(SaveJob.lock()) {
                val files = storeFiles()
                val keys = ring.backupKeys() ?: throw Problem(KEYS_NOT_PROTECTED)
                Triple(files, keys, System.currentTimeMillis())
            }
            // Every store must be sealed under a recoverable key, or the backup could not be opened elsewhere.
            val old = files.filter { (name, bytes) -> !name.endsWith(".log") && !RecoverableBox.isCurrentFormat(bytes) }
            if (old.isNotEmpty()) throw Problem(KEYS_NOT_PROTECTED)

            val salt = KeyRing.unb64(keys.getString("salt"))
            val iterations = keys.getInt("iterations")
            val rk = KeyRing.deriveKey(passphrase, salt, iterations)
            val backupKey = ByteArray(32).also { random.nextBytes(it) }
            try {
                if (!KeyRing.isRecoveryKey(rk, keys.getString("check"))) throw Problem(WRONG_PASSPHRASE)
                val header = header(iterations, salt, createdAt)
                val payload = JSONObject().put("createdAt", createdAt).put("keys", keys)
                    .put("files", JSONObject().apply { for ((name, bytes) in files) put(name, KeyRing.b64(bytes)) })
                    .toString().toByteArray(Charsets.UTF_8)
                val wrappedKey = KeyRing.wrap(backupKey, rk, header)
                val body = KeyRing.wrap(payload, backupKey, header)
                target.parentFile?.mkdirs()
                if (target.exists()) throw Problem(NOT_SAVED)
                val temp = File(target.path + ".tmp")
                FileOutputStream(temp).use { out ->
                    DataOutputStream(out).apply {
                        write(header)
                        writeInt(wrappedKey.size)
                        write(wrappedKey)
                        writeInt(body.size)
                        write(body)
                        flush()
                    }
                    out.fd.sync()
                }
                try {
                    // Never over an existing file: the move fails if one appeared meanwhile.
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE)
                } catch (e: Exception) {
                    temp.delete()
                    throw Problem(NOT_SAVED)
                }
                // Read back with the passphrase, as another PC would.
                val back = FileInputStream(target).use { read(it, passphrase) }
                back.recoveryKey.fill(0)
                val same = back.files.keys == files.keys && files.all { (name, bytes) -> back.files[name]?.contentEquals(bytes) == true } &&
                    back.keys.toString() == keys.toString()
                if (!same) throw Problem(READ_BACK_DIFFERS)
                return Made(target, createdAt, files.size, keys.getJSONObject("keys").length())
            } finally {
                rk.fill(0)
                backupKey.fill(0)
            }
        } catch (e: OutOfMemoryError) {
            throw Problem(TOO_BIG)
        }
    }

    /**
     * The stores to back up, by their path under [appDir]: sealed files and logs directly in
     * `secrets/`, not the scratch or set-aside ones, and not the kept texts (`secrets/texts/`,
     * made again by reading).
     */
    fun storeFiles(): Map<String, ByteArray> {
        val dir = File(appDir, SECRETS)
        val out = sortedMapOf<String, ByteArray>()
        dir.listFiles()?.filter { f ->
            f.isFile && (f.name.endsWith(".bin") || f.name.endsWith(".log") || f.name.endsWith(".log.key"))
        }?.forEach { out["$SECRETS/${it.name}"] = it.readBytes() }
        return out
    }

    companion object {
        private val MAGIC = "FVB1".toByteArray(Charsets.US_ASCII)
        const val SECRETS = "secrets"
        /** The file ending of a backup file, as on the phone. */
        const val EXTENSION = ".fvb"
        private const val DB = ".db"
        private const val MAX_BYTES = 256 * 1024 * 1024
        private val random = SecureRandom()

        // Problem codes (the screens turn them into words).
        const val NO_PASSPHRASE = "NO_PASSPHRASE"
        const val KEYS_NOT_PROTECTED = "KEYS_NOT_PROTECTED"
        const val WRONG_PASSPHRASE = "WRONG_PASSPHRASE"
        const val NOT_SAVED = "NOT_SAVED"
        const val READ_BACK_DIFFERS = "READ_BACK_DIFFERS"
        const val TOO_BIG = "TOO_BIG"
        const val NOT_A_BACKUP = "NOT_A_BACKUP"
        const val DAMAGED = "DAMAGED"
        const val HAS_DATA = "HAS_DATA"
        const val KEYS_NOT_RESTORED = "KEYS_NOT_RESTORED"
        const val NOT_SET_ASIDE = "NOT_SET_ASIDE"

        private fun header(iterations: Int, salt: ByteArray, createdAt: Long): ByteArray =
            ByteArrayOutputStream().also { bytes ->
                DataOutputStream(bytes).apply {
                    write(MAGIC)
                    writeInt(iterations)
                    writeShort(salt.size)
                    write(salt)
                    writeLong(createdAt)
                    flush()
                }
            }.toByteArray()

        /**
         * Opens a backup with [passphrase]. Throws [Problem] WRONG_PASSPHRASE when the passphrase is
         * wrong or the file was changed, NOT_A_BACKUP or DAMAGED otherwise. Writes nothing.
         */
        fun read(input: InputStream, passphrase: CharArray): Contents {
            try {
                val data = DataInputStream(input)
                val magic = ByteArray(4).also { data.readFully(it) }
                if (!magic.contentEquals(MAGIC)) throw Problem(NOT_A_BACKUP)
                val iterations = data.readInt()
                if (iterations !in 10_000..10_000_000) throw Problem(DAMAGED)
                val saltSize = data.readUnsignedShort()
                if (saltSize !in 8..64) throw Problem(DAMAGED)
                val salt = ByteArray(saltSize).also { data.readFully(it) }
                val createdAt = data.readLong()
                val wrappedSize = data.readInt()
                if (wrappedSize !in 1..1024) throw Problem(DAMAGED)
                val wrappedKey = ByteArray(wrappedSize).also { data.readFully(it) }
                val bodySize = data.readInt()
                if (bodySize !in 1..MAX_BYTES) throw Problem(DAMAGED)
                val body = ByteArray(bodySize).also { data.readFully(it) }

                val header = header(iterations, salt, createdAt)
                val rk = KeyRing.deriveKey(passphrase, salt, iterations)
                val backupKey = try {
                    KeyRing.unwrap(wrappedKey, rk, header)
                } catch (e: Exception) {
                    rk.fill(0)
                    throw Problem(WRONG_PASSPHRASE)
                }
                val payload = try {
                    JSONObject(String(KeyRing.unwrap(body, backupKey, header), Charsets.UTF_8))
                } catch (e: Exception) {
                    rk.fill(0)
                    throw Problem(DAMAGED)
                } finally {
                    backupKey.fill(0)
                }
                val files = linkedMapOf<String, ByteArray>()
                val list = payload.getJSONObject("files")
                for (name in list.keys()) files[name] = KeyRing.unb64(list.getString(name))
                return Contents(createdAt, files, payload.getJSONObject("keys"), rk)
            } catch (e: Problem) {
                throw e
            } catch (e: OutOfMemoryError) {
                throw Problem(TOO_BIG)
            } catch (e: java.io.EOFException) {
                throw Problem(DAMAGED)
            } catch (e: org.json.JSONException) {
                throw Problem(DAMAGED)
            }
        }

        class Restored(val createdAt: Long, val stores: Int, val keys: Int, val setAside: Boolean)

        /**
         * Restores a backup into [appDir] (a new PC or Windows account, or a fresh folder in the
         * self-test) with the passphrase alone: the key ring is rebuilt at [ringFile] with this
         * PC's DPAPI keys ([boxFor]), and the stores are written back. Refused, with nothing
         * written, when the passphrase is wrong or [appDir] already holds data with a passphrase
         * or copies made: nothing is ever written over. Anything fresher is set aside first
         * ([isFresh]), never deleted. A phone backup restores the stores both apps share; the
         * phone's search index is skipped.
         */
        fun restore(input: InputStream, passphrase: CharArray, appDir: File, ringFile: File, boxFor: (String) -> DpapiBox): Restored {
            val contents = read(input, passphrase)
            try {
                for (name in contents.files.keys) {
                    if (name.contains("..") || name.contains('\\') || name.contains(':') || !name.startsWith("$SECRETS/")) throw Problem(DAMAGED)
                }
                val wanted = contents.files.filterKeys { !it.endsWith(DB) }
                val taken = wanted.keys.map { File(appDir, it) }.filter { it.exists() } + listOf(ringFile).filter { it.exists() }
                var setAside = false
                if (taken.isNotEmpty()) {
                    // A new PC makes a key list and small stores before the owner restores (settings,
                    // the first look at a page). Data that fresh is set aside, never deleted.
                    if (!isFresh(appDir, ringFile)) throw Problem(HAS_DATA)
                    setAside(appDir, ringFile)
                    setAside = true
                }
                KeyRing.forget(ringFile)
                if (!KeyRing.restore(ringFile, contents.keys, contents.recoveryKey, boxFor, System.currentTimeMillis())) {
                    throw Problem(KEYS_NOT_RESTORED)
                }
                for ((name, bytes) in wanted) {
                    val target = File(appDir, name)
                    target.parentFile?.mkdirs()
                    val temp = File(target.path + ".tmp")
                    FileOutputStream(temp).use {
                        it.write(bytes)
                        it.fd.sync()
                    }
                    if (!target.replaceFrom(temp)) throw Problem(NOT_SAVED)
                }
                return Restored(contents.createdAt, wanted.size, contents.keys.getJSONObject("keys").length(), setAside)
            } finally {
                contents.recoveryKey.fill(0)
            }
        }

        /**
         * What is here was made before any real use: no recovery passphrase and no copy made.
         * Read without opening anything (no key is needed to tell).
         */
        fun isFresh(appDir: File, ringFile: File): Boolean {
            val ringFresh = !ringFile.exists() || runCatching { !JSONObject(ringFile.readText(Charsets.UTF_8)).has("recovery") }.getOrDefault(false)
            val noCopies = File(appDir, "$SECRETS/vault-saved.log").let { !it.exists() || it.length() == 0L }
            return ringFresh && noCopies
        }

        /** Folders sealed with the key list: set aside together with it. */
        val SEALED_FOLDERS = listOf(SECRETS, "duplicates", "unlocked", "holding-index", "junk", "photos", "search")

        /**
         * Moves the sealed folders and the key list into `restore-set-aside-<time>/` under
         * [appDir] (moves only, nothing deleted). Everything is moved back if one move fails.
         */
        private fun setAside(appDir: File, ringFile: File) {
            val dir = File(appDir, "restore-set-aside-${System.currentTimeMillis()}").apply { mkdirs() }
            val moves = (SEALED_FOLDERS.map { File(appDir, it) to File(dir, it) } +
                listOf(ringFile to File(dir, "keys/${ringFile.name}"))).filter { it.first.exists() }
            val done = mutableListOf<Pair<File, File>>()
            for ((from, to) in moves) {
                to.parentFile?.mkdirs()
                val moved = runCatching { Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE) }.isSuccess
                if (!moved) {
                    done.asReversed().forEach { (f, t) -> runCatching { Files.move(t.toPath(), f.toPath(), StandardCopyOption.ATOMIC_MOVE) } }
                    throw Problem(NOT_SET_ASIDE)
                }
                done += from to to
            }
        }
    }
}
