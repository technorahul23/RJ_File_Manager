package familyvault.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 10: the first-run guide, "Start with Windows" (stand-in registry) and the folder Recycle Bin guard. */
class ReleaseChecksTest {

    @Test
    fun `the diagnostics lines pass`() {
        for (check in listOf(FirstRunGuide.check(), StartWithWindows.check())) {
            val r = check.run()
            assertTrue(r.passed, "${r.id}: ${r.count} of ${r.expected}")
        }
    }

    @Test
    fun `start with windows writes only its own value and starts the app in the tray`() {
        val reg = StartWithWindows.FakeRegistry()
        val exe = File("C:\\Program Files\\Family Vault\\Family Vault.exe")
        val s = StartWithWindows({ exe }, reg)
        assertFalse(s.state().on, "off at first")
        assertEquals("", s.set(true))
        assertEquals("\"${exe.path}\" --background", reg.value)
        assertEquals("", s.set(false))
        assertEquals(null, reg.value)
        assertTrue(StartWithWindows.removeAny(reg), "removing what is not there is fine")
    }

    @Test
    fun `the guide needs both folder kinds, and members only for templates with people`() {
        val dir = Files.createTempDirectory("fv-guide").toFile()
        try {
            val g = FirstRunGuide(File(dir, FirstRunGuide.FILE_NAME))
            fun done(f: FirstRunGuide.Facts) = g.steps(f).filter { it.done }.map { it.step }
            assertEquals(emptyList(), done(FirstRunGuide.Facts(1, false, "", 0, false, false)))
            assertEquals(listOf(FirstRunGuide.Step.FOLDERS, FirstRunGuide.Step.TEMPLATE), done(FirstRunGuide.Facts(1, true, Templates.WORK, 0, false, false)))
            assertTrue(FirstRunGuide.Step.MEMBERS in done(FirstRunGuide.Facts(1, true, Templates.PHOTOS, 0, false, false)))
            assertTrue(FirstRunGuide.Step.PASSPHRASE in done(FirstRunGuide.Facts(0, false, "", 0, true, false)))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `a file or a missing folder is never sent to the recycle bin as a folder`() {
        val dir = Files.createTempDirectory("fv-bin").toFile()
        try {
            val file = File(dir, "note.txt").apply { writeText("made up") }
            assertFalse(RecycleBin.moveFolderTo(file))
            assertFalse(RecycleBin.moveFolderTo(File(dir, "missing")))
            assertTrue(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
