// Copied from Family Vault vault/src/main/java/com/familyvault/app/Duplicates.kt at commit ae75b70;
// changes: package name; only the pure parts: PhotoPrint.Print/percent/sameShape, TextPrint,
// FilePrint, DuplicatePrints, DuplicateStore, and from DuplicateFinder the Candidate and Block
// types, suggestKeep, group, kindOf and the last-copy check (lifted out of deleteChosen into
// LastCopy.check, same conditions). Left for Prompt 5: PhotoPrint.of/hashOf (Bitmap), the
// folder walk, removal (Holding area instead of delete) and DuplicateWorker. Context -> AppContext,
// android.util.Base64 -> java.util.Base64.
package familyvault.core

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.Base64
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * A picture's fingerprint for near-duplicate photos (T10, spec section 6a): a 64-bit
 * difference hash of the picture turned upright, plus its width over height. A resized or
 * re-sent WhatsApp copy keeps almost the same hash; a different photo does not.
 */
object PhotoPrint {

    class Print(val hash: Long, val aspect: Float)

    // PC: of(file) and hashOf(bitmap) are rewritten on BufferedImage in Prompt 5.

    /** How alike two hashes are, 0 to 100 (100: every bit the same). */
    fun percent(a: Long, b: Long): Int = (64 - java.lang.Long.bitCount(a xor b)) * 100 / 64

    /** Same shape: width over height within 3 %, so a crop never counts as a resized copy. */
    fun sameShape(a: Float, b: Float): Boolean = a > 0 && b > 0 && maxOf(a, b) / minOf(a, b) <= 1.03f
}

/**
 * A PDF's text fingerprint for same-content PDFs (T10): hashed runs of three words, and hashed
 * numbers on their own. Two PDFs match only when both are alike at the owner's limit (95 % by
 * default): a re-saved copy keeps every word and number, while two bills from one company
 * share the words but not the dates, amounts and bill numbers. No text is kept, only hashes.
 */
class TextPrint(val shingles: IntArray, val numbers: IntArray, val pages: Int) {

    companion object {
        /** Fewer words than this (a scan with no text, a blank page): not compared at all. */
        const val MIN_WORDS = 20
        private val TOKEN = Regex("[\\p{L}\\p{M}\\p{N}]+")

        fun of(text: String, pages: Int): TextPrint? {
            val words = TOKEN.findAll(text.lowercase(Locale.ROOT)).map { it.value }.toList()
            if (words.size < MIN_WORDS) return null
            val shingles = (0..words.size - 3).map { "${words[it]} ${words[it + 1]} ${words[it + 2]}".hashCode() }
            val numbers = words.filter { w -> w.any { it.isDigit() } }.map { it.hashCode() }
            return TextPrint(shingles.distinct().sorted().toIntArray(), numbers.distinct().sorted().toIntArray(), pages)
        }

        /** Shared over all, 0 to 1, for two sorted lists of hashes. Two empty lists are the same. */
        fun jaccard(a: IntArray, b: IntArray): Double {
            if (a.isEmpty() && b.isEmpty()) return 1.0
            var i = 0
            var j = 0
            var shared = 0
            while (i < a.size && j < b.size) {
                when {
                    a[i] == b[j] -> { shared++; i++; j++ }
                    a[i] < b[j] -> i++
                    else -> j++
                }
            }
            return shared.toDouble() / (a.size + b.size - shared)
        }

        /** How alike two PDFs' text is, 0 to 100: the lower of words-in-order and numbers. Page counts must agree. */
        fun percent(a: TextPrint, b: TextPrint): Int {
            if (a.pages > 0 && b.pages > 0 && a.pages != b.pages) return 0
            return (minOf(jaccard(a.shingles, b.shingles), jaccard(a.numbers, b.numbers)) * 100).toInt()
        }

        fun encode(values: IntArray): String {
            val buffer = ByteBuffer.allocate(values.size * 4)
            values.forEach { buffer.putInt(it) }
            return Base64.getEncoder().encodeToString(buffer.array())
        }

        fun decode(text: String): IntArray {
            val bytes = Base64.getDecoder().decode(text)
            val buffer = ByteBuffer.wrap(bytes)
            return IntArray(bytes.size / 4) { buffer.getInt() }
        }
    }
}

