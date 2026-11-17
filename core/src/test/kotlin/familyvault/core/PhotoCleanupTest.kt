package familyvault.core

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: photo clean-up suggestions. Made-up pictures in a temporary folder. */
class PhotoCleanupTest {
    private val root: File = Files.createTempDirectory("fv-photo-test").toRealPath().toFile()
    private val ringFile = File(root, "app/keys/keyring.json")
    private val ring = KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) }
    private fun box(alias: String) = RecoverableBox(alias, ring)
    private val app = File(root, "app")
    private val holdingDir = File(root, "Holding")
    private val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
    private val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
    private val tool = PhotoCleanup(app, ::box, folders, holding, { holdingDir })

    @AfterTest
    fun cleanUp() {
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }

    @Test
    fun `the Diagnostics lines pass`() {
        val r = PhotoChecks.run()
        assertEquals(2, r.blurry, "photoBlurry ${r.notes}")
        assertEquals(1, r.screenshots, "photoScreenshots ${r.notes}")
        assertEquals(2, r.whatsApp, "photoWhatsApp ${r.notes}")
        assertEquals(2, r.removeUndo, "photoRemoveUndo ${r.notes}")
    }

    @Test
    fun `sharpness - a sharp picture scores far above a blurred copy of it`() {
        val sharp = PhotoChecks.textured(31, 800, 600)
        val soft = DuplicateSamples.scaled(DuplicateSamples.scaled(sharp, 40, 30), 800, 600)
        val a = PhotoCleanup.sharpness(sharp)
        val b = PhotoCleanup.sharpness(soft)
        assertTrue(a >= PhotoSettings.DEFAULT_BLUR, "sharp $a")
        assertTrue(b < PhotoSettings.DEFAULT_BLUR, "soft $b")
    }

    @Test
    fun `the blur limit is the owner's, within its range`() {
        assertEquals(PhotoSettings.DEFAULT_BLUR, tool.settings.blurLimit)
        assertFalse(tool.settings.setBlurLimit(5))
        assertTrue(tool.settings.setBlurLimit(150))
        assertEquals(150, tool.settings.blurLimit)
    }

    @Test
    fun `two forwarded copies of each other - the better one stays and is not listed`() {
        val photos = File(root, "photos").apply { mkdirs() }
        check(folders.addScanFolder(photos) == null)
        val pic = DuplicateSamples.picture(41, 1200, 900)
        val big = DuplicateSamples.write(pic, File(photos, "IMG-20250101-WA0001.jpg"), "jpg")
        val small = DuplicateSamples.write(DuplicateSamples.scaled(pic, 600, 450), File(photos, "IMG-20250102-WA0002.jpg"), "jpg")
        tool.find()
        val rows = tool.rows().associateBy { it.item.path }
        assertEquals(PhotoCleanup.Kind.WHATSAPP, rows[small.path]?.item?.kind)
        assertEquals(big.path, rows[small.path]?.item?.twin)
        assertFalse(big.path in rows)
        // Both asked for by hand: the copy that stays is not in the list, and the one relying on it is refused.
        val both = tool.prepare(listOf(small.path, big.path))
        assertEquals(1, both.files)
        assertEquals(HeldRemoval.NOT_LISTED, both.refused.single { it.path == big.path }.reason)
        val s = tool.prepare(listOf(small.path))
        assertEquals(1, s.files)
        val r = tool.remove(s.token)
        assertEquals(1, r.files)
        assertTrue(big.isFile)
    }

    @Test
    fun `a forwarded picture whose look-alike is gone is not removed`() {
        val photos = File(root, "photos").apply { mkdirs() }
        check(folders.addScanFolder(photos) == null)
        val pic = DuplicateSamples.picture(42, 1200, 900)
        val original = DuplicateSamples.write(pic, File(photos, "beach.jpg"), "jpg")
        val fwd = DuplicateSamples.write(DuplicateSamples.scaled(pic, 600, 450), File(photos, "IMG-20250103-WA0003.jpg"), "jpg")
        tool.find()
        val s = tool.prepare(listOf(fwd.path))
        assertTrue(original.delete())
        val r = tool.remove(s.token)
        assertEquals(0, r.files)
        assertEquals(HeldRemoval.KEPT_COPY_GONE, r.blocked.single().reason)
        assertTrue(fwd.isFile)
    }

    @Test
    fun `screenshots and blurry photos are suggested but never ticked`() {
        val photos = File(root, "photos").apply { mkdirs() }
        check(folders.addScanFolder(photos) == null)
        DuplicateSamples.write(DuplicateSamples.picture(43, 900, 600), File(photos, "Screen Shot 2025-01-01 at 10.00.png"), "png")
        DuplicateSamples.write(DuplicateSamples.scaled(DuplicateSamples.scaled(DuplicateSamples.picture(44, 900, 600), 30, 20), 900, 600), File(photos, "soft.jpg"), "jpg")
        tool.find()
        val rows = tool.rows()
        assertEquals(setOf(PhotoCleanup.Kind.SCREENSHOT, PhotoCleanup.Kind.BLURRY), rows.map { it.item.kind }.toSet())
        assertTrue(rows.none { it.ticked })
    }
}
