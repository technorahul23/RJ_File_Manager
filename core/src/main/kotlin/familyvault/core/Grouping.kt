// Copied from Family Vault vault/src/main/java/com/familyvault/app/Grouping.kt at commit ae75b70;
// changes: package name; EmbeddingModel and GemmaTextEmbedder (Android AI Edge RAG) left out, the
// TextEmbedder interface kept for an optional ONNX embedder later; Context -> AppContext;
// android.util.Base64 -> java.util.Base64.
// PC (Prompt 6): GroupStore.State.apart (documents the owner split off a group, never put back into
// it), kept by rename, merge and remove; Grouper.group takes it; Group.namedBy may be "ai".
package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/** Turns a document's text into a vector. Text stays in memory and is never logged. */
interface TextEmbedder : Closeable {
    fun embed(text: String): FloatArray
}

/**
 * Key words of a document, for grouping without the model and on top of it (spec section 5,
 * step 2): words of 3 letters or more, without common words and words every receipt or bill
 * has. The sender's lines at the top (issuer, shop, hospital) and a doctor's name count three
 * times. In memory and in the sealed store only.
 */
object KeyWords {

    class Features(
        /** Word to weight (1 or [STRONG]), in the order first seen. */
        val words: LinkedHashMap<String, Int>,
        /** The words of the top lines, in order, each line ended by [LINE_END], for a shared phrase. */
        val header: List<String>
    )

    const val STRONG = 3
    /** Marks the end of a top line in [Features.header]: a shared phrase never runs across two lines. */
    const val LINE_END = "|"
    private const val HEADER_LINES = 3
    private const val MAX_WORDS = 300
    private val WORD = Regex("[\\p{L}\\p{M}]{3,}")
    private val DOCTOR = Regex("(?i)\\b(?:dr|doctor)\\.?\\s+([\\p{L}]{3,})(?:\\s+([\\p{L}]{3,}))?")

    /** Common words, and words found on every kind of receipt, bill or statement. */
    val STOP: Set<String> = (
        "the and for with from this that are was were you your our not all any has have had will shall per page pages " +
            "date time total amount rupees rupee only receipt bill invoice number name address phone mobile email " +
            "qty quantity rate gst cgst sgst igst tax net paid cash card upi thank thanks visit again please " +
            "jan feb mar apr may jun jul aug sep sept oct nov dec january february march april june july august september october november december " +
            "item items description sub subtotal grand balance due payment received customer copy original duplicate " +
            "signature authorised authorized signatory place mode ref see over into its his her him she they them their " +
            "out off can may also each other than then there here which who whom what when where why how one two three"
        ).split(' ').filter { it.isNotEmpty() }.toSet()

    fun of(text: String): Features {
        val words = LinkedHashMap<String, Int>()
        val lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
        val header = mutableListOf<String>()
        for (line in lines.take(HEADER_LINES)) {
            for (m in WORD.findAll(line)) {
                val w = m.value.lowercase(Locale.ROOT)
                header += w
                if (w !in STOP) words[w] = STRONG
            }
            header += LINE_END
        }
        for (m in DOCTOR.findAll(text)) {
            for (g in 1..2) m.groups[g]?.value?.lowercase(Locale.ROOT)?.takeIf { it !in STOP }?.let { words[it] = STRONG }
        }
        for (m in WORD.findAll(text.take(MAX_CHARS))) {
            if (words.size >= MAX_WORDS) break
            val w = m.value.lowercase(Locale.ROOT)
            if (w !in STOP && w !in words) words[w] = 1
        }
        return Features(words, header)
    }

    private const val MAX_CHARS = 8000

    /** Weighted Dice overlap, 0 to 1: shared weight over all weight. */
    fun similarity(a: Map<String, Int>, b: Map<String, Int>): Double {
        val total = a.values.sum() + b.values.sum()
        if (total == 0) return 0.0
        var shared = 0
        for ((w, wa) in a) b[w]?.let { shared += minOf(wa, it) }
        return 2.0 * shared / total
    }

