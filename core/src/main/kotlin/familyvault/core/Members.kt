// Copied from Family Vault vault/src/main/java/com/familyvault/app/Members.kt at commit ae75b70;
// changes: see the PR; shims only (AppContext, java.util.Base64, DpapiBox, PDFBox 3, kxml2, Folders).
package familyvault.core

import java.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID

/**
 * Family members and their identifiers (spec sections 4a and 6), the settings that decide
 * who a document belongs to. Never hard-coded: the owner adds them on the phone.
 *
 * An identifier is never stored in full: only a salted SHA-256 of the full number (for
 * matching) and its last 4 characters (for display). The salt is random per phone. Card and
 * Aadhaar numbers keep the last 4 only. Everything is sealed with a Keystore key in app
 * storage ([SealedJson]) until the SQLCipher database exists. Never in logs or reports.
 */
class Members(private val store: SealedJson) {

    enum class IdType(val label: String, val last4Only: Boolean = false) {
        ACCOUNT("Account number"),
        CUSTOMER_ID("Customer ID"),
        CARD("Card (last 4)", last4Only = true),
        POLICY("Policy number"),
        PAN("PAN"),
        AADHAAR("Aadhaar (last 4)", last4Only = true),
        VOTER_ID("Voter ID"),
        MOBILE("Mobile number"),
        CONSUMER("Consumer number"),
        LEARNED("Number from a document")
    }

    class Identifier(val type: IdType, val hash: String, val last4: String)

    /**
     * [former]: removed in Settings with "Keep in Other/Former members" (T9): their documents
     * stay under that folder, and their numbers and names no longer match new documents.
     */
    class Member(val id: String, val name: String, val spellings: List<String>, val identifiers: List<Identifier>, val former: Boolean = false) {
        /** The name and every spelling, for matching on names. */
        val names: List<String> get() = (listOf(name) + spellings).map { it.trim() }.filter { it.length >= 3 }
    }

    fun isUnreadable(): Boolean = store.isUnreadable()

    /** T7: sealed again under its recoverable key, if it was sealed before the key ring existed. */
    fun reseal(): Boolean = synchronized(lock) { store.reseal() }

    fun all(): List<Member> {
        val list = store.load()?.optJSONArray(MEMBERS) ?: return emptyList()
        return (0 until list.length()).map { memberOf(list.getJSONObject(it)) }
    }

    fun byId(id: String): Member? = all().firstOrNull { it.id == id }

    /** Members still in the family (not former ones): the ones shown and matched. */
    fun active(): List<Member> = all().filter { !it.former }

    // ---------------------------------------------------------------- T9 Settings

    fun rename(memberId: String, name: String): Boolean =
        name.isNotBlank() && update { state -> edit(state, memberId) { it.put("name", name.trim()) } } == true

    fun setSpellings(memberId: String, spellings: List<String>): Boolean = update { state ->
        edit(state, memberId) { it.put("spellings", JSONArray(spellings.map { s -> s.trim() }.filter { s -> s.isNotEmpty() })) }
    } == true

    /** Removes the [index]th number of [memberId]. */
    fun removeIdentifier(memberId: String, index: Int): Boolean = update { state ->
        edit(state, memberId) { m ->
            val ids = m.optJSONArray("identifiers") ?: JSONArray()
            if (index !in 0 until ids.length()) return@edit false
            val kept = JSONArray()
            for (i in 0 until ids.length()) if (i != index) kept.put(ids.get(i))
            m.put("identifiers", kept)
        }
    } == true

    /** "Keep in Other/Former members": the member stays on file, hidden and never matched. */
    fun retire(memberId: String): Boolean = update { state -> edit(state, memberId) { it.put("former", true) } } == true

    /** Takes the member off the list. Only after their documents were moved to someone else or to Unsorted. */
    fun delete(memberId: String): Boolean = update { state ->
        val list = state.getJSONArray(MEMBERS)
        val kept = JSONArray()
        for (i in 0 until list.length()) if (list.getJSONObject(i).optString("id") != memberId) kept.put(list.getJSONObject(i))
        state.put(MEMBERS, kept)
        kept.length() < list.length()
    } == true

    private fun edit(state: JSONObject, memberId: String, change: (JSONObject) -> Any?): Boolean {
        val list = state.getJSONArray(MEMBERS)
        for (i in 0 until list.length()) {
            val m = list.getJSONObject(i)
            if (m.optString("id") == memberId) return change(m) != false
        }
        return false
    }

    /** Adds a member; returns the new id, or null when the store cannot be opened. */
    fun add(name: String, spellings: List<String> = emptyList()): String? = update { state ->
        val id = UUID.randomUUID().toString()
        state.getJSONArray(MEMBERS).put(
            JSONObject().put("id", id).put("name", name.trim())
                .put("spellings", JSONArray(spellings.map { it.trim() }.filter { it.isNotEmpty() }))
                .put("identifiers", JSONArray())
        )
        id
    }

    /** Adds the identifier [raw] (typed by the owner) to [memberId]: hashed with the salt, last 4 kept. */
    fun addIdentifier(memberId: String, type: IdType, raw: String): Boolean {
        val normalized = normalize(type, raw)
        if (normalized.length < 4) return false
        return update { state ->
            val hash = if (type.last4Only) "" else hash(saltOf(state), normalized)
            addTo(state, memberId, type, hash, normalized.takeLast(4))
        } == true
    }

