// Copied from Family Vault vault/src/main/java/com/familyvault/app/Classifier.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; Grouper.OTHER -> Folders.OTHER.
// Prompt 4 (PC): Result.rule, the rule that decided the category, for the plan shown in Review.
package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * The classifier (T6, spec sections 4a and 4b). Rules first, in this order: issuer by exact
 * identifiers, member by identifiers then by name, category by rules. A document is filed
 * automatically only with a member match and a score of at least 2 from: issuer identifier,
 * category phrase, an amount, a document date, less one for each negative sign (adverts,
 * specimens, blank fields, book signs). Everything else waits for Gemma; Gemma's fields are
 * then checked by the same code, which still decides the member. Still unsure: "Check these".
 *
 * Works on text in memory. Results hold document data (dates, amounts, issuers): they are
 * kept sealed ([ClassResults]) and shown on screen only, never in the report.
 */
class Classifier(
    private val members: Members,
    private val ownerRules: OwnerRules,
    /** T9: the owner's categories, issuers and category rules; null uses the shipped lists. */
    private val lists: VaultLists? = null
) {

    /** The categories, issuers and category rules in use now. */
    fun catalog(): Catalog = lists?.catalog() ?: Catalog.DEFAULT

    enum class Settled(val label: String) {
        RULES("filed by rules"),
        GEMMA("filed by Gemma"),
        OWNER("filed by you"),
        WAITING("waiting for Gemma"),
        NOT_PERSONAL("not a personal record"),
        CHECK("to check")
    }

    class Result(
        val path: String,
        val key: String,
        val settled: Settled,
        val memberIds: List<String>,
        /** How the member was found: identifier, last4, name, or empty. */
        val memberBy: String,
        val category: String?,
        val issuer: String?,
        val issuerShort: String?,
        /** yyyy-MM-dd, or null. */
        val date: String?,
        val amount: String?,
        val score: Int,
        val positives: List<String>,
        val negatives: List<String>,
        val folder: String?,
        val fileName: String?,
        /** T9: the owner renamed the file; the name is kept when the document is filed again. */
        val ownerNamed: Boolean = false,
        /**
         * PC (Prompt 4): the rule that decided the category, as "KIND:text" (ANY, ALL, EXACT, REGEX,
         * FUZZY: a shipped or edited rule; TAUGHT: a phrase the owner taught; SENDER: the owner's
         * sender rule; ISSUER: the issuer's usual head; OWNER: chosen by hand; AI). Screen only.
         */
        val rule: String = ""
    ) {
        val filed: Boolean get() = settled == Settled.RULES || settled == Settled.GEMMA || settled == Settled.OWNER

        fun toJson(): JSONObject = JSONObject().put("path", path).put("key", key).put("settled", settled.name)
            .put("members", JSONArray(memberIds)).put("memberBy", memberBy).put("category", category).put("issuer", issuer)
            .put("issuerShort", issuerShort).put("date", date).put("amount", amount).put("score", score)
            .put("positives", JSONArray(positives)).put("negatives", JSONArray(negatives))
            .put("folder", folder).put("fileName", fileName).put("named", ownerNamed).put("rule", rule)

        fun with(settled: Settled): Result = Result(
            path, key, settled, memberIds, memberBy, category, issuer, issuerShort, date, amount, score, positives, negatives, folder, fileName, ownerNamed, rule
        )

        /** The same document under the owner's own file name. */
        fun named(name: String): Result = Result(
            path, key, settled, memberIds, memberBy, category, issuer, issuerShort, date, amount, score, positives, negatives, folder, name, true, rule
        )

        companion object {
            fun fromJson(o: JSONObject): Result? {
                val settled = runCatching { Settled.valueOf(o.optString("settled")) }.getOrNull() ?: return null
                fun str(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
                fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
                return Result(
                    o.optString("path"), o.optString("key"), settled, list("members"), o.optString("memberBy"),
                    str("category"), str("issuer"), str("issuerShort"), str("date"), str("amount"), o.optInt("score"),
                    list("positives"), list("negatives"), str("folder"), str("fileName"), o.optBoolean("named"), o.optString("rule")
                )
            }
        }
    }

    /** What Gemma read from a document (spec section 4a, step 1). Never logged. */
    class GemmaAnswer(
        val category: String?,
        val issuer: String?,
        val date: String?,
        val amount: String?,
        val names: List<String>,
        val identifiers: List<String>,
        /** True: a personal record; false: general information or an advert; null: not said. */
        val personal: Boolean?
    )

    /** The rule pass on [text], the document's text (or its first pages). */
    fun classify(path: String, key: String, text: String): Result {
        val catalog = catalog()
        val issuerHit = findIssuer(text, catalog)
        val member = findMember(text, emptyList(), emptyList())
        val categoryHit = findCategory(text, issuerHit, catalog)
        val date = findDate(text)
        val amount = findAmount(text)
        val negatives = negativeSigns(text)

        val positives = buildList {
            if (issuerHit?.byIdentifier == true) add("issuer identifier")
            if (categoryHit?.byPhrase == true) add("category phrase")
            if (amount != null) add("amount")
            if (date != null) add("document date")
        }
        val score = positives.size - negatives.size
        val category = categoryHit?.label
        val blankForm = negatives.contains(BLANK_FORM)
        val settled = when {
            text.isBlank() -> Settled.CHECK
            // No member match: never filed automatically. A blank form never either.
            member.ids.isNotEmpty() && score >= 2 && category != null && !blankForm -> Settled.RULES
            else -> Settled.WAITING
        }
        return result(path, key, settled, member, category, issuerHit, date, amount, score, positives, negatives, catalog, categoryHit?.rule.orEmpty())
    }

    /**
     * Settles a document that waited, with Gemma's [answer] and the document's [text]. Code,
     * not Gemma, decides the member: from the identifiers and names Gemma found, then the text.
     */
    fun settleWithGemma(before: Result, text: String, answer: GemmaAnswer): Result {
        val catalog = catalog()
        val issuerHit = findIssuer(text, catalog) ?: answer.issuer?.let { IssuerHit(it.trim(), shortOf(it), byIdentifier = false, category = null) }
        val member = findMember(text, answer.identifiers, answer.names)
        val category = catalog.byLabel(answer.category.orEmpty())?.let { Categories.label(it) }
            ?: findCategory(text, issuerHit, catalog)?.label
        val date = findDate(text) ?: answer.date?.let { findDate(it) }
        val amount = findAmount(text) ?: answer.amount?.let { a -> a.filter { it.isDigit() || it == '.' }.takeIf { it.isNotEmpty() } }
        val settled = when {
            answer.personal == false -> Settled.NOT_PERSONAL
            answer.personal == true && member.ids.isNotEmpty() && category != null && (date != null || amount != null) &&
                !before.negatives.contains(BLANK_FORM) -> Settled.GEMMA
            else -> Settled.CHECK
        }
        return result(before.path, before.key, settled, member, category, issuerHit, date, amount, before.score, before.positives, before.negatives, catalog, "AI:")
    }

    /** The owner's choice: member and category set by hand. */
    fun settleByOwner(before: Result, memberId: String, category: String, issuer: String?): Result {
        val hit = issuer?.takeIf { it.isNotBlank() }?.let { IssuerHit(it.trim(), shortOf(it), byIdentifier = false, category = null) }
            ?: before.issuer?.let { IssuerHit(it, before.issuerShort ?: shortOf(it), byIdentifier = false, category = null) }
        return result(
            before.path, before.key, Settled.OWNER, MemberHit(listOf(memberId), "owner"), category, hit,
            before.date, before.amount, before.score, before.positives, before.negatives, catalog(), "OWNER:"
        )
    }

    /**
     * T9: the same document filed again after a Settings change (a member renamed or removed,
     * a category renamed or removed, or moved by the owner): its folder and file name are
     * worked out again with today's members and categories. A name the owner gave is kept.
     */
    fun refile(
        before: Result,
        memberIds: List<String> = before.memberIds,
        category: String? = before.category,
        settled: Settled = before.settled
    ): Result {
        val hit = before.issuer?.let { IssuerHit(it, before.issuerShort ?: shortOf(it), byIdentifier = false, category = null) }
        val again = result(
            before.path, before.key, settled, MemberHit(memberIds, before.memberBy), category, hit,
            before.date, before.amount, before.score, before.positives, before.negatives, catalog(),
            if (settled == Settled.OWNER && before.settled != Settled.OWNER) "OWNER:" else before.rule
        )
        val name = before.fileName
        return if (before.ownerNamed && name != null && again.fileName != null) again.named(name) else again
    }

    // ---------------------------------------------------------------- finding things

    class IssuerHit(val name: String, val short: String, val byIdentifier: Boolean, val category: String?)

    class MemberHit(val ids: List<String>, val by: String)

    private class CategoryHit(val label: String, val byPhrase: Boolean, val rule: String)

    /** Issuer by exact identifiers: IFSC prefix, GSTIN, or a known phrase (shipped or the owner's). */
    fun findIssuer(text: String, catalog: Catalog = catalog()): IssuerHit? {
        for (m in IFSC.findAll(text)) {
            val prefix = m.groupValues[1]
            catalog.issuers.firstOrNull { prefix in it.ifsc }?.let { return IssuerHit(it.name, it.short, true, it.category) }
        }
        for (rule in ownerRules.senders()) {
            if (rule.phrase.isNotBlank() && text.contains(rule.phrase, ignoreCase = true)) {
                return IssuerHit(rule.name, shortOf(rule.name), true, rule.category)
            }
        }
        for (issuer in catalog.issuers) {
            val hit = issuer.phrases.any { it.isNotBlank() && text.contains(it, ignoreCase = true) } ||
                issuer.gstins.any { it.isNotBlank() && text.contains(it, ignoreCase = true) }
            if (hit) return IssuerHit(issuer.name, issuer.short, true, issuer.category)
        }
        if (GSTIN.containsMatchIn(text)) return IssuerHit("Business with a GSTIN", "GST", true, null)
        return null
    }

    /**
     * The member, by identifiers first (salted hashes of the full numbers), then by the last 4
     * of masked numbers when only one member has them, then by name. Several members by
     * identifier: a joint document, linked to each. Several by name only: not decided.
     */
    fun findMember(text: String, extraIds: List<String>, extraNames: List<String>): MemberHit {
        // T9: a former member's numbers and names no longer match new documents.
        val all = members.active()
        if (all.isEmpty()) return MemberHit(emptyList(), "")
        val found = Members.candidates(text) + extraIds.flatMap { Members.candidates(it) + it.uppercase().filter { c -> c.isLetterOrDigit() } }
        val hashes = members.hashOf(found).values.toSet()
        val byId = all.filter { m -> m.identifiers.any { it.hash.isNotEmpty() && it.hash in hashes } }
        if (byId.isNotEmpty()) return MemberHit(byId.map { it.id }, "identifier")
        val masked = Members.maskedLast4(text) + extraIds.mapNotNull { id -> id.filter { it.isDigit() }.takeIf { it.length >= 4 }?.takeLast(4) }
        val byLast4 = all.filter { m -> m.identifiers.any { it.last4 in masked } }
        if (byLast4.size == 1) return MemberHit(listOf(byLast4[0].id), "last4")
        val haystack = text + "\n" + extraNames.joinToString("\n")
        val byName = all.filter { m -> m.names.any { name -> containsName(haystack, name) } }
        if (byName.size == 1) return MemberHit(listOf(byName[0].id), "name")
        return MemberHit(emptyList(), "")
    }

    private fun findCategory(text: String, issuer: IssuerHit?, catalog: Catalog): CategoryHit? {
        val scores = linkedMapOf<String, Int>()
        val words by lazy { PdfReader.words(text) }
        // PC (Prompt 4): the strongest matching rule per category is remembered, to show in the plan.
        val because = hashMapOf<String, Categories.Rule>()
        for (rule in catalog.rules) {
            if (!matches(rule, text, words)) continue
            scores[rule.category] = (scores[rule.category] ?: 0) + rule.weight
            if ((because[rule.category]?.weight ?: 0) < rule.weight) because[rule.category] = rule
        }
        // R1 (self-test 22): a rule the owner taught (a correction, or a group moved into a
        // category) is the owner's own decision, so it wins over the shipped phrases that also
        // match: a pharmacy receipt moved to Receipts no longer goes back to Medical bills.
        val taught = linkedMapOf<String, Int>()
        val taughtBy = hashMapOf<String, String>()
        for (rule in ownerRules.categoryRules()) {
            if (!(matches(rule, text, words) || wordsInOrder(text, rule.text))) continue
            taught[rule.category] = (taught[rule.category] ?: 0) + rule.weight
            taughtBy.putIfAbsent(rule.category, rule.text)
        }
        // The owner's sender rule decides first; then the owner's phrases; then the strongest phrase; then the issuer's usual category.
        issuer?.category?.takeIf { ownerRules.senders().any { s -> s.name == issuer.name } }?.let { return CategoryHit(it, byPhrase = scores.isNotEmpty() || taught.isNotEmpty(), rule = "SENDER:${issuer.name}") }
        taught.maxByOrNull { it.value }?.let { return CategoryHit(it.key, byPhrase = true, rule = "TAUGHT:${taughtBy[it.key].orEmpty()}") }
        scores.maxByOrNull { it.value }?.let { best ->
            return CategoryHit(best.key, byPhrase = true, rule = because[best.key]?.let { "${it.match.name}:${it.text}" }.orEmpty())
        }
        return issuer?.category?.let { CategoryHit(it, byPhrase = false, rule = "ISSUER:${issuer.name}") }
    }

    private fun matches(rule: Categories.Rule, text: String, words: Set<String>): Boolean = when (rule.match) {
        Categories.Match.ANY -> rule.text.split(' ').any { w -> w.isNotBlank() && containsWord(text, w) }
        Categories.Match.ALL -> rule.text.split(' ').filter { it.isNotBlank() }.all { w -> containsWord(text, w) }
        Categories.Match.EXACT -> containsWord(text, rule.text)
        Categories.Match.REGEX -> runCatching { Regex(rule.text, RegexOption.IGNORE_CASE).containsMatchIn(text) }.getOrDefault(false)
        Categories.Match.FUZZY -> rule.text.lowercase().split(' ').filter { it.isNotBlank() }.all { w -> words.any { near(it, w) } }
    }

    private fun negativeSigns(text: String): List<String> = buildList {
        for (sign in Categories.NEGATIVE) if (containsWord(text, sign)) add(sign)
        if (Categories.BLANK_FIELD.findAll(text).take(2).count() >= 2) add(BLANK_FORM)
        if (BookCheck.isBook(text) && !BookCheck.isDocument(text)) add("book signs")
    }

    private fun result(
        path: String, key: String, settled: Settled, member: MemberHit, category: String?, issuer: IssuerHit?,
        date: String?, amount: String?, score: Int, positives: List<String>, negatives: List<String>, catalog: Catalog,
        rule: String = ""
    ): Result {
        val c = category?.let { catalog.byLabel(it) }
        val first = member.ids.firstOrNull()?.let { members.byId(it) }
        // T9: a former member's documents are kept under "Other/Former members/<name>".
        val base = first?.let { if (it.former) "${Folders.OTHER}/$FORMER_MEMBERS/${it.name}" else it.name }
        val folder = if (c != null && (base != null || c.home || c.other)) folderOf(c, base, issuer?.short, date) else null
        val fileName = if (c != null) fileNameOf(c, issuer?.short, date, path) else null
        return Result(
            path, key, settled, member.ids, member.by, category, issuer?.name, issuer?.short, date, amount,
            score, positives, negatives, folder, fileName, rule = rule
        )
    }

    companion object {
        const val BLANK_FORM = "blank form"
        private val IFSC = Regex("\\b([A-Z]{4})0[A-Z0-9]{6}\\b")
        private val GSTIN = Regex("\\b\\d{2}[A-Z]{5}\\d{4}[A-Z][1-9A-Z]Z[0-9A-Z]\\b")
        private val AMOUNT = Regex("(?i)(₹|\\brs\\.?|\\binr)\\s?(\\d{1,3}(?:,\\d{2,3})*(?:\\.\\d{1,2})?|\\d+(?:\\.\\d{1,2})?)")
        private val AMOUNT_HINT = Regex("(?i)(total|amount payable|net amount|closing balance|amount due|grand total)")
        private val DATE_HINT = Regex("(?i)(statement date|bill date|date of issue|issue date|invoice date|dated|date\\s*:)")
        private val NUMERIC_DATE = Regex("\\b(\\d{1,2})[/.\\-](\\d{1,2})[/.\\-](\\d{4})\\b|\\b(\\d{4})-(\\d{2})-(\\d{2})\\b")
        private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
        private val WORD_DATE = Regex("(?i)\\b(\\d{1,2})[ \\-]([a-z]{3})[a-z]*[ \\-,]+(\\d{4})\\b")

        const val FORMER_MEMBERS = "Former members"

        fun forApp(context: AppContext) = Classifier(Members.forApp(context), OwnerRules.forApp(context), VaultLists.forApp(context))

        /** The document date: one after "bill date", "statement date" and the like, else the latest one not in the future. */
        fun findDate(text: String): String? {
            val dates = mutableListOf<Pair<Int, String>>()
            for (m in NUMERIC_DATE.findAll(text)) {
                val g = m.groupValues
                val iso = if (g[1].isNotEmpty()) iso(g[3].toInt(), g[2].toInt(), g[1].toInt()) else iso(g[4].toInt(), g[5].toInt(), g[6].toInt())
                iso?.let { dates += m.range.first to it }
            }
            for (m in WORD_DATE.findAll(text)) {
                val month = MONTHS.indexOf(m.groupValues[2].lowercase()) + 1
                if (month > 0) iso(m.groupValues[3].toInt(), month, m.groupValues[1].toInt())?.let { dates += m.range.first to it }
            }
            if (dates.isEmpty()) return null
            val today = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Calendar.getInstance().time)
            val valid = dates.filter { it.second <= today }
            if (valid.isEmpty()) return null
            for (hint in DATE_HINT.findAll(text)) {
                valid.firstOrNull { it.first >= hint.range.last && it.first - hint.range.last <= 40 }?.let { return it.second }
            }
            return valid.maxOf { it.second }
        }

        private fun iso(y: Int, m: Int, d: Int): String? {
            if (y !in 1990..2100 || m !in 1..12 || d !in 1..31) return null
            return String.format(Locale.US, "%04d-%02d-%02d", y, m, d)
        }

        /** An amount in rupees: the one after "total", "amount payable" and the like, else the first. Digits only. */
        fun findAmount(text: String): String? {
            val all = AMOUNT.findAll(text).toList()
            if (all.isEmpty()) return null
            val hinted = AMOUNT_HINT.findAll(text).firstNotNullOfOrNull { hint ->
                all.firstOrNull { it.range.first >= hint.range.last && it.range.first - hint.range.last <= 40 }
            }
            return (hinted ?: all.first()).groupValues[2].replace(",", "")
        }

        /** "2026" or, for Tax, the financial year "2025-26". */
        fun yearOf(c: Categories.Category, date: String?): String {
            if (date == null) return "Undated"
            val y = date.substring(0, 4).toInt()
            val m = date.substring(5, 7).toInt()
            if (!c.taxYear) return y.toString()
            val start = if (m >= 4) y else y - 1
            return String.format(Locale.US, "%d-%02d", start, (start + 1) % 100)
        }

        fun folderOf(c: Categories.Category, member: String?, issuerShort: String?, date: String?): String {
            // Other/Unsorted: no member and no year.
            if (c.other) return "${Folders.OTHER}/${c.path}"
            val base = if (c.home) "${Categories.HOME}/${c.path}" else "${member ?: "?"}/${c.path}"
            val sub = if ((c.path == "Bank Statements" || c.path == "Demat & Investments") && issuerShort != null) "/$issuerShort" else ""
            return "$base$sub/${yearOf(c, date)}"
        }

        /** `<YYYY-MM-DD>_<Category>_<Issuer>.<ext>`: never an account or ID number. */
        fun fileNameOf(c: Categories.Category, issuerShort: String?, date: String?, path: String): String {
            fun clean(s: String) = s.replace("&", "and").replace(Regex("[^\\p{L}\\p{Nd}]+"), "-").trim('-').ifEmpty { "Doc" }
            val ext = path.substringAfterLast('.', "pdf").lowercase()
            // The sender part comes from names (shipped or typed by the owner): digits are dropped, so no number gets in.
            val sender = issuerShort?.filterNot { it.isDigit() }?.let(::clean)
            val parts = listOfNotNull(date ?: "undated", clean(c.leaf), sender)
            return parts.joinToString("_") + ".$ext"
        }

        /**
         * T8: a grouped document's copy in `Other/<group name>`, named `<YYYY-MM-DD>_<Group>.<ext>`
         * (never the original file name, so no number gets in). Not filed: it keeps its state.
         */
        fun inGroup(r: Result, groupName: String): Result {
            val ext = r.path.substringAfterLast('.', "pdf").lowercase()
            val words = groupName.replace("&", "and").replace(Regex("[^\\p{L}]+"), "-").trim('-').ifEmpty { "Group" }
            return Result(
                r.path, r.key, r.settled, r.memberIds, r.memberBy, r.category, r.issuer, r.issuerShort, r.date, r.amount, r.score,
                r.positives, r.negatives, "${Folders.OTHER}/$groupName", "${r.date ?: "undated"}_$words.$ext"
            )
        }

        fun shortOf(name: String): String =
            name.split(Regex("\\s+")).filter { it.isNotEmpty() }.let { w ->
                if (w.size <= 2) w.joinToString("") else w.joinToString("") { it.take(1).uppercase() }
            }.filter { it.isLetter() }.ifEmpty { "Sender" }

        /** [phrase] in [text] as whole words, ignoring case. Devanagari is found as plain text (vowel signs break \b). */
        fun containsWord(text: String, phrase: String): Boolean {
            if (phrase.any { it in 'ऀ'..'ॿ' }) return text.contains(phrase)
            return Regex("(?i)(?<![\\p{L}\\p{Nd}])" + Regex.escape(phrase) + "(?![\\p{L}\\p{Nd}])").containsMatchIn(text)
        }

        fun containsName(text: String, name: String): Boolean = containsWord(text, name)

        /**
         * The words of [phrase] in this order, with at most a few other characters between them
         * ("shop lake view road" in "Shop 4, Lake View Road"): a phrase the app learned from a
         * group's key words, which keep letters only. Latin script only.
         */
        fun wordsInOrder(text: String, phrase: String): Boolean {
            val parts = Regex("[\\p{L}\\p{M}]+").findAll(phrase).map { it.value }.toList()
            if (parts.size < 2 || phrase.any { it in 'ऀ'..'ॿ' }) return false
            val pattern = "(?i)(?<![\\p{L}])" + parts.joinToString("[^\\p{L}]{1,6}") { Regex.escape(it) } + "(?![\\p{L}])"
            return Regex(pattern).containsMatchIn(text)
        }

        /** Same word, or one letter different for words of 5 letters or more (text recognition slips). */
        private fun near(a: String, b: String): Boolean {
            if (a == b) return true
            if (a.length < 5 || kotlin.math.abs(a.length - b.length) > 1) return false
            var i = 0
            var j = 0
            var edits = 0
            while (i < a.length && j < b.length) {
                if (a[i] == b[j]) { i++; j++; continue }
                if (++edits > 1) return false
                when {
                    a.length > b.length -> i++
                    a.length < b.length -> j++
                    else -> { i++; j++ }
                }
            }
            return edits + (a.length - i) + (b.length - j) <= 1
        }
    }
}

