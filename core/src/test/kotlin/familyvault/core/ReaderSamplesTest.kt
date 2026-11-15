package familyvault.core

import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeAll
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.DynamicTest.dynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Prompt 3 "done when": every file type in the spec's list is read. The files are made up by
 * [ReadSamples] in a temporary folder (rule 2) and read by the real reading job with real text
 * recognition, several at a time.
 */
class ReaderSamplesTest {

    companion object {
        private lateinit var root: File
        private lateinit var docs: File
        private lateinit var samples: List<ReadSamples.Sample>
        private lateinit var job: ReadJob
        private lateinit var lane: HeavyLane
        private val board = JobBoard()
        private val texts = ConcurrentHashMap<String, StringBuffer>()

        @BeforeAll
        @JvmStatic
        fun readEverything() {
            root = Files.createTempDirectory("fv-reader").toFile()
            docs = File(root, "docs")
            samples = ReadSamples.writeAll(docs)
            lane = HeavyLane(3)
            val reader = DocumentReader(Ocr(TessEngine(OcrData.ensure(File(root, "tessdata"))), lane))
            job = ReadJob(
                File(root, "job"), reader, board,
                onText = { path, _, _, text -> texts.getOrPut(path) { StringBuffer() }.append(text).append('\n') }
            )
            assertEquals(samples.size, job.plan(samples.map { File(docs, it.name) }))
            assertTrue(job.run(), "the round finishes")
        }

        @AfterAll
        @JvmStatic
        fun cleanUp() {
            root.deleteRecursively()
        }

        /** Counts only, for a failing test's message. */
        fun describe(r: ReadRecord?): String = if (r == null) "no record" else
            "${r.status} ${r.type} units=${r.tally.units} read=${r.tally.unitsRead} failed=${r.tally.failedUnits} " +
                "ocr=${r.tally.ocrPages} words=${r.tally.words} turned=${r.tally.turned} wrongExt=${r.tally.wrongExtension} " +
                "detected=${r.tally.detected} format=${r.tally.format}"
    }

    private fun record(name: String): ReadRecord = job.records().getValue(File(docs, name).path)

    @TestFactory
    fun `every sample comes out as expected`(): List<DynamicTest> = samples.map { sample ->
        dynamicTest(sample.name) {
            val path = File(docs, sample.name).path
            val r = job.records()[path]
            assertTrue(sample.matches(r, texts[path]?.toString().orEmpty()), "${sample.name}: ${describe(r)}")
        }
    }

    @Test
    fun `every type in the spec's list was read in full at least once`() {
        val read = job.records().values.filter { it.status == ReadStatus.READ }.map { it.type }.toSet()
        val wanted = DocType.entries.toSet() - DocType.OTHER
        assertEquals(emptySet(), wanted - read, "types never read in full")
    }

    @Test
    fun `a file is done only when pages read equal the page count`() {
        for (r in job.records().values) {
            assertEquals(r.status == ReadStatus.READ, r.tally.complete, describe(r))
        }
        val book = record("book.pdf")
        assertEquals(12, book.tally.units)
        assertEquals(4, book.tally.unitsRead, "a book is read for its first 4 pages only")
        val long = record("long.pdf")
        assertEquals(4, long.tally.unitsRead, "a long document waits for the owner after its first 4 pages")
        assertTrue(job.filesToCheck().any { it.path == book.path } && job.filesToCheck().any { it.path == long.path })
    }

    @Test
    fun `pictures are turned upright and their facts recorded`() {
        val exif = record("exif.jpg")
        assertEquals(0, exif.tally.turned, "the EXIF note already made it upright")
        assertEquals(300, exif.tally.dpi)
        assertTrue(exif.tally.takenAt > 0, "EXIF date")
        assertEquals(1100, exif.tally.width)
        assertEquals(1600, exif.tally.height)
        assertEquals("jpeg", exif.tally.format)
        val rotated = record("rotated.jpg")
        assertTrue(rotated.tally.turned == 90 || rotated.tally.turned == 270, describe(rotated))
        assertEquals("png", record("photo.png").tally.format)
    }

    @Test
    fun `the locked PDF needs a password and the zip is only listed`() {
        assertEquals(ReadTally.NEEDS_PASSWORD, record("locked.pdf").tally.unlock)
        val zip = record("files.zip")
        assertEquals(3L, zip.tally.rows, "entries listed")
        assertEquals(setOf("files.zip"), docs.list()!!.filter { it.startsWith("files") }.toSet(), "nothing was unpacked")
    }

    @Test
    fun `counts per type and status add up, and the job reported to the board`() {
        val summary = job.summary()
        assertEquals(samples.size, summary.values.sumOf { it.files })
        assertEquals(samples.count { it.status == ReadStatus.READ }, job.statusCounts()[ReadStatus.READ])
        assertEquals(1, job.statusCounts()[ReadStatus.LOCKED])
        assertEquals(1, job.statusCounts()[ReadStatus.SKIPPED_BOOK])
        assertEquals(1, job.statusCounts()[ReadStatus.ASK_LONG])
        assertEquals(2, job.statusCounts()[ReadStatus.UNREADABLE])
        assertEquals(1, summary.values.sumOf { it.wrongExtension })
        val state = board.state(Job.READING)
        assertTrue(!state.active && state.finishedAt > 0)
        assertEquals(samples.size, state.done)
        assertTrue(lane.maxAtOnce in 1..lane.limit, "never more heavy steps at once than the limit")
        val progress = job.progress()!!
        assertTrue(progress.isDone)
        assertEquals(progress.pagesTotal, progress.pagesDone)
    }
}
