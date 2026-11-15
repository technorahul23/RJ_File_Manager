package familyvault.core

import org.junit.jupiter.api.Test
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicInteger
import javax.imageio.ImageIO
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The reader's smaller parts (Prompt 3): the lane, the stuck guard, the job board and watchdog, types, the filter, the OCR rule. */
class ReaderPartsTest {

    /** A recogniser that answers from a table, so the rules can be tested without Tesseract. */
    private class FakeEngine(private val answer: (String) -> OcrText) : OcrEngine {
        val calls = mutableListOf<String>()
        override fun read(image: BufferedImage, language: String): OcrText {
            synchronized(calls) { calls += language }
            return answer(language)
        }
    }

    private fun words(n: Int, word: String = "word") = (1..n).joinToString(" ") { "$word$it" }
    private val blank = BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB)

    // ---------------------------------------------------------------- English, then Hindi

    @Test
    fun `Hindi runs only when English finds fewer than 20 words or Devanagari shows up, and the better read is kept`() {
        val enough = FakeEngine { OcrText.of(words(25)) }
        val a = Ocr(enough).englishThenHindi(blank, 20)
        assertEquals(listOf(Ocr.ENGLISH), enough.calls, "enough English words: Hindi is skipped")
        assertFalse(a.hindiRan)

        val few = FakeEngine { lang -> if (lang == Ocr.ENGLISH) OcrText.of(words(5)) else OcrText.of(words(30, "शब्द")) }
        val b = Ocr(few).englishThenHindi(blank, 20)
        assertEquals(listOf(Ocr.ENGLISH, Ocr.HINDI), few.calls)
        assertTrue(b.hindi && b.hindiRan)
        assertEquals(30, b.words)

        val hinted = FakeEngine { lang -> if (lang == Ocr.ENGLISH) OcrText.of(words(40)) else OcrText.of(words(12, "शब्द")) }
        val c = Ocr(hinted).englishThenHindi(blank, 20, hint = "खाता")
        assertEquals(2, hinted.calls.size, "Devanagari in the page's own text: Hindi is tried")
        assertFalse(c.hindi, "English read more words, so it is kept")
        assertTrue(c.hindiRan)

        // Many scraps that the recogniser is not sure about (Hindi read as English) do not count as words.
        val scraps = FakeEngine { lang -> if (lang == Ocr.ENGLISH) OcrText(words(60), 25, trusted = false) else OcrText.of(words(22, "शब्द")) }
        val d = Ocr(scraps).englishThenHindi(blank, 20)
        assertTrue(d.hindi, "an untrusted English read does not stop the Hindi reader, and loses to a trusted one")
    }

    // ---------------------------------------------------------------- heavy lane and stuck guard

    @Test
    fun `the lane limit follows CPU cores and free memory`() {
        assertEquals(1, HeavyLane.limitFor(1, null))
        assertEquals(1, HeavyLane.limitFor(2, null))
        assertEquals(3, HeavyLane.limitFor(4, null))
        assertEquals(HeavyLane.MAX_LIMIT, HeavyLane.limitFor(64, null))
        val gb = 1024L * 1024 * 1024
        assertEquals(1, HeavyLane.limitFor(8, 1 * gb), "under 1.5 GB free: one at a time")
        assertEquals(1, HeavyLane.limitFor(8, 2 * gb))
        assertEquals(6, HeavyLane.limitFor(8, 4 * gb), "2.5 GB to share at 400 MB a step")
        assertEquals(7, HeavyLane.limitFor(8, 32 * gb), "plenty of memory: cores decide")
    }

    @Test
    fun `heavy work takes turns - never more at once than the limit`() {
        val lane = HeavyLane(2)
        val inside = AtomicInteger(0)
        val most = AtomicInteger(0)
        val threads = (1..8).map {
            thread {
                lane.run("reading") {
                    val now = inside.incrementAndGet()
                    most.accumulateAndGet(now, ::maxOf)
                    Thread.sleep(40)
                    // A step that calls another heavy step does not need a second turn.
                    lane.run("reading") { inside.get() }
                    inside.decrementAndGet()
                }
            }
        }
        threads.forEach { it.join() }
        assertEquals(2, most.get())
        assertEquals(2, lane.maxAtOnce)
        assertEquals(8, lane.runs.get())
        assertEquals(0, lane.activeNow)
        assertNull(lane.holder)
        assertNull(HeavyLane(1).let { busy ->
            val held = CountDownLatch(1)
            val release = CountDownLatch(1)
            thread { busy.run("duplicates") { held.countDown(); release.await() } }
            held.await()
            assertEquals("duplicates", busy.holder, "a waiting job can name who holds the lane")
            busy.tryRun("reading", 50) { "ran" }.also { release.countDown() }
        }, "the lane stayed busy: the job gives up and tries later")
    }

    @Test
    fun `a step over its time limit is left behind and the next one goes on, but waiting in the lane does not count`() {
        val guard = StuckGuard(null, "test-step")
        val release = CountDownLatch(1)
        val stuck = assertFailsWith<StuckGuard.Stuck> { guard.call(150) { release.await(); "late" } }
        assertEquals("next", guard.call(5_000) { "next" }, "a fresh helper thread reads the next step")
        release.countDown()
        stuck.thread.shutdown()
        assertFailsWith<IllegalStateException> { guard.call(5_000) { error("a failure inside the step comes back as it is") } }

        val lane = HeavyLane(1)
        val held = CountDownLatch(1)
        val holder = thread { lane.run("other") { held.countDown(); Thread.sleep(700) } }
        held.await()
        val waited = StuckGuard(lane, "test-wait")
        assertEquals("done", waited.call(300) { lane.run("reading") { "done" } }, "700 ms in line, a 300 ms limit: still fine")
        holder.join()
        guard.close()
        waited.close()
    }

    // ---------------------------------------------------------------- job board and watchdog

    @Test
    fun `the watchdog restarts a job that has not moved for 2 minutes, unless it is paused, waiting or inside a long step`() {
        val now = 10_000_000L
        val idle = JobState.NONE
        assertFalse(Watchdog.stalled(idle, now, paused = false), "not running")
        val board = JobBoard()
        board.start(Job.READING, now = now - 3 * 60_000L)
        assertTrue(Watchdog.stalled(board.state(Job.READING), now, paused = false))
        assertFalse(Watchdog.stalled(board.state(Job.READING), now, paused = true))
        assertFalse(Watchdog.stalled(board.state(Job.READING), now, paused = false, movedElsewhere = now - 1_000))

        board.moved(Job.READING, 3, 10, now = now - 60_000L)
        assertFalse(Watchdog.stalled(board.state(Job.READING), now, paused = false), "moved a minute ago")
        assertEquals(3, board.state(Job.READING).done)

        board.busy(Job.READING, forMs = 5 * 60_000L, now = now - 4 * 60_000L)
        assertFalse(Watchdog.stalled(board.state(Job.READING), now, paused = false), "inside a long step")
        assertTrue(Watchdog.stalled(board.state(Job.READING), now + 4 * 60_000L, paused = false), "2 minutes after that step should have ended")

        board.waiting(Job.READING, JobWait.LANE, behind = Job.DUPLICATES, now = now - 20_000L)
        val waiting = board.state(Job.READING)
        assertEquals(Job.DUPLICATES, waiting.behind, "the wait names the job holding the lane")
        assertFalse(Watchdog.stalled(waiting, now, paused = false), "waiting for a reason")
        assertTrue(board.clearStaleWaits(now + 10 * 60_000L), "a wait whose time has passed goes")
        assertNull(board.state(Job.READING).wait)

        board.finish(Job.READING, resultA = 7, resultB = 2, now = now)
        assertFalse(Watchdog.stalled(board.state(Job.READING), now + 60 * 60_000L, paused = false), "finished")
    }

    @Test
    fun `the job board keeps last moved and the last result across a restart, and error text is cleaned`() {
        val dir = Files.createTempDirectory("fv-board").toFile()
        try {
            val file = File(dir, "jobs/board.json")
            val board = JobBoard(file)
            board.start(Job.READING, now = 1_000L)
            board.moved(Job.READING, 4, 9, now = 2_000L)
            board.finish(Job.READING, resultA = 9, resultB = 1, now = 3_000L)
            board.start(Job.DUPLICATES, now = 4_000L)
            board.problem(Job.DUPLICATES, JobBoard.describe(java.io.IOException("C:\\Users\\someone\\statement 1234.pdf (ENOSPC)")))

            val reopened = JobBoard(file)
            val reading = reopened.state(Job.READING)
            assertEquals(3_000L, reading.finishedAt)
            assertEquals(9, reading.resultA)
            assertEquals(1, reading.resultB)
            assertFalse(reopened.state(Job.DUPLICATES).active, "nothing is running right after the app starts")
            assertEquals("IOException (ENOSPC)", reopened.state(Job.DUPLICATES).problem)
            assertFalse(file.readText().contains("statement"), "no file name or path in the board's file")
            assertEquals("IllegalStateException", SafeText.of(IllegalStateException("account 12345 in D:\\papers")))
        } finally {
            dir.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- types and the filter

    @Test
    fun `the type comes from the bytes and a wrong extension is marked`() {
        val dir = Files.createTempDirectory("fv-types").toFile()
        try {
            val picture = ReadSamples.textImage(listOf("Sample"), 600, 500)
            fun png(name: String) = File(dir, name).also { ImageIO.write(picture, "png", it) }
            fun text(name: String, content: String) = File(dir, name).also { it.writeText(content) }

            val asPdf = FileTypes.detect(png("picture.pdf"))
            assertEquals(DocType.PHOTO, asPdf.type)
            assertEquals("image/png", asPdf.mime)
            assertTrue(asPdf.wrongExtension)
            assertTrue(FileTypes.detect(png("picture.jpg")).wrongExtension, "a PNG named .jpg")
            assertFalse(FileTypes.detect(png("picture.png")).wrongExtension)
            assertFalse(FileTypes.detect(png("picture.xyz")).wrongExtension, "an extension the app does not know is never marked")
            assertFalse(FileTypes.detect(png("picture")).wrongExtension, "no extension")

            val csv = FileTypes.detect(text("list.csv", "a,b,c\n1,2,3\n"))
            assertEquals(DocType.CSV, csv.type)
            assertFalse(csv.wrongExtension)
            val bank = FileTypes.detect(text("bank.xls", "<html><body><table><tr><td>1</td></tr></table></body></html>"))
            assertEquals(DocType.XLS, bank.type, "a web page named .xls is read as a sheet")
            assertFalse(bank.wrongExtension)
            val note = FileTypes.detect(text("note.docx", "just some plain words in a text file"))
            assertEquals(DocType.TXT, note.type)
            assertTrue(note.wrongExtension)

            val junk = File(dir, "junk.pdf").also { it.writeBytes(ByteArray(2048) { (it * 31 + 7).toByte() }) }
            val unknown = FileTypes.detect(junk)
            assertEquals(DocType.OTHER, unknown.type)
            assertFalse(unknown.wrongExtension, "content the app cannot tell is not called a wrong extension")
            assertEquals(DocType.OTHER, FileTypes.detect(File(dir, "missing.pdf")).type)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `the filter drops stickers, GIFs, tiny pictures and photos without text, and keeps documents`() {
        val dir = Files.createTempDirectory("fv-filter").toFile()
        try {
            val engine = FakeEngine { OcrText.of(words(30)) }
            val filter = RelevanceFilter(Ocr(engine))
            // Noise, so the PNG is well over 30 KB.
            fun noisy(width: Int, height: Int) = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).also { img ->
                val random = java.util.Random(7)
                for (y in 0 until height) for (x in 0 until width) img.setRGB(x, y, random.nextInt(0xFFFFFF))
            }
            fun save(image: BufferedImage, path: String, format: String = "png") =
                File(dir, path).also { it.parentFile.mkdirs(); ImageIO.write(image, format, it) }

            val page = save(noisy(700, 500), "Camera/page.png")
            assertEquals(RelevanceFilter.Reason.HAS_TEXT, filter.classify(page).reason)
            assertEquals(RelevanceFilter.Reason.STICKER, filter.classify(save(noisy(700, 500), "WhatsApp Stickers/s.png")).reason)
            val gif = BufferedImage(600, 500, BufferedImage.TYPE_INT_RGB).also { g -> g.createGraphics().apply { color = Color.WHITE; fillRect(0, 0, 600, 500); dispose() } }
            assertEquals(RelevanceFilter.Reason.GIF, filter.classify(save(gif, "Camera/moving.gif", "gif")).reason)
            assertEquals(RelevanceFilter.Reason.TOO_SMALL_BYTES, filter.classify(save(gif, "Camera/plain.png")).reason)
            assertEquals(RelevanceFilter.Reason.TOO_SMALL_PIXELS, filter.classify(save(noisy(900, 300), "Camera/strip.png")).reason)
            val sent = filter.classify(save(noisy(700, 500), "WhatsApp Images/Sent/copy.png"))
            assertTrue(sent.kept && sent.possibleDuplicate, "a photo in a Sent folder is a possible duplicate")

            val before = engine.calls.size
            val pdf = File(dir, "doc.pdf").also { ReadSamples.textPdf(it, 1) { ReadSamples.LINES } }
            assertEquals(RelevanceFilter.Reason.PDF, filter.classify(pdf).reason)
            val csv = File(dir, "list.csv").also { it.writeText("a,b\n1,2\n") }
            assertEquals(RelevanceFilter.Reason.SHEET, filter.classify(csv).reason)
            val note = File(dir, "note.txt").also { it.writeText("some plain words") }
            assertEquals(RelevanceFilter.Reason.DOCUMENT, filter.classify(note).reason)
            assertEquals(before, engine.calls.size, "documents are kept without text recognition")

            // Fewer than 15 words in every direction: a photo, not a document.
            val quiet = FakeEngine { OcrText.of(words(3)) }
            val photo = RelevanceFilter(Ocr(quiet)).classify(page)
            assertEquals(RelevanceFilter.Reason.NO_TEXT, photo.reason)
            assertFalse(photo.kept)
            assertEquals(5, quiet.calls.size, "upright in English and Hindi, then three more directions in English")
        } finally {
            dir.deleteRecursively()
        }
    }
}
