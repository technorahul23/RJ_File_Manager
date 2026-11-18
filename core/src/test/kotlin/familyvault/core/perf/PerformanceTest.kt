package familyvault.core.perf

import familyvault.core.AppContext
import familyvault.core.DuplicateService
import familyvault.core.FolderScanner
import familyvault.core.KeyRing
import familyvault.core.SortSamples
import familyvault.core.SortService
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.lang.management.ManagementFactory
import java.lang.management.MemoryType
import java.nio.file.Files
import java.util.Random
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The performance test (Prompt 10). Not part of `gradlew test`: it runs on its own with
 * `gradlew :core:perfTest`, with the Java heap capped at 1.5 GB, so a run that needs more
 * memory fails.
 *
 * It makes [FILES] made-up files of mixed types (5 % of them exact copies of others), then times
 * the app's own steps on them, as the app runs them:
 * - list: the folder walk ([FolderScanner]);
 * - read and sort: "Find and sort" ([SortService.findReadSort]: find, read every page, rules,
 *   groups), with the real reader and the real text recognition;
 * - plan: the plan the Review page shows ([SortService.plan]);
 * - hash: the duplicate finder ([DuplicateService.find]: sizes, SHA-256, fingerprints).
 *
 * The report holds counts, times and memory only: no file names, no paths, no text (rule 5).
 * Everything is made up and lives in a temporary folder that is removed afterwards (rule 2).
 */
class PerformanceTest {

    private val files = System.getProperty("fv.perf.files")?.toIntOrNull() ?: FILES
    private val report = System.getProperty("fv.perf.report")?.let { File(it) }

