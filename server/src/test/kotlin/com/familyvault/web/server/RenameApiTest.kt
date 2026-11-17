package com.familyvault.web.server

import familyvault.core.SortSamples
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: rename templates through the routes: a preview changes nothing; saving renames files not copied yet. */
class RenameApiTest {
    @Test
    fun `preview, refuse a long number, save and go back`() = ExtrasApi.run(41_247) {
        val docs = File(root, "docs").apply { mkdirs() }
        val sorted = File(root, "Sorted").apply { mkdirs() }
        val s = ctx.sorting
        assertEquals(null, s.settings.addScanFolder(docs))
        assertEquals(null, s.settings.setDestination(sorted))
        SortSamples.addMembers(s)
        val power = SortSamples.FILED.first { it.name == "power" }
        s.sortText(power.write(docs), power.text)
        val before = s.plan().single().to

        val state: RenameStateDto = json.decodeFromString(read("/api/rename"))
        assertEquals(state.standard, state.pattern)

        val preview: RenamePreviewDto = json.decodeFromString(post("/api/rename/preview", """{"pattern":"{head} {year}"}"""))
        assertEquals("", preview.problem)
        assertTrue(preview.rows.single().next.startsWith("Electricity "), preview.rows.single().next)
        assertEquals(before, s.plan().single().to, "a preview changes nothing")

        val bad: RenamePreviewDto = json.decodeFromString(post("/api/rename/preview", """{"pattern":"{date} 123456789"}"""))
        assertEquals("LONG_NUMBER", bad.problem)
        assertFalse(json.decodeFromString<OkDto>(post("/api/rename/save", """{"pattern":"{date} 123456789"}""")).ok)

        assertTrue(json.decodeFromString<OkDto>(post("/api/rename/save", """{"pattern":"{head} {year}"}""")).ok)
        assertTrue(File(s.plan().single().to!!).name.startsWith("Electricity "))
        assertTrue(json.decodeFromString<OkDto>(post("/api/rename/save", """{"pattern":"${state.standard}"}""")).ok)
        assertEquals(before, s.plan().single().to)
    }
}
