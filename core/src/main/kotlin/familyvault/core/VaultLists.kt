// Copied from Family Vault vault/src/main/java/com/familyvault/app/VaultLists.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; Grouper.OTHER -> Folders.OTHER; uses the
// partial VaultSettings port. Prompt 4 (PC): replaceAll, for choosing a folder template.
package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The categories, issuers and category rules in use (T9, spec sections 4b and 6): the shipped
 * defaults ([Categories]) until the owner edits them in Settings. Each category has its own
 * "Encrypted" switch. `Other/Unsorted` is always there and cannot be renamed or removed.
 */
class Catalog(val entries: List<Entry>, val issuers: List<Categories.Issuer>, val rules: List<Categories.Rule>) {

    class Entry(val category: Categories.Category, val encrypted: Boolean) {
        val label: String get() = Categories.label(category)
        val fixed: Boolean get() = category.other
    }

    fun byLabel(label: String?): Categories.Category? {
        val l = label?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return entries.firstOrNull { it.label.equals(l, ignoreCase = true) }?.category
    }

    fun labels(): List<String> = entries.map { it.label }

    /**
     * True when documents of [label] are saved encrypted. Unknown kinds are encrypted, to be
     * safe; grouped documents (no kind, [label] null) follow `Other/Unsorted`'s switch.
     */
    fun isEncrypted(label: String?): Boolean {
        val l = label ?: Categories.label(Categories.UNSORTED)
        return entries.firstOrNull { it.label.equals(l.trim(), ignoreCase = true) }?.encrypted ?: true
    }

    companion object {
        /** The shipped tree; a category is encrypted when its top-level folder is in [encryptedTops]. */
        fun defaults(encryptedTops: Set<String> = VaultSettings.DEFAULT_ENCRYPTED) = Catalog(
            (Categories.ALL + Categories.UNSORTED).map { Entry(it, it.other || it.path.substringBefore('/') in encryptedTops) },
            Categories.ISSUERS, Categories.RULES
        )

        val DEFAULT = defaults()
    }
}

/**
 * The owner's edits of the [Catalog], sealed whole ([SealedJson] under a [RecoverableBox], so
 * the recovery passphrase and the vault backup cover it). A list the owner never edited is
 * read from the shipped defaults; the first edit stores all three lists. A store that cannot
 * be opened is never written over: the defaults are used and every edit fails (rule 8).
 */
