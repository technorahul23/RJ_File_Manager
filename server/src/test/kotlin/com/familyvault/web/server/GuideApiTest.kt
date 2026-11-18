package com.familyvault.web.server

import familyvault.core.SortSamples
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 10: the first-run guide and "Start with Windows" through the routes. Made-up settings only. */
class GuideApiTest {
    @Test
    fun `the guide ticks each step as it is done, and hiding it is remembered`() = ExtrasApi.run(41_311) {
        suspend fun guide(): GuideDto = json.decodeFromString(read("/api/guide"))
        suspend fun done() = guide().steps.filter { it.done }.map { it.id }

        val first = guide()
        assertEquals(listOf("FOLDERS", "TEMPLATE", "MEMBERS", "PASSPHRASE", "FIND_AND_SORT"), first.steps.map { it.id })
        assertTrue(done().isEmpty(), "a new computer has nothing done")
        assertFalse(first.hidden)

        val s = ctx.sorting
        assertEquals(null, s.settings.addScanFolder(File(root, "docs").apply { mkdirs() }))
        assertEquals(listOf<String>(), done(), "folders need the destination too")
        assertEquals(null, s.settings.setDestination(File(root, "Sorted").apply { mkdirs() }))
        assertEquals(listOf("FOLDERS"), done())
        s.chooseTemplate("family")
        SortSamples.addMembers(s)
        assertEquals(listOf("FOLDERS", "TEMPLATE", "MEMBERS"), done())

        assertTrue(json.decodeFromString<OkDto>(post("/api/guide/hide", """{"hidden":true}""")).ok)
        assertTrue(guide().hidden)
        assertTrue(json.decodeFromString<OkDto>(post("/api/guide/hide", """{"hidden":false}""")).ok)
        assertFalse(guide().hidden)
    }

    @Test
    fun `the saved diagnostics report holds each check and its counts, nothing else`() {
        val text = Reports.diagnostics(
            listOf(com.familyvault.web.core.SelfTestResult("firstRunGuide", true, 5, 5), com.familyvault.web.core.SelfTestResult("loopbackOnly", false, 1, null)),
            "1.0.99",
        )
        assertTrue("PASS firstRunGuide 5/5" in text, text)
        assertTrue("FAIL loopbackOnly 1\r\n" in text, text)
        assertTrue("1 of 2 checks passed" in text, text)
        assertTrue("1.0.99" in text)
        assertFalse(System.getProperty("user.home") in text, "no folder of this PC")
    }

    @Test
    fun `start with windows is refused outside the installed app`()= ExtrasApi.run(41_312) {
        val state: StartupDto = json.decodeFromString(read("/api/startup"))
        assertFalse(state.canSet, "a test run is not the installed app")
        // Only "on" is sent: it is refused before anything is written. ("Off" would touch this PC's real entry.)
        val r: OkDto = json.decodeFromString(post("/api/startup", """{"on":true}"""))
        assertFalse(r.ok)
        assertEquals("NOT_INSTALLED", r.reason)
    }
}
