package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipFile
import kotlin.concurrent.thread

/**
 * The junk finder (Prompt 8, docs/SPEC.md section 11): empty folders, zero-byte files, temp
 * files (`~$*`, `*.tmp`, `*.crdownload`), broken files (cannot be opened) and files whose
 * extension does not match what is inside. New on the PC.
 *
 * It only lists. Nothing moves until the owner has reviewed the list and confirmed a summary
 * ([prepare] gives a token, only [remove] with that token moves anything), as for duplicates.
 *
 * What "remove" means here (CLAUDE.md rule 3):
 * - A file goes to the Holding area of its own drive ([HoldingArea.put]), where "Put back"
 *   and [undoLast] return it. Never a delete. A junk file has no other copy, so the Holding
 *   area never hands it to the Recycle Bin by itself (it has no "twin"): it stays held.
 * - An empty folder holds nothing, so it is taken away (the system refuses to remove a folder
 *   that is not empty); [undoLast] makes it again. The list of folders is written down first.
 * - A file or folder in a protected folder is listed but can never be removed here. A chosen
 *   folder itself is never listed. The sorted files' folder is not looked into.
 * - Only empty folders, zero-byte files and temp files are ticked beforehand. A temp file is
 *   listed only when it has not changed for a day (a download or an open document is left
 *   alone). Broken files and wrong extensions are for the owner to decide, one by one.
 *
 * Paths are kept sealed and shown on screen only; [counts] is all a report gets (rule 5).
 */
