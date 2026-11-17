package com.familyvault.web.server

import com.familyvault.web.core.SessionToken

/**
 * Rule 7: every request must come to the app's own address, from the app's own page, with the
 * session token created at launch.
 *
 * How the token travels: the browser is opened at `/?t=<code>`, where the code is a one-time
 * launch code ([LaunchCodes]), never the token. That first request gets a cookie holding the
 * token (HttpOnly, SameSite=Strict) and is sent on to `/` so the code leaves the address bar.
 * Every later request carries the cookie. The token itself lives in memory only.
 *
 * Checks, in order (Prompt 9):
 * 1. Host is exactly `127.0.0.1:<port>` (DNS rebinding).
 * 2. Origin, when sent, is exactly the app's own (another website, or another local port).
 * 3. Sec-Fetch-Site, when sent, is `same-origin`, or `none` for a page the owner opened
 *    (`same-site` is another program's page on 127.0.0.1: cookies do not tell ports apart).
 * 4. Only GET, HEAD and POST. No CORS: a preflight (OPTIONS) is refused, and no response ever
 *    carries an Access-Control header.
 * 5. A POST to the API must carry the app's own Origin and a JSON body, so a plain form on
 *    another page cannot send one.
 * 6. The session cookie, or a valid launch code on a page address.
 *
 * This is a pure function so it can be tested directly and re-checked by Diagnostics.
 */
class LocalhostGuard(private val token: SessionToken, private val port: () -> Int, val launch: LaunchCodes = LaunchCodes()) {

    sealed interface Decision {
        data object Allow : Decision
        /** Valid launch code in the address: set the cookie and send the browser to [cleanPath]. */
        data class SetCookieAndRedirect(val cleanPath: String) : Decision
        data class Reject(val status: Int, val reason: Reason) : Decision
    }

    enum class Reason { WRONG_HOST, WRONG_ORIGIN, CROSS_SITE, WRONG_METHOD, NOT_JSON, NO_TOKEN, WRONG_TOKEN }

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
        contentType: String? = null,
    ): Decision {
        val isApi = path.startsWith("/api/") || path == "/api"
        // DNS rebinding: another website's name pointed at 127.0.0.1 still sends its own Host.
        if (port() <= 0 || host == null || !host.equals(ownHost, ignoreCase = true)) {
            return Decision.Reject(403, Reason.WRONG_HOST)
        }
        // A page from another website: browsers add Origin to its requests.
        if (origin != null && origin != ownOrigin) {
            return Decision.Reject(403, Reason.WRONG_ORIGIN)
        }
        if (secFetchSite != null) {
            val site = secFetchSite.lowercase()
            val fine = site == "same-origin" || (site == "none" && !isApi)
            if (!fine) return Decision.Reject(403, Reason.CROSS_SITE)
        }
        val m = method.uppercase()
        if (m != "GET" && m != "HEAD" && m != "POST") return Decision.Reject(405, Reason.WRONG_METHOD)
        if (m == "POST") {
            if (origin == null) return Decision.Reject(403, Reason.WRONG_ORIGIN)
            if (isApi && contentType?.lowercase()?.startsWith("application/json") != true) {
                return Decision.Reject(415, Reason.NOT_JSON)
            }
        }
        if (queryToken != null) {
            val isPage = m == "GET" && !isApi
            return if (isPage && launch.redeem(queryToken)) {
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
     * Diagnostics: feeds the guard [BAD_CASES] bad requests and one good one. Returns how many
     * bad requests were rejected (should be [BAD_CASES]) and whether the good one passed. Uses
     * no launch code of the owner's: the one it makes is used up here.
     */
    fun selfCheck(): Pair<Int, Boolean> {
        val goodCookie = token.reveal()
        val code = launch.issue()
        val firstUse = decide("GET", "/", ownHost, null, "none", code, null)
        val json = "application/json"
        val bad = listOf(
            decide("GET", "/api/health", "attacker.example:${port()}", null, null, null, goodCookie),
            decide("GET", "/api/health", ownHost, "http://attacker.example", null, null, goodCookie),
            decide("GET", "/api/health", ownHost, null, null, null, null),
            decide("GET", "/api/health", ownHost, null, "same-site", null, goodCookie),
            decide("POST", "/api/sort/apply", ownHost, null, null, null, goodCookie, json),
            decide("POST", "/api/sort/apply", ownHost, ownOrigin, "same-origin", null, goodCookie, "text/plain"),
            decide("OPTIONS", "/api/health", ownHost, ownOrigin, null, null, goodCookie),
            decide("GET", "/", ownHost, null, "none", code, null),
            decide("GET", "/", ownHost, null, "none", goodCookie, null),
        )
        val rejected = bad.count { it is Decision.Reject }
        val good = decide("GET", "/api/health", ownHost, ownOrigin, "same-origin", null, goodCookie) == Decision.Allow &&
            decide("POST", "/api/sort/apply", ownHost, ownOrigin, "same-origin", null, goodCookie, json) == Decision.Allow &&
            firstUse is Decision.SetCookieAndRedirect
        return rejected to good
    }

    companion object {
        /** How many bad requests [selfCheck] sends. */
        const val BAD_CASES = 9
    }
}
