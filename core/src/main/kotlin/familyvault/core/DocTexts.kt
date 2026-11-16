package familyvault.core

import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

/**
 * The start of each document's text, kept so a document can be sorted again when the owner
 * changes members, numbers or rules, without reading (and recognising) it a second time
 * (Prompt 4, docs/SPEC.md section 5: "every waiting file is tried with the rules again"). New
 * on the PC.
 *
 * One small sealed file per document ([SealedJson] under a [RecoverableBox]): encrypted on the
 * disk, opened by Windows DPAPI or by the recovery passphrase. The text never goes into a log
 * or a report. The search index (a later prompt) will be built from the same text.
 */
class DocTexts(private val dir: File, private val box: SecretBox) {

    /** Keeps the first [MAX_CHARS] of [text] for the document at [path] as it is now ([key]). */
    fun put(path: String, key: String, text: String): Boolean =
        SealedJson(fileFor(path), box).save(JSONObject().put("path", path).put("key", key).put("text", text.take(MAX_CHARS)))

    /** The kept text, or null when there is none or the file changed since ([key] differs). */
    fun get(path: String, key: String): String? {
        val file = fileFor(path)
        if (!file.exists()) return null
        val o = SealedJson(file, box).load() ?: return null
        return if (o.optString("path") == path && o.optString("key") == key) o.optString("text") else null
    }

    private fun fileFor(path: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
        return File(dir, digest.take(16).joinToString("") { "%02x".format(it) } + ".bin")
    }

    companion object {
        /** Enough for the first pages, which is where the sender, the name and the date are. */
        const val MAX_CHARS = 40_000
        const val KEY_ALIAS = "fv_doc_texts"
    }
}