/**
 * The owner's own rules, learned from corrections (spec section 4b, step 6), with approval:
 * a sender known by a phrase and its category, and category phrases. Sealed with a Keystore
 * key until the SQLCipher database exists. Identifier → member rules live in [Members].
 */
class OwnerRules(private val store: SealedJson) {

    class Sender(val name: String, val phrase: String, val category: String?)

    fun senders(): List<Sender> {
        val list = store.load()?.optJSONArray(SENDERS) ?: return emptyList()
        return (0 until list.length()).map {
            val o = list.getJSONObject(it)
            Sender(o.optString("name"), o.optString("phrase"), o.optString("category").takeIf { c -> c.isNotEmpty() })
        }
    }

    fun categoryRules(): List<Categories.Rule> {
        val list = store.load()?.optJSONArray(PHRASES) ?: return emptyList()
        return (0 until list.length()).map {
            val o = list.getJSONObject(it)
            Categories.Rule(o.optString("category"), Categories.Match.EXACT, o.optString("phrase"), weight = 3)
        }
    }

    fun count(): Int = senders().size + categoryRules().size

    /** T7: sealed again under its recoverable key, if it was sealed before the key ring existed. */
    fun reseal(): Boolean = synchronized(this) { store.reseal() }

    /** "Mail from [name], known by [phrase], goes to [category]." Replaces an earlier rule for the same phrase. */
    fun addSender(name: String, phrase: String, category: String): Boolean = update(SENDERS) { list ->
        val kept = JSONArray()
        for (i in 0 until list.length()) if (!list.getJSONObject(i).optString("phrase").equals(phrase, ignoreCase = true)) kept.put(list.getJSONObject(i))
        kept.put(JSONObject().put("name", name.trim()).put("phrase", phrase.trim()).put("category", category))
    }