    /**
     * The longest run of words (up to 4) that every document has at its top, such as the shop
     * name, taken from the highest line that has one. R1 (self-test 22, "named false"): the top
     * line names the sender; a longer run on the address line below ("shop lake view road")
     * no longer wins over it. One word only when it is 5 letters or more. Null when there is none.
     */
    fun sharedPhrase(headers: List<List<String>>): String? {
        val first = headers.firstOrNull() ?: return null
        val joined = headers.map { " " + it.joinToString(" ") + " " }
        // The first document's top lines, each a run of words between line ends.
        val lines = mutableListOf<List<String>>()
        var current = mutableListOf<String>()
        for (w in first) {
            if (w == LINE_END) {
                lines += current
                current = mutableListOf()
            } else {
                current += w
            }
        }
        if (current.isNotEmpty()) lines += current
        for (line in lines) {
            for (n in minOf(4, line.size) downTo 1) {
                for (start in 0..line.size - n) {
                    val gram = line.subList(start, start + n)
                    if (gram.all { it in STOP }) continue
                    if (n == 1 && gram[0].length < 5) continue
                    val needle = " " + gram.joinToString(" ") + " "
                    if (joined.all { it.contains(needle) }) return gram.joinToString(" ")
                }
            }
        }
        return null
    }
}

/** One document's grouping features: key words, and the model's vector when it could run. */
class DocFeatures(
    val path: String,
    val key: String,
    val words: LinkedHashMap<String, Int>,
    val header: List<String>,
    val vector: FloatArray?
) {
    fun toJson(): JSONObject {
        val w = JSONArray()
        for ((word, weight) in words) w.put(JSONArray().put(word).put(weight))
        val o = JSONObject().put("path", path).put("key", key).put("words", w).put("header", JSONArray(header))
        vector?.let { v ->
            val bytes = ByteBuffer.allocate(v.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> v.forEach { b.putFloat(it) } }.array()
            o.put("vec", Base64.getEncoder().encodeToString(bytes))
        }
        return o
    }

    companion object {
        fun fromJson(o: JSONObject): DocFeatures? {
            val path = o.optString("path").takeIf { it.isNotEmpty() } ?: return null
            val words = LinkedHashMap<String, Int>()
            o.optJSONArray("words")?.let { a -> for (i in 0 until a.length()) a.optJSONArray(i)?.let { words[it.optString(0)] = it.optInt(1, 1) } }
            val header = o.optJSONArray("header")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            val vector = o.optString("vec").takeIf { it.isNotEmpty() }?.let { s ->
                runCatching {
                    val b = ByteBuffer.wrap(Base64.getDecoder().decode(s)).order(ByteOrder.LITTLE_ENDIAN)
                    FloatArray(b.remaining() / 4) { b.getFloat() }
                }.getOrNull()
            }
            return DocFeatures(path, o.optString("key"), words, header, vector)
        }

        fun of(path: String, key: String, text: String, vector: FloatArray?): DocFeatures {
            val k = KeyWords.of(text)
            return DocFeatures(path, key, k.words, k.header, vector)
        }
    }
}

/**
 * Grouping features per document, one sealed record each ([SealedLog] under a
 * [RecoverableBox], so the recovery passphrase opens it too); the last record for a path wins.
 * Key words and vectors come from documents: never in the report.
 */
class GroupFeatures(private val log: SealedLog) {

    fun add(f: DocFeatures): Boolean = log.append(f.toJson())

    fun latest(): Pair<Map<String, DocFeatures>, Int> {
        val (records, bad) = log.readAll()
        val out = linkedMapOf<String, DocFeatures>()
        for (r in records) DocFeatures.fromJson(r)?.let { out[it.path] = it }
        return out to bad
    }

    fun reseal(): Boolean = log.reseal()

    companion object {
        const val KEY_ALIAS = "fv_group_features"

        fun forApp(context: AppContext, ring: KeyRing = KeyRing.forApp(context)) =
            GroupFeatures(SealedLog(File(context.noBackupFilesDir, "secrets/group-features.log"), RecoverableBox(KEY_ALIAS, ring)))
    }
}

/**
 * The groups of documents that fit no category (spec section 5), sealed whole ([SealedJson]
 * under a [RecoverableBox]). A group the owner renamed or merged is kept as it is: its
 * documents stay, and new look-alike documents may join it. The others are worked out again
 * each time. Single documents are "Unsorted".
 */
class GroupStore(private val store: SealedJson) {

