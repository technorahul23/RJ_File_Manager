package familyvault.core

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.encryption.AccessPermission
import org.apache.pdfbox.pdmodel.encryption.StandardProtectionPolicy
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory
import org.apache.poi.hslf.usermodel.HSLFSlideShow
import org.apache.poi.hssf.usermodel.HSSFWorkbook
import org.apache.poi.poifs.filesystem.DirectoryEntry
import org.apache.poi.poifs.filesystem.POIFSFileSystem
import org.apache.poi.ss.usermodel.Workbook
import org.apache.poi.util.Units
import org.apache.poi.xslf.usermodel.XMLSlideShow
import org.apache.poi.xssf.usermodel.XSSFWorkbook
import org.apache.poi.xwpf.usermodel.Document
import org.apache.poi.xwpf.usermodel.XWPFDocument
import java.awt.Color
import java.awt.Font
import java.awt.Rectangle
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Random
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import javax.imageio.ImageIO

/**
 * Made-up sample files of every type the reader handles, for the tests and for Diagnostics
 * (rule 2: no file from real life). Each one is built here from invented text ("Sample Bank",
 * "Sample Person") with the libraries the app already has, or byte by byte where no library
 * can write the format (.doc, .msg, WebP, the EXIF note).
 */
object ReadSamples {

    /** The password of the locked sample PDF. Not a secret: it protects a made-up file. */
    const val PASSWORD = "sample-pass-1"

    /** Which Diagnostics line a sample is counted on. */
    enum class Group { PDF, PHOTO, WORD, SLIDES, SHEET, TEXT, MAIL, ZIP, OTHER }

    /** One sample and how it must come out. */
    class Sample(
        val name: String,
        val group: Group,
        val type: DocType,
        val status: ReadStatus,
        /** Pages, sheets or slides it has; 0 when the reader cannot tell (locked, unreadable). */
        val units: Int = 1,
        /** Words that must be in the text read from it (lower case). */
        val words: List<String> = emptyList(),
        val wrongExtension: Boolean = false,
        /** At least one part must have been read as a picture. */
        val recognised: Boolean = false,
        /** The reader must have found Devanagari letters. */
        val hindi: Boolean = false
    ) {
        /** True when [record] (and the [text] read, when given) is what this sample must give. */
        fun matches(record: ReadRecord?, text: String? = null): Boolean {
            if (record == null || record.type != type || record.status != status) return false
            if (record.tally.wrongExtension != wrongExtension) return false
            if (units > 0 && record.tally.units != units) return false
            if (recognised && record.tally.ocrPages < 1) return false
            if (text != null) {
                val lower = text.lowercase()
                if (words.any { it !in lower }) return false
                if (hindi && !Ocr.hasDevanagari(text)) return false
            }
            return true
        }
    }

    /** Statement-like lines: more than 20 words, with several "document signs" for the book check. */
    val LINES = listOf(
        "Sample Bank account statement for the month of April",
        "Customer name Sample Person city Sampletown",
        "Opening balance Rs 1000 closing balance Rs 1500",
        "Transaction 01-04-2026 debit Rs 250 grocery store",
        "Transaction 05-04-2026 credit Rs 750 salary transfer",
        "This page was made by the Family Vault self test",
        "Marker words kestrel marigold lantern"
    )

    /** Book-like lines: book signs, and no document sign. */
    private val BOOK_LINES = listOf(
        "Chapter one of the sample story",
        "Contents preface and index of the made up book",
        "ISBN 000-0-00-000000-0 first edition",
        "Published by Sample Press for the Family Vault self test",
        "The quiet river ran past the old stone mill every morning",
        "and the children walked along its bank to the village school"
    )

    private val MARKERS = listOf("kestrel", "marigold")
    private const val HINDI_LINE_1 = "यह एक नमूना दस्तावेज़ है"
    private const val HINDI_LINE_2 = "बिजली का बिल और खाता विवरण"
    private const val HINDI_LINE_3 = "परिवार के सभी कागज़ यहाँ सुरक्षित हैं"

