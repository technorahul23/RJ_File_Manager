package familyvault.core

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The duplicate finder's Diagnostics lines, and the guard in front of the Windows Recycle Bin. */
class DuplicateChecksTest {

    private val isWindows = System.getProperty("os.name").lowercase().contains("windows")

    @Test
    fun `every duplicate line of Diagnostics passes, with counts only`() {
        // The lines use Windows key protection, as the app does.
        if (!isWindows) return
        val results = DuplicateChecks.all().map { it.run() }
        assertEquals(9, results.size)
        assertEquals(emptyList(), results.filter { !it.passed }.map { "${it.id}: ${it.count} of ${it.expected}" })
        assertEquals(results.size, results.map { it.id }.toSet().size)
    }

    @Test
    fun `the recycle bin refuses what it might not keep`() {
        val dir = Files.createTempDirectory("fv-bin").toFile()
        try {
            assertFalse(RecycleBin.moveTo(File(dir, "not-there.bin")), "no file: nothing to do")
            assertFalse(RecycleBin.moveTo(dir), "never a folder")
            // A network share has no Recycle Bin: Windows would delete the file for good.
            assertFalse(RecycleBin.canTake(File("\\\\server\\share\\paper.pdf")))
            assertTrue(dir.isDirectory)
        } finally {
            dir.deleteRecursively()
        }
    }

    /**
     * The real Windows Recycle Bin, with one small made-up file. Off unless asked for
     * (FV_REAL_RECYCLE_BIN=1), because it leaves that file in the Recycle Bin of the PC it runs on.
     */
    @Test
    fun `a made-up file really goes to the windows recycle bin`() {
        if (!isWindows || System.getenv("FV_REAL_RECYCLE_BIN") != "1") return
        val dir = Files.createTempDirectory("fv-bin-real").toFile()
        try {
            val file = File(dir, "family-vault-recycle-bin-test.txt").apply { writeText("Made by a Family Vault test. Safe to delete.") }
            assertTrue(RecycleBin.canTake(file), "this drive's Recycle Bin should take a small file")
            assertTrue(RecycleBin.moveTo(file))
            assertFalse(file.exists())
        } finally {
            dir.deleteRecursively()
        }
    }
}
