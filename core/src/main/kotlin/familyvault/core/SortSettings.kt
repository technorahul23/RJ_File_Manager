package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The owner's choices for sorting (Prompt 4, docs/SPEC.md sections 2, 4 and 5): the folders to
 * scan, the protected folders, the destination, Copy or Move, and the folder template. New on
 * the PC, not from the Android app.
 *
 * No folder is ever assumed: every list starts empty and holds only what the owner selected
 * with "Select folder". The file holds folder paths, so it is sealed ([SealedJson] under a
 * [RecoverableBox]) like the other settings (spec section 9).
 */
class SortSettings(private val store: SealedJson) {

    enum class Mode { COPY, MOVE }

    /** Why a folder was not accepted. */
    enum class Refused { NOT_A_FOLDER, INSIDE_DESTINATION, HOLDS_A_SCAN_FOLDER, NOT_SAVED }

    fun isUnreadable(): Boolean = store.isUnreadable()

    val scanFolders: List<String> get() = list(SCAN)
    val protectedFolders: List<String> get() = list(PROTECTED)

    /** Null until the owner selects one. */
    val destination: String? get() = store.load()?.optString(DESTINATION)?.takeIf { it.isNotEmpty() }

    /** Copy unless the owner chose Move (owner decision of 15 Nov 2026). */
    val mode: Mode get() = runCatching { Mode.valueOf(store.load()?.optString(MODE).orEmpty()) }.getOrDefault(Mode.COPY)

    /**
     * The owner's pattern for the names of sorted copies (Prompt 8, [NamePattern]); empty for the
     * standard names `<date>_<head>_<sender>`.
     */
    /**
     * Password PDFs (owner, 17 Nov 2026): false (the default) saves the sorted copy unlocked, as
     * a normal PDF that opens without its password; true copies the locked file as it is.
     */
    val keepPdfsLocked: Boolean get() = store.load()?.optBoolean(KEEP_LOCKED) ?: false

    fun setKeepPdfsLocked(keep: Boolean): Boolean = edit { it.put(KEEP_LOCKED, keep) }

    val namePattern: String get() = store.load()?.optString(NAME_PATTERN).orEmpty()

    /** Saves [pattern] (empty: back to the standard names). A pattern that cannot be used is refused. */
    fun setNamePattern(pattern: String): Boolean {
        val p = pattern.trim()
        if (p.isNotEmpty() && NamePattern.check(p) != null) return false
        return edit { it.put(NAME_PATTERN, if (p == NamePattern.DEFAULT) "" else p) }
    }

    /** The chosen folder template's id, or empty before the owner chose one. */
    val template: String get() = store.load()?.optString(TEMPLATE).orEmpty()

    /** Adds a folder to scan. A folder that is the destination, or inside it, is refused. */
    fun addScanFolder(folder: File): Refused? {
        if (!folder.isDirectory) return Refused.NOT_A_FOLDER
        destination?.let { if (SaveJob.isInside(folder, File(it))) return Refused.INSIDE_DESTINATION }
        return add(SCAN, folder)
    }

    fun removeScanFolder(path: String): Boolean = remove(SCAN, path)

    fun addProtectedFolder(folder: File): Refused? = if (!folder.isDirectory) Refused.NOT_A_FOLDER else add(PROTECTED, folder)

    fun removeProtectedFolder(path: String): Boolean = remove(PROTECTED, path)

    /** Sets where sorted files go. A folder that holds a folder to scan (or is one) is refused. */
    fun setDestination(folder: File): Refused? {
        if (!folder.isDirectory) return Refused.NOT_A_FOLDER
        if (scanFolders.any { SaveJob.isInside(File(it), folder) }) return Refused.HOLDS_A_SCAN_FOLDER
        return if (edit { it.put(DESTINATION, folder.absolutePath) }) null else Refused.NOT_SAVED
    }

    fun setMode(mode: Mode): Boolean = edit { it.put(MODE, mode.name) }

    fun setTemplate(id: String): Boolean = edit { it.put(TEMPLATE, id) }

    /**
     * True when [file] is in a protected folder: it is copied, never moved or removed. By the
     * paths as they are written, and by their real places on the disk: a protected folder
     * picked through a link (a junction) still protects its files. Review R1-F6: a canonical
     * path does not resolve a junction on every Java build, so that alone is not enough.
     */
    fun isProtected(file: File): Boolean {
        val folders = protectedFolders.map { File(it) }
        if (folders.any { SaveJob.isInside(file, it) }) return true
        val real = runCatching { file.toPath().toRealPath() }.getOrNull() ?: return false
        return folders.any { folder -> runCatching { real.startsWith(folder.toPath().toRealPath()) }.getOrDefault(false) }
    }

    private fun list(key: String): List<String> {
        val a = store.load()?.optJSONArray(key) ?: return emptyList()
        return (0 until a.length()).map { a.getString(it) }
    }

    private fun add(key: String, folder: File): Refused? {
        val path = folder.absolutePath
        val ok = edit { state ->
            val a = state.optJSONArray(key) ?: JSONArray()
            if ((0 until a.length()).none { a.getString(it).equals(path, ignoreCase = true) }) a.put(path)
            state.put(key, a)
        }
        return if (ok) null else Refused.NOT_SAVED
    }

    private fun remove(key: String, path: String): Boolean = edit { state ->
        val a = state.optJSONArray(key) ?: JSONArray()
        val kept = JSONArray()
        for (i in 0 until a.length()) if (!a.getString(i).equals(path, ignoreCase = true)) kept.put(a.getString(i))
        state.put(key, kept)
    }

    private fun edit(change: (JSONObject) -> Unit): Boolean = synchronized(this) {
        val state = store.load() ?: return false
        change(state)
        store.save(state)
    }

    companion object {
        private const val SCAN = "scanFolders"
        private const val PROTECTED = "protectedFolders"
        private const val DESTINATION = "destination"
        private const val MODE = "mode"
        private const val TEMPLATE = "template"
        private const val NAME_PATTERN = "namePattern"
        private const val KEEP_LOCKED = "keepPdfsLocked"
        const val KEY_ALIAS = "fv_sort_settings"
    }
}
