package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Diagnostics for the crash and log text sanitiser (Prompt 9, rule 5). A made-up error carries
 * a made-up path, name, card number and e-mail; none of them may come out of [SafeText].
 * Counts only.
 */
object CrashTextChecks {
    /** Pieces of the made-up error that must never come out. */
    val SECRETS = listOf("Users", "Test Person", "4111", "1111", "9876", "test.person@example.com", "Statements", "made up words")

    /** A made-up error the way Java's file code makes one: the full path in the message, a cause with another. */
    fun sampleError(): Throwable {
        val cause = IOException("/home/test/Statements/card 4111 1111 1111 1111.pdf: open failed: EACCES (Permission denied)")
        return FileNotFoundException(
            "C:\\Users\\Test Person\\Documents\\Statements\\card 4111-1111-1111-1111.pdf (Access is denied) " +
                "account 98765432 for test.person@example.com \"made up words\""
        ).initCause(cause)
    }

    /** True when [text] holds none of [SECRETS]. */
    fun isClean(text: String): Boolean = SECRETS.none { text.contains(it, ignoreCase = true) }

    fun all(): List<SelfTest> = listOf(
        selfTest("crashTextClean") {
            val e = sampleError()
            val outputs = listOf(SafeText.of(e), SafeText.trace(e), SafeText.clean(e.message), SafeText.clean(e.cause?.message), JobBoard.describe(e))
            val clean = outputs.count(::isClean)
            // The kind of error and the system's error code stay, so a report is still useful.
            val useful = SafeText.trace(e).let { it.contains("FileNotFoundException") && it.contains("EACCES") }
            SelfTestResult("crashTextClean", clean == outputs.size && useful, clean.toLong(), outputs.size.toLong())
        }
    )
}
