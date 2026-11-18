package familyvault.core

import org.json.JSONObject
import java.security.MessageDigest
import java.security.SecureRandom

/**
 * "Lock after idle" (Prompt 9): after some minutes with no click or key press on the page, the
 * app locks; a short app PIN opens it again (owner, 17 Nov 2026), or the recovery passphrase
 * when the PIN is forgotten. While locked, the server answers nothing but the lock's own
 * questions, so a page left open shows nothing.
 *
 * The PIN is never stored: only a salted PBKDF2-SHA256 hash of it, in a sealed store. Wrong
 * PINs make the next try wait longer (5 free tries, then 30 seconds, doubling up to 15 minutes).
 * The lock state is in memory: when the PIN lock is on, the app starts locked.
 */
class AppLock(
    private val store: SealedJson,
    /** The recovery passphrase check (slow), for "Forgot the PIN?". */
    private val checkPassphrase: (CharArray) -> Boolean,
    private val now: () -> Long = System::currentTimeMillis
) {
    class Settings(val enabled: Boolean, val minutes: Int, val hasPin: Boolean)

    class Status(val enabled: Boolean, val locked: Boolean, val minutes: Int, val waitSeconds: Int, val hasPin: Boolean)

    private val lock = Any()
    @Volatile private var lastActivity = now()
    @Volatile private var locked = settings().enabled
    private var failures = 0
    private var waitUntil = 0L

    fun settings(): Settings {
        val o = store.load() ?: JSONObject()
        val hasPin = o.optString("hash").isNotEmpty()
        return Settings(o.optBoolean("enabled") && hasPin, o.optInt("minutes", DEFAULT_MINUTES).coerceIn(MIN_MINUTES, MAX_MINUTES), hasPin)
    }

    /** True while the app is locked. Also locks it here when the owner has been away too long. */
    fun isLocked(): Boolean {
        if (locked) return true
        val s = settings()
        if (s.enabled && now() - lastActivity > s.minutes * 60_000L) locked = true
        return locked
    }

    fun status(): Status {
        val s = settings()
        val l = isLocked()
        val wait = synchronized(lock) { ((waitUntil - now()).coerceAtLeast(0) + 999) / 1000 }
        return Status(s.enabled, l, s.minutes, wait.toInt(), s.hasPin)
    }

    /** A click or key press on the page. Ignored while locked. */
    fun activity() {
        if (!isLocked()) lastActivity = now()
    }

    /** "Lock now". Only when the PIN lock is on (otherwise nothing could open it again). */
    fun lockNow(): String? {
        if (!settings().enabled) return NOT_ON
        locked = true
        return null
    }

    /** Opens the app with the PIN. Null when it worked, or a code. */
    fun unlock(pin: CharArray): String? = try {
        synchronized(lock) {
            if (now() < waitUntil) return WAIT
            val o = store.load() ?: return UNREADABLE
            if (!matches(o, pin)) {
                failures++
                if (failures >= FREE_TRIES) {
                    val step = (failures - FREE_TRIES).coerceAtMost(5)
                    waitUntil = now() + (FIRST_WAIT_MS shl step).coerceAtMost(MAX_WAIT_MS)
                }
                return WRONG_PIN
            }
            failures = 0
            waitUntil = 0
            locked = false
            lastActivity = now()
            null
        }
    } finally {
        pin.fill(' ')
    }

    /** "Forgot the PIN?": the recovery passphrase opens the app (and the owner can set a new PIN). */
    fun unlockWithPassphrase(passphrase: CharArray): String? = try {
        if (!checkPassphrase(passphrase)) WRONG_PASSPHRASE
        else synchronized(lock) {
            failures = 0
            waitUntil = 0
            locked = false
            lastActivity = now()
            null
        }
    } finally {
        passphrase.fill(' ')
    }

    /**
     * Turns the lock on or off, sets the minutes, and sets a new PIN. A new PIN needs the current
     * one when one is set (or the app to be open, which it is: this is asked from the open page).
     */
    fun change(enabled: Boolean?, minutes: Int?, newPin: CharArray?, currentPin: CharArray?): String? = try {
        if (isLocked()) LOCKED
        else synchronized(lock) {
            val o = store.load() ?: if (store.isUnreadable()) return UNREADABLE else JSONObject()
            val hasPin = o.optString("hash").isNotEmpty()
            if (newPin != null) {
                pinProblem(newPin)?.let { return it }
                if (hasPin && (currentPin == null || !matches(o, currentPin))) return WRONG_PIN
                val salt = ByteArray(16).also { random.nextBytes(it) }
                o.put("salt", KeyRing.b64(salt)).put("hash", KeyRing.b64(hash(newPin, salt)))
            }
            if (minutes != null) {
                if (minutes !in MIN_MINUTES..MAX_MINUTES) return BAD_MINUTES
                o.put("minutes", minutes)
            }
            if (enabled != null) {
                if (enabled && o.optString("hash").isEmpty()) return NO_PIN
                o.put("enabled", enabled)
            }
            if (!store.save(o)) return NOT_SAVED
            lastActivity = now()
            null
        }
    } finally {
        newPin?.fill(' ')
        currentPin?.fill(' ')
    }

    private fun matches(o: JSONObject, pin: CharArray): Boolean {
        val salt = o.optString("salt").takeIf { it.isNotEmpty() } ?: return false
        val stored = o.optString("hash").takeIf { it.isNotEmpty() } ?: return false
        return MessageDigest.isEqual(KeyRing.unb64(stored), hash(pin, KeyRing.unb64(salt)))
    }

    companion object {
        const val KEY_ALIAS = "fv_app_lock"
        const val DEFAULT_MINUTES = 10
        const val MIN_MINUTES = 1
        const val MAX_MINUTES = 240
        const val MIN_PIN = 6
        const val MAX_PIN = 12
        const val FREE_TRIES = 5
        const val FIRST_WAIT_MS = 30_000L
        const val MAX_WAIT_MS = 15 * 60_000L
        /** PBKDF2 rounds for the PIN: about a tenth of a second here. */
        const val PIN_ROUNDS = 120_000
        private val random = SecureRandom()

        const val WRONG_PIN = "WRONG_PIN"
        const val WRONG_PASSPHRASE = "WRONG_PASSPHRASE"
        const val WAIT = "WAIT"
        const val NOT_ON = "NOT_ON"
        const val NO_PIN = "NO_PIN"
        const val LOCKED = "APP_LOCKED"
        const val BAD_PIN = "BAD_PIN"
        const val SIMPLE_PIN = "SIMPLE_PIN"
        const val BAD_MINUTES = "BAD_MINUTES"
        const val NOT_SAVED = "NOT_SAVED"
        const val UNREADABLE = "UNREADABLE"

        private fun hash(pin: CharArray, salt: ByteArray): ByteArray = KeyRing.deriveKey(pin, salt, PIN_ROUNDS)

        /** 6 to 12 digits, not all the same and not counting straight up or down ("123456"). */
        fun pinProblem(pin: CharArray): String? {
            if (pin.size !in MIN_PIN..MAX_PIN || pin.any { it !in '0'..'9' }) return BAD_PIN
            val steps = (1 until pin.size).map { pin[it] - pin[it - 1] }.toSet()
            if (steps.size == 1 && steps.first() in -1..1) return SIMPLE_PIN
            return null
        }
    }
}

