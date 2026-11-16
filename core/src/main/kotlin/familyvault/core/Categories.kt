// Copied from Family Vault vault/src/main/java/com/familyvault/app/Categories.kt at commit ae75b70;
// changes: package name; Grouper.OTHER and Grouper.UNSORTED -> Folders.OTHER and Folders.UNSORTED (Folders.kt).
// Prompt 4 (PC): default rules for three heads that had none (end of RULES).
package familyvault.core

/**
 * The default folder tree (spec section 2) and the rule lists that ship with the app (spec
 * section 4b): issuers known by exact identifiers, category rules in the style of
 * Paperless-ngx matching, and negative signs. Generic defaults only: never a family member's
 * name or number. The owner's own rules (corrections) are added on top ([OwnerRules]). T9: the
 * owner edits categories, issuers and category rules in Settings ([VaultLists]); these lists
 * are the defaults until then.
 */
object Categories {

    /**
     * [path] is the folder under the member, under "Home (shared)" when [home], or under
     * "Other" when [other] (no member, no year: `Other/Unsorted`). [taxYear]: Tax uses the
     * financial year.
     */
    class Category(val path: String, val home: Boolean = false, val other: Boolean = false) {
        val leaf: String get() = path.substringAfterLast('/')
        val taxYear: Boolean get() = path.startsWith("Tax/")
    }

    /** `Other/Unsorted`: where documents go when their member or category is removed (spec section 6). Always there. */
    val UNSORTED = Category(Folders.UNSORTED, other = true)

    val ALL: List<Category> = listOf(
        "Medical/Reports", "Medical/Prescriptions", "Medical/Hospital bills & discharge", "Medical/Medical bills",
        "Bank Statements", "Demat & Investments",
        "Tax/ITR", "Tax/Form 16 & 16A", "Tax/AIS, TIS & 26AS", "Tax/TDS certificates", "Tax/Tax saving proofs",
        "Insurance/Health", "Insurance/Life", "Insurance/Vehicle",
        "Identity/Aadhaar", "Identity/PAN", "Identity/Voter ID", "Identity/Passport", "Identity/Driving licence", "Identity/Other ID",
        "Bills/Credit card statements", "Bills/Mobile recharge", "Education"
    ).map { Category(it) } + listOf(
        "Bills/Electricity", "Bills/Water", "Bills/Gas", "Bills/Internet & broadband", "Bills/Property tax",
        "Property & Vehicle", "Warranties & Receipts/Home appliances", "Warranties & Receipts/Electronics",
        "Warranties & Receipts/Other", "Contacts/Visiting cards"
    ).map { Category(it, home = true) }

    const val HOME = "Home (shared)"

    /** "Home (shared)/Bills/Electricity", "Bank Statements" or "Other/Unsorted": the name shown and given to Gemma. */
    fun label(c: Category): String = when {
        c.home -> "$HOME/${c.path}"
        c.other -> "${Folders.OTHER}/${c.path}"
        else -> c.path
    }

    fun byLabel(label: String): Category? = (ALL + UNSORTED).firstOrNull { label(it).equals(label.trim(), ignoreCase = true) }

    // ---------------------------------------------------------------- issuers

    /**
     * An issuer known by exact identifiers: IFSC prefixes (banks), GSTINs, or phrases such as
     * a discom, hospital or lab name. [category] is used when no category rule matches.
     */
    class Issuer(
        val name: String,
        val short: String,
        val ifsc: List<String> = emptyList(),
        val phrases: List<String> = emptyList(),
        val gstins: List<String> = emptyList(),
        val category: String? = null
    )