    fun addPhrase(phrase: String, category: String): Boolean = update(PHRASES) { list ->
        list.put(JSONObject().put("phrase", phrase.trim()).put("category", category))
    }

    /** T9 Settings: the owner edits a sender rule ([index] in [senders]). */
    fun setSender(index: Int, name: String, phrase: String, category: String): Boolean = update(SENDERS) { list ->
        if (index !in 0 until list.length() || name.isBlank() || phrase.isBlank()) return@update null
        list.put(index, JSONObject().put("name", name.trim()).put("phrase", phrase.trim()).put("category", category))
    }

    fun removeSender(index: Int): Boolean = update(SENDERS) { list -> without(list, index) }

    /** T9 Settings: the owner edits a category phrase ([index] in [categoryRules]). */
    fun setPhrase(index: Int, phrase: String, category: String): Boolean = update(PHRASES) { list ->
        if (index !in 0 until list.length() || phrase.isBlank()) return@update null
        list.put(index, JSONObject().put("phrase", phrase.trim()).put("category", category))
    }

    fun removePhrase(index: Int): Boolean = update(PHRASES) { list -> without(list, index) }

    /** A category renamed in Settings: the owner's rules follow it. */
    fun renameCategory(old: String, new: String): Boolean = retarget(old, new)

    /** A category removed: its rules send to [to] instead, or are dropped when [to] is null (Unsorted). */
    fun removeCategory(old: String, to: String?): Boolean = retarget(old, to)

