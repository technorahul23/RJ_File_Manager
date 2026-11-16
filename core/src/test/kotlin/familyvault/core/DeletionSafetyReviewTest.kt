package familyvault.core

import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import com.sun.nio.file.ExtendedOpenOption
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Review R1 (deletion safety): tests that try to break CLAUDE.md rules 3 and 6 on every path
 * that moves a user's file. Tests named "R1-Fn" each prove one finding of
 * docs/reviews/R1-deletion-safety.md fixed (they failed before the fix). Tests named "R1-Gn"
 * and "R1-OK" guard the paths that held up in the review. Made-up files only, in a temporary
 * folder with its own keys and Holding folder.
 */
class DeletionSafetyReviewTest {

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private val isWindows = System.getProperty("os.name").lowercase().contains("windows")

    /** A folder link as Windows makes it (a junction). On Windows a link that cannot be made fails the test, never skips it. */
    private fun junction(link: File, target: File): Boolean {
        if (!isWindows) return false
        val made = runCatching {
            ProcessBuilder("cmd", "/c", "mklink", "/J", link.path, target.path).redirectErrorStream(true).start().waitFor() == 0
        }.getOrDefault(false) && link.isDirectory
        assertTrue(made, "could not make a folder link")
        return true
    }

    /** A sorting service with its own temporary folders, as in SortServiceTest. */
    private class SortEnv(name: String) : Closeable {
        // The real path, so a short form (RUNNER~1) never hides or fakes a link.
        val root: File = Files.createTempDirectory("fv-r1-$name").toRealPath().toFile()
        private val ringFile = File(root, "app/keys/keyring.json")
        private val keys = File(root, "app/keys/dpapi")
        val docs = File(root, "docs").apply { mkdirs() }
        val dest = File(root, "Sorted").apply { mkdirs() }
        val holdingDir = File(root, "Holding")
        val links = mutableListOf<File>()
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { TestKeys.box(it, keys) }, TestKeys.box(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { holdingDir },
        )

        init {
            assertNull(service.settings.addScanFolder(docs))
            assertNull(service.settings.setDestination(dest))
            SortSamples.addMembers(service)
        }

