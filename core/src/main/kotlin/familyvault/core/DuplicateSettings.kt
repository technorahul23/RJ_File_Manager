package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * The owner's choices for the duplicate finder (Prompt 5, docs/SPEC.md section 7): one limit
 * for pictures, one for documents, "exact copies only", and the Selection assistant's order.
 * New on the PC. Sealed like the other settings, because it may hold a folder path.
 */
class DuplicateSettings(private val store: SealedJson) {

    /** What the Selection assistant can put first when it chooses the copy to keep. */
    enum class Prefer { LARGEST, HIGHEST_RESOLUTION, NEWEST, OLDEST, IN_FOLDER }

    fun isUnreadable(): Boolean = store.isUnreadable()

    /** Pictures alike at this percent or more are duplicates: 70 to 100, 90 unless the owner changed it. */
    val imageLimit: Int get() = limit(IMAGE, DEFAULT_IMAGE)

    /** Documents whose text is alike at this percent or more are duplicates: 70 to 100, 95 by default. */
    val textLimit: Int get() = limit(TEXT, DEFAULT_TEXT)

    /** Only files that are the same byte for byte. */
    val exactOnly: Boolean get() = store.load()?.optBoolean(EXACT) ?: false

    /** The owner's own order for choosing the copy to keep; empty: the app's order (spec section 7). */
    val prefer: List<Prefer>
        get() {
            val a = store.load()?.optJSONArray(PREFER) ?: return emptyList()
            return (0 until a.length()).mapNotNull { i -> Prefer.entries.firstOrNull { it.name == a.optString(i) } }.distinct()
        }

    /** "In folder X": selected with "Select folder", never typed. Null until then. */
    val preferFolder: String? get() = store.load()?.optString(FOLDER)?.takeIf { it.isNotEmpty() }

    fun setLimits(image: Int, text: Int): Boolean = edit {
        it.put(IMAGE, image.coerceIn(MIN, MAX)).put(TEXT, text.coerceIn(MIN, MAX))
    }

    fun setExactOnly(on: Boolean): Boolean = edit { it.put(EXACT, on) }

    fun setPrefer(order: List<Prefer>): Boolean = edit { it.put(PREFER, JSONArray(order.distinct().map { p -> p.name })) }

    fun setPreferFolder(folder: File?): Boolean {
        if (folder != null && !folder.isDirectory) return false
        return edit { it.put(FOLDER, folder?.absolutePath.orEmpty()) }
    }

    private fun limit(key: String, default: Int): Int = (store.load()?.optInt(key, default) ?: default).coerceIn(MIN, MAX)

    private fun edit(change: (JSONObject) -> Unit): Boolean = synchronized(this) {
        val state = store.load() ?: return false
        change(state)
        store.save(state)
    }

    companion object {
        const val KEY_ALIAS = "fv_dup_settings"
        const val DEFAULT_IMAGE = 90
        const val DEFAULT_TEXT = 95
        const val MIN = 70
        const val MAX = 100
        private const val IMAGE = "imageLimit"
        private const val TEXT = "textLimit"
        private const val EXACT = "exactOnly"
        private const val PREFER = "prefer"
        private const val FOLDER = "preferFolder"
    }
}