    class Group(
        val id: String,
        val name: String,
        /** True once the owner renamed or merged it: never split again. */
        val byOwner: Boolean,
        /** How the name came: "owner", "gemma" or "words". */
        val namedBy: String,
        val docs: List<String>
    ) {
        val folder: String get() = "${Grouper.OTHER}/$name"

        fun toJson(): JSONObject = JSONObject().put("id", id).put("name", name).put("owner", byOwner).put("namedBy", namedBy).put("docs", JSONArray(docs))

        companion object {
            fun fromJson(o: JSONObject): Group = Group(
                o.optString("id"), o.optString("name"), o.optBoolean("owner"), o.optString("namedBy"),
                o.optJSONArray("docs")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
            )
        }
    }

    class State(
        val groups: List<Group>,
        val unsorted: List<String>,
        val byModel: Int,
        val byWords: Int,
        /** PC (Prompt 6): document path to the ids of groups the owner split it off; it never joins them again. */
        val apart: Map<String, Set<String>> = emptyMap()
    )

    /** The groups, or null when the store cannot be opened (it is never written over). */
    fun load(): State? {
        val o = store.load() ?: return null
        val groups = o.optJSONArray("groups")?.let { a -> (0 until a.length()).map { Group.fromJson(a.getJSONObject(it)) } }.orEmpty()
        val unsorted = o.optJSONArray("unsorted")?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        val apart = o.optJSONObject("apart")?.let { a ->
            a.keySet().associateWith { k -> a.optJSONArray(k)?.let { ids -> (0 until ids.length()).map { ids.getString(it) }.toSet() }.orEmpty() }
        }.orEmpty()
        return State(groups, unsorted, o.optInt("byModel"), o.optInt("byWords"), apart)
    }

    fun save(state: State): Boolean = store.save(
        JSONObject().put("groups", JSONArray(state.groups.map { it.toJson() })).put("unsorted", JSONArray(state.unsorted))
            .put("byModel", state.byModel).put("byWords", state.byWords)
            .put("apart", JSONObject().also { a -> for ((path, ids) in state.apart) a.put(path, JSONArray(ids.toList())) })
    )

    fun isUnreadable(): Boolean = store.isUnreadable()

    fun reseal(): Boolean = synchronized(this) { store.reseal() }

    /** The owner's new name; the group is then kept as it is. */
    fun rename(id: String, name: String): Boolean = change { s ->
        val clean = Grouper.cleanName(name) ?: return@change null
        State(s.groups.map { if (it.id == id) Group(it.id, clean, true, "owner", it.docs) else it }, s.unsorted, s.byModel, s.byWords, s.apart)
    }

    /** [fromId]'s documents join [intoId], which keeps its name and is then kept as it is. */
    fun merge(fromId: String, intoId: String): Boolean = change { s ->
        val from = s.groups.firstOrNull { it.id == fromId } ?: return@change null
        if (fromId == intoId || s.groups.none { it.id == intoId }) return@change null
        val groups = s.groups.filter { it.id != fromId }.map {
            if (it.id == intoId) Group(it.id, it.name, true, it.namedBy, (it.docs + from.docs).distinct()) else it
        }
        State(groups, s.unsorted, s.byModel, s.byWords, s.apart)
    }

    /** The group is gone once its documents are filed in a real category. */
    fun remove(id: String): Boolean = change { s -> State(s.groups.filter { it.id != id }, s.unsorted, s.byModel, s.byWords, s.apart) }

    private fun change(edit: (State) -> State?): Boolean = synchronized(this) {
        val state = load() ?: return false
        val next = edit(state) ?: return false
        save(next)
    }

    companion object {
        const val KEY_ALIAS = "fv_groups"

        fun forApp(context: AppContext, ring: KeyRing = KeyRing.forApp(context)) =
            GroupStore(SealedJson(File(context.noBackupFilesDir, "secrets/groups.bin"), RecoverableBox(KEY_ALIAS, ring)))
    }
}

/**
 * Puts look-alike documents together (spec section 5, steps 2 to 4). Similarity is the key-word
 * overlap, mixed with the EmbeddingGemma vectors when both documents have one. Documents join
 * when their average similarity is at least the owner's limit (70 % by default, 70 to 90 %).
 * Groups the owner renamed or merged keep their documents and may take new ones.
 */
