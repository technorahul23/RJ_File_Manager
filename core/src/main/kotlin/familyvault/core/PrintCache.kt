package familyvault.core

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The duplicate finder's cache (Prompt 5, docs/SPEC.md section 7): each file's fingerprints,
 * looked up by path + size + modified time, in a small SQLite file in the app data folder. A
 * file that has not changed is not hashed or opened a second time; a search that was stopped
 * carries on from here. New on the PC.
 *
 * Nothing in the file can be read by anyone else (spec section 9): the path is kept only as a
 * keyed hash (HMAC-SHA-256), and the fingerprints are sealed (AES-256-GCM). The secret for both
 * is sealed in a side file ([SealedJson] under a [RecoverableBox]: DPAPI and the recovery
 * passphrase). No path, no name and no document text is ever written here.
 *
 * It is only a cache. When the secret cannot be opened, the cache is left alone and not used
 * ([usable] is false). A damaged cache file is set aside under a new name, never deleted
 * (rule 6), and a new one is started.
 */
class PrintCache(private val file: File, secretStore: SealedJson) : Closeable {

    private var conn: Connection? = null
    private val pathKey: ByteArray?
    private val bodyKey: ByteArray?
    private var pending = 0

    /** False when fingerprints cannot be kept: every file is then worked out afresh. */
    val usable: Boolean get() = conn != null && pathKey != null

    init {
        val secret = secretOf(secretStore)
        pathKey = secret?.let { hmac(it, "path".toByteArray()) }
        bodyKey = secret?.let { hmac(it, "body".toByteArray()) }
        if (secret != null) {
            conn = open() ?: run {
                // Damaged: set aside, never deleted, and a new one started.
                if (file.exists()) file.renameTo(File(file.parentFile, "${file.name}.damaged-${System.currentTimeMillis()}"))
                open()
            }
        }
    }

    private fun secretOf(store: SealedJson): ByteArray? = try {
        val state = store.load()
        val kept = state?.optString("secret").orEmpty()
        when {
            // The side file cannot be opened: left exactly as it is.
            state == null -> null
            kept.isNotEmpty() -> Base64.getDecoder().decode(kept)
            else -> ByteArray(32).also { SecureRandom().nextBytes(it) }.takeIf { store.save(JSONObject().put("secret", Base64.getEncoder().encodeToString(it))) }
        }
    } catch (e: Exception) {
        null
    }

    private fun open(): Connection? = try {
        file.parentFile?.mkdirs()
        val c = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        try {
            c.createStatement().use {
                it.execute("PRAGMA journal_mode=WAL")
                it.execute("PRAGMA synchronous=NORMAL")
                it.execute(
                    "CREATE TABLE IF NOT EXISTS prints (path_key BLOB PRIMARY KEY, size INTEGER NOT NULL, " +
                        "modified INTEGER NOT NULL, version INTEGER NOT NULL, body BLOB NOT NULL) WITHOUT ROWID"
                )
                it.executeQuery("SELECT count(*) FROM prints").use { r -> r.next() }
            }
            c.autoCommit = false
            c
        } catch (e: Exception) {
            runCatching { c.close() }
            null
        }
    } catch (e: Exception) {
        null
    } catch (e: LinkageError) {
        null
    }

    /** What is kept for [path] as it is now ([size], [modified]); null when nothing, or the file changed. */
    @Synchronized fun get(path: String, size: Long, modified: Long): JSONObject? {
        val c = conn ?: return null
        return try {
            c.prepareStatement("SELECT body FROM prints WHERE path_key=? AND size=? AND modified=? AND version=?").use { s ->
                s.setBytes(1, keyOf(path))
                s.setLong(2, size)
                s.setLong(3, modified)
                s.setInt(4, VERSION)
                s.executeQuery().use { r -> if (r.next()) JSONObject(String(unseal(r.getBytes(1)), Charsets.UTF_8)) else null }
            }
        } catch (e: Exception) {
            null
        }
    }

    @Synchronized fun put(path: String, size: Long, modified: Long, body: JSONObject): Boolean {
        val c = conn ?: return false
        return try {
            c.prepareStatement("INSERT OR REPLACE INTO prints (path_key, size, modified, version, body) VALUES (?,?,?,?,?)").use { s ->
                s.setBytes(1, keyOf(path))
                s.setLong(2, size)
                s.setLong(3, modified)
                s.setInt(4, VERSION)
                s.setBytes(5, seal(body.toString().toByteArray(Charsets.UTF_8)))
                s.executeUpdate()
            }
            if (++pending >= COMMIT_EVERY) flush()
            true
        } catch (e: Exception) {
            false
        }
    }

    /** Rows kept. For Diagnostics and tests: a count only. */
    @Synchronized fun count(): Int = try {
        conn?.createStatement()?.use { it.executeQuery("SELECT count(*) FROM prints").use { r -> if (r.next()) r.getInt(1) else 0 } } ?: 0
    } catch (e: Exception) {
        0
    }

    @Synchronized fun flush() {
        pending = 0
        runCatching { conn?.commit() }
    }

    @Synchronized override fun close() {
        flush()
        runCatching { conn?.close() }
        conn = null
    }

    private fun keyOf(path: String): ByteArray = hmac(pathKey!!, path.toByteArray(Charsets.UTF_8))

    private fun seal(plain: ByteArray): ByteArray {
        val nonce = ByteArray(12).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(bodyKey, "AES"), GCMParameterSpec(128, nonce))
        return nonce + cipher.doFinal(plain)
    }

    private fun unseal(sealed: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bodyKey, "AES"), GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    companion object {
        const val KEY_ALIAS = "fv_dup_cache"
        /** Raised when the fingerprints change, so rows made the old way are worked out again. */
        private const val VERSION = 1
        private const val COMMIT_EVERY = 200
        private val random = SecureRandom()

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)
    }
}
