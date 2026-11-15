// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/PdfReader.kt at
// commit ae75b70 (docs/REUSE_MAP.md, tier C). Kept unchanged: text layer first, 20-word rule,
// garbled-layer check, the 2,400 px picture, English-then-Hindi, the book check and "ask for
// long ones", password and certificate handling, the stuck guard's rules, and every count.
// Changed: PdfBox-Android -> PDFBox 3; pages are drawn by PDFBox only (Android's PdfRenderer
// and its one-at-a-time gate are gone); Bitmap -> BufferedImage; drawing and text recognition
// run inside the heavy lane; the stuck guard's helper thread is the shared StuckGuard.
// Dropped: thumbnail (Android screen), HeavyLane.breathe (phone only).
package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.MemoryUsageSetting
import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import org.apache.pdfbox.text.PDFTextStripper
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.util.concurrent.ExecutorService

/**
 * Reads every page of a PDF (spec section 3). For each page the text layer is taken first
 * (PDFBox). A page with fewer than 20 words there, or with a garbled text layer, is drawn as
 * a picture (2,400 px on the long side) and read with offline text recognition: English
 * first, Hindi only when English finds fewer than 20 words or Devanagari shows up; the better
 * of the two is kept. A blank page counts as read, with no words.
 *
 * "Skip books": a PDF longer than the owner's limit is checked after its first pages
 * ([BookCheck]); one with fewer than 2 different document signs stops there as
 * [ReadStatus.SKIPPED_BOOK], and a long one that passes waits for the owner as [ReadStatus.ASK_LONG].
 * A document carried on part-way that was not checked under these rules has its first pages
 * read again for the check before it goes on.
 *
 * A password PDF is opened with the saved passwords, the same issuer's first; then it is
 * read like any other and its unlocked copy is saved ([PdfUnlock]). With no working password
 * it stays locked and is listed for the owner. Passwords stay in memory, never in a log.
 * Stuck guard ([StuckLimits]): each page runs on a helper thread with a time limit. A page
 * over the limit, or no page read for a long time, stops the document as
 * [ReadStatus.TOO_SLOW]; the next document goes on. The stuck page keeps the old helper
 * thread and the document's resources until it ends; they are closed after it.
 *
 * Read-only: the file is opened for reading only, and the original is never changed. One
 * reader may be used from several threads; each call has its own helper thread.
 */
class PdfReader(private val ocr: Ocr) {

    /**
     * PDFBox's scratch files, in the app's own temporary folder. Shared by every reader in the
     * app, so it is cleared once at app start ([clearScratch]), never under an open document.
     */
    private val scratch = scratchDir()

