package familyvault.core

import java.io.File

/**
 * "Load demo data" (Prompt 7, Settings › Diagnostics): a made-up set of files that fills every
 * screen, so the owner can try the app without touching a real file. Everything here is
 * synthetic (rule 2): the made-up people and papers of [SortSamples] and [GroupSamples], and the
 * random pictures and papers of [DuplicateSamples]. New on the PC.
 *
 * The demo lives in a folder of its own inside the app data folder, with its own settings,
 * keys and Holding area, so the owner's real settings and files are never touched.
 */
object DemoData {

    /** A file that marks a folder as the app's own demo folder: only such a folder is ever cleared. */
    const val MARKER = "family-vault-demo.txt"

    class Layout(val root: File, val files: File, val protectedFolder: File, val destination: File, val holding: File, val written: Int)

    /** Writes the made-up files under [root]/Files. Returns where everything is. */
    fun write(root: File): Layout {
        root.mkdirs()
        File(root, MARKER).writeText("Made-up files for the RJ File Manager demo. Nothing here is real.\n", Charsets.UTF_8)
        val files = File(root, "Files")
        val downloads = File(files, "Downloads")
        val desktop = File(files, "Desktop")
        val whatsapp = File(files, "WhatsApp Images")
        val pictures = File(files, "Pictures")
        val documents = File(files, "Documents")
        val protectedFolder = File(files, "Kept safe")
        val destination = File(root, "Sorted")
        listOf(downloads, desktop, whatsapp, pictures, documents, protectedFolder, destination).forEach { it.mkdirs() }
        var written = 0

        // Papers the rules file, papers that wait, and papers for the groups.
        for (s in SortSamples.FILED + SortSamples.JOINT + SortSamples.BY_HAND + SortSamples.NOT_FILED) {
            s.write(downloads)
            written++
        }
        for (d in GroupSamples.WORDS_ONLY) {
            d.write(downloads)
            written++
        }
        // A bill printed in Hindi: search finds it as "bijli" and as "electricity".
        File(downloads, "bijli-bill.txt").writeText(
            listOf(
                "नवरंग पावर वितरण", "बिजली बिल", "उपभोक्ता: ${SortSamples.MEMBER_A_HINDI}", "Consumer No: ${SortSamples.CONSUMER_A}",
                "Bill date: 05/07/2025", "राशि Rs 1,450.00",
            ).joinToString("\n"),
            Charsets.UTF_8,
        )
        written++

        // "Check these": a password PDF and a 12-page book.
        ReadSamples.textPdf(File(downloads, "locked-statement.pdf"), 1, password = "demo-only") {
            listOf("NORTH RIVER BANK", "Statement of account", "Account holder: ${SortSamples.MEMBER_A}")
        }
        ReadSamples.textPdf(File(downloads, "river-story.pdf"), 12) { page ->
            listOf("Chapter ${page + 1}", "The river ran past the old mill and the children watched the boats.") +
                List(20) { "The wind moved the tall grass while the birds flew home over the quiet hills." }
        }
        written += 2

        // Exact copies, in two folders; one more copy in a protected folder.
        File(downloads, "${SortSamples.FILED.first { it.name == "bank" }.name}.txt").copyTo(File(desktop, "bank (1).txt"))
        val holiday = DuplicateSamples.write(DuplicateSamples.picture(11), File(whatsapp, "IMG-20250301-WA0001.jpg"), "jpg")
        holiday.copyTo(File(desktop, "holiday.jpg"))
        val beach = DuplicateSamples.write(DuplicateSamples.picture(13), File(whatsapp, "IMG-20250302-WA0002.jpg"), "jpg")
        beach.copyTo(File(protectedFolder, "beach.jpg"))
        written += 5

        // Similar photos: the same picture at a lower resolution.
        DuplicateSamples.write(DuplicateSamples.scaled(DuplicateSamples.picture(11), 800, 600), File(pictures, "holiday-small.jpg"), "jpg")
        DuplicateSamples.write(DuplicateSamples.picture(17, 1200, 900), File(pictures, "garden.png"), "png")
        written += 2

        // Similar documents, and two versions of one report.
        val notes = DuplicateSamples.paper(8)
        File(documents, "meeting-notes.txt").writeText(DuplicateSamples.text(notes), Charsets.UTF_8)
        File(documents, "meeting-notes (2).txt").writeText(DuplicateSamples.text(DuplicateSamples.edited(notes, 2)), Charsets.UTF_8)
        val report = DuplicateSamples.paper(9)
        File(documents, "report_v1.txt").writeText(DuplicateSamples.text(report), Charsets.UTF_8)
        File(documents, "report_final.txt").writeText(DuplicateSamples.text(DuplicateSamples.edited(report, 8)), Charsets.UTF_8)
        written += 4

        return Layout(root, files, protectedFolder, destination, File(root, "Holding"), written)
    }

    /** Chooses the folder set, the made-up people and the folders. Null when done, else what failed. */
    fun setUp(service: SortService, layout: Layout): String? {
        if (service.chooseTemplate(Templates.FAMILY) != SortService.TemplateChange.OK) return "TEMPLATE"
        runCatching { SortSamples.addMembers(service) }.onFailure { return "MEMBERS" }
        if (service.settings.addScanFolder(layout.files) != null) return "SCAN_FOLDER"
        if (service.settings.addProtectedFolder(layout.protectedFolder) != null) return "PROTECTED_FOLDER"
        if (service.settings.setDestination(layout.destination) != null) return "DESTINATION"
        return null
    }

    /**
     * True when [root] is the app's own demo folder: named "demo", inside [appData], with the
     * marker file. Only such a folder may be cleared before the demo is loaded again.
     */
    fun isDemoFolder(root: File, appData: File): Boolean {
        val r = runCatching { root.canonicalFile }.getOrNull() ?: return false
        val a = runCatching { appData.canonicalFile }.getOrNull() ?: return false
        return r.name == "demo" && r.parentFile == a && File(r, MARKER).isFile
    }
}