/** One file's fingerprints. [sha] is empty until another file of the same size makes it worth reading. */
data class FilePrint(
    val path: String,
    /** Size and time on the disk when it was fingerprinted ([ReadRecord.keyOf]). */
    val key: String,
    val sha: String,
    val photo: PhotoPrint.Print?,
    val text: TextPrint?
) {
    fun toJson(): JSONObject = JSONObject().put("path", path).put("key", key).put("sha", sha).apply {
        photo?.let { put("ph", java.lang.Long.toHexString(it.hash)).put("pa", it.aspect.toDouble()) }
        text?.let { put("ts", TextPrint.encode(it.shingles)).put("tn", TextPrint.encode(it.numbers)).put("tp", it.pages) }
    }

    companion object {
        fun fromJson(o: JSONObject): FilePrint? {
            val path = o.optString("path").ifEmpty { return null }
            val photo = o.optString("ph").takeIf { it.isNotEmpty() }?.let {
                PhotoPrint.Print(java.lang.Long.parseUnsignedLong(it, 16), o.optDouble("pa").toFloat())
            }
            val text = o.optString("ts").takeIf { it.isNotEmpty() }?.let {
                TextPrint(TextPrint.decode(it), TextPrint.decode(o.optString("tn")), o.optInt("tp"))
            }
            return FilePrint(path, o.optString("key"), o.optString("sha"), photo, text)
        }
    }
}

/**
 * Fingerprints per file, one sealed record each ([SealedLog] under a [RecoverableBox]); the
 * last record for a path wins. Kept outside `secrets/`, so they stay out of the vault backup:
 * they are worked out again from the files if lost.
 */
class DuplicatePrints(private val log: SealedLog) {

    fun add(p: FilePrint): Boolean = log.append(p.toJson())

    fun latest(): Pair<Map<String, FilePrint>, Int> {
        val (records, bad) = log.readAll()
        val out = HashMap<String, FilePrint>()
        for (r in records) FilePrint.fromJson(r)?.let { out[it.path] = it }
        return out to bad
    }

    companion object {
        const val KEY_ALIAS = "fv_dup_prints"

        fun forApp(context: AppContext, ring: KeyRing = KeyRing.forApp(context)) =
            DuplicatePrints(SealedLog(File(context.noBackupFilesDir, "duplicates/prints.log"), RecoverableBox(KEY_ALIAS, ring)))
    }
}

/**
 * The groups of duplicates found by the last finished search, and how many files the owner
 * deleted from them so far, sealed whole ([SealedJson] under a [RecoverableBox]). Paths are
 * shown on the Duplicates screen only; the report gets counts.
 */
class DuplicateStore(private val store: SealedJson) {

    enum class Kind { EXACT, PHOTO, PDF }

    class Item(
        val path: String,
        /** The saved copy's id when this file is a copy in the vault; null for a file on the phone. */
        val vaultId: String?,
        val size: Long,
        val modified: Long,
        val encrypted: Boolean,
        /** SHA-256 of the content, when it was read (always for exact copies). */
        val sha: String,
        /** How alike it is to the group's first file, 0 to 100 (100: the same file). */
        val percent: Int
    ) {
        val inVault: Boolean get() = vaultId != null

        fun toJson(): JSONObject = JSONObject().put("path", path).put("vault", vaultId ?: "").put("size", size).put("modified", modified)
            .put("encrypted", encrypted).put("sha", sha).put("percent", percent)

        companion object {
            fun fromJson(o: JSONObject) = Item(
                o.optString("path"), o.optString("vault").ifEmpty { null }, o.optLong("size"), o.optLong("modified"),
                o.optBoolean("encrypted"), o.optString("sha"), o.optInt("percent", 100)
            )
        }
    }

    class Group(val id: String, val kind: Kind, val items: List<Item>, val keep: String) {
        /** Space freed if every file but the suggested one were deleted (vault copies are never counted). */
        val freeable: Long get() = items.filter { !it.inVault && it.path != keep }.sumOf { it.size }

        fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind.name).put("keep", keep)
            .put("items", JSONArray(items.map { it.toJson() }))

