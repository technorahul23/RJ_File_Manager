package com.familyvault.web.server

import com.familyvault.web.core.SessionToken

/**
 * Rule 7: every request must come to the app's own address, from the app's own page, with the
 * session token created at launch.
 *
 * How the token travels: the browser is opened at `/?t=<token>`. That first request gets a
 * cookie holding the token (HttpOnly, SameSite=Strict, this port only by name) and is sent on
 * to `/` so the token leaves the address bar. Every later request carries the cookie.
 *
 * This is a pure function so it can be tested directly and re-checked by Diagnostics.
 */
class LocalhostGuard(private val token: SessionToken, private val port: () -> Int) {

    sealed interface Decision {
        data object Allow : Decision
        /** Valid token in the address: set the cookie and send the browser to [cleanPath]. */
        data class SetCookieAndRedirect(val cleanPath: String) : Decision
        data class Reject(val status: Int, val reason: Reason) : Decision
    }

    enum class Reason { WRONG_HOST, WRONG_ORIGIN, CROSS_SITE, NO_TOKEN, WRONG_TOKEN }

    val ownHost: String get() = "127.0.0.1:${port()}"
    val ownOrigin: String get() = "http://$ownHost"
    val cookieName: String get() = "fv_session_${port()}"

    fun decide(
        method: String,
        path: String,
        host: String?,
        origin: String?,
        secFetchSite: String?,
        queryToken: String?,
        cookieToken: String?,
    ): Decision {
        // DNS rebinding: another website's name pointed at 127.0.0.1 still sends its own Host.
        if (port() <= 0 || host == null || !host.equals(ownHost, ignoreCase = true)) {
            return Decision.Reject(403, Reason.WRONG_HOST)
        }
        // A page from another website: browsers add Origin to its requests.
        if (origin != null && origin != ownOrigin) {
            return Decision.Reject(403, Reason.WRONG_ORIGIN)
        }
        if (secFetchSite != null && secFetchSite.equals("cross-site", ignoreCase = true)) {
            return Decision.Reject(403, Reason.CROSS_SITE)
        }
        if (queryToken != null) {
            val isPage = method.equals("GET", ignoreCase = true) && !path.startsWith("/api/")
            return if (isPage && token.matches(queryToken)) {
                Decision.SetCookieAndRedirect(path.ifEmpty { "/" })
            } else {
                Decision.Reject(401, Reason.WRONG_TOKEN)
            }
        }
        if (cookieToken == null) return Decision.Reject(401, Reason.NO_TOKEN)
        if (!token.matches(cookieToken)) return Decision.Reject(401, Reason.WRONG_TOKEN)
        return Decision.Allow
    }

    /**
     * Diagnostics: feeds the guard three bad requests (wrong Host, wrong Origin, no token) and
     * one good one. Returns how many bad requests were rejected (should be 3) and whether the
     * good one passed.
     */
    fun selfCheck(): Pair<Int, Boolean> {
        val goodCookie = token.reveal()
        val bad = listOf(
            decide("GET", "/api/health", "attacker.example:${port()}", null, null, null, goodCookie),
            decide("GET", "/api/health", ownHost, "http://attacker.example", null, null, goodCookie),
            decide("GET", "/api/health", ownHost, null, null, null, null),
        )
        val rejected = bad.count { it is Decision.Reject }
        val good = decide("GET", "/api/health", ownHost, ownOrigin, "same-origin", null, goodCookie)
        return rejected to (good == Decision.Allow)
    }
}
