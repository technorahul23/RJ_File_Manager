package familyvault.core

import org.apache.fontbox.ttf.TrueTypeCollection
import org.apache.fontbox.ttf.TrueTypeFont
import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.font.PDFont
import org.apache.pdfbox.pdmodel.font.PDType0Font
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.state.RenderingMode
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import org.apache.pdfbox.util.Matrix
import org.json.JSONObject
import java.awt.image.BufferedImage
import java.io.File
import java.nio.file.Files
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/** One word the recogniser read, and its box on the picture in pixels (left, top, right, bottom). */
class OcrWord(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val confidence: Float)

/**
 * "Make searchable copy" for scanned PDFs (Prompt 8, docs/SPEC.md section 11), as Acrobat or
 * OneDrive do: a **new** PDF that looks the same, with the words text recognition reads laid
 * over each scanned page as invisible text, so Windows search, a PDF reader's "Find" and copy
 * and paste work. The original is only read, never changed, and is checked by SHA-256 before
 * and after. New on the PC.
 *
 * The copies go to a folder the owner picks each time (no folder is ever assumed). A copy is
 * written under a temporary name and renamed only after it is opened again and checked; a
 * copy that fails the check is the app's own unfinished file and is removed. An existing file
 * is never written over: `name (searchable).pdf`, then `name (searchable) 2.pdf`.
 *
 * Which PDFs: those the reading job had to read with text recognition (pages with no text
 * layer). A page that already has a text layer is left as it is. A locked PDF is refused.
 *
 * Paths of the copies are kept sealed and shown on screen only (rule 5).
 */
