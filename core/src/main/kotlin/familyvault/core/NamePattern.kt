package familyvault.core

import java.io.File

/**
 * Rename templates (Prompt 8, docs/SPEC.md section 4: "The owner may edit the pattern (with a
 * preview)"). The owner writes the pattern for the names of sorted copies with parts in curly
 * brackets; anything else is kept as typed:
 *
 * `{date}` 2025-10-31 (or "undated") · `{year}` · `{month}` · `{head}` the folder (Reports) ·
 * `{sender}` the bank, shop or office · `{person}` the family member(s) · `{name}` the original
 * file's name.
 *
 * The standard pattern `{date}_{head}_{sender}` gives the same names as before. **Never an
 * account or ID number in a name:** a pattern with 6 or more digits typed in a row is refused,
 * digits are taken out of the sender, and runs of 5 or more digits are taken out of the
 * original name. New on the PC; the copied `Classifier` still makes the standard name.
 */
object NamePattern {
    const val DEFAULT = "{date}_{head}_{sender}"
    val TOKENS = listOf("date", "year", "month", "head", "sender", "person", "name")
    const val MAX_LENGTH = 100

    enum class Problem { EMPTY, NO_PART, UNKNOWN_PART, LONG_NUMBER, BAD_CHARACTER, TOO_LONG }

    private val TOKEN = Regex("\\{([^{}]*)\\}")

    /** Why [pattern] cannot be used, or null when it can. */
    fun check(pattern: String): Problem? {
        val p = pattern.trim()
        if (p.isEmpty()) return Problem.EMPTY
        if (p.length > MAX_LENGTH) return Problem.TOO_LONG
        val parts = TOKEN.findAll(p).map { it.groupValues[1].trim().lowercase() }.toList()
        if (parts.any { it !in TOKENS }) return Problem.UNKNOWN_PART
        if (parts.isEmpty()) return Problem.NO_PART
        val typed = TOKEN.replace(p, " ")
        if (typed.any { it in "\\/:*?\"<>|{}" } || typed.any { it.code < 32 }) return Problem.BAD_CHARACTER
        // Digits written apart ("1234 5678") count as one number too, as in VaultChanges.fileNameFor.
        if (Regex("\\d{6,}").containsMatchIn(typed.replace(Regex("[\\s./_-]"), ""))) return Problem.LONG_NUMBER
        return null
    }

    private fun clean(s: String) = s.replace("&", "and").replace(Regex("[^\\p{L}\\p{Nd}]+"), "-").trim('-')

    /**
     * The file name for [r] under [pattern] (its extension kept), or null when [r] has no
     * folder or the pattern cannot be used. [memberNames]: the names of [r]'s family members.
     */
    fun nameFor(pattern: String, r: Classifier.Result, memberNames: List<String>): String? {
        if (check(pattern) != null || r.category == null) return null
        val ext = r.path.substringAfterLast('.', "pdf").lowercase()
        val date = r.date
        val values = mapOf(
            "date" to (date ?: "undated"),
            "year" to (date?.take(4)?.takeIf { y -> y.length == 4 && y.all { it.isDigit() } } ?: "undated"),
            "month" to (date?.substring(5, 7)?.takeIf { date.length >= 7 && it.all { c -> c.isDigit() } } ?: ""),
            "head" to clean(r.category.substringAfterLast('/')),
            "sender" to (r.issuerShort?.filterNot { it.isDigit() }?.let(::clean) ?: ""),
            "person" to memberNames.map(::clean).filter { it.isNotEmpty() }.joinToString("-"),
            "name" to clean(File(r.path).nameWithoutExtension.replace(Regex("\\d{5,}"), ""))
        )
        // The pattern as typed text and parts, in turn: text, part, text, part, …, text.
        val p = pattern.trim()
        val pieces = mutableListOf<String>()
        val filledParts = mutableListOf<String>()
        var at = 0
        for (m in TOKEN.findAll(p)) {
            pieces += p.substring(at, m.range.first)
            filledParts += values[m.groupValues[1].trim().lowercase()].orEmpty()
            at = m.range.last + 1
        }
        pieces += p.substring(at)
        // A part with nothing in it takes the separator next to it along (the one before it, else
        // the one after), so "{head} - {sender} - {year}" without a sender is "Reports - 2025".
        // Separators the owner typed between parts that are there stay as typed.
        fun onlySeparators(s: String) = s.isNotEmpty() && s.all { it in "_- ." }
        for (i in filledParts.indices) {
            if (filledParts[i].isNotEmpty()) continue
            when {
                onlySeparators(pieces[i]) && (i > 0) -> pieces[i] = ""
                onlySeparators(pieces[i + 1]) -> pieces[i + 1] = ""
            }
        }
        val filled = buildString {
            for (i in filledParts.indices) append(pieces[i]).append(filledParts[i])
            append(pieces.last())
        }
        val tidy = filled.trim('_', '-', ' ', '.')
        val stem = SaveJob.safeName(tidy).takeIf { it != "_" } ?: "undated"
        return "$stem.$ext"
    }
}