    fun read(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        var password: String? = null
        val document = try {
            load(file, "")
        } catch (e: InvalidPasswordException) {
            val unlock = control.unlock
            val opened = unlock?.let { tryPasswords(file, it) }
            if (unlock == null || opened == null) {
                tally.units = 0
                tally.unlock = if (isCertificateLocked(file)) ReadTally.CERTIFICATE else ReadTally.NEEDS_PASSWORD
                return ReadResult.Finished(ReadStatus.LOCKED)
            }
            password = opened.second
            tally.unlock = if (unlock.enteredFor(file, opened.second)) ReadTally.ENTERED else ReadTally.REUSED
            opened.first
        } catch (e: Exception) {
            tally.units = 0
            // Locked with a certificate, not a password: PDFBox refuses it before needing BouncyCastle.
            if (isCertificateLocked(file)) {
                tally.unlock = ReadTally.CERTIFICATE
                return ReadResult.Finished(ReadStatus.LOCKED)
            }
            return ReadResult.Finished(ReadStatus.DAMAGED)
        } catch (e: LinkageError) {
            // A certificate-encrypted PDF needs a library part that may be missing: not readable here.
            tally.units = 0
            tally.unlock = ReadTally.CERTIFICATE
            return ReadResult.Finished(ReadStatus.LOCKED)
        } catch (e: Throwable) {
            // Out of memory, or a PDFBox error such as a stack overflow on a damaged file: never a crash.
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        val used = password
        val doc = document
        val renderer = PageRenderer(doc)
        val guard = StuckGuard(ocr.lane, "pdf-page")
        val run = try {
            readPages(doc, renderer, guard, tally, from, control)
        } catch (e: Throwable) {
            guard.close()
            doc.close()
            throw e
        }
        val stuckThread = run.stuck
        if (stuckThread != null) {
            // A page is still running on the old helper thread: close after it, never under it.
            stuckThread.execute { runCatching { doc.close() } }
            stuckThread.shutdown()
            // Counted until it ends; it still holds its turn in the heavy lane.
            StuckPages.add(stuckThread)
            return ReadResult.Finished(ReadStatus.TOO_SLOW)
        }
        try {
            val result = run.result
            // Unlocked and finished: save the copy without its password (spec section 3).
            if (used != null && result is ReadResult.Finished && result.status != ReadStatus.DAMAGED) {
                // Counted once, when the document is finished, however many goes it took.
                control.unlock?.opened(file, used)
                tally.copySaved = control.unlock?.saveCopy(file, doc) == true
            }
            return result
        } finally {
            guard.close()
            doc.close()
        }
    }

    /** How [readPages] ended; [stuck] is the helper thread left running a stuck page, if any. */
    private class PageRun(val result: ReadResult, val stuck: ExecutorService? = null)

    /** Up to 32 MB of scratch data in memory, the rest in files: big PDFs stay light on memory. */
    private fun load(file: File, password: String): PDDocument =
        Loader.loadPDF(file, password, MemoryUsageSetting.setupMixed(SCRATCH_MEMORY).setTempDir(scratch).streamCache)

    /** The first saved password that opens [file], with the open document; null if none does. */
    private fun tryPasswords(file: File, unlock: PdfUnlock): Pair<PDDocument, String>? {
        for (candidate in unlock.passwords(file)) {
            try {
                return load(file, candidate) to candidate
            } catch (e: InvalidPasswordException) {
                // Not this one; try the next.
            } catch (e: Exception) {
                // Called from inside a catch block: nothing may escape, or the reader would stop.
            } catch (e: Throwable) {
                return null
            }
        }
        return null
    }

    /**
     * Reads one page, under the stuck guard when there is one. Throws [StuckGuard.Stuck] when
     * the page runs over the limit; the page is left on its helper thread.
     */
    private fun guardedPage(
        doc: PDDocument, stripper: PDFTextStripper, renderer: PageRenderer, guard: StuckGuard, page: Int,
        pageTally: ReadTally, control: ReadControl, stuck: StuckLimits?
    ): String {
        if (stuck == null) return readPage(doc, stripper, renderer, page, pageTally, control)
        // Too slow: the page is neither read nor failed, so "Read fully" starts again on it.
        return guard.call(stuck.pageMs) { readPage(doc, stripper, renderer, page, pageTally, control) }
    }

    /**
     * The first [count] pages' text again, for the book check of a document carried on
     * part-way. Not counted in the document's pages and not passed on as its text.
     */
    private fun sampleAgain(
        doc: PDDocument, stripper: PDFTextStripper, renderer: PageRenderer, guard: StuckGuard, count: Int,
        control: ReadControl, stuck: StuckLimits?
    ): String {
        val quiet = object : ReadControl by control {
            override val text: ((Int, String) -> Unit)? get() = null
        }
        val sample = StringBuilder()
        for (page in 0 until count) {
            try {
                sample.append(guardedPage(doc, stripper, renderer, guard, page, ReadTally(), quiet, stuck)).append('\n')
            } catch (e: StuckGuard.Stuck) {
                throw e
            } catch (e: Throwable) {
                // A page that fails here is checked without; reading it later counts it as failed.
            }
        }
        return sample.toString()
    }

    /**
     * The book check's answer for the first pages' text: null reads on, else how the document
     * stops. A long document that passes waits for the owner's answer.
     */
    private fun bookStop(sample: CharSequence, pages: Int, limits: BookCheck.Limits, tally: ReadTally): ReadStatus? {
        // Fewer than 2 different document signs: stop here, listed to check with "Read fully".
        if (BookCheck.verdict(sample) != BookCheck.Verdict.DOCUMENT) return ReadStatus.SKIPPED_BOOK
        tally.bookChecked = true
        // A document, but a long one: ask the owner before reading every page. The next document goes on.
        return if (pages > limits.askAbove) ReadStatus.ASK_LONG else null
    }

    /** Reads the pages from [from] on. A stuck page ends it as too slow, leaving its thread behind. */
    private fun readPages(
        doc: PDDocument, renderer: PageRenderer, guard: StuckGuard, tally: ReadTally, from: Int, control: ReadControl
    ): PageRun {
        fun finish(result: ReadResult) = PageRun(result)
        val pages = doc.numberOfPages
        tally.units = pages
        if (pages <= 0) return finish(ReadResult.Finished(ReadStatus.DAMAGED))
        val stripper = PDFTextStripper().apply { sortByPosition = true }
        val stuck = control.stuck
        // "Find and sort my files" asks for the check again on a document carried on part-way.
        if (control.recheckFirst) tally.bookChecked = false
        // "Skip books": a long PDF keeps the text of its first pages in memory to decide on.
        val limits = control.bookLimits?.takeIf { pages > it.minPages && !tally.bookChecked }
        var sample: StringBuilder? = null
        if (limits != null && from > 0) {
            // Carried on part-way without a check under today's rules: its first pages decide now.
            val text = try {
                sampleAgain(doc, stripper, renderer, guard, minOf(limits.samplePages, pages), control, stuck)
            } catch (e: StuckGuard.Stuck) {
                return PageRun(ReadResult.Finished(ReadStatus.TOO_SLOW), e.thread)
            }
            bookStop(text, pages, limits, tally)?.let { return finish(ReadResult.Finished(it)) }
        } else if (limits != null) {
            sample = StringBuilder()
        }
        var lastProgress = System.nanoTime()
        for (page in from until pages) {
            if (control.shouldStop()) return finish(ReadResult.Paused(page))
            if (!control.beforeUnit(page)) {
                // This page stopped the app before: skipped, so the document is only partly read.
                tally.failedUnits++
                control.afterUnit(page + 1, tally)
                continue
            }
            // Each page counts on its own tally and is added only when it ends in time, so a
            // page left behind as stuck can never change the document's counts later.
            val pageTally = ReadTally()
            val ok = try {
                val text = guardedPage(doc, stripper, renderer, guard, page, pageTally, control, stuck)
                sample?.append(text)?.append('\n')
                true
            } catch (e: StuckGuard.Stuck) {
                return PageRun(ReadResult.Finished(ReadStatus.TOO_SLOW), e.thread)
            } catch (e: Throwable) {
                // Any failure, errors from inside a library included, fails this page only.
                false
            }
            if (ok) {
                tally.unitsRead++
                tally.addPage(pageTally)
                lastProgress = System.nanoTime()
            } else {
                tally.failedUnits++
            }
            control.afterUnit(page + 1, tally)
            val checked = sample
            if (limits != null && checked != null && page + 1 == limits.samplePages) {
                sample = null
                bookStop(checked, pages, limits, tally)?.let { return finish(ReadResult.Finished(it)) }
            }
            // Pages failing one after another for a long time: stop, too slow.
            if (stuck != null && page + 1 < pages && (System.nanoTime() - lastProgress) / 1_000_000 > stuck.noProgressMs) {
                return finish(ReadResult.Finished(ReadStatus.TOO_SLOW))
            }
        }
        return finish(ReadResult.Finished(if (tally.complete) ReadStatus.READ else ReadStatus.PARTLY))
    }

    /**
     * For the checks: draws [page] of [file] at [longSide] px and reads it (English first,
     * Hindi when needed). Synthetic files only.
     */
    fun readPictureAt(file: File, page: Int, longSide: Float): Ocr.Result =
        load(file, "").use { doc -> scanPage(PageRenderer(doc), page, longSide, "") }

    private fun readPage(
        doc: PDDocument, stripper: PDFTextStripper, renderer: PageRenderer, page: Int,
        tally: ReadTally, control: ReadControl
    ): String {
        val start = System.nanoTime()
        val layer = try {
            stripper.startPage = page + 1
            stripper.endPage = page + 1
            stripper.getText(doc)
        } catch (e: IOException) {
            // For example a PDF whose permissions forbid copying text: read the picture instead.
            ""
        }
        val layerWords = Ocr.wordCount(layer)
        val broken = looksBroken(layer)
        if (!broken && layerWords >= MIN_WORDS) {
            tally.textPages++
            tally.words += layerWords
            tally.layerPages++
            tally.textMs += (System.nanoTime() - start) / 1_000_000
            control.text?.invoke(page, layer)
            return layer
        }
        // Little or no text layer: most likely a scanned page. Draw it and read the picture:
        // English first, Hindi only when needed (see Ocr.englishThenHindi).
        val hint = if (broken) "" else layer
        var scan = scanPage(renderer, page, RENDER_LONG_SIDE, hint)
        var hindiRan = scan.hindiRan
        // Drawn again only when the full size is larger: the same size would read the same.
        if (FULL_LONG_SIDE > RENDER_LONG_SIDE && (scan.words < MIN_WORDS || disagrees(layer, scan.text))) {
            // Small print, a faint scan, or a read that does not match the page's own few
            // words: draw it again at full size and keep the better read.
            tally.retries++
            val full = scanPage(renderer, page, FULL_LONG_SIDE, hint)
            hindiRan = hindiRan || full.hindiRan
            scan = Ocr.better(scan, full)
        }
        if (hindiRan) tally.hindiRuns++
        val kept = when {
            scan.words > 0 && (broken || scan.words > layerWords) -> {
                tally.ocrPages++
                tally.words += scan.words
                control.text?.invoke(page, scan.text)
                scan.text
            }
            layerWords > 0 && !broken -> {
                tally.textPages++
                tally.words += layerWords
                control.text?.invoke(page, layer)
                layer
            }
            // A blank page, or a picture with no words: read, with nothing in it.
            else -> {
                tally.emptyPages++
                ""
            }
        }
        // Every page that needed a picture counts as text-recognition time, blank ones included.
        tally.scannedPages++
        tally.ocrMs += (System.nanoTime() - start) / 1_000_000
        return kept
    }

    /** One heavy step: draw the page and read the picture, inside the lane. The picture stays in memory. */
    private fun scanPage(renderer: PageRenderer, page: Int, longSide: Float, hint: String): Ocr.Result = ocr.heavy {
        ocr.englishThenHindi(renderer.render(page, longSide), MIN_WORDS, hint)
    }

    /** Draws pages for text recognition with PDFBox, on white paper. */
    private class PageRenderer(private val doc: PDDocument) {
        private var pdfbox: PDFRenderer? = null

        fun render(page: Int, longSide: Float): BufferedImage {
            val box = doc.getPage(page).cropBox
            val renderer = pdfbox ?: PDFRenderer(doc).also { pdfbox = it }
            return renderer.renderImage(page, scaleFor(box.width, box.height, longSide), ImageType.RGB)
        }
    }

    companion object {
        private fun scratchFolder() = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "pdf-scratch")

        private fun scratchDir(): File = scratchFolder().apply { mkdirs() }

        /** Called once at app start, before any PDF is opened: scratch from a cut-off read. */
        fun clearScratch() {
            scratchFolder().deleteRecursively()
        }

        /** Fewer words than this in the text layer: read the page as a picture too. */
        const val MIN_WORDS = 20
        private const val SCRATCH_MEMORY = 32L * 1024 * 1024
        /**
         * Pages are drawn so the long side is about this many pixels (about 200 dpi for A4).
         * 1,800 lost words on the synthetic scanned test pages (build 38) and 2,000 still missed
         * some (build 51), so the default is back to 2,400.
         */
        const val RENDER_LONG_SIDE = 2400f
        /** The full-size retry for a page that gave fewer than [MIN_WORDS] words; only drawn when larger than [RENDER_LONG_SIDE]. */
        const val FULL_LONG_SIDE = 2400f
        private const val MAX_SCALE = 4f

        /**
         * True when a page's own text layer has a few words (fewer than [MIN_WORDS], so the
         * picture was read too) and fewer than half of them are in what the picture gave.
         */
        fun disagrees(layer: String, scanned: String): Boolean {
            val expected = words(layer)
            if (expected.isEmpty()) return false
            val found = words(scanned)
            return expected.count { it in found } * 2 < expected.size
        }

        /** Words in lower case without punctuation, for comparing reads. */
        fun words(text: String): Set<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotEmpty() }.toSet()