    @Test
    fun `fifty thousand files are listed, hashed, read and planned within the memory limit`() {
        val root = Files.createTempDirectory("fv-perf").toRealPath().toFile()
        val data = File(root, "app")
        val docs = File(root, "Documents")
        val dest = File(root, "Sorted").apply { mkdirs() }
        val holding = File(root, "Holding")
        val lines = mutableListOf<String>()
        try {
            // ---- make the files
            val made = timed { Maker(docs, files).makeAll() }
            val kinds = made.value
            lines += "Files made: ${kinds.values.sum()} in ${seconds(made.ms)} (" +
                kinds.entries.joinToString(", ") { "${it.key} ${it.value}" } + ")"

            val service = SortService.forApp(AppContext(data)) { holding }
            try {
                check(service.settings.addScanFolder(docs) == null && service.settings.setDestination(dest) == null)
                SortSamples.addMembers(service)

                // ---- list
                val listed = timed { FolderScanner(setOf(data, dest, holding)).scan(docs).candidates.size }

                // ---- find, read every page, sort (phases timed as the app moves through them)
                val phases = PhaseClock { service.phase.name }
                phases.start()
                val run = timed { service.findReadSort() }
                phases.stop()
                assertEquals(SortService.Phase.DONE, run.value, service.problem)
                val progress = service.readProgress()

                // ---- plan
                val plan = timed { service.plan() }
                val counts = service.counts(plan.value)

                // ---- hash (the duplicate finder)
                val dup = timed { service.duplicates.find() }
                assertEquals(DuplicateService.Phase.DONE, dup.value, service.duplicates.problem)
                val dupCounts = service.duplicates.counts()

                val memory = Memory.peak()
                lines += ""
                lines += "| Step | Time | Count |"
                lines += "|---|---|---|"
                lines += "| List (folder walk) | ${seconds(listed.ms)} | ${listed.value} files |"
                lines += "| Find and sort, total | ${seconds(run.ms)} | ${progress?.files ?: 0} files, ${progress?.pagesDone ?: 0} pages read |"
                for ((name, ms) in phases.durations()) lines += "| · $name | ${seconds(ms)} | |"
                lines += "| Plan (Review list) | ${seconds(plan.ms)} | ${plan.value.size} rows: ${counts.ready} ready, ${counts.waiting} waiting, ${counts.notDocuments} not documents |"
                lines += "| Hash (duplicate finder) | ${seconds(dup.ms)} | ${dupCounts.files} files looked at, ${dupCounts.groups} groups (${dupCounts.exact} exact), ${dupCounts.inGroups} files in groups |"
                lines += ""
                lines += "Memory: peak Java heap used ${mb(memory.heapUsed)} of ${mb(memory.heapMax)} allowed; " +
                    "other Java memory ${mb(memory.nonHeapUsed)}; limit ${mb(LIMIT)}."
                lines += "Processors: ${Runtime.getRuntime().availableProcessors()}."

                assertEquals(files, listed.value, "every made-up file is listed")
                assertTrue(dupCounts.exact >= kinds.getValue("exact copies") / 2, "the exact copies are found")
                assertTrue(memory.heapUsed + memory.nonHeapUsed < LIMIT, "memory stays under 1.5 GB")
            } finally {
                service.close()
                KeyRing.forget(KeyRing.fileFor(AppContext(data)))
            }
        } finally {
            val text = lines.joinToString("\n")
            println("\n== Performance test (made-up files only) ==\n$text\n")
            report?.let { it.parentFile.mkdirs(); it.writeText("## Performance test ($files made-up files)\n\n$text\n") }
            root.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------------------------ timing

    private class Timed<T>(val value: T, val ms: Long)

    private fun <T> timed(block: () -> T): Timed<T> {
        val start = System.nanoTime()
        val v = block()
        return Timed(v, (System.nanoTime() - start) / 1_000_000)
    }

    /** Notes when the run moves from one step to the next. */
    private class PhaseClock(private val phase: () -> String) {
        private val seen = linkedMapOf<String, Long>()
        @Volatile private var running = true
        private val thread = Thread({
            while (running) {
                seen.putIfAbsent(phase(), System.nanoTime())
                Thread.sleep(20)
            }
        }, "perf-phases").apply { isDaemon = true }

        private var end = 0L

        fun start() = thread.start()
        fun stop() {
            running = false
            thread.join()
            end = System.nanoTime()
        }

        /** Each step and how long it took, in milliseconds. */
        fun durations(): List<Pair<String, Long>> {
            val steps = seen.entries.filter { it.key !in setOf("IDLE", "DONE") }.toList()
            return steps.mapIndexed { i, e ->
                val next = steps.getOrNull(i + 1)?.value ?: seen["DONE"] ?: end
                (NAMES[e.key] ?: e.key) to (next - e.value) / 1_000_000
            }
        }

        companion object {
            val NAMES = mapOf(
                "FINDING" to "find", "READING" to "read every page", "SORTING" to "sort by the rules",
                "ASKING_AI" to "local AI (off)", "GROUPING" to "group the rest",
            )
        }
    }

    private class Memory(val heapUsed: Long, val heapMax: Long, val nonHeapUsed: Long) {
        companion object {
            /** The highest use since the start, from Java's own counters. */
            fun peak(): Memory {
                val pools = ManagementFactory.getMemoryPoolMXBeans()
                val heap = pools.filter { it.type == MemoryType.HEAP }.sumOf { it.peakUsage?.used ?: 0L }
                val other = pools.filter { it.type == MemoryType.NON_HEAP }.sumOf { it.peakUsage?.used ?: 0L }
                return Memory(heap, Runtime.getRuntime().maxMemory(), other)
            }
        }
    }

    // ------------------------------------------------------------------------------ the files

    /**
     * Writes [count] made-up files into 50 folders. Mixed types, in about these shares:
     * text 30 %, PDF with a text layer 25 %, Word 10 %, CSV 10 %, web page 10 %, photo 10 %,
     * mail 5 %, plus [SCANS] scanned pages for the text recognition. The last 5 % are exact
     * copies of earlier files, under other names in other folders.
     */
    private class Maker(private val root: File, private val count: Int) {
        private val random = Random(20261118)
        private val samples = SortSamples.FILED
        private val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
        private val kinds = linkedMapOf<String, Int>()

        fun makeAll(): Map<String, Int> {
            val copies = count * 5 / 100
            val originals = count - copies
            val made = ArrayList<File>(originals)
            for (i in 0 until originals) {
                val dir = File(root, "Folder ${i % 50}").apply { mkdirs() }
                made += when {
                    i < SCANS -> scan(dir, i).also { add("scanned pages") }
                    else -> when (i % 20) {
                        in 0..5 -> text(dir, i).also { add("text") }
                        6, 7 -> csv(dir, i).also { add("CSV") }
                        8, 9 -> html(dir, i).also { add("web page") }
                        in 10..14 -> pdf(dir, i).also { add("PDF") }
                        15, 16 -> docx(dir, i).also { add("Word") }
                        17, 18 -> photo(dir, i).also { add("photo") }
                        else -> mail(dir, i).also { add("mail") }
                    }
                }
            }
            val copyDir = File(root, "Copies").apply { mkdirs() }
            for (c in 0 until copies) {
                val from = made[SCANS + random.nextInt(originals - SCANS)]
                Files.copy(from.toPath(), File(copyDir, "copy $c ${from.name}").toPath())
                add("exact copies")
            }
            return kinds
        }

        private fun add(kind: String) = kinds.merge(kind, 1, Int::plus)

        /**
         * A made-up document's lines, with a number of its own so no two files are the same, and
         * a date that moves on from file to file (2015 to 2025), as in a real collection of
         * statements and bills.
         */
        private fun lines(i: Int): List<String> {
            val s = samples[i % samples.size]
            val k = i / samples.size
            val date = "%02d/%02d/%d".format(1 + k % 28, 1 + (k / 28) % 12, 2015 + (k / 336) % 11)
            return s.lines.map { DATE.replace(it, date) } +
                listOf("Reference number ${100000 + i}", "Page 1 of 1. Thank you for your business with us this month.")
        }

        private fun text(dir: File, i: Int) = File(dir, "note $i.txt").apply { writeText(lines(i).joinToString("\n")) }

        private fun csv(dir: File, i: Int) = File(dir, "sheet $i.csv").apply {
            writeText("Date,Description,Amount\n" + (1..12).joinToString("\n") { "0$it/04/2025,Item ${i + it},${(i * it) % 997}.00" } + "\n" + lines(i).joinToString(" ") + "\n")
        }

        private fun html(dir: File, i: Int) = File(dir, "page $i.html").apply {
            writeText("<!doctype html><html><head><meta charset=\"utf-8\"><title>Page $i</title></head><body>" + lines(i).joinToString("") { "<p>$it</p>" } + "</body></html>")
        }

        private fun mail(dir: File, i: Int) = File(dir, "mail $i.eml").apply {
            writeText(
                "From: billing@example.invalid\r\nTo: owner@example.invalid\r\nSubject: Statement $i\r\nDate: Mon, 14 Apr 2025 10:00:00 +0530\r\n" +
                    "MIME-Version: 1.0\r\nContent-Type: text/plain; charset=utf-8\r\n\r\n" + lines(i).joinToString("\r\n") + "\r\n"
            )
        }

        private fun pdf(dir: File, i: Int) = File(dir, "statement $i.pdf").also { f ->
            PDDocument().use { doc ->
                val page = PDPage(PDRectangle.A4)
                doc.addPage(page)
                PDPageContentStream(doc, page).use { cs ->
                    cs.beginText()
                    cs.setFont(font, 11f)
                    cs.newLineAtOffset(50f, 780f)
                    for (line in lines(i)) {
                        cs.showText(line.replace(Regex("[^\\x20-\\x7E]"), " "))
                        cs.newLineAtOffset(0f, -16f)
                    }
                    cs.endText()
                }
                doc.save(f)
            }
        }

        /** A Word file written by hand: the three parts Word needs, no library. */
        private fun docx(dir: File, i: Int) = File(dir, "letter $i.docx").also { f ->
            fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
            val body = lines(i).joinToString("") { "<w:p><w:r><w:t xml:space=\"preserve\">${esc(it)}</w:t></w:r></w:p>" }
            ZipOutputStream(f.outputStream().buffered()).use { z ->
                fun put(name: String, text: String) {
                    z.putNextEntry(ZipEntry(name).apply { time = 0 })
                    z.write(text.toByteArray())
                    z.closeEntry()
                }
                put(
                    "[Content_Types].xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">" +
                        "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>" +
                        "<Default Extension=\"xml\" ContentType=\"application/xml\"/>" +
                        "<Override PartName=\"/word/document.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml\"/></Types>"
                )
                put(
                    "_rels/.rels",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?><Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">" +
                        "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"word/document.xml\"/></Relationships>"
                )
                put(
                    "word/document.xml",
                    "<?xml version=\"1.0\" encoding=\"UTF-8\"?><w:document xmlns:w=\"http://schemas.openxmlformats.org/wordprocessingml/2006/main\"><w:body>$body</w:body></w:document>"
                )
            }
        }

        /** A small made-up photo: coloured blocks, a little different in each file. */
        private fun photo(dir: File, i: Int) = File(dir, "IMG_$i.jpg").also { f ->
            val img = BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB)
            val g = img.createGraphics()
            val r = Random(i.toLong())
            for (b in 0 until 12) {
                g.color = Color(r.nextInt(256), r.nextInt(256), r.nextInt(256))
                g.fillRect(r.nextInt(300), r.nextInt(220), 20 + r.nextInt(120), 20 + r.nextInt(90))
            }
            g.dispose()
            ImageIO.write(img, "jpg", f)
        }

        /** A scanned page: a picture of printed lines, for the text recognition. */
        private fun scan(dir: File, i: Int) = File(dir, "scan $i.png").also { f ->
            val img = BufferedImage(1240, 1754, BufferedImage.TYPE_BYTE_GRAY)
            val g = img.createGraphics()
            g.color = Color.WHITE
            g.fillRect(0, 0, img.width, img.height)
            g.color = Color.BLACK
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
            g.font = Font(Font.SERIF, Font.PLAIN, 30)
            var y = 140
            repeat(3) { lines(i).forEach { line -> g.drawString(line.replace(Regex("[^\\x20-\\x7E]"), " "), 100, y); y += 46 } }
            g.dispose()
            ImageIO.write(img, "png", f)
        }
    }

    private companion object {
        const val FILES = 50_000
        const val SCANS = 20
        const val LIMIT = 1536L * 1024 * 1024
        val DATE = Regex("\\b\\d{2}/\\d{2}/20\\d{2}\\b")
        fun seconds(ms: Long) = if (ms < 10_000) "%.1f s".format(ms / 1000.0) else "${ms / 1000} s"
        fun mb(bytes: Long) = "${bytes / (1024 * 1024)} MB"
    }
}