        companion object {
            fun fromJson(o: JSONObject): Group? {
                val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrNull() ?: return null
                val items = o.optJSONArray("items")?.let { a -> (0 until a.length()).map { Item.fromJson(a.getJSONObject(it)) } }.orEmpty()
                return Group(o.optString("id"), kind, items, o.optString("keep"))
            }
        }
    }

    class State(
        val groups: List<Group>,
        /** Files looked at by the last finished search. */
        val files: Int,
        val finishedAt: Long,
        /** Files the owner deleted from the Duplicates screen, and the space that freed, since the start. */
        val deleted: Int,
        val freed: Long
    ) {
        val inGroups: Int get() = groups.sumOf { it.items.size }
        val freeable: Long get() = groups.sumOf { it.freeable }
    }

    /** The state, an empty one before the first search, or null when the store cannot be opened (never written over). */
    fun load(): State? {
        val o = store.load() ?: return null
        val groups = o.optJSONArray("groups")?.let { a -> (0 until a.length()).mapNotNull { Group.fromJson(a.getJSONObject(it)) } }.orEmpty()
        return State(groups, o.optInt("files"), o.optLong("finishedAt"), o.optInt("deleted"), o.optLong("freed"))
    }

    fun save(state: State): Boolean = store.save(
        JSONObject().put("groups", JSONArray(state.groups.map { it.toJson() })).put("files", state.files)
            .put("finishedAt", state.finishedAt).put("deleted", state.deleted).put("freed", state.freed)
    )

    fun isUnreadable(): Boolean = store.isUnreadable()

    companion object {
        const val KEY_ALIAS = "fv_dup_groups"

        fun forApp(context: AppContext, ring: KeyRing = KeyRing.forApp(context)) =
            DuplicateStore(SealedJson(File(context.noBackupFilesDir, "duplicates/groups.bin"), RecoverableBox(KEY_ALIAS, ring)))
    }
}

/**
 * PC, Prompt 2: the pure parts of Android's DuplicateFinder (T10): the file and block types, the
 * keep suggestion, the grouping and the last-copy check. Walking the folders and removing files
 * come in Prompt 5, where removal goes to the Holding area instead of a permanent delete (rule 3).
 */
class DuplicateFinder private constructor() {

    /** One file to look at: on the phone, or a saved copy in the vault ([vaultId]). */
    class Candidate(
        val path: String,
        val vaultId: String?,
        /** Content size: for an encrypted vault copy, the size once opened. */
        val size: Long,
        val modified: Long,
        val encrypted: Boolean,
        /** Known content fingerprint (vault copies); empty for files on the phone. */
        val knownSha: String,
        val key: String
    )

    enum class Block(val label: String) {
        LAST_COPY("it would leave no copy"),
        VAULT_COPY("a vault copy, removed only in Settings › Documents"),
        IN_VAULT("inside the vault folder"),
        WAITING_ORIGINAL("saved in the vault: use Originals ready to delete"),
        KEPT_COPY_GONE("the copy you keep is missing or changed"),
        GONE("already gone"),
        CHANGED("changed since it was checked"),
        NOT_DELETED("Android did not delete it"),
        NOT_FOUND("no longer in this group")
    }

    /**
     * The last-copy check from deleteChosen, unchanged: nothing is removed unless at least one copy
     * the owner keeps is still there and the same. Returns the block for all [toDelete], or null.
     */
    object LastCopy {
        fun check(group: DuplicateStore.Group, toDelete: List<DuplicateStore.Item>, stillThere: (DuplicateStore.Item) -> Boolean): Block? {
            val keepers = group.items.filter { k -> toDelete.none { it.path == k.path } }
            if (keepers.none { stillThere(it) }) {
                return if (keepers.isEmpty()) Block.LAST_COPY else Block.KEPT_COPY_GONE
            }
            return null
        }
    }

