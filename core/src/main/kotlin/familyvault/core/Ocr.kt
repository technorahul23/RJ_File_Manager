// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/Ocr.kt at commit
// ae75b70 (docs/REUSE_MAP.md, tier C). Kept unchanged: Result, englishThenHindi and its rule
// (needsHindi, hasDevanagari), both, better, wordCount. Changed: ML Kit -> Tesseract through
// Tess4J behind [OcrEngine]; pictures are BufferedImage; the heavy lane is entered here.
// Dropped: inRows/rows (Tesseract already returns printed lines in reading order).
package familyvault.core

import net.sourceforge.tess4j.Tesseract
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** One text recogniser. [language] is a Tesseract language name: "eng", or "hin+eng". */
interface OcrEngine : Closeable {
    fun read(image: BufferedImage, language: String): String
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
    class Result(val text: String, val words: Int, val hindi: Boolean, val hindiRan: Boolean = hindi) {
        companion object {
            val NONE = Result("", 0, false)
        }
    }

    fun english(image: BufferedImage): Result = result(engine.read(image, ENGLISH), hindi = false)

    fun hindi(image: BufferedImage): Result = result(engine.read(image, HINDI), hindi = true)

    /**
     * English first; the Hindi reader only when English found fewer than [enough] words, or
     * when [hint] (for example the page's own text layer) or the English result has Devanagari
     * letters. The better result. Hindi is the slow part, so most English pages skip it.
     */
    fun englishThenHindi(image: BufferedImage, enough: Int, hint: String = ""): Result {
        val english = english(image)
        if (!needsHindi(english.words, english.text, hint, enough)) return english
        val best = better(english, hindi(image))
        return Result(best.text, best.words, best.hindi, hindiRan = true)
    }

    /** Both readers; the better result. */
    fun both(image: BufferedImage): Result =
        better(english(image), hindi(image)).let { Result(it.text, it.words, it.hindi, hindiRan = true) }

    /**
     * Runs one heavy step (drawing a page and reading it) inside the lane, so only a few run at
     * once on the whole PC. Without a lane (tests) it just runs.
     */
    fun <T> heavy(work: () -> T): T = if (lane != null) lane.run(JOB, work) else work()

    override fun close() = engine.close()

    private fun result(text: String, hindi: Boolean) = Result(text, wordCount(text), hindi)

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

        fun better(a: Result, b: Result): Result = if (b.words > a.words) b else a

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
 * Tesseract through Tess4J. Each thread keeps its own recognisers (Tesseract's are not safe to
 * share). Pictures are handed over in memory; no temporary picture file is written.
 */
class TessEngine(private val dataDir: File) : OcrEngine {

    private val perThread = ThreadLocal.withInitial { HashMap<String, Tesseract>() }
    private val loaded = ConcurrentHashMap.newKeySet<String>()

    override fun read(image: BufferedImage, language: String): String {
        val tesseract = perThread.get().getOrPut(language) {
            Tesseract().apply {
                setDatapath(dataDir.path)
                setLanguage(language)
                // Pages are drawn at about 200 dots per inch; saying so stops a guess per picture.
                setVariable("user_defined_dpi", "200")
                setVariable("debug_file", if (WINDOWS) "NUL" else "/dev/null")
            }
        }
        val text = tesseract.doOCR(image) ?: ""
        loaded += language
        return text
    }

    /** Languages that have read at least one picture, for Diagnostics. */
    fun languagesUsed(): Int = loaded.size

    private companion object {
        val WINDOWS = System.getProperty("os.name").orEmpty().lowercase().contains("windows")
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