        /**
         * Page count only, for progress and reading order: no page is drawn or read. A locked
         * or damaged PDF counts as 0 (it is not read page by page). Never throws.
         */
        fun pageCount(file: File, passwords: () -> List<String> = { emptyList() }): Int {
            // Saved passwords are looked up only for a file that turns out to be locked.
            for (password in sequence { yield(""); yieldAll(passwords()) }) {
                try {
                    return Loader.loadPDF(file, password, PdfScratch.memory().streamCache).use { it.numberOfPages }
                } catch (e: InvalidPasswordException) {
                    // A password PDF: try the saved passwords, if any.
                } catch (e: Exception) {
                    return 0
                } catch (e: LinkageError) {
                    return 0
                } catch (e: OutOfMemoryError) {
                    return 0
                }
            }
            return 0
        }

        /**
         * True when the PDF is locked with a certificate (/Adobe.PubSec), which no password
         * opens. Looks for the marker in the file's raw bytes (the encryption dictionary is
         * never encrypted itself), in the first and last parts where it normally is.
         */
        fun isCertificateLocked(file: File): Boolean = try {
            val marker = "/Adobe.PubSec".toByteArray(Charsets.US_ASCII)
            java.io.RandomAccessFile(file, "r").use { raf ->
                val length = raf.length()
                val parts = if (length <= 2 * SCAN_BYTES) listOf(0L to length) else listOf(0L to SCAN_BYTES, length - SCAN_BYTES to SCAN_BYTES)
                parts.any { (at, size) ->
                    val bytes = ByteArray(size.toInt())
                    raf.seek(at)
                    raf.readFully(bytes)
                    indexOf(bytes, marker) >= 0
                }
            }
        } catch (e: Exception) {
            false
        }

        private fun indexOf(data: ByteArray, marker: ByteArray): Int {
            outer@ for (i in 0..data.size - marker.size) {
                for (j in marker.indices) if (data[i + j] != marker[j]) continue@outer
                return i
            }
            return -1
        }

        private const val SCAN_BYTES = 1024L * 1024

        fun scaleFor(width: Float, height: Float, target: Float = RENDER_LONG_SIDE): Float {
            val longSide = maxOf(width, height)
            if (longSide <= 0f) return 1f
            return (target / longSide).coerceIn(0.25f, MAX_SCALE)
        }

        /**
         * A text layer that is mostly replacement marks, private-use symbols or control
         * characters cannot be trusted (fonts without a Unicode map); the picture is read instead.
         */
        fun looksBroken(text: String): Boolean {
            var bad = 0
            var counted = 0
            for (c in text) {
                if (c.isWhitespace()) continue
                counted++
                if (c == '�' || c in ''..'' || c.isISOControl()) bad++
            }
            return counted >= 20 && bad * 10 > counted * 3
        }
    }
}
