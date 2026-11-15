// Copied from Family Vault vault/src/main/java/com/familyvault/app/ReadModel.kt at commit ae75b70;
// changes: package name. Prompt 3 (the PC reader) added: the new file types in DocType and their
// extensions; ReadStatus.UNREADABLE; the picture facts, real type and "wrong extension" mark in
// ReadTally (saved in its JSON only); the "unreadable" count in TypeSummary. Nothing else changed.
package familyvault.core

import org.json.JSONObject
import java.io.File

/** The kinds of document the reader handles, and the unit counted for each. */
enum class DocType(val label: String, val unit: String) {
    PDF("PDF", "pages"),
    PHOTO("Photo", "photos"),
    XLSX("Excel (.xlsx)", "sheets"),
    XLS("Excel (.xls)", "sheets"),
    CSV("CSV", "sheets"),

    // PC reader (Prompt 3). A Word, text or mail file is read in one go; its page count comes
    // from the file's own record (1 when it has none).
    ODS("OpenDocument sheet (.ods)", "sheets"),
    DOCX("Word (.docx)", "pages"),
    DOC("Word (.doc)", "pages"),
    ODT("OpenDocument text (.odt)", "pages"),
    RTF("Rich text (.rtf)", "pages"),
    PPTX("PowerPoint (.pptx)", "slides"),
    PPT("PowerPoint (.ppt)", "slides"),
    ODP("OpenDocument slides (.odp)", "slides"),
    TXT("Text", "files"),
    HTML("Web page", "files"),
    EML("Mail (.eml)", "messages"),
    MSG("Mail (.msg)", "messages"),
    /** Only listed, never unpacked: one "unit" is the list of what is inside. */
    ZIP("Zip", "lists"),
    /** A type this app cannot read (or could not tell). */
    OTHER("Other", "files");

    companion object {
        private val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "tif", "tiff", "bmp")

        /** By extension. GIFs are never documents, so they have no type. */
        fun of(path: String): DocType? = when (path.substringAfterLast('.', "").lowercase()) {
            "pdf" -> PDF
            in PHOTO_EXTENSIONS -> PHOTO
            "xlsx" -> XLSX
            "xls" -> XLS
            "csv" -> CSV
            "ods" -> ODS
            "docx", "docm", "dotx" -> DOCX
            "doc", "dot" -> DOC
            "odt" -> ODT
            "rtf" -> RTF
            "pptx", "pptm", "ppsx" -> PPTX
            "ppt", "pps" -> PPT
            "odp" -> ODP
            "txt", "text", "log", "md" -> TXT
            "htm", "html", "xhtml" -> HTML
            "eml" -> EML
            "msg" -> MSG
            "zip" -> ZIP
            else -> null
        }
    }
}

/**
 * How a document came out. Only [READ] means done: every page or sheet was read.
 * The others go to the "Check these" list, except [GONE] (the file was deleted since).
 * [SKIPPED_BOOK] is neither done nor damaged: it waits for the owner's "Read fully".
 */
enum class ReadStatus(val label: String) {
    READ("read in full"),
    PARTLY("partly read"),
    /** Locked, and no saved password opened it (or it needs a certificate): waits for the owner. */
    LOCKED("locked with a password"),
    DAMAGED("could not be opened"),
    GONE("no longer there"),
    /** A long PDF whose first pages looked like a book: the rest was not read. "Read fully" reads it. */
    SKIPPED_BOOK("skipped as a book"),
    /** A page took too long, or no page could be read for a long time: stopped. "Read fully" carries on. */
    TOO_SLOW("too slow, partly read"),
    /**
     * A long PDF (over 100 pages) that passed the book check: it waits for the owner's answer
     * to "Read all N pages?" in the list to check. Other documents carry on meanwhile.
     */
    ASK_LONG("waiting for your answer"),
    /** The owner answered "Skip as not needed" for a long PDF: not read further, not listed again. */
    NOT_NEEDED("skipped as not needed"),
    /** PC: a type this app cannot read (unknown, or for example HEIC). Listed to check and for the junk finder. */
    UNREADABLE("cannot be read by this app");

    val toCheck: Boolean get() = this != READ && this != GONE && this != NOT_NEEDED