/**
 * Diagnostics "idleLock" (Prompt 9), on a lock with a store of its own and a made-up clock.
 * Counts only, 7 steps: a too simple PIN is refused; a PIN is set and the lock turned on; it
 * stays open while used; it locks after the minutes without use; a wrong PIN is refused; the
 * right PIN opens it; after 5 wrong PINs the next try must wait.
 */
object AppLockChecks {
    fun run(): Int {
        val root = java.nio.file.Files.createTempDirectory("fv-diag-lock").toFile()
        val ringFile = java.io.File(root, "keys/keyring.json")
        val ring = KeyRing(ringFile) { DpapiBox(it, java.io.File(root, "keys/dpapi")) }
        try {
            var clock = 1_000_000L
            val lock = AppLock(SealedJson(java.io.File(root, "secrets/app-lock.bin"), RecoverableBox(AppLock.KEY_ALIAS, ring)), { false }, { clock })
            var steps = 0
            if (lock.change(null, null, "123456".toCharArray(), null) == AppLock.SIMPLE_PIN) steps++
            if (lock.change(true, 5, "481937".toCharArray(), null) == null && lock.status().enabled) steps++
            clock += 4 * 60_000L
            lock.activity()
            clock += 4 * 60_000L
            if (!lock.isLocked()) steps++
            clock += 2 * 60_000L
            if (lock.isLocked()) steps++
            if (lock.unlock("000000".toCharArray()) == AppLock.WRONG_PIN && lock.isLocked()) steps++
            if (lock.unlock("481937".toCharArray()) == null && !lock.isLocked()) steps++
            lock.lockNow()
            repeat(AppLock.FREE_TRIES) { lock.unlock("000000".toCharArray()) }
            if (lock.unlock("481937".toCharArray()) == AppLock.WAIT && lock.isLocked()) steps++
            return steps
        } finally {
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<com.familyvault.web.core.SelfTest> = listOf(
        com.familyvault.web.core.selfTest("idleLock") {
            val n = runCatching { run() }.getOrDefault(0)
            com.familyvault.web.core.SelfTestResult("idleLock", n == 7, n.toLong(), 7)
        }
    )
}
