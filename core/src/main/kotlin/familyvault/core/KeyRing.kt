// Copied from Family Vault vault/src/main/java/com/familyvault/app/KeyRing.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; android.util.Base64 -> java.util.Base64;
// KeystoreBox -> DpapiBox; temp.renameTo(file) -> file.replaceFrom(temp).
package familyvault.core

import java.util.Base64
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Data keys and the recovery passphrase (T7, rule 5). Every sealed store has its own random
 * 256-bit data key, wrapped twice: by an Android Keystore key (daily use) and by the recovery
 * key, which is derived from the owner's recovery passphrase with PBKDF2-SHA256 and 600,000
 * rounds, as in Phase 0 (`VaultCrypto.kt` in :app). So no data depends on the hardware key:
 * the passphrase alone opens everything on another phone ([VaultBackup]).
 *
 * The passphrase is never stored. The recovery key is kept sealed with its own Keystore key,
 * so keys made later (new stores, new encrypted files) are wrapped for recovery without asking
 * for the passphrase again.
 *
 * keyring.json holds wrapped keys only, never a key in the clear. A file that cannot be read is
 * reported ([isUnreadable]) and never written over (rule 8): no new key is made then.
 */
class KeyRing(private val file: File, private val boxFor: (String) -> DpapiBox = { DpapiBox(it) }) {

    class Coverage(val keys: Int, val recoverable: Int, val unreadable: Int) {
        val complete: Boolean get() = unreadable == 0 && recoverable == keys
    }

    private val lock: Any = locks.computeIfAbsent(file.absolutePath) { Any() }

    fun isUnreadable(): Boolean = file.exists() && load() == null

    fun hasPassphrase(): Boolean = load()?.optJSONObject(RECOVERY) != null

    /** When the current passphrase was set, or 0. Backups made before this are no longer counted. */
    fun passphraseSetAt(): Long = load()?.optJSONObject(RECOVERY)?.optLong("setAt") ?: 0L

    /** The Keystore box that wraps [alias]'s data key; it also opens stores sealed before T7. */
    fun keystoreBox(alias: String): DpapiBox = boxFor(alias)

    /**
     * The data key for [alias], made on first use. Opened with the Keystore; if that key is gone
     * (a reset, or keys restored from a backup), opened with the recovery key and wrapped for this
     * phone's Keystore again. Throws when neither works or the key ring cannot be read.
     */
    fun dataKey(alias: String): ByteArray {
        cache["${file.absolutePath}|$alias"]?.let { return it.copyOf() }
        synchronized(lock) {
            val state = load() ?: throw IllegalStateException("the key ring cannot be opened")
            val keys = state.optJSONObject(KEYS) ?: JSONObject().also { state.put(KEYS, it) }
            val entry = keys.optJSONObject(alias)
            val key = if (entry != null) {
                openEntry(alias, entry, state) ?: throw IllegalStateException("the data key cannot be opened")
            } else {
                val made = ByteArray(32).also { random.nextBytes(it) }
                val e = JSONObject().put("ks", b64(boxFor(alias).seal(made)))
                recoveryKey(state)?.let { rk -> e.put("rec", b64(wrap(made, rk))) }
                keys.put(alias, e)
                if (!save(state)) throw IllegalStateException("the key ring could not be saved")
                made
            }
            cache["${file.absolutePath}|$alias"] = key.copyOf()
            return key
        }
    }