    /** Stopped early on purpose; "Read fully" carries on from where it stopped. */
    val canReadFully: Boolean get() = this == SKIPPED_BOOK || this == TOO_SLOW || this == ASK_LONG
}

/**
 * Counts for one document while it is read. Numbers only, never text, so it can be saved
 * between chunks and a long document carries on from the next page.
 */
class ReadTally {
    /** Pages (PDF), sheets (Excel, CSV) or 1 (photo). -1 until known. */
    var units = -1
    var unitsRead = 0
    var textPages = 0
    var ocrPages = 0
    var emptyPages = 0
    var failedUnits = 0
    /** Degrees a photo had to be turned to read best (0 when it was upright). */
    var turned = 0
    var fullResolution = false
    var rows = 0L
    var words = 0L
    var ms = 0L
    /** How a spreadsheet was stored: xlsx, biff, html, xml or csv. */
    var format = ""
    /**
     * Password PDFs (T5): how the file was opened. Empty for an unlocked file; [ENTERED] with
     * the password the owner typed for it; [REUSED] with one saved for another file;
     * [NEEDS_PASSWORD] when no saved one worked; [CERTIFICATE] when it needs a certificate.
     * Never the password itself.
     */
    var unlock = ""
    /** The unlocked copy was saved and checked. */
    var copySaved = false
    /**
     * PDF pages taken straight from the text layer and their time; pages drawn as pictures
     * for text recognition (blank ones included) and their time. For the speed report.
     */
    var layerPages = 0
    var textMs = 0L
    var scannedPages = 0
    var ocrMs = 0L
    /** Pages where the Hindi reader was run, and pages drawn again at full size for too few words. */
    var hindiRuns = 0
    var retries = 0
    /**
     * A long PDF passed the book check under the current rules (build-54 report). Kept with a
     * document carried on part-way; one saved by an older build lacks it and is checked again.
     */
    var bookChecked = false
    /**
     * PC (Prompt 3), for the keep rules and the junk finder. Pictures: size in pixels, dots per
     * inch (0 when the file does not say) and the EXIF date (ms since 1970, 0 when none).
     * [detected] is the real type from the file's bytes; [wrongExtension] when the name says
     * another type.
     */
    var width = 0
    var height = 0
    var dpi = 0
    var takenAt = 0L
    var detected = ""
    var wrongExtension = false

    fun toJson(): JSONObject = JSONObject()
        .put("units", units).put("unitsRead", unitsRead).put("textPages", textPages).put("ocrPages", ocrPages)
        .put("emptyPages", emptyPages).put("failedUnits", failedUnits).put("turned", turned)
        .put("fullResolution", fullResolution).put("rows", rows).put("words", words).put("ms", ms).put("format", format)
        .put("layerPages", layerPages).put("scannedPages", scannedPages).put("unlock", unlock).put("copySaved", copySaved).put("textMs", textMs).put("ocrMs", ocrMs).put("hindiRuns", hindiRuns).put("retries", retries)
        .put("bookChecked", bookChecked)
        .put("width", width).put("height", height).put("dpi", dpi).put("takenAt", takenAt)
        .put("detected", detected).put("wrongExtension", wrongExtension)

    val unlocked: Boolean get() = unlock == ENTERED || unlock == REUSED

    /** Adds the counts of one page, read on its own tally (see the stuck guard in PdfReader). */
    fun addPage(page: ReadTally) {
        textPages += page.textPages
        ocrPages += page.ocrPages
        emptyPages += page.emptyPages
        words += page.words
        layerPages += page.layerPages
        scannedPages += page.scannedPages
        textMs += page.textMs
        ocrMs += page.ocrMs
        hindiRuns += page.hindiRuns
        retries += page.retries
    }

    /** Whole document read: only then is it done. A half-read document is never marked done. */
    val complete: Boolean get() = units > 0 && unitsRead == units && failedUnits == 0