    private fun retarget(old: String, new: String?): Boolean = synchronized(this) {
        val state = store.load() ?: return false
        for (key in listOf(SENDERS, PHRASES)) {
            val list = state.optJSONArray(key) ?: continue
            val kept = JSONArray()
            for (i in 0 until list.length()) {
                val o = list.getJSONObject(i)
                if (!o.optString("category").equals(old, ignoreCase = true)) kept.put(o)
                else if (new != null) kept.put(o.put("category", new))
            }
            state.put(key, kept)
        }
        store.save(state)
    }

    private fun without(list: JSONArray, index: Int): JSONArray? {
        if (index !in 0 until list.length()) return null
        val kept = JSONArray()
        for (i in 0 until list.length()) if (i != index) kept.put(list.get(i))
        return kept
    }

    private fun update(key: String, change: (JSONArray) -> JSONArray?): Boolean = synchronized(this) {
        val state = store.load() ?: return false
        state.put(key, change(state.optJSONArray(key) ?: JSONArray()) ?: return false)
        store.save(state)
    }

    companion object {
        private const val SENDERS = "senders"
        private const val PHRASES = "phrases"
        const val KEY_ALIAS = "fv_owner_rules"

        fun forApp(context: AppContext) = OwnerRules(SealedJson(File(context.noBackupFilesDir, "secrets/owner-rules.bin"), RecoverableBox(KEY_ALIAS, KeyRing.forApp(context))))
    }
}

