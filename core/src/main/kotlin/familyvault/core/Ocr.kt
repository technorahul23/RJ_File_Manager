// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/Ocr.kt at commit
// ae75b70 (docs/REUSE_MAP.md, tier C). Kept unchanged: Result, englishThenHindi and its rule
// (needsHindi, hasDevanagari), both, better, wordCount. Changed: ML Kit -> Tesseract through
// Tess4J behind [OcrEngine]; pictures are BufferedImage; the heavy lane is entered here; a
// result counts only the words Tesseract is sure about, and is marked "not trusted" when most
// of it is unsure (for sideways or foreign text Tesseract returns scraps, where ML Kit returned
// nothing); better() prefers a trusted read.
// Dropped: inRows/rows (Tesseract already returns printed lines in reading order).
package familyvault.core

import net.sourceforge.tess4j.ITessAPI
import net.sourceforge.tess4j.TessAPI
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.nio.ByteBuffer
import java.nio.IntBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedDeque

/**
 * What one recogniser read from a picture: the [text], and how many of its [words] it is
 * sure enough about. Text turned sideways, or in a script the recogniser does not know, comes
 * back as many scraps, most of them unsure; [trusted] is false for such a read.
 */
class OcrText(val text: String, val words: Int, val trusted: Boolean = true) {
    companion object {
        fun of(text: String) = OcrText(text, Ocr.wordCount(text))
    }
}

/** One text recogniser. [language] is a Tesseract language name: "eng", or "hin+eng". */
interface OcrEngine : Closeable {
    fun read(image: BufferedImage, language: String): OcrText

    /** Each word read and its box on the picture (Prompt 8: searchable copies). None when this engine cannot tell. */
    fun words(image: BufferedImage, language: String): List<OcrWord> = emptyList()

    override fun close() {}
}

/**
 * Offline text recognition with the data bundled in the app: an English reader and a Hindi
 * (Devanagari) reader. One instance is shared by everything that reads, and may be used from
 * several threads at once.
 *
 * Text stays in memory only; it is never saved or reported from here.
 */
class Ocr(private val engine: OcrEngine, val lane: HeavyLane? = null) : Closeable {

    /**
     * Text read from one picture. [text] stays in memory only; it is never saved or reported.
     * [hindiRan]: the Hindi reader was run for this result (whether or not it won).
     */
    class Result(
        val text: String,
        val words: Int,
        val hindi: Boolean,
        val hindiRan: Boolean = hindi,
        /** False when most of what came back was unsure scraps (sideways text, or another script). */
        val trusted: Boolean = true
    ) {
        /** [words] when the read can be trusted, else none: for "did it find enough words?". */
        val solidWords: Int get() = if (trusted) words else 0

        companion object {
            val NONE = Result("", 0, false)
        }
    }

    fun english(image: BufferedImage): Result = result(engine.read(image, ENGLISH), hindi = false)

    fun hindi(image: BufferedImage): Result = result(engine.read(image, HINDI), hindi = true)

    /** Each word and its box, for a searchable copy (Prompt 8). In the heavy lane, like every read. */
    fun words(image: BufferedImage, language: String): List<OcrWord> = heavy { engine.words(image, language) }

    /** How many languages have read a picture so far, for Diagnostics. */
    val languagesUsed: Int get() = (engine as? TessEngine)?.languagesUsed() ?: 0

    /**
     * English first; the Hindi reader only when English found fewer than [enough] words, or
     * when [hint] (for example the page's own text layer) or the English result has Devanagari
     * letters. The better result. Hindi is the slow part, so most English pages skip it.
     */
    fun englishThenHindi(image: BufferedImage, enough: Int, hint: String = ""): Result {
        val english = english(image)
        if (!needsHindi(english.solidWords, english.text, hint, enough)) return english
        val best = better(english, hindi(image))
        return Result(best.text, best.words, best.hindi, hindiRan = true, trusted = best.trusted)
    }

    /** Both readers; the better result. */
    fun both(image: BufferedImage): Result =
        better(english(image), hindi(image)).let { Result(it.text, it.words, it.hindi, hindiRan = true, trusted = it.trusted) }

    /**
     * Runs one heavy step (drawing a page and reading it) inside the lane, so only a few run at
     * once on the whole PC. Without a lane (tests) it just runs.
     */
    fun <T> heavy(work: () -> T): T = if (lane != null) lane.run(JOB, work) else work()

    override fun close() = engine.close()

    private fun result(read: OcrText, hindi: Boolean) = Result(read.text, read.words, hindi, trusted = read.trusted)

