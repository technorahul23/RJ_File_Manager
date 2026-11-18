package com.familyvault.web.server

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import familyvault.core.DuplicateService
import familyvault.core.SortService
import io.ktor.http.HttpHeaders
import io.ktor.server.application.ApplicationCall
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.nio.charset.StandardCharsets
import java.text.MessageFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.ResourceBundle
import java.util.concurrent.atomic.AtomicBoolean

// Export (Prompt 8): a summary report and the duplicate plan, **counts only** (CLAUDE.md rule 5;
// owner, 17 Nov 2026: the CSV has no file names, paths or folders). Saved to a folder the owner
// picks with the folder window each time; an existing file is never written over.

@Serializable
data class ExportedDto(val ok: Boolean, val reason: String = "", val fileName: String = "", val folder: String = "")

/** Makes the texts. Words from report-messages.properties (Hindi later, as a second file). */
object Reports {
    private val words: ResourceBundle get() = ResourceBundle.getBundle("report-messages")

    private fun w(key: String, vararg values: Any): String =
        MessageFormat(words.getString(key), Locale.ROOT).format(values.map { if (it is Number) it.toString() else it }.toTypedArray())

    fun size(bytes: Long): String {
        if (bytes < 1024) return w("size.B", bytes)
        var v = bytes / 1024.0
        val units = listOf("size.KB", "size.MB", "size.GB")
        var i = 0
        while (v >= 1024 && i < units.size - 1) {
            v /= 1024
            i++
        }
        return w(units[i], if (v >= 100) Math.round(v).toString() else String.format(Locale.ROOT, "%.1f", v))
    }

