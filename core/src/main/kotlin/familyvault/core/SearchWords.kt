// Copied from Family Vault vault/src/main/java/com/familyvault/app/SearchWords.kt at commit ae75b70;
// changes: package name only.
package familyvault.core

import java.text.SimpleDateFormat
import java.util.Locale

/**
 * S1: how search compares words, in English and Hindi.
 *
 * Every document's text and every typed word also get a sound-alike key ([key]): Devanagari is
 * written in Latin letters, and both are simplified the same way (no "a", "ee" = "i", "sh" =
 * "s", doubled letters once), so "bijli", "bijlee" and "बिजली" all become "bijli". Numbers keep
 * their digits and lose the commas inside them, so "1,450" and "1450" match.
 *
 * A short list of everyday words ([SAME]) joins Hindi and English words for the same thing, so
 * "bijli" also finds an electricity bill printed in English. Generic words only, never names.
 */
object SearchWords {

    /** The sound-alike key of [text]: words apart by one space, padded with a space at each end. */
    fun key(text: String): String {
        val latin = StringBuilder(text.length)
        val s = text.lowercase(Locale.ROOT)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            val next = if (i + 1 < s.length) s[i + 1] else ' '
            when {
                c in '०'..'९' -> latin.append('0' + (c - '०'))
                // ड़ and ढ़ written as a letter and a nukta sound like r.
                (c == 'ड' || c == 'ढ') && next == NUKTA -> {
                    latin.append('r')
                    i++
                }
                c in DEVANAGARI -> latin.append(DEVANAGARI.getValue(c))
                c in 'ऀ'..'ॿ' -> Unit
                else -> latin.append(c)
            }
            i++
        }
        // Commas inside numbers go; a dot stays only between digits (an amount's paise).
        val cleaned = latin.toString()
            .replace(NUMBER_COMMA, "")
            .replace(LONE_DOT, " ")
            .replace(NOT_WORD, " ")
        val out = StringBuilder(" ")
        for (word in cleaned.split(' ')) {
            if (word.isEmpty()) continue
            val simple = simplify(word)
            if (simple.isNotEmpty()) out.append(simple).append(' ')
        }
        return out.toString()
    }

    /** One Latin word simplified: aspirated letters as plain ones, long vowels as short, no "a", no doubled letters. */
    private fun simplify(word: String): String {
        if (word.all { it.isDigit() || it == '.' }) return word
        var w = word
        for ((from, to) in LATIN) w = w.replace(from, to)
        val out = StringBuilder(w.length)
        for (c in w) {
            if (c == 'a') continue
            if (out.isNotEmpty() && out.last() == c && !c.isDigit()) continue
            out.append(c)
        }
        return out.toString()
    }

    /** Words that mean the same thing as [word] (its own form included), from [SAME]. */
    fun alike(word: String): List<String> {
        val k = key(word).trim()
        if (k.isEmpty()) return listOf(word)
        val group = sameByKey[k] ?: return listOf(word)
        return (listOf(word) + group).distinct()
    }

    /** A date as people type it: "2026-10-28 28/10/2026 28-10-2026 28 Oct 2026 October 2026 2026". */
    fun dateWords(date: String?): String {
        if (date == null || !ISO_DATE.matches(date)) return ""
        val parsed = runCatching { SimpleDateFormat("yyyy-MM-dd", Locale.US).parse(date) }.getOrNull() ?: return date
        val f = { p: String -> SimpleDateFormat(p, Locale.ENGLISH).format(parsed) }
        return listOf(date, f("dd/MM/yyyy"), f("dd-MM-yyyy"), f("dd.MM.yyyy"), f("d MMM yyyy"), f("d MMMM yyyy"), f("MMMM yyyy"), f("MMM yyyy"))
            .distinct().joinToString(" ")
    }

    /** An amount as people type it: as printed, and digits only ("₹1,450.00" also as "1450.00" and "1450"). */
    fun amountWords(amount: String?): String {
        if (amount.isNullOrBlank()) return ""
        val digits = amount.filter { it.isDigit() || it == '.' }.trim('.')
        val whole = digits.substringBefore('.')
        return listOf(amount, digits, whole).filter { it.isNotEmpty() }.distinct().joinToString(" ")
    }

    /**
     * The words of a typed search: lowercase, "'s" and outer punctuation gone, numbers whole
     * ("1,450" stays one word), common little words left out.
     */
    fun terms(query: String): List<String> =
        query.lowercase(Locale.ROOT).split(SPACES).asSequence()
            .map { it.replace(POSSESSIVE, "").trim { c -> !c.isLetterOrDigit() && !isMark(c) } }
            .filter { it.isNotEmpty() && it !in LITTLE_WORDS }
            .distinct().toList()

    /** Devanagari vowel signs and other marks, which belong to their letter. */
    private fun isMark(c: Char): Boolean = Character.getType(c).let { it == Character.NON_SPACING_MARK.toInt() || it == Character.COMBINING_SPACING_MARK.toInt() }

    /** Unicode letters in [s] (a Devanagari letter with its vowel sign counts as two, as in the index). */
    fun length(s: String): Int = s.codePointCount(0, s.length)

    private const val NUKTA = '़'
    private val ISO_DATE = Regex("\\d{4}-\\d{2}-\\d{2}")
    private val NUMBER_COMMA = Regex("(?<=\\d),(?=\\d)")
    private val LONE_DOT = Regex("(?<!\\d)\\.|\\.(?!\\d)")
    private val NOT_WORD = Regex("[^\\p{L}\\p{Nd}.]+")
    private val SPACES = Regex("\\s+")
    private val POSSESSIVE = Regex("['’]s$")

    /** Little words that only join others: left out of a search. */
    private val LITTLE_WORDS = setOf(
        "the", "of", "and", "for", "my", "a", "an", "in", "on", "to", "from", "with", "all",
        "ka", "ki", "ke", "ko", "se", "aur", "mein", "का", "की", "के", "को", "से", "और", "में"
    )

    /** Aspirated and doubled spellings as plain letters; "ch" kept apart from "c" (as "k"). Order matters. */
    private val LATIN = listOf(
        "chh" to "\u0001", "ch" to "\u0001", "ck" to "k", "c" to "k", "\u0001" to "c",
        "sh" to "s", "kh" to "k", "gh" to "g", "jh" to "j", "th" to "t", "dh" to "d", "ph" to "f", "bh" to "b",
        "ee" to "i", "oo" to "u", "ai" to "e", "au" to "o", "ou" to "o",
        "w" to "v", "z" to "j", "q" to "k", "x" to "ks"
    )

    /** Devanagari letters and signs in Latin letters. The inherent and long "a" are left out, as in [simplify]. */
    private val DEVANAGARI: Map<Char, String> = mapOf(
        'क' to "k", 'ख' to "k", 'ग' to "g", 'घ' to "g", 'ङ' to "n",
        'च' to "c", 'छ' to "c", 'ज' to "j", 'झ' to "j", 'ञ' to "n",
        'ट' to "t", 'ठ' to "t", 'ड' to "d", 'ढ' to "d", 'ण' to "n",
        'त' to "t", 'थ' to "t", 'द' to "d", 'ध' to "d", 'न' to "n",
        'प' to "p", 'फ' to "f", 'ब' to "b", 'भ' to "b", 'म' to "m",
        'य' to "y", 'र' to "r", 'ल' to "l", 'ळ' to "l", 'व' to "v",
        'श' to "s", 'ष' to "s", 'स' to "s", 'ह' to "h",
        'क़' to "k", 'ख़' to "k", 'ग़' to "g", 'ज़' to "j", 'ड़' to "r", 'ढ़' to "r",
        'फ़' to "f", 'य़' to "y",
        'अ' to "", 'आ' to "", 'इ' to "i", 'ई' to "i", 'उ' to "u", 'ऊ' to "u", 'ऋ' to "ri",
        'ए' to "e", 'ऐ' to "e", 'ओ' to "o", 'औ' to "o", 'ऍ' to "e", 'ऑ' to "o",
        'ा' to "", 'ि' to "i", 'ी' to "i", 'ु' to "u", 'ू' to "u", 'ृ' to "ri",
        'े' to "e", 'ै' to "e", 'ो' to "o", 'ौ' to "o", 'ॅ' to "e", 'ॉ' to "o",
        'ं' to "n", 'ँ' to "", 'ः' to "", '्' to "", NUKTA to ""
    )

    /** Hindi and English words for the same everyday thing (generic words only). */
    val SAME: List<List<String>> = listOf(
        listOf("bijli", "बिजली", "electricity", "electric", "vidyut", "विद्युत"),
        listOf("pani", "पानी", "jal", "जल", "water"),
        listOf("gas", "गैस", "cylinder", "सिलेंडर", "lpg"),
        listOf("dawai", "dawa", "दवाई", "दवा", "medicine", "prescription", "pharmacy"),
        listOf("bima", "बीमा", "insurance", "policy", "पॉलिसी"),
        listOf("bank", "बैंक", "khata", "खाता", "account", "statement"),
        listOf("tax", "टैक्स", "aaykar", "आयकर", "itr"),
        listOf("aadhaar", "aadhar", "आधार"),
        listOf("rasid", "raseed", "रसीद", "receipt"),
        listOf("bill", "बिल", "invoice"),
        listOf("jaanch", "janch", "जांच", "जाँच", "test", "report", "रिपोर्ट"),
        listOf("aspatal", "अस्पताल", "hospital"),
        listOf("sugar", "शुगर", "sharkara", "शर्करा", "glucose", "ग्लूकोज", "madhumeh", "मधुमेह", "diabetes", "hba1c"),
        listOf("kiraya", "किराया", "rent"),
        listOf("vetan", "वेतन", "tankhwah", "तनख्वाह", "salary", "payslip"),
        listOf("byaj", "ब्याज", "interest"),
        listOf("ghar", "घर", "home", "house", "makan", "मकान", "property"),
        listOf("gaadi", "गाड़ी", "vehicle", "car"),
        listOf("school", "स्कूल", "shiksha", "शिक्षा", "education", "fees", "फीस"),
        listOf("pension", "पेंशन"),
        listOf("mobile", "मोबाइल", "phone", "recharge"),
        listOf("khoon", "खून", "rakt", "रक्त", "blood"),
        listOf("doctor", "डॉक्टर", "chikitsak", "चिकित्सक")
    )

    private val sameByKey: Map<String, List<String>> by lazy {
        val out = HashMap<String, List<String>>()
        for (group in SAME) for (w in group) out.putIfAbsent(key(w).trim(), group)
        out
    }
}
