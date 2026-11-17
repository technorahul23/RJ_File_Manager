package com.familyvault.web.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: export through the routes, into a folder "picked" in the test; counts only, never written over. */
class ExportApiTest {
    @Test
    fun `summary and duplicate plan are saved with counts only, and never over a file`() {
        lateinit var out: File
        ExtrasApi.run(41_249, picked = { out }) {
            out = File(root, "Reports out").apply { mkdirs() }
            val docs = File(root, "Familyphotosxyz").apply { mkdirs() }
            assertEquals(null, ctx.sorting.settings.addScanFolder(docs))
            File(docs, "Holidaynameabc.txt").writeText("Made-up words that are the same in both files, long enough to compare.")
            File(docs, "Holidaynamedef.txt").writeText("Made-up words that are the same in both files, long enough to compare.")
            ctx.sorting.duplicates.find()

            val summary: ExportedDto = json.decodeFromString(post("/api/export/summary"))
            assertTrue(summary.ok, summary.reason)
            val again: ExportedDto = json.decodeFromString(post("/api/export/summary"))
            assertTrue(again.ok)
            assertTrue(again.fileName != summary.fileName, "the second one gets its own name")
            val csv: ExportedDto = json.decodeFromString(post("/api/export/duplicates"))
            assertTrue(csv.ok, csv.reason)
            assertTrue(csv.fileName.endsWith(".csv"))

            val files = out.listFiles().orEmpty().filter { it.isFile }
            assertEquals(3, files.size, files.map { it.name }.toString())
            val all = files.joinToString("\n") { it.readText() }
            for (secret in listOf("Familyphotosxyz", "Holidaynameabc", "Holidaynamedef", root.path)) assertFalse(all.contains(secret, ignoreCase = true), secret)
            val rows = File(out, csv.fileName).readLines().filter { it.isNotBlank() }
            assertEquals(2, rows.size, "a heading and one group")
            assertTrue(rows[1].startsWith("1,"), rows[1])
        }
    }

    @Test
    fun `the Diagnostics lines pass`() {
        val r = ExportChecks.run()
        assertEquals(5, r.parts, "exportSummary")
        assertEquals(r.expectedRows, r.csvRows, "exportCsv")
        assertTrue(r.csvRows >= 2, "at least one group")
        assertEquals(0, r.names, "exportNoNames")
    }

    @Test
    fun `no folder picked, nothing saved`() = ExtrasApi.run(41_251, picked = { null }) {
        val r: ExportedDto = json.decodeFromString(post("/api/export/summary"))
        assertFalse(r.ok)
        assertEquals("CANCELLED", r.reason)
    }
}
