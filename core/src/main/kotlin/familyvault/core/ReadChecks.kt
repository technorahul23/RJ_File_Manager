package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap

/**
 * Diagnostics checks for the reader (Settings › Diagnostics): made-up files of every type
 * ([ReadSamples]) are written to a temporary folder, read by the real reading job with the
 * real text recognition, and removed again. The lines show counts per type and per status.
 * Counts only: never a name, a path or text (rule 5).
 */
object ReadChecks {

    /** What one reading of the samples gave. */
    class Run(
        val samples: List<ReadSamples.Sample>,
        /** By sample name. */
        val records: Map<String, ReadRecord>,
        /** Names of the samples that came out as they must. */
        val matched: Set<String>,
        val languages: Int,
        val laneLimit: Int,
        val laneMost: Int
    ) {
        fun group(group: ReadSamples.Group): Pair<Long, Long> {
            val all = samples.filter { it.group == group }
            return all.count { it.name in matched }.toLong() to all.size.toLong()
        }

        fun status(status: ReadStatus): Pair<Long, Long> =
            records.values.count { it.status == status }.toLong() to samples.count { it.status == status }.toLong()
    }

    /** Writes the samples, reads them all and cleans up. [tessdata]: where the recognition data is unpacked. */
    fun run(tessdata: File): Run {
        val root = Files.createTempDirectory("fv-diag-read").toFile()
        val lane = HeavyLane(HeavyLane.defaultLimit().coerceAtMost(4))
        val ocr = Ocr(TessEngine(OcrData.ensure(tessdata)), lane)
        try {
            val docs = File(root, "docs")
            val samples = ReadSamples.writeAll(docs)
            val texts = ConcurrentHashMap<String, StringBuffer>()
            val job = ReadJob(
                File(root, "job"), DocumentReader(ocr),
                onText = { path, _, _, text -> texts.getOrPut(path) { StringBuffer() }.append(text).append('\n') }
            )
            job.plan(samples.map { File(docs, it.name) })
            job.run()
            val records = job.records()
            val byName = samples.mapNotNull { s -> records[File(docs, s.name).path]?.let { s.name to it } }.toMap()
            val matched = samples.filter { s ->
                s.matches(byName[s.name], texts[File(docs, s.name).path]?.toString().orEmpty())
            }.map { it.name }.toSet()
            return Run(samples, byName, matched, ocr.languagesUsed, lane.limit, lane.maxAtOnce)
        } finally {
            ocr.close()
            root.deleteRecursively()
        }
    }

    /** The reader's Diagnostics lines. The samples are read once for all of them, when the first line runs. */
    fun all(tessdata: File): List<SelfTest> {
        val run: Run? by lazy { runCatching { run(tessdata) }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Long, Long>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count, expected)
        }
        return listOf(
            // Per type: samples read as they must be, of the samples of that type.
            line("readPdf") { it.group(ReadSamples.Group.PDF) },
            line("readPhoto") { it.group(ReadSamples.Group.PHOTO) },
            line("readWord") { it.group(ReadSamples.Group.WORD) },
            line("readSlides") { it.group(ReadSamples.Group.SLIDES) },
            line("readSheets") { it.group(ReadSamples.Group.SHEET) },
            line("readText") { it.group(ReadSamples.Group.TEXT) },
            line("readMail") { it.group(ReadSamples.Group.MAIL) },
            line("readZip") { it.group(ReadSamples.Group.ZIP) },
            line("readOther") { it.group(ReadSamples.Group.OTHER) },
            // Per status.
            line("readStatusRead") { it.status(ReadStatus.READ) },
            line("readStatusPassword") { it.status(ReadStatus.LOCKED) },
            line("readStatusBook") { it.status(ReadStatus.SKIPPED_BOOK) },
            line("readStatusAskLong") { it.status(ReadStatus.ASK_LONG) },
            line("readStatusUnreadable") { it.status(ReadStatus.UNREADABLE) },
            line("readWrongExtension") { r ->
                r.records.values.count { it.tally.wrongExtension }.toLong() to r.samples.count { it.wrongExtension }.toLong()
            },
            // Text recognition: samples that had to be read as pictures and were; languages that worked.
            line("readRecognised") { r ->
                val wanted = r.samples.filter { it.recognised }
                wanted.count { (r.records[it.name]?.tally?.ocrPages ?: 0) >= 1 }.toLong() to wanted.size.toLong()
            },
            line("readLanguages") { r -> r.languages.toLong() to 2L },
            // The heavy lane never let in more than its limit, and no page was left stuck.
            selfTest("readLane") {
                val r = run ?: return@selfTest SelfTestResult("readLane", false, 0)
                SelfTestResult("readLane", r.laneMost in 1..r.laneLimit, r.laneMost.toLong())
            },
            selfTest("readStuckPages") {
                val alive = StuckPages.alive().toLong()
                SelfTestResult("readStuckPages", run != null && alive == 0L, alive, 0)
            },
        )
    }
}