    /** Writes every sample into [dir] and returns what each must come out as. */
    fun writeAll(dir: File): List<Sample> {
        dir.mkdirs()
        val out = mutableListOf<Sample>()
        val picture = textImage(LINES)

        // PDFs
        textPdf(File(dir, "text.pdf"), 2) { LINES }
        out += Sample("text.pdf", Group.PDF, DocType.PDF, ReadStatus.READ, 2, MARKERS)
        scanPdf(File(dir, "scan.pdf"), picture)
        out += Sample("scan.pdf", Group.PDF, DocType.PDF, ReadStatus.READ, 1, MARKERS, recognised = true)
        textPdf(File(dir, "locked.pdf"), 1, PASSWORD) { LINES }
        out += Sample("locked.pdf", Group.PDF, DocType.PDF, ReadStatus.LOCKED, 0)
        textPdf(File(dir, "book.pdf"), 12) { page -> listOf("Page ${page + 1}") + BOOK_LINES }
        out += Sample("book.pdf", Group.PDF, DocType.PDF, ReadStatus.SKIPPED_BOOK, 12)
        textPdf(File(dir, "long.pdf"), 102) { page -> listOf("Page ${page + 1}") + LINES }
        out += Sample("long.pdf", Group.PDF, DocType.PDF, ReadStatus.ASK_LONG, 102)

        // Pictures
        ImageIO.write(picture, "png", File(dir, "photo.png"))
        out += Sample("photo.png", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, recognised = true)
        // Stored sideways, with no note saying so: the reader has to find the direction.
        ImageIO.write(Pictures.rotate(picture, 90), "jpg", File(dir, "rotated.jpg"))
        out += Sample("rotated.jpg", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, recognised = true)
        // Stored sideways with an EXIF note: turning it 90° clockwise makes it upright.
        File(dir, "exif.jpg").writeBytes(withExif(jpegBytes(Pictures.rotate(picture, 270)), orientation = 6))
        out += Sample("exif.jpg", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, recognised = true)
        ImageIO.write(picture, "tiff", File(dir, "scan.tif"))
        out += Sample("scan.tif", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, recognised = true)
        ImageIO.write(picture, "bmp", File(dir, "photo.bmp"))
        out += Sample("photo.bmp", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, recognised = true)
        File(dir, "photo.webp").writeBytes(webpLossless(picture))
        out += Sample("photo.webp", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, recognised = true)
        // Only the first bytes of a HEIC file: enough to tell the type. Java has no HEIC decoder.
        File(dir, "photo.heic").writeBytes(heicHeader())
        out += Sample("photo.heic", Group.PHOTO, DocType.PHOTO, ReadStatus.UNREADABLE, 1)
        // A picture with a .pdf name: read as the picture it is, and marked "wrong extension".
        ImageIO.write(picture, "png", File(dir, "wrong.pdf"))
        out += Sample("wrong.pdf", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, MARKERS, wrongExtension = true, recognised = true)
        hindiImage()?.let { hindi ->
            ImageIO.write(hindi, "png", File(dir, "hindi.png"))
            out += Sample("hindi.png", Group.PHOTO, DocType.PHOTO, ReadStatus.READ, 1, recognised = true, hindi = true)
        }

        // Word and other text documents
        docx(File(dir, "letter.docx"), LINES, null)
        out += Sample("letter.docx", Group.WORD, DocType.DOCX, ReadStatus.READ, 1, MARKERS)
        // A scan pasted into a document: almost no text of its own, so its picture is read.
        docx(File(dir, "scan.docx"), listOf("Scan"), picture)
        out += Sample("scan.docx", Group.WORD, DocType.DOCX, ReadStatus.READ, 1, MARKERS, recognised = true)
        File(dir, "letter.doc").writeBytes(doc(LINES))
        out += Sample("letter.doc", Group.WORD, DocType.DOC, ReadStatus.READ, 1, MARKERS)
        File(dir, "letter.rtf").writeText(rtf(LINES), Charsets.US_ASCII)
        out += Sample("letter.rtf", Group.WORD, DocType.RTF, ReadStatus.READ, 1, MARKERS)
        odf(File(dir, "letter.odt"), "application/vnd.oasis.opendocument.text", odtContent(LINES), pages = 2)
        out += Sample("letter.odt", Group.WORD, DocType.ODT, ReadStatus.READ, 2, MARKERS)

        // Slides
        XMLSlideShow().use { show ->
            for (n in 1..3) show.createSlide().createTextBox().apply {
                anchor = Rectangle(40, 40, 600, 400)
                text = "Slide $n\n" + LINES.joinToString("\n")
            }
            File(dir, "deck.pptx").outputStream().use { show.write(it) }
        }
        out += Sample("deck.pptx", Group.SLIDES, DocType.PPTX, ReadStatus.READ, 3, MARKERS)
        HSLFSlideShow().use { show ->
            for (n in 1..2) show.createSlide().createTextBox().apply {
                anchor = Rectangle(40, 40, 600, 400)
                text = "Slide $n\n" + LINES.joinToString("\n")
            }
            File(dir, "deck.ppt").outputStream().use { show.write(it) }
        }
        out += Sample("deck.ppt", Group.SLIDES, DocType.PPT, ReadStatus.READ, 2, MARKERS)
        odf(File(dir, "deck.odp"), "application/vnd.oasis.opendocument.presentation", odpContent(2, LINES))
        out += Sample("deck.odp", Group.SLIDES, DocType.ODP, ReadStatus.READ, 2, MARKERS)

        // Spreadsheets
        XSSFWorkbook().use { fillSheets(it, File(dir, "book.xlsx")) }
        out += Sample("book.xlsx", Group.SHEET, DocType.XLSX, ReadStatus.READ, 2, MARKERS)
        HSSFWorkbook().use { fillSheets(it, File(dir, "book.xls")) }
        out += Sample("book.xls", Group.SHEET, DocType.XLS, ReadStatus.READ, 2, MARKERS)
        File(dir, "list.csv").writeText("Date,Details,Amount\n" + LINES.joinToString("\n") { "01-04-2026,$it,250" } + "\n")
        out += Sample("list.csv", Group.SHEET, DocType.CSV, ReadStatus.READ, 1, MARKERS)
        odf(File(dir, "book.ods"), "application/vnd.oasis.opendocument.spreadsheet", odsContent(2, LINES))
        out += Sample("book.ods", Group.SHEET, DocType.ODS, ReadStatus.READ, 2, MARKERS)
        // What banks hand out as "Excel": a web page with an .xls name. Read as a sheet, not marked.
        File(dir, "bank.xls").writeText(
            "<html><body><table>" + LINES.joinToString("") { "<tr><td>01-04-2026</td><td>$it</td><td>250</td></tr>" } + "</table></body></html>"
        )
        out += Sample("bank.xls", Group.SHEET, DocType.XLS, ReadStatus.READ, 1, MARKERS)

        // Text, web page, mail
        File(dir, "note.txt").writeText(LINES.joinToString("\r\n"))
        out += Sample("note.txt", Group.TEXT, DocType.TXT, ReadStatus.READ, 1, MARKERS)
        File(dir, "page.html").writeText(
            "<!DOCTYPE html>\n<html><head><title>Sample page</title></head><body>" + LINES.joinToString("") { "<p>$it</p>" } + "</body></html>"
        )
        out += Sample("page.html", Group.TEXT, DocType.HTML, ReadStatus.READ, 1, MARKERS)
        File(dir, "mail.eml").writeText(eml(LINES), Charsets.US_ASCII)
        out += Sample("mail.eml", Group.MAIL, DocType.EML, ReadStatus.READ, 1, MARKERS + "quarterly")
        File(dir, "mail.msg").writeBytes(msg("Sample quarterly statement", LINES))
        out += Sample("mail.msg", Group.MAIL, DocType.MSG, ReadStatus.READ, 1, MARKERS + "quarterly")

        // Zip: only listed
        ZipOutputStream(File(dir, "files.zip").outputStream()).use { zip ->
            for (name in listOf("kestrel-notes.txt", "marigold/list.csv", "marigold/lantern.txt")) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(LINES.joinToString("\n").toByteArray())
                zip.closeEntry()
            }
        }
        out += Sample("files.zip", Group.ZIP, DocType.ZIP, ReadStatus.READ, 1, MARKERS)