object Grouper {

    const val OTHER = "Other"
    const val UNSORTED = "Unsorted"
    const val DEFAULT_PERCENT = 70
    const val MIN_PERCENT = 70
    const val MAX_PERCENT = 90

    /** How much the model's vector counts, next to the key words, when both documents have one. */
    private const val VECTOR_WEIGHT = 0.6

    fun similarity(a: DocFeatures, b: DocFeatures): Double {
        val words = KeyWords.similarity(a.words, b.words)
        val va = a.vector
        val vb = b.vector
        if (va == null || vb == null || va.size != vb.size || va.isEmpty()) return words
        return VECTOR_WEIGHT * cosine(va, vb).coerceIn(0.0, 1.0) + (1 - VECTOR_WEIGHT) * words
    }

    fun cosine(a: FloatArray, b: FloatArray): Double {
        var dot = 0.0
        var na = 0.0
        var nb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        if (na == 0.0 || nb == 0.0) return 0.0
        return dot / (sqrt(na) * sqrt(nb))
    }

    /** A cluster found: its documents, and the earlier group it continues (id and name), if any. */
    class Cluster(val docs: List<String>, val earlier: GroupStore.Group?)

    /**
     * The groups for [docs] at [percent] similarity. [earlier] groups the owner renamed or
     * merged keep their documents that are still here; a new document joins the one it is most
     * like, if it is like enough. The rest are joined by average likeness, closest pairs first.
     * Returns the clusters (2 or more documents) and the single documents. PC: a document never
     * joins a group named for it in [apart] (the owner split it off).
     */
    fun group(
        docs: List<DocFeatures>,
        earlier: List<GroupStore.Group>,
        percent: Int,
        apart: Map<String, Set<String>> = emptyMap()
    ): Pair<List<Cluster>, List<String>> {
        val limit = percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / 100.0
        val byPath = docs.associateBy { it.path }
        val kept = earlier.filter { it.byOwner }.map { g -> g to g.docs.filter { it in byPath }.toMutableList() }.filter { it.second.isNotEmpty() }
        val taken = kept.flatMap { it.second }.toMutableSet()
        val loose = mutableListOf<DocFeatures>()
        for (d in docs) {
            if (d.path in taken) continue
            val best = kept.filter { (g, _) -> g.id !in apart[d.path].orEmpty() }
                .map { (_, members) -> members to members.map { similarity(d, byPath.getValue(it)) }.average() }
                .filter { it.second >= limit }.maxByOrNull { it.second }
            if (best != null) {
                best.first += d.path
                taken += d.path
            } else {
                loose += d
            }
        }
        // Average-linkage joining of the rest.
        val clusters = loose.map { mutableListOf(it) }.toMutableList()
        val n = clusters.size
        val sim = Array(n) { i -> DoubleArray(n) { j -> if (i == j) 0.0 else similarity(loose[i], loose[j]) } }
        val alive = BooleanArray(n) { true }
        while (true) {
            var bi = -1
            var bj = -1
            var best = limit
            for (i in 0 until n) {
                if (!alive[i]) continue
                for (j in i + 1 until n) {
                    if (alive[j] && sim[i][j] >= best) {
                        best = sim[i][j]
                        bi = i
                        bj = j
                    }
                }
            }
            if (bi < 0) break
            val si = clusters[bi].size.toDouble()
            val sj = clusters[bj].size.toDouble()
            for (k in 0 until n) {
                if (!alive[k] || k == bi || k == bj) continue
                val s = (sim[bi][k] * si + sim[bj][k] * sj) / (si + sj)
                sim[bi][k] = s
                sim[k][bi] = s
            }
            clusters[bi].addAll(clusters[bj])
            alive[bj] = false
        }
        val found = (0 until n).filter { alive[it] }.map { clusters[it] }
        val singles = found.filter { it.size == 1 }.map { it[0].path }
        val autoEarlier = earlier.filter { !it.byOwner }
        val used = mutableSetOf<String>()
        val result = kept.map { (g, members) -> Cluster(members.toList(), g) }.toMutableList()
        for (c in found.filter { it.size >= 2 }) {
            val paths = c.map { it.path }
            // The earlier automatic group sharing most documents keeps its id and name.
            val match = autoEarlier.filter { it.id !in used }
                .map { it to it.docs.count { d -> d in paths } }.filter { it.second > 0 }.maxByOrNull { it.second }?.first
            match?.let { used += it.id }
            result += Cluster(paths, match)
        }
        return result to singles
    }