/**
 * Classifier results, one sealed record per document ([SealedLog]); the last record for a
 * path wins. Document data (dates, amounts, issuers, proposed names) stays sealed and is
 * shown on screen only. The report gets counts only ([counts]).
 */
class ClassResults(private val log: SealedLog) {

    fun add(result: Classifier.Result): Boolean = log.append(result.toJson())

    /** T7: the log key sealed again under its recoverable key, if it was sealed before the key ring existed. */
    fun reseal(): Boolean = log.reseal()

    /** The latest result per path, and how many records could not be opened. */
    fun latest(): Pair<Map<String, Classifier.Result>, Int> {
        val (records, bad) = log.readAll()
        val out = linkedMapOf<String, Classifier.Result>()
        for (r in records) Classifier.Result.fromJson(r)?.let { out[it.path] = it }
        return out to bad
    }

    /** How many documents are in each state, for the report. Counts only. */
    fun counts(): Map<Classifier.Settled, Int> =
        latest().first.values.groupingBy { it.settled }.eachCount()

    fun waiting(): List<Classifier.Result> = latest().first.values.filter { it.settled == Classifier.Settled.WAITING }

    companion object {
        const val KEY_ALIAS = "fv_class_results"

        fun forApp(context: AppContext) = ClassResults(SealedLog(File(context.noBackupFilesDir, "secrets/class-results.log"), RecoverableBox(KEY_ALIAS, KeyRing.forApp(context))))
    }
}

