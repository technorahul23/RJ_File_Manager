package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import kotlin.concurrent.thread

/**
 * The owner's watched folders (Prompt 8): which folders to scan are watched, and for which of
 * them the rules may be applied without asking. Off for every folder until the owner turns it
 * on. Sealed like the other settings, because it holds folder paths.
 */
class WatchSettings(private val store: SealedJson) {

    class Folder(val path: String, val autoApply: Boolean)

    fun folders(): List<Folder> {
        val a = store.load()?.optJSONArray(FOLDERS) ?: return emptyList()
        return (0 until a.length()).mapNotNull { i ->
            val o = a.optJSONObject(i) ?: return@mapNotNull null
            o.optString("path").takeIf { it.isNotEmpty() }?.let { Folder(it, o.optBoolean("auto")) }
        }
    }

    /**
     * Watches [path] or stops watching it. [autoApply] only counts while it is watched; turning
     * watching off also turns it off.
     */
    fun set(path: String, watched: Boolean, autoApply: Boolean): Boolean = synchronized(this) {
        val state = store.load() ?: return false
        val kept = JSONArray()
        for (f in folders()) if (!f.path.equals(path, ignoreCase = true)) kept.put(JSONObject().put("path", f.path).put("auto", f.autoApply))
        if (watched) kept.put(JSONObject().put("path", path).put("auto", autoApply))
        store.save(state.put(FOLDERS, kept))
    }

    companion object {
        const val KEY_ALIAS = "fv_watch_settings"
        private const val FOLDERS = "folders"
    }
}

/**
 * Watch folders (Prompt 8, docs/SPEC.md section 11): new files in the folders the owner chose
 * to watch are read and added to the plan by themselves. Applied only where the owner turned
 * on "Apply rules for watched folders automatically" for that folder, and then always as a
 * copy (the original stays), whatever the Copy or Move setting says.
 *
 * How: every [intervalMs] the watched folders are listed (read-only, links never followed, as
 * everywhere). A "new" file is one the reading job has no record of, or whose size or time
 * changed since. It is taken only when it has not changed between two looks and for
 * [SETTLE_MS], so a download or a copy still running is left until it is finished. Files that
 * arrived while the app was closed are new too. Then the usual "Find and sort" runs (files
 * already read are not read again), unless other work is running; then it waits for the next
 * look.
 *
 * Counts only are kept for the screen ([Status]); nothing is logged (rule 5).
 */
class FolderWatch(
    val settings: WatchSettings,
    private val scanFolders: () -> List<String>,
    /** Folders never looked into: the destination, the Holding areas, the app's data. */
    private val skip: () -> Set<String>,
    /** What the reading job knows: path → size and time when it was read. */
    private val known: () -> Map<String, Pair<Long, Long>>,
    /** Why the run cannot start now (reading, Apply or a removal is running), or null. */
    private val busy: () -> String?,
    /** Find, read and sort, in this thread. True when it finished. */
    private val runSort: () -> Boolean,
    /** Copies the ready files among [paths] (never moves); how many were copied. */
    private val autoApply: (Set<String>) -> Int,
    /** Of [paths], those the plan has ready to copy. */
    private val readyAmong: (Set<String>) -> Set<String>,
    private val intervalMs: Long = INTERVAL_MS,
    private val now: () -> Long = System::currentTimeMillis
) : Closeable {

    /** Counts only, for the screen. */
    class Status(
        val lastLookAt: Long = 0,
        /** New files seen, still changing or waiting for other work to finish. */
        val waiting: Int = 0,
        /** Files added to the plan by the last run, and when. */
        val lastAdded: Int = 0,
        val lastAddedAt: Long = 0,
        /** Files copied by "Apply automatically", by the last run and in all since the app started. */
        val lastApplied: Int = 0,
        val appliedSinceStart: Int = 0,
        /** Why the last look could not run the sorting: a code, or empty. */
        val held: String = ""
    )

    @Volatile var status = Status()
        private set

    /** What each new file looked like at the last look: path → size and time. */
    private val seen = hashMapOf<String, Pair<Long, Long>>()
    @Volatile private var thread: Thread? = null
    @Volatile private var closed = false

    /** The watched folders that are still folders to scan and still there. */
    fun watched(): List<WatchSettings.Folder> {
        val scan = scanFolders()
        return settings.folders().filter { f -> scan.any { it.equals(f.path, ignoreCase = true) } && File(f.path).isDirectory }
    }

    /** Starts looking every [intervalMs] in the background. Does nothing when it is already looking. */
    @Synchronized fun start() {
        if (thread != null || closed) return
        thread = thread(isDaemon = true, name = "watch-folders") {
            while (!closed) {
                try {
                    Thread.sleep(intervalMs)
                } catch (e: InterruptedException) {
                    break
                }
                if (closed) break
                runCatching { look() }
            }
        }
    }

    @Synchronized override fun close() {
        closed = true
        thread?.interrupt()
        thread = null
    }

    /**
     * One look. Returns how many new files were added to the plan (0 when nothing was ready or
     * the sorting could not run now). For the background loop and for tests.
     */
    @Synchronized fun look(): Int {
        val folders = watched()
        val at = now()
        if (folders.isEmpty()) {
            seen.clear()
            status = Status(at, appliedSinceStart = status.appliedSinceStart)
            return 0
        }
        val knownNow = known()
        val current = hashMapOf<String, Pair<Long, Long>>()
        val folderOf = hashMapOf<String, WatchSettings.Folder>()
        val skipped = skip()
        for (f in folders) {
            // The folder as the owner chose it, so paths match the reading job's (it lists the same way).
            FolderWalk.files(listOf(File(f.path)), skipped) { c ->
                if (FolderScanner.kindOf(c.file.name) == null) return@files
                val k = c.size to c.modified
                if (knownNow[c.file.path] == k) return@files
                current[c.file.path] = k
                folderOf.putIfAbsent(c.file.path, f)
            }
        }
        // Ready: unchanged since the last look, and not touched for a while.
        val ready = current.filter { (path, k) -> seen[path] == k && at - k.second >= SETTLE_MS }.keys
        seen.clear()
        seen.putAll(current)
        if (ready.isEmpty()) {
            status = Status(at, current.size, status.lastAdded, status.lastAddedAt, status.lastApplied, status.appliedSinceStart)
            return 0
        }
        busy()?.let {
            status = Status(at, current.size, status.lastAdded, status.lastAddedAt, status.lastApplied, status.appliedSinceStart, it)
            return 0
        }
        if (!runSort()) {
            status = Status(at, current.size, status.lastAdded, status.lastAddedAt, status.lastApplied, status.appliedSinceStart, NOT_FINISHED)
            return 0
        }
        val after = known()
        val added = ready.count { after[it] != null }
        // Apply only the new files of the folders the owner allowed, and only those the rules filed.
        val auto = ready.filter { folderOf[it]?.autoApply == true }.toSet()
        val toApply = if (auto.isEmpty()) emptySet() else readyAmong(auto)
        val applied = if (toApply.isEmpty()) 0 else autoApply(toApply)
        for (p in ready) seen.remove(p)
        status = Status(at, seen.size, added, at, applied, status.appliedSinceStart + applied)
        return added
    }

    companion object {
        /** How often the watched folders are looked at. */
        const val INTERVAL_MS = 60_000L
        /** A new file is taken only when it has not changed for this long. */
        const val SETTLE_MS = 5_000L
        const val NOT_FINISHED = "NOT_FINISHED"
    }
}