    val ISSUERS: List<Issuer> = listOf(
        Issuer("State Bank of India", "SBI", ifsc = listOf("SBIN"), category = "Bank Statements"),
        Issuer("Central Bank of India", "CBI", ifsc = listOf("CBIN"), category = "Bank Statements"),
        Issuer("IDFC FIRST Bank", "IDFC", ifsc = listOf("IDFB"), category = "Bank Statements"),
        Issuer("ICICI Bank", "ICICI", ifsc = listOf("ICIC"), category = "Bank Statements"),
        Issuer("HDFC Bank", "HDFC", ifsc = listOf("HDFC"), category = "Bank Statements"),
        Issuer("Union Bank of India", "UBI", ifsc = listOf("UBIN"), category = "Bank Statements"),
        Issuer("India Post Payments Bank", "IPPB", ifsc = listOf("IPOS"), category = "Bank Statements"),
        Issuer("MP Paschim Kshetra Vidyut Vitaran", "MPPKVVCL", phrases = listOf("MPPKVVCL", "Paschim Kshetra Vidyut"), category = "Home (shared)/Bills/Electricity"),
        Issuer("MP Madhya Kshetra Vidyut Vitaran", "MPMKVVCL", phrases = listOf("MPMKVVCL", "Madhya Kshetra Vidyut"), category = "Home (shared)/Bills/Electricity"),
        Issuer("MP Poorv Kshetra Vidyut Vitaran", "MPPoKVVCL", phrases = listOf("MPPoKVVCL", "Poorv Kshetra Vidyut"), category = "Home (shared)/Bills/Electricity"),
        Issuer("NSDL", "NSDL", phrases = listOf("National Securities Depository"), category = "Demat & Investments"),
        Issuer("CDSL", "CDSL", phrases = listOf("Central Depository Services"), category = "Demat & Investments"),
        Issuer("Income Tax Department", "IncomeTax", phrases = listOf("Income Tax Department", "आयकर विभाग"))
    )

    // ---------------------------------------------------------------- category rules

    /** How a rule's text is matched, as in Paperless-ngx. [label]: the plain words shown in Settings. */
    enum class Match(val label: String) {
        ANY("any of the words"), ALL("all of the words"), EXACT("exact phrase"), REGEX("pattern"), FUZZY("close spelling")
    }

    /** A category rule. [weight]: an owner's rule counts more than a shipped one. */
    class Rule(val category: String, val match: Match, val text: String, val weight: Int = 1)

