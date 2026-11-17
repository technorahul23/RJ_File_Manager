package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for the photo clean-up suggestions (Prompt 8). Made-up pictures in a
 * temporary folder with keys and a Holding folder of its own. Counts only (rule 5):
 * - photoBlurry: a blurred photo is suggested, a sharp one and a small one are not (2 of 2);
 * - photoScreenshots: a screenshot is suggested (1 of 1);
 * - photoWhatsApp: a forwarded picture whose original is elsewhere is listed and ticked, one
 *   with no look-alike is not (2 of 2);
 * - photoRemoveUndo: the ticked picture goes to the Holding folder and comes back on Undo (2 of 2).
 */
object PhotoChecks {

    class Run(val blurry: Int, val screenshots: Int, val whatsApp: Int, val removeUndo: Int, val notes: List<String> = emptyList())

    class Layout(
        val photos: File, val kept: File,
        val blurred: File, val sharp: File, val small: File, val screenshot: File, val forwarded: File, val lone: File, val original: File
    )

    /**
     * A made-up "photo": [DuplicateSamples.picture] with fine grain on every pixel, as a camera
     * gives. Without it the flat colour shapes would be as smooth as a blurred photo.
     */
    fun textured(seed: Int, width: Int, height: Int): java.awt.image.BufferedImage {
        val image = DuplicateSamples.picture(seed, width, height)
        val r = java.util.Random(seed * 7L + 1)
        for (y in 0 until height) for (x in 0 until width) {
            val p = image.getRGB(x, y)
            val d = r.nextInt(41) - 20
            fun c(v: Int) = (v + d).coerceIn(0, 255)
            image.setRGB(x, y, (c((p shr 16) and 0xFF) shl 16) or (c((p shr 8) and 0xFF) shl 8) or c(p and 0xFF))
        }
        return image
    }

    fun write(root: File): Layout {
        val photos = File(root, "phone photos").apply { mkdirs() }
        val kept = File(root, "albums").apply { mkdirs() }
        fun pic(seed: Int, w: Int, h: Int) = textured(seed, w, h)
        // Blurred: made tiny, then large again, so every edge is soft.
        val blurred = DuplicateSamples.write(DuplicateSamples.scaled(DuplicateSamples.scaled(pic(21, 1200, 900), 48, 36), 1200, 900), File(photos, "party.jpg"), "jpg")
        val sharp = DuplicateSamples.write(pic(22, 1200, 900), File(photos, "garden.jpg"), "jpg")
        val small = DuplicateSamples.write(DuplicateSamples.scaled(DuplicateSamples.scaled(pic(23, 300, 200), 15, 10), 300, 200), File(photos, "icon.png"), "png")
        val screenshot = DuplicateSamples.write(pic(24, 900, 600), File(photos, "Screenshot_2025-03-14-10-22-01.png"), "png")
        val big = pic(25, 1600, 1200)
        val original = DuplicateSamples.write(big, File(kept, "beach.jpg"), "jpg")
        val forwarded = DuplicateSamples.write(DuplicateSamples.scaled(big, 800, 600), File(photos, "IMG-20250314-WA0007.jpg"), "jpg")
        val lone = DuplicateSamples.write(pic(26, 800, 600), File(photos, "IMG-20250315-WA0008.jpg"), "jpg")
        return Layout(photos, kept, blurred, sharp, small, screenshot, forwarded, lone, original)
    }

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-photos").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val ring = KeyRing(ringFile) { DpapiBox(it, keys) }
        fun box(alias: String) = RecoverableBox(alias, ring)
        val app = File(root, "app")
        val holdingDir = File(root, "Holding")
        val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
        val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
        val tool = PhotoCleanup(app, ::box, folders, holding, { holdingDir })
        try {
            val l = write(root)
            check(folders.addScanFolder(l.photos) == null && folders.addScanFolder(l.kept) == null && folders.addProtectedFolder(l.kept) == null) { "folders not saved" }
            tool.find()
            val rows = tool.rows().associateBy { it.item.path }
            val notes = mutableListOf<String>()
            fun kind(f: File) = rows[f.path]?.item?.kind
            val blurry = listOf(kind(l.blurred) == PhotoCleanup.Kind.BLURRY, kind(l.sharp) == null && kind(l.small) == null).count { it }
            if (blurry < 2) notes += "blur:${rows[l.blurred.path]?.item?.score}:${kind(l.sharp)}:${kind(l.small)}"
            val screenshots = if (kind(l.screenshot) == PhotoCleanup.Kind.SCREENSHOT) 1 else 0
            val fwd = rows[l.forwarded.path]
            val whatsApp = listOf(
                fwd?.item?.kind == PhotoCleanup.Kind.WHATSAPP && fwd.ticked && fwd.item.twin == l.original.path,
                kind(l.lone) != PhotoCleanup.Kind.WHATSAPP && kind(l.original) == null
            ).count { it }
            if (whatsApp < 2) notes += "wa:${fwd?.item?.kind}:${fwd?.ticked}:${kind(l.lone)}:${kind(l.original)}"

            val sha = sha256Of(l.forwarded)
            val ticked = tool.rows().filter { it.ticked }.map { it.item.path }
            val removed = tool.remove(tool.prepare(ticked).token)
            val moved = removed.files == 1 && !l.forwarded.exists() && l.original.isFile
            tool.undoLast()
            val back = l.forwarded.isFile && sha256Of(l.forwarded) == sha && tool.rows().any { it.item.path == l.forwarded.path }
            return Run(blurry, screenshots, whatsApp, listOf(moved, back).count { it }, notes)
        } finally {
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("photoBlurry") { it.blurry to 2 },
            line("photoScreenshots") { it.screenshots to 1 },
            line("photoWhatsApp") { it.whatsApp to 2 },
            line("photoRemoveUndo") { it.removeUndo to 2 }
        )
    }
}