    /**
     * Sets (or changes) the recovery passphrase and wraps every data key with the new recovery
     * key. Slow on purpose (600,000 rounds): call from a background thread. The passphrase is
     * not kept. False when the key ring cannot be read or saved.
     */
    fun setPassphrase(
        passphrase: CharArray,
        iterations: Int = ITERATIONS,
        /**
         * F1/A5: called with a wrap for the new recovery key before the ring is saved, while the old
         * passphrase still opens everything (the encrypted copies' keys use it). False: nothing changes.
         */
        before: ((ByteArray) -> String) -> Boolean = { true }
    ): Boolean = synchronized(lock) {
        val state = load() ?: return false
        val keys = state.optJSONObject(KEYS) ?: JSONObject().also { state.put(KEYS, it) }
        // F1/M1: every key the current passphrase protects must open first, or nothing changes. Replacing
        // the salt would leave such a key with a wrap no passphrase can open again ([unlock] repairs them).
        val opened = linkedMapOf<String, ByteArray>()
        for (alias in keys.keys().asSequence().toList()) {
            val entry = keys.getJSONObject(alias)
            // No repair save here: the ring is saved once, whole, with the new recovery settings.
            val key = openEntry(alias, entry, state, repair = false)
            if (key != null) opened[alias] = key
            else if (entry.has("rec")) {
                opened.values.forEach { it.fill(0) }
                return false
            }
            // No recovery wrap (or only a "recOld" from before F1, whose salt is gone): no passphrase can open
            // it, so a new one changes nothing for it. Left exactly as it is.
        }
        val salt = ByteArray(16).also { random.nextBytes(it) }
        val rk = deriveKey(passphrase, salt, iterations)
        try {
            for ((alias, key) in opened) {
                keys.getJSONObject(alias).put("rec", b64(wrap(key, rk)))
                key.fill(0)
            }
            if (!before { secret -> b64(wrap(secret, rk)) }) return false
            state.put(
                RECOVERY, JSONObject().put("salt", b64(salt)).put("iterations", iterations)
                    .put("sealed", b64(boxFor(RECOVERY_ALIAS).seal(rk))).put("check", b64(wrap(CHECK, rk)))
                    .put("setAt", System.currentTimeMillis())
            )
            save(state)
        } finally {
            rk.fill(0)
        }
    }

    /** What [unlock] did: keys wrapped for this phone's Keystore again, and keys that still did not open. */
    class Unlocked(val repaired: Int, val failed: Int)

    /**
     * F1/H2: true when the passphrase is needed on this phone. A key the passphrase protects no
     * longer opens with the Keystore (a reset, an Android update, keys restored elsewhere), or the
     * sealed recovery key itself does not. Opens every key: call from a background thread.
     */
    fun needsUnlock(): Boolean {
        val state = load() ?: return false
        if (state.optJSONObject(RECOVERY) == null) return false
        val rk = recoveryKey(state) ?: return true
        rk.fill(0)
        val keys = state.optJSONObject(KEYS) ?: return false
        return keys.keys().asSequence().toList().any { alias ->
            val entry = keys.getJSONObject(alias)
            entry.has("rec") && !opensWithKeystore(alias, entry)
        }
    }

    /**
     * F1/H2: opens everything on this phone with the recovery passphrase alone, after Keystore keys
     * were lost. The recovery key is derived from [passphrase] and checked, sealed again with this
     * phone's Keystore, and every key it protects gets a new Keystore wrap. Null when the passphrase
     * is wrong or the key ring cannot be read; [NotSaved] when it cannot be written. Nothing is deleted: a wrap is only ever
     * replaced by one that opens to the same key. Slow (600,000 rounds): background thread.
     */
    fun unlock(passphrase: CharArray): Unlocked? = synchronized(lock) {
        val state = load() ?: return null
        val r = state.optJSONObject(RECOVERY) ?: return null
        val rk = deriveKey(passphrase, unb64(r.optString("salt")), r.optInt("iterations"))
        try {
            if (!isRecoveryKey(rk, r.optString("check"))) return null
            r.put("sealed", b64(sealFresh(RECOVERY_ALIAS, rk)))
            val keys = state.optJSONObject(KEYS) ?: JSONObject()
            var repaired = 0
            var failed = 0
            for (alias in keys.keys().asSequence().toList()) {
                val entry = keys.getJSONObject(alias)
                if (opensWithKeystore(alias, entry)) continue
                // A dead key with no recovery wrap (or only a "recOld" from before F1): no passphrase opens it. Counted.
                val rec = entry.optString("rec").takeIf { it.isNotEmpty() } ?: run {
                    failed++
                    continue
                }
                val key = try {
                    unwrap(unb64(rec), rk)
                } catch (e: Exception) {
                    failed++
                    continue
                }
                try {
                    entry.put("ks", b64(sealFresh(alias, key)))
                    repaired++
                } catch (e: Exception) {
                    failed++
                } finally {
                    key.fill(0)
                }
            }
            if (!save(state)) throw NotSaved()
            cache.keys.removeAll { it.startsWith(file.absolutePath + "|") }
            Unlocked(repaired, failed)
        } finally {
            rk.fill(0)
        }
    }

