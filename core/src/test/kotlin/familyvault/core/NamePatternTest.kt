package familyvault.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Prompt 8: rename templates. */
class NamePatternTest {
    private fun result(path: String, category: String = "Medical/Reports", issuerShort: String? = "City Lab 24", date: String? = "2025-03-12") =
        Classifier.Result(
            path, "1:1", Classifier.Settled.RULES, listOf("m1"), "name", category, "City Diagnostic Lab", issuerShort, date, "450",
            3, emptyList(), emptyList(), "Meera/Medical/Reports/2025", "x.pdf"
        )

    @Test
    fun `the Diagnostics lines pass`() {
        val r = RenameChecks.run()
        assertEquals(2, r.pattern, "renamePattern ${r.notes}")
        assertEquals(0, r.numbers, "renameNoNumbers ${r.notes}")
        assertEquals(1, r.kept, "renameKeepsCopied ${r.notes}")
    }

    @Test
    fun `the standard pattern gives the copied Classifier's names`() {
        val r = result("C:/made/up/report.PDF")
        val c = Categories.Category("Medical/Reports")
        assertEquals(Classifier.fileNameOf(c, r.issuerShort, r.date, r.path), NamePattern.nameFor(NamePattern.DEFAULT, r, listOf("Meera")))
        val noSender = result("C:/made/up/report.pdf", issuerShort = null)
        assertEquals(Classifier.fileNameOf(c, null, noSender.date, noSender.path), NamePattern.nameFor(NamePattern.DEFAULT, noSender, emptyList()))
    }

    @Test
    fun `parts are filled, empty parts leave no stray separators`() {
        val r = result("C:/made/up/scan 900100200300 april.jpg")
        assertEquals("2025-03 Reports - Meera.jpg", NamePattern.nameFor("{year}-{month} {head} - {person}", r, listOf("Meera")))
        assertEquals("scan-april_Reports.jpg", NamePattern.nameFor("{name}_{head}", r, emptyList()))
        assertEquals("undated_Reports.pdf", NamePattern.nameFor("{date}_{head}_{sender}", result("a.pdf", issuerShort = "", date = null), emptyList()))
        // A part with nothing in it takes its own separator along; the owner's separators stay.
        assertEquals("Reports - 2025.pdf", NamePattern.nameFor("{head} - {sender} - {year}", result("a.pdf", issuerShort = ""), emptyList()))
        assertEquals("Reports_2025.pdf", NamePattern.nameFor("{sender}_{head}_{year}", result("a.pdf", issuerShort = null), emptyList()))
    }

    @Test
    fun `patterns that cannot be used are refused`() {
        assertEquals(NamePattern.Problem.EMPTY, NamePattern.check("  "))
        assertEquals(NamePattern.Problem.NO_PART, NamePattern.check("my file"))
        assertEquals(NamePattern.Problem.UNKNOWN_PART, NamePattern.check("{date} {account}"))
        assertEquals(NamePattern.Problem.LONG_NUMBER, NamePattern.check("{date} 9001 0020 0300"))
        assertEquals(NamePattern.Problem.BAD_CHARACTER, NamePattern.check("{date}/{head}"))
        assertEquals(NamePattern.Problem.TOO_LONG, NamePattern.check("{date}" + "x".repeat(100)))
        assertNull(NamePattern.check("{date} Bill {sender} 2025"))
    }
}