        override fun close() {
            service.close()
            // Links first, so clearing the test folder never walks through one.
            for (l in links) runCatching { Files.delete(l.toPath()) }
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    /** A Holding area on its own, with the index it writes to. */
    private class HoldEnv(name: String) : Closeable {
        val root: File = Files.createTempDirectory("fv-r1-$name").toRealPath().toFile()
        val holdingDir = File(root, "Holding")
        val log = SealedLog(File(root, "index/holding.log"), TestKeys.box("holding", File(root, "keys")), sync = true)
        val holding = HoldingArea(log) { holdingDir }

        fun file(path: String, text: String): File = File(root, path).apply { parentFile.mkdirs(); writeText(text) }

        fun heldFiles(): List<File> = holdingDir.walkTopDown().filter { it.isFile }.toList()

        override fun close() {
            root.walkTopDown().forEach { it.setWritable(true) }
            root.deleteRecursively()
        }
    }

    private val day = 24L * 60 * 60 * 1000

    // ================================================================ the findings, fixed

    /**
     * R1-F6 (high). Sorting decided "protected" by [SaveJob.isInside] (canonical paths) only.
     * On the development PC's Java (Android Studio's) a canonical path resolves a junction and
     * this passed; on the GitHub build's Java it does not, and a protected folder picked
     * through a link did not protect its files: Move mode moved them. Fixed: real paths too.
     */
    @Test
    fun `R1-F6 move mode never moves a file whose protected folder was picked through a link`() = SortEnv("f6").use { env ->
        if (!isWindows) return@use
        val vault = File(env.root, "Vault").apply { mkdirs() }
        val link = File(env.root, "vault-link")
        junction(link, vault)
        env.links += link
        assertNull(env.service.settings.addScanFolder(vault))
        assertNull(env.service.settings.addProtectedFolder(link))
        val sample = SortSamples.FILED.first()
        val deed = sample.write(vault).also { env.service.sortText(it, sample.text) }
        assertTrue(env.service.settings.setMode(SortSettings.Mode.MOVE))

        val applied = env.service.apply()
        assertEquals(1, applied.copied)
        assertTrue(deed.isFile, "a file in a protected folder must stay where it is")
        assertEquals(0, applied.moved)
        assertEquals(1, applied.keptInPlace)
    }

    /**
     * R1-F1 (high). The sorting scanner ([FolderScanner]) followed a junction inside a chosen
     * folder, so files outside every chosen folder were read, planned, and in Move mode moved to
     * the Holding area. Fixed: links are not followed, as in the duplicate finder.
     */
    @Test
    fun `R1-F1 sorting never follows a link out of the chosen folders, and never moves a file from there`() = SortEnv("f1").use { env ->
        if (!isWindows) return@use
        // A folder the owner never chose.
        val outside = File(env.root, "Outside").apply { mkdirs() }
        val sample = SortSamples.FILED.first { it.name == "bank" }
        val far = File(outside, "bank.pdf").also { f -> ReadSamples.textPdf(f, 1) { sample.lines } }
        val farSha = sha256Of(far)
        val link = File(env.docs, "shortcut-folder")
        junction(link, outside)
        env.links += link

        assertEquals(SortService.Phase.DONE, env.service.findReadSort())
        assertTrue(env.service.settings.setMode(SortSettings.Mode.MOVE))
        val applied = env.service.apply()
        assertEquals(0, applied.moved, "nothing outside the chosen folders is moved")
        assertTrue(far.isFile && sha256Of(far) == farSha, "a file outside the chosen folders is never moved")
        assertEquals(0, env.service.holding.held().size)
        assertEquals(0, env.service.found, "a link out of the chosen folder is not followed")
    }

    /** Guard: a link inside a chosen folder that points into a protected folder (protected by its real path). */
    @Test
    fun `R1-G3 a protected file reached through a link inside a chosen folder is never moved`() = SortEnv("g3").use { env ->
        if (!isWindows) return@use
        val outside = File(env.root, "Papers").apply { mkdirs() }
        assertNull(env.service.settings.addProtectedFolder(outside))
        val sample = SortSamples.FILED.first { it.name == "bank" }
        val far = File(outside, "bank.pdf").also { f -> ReadSamples.textPdf(f, 1) { sample.lines } }
        val link = File(env.docs, "shortcut-folder")
        junction(link, outside)
        env.links += link

        assertEquals(SortService.Phase.DONE, env.service.findReadSort())
        assertTrue(env.service.settings.setMode(SortSettings.Mode.MOVE))
        val applied = env.service.apply()
        assertEquals(0, applied.moved)
        assertTrue(far.isFile, "a protected file is never moved")
    }

    /**
     * R1-F2 (medium). After 30 days [HoldingArea.expire] checked the kept copy (the twin) but not
     * the held file itself. A held file that changed after it was checked (written to while the
     * Holding area was hashing it, written by a program that had it open with "share delete"
     * and saved after the move, or edited in the Holding folder) went to the Recycle Bin though
     * that content was nowhere else. Fixed: the held file must still have its SHA-256.
     */
    @Test
    fun `R1-F2 a held file that is no longer the content its kept copy has is not recycled`() = HoldEnv("f2").use { env ->
        val file = env.file("papers/letter.txt", "made-up letter")
        val kept = env.file("kept/letter.txt", "made-up letter")
        val entry = assertNotNull(env.holding.put(file, "duplicate", "r-1", expectedSha = sha256Of(file), twin = kept, twinSha = sha256Of(kept)))
        File(entry.held).appendText(" and a line written after the check")

        val recycled = mutableListOf<String>()
        val result = env.holding.expire({ f -> recycled += f.name; f.delete() }, now = System.currentTimeMillis() + 31 * day)
        assertEquals(0, result.recycled, "only the content its kept copy also has may leave")
        assertTrue(File(entry.held).isFile)
    }

    /**
     * R1-F4 (low). A move cut off by a crash ("MOVING" in the index) is settled by [HoldingArea.recover].
     * When the file did reach the Holding area but its old place was taken again before the
     * next start, the entry was marked FAILED: the file stayed in the Holding folder, but no
     * list showed it. Fixed: judged by the held file alone.
     */
    @Test
    fun `R1-F4 after a crash a file that reached the Holding area stays listed`() = HoldEnv("f4").use { env ->
        val original = env.file("papers/receipt.txt", "made-up receipt")
        val sha = sha256Of(original)
        val held = File(env.holdingDir, "2026-11-16/crash-test/receipt.txt").apply { parentFile.mkdirs() }
        val entry = HoldingArea.Entry(
            "crash-test", original.absolutePath, held.absolutePath, original.length(), sha, System.currentTimeMillis(), "duplicate", "r-1",
            HoldingArea.State.MOVING,
        )
        // Journal written, file moved, then the crash before "HELD" was written.
        assertTrue(env.log.append(entry.toJson()))
        Files.move(original.toPath(), held.toPath(), StandardCopyOption.ATOMIC_MOVE)
        // Before the next start, a new file appears under the old name.
        original.writeText("a different file with the old name")

        env.holding.recover()
        assertTrue(held.isFile)
        assertTrue(env.holding.held().any { it.id == "crash-test" }, "a file in the Holding folder is always listed there")
    }

    /**
     * R1-F5 (low). [HoldingArea.restore] moved the file back first and wrote RESTORED after,
     * with nothing written before the move. A crash in between left the index saying HELD for
     * a file that was back in its place. Fixed: RESTORING is written first and settled by
     * [HoldingArea.recover]; an index left by an older build (only HELD) is settled too.
     */
    @Test
    fun `R1-F5 a restore cut off by a crash is settled at the next start`() = HoldEnv("f5").use { env ->
        val file = env.file("papers/form.txt", "made-up form")
        val entry = assertNotNull(env.holding.put(file, "duplicate", "r-1", expectedSha = sha256Of(file)))
        // As an older build left it: the restore's move happened, then the crash before "RESTORED".
        Files.move(File(entry.held).toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE)

        env.holding.recover()
        assertTrue(env.holding.held().none { it.id == entry.id }, "a file that is back is not listed as held")
        assertEquals(HoldingArea.State.RESTORED, env.holding.entries().getValue(entry.id).state)
    }

    @Test
    fun `R1-F5 a restore written down but cut off before the move stays held and can be put back`() = HoldEnv("f5b").use { env ->
        val file = env.file("papers/form.txt", "made-up form")
        val sha = sha256Of(file)
        val entry = assertNotNull(env.holding.put(file, "duplicate", "r-1", expectedSha = sha))
        // "RESTORING" is on the disk, then the crash before the file moved.
        assertTrue(env.log.append(entry.copy(state = HoldingArea.State.RESTORING).toJson()))

        assertEquals(1, env.holding.recover())
        assertTrue(env.holding.held().any { it.id == entry.id })
        assertTrue(env.holding.restore(entry.id))
        assertEquals(sha, sha256Of(file))
        assertEquals(HoldingArea.State.RESTORED, env.holding.entries().getValue(entry.id).state)
    }

    /**
     * R1-F3 (medium). The spec (section 2) says network drives are read-only by default, but
     * nothing checked the drive before a move: Move mode and duplicate removal put the file into
     * `\\server\share\FamilyVault Holding` (or `Z:\FamilyVault Holding` for a mapped drive),
     * where it can never reach a Recycle Bin. Fixed: a network share or network drive gets no
     * Holding place, so the duplicate finder refuses (NO_HOLDING) and Move mode keeps the
     * original. Untested here: a mapped drive letter (needs a real share).
     */
    @Test
    fun `R1-F3 a file on a network share gets no Holding place`() {
        if (!isWindows) return
        assertNull(HoldingArea.driveHolding(File("\\\\fileserver\\family\\papers\\note.pdf")), "network drives are read-only by default")
    }

    @Test
    fun `R1-F3 a file on this PC's own drive still gets its Holding place`() {
        if (!isWindows) return
        val here = File(System.getProperty("java.io.tmpdir"), "note.pdf").absoluteFile
        val holding = assertNotNull(HoldingArea.driveHolding(here), "Move mode and removal still work on a local drive")
        assertEquals(File(here.toPath().root.toFile(), HoldingArea.FOLDER), holding)
    }

    // ================================================================ held up in the review

    @Test
    fun `R1-OK a read-only file is held and put back unchanged, still read-only`() = HoldEnv("readonly").use { env ->
        val file = env.file("papers/certificate.txt", "made-up certificate")
        val sha = sha256Of(file)
        assertTrue(file.setReadOnly())
        val entry = assertNotNull(env.holding.put(file, "duplicate", "r-1", expectedSha = sha))
        assertFalse(file.exists())
        assertTrue(env.holding.restore(entry.id))
        assertEquals(sha, sha256Of(file))
        assertFalse(file.canWrite(), "it is still read-only")
    }

    @Test
    fun `R1-OK a file open in another program is not moved and nothing is left behind`() = HoldEnv("locked").use { env ->
        if (!isWindows) return@use
        val file = env.file("papers/open.txt", "made-up open file")
        val sha = sha256Of(file)
        // Opened without "share delete", as Word or Excel open a document: it cannot be renamed or deleted.
        Files.newByteChannel(file.toPath(), StandardOpenOption.READ, ExtendedOpenOption.NOSHARE_DELETE).use {
            assertNull(env.holding.put(file, "duplicate", "r-1", expectedSha = sha))
        }
        assertTrue(file.isFile)
        assertEquals(sha, sha256Of(file))
        assertEquals(emptyList(), env.heldFiles(), "no half copy is left in the Holding area")
        assertEquals(0, env.holding.held().size)
    }

    @Test
    fun `R1-OK a file whose Holding path is longer than 260 characters is held and put back`() = HoldEnv("long").use { env ->
        // A long name (Windows allows 255 characters) in a short folder: the original path and
        // the Holding path (date and id folders added) are both over 260 characters.
        val file = File(env.root, "papers/" + "x".repeat(210) + ".txt").apply { parentFile.mkdirs(); writeText("made-up long path") }
        val sha = sha256Of(file)
        val entry = assertNotNull(env.holding.put(file, "duplicate", "r-1", expectedSha = sha))
        assertTrue(entry.held.length > 260, "the test needs a held path over 260 characters")
        assertTrue(File(entry.held).isFile)
        assertTrue(env.holding.restore(entry.id))
        assertEquals(sha, sha256Of(file))
    }

    @Test
    fun `R1-OK the Recycle Bin never takes a file on a network share`() {
        assertFalse(RecycleBin.canTake(File("\\\\fileserver\\family\\papers\\note.pdf")))
        assertFalse(RecycleBin.moveTo(File("\\\\fileserver\\family\\papers\\note.pdf")))
    }

    /**
     * R1-F7 (low). The 30-day check must not accept the held file itself, seen through a
     * folder link, as "the copy that stays". It compared canonical paths, which on the GitHub
     * build's Java do not resolve a junction, so it did. Fixed: the file system is asked
     * (Files.isSameFile); the duplicate finder's "same file by another name" check too. The
     * index entry is written by hand: no path in the app makes one like it today.
     */
    @Test
    fun `R1-F7 a held file whose kept copy is itself seen through a link is never recycled`() = HoldEnv("twinlink").use { env ->
        if (!isWindows) return@use
        val held = File(env.holdingDir, "2026-10-01/twin-test/deed.txt").apply { parentFile.mkdirs(); writeText("made-up deed") }
        val sha = sha256Of(held)
        val link = File(env.root, "twin-link")
        junction(link, held.parentFile)
        try {
            val entry = HoldingArea.Entry(
                "twin-test", File(env.root, "papers/deed.txt").absolutePath, held.absolutePath, held.length(), sha,
                System.currentTimeMillis() - 40 * day, "duplicate", "r-1", HoldingArea.State.HELD,
                twin = File(link, "deed.txt").absolutePath, twinSha = sha,
            )
            assertTrue(env.log.append(entry.toJson()))
            val result = env.holding.expire({ f -> f.delete() })
            assertEquals(0, result.recycled, "the only copy never leaves")
            assertTrue(held.isFile)
        } finally {
            Files.delete(link.toPath())
        }
    }

    @Test
    fun `R1-OK a duplicate choice with a path that climbs out with dots is refused`() {
        val root = Files.createTempDirectory("fv-r1-dots").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val ring = KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) }
        fun box(alias: String) = RecoverableBox(alias, ring)
        val app = File(root, "app")
        val docs = File(root, "docs").apply { mkdirs() }
        val holdingDir = File(root, "Holding")
        val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
        val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
        val service = DuplicateService(app, ::box, folders, holding, { holdingDir }, recycle = { false })
        try {
            assertNull(folders.addScanFolder(docs))
            val bytes = ByteArray(4000) { (it * 7).toByte() }
            val a = File(docs, "a.bin").apply { writeBytes(bytes) }
            File(docs, "sub/b.bin").apply { parentFile.mkdirs(); writeBytes(bytes) }
            assertEquals(DuplicateService.Phase.DONE, service.find(), service.problem)
            val view = assertNotNull(service.groups().firstOrNull())
            val sneaky = File(docs, "sub/../a.bin").path
            val summary = service.prepare(listOf(DuplicateService.Choice(view.group.id, listOf(sneaky))))
            assertEquals(0, summary.files)
            assertEquals(listOf(DuplicateService.NOT_IN_GROUP), summary.refused.map { it.reason })
            assertTrue(a.isFile)
        } finally {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }
}
