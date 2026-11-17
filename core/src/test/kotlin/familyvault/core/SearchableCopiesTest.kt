package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.text.PDFTextStripper
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Prompt 8: "Make searchable copy", with real text recognition on made-up scanned pages. */
class SearchableCopiesTest {
    private val root: File = Files.createTempDirectory("fv-searchable-test").toRealPath().toFile()
    private val ringFile = File(root, "app/keys/keyring.json")
    private val ring = KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) }
    private val engine = TessEngine(OcrData.ensure(File(root, "tessdata")))
    private val folders = SortSettings(SealedJson(File(root, "app/secrets/sort-settings.bin"), RecoverableBox(SortSettings.KEY_ALIAS, ring)))
    private val docs = File(root, "scans").apply { mkdirs() }
    private val out = File(root, "copies").apply { mkdirs() }
    private val tool = SearchableCopies(
        File(root, "app"), { RecoverableBox(it, ring) }, folders, { emptyMap() },
        words = { image, language -> engine.words(image, language) }, dpi = 200f
    )

    @AfterTest
    fun cleanUp() {
        engine.close()
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }

    private fun textOf(f: File) = Loader.loadPDF(f).use { PDFTextStripper().getText(it) }.uppercase()

    @Test
    fun `the Diagnostics lines pass`() {
        val r = SearchableChecks.run(File(root, "tessdata"))
        assertEquals(SearchableChecks.WORDS.size, r.words, "searchableWords ${r.notes}")
        assertEquals(2, r.original, "searchableOriginal ${r.notes}")
        assertEquals(0, r.overwritten, "searchableNoOverwrite ${r.notes}")
    }

    @Test
    fun `a turned page gets its words too`() {
        // As a scanner may store it: the picture lies on its side, and the page says "show it
        // turned a quarter to the right" (/Rotate 90), so it reads upright on screen.
        val upright = ReadSamples.textImage(listOf("NORTH RIVER BANK", "STATEMENT OF ACCOUNT", "CLOSING BALANCE"))
        val sideways = Pictures.rotate(upright, 270)
        org.apache.pdfbox.pdmodel.PDDocument().use { d ->
            val page = org.apache.pdfbox.pdmodel.PDPage(org.apache.pdfbox.pdmodel.common.PDRectangle(sideways.width * 0.5f, sideways.height * 0.5f))
            d.addPage(page)
            val image = org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory.createFromImage(d, sideways)
            org.apache.pdfbox.pdmodel.PDPageContentStream(d, page).use { it.drawImage(image, 0f, 0f, page.mediaBox.width, page.mediaBox.height) }
            page.rotation = 90
            d.save(File(docs, "turned90.pdf"))
        }
        val made = tool.make(File(docs, "turned90.pdf"), out)
        assertEquals("", made.refused)
        val copy = assertNotNull(made.copy)
        val text = textOf(copy)
        assertTrue(text.contains("STATEMENT") && text.contains("BALANCE"), text)
        // Laid out as the page is shown: read by position, the lines come in their own order.
        val byPosition = Loader.loadPDF(copy).use { PDFTextStripper().apply { sortByPosition = true }.getText(it) }.uppercase()
        val order = listOf("NORTH", "STATEMENT", "CLOSING").map { byPosition.indexOf(it) }
        assertTrue(order.all { it >= 0 } && order == order.sorted(), byPosition)
    }

    @Test
    fun `a password PDF is refused and nothing is written`() {
        val locked = File(docs, "locked.pdf")
        ReadSamples.textPdf(locked, 1, password = "Synthetic-pw-0001") { listOf("Made-up locked page") }
        assertEquals(SearchableCopies.LOCKED, tool.make(locked, out).refused)
        assertEquals(emptyList(), out.listFiles().orEmpty().map { it.name })
    }

    @Test
    fun `a PDF that already has text on every page needs no copy`() {
        val typed = File(docs, "typed.pdf")
        ReadSamples.textPdf(typed, 1) { (1..30).map { "Plain typed words on this made-up page number line $it" } }
        assertEquals(SearchableCopies.NO_WORDS, tool.make(typed, out).refused)
        assertTrue(out.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `a name that is taken gets a number`() {
        File(out, "bill (searchable).pdf").writeText("taken")
        File(out, "bill (searchable) 2.pdf").writeText("taken")
        assertEquals("bill (searchable) 3.pdf", SearchableCopies.freeName(out, "bill").name)
    }
}
