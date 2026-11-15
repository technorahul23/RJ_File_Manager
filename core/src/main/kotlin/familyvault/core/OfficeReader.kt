package familyvault.core

import org.apache.poi.sl.usermodel.GroupShape
import org.apache.poi.sl.usermodel.Shape
import org.apache.poi.sl.usermodel.SlideShow
import org.apache.poi.sl.usermodel.SlideShowFactory
import org.apache.poi.sl.usermodel.TableShape
import org.apache.poi.sl.usermodel.TextShape
import org.apache.tika.detect.AutoDetectReader
import org.apache.tika.metadata.Metadata
import org.apache.tika.parser.AutoDetectParser
import org.apache.tika.parser.ParseContext
import org.apache.tika.sax.BodyContentHandler
import java.awt.image.BufferedImage
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.util.Locale
import java.util.zip.ZipFile
import javax.xml.stream.XMLInputFactory
import javax.xml.stream.XMLStreamConstants

/**
 * Reads the document types that are new on the PC (docs/SPEC.md section 3):
 *
 * - Word (.docx, .doc), rich text, web pages and mail (.eml, .msg): the text through Apache
 *   Tika, in one go. The page count is the one the file records itself (1 when it has none).
 * - Plain text: read with its character set detected.
 * - PowerPoint (.pptx, .ppt): slide by slide through Apache POI, notes included.
 * - OpenDocument (.odt, .ods, .odp): text, sheets and slides from the file's own XML.
 * - Zip: what is inside is listed. Nothing is unpacked.
 *
 * Pictures inside a .docx, .pptx, .ppt, .odt or .odp are read with text recognition only when
 * the document itself has almost no text (a scan pasted into a document). Attachments of a
 * mail are not opened.
 *
 * Read-only. Text goes only to [ReadControl.text]. New for the PC.
 */
class OfficeReader(private val ocr: Ocr) {

    /** Loaded once; safe to share between threads. Only the parsers bundled with the app. */
    private val tika: AutoDetectParser by lazy { AutoDetectParser() }

    // ---------------------------------------------------------------- Word, RTF, HTML, mail, text

    /** A document read in one go: its text, then its page count from the file's own record. */
    fun readFlow(file: File, type: DocType, tally: ReadTally, control: ReadControl): ReadResult {
        tally.units = 1
        if (control.shouldStop()) return ReadResult.Paused(0)
        if (!control.beforeUnit(0)) return failed(tally, control)
        val read = try {
            if (type == DocType.TXT) plainText(file) else parsed(file, type)
        } catch (e: org.apache.tika.exception.EncryptedDocumentException) {
            return locked(tally)
        } catch (e: org.apache.poi.EncryptedDocumentException) {
            return locked(tally)
        } catch (e: Throwable) {
            // A parser error, a missing library part, or too little memory: this file only.
            if (encryptedInside(e)) return locked(tally)
            return failed(tally, control)
        }
        var text = read.text
        var words = Ocr.wordCount(text)
        if (words < MIN_WORDS && (type == DocType.DOCX || type == DocType.ODT)) {
            // Almost no text: perhaps a scan pasted into a document. Read its pictures.
            val fromPictures = readPictures(zipPictures(file, if (type == DocType.DOCX) "word/media/" else "Pictures/"), tally)
            if (fromPictures.isNotBlank()) {
                text = if (text.isBlank()) fromPictures else text + "\n" + fromPictures
                words = Ocr.wordCount(text)
            }
        }
        val pages = read.pages.coerceAtLeast(1)
        tally.units = pages
        tally.words += words
        if (read.cut) {
            // Longer than this app keeps in memory: what was read is passed on, but it is not "done".
            tally.failedUnits = 1
            tally.unitsRead = pages - 1
        } else {
            tally.unitsRead = pages
        }
        if (words > 0) tally.textPages += tally.unitsRead else tally.emptyPages += tally.unitsRead
        if (text.isNotBlank()) control.text?.invoke(0, text)
        control.afterUnit(pages, tally)
        return ReadResult.Finished(if (tally.complete) ReadStatus.READ else ReadStatus.PARTLY)
    }