    /** The summary: counts only. */
    fun summary(s: SortService, version: String, now: LocalDateTime = LocalDateTime.now()): String {
        val out = StringBuilder()
        fun line(text: String = "") = out.append(text).append("\r\n")
        line(w("summary.title"))
        line(w("summary.made", now.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"))))
        line(w("summary.version", version))
        line(w("summary.note"))

        val c = s.counts()
        line()
        line(w("sorting.title"))
        listOf(
            "sorting.byRules" to c.byRules, "sorting.byAi" to c.byAi, "sorting.byOwner" to c.byOwner, "sorting.ready" to c.ready,
            "sorting.done" to c.done, "sorting.waiting" to c.waiting, "sorting.grouped" to c.grouped, "sorting.notDocuments" to c.notDocuments,
        ).forEach { (k, n) -> line("  " + w(k, n)) }

        val dup = s.duplicates
        val d = dup.counts()
        line()
        line(w("duplicates.title"))
        if (d.finishedAt == 0L) {
            line("  " + w("duplicates.notRun"))
        } else {
            line("  " + w("duplicates.groups", d.groups))
            line("  " + w("duplicates.kinds", d.exact, d.images, d.documents, d.versions))
            line("  " + w("duplicates.files", d.files, d.inGroups))
            line("  " + w("duplicates.freeable", size(d.freeable)))
            line("  " + w("duplicates.removed", d.removed, size(d.freed)))
        }
        line()
        line(w("holding.title"))
        line("  " + w("holding.held", d.held, size(d.heldBytes)))
        line("  " + w("holding.expired", d.heldExpired))

        val j = s.junk.counts()
        line()
        line(w("junk.title"))
        if (j.finishedAt == 0L) {
            line("  " + w("junk.notRun"))
        } else {
            fun k(kind: familyvault.core.JunkFinder.Kind) = j.byKind[kind] ?: 0
            line(
                "  " + w(
                    "junk.found", k(familyvault.core.JunkFinder.Kind.EMPTY_FOLDER), k(familyvault.core.JunkFinder.Kind.EMPTY_FILE),
                    k(familyvault.core.JunkFinder.Kind.TEMP), k(familyvault.core.JunkFinder.Kind.BROKEN), k(familyvault.core.JunkFinder.Kind.WRONG_EXTENSION),
                ),
            )
            line("  " + w("junk.removed", j.removed, size(j.removedBytes)))
        }

        val p = s.photos.counts()
        line()
        line(w("photos.title"))
        if (p.finishedAt == 0L) {
            line("  " + w("photos.notRun"))
        } else {
            fun k(kind: familyvault.core.PhotoCleanup.Kind) = p.byKind[kind] ?: 0
            line(
                "  " + w(
                    "photos.found", k(familyvault.core.PhotoCleanup.Kind.WHATSAPP), k(familyvault.core.PhotoCleanup.Kind.BLURRY),
                    k(familyvault.core.PhotoCleanup.Kind.SCREENSHOT), p.pictures,
                ),
            )
            line("  " + w("photos.removed", p.removed, size(p.removedBytes)))
        }
        return out.toString()
    }

    /**
     * The duplicate plan, one row per group: its number, kind, files, files ticked to remove,
     * bytes to free and the lowest % alike. No file names, folders or paths (owner, 17 Nov 2026).
     */
    fun duplicateCsv(views: List<DuplicateService.View>): String {
        val out = StringBuilder()
        fun row(vararg cells: Any) = out.append(cells.joinToString(",") { csvCell(it.toString()) }).append("\r\n")
        row(w("csv.group"), w("csv.kind"), w("csv.files"), w("csv.toRemove"), w("csv.bytes"), w("csv.alike"))
        views.sortedByDescending { it.freeable }.forEachIndexed { i, v ->
            val alike = v.rows.drop(1).minOfOrNull { it.item.percent } ?: 100
            row(i + 1, w("kind.${v.group.kind.name}"), v.rows.size, v.rows.count { it.ticked }, v.freeable, alike)
        }
        return out.toString()
    }

    private fun csvCell(s: String): String = if (s.any { it == ',' || it == '"' || it == '\n' || it == '\r' }) "\"" + s.replace("\"", "\"\"") + "\"" else s

    fun fileStem(key: String, today: LocalDate = LocalDate.now()): String = w(key, today.toString())

    /**
     * Prompt 10, "Save report" in Diagnostics: every check's id, passed or not, and its counts.
     * Counts only (rule 5), like the screen. For the owner to send after a test.
     */
    fun diagnostics(results: List<com.familyvault.web.core.SelfTestResult>, version: String, now: LocalDateTime = LocalDateTime.now()): String {
        val out = StringBuilder()
        fun line(text: String = "") = out.append(text).append("\r\n")
        line(w("diagnostics.title"))
        line(w("summary.version", version))
        line(w("diagnostics.made", now.withNano(0).toString().replace('T', ' ')))
        val rt = Runtime.getRuntime()
        line(w("diagnostics.system", System.getProperty("java.version").orEmpty(), rt.availableProcessors(), size(rt.maxMemory())))
        line(w("diagnostics.passed", results.count { it.passed }, results.size))
        line(w("diagnostics.note"))
        line()
        for (r in results) {
            line((if (r.passed) "PASS " else "FAIL ") + r.id + " " + r.count + (r.expected?.let { "/$it" } ?: ""))
        }
        return out.toString()
    }

    /** [stem].[ext] in [folder], or `[stem] 2.[ext]` and on: never a file that is there. Written whole, then named. */
    fun save(folder: File, stem: String, ext: String, text: String): File {
        var f = File(folder, "$stem.$ext")
        var n = 2
        while (f.exists()) f = File(folder, "$stem $n.$ext")
        val temp = File(folder, ".fv-export-${System.nanoTime()}.part")
        // A byte-order mark, so Excel opens the CSV with the right letters.
        temp.writeBytes(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()) + text.toByteArray(StandardCharsets.UTF_8))
        if (!temp.renameTo(f)) {
            temp.delete()
            throw java.io.IOException("not saved")
        }
        return f
    }
}

/** Routes under /api/export. The folder is always picked on the PC with the folder window. */
class ExportApi(private val ctx: ServerContext) {
    private val picking = AtomicBoolean(false)