    /**
     * A folder name from what the documents share: their common top-line words (the shop or
     * sender), else their strongest shared key words. No digits, so no number gets in.
     */
    fun nameFromWords(docs: List<DocFeatures>): String {
        KeyWords.sharedPhrase(docs.map { it.header })?.let { phrase -> cleanName(titleCase(phrase))?.let { return it } }
        val shared = sharedWords(docs).take(3)
        return cleanName(titleCase(shared.joinToString(" "))) ?: "Group"
    }

    /** Words every document has, strongest first, in the first document's order. */
    fun sharedWords(docs: List<DocFeatures>): List<String> {
        val first = docs.firstOrNull() ?: return emptyList()
        return first.words.keys.filter { w -> docs.all { w in it.words } }
            .sortedByDescending { w -> docs.minOf { it.words[w] ?: 0 } }
    }

    /** The question for Gemma: a short folder name from the words the documents share. */
    fun namePrompt(shared: List<String>): String =
        "These documents are alike. Words they share: ${shared.take(20).joinToString(", ")}.\n" +
            "Reply with only a short folder name of 2 to 5 words that says what they are, for example: Apollo Pharmacy receipts"

    /** Gemma's answer made into a folder name, or null. */
    fun nameFromGemma(answer: String): String? =
        answer.lineSequence().map { it.trim().trim('*', '"', '\'', '`', '.', ' ').removePrefix("Folder name:").trim() }
            .firstOrNull { it.isNotEmpty() }?.let { cleanName(it) }

    /**
     * A safe folder name: letters, spaces, & and - only, at most 40 characters; never a digit
     * (no account number gets in), never "Unsorted". Null when nothing is left.
     */
    fun cleanName(raw: String): String? {
        val s = raw.replace(Regex("[^\\p{L}\\p{M} &\\-]"), " ").replace(Regex("\\s+"), " ").trim(' ', '-', '&').take(40).trim()
        if (s.isEmpty()) return null
        return if (s.equals(UNSORTED, ignoreCase = true)) "$s group" else s
    }

    private fun titleCase(s: String): String =
        s.split(' ').filter { it.isNotEmpty() }.joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(Locale.ROOT) } }

    fun newId(): String = UUID.randomUUID().toString()
}

/**
 * Moving a group into a real category (spec section 5, step 5): each of its documents is filed
 * as the owner chose, as a correction would, and the group is gone. If the owner ticks it, the
 * words the documents share at the top (the shop or sender) become a rule for that category,
 * so future files like these go there.
 */
class GroupMove(
    private val groups: GroupStore,
    private val features: GroupFeatures,
    private val results: ClassResults,
    private val correction: Correction,
    private val ownerRules: OwnerRules
) {
    /** How many documents were filed, and whether a rule was saved; null when nothing could be done. */
    class Outcome(val filed: Int, val ruleSaved: Boolean)

    fun move(groupId: String, memberId: String, category: String, addRule: Boolean): Outcome? {
        val group = groups.load()?.groups?.firstOrNull { it.id == groupId } ?: return null
        val latest = results.latest().first
        var filed = 0
        for (path in group.docs) {
            val before = latest[path] ?: continue
            if (correction.apply(before, memberId, category, null, null, false, emptyList())) filed++
        }
        var ruleSaved = false
        if (addRule) {
            val known = features.latest().first
            val phrase = KeyWords.sharedPhrase(group.docs.mapNotNull { known[it]?.header })
            if (phrase != null) ruleSaved = ownerRules.addPhrase(phrase, category)
        }
        if (filed == group.docs.size) groups.remove(groupId)
        return Outcome(filed, ruleSaved)
    }

    companion object {
        fun forApp(context: AppContext): GroupMove {
            val ring = KeyRing.forApp(context)
            return GroupMove(
                GroupStore.forApp(context, ring), GroupFeatures.forApp(context, ring), ClassResults.forApp(context),
                Correction.forApp(context), OwnerRules.forApp(context)
            )
        }
    }
}
