// Copied from Family Vault vault/src/main/java/com/familyvault/app/PdfScratch.kt at commit ae75b70;
// changes: package name; com.tom_roush.pdfbox.io -> org.apache.pdfbox.io.
package familyvault.core

import org.apache.pdfbox.io.MemoryUsageSetting
import java.io.File

/**
 * Scratch space for PdfBox's short opens (password checks, checking unlocked copies, page
 * counts): 32 MB in memory, the rest in files in one app-cache folder. That folder is cleared
 * when the app starts ([clear]), so scratch from a decrypted PDF never stays behind after a
 * crash. The cache is app-private and excluded from backup.
 */
object PdfScratch {
    private const val MEMORY = 32L * 1024 * 1024

    val dir: File get() = File(System.getProperty("java.io.tmpdir") ?: "/tmp", "pdf-scratch-short").apply { mkdirs() }

    fun memory(): MemoryUsageSetting = MemoryUsageSetting.setupMixed(MEMORY).setTempDir(dir)

    /** Called once at app start, before any PDF is opened. */
    fun clear() {
        File(System.getProperty("java.io.tmpdir") ?: "/tmp", "pdf-scratch-short").deleteRecursively()
    }
}