    private fun opensWithKeystore(alias: String, entry: JSONObject): Boolean {
        val ks = entry.optString("ks").takeIf { it.isNotEmpty() } ?: return false
        return try {
            boxFor(alias).open(unb64(ks)).fill(0)
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Seals [secret] with [alias]'s Keystore key and checks it opens. Only a key Android reports as
     * permanently unusable ([DpapiBox.isDeadKey]) is replaced; any other error (a busy Keystore)
     * is thrown and the key is kept, since it may still open older blobs (rule 8).
     */
    private fun sealFresh(alias: String, secret: ByteArray): ByteArray = boxFor(alias).sealReplacingDeadKey(secret)

    /** [unlock] opened the keys but the key list could not be written: nothing changed. */
    class NotSaved : java.io.IOException("the key list could not be saved")

    /** True when [passphrase] is the current recovery passphrase. Slow (600,000 rounds). */
    fun checkPassphrase(passphrase: CharArray): Boolean {
        val r = load()?.optJSONObject(RECOVERY) ?: return false
        val rk = deriveKey(passphrase, unb64(r.optString("salt")), r.optInt("iterations"))
        return try {
            isRecoveryKey(rk, r.optString("check"))
        } finally {
            rk.fill(0)
        }
    }

    /** Adds the recovery wrap to any data key that lacks it. Needs the passphrase to be set. */
    fun rewrapAll(): Boolean = synchronized(lock) {
        val state = load() ?: return false
        val rk = recoveryKey(state) ?: return false
        val keys = state.optJSONObject(KEYS) ?: return true
        var changed = false
        for (alias in keys.keys().asSequence().toList()) {
            val entry = keys.getJSONObject(alias)
            if (entry.has("rec")) continue
            val key = openEntry(alias, entry, state) ?: continue
            entry.put("rec", b64(wrap(key, rk)))
            key.fill(0)
            changed = true
        }
        !changed || save(state)
    }

    fun coverage(): Coverage {
        val state = load() ?: return Coverage(0, 0, 1)
        val keys = state.optJSONObject(KEYS) ?: return Coverage(0, 0, 0)
        val aliases = keys.keys().asSequence().toList()
        return Coverage(aliases.size, aliases.count { keys.getJSONObject(it).has("rec") }, 0)
    }

    /** [secret] wrapped with the recovery key (Base64), or null when no passphrase is set. */
    fun wrapForRecovery(secret: ByteArray): String? {
        val state = load() ?: return null
        val rk = recoveryKey(state) ?: return null
        return try {
            b64(wrap(secret, rk))
        } finally {
            rk.fill(0)
        }
    }

    /** Opens a [wrapForRecovery] wrap, or null when it cannot. */
    fun openWithRecovery(wrapped: String): ByteArray? {
        val state = load() ?: return null
        val rk = recoveryKey(state) ?: return null
        return try {
            unwrap(unb64(wrapped), rk)
        } catch (e: Exception) {
            null
        } finally {
            rk.fill(0)
        }
    }

    /**
     * What a vault backup needs to rebuild this ring on another phone: the passphrase settings
     * and every data key's recovery wrap (no Keystore wraps, no key in the clear). Null unless a
     * passphrase is set and every key is wrapped for recovery.
     */
    fun backupKeys(): JSONObject? {
        val state = load() ?: return null
        val r = state.optJSONObject(RECOVERY) ?: return null
        val keys = state.optJSONObject(KEYS) ?: JSONObject()
        val out = JSONObject()
        for (alias in keys.keys()) out.put(alias, keys.getJSONObject(alias).optString("rec").ifEmpty { return null })
        return JSONObject().put("salt", r.optString("salt")).put("iterations", r.optInt("iterations"))
            .put("check", r.optString("check")).put(KEYS, out)
    }

    /** Opens a key entry: Keystore first, then the recovery key (and repairs the Keystore wrap). */
    private fun openEntry(alias: String, entry: JSONObject, state: JSONObject, repair: Boolean = true): ByteArray? {
        val ks = entry.optString("ks")
        if (ks.isNotEmpty()) {
            try {
                return boxFor(alias).open(unb64(ks))
            } catch (e: Exception) {
                // The Keystore key is missing or changed: try the recovery key.
            }
        }
        val rec = entry.optString("rec").takeIf { it.isNotEmpty() } ?: return null
        val rk = recoveryKey(state) ?: return null
        return try {
            val key = unwrap(unb64(rec), rk)
            // Wrapped for this phone's Keystore again; the old wrap is replaced only by one that opens.
            if (repair) runCatching {
                entry.put("ks", b64(boxFor(alias).seal(key)))
                save(state)
            }
            key
        } catch (e: Exception) {
            null
        } finally {
            rk.fill(0)
        }
    }

    private fun recoveryKey(state: JSONObject): ByteArray? {
        val sealed = state.optJSONObject(RECOVERY)?.optString("sealed")?.takeIf { it.isNotEmpty() } ?: return null
        return try {
            boxFor(RECOVERY_ALIAS).open(unb64(sealed))
        } catch (e: Exception) {
            null
        }
    }

    /** The ring, an empty one when there is no file yet, or null when it cannot be read. */
    private fun load(): JSONObject? = try {
        if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject().put("v", 1)
    } catch (e: Exception) {
        null
    }

    private fun save(state: JSONObject): Boolean = try {
        file.parentFile?.mkdirs()
        val temp = File(file.path + ".tmp")
        FileOutputStream(temp).use {
            it.write(state.toString().toByteArray(Charsets.UTF_8))
            it.fd.sync()
        }
        file.replaceFrom(temp)
    } catch (e: Exception) {
        false
    }

    companion object {
        /** PBKDF2-SHA256 rounds, as in Phase 0. */
        const val ITERATIONS = 600_000
        const val RECOVERY_ALIAS = "fv_recovery"
        private const val KEYS = "keys"
        private const val RECOVERY = "recovery"
        private val CHECK = "Family Vault recovery check".toByteArray(Charsets.US_ASCII)
        private val random = SecureRandom()
        private val locks = ConcurrentHashMap<String, Any>()
        /** Opened data keys, so a store does not ask the Keystore on every read. In memory only. */
        private val cache = ConcurrentHashMap<String, ByteArray>()

        fun fileFor(context: AppContext) = File(context.noBackupFilesDir, "keys/keyring.json")

        fun forApp(context: AppContext) = KeyRing(fileFor(context))

        /** Forgets opened keys of [file]'s ring (the self-tests' own rings, when they are removed). */
        fun forget(file: File) {
            cache.keys.removeAll { it.startsWith(file.absolutePath + "|") }
        }

        fun deriveKey(passphrase: CharArray, salt: ByteArray, iterations: Int): ByteArray {
            val spec = PBEKeySpec(passphrase, salt, iterations, 256)
            try {
                return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
            } finally {
                spec.clearPassword()
            }
        }

        /** AES-256-GCM with a software key: nonce (12 bytes) + ciphertext + tag. */
        fun wrap(secret: ByteArray, key: ByteArray, aad: ByteArray? = null): ByteArray {
            val nonce = ByteArray(12).also { random.nextBytes(it) }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce))
            aad?.let { cipher.updateAAD(it) }
            return nonce + cipher.doFinal(secret)
        }

        fun unwrap(blob: ByteArray, key: ByteArray, aad: ByteArray? = null): ByteArray {
            require(blob.size > 12 + 16) { "too short" }
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, blob, 0, 12))
            aad?.let { cipher.updateAAD(it) }
            return cipher.doFinal(blob, 12, blob.size - 12)
        }

        /** True when [rk] opens the passphrase check [check] (Base64). */
        fun isRecoveryKey(rk: ByteArray, check: String): Boolean = try {
            unwrap(unb64(check), rk).contentEquals(CHECK)
        } catch (e: Exception) {
            false
        }

        fun b64(bytes: ByteArray): String = Base64.getEncoder().encodeToString(bytes)

        fun unb64(text: String): ByteArray = Base64.getDecoder().decode(text)

        /**
         * Builds a new ring at [file] from a backup's [keys] ([backupKeys]) and the recovery key
         * [rk] derived from the passphrase: every data key is opened with [rk] and wrapped for this
         * phone's Keystore. Nothing is written unless every key opens, and never over a ring
         * that is already there.
         */
        fun restore(file: File, keys: JSONObject, rk: ByteArray, boxFor: (String) -> DpapiBox, setAt: Long): Boolean {
            if (file.exists()) return false
            val wrapped = keys.getJSONObject(KEYS)
            val out = JSONObject()
            for (alias in wrapped.keys()) {
                val rec = wrapped.getString(alias)
                val key = unwrap(unb64(rec), rk)
                out.put(alias, JSONObject().put("ks", b64(boxFor(alias).seal(key))).put("rec", rec))
                key.fill(0)
            }
            val state = JSONObject().put("v", 1).put(KEYS, out).put(
                RECOVERY, JSONObject().put("salt", keys.getString("salt")).put("iterations", keys.getInt("iterations"))
                    .put("sealed", b64(boxFor(RECOVERY_ALIAS).seal(rk))).put("check", keys.getString("check"))
                    .put("setAt", setAt)
            )
            return KeyRing(file, boxFor).save(state)
        }
    }
}

