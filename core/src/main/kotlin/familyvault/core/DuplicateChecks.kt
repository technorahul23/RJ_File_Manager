package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics checks for the duplicate finder (Settings › Diagnostics): the made-up pictures and
 * papers of [DuplicateSamples] are searched in a temporary folder with keys of its own, the
 * ticked files are removed into a Holding folder there and put back; then everything is
 * removed. The lines show counts only: never a name, a path or text (rule 5). Nothing goes to
 * the Recycle Bin here.
 */
object DuplicateChecks {

    class Run(
        /** Files in the group of exact copies (3 were made). */
        val exactCopies: Int,
        /** Files in the group of look-alike pictures (3 sizes and formats of one picture were made). */
        val alikePictures: Int,
        /** Groups that hold one of the two bills from one company (must be none). */
        val billsMatched: Int,
        /** 1 when the copy to keep is the picture with the most pixels. */
        val keptLargest: Int,
        /** Ticked files that are in the protected folder (must be none). */
        val protectedTicked: Int,
        /** Files accepted when every copy of a group is chosen (must be none: never the last copy). */
        val lastCopyAccepted: Int,
        /** Files moved to the Holding folder, and files back in place and unchanged after undo. */
        val removed: Int,
        val backAfterUndo: Int,
        /** 1 when the fingerprint cache has rows and no file or folder name in it. */
        val cacheClean: Int
    )

    fun run(): Run {
        // The real path: the finder lists files by their real place on the disk.
        val root = Files.createTempDirectory("fv-diag-dup").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val ring = KeyRing(ringFile) { DpapiBox(it, keys) }
        fun box(alias: String) = RecoverableBox(alias, ring)
        val app = File(root, "app")
        val holdingDir = File(root, "Holding")
        val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
        val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
        val service = DuplicateService(
            app, ::box, folders, holding, { holdingDir },
            textOf = { file, _ -> file.readText() to 1 },
            // Diagnostics never touches the owner's Recycle Bin.
            recycle = { false }
        )
        try {
            val docs = File(root, "papers-folder").apply { mkdirs() }
            val safe = File(root, "kept-folder").apply { mkdirs() }
            check(folders.addScanFolder(docs) == null && folders.addScanFolder(safe) == null && folders.addProtectedFolder(safe) == null) { "folders not saved" }

            val picture = DuplicateSamples.picture(1, 800, 600)
            val largest = DuplicateSamples.write(picture, File(docs, "view-large.png"), "png")
            DuplicateSamples.write(DuplicateSamples.scaled(picture, 400, 300), File(docs, "view-medium.jpg"), "jpg")
            DuplicateSamples.write(DuplicateSamples.scaled(picture, 200, 150), File(docs, "view-small.png"), "png")
            DuplicateSamples.write(DuplicateSamples.picture(2, 400, 300), File(docs, "other-view.jpg"), "jpg")
            val note = DuplicateSamples.text(DuplicateSamples.paper(3, 120))
            File(docs, "note.txt").writeText(note)
            File(docs, "more").mkdirs()
            File(docs, "more/note-again.txt").writeText(note)
            File(safe, "note-kept.txt").writeText(note)
            // The newest copy of a paper is the one kept: the plain one, so the protected copy is tested too.
            val day = 24L * 60 * 60 * 1000
            File(safe, "note-kept.txt").setLastModified(System.currentTimeMillis() - 3 * day)
            File(docs, "more/note-again.txt").setLastModified(System.currentTimeMillis() - 2 * day)
            val bills = listOf(
                File(docs, "bill-may.txt").apply { writeText(DuplicateSamples.bill(48213, "May", 5, 312, 2145).joinToString("\n")) },
                File(docs, "bill-june.txt").apply { writeText(DuplicateSamples.bill(48377, "June", 7, 298, 1980).joinToString("\n")) }
            )
            val all = root.walkTopDown().filter { it.isFile && (it.startsWith(docs) || it.startsWith(safe)) }.toList()
            val shas = all.associate { it.path to sha256Of(it) }

            service.find()
            val views = service.groups()
            val exact = views.firstOrNull { it.group.kind == DuplicateService.Kind.EXACT }
            val pictures = views.firstOrNull { it.group.kind == DuplicateService.Kind.IMAGE }
            val billPaths = bills.map { it.path }.toSet()
            val billsMatched = views.count { v -> v.rows.any { it.item.path in billPaths } }
            val protectedTicked = views.sumOf { v -> v.rows.count { it.ticked && it.protected } }
            val lastCopy = exact?.let { service.prepare(listOf(DuplicateService.Choice(it.group.id, it.rows.map { r -> r.item.path }))).files } ?: -1

            val summary = service.prepare(views.map { v -> DuplicateService.Choice(v.group.id, v.rows.filter { it.ticked }.map { it.item.path }) })
            val removed = service.remove(summary.token)
            val gone = all.count { !it.exists() }
            service.undoLast()
            val back = if (gone == removed.moved) all.count { it.isFile && sha256Of(it) == shas[it.path] } - (all.size - gone) else 0

            // The cache file and its write-ahead file, as they are on the disk.
            val seen = File(app, "duplicates").listFiles().orEmpty().filter { it.name.startsWith("prints.db") }
                .joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) }
            val clean = service.cachedFiles() > 0 && seen.isNotEmpty() &&
                listOf("papers-folder", "kept-folder", "view-large", "note-again").none { seen.contains(it) }

            return Run(
                exact?.rows?.size ?: 0, pictures?.rows?.size ?: 0, billsMatched,
                if (pictures?.rows?.firstOrNull()?.item?.path == largest.path) 1 else 0,
                protectedTicked, lastCopy, removed.moved, back, if (clean) 1 else 0
            )
        } finally {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    /** The duplicate lines of Diagnostics. The samples are searched once for all of them, when the first line runs. */
    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("dupExact") { it.exactCopies to 3 },
            line("dupPictures") { it.alikePictures to 3 },
            line("dupBills") { it.billsMatched to 0 },
            line("dupKeepLargest") { it.keptLargest to 1 },
            line("dupProtected") { it.protectedTicked to 0 },
            line("dupLastCopy") { it.lastCopyAccepted to 0 },
            // Two smaller pictures and one copy of the note go; the protected copy and the largest picture stay.
            line("dupRemove") { it.removed to 3 },
            line("dupUndo") { it.backAfterUndo to 3 },
            line("dupCache") { it.cacheClean to 1 }
        )
    }
}
