package familyvault.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 9: the crash and log text sanitiser keeps the kind of error and drops the owner's data. */
class CrashTextTest {
    @Test
    fun `a made-up error comes out with no path, name, number or e-mail`() {
        val e = CrashTextChecks.sampleError()
        for (text in listOf(SafeText.of(e), SafeText.trace(e), SafeText.clean(e.message), SafeText.clean(e.cause?.message))) {
            assertTrue(CrashTextChecks.isClean(text), text)
        }
        val trace = SafeText.trace(e)
        assertTrue(trace.startsWith("! FileNotFoundException\n"), trace)
        assertTrue(trace.contains("! caused by IOException (EACCES)"), trace)
        assertTrue(trace.contains("at familyvault.core.CrashTextChecks.sampleError"), trace)
    }

    @Test
    fun `clean keeps the shape of a message`() {
        assertEquals("Read 12 pages of [path]", SafeText.clean("Read 12 pages of D:\\Papers\\x.pdf"))
        assertEquals("card # ends", SafeText.clean("card 4111 1111 1111 1111 ends"))
        assertEquals("id # and code 404", SafeText.clean("id 98765 and code 404"))
        assertEquals("share [path] failed", SafeText.clean("share \\\\server\\family\\x.pdf failed"))
        assertEquals("to [email] done", SafeText.clean("to someone@example.com done"))
        assertEquals("said \"…\" then", SafeText.clean("said \"private words\" then"))
        assertEquals("open [path]", SafeText.clean("open file:///C:/x/y.pdf"))
        assertEquals("", SafeText.clean(null))
        assertFalse(SafeText.clean("/home/someone/Documents/a b.pdf: EACCES").contains("someone"))
    }

    @Test
    fun `the Diagnostics line passes`() {
        val r = CrashTextChecks.all().single().run()
        assertTrue(r.passed, "${r.count} of ${r.expected}")
    }
}
