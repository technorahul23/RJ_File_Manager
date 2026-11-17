package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for the junk finder (Prompt 8). Made-up files in a temporary folder with
 * keys and a Holding folder of its own. Counts only (rule 5):
 * - junkFound: one of each kind is found (empty folder, empty file, three temp files, two broken
 *   files, a wrong extension);
 * - junkLeftAlone: good files, a temp file still in use and the chosen folder itself are not
 *   listed, and nothing protected, broken or wrongly named is ticked (should be none);
 * - junkRemoved: the ticked things go (files into the Holding folder), nothing else moves;
 * - junkUndo: after Undo every one is back as it was.
 */
object JunkChecks {

    class Run(
        val found: Int, val expectedFound: Int,
        val wrong: Int,
        val removed: Int, val expectedRemoved: Int,
        val back: Int,
        /** For the tests only: what went wrong, as short codes. Never shown in Diagnostics. */
        val notes: List<String> = emptyList()
    )

    /** The made-up folder: what is junk in it, by kind, and what must be left alone. */
    class Layout(val docs: File, val kept: File, val junk: Map<JunkFinder.Kind, List<File>>, val good: List<File>)

    private const val DAY = 24L * 60 * 60 * 1000

    fun write(root: File): Layout {
        val docs = File(root, "papers").apply { mkdirs() }
        val kept = File(root, "kept").apply { mkdirs() }
        val old = System.currentTimeMillis() - 3 * DAY
        fun aged(f: File) = f.apply { setLastModified(old) }

        val emptyTop = File(docs, "old trip").apply { File(this, "day one/morning").mkdirs() }
        val emptyFile = File(docs, "blank.txt").apply { writeBytes(ByteArray(0)) }
        val temps = listOf(
            aged(File(docs, "~\$letter.docx").apply { writeText("lock") }),
            aged(File(docs, "scratch.tmp").apply { writeText("scratch") }),
            aged(File(docs, "film.crdownload").apply { writeBytes(ByteArray(2048) { 7 }) })
        )
        val pdf = File(docs, "paper.pdf").also { ReadSamples.textPdf(it, 1) { listOf("Made-up paper") } }
        val whole = pdf.readBytes()
        val broken = listOf(
            // A PDF's first line with nothing usable after it; and bytes that are no format at all, named as a picture.
            File(docs, "cut-off.pdf").apply { writeBytes("%PDF-1.7\n".toByteArray() + ByteArray(2048) { (it * 13 + 5).toByte() }) },
            File(docs, "noise.jpg").apply { writeBytes(ByteArray(4096) { (it * 31 + 7).toByte() }) }
        )
        val wrong = listOf(File(docs, "really-a-paper.jpg").apply { writeBytes(whole) })
        val photo = DuplicateSamples.write(DuplicateSamples.picture(4), File(docs, "photo.jpg"), "jpg")
        val note = File(docs, "note.txt").apply { writeText("A made-up note with a few plain words.") }
        // Still changing: a download that is running. Never listed.
        val running = File(docs, "running.crdownload").apply { writeText("part") }
        File(docs, "sub").mkdirs()
        val inSub = File(docs, "sub/list.txt").apply { writeText("made-up list") }
        // Junk in the protected folder: listed, never ticked, never removed.
        val protectedEmpty = File(kept, "blank-kept.txt").apply { writeBytes(ByteArray(0)) }
        return Layout(
            docs, kept,
            mapOf(
                JunkFinder.Kind.EMPTY_FOLDER to listOf(emptyTop),
                JunkFinder.Kind.EMPTY_FILE to listOf(emptyFile, protectedEmpty),
                JunkFinder.Kind.TEMP to temps,
                JunkFinder.Kind.BROKEN to broken,
                JunkFinder.Kind.WRONG_EXTENSION to wrong
            ),
            listOf(pdf, photo, note, running, inSub)
        )
    }

    fun run(): Run {
        // The real path: the finder lists files by their real place on the disk.
        val root = Files.createTempDirectory("fv-diag-junk").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val ring = KeyRing(ringFile) { DpapiBox(it, keys) }
        fun box(alias: String) = RecoverableBox(alias, ring)
        val app = File(root, "app")
        val holdingDir = File(root, "Holding")
        val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
        val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
        val finder = JunkFinder(app, ::box, folders, holding, { holdingDir })
        try {
            val layout = write(root)
            check(folders.addScanFolder(layout.docs) == null && folders.addScanFolder(layout.kept) == null && folders.addProtectedFolder(layout.kept) == null) { "folders not saved" }
            val notes = mutableListOf<String>()
            val everything = root.walkTopDown().filter { it.startsWith(layout.docs) || it.startsWith(layout.kept) }.toList()
            val shas = everything.filter { it.isFile }.associate { it.path to sha256Of(it) }

            finder.find()
            val rows = finder.rows()
            val byPath = rows.associateBy { it.item.path }
            var found = 0
            var expected = 0
            for ((kind, files) in layout.junk) {
                for (f in files) {
                    expected++
                    if (byPath[f.path]?.item?.kind == kind) found++ else notes += "missed:${kind.name}"
                }
            }
            val junkPaths = layout.junk.values.flatten().map { it.path }.toSet()
            val extra = rows.count { it.item.path !in junkPaths }
            val badTicks = rows.count { it.ticked && (it.protected || it.item.kind !in JunkFinder.PRE_TICKED) }
            // Asked for by hand: a protected file and the chosen folder are still refused.
            val protectedPath = layout.junk.getValue(JunkFinder.Kind.EMPTY_FILE).last().path
            val forced = finder.prepare(listOf(protectedPath, layout.docs.path)).let { it.files + it.folders }
            if (extra > 0) notes += "extra:$extra"
            if (badTicks > 0) notes += "ticked:$badTicks"
            if (forced > 0) notes += "forced:$forced"

            val ticked = rows.filter { it.ticked }.map { it.item.path }
            val summary = finder.prepare(ticked)
            val removed = finder.remove(summary.token)
            val goneNow = everything.count { !it.exists() }
            // An empty folder tree of three folders counts as one thing removed.
            val expectedRemoved = 1 + 1 + 3
            val untouched = everything.filter { it.isFile && it.path !in ticked }.all { it.isFile && sha256Of(it) == shas[it.path] }
            if (!untouched) notes += "touched"
            val removedOk = if (untouched && goneNow == 3 + 1 + 3) removed.files + removed.folders else 0

            finder.undoLast()
            val back = if (everything.all { it.exists() && (!it.isFile || sha256Of(it) == shas[it.path]) }) expectedRemoved else 0
            return Run(found, expected, extra + badTicks + forced, removedOk, expectedRemoved, back, notes)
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
            line("junkFound") { it.found to it.expectedFound },
            line("junkLeftAlone") { it.wrong to 0 },
            line("junkRemoved") { it.removed to it.expectedRemoved },
            line("junkUndo") { it.back to it.expectedRemoved }
        )
    }
}
