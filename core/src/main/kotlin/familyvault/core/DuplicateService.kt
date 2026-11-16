package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * The duplicate finder on the PC (Prompt 5, docs/SPEC.md section 7). New on the PC; it uses the
 * pure parts copied from the Android app ([TextPrint], [PhotoPrint]) and the Holding area.
 *
 * - **Finding.** Every file in the folders the owner selected and in the destination. Exact
 *   copies: by size first, SHA-256 only for files that share a size. Look-alike pictures: two
 *   hashes ([PhotoHash]) and the same shape. Documents with the same text: [TextPrint] (runs of
 *   three words and the numbers, both at the limit). 80 % up to the limit, with a version word
 *   in a name or different dates: a Versions group, shown and never ticked. Fingerprints are
 *   kept in [PrintCache], so an unchanged file is never worked out twice.
 * - **Keep suggestion.** Each group's copies are ranked ([groups]); the first is kept and the
 *   others are ticked, except what must never be ticked: a file in a protected folder, a
 *   Versions file, an Office file that is not an exact copy.
 * - **Removing.** Only what the owner chose, and only after a summary ([prepare]) that the owner
 *   confirms ([remove]). Each file is moved to the Holding area on its own drive, after the
 *   copy that stays was read again and still matches. Never a delete, never the last copy.
 *   [undoLast] puts a removal back. After 30 days the Holding area empties into the Windows
 *   Recycle Bin ([emptyHolding]).
 *
 * Paths and names are kept sealed and returned for the screen only. [counts] is what a report
 * gets (rule 5).
 */
