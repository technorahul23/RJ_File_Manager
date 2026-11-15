// Copied from Family Vault vault/src/main/java/com/familyvault/app/DocumentReader.kt at commit
// ae75b70; changes: package name; the PC's new file types are handed to OfficeReader; a type
// this app cannot read ends as UNREADABLE; forApp builds the app's own reader.
package familyvault.core

import java.io.File

/**
 * The all-page reader (spec section 3): every page of a PDF, every sheet of a spreadsheet,
 * every slide, and photos turned upright. It records how many pages or sheets there are
 * and how many were read; only a document read in full counts as done.
 *
 * Read-only: files are opened for reading only, never changed, moved or deleted.
 * Text is handed to [ReadControl.text] and nowhere else. May be used from several threads.
 */
class DocumentReader(val ocr: Ocr) {

    private val pdf = PdfReader(ocr)
    private val photo = PhotoReader(ocr)
    private val sheet = SheetReader()
    private val office = OfficeReader(ocr)

    /** For the checks of render sizes (synthetic files only). */
    fun pdfPictureAt(file: File, page: Int, longSide: Float): Ocr.Result = pdf.readPictureAt(file, page, longSide)

    /** What is inside a zip file, for the screen. Nothing is unpacked. */
    fun zipListing(file: File): OfficeReader.ZipListing = office.listZip(file)

    /**
     * Reads [file] from page or sheet [from], adding to [tally] (which carries the counts of
     * earlier parts when a long document resumes). Never throws: a failure is counted.
     */
    fun read(file: File, type: DocType, from: Int, tally: ReadTally, control: ReadControl): ReadResult {
        if (!file.isFile) return ReadResult.Finished(ReadStatus.GONE)
        val start = System.nanoTime()
        val result = try {
            when (type) {
                DocType.PDF -> pdf.read(file, tally, from, control)
                DocType.PHOTO -> photo.read(file, tally, control)
                DocType.XLSX, DocType.XLS, DocType.CSV -> sheet.read(file, tally, from, control)
                DocType.DOCX, DocType.DOC, DocType.RTF, DocType.TXT, DocType.HTML, DocType.EML, DocType.MSG ->
                    office.readFlow(file, type, tally, control)
                DocType.PPTX, DocType.PPT -> office.readSlides(file, tally, from, control)
                DocType.ODT, DocType.ODS, DocType.ODP -> office.readOdf(file, type, tally, from, control)
                DocType.ZIP -> office.readZip(file, tally, control)
                DocType.OTHER -> {
                    tally.units = 0
                    ReadResult.Finished(ReadStatus.UNREADABLE)
                }
            }
        } catch (e: Exception) {
            ReadResult.Finished(if (tally.unitsRead > 0) ReadStatus.PARTLY else ReadStatus.DAMAGED)
        } catch (e: LinkageError) {
            // A library part this app leaves out (for example certificate encryption).
            ReadResult.Finished(if (tally.unitsRead > 0) ReadStatus.PARTLY else ReadStatus.DAMAGED)
        } catch (e: Throwable) {
            // Too large for the memory at hand, or a library error such as a stack overflow:
            // counted as not read, never a crash that stops the reading for good.
            ReadResult.Finished(if (tally.unitsRead > 0) ReadStatus.PARTLY else ReadStatus.DAMAGED)
        }
        tally.ms += (System.nanoTime() - start) / 1_000_000
        return result
    }

    companion object {
        /**
         * The app's reader: Tesseract with the bundled English and Hindi data, heavy steps
         * through [lane]. PDFBox's list of the PC's fonts is kept in the app data folder.
         */
        fun forApp(context: AppContext, lane: HeavyLane): DocumentReader {
            if (System.getProperty("pdfbox.fontcache") == null) System.setProperty("pdfbox.fontcache", context.dataDir.path)
            return DocumentReader(Ocr.forApp(context, lane))
        }
    }
}
