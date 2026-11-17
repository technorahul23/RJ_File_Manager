package familyvault.core

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: the junk finder. Made-up files in a temporary folder; nothing outside it is touched. */
class JunkFinderTest {
    private val root: File = Files.createTempDirectory("fv-junk-test").toRealPath().toFile()
    private val ringFile = File(root, "app/keys/keyring.json")
    private val ring = KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) }
    private fun box(alias: String) = RecoverableBox(alias, ring)
    private val app = File(root, "app")
    private val holdingDir = File(root, "Holding")
    private val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
    private val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
    private var busy: String? = null
    private val finder = JunkFinder(app, ::box, folders, holding, { holdingDir }, busy = { busy })
    private val docs = File(root, "docs").apply { mkdirs() }

    init {
        check(folders.addScanFolder(docs) == null)
    }

    @AfterTest
    fun cleanUp() {
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }

    private fun paths() = finder.rows().map { it.item.path }.toSet()

    @Test
    fun `the Diagnostics lines pass`() {
        val r = JunkChecks.run()
        assertEquals(r.expectedFound, r.found, "junkFound ${r.notes}")
        assertEquals(0, r.wrong, "junkLeftAlone ${r.notes}")
        assertEquals(r.expectedRemoved, r.removed, "junkRemoved ${r.notes}")
        assertEquals(r.expectedRemoved, r.back, "junkUndo ${r.notes}")
    }

    @Test
    fun `an empty chosen folder is never listed, a nested empty tree is listed once at its top`() {
        File(docs, "a/b/c").mkdirs()
        finder.find()
        assertEquals(setOf(File(docs, "a").path), paths())
        // The chosen folder itself, asked for by hand, is refused.
        val s = finder.prepare(listOf(docs.path))
        assertEquals("", s.token)
        assertEquals(JunkFinder.NOT_LISTED, s.refused.single().reason)
    }

    @Test
    fun `a folder that got a file after the search stays, with the file`() {
        val dir = File(docs, "was empty").apply { mkdirs() }
        finder.find()
        val s = finder.prepare(listOf(dir.path))
        assertEquals(1, s.folders)
        val late = File(dir, "new.txt").apply { writeText("arrived later") }
        val r = finder.remove(s.token)
        assertEquals(0, r.folders)
        assertEquals(JunkFinder.CHANGED, r.blocked.single().reason)
        assertTrue(late.isFile)
    }

    @Test
    fun `nothing moves without the summary's token, and not while files are being moved`() {
        val blank = File(docs, "blank.txt").apply { writeBytes(ByteArray(0)) }
        finder.find()
        assertEquals(JunkFinder.NO_SUMMARY, finder.remove("made-up-token").refused)
        val s = finder.prepare(listOf(blank.path))
        busy = "RUNNING"
        assertEquals("RUNNING", finder.remove(s.token).refused)
        assertTrue(blank.isFile)
        busy = null
        // The token is still good once the other work is done.
        assertEquals(1, finder.remove(s.token).files)
        assertFalse(blank.exists())
    }

    @Test
    fun `a temp file still changing is not listed, an old one is`() {
        val fresh = File(docs, "now.tmp").apply { writeText("x") }
        val old = File(docs, "old.tmp").apply { writeText("x"); setLastModified(System.currentTimeMillis() - 2 * JunkFinder.TEMP_MIN_AGE_MS) }
        finder.find()
        assertTrue(old.path in paths())
        assertFalse(fresh.path in paths())
    }

    @Test
    fun `a protected file is listed but never ticked or removed`() {
        val kept = File(root, "kept").apply { mkdirs() }
        check(folders.addScanFolder(kept) == null && folders.addProtectedFolder(kept) == null)
        val blank = File(kept, "blank.txt").apply { writeBytes(ByteArray(0)) }
        finder.find()
        val row = finder.rows().single { it.item.path == blank.path }
        assertTrue(row.protected)
        assertFalse(row.ticked)
        val s = finder.prepare(listOf(blank.path))
        assertEquals(JunkFinder.PROTECTED, s.refused.single().reason)
        assertTrue(blank.isFile)
    }

    @Test
    fun `a junk file in the Holding area never goes to the Recycle Bin by itself`() {
        val old = File(docs, "old.tmp").apply { writeText("left over"); setLastModified(System.currentTimeMillis() - 2 * JunkFinder.TEMP_MIN_AGE_MS) }
        finder.find()
        assertEquals(1, finder.remove(finder.prepare(listOf(old.path)).token).files)
        var recycled = 0
        val e = holding.expire({ recycled++; true }, now = System.currentTimeMillis() + 365L * 24 * 60 * 60 * 1000)
        assertEquals(0, recycled)
        assertEquals(1, e.keptNoOtherCopy)
        assertEquals(1, holding.held().size)
    }

    @Test
    fun `good files of every kind are not called broken or wrongly named`() {
        ReadSamples.textPdf(File(docs, "paper.pdf"), 2) { listOf("Made-up paper") }
        DuplicateSamples.write(DuplicateSamples.picture(3, 300, 200), File(docs, "photo.png"), "png")
        DuplicateSamples.write(DuplicateSamples.picture(4, 300, 200), File(docs, "photo.jpg"), "jpg")
        File(docs, "note.txt").writeText("plain words")
        File(docs, "page.htm").writeText("<html><body><p>made up</p></body></html>")
        File(docs, "unknown.xyz").writeBytes(ByteArray(100) { 3 })
        finder.find()
        assertEquals(emptySet(), paths())
    }
}