class JunkFinder(
    private val dataDir: File,
    box: (String) -> SecretBox,
    private val folders: SortSettings,
    private val holding: HoldingArea,
    private val holdingRootFor: (File) -> File? = { HoldingArea.driveHolding(it) },
    /** Why files may not be moved right now (another job is moving files), or null. */
    private val busy: () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis
) {

    enum class Kind { EMPTY_FOLDER, EMPTY_FILE, TEMP, BROKEN, WRONG_EXTENSION }

    /** One thing found. [detail]: for a wrong extension, what the file really is ("PDF", "PNG"); else empty. */
    class Item(val path: String, val kind: Kind, val size: Long, val modified: Long, val detail: String = "") {
        fun toJson(): JSONObject = JSONObject().put("path", path).put("kind", kind.name).put("size", size).put("modified", modified).put("detail", detail)

        companion object {
            fun fromJson(o: JSONObject): Item? {
                val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrNull() ?: return null
                val path = o.optString("path").ifEmpty { return null }
                return Item(path, kind, o.optLong("size"), o.optLong("modified"), o.optString("detail"))
            }
        }
    }

    class State(val items: List<Item>, val files: Int, val finishedAt: Long, val removed: Int, val removedBytes: Long)

    private val store = SealedJson(File(dataDir, "junk/found.bin"), box(FOUND_ALIAS))
    private val journal = SealedLog(File(dataDir, "junk/removals.log"), box(JOURNAL_ALIAS), sync = true)
    private val stateLock = Any()

    /** What the last search found; an empty state before the first one; null when the file cannot be opened. */
    fun state(): State? = synchronized(stateLock) {
        val o = store.load() ?: return null
        val a = o.optJSONArray("items") ?: JSONArray()
        State((0 until a.length()).mapNotNull { Item.fromJson(a.getJSONObject(it)) }, o.optInt("files"), o.optLong("finishedAt"), o.optInt("removed"), o.optLong("removedBytes"))
    }

    private fun save(s: State): Boolean = synchronized(stateLock) {
        store.save(
            JSONObject().put("items", JSONArray(s.items.map { it.toJson() })).put("files", s.files).put("finishedAt", s.finishedAt)
                .put("removed", s.removed).put("removedBytes", s.removedBytes)
        )
    }

    // ---------------------------------------------------------------- the list for the screen

    /** [ticked]: suggested for removal. Never for a protected item, a broken file or a wrong extension. */
    class Row(val item: Item, val protected: Boolean, val ticked: Boolean)

    fun rows(): List<Row> = state()?.items.orEmpty().map { item ->
        val protected = isProtected(item)
        Row(item, protected, !protected && item.kind in PRE_TICKED)
    }

    /** In a protected folder; for a folder also: holding a protected folder. */
    private fun isProtected(item: Item): Boolean {
        val file = File(item.path)
        if (folders.isProtected(file)) return true
        return item.kind == Kind.EMPTY_FOLDER && folders.protectedFolders.any { SaveJob.isInside(File(it), file) }
    }

    /** Counts only: this is what a report may hold. */
    class Counts(val byKind: Map<Kind, Int>, val bytes: Long, val ticked: Int, val tickedBytes: Long, val files: Int, val finishedAt: Long, val removed: Int, val removedBytes: Long)

    fun counts(rows: List<Row> = rows()): Counts {
        val s = state()
        return Counts(
            Kind.entries.associateWith { k -> rows.count { it.item.kind == k } }, rows.sumOf { it.item.size },
            rows.count { it.ticked }, rows.filter { it.ticked }.sumOf { it.item.size },
            s?.files ?: 0, s?.finishedAt ?: 0L, s?.removed ?: 0, s?.removedBytes ?: 0L
        )
    }

    // ---------------------------------------------------------------- finding

    enum class Phase { IDLE, LISTING, CHECKING, DONE, STOPPED, FAILED }

    private val finding = AtomicBoolean(false)
    private val working = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    @Volatile var phase = Phase.IDLE
        private set
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set
    /** An error's class and system code only, never a path or text ([SafeText]). */
    @Volatile var problem = ""
        private set
    val isFinding: Boolean get() = finding.get()
    val isRemoving: Boolean get() = working.get()

    /** "Find junk now", in the background. Empty when it started; else why not. */
    fun start(): String {
        if (folders.scanFolders.isEmpty()) return NO_FOLDER
        if (working.get()) return REMOVING
        if (!finding.compareAndSet(false, true)) return FINDING
        stopRequested = false
        problem = ""
        phase = Phase.LISTING
        thread(isDaemon = true, name = "junk") {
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

    private fun run(): Phase = try {
        search()
    } catch (e: Throwable) {
        problem = SafeText.of(e)
        Phase.FAILED
    }

    private class Listing(val skip: Set<String>, val at: Long) {
        val visited = hashSetOf<String>()
        val items = mutableListOf<Item>()
        val toCheck = mutableListOf<FolderWalk.Child>()
        var files = 0
    }

    private fun search(): Phase {
        phase = Phase.LISTING
        done = 0
        total = 0
        val roots = FolderWalk.roots(folders.scanFolders)
        val skip = FolderWalk.skipSet(dataDir, roots, holdingRootFor, listOfNotNull(folders.destination?.let { File(it) }))
        val listing = Listing(skip, now())
        for (root in roots) {
            if (stopRequested) return Phase.STOPPED
            walk(root, 0, true, listing)
        }
        if (stopRequested) return Phase.STOPPED

        phase = Phase.CHECKING
        total = listing.toCheck.size
        for ((n, c) in listing.toCheck.withIndex()) {
            if (stopRequested) return Phase.STOPPED
            runCatching { check(c) }.getOrNull()?.let { listing.items += it }
            done = n + 1
        }
        val before = state() ?: return Phase.FAILED.also { problem = "STORE_UNREADABLE" }
        val items = listing.items.sortedWith(compareBy<Item> { it.kind.ordinal }.thenBy { it.path.lowercase(Locale.ROOT) })
        if (!save(State(items, listing.files, now(), before.removed, before.removedBytes))) return Phase.FAILED.also { problem = "NOT_SAVED" }
        return Phase.DONE
    }

    /**
     * Lists [folder]; true when nothing but empty folders is below it. An empty folder is listed
     * once, at its top: a folder that is empty is left for its parent to list, unless the
     * parent is a chosen folder ([isRoot]), which is never listed itself.
     */
    private fun walk(folder: File, depth: Int, isRoot: Boolean, l: Listing): Boolean {
        if (stopRequested) return false
        val real = runCatching { folder.canonicalPath }.getOrNull() ?: return false
        if (real in l.skip || !l.visited.add(real)) return false
        val kids = FolderWalk.children(folder) ?: return false
        var empty = true
        val emptyKids = mutableListOf<FolderWalk.Child>()
        for (k in kids) {
            when (k.what) {
                // A link, a junction, or something that cannot be looked at: it is something.
                FolderWalk.What.OTHER -> empty = false
                FolderWalk.What.FILE -> {
                    empty = false
                    file(k, l)
                }
                FolderWalk.What.FOLDER -> {
                    if (k.file.name.startsWith(".") || depth >= FolderWalk.MAX_DEPTH) empty = false
                    else if (walk(k.file, depth + 1, false, l)) emptyKids += k
                    else empty = false
                }
            }
        }
        if (!empty || isRoot) for (k in emptyKids) l.items += Item(k.file.path, Kind.EMPTY_FOLDER, 0, k.modified)
        return empty
    }

    private fun file(c: FolderWalk.Child, l: Listing) {
        val name = c.file.name
        if (name.startsWith(".") || FolderWalk.isOnlineOnly(c.file)) return
        l.files++
        when {
            // Not changed for a day: a download still running or a document still open is left alone.
            isTemp(name) -> if (l.at - c.modified >= TEMP_MIN_AGE_MS) l.items += Item(c.file.path, Kind.TEMP, c.size, c.modified)
            c.size == 0L -> l.items += Item(c.file.path, Kind.EMPTY_FILE, 0, c.modified)
            extensionOf(name) in CHECKED -> l.toCheck += c
        }
    }

    /** Broken or wrongly named; null when the file is fine. Opens the file to read, never to write. */
    private fun check(c: FolderWalk.Child): Item? {
        val ext = extensionOf(c.file.name)
        val d = FileTypes.detect(c.file)
        if (isBroken(c.file, d, ext)) return Item(c.file.path, Kind.BROKEN, c.size, c.modified)
        // A web page saved as .txt, or text saved as .htm: plain text either way, not worth a line.
        if (d.wrongExtension && !(d.type in TEXT_TYPES && ext in TEXT_NAMES)) {
            val really = if (d.mime.startsWith("image/")) d.mime.substringAfter('/').uppercase(Locale.ROOT) else d.type.name
            return Item(c.file.path, Kind.WRONG_EXTENSION, c.size, c.modified, really)
        }
        return null
    }

    // ---------------------------------------------------------------- removing

    /** A thing that will not be (or was not) removed, and a code saying why. For the screen only. */
    class Refusal(val path: String, val reason: String)

    /** What a removal would do, shown before the owner confirms. [token] is handed back to [remove]. */
    class Summary(val token: String, val files: Int, val folders: Int, val bytes: Long, val destinations: Map<String, Int>, val refused: List<Refusal>)

    class Removed(val refused: String, val files: Int = 0, val folders: Int = 0, val bytes: Long = 0, val blocked: List<Refusal> = emptyList())

    class Undone(val refused: String, val files: Int = 0, val folders: Int = 0, val left: Int = 0)

    private class Pending(val token: String, val at: Long, val items: List<Item>)

    @Volatile private var pending: Pending? = null

    /** Why [item] may not go, as it is on the disk now; null when it may. */
    private fun blockOf(item: Item): String? {
        val file = File(item.path)
        return when {
            isProtected(item) -> PROTECTED
            item.kind == Kind.EMPTY_FOLDER -> when {
                !file.isDirectory -> GONE
                folders.scanFolders.any { runCatching { File(it).canonicalPath == file.canonicalPath }.getOrDefault(true) } -> CHOSEN_FOLDER
                !isEmptyTree(file, 0) -> CHANGED
                else -> null
            }
            !file.isFile -> GONE
            file.length() != item.size || file.lastModified() != item.modified -> CHANGED
            holdingRootFor(file) == null -> NO_HOLDING
            else -> null
        }
    }

    /** Nothing but folders below [dir], all the way down (no file, no link, nothing unreadable). */
    private fun isEmptyTree(dir: File, depth: Int): Boolean {
        if (depth > FolderWalk.MAX_DEPTH) return false
        val kids = FolderWalk.children(dir) ?: return false
        return kids.all { it.what == FolderWalk.What.FOLDER && !it.file.name.startsWith(".") && isEmptyTree(it.file, depth + 1) }
    }

    /** The summary the owner sees before confirming. Moves nothing. */
    fun prepare(paths: List<String>): Summary {
        val byPath = state()?.items.orEmpty().associateBy { it.path }
        val refused = mutableListOf<Refusal>()
        val accepted = mutableListOf<Item>()
        val destinations = sortedMapOf<String, Int>()
        var bytes = 0L
        for (path in paths.distinct()) {
            val item = byPath[path]
            val block = if (item == null) NOT_LISTED else blockOf(item)
            if (block != null) {
                refused += Refusal(path, block)
                continue
            }
            accepted += item!!
            bytes += item.size
            if (item.kind != Kind.EMPTY_FOLDER) holdingRootFor(File(path))?.let { destinations[it.path] = (destinations[it.path] ?: 0) + 1 }
        }
        val token = UUID.randomUUID().toString()
        pending = if (accepted.isNotEmpty()) Pending(token, now(), accepted) else null
        val folderCount = accepted.count { it.kind == Kind.EMPTY_FOLDER }
        return Summary(if (accepted.isNotEmpty()) token else "", accepted.size - folderCount, folderCount, bytes, destinations, refused)
    }

    /**
     * Removes what the last summary listed, after the owner confirmed it. Each file is looked at
     * again just before it moves and goes to the Holding area of its own drive; each empty folder
     * is checked to be still empty and taken away. Never a delete of a file; never a protected one.
     */
    fun remove(token: String): Removed {
        val asked = pending?.takeIf { it.token == token && token.isNotEmpty() && now() - it.at <= SUMMARY_VALID_MS } ?: return Removed(NO_SUMMARY)
        busy()?.let { return Removed(it) }
        if (finding.get()) return Removed(FINDING)
        if (!working.compareAndSet(false, true)) return Removed(REMOVING)
        try {
            pending = null
            val state = state() ?: return Removed(NOT_SAVED)
            val id = UUID.randomUUID().toString()
            // Every folder that may be taken away, written down before the first change, so an
            // undo can make each one again even after a crash.
            val dirs = asked.items.filter { it.kind == Kind.EMPTY_FOLDER }.flatMap { tree(File(it.path), 0) }
            val start = JSONObject().put("type", "start").put("id", id).put("at", now())
                .put("before", JSONArray(asked.items.map { it.toJson() })).put("dirs", JSONArray(dirs))
            if (!journal.append(start)) return Removed(NOT_SAVED)
            val blocked = mutableListOf<Refusal>()
            val gone = hashSetOf<String>()
            var files = 0
            var dirCount = 0
            var bytes = 0L
            for (item in asked.items) {
                val block = synchronized(SaveJob.lock()) { removeOne(item, id) }
                if (block != null) {
                    blocked += Refusal(item.path, block)
                    continue
                }
                gone += item.path
                if (item.kind == Kind.EMPTY_FOLDER) dirCount++ else files++
                bytes += item.size
            }
            journal.append(JSONObject().put("type", "end").put("id", id).put("at", now()).put("files", files).put("folders", dirCount).put("bytes", bytes))
            save(State(state.items.filter { it.path !in gone }, state.files, state.finishedAt, state.removed + gone.size, state.removedBytes + bytes))
            return Removed("", files, dirCount, bytes, blocked)
        } catch (e: Exception) {
            return Removed(FAILED)
        } finally {
            working.set(false)
        }
    }

    /** [dir] and every folder below it, deepest first. */
    private fun tree(dir: File, depth: Int): List<String> {
        if (depth > FolderWalk.MAX_DEPTH) return emptyList()
        val kids = FolderWalk.children(dir).orEmpty().filter { it.what == FolderWalk.What.FOLDER }
        return kids.flatMap { tree(it.file, depth + 1) } + dir.path
    }

    /** Removes one item; a code when it stayed where it is. */
    private fun removeOne(item: Item, removalId: String): String? {
        blockOf(item)?.let { return it }
        val file = File(item.path)
        if (item.kind == Kind.EMPTY_FOLDER) return if (removeEmptyTree(file, 0)) null else NOT_MOVED
        // The Holding area writes its index first, then moves the file with one rename.
        holding.put(file, REASON, TAG + removalId) ?: return NOT_MOVED
        return null
    }

    /**
     * Takes away [dir] and the empty folders in it, deepest first. `Files.delete` removes a
     * folder only when nothing is in it, so a file that appeared meanwhile is never lost: the
     * folder then stays.
     */
    private fun removeEmptyTree(dir: File, depth: Int): Boolean {
        if (depth > FolderWalk.MAX_DEPTH) return false
        val kids = FolderWalk.children(dir) ?: return false
        if (kids.any { it.what != FolderWalk.What.FOLDER }) return false
        for (k in kids) if (!removeEmptyTree(k.file, depth + 1)) return false
        return try {
            Files.delete(dir.toPath())
            true
        } catch (e: IOException) {
            false
        }
    }

    /** One removal, as the journal has it. Counts only. */
    class Removal(val id: String, val at: Long, val files: Int, val folders: Int, val bytes: Long, val undoneAt: Long)

    private class Logged(val removal: Removal, val before: JSONArray, val dirs: JSONArray)

    private fun removals(): List<Logged> {
        val out = linkedMapOf<String, Logged>()
        for (o in journal.readAll().first) {
            val id = o.optString("id")
            when (o.optString("type")) {
                "start" -> out[id] = Logged(Removal(id, o.optLong("at"), 0, 0, 0L, 0L), o.optJSONArray("before") ?: JSONArray(), o.optJSONArray("dirs") ?: JSONArray())
                "end" -> out[id]?.let { l ->
                    out[id] = Logged(Removal(id, l.removal.at, o.optInt("files"), o.optInt("folders"), o.optLong("bytes"), l.removal.undoneAt), l.before, l.dirs)
                }
                "undone" -> out[id]?.let { l ->
                    val r = l.removal
                    out[id] = Logged(Removal(id, r.at, r.files, r.folders, r.bytes, o.optLong("at")), l.before, l.dirs)
                }
            }
        }
        return out.values.toList()
    }

    /** The removal "Undo" would put back: the latest one that is not undone. */
    fun lastRemoval(): Removal? = removals().map { it.removal }.lastOrNull { it.undoneAt == 0L && it.files + it.folders > 0 }

    /**
     * One-click undo of the last removal: its folders are made again, and each of its files
     * still in the Holding area goes back to where it was. Nothing is written over.
     */
    fun undoLast(): Undone {
        busy()?.let { return Undone(it) }
        if (finding.get()) return Undone(FINDING)
        if (!working.compareAndSet(false, true)) return Undone(REMOVING)
        try {
            val logged = removals().lastOrNull { it.removal.undoneAt == 0L && it.removal.files + it.removal.folders > 0 } ?: return Undone(NOTHING)
            var dirs = 0
            // Shallowest first: the list was written deepest first.
            for (i in logged.dirs.length() - 1 downTo 0) {
                val dir = File(logged.dirs.getString(i))
                if (!dir.exists() && dir.mkdirs()) dirs++
            }
            var files = 0
            var bytes = 0L
            var left = 0
            for (e in holding.entries().values.filter { it.tag == TAG + logged.removal.id }) {
                if (e.state != HoldingArea.State.HELD) continue
                if (synchronized(SaveJob.lock()) { holding.restore(e.id) }) {
                    files++
                    bytes += e.size
                } else {
                    left++
                }
            }
            journal.append(JSONObject().put("type", "undone").put("id", logged.removal.id).put("at", now()).put("files", files).put("left", left))
            val state = state()
            if (state != null) {
                val back = (0 until logged.before.length()).mapNotNull { Item.fromJson(logged.before.getJSONObject(it)) }.filter { File(it.path).exists() }
                val paths = back.map { it.path }.toSet()
                save(
                    State(
                        state.items.filter { it.path !in paths } + back, state.files, state.finishedAt,
                        (state.removed - back.size).coerceAtLeast(0), (state.removedBytes - bytes).coerceAtLeast(0)
                    )
                )
            }
            return Undone("", files, dirs, left)
        } catch (e: Exception) {
            return Undone(FAILED)
        } finally {
            working.set(false)
        }
    }

    companion object {
        const val FOUND_ALIAS = "fv_junk_found"
        const val JOURNAL_ALIAS = "fv_junk_removals"
        /** The Holding area's reason code for a junk file. */
        const val REASON = "junk"
        private const val TAG = "junk:"
        private const val SUMMARY_VALID_MS = 15 * 60_000L
        /** A temp file is listed only when it has not changed for this long. */
        const val TEMP_MIN_AGE_MS = 24L * 60 * 60 * 1000

        val PRE_TICKED = setOf(Kind.EMPTY_FOLDER, Kind.EMPTY_FILE, Kind.TEMP)

        // Short codes; the screen has the words.
        const val NO_FOLDER = "NO_FOLDER"
        const val FINDING = "FINDING_JUNK"
        const val REMOVING = "REMOVING"
        const val NO_SUMMARY = "NO_SUMMARY"
        const val NOT_SAVED = "NOT_SAVED"
        const val FAILED = "FAILED"
        const val NOTHING = "NOTHING"
        const val PROTECTED = "PROTECTED"
        const val GONE = "GONE"
        const val CHANGED = "CHANGED_JUNK"
        const val CHOSEN_FOLDER = "CHOSEN_FOLDER"
        const val NO_HOLDING = "NO_HOLDING"
        const val NOT_MOVED = "NOT_MOVED"
        const val NOT_LISTED = "NOT_LISTED"

        private const val UNKNOWN = "application/octet-stream"
        private const val PROTECTED_OFFICE = "application/x-tika-ooxml-protected"

        fun extensionOf(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

        /** Office lock files (`~$name.docx`), `.tmp` files and unfinished Chrome downloads. */
        fun isTemp(name: String): Boolean = name.startsWith("~$") || extensionOf(name) in setOf("tmp", "crdownload")

        /** Extensions whose content is looked at. A file with any other extension is not opened. */
        private val CHECKED = setOf(
            "pdf", "jpg", "jpeg", "png", "gif", "bmp", "tif", "tiff", "webp", "heic", "heif",
            "docx", "docm", "dotx", "doc", "dot", "xlsx", "xlsm", "xls", "csv", "tsv", "pptx", "pptm", "ppsx", "ppt", "pps",
            "odt", "ods", "odp", "rtf", "txt", "text", "log", "md", "htm", "html", "xhtml", "eml", "msg", "zip"
        )

        /** Extensions that promise a format with a fixed start: unknown bytes under one of these cannot be opened. */
        private val BINARY_NAMES = setOf(
            "pdf", "jpg", "jpeg", "png", "gif", "bmp", "tif", "tiff", "webp", "docx", "docm", "xlsx", "xlsm", "pptx", "pptm",
            "doc", "xls", "ppt", "odt", "ods", "odp", "zip"
        )
        private val TEXT_NAMES = setOf("txt", "text", "log", "md", "htm", "html", "xhtml", "csv", "tsv", "eml")
        private val TEXT_TYPES = setOf(DocType.TXT, DocType.HTML, DocType.CSV, DocType.EML)

        /** Picture formats Java reads without fail when the file is whole. */
        private val PICTURES = setOf("image/jpeg", "image/png", "image/gif", "image/bmp")
        private val ZIPPED = setOf(DocType.DOCX, DocType.XLSX, DocType.PPTX, DocType.ZIP, DocType.ODT, DocType.ODS, DocType.ODP)

        /**
         * True when [file] cannot be opened: bytes that are no known format under a name that
         * promises one, a PDF that does not load, a picture with no readable header, or a zip or
         * new Office file whose list of contents cannot be read. A password is not "broken".
         * Never throws; when in doubt, not broken.
         */
        fun isBroken(file: File, d: FileTypes.Detected, ext: String): Boolean = try {
            when {
                d.mime == UNKNOWN -> ext in BINARY_NAMES
                d.mime == "application/pdf" -> pdfBroken(file)
                d.mime in PICTURES -> Pictures.facts(file) == null
                d.type in ZIPPED && d.mime != PROTECTED_OFFICE -> zipBroken(file)
                else -> false
            }
        } catch (e: Exception) {
            false
        } catch (e: LinkageError) {
            false
        } catch (e: OutOfMemoryError) {
            false
        }

        private fun pdfBroken(file: File): Boolean = try {
            Loader.loadPDF(file, "", PdfScratch.memory().streamCache).use { it.numberOfPages }
            false
        } catch (e: InvalidPasswordException) {
            false
        } catch (e: IOException) {
            true
        }

        private fun zipBroken(file: File): Boolean = try {
            ZipFile(file).use { it.size() }
            false
        } catch (e: IOException) {
            true
        }
    }
}
