// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/RelevanceFilter.kt
// at commit ae75b70 (docs/REUSE_MAP.md, tier C). Kept unchanged: the steps and their order, the
// limits (30 KB, 400 px, 15 words), stickers, GIFs and animated WebP dropped, "Sent" folders as
// possible duplicates, isAnimatedWebp. Changed: the type comes from the file's bytes
// (FileTypes), not the extension; the PC's other document types are kept for reading
// (Reason.DOCUMENT); Bitmap/ExifInterface/ML Kit -> Pictures and Ocr; Windows folder names.
package familyvault.core

import java.io.File
import java.io.FileInputStream

/**
 * Decides whether a found file could be a document, in cheap steps, cheapest first:
 *
 * 1. Name and folder: stickers, GIFs and animated WebP are dropped. Photos in a "Sent"
 *    folder are copies of photos the owner sent, so they are marked as possible duplicates
 *    and go on through the other steps.
 * 2. Size: files under 30 KB or under 400 px on the short side are dropped. Only the
 *    image header is read here, not the picture.
 * 3. Text: the photo is read with offline text recognition (English, then Hindi) and
 *    dropped when it has fewer than 15 words. Before dropping it, the same picture is
 *    tried turned the other three ways (English only), so a sideways document is kept.
 *
 * PDFs, spreadsheets and the other document types are always kept; the reader reads them.
 * A photo that is dropped here is still checked for duplicates.
 * Read-only: files are only opened for reading.
 */
class RelevanceFilter(private val ocr: Ocr) {

    enum class Reason(val label: String, val kept: Boolean) {
        PDF("PDF, kept for reading", true),
        SHEET("spreadsheet, kept for reading", true),
        /** PC: Word, PowerPoint, text, web page, mail and zip files. */
        DOCUMENT("document, kept for reading", true),
        HAS_TEXT("photo with text", true),
        STICKER("sticker", false),
        GIF("GIF", false),
        ANIMATED("animated picture", false),
        TOO_SMALL_BYTES("too small (under 30 KB)", false),
        TOO_SMALL_PIXELS("too small (under 400 px)", false),
        UNREADABLE("could not be opened", false),
        NO_TEXT("almost no text", false)
    }

    class Decision(
        val reason: Reason,
        /** True for photos in a "Sent" folder: probably a copy of a photo kept elsewhere. */
        val possibleDuplicate: Boolean = false,
        val words: Int = -1,
        /** Text read from the photo, for the on-screen preview only. Never saved or reported. */
        val screenOnlyText: String = "",
        /** Degrees the photo had to be turned to find its text (0 when upright). */
        val turned: Int = 0
    ) {
        val kept: Boolean get() = reason.kept
    }

    fun classify(file: File, detected: FileTypes.Detected = FileTypes.detect(file)): Decision {
        when (detected.type) {
            DocType.PDF -> return Decision(Reason.PDF)
            DocType.XLSX, DocType.XLS, DocType.CSV, DocType.ODS -> return Decision(Reason.SHEET)
            DocType.OTHER -> return Decision(Reason.UNREADABLE)
            DocType.PHOTO -> Unit
            else -> return Decision(Reason.DOCUMENT)
        }

        // Step 1: name and folder. No file content is read except a 21-byte WebP header.
        val folders = file.parentFile?.path.orEmpty().lowercase().split('/', '\\')
        if (folders.any { "sticker" in it }) return Decision(Reason.STICKER)
        if (detected.mime == "image/gif") return Decision(Reason.GIF)
        if (detected.mime == "image/webp" && isAnimatedWebp(file)) return Decision(Reason.ANIMATED)
        val duplicate = folders.any { it == "sent" }

        // Step 2: size, from the file length and the image header only.
        if (file.length() < MIN_BYTES) return Decision(Reason.TOO_SMALL_BYTES, duplicate)
        val facts = Pictures.facts(file) ?: return Decision(Reason.UNREADABLE, duplicate)
        if (minOf(facts.width, facts.height) < MIN_SHORT_SIDE_PX) return Decision(Reason.TOO_SMALL_PIXELS, duplicate)

        // Step 3: text. The slowest step, so it runs last and on a scaled-down copy.
        return try {
            ocr.heavy {
                val picture = Pictures.decode(file, PhotoReader.sampleFor(maxOf(facts.width, facts.height), OCR_LONG_SIDE_PX))
                    ?: return@heavy Decision(Reason.UNREADABLE, duplicate)
                val upright = facts.rotation
                val first = ocr.englishThenHindi(Pictures.rotate(picture, upright), MIN_WORDS)
                if (first.solidWords >= MIN_WORDS) return@heavy Decision(Reason.HAS_TEXT, duplicate, first.words, first.text)
                // Stored sideways without a rotation note? Try the other three directions on the
                // same picture, English only, before calling it a photo without text.
                var best = first
                var turned = 0
                for (extra in TURNS) {
                    if (best.solidWords >= MIN_WORDS) break
                    val result = ocr.english(Pictures.rotate(picture, (upright + extra) % 360))
                    if (Ocr.better(best, result) === result) {
                        best = result
                        turned = extra
                    }
                }
                val reason = if (best.solidWords >= MIN_WORDS) Reason.HAS_TEXT else Reason.NO_TEXT
                Decision(reason, duplicate, best.words, best.text, if (reason == Reason.HAS_TEXT) turned else 0)
            }
        } catch (e: Exception) {
            Decision(Reason.UNREADABLE, duplicate)
        } catch (e: OutOfMemoryError) {
            Decision(Reason.UNREADABLE, duplicate)
        }
    }

    companion object {
        const val MIN_BYTES = 30 * 1024L
        const val MIN_SHORT_SIDE_PX = 400
        const val MIN_WORDS = 15
        private const val OCR_LONG_SIDE_PX = 1600
        private val TURNS = listOf(90, 270, 180)

        fun wordCount(text: String): Int = Ocr.wordCount(text)

        /** Camera photos may be stored sideways with an EXIF note; text recognition needs it upright. */
        fun rotationOf(file: File): Int = Pictures.rotationOf(file)

        /**
         * Animated WebP has an extended header ("VP8X") with the animation flag set.
         * Reads only the first 21 bytes.
         */
        fun isAnimatedWebp(file: File): Boolean =
            try {
                val header = ByteArray(21)
                val read = FileInputStream(file).use { it.read(header) }
                read == header.size &&
                    String(header, 0, 4, Charsets.US_ASCII) == "RIFF" &&
                    String(header, 8, 4, Charsets.US_ASCII) == "WEBP" &&
                    String(header, 12, 4, Charsets.US_ASCII) == "VP8X" &&
                    (header[20].toInt() and 0x02) != 0
            } catch (e: Exception) {
                false
            }
    }
}