    companion object {
        private const val MAX_DEPTH = 12
        private const val PROGRESS_EVERY = 200
        /** First pages read for a PDF's text fingerprint. */
        const val TEXT_PAGES = 3

        /** T10 limits: photos 80 to 100 % (90 by default: at most 6 of 64 bits differ); PDF text 90 to 100 % (95). */
        const val DEFAULT_PHOTO_PERCENT = 90
        const val MIN_PHOTO_PERCENT = 80
        const val DEFAULT_TEXT_PERCENT = 95
        const val MIN_TEXT_PERCENT = 90
        const val MAX_PERCENT = 100

        private val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif")

        fun kindOf(path: String): DuplicateStore.Kind? = when (path.removeSuffix(SaveJob.ENCRYPTED_EXT).substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "pdf" -> DuplicateStore.Kind.PDF
            in PHOTO_EXTENSIONS -> DuplicateStore.Kind.PHOTO
            else -> null
        }

        private fun canonical(file: File): String? = try {
            file.canonicalPath
        } catch (e: IOException) {
            null
        }

        /** Keep the vault copy; else the largest file (the original, not a smaller re-sent copy); else the oldest. */
        fun suggestKeep(items: List<DuplicateStore.Item>): String =
            (items.firstOrNull { it.inVault } ?: items.sortedWith(compareByDescending<DuplicateStore.Item> { it.size }.thenBy { it.modified }).first()).path

        /**
         * Puts the files together: same SHA-256 first, then look-alike photos and PDFs with the
         * same text, at the limits. Each file is in one group at most. Compared with the first
         * (largest) file of a group, so a long chain of small changes never joins two different files.
         */
        fun group(entries: List<Pair<Candidate, FilePrint>>, photoLimit: Int, textLimit: Int): List<DuplicateStore.Group> {
            // Exact copies form one unit; every other file is a unit of its own.
            val units = mutableListOf<MutableList<Pair<Candidate, FilePrint>>>()
            val bySha = HashMap<String, MutableList<Pair<Candidate, FilePrint>>>()
            for (e in entries) {
                val sha = e.second.sha
                if (sha.isEmpty()) units += mutableListOf(e)
                else bySha.getOrPut(sha) { mutableListOf<Pair<Candidate, FilePrint>>().also { units += it } } += e
            }
            val parent = IntArray(units.size) { it }
            fun root(i: Int): Int {
                var r = i
                while (parent[r] != r) r = parent[r]
                return r
            }
            val percent = IntArray(units.size) { 100 }
            fun rep(i: Int) = units[i].firstOrNull { it.second.photo != null || it.second.text != null }?.second

            // Look-alike photos, largest first: each joins the first earlier photo alike enough.
            val photos = units.indices.filter { rep(it)?.photo != null }.sortedByDescending { units[it].maxOf { e -> e.first.size } }
            val photoHeads = mutableListOf<Int>()
            for (i in photos) {
                val p = rep(i)!!.photo!!
                val head = photoHeads.firstOrNull { h ->
                    val q = rep(h)!!.photo!!
                    PhotoPrint.sameShape(p.aspect, q.aspect) && PhotoPrint.percent(p.hash, q.hash) >= photoLimit
                }
                if (head == null) photoHeads += i
                else {
                    parent[i] = head
                    percent[i] = PhotoPrint.percent(p.hash, rep(head)!!.photo!!.hash)
                }
            }
            // PDFs with the same text, most text first. Alike at x % needs sizes within x % of each other.
            val pdfs = units.indices.filter { rep(it)?.text != null }.sortedByDescending { rep(it)!!.text!!.shingles.size }
            val pdfHeads = mutableListOf<Int>()
            for (i in pdfs) {
                val t = rep(i)!!.text!!
                val head = pdfHeads.firstOrNull { h ->
                    val u = rep(h)!!.text!!
                    t.shingles.size * 100 >= u.shingles.size * textLimit && TextPrint.percent(t, u) >= textLimit
                }
                if (head == null) pdfHeads += i
                else {
                    parent[i] = head
                    percent[i] = TextPrint.percent(t, rep(head)!!.text!!)
                }
            }

            val out = mutableListOf<DuplicateStore.Group>()
            for ((head, members) in units.indices.groupBy { root(it) }) {
                val items = members.flatMap { u ->
                    units[u].map { (c, p) -> DuplicateStore.Item(c.path, c.vaultId, c.size, c.modified, c.encrypted, p.sha, percent[u]) }
                }
                if (items.size < 2) continue
                val kind = when {
                    members.size == 1 -> DuplicateStore.Kind.EXACT
                    rep(head)?.photo != null -> DuplicateStore.Kind.PHOTO
                    else -> DuplicateStore.Kind.PDF
                }
                val id = sha256Of(items.map { it.path }.sorted().joinToString("\n").byteInputStream()).take(16)
                out += DuplicateStore.Group(id, kind, items, suggestKeep(items))
            }
            return out.sortedByDescending { it.freeable }
        }
    }
}