class SearchableCopies(
    dataDir: File,
    box: (String) -> SecretBox,
    private val folders: SortSettings,
    private val reads: () -> Map<String, ReadRecord>,
    /** The recogniser's words for a picture in a language ("eng", "hin+eng"); empty when none. */
    private val words: (BufferedImage, String) -> List<OcrWord>,
    /** Folders where a copy may not go: the app's data and the Holding areas. */
    private val forbidden: (File) -> Boolean = { false },
    private val dpi: Float = DPI,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** A scanned PDF the owner may make a copy of. [copy]: the copy made earlier, if it is still there. */
    class Row(val path: String, val size: Long, val pages: Int, val scannedPages: Int, val copy: String?)

    class Made(val refused: String, val copy: File? = null, val pages: Int = 0, val words: Int = 0)

    private val store = SealedJson(File(dataDir, "searchable/made.bin"), box(KEY_ALIAS))

    /** Copies made, by original path and its size:time key. */
    private fun made(): Map<String, String> {
        val o = store.load() ?: return emptyMap()
        return o.keySet().associateWith { o.optString(it) }
    }

    private fun remember(original: File, copy: File) = synchronized(this) {
        val o = store.load() ?: return@synchronized
        store.save(o.put("${original.path}|${ReadRecord.keyOf(original)}", copy.path))
    }

    /** The scanned PDFs among what was read, still where they were and unchanged. Biggest first. */
    fun rows(): List<Row> {
        val copies = made()
        val scan = folders.scanFolders.map { File(it) }
        return reads().values.filter { r ->
            r.type == DocType.PDF && r.status == ReadStatus.READ && r.tally.ocrPages > 0 &&
                File(r.path).let { f -> f.isFile && f.length() == r.size && f.lastModified() == r.modified && scan.any { SaveJob.isInside(f, it) } }
        }.map { r ->
            val copy = copies["${r.path}|${r.size}:${r.modified}"]?.takeIf { File(it).isFile }
            Row(r.path, r.size, r.tally.units, r.tally.ocrPages, copy)
        }.sortedByDescending { it.size }
    }

    // ---------------------------------------------------------------- the job

    class Status(val running: Boolean, val done: Int, val total: Int, val pages: Int, val made: Int, val refused: Map<String, Int>, val finishedAt: Long)

    private val running = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    @Volatile var status = Status(false, 0, 0, 0, 0, emptyMap(), 0)
        private set
    val isRunning: Boolean get() = running.get()

    /** Makes copies of [paths] (from [rows]) into [folder], in the background. Empty when it started; else why not. */
    fun start(paths: List<String>, folder: File): String {
        if (!folder.isDirectory) return NOT_A_FOLDER
        if (forbidden(folder)) return FORBIDDEN_FOLDER
        val listed = rows().associateBy { it.path }
        val todo = paths.distinct().mapNotNull { listed[it] }
        if (todo.isEmpty()) return NOTHING
        if (!running.compareAndSet(false, true)) return RUNNING
        stopRequested = false
        status = Status(true, 0, todo.size, 0, 0, emptyMap(), 0)
        thread(isDaemon = true, name = "searchable-copies") {
            val refused = sortedMapOf<String, Int>()
            var pages = 0
            var madeCount = 0
            try {
                for ((n, row) in todo.withIndex()) {
                    if (stopRequested) break
                    val m = runCatching { make(File(row.path), folder) }.getOrElse { Made(FAILED) }
                    if (m.refused.isEmpty()) {
                        madeCount++
                        pages += m.pages
                    } else {
                        refused[m.refused] = (refused[m.refused] ?: 0) + 1
                    }
                    status = Status(true, n + 1, todo.size, pages, madeCount, refused.toMap(), 0)
                }
            } finally {
                status = Status(false, status.done, todo.size, pages, madeCount, refused.toMap(), now())
                running.set(false)
            }
        }
        return ""
    }

    fun stop() {
        stopRequested = true
    }

    /**
     * One copy, in this thread: [original] read, each page without a text layer drawn as a
     * picture and read, the words laid over it as invisible text, saved into [folder] as a new
     * file. The original is never written to.
     */
    fun make(original: File, folder: File): Made {
        if (!original.isFile) return Made(GONE)
        val before = sha256Of(original)
        val temp = File(folder, ".fv-${UUID.randomUUID()}.part")
        try {
            var pagesDone = 0
            var wordsDone = 0
            val pageCount: Int
            val fontFiles = mutableListOf<java.io.Closeable>()
            try {
                Loader.loadPDF(original, "", PdfScratch.memory().streamCache).use { doc ->
                    if (doc.isEncrypted) return Made(LOCKED)
                    pageCount = doc.numberOfPages
                    val font = fontFor(doc, fontFiles)
                    val renderer = PDFRenderer(doc)
                    val stripper = PDFTextStripper()
                    for (i in 0 until pageCount) {
                        if (stopRequested) return Made(STOPPED)
                        stripper.startPage = i + 1
                        stripper.endPage = i + 1
                        // A page that already has its own text is left alone.
                        if (Ocr.wordCount(stripper.getText(doc)) >= ENOUGH_WORDS) continue
                        val image = renderer.renderImageWithDPI(i, dpi, ImageType.RGB)
                        val found = bestWords(image)
                        if (found.isEmpty()) continue
                        wordsDone += overlay(doc, doc.getPage(i), found, font)
                        pagesDone++
                    }
                    if (pagesDone == 0) return Made(NO_WORDS)
                    doc.save(temp)
                }
            } finally {
                fontFiles.forEach { runCatching { it.close() } }
            }
            // Opened again: every page there, and the words found by search.
            val ok = Loader.loadPDF(temp).use { copy ->
                copy.numberOfPages == pageCount && Ocr.wordCount(PDFTextStripper().getText(copy)) >= wordsDone / 2
            }
            if (!ok || sha256Of(original) != before) {
                temp.delete()
                return Made(NOT_CHECKED)
            }
            val target = freeName(folder, original.name.substringBeforeLast('.'))
            Files.move(temp.toPath(), target.toPath())
            remember(original, target)
            return Made("", target, pagesDone, wordsDone)
        } catch (e: org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException) {
            return Made(LOCKED)
        } catch (e: Exception) {
            return Made(FAILED)
        } catch (e: OutOfMemoryError) {
            return Made(FAILED)
        } finally {
            // Only the app's own unfinished file; the original and any finished copy stay.
            if (temp.exists()) temp.delete()
        }
    }

    /** English first; Hindi too when English found few sure words or Devanagari letters (the reader's rule). */
    private fun bestWords(image: BufferedImage): List<OcrWord> {
        val english = words(image, Ocr.ENGLISH).filter { it.confidence >= MIN_CONFIDENCE }
        if (english.size >= ENOUGH_WORDS && english.none { w -> w.text.any { it in '\u0900'..'\u097F' } }) return english
        val hindi = words(image, Ocr.HINDI).filter { it.confidence >= MIN_CONFIDENCE }
        return if (hindi.size > english.size) hindi else english
    }

    /**
     * Lays [found] over [page] as invisible text (render mode "neither"), each word in its box
     * on the page as it is shown (the page's turn is taken into account). The page's own
     * drawing is kept whole and unchanged around it. Returns the words written.
     */
    private fun overlay(doc: PDDocument, page: PDPage, found: List<OcrWord>, font: PDFont): Int {
        val crop = page.cropBox
        val s = 72f / dpi
        val turn = ((page.rotation % 360) + 360) % 360
        var written = 0
        PDPageContentStream(doc, page, PDPageContentStream.AppendMode.APPEND, true, true).use { cs ->
            cs.beginText()
            cs.setRenderingMode(RenderingMode.NEITHER)
            for (w in found) {
                val text = encodable(font, w.text.trim()) ?: continue
                val height = (w.bottom - w.top) * s
                val width = (w.right - w.left) * s
                if (height <= 0f || width <= 0f) continue
                val size = height.coerceIn(1f, 500f)
                cs.setFont(font, size)
                val natural = font.getStringWidth(text) / 1000f * size
                if (natural > 0f) cs.setHorizontalScaling((100f * width / natural).coerceIn(1f, 1000f))
                // The word's start on its baseline, from the picture's pixels to the page's points.
                val l = w.left * s
                val b = w.bottom * s
                val m = when (turn) {
                    90 -> Matrix.getRotateInstance(Math.PI / 2, crop.lowerLeftX + b, crop.lowerLeftY + l)
                    180 -> Matrix.getRotateInstance(Math.PI, crop.lowerLeftX + crop.width - l, crop.lowerLeftY + b)
                    270 -> Matrix.getRotateInstance(-Math.PI / 2, crop.lowerLeftX + crop.width - b, crop.lowerLeftY + crop.height - l)
                    else -> Matrix.getTranslateInstance(crop.lowerLeftX + l, crop.lowerLeftY + crop.height - b)
                }
                cs.setTextMatrix(m)
                cs.showText(text)
                written++
            }
            cs.endText()
        }
        return written
    }

    companion object {
        const val KEY_ALIAS = "fv_searchable"
        /** Pages are drawn at this many dots per inch for reading. */
        const val DPI = 300f
        const val ENOUGH_WORDS = 20
        const val MIN_CONFIDENCE = 50f

        const val NOT_A_FOLDER = "NOT_A_FOLDER"
        const val FORBIDDEN_FOLDER = "FORBIDDEN_FOLDER"
        const val NOTHING = "NOTHING"
        const val RUNNING = "RUNNING_COPIES"
        const val GONE = "GONE"
        const val LOCKED = "LOCKED"
        const val NO_WORDS = "NO_WORDS"
        const val NOT_CHECKED = "NOT_CHECKED"
        const val STOPPED = "STOPPED"
        const val FAILED = "FAILED"

        /** `name (searchable).pdf`, or `name (searchable) 2.pdf` and on: never a file that is there. */
        fun freeName(folder: File, stem: String): File {
            val base = SaveJob.safeName("$stem (searchable)")
            var f = File(folder, "$base.pdf")
            var n = 2
            while (f.exists()) f = File(folder, "$base ${n++}.pdf")
            return f
        }

        /** [text] as [font] can write it: letters it has no shape for are left out; null when nothing is left. */
        fun encodable(font: PDFont, text: String): String? {
            if (text.isEmpty()) return null
            if (runCatching { font.encode(text) }.isSuccess) return text
            val kept = StringBuilder()
            var i = 0
            while (i < text.length) {
                val cp = text.codePointAt(i)
                val ch = String(Character.toChars(cp))
                if (runCatching { font.encode(ch) }.isSuccess) kept.append(ch)
                i += Character.charCount(cp)
            }
            return kept.toString().trim().ifEmpty { null }
        }

        /**
         * A font with English and Hindi letters from this PC's own Windows fonts (nothing is
         * downloaded): Nirmala UI, else Mangal, else Arial (English only), else the PDF's
         * built-in Helvetica (English letters only). Only the letters used are embedded.
         */
        fun fontFor(doc: PDDocument, open: MutableList<java.io.Closeable>): PDFont {
            val dir = File(System.getenv("WINDIR") ?: "C:\\Windows", "Fonts")
            fun usable(ttf: TrueTypeFont, needHindi: Boolean): Boolean = runCatching {
                val cmap = ttf.getUnicodeCmapLookup(false)
                cmap.getGlyphId('A'.code) > 0 && (!needHindi || cmap.getGlyphId('\u0915'.code) > 0)
            }.getOrDefault(false)
            for (needHindi in listOf(true, false)) {
                for (name in listOf("Nirmala.ttc", "Nirmala.ttf", "mangal.ttf", "arial.ttf")) {
                    val f = File(dir, name)
                    if (!f.isFile) continue
                    val font = runCatching {
                        if (name.endsWith(".ttc")) {
                            var picked: PDFont? = null
                            val collection = TrueTypeCollection(f)
                            collection.processAllFonts { ttf ->
                                if (picked == null && usable(ttf, needHindi)) picked = runCatching { PDType0Font.load(doc, ttf, true) }.getOrNull()
                            }
                            if (picked != null) open += collection else collection.close()
                            picked
                        } else {
                            val ttf = org.apache.fontbox.ttf.TTFParser().parse(org.apache.pdfbox.io.RandomAccessReadBufferedFile(f))
                            if (usable(ttf, needHindi)) PDType0Font.load(doc, ttf, true).also { open += ttf } else null.also { ttf.close() }
                        }
                    }.getOrNull()
                    if (font != null) return font
                }
            }
            return PDType1Font(Standard14Fonts.FontName.HELVETICA)
        }
    }
}
