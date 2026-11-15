// Copied from Family Vault vault/src/main/java/com/familyvault/app/SealedStore.kt at commit ae75b70;
// changes: package name; android.util.Base64 -> java.util.Base64; temp.renameTo(file) ->
// file.replaceFrom(temp) where a file is replaced (Windows rename does not replace).
package familyvault.core

import java.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * One small JSON document kept in app storage (excluded from backup), sealed whole with a
 * [SecretBox]: since T7 a [RecoverableBox], so the recovery passphrase opens it too. For
 * members, identifiers and the owner's rules until the SQLCipher database exists.
 *
 * A file that cannot be opened is reported ([isUnreadable]) and never deleted or saved over;
 * [save] sets it aside under a new name first (rule 8).
 */
class SealedJson(private val file: File, private val box: SecretBox) {

    fun exists(): Boolean = file.exists()

    fun isUnreadable(): Boolean = file.exists() && load() == null

    /** The document, an empty one when there is no file yet, or null when it cannot be opened. */
    fun load(): JSONObject? = try {
        if (file.exists()) JSONObject(String(box.open(file.readBytes()), Charsets.UTF_8)) else JSONObject()
    } catch (e: Exception) {
        null
    }

    /**
     * T7: a file sealed before the key ring existed is sealed again under its recoverable data
     * key ([RecoverableBox]). True when there is nothing to do or it was done; false when the
     * file cannot be opened (it is left exactly as it is).
     */
    fun reseal(): Boolean = synchronized(this) {
        if (!file.exists() || box.isCurrent(file.readBytes())) return true
        val state = load() ?: return false
        save(state)
    }

    fun save(state: JSONObject): Boolean = synchronized(this) {
        try {
            if (file.exists() && load() == null) {
                // Never written over: kept under a new name for the owner.
                if (!file.renameTo(File(file.parentFile, "${file.name}.unreadable-${System.currentTimeMillis()}"))) return false
            }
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
    }
}

/**
 * An append-only log of small JSON records, each line sealed on its own with AES-256-GCM.
 * The log's key is random and sealed with the [SecretBox] in a side file. Appending is cheap,
 * so a record can be added per document. For a key that appears more than once, the last
 * line wins. Lines that cannot be opened are skipped and counted, never deleted.
 */
class SealedLog(
    private val file: File,
    private val box: SecretBox,
    /** F1/L6: each line synced to the disk (the list of saved files, whose records allow deletes). */
    private val sync: Boolean = false
) {

    private val keyFile = File(file.path + ".key")

    fun append(record: JSONObject): Boolean = synchronized(this) {
        try {
            val key = key(create = true) ?: return false
            val nonce = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            val sealed = nonce + cipher.doFinal(record.toString().toByteArray(Charsets.UTF_8))
            file.parentFile?.mkdirs()
            // F1/A12: a line cut off by a crash is ended first, so this record never joins it.
            val lead = if (file.length() > 0 && !endsWithNewline()) "\n" else ""
            FileOutputStream(file, true).use {
                it.write((lead + Base64.getEncoder().encodeToString(sealed) + "\n").toByteArray(Charsets.US_ASCII))
                // F1/L6: on the disk before a caller deletes anything this record makes safe to delete.
                if (sync) it.fd.sync()
            }
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * T7: the log key, if it was sealed before the key ring existed, is sealed again under its
     * recoverable data key. The log lines themselves do not change. False when the key file
     * cannot be opened (it is left as it is).
     */
    fun reseal(): Boolean = synchronized(this) {
        if (!keyFile.exists()) return true
        val sealed = keyFile.readBytes()
        if (box.isCurrent(sealed)) return true
        val key = try {
            box.open(sealed)
        } catch (e: Exception) {
            return false
        }
        try {
            val temp = File(keyFile.path + ".tmp")
            FileOutputStream(temp).use {
                it.write(box.seal(key))
                it.fd.sync()
            }
            // Replaced only by a key file that opens to the same key.
            box.open(temp.readBytes()).contentEquals(key) && keyFile.replaceFrom(temp)
        } catch (e: Exception) {
            false
        } finally {
            key.fill(0)
        }
    }

    /** Every record that opens, in order, and how many lines did not. */
    fun readAll(): Pair<List<JSONObject>, Int> {
        if (!file.exists()) return emptyList<JSONObject>() to 0
        val key = key(create = false) ?: return emptyList<JSONObject>() to file.readLines().count { it.isNotBlank() }
        val out = mutableListOf<JSONObject>()
        var bad = 0
        file.forEachLine { line ->
            if (line.isBlank()) return@forEachLine
            try {
                val sealed = Base64.getDecoder().decode(line)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, sealed, 0, 12))
                out += JSONObject(String(cipher.doFinal(sealed, 12, sealed.size - 12), Charsets.UTF_8))
            } catch (e: Exception) {
                bad++
            }
        }
        return out to bad
    }

    /**
     * The log key. A key file that cannot be opened is never replaced while the log has lines:
     * appending stops and the problem shows in the report, so no line becomes unreadable.
     */
    private fun key(create: Boolean): ByteArray? {
        if (keyFile.exists()) return try {
            box.open(keyFile.readBytes())
        } catch (e: Exception) {
            null
        }
        if (!create || (file.exists() && file.length() > 0)) return null
        val key = ByteArray(32).also { random.nextBytes(it) }
        keyFile.parentFile?.mkdirs()
        // F1/A12: written whole to a temp file, then renamed, so a cut-off key file never exists.
        val temp = File(keyFile.path + ".tmp")
        FileOutputStream(temp).use {
            it.write(box.seal(key))
            it.fd.sync()
        }
        if (!temp.renameTo(keyFile)) {
            temp.delete()
            return null
        }
        return key
    }

    private fun endsWithNewline(): Boolean = try {
        java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(raf.length() - 1)
            raf.read() == '\n'.code
        }
    } catch (e: Exception) {
        true
    }

    companion object {
        private val random = SecureRandom()
    }
}