    companion object {
        const val ENTERED = "entered"
        const val REUSED = "reused"
        const val NEEDS_PASSWORD = "needsPassword"
        const val CERTIFICATE = "certificate"

        fun fromJson(o: JSONObject): ReadTally = ReadTally().apply {
            units = o.optInt("units", -1)
            unitsRead = o.optInt("unitsRead")
            textPages = o.optInt("textPages")
            ocrPages = o.optInt("ocrPages")
            emptyPages = o.optInt("emptyPages")
            failedUnits = o.optInt("failedUnits")
            turned = o.optInt("turned")
            fullResolution = o.optBoolean("fullResolution")
            rows = o.optLong("rows")
            words = o.optLong("words")
            ms = o.optLong("ms")
            format = o.optString("format")
            layerPages = o.optInt("layerPages")
            scannedPages = o.optInt("scannedPages")
            unlock = o.optString("unlock")
            copySaved = o.optBoolean("copySaved")
            textMs = o.optLong("textMs")
            ocrMs = o.optLong("ocrMs")
            hindiRuns = o.optInt("hindiRuns")
            retries = o.optInt("retries")
            bookChecked = o.optBoolean("bookChecked")
            width = o.optInt("width")
            height = o.optInt("height")
            dpi = o.optInt("dpi")
            takenAt = o.optLong("takenAt")
            detected = o.optString("detected")
            wrongExtension = o.optBoolean("wrongExtension")
        }
    }
}

/** What the reader returns: finished (with a status) or stopped before [nextUnit] to carry on later. */
sealed class ReadResult {
    class Finished(val status: ReadStatus) : ReadResult()
    class Paused(val nextUnit: Int) : ReadResult()
}

/** How the caller steers a read. */
interface ReadControl {
    /** Called before each page or sheet. False: skip it as failed (it stopped the app too often). */
    fun beforeUnit(unit: Int): Boolean = true

    /** True: stop before the next page or sheet; the read carries on later from there. */
    fun shouldStop(): Boolean = false

    /** Called after each page or sheet with the counts so far, so a long document can save its place. */
    fun afterUnit(nextUnit: Int, tally: ReadTally) {}

    /**
     * Receives the text of each page, or of each part of a sheet. Null in this build: text is
     * not stored yet (it will go to the encrypted database). Never written to a log or report.
     */
    val text: ((unit: Int, text: String) -> Unit)? get() = null

    /** "Skip books": long PDFs are checked after their first pages. Null: read every page. */
    val bookLimits: BookCheck.Limits? get() = null

    /** Password PDFs (T5): saved passwords to try and where the unlocked copy goes. Null: leave them locked. */
    val unlock: PdfUnlock? get() = null

    /** The stuck guard: a document whose pages take too long is stopped. Null: no limit ("Read fully"). */
    val stuck: StuckLimits? get() = null

    /** "Find my documents" was tapped: a document carried on part-way is book-checked again. */
    val recheckFirst: Boolean get() = false
}

/**
 * When to stop a slow document: one page over [pageMs], or no page read for [noProgressMs]
 * (pages failing one after another). The document is then listed as too slow, partly read.
 */
class StuckLimits(val pageMs: Long, val noProgressMs: Long) {
    companion object {
        val DEFAULT = StuckLimits(pageMs = 90_000L, noProgressMs = 5 * 60_000L)
    }
}

/**
 * One line of reads.txt: the outcome for one document, numbers only plus the path, which
 * stays in app storage and is shown on screen only.
 */
