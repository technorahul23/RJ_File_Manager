// Copied from Family Vault vault/src/main/java/com/familyvault/app/SheetReader.kt at commit ae75b70;
// changes: package name; android.util.Xml.newPullParser() -> org.kxml2.io.KXmlParser (same
// XmlPullParser interface).
package familyvault.core

import jxl.Workbook
import jxl.WorkbookSettings
import jxl.read.biff.BiffException
import jxl.read.biff.PasswordException
import org.kxml2.io.KXmlParser
import org.xmlpull.v1.XmlPullParser
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.io.Reader
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.Locale
import java.util.zip.ZipFile

/**
 * Reads spreadsheets as plain text, every sheet and every row (spec section 3a):
 * `.xlsx`, `.xls` and `.csv`. The format is taken from the file's first bytes, not its
 * name, because bank "xls" downloads are often really a web page, Excel 2003 XML or plain
 * text. Old binary `.xls` (BIFF) is read with JExcelApi; everything else with Android's own
 * zip and XML tools, so those add nothing to the app's size.
 *
 * Read-only. Counts sheets, rows and words; text goes only to [ReadControl.text], if set.
 */
class SheetReader {

    private enum class Format { XLSX, BIFF, XML, HTML, TEXT, LOCKED, UNKNOWN }

    fun read(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        val format = try {
            sniff(file)
        } catch (e: IOException) {
            Format.UNKNOWN
        }
        tally.format = format.name.lowercase(Locale.ROOT)
        return when (format) {
            Format.XLSX -> readXlsx(file, tally, from, control)
            Format.BIFF -> readBiff(file, tally, from, control)
            Format.XML -> readSpreadsheetMl(file, tally, from, control)
            Format.HTML -> readHtml(file, tally, from, control)
            Format.TEXT -> readCsv(file, tally, from, control)
            Format.LOCKED -> {
                tally.units = 0
                ReadResult.Finished(ReadStatus.LOCKED)
            }
            Format.UNKNOWN -> {
                tally.units = 0
                ReadResult.Finished(ReadStatus.DAMAGED)
            }
        }
    }

    // ---------------------------------------------------------------- telling formats apart

    private fun sniff(file: File): Format {
        val head = ByteArray(SNIFF_BYTES)
        val n = FileInputStream(file).use { readFully(it, head) }
        if (n <= 0) return Format.UNKNOWN
        if (startsWith(head, n, ZIP_MAGIC)) return Format.XLSX
        if (startsWith(head, n, OLE2_MAGIC)) {
            // A password-protected .xlsx is an OLE2 container holding these streams.
            return if (containsUtf16(file, "EncryptedPackage")) Format.LOCKED else Format.BIFF
        }
        val text = decodeHead(head, n).trimStart().lowercase(Locale.ROOT)
        return when {
            "urn:schemas-microsoft-com:office:spreadsheet" in text && "<workbook" in text -> Format.XML
            "<html" in text || "<table" in text || text.startsWith("<!doctype html") -> Format.HTML
            text.isBlank() -> Format.UNKNOWN
            else -> Format.TEXT
        }
    }

    // ---------------------------------------------------------------- .xlsx (Office Open XML)

    private class SheetRef(val path: String?, val isWorksheet: Boolean)

    private fun readXlsx(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        val zip = try {
            ZipFile(file)
        } catch (e: IOException) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        zip.use {
            val workbookPath = officeDocumentPath(zip) ?: "xl/workbook.xml"
            val workbookDir = workbookPath.substringBeforeLast('/', "")
            val rels = relationships(zip, relsPathFor(workbookPath))
            var date1904 = false
            val sheetIds = mutableListOf<String?>()
            try {
                forEachStart(zip, workbookPath) { parser ->
                    when (localName(parser)) {
                        "workbookPr" -> date1904 = attribute(parser, "date1904").let { it == "1" || it == "true" }
                        "sheet" -> sheetIds += relationshipId(parser)
                    }
                }
            } catch (e: Exception) {
                tally.units = 0
                return ReadResult.Finished(ReadStatus.DAMAGED)
            }
            val sheets = sheetIds.map { id ->
                val rel = id?.let { rels[it] }
                SheetRef(rel?.let { resolve(workbookDir, it.second) }, rel?.first?.endsWith("/worksheet") == true)
            }
            tally.units = sheets.size
            if (sheets.isEmpty()) return ReadResult.Finished(ReadStatus.DAMAGED)

            val sharedPath = rels.values.firstOrNull { it.first.endsWith("/sharedStrings") }
                ?.let { resolve(workbookDir, it.second) } ?: "$workbookDir/sharedStrings.xml"
            val stylesPath = rels.values.firstOrNull { it.first.endsWith("/styles") }
                ?.let { resolve(workbookDir, it.second) } ?: "$workbookDir/styles.xml"
            val shared = runCatching { sharedStrings(zip, sharedPath) }.getOrDefault(emptyList())
            val dateStyles = runCatching { dateStyles(zip, stylesPath) }.getOrDefault(emptySet())

            for (index in from until sheets.size) {
                if (control.shouldStop()) return ReadResult.Paused(index)
                if (!control.beforeUnit(index)) {
                    tally.failedUnits++
                    control.afterUnit(index + 1, tally)
                    continue
                }
                val sheet = sheets[index]
                val path = sheet.path
                val ok = when {
                    path == null || zip.getEntry(path) == null -> false
                    // A chart sheet holds no cells: read, with nothing in it.
                    !sheet.isWorksheet -> true
                    else -> runCatching { readWorksheet(zip, path, shared, dateStyles, date1904, tally, index, control) }.isSuccess
                }
                if (ok) tally.unitsRead++ else tally.failedUnits++
                control.afterUnit(index + 1, tally)
            }
            return finished(tally)
        }
    }