    companion object {
        /** The reading job's name in the heavy lane. */
        const val JOB = "reading"
        const val ENGLISH = "eng"
        /** Hindi pages often carry English words and numbers too, so both are loaded. */
        const val HINDI = "hin+eng"

        /**
         * A word is a run of non-space characters with at least one letter or digit. Counted
         * in one pass without regular expressions, because spreadsheets call this per cell.
         */
        fun wordCount(text: CharSequence): Int {
            var count = 0
            var inWord = false
            var hasLetter = false
            for (c in text) {
                if (c.isWhitespace()) {
                    if (inWord && hasLetter) count++
                    inWord = false
                    hasLetter = false
                } else {
                    inWord = true
                    if (!hasLetter && c.isLetterOrDigit()) hasLetter = true
                }
            }
            if (inWord && hasLetter) count++
            return count
        }

        /** More words wins; a read that can be trusted counts four times one that cannot. */
        fun better(a: Result, b: Result): Result = if (score(b) > score(a)) b else a

        private fun score(r: Result): Int = if (r.trusted) r.words * 4 else r.words

        /** The rule for [englishThenHindi]: too few English words, or Devanagari seen anywhere. */
        fun needsHindi(englishWords: Int, englishText: CharSequence, hint: CharSequence, enough: Int): Boolean =
            englishWords < enough || hasDevanagari(englishText) || hasDevanagari(hint)

        /** True when [text] has a letter from the Devanagari block (Hindi, Marathi, …). */
        fun hasDevanagari(text: CharSequence): Boolean = text.any { it in 'ऀ'..'ॿ' }

        /** The app's own: Tesseract with the bundled data, unpacked once into the app data folder. */
        fun forApp(context: AppContext, lane: HeavyLane?): Ocr = Ocr(TessEngine(OcrData.ensure(File(context.dataDir, "tessdata"))), lane)
    }
}

/**
 * Tesseract through the direct bindings in Tess4J. A recogniser is loaded once per language
 * and reused; several are kept so that several threads can read at once. Pictures are handed
 * over as grey bytes in memory: no picture file is written anywhere.
 */
class TessEngine(private val dataDir: File) : OcrEngine {

    private val api: TessAPI by lazy { TessAPI.INSTANCE }

    /** Recognisers not in use, per language. One that is reading is held by its reader. */
    private val idle = ConcurrentHashMap<String, ConcurrentLinkedDeque<ITessAPI.TessBaseAPI>>()
    private val loaded = ConcurrentHashMap.newKeySet<String>()

    override fun read(image: BufferedImage, language: String): OcrText {
        val pool = idle.computeIfAbsent(language) { ConcurrentLinkedDeque() }
        val handle = pool.pollFirst() ?: open(language)
        val result = try {
            recognise(handle, image)
        } catch (e: Throwable) {
            // Its state is unknown now: closed, not reused.
            runCatching { api.TessBaseAPIEnd(handle) }
            runCatching { api.TessBaseAPIDelete(handle) }
            throw e
        }
        api.TessBaseAPIClear(handle)
        pool.offerFirst(handle)
        loaded += language
        return result
    }

    override fun words(image: BufferedImage, language: String): List<OcrWord> {
        val pool = idle.computeIfAbsent(language) { ConcurrentLinkedDeque() }
        val handle = pool.pollFirst() ?: open(language)
        val result = try {
            boxes(handle, image)
        } catch (e: Throwable) {
            runCatching { api.TessBaseAPIEnd(handle) }
            runCatching { api.TessBaseAPIDelete(handle) }
            throw e
        }
        api.TessBaseAPIClear(handle)
        pool.offerFirst(handle)
        loaded += language
        return result
    }

    /** Every word with its box in the picture's pixels and Tesseract's score for it. */
    private fun boxes(handle: ITessAPI.TessBaseAPI, image: BufferedImage): List<OcrWord> {
        api.TessBaseAPISetImage(handle, grey(image), image.width, image.height, 1, image.width)
        api.TessBaseAPISetSourceResolution(handle, 300)
        if (api.TessBaseAPIRecognize(handle, null) != 0) return emptyList()
        val out = mutableListOf<OcrWord>()
        val results = api.TessBaseAPIGetIterator(handle) ?: return out
        try {
            val pages = api.TessResultIteratorGetPageIterator(results)
            api.TessPageIteratorBegin(pages)
            val left = IntBuffer.allocate(1)
            val top = IntBuffer.allocate(1)
            val right = IntBuffer.allocate(1)
            val bottom = IntBuffer.allocate(1)
            do {
                val word = api.TessResultIteratorGetUTF8Text(results, WORD) ?: continue
                val text = word.getString(0, "UTF-8")
                api.TessDeleteText(word)
                if (text.isBlank()) continue
                if (api.TessPageIteratorBoundingBox(pages, WORD, left, top, right, bottom) == 0) continue
                out += OcrWord(text.trim(), left.get(0), top.get(0), right.get(0), bottom.get(0), api.TessResultIteratorConfidence(results, WORD))
            } while (api.TessPageIteratorNext(pages, WORD) == 1)
        } finally {
            api.TessResultIteratorDelete(results)
        }
        return out
    }