    /** Adds a number found in a document (owner correction, approved), already hashed by [hashOf]. */
    fun addLearned(memberId: String, hash: String, last4: String): Boolean =
        update { state -> addTo(state, memberId, IdType.LEARNED, hash, last4) } == true

    /** Salted hashes of [candidates] (normalized numbers), with this phone's salt. Empty when the store cannot be opened. */
    fun hashOf(candidates: Collection<String>): Map<String, String> {
        val state = store.load() ?: return emptyMap()
        val salt = state.optString(SALT).takeIf { it.isNotEmpty() }?.let { Base64.getDecoder().decode(it) } ?: return emptyMap()
        return candidates.associateWith { hash(salt, it) }
    }

    private fun addTo(state: JSONObject, memberId: String, type: IdType, hash: String, last4: String): Boolean {
        val list = state.getJSONArray(MEMBERS)
        for (i in 0 until list.length()) {
            val m = list.getJSONObject(i)
            if (m.optString("id") != memberId) continue
            val ids = m.optJSONArray("identifiers") ?: JSONArray().also { m.put("identifiers", it) }
            for (j in 0 until ids.length()) {
                val e = ids.getJSONObject(j)
                if (e.optString("hash") == hash && e.optString("last4") == last4) return true
            }
            ids.put(JSONObject().put("type", type.name).put("hash", hash).put("last4", last4))
            return true
        }
        return false
    }

    /** Loads, changes and saves under one lock; null when the store cannot be opened. */
    private fun <T> update(change: (JSONObject) -> T): T? = synchronized(lock) {
        val state = store.load() ?: return null
        if (!state.has(MEMBERS)) state.put(MEMBERS, JSONArray())
        saltOf(state)
        val result = change(state)
        if (!store.save(state)) return null
        result
    }

    private fun saltOf(state: JSONObject): ByteArray {
        val existing = state.optString(SALT)
        if (existing.isNotEmpty()) return Base64.getDecoder().decode(existing)
        val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
        state.put(SALT, Base64.getEncoder().encodeToString(salt))
        return salt
    }

    private fun memberOf(o: JSONObject): Member {
        val spellings = o.optJSONArray("spellings")
        val ids = o.optJSONArray("identifiers")
        return Member(
            o.optString("id"), o.optString("name"),
            (0 until (spellings?.length() ?: 0)).map { spellings!!.getString(it) },
            (0 until (ids?.length() ?: 0)).map {
                val e = ids!!.getJSONObject(it)
                Identifier(
                    runCatching { IdType.valueOf(e.optString("type")) }.getOrDefault(IdType.LEARNED),
                    e.optString("hash"), e.optString("last4")
                )
            },
            o.optBoolean("former")
        )
    }

    private val lock = Any()

    companion object {
        private const val MEMBERS = "members"
        private const val SALT = "salt"
        const val KEY_ALIAS = "fv_members"

        fun forApp(context: AppContext) =
            Members(SealedJson(File(context.noBackupFilesDir, "secrets/members.bin"), RecoverableBox(KEY_ALIAS, KeyRing.forApp(context))))

        private fun hash(salt: ByteArray, normalized: String): String =
            MessageDigest.getInstance("SHA-256").apply { update(salt); update(normalized.toByteArray(Charsets.UTF_8)) }
                .digest().joinToString("") { "%02x".format(it) }

        /** Upper case, no spaces, dashes, dots or slashes; a mobile number without +91 or a leading 0. */
        fun normalize(type: IdType, raw: String): String {
            val clean = raw.uppercase().filter { it.isLetterOrDigit() }
            if (type == IdType.MOBILE) {
                if (clean.length == 12 && clean.startsWith("91")) return clean.substring(2)
                if (clean.length == 11 && clean.startsWith("0")) return clean.substring(1)
            }
            return clean
        }

        /**
         * Numbers in a document that could be identifiers, normalized the same way: words of
         * 6 to 20 letters and digits with at least 4 digits, plus 2 or 3 digit groups written
         * apart ("1234 5678 9012", "98765 43210"). Kept in memory only.
         */
        fun candidates(text: String): Set<String> {
            val out = linkedSetOf<String>()
            val words = text.split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotEmpty() }
            for (w in words) {
                val up = w.uppercase()
                if (up.length in 6..20 && up.count { it.isDigit() } >= 4 && up.all { it in 'A'..'Z' || it in '0'..'9' }) {
                    out += up
                    addMobileForms(out, up)
                }
            }
            val groups = Regex("(?<![\\d])(\\d{2,6})(?:[ -](\\d{2,6}))(?:[ -](\\d{2,6}))?(?![\\d])").findAll(text)
            for (g in groups) {
                val joined = g.groupValues.drop(1).joinToString("")
                if (joined.length in 8..18) {
                    out += joined
                    addMobileForms(out, joined)
                }
            }
            return out
        }

        private fun addMobileForms(out: MutableSet<String>, digits: String) {
            if (digits.length == 12 && digits.startsWith("91") && digits.all { it.isDigit() }) out += digits.substring(2)
            if (digits.length == 11 && digits.startsWith("0") && digits.all { it.isDigit() }) out += digits.substring(1)
        }

        /** The last 4 digits of masked numbers such as "XXXXXX1234" or "**** **** **** 1234". */
        fun maskedLast4(text: String): Set<String> =
            Regex("(?:[Xx*•]{2,}[ -]?){1,4}\\d{0,6}?(\\d{4})(?!\\d)").findAll(text).map { it.groupValues[1] }.toSet()
    }
}
