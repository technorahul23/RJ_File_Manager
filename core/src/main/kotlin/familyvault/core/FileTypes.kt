package familyvault.core

import org.apache.tika.detect.DefaultDetector
import org.apache.tika.detect.Detector
import org.apache.tika.io.TikaInputStream
import org.apache.tika.metadata.Metadata
import java.io.File
import java.util.Locale

/**
 * The real type of a file, from its bytes (docs/SPEC.md section 3). Apache Tika looks at the
 * first bytes and, for zip and Office containers, at what is inside. The file's name is never
 * used to decide the type; it is only compared afterwards, to mark a "wrong extension" for
 * the junk finder.
 *
 * Read-only. New for the PC (the Android app went by the extension).
 */
object FileTypes {

    class Detected(
        /** How the file is read; [DocType.OTHER] when this app cannot read it. */
        val type: DocType,
        /** The real type's name, for example "application/pdf". Never a file name. */
        val mime: String,
        /** The name's extension says another type than the content. */
        val wrongExtension: Boolean
    )

    /** Loaded once: Tika's detectors for plain files, zip containers and old Office containers. */
    private val detector: Detector by lazy { DefaultDetector() }

    /** Never throws: a file that cannot be opened is [DocType.OTHER]. */
    fun detect(file: File): Detected {
        val ext = file.name.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = try {
            // No name is passed in, so only the content decides.
            TikaInputStream.get(file.toPath()).use { detector.detect(it, Metadata()).baseType.toString() }
        } catch (e: Exception) {
            UNKNOWN
        } catch (e: LinkageError) {
            UNKNOWN
        }
        val type = typeOf(mime, ext)
        return Detected(type, mime, wrongExtension(ext, type, mime))
    }

    /** The reader for [mime]. The extension only settles what the bytes cannot tell (text against CSV). */
    fun typeOf(mime: String, ext: String): DocType = when {
        mime == "application/pdf" -> DocType.PDF
        mime.startsWith("image/") -> DocType.PHOTO
        mime in WORD_NEW -> DocType.DOCX
        mime in SLIDES_NEW -> DocType.PPTX
        mime in SHEET_NEW -> DocType.XLSX
        // A password-protected Office file: which kind is hidden, so the name is the best hint.
        mime == "application/x-tika-ooxml-protected" -> when (DocType.of("x.$ext")) {
            DocType.XLSX, DocType.XLS -> DocType.XLSX
            DocType.PPTX, DocType.PPT -> DocType.PPTX
            else -> DocType.DOCX
        }
        mime == "application/msword" -> DocType.DOC
        mime == "application/vnd.ms-excel" -> DocType.XLS
        mime == "application/vnd.ms-powerpoint" -> DocType.PPT
        mime == "application/vnd.ms-outlook" -> DocType.MSG
        mime.startsWith("application/vnd.oasis.opendocument.text") -> DocType.ODT
        mime.startsWith("application/vnd.oasis.opendocument.spreadsheet") -> DocType.ODS
        mime.startsWith("application/vnd.oasis.opendocument.presentation") -> DocType.ODP
        mime == "application/rtf" || mime == "text/rtf" -> DocType.RTF
        mime == "message/rfc822" -> DocType.EML
        mime == "application/zip" -> DocType.ZIP
        // Banks hand out "Excel" files that are really web pages, XML or plain text: the
        // spreadsheet reader tells them apart itself.
        isTextual(mime) && ext in SHEET_NAMES -> if (ext == "xls") DocType.XLS else DocType.CSV
        mime == "text/html" || mime == "application/xhtml+xml" -> DocType.HTML
        mime == "text/csv" || mime == "text/tab-separated-values" -> DocType.CSV
        // Mail saved without the usual first lines looks like plain text.
        isTextual(mime) && ext == "eml" -> DocType.EML
        isTextual(mime) -> DocType.TXT
        else -> DocType.OTHER
    }

    private fun isTextual(mime: String): Boolean =
        mime.startsWith("text/") || mime == "application/xml" || mime == "application/xhtml+xml" || mime == "application/json"

    /**
     * True when the extension is one this app knows and the content is something else. An
     * extension the app does not know, or content it cannot tell, is never marked.
     */
    fun wrongExtension(ext: String, type: DocType, mime: String): Boolean {
        if (ext.isEmpty() || mime == UNKNOWN) return false
        IMAGE_NAMES[ext]?.let { wanted -> return !mime.startsWith(wanted) }
        val allowed = ALLOWED[ext] ?: return false
        return type !in allowed
    }

    private const val UNKNOWN = "application/octet-stream"

    private val WORD_NEW = setOf(
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "application/vnd.openxmlformats-officedocument.wordprocessingml.template",
        "application/vnd.ms-word.document.macroenabled.12",
        "application/vnd.ms-word.template.macroenabled.12"
    )
    private val SLIDES_NEW = setOf(
        "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "application/vnd.openxmlformats-officedocument.presentationml.slideshow",
        "application/vnd.openxmlformats-officedocument.presentationml.template",
        "application/vnd.ms-powerpoint.presentation.macroenabled.12",
        "application/vnd.ms-powerpoint.slideshow.macroenabled.12"
    )
    private val SHEET_NEW = setOf(
        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "application/vnd.openxmlformats-officedocument.spreadsheetml.template",
        "application/vnd.ms-excel.sheet.macroenabled.12",
        "application/vnd.ms-excel.sheet.binary.macroenabled.12"
    )
    private val SHEET_NAMES = setOf("xls", "csv", "tsv")

    /** Picture extensions and the start of the type each one stands for. */
    private val IMAGE_NAMES = mapOf(
        "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "png" to "image/png", "webp" to "image/webp",
        "tif" to "image/tiff", "tiff" to "image/tiff", "gif" to "image/gif",
        "bmp" to "image/bmp", "heic" to "image/hei", "heif" to "image/hei"
    )

    /** What each known extension may hold. Word opens RTF and web pages named .doc, so those pass. */
    private val ALLOWED: Map<String, Set<DocType>> = mapOf(
        "pdf" to setOf(DocType.PDF),
        "docx" to setOf(DocType.DOCX), "docm" to setOf(DocType.DOCX), "dotx" to setOf(DocType.DOCX),
        "doc" to setOf(DocType.DOC, DocType.RTF, DocType.HTML), "dot" to setOf(DocType.DOC),
        "xlsx" to setOf(DocType.XLSX), "xlsm" to setOf(DocType.XLSX),
        "xls" to setOf(DocType.XLS, DocType.XLSX),
        "csv" to setOf(DocType.CSV, DocType.TXT), "tsv" to setOf(DocType.CSV, DocType.TXT),
        "pptx" to setOf(DocType.PPTX), "pptm" to setOf(DocType.PPTX), "ppsx" to setOf(DocType.PPTX),
        "ppt" to setOf(DocType.PPT), "pps" to setOf(DocType.PPT),
        "odt" to setOf(DocType.ODT), "ods" to setOf(DocType.ODS), "odp" to setOf(DocType.ODP),
        "rtf" to setOf(DocType.RTF),
        "txt" to setOf(DocType.TXT), "text" to setOf(DocType.TXT), "log" to setOf(DocType.TXT), "md" to setOf(DocType.TXT),
        "htm" to setOf(DocType.HTML, DocType.TXT), "html" to setOf(DocType.HTML, DocType.TXT), "xhtml" to setOf(DocType.HTML, DocType.TXT),
        "eml" to setOf(DocType.EML), "msg" to setOf(DocType.MSG),
        "zip" to setOf(DocType.ZIP)
    )
}
