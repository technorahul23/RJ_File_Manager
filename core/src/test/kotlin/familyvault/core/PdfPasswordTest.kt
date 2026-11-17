package familyvault.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** Prompt 9: password PDFs are unlocked with the owner's password and sorted unlocked, or kept locked. */
class PdfPasswordTest {
    @Test
    fun `a locked statement is unlocked, sorted unlocked by default, or copied locked when asked`() {
        assertEquals(6, PdfPasswordChecks.run())
    }
}