    private fun open(language: String): ITessAPI.TessBaseAPI {
        val handle = api.TessBaseAPICreate()
        if (api.TessBaseAPIInit3(handle, dataDir.path, language) != 0) {
            api.TessBaseAPIDelete(handle)
            throw IllegalStateException("text recognition could not start")
        }
        return handle
    }

    private fun recognise(handle: ITessAPI.TessBaseAPI, image: BufferedImage): OcrText {
        val pixels = grey(image)
        api.TessBaseAPISetImage(handle, pixels, image.width, image.height, 1, image.width)
        // Pages are drawn at about 200 dots per inch; saying so stops a guess per picture.
        api.TessBaseAPISetSourceResolution(handle, 200)
        val pointer = api.TessBaseAPIGetUTF8Text(handle) ?: return OcrText("", 0)
        val text = pointer.getString(0, "UTF-8")
        api.TessDeleteText(pointer)
        // Count the words the recogniser is sure enough about.
        var words = 0
        val results = api.TessBaseAPIGetIterator(handle)
        if (results != null) {
            try {
                val pages = api.TessResultIteratorGetPageIterator(results)
                api.TessPageIteratorBegin(pages)
                do {
                    val word = api.TessResultIteratorGetUTF8Text(results, WORD) ?: continue
                    val value = word.getString(0, "UTF-8")
                    api.TessDeleteText(word)
                    if (api.TessResultIteratorConfidence(results, WORD) >= MIN_CONFIDENCE && Ocr.wordCount(value) > 0) words++
                } while (api.TessPageIteratorNext(pages, WORD) == 1)
            } finally {
                api.TessResultIteratorDelete(results)
            }
        }
        // Sideways text, or a script this language does not know, comes back as many scraps of
        // which few are sure. Clear print is sure almost word for word.
        val all = Ocr.wordCount(text)
        return OcrText(text, words, trusted = all >= MIN_TOKENS && words * 100 >= all * TRUSTED_PERCENT)
    }

    /** One byte per pixel, dark text low and white paper high, in a buffer the recogniser can read. */
    private fun grey(image: BufferedImage): ByteBuffer {
        val width = image.width
        val height = image.height
        val buffer = ByteBuffer.allocateDirect(width * height)
        val row = IntArray(width)
        for (y in 0 until height) {
            image.getRGB(0, y, width, 1, row, 0, width)
            for (x in 0 until width) {
                val rgb = row[x]
                buffer.put((((rgb shr 16 and 0xFF) * 299 + (rgb shr 8 and 0xFF) * 587 + (rgb and 0xFF) * 114) / 1000).toByte())
            }
        }
        buffer.flip()
        return buffer
    }

    /** Languages that have read at least one picture, for Diagnostics. */
    fun languagesUsed(): Int = loaded.size

    /** Closes the recognisers not in use. */
    override fun close() {
        for (pool in idle.values) {
            while (true) {
                val handle = pool.pollFirst() ?: break
                runCatching { api.TessBaseAPIEnd(handle) }
                runCatching { api.TessBaseAPIDelete(handle) }
            }
        }
    }

    private companion object {
        val WORD = ITessAPI.TessPageIteratorLevel.RIL_WORD
        /** A word's score from Tesseract, 0 to 100. Clear print scores 85 and up; sideways scraps far lower. */
        const val MIN_CONFIDENCE = 60f
        /** A read is trusted when at least this share of what came back is sure (measured: upright 94 % and up, sideways 61 % and less). */
        const val TRUSTED_PERCENT = 75
        const val MIN_TOKENS = 3
    }
}

/**
 * The recognition data bundled with the app: English (inside the Tess4J library) and Hindi
 * (this app's resources; from the Tesseract project's "tessdata_fast" set). Tesseract reads its
 * data from a folder, so both files are unpacked once. The app never downloads data.
 */
object OcrData {
    val FILES = listOf("eng.traineddata", "hin.traineddata")

    /** Makes sure [dir] holds both data files, and returns it. A file already there and whole is left alone. */
    fun ensure(dir: File): File {
        dir.mkdirs()
        for (name in FILES) {
            val bytes = OcrData::class.java.classLoader.getResourceAsStream("tessdata/$name")?.use { it.readBytes() }
                ?: throw IllegalStateException("recognition data missing from the app: $name")
            val target = File(dir, name)
            if (target.isFile && target.length() == bytes.size.toLong()) continue
            val temp = File(dir, "$name.tmp")
            temp.writeBytes(bytes)
            if (!target.replaceFrom(temp)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
        return dir
    }
}
