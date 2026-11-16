package familyvault.core

import familyvault.core.DuplicateService.Choice
import familyvault.core.DuplicateService.Kind
import org.apache.pdfbox.Loader
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The duplicate finder (Prompt 5): finding, the keep suggestion, removing into the Holding
 * area, undo, and the 30-day emptying. Made-up pictures and papers only ([DuplicateSamples]);
 * everything lives in a temporary folder with keys and a Holding folder of its own, and the
 * Recycle Bin is a stand-in.
 */
class DuplicateServiceTest {

    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private class Env(name: String) : Closeable {
        // The real path: Windows may hand out a short form (RUNNER~1), and the finder lists real paths.
        val root: File = Files.createTempDirectory("fv-dup-$name").toRealPath().toFile()
        private val ringFile = File(root, "app/keys/keyring.json")
        private val keys = File(root, "app/keys/dpapi")
        private val ring = KeyRing(ringFile) { TestKeys.box(it, keys) }
        private fun box(alias: String) = RecoverableBox(alias, ring)
        val app = File(root, "app")
        val docs = File(root, "docs").apply { mkdirs() }
        val dest = File(root, "Sorted").apply { mkdirs() }
        val safe = File(root, "Safe").apply { mkdirs() }
        val holdingDir = File(root, "Holding")
        val folders = SortSettings(SealedJson(File(app, "secrets/sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
        val holding = HoldingArea(SealedLog(File(app, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true)) { holdingDir }
        var clock = { System.currentTimeMillis() }
        /** The stand-in Recycle Bin: what it took, and whether it takes anything. */
        val recycled = mutableListOf<String>()
        var binWorks = true
        val textsRead = AtomicInteger(0)
        private val reader = DocumentReader(Ocr(BlindOcr))
        val service = DuplicateService(
            app, ::box, folders, holding, { holdingDir },
            textOf = { f, t -> textsRead.incrementAndGet(); DuplicateService.readText(reader, f, t) },
            recycle = { f -> binWorks && f.delete().also { ok -> if (ok) recycled += f.name } },
            now = { clock() }
        )

        init {
            assertNull(folders.addScanFolder(docs))
            assertNull(folders.addScanFolder(safe))
            assertNull(folders.addProtectedFolder(safe))
            assertNull(folders.setDestination(dest))
        }

        /** A file of made-up bytes; the same [seed] gives the same content. */
        fun bytes(file: File, seed: Int, size: Int = 5000): File {
            file.parentFile.mkdirs()
            file.writeBytes(ByteArray(size).also { Random(seed.toLong()).nextBytes(it) })
            return file
        }

        fun find() = assertEquals(DuplicateService.Phase.DONE, service.find(), service.problem)

        fun viewOf(file: File) = service.groups().firstOrNull { v -> v.rows.any { it.item.path == file.path } }

        fun held(): List<File> = holdingDir.walkTopDown().filter { it.isFile }.toList()

        fun daysLater(days: Int) {
            val at = System.currentTimeMillis() + days * 24L * 60 * 60 * 1000
            clock = { at }
        }

        override fun close() {
            service.close()
            runCatching { reader.ocr.close() }
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    private fun choice(view: DuplicateService.View, vararg files: File) = Choice(view.group.id, files.map { it.path })

    private fun ticked(view: DuplicateService.View) = Choice(view.group.id, view.rows.filter { it.ticked }.map { it.item.path })

    // ---------------------------------------------------------------- finding

    @Test
    fun `exact copies are one group, and only files that share a size are read`() = Env("exact").use { env ->
        val a = env.bytes(File(env.docs, "a.bin"), 1)
        val b = env.bytes(File(env.docs, "sub/a-again.bin"), 1)
        val other = env.bytes(File(env.docs, "same-size-other.bin"), 2)
        val alone = env.bytes(File(env.docs, "alone.bin"), 3, size = 7000)
        File(env.docs, "empty.bin").writeBytes(ByteArray(0))
        env.find()
        val views = env.service.groups()
        assertEquals(1, views.size)
        val view = views.single()
        assertEquals(Kind.EXACT, view.group.kind)
        assertEquals("SAME_CONTENT", view.group.reason)
        assertEquals(setOf(a.path, b.path), view.rows.map { it.item.path }.toSet())
        assertTrue(view.rows.all { it.item.percent == 100 && it.item.sha == sha256Of(a) })
        assertEquals(listOf(false, true), view.rows.map { it.ticked }, "all but the first are ticked")
        // The three files of one size were hashed; the file with a size of its own was never read.
        assertEquals(3, env.service.cachedFiles())
        assertNull(env.viewOf(other))
        assertNull(env.viewOf(alone))
        assertEquals(4, env.service.counts().files, "the empty file is not listed")
    }

    @Test
    fun `one picture at three sizes and in two formats is one group, and the largest is kept`() = Env("pictures").use { env ->
        val picture = DuplicateSamples.picture(1)
        val same = mutableListOf<File>()
        for ((w, h) in listOf(1600 to 1200, 800 to 600, 400 to 300)) {
            val sized = if (w == 1600) picture else DuplicateSamples.scaled(picture, w, h)
            same += DuplicateSamples.write(sized, File(env.docs, "trip-$w.png"), "png")
            same += DuplicateSamples.write(sized, File(env.docs, "sent/trip-$w.jpg"), "jpg")
        }
        val different = DuplicateSamples.write(DuplicateSamples.picture(2, 800, 600), File(env.docs, "another-day.jpg"), "jpg")
        // A square cut out of the same picture: another shape, so not a resized copy.
        val cropped = DuplicateSamples.write(picture.getSubimage(0, 0, 1200, 1200), File(env.docs, "trip-cut.png"), "png")
        env.find()
        val view = assertNotNull(env.viewOf(same.first()))
        assertEquals(Kind.IMAGE, view.group.kind)
        assertEquals("LOOKS_SAME", view.group.reason)
        assertEquals(same.map { it.path }.toSet(), view.rows.map { it.item.path }.toSet(), "three sizes, JPEG and PNG, and nothing else")
        assertTrue(view.rows.all { it.item.percent >= 90 }, view.rows.map { it.item.percent }.toString())
        assertEquals(setOf("jpeg", "png"), view.rows.map { it.item.format }.toSet())
        assertNull(env.viewOf(different))
        assertNull(env.viewOf(cropped))
        // Keep suggestion: most pixels first, then the larger file.
        assertEquals(listOf(1600, 1600, 800, 800, 400, 400), view.rows.map { it.item.width })
        assertTrue(view.rows[0].item.size >= view.rows[1].item.size)
        assertEquals(listOf(false, true, true, true, true, true), view.rows.map { it.ticked })
        assertEquals("KEEP", view.rows[0].why)
        assertEquals(1, env.service.counts().images)

        // "Exact copies only": look-alikes are not searched for.
        assertTrue(env.service.settings.setExactOnly(true))
        env.find()
        assertEquals(0, env.service.groups().size)
    }

    @Test
    fun `a pdf saved again matches, and two bills from one company do not`() = Env("pdf").use { env ->
        val paper = DuplicateSamples.paper(5, 600).chunked(10).map { it.joinToString(" ") }
        val letter = File(env.docs, "letter.pdf")
        ReadSamples.textPdf(letter, 2) { page -> paper.subList(page * 30, page * 30 + 30) }
        val again = File(env.docs, "letter-from-mail.pdf")
        Loader.loadPDF(letter).use { doc ->
            doc.documentInformation.title = "Saved again by another program"
            doc.save(again)
        }
        assertNotEquals(sha256Of(letter), sha256Of(again), "not the same bytes")
        val may = File(env.docs, "bill-may.pdf")
        val june = File(env.docs, "bill-june.pdf")
        ReadSamples.textPdf(may, 1) { DuplicateSamples.bill(48213, "May", 5, 312, 2145) }
        ReadSamples.textPdf(june, 1) { DuplicateSamples.bill(48377, "June", 7, 298, 1980) }
        env.find()
        val view = assertNotNull(env.viewOf(letter))
        assertEquals(Kind.DOCUMENT, view.group.kind)
        assertEquals("SAME_TEXT", view.group.reason)
        assertEquals(setOf(letter.path, again.path), view.rows.map { it.item.path }.toSet())
        assertTrue(view.rows.all { it.item.percent >= 95 && it.item.pages == 2 && it.item.textLayer && it.item.allPages })
        assertEquals(listOf(false, true), view.rows.map { it.ticked })
        assertNull(env.viewOf(may), "same company, same words, other numbers: not duplicates")
        assertNull(env.viewOf(june))
        assertEquals(1, env.service.groups().size)
    }

    @Test
    fun `nearly the same text with a version word or another date is a versions group, never ticked`() = Env("versions").use { env ->
        val paper = DuplicateSamples.paper(7)
        val draft = File(env.docs, "letter_draft.txt").apply { writeText(DuplicateSamples.text(paper)) }
        val final = File(env.docs, "letter_final.txt").apply { writeText(DuplicateSamples.text(DuplicateSamples.edited(paper, 8))) }
        val notes = DuplicateSamples.paper(8)
        val notesA = File(env.docs, "meeting-notes.txt").apply { writeText(DuplicateSamples.text(notes)) }
        val notesB = File(env.docs, "meeting-notes-b.txt").apply { writeText(DuplicateSamples.text(DuplicateSamples.edited(notes, 8))) }
        val sameDay = System.currentTimeMillis() / 86_400_000L * 86_400_000L + 3_600_000L
        notesA.setLastModified(sameDay)
        notesB.setLastModified(sameDay + 60_000L)
        env.find()
        val view = assertNotNull(env.viewOf(draft))
        assertEquals(Kind.VERSIONS, view.group.kind)
        assertEquals("VERSION_WORD", view.group.reason)
        assertEquals(setOf(draft.path, final.path), view.rows.map { it.item.path }.toSet())
        assertTrue(view.rows.minOf { it.item.percent } in 80..94, view.rows.map { it.item.percent }.toString())
        assertTrue(view.rows.none { it.ticked })
        assertEquals("VERSION", view.rows[1].why)
        assertNull(env.viewOf(notesA), "no version word and the same day: not listed")

        // A Versions file is never removed from here, even when the owner chooses it.
        val summary = env.service.prepare(listOf(choice(view, final)))
        assertEquals(0, summary.files)
        assertEquals("", summary.token)
        assertEquals(listOf(DuplicateService.VERSION), summary.refused.map { it.reason })

        // Another day: versions by their dates.
        notesB.setLastModified(sameDay - 3 * 86_400_000L)
        env.find()
        assertEquals("DATES_DIFFER", assertNotNull(env.viewOf(notesA)).group.reason)

        // With the limit at 85 % the same two files are alike enough to be duplicates.
        assertTrue(env.service.settings.setLimits(90, 85))
        env.find()
        assertEquals(Kind.DOCUMENT, assertNotNull(env.viewOf(draft)).group.kind)
    }

    @Test
    fun `of office files only an exact copy is ticked`() = Env("office").use { env ->
        val paper = DuplicateSamples.paper(9)
        val report = File(env.docs, "report.txt").apply { writeText(DuplicateSamples.text(paper)) }
        val same = File(env.docs, "old/report.txt").apply { parentFile.mkdirs(); writeText(DuplicateSamples.text(paper)) }
        val nearly = File(env.docs, "report-b.txt").apply { writeText(DuplicateSamples.text(DuplicateSamples.edited(paper, 1))) }
        env.find()
        val view = assertNotNull(env.viewOf(report))
        assertEquals(Kind.DOCUMENT, view.group.kind)
        assertEquals(3, view.rows.size)
        val byPath = view.rows.associateBy { it.item.path }
        assertTrue(byPath.getValue(nearly.path).why in setOf("KEEP", "NOT_EXACT"))
        assertFalse(byPath.getValue(nearly.path).ticked, "alike, but not the same file: the owner decides")
        assertEquals(1, listOf(report, same).count { byPath.getValue(it.path).ticked }, "one of the two exact copies is ticked")
        // Scores are against the group's first file: 100 for it, and less for the one that differs.
        assertTrue(view.rows.minOf { it.item.percent } in 95..99, view.rows.map { it.item.percent }.toString())
        assertEquals(byPath.getValue(report.path).item.percent, byPath.getValue(same.path).item.percent)
    }

    // ---------------------------------------------------------------- the keep suggestion

    @Test
    fun `the copy in the sorted folders is kept, and the selection assistant changes the order`() = Env("keep").use { env ->
        val day = 86_400_000L
        val old = env.bytes(File(env.docs, "old.bin"), 1).apply { setLastModified(System.currentTimeMillis() - 30 * day) }
        val middle = env.bytes(File(env.docs, "chosen/middle.bin"), 1).apply { setLastModified(System.currentTimeMillis() - 20 * day) }
        val new = env.bytes(File(env.docs, "new.bin"), 1).apply { setLastModified(System.currentTimeMillis() - 10 * day) }
        env.find()
        var view = assertNotNull(env.viewOf(old))
        assertEquals(old.path, view.rows[0].item.path, "the oldest by default")
        assertEquals("OLDEST", view.keepReason)

        assertTrue(env.service.settings.setPrefer(listOf(DuplicateSettings.Prefer.NEWEST)))
        view = assertNotNull(env.viewOf(old))
        assertEquals(new.path, view.rows[0].item.path)
        assertEquals("NEWEST", view.keepReason)

        assertTrue(env.service.settings.setPreferFolder(middle.parentFile))
        assertTrue(env.service.settings.setPrefer(listOf(DuplicateSettings.Prefer.IN_FOLDER, DuplicateSettings.Prefer.NEWEST)))
        view = assertNotNull(env.viewOf(old))
        assertEquals(middle.path, view.rows[0].item.path)
        assertEquals("IN_FOLDER", view.keepReason)
        assertEquals(2, view.rows.count { it.ticked })

        // A copy inside the destination wins by default.
        assertTrue(env.service.settings.setPrefer(emptyList()))
        val sorted = env.bytes(File(env.dest, "Bills/2025/sorted.bin"), 1)
        env.find()
        view = assertNotNull(env.viewOf(old))
        assertEquals(sorted.path, view.rows[0].item.path)
        assertEquals("IN_DESTINATION", view.keepReason)
        assertTrue(view.rows[0].inDestination)

        // Limits stay between 70 and 100.
        assertTrue(env.service.settings.setLimits(10, 250))
        assertEquals(70, env.service.settings.imageLimit)
        assertEquals(100, env.service.settings.textLimit)
    }

    // ---------------------------------------------------------------- removing

    @Test
    fun `a summary comes first, files go to the holding area, and undo puts every one back`() = Env("remove").use { env ->
        val files = listOf("one.bin", "two/one.bin", "three/one.bin").map { env.bytes(File(env.docs, it), 1) }
        val sha = sha256Of(files[0])
        env.find()
        val view = assertNotNull(env.viewOf(files[0]))
        val toGo = view.rows.filter { it.ticked }.map { File(it.item.path) }
        val kept = File(view.rows[0].item.path)
        assertEquals(2, toGo.size)

        assertEquals(DuplicateService.NO_SUMMARY, env.service.remove("a-made-up-token").refused, "nothing is removed without a summary")
        assertEquals(DuplicateService.NO_SUMMARY, env.service.remove("").refused)
        val summary = env.service.prepare(listOf(ticked(view)))
        assertEquals(2, summary.files)
        assertEquals(10_000L, summary.bytes)
        assertEquals(mapOf(env.holdingDir.path to 2), summary.destinations)
        assertTrue(files.all { it.isFile }, "the summary moves nothing")

        val removed = env.service.remove(summary.token)
        assertEquals("", removed.refused)
        assertEquals(2, removed.moved)
        assertEquals(10_000L, removed.freed)
        assertTrue(toGo.none { it.exists() })
        assertTrue(kept.isFile && sha256Of(kept) == sha)
        assertEquals(2, env.held().size, "moved, not deleted")
        assertTrue(env.held().all { sha256Of(it) == sha })
        assertEquals(0, env.service.groups().size)
        assertEquals(2, env.service.counts().removed)
        assertEquals(2, env.service.counts().held)
        assertEquals(DuplicateService.NO_SUMMARY, env.service.remove(summary.token).refused, "a confirmation works once")
        assertEquals(2, assertNotNull(env.service.lastRemoval()).moved)

        val undone = env.service.undoLast()
        assertEquals("", undone.refused)
        assertEquals(2, undone.restored)
        assertTrue(files.all { it.isFile && sha256Of(it) == sha })
        assertEquals(0, env.held().size)
        assertEquals(3, assertNotNull(env.viewOf(files[0])).rows.size, "the group is back")
        assertEquals(0, env.service.counts().removed)
        assertNull(env.service.lastRemoval())
        assertEquals(DuplicateService.NOTHING, env.service.undoLast().refused)
    }

    @Test
    fun `a protected file and the last copy are never removed`() = Env("never").use { env ->
        val plain = env.bytes(File(env.docs, "p.bin"), 1)
        val guarded = env.bytes(File(env.safe, "p.bin"), 1)
        val q1 = env.bytes(File(env.docs, "q1.bin"), 2, size = 6000)
        val q2 = env.bytes(File(env.docs, "q2.bin"), 2, size = 6000)
        env.find()
        val p = assertNotNull(env.viewOf(plain))
        assertFalse(p.rows.first { it.item.path == guarded.path }.ticked, "a protected file is never ticked")
        assertTrue(p.rows.first { it.item.path == guarded.path }.protected)
        assertEquals(listOf(DuplicateService.PROTECTED), env.service.prepare(listOf(choice(p, guarded))).refused.map { it.reason })

        val q = assertNotNull(env.viewOf(q1))
        val all = env.service.prepare(listOf(choice(q, q1, q2)))
        assertEquals(0, all.files)
        assertEquals(listOf(DuplicateService.LAST_COPY, DuplicateService.LAST_COPY), all.refused.map { it.reason })
        // The same, sent as two halves of one group.
        val halves = env.service.prepare(listOf(choice(q, q1), choice(q, q2)))
        assertEquals(0, halves.files)
        assertEquals("", halves.token)
        assertTrue(q1.isFile && q2.isFile && guarded.isFile && plain.isFile)
        assertEquals(0, env.held().size)
    }

    @Test
    fun `nothing is moved when the copy to keep is gone or changed since the search`() = Env("recheck").use { env ->
        val a1 = env.bytes(File(env.docs, "a1.bin"), 1)
        val a2 = env.bytes(File(env.docs, "a2.bin"), 1)
        val b1 = env.bytes(File(env.docs, "b1.bin"), 2, size = 6000)
        val b2 = env.bytes(File(env.docs, "b2.bin"), 2, size = 6000)
        val c1 = env.bytes(File(env.docs, "c1.bin"), 3, size = 7000)
        val c2 = env.bytes(File(env.docs, "c2.bin"), 3, size = 7000)
        env.find()
        val summary = env.service.prepare(
            listOf(choice(assertNotNull(env.viewOf(a1)), a2), choice(assertNotNull(env.viewOf(b1)), b2), choice(assertNotNull(env.viewOf(c1)), c2))
        )
        assertEquals(3, summary.files)
        // After the summary: one kept copy is deleted, another is changed without its size or time changing.
        assertTrue(a1.delete())
        val time = b1.lastModified()
        b1.writeBytes(ByteArray(6000) { 7 })
        b1.setLastModified(time)
        val removed = env.service.remove(summary.token)
        assertEquals(1, removed.moved, "only the pair whose kept copy is still the same")
        assertEquals(
            mapOf(a2.path to DuplicateService.KEPT_COPY_GONE, b2.path to DuplicateService.KEPT_COPY_GONE),
            removed.blocked.associate { it.path to it.reason }
        )
        assertTrue(a2.isFile && b2.isFile, "what would have been the last copy stays")
        assertFalse(c2.exists())
        assertTrue(c1.isFile)

        // A file changed since the search is not moved either.
        env.service.undoLast()
        env.find()
        val again = env.service.prepare(listOf(choice(assertNotNull(env.viewOf(c1)), c2)))
        val c2Time = c2.lastModified()
        c2.writeBytes(ByteArray(7000) { 9 })
        c2.setLastModified(c2Time)
        val second = env.service.remove(again.token)
        assertEquals(0, second.moved)
        assertEquals(listOf(DuplicateService.NOT_MOVED), second.blocked.map { it.reason })
        assertTrue(c2.isFile)
    }

    // ---------------------------------------------------------------- the Holding area after 30 days

    @Test
    fun `after 30 days a held file goes to the recycle bin, only while its kept copy is still there`() = Env("expiry").use { env ->
        val x1 = env.bytes(File(env.docs, "x1.bin"), 1)
        val x2 = env.bytes(File(env.docs, "x2.bin"), 1)
        val y1 = env.bytes(File(env.docs, "y1.bin"), 2, size = 6000)
        val y2 = env.bytes(File(env.docs, "y2.bin"), 2, size = 6000)
        env.find()
        val summary = env.service.prepare(listOf(choice(assertNotNull(env.viewOf(x1)), x2), choice(assertNotNull(env.viewOf(y1)), y2)))
        assertEquals(2, env.service.remove(summary.token).moved)
        // A file put there with no kept copy noted (an older build's entry): never recycled.
        val loose = env.bytes(File(env.docs, "loose.bin"), 3, size = 800)
        assertNotNull(env.holding.put(loose, "undo", "test"))

        env.daysLater(29)
        assertEquals(0, env.service.emptyHolding().recycled, "not before 30 days")
        assertEquals(0, env.service.counts().heldExpired)
        assertEquals(3, env.held().size)

        env.daysLater(31)
        assertEquals(3, env.service.counts().heldExpired)
        // The owner deleted the kept copy of one pair meanwhile: its held copy is now the last one.
        assertTrue(y1.delete())
        env.binWorks = false
        val refused = env.service.emptyHolding()
        assertEquals(0, refused.recycled)
        assertEquals(1, refused.keptNoRecycleBin, "no Recycle Bin: the file stays in the Holding area")
        assertEquals(2, refused.keptNoOtherCopy)
        assertEquals(3, env.held().size)

        env.binWorks = true
        val emptied = env.service.emptyHolding()
        assertEquals(1, emptied.recycled)
        assertEquals(5000L, emptied.bytes)
        assertEquals(2, emptied.keptNoOtherCopy)
        assertEquals(listOf("x2.bin"), env.recycled)
        assertEquals(setOf("y2.bin", "loose.bin"), env.held().map { it.name }.toSet(), "the last copy is never handed over")
        assertTrue(x1.isFile)
        // What is left can still be put back.
        val entry = env.service.held().first { File(it.original).name == "y2.bin" }
        assertTrue(env.service.restoreHeld(entry.id))
        assertTrue(y2.isFile)
    }

    // ---------------------------------------------------------------- the cache, links, wiring

    @Test
    fun `fingerprints are kept, so an unchanged file is not read again, and the cache holds no names`() = Env("cache").use { env ->
        val paper = DuplicateSamples.paper(11)
        val one = File(env.docs, "holiday-plan.txt").apply { writeText(DuplicateSamples.text(paper)) }
        File(env.docs, "holiday-plan-copy.txt").writeText(DuplicateSamples.text(DuplicateSamples.edited(paper, 1)))
        DuplicateSamples.write(DuplicateSamples.picture(4, 640, 480), File(env.docs, "beach-photo.png"), "png")
        env.find()
        assertEquals(2, env.textsRead.get())
        assertEquals(3, env.service.cachedFiles())
        env.find()
        assertEquals(2, env.textsRead.get(), "nothing is read a second time")
        one.writeText(DuplicateSamples.text(DuplicateSamples.edited(paper, 2)))
        env.find()
        assertEquals(3, env.textsRead.get(), "only the changed file is read again")
        env.service.close()
        val onDisk = File(env.app, "duplicates").listFiles()!!.filter { it.name.startsWith("prints") }
        assertTrue(onDisk.any { it.name == "prints.db" && it.length() > 0 })
        val seen = onDisk.joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) }
        for (word in listOf("holiday", "beach", "docs", env.root.name, "garden", "lantern")) {
            assertFalse(seen.contains(word, ignoreCase = true), "the cache must hold no name and no text: $word")
        }
    }

    /** A folder link as Windows makes it (a junction). False where links cannot be made: the test then ends. */
    private fun junction(link: File, target: File): Boolean = runCatching {
        ProcessBuilder("cmd", "/c", "mklink", "/J", link.path, target.path).redirectErrorStream(true).start().waitFor() == 0
    }.getOrDefault(false) && link.isDirectory

    @Test
    fun `a link out of the chosen folders is not followed`() = Env("links").use { env ->
        val outside = File(env.root, "Outside").apply { mkdirs() }
        env.bytes(File(outside, "elsewhere.bin"), 1)
        val inside = env.bytes(File(env.docs, "here.bin"), 1)
        val link = File(env.docs, "shortcut-folder")
        if (!junction(link, outside)) return@use
        try {
            env.find()
            assertEquals(1, env.service.counts().files, "only the file that is really in the chosen folder")
            assertNull(env.viewOf(inside))
        } finally {
            // Take the link away first, so clearing the test folder never walks through it.
            Files.delete(link.toPath())
        }
    }

    @Test
    fun `a protected folder chosen through a link still protects its files`() = Env("guard-link").use { env ->
        val vault = File(env.root, "Vault").apply { mkdirs() }
        val link = File(env.root, "vault-link")
        if (!junction(link, vault)) return@use
        try {
            // Scanned by its real place, protected by the link's name.
            assertNull(env.folders.addScanFolder(vault))
            assertNull(env.folders.addProtectedFolder(link))
            val deed = env.bytes(File(vault, "deed.bin"), 5, size = 9000)
            val copy = env.bytes(File(env.docs, "deed-copy.bin"), 5, size = 9000)
            env.find()
            val view = assertNotNull(env.viewOf(copy))
            val row = view.rows.first { it.item.path == deed.path }
            assertTrue(row.protected)
            assertFalse(row.ticked)
            assertEquals(listOf(DuplicateService.PROTECTED), env.service.prepare(listOf(choice(view, deed))).refused.map { it.reason })
            assertTrue(deed.isFile)
        } finally {
            Files.delete(link.toPath())
        }
    }

    @Test
    fun `the sorting service hands out a finder that knows its folders`() {
        val root = Files.createTempDirectory("fv-dup-wired").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val holdingDir = File(root, "Holding")
        val sorting = SortService(
            File(root, "app"), KeyRing(ringFile) { TestKeys.box(it, keys) }, TestKeys.box(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { holdingDir },
        )
        try {
            val docs = File(root, "docs").apply { mkdirs() }
            val dest = File(root, "Sorted").apply { mkdirs() }
            assertEquals(DuplicateService.NO_FOLDER, sorting.duplicates.start(), "no folder is assumed")
            assertNull(sorting.settings.addScanFolder(docs))
            assertNull(sorting.settings.setDestination(dest))
            val text = DuplicateSamples.text(DuplicateSamples.paper(12))
            val original = File(docs, "paper.txt").apply { writeText(text) }
            val copy = File(dest, "Other/2025/paper.txt").apply { parentFile.mkdirs(); writeText(text) }
            assertEquals(DuplicateService.Phase.DONE, sorting.duplicates.find())
            val view = sorting.duplicates.groups().single()
            assertEquals(copy.path, view.rows[0].item.path, "the sorted copy is the one to keep")
            assertEquals(listOf(original.path), view.rows.filter { it.ticked }.map { it.item.path })
            val summary = sorting.duplicates.prepare(listOf(ticked(view)))
            assertEquals(1, sorting.duplicates.remove(summary.token).moved)
            assertEquals(1, sorting.holding.held().count { it.reason == DuplicateService.REASON && it.twin == copy.absolutePath })
        } finally {
            sorting.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }
}