class ReadRecord(
    val status: ReadStatus,
    val type: DocType,
    val tally: ReadTally,
    val size: Long,
    val modified: Long,
    val source: String,
    val path: String
) {
    /** Format 2 starts with "2" and adds how a password PDF was opened; earlier lines have 18 fields. */
    fun toLine(): String = listOf(
        V2, status.name, type.name, tally.units, tally.unitsRead, tally.textPages, tally.ocrPages, tally.emptyPages,
        tally.failedUnits, tally.turned, if (tally.fullResolution) 1 else 0, tally.rows, tally.words, tally.ms,
        tally.format, tally.unlock, if (tally.copySaved) 1 else 0, size, modified, source, path
    ).joinToString("\t") + "\n"

    companion object {
        private const val FIELDS = 18
        private const val V2 = "2"
        private const val V2_FIELDS = 21

        fun parse(line: String): ReadRecord? {
            if (line.startsWith(V2 + "\t")) {
                val q = line.split('\t', limit = V2_FIELDS)
                if (q.size < V2_FIELDS) return null
                val record = parseFields(q.subList(1, 15) + q.subList(17, 21)) ?: return null
                record.tally.unlock = q[15]
                record.tally.copySaved = q[16] == "1"
                return record
            }
            val p = line.split('\t', limit = FIELDS)
            if (p.size < FIELDS) return null
            return parseFields(p)
        }

        /** The 18 fields of the first format, in order. */
        private fun parseFields(p: List<String>): ReadRecord? {
            val status = runCatching { ReadStatus.valueOf(p[0]) }.getOrNull() ?: return null
            val type = runCatching { DocType.valueOf(p[1]) }.getOrNull() ?: return null
            val tally = ReadTally().apply {
                units = p[2].toIntOrNull() ?: -1
                unitsRead = p[3].toIntOrNull() ?: 0
                textPages = p[4].toIntOrNull() ?: 0
                ocrPages = p[5].toIntOrNull() ?: 0
                emptyPages = p[6].toIntOrNull() ?: 0
                failedUnits = p[7].toIntOrNull() ?: 0
                turned = p[8].toIntOrNull() ?: 0
                fullResolution = p[9] == "1"
                rows = p[10].toLongOrNull() ?: 0L
                words = p[11].toLongOrNull() ?: 0L
                ms = p[12].toLongOrNull() ?: 0L
                format = p[13]
            }
            return ReadRecord(
                status, type, tally, p[14].toLongOrNull() ?: -1L, p[15].toLongOrNull() ?: -1L, p[16], p[17]
            )
        }

        /** The key a document is read under: a changed file is read again. */
        fun keyOf(file: File): String = "${file.length()}:${file.lastModified()}"
    }
}

/** Totals for one file type, for the report and the screen. Counts only. */
class TypeSummary(val type: DocType) {
    var files = 0
    var fullyRead = 0
    var units = 0L
    var unitsRead = 0L
    var textPages = 0L
    var ocrPages = 0L
    var emptyPages = 0L
    var turned = 0
    var fullResolution = 0
    var rows = 0L
    var words = 0L
    var ms = 0L
    var partly = 0
    var locked = 0
    var damaged = 0
    /** Stopped by the stuck guard: too slow, partly read. */
    var tooSlow = 0
    /** PDFs skipped as books, and their pages left unread. */
    var books = 0
    var pagesSaved = 0L
    /** Long PDFs waiting for the owner's answer, and those the owner skipped as not needed. */
    var askLong = 0
    var notNeeded = 0
    /** PC: files of a type this app cannot read, and files whose name says another type. */
    var unreadable = 0
    var wrongExtension = 0
    /** Password PDFs: opened with a password typed for them, with one reused, and copies saved. */
    var unlockedEntered = 0
    var unlockedReused = 0
    var copiesSaved = 0
    var needCertificate = 0
    val formats = sortedMapOf<String, Int>()

    fun add(record: ReadRecord) {
        if (record.status == ReadStatus.GONE) return
        val t = record.tally
        files++
        if (record.status == ReadStatus.READ) fullyRead++
        if (t.units > 0) units += t.units
        unitsRead += t.unitsRead
        textPages += t.textPages
        ocrPages += t.ocrPages
        emptyPages += t.emptyPages
        if (t.turned != 0) turned++
        if (t.fullResolution) fullResolution++
        rows += t.rows
        words += t.words
        ms += t.ms
        when (record.status) {
            ReadStatus.PARTLY -> partly++
            ReadStatus.LOCKED -> locked++
            ReadStatus.DAMAGED -> damaged++
            ReadStatus.TOO_SLOW -> tooSlow++
            ReadStatus.SKIPPED_BOOK -> {
                books++
                pagesSaved += (t.units - t.unitsRead).coerceAtLeast(0)
            }
            ReadStatus.ASK_LONG -> askLong++
            ReadStatus.NOT_NEEDED -> {
                notNeeded++
                pagesSaved += (t.units - t.unitsRead).coerceAtLeast(0)
            }
            ReadStatus.UNREADABLE -> unreadable++
            else -> Unit
        }
        if (t.wrongExtension) wrongExtension++
        if (t.format.isNotEmpty()) formats[t.format] = (formats[t.format] ?: 0) + 1
        when (t.unlock) {
            ReadTally.ENTERED -> unlockedEntered++
            ReadTally.REUSED -> unlockedReused++
            ReadTally.CERTIFICATE -> needCertificate++
        }
        if (t.copySaved) copiesSaved++
    }
}