    private suspend fun export(key: String, ext: String, text: () -> String): ExportedDto {
        val dialog = ctx.pickFolder ?: return ExportedDto(false, "NO_PICKER")
        if (!picking.compareAndSet(false, true)) return ExportedDto(false, "BUSY")
        try {
            val folder = withContext(Dispatchers.IO) { dialog() } ?: return ExportedDto(false, "CANCELLED")
            if (!folder.isDirectory) return ExportedDto(false, "NOT_A_FOLDER")
            return withContext(Dispatchers.IO) {
                try {
                    val f = Reports.save(folder, Reports.fileStem(key), ext, text())
                    ExportedDto(true, fileName = f.name, folder = folder.path)
                } catch (e: Exception) {
                    ExportedDto(false, "NOT_SAVED")
                }
            }
        } finally {
            picking.set(false)
        }
    }

    fun install(route: Route) = with(route) {
        post("/api/export/summary") {
            call.send(export("file.summary", "txt") { Reports.summary(ctx.sorting, ctx.version) })
        }
        post("/api/export/diagnostics") {
            call.send(export("file.diagnostics", "txt") { Reports.diagnostics(com.familyvault.web.core.SelfTestRunner(ctx.selfTests()).runAll(), ctx.version) })
        }
        post("/api/export/duplicates") {
            call.send(export("file.duplicates", "csv") { Reports.duplicateCsv(ctx.sorting.duplicates.groups()) })
        }
    }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }
}

/**
 * Diagnostics lines for the export (Prompt 8), on made-up files in a temporary folder with
 * keys of its own. Counts only (rule 5):
 * - exportSummary: the report has its five parts (5 of 5);
 * - exportCsv: one row per duplicate group, and a heading (rows = groups + 1);
 * - exportNoNames: made-up file and folder names found in the exported texts (should be none).
 */
object ExportChecks {
    class Run(val parts: Int, val csvRows: Int, val expectedRows: Int, val names: Int)

    fun run(): Run {
        val root = java.nio.file.Files.createTempDirectory("fv-diag-export").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val service = SortService(
            File(root, "app"), familyvault.core.KeyRing(ringFile) { familyvault.core.DpapiBox(it, keys) },
            familyvault.core.DpapiBox(familyvault.core.SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { error("not needed") }, holdingRootFor = { File(root, "Holding") },
        )
        try {
            val docs = File(root, "Privatefolderxyz").apply { mkdirs() }
            check(service.settings.addScanFolder(docs) == null) { "folder not saved" }
            val note = "A made-up note that is long enough to be compared by its words and not only byte for byte."
            File(docs, "Secretnameabc.txt").writeText(note)
            File(docs, "Secretnamedef.txt").writeText(note)
            service.duplicates.find()
            familyvault.core.SortSamples.addMembers(service)
            val bank = familyvault.core.SortSamples.FILED.first { it.name == "bank" }
            service.sortText(bank.write(docs), bank.text)

            val summary = Reports.summary(service, "1.0.0")
            val words = ResourceBundle.getBundle("report-messages")
            val parts = listOf("sorting.title", "duplicates.title", "holding.title", "junk.title", "photos.title").count { summary.contains(words.getString(it)) }
            val views = service.duplicates.groups()
            val csv = Reports.duplicateCsv(views)
            val rows = csv.split("\r\n").count { it.isNotBlank() }
            val all = summary + csv
            val names = listOf("Privatefolderxyz", "Secretnameabc", "Secretnamedef", "bank.txt", familyvault.core.SortSamples.MEMBER_A, root.path)
                .count { all.contains(it, ignoreCase = true) }
            return Run(parts, rows, views.size + 1, names)
        } finally {
            service.close()
            familyvault.core.KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected && (id != "exportCsv" || count >= 2), count.toLong(), expected.toLong())
        }
        return listOf(
            line("exportSummary") { it.parts to 5 },
            line("exportCsv") { it.csvRows to it.expectedRows },
            line("exportNoNames") { it.names to 0 },
        )
    }
}
