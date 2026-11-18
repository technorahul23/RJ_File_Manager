package familyvault.core

import com.sun.jna.platform.FileUtils
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
import com.sun.jna.platform.win32.WinReg
import java.io.File

/**
 * The Windows Recycle Bin (Prompt 5, docs/SPEC.md section 7): where a file goes after 30 days in
 * the Holding area. New on the PC.
 *
 * Windows deletes a file for good, without a word, when it is asked to recycle one and cannot:
 * on a drive with no Recycle Bin (network, many USB drives), when the owner or the company
 * switched the Recycle Bin off, or when the file is larger than the Recycle Bin of that drive.
 * Rule 3 forbids a permanent delete, so [moveTo] first makes sure the Recycle Bin will really
 * take the file ([canTake]); if it is not sure, it does nothing and the file stays in the
 * Holding area.
 */
object RecycleBin {

    private const val BIT_BUCKET = "Software\\Microsoft\\Windows\\CurrentVersion\\Explorer\\BitBucket"
    private const val POLICY = "Software\\Microsoft\\Windows\\CurrentVersion\\Policies\\Explorer"
    private const val MB = 1024L * 1024L

    private val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("windows")

    /** Moves [file] to the Recycle Bin. False, and nothing done, when the Recycle Bin might not take it. */
    fun moveTo(file: File): Boolean {
        if (!file.isFile || !canTake(file)) return false
        return try {
            FileUtils.getInstance().moveToTrash(file)
            !file.exists()
        } catch (e: Exception) {
            // The error names the file: never passed on (rule 5).
            false
        } catch (e: LinkageError) {
            false
        }
    }

    /**
     * True only when Windows will keep [file] in the Recycle Bin: a fixed drive of this PC, the
     * Recycle Bin not switched off (for the PC, the user or this drive), and the file smaller
     * than what this drive's Recycle Bin may hold. Anything that cannot be found out is a "no".
     */
    fun canTake(file: File): Boolean = canTake(file, file.length())

    /**
     * Prompt 10 ("Remove my data" when the app is uninstalled): moves the folder [dir] and all
     * it holds to the Recycle Bin in one step, so it can be put back from there. False, and
     * nothing done, when the Recycle Bin might not take all of it (the same checks as [canTake],
     * on the folder's total size). Never used on the owner's own files.
     */
    fun moveFolderTo(dir: File): Boolean {
        if (!dir.isDirectory) return false
        val bytes = runCatching { dir.walkTopDown().filter { it.isFile }.sumOf { it.length() } }.getOrNull() ?: return false
        if (!canTake(dir, bytes)) return false
        return try {
            FileUtils.getInstance().moveToTrash(dir)
            !dir.exists()
        } catch (e: Exception) {
            false
        } catch (e: LinkageError) {
            false
        }
    }

    /** [canTake] for [bytes] on the drive of [file]. */
    private fun canTake(file: File, bytes: Long): Boolean {
        if (!isWindows) return false
        return try {
            if (!FileUtils.getInstance().hasTrash()) return false
            val root = file.toPath().toAbsolutePath().root?.toString() ?: return false
            // A drive letter only: a network share has no Recycle Bin.
            if (!Regex("^[A-Za-z]:\\\\$").matches(root)) return false
            if (Kernel32.INSTANCE.GetDriveType(root) != WinBase.DRIVE_FIXED) return false
            if (flag(WinReg.HKEY_CURRENT_USER, POLICY, "NoRecycleFiles") || flag(WinReg.HKEY_LOCAL_MACHINE, POLICY, "NoRecycleFiles")) return false
            if (flag(WinReg.HKEY_CURRENT_USER, BIT_BUCKET, "NukeOnDelete")) return false
            val name = CharArray(64)
            if (!Kernel32.INSTANCE.GetVolumeNameForVolumeMountPoint(root, name, name.size)) return false
            // "\\?\Volume{...}\" -> "{...}"
            val guid = String(name).substringBefore('\u0000').substringAfter("Volume", "").trimEnd('\\')
            if (!guid.startsWith("{")) return false
            val volume = "$BIT_BUCKET\\Volume\\$guid"
            val limit = if (Advapi32Util.registryKeyExists(WinReg.HKEY_CURRENT_USER, volume)) {
                if (flag(WinReg.HKEY_CURRENT_USER, volume, "NukeOnDelete")) return false
                if (!Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, volume, "MaxCapacity")) return false
                // In megabytes; read without its sign.
                (Advapi32Util.registryGetIntValue(WinReg.HKEY_CURRENT_USER, volume, "MaxCapacity").toLong() and 0xFFFFFFFFL) * MB
            } else {
                // Never set for this drive: Windows starts with about 5 % of it. Stay well under.
                File(root).totalSpace / 50
            }
            // Half the limit, to leave room for doubt.
            bytes <= limit / 2
        } catch (e: Exception) {
            false
        } catch (e: LinkageError) {
            false
        }
    }

    private fun flag(root: WinReg.HKEY, key: String, value: String): Boolean =
        Advapi32Util.registryKeyExists(root, key) && Advapi32Util.registryValueExists(root, key, value) &&
            Advapi32Util.registryGetIntValue(root, key, value) != 0
}
