package familyvault.core

import com.sun.jna.platform.win32.Crypt32Util
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Replaces the Android `KeystoreBox` (KeystoreBox.kt, tier C): the same functions, so KeyRing,
 * RecoverableBox and VaultFiles use it unchanged.
 *
 * Android kept one AES-256 key per alias inside the Keystore. Windows has no such store, so each
 * alias has one random AES-256 key in `<app data>\keys\dpapi\<alias>.key`, sealed by Windows
 * DPAPI for this Windows user. Blobs have the same layout as KeystoreBox: iv (12 bytes) +
 * ciphertext + tag. Rule 4: every data key is also wrapped by the recovery passphrase
 * ([RecoverableBox]), so recovery never depends on this PC.
 *
 * Rule 6: a key that can never open again (another PC or Windows user) is never deleted; it is
 * set aside under a new name ([deleteKey]).
 */
class DpapiBox(
    private val alias: String,
    private val dir: File = defaultDir(),
    private val protector: Protector = WindowsDpapi,
) : SecretBox {

    /** Seals and unseals the key file. Windows DPAPI in the app; a stand-in in tests. */
    interface Protector {
        fun protect(plain: ByteArray): ByteArray
        fun unprotect(sealed: ByteArray): ByteArray
    }

    object WindowsDpapi : Protector {
        override fun protect(plain: ByteArray): ByteArray = Crypt32Util.cryptProtectData(plain)
        override fun unprotect(sealed: ByteArray): ByteArray = try {
            Crypt32Util.cryptUnprotectData(sealed)
        } catch (e: Exception) {
            throw DeadKeyException("DPAPI could not open the key", e)
        }
    }

    /** The key can never be opened again on this PC by this user. */
    class DeadKeyException(message: String, cause: Throwable? = null) : Exception(message, cause)

    private val keyFile: File get() = File(dir, "${safe(alias)}.key")

    override fun seal(plain: ByteArray): ByteArray {
        val key = key(create = true)!!
        try {
            val iv = ByteArray(IV_BYTES).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance(GCM)
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
            return iv + cipher.doFinal(plain)
        } finally {
            key.fill(0)
        }
    }

    override fun open(blob: ByteArray): ByteArray {
        require(blob.size > IV_BYTES) { "too short" }
        val key = key(create = false) ?: throw IllegalStateException("the DPAPI key is missing")
        try {
            val cipher = Cipher.getInstance(GCM)
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, blob, 0, IV_BYTES))
            return cipher.doFinal(blob, IV_BYTES, blob.size - IV_BYTES)
        } finally {
            key.fill(0)
        }
    }

    /** Same rule as KeystoreBox: only a key that can never work again is replaced. */
    fun sealReplacingDeadKey(plain: ByteArray): ByteArray {
        val sealed = try {
            seal(plain)
        } catch (e: Exception) {
            if (!isDeadKey(e)) throw e
            deleteKey()
            seal(plain)
        }
        if (!open(sealed).contentEquals(plain)) throw IllegalStateException("the new wrap did not open")
        return sealed
    }

    fun exists(): Boolean = keyFile.exists()

    /**
     * Android deleted the Keystore entry. Here the key file is renamed aside instead (rule 6), so a
     * key that only looked dead can still be put back by hand.
     */
    fun deleteKey() {
        val f = keyFile
        if (!f.exists()) return
        val aside = File(dir, "${f.name}.set-aside-${System.currentTimeMillis()}")
        Files.move(f.toPath(), aside.toPath(), StandardCopyOption.ATOMIC_MOVE)
    }

    private fun key(create: Boolean): ByteArray? {
        keyFile.takeIf { it.exists() }?.let { return protector.unprotect(it.readBytes()) }
        if (!create) return null
        synchronized(DpapiBox::class.java) {
            keyFile.takeIf { it.exists() }?.let { return protector.unprotect(it.readBytes()) }
            dir.mkdirs()
            val key = ByteArray(KEY_BYTES).also { random.nextBytes(it) }
            val temp = File(dir, "${keyFile.name}.tmp")
            temp.writeBytes(protector.protect(key))
            Files.move(temp.toPath(), keyFile.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return key
        }
    }

    companion object {
        private const val GCM = "AES/GCM/NoPadding"
        private const val IV_BYTES = 12
        private const val TAG_BITS = 128
        private const val KEY_BYTES = 32
        private val random = SecureRandom()

        fun defaultDir(): File = File(AppContext.default().noBackupFilesDir, "keys/dpapi")

        /** True only for errors that mean the key can never work again (KeystoreBox.isDeadKey). */
        fun isDeadKey(e: Throwable): Boolean {
            var t: Throwable? = e
            while (t != null) {
                if (t is DeadKeyException) return true
                t = t.cause
            }
            return false
        }

        /** Wrong key or damaged blob: report and stop (rule 6). */
        fun isWrongKey(e: Throwable): Boolean = e is AEADBadTagException

        private fun safe(alias: String): String = alias.replace(Regex("[^A-Za-z0-9._-]"), "_")
    }
}
