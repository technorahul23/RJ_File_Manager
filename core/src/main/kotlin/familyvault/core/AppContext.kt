package familyvault.core

import com.familyvault.web.core.AppPaths
import java.io.File

/**
 * Replaces `android.content.Context` in the code copied from the Android app
 * (docs/REUSE_MAP.md, tier B). The copied code only used `context.noBackupFilesDir`, so that
 * name is kept and points at the app data folder, %LOCALAPPDATA%\FamilyVaultWeb.
 */
class AppContext(val dataDir: File) {
    /** Same name as on Android, so the copied code stays unchanged. */
    val noBackupFilesDir: File get() = dataDir

    companion object {
        fun default(): AppContext = AppContext(AppPaths.default().root.toFile())
    }
}
