package com.familyvault.web.core

import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The random token created at each launch (rule 7). It lives in memory only and is never
 * written to disk or to a log.
 */
class SessionToken private constructor(private val value: String) {

    /** Constant-time comparison, so the answer time gives nothing away. */
    fun matches(candidate: String?): Boolean {
        if (candidate == null) return false
        return MessageDigest.isEqual(value.toByteArray(), candidate.toByteArray())
    }

    /** Only for building the browser address and the cookie. Never log this. */
    fun reveal(): String = value

    val bits: Int get() = BYTES * 8

    override fun toString(): String = "SessionToken(hidden)"

    companion object {
        private const val BYTES = 32
        private val random = SecureRandom()

        fun create(): SessionToken {
            val bytes = ByteArray(BYTES)
            random.nextBytes(bytes)
            return SessionToken(Base64.getUrlEncoder().withoutPadding().encodeToString(bytes))
        }

        /** For tests only. */
        fun forTest(value: String): SessionToken = SessionToken(value)
    }
}
