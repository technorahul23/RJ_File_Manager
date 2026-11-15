package familyvault.core

import org.json.JSONObject
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The reading job (Prompt 3): resumable per page, never frozen, password PDFs, books and long
 * documents, unchanged files not read again. Synthetic PDFs with a text layer only, so no text
 * recognition is needed here (the engine fails the test if it is asked).
 */
class ReadJobTest {

    private object NoOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = error("text recognition was not expected here")
    }

    private lateinit var root: File
    private lateinit var docs: File
    private val reader = DocumentReader(Ocr(NoOcr))

    @BeforeEach
    fun setUp() {
        root = Files.createTempDirectory("fv-readjob").toFile()
        docs = File(root, "docs").apply { mkdirs() }
    }

    @AfterEach
    fun tearDown() {
        root.deleteRecursively()
    }

    private fun pdf(name: String, pages: Int, password: String? = null, lines: List<String> = ReadSamples.LINES): File =
        File(docs, name).also { f -> ReadSamples.textPdf(f, pages, password) { page -> listOf("Page ${page + 1}") + lines } }

    private fun sha(file: File): String = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") { "%02x".format(it) }

    @Test
    fun `a password PDF waits, then opens with the saved password and the original is never changed`() {
        TestVault("reader-pw").use { vault ->
            val locked = pdf("statement.pdf", 3, ReadSamples.PASSWORD)
            val before = sha(locked)
            val unlock = StoredUnlock(vault.passwords, vault.copies)
            val job = ReadJob(File(root, "job"), reader, unlock = unlock)

            assertEquals(1, job.plan(listOf(locked)))
            assertTrue(job.run())
            val first = job.records().getValue(locked.path)
            assertEquals(ReadStatus.LOCKED, first.status)
            assertEquals(ReadTally.NEEDS_PASSWORD, first.tally.unlock)
            assertEquals(1, job.filesToCheck().size, "listed in Check these")

            assertEquals(0, job.plan(listOf(locked)), "unchanged and no new password: not tried again")
            assertTrue(vault.passwords.add("Sample Bank", ReadSamples.PASSWORD, locked))
            assertEquals(1, job.plan(listOf(locked)), "a password was added: locked files are tried again")
            assertTrue(job.run())
            val second = job.records().getValue(locked.path)
            assertEquals(ReadStatus.READ, second.status)
            assertEquals(3, second.tally.unitsRead)
            assertEquals(ReadTally.ENTERED, second.tally.unlock)
            assertTrue(second.tally.copySaved, "the unlocked copy is saved, sealed")
            assertEquals(before, sha(locked), "the original file is never changed")

            // A later file from the same issuer opens with the saved password, without asking.
            val next = pdf("statement-may.pdf", 2, ReadSamples.PASSWORD)
            assertEquals(1, job.plan(listOf(locked, next)))
            assertTrue(job.run())
            val reused = job.records().getValue(next.path)
            assertEquals(ReadStatus.READ, reused.status)
            assertEquals(ReadTally.REUSED, reused.tally.unlock)
        }
    }

    @Test
    fun `a book stops after 4 pages and Read fully reads the rest once`() {
        val bookLines = listOf("Chapter one of the sample story", "Contents preface and index", "ISBN 000-0-00-000000-0 first edition") +
            List(4) { "The quiet river ran past the old stone mill every morning in spring" }
        val book = pdf("book.pdf", 12, lines = bookLines)
        val pages = CopyOnWriteArrayList<Int>()
        val job = ReadJob(File(root, "job"), reader, onText = { _, _, unit, _ -> pages += unit })
        job.plan(listOf(book))
        assertTrue(job.run())
        val skipped = job.records().getValue(book.path)
        assertEquals(ReadStatus.SKIPPED_BOOK, skipped.status)
        assertEquals(4, skipped.tally.unitsRead)
        assertEquals(12, skipped.tally.units)
        assertTrue(skipped.status.canReadFully)

        job.readFully(book.path)
        assertEquals(1, job.plan(listOf(book)))
        assertEquals(8L, job.progress()!!.pagesTotal, "only the pages still to read count")
        assertTrue(job.run())
        val full = job.records().getValue(book.path)
        assertEquals(ReadStatus.READ, full.status)
        assertEquals(12, full.tally.unitsRead)
        assertEquals((0..11).toList(), pages.sorted(), "every page was read exactly once")
        assertEquals(8L, job.progress()!!.pagesDone)
    }

    @Test
    fun `a long document asks first and Skip as not needed takes it off the list`() {
        val long = pdf("long.pdf", 101)
        val job = ReadJob(File(root, "job"), reader)
        job.plan(listOf(long))
        assertTrue(job.run())
        assertEquals(ReadStatus.ASK_LONG, job.records().getValue(long.path).status)
        assertEquals(1, job.filesToCheck().size)
        job.skipNotNeeded(long.path)
        assertEquals(ReadStatus.NOT_NEEDED, job.records().getValue(long.path).status)
        assertEquals(0, job.filesToCheck().size)
        assertEquals(1, job.summary().getValue(DocType.PDF).notNeeded)
    }

    @Test
    fun `reading stops at a page and carries on from there without reading a page twice`() {
        val doc = pdf("thirty.pdf", 30)
        val units = CopyOnWriteArrayList<Int>()
        val job = ReadJob(File(root, "job"), reader, books = { null }, onText = { _, _, unit, _ -> units += unit })
        job.plan(listOf(doc))
        assertFalse(job.run(isStopped = { units.size >= 5 }), "stopped part-way: not done")
        assertTrue(units.size in 5..29)
        assertNull(job.records()[doc.path], "a half-read file has no outcome and is never marked done")
        val reached = units.size
        assertFalse(job.progress()!!.isDone)

        // A new job object, as after closing and opening the app: it finds its place in the files.
        val again = ReadJob(File(root, "job"), reader, books = { null }, onText = { _, _, unit, _ -> units += unit })
        assertTrue(again.run())
        val record = again.records().getValue(doc.path)
        assertEquals(ReadStatus.READ, record.status)
        assertEquals(30, record.tally.unitsRead)
        assertEquals((0..29).toList(), units.toList(), "carried on at page ${reached + 1}; no page read twice")
        assertEquals(30L, again.progress()!!.pagesDone)
        assertTrue(File(root, "job/parts").list()!!.isEmpty(), "the checkpoint is removed when the file is finished")
    }

    @Test
    fun `never frozen - a document started 3 times at the same page without reading one is stopped as too slow`() {
        val doc = pdf("stubborn.pdf", 5)
        val fine = pdf("fine.pdf", 2)
        val job = ReadJob(File(root, "job"), reader, workers = 1)
        job.plan(listOf(doc, fine))
        // As if the app had died three times while opening this document at page 3.
        val digest = MessageDigest.getInstance("SHA-256").digest(doc.path.toByteArray(Charsets.UTF_8))
        val part = File(root, "job/parts/" + digest.take(16).joinToString("") { "%02x".format(it) } + ".json")
        part.parentFile.mkdirs()
        part.writeText(
            JSONObject().put("key", "${doc.length()}:${doc.lastModified()}").put("unit", 2)
                .put("tally", ReadTally().apply { units = 5; unitsRead = 2; textPages = 2 }.toJson())
                .put("startUnit", 2).put("starts", 3).put("tryUnit", 2).put("tries", 1).put("baseUnits", 0).toString()
        )
        assertTrue(job.run())
        val stopped = job.records().getValue(doc.path)
        assertEquals(ReadStatus.TOO_SLOW, stopped.status)
        assertEquals(2, stopped.tally.unitsRead, "the pages read before are kept")
        assertEquals(ReadStatus.READ, job.records().getValue(fine.path).status, "the next document goes on")
        assertTrue(stopped.status.toCheck && stopped.status.canReadFully)
    }

    @Test
    fun `a page that stopped the app twice is skipped and the file is only partly read`() {
        val doc = pdf("crash.pdf", 4)
        val job = ReadJob(File(root, "job"), reader, books = { null })
        job.plan(listOf(doc))
        val digest = MessageDigest.getInstance("SHA-256").digest(doc.path.toByteArray(Charsets.UTF_8))
        val part = File(root, "job/parts/" + digest.take(16).joinToString("") { "%02x".format(it) } + ".json")
        part.parentFile.mkdirs()
        part.writeText(
            JSONObject().put("key", "${doc.length()}:${doc.lastModified()}").put("unit", 1)
                .put("tally", ReadTally().apply { units = 4; unitsRead = 1; textPages = 1 }.toJson())
                .put("startUnit", 1).put("starts", 2).put("tryUnit", 1).put("tries", 2).put("baseUnits", 0).toString()
        )
        assertTrue(job.run())
        val record = job.records().getValue(doc.path)
        assertEquals(ReadStatus.PARTLY, record.status, "never marked done")
        assertEquals(3, record.tally.unitsRead)
        assertEquals(1, record.tally.failedUnits)
    }

    @Test
    fun `shortest files first, unchanged files are not read again, a changed file is`() {
        val long = pdf("c-long.pdf", 9)
        val short = pdf("a-short.pdf", 1)
        val middle = pdf("b-middle.pdf", 4)
        val order = CopyOnWriteArrayList<String>()
        val job = ReadJob(File(root, "job"), reader, workers = 1, onFinished = { record, _ -> order += File(record.path).name })
        assertEquals(3, job.plan(listOf(long, short, middle)))
        assertTrue(job.run())
        assertEquals(listOf("a-short.pdf", "b-middle.pdf", "c-long.pdf"), order.toList())
        assertEquals(14L, job.progress()!!.pagesTotal)

        assertEquals(0, job.plan(listOf(long, short, middle)))
        assertEquals(3, job.progress()!!.alreadyRead)
        assertTrue(job.progress()!!.isDone)

        ReadSamples.textPdf(short, 2) { ReadSamples.LINES }
        assertEquals(1, job.plan(listOf(long, short, middle)), "only the changed file")
        assertTrue(job.run())
        assertEquals(2, job.records().getValue(short.path).tally.units)
        assertEquals(3, job.statusCounts()[ReadStatus.READ])
    }

    @Test
    fun `a finished document hands on its whole text, and a file deleted meanwhile is marked gone`() {
        val doc = pdf("text.pdf", 2)
        val gone = pdf("gone.pdf", 1)
        val texts = ConcurrentHashMap<String, String?>()
        val job = ReadJob(File(root, "job"), reader, onFinished = { record, text -> texts[File(record.path).name] = text ?: "" })
        job.plan(listOf(doc, gone))
        assertTrue(gone.delete())
        assertTrue(job.run())
        assertTrue(texts.getValue("text.pdf")!!.contains("kestrel"))
        assertEquals(ReadStatus.GONE, job.records().getValue(gone.path).status)
        assertEquals(0, job.filesToCheck().size, "a deleted file is not listed to check")
        // Outcomes hold counts and the path only: never the text.
        assertFalse(File(root, "job/reads.jsonl").readText().contains("kestrel"))
        assertFalse(File(root, "job").walkTopDown().filter { it.isFile }.any { it.readText().contains("marigold") })
    }

    @Test
    fun `the watchdog's restart gives up the old run and carries on from the checkpoints`() {
        val files = (1..6).map { pdf("doc$it.pdf", 3) }
        val board = JobBoard()
        val job = ReadJob(File(root, "job"), reader, board, workers = 2)
        job.plan(files)
        val watchdog = Watchdog(board)
        watchdog.register(Job.READING) { job.restart() }
        // The board says "reading, not moved for 3 minutes": the watchdog starts it again.
        board.start(Job.READING, now = System.currentTimeMillis() - 3 * 60_000L)
        assertEquals(listOf(Job.READING), watchdog.check())
        assertEquals(1, board.restarts)
        val deadline = System.currentTimeMillis() + 60_000
        while (job.progress()?.isDone != true && System.currentTimeMillis() < deadline) Thread.sleep(50)
        assertTrue(job.progress()!!.isDone, "the restarted job finished")
        assertEquals(6, job.statusCounts()[ReadStatus.READ])
        assertEquals(emptyList(), watchdog.check(), "a finished job is left alone")
    }
}