class DuplicateService(
    dataDir: File,
    box: (String) -> SecretBox,
    private val folders: SortSettings,
    private val holding: HoldingArea,
    private val holdingRootFor: (File) -> File? = { HoldingArea.driveHolding(it) },
    private val board: JobBoard = JobBoard(),
    /** What the reading job found out about each file, for "all pages readable". */
    private val reads: () -> Map<String, ReadRecord> = { emptyMap() },
    /** The text and page count of a Word, slides, sheet or text file; null when it has none. */
    private val textOf: (File, DocType) -> Pair<String, Int>? = { _, _ -> null },
    /** Why files may not be moved right now (another job is moving files), or null. */
    private val busy: () -> String? = { null },
    private val recycle: (File) -> Boolean = RecycleBin::moveTo,
    private val now: () -> Long = System::currentTimeMillis
) : Closeable {

    private val appDir = dataDir
    val settings = DuplicateSettings(SealedJson(File(dataDir, "secrets/duplicate-settings.bin"), box(DuplicateSettings.KEY_ALIAS)))
    private val store = SealedJson(File(dataDir, "duplicates/found.bin"), box(FOUND_ALIAS))
    private val journal = SealedLog(File(dataDir, "duplicates/removals.log"), box(JOURNAL_ALIAS), sync = true)
    private val cacheLazy = lazy {
        PrintCache(File(dataDir, "duplicates/prints.db"), SealedJson(File(dataDir, "duplicates/prints-key.bin"), box(PrintCache.KEY_ALIAS)))
    }
    private val cache: PrintCache get() = cacheLazy.value

    // ---------------------------------------------------------------- what was found

    enum class Kind { EXACT, IMAGE, DOCUMENT, VERSIONS }

    /** Which keep rules a file is ranked by. */
    enum class Family { IMAGE, PDF, OFFICE, OTHER }

    /** One file in a group, with the facts the keep rules need. For the screen only: it holds a path. */
    class Item(
        val path: String,
        val size: Long,
        val modified: Long,
        /** SHA-256 of the content when the group was found: the file is moved only while it still has it. */
        val sha: String,
        /** How alike it is to the group's first file, 0 to 100 (100: the same content). */
        val percent: Int,
        val family: Family,
        val width: Int = 0,
        val height: Int = 0,
        val format: String = "",
        val dpi: Int = 0,
        val takenAt: Long = 0,
        val pages: Int = 0,
        val allPages: Boolean = true,
        val textLayer: Boolean = false
    ) {
        val key: String get() = "$size:$modified"

        fun toJson(): JSONObject = JSONObject().put("path", path).put("size", size).put("modified", modified).put("sha", sha)
            .put("percent", percent).put("family", family.name).put("w", width).put("h", height).put("f", format).put("dpi", dpi)
            .put("t", takenAt).put("pages", pages).put("all", allPages).put("layer", textLayer)

        companion object {
            fun fromJson(o: JSONObject): Item? {
                val family = runCatching { Family.valueOf(o.optString("family")) }.getOrNull() ?: return null
                val path = o.optString("path").ifEmpty { return null }
                return Item(
                    path, o.optLong("size"), o.optLong("modified"), o.optString("sha"), o.optInt("percent", 100), family, o.optInt("w"),
                    o.optInt("h"), o.optString("f"), o.optInt("dpi"), o.optLong("t"), o.optInt("pages"), o.optBoolean("all", true), o.optBoolean("layer")
                )
            }
        }
    }

    /** [reason]: why these files are together (SAME_CONTENT, LOOKS_SAME, SAME_TEXT, VERSION_WORD, DATES_DIFFER). */
    class Group(val id: String, val kind: Kind, val reason: String, val items: List<Item>) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind.name).put("reason", reason).put("items", JSONArray(items.map { it.toJson() }))

        companion object {
            fun fromJson(o: JSONObject): Group? {
                val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrNull() ?: return null
                val items = o.optJSONArray("items")?.let { a -> (0 until a.length()).mapNotNull { Item.fromJson(a.getJSONObject(it)) } }.orEmpty()
                return Group(o.optString("id"), kind, o.optString("reason"), items)
            }
        }
    }

    class State(val groups: List<Group>, val files: Int, val finishedAt: Long, val removed: Int, val freed: Long)

    private val stateLock = Any()

    /** The last search's groups; an empty state before the first search; null when the store cannot be opened (never written over). */
    fun state(): State? = synchronized(stateLock) {
        val o = store.load() ?: return null
        val groups = o.optJSONArray("groups")?.let { a -> (0 until a.length()).mapNotNull { Group.fromJson(a.getJSONObject(it)) } }.orEmpty()
        State(groups, o.optInt("files"), o.optLong("finishedAt"), o.optInt("removed"), o.optLong("freed"))
    }

    private fun save(state: State): Boolean = synchronized(stateLock) {
        store.save(
            JSONObject().put("groups", JSONArray(state.groups.map { it.toJson() })).put("files", state.files)
                .put("finishedAt", state.finishedAt).put("removed", state.removed).put("freed", state.freed)
        )
    }

    // ---------------------------------------------------------------- the keep suggestion

    /** The keep rules, in the words of spec section 7. The higher score is kept. */
    enum class Rule { ALL_PAGES, MOST_PIXELS, HIGHER_DPI, TEXT_LAYER, LARGER, LOSSLESS, HAS_DATE, IN_DESTINATION, IN_FOLDER, OLDEST, NEWEST }

    /** One file as the screen shows it: ticked for removal or not, and why not. */
    class Row(
        val item: Item,
        val ticked: Boolean,
        /** Why it is not ticked: KEEP, PROTECTED, VERSION, NOT_EXACT; empty when ticked. */
        val why: String,
        val protected: Boolean,
        val inDestination: Boolean
    )

    /**
     * A group with its copies ranked: the first is the copy to keep. [keepReason] is the rule
     * that put it first (a [Rule] name), or NO_DIFFERENCE when the copies are alike in all of them.
     */
    class View(val group: Group, val rows: List<Row>, val keepReason: String) {
        /** Space freed if every ticked file were removed. */
        val freeable: Long get() = rows.filter { it.ticked }.sumOf { it.item.size }
    }

    private class Place(val protected: Boolean, val inDestination: Boolean, val inFolder: Boolean)

    private fun rulesFor(family: Family): List<Rule> {
        val own = settings.prefer.flatMap {
            when (it) {
                DuplicateSettings.Prefer.LARGEST -> listOf(Rule.LARGER)
                DuplicateSettings.Prefer.HIGHEST_RESOLUTION -> listOf(Rule.MOST_PIXELS, Rule.HIGHER_DPI)
                DuplicateSettings.Prefer.NEWEST -> listOf(Rule.NEWEST)
                DuplicateSettings.Prefer.OLDEST -> listOf(Rule.OLDEST)
                DuplicateSettings.Prefer.IN_FOLDER -> listOf(Rule.IN_FOLDER)
            }
        }
        val default = when (family) {
            Family.IMAGE -> listOf(Rule.MOST_PIXELS, Rule.LARGER, Rule.LOSSLESS, Rule.HAS_DATE, Rule.IN_DESTINATION, Rule.OLDEST)
            Family.PDF -> listOf(Rule.ALL_PAGES, Rule.HIGHER_DPI, Rule.TEXT_LAYER, Rule.LARGER, Rule.IN_DESTINATION, Rule.OLDEST)
            Family.OFFICE -> listOf(Rule.IN_DESTINATION, Rule.LARGER, Rule.NEWEST)
            Family.OTHER -> listOf(Rule.IN_DESTINATION, Rule.LARGER, Rule.OLDEST)
        }
        // Oldest and newest are one question: the owner's answer replaces the app's.
        val rest = default.filter { d -> d !in own && !(d in AGE && own.any { it in AGE }) }
        return own + rest
    }

    private fun score(rule: Rule, i: Item, place: Place): Long = when (rule) {
        Rule.ALL_PAGES -> if (i.allPages) 1 else 0
        Rule.MOST_PIXELS -> i.width.toLong() * i.height
        Rule.HIGHER_DPI -> i.dpi.toLong()
        Rule.TEXT_LAYER -> if (i.textLayer) 1 else 0
        Rule.LARGER -> i.size
        Rule.LOSSLESS -> if (i.format in LOSSLESS) 1 else 0
        Rule.HAS_DATE -> if (i.takenAt > 0) 1 else 0
        Rule.IN_DESTINATION -> if (place.inDestination) 1 else 0
        Rule.IN_FOLDER -> if (place.inFolder) 1 else 0
        Rule.OLDEST -> -i.modified
        Rule.NEWEST -> i.modified
    }

    /**
     * True when [file] is in a protected folder: by the paths as they are written, and by their
     * real places on the disk (a protected folder reached through a link is still protected).
     */
    private fun isProtected(file: File, protectedFolders: List<File>): Boolean {
        if (protectedFolders.any { SaveJob.isInside(file, it) }) return true
        val real = runCatching { file.toPath().toRealPath() }.getOrNull() ?: return false
        return protectedFolders.any { folder -> runCatching { real.startsWith(folder.toPath().toRealPath()) }.getOrDefault(false) }
    }

    /** Every group of the last search, each ranked and ticked under the settings as they are now. */
    fun groups(): List<View> {
        val state = state() ?: return emptyList()
        val destination = folders.destination?.let { File(it) }
        val preferFolder = settings.preferFolder?.let { File(it) }
        val protectedFolders = folders.protectedFolders.map { File(it) }
        return state.groups.map { group ->
            val places = group.items.associate { i ->
                val f = File(i.path)
                i.path to Place(
                    isProtected(f, protectedFolders),
                    destination != null && SaveJob.isInside(f, destination),
                    preferFolder != null && SaveJob.isInside(f, preferFolder)
                )
            }
            val rules = rulesFor(group.items.first().family)
            var order = Comparator<Item> { _, _ -> 0 }
            for (r in rules) order = order.thenByDescending { score(r, it, places.getValue(it.path)) }
            val ranked = group.items.sortedWith(order.thenBy { it.path })
            val keepReason = if (ranked.size < 2) NO_DIFFERENCE else rules.firstOrNull { r ->
                score(r, ranked[0], places.getValue(ranked[0].path)) > score(r, ranked[1], places.getValue(ranked[1].path))
            }?.name ?: NO_DIFFERENCE
            val rows = mutableListOf<Row>()
            for ((n, i) in ranked.withIndex()) {
                val place = places.getValue(i.path)
                val why = when {
                    n == 0 -> "KEEP"
                    group.kind == Kind.VERSIONS -> "VERSION"
                    place.protected -> "PROTECTED"
                    // Office and other files: only an exact copy of a file that stays is ticked.
                    (i.family == Family.OFFICE || i.family == Family.OTHER) &&
                        rows.none { !it.ticked && it.item.sha.isNotEmpty() && it.item.sha == i.sha } -> "NOT_EXACT"
                    else -> ""
                }
                rows += Row(i, why.isEmpty(), why, place.protected, place.inDestination)
            }
            View(group, rows, keepReason)
        }
    }

    /** Counts for the status line and the report. Counts only. */
    class Counts(
        val groups: Int, val exact: Int, val images: Int, val documents: Int, val versions: Int,
        /** Files looked at by the last search, and files that are in a group. */
        val files: Int, val inGroups: Int,
        /** Space the ticked files take. */
        val freeable: Long,
        /** Removed from the Duplicates page so far, and the space that freed. */
        val removed: Int, val freed: Long,
        /** In the Holding area now (all reasons), their size, and how many have been there 30 days. */
        val held: Int, val heldBytes: Long, val heldExpired: Int,
        val finishedAt: Long
    )

    fun counts(views: List<View> = groups()): Counts {
        val state = state()
        val held = holding.held()
        fun of(kind: Kind) = views.count { it.group.kind == kind }
        return Counts(
            views.size, of(Kind.EXACT), of(Kind.IMAGE), of(Kind.DOCUMENT), of(Kind.VERSIONS), state?.files ?: 0, views.sumOf { it.rows.size },
            views.sumOf { it.freeable }, state?.removed ?: 0, state?.freed ?: 0L, held.size, held.sumOf { it.size },
            holding.expired(now()).size, state?.finishedAt ?: 0L
        )
    }

    // ---------------------------------------------------------------- finding

    enum class Phase { IDLE, LISTING, HASHING, FINGERPRINTS, GROUPING, DONE, STOPPED, FAILED }

    private val finding = AtomicBoolean(false)
    private val working = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    @Volatile var phase = Phase.IDLE
        private set
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set
    /** Files left out because they are kept online only (reading one would download it). */
    @Volatile var onlineOnlySkipped = 0
        private set
    /** An error's class and system code only, never a path or text ([SafeText]). */
    @Volatile var problem = ""
        private set
    val isFinding: Boolean get() = finding.get()
    val isRemoving: Boolean get() = working.get()

    /** "Find duplicates now", in the background. Empty when it started; else why not. */
    fun start(): String {
        if (folders.scanFolders.isEmpty()) return NO_FOLDER
        if (working.get()) return REMOVING
        if (!finding.compareAndSet(false, true)) return FINDING
        stopRequested = false
        problem = ""
        phase = Phase.LISTING
        thread(isDaemon = true, name = "duplicates") {
            try {
                phase = run()
            } finally {
                finding.set(false)
            }
        }
        return ""
    }

    fun stop() {
        stopRequested = true
    }

    /** The search in this thread, for tests and Diagnostics. */
    fun find(): Phase {
        if (folders.scanFolders.isEmpty()) return Phase.IDLE
        if (working.get() || !finding.compareAndSet(false, true)) return phase
        stopRequested = false
        problem = ""
        try {
            phase = run()
            return phase
        } finally {
            finding.set(false)
        }
    }

    private fun run(): Phase {
        board.start(Job.DUPLICATES)
        try {
            val result = search()
            if (result == Phase.DONE) {
                val s = state()
                board.finish(Job.DUPLICATES, resultA = s?.groups?.size ?: 0, resultB = s?.files ?: 0)
            } else {
                board.stopped(Job.DUPLICATES)
            }
            return result
        } catch (e: Throwable) {
            problem = SafeText.of(e)
            board.problem(Job.DUPLICATES, problem)
            board.stopped(Job.DUPLICATES)
            return Phase.FAILED
        } finally {
            if (cacheLazy.isInitialized()) cache.flush()
        }
    }

    /** One file of the search. [body] is what the cache has for it, added to as it is worked out. */
    private class Found(val file: File, val size: Long, val modified: Long, val family: Family, val type: DocType?) {
        val path: String = file.path
        var body = JSONObject()
        val sha: String get() = body.optString("sha")
        val photo: PhotoHash.Print?
            get() = body.optJSONObject("ph")?.let { PhotoHash.Print(it.optLong("d"), it.optLong("p"), it.optDouble("a").toFloat()) }
        var text: TextPrint? = null
        /** Still the file that was listed. */
        fun unchanged(): Boolean = file.isFile && file.length() == size && file.lastModified() == modified
    }

    private fun search(): Phase {
        phase = Phase.LISTING
        done = 0
        total = 0
        holding.recover()
        // Files held for 30 days go to the Recycle Bin, when it is safe (see emptyHolding).
        emptyHolding()
        val files = list()
        if (stopRequested) return Phase.STOPPED
        for (f in files) cache.get(f.path, f.size, f.modified)?.let { f.body = it }

        // Exact copies: only files that share a size are read.
        phase = Phase.HASHING
        val sameSize = files.groupBy { it.size }.values.filter { it.size > 1 }.flatten()
        progress(0, sameSize.size)
        for ((n, f) in sameSize.withIndex()) {
            if (stopRequested) return Phase.STOPPED
            ensureSha(f)
            progress(n + 1, sameSize.size)
        }

        // Look-alike pictures and documents with the same text.
        val exactOnly = settings.exactOnly
        if (!exactOnly) {
            phase = Phase.FINGERPRINTS
            val wanted = files.filter { (it.family == Family.IMAGE && !it.body.optBoolean("pt")) || (docKind(it) != null && !it.body.optBoolean("tt")) }
            progress(0, wanted.size)
            val count = AtomicInteger(0)
            val pool = Executors.newFixedThreadPool((Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, MAX_THREADS)) { r ->
                Thread(r, "duplicates-prints").apply { isDaemon = true }
            }
            try {
                for (f in wanted) {
                    pool.execute {
                        if (!stopRequested) runCatching { fingerprint(f) }
                        progress(count.incrementAndGet(), wanted.size)
                    }
                }
                pool.shutdown()
                while (!pool.awaitTermination(WAIT_MS, TimeUnit.MILLISECONDS)) Unit
            } finally {
                pool.shutdownNow()
            }
            if (stopRequested) return Phase.STOPPED
            for (f in files) {
                f.body.optJSONObject("tx")?.let {
                    f.text = runCatching { TextPrint(TextPrint.decode(it.optString("ts")), TextPrint.decode(it.optString("tn")), it.optInt("tp")) }.getOrNull()
                }
            }
        }

        phase = Phase.GROUPING
        val groups = group(files, settings.imageLimit, settings.textLimit, exactOnly)
        if (stopRequested) return Phase.STOPPED
        cache.flush()
        val before = state() ?: return Phase.FAILED.also { problem = "STORE_UNREADABLE" }
        if (!save(State(groups, files.size, now(), before.removed, before.freed))) return Phase.FAILED.also { problem = "NOT_SAVED" }
        return Phase.DONE
    }

    private fun progress(d: Int, t: Int) {
        done = d
        total = t
        if (d % PROGRESS_EVERY == 0 || d == t) board.moved(Job.DUPLICATES, d, t)
    }

    /**
     * Every file under the folders to scan and the destination. Hidden folders, the app's own
     * folders and the Holding areas are left out. A link or junction is never followed, so the
     * walk cannot leave the folders the owner selected. Read-only.
     */
    private fun list(): List<Found> {
        // Each chosen folder by its real place on the disk, so every path listed is a real one
        // even when the owner picked the folder through a link.
        val roots = (folders.scanFolders + listOfNotNull(folders.destination)).map { File(it) }.filter { it.isDirectory }
            .mapNotNull { runCatching { it.toPath().toRealPath().toFile() }.getOrNull() }
        val skip = (listOf(appDir) + roots.mapNotNull { holdingRootFor(it) }).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }.toSet()
        val visited = hashSetOf<String>()
        val seen = hashSetOf<String>()
        val out = mutableListOf<Found>()
        var online = 0
        val pending = ArrayDeque<Pair<File, Int>>()
        for (r in roots) pending.addLast(r to 0)
        while (pending.isNotEmpty() && !stopRequested) {
            val (folder, depth) = pending.removeFirst()
            val real = runCatching { folder.canonicalPath }.getOrNull() ?: continue
            if (real in skip || !visited.add(real)) continue
            for (child in folder.listFiles() ?: continue) {
                val attrs = try {
                    Files.readAttributes(child.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                } catch (e: Exception) {
                    continue
                }
                // A link or a junction (Windows reports it as "other"): not followed, not listed.
                if (attrs.isSymbolicLink || attrs.isOther) continue
                if (attrs.isDirectory) {
                    if (!child.name.startsWith(".") && depth < MAX_DEPTH) pending.addLast(child to depth + 1)
                    continue
                }
                if (!attrs.isRegularFile || attrs.size() <= 0L || child.name.startsWith(".")) continue
                if (isOnlineOnly(child)) {
                    online++
                    continue
                }
                val canonical = runCatching { child.canonicalPath }.getOrNull() ?: continue
                if (!seen.add(canonical.lowercase(Locale.ROOT))) continue
                val type = DocType.of(child.name)
                out += Found(child, attrs.size(), attrs.lastModifiedTime().toMillis(), familyOf(type), type)
                if (out.size % PROGRESS_EVERY == 0) progress(out.size, 0)
            }
        }
        onlineOnlySkipped = online
        return out
    }

    /** A cloud folder's placeholder: opening it would make Windows download the file. */
    private fun isOnlineOnly(file: File): Boolean = try {
        val bits = Files.getAttribute(file.toPath(), "dos:attributes", LinkOption.NOFOLLOW_LINKS) as? Int ?: 0
        bits and (ATTR_OFFLINE or ATTR_RECALL_ON_OPEN or ATTR_RECALL_ON_DATA_ACCESS) != 0
    } catch (e: Exception) {
        false
    }

    private fun ensureSha(f: Found): Boolean {
        if (f.sha.isNotEmpty()) return true
        val sha = try {
            sha256Of(f.file)
        } catch (e: Exception) {
            return false
        }
        // Changed while it was read: left out of this search, found by the next one.
        if (!f.unchanged()) return false
        synchronized(f) { f.body.put("sha", sha) }
        cache.put(f.path, f.size, f.modified, f.body)
        return true
    }

    /** Works out a picture's two hashes, or a document's text fingerprint, once per file. */
    private fun fingerprint(f: Found) {
        val add = JSONObject()
        if (f.family == Family.IMAGE) {
            PhotoHash.of(f.file)?.let { (print, facts) ->
                add.put(
                    "ph", JSONObject().put("d", print.dhash).put("p", print.phash).put("a", print.aspect.toDouble()).put("w", facts.width)
                        .put("h", facts.height).put("f", facts.format).put("dpi", facts.dpi).put("t", facts.takenAt)
                )
            }
            add.put("pt", true)
        } else {
            var text: String? = null
            var pages = 0
            if (f.type == DocType.PDF) {
                val pdf = pdfFacts(f.file)
                add.put("pdf", JSONObject().put("ok", pdf.opened).put("pages", pdf.pages).put("layer", pdf.textLayer).put("dpi", pdf.dpi))
                text = pdf.text
                pages = pdf.pages
            } else if (f.type != null && f.size <= MAX_DOC_BYTES) {
                textOf(f.file, f.type)?.let {
                    text = it.first
                    pages = it.second
                }
            }
            text?.let { TextPrint.of(it, pages) }?.let {
                add.put("tx", JSONObject().put("ts", TextPrint.encode(it.shingles)).put("tn", TextPrint.encode(it.numbers)).put("tp", it.pages))
            }
            add.put("tt", true)
        }
        if (!f.unchanged()) return
        synchronized(f) { for (k in add.keys()) f.body.put(k, add.get(k)) }
        cache.put(f.path, f.size, f.modified, f.body)
    }

    // ---------------------------------------------------------------- grouping

    /** Exact copies are one unit; every other file is a unit of its own. */
    private class Cluster(val members: List<Found>) {
        val rep: Found get() = members.first()
        val photo: PhotoHash.Print? = members.first().photo
        val text: TextPrint? = members.first().text
        var head: Cluster? = null
        var percent = 100
        val joined = mutableListOf<Cluster>()
    }

    /**
     * Puts the files together: same SHA-256 first, then look-alike pictures and documents with
     * the same text at the limits, then Versions. Each file is in one group at most. A file is
     * compared with the first file of a group, so a chain of small changes never joins two
     * different files.
     */
    private fun group(files: List<Found>, imageLimit: Int, textLimit: Int, exactOnly: Boolean): List<Group> {
        val units = mutableListOf<Cluster>()
        for (sameSize in files.groupBy { it.size }.values) {
            val (hashed, plain) = sameSize.partition { it.sha.isNotEmpty() && sameSize.size > 1 }
            for (f in plain) units += Cluster(listOf(f))
            for (same in hashed.groupBy { it.sha }.values) units += Cluster(same)
        }
        val versions = mutableListOf<Triple<Cluster, List<Cluster>, String>>()
        if (!exactOnly) {
            // Look-alike pictures, most pixels first: each joins the first earlier picture alike enough.
            val pictures = units.filter { it.rep.family == Family.IMAGE && it.photo != null }
                .sortedWith(compareByDescending<Cluster> { pixels(it.rep) }.thenByDescending { it.rep.size }.thenBy { it.rep.path })
            val heads = mutableListOf<Cluster>()
            for (u in pictures) {
                if (stopRequested) return emptyList()
                val p = u.photo!!
                val head = heads.firstOrNull { h ->
                    val q = h.photo!!
                    PhotoPrint.sameShape(p.aspect, q.aspect) && PhotoHash.percent(p, q) >= imageLimit
                }
                if (head == null) heads += u else join(u, head, PhotoHash.percent(p, head.photo!!))
            }

            // Documents with the same text, most text first, each kind with its own kind.
            for (sameKind in units.filter { it.text != null }.groupBy { docKind(it.rep) }.filterKeys { it != null }.values) {
                val docs = sameKind.sortedWith(compareByDescending<Cluster> { it.text!!.shingles.size }.thenBy { it.rep.path })
                val index = HashMap<Int, MutableList<Cluster>>()
                for (u in docs) {
                    if (stopRequested) return emptyList()
                    val t = u.text!!
                    val head = candidates(index, t).firstOrNull { h ->
                        val v = h.text!!
                        // Alike at x % needs sizes within x % of each other.
                        t.shingles.size * 100L >= v.shingles.size.toLong() * textLimit && textPercent(t, v) >= textLimit
                    }
                    if (head == null) remember(index, u) else join(u, head, textPercent(t, head.text!!))
                }
                // Versions: single files, 80 % up to the limit, with a version word or different dates.
                if (textLimit > VERSIONS_MIN) {
                    val singles = docs.filter { it.head == null && it.joined.isEmpty() && it.members.size == 1 }
                    val versionIndex = HashMap<Int, MutableList<Cluster>>()
                    val found = LinkedHashMap<Cluster, Pair<MutableList<Cluster>, String>>()
                    for (u in singles) {
                        val t = u.text!!
                        var why = ""
                        val head = candidates(versionIndex, t).firstOrNull { h ->
                            val percent = textPercent(t, h.text!!)
                            why = if (percent in VERSIONS_MIN until textLimit) versionSign(h.rep, u.rep) else ""
                            why.isNotEmpty()
                        }
                        if (head == null) {
                            remember(versionIndex, u)
                        } else {
                            u.percent = textPercent(t, head.text!!)
                            found.getOrPut(head) { mutableListOf<Cluster>() to why }.first += u
                        }
                    }
                    for ((head, rest) in found) versions += Triple(head, rest.first, rest.second)
                }
            }
        }

        val out = mutableListOf<Group>()
        fun add(kind: Kind, reason: String, members: List<Pair<Found, Int>>) {
            // Every file in a group has its SHA-256: it is what a removal checks against.
            val items = members.filter { (f, _) -> ensureSha(f) }.map { (f, percent) -> itemOf(f, percent) }
            if (items.size < 2) return
            val id = sha256Of(items.map { it.path }.sorted().joinToString("\n").byteInputStream()).take(16)
            out += Group(id, kind, reason, items)
        }
        val inVersions = versions.flatMap { listOf(it.first) + it.second }.toSet()
        for (u in units) {
            if (stopRequested) return emptyList()
            if (u.head != null || u in inVersions) continue
            val members = u.members.map { it to 100 } + u.joined.flatMap { j -> j.members.map { it to j.percent } }
            if (members.size < 2) continue
            when {
                u.joined.isEmpty() -> add(Kind.EXACT, "SAME_CONTENT", members)
                u.rep.family == Family.IMAGE -> add(Kind.IMAGE, "LOOKS_SAME", members)
                else -> add(Kind.DOCUMENT, "SAME_TEXT", members)
            }
        }
        for ((head, rest, why) in versions) add(Kind.VERSIONS, why, listOf(head.rep to 100) + rest.map { it.rep to it.percent })
        return out.sortedWith(compareBy<Group> { it.kind.ordinal }.thenByDescending { g -> g.items.sumOf { it.size } })
    }

    private fun join(u: Cluster, head: Cluster, percent: Int) {
        u.head = head
        u.percent = percent
        head.joined += u
    }

    /**
     * Earlier group heads that share one of this text's lowest word-run hashes, in the order they
     * were added. Two texts alike at 70 % or more share one of sixteen all but certainly, so no
     * pair is missed and thousands of unrelated documents are never compared one by one.
     */
    private fun candidates(index: Map<Int, List<Cluster>>, t: TextPrint): List<Cluster> {
        val out = LinkedHashSet<Cluster>()
        for (i in 0 until minOf(SKETCH, t.shingles.size)) index[t.shingles[i]]?.let { out += it }
        return out.toList()
    }

    private fun remember(index: HashMap<Int, MutableList<Cluster>>, u: Cluster) {
        val t = u.text!!
        for (i in 0 until minOf(SKETCH, t.shingles.size)) index.getOrPut(t.shingles[i]) { mutableListOf() } += u
    }

    private fun pixels(f: Found): Long = f.body.optJSONObject("ph")?.let { it.optLong("w") * it.optLong("h") } ?: 0L

    private fun itemOf(f: Found, percent: Int): Item {
        val ph = f.body.optJSONObject("ph")
        val pdf = f.body.optJSONObject("pdf")
        val read = reads()[f.path]?.takeIf { it.size == f.size && it.modified == f.modified }
        val allPages = when {
            read != null -> read.status == ReadStatus.READ
            pdf != null -> pdf.optBoolean("ok")
            else -> true
        }
        return Item(
            f.path, f.size, f.modified, f.sha, percent, f.family, ph?.optInt("w") ?: 0, ph?.optInt("h") ?: 0, ph?.optString("f").orEmpty(),
            ph?.optInt("dpi") ?: pdf?.optInt("dpi") ?: 0, ph?.optLong("t") ?: 0L, pdf?.optInt("pages") ?: f.text?.pages ?: 0, allPages,
            pdf?.optBoolean("layer") ?: false
        )
    }

    // ---------------------------------------------------------------- removing

    /** The owner's choice: these files of this group are to go. */
    class Choice(val groupId: String, val paths: List<String>)

    /** A file that will not be (or was not) removed, and a code saying why. For the screen only. */
    class Refusal(val path: String, val reason: String)

    /**
     * What a removal would do, shown before the owner confirms: how many files, how much space,
     * which Holding folders they go to. [token] is handed back to [remove]; nothing else starts one.
     */
    class Summary(val token: String, val files: Int, val bytes: Long, val destinations: Map<String, Int>, val refused: List<Refusal>)

    class Removed(val refused: String, val moved: Int = 0, val freed: Long = 0, val blocked: List<Refusal> = emptyList())

    class Undone(val refused: String, val restored: Int = 0, val left: Int = 0)

    private class Pending(val token: String, val at: Long, val choices: List<Choice>)

    @Volatile private var pending: Pending? = null

    /** Why [item] of [group] may not go, from what can be seen without reading file contents; null when it may. */
    private fun blockOf(group: Group, item: Item, chosen: Set<String>): String? {
        val file = File(item.path)
        val keepers = group.items.filter { it.path !in chosen }
        return when {
            group.kind == Kind.VERSIONS -> VERSION
            isProtected(file, folders.protectedFolders.map { File(it) }) -> PROTECTED
            keepers.isEmpty() -> LAST_COPY
            !file.isFile -> GONE
            ReadRecord.keyOf(file) != item.key || item.sha.isEmpty() -> CHANGED
            keepers.none { File(it.path).isFile && ReadRecord.keyOf(File(it.path)) == it.key } -> KEPT_COPY_GONE
            holdingRootFor(file) == null -> NO_HOLDING
            else -> null
        }
    }

    /** The summary the owner sees before confirming. Moves nothing. */
    fun prepare(choices: List<Choice>): Summary {
        val groups = state()?.groups.orEmpty().associateBy { it.id }
        val refused = mutableListOf<Refusal>()
        val accepted = mutableListOf<Choice>()
        val destinations = sortedMapOf<String, Int>()
        var files = 0
        var bytes = 0L
        // One choice per group, whatever was sent: a group split over two choices must never
        // count the other half as "the copies that stay".
        val merged = choices.groupBy { it.groupId }.map { (id, parts) -> Choice(id, parts.flatMap { it.paths }.distinct()) }
        for (choice in merged) {
            val group = groups[choice.groupId]
            val chosen = choice.paths.toSet()
            val ok = mutableListOf<String>()
            for (path in chosen) {
                val item = group?.items?.firstOrNull { it.path == path }
                val block = if (group == null || item == null) NOT_IN_GROUP else blockOf(group, item, chosen)
                if (block != null) {
                    refused += Refusal(path, block)
                    continue
                }
                ok += path
                files++
                bytes += item!!.size
                holdingRootFor(File(path))?.let { destinations[it.path] = (destinations[it.path] ?: 0) + 1 }
            }
            if (ok.isNotEmpty()) accepted += Choice(choice.groupId, ok)
        }
        val token = UUID.randomUUID().toString()
        pending = if (files > 0) Pending(token, now(), accepted) else null
        return Summary(if (files > 0) token else "", files, bytes, destinations, refused)
    }

    /**
     * Removes what the last summary listed, after the owner confirmed it: each file is moved to
     * the Holding area of its own drive. Just before each move the copy that stays is read again
     * and must still have the same SHA-256, and the file itself must be unchanged. Never a
     * delete; never the last copy; never a protected or a Versions file.
     */
    fun remove(token: String): Removed {
        val asked = pending?.takeIf { it.token == token && token.isNotEmpty() && now() - it.at <= SUMMARY_VALID_MS } ?: return Removed(NO_SUMMARY)
        busy()?.let { return Removed(it) }
        if (finding.get()) return Removed(FINDING)
        if (!working.compareAndSet(false, true)) return Removed(REMOVING)
        try {
            pending = null
            val state = state() ?: return Removed(NOT_SAVED)
            val groups = state.groups.associateBy { it.id }
            val id = UUID.randomUUID().toString()
            val touched = asked.choices.mapNotNull { groups[it.groupId] }
            // On the disk before the first move, so an undo knows what this removal was to do.
            val start = JSONObject().put("type", "start").put("id", id).put("at", now()).put("before", JSONArray(touched.map { it.toJson() }))
            if (!journal.append(start)) return Removed(NOT_SAVED)
            val blocked = mutableListOf<Refusal>()
            val gone = hashSetOf<String>()
            var freed = 0L
            for (choice in asked.choices) {
                val group = groups[choice.groupId] ?: continue
                val chosen = choice.paths.toSet()
                val keepers = group.items.filter { it.path !in chosen }
                for (path in choice.paths) {
                    val item = group.items.firstOrNull { it.path == path } ?: continue
                    val block = synchronized(SaveJob.lock()) { moveOne(group, item, chosen, keepers, id) }
                    if (block != null) {
                        blocked += Refusal(path, block)
                    } else {
                        gone += path
                        freed += item.size
                    }
                }
            }
            journal.append(JSONObject().put("type", "end").put("id", id).put("at", now()).put("moved", gone.size).put("freed", freed))
            val left = state.groups.map { g -> Group(g.id, g.kind, g.reason, g.items.filter { it.path !in gone }) }.filter { it.items.size > 1 }
            save(State(left, state.files, state.finishedAt, state.removed + gone.size, state.freed + freed))
            return Removed("", gone.size, freed, blocked)
        } catch (e: Exception) {
            return Removed(FAILED)
        } finally {
            working.set(false)
        }
    }

    /** Moves one file to the Holding area; a code when it stayed where it is. */
    private fun moveOne(group: Group, item: Item, chosen: Set<String>, keepers: List<Item>, removalId: String): String? {
        blockOf(group, item, chosen)?.let { return it }
        val file = File(item.path)
        if (!file.isFile) return GONE
        // The copy that stays: still there, not this same file by another name, and read again now.
        // "Same file" is asked of the file system (review R1-F7), not judged by canonical paths.
        val keeper = keepers.firstOrNull { k ->
            val kept = File(k.path)
            k.sha.isNotEmpty() && kept.isFile && ReadRecord.keyOf(kept) == k.key &&
                (group.kind != Kind.EXACT || k.sha == item.sha) &&
                runCatching { !Files.isSameFile(kept.toPath(), file.toPath()) && sha256Of(kept) == k.sha }.getOrDefault(false)
        } ?: return KEPT_COPY_GONE
        // The Holding area checks the file against its SHA-256 and writes its index first.
        holding.put(file, REASON, TAG + removalId, expectedSha = item.sha, twin = File(keeper.path), twinSha = keeper.sha) ?: return NOT_MOVED
        return null
    }

    /** One removal, as the journal has it. Counts only. */
    class Removal(val id: String, val at: Long, val moved: Int, val freed: Long, val undoneAt: Long)

    private fun removals(): List<Pair<Removal, JSONArray>> {
        val out = linkedMapOf<String, Pair<Removal, JSONArray>>()
        for (o in journal.readAll().first) {
            val id = o.optString("id")
            when (o.optString("type")) {
                "start" -> out[id] = Removal(id, o.optLong("at"), 0, 0L, 0L) to (o.optJSONArray("before") ?: JSONArray())
                "end" -> out[id]?.let { (r, b) -> out[id] = Removal(r.id, r.at, o.optInt("moved"), o.optLong("freed"), r.undoneAt) to b }
                "undone" -> out[id]?.let { (r, b) -> out[id] = Removal(r.id, r.at, r.moved, r.freed, o.optLong("at")) to b }
            }
        }
        return out.values.toList()
    }

    /** The removal "Undo" would put back: the latest one that moved a file and is not undone. */
    fun lastRemoval(): Removal? = removals().map { it.first }.lastOrNull { it.undoneAt == 0L && it.moved > 0 }

    /**
     * One-click undo: every file of the last removal that is still in the Holding area goes back
     * to where it was. A file whose place has been taken stays in the Holding area. Nothing is
     * written over.
     */
    fun undoLast(): Undone {
        busy()?.let { return Undone(it) }
        if (finding.get()) return Undone(FINDING)
        if (!working.compareAndSet(false, true)) return Undone(REMOVING)
        try {
            val (removal, before) = removals().lastOrNull { it.first.undoneAt == 0L && it.first.moved > 0 } ?: return Undone(NOTHING)
            val theirs = holding.entries().values.filter { it.tag == TAG + removal.id }
            var restored = 0
            var bytes = 0L
            var left = 0
            for (e in theirs) {
                if (e.state != HoldingArea.State.HELD) {
                    if (e.state == HoldingArea.State.RECYCLED) left++
                    continue
                }
                if (synchronized(SaveJob.lock()) { holding.restore(e.id) }) {
                    restored++
                    bytes += e.size
                } else {
                    left++
                }
            }
            journal.append(JSONObject().put("type", "undone").put("id", removal.id).put("at", now()).put("restored", restored).put("left", left))
            // The groups as they were, for the files that are back.
            val state = state()
            if (state != null && restored > 0) {
                val back = (0 until before.length()).mapNotNull { Group.fromJson(before.getJSONObject(it)) }
                    .map { g -> Group(g.id, g.kind, g.reason, g.items.filter { File(it.path).isFile }) }.filter { it.items.size > 1 }
                val ids = back.map { it.id }.toSet()
                save(
                    State(
                        state.groups.filter { it.id !in ids } + back, state.files, state.finishedAt,
                        (state.removed - restored).coerceAtLeast(0), (state.freed - bytes).coerceAtLeast(0)
                    )
                )
            }
            return Undone("", restored, left)
        } catch (e: Exception) {
            return Undone(FAILED)
        } finally {
            working.set(false)
        }
    }

    // ---------------------------------------------------------------- the Holding area

    /** Files in the Holding area now (every reason). For the screen only: paths. */
    fun held(): List<HoldingArea.Entry> = holding.held()

    /** Puts one held file back where it was. False when its place is taken or it is gone. */
    fun restoreHeld(id: String): Boolean {
        if (busy() != null || !working.compareAndSet(false, true)) return false
        try {
            return synchronized(SaveJob.lock()) { holding.restore(id) }
        } finally {
            working.set(false)
        }
    }

    /**
     * Files that have been in the Holding area for 30 days go to the Windows Recycle Bin; see
     * [HoldingArea.expire] and [RecycleBin] for what keeps this from ever being a delete.
     */
    fun emptyHolding(): HoldingArea.Expired = holding.expire(recycle, now())

    override fun close() {
        stop()
        if (cacheLazy.isInitialized()) cache.close()
    }

    /** For tests and Diagnostics: rows in the fingerprint cache. */
    fun cachedFiles(): Int = cache.count()

    class PdfFacts(val opened: Boolean, val pages: Int, val text: String, val textLayer: Boolean, val dpi: Int)

    companion object {
        const val FOUND_ALIAS = "fv_dup_found"
        const val JOURNAL_ALIAS = "fv_dup_removals"
        /** First pages read for a PDF's text fingerprint. */
        const val TEXT_PAGES = 3
        /** Below the documents limit and from this percent up: versions of one document. */
        const val VERSIONS_MIN = 80
        /** Two documents with different page counts are never more alike than this. */
        const val DIFFERENT_PAGES_MAX = 95
        const val REASON = "duplicate"
        private const val TAG = "dup:"
        private const val MAX_DEPTH = 24
        private const val MAX_THREADS = 4
        private const val MAX_TEXT = 200_000
        /** A Word, sheet or text file larger than this is not opened for its text: exact copies only. */
        private const val MAX_DOC_BYTES = 64L * 1024 * 1024
        private const val SKETCH = 16
        private const val PROGRESS_EVERY = 100
        private const val WAIT_MS = 250L
        private const val SUMMARY_VALID_MS = 15 * 60_000L
        private const val ATTR_OFFLINE = 0x1000
        private const val ATTR_RECALL_ON_OPEN = 0x40000
        private const val ATTR_RECALL_ON_DATA_ACCESS = 0x400000
        private val LOSSLESS = setOf("png", "tiff", "tif", "bmp")
        private val AGE = setOf(Rule.OLDEST, Rule.NEWEST)
        const val NO_DIFFERENCE = "NO_DIFFERENCE"

        // Why something was refused: short codes, the screen has the words.
        const val NO_FOLDER = "NO_FOLDER"
        const val FINDING = "FINDING"
        const val REMOVING = "REMOVING"
        const val NO_SUMMARY = "NO_SUMMARY"
        const val NOT_SAVED = "NOT_SAVED"
        const val FAILED = "FAILED"
        const val NOTHING = "NOTHING"
        const val VERSION = "VERSION"
        const val PROTECTED = "PROTECTED"
        const val LAST_COPY = "LAST_COPY"
        const val GONE = "GONE"
        const val CHANGED = "CHANGED"
        const val KEPT_COPY_GONE = "KEPT_COPY_GONE"
        const val NO_HOLDING = "NO_HOLDING"
        const val NOT_MOVED = "NOT_MOVED"
        const val NOT_IN_GROUP = "NOT_IN_GROUP"

        private val VERSION_WORD = Regex("(?i)(?:^|[^a-z0-9])(v\\d+|ver\\d+|version|final|draft|copy|rev\\d*|revised|updated)(?![a-z])|\\(\\d+\\)")

        private val SHEETS = setOf(DocType.XLSX, DocType.XLS, DocType.CSV, DocType.ODS)
        private val WORDS = setOf(DocType.DOCX, DocType.DOC, DocType.ODT, DocType.RTF)
        private val SLIDES = setOf(DocType.PPTX, DocType.PPT, DocType.ODP)

        fun familyOf(type: DocType?): Family = when (type) {
            DocType.PHOTO -> Family.IMAGE
            DocType.PDF -> Family.PDF
            in SHEETS, in WORDS, in SLIDES, DocType.TXT -> Family.OFFICE
            else -> Family.OTHER
        }

        /** The kinds of document whose text is compared, each with its own kind only; null: exact copies only. */
        private fun docKind(f: Found): String? = when (f.type) {
            DocType.PDF -> "pdf"
            in WORDS -> "word"
            in SLIDES -> "slides"
            in SHEETS -> "sheet"
            DocType.TXT -> "text"
            else -> null
        }

        /**
         * How alike two documents' text is, 0 to 100: the lower of words-in-order and numbers.
         * With different page counts never above 95 (spec section 7: same page count above 95 %).
         */
        fun textPercent(a: TextPrint, b: TextPrint): Int {
            val percent = (minOf(TextPrint.jaccard(a.shingles, b.shingles), TextPrint.jaccard(a.numbers, b.numbers)) * 100).toInt()
            return if (a.pages > 0 && b.pages > 0 && a.pages != b.pages) minOf(percent, DIFFERENT_PAGES_MAX) else percent
        }

        /** Why two alike documents are versions of one: a version word in a name, or different days. Empty: neither. */
        private fun versionSign(a: Found, b: Found): String = when {
            VERSION_WORD.containsMatchIn(a.file.nameWithoutExtension) || VERSION_WORD.containsMatchIn(b.file.nameWithoutExtension) -> "VERSION_WORD"
            a.modified / DAY_MS != b.modified / DAY_MS -> "DATES_DIFFER"
            else -> ""
        }

        private const val DAY_MS = 24L * 60 * 60 * 1000

        /**
         * A PDF's facts for the keep rules and its text for the fingerprint: the text layer of
         * the first [TEXT_PAGES] pages (nothing is recognised from pictures here), whether there
         * is one, and the dots per inch of the largest picture on those pages. Read-only; a
         * locked or damaged PDF is "not opened". Never throws.
         */
        fun pdfFacts(file: File): PdfFacts = try {
            Loader.loadPDF(file, "", PdfScratch.memory().streamCache).use { doc ->
                val pages = doc.numberOfPages
                val first = minOf(pages, TEXT_PAGES)
                val text = if (first > 0) {
                    PDFTextStripper().apply {
                        sortByPosition = true
                        startPage = 1
                        endPage = first
                    }.getText(doc)
                } else {
                    ""
                }
                var dpi = 0
                for (p in 0 until first) {
                    val page = doc.getPage(p)
                    val inches = page.cropBox.width / 72f
                    val resources = page.resources ?: continue
                    for (name in resources.xObjectNames) {
                        if (!resources.isImageXObject(name)) continue
                        val image = resources.getXObject(name) as? PDImageXObject ?: continue
                        if (inches > 0) dpi = maxOf(dpi, Math.round(image.width / inches))
                    }
                }
                PdfFacts(true, pages, text, Ocr.wordCount(text) >= TextPrint.MIN_WORDS, dpi)
            }
        } catch (e: Exception) {
            PdfFacts(false, 0, "", false, 0)
        } catch (e: LinkageError) {
            PdfFacts(false, 0, "", false, 0)
        } catch (e: OutOfMemoryError) {
            PdfFacts(false, 0, "", false, 0)
        }

        /** The text and page count of a Word, slides, sheet or text file, through the app's reader. */
        fun readText(reader: DocumentReader, file: File, type: DocType): Pair<String, Int>? {
            val tally = ReadTally()
            val collected = StringBuilder()
            val control = object : ReadControl {
                override fun shouldStop(): Boolean = collected.length >= MAX_TEXT
                override val text: ((unit: Int, text: String) -> Unit)? = { _, t ->
                    if (collected.length < MAX_TEXT) collected.append(t).append('\n')
                }
            }
            reader.read(file, type, 0, tally, control)
            if (collected.isEmpty()) return null
            return collected.toString() to tally.units.coerceAtLeast(0)
        }
    }
}