/**
 * The owner's correction (spec section 4b, step 6). The document is filed as chosen, and, only
 * where the owner ticked it, the choice is saved as rules: the sender (known by a phrase) goes
 * to that category, and the chosen numbers from the document now belong to that member.
 */
class Correction(
    private val classifier: Classifier,
    private val members: Members,
    private val ownerRules: OwnerRules,
    private val results: ClassResults
) {
    /** False when a sealed store could not be written; nothing is half-saved in a way that deletes data. */
    fun apply(
        before: Classifier.Result,
        memberId: String,
        category: String,
        senderName: String?,
        senderPhrase: String?,
        rememberSender: Boolean,
        numbersToLearn: Collection<String>
    ): Boolean {
        var ok = true
        if (rememberSender && !senderName.isNullOrBlank() && !senderPhrase.isNullOrBlank()) {
            ok = ownerRules.addSender(senderName, senderPhrase, category) && ok
        }
        if (numbersToLearn.isNotEmpty()) {
            for ((number, hash) in members.hashOf(numbersToLearn)) ok = members.addLearned(memberId, hash, number.takeLast(4)) && ok
        }
        return results.add(classifier.settleByOwner(before, memberId, category, senderName)) && ok
    }

    companion object {
        fun forApp(context: AppContext) = Correction(
            Classifier.forApp(context), Members.forApp(context), OwnerRules.forApp(context), ClassResults.forApp(context)
        )

        /**
         * Numbers in [text] the owner may teach as belonging to a member: 8 or more characters,
         * not a date. Shown on screen as their last 4 only.
         */
        fun learnable(text: String): List<String> =
            Members.candidates(text).filter { it.length >= 8 && !DATE_DIGITS.matches(it) }.take(12)

        /** 20261031 or 31102026: a date written without separators, not an identifier. */
        private val DATE_DIGITS = Regex("(19|20)\\d{2}(0[1-9]|1[0-2])[0-3]\\d|[0-3]\\d(0[1-9]|1[0-2])(19|20)\\d{2}")
    }
}