class VaultLists(
    private val store: SealedJson,
    /** The top-level categories the T7 setting kept encrypted, for the first edit. */
    private val legacyEncrypted: () -> Set<String> = { VaultSettings.DEFAULT_ENCRYPTED }
) {

    fun isUnreadable(): Boolean = store.isUnreadable()

    fun catalog(): Catalog = store.load()?.let { parse(it) } ?: Catalog.defaults(legacyEncrypted())

    /** True once the owner changed anything (the report counts the lists either way). */
    fun edited(): Boolean = store.load()?.has(CATEGORIES) == true

    // ---------------------------------------------------------------- categories

    /**
     * Adds a category such as "Pharmacy receipts" or "Medical/Dental", kept under each member
     * or under "Home (shared)" when [home]. Returns its label, or null when the name is empty,
     * reserved or already used.
     */
    fun addCategory(name: String, home: Boolean, encrypted: Boolean): String? {
        val path = cleanPath(name) ?: return null
        val category = Categories.Category(path, home = home)
        val label = Categories.label(category)
        return if (edit { c ->
                if (c.byLabel(label) != null) null
                else Catalog(c.entries + Catalog.Entry(category, encrypted), c.issuers, c.rules)
            }) label else null
    }

    /** Renames [old]; its issuers and rules follow. Returns the new label, or null. */
    fun renameCategory(old: String, newName: String): String? {
        val path = cleanPath(newName) ?: return null
        var label: String? = null
        val ok = edit { c ->
            val entry = c.entries.firstOrNull { it.label.equals(old, ignoreCase = true) && !it.fixed } ?: return@edit null
            val category = Categories.Category(path, home = entry.category.home)
            val next = Categories.label(category)
            if (!next.equals(old, ignoreCase = true) && c.byLabel(next) != null) return@edit null
            label = next
            Catalog(
                c.entries.map { if (it === entry) Catalog.Entry(category, it.encrypted) else it },
                c.issuers.map { if (it.category.equals(old, ignoreCase = true)) withCategory(it, next) else it },
                c.rules.map { if (it.category.equals(old, ignoreCase = true)) Categories.Rule(next, it.match, it.text, it.weight) else it }
            )
        }
        return if (ok) label else null
    }

    /**
     * Takes [label] off the list. Its rules send to [to] instead (or are dropped when [to] is
     * `Other/Unsorted`); its issuers keep no category. The documents are moved first by the caller.
     */
    fun removeCategory(label: String, to: String): Boolean = edit { c ->
        val entry = c.entries.firstOrNull { it.label.equals(label, ignoreCase = true) && !it.fixed } ?: return@edit null
        val target = c.entries.firstOrNull { it.label.equals(to, ignoreCase = true) && it !== entry } ?: return@edit null
        Catalog(
            c.entries.filter { it !== entry },
            c.issuers.map { if (it.category.equals(label, ignoreCase = true)) withCategory(it, if (target.fixed) null else target.label) else it },
            c.rules.mapNotNull {
                when {
                    !it.category.equals(label, ignoreCase = true) -> it
                    target.fixed -> null
                    else -> Categories.Rule(target.label, it.match, it.text, it.weight)
                }
            }
        )
    }

    fun setEncrypted(label: String, on: Boolean): Boolean = edit { c ->
        if (c.byLabel(label) == null) return@edit null
        Catalog(c.entries.map { if (it.label.equals(label, ignoreCase = true)) Catalog.Entry(it.category, on) else it }, c.issuers, c.rules)
    }

    // ---------------------------------------------------------------- issuers and category rules

    /** Adds an issuer ([index] null) or replaces the [index]th one. */
    fun setIssuer(index: Int?, issuer: Categories.Issuer): Boolean = edit { c ->
        if (issuer.name.isBlank() || (issuer.ifsc + issuer.phrases + issuer.gstins).none { it.isNotBlank() }) return@edit null
        val list = c.issuers.toMutableList()
        if (index == null) list += issuer else if (index in list.indices) list[index] = issuer else return@edit null
        Catalog(c.entries, list, c.rules)
    }

    fun removeIssuer(index: Int): Boolean = edit { c ->
        if (index !in c.issuers.indices) null else Catalog(c.entries, c.issuers.filterIndexed { i, _ -> i != index }, c.rules)
    }

    /** Adds a rule ([index] null) or replaces the [index]th one. A pattern that does not compile is refused. */
    fun setRule(index: Int?, rule: Categories.Rule): Boolean = edit { c ->
        if (rule.text.isBlank() || c.byLabel(rule.category) == null) return@edit null
        if (rule.match == Categories.Match.REGEX && runCatching { Regex(rule.text) }.isFailure) return@edit null
        val list = c.rules.toMutableList()
        if (index == null) list += rule else if (index in list.indices) list[index] = rule else return@edit null
        Catalog(c.entries, c.issuers, list)
    }

    fun removeRule(index: Int): Boolean = edit { c ->
        if (index !in c.rules.indices) null else Catalog(c.entries, c.issuers, c.rules.filterIndexed { i, _ -> i != index })
    }

    /**
     * PC (Prompt 4): the whole catalog replaced at once, when the owner chooses a folder template.
     * `Other/Unsorted` is added back by [parse] if the template left it out.
     */
    fun replaceAll(catalog: Catalog): Boolean = synchronized(lock) {
        store.load() ?: return false
        store.save(toJson(catalog))
    }

    // ---------------------------------------------------------------- storage

    private fun edit(change: (Catalog) -> Catalog?): Boolean = synchronized(lock) {
        val state = store.load() ?: return false
        val next = change(parse(state)) ?: return false
        store.save(toJson(next))
    }

    private fun parse(o: JSONObject): Catalog {
        val encryptedTops by lazy { legacyEncrypted() }
        val defaults by lazy { Catalog.defaults(encryptedTops) }
        val entries = o.optJSONArray(CATEGORIES)?.let { a ->
            (0 until a.length()).map { i ->
                val e = a.getJSONObject(i)
                Catalog.Entry(Categories.Category(e.optString("path"), e.optBoolean("home"), e.optBoolean("other")), e.optBoolean("encrypted", true))
            }.filter { it.category.path.isNotBlank() }
        } ?: defaults.entries
        // Other/Unsorted is always there.
        val withUnsorted = if (entries.any { it.fixed && it.category.path == Categories.UNSORTED.path }) entries
        else entries + Catalog.Entry(Categories.UNSORTED, true)
        val issuers = o.optJSONArray(ISSUERS)?.let { a -> (0 until a.length()).map { issuerOf(a.getJSONObject(it)) } } ?: defaults.issuers
        val rules = o.optJSONArray(RULES)?.let { a ->
            (0 until a.length()).mapNotNull { i ->
                val r = a.getJSONObject(i)
                val match = runCatching { Categories.Match.valueOf(r.optString("match")) }.getOrNull() ?: return@mapNotNull null
                Categories.Rule(r.optString("category"), match, r.optString("text"), r.optInt("weight", 1))
            }
        } ?: defaults.rules
        return Catalog(withUnsorted, issuers, rules)
    }

    private fun toJson(c: Catalog): JSONObject = JSONObject()
        .put(CATEGORIES, JSONArray(c.entries.map {
            JSONObject().put("path", it.category.path).put("home", it.category.home).put("other", it.category.other).put("encrypted", it.encrypted)
        }))
        .put(ISSUERS, JSONArray(c.issuers.map {
            JSONObject().put("name", it.name).put("short", it.short).put("ifsc", JSONArray(it.ifsc)).put("phrases", JSONArray(it.phrases))
                .put("gstins", JSONArray(it.gstins)).put("category", it.category ?: "")
        }))
        .put(RULES, JSONArray(c.rules.map {
            JSONObject().put("category", it.category).put("match", it.match.name).put("text", it.text).put("weight", it.weight)
        }))

    private fun issuerOf(o: JSONObject): Categories.Issuer {
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        return Categories.Issuer(
            o.optString("name"), o.optString("short"), list("ifsc"), list("phrases"), list("gstins"),
            o.optString("category").takeIf { it.isNotEmpty() }
        )
    }

    private val lock = Any()

    companion object {
        private const val CATEGORIES = "categories"
        private const val ISSUERS = "issuers"
        private const val RULES = "rules"
        const val KEY_ALIAS = "fv_vault_lists"

        fun forApp(context: AppContext, ring: KeyRing = KeyRing.forApp(context)): VaultLists {
            val settings = VaultSettings(context)
            return VaultLists(
                SealedJson(File(context.noBackupFilesDir, "secrets/vault-lists.bin"), RecoverableBox(KEY_ALIAS, ring))
            ) { settings.encryptedCategories }
        }

        fun withCategory(i: Categories.Issuer, category: String?) = Categories.Issuer(i.name, i.short, i.ifsc, i.phrases, i.gstins, category)

        /**
         * A category name made safe for a folder: each part trimmed and cleaned, at most 3 parts
         * and 60 characters. Null when empty or when it starts with a reserved folder
         * ("Home (shared)", "Other") or a ".".
         */
        fun cleanPath(name: String): String? {
            val parts = name.split('/').map { SaveJob.safeName(it.trim()).replace(Regex("\\s+"), " ") }.filter { it.isNotBlank() && it != "_" }
            if (parts.isEmpty() || parts.size > 3) return null
            val first = parts[0]
            if (first.equals(Categories.HOME, ignoreCase = true) || first.equals(Folders.OTHER, ignoreCase = true)) return null
            return parts.joinToString("/").take(60).trim('/', ' ').ifEmpty { null }
        }
    }
}