    private class Flow(val text: String, val pages: Int, val cut: Boolean)

    private fun parsed(file: File, type: DocType): Flow {
        val metadata = Metadata()
        val handler = BodyContentHandler(MAX_CHARS)
        var cut = false
        try {
            // A fresh context without a parser for embedded files: attachments and embedded
            // documents are not opened.
            file.inputStream().buffered().use { tika.parse(it, handler, metadata, ParseContext()) }
        } catch (e: org.xml.sax.SAXException) {
            // Tika stops at the size limit this way; anything else is a real failure.
            if (handler.toString().length < MAX_CHARS) throw e
            cut = true
        }
        var text = handler.toString()
        if (type == DocType.EML || type == DocType.MSG) {
            // The subject is part of what a mail says; the parser keeps it apart from the body.
            val subject = (metadata.get("dc:subject") ?: metadata.get("dc:title")).orEmpty().trim()
            if (subject.isNotEmpty() && !text.contains(subject)) text = subject + "\n" + text
        }
        val pages = (metadata.get("xmpTPg:NPages") ?: metadata.get("meta:page-count"))?.trim()?.toIntOrNull() ?: 1
        return Flow(text, pages, cut)
    }

    /** A text file of any kind (notes, logs, JSON, XML source): its characters, with the character set detected. */
    private fun plainText(file: File): Flow {
        val out = StringBuilder()
        val buffer = CharArray(64 * 1024)
        var cut = false
        AutoDetectReader(file.inputStream().buffered()).use { reader ->
            while (true) {
                val n = reader.read(buffer)
                if (n < 0) break
                if (out.length + n > MAX_CHARS) {
                    cut = true
                    break
                }
                out.append(buffer, 0, n)
            }
        }
        return Flow(out.toString(), 1, cut)
    }

    private fun encryptedInside(e: Throwable): Boolean {
        var cause: Throwable? = e
        repeat(6) {
            val c = cause ?: return false
            if (c is org.apache.tika.exception.EncryptedDocumentException || c is org.apache.poi.EncryptedDocumentException) return true
            cause = c.cause
        }
        return false
    }

    // ---------------------------------------------------------------- PowerPoint