        // Bytes that are no known type
        File(dir, "unknown.bin").writeBytes(ByteArray(4096).also { Random(42).nextBytes(it) })
        out += Sample("unknown.bin", Group.OTHER, DocType.OTHER, ReadStatus.UNREADABLE, 0)
        return out
    }

    // ---------------------------------------------------------------- pictures

    /** Black text on white paper, large enough for text recognition and for the "not too small" rules. */
    fun textImage(lines: List<String>, width: Int = 1600, height: Int = 1100, font: Font = Font(Font.SANS_SERIF, Font.BOLD, 44)): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, width, height)
        g.color = Color.BLACK
        g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON)
        g.font = font
        var y = 140
        for (line in lines) {
            g.drawString(line, 90, y)
            y += 110
        }
        g.dispose()
        return image
    }

    /** A page of Hindi, when this PC has a font with Devanagari letters; null when it has none. */
    fun hindiImage(): BufferedImage? {
        val text = listOf(HINDI_LINE_1, HINDI_LINE_2, HINDI_LINE_3)
        val name = listOf("Nirmala UI", "Mangal", "Noto Sans Devanagari", "Lohit Devanagari", Font.SANS_SERIF)
            .firstOrNull { n -> Font(n, Font.PLAIN, 56).let { f -> f.family.equals(n, ignoreCase = true) && text.all { f.canDisplayUpTo(it) == -1 } } }
            ?: return null
        return textImage(text, font = Font(name, Font.PLAIN, 64))
    }

    private fun jpegBytes(image: BufferedImage): ByteArray = ByteArrayOutputStream().also { ImageIO.write(image, "jpg", it) }.toByteArray()

    /**
     * Adds an EXIF note to a JPEG, right after its first two bytes: the direction the camera
     * was held ([orientation]), 300 dots per inch, and a date.
     */
    fun withExif(jpeg: ByteArray, orientation: Int): ByteArray {
        val tiff = ByteArray(110)
        tiff[0] = 'I'.code.toByte()
        tiff[1] = 'I'.code.toByte()
        le16(tiff, 2, 42)
        le32(tiff, 4, 8)
        le16(tiff, 8, 5)
        fun entry(index: Int, tag: Int, type: Int, count: Int, value: Int) {
            val at = 10 + index * 12
            le16(tiff, at, tag)
            le16(tiff, at + 2, type)
            le32(tiff, at + 4, count)
            le32(tiff, at + 8, value)
        }
        entry(0, 0x0112, 3, 1, orientation)
        entry(1, 0x011A, 5, 1, 74)
        entry(2, 0x011B, 5, 1, 82)
        entry(3, 0x0128, 3, 1, 2)
        entry(4, 0x0132, 2, 20, 90)
        le32(tiff, 70, 0)
        le32(tiff, 74, 300)
        le32(tiff, 78, 1)
        le32(tiff, 82, 300)
        le32(tiff, 86, 1)
        "2026:01:15 10:30:00".toByteArray(Charsets.US_ASCII).copyInto(tiff, 90)
        val out = ByteArrayOutputStream()
        out.write(jpeg, 0, 2)
        val length = 2 + 6 + tiff.size
        out.write(byteArrayOf(0xFF.toByte(), 0xE1.toByte(), (length shr 8).toByte(), length.toByte()))
        out.write(byteArrayOf('E'.code.toByte(), 'x'.code.toByte(), 'i'.code.toByte(), 'f'.code.toByte(), 0, 0))
        out.write(tiff)
        out.write(jpeg, 2, jpeg.size - 2)
        return out.toByteArray()
    }

    /**
     * A lossless WebP of a black-and-white picture (Java can read WebP here, but not write it).
     * Every pixel is three bits: green, red and blue each "dark" or "light".
     */
    fun webpLossless(image: BufferedImage): ByteArray {
        val bits = BitWriter()
        bits.write(0x2F, 8)
        bits.write(image.width - 1, 14)
        bits.write(image.height - 1, 14)
        bits.write(0, 1) // no transparency
        bits.write(0, 3) // version
        bits.write(0, 1) // no transform
        bits.write(0, 1) // no colour cache
        bits.write(0, 1) // one group of codes
        repeat(3) {
            // Green, red, blue: a simple code with two values, 0 and 255.
            bits.write(1, 1)
            bits.write(1, 1)
            bits.write(0, 1)
            bits.write(0, 1)
            bits.write(255, 8)
        }
        // Alpha: always 255.
        bits.write(1, 1)
        bits.write(0, 1)
        bits.write(1, 1)
        bits.write(255, 8)
        // Distance: never used.
        bits.write(1, 1)
        bits.write(0, 1)
        bits.write(0, 1)
        bits.write(0, 1)
        for (y in 0 until image.height) {
            for (x in 0 until image.width) {
                val rgb = image.getRGB(x, y)
                val light = if (((rgb shr 16 and 0xFF) + (rgb shr 8 and 0xFF) + (rgb and 0xFF)) >= 384) 1 else 0
                bits.write(light, 1)
                bits.write(light, 1)
                bits.write(light, 1)
            }
        }
        val data = bits.bytes()
        val padded = data.size + (data.size and 1)
        val out = ByteArray(20 + padded)
        "RIFF".toByteArray(Charsets.US_ASCII).copyInto(out, 0)
        le32(out, 4, 12 + padded)
        "WEBPVP8L".toByteArray(Charsets.US_ASCII).copyInto(out, 8)
        le32(out, 16, data.size)
        data.copyInto(out, 20)
        return out
    }

    /** Bits written lowest first, as the lossless WebP format wants them. */
    private class BitWriter {
        private val out = ByteArrayOutputStream()
        private var current = 0
        private var used = 0

        fun write(value: Int, count: Int) {
            for (i in 0 until count) {
                current = current or (((value shr i) and 1) shl used)
                if (++used == 8) {
                    out.write(current)
                    current = 0
                    used = 0
                }
            }
        }

        fun bytes(): ByteArray {
            if (used > 0) {
                out.write(current)
                current = 0
                used = 0
            }
            return out.toByteArray()
        }
    }

    private fun heicHeader(): ByteArray {
        val out = ByteArray(64)
        out[3] = 24
        "ftypheic".toByteArray(Charsets.US_ASCII).copyInto(out, 4)
        "mif1heic".toByteArray(Charsets.US_ASCII).copyInto(out, 16)
        return out
    }

    // ---------------------------------------------------------------- PDF

    /** A PDF with a text layer: [pages] pages, the lines of each from [linesOf]. Locked when [password] is given. */
    fun textPdf(file: File, pages: Int, password: String? = null, linesOf: (Int) -> List<String>) {
        PDDocument().use { doc ->
            val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
            for (page in 0 until pages) {
                val p = PDPage(PDRectangle.A4)
                doc.addPage(p)
                PDPageContentStream(doc, p).use { content ->
                    content.beginText()
                    content.setFont(font, 12f)
                    content.setLeading(18f)
                    content.newLineAtOffset(60f, 760f)
                    for (line in linesOf(page)) {
                        content.showText(line)
                        content.newLine()
                    }
                    content.endText()
                }
            }
            if (password != null) {
                doc.protect(StandardProtectionPolicy("owner-$password", password, AccessPermission()).apply { encryptionKeyLength = 128 })
            }
            doc.save(file)
        }
    }

    /** A one-page PDF that is only a picture, like a scan: no text layer at all. */
    fun scanPdf(file: File, picture: BufferedImage) {
        PDDocument().use { doc ->
            val p = PDPage(PDRectangle(PDRectangle.A4.height, PDRectangle.A4.width))
            doc.addPage(p)
            val image = LosslessFactory.createFromImage(doc, picture)
            PDPageContentStream(doc, p).use { it.drawImage(image, 0f, 0f, p.mediaBox.width, p.mediaBox.height) }
            doc.save(file)
        }
    }

    // ---------------------------------------------------------------- Word

    private fun docx(file: File, lines: List<String>, picture: BufferedImage?) {
        XWPFDocument().use { doc ->
            for (line in lines) doc.createParagraph().createRun().setText(line)
            if (picture != null) {
                val png = ByteArrayOutputStream().also { ImageIO.write(picture, "png", it) }.toByteArray()
                doc.createParagraph().createRun().addPicture(
                    ByteArrayInputStream(png), Document.PICTURE_TYPE_PNG, "scan.png", Units.toEMU(480.0), Units.toEMU(330.0)
                )
            }
            file.outputStream().use { doc.write(it) }
        }
    }

    /**
     * A Word 97-2003 (.doc) file, byte by byte: no library here can write one from nothing.
     * It holds the smallest set of parts Word's format needs: the file header with where
     * things are, the text, one style ("Normal"), an empty font list, one section and the list
     * of text pieces.
     */
    fun doc(lines: List<String>): ByteArray {
        val text = (lines.joinToString("\r") + "\r").toByteArray(Charsets.ISO_8859_1)
        val textAt = 1024

        // The table stream: style sheet, empty font list, document settings (all zero), text pieces.
        val table = ByteArray(4096)
        var at = 0
        val styleSheetAt = at
        le16(table, at, 18)
        le16(table, at + 2, 1) // one style
        le16(table, at + 4, 10) // size of each style's fixed part
        le16(table, at + 6, 1)
        le16(table, at + 8, 0x5B)
        le16(table, at + 10, 15)
        at += 20
        val name = "Normal"
        val style = ByteArray(10 + 2 + (name.length + 1) * 2 + 4 + 2)
        le16(style, 0, 0) // style id 0: Normal
        le16(style, 2, 0xFFF1) // a paragraph style, based on nothing
        le16(style, 4, 0x0002) // two property lists follow
        le16(style, 6, style.size)
        le16(style, 10, name.length)
        name.forEachIndexed { i, c -> le16(style, 12 + i * 2, c.code) }
        val lists = 12 + (name.length + 1) * 2
        le16(style, lists, 2) // paragraph properties: just the style number (0)
        le16(style, lists + 4, 0) // character properties: none
        le16(table, at, style.size)
        style.copyInto(table, at + 2)
        at += 2 + style.size
        val styleSheetSize = at - styleSheetAt
        val fontsAt = at
        at += 4
        val settingsAt = at
        val settingsSize = 600
        at += settingsSize
        // One section covering all the text, with default page settings.
        val sectionsAt = at
        le32(table, at, 0)
        le32(table, at + 4, text.size)
        le32(table, at + 10, -1)
        val sectionsSize = 20
        at += sectionsSize
        // Where the list of character formatting is: one page of it, at 512-byte page 4 of the main stream.
        val runsAt = at
        le32(table, at, textAt)
        le32(table, at + 4, textAt + text.size)
        le32(table, at + 8, RUNS_PAGE)
        val runsSize = 12
        at += runsSize
        val piecesAt = at
        table[at] = 2
        le32(table, at + 1, 16)
        le32(table, at + 5, 0)
        le32(table, at + 9, text.size)
        le16(table, at + 13, 0)
        le32(table, at + 15, (textAt * 2) or 0x40000000) // one byte per character
        le16(table, at + 19, 0)
        val piecesSize = 21

        // The main stream: header, then the text.
        val main = ByteArray(maxOf(4096, textAt + text.size + 512))
        le16(main, 0, 0xA5EC)
        le16(main, 2, 0x00C1)
        le16(main, 6, 0x0409)
        le16(main, 10, 0x0200) // the table stream is "1Table"
        le16(main, 12, 0x00BF)
        le32(main, 24, textAt)
        le32(main, 28, textAt + text.size)
        le16(main, 32, 14)
        le16(main, 62, 22)
        le32(main, 64, main.size)
        le32(main, 76, text.size)
        le16(main, 152, 93)
        fun place(index: Int, where: Int, size: Int) {
            le32(main, 154 + index * 8, where)
            le32(main, 158 + index * 8, size)
        }
        place(0, styleSheetAt, styleSheetSize)
        place(1, styleSheetAt, styleSheetSize)
        place(6, sectionsAt, sectionsSize)
        place(12, runsAt, runsSize)
        place(15, fontsAt, 4)
        place(31, settingsAt, settingsSize)
        place(33, piecesAt, piecesSize)
        text.copyInto(main, textAt)
        // The page of character formatting: one run covering all the text, with no formatting of its own.
        val runs = RUNS_PAGE * 512
        le32(main, runs, textAt)
        le32(main, runs + 4, textAt + text.size)
        main[runs + 511] = 1

        POIFSFileSystem().use { fs ->
            fs.root.createDocument("WordDocument", ByteArrayInputStream(main))
            fs.root.createDocument("1Table", ByteArrayInputStream(table))
            return ByteArrayOutputStream().also { fs.writeFilesystem(it) }.toByteArray()
        }
    }

    private const val RUNS_PAGE = 4

    private fun rtf(lines: List<String>): String =
        "{\\rtf1\\ansi\\deff0{\\fonttbl{\\f0 Arial;}}\\f0\\fs24 " + lines.joinToString("\\par\n") + "\\par}"

    // ---------------------------------------------------------------- OpenDocument

    private const val ODF_NS = "xmlns:office=\"urn:oasis:names:tc:opendocument:xmlns:office:1.0\" " +
        "xmlns:text=\"urn:oasis:names:tc:opendocument:xmlns:text:1.0\" " +
        "xmlns:table=\"urn:oasis:names:tc:opendocument:xmlns:table:1.0\" " +
        "xmlns:draw=\"urn:oasis:names:tc:opendocument:xmlns:drawing:1.0\" " +
        "xmlns:meta=\"urn:oasis:names:tc:opendocument:xmlns:meta:1.0\""

    private fun odtContent(lines: List<String>): String =
        "<office:text>" + lines.joinToString("") { "<text:p>$it</text:p>" } + "</office:text>"

    private fun odsContent(sheets: Int, lines: List<String>): String = "<office:spreadsheet>" + (1..sheets).joinToString("") { n ->
        "<table:table table:name=\"Sheet$n\">" + lines.joinToString("") { line ->
            "<table:table-row><table:table-cell office:value-type=\"string\"><text:p>01-04-2026</text:p></table:table-cell>" +
                "<table:table-cell office:value-type=\"string\"><text:p>$line</text:p></table:table-cell></table:table-row>"
        } + "</table:table>"
    } + "</office:spreadsheet>"

    private fun odpContent(slides: Int, lines: List<String>): String = "<office:presentation>" + (1..slides).joinToString("") { n ->
        "<draw:page draw:name=\"page$n\"><draw:frame><draw:text-box><text:p>Slide $n</text:p>" +
            lines.joinToString("") { "<text:p>$it</text:p>" } + "</draw:text-box></draw:frame></draw:page>"
    } + "</office:presentation>"

    /** An OpenDocument file: a zip whose first entry, stored as it is, names the type. */
    private fun odf(file: File, mime: String, body: String, pages: Int = 1) {
        ZipOutputStream(file.outputStream()).use { zip ->
            val type = mime.toByteArray(Charsets.US_ASCII)
            zip.putNextEntry(ZipEntry("mimetype").apply {
                method = ZipEntry.STORED
                size = type.size.toLong()
                compressedSize = type.size.toLong()
                crc = CRC32().also { it.update(type) }.value
            })
            zip.write(type)
            zip.closeEntry()
            fun entry(name: String, text: String) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(text.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
            entry(
                "META-INF/manifest.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><manifest:manifest xmlns:manifest=\"urn:oasis:names:tc:opendocument:xmlns:manifest:1.0\">" +
                    "<manifest:file-entry manifest:full-path=\"/\" manifest:media-type=\"$mime\"/>" +
                    "<manifest:file-entry manifest:full-path=\"content.xml\" manifest:media-type=\"text/xml\"/>" +
                    "<manifest:file-entry manifest:full-path=\"meta.xml\" manifest:media-type=\"text/xml\"/></manifest:manifest>"
            )
            entry(
                "content.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-content $ODF_NS office:version=\"1.2\"><office:body>$body</office:body></office:document-content>"
            )
            entry(
                "meta.xml",
                "<?xml version=\"1.0\" encoding=\"UTF-8\"?><office:document-meta $ODF_NS office:version=\"1.2\"><office:meta>" +
                    "<meta:document-statistic meta:page-count=\"$pages\"/></office:meta></office:document-meta>"
            )
        }
    }

    // ---------------------------------------------------------------- spreadsheets and mail

    private fun fillSheets(book: Workbook, file: File) {
        for (n in 1..2) {
            val sheet = book.createSheet("Sheet$n")
            LINES.forEachIndexed { r, line ->
                val row = sheet.createRow(r)
                row.createCell(0).setCellValue("01-04-2026")
                row.createCell(1).setCellValue(line)
                row.createCell(2).setCellValue(250.0)
            }
        }
        file.outputStream().use { book.write(it) }
    }

    private fun eml(lines: List<String>): String = listOf(
        "From: Sample Sender <sender@example.invalid>",
        "To: Sample Person <person@example.invalid>",
        "Subject: Sample quarterly statement",
        "Date: Wed, 15 Apr 2026 10:30:00 +0530",
        "Message-ID: <sample-1@example.invalid>",
        "MIME-Version: 1.0",
        "Content-Type: text/plain; charset=us-ascii",
        "",
        lines.joinToString("\r\n"),
        ""
    ).joinToString("\r\n")

    /** An Outlook message (.msg), part by part: subject, body, sender and one recipient. */
    fun msg(subject: String, lines: List<String>): ByteArray {
        fun put(dir: DirectoryEntry, id: String, value: String) {
            dir.createDocument("__substg1.0_${id}001F", ByteArrayInputStream(value.toByteArray(Charsets.UTF_16LE)))
        }
        POIFSFileSystem().use { fs ->
            val root = fs.root
            put(root, "001A", "IPM.Note")
            put(root, "0037", subject)
            put(root, "1000", lines.joinToString("\r\n"))
            put(root, "0C1A", "Sample Sender")
            put(root, "0C1F", "sender@example.invalid")
            put(root, "0E04", "Sample Person")
            root.createDocument("__properties_version1.0", ByteArrayInputStream(ByteArray(32)))
            val to = root.createDirectory("__recip_version1.0_#00000000")
            put(to, "3001", "Sample Person")
            put(to, "39FE", "person@example.invalid")
            to.createDocument("__properties_version1.0", ByteArrayInputStream(ByteArray(8)))
            root.createDirectory("__nameid_version1.0")
            return ByteArrayOutputStream().also { fs.writeFilesystem(it) }.toByteArray()
        }
    }

    private fun le16(b: ByteArray, at: Int, value: Int) {
        b[at] = value.toByte()
        b[at + 1] = (value shr 8).toByte()
    }

    private fun le32(b: ByteArray, at: Int, value: Int) {
        le16(b, at, value and 0xFFFF)
        le16(b, at + 2, value ushr 16)
    }
}
