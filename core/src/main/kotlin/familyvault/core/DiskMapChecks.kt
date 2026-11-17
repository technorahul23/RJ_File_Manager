package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for the disk map (Prompt 8). Made-up files of known sizes in a temporary
 * folder. Counts only (rule 5):
 * - diskMapTotals: the space of every folder adds up (4 of 4);
 * - diskMapTypes: space by kind of file is right (4 of 4);
 * - diskMapSkips: bytes counted from the sorted files' folder or a hidden folder (should be none).
 */
object DiskMapChecks {

    class Run(val totals: Int, val types: Int, val skipped: Long)

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-diskmap").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val ring = KeyRing(ringFile) { DpapiBox(it, File(root, "app/keys/dpapi")) }
        try {
            val folders = SortSettings(SealedJson(File(root, "app/secrets/sort-settings.bin"), RecoverableBox(SortSettings.KEY_ALIAS, ring)))
            val docs = File(root, "docs").apply { mkdirs() }
            fun file(path: String, size: Int) = File(docs, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(size) { 1 }) }
            file("a/photo.jpg", 1000)
            file("a/paper.pdf", 500)
            file("a/b/film.mp4", 3000)
            file("c/note.txt", 200)
            file(".hidden/secret.jpg", 7000)
            val sorted = File(docs, "Sorted").apply { mkdirs() }
            File(sorted, "copy.pdf").writeBytes(ByteArray(9000))
            check(folders.setDestination(sorted) == null && folders.addScanFolder(docs) == null) { "folders not saved" }

            val map = DiskMap(File(root, "app"), folders, holdingRootFor = { File(root, "Holding") })
            map.build()
            val m = map.map ?: return Run(0, 0, -1)
            val top = m.root.children.singleOrNull()
            fun bytes(rel: String) = m.node(File(docs, rel).path)?.bytes ?: -1
            val totals = listOf(top?.bytes == 4700L && top.files == 4, bytes("a") == 4500L, bytes("a/b") == 3000L, bytes("c") == 200L).count { it }
            fun type(t: DiskMap.Type) = top?.types?.get(t.ordinal) ?: -1
            val types = listOf(
                type(DiskMap.Type.PHOTOS) == 1000L, type(DiskMap.Type.VIDEOS) == 3000L, type(DiskMap.Type.PDF) == 500L, type(DiskMap.Type.DOCUMENTS) == 200L
            ).count { it }
            val skipped = (top?.bytes ?: 0) - 4700
            return Run(totals, types, skipped)
        } finally {
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Long, Long>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count, expected)
        }
        return listOf(
            line("diskMapTotals") { it.totals.toLong() to 4L },
            line("diskMapTypes") { it.types.toLong() to 4L },
            line("diskMapSkips") { it.skipped to 0L }
        )
    }
}