    fun readSlides(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        val show: SlideShow<*, *> = try {
            SlideShowFactory.create(file, null, true)
        } catch (e: org.apache.poi.EncryptedDocumentException) {
            return locked(tally)
        } catch (e: Throwable) {
            if (encryptedInside(e)) return locked(tally)
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        show.use {
            val slides = show.slides
            val result = readUnits(slides.size, from, tally, control) { index ->
                val slide = slides[index]
                val out = StringBuilder()
                for (shape in slide.shapes) appendShape(shape, out)
                // Speaker notes are part of what the slide says.
                slide.notes?.let { notes -> for (shape in notes.shapes) appendShape(shape, out) }
                out.toString()
            }
            if (result is ReadResult.Finished && from == 0 && tally.unitsRead > 0 && tally.words < MIN_WORDS) {
                // Slides that are only pictures (photographed pages): read the pictures.
                val pictures = show.pictureData.asSequence().map { data -> { runCatching { Pictures.decode(data.data) }.getOrNull() } }
                val text = readPictures(pictures, tally)
                if (text.isNotBlank()) {
                    tally.words += Ocr.wordCount(text)
                    control.text?.invoke(slides.size - 1, text)
                }
            }
            return result
        }
    }

    private fun appendShape(shape: Shape<*, *>, out: StringBuilder) {
        when (shape) {
            is TextShape<*, *> -> shape.text?.takeIf { it.isNotBlank() }?.let { out.append(it).append('\n') }
            is TableShape<*, *> -> for (row in 0 until shape.numberOfRows) {
                for (column in 0 until shape.numberOfColumns) {
                    shape.getCell(row, column)?.text?.takeIf { it.isNotBlank() }?.let { out.append(it).append('\t') }
                }
                out.append('\n')
            }
            is GroupShape<*, *> -> for (inner in shape.shapes) appendShape(inner, out)
            else -> Unit
        }
    }

    // ---------------------------------------------------------------- OpenDocument

    /** .odt is read in one go; .ods sheet by sheet; .odp slide by slide. */
    fun readOdf(file: File, type: DocType, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        val parts: List<String>
        var pages = 1
        try {
            ZipFile(file).use { zip ->
                val manifest = zip.getEntry("META-INF/manifest.xml")?.let { zip.getInputStream(it).use { s -> String(s.readBytes(), Charsets.UTF_8) } }
                // A password-protected file says so in its list of parts; its content is scrambled.
                if (manifest != null && "encryption-data" in manifest) return locked(tally)
                val content = zip.getEntry("content.xml") ?: run {
                    tally.units = 0
                    return ReadResult.Finished(ReadStatus.DAMAGED)
                }
                parts = zip.getInputStream(content).use { odfParts(it, type, tally) }
                if (type == DocType.ODT) {
                    pages = zip.getEntry("meta.xml")?.let { zip.getInputStream(it).use { s -> odfPageCount(s) } } ?: 1
                }
            }
        } catch (e: Throwable) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        tally.format = "odf"
        if (type == DocType.ODT) {
            tally.units = 1
            if (control.shouldStop()) return ReadResult.Paused(0)
            if (!control.beforeUnit(0)) return failed(tally, control)
            var text = parts.joinToString("\n")
            var words = Ocr.wordCount(text)
            if (words < MIN_WORDS) {
                val fromPictures = readPictures(zipPictures(file, "Pictures/"), tally)
                if (fromPictures.isNotBlank()) {
                    text = if (text.isBlank()) fromPictures else text + "\n" + fromPictures
                    words = Ocr.wordCount(text)
                }
            }
            pages = pages.coerceAtLeast(1)
            tally.units = pages
            tally.unitsRead = pages
            tally.words += words
            if (words > 0) tally.textPages += pages else tally.emptyPages += pages
            if (text.isNotBlank()) control.text?.invoke(0, text)
            control.afterUnit(pages, tally)
            return ReadResult.Finished(ReadStatus.READ)
        }
        val result = readUnits(parts.size, from, tally, control) { parts[it] }
        if (type == DocType.ODP && result is ReadResult.Finished && from == 0 && tally.unitsRead > 0 && tally.words < MIN_WORDS) {
            val text = readPictures(zipPictures(file, "Pictures/"), tally)
            if (text.isNotBlank()) {
                tally.words += Ocr.wordCount(text)
                control.text?.invoke(parts.size - 1, text)
            }
        }
        return result
    }

    /** The text of each sheet (.ods), each slide (.odp), or the whole text as one part (.odt). */
    private fun odfParts(input: InputStream, type: DocType, tally: ReadTally): List<String> {
        val unitName = when (type) {
            DocType.ODS -> "table"
            DocType.ODP -> "page"
            else -> null
        }
        val parts = mutableListOf<String>()
        var current: StringBuilder? = if (unitName == null) StringBuilder() else null
        var unitDepth = 0
        var rowHasText = false
        val reader = xmlFactory.createXMLStreamReader(input)
        try {
            while (reader.hasNext()) {
                when (reader.next()) {
                    XMLStreamConstants.START_ELEMENT -> when (reader.localName) {
                        unitName -> if (unitDepth++ == 0) current = StringBuilder()
                        "s" -> current?.append(' ')
                        "tab" -> current?.append('\t')
                        "line-break" -> current?.append('\n')
                    }
                    XMLStreamConstants.CHARACTERS, XMLStreamConstants.CDATA -> current?.let {
                        if (it.length < MAX_CHARS) {
                            it.append(reader.text)
                            if (!reader.isWhiteSpace) rowHasText = true
                        }
                    }
                    XMLStreamConstants.END_ELEMENT -> when (reader.localName) {
                        unitName -> if (--unitDepth == 0) {
                            parts += current.toString()
                            current = null
                        }
                        "p", "h" -> current?.append('\n')
                        "table-cell" -> current?.append('\t')
                        "table-row" -> {
                            current?.append('\n')
                            if (rowHasText && type == DocType.ODS) tally.rows++
                            rowHasText = false
                        }
                    }
                }
            }
        } finally {
            reader.close()
        }
        if (unitName == null) parts += current.toString()
        return parts
    }

    private fun odfPageCount(input: InputStream): Int? {
        val reader = xmlFactory.createXMLStreamReader(input)
        try {
            while (reader.hasNext()) {
                if (reader.next() == XMLStreamConstants.START_ELEMENT && reader.localName == "document-statistic") {
                    for (i in 0 until reader.attributeCount) {
                        if (reader.getAttributeLocalName(i) == "page-count") return reader.getAttributeValue(i).toIntOrNull()
                    }
                }
            }
        } finally {
            reader.close()
        }
        return null
    }

    // ---------------------------------------------------------------- zip

    /** What is inside a zip, from its list at the end of the file. Nothing is unpacked. */
    class ZipListing(
        val entries: Int,
        val files: Int,
        /** Size of everything inside once unpacked, as the zip says. */
        val bytes: Long,
        /** Names inside, for the screen and the search index only (the first [MAX_NAMES]). */
        val names: List<String>,
        /** At least one file inside needs a password. */
        val locked: Boolean
    )

    fun listZip(file: File): ZipListing {
        fun list(charset: Charset): ZipListing = ZipFile(file, charset).use { zip ->
            var entries = 0
            var files = 0
            var bytes = 0L
            val names = mutableListOf<String>()
            for (entry in zip.entries()) {
                entries++
                if (!entry.isDirectory) {
                    files++
                    if (entry.size > 0) bytes += entry.size
                }
                if (names.size < MAX_NAMES) names += entry.name
            }
            ZipListing(entries, files, bytes, names, zipLocked(file))
        }
        return try {
            list(Charsets.UTF_8)
        } catch (e: IllegalArgumentException) {
            // Names written by old zip programs are not UTF-8.
            list(Charset.forName("IBM437"))
        }
    }

    /** The first file inside is marked as needing a password (bit 0 of its flags). */
    private fun zipLocked(file: File): Boolean = try {
        val head = ByteArray(8)
        file.inputStream().use { it.read(head) } == head.size &&
            head[0] == 'P'.code.toByte() && head[1] == 'K'.code.toByte() && head[2].toInt() == 3 && head[3].toInt() == 4 &&
            (head[6].toInt() and 1) == 1
    } catch (e: Exception) {
        false
    }

    fun readZip(file: File, tally: ReadTally, control: ReadControl): ReadResult {
        tally.units = 1
        tally.format = "zip"
        if (control.shouldStop()) return ReadResult.Paused(0)
        if (!control.beforeUnit(0)) return failed(tally, control)
        val listing = try {
            listZip(file)
        } catch (e: Throwable) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        tally.unitsRead = 1
        tally.rows = listing.entries.toLong()
        val text = listing.names.joinToString("\n")
        tally.words += Ocr.wordCount(text)
        if (listing.entries > 0) tally.textPages = 1 else tally.emptyPages = 1
        if (text.isNotBlank()) control.text?.invoke(0, text)
        control.afterUnit(1, tally)
        return ReadResult.Finished(ReadStatus.READ)
    }

    // ---------------------------------------------------------------- shared

    /**
     * Reads a document made of [units] parts (slides, sheets) one after another, from [from],
     * with the caller's stop, skip and save hooks. A part that fails is counted, and the rest
     * is still read.
     */
    private fun readUnits(units: Int, from: Int, tally: ReadTally, control: ReadControl, textOf: (Int) -> String): ReadResult {
        tally.units = units
        if (units <= 0) return ReadResult.Finished(ReadStatus.DAMAGED)
        for (unit in from until units) {
            if (control.shouldStop()) return ReadResult.Paused(unit)
            if (!control.beforeUnit(unit)) {
                tally.failedUnits++
                control.afterUnit(unit + 1, tally)
                continue
            }
            try {
                val text = textOf(unit)
                val words = Ocr.wordCount(text)
                tally.unitsRead++
                tally.words += words
                if (words > 0) tally.textPages++ else tally.emptyPages++
                if (text.isNotBlank()) control.text?.invoke(unit, text)
            } catch (e: Throwable) {
                tally.failedUnits++
            }
            control.afterUnit(unit + 1, tally)
        }
        return ReadResult.Finished(if (tally.complete) ReadStatus.READ else ReadStatus.PARTLY)
    }

    /** Pictures stored inside a zip-based document, under [folder], as decoders run one at a time. */
    private fun zipPictures(file: File, folder: String): Sequence<() -> BufferedImage?> = sequence {
        val names = try {
            ZipFile(file).use { zip ->
                zip.entries().asSequence()
                    .filter { !it.isDirectory && it.name.startsWith(folder) && it.name.substringAfterLast('.').lowercase(Locale.ROOT) in PICTURE_NAMES }
                    .map { it.name }.toList()
            }
        } catch (e: Exception) {
            emptyList()
        }
        for (name in names) {
            yield {
                try {
                    ZipFile(file).use { zip -> zip.getInputStream(zip.getEntry(name)).use { Pictures.decode(it.readBytes()) } }
                } catch (e: Exception) {
                    null
                }
            }
        }
    }

    /**
     * Text recognition on a document's pictures (at most [MAX_PICTURES], tiny ones skipped).
     * Each picture is one heavy step in the lane and is counted as a page read as a picture.
     */
    private fun readPictures(pictures: Sequence<() -> BufferedImage?>, tally: ReadTally): String {
        val out = StringBuilder()
        var tried = 0
        for (decode in pictures) {
            if (tried >= MAX_PICTURES) break
            val start = System.nanoTime()
            val result = try {
                ocr.heavy {
                    val picture = decode() ?: return@heavy null
                    if (minOf(picture.width, picture.height) < MIN_PICTURE_SIDE) return@heavy null
                    ocr.englishThenHindi(Pictures.fit(picture, PICTURE_LONG_SIDE), MIN_WORDS)
                }
            } catch (e: Throwable) {
                null
            } ?: continue
            tried++
            tally.scannedPages++
            tally.ocrMs += (System.nanoTime() - start) / 1_000_000
            if (result.hindiRan) tally.hindiRuns++
            if (result.words > 0) {
                tally.ocrPages++
                out.append(result.text).append('\n')
            }
        }
        return out.toString()
    }

    private fun locked(tally: ReadTally): ReadResult {
        tally.units = 0
        tally.unlock = ReadTally.NEEDS_PASSWORD
        return ReadResult.Finished(ReadStatus.LOCKED)
    }

    private fun failed(tally: ReadTally, control: ReadControl): ReadResult {
        tally.failedUnits = 1
        control.afterUnit(1, tally)
        return ReadResult.Finished(ReadStatus.DAMAGED)
    }

    companion object {
        /** A document with fewer words than this has "almost no text": its pictures are read too. */
        const val MIN_WORDS = 20
        /** Text kept in memory for one part of a document (about 10 MB). Longer ones are listed as partly read. */
        const val MAX_CHARS = 5_000_000
        const val MAX_NAMES = 2_000
        const val MAX_PICTURES = 40
        private const val MIN_PICTURE_SIDE = 200
        private const val PICTURE_LONG_SIDE = 2400
        private val PICTURE_NAMES = setOf("jpg", "jpeg", "png", "tif", "tiff", "bmp", "gif", "webp")

        /** Never follows a link out of the file: no DTDs and no outside entities. One per use (not safe to share). */
        private val xmlFactory: XMLInputFactory get() = XMLInputFactory.newFactory().apply {
            setProperty(XMLInputFactory.SUPPORT_DTD, false)
            setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false)
            setProperty(XMLInputFactory.IS_NAMESPACE_AWARE, true)
            setProperty(XMLInputFactory.IS_COALESCING, true)
        }
    }
}
