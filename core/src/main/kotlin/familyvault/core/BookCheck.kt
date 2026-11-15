// Copied from Family Vault vault/src/main/java/com/familyvault/app/BookCheck.kt at commit ae75b70;
// changes: package name only.
package familyvault.core

/**
 * "Skip books" (spec section 3): a long PDF is read for its first few pages, then this
 * decides whether to read the rest. Build-51 report: it reads on only with at least
 * [MIN_SIGNS] different document signs (account, balance, amounts, several dates, policy,
 * bill, PAN, …). Fewer, with book signs (ISBN, contents, chapter, publisher, …) or without,
 * means stop: the file is listed to check, where "Read fully" reads the rest.
 *
 * A PDF that passes but has more than [Limits.askAbove] pages is not read on at once: the
 * owner is asked "Read all N pages?" in the list to check.
 *
 * Works on text in memory only. Nothing here is saved, logged or reported.
 */
object BookCheck {

    enum class Verdict { DOCUMENT, BOOK, UNCLEAR }

    /**
     * PDFs with more than [minPages] pages are checked after their first [samplePages] pages.
     * Those that pass with more than [askAbove] pages wait for the owner's answer.
     */
    class Limits(val minPages: Int, val samplePages: Int, val askAbove: Int = DEFAULT_ASK_ABOVE)

    /** DOCUMENT reads on; BOOK and UNCLEAR stop after the sample pages. */
    fun verdict(text: CharSequence): Verdict = when {
        documentSigns(text).size >= MIN_SIGNS -> Verdict.DOCUMENT
        isBook(text) -> Verdict.BOOK
        else -> Verdict.UNCLEAR
    }

    /**
     * The different document signs in [text], one name each: "account" and "a/c" are one
     * sign, "amount" counts once however many amounts there are, and so do several dates.
     */
    fun documentSigns(text: CharSequence): Set<String> {
        val signs = sortedSetOf<String>()
        for (m in DOCUMENT_WORDS.findAll(text)) signs += normal(m.value)
        for (m in DOCUMENT_CODES.findAll(text)) signs += normal(m.value)
        if (AMOUNT.containsMatchIn(text)) signs += "amount"
        if (DATE.findAll(text).take(MIN_DATES).count() >= MIN_DATES) signs += "dates"
        for (word in HINDI_DOCUMENT) if (text.contains(word)) signs += word
        return signs
    }

    private fun normal(sign: String): String {
        val s = sign.lowercase().replace(SPACES, " ")
        return when {
            s == "a/c" -> "account"
            s == "transactions" -> "transaction"
            s == "dr" || s == "cr" || s == "debit" || s == "credit" -> "debit or credit"
            s.startsWith("form") -> "form 16"
            else -> s
        }
    }

    private val SPACES = Regex("\\s+")

    /** Any one document sign (the classifier's "book signs" negative uses this). */
    fun isDocument(text: CharSequence): Boolean =
        DOCUMENT_WORDS.containsMatchIn(text) || DOCUMENT_CODES.containsMatchIn(text) ||
            AMOUNT.containsMatchIn(text) || DATE.findAll(text).take(MIN_DATES).count() >= MIN_DATES ||
            HINDI_DOCUMENT.any { text.contains(it) }

    fun isBook(text: CharSequence): Boolean =
        BOOK_WORDS.containsMatchIn(text) || HINDI_BOOK.any { text.contains(it) }

    /** Different document signs needed to read on (build-51 report). */
    const val MIN_SIGNS = 2

    /** PDFs that pass with more pages than this ask the owner first (build-51 report). */
    const val DEFAULT_ASK_ABOVE = 100

    /** "Several dates": this many or more. */
    private const val MIN_DATES = 3

    private val IGNORE = setOf(RegexOption.IGNORE_CASE)

    private val DOCUMENT_WORDS = Regex(
        "\\b(account|a/c|balance|debit|credit|transactions?|statement|policy|premium|patient|report|invoice|bill|" +
            "form\\s*16a?|assessment\\s+year)\\b",
        IGNORE
    )

    /** Short codes that are ordinary words in lower case, so matched as printed. */
    private val DOCUMENT_CODES = Regex("\\b(Dr|Cr|DR|CR|PAN|ITR|A/C)\\b")

    private val AMOUNT = Regex("(₹\\s?\\d|\\b(rs|inr)\\.?\\s?\\d)", IGNORE)

    private val DATE = Regex(
        "\\b(\\d{1,2}[-/.]\\d{1,2}[-/.]\\d{2,4}|\\d{4}-\\d{2}-\\d{2}|" +
            "\\d{1,2}[ -](jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*[ ,-]*\\d{2,4})\\b",
        IGNORE
    )

    private val BOOK_WORDS = Regex("\\b(isbn|contents|chapter|preface|index|publishers?|copyright|edition)\\b", IGNORE)

    // Devanagari words carry vowel signs that break \b, so they are found as plain text.
    private val HINDI_DOCUMENT = listOf(
        "खाता", "शेष", "नामे", "जमा", "लेनदेन", "लेन-देन", "विवरण", "पॉलिसी", "बीमा", "प्रीमियम",
        "रोगी", "मरीज", "रिपोर्ट", "चालान", "बिल", "पैन", "आयकर", "कर निर्धारण वर्ष", "रुपये", "रु."
    )
    private val HINDI_BOOK = listOf(
        "विषय सूची", "विषय-सूची", "अनुक्रमणिका", "अध्याय", "प्रस्तावना", "भूमिका", "प्रकाशक", "सर्वाधिकार", "संस्करण"
    )
}
