// Partly ported from Family Vault vault/src/main/java/com/familyvault/app/VaultSettings.kt at
// commit ae75b70; changes: only the settings the copied files use so far (encryptedCategories,
// lastBackupAt, lastBackupPath) with the same names and defaults; SharedPreferences replaced by a
// JSON file in the app data folder (docs/REUSE_MAP.md: "store in the app's settings file").
// The other settings come with the code that uses them.
package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

class VaultSettings(context: AppContext, prefsName: String = PREFS) {
    private val file = File(context.noBackupFilesDir, "settings/$prefsName.json")

    /** Top-level categories whose saved copies are encrypted (FVT1). */
    var encryptedCategories: Set<String>
        get() = load().optJSONArray(KEY_ENCRYPTED)?.let { a -> (0 until a.length()).map { a.getString(it) }.toSet() } ?: DEFAULT_ENCRYPTED
        set(value) = edit { it.put(KEY_ENCRYPTED, JSONArray(value.toList())) }

    var lastBackupAt: Long
        get() = load().optLong(KEY_LAST_BACKUP, 0L)
        set(value) = edit { it.put(KEY_LAST_BACKUP, value) }

    var lastBackupPath: String
        get() = load().optString(KEY_LAST_BACKUP_PATH, "")
        set(value) = edit { it.put(KEY_LAST_BACKUP_PATH, value) }

    @Synchronized
    private fun load(): JSONObject = if (file.exists()) JSONObject(file.readText(Charsets.UTF_8)) else JSONObject()

    @Synchronized
    private fun edit(change: (JSONObject) -> Unit) {
        val o = load()
        change(o)
        file.parentFile.mkdirs()
        val temp = File(file.parentFile, "${file.name}.tmp")
        temp.writeText(o.toString(), Charsets.UTF_8)
        Files.move(temp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        private const val PREFS = "settings"
        private const val KEY_ENCRYPTED = "encryptedCategories"
        private const val KEY_LAST_BACKUP = "lastBackupAt"
        private const val KEY_LAST_BACKUP_PATH = "lastBackupPath"

        val DEFAULT_ENCRYPTED = setOf("Identity", "Medical", "Tax", "Bank Statements", "Demat & Investments")

        /** True when [categoryLabel]'s top-level category is in [tops]. Unknown kinds count as encrypted. */
        fun encryptedIn(tops: Set<String>, categoryLabel: String?): Boolean {
            val c = categoryLabel?.let { Categories.byLabel(it) } ?: return true
            return c.path.substringBefore('/') in tops
        }
    }
}
