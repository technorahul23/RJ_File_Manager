package familyvault.core

import java.io.File

/**
 * Grouping the documents that fit no head (Prompt 6, docs/SPEC.md section 6). New on the PC; it
 * drives the copied [KeyWords], [Grouper], [GroupStore] and [GroupFeatures], as the phone's
 * GroupPass did (GroupWorker.kt, tier D, read for the idea):
 *
 * 1. The holding list: documents with no head, not filed, not adverts ([isUnmatched]).
 * 2. Key words for each ([DocFeatures]) and, when the owner has added an embedding model, a
 *    vector ([OnnxEmbedder]). Kept sealed, so the next run only does the new documents.
 * 3. [Grouper.group]: similarity = 0.6 × vector + 0.4 × key words when both have a vector, key
 *    words alone otherwise; the owner's limit (70 % by default, 70 to 90).
 * 4. Names from the words the documents share (the shop, sender or doctor). Groups of one stay in
 *    `Other/Unsorted`.
 *
 * The owner can rename, merge and split a group ([split]); moving a group to a head is done by
 * [SortService.moveGroup]. Names and words come from documents: screen only, never in a report.
 */
class GroupWork(
    private val store: GroupStore,
    private val features: GroupFeatures,
    private val settings: AiSettings,
    /** The latest classifier result of every document. */
    private val results: () -> Collection<Classifier.Result>,
    /** A document's kept text, or null. */
    private val textOf: (path: String, key: String) -> String?,
    private val board: JobBoard,
    private val makeEmbedder: (File) -> TextEmbedder = { OnnxEmbedder.open(it) }
) {

    /** Why the embedding model could not be used in the last run (a short code), or empty. */
    @Volatile var problem = ""
        private set

    /** Counts of the last run, for the screen and the report. */
    class Outcome(val refused: String, val documents: Int = 0, val groups: Int = 0, val grouped: Int = 0, val single: Int = 0, val byModel: Int = 0)

    @Volatile var last: Outcome? = null
        private set
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set

    /** The documents in the holding list now. */
    fun unmatched(): List<Classifier.Result> {
        val aiOn = settings.on
        return results().filter { isUnmatched(it, aiOn) }
    }

    /**
     * Key words (and vectors) for what is new, then the groups. [isStopped] is asked between
     * documents; a stopped run keeps what it made and saves no groups.
     */
    fun run(isStopped: () -> Boolean = { false }): Outcome {
        board.start(Job.GROUPING)
        try {
            val docs = unmatched()
            val folder = settings.embedFolder?.takeIf { EmbedModel.check(it) == null }
            val tag = folder?.let { EmbedModel.tag(it) }
            problem = if (settings.embedFolder != null && folder == null) MODEL_MISSING else ""
            val known = features.latest().first
            val have = mutableListOf<DocFeatures>()
            var embedder: TextEmbedder? = null
            var modelFailed = false
            done = 0
            total = docs.size
            try {
                for (r in docs) {
                    if (isStopped()) {
                        board.stopped(Job.GROUPING)
                        return Outcome(STOPPED).also { last = it }
                    }
                    done++
                    board.moved(Job.GROUPING, done, total)
                    val earlier = known[r.path]?.takeIf { baseKey(it.key) == r.key }
                    // Already made with the model in use now (or with key words only, when there is none).
                    if (earlier != null && (if (tag == null) true else earlier.key == "${r.key}#$tag" || modelFailed)) {
                        have += earlier
                        continue
                    }
                    val text = textOf(r.path, r.key)
                    if (text == null) {
                        earlier?.let { have += it }
                        continue
                    }
                    if (text.isBlank()) continue
                    var vector: FloatArray? = null
                    if (folder != null && !modelFailed) {
                        try {
                            val e = embedder ?: makeEmbedder(folder).also { embedder = it }
                            vector = e.embed(text).takeIf { v -> v.isNotEmpty() && v.all { it.isFinite() } }
                        } catch (t: Throwable) {
                            // A model that cannot run: key words only for this run, and the screen says so.
                            modelFailed = true
                            problem = MODEL_NOT_USABLE
                        }
                    }
                    val made = DocFeatures.of(r.path, if (vector != null) "${r.key}#$tag" else r.key, text, vector)
                    if (!features.add(made)) return Outcome(NOT_SAVED).also { last = it }
                    have += made
                }
            } finally {
                runCatching { embedder?.close() }
            }
            // Vectors of another model (or of a model the owner took away) are never compared.
            val usable = have.map { f -> if (f.vector != null && (tag == null || !f.key.endsWith("#$tag"))) withoutVector(f) else f }
            val outcome = regroup(usable)
            board.finish(Job.GROUPING, resultA = outcome.groups, resultB = outcome.single)
            return outcome.also { last = it }
        } catch (e: Exception) {
            board.problem(Job.GROUPING, JobBoard.describe(e))
            board.stopped(Job.GROUPING)
            return Outcome(FAILED).also { last = it }
        }
    }

    /** Groups [have] at the owner's limit and saves them. The owner's groups keep their names. */
    private fun regroup(have: List<DocFeatures>): Outcome = synchronized(store) {
        val before = store.load() ?: return Outcome(NOT_SAVED)
        val (clusters, singles) = Grouper.group(have, before.groups, settings.groupPercent, before.apart)
        val byPath = have.associateBy { it.path }
        val out = clusters.map { c ->
            val e = c.earlier
            if (e != null) GroupStore.Group(e.id, e.name, e.byOwner, e.namedBy, c.docs)
            else GroupStore.Group(Grouper.newId(), Grouper.nameFromWords(c.docs.mapNotNull { byPath[it] }), false, "words", c.docs)
        }
        val byModel = have.count { it.vector != null }
        val inHolding = have.map { it.path }.toSet()
        val apart = before.apart.filterKeys { it in inHolding }
        if (!store.save(GroupStore.State(uniqueNames(out), singles, byModel, have.size - byModel, apart))) return Outcome(NOT_SAVED)
        Outcome("", have.size, out.size, out.sumOf { it.docs.size }, singles.size, byModel)
    }

    // ---------------------------------------------------------------- what the screen shows

    /** One group as the screen shows it. Names and words come from documents: screen only. */
    class View(
        val id: String,
        val name: String,
        val byOwner: Boolean,
        val namedBy: String,
        val docs: List<String>,
        /** Words every document has, strongest first. */
        val shared: List<String>,
        /** The words a rule would use ("Move this group to a head"), or null when they share none. */
        val rulePhrase: String?
    ) {
        val folder: String get() = "${Folders.OTHER}/$name"
    }

    /** The groups, with only the documents still in the holding list; and the single documents. */
    fun views(): Pair<List<View>, List<String>> {
        val state = store.load() ?: return emptyList<View>() to emptyList()
        val holding = unmatched().map { it.path }.toSet()
        val known = features.latest().first
        val views = state.groups.mapNotNull { g ->
            val docs = g.docs.filter { it in holding }
            if (docs.isEmpty()) return@mapNotNull null
            val feats = docs.mapNotNull { known[it] }
            View(g.id, g.name, g.byOwner, g.namedBy, docs, Grouper.sharedWords(feats).take(SHARED_SHOWN), KeyWords.sharedPhrase(feats.map { it.header }))
        }
        return views to state.unsorted.filter { it in holding }
    }

    // ---------------------------------------------------------------- the owner's changes

    /**
     * Takes [paths] out of group [id]. Each part with two or more documents is (or stays) a group
     * the owner made, kept as it is; a part of one goes to `Other/Unsorted` and never joins the
     * other part again. False when nothing would be split.
     */
    fun split(id: String, paths: Set<String>): Boolean = synchronized(store) {
        val s = store.load() ?: return false
        val g = s.groups.firstOrNull { it.id == id } ?: return false
        val out = g.docs.filter { it in paths }
        val stay = g.docs.filter { it !in paths }
        if (out.isEmpty() || stay.isEmpty()) return false
        val known = features.latest().first
        val kept = if (stay.size >= 2) GroupStore.Group(g.id, g.name, true, g.namedBy, stay) else null
        val newer = if (out.size >= 2) {
            GroupStore.Group(Grouper.newId(), Grouper.nameFromWords(out.mapNotNull { known[it] }), true, "words", out)
        } else null
        val apart = s.apart.toMutableMap()
        fun keepApart(path: String, from: String?) {
            if (from != null) apart[path] = apart[path].orEmpty() + from
        }
        if (out.size == 1) keepApart(out[0], kept?.id)
        if (stay.size == 1) keepApart(stay[0], newer?.id)
        val singles = (if (out.size == 1) out else emptyList()) + (if (stay.size == 1) stay else emptyList())
        val groups = s.groups.flatMap { if (it.id == id) listOfNotNull(kept, newer) else listOf(it) }
        store.save(GroupStore.State(uniqueNames(groups), (s.unsorted + singles).distinct(), s.byModel, s.byWords, apart))
    }

    /**
     * Group [id] keeps only its documents still in the holding list (one filed by a rule since
     * keeps its head). False when there is no such group or none of it is left.
     */
    fun keepOnlyWaiting(id: String): Boolean = synchronized(store) {
        val s = store.load() ?: return false
        val g = s.groups.firstOrNull { it.id == id } ?: return false
        val holding = unmatched().map { it.path }.toSet()
        val docs = g.docs.filter { it in holding }
        if (docs.isEmpty()) return false
        if (docs.size == g.docs.size) return true
        val groups = s.groups.map { if (it.id == id) GroupStore.Group(it.id, it.name, it.byOwner, it.namedBy, docs) else it }
        store.save(GroupStore.State(groups, s.unsorted, s.byModel, s.byWords, s.apart))
    }

    /** The owner's limit for "same group", 70 to 90 %. */
    fun setPercent(percent: Int): Boolean = settings.setGroupPercent(percent)

    companion object {
        const val STOPPED = "STOPPED"
        const val NOT_SAVED = "NOT_SAVED"
        const val FAILED = "FAILED"
        const val MODEL_MISSING = "MODEL_MISSING"
        const val MODEL_NOT_USABLE = "MODEL_NOT_USABLE"
        private const val SHARED_SHOWN = 8

        /**
         * In the holding list (spec section 6): no head was found, it is not filed, and it is no
         * advert. A document waiting for the AI step counts only while the AI step is off; one the
         * AI step could not read counts. Filed and advert files are never grouped.
         */
        fun isUnmatched(r: Classifier.Result, aiOn: Boolean): Boolean =
            r.category == null && r.negatives.all { it == SortService.AI_FAILED } && when (r.settled) {
                Classifier.Settled.CHECK -> true
                Classifier.Settled.WAITING -> !aiOn
                else -> false
            }

        private fun baseKey(key: String) = key.substringBefore('#')

        private fun withoutVector(f: DocFeatures) = DocFeatures(f.path, baseKey(f.key), f.words, f.header, null)

        /**
         * Two groups never share a folder: "Pharmacy receipts two" for the second (from the phone's
         * GroupPass.uniqueNames; no digits in folder names).
         */
        fun uniqueNames(list: List<GroupStore.Group>): List<GroupStore.Group> {
            val seen = mutableMapOf<String, Int>()
            return list.map { g ->
                val n = (seen[g.name.lowercase()] ?: 0) + 1
                seen[g.name.lowercase()] = n
                if (n == 1) g else GroupStore.Group(g.id, g.name.take(30) + " " + spelled(n), g.byOwner, g.namedBy, g.docs)
            }
        }

        private fun spelled(n: Int): String = listOf("", "", "two", "three", "four", "five", "six", "seven", "eight", "nine").getOrElse(n) { "more" }
    }
}
