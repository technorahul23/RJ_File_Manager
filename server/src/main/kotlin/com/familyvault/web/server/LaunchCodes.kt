package com.familyvault.web.server

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * One-time codes for opening the page (Prompt 9, rule 7).
 *
 * The browser is opened at `/?t=<code>`. That address stays in the browser's history and, for a
 * moment, in the command line Windows uses to start the browser. So the address never holds the
 * session token itself: it holds a code that works once, within [LIFETIME_MILLIS], and is then
 * traded for the session cookie. A code read later from the history opens nothing.
 *
 * Codes live in memory only.
 */
class LaunchCodes(private val now: () -> Long = System::currentTimeMillis) {
    private class Code(val value: String, val expiresAt: Long)

    private val codes = ArrayList<Code>()

    /** A new code for one browser address. */
    @Synchronized
    fun issue(): String {
        purge()
        // Only the newest few are kept: each start of the browser makes one.
        while (codes.size >= MAX_OPEN) codes.removeAt(0)
        val bytes = ByteArray(BYTES).also { random.nextBytes(it) }
        val value = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        codes.add(Code(value, now() + LIFETIME_MILLIS))
        return value
    }

    /** True once for a code [issue] made, if it has not expired. The code is used up either way. */
    @Synchronized
    fun redeem(candidate: String?): Boolean {
        purge()
        if (candidate == null) return false
        val given = candidate.toByteArray()
        // Every code is compared, so the time taken says nothing about which one was close.
        var found: Code? = null
        for (c in codes) if (MessageDigest.isEqual(c.value.toByteArray(), given)) found = c
        if (found != null) codes.remove(found)
        return found != null
    }

    @Synchronized
    fun openCount(): Int {
        purge()
        return codes.size
    }

    private fun purge() {
        val t = now()
        codes.removeAll { it.expiresAt <= t }
    }

    companion object {
        /** Long enough for a slow browser to start; short enough that an old address is useless. */
        const val LIFETIME_MILLIS = 2 * 60 * 1000L
        const val MAX_OPEN = 8
        private const val BYTES = 32
        private val random = SecureRandom()
    }
}