/**
 * A [SecretBox] whose data key is kept in the [KeyRing], so the recovery passphrase can open
 * what it seals. Format: "FVK2", nonce (12 bytes), AES-256-GCM ciphertext and tag, with the
 * alias bound in. Blobs sealed before T7 (straight with the Keystore key of the same alias)
 * still open; [isCurrent] tells them apart so they can be sealed again.
 */
class RecoverableBox(private val alias: String, private val ring: KeyRing) : SecretBox {

    override fun seal(plain: ByteArray): ByteArray {
        val key = ring.dataKey(alias)
        try {
            return MAGIC + KeyRing.wrap(plain, key, alias.toByteArray(Charsets.UTF_8))
        } finally {
            key.fill(0)
        }
    }

    override fun open(blob: ByteArray): ByteArray {
        if (!isCurrent(blob)) return ring.keystoreBox(alias).open(blob)
        val key = ring.dataKey(alias)
        try {
            return KeyRing.unwrap(blob.copyOfRange(MAGIC.size, blob.size), key, alias.toByteArray(Charsets.UTF_8))
        } finally {
            key.fill(0)
        }
    }

    override fun isCurrent(blob: ByteArray): Boolean = isCurrentFormat(blob)

    companion object {
        private val MAGIC = "FVK2".toByteArray(Charsets.US_ASCII)

        fun isCurrentFormat(blob: ByteArray): Boolean =
            blob.size > MAGIC.size + 12 + 16 && blob.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)
    }
}