    val RULES: List<Rule> = listOf(
        Rule("Bank Statements", Match.EXACT, "statement of account", 2),
        Rule("Bank Statements", Match.EXACT, "account statement", 2),
        Rule("Bank Statements", Match.ALL, "opening balance closing balance", 2),
        Rule("Demat & Investments", Match.ANY, "demat NSDL CDSL", 1),
        Rule("Demat & Investments", Match.EXACT, "holding statement", 2),
        Rule("Demat & Investments", Match.EXACT, "consolidated account statement", 2),
        Rule("Tax/ITR", Match.ANY, "ITR-V ITR-1 ITR-2 ITR-3 ITR-4", 2),
        Rule("Tax/ITR", Match.EXACT, "income tax return", 2),
        Rule("Tax/Form 16 & 16A", Match.REGEX, "\\bform\\s*(no\\.?\\s*)?16a?\\b", 2),
        Rule("Tax/AIS, TIS & 26AS", Match.ANY, "26AS", 2),
        Rule("Tax/AIS, TIS & 26AS", Match.EXACT, "annual information statement", 2),
        Rule("Tax/AIS, TIS & 26AS", Match.EXACT, "taxpayer information summary", 2),
        Rule("Tax/TDS certificates", Match.EXACT, "TDS certificate", 2),
        Rule("Tax/Tax saving proofs", Match.EXACT, "tax saving", 1),
        Rule("Medical/Reports", Match.ANY, "haemoglobin hemoglobin pathology lipid", 1),
        Rule("Medical/Reports", Match.EXACT, "test report", 1),
        Rule("Medical/Prescriptions", Match.EXACT, "prescription", 1),
        Rule("Medical/Hospital bills & discharge", Match.EXACT, "discharge summary", 2),
        Rule("Medical/Hospital bills & discharge", Match.EXACT, "date of admission", 1),
        Rule("Medical/Medical bills", Match.ANY, "pharmacy chemist", 1),
        Rule("Insurance/Health", Match.EXACT, "health insurance", 2),
        Rule("Insurance/Life", Match.EXACT, "life insurance", 2),
        Rule("Insurance/Vehicle", Match.EXACT, "motor insurance", 2),
        Rule("Insurance/Vehicle", Match.EXACT, "vehicle insurance", 2),
        Rule("Identity/Aadhaar", Match.EXACT, "unique identification authority", 2),
        Rule("Identity/Aadhaar", Match.EXACT, "आधार", 1),
        Rule("Identity/PAN", Match.EXACT, "permanent account number", 2),
        Rule("Identity/Voter ID", Match.EXACT, "election commission of india", 2),
        Rule("Identity/Passport", Match.EXACT, "republic of india", 1),
        Rule("Identity/Driving licence", Match.EXACT, "driving licence", 2),
        Rule("Bills/Credit card statements", Match.EXACT, "credit card statement", 2),
        Rule("Bills/Credit card statements", Match.ALL, "credit card minimum amount due", 2),
        Rule("Bills/Mobile recharge", Match.ANY, "recharge prepaid", 1),
        Rule("Home (shared)/Bills/Electricity", Match.EXACT, "electricity bill", 2),
        Rule("Home (shared)/Bills/Electricity", Match.EXACT, "units consumed", 1),
        Rule("Home (shared)/Bills/Electricity", Match.FUZZY, "electricity", 1),
        Rule("Home (shared)/Bills/Electricity", Match.EXACT, "बिजली बिल", 2),
        Rule("Home (shared)/Bills/Water", Match.EXACT, "water bill", 2),
        Rule("Home (shared)/Bills/Gas", Match.ANY, "LPG cylinder", 1),
        Rule("Home (shared)/Bills/Internet & broadband", Match.ANY, "broadband fibernet", 1),
        Rule("Home (shared)/Bills/Property tax", Match.EXACT, "property tax", 2),
        Rule("Home (shared)/Warranties & Receipts/Other", Match.EXACT, "warranty card", 1),
        Rule("Education", Match.ANY, "marksheet admit", 1),
        Rule("Education", Match.EXACT, "fee receipt", 1),
        // PC (Prompt 4): heads that had no shipped rule. "Identity/Other ID" and "Contacts/Visiting
        // cards" still have none: the owner files those in Review.
        Rule("Home (shared)/Property & Vehicle", Match.EXACT, "registration certificate", 2),
        Rule("Home (shared)/Property & Vehicle", Match.EXACT, "sale deed", 2),
        Rule("Home (shared)/Property & Vehicle", Match.EXACT, "rent agreement", 2),
        Rule("Home (shared)/Warranties & Receipts/Home appliances", Match.EXACT, "washing machine", 2),
        Rule("Home (shared)/Warranties & Receipts/Home appliances", Match.ANY, "refrigerator microwave geyser", 2),
        Rule("Home (shared)/Warranties & Receipts/Electronics", Match.ANY, "laptop television smartphone", 2)
    )

    // ---------------------------------------------------------------- negative signs

    /** Signs of an advert or general information, not a personal record. Each lowers the score. */
    val NEGATIVE: List<String> = listOf(
        "apply now", "offer", "T&C apply", "T & C apply", "terms and conditions apply", "brochure", "newsletter",
        "sample", "specimen", "limited period", "pre-approved", "click here", "call now"
    )

    /** "Name: ____" or "Date of birth: ........": a field left blank, as on an empty form. */
    val BLANK_FIELD = Regex("(?im)^[^\\n]{0,40}\\b(name|date|address|signature|dob|birth|mobile|pan|account|amount|place)\\b[^\\n]{0,15}[:\\-]?\\s*(_{4,}|\\.{6,})")
}