    /** One pass over a worksheet: each cell's value as text (shared strings looked up, dates as dates), each row counted. */
    private fun readWorksheet(
        zip: ZipFile, path: String, shared: List<String>, dateStyles: Set<Int>, date1904: Boolean,
        tally: ReadTally, unit: Int, control: ReadControl
    ) {
        val entry = zip.getEntry(path) ?: throw IOException("missing sheet")
        val rows = RowCollector(tally, unit, control)
        LimitedInputStream(zip.getInputStream(entry), MAX_PART_BYTES).use { input ->
            val parser = newParser(input)
            var cellType = "n"
            var cellStyle = -1
            var value: StringBuilder? = null
            var capture = false
            var inPhonetic = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (localName(parser)) {
                        "row" -> rows.startRow()
                        "c" -> {
                            cellType = attribute(parser, "t") ?: "n"
                            cellStyle = attribute(parser, "s")?.toIntOrNull() ?: -1
                            value = null
                        }
                        "v" -> {
                            value = StringBuilder()
                            capture = true
                        }
                        "is" -> value = StringBuilder()
                        "t" -> capture = value != null
                        "rPh" -> inPhonetic = true
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (capture && !inPhonetic) value?.append(parser.text)
                    XmlPullParser.END_TAG -> when (localName(parser)) {
                        "v", "t" -> capture = false
                        "rPh" -> inPhonetic = false
                        "c" -> {
                            value?.let { rows.cell(cellText(it.toString(), cellType, cellStyle, shared, dateStyles, date1904)) }
                            value = null
                        }
                        "row" -> rows.endRow()
                    }
                }
                event = parser.next()
            }
        }
        rows.finish()
    }

    private fun cellText(
        raw: String, type: String, style: Int, shared: List<String>, dateStyles: Set<Int>, date1904: Boolean
    ): String = when (type) {
        "s" -> raw.trim().toIntOrNull()?.let { shared.getOrNull(it) } ?: ""
        "b" -> if (raw.trim() == "1") "TRUE" else "FALSE"
        "str", "inlineStr", "e", "d" -> raw
        else -> {
            val number = raw.trim()
            if (style in dateStyles) number.toDoubleOrNull()?.let { excelDate(it, date1904) } ?: number else number
        }
    }

    /** Where the workbook part is, from the package's own relationships. */
    private fun officeDocumentPath(zip: ZipFile): String? =
        relationships(zip, "_rels/.rels").values.firstOrNull { it.first.endsWith("/officeDocument") }
            ?.let { resolve("", it.second) }

    /** Relationship id → (type, target) from a .rels part; empty when the part is missing or broken. */
    private fun relationships(zip: ZipFile, path: String): Map<String, Pair<String, String>> {
        val out = mutableMapOf<String, Pair<String, String>>()
        if (zip.getEntry(path) == null) return out
        runCatching {
            forEachStart(zip, path) { parser ->
                if (localName(parser) == "Relationship") {
                    val id = attribute(parser, "Id")
                    val target = attribute(parser, "Target")
                    if (id != null && target != null && attribute(parser, "TargetMode") != "External") {
                        out[id] = (attribute(parser, "Type") ?: "") to target
                    }
                }
            }
        }
        return out
    }

    /** The shared strings table; rich-text runs joined, phonetic hints left out. */
    private fun sharedStrings(zip: ZipFile, path: String): List<String> {
        val entry = zip.getEntry(path) ?: return emptyList()
        val out = ArrayList<String>()
        LimitedInputStream(zip.getInputStream(entry), MAX_PART_BYTES).use { input ->
            val parser = newParser(input)
            var item: StringBuilder? = null
            var inText = false
            var inPhonetic = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (localName(parser)) {
                        "si" -> item = StringBuilder()
                        "t" -> inText = true
                        "rPh" -> inPhonetic = true
                    }
                    XmlPullParser.TEXT, XmlPullParser.CDSECT -> if (inText && !inPhonetic) item?.append(parser.text)
                    XmlPullParser.END_TAG -> when (localName(parser)) {
                        "t" -> inText = false
                        "rPh" -> inPhonetic = false
                        "si" -> {
                            out += item?.toString() ?: ""
                            item = null
                        }
                    }
                }
                event = parser.next()
            }
        }
        return out
    }

    /** Indexes into cellXfs whose number format shows a date or time. */
    private fun dateStyles(zip: ZipFile, path: String): Set<Int> {
        val entry = zip.getEntry(path) ?: return emptySet()
        val custom = mutableMapOf<Int, String>()
        val xfFormats = mutableListOf<Int>()
        LimitedInputStream(zip.getInputStream(entry), MAX_PART_BYTES).use { input ->
            val parser = newParser(input)
            var inCellXfs = false
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (localName(parser)) {
                        "numFmt" -> {
                            val id = attribute(parser, "numFmtId")?.toIntOrNull()
                            val code = attribute(parser, "formatCode")
                            if (id != null && code != null) custom[id] = code
                        }
                        "cellXfs" -> inCellXfs = true
                        "xf" -> if (inCellXfs) xfFormats += attribute(parser, "numFmtId")?.toIntOrNull() ?: 0
                    }
                    XmlPullParser.END_TAG -> if (localName(parser) == "cellXfs") inCellXfs = false
                }
                event = parser.next()
            }
        }
        return xfFormats.indices.filter { i ->
            val id = xfFormats[i]
            val code = custom[id]
            if (code != null) isDateFormat(code) else id in BUILT_IN_DATE_FORMATS
        }.toSet()
    }

    // ---------------------------------------------------------------- .xls (binary, BIFF)

    private fun readBiff(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        val settings = WorkbookSettings().apply {
            // No console warnings (they could name cells), no drawings, no forced garbage collection.
            setSuppressWarnings(true)
            setDrawingsDisabled(true)
            setGCDisabled(true)
            setCellValidationDisabled(true)
            setAutoFilterDisabled(true)
            setPropertySets(false)
            // BIFF8 8-bit text is Latin-1; Android's default (UTF-8) would garble it.
            setEncoding(Charsets.ISO_8859_1.name())
            // The same number text on every phone.
            setLocale(Locale.US)
        }
        val workbook = try {
            Workbook.getWorkbook(file, settings)
        } catch (e: PasswordException) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.LOCKED)
        } catch (e: BiffException) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        } catch (e: Exception) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        } catch (e: OutOfMemoryError) {
            // Too large for this phone's memory: not read, never a crash.
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        try {
            tally.units = workbook.numberOfSheets
            if (tally.units <= 0) return ReadResult.Finished(ReadStatus.DAMAGED)
            for (index in from until tally.units) {
                if (control.shouldStop()) return ReadResult.Paused(index)
                if (!control.beforeUnit(index)) {
                    tally.failedUnits++
                    control.afterUnit(index + 1, tally)
                    continue
                }
                val ok = runCatching {
                    val sheet = workbook.getSheet(index)
                    val rows = RowCollector(tally, index, control)
                    for (r in 0 until sheet.rows) {
                        rows.startRow()
                        for (cell in sheet.getRow(r)) rows.cell(cell.contents ?: "")
                        rows.endRow()
                    }
                    rows.finish()
                }.isSuccess
                if (ok) tally.unitsRead++ else tally.failedUnits++
                control.afterUnit(index + 1, tally)
            }
            return finished(tally)
        } finally {
            workbook.close()
        }
    }

    // ---------------------------------------------------------------- Excel 2003 XML (SpreadsheetML)

    private fun readSpreadsheetMl(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        // First pass: how many worksheets there are, so "sheets read of total" is known.
        val total = try {
            var count = 0
            LimitedInputStream(FileInputStream(file), MAX_PART_BYTES).use { input ->
                walk(newParser(input)) { parser -> if (localName(parser) == "Worksheet") count++ }
            }
            count
        } catch (e: Exception) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        tally.units = total
        if (total == 0) return ReadResult.Finished(ReadStatus.DAMAGED)
        var index = -1
        var rows: RowCollector? = null
        var data: StringBuilder? = null
        var counted = from
        try {
            LimitedInputStream(FileInputStream(file), MAX_PART_BYTES).use { input ->
                val parser = newParser(input)
                var event = parser.eventType
                while (event != XmlPullParser.END_DOCUMENT) {
                    when (event) {
                        XmlPullParser.START_TAG -> when (localName(parser)) {
                            "Worksheet" -> {
                                index++
                                rows = null
                                if (index >= from) {
                                    if (control.shouldStop()) return ReadResult.Paused(index)
                                    if (control.beforeUnit(index)) {
                                        rows = RowCollector(tally, index, control)
                                    } else {
                                        tally.failedUnits++
                                        counted++
                                        control.afterUnit(index + 1, tally)
                                    }
                                }
                            }
                            "Row" -> rows?.startRow()
                            "Data" -> data = StringBuilder()
                        }
                        XmlPullParser.TEXT, XmlPullParser.CDSECT -> data?.append(parser.text)
                        XmlPullParser.END_TAG -> when (localName(parser)) {
                            "Data" -> {
                                rows?.cell(data?.toString() ?: "")
                                data = null
                            }
                            "Row" -> rows?.endRow()
                            "Worksheet" -> rows?.let {
                                it.finish()
                                tally.unitsRead++
                                counted++
                                control.afterUnit(index + 1, tally)
                                rows = null
                            }
                        }
                    }
                    event = parser.next()
                }
            }
        } catch (e: Exception) {
            // Whatever was not reached could not be read.
        }
        tally.failedUnits += (total - counted).coerceAtLeast(0)
        return finished(tally)
    }

    // ---------------------------------------------------------------- "xls" that is a web page

    private fun readHtml(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        val total = try {
            var tables = 0
            scanHtml(file, onTableStart = { depth -> if (depth == 1) tables++ })
            tables
        } catch (e: Exception) {
            tally.units = 0
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        if (total == 0) {
            // No table at all: the page's words are its one sheet.
            tally.units = 1
            if (from > 0) return finished(tally)
            if (control.shouldStop()) return ReadResult.Paused(0)
            if (!control.beforeUnit(0)) {
                tally.failedUnits = 1
                control.afterUnit(1, tally)
                return finished(tally)
            }
            val rows = RowCollector(tally, 0, control)
            val ok = runCatching {
                scanHtml(file, onLooseText = { text ->
                    rows.startRow()
                    rows.cell(text)
                    rows.endRow()
                })
            }.isSuccess
            rows.finish()
            if (ok) tally.unitsRead = 1 else tally.failedUnits = 1
            control.afterUnit(1, tally)
            return finished(tally)
        }

        // Each top-level table is one sheet; tables nested inside it belong to it.
        tally.units = total
        var index = -1
        var rows: RowCollector? = null
        var counted = from
        var stoppedAt = -1
        try {
            scanHtml(
                file,
                onTableStart = { depth ->
                    if (depth == 1 && stoppedAt < 0) {
                        index++
                        if (index >= from) {
                            if (control.shouldStop()) {
                                stoppedAt = index
                            } else if (control.beforeUnit(index)) {
                                rows = RowCollector(tally, index, control)
                            } else {
                                tally.failedUnits++
                                counted++
                                control.afterUnit(index + 1, tally)
                            }
                        }
                    }
                },
                onTableEnd = { depth ->
                    if (depth == 0) rows?.let {
                        it.finish()
                        tally.unitsRead++
                        counted++
                        control.afterUnit(index + 1, tally)
                        rows = null
                    }
                },
                onRowStart = { rows?.startRow() },
                onRowEnd = { rows?.endRow() },
                onCell = { text -> rows?.cell(text) }
            )
        } catch (e: Exception) {
            // Whatever was not reached could not be read.
        }
        if (stoppedAt >= 0) return ReadResult.Paused(stoppedAt)
        tally.failedUnits += (total - counted).coerceAtLeast(0)
        return finished(tally)
    }

    /**
     * Walks an HTML file tag by tag without a full HTML parser: tables, rows and cells,
     * with scripts, styles and comments skipped and entities decoded.
     */
    private fun scanHtml(
        file: File,
        onTableStart: (depth: Int) -> Unit = {},
        onTableEnd: (depth: Int) -> Unit = {},
        onRowStart: () -> Unit = {},
        onRowEnd: () -> Unit = {},
        onCell: (String) -> Unit = {},
        onLooseText: (String) -> Unit = {}
    ) {
        openText(file).use { reader ->
            var depth = 0
            var cell: StringBuilder? = null
            var rowOpen = false
            val loose = StringBuilder()
            val text = StringBuilder()
            var skipUntil: String? = null
            fun endCell() {
                cell?.let { onCell(collapse(decodeEntities(it.toString()))) }
                cell = null
            }
            fun endRow() {
                endCell()
                if (rowOpen) onRowEnd()
                rowOpen = false
            }
            var ch = reader.read()
            while (ch != -1) {
                if (ch != '<'.code) {
                    text.append(ch.toChar())
                    ch = reader.read()
                    continue
                }
                // The text before this tag belongs to the open cell, or to the page outside tables.
                if (skipUntil == null) {
                    val open = cell
                    if (open != null) open.append(text) else if (depth == 0) loose.append(text).append(' ')
                }
                text.setLength(0)
                // The tag up to '>'; anything past MAX_TAG_CHARS is skipped, not taken as text.
                val tag = StringBuilder()
                var last = ' '
                var beforeLast = ' '
                ch = reader.read()
                while (ch != -1 && ch != '>'.code) {
                    if (tag.length < MAX_TAG_CHARS) tag.append(ch.toChar())
                    beforeLast = last
                    last = ch.toChar()
                    ch = reader.read()
                }
                if (tag.startsWith("!--")) {
                    // A comment may contain '>': it ends only at "-->".
                    while (ch != -1 && !(beforeLast == '-' && last == '-')) {
                        beforeLast = last
                        last = ch.toChar()
                        ch = reader.read()
                        while (ch != -1 && ch != '>'.code) {
                            beforeLast = last
                            last = ch.toChar()
                            ch = reader.read()
                        }
                    }
                    ch = reader.read()
                    continue
                }
                val raw = tag.toString().trim()
                val closing = raw.startsWith("/")
                val name = raw.removePrefix("/").takeWhile { !it.isWhitespace() && it != '/' }.lowercase(Locale.ROOT)
                val skip = skipUntil
                if (skip != null) {
                    if (closing && name == skip) skipUntil = null
                } else when (name) {
                    "script", "style" -> if (!closing && !raw.endsWith("/")) skipUntil = name
                    "table" -> if (closing) {
                        if (depth > 0) {
                            if (depth == 1) endRow()
                            depth--
                            onTableEnd(depth)
                        }
                    } else {
                        depth++
                        onTableStart(depth)
                    }
                    "tr" -> if (depth > 0) {
                        endRow()
                        if (!closing) {
                            onRowStart()
                            rowOpen = true
                        }
                    }
                    "td", "th" -> if (depth > 0) {
                        endCell()
                        if (!closing) {
                            if (!rowOpen) {
                                onRowStart()
                                rowOpen = true
                            }
                            cell = StringBuilder()
                        }
                    }
                    "br", "p", "div", "li" -> cell?.append(' ')
                }
                ch = reader.read()
            }
            if (skipUntil == null && depth == 0) loose.append(text)
            if (loose.isNotBlank()) onLooseText(collapse(decodeEntities(loose.toString())))
        }
    }

    // ---------------------------------------------------------------- CSV (and text "xls")

    private fun readCsv(file: File, tally: ReadTally, from: Int, control: ReadControl): ReadResult {
        tally.units = 1
        if (from > 0) return finished(tally)
        if (control.shouldStop()) return ReadResult.Paused(0)
        if (!control.beforeUnit(0)) {
            tally.failedUnits = 1
            control.afterUnit(1, tally)
            return finished(tally)
        }
        val ok = runCatching {
            val delimiter = openText(file).use { detectDelimiter(it) }
            openText(file).use { reader -> parseCsv(reader, delimiter, RowCollector(tally, 0, control)) }
        }.isSuccess
        if (ok) tally.unitsRead = 1 else tally.failedUnits = 1
        control.afterUnit(1, tally)
        return finished(tally)
    }

    /** RFC 4180: quoted fields may hold the delimiter, line breaks and doubled quotes. */
    private fun parseCsv(reader: Reader, delimiter: Char, rows: RowCollector) {
        val field = StringBuilder()
        var inQuotes = false
        var rowOpen = false
        var ch = reader.read()
        while (ch != -1) {
            val c = ch.toChar()
            if (!rowOpen) {
                rows.startRow()
                rowOpen = true
            }
            if (inQuotes) {
                if (c == '"') {
                    val next = reader.read()
                    if (next == '"'.code) {
                        field.append('"')
                    } else {
                        // The closing quote: look at the next character as an ordinary one.
                        inQuotes = false
                        ch = next
                        continue
                    }
                } else {
                    field.append(c)
                }
            } else when (c) {
                '"' -> if (field.isEmpty()) inQuotes = true else field.append(c)
                delimiter -> {
                    rows.cell(field.toString())
                    field.setLength(0)
                }
                '\r' -> Unit
                '\n' -> {
                    rows.cell(field.toString())
                    field.setLength(0)
                    rows.endRow()
                    rowOpen = false
                }
                else -> field.append(c)
            }
            ch = reader.read()
        }
        if (rowOpen) {
            rows.cell(field.toString())
            rows.endRow()
        }
        rows.finish()
    }

    /** The delimiter used most outside quotes in the first lines: comma, semicolon, tab or pipe. */
    private fun detectDelimiter(reader: Reader): Char {
        val counts = IntArray(DELIMITERS.size)
        var inQuotes = false
        var lines = 0
        var read = 0
        var ch = reader.read()
        while (ch != -1 && lines < SNIFF_LINES && read < SNIFF_CHARS) {
            val c = ch.toChar()
            when {
                c == '"' -> inQuotes = !inQuotes
                !inQuotes && c == '\n' -> lines++
                !inQuotes -> DELIMITERS.indexOf(c).let { if (it >= 0) counts[it]++ }
            }
            read++
            ch = reader.read()
        }
        val best = counts.indices.maxByOrNull { counts[it] } ?: 0
        return if (counts[best] > 0) DELIMITERS[best] else ','
    }

    // ---------------------------------------------------------------- shared helpers

    /**
     * Counts rows and words for one sheet. When the caller keeps text, it is passed on in
     * parts of [TEXT_ROWS] rows, so a huge sheet never sits in memory whole.
     */
    private class RowCollector(private val tally: ReadTally, private val unit: Int, control: ReadControl) {
        private val sink = control.text
        private val buffer = if (sink != null) StringBuilder() else null
        private var rowHasText = false
        private var firstCell = true
        private var bufferedRows = 0

        fun startRow() {
            rowHasText = false
            firstCell = true
        }

        fun cell(text: String) {
            val value = text.trim()
            if (value.isNotEmpty()) {
                rowHasText = true
                tally.words += Ocr.wordCount(value)
            }
            buffer?.let {
                if (!firstCell) it.append('\t')
                it.append(value)
            }
            firstCell = false
        }

        fun endRow() {
            if (rowHasText) tally.rows++
            buffer?.append('\n')
            if (++bufferedRows >= TEXT_ROWS) flush()
            rowHasText = false
            firstCell = true
        }

        fun finish() = flush()

        private fun flush() {
            val b = buffer ?: return
            if (b.isNotBlank()) sink?.invoke(unit, b.toString())
            b.setLength(0)
            bufferedRows = 0
        }
    }

    /** Read in full only when every sheet was; a half-read workbook is never marked done. */
    private fun finished(tally: ReadTally): ReadResult.Finished = ReadResult.Finished(
        when {
            tally.complete -> ReadStatus.READ
            tally.units > 0 -> ReadStatus.PARTLY
            else -> ReadStatus.DAMAGED
        }
    )

    private fun newParser(input: InputStream): XmlPullParser = KXmlParser().apply {
        setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
        setInput(input, null)
    }

    /** Calls [onStart] for every start tag of a zip part. */
    private fun forEachStart(zip: ZipFile, path: String, onStart: (XmlPullParser) -> Unit) {
        val entry = zip.getEntry(path) ?: throw IOException("missing part")
        LimitedInputStream(zip.getInputStream(entry), MAX_PART_BYTES).use { input -> walk(newParser(input), onStart) }
    }

    private fun walk(parser: XmlPullParser, onStart: (XmlPullParser) -> Unit) {
        var event = parser.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) onStart(parser)
            event = parser.next()
        }
    }

    /** Opens a text file with the right character set: BOM, then strict UTF-8, then the page's own charset, then Windows-1252. */
    private fun openText(file: File): BufferedReader {
        val head = ByteArray(CHARSET_SNIFF_BYTES)
        val n = FileInputStream(file).use { readFully(it, head) }
        val (charset, bom) = charsetOf(head, maxOf(n, 0))
        val input = FileInputStream(file)
        var skipped = 0L
        while (skipped < bom) {
            val s = input.skip(bom - skipped)
            if (s <= 0) break
            skipped += s
        }
        val decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE)
        return BufferedReader(InputStreamReader(input, decoder))
    }

    companion object {
        private const val SNIFF_BYTES = 4096
        private const val CHARSET_SNIFF_BYTES = 64 * 1024
        private const val SNIFF_LINES = 20
        private const val SNIFF_CHARS = 64 * 1024
        private const val TEXT_ROWS = 500
        private const val MAX_TAG_CHARS = 4096
        /** No part of a spreadsheet is unpacked beyond this, so a "zip bomb" cannot fill memory or run for hours. */
        private const val MAX_PART_BYTES = 512L * 1024 * 1024
        private val DELIMITERS = charArrayOf(',', ';', '\t', '|')
        private val ZIP_MAGIC = byteArrayOf(0x50, 0x4B, 0x03, 0x04)
        private val OLE2_MAGIC = byteArrayOf(
            0xD0.toByte(), 0xCF.toByte(), 0x11, 0xE0.toByte(), 0xA1.toByte(), 0xB1.toByte(), 0x1A, 0xE1.toByte()
        )

        /**
         * Must run before any JExcelApi class is used (the app does it at start): JExcelApi
         * picks its logger once, and its default name for UTF-16 text is not on every Android.
         */
        fun prepareJxl() {
            System.setProperty("logger", SilentJxlLogger::class.java.name)
            System.setProperty("jxl.nowarnings", "true")
            jxl.biff.StringHelper.UNICODE_ENCODING = Charsets.UTF_16LE.name()
        }

        /** True when JExcelApi cannot write anything to the system log. */
        fun jxlIsSilent(): Boolean = jxl.common.Logger.getLogger(SheetReader::class.java) is SilentJxlLogger

        /** Excel's built-in number formats that show dates or times (27-36 and 50-58 are East Asian dates). */
        private val BUILT_IN_DATE_FORMATS = (14..22).toSet() + (27..36) + (45..47) + (50..58)

        /** True when a custom number format shows a date or time. Quoted text, escapes, padding, colours and locales are ignored. */
        fun isDateFormat(code: String): Boolean {
            var cleaned = code
                .replace(Regex("\"[^\"]*\""), "")
                .replace(Regex("\\\\."), "")
                .replace(Regex("[_*]."), "")
            // Elapsed time such as [h]:mm counts as time; colours, conditions and locales such as [Red] or [$-409] do not.
            if (Regex("\\[[hHmMsS]+\\]").containsMatchIn(cleaned)) return true
            cleaned = cleaned.replace(Regex("\\[[^\\]]*\\]"), "")
            val firstSection = cleaned.split(';').first().lowercase(Locale.ROOT).replace("general", "")
            return firstSection.any { it == 'd' || it == 'm' || it == 'y' || it == 'h' || it == 's' }
        }

        /** An Excel serial date as text. The 1900 system counts a 29 February 1900 that never was. */
        fun excelDate(serial: Double, date1904: Boolean): String {
            if (serial < 0 || serial > 2_958_465) return serial.toString()
            val days = kotlin.math.floor(serial).toLong()
            val base = when {
                date1904 -> LocalDate.of(1904, 1, 1)
                days < 61 -> LocalDate.of(1899, 12, 31)
                else -> LocalDate.of(1899, 12, 30)
            }
            val date = base.plusDays(days)
            val seconds = Math.round((serial - days) * 86_400)
            if (seconds == 0L) return date.toString()
            return LocalDateTime.of(date, LocalTime.MIDNIGHT).plusSeconds(seconds).toString().replace('T', ' ')
        }

        private fun localName(parser: XmlPullParser): String = parser.name.substringAfter(':')

        /** An attribute by local name, whatever its prefix. */
        private fun attribute(parser: XmlPullParser, name: String): String? {
            for (i in 0 until parser.attributeCount) {
                if (parser.getAttributeName(i).substringAfter(':') == name) return parser.getAttributeValue(i)
            }
            return null
        }

        /** A sheet's relationship id ("r:id"), whatever the prefix and namespace. */
        private fun relationshipId(parser: XmlPullParser): String? {
            for (i in 0 until parser.attributeCount) {
                val name = parser.getAttributeName(i)
                if (name.contains(':') && name.substringAfter(':') == "id") return parser.getAttributeValue(i)
            }
            return null
        }

        private fun relsPathFor(part: String): String {
            val dir = part.substringBeforeLast('/', "")
            val name = part.substringAfterLast('/')
            return if (dir.isEmpty()) "_rels/$name.rels" else "$dir/_rels/$name.rels"
        }

        /** Resolves a relationship target: "/xl/..." is from the package root, anything else from [dir]. */
        private fun resolve(dir: String, target: String): String {
            val raw = when {
                target.startsWith("/") -> target.removePrefix("/")
                dir.isEmpty() -> target
                else -> "$dir/$target"
            }
            val parts = ArrayList<String>()
            for (part in raw.split('/')) {
                when (part) {
                    "", "." -> Unit
                    ".." -> if (parts.isNotEmpty()) parts.removeAt(parts.size - 1)
                    else -> parts += part
                }
            }
            return parts.joinToString("/")
        }

        private fun readFully(input: InputStream, buffer: ByteArray): Int {
            var total = 0
            while (total < buffer.size) {
                val n = input.read(buffer, total, buffer.size - total)
                if (n <= 0) break
                total += n
            }
            return total
        }

        private fun startsWith(data: ByteArray, length: Int, prefix: ByteArray): Boolean =
            length >= prefix.size && prefix.indices.all { data[it] == prefix[it] }

        /** True when [text] appears as UTF-16LE in the first megabyte (OLE2 directory names are stored so). */
        private fun containsUtf16(file: File, text: String): Boolean {
            val needle = text.toByteArray(Charsets.UTF_16LE)
            val data = ByteArray(1024 * 1024)
            val n = FileInputStream(file).use { readFully(it, data) }
            outer@ for (i in 0..(n - needle.size)) {
                for (j in needle.indices) if (data[i + j] != needle[j]) continue@outer
                return true
            }
            return false
        }

        private fun decodeHead(head: ByteArray, n: Int): String {
            val (charset, bom) = charsetOf(head, n)
            return String(head, bom, (n - bom).coerceAtLeast(0), charset)
        }

        /** The charset, and how many byte-order-mark bytes to skip. */
        private fun charsetOf(head: ByteArray, n: Int): Pair<Charset, Int> {
            fun b(i: Int) = if (i < n) head[i].toInt() and 0xFF else -1
            return when {
                b(0) == 0xEF && b(1) == 0xBB && b(2) == 0xBF -> Charsets.UTF_8 to 3
                b(0) == 0xFF && b(1) == 0xFE -> Charsets.UTF_16LE to 2
                b(0) == 0xFE && b(1) == 0xFF -> Charsets.UTF_16BE to 2
                isUtf8(head, n) -> Charsets.UTF_8 to 0
                else -> (declaredCharset(String(head, 0, n, Charsets.ISO_8859_1)) ?: Charset.forName("windows-1252")) to 0
            }
        }

        private fun isUtf8(head: ByteArray, n: Int): Boolean {
            // A character cut off at the end of the sample is not an error: drop its bytes.
            var end = n
            var continuation = 0
            while (continuation < 3 && end > 0 && (head[end - 1].toInt() and 0xC0) == 0x80) {
                end--
                continuation++
            }
            if (end > 0 && (head[end - 1].toInt() and 0xC0) == 0xC0) end--
            return try {
                Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(head, 0, end))
                true
            } catch (e: CharacterCodingException) {
                false
            }
        }

        private fun declaredCharset(head: String): Charset? {
            val match = Regex("charset\\s*=\\s*[\"']?([A-Za-z0-9_\\-]+)", RegexOption.IGNORE_CASE).find(head) ?: return null
            return runCatching { Charset.forName(match.groupValues[1]) }.getOrNull()
        }

        private val SPACES = Regex("\\s+")

        private fun collapse(text: String): String = text.replace(SPACES, " ").trim()

        private val ENTITY = Regex("&(#[0-9]+|#[xX][0-9a-fA-F]+|[a-zA-Z]+);")
        private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "nbsp" to " ")

        fun decodeEntities(text: String): String {
            if ('&' !in text) return text
            return ENTITY.replace(text) { m ->
                val body = m.groupValues[1]
                when {
                    body.startsWith("#x") || body.startsWith("#X") ->
                        body.substring(2).toIntOrNull(16)?.takeIf { Character.isValidCodePoint(it) }
                            ?.let { String(Character.toChars(it)) } ?: m.value
                    body.startsWith("#") ->
                        body.substring(1).toIntOrNull()?.takeIf { Character.isValidCodePoint(it) }
                            ?.let { String(Character.toChars(it)) } ?: m.value
                    else -> NAMED[body.lowercase(Locale.ROOT)] ?: m.value
                }
            }
        }
    }

    /**
     * Silences JExcelApi. Its own logger prints warnings and errors to the system log,
     * and some name sheets or cells; rule 7 keeps document details out of logs.
     * Public, with a public no-arg constructor: JExcelApi creates it by name.
     */
    class SilentJxlLogger : jxl.common.Logger() {
        override fun debug(message: Any?) {}
        override fun debug(message: Any?, t: Throwable?) {}
        override fun info(message: Any?) {}
        override fun info(message: Any?, t: Throwable?) {}
        override fun warn(message: Any?) {}
        override fun warn(message: Any?, t: Throwable?) {}
        override fun error(message: Any?) {}
        override fun error(message: Any?, t: Throwable?) {}
        override fun fatal(message: Any?) {}
        override fun fatal(message: Any?, t: Throwable?) {}
        override fun getLoggerImpl(c: Class<*>?): jxl.common.Logger = this
    }

    /** Stops after [limit] bytes, so a crafted file cannot unpack forever. */
    private class LimitedInputStream(input: InputStream, private val limit: Long) : FilterInputStream(input) {
        private var count = 0L

        override fun read(): Int {
            val b = super.read()
            if (b >= 0 && ++count > limit) throw IOException("part too large")
            return b
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val n = super.read(b, off, len)
            if (n > 0) {
                count += n
                if (count > limit) throw IOException("part too large")
            }
            return n
        }
    }
}
