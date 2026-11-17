package familyvault.core

import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * The disk map (Prompt 8, docs/SPEC.md section 11): how much space each folder and each kind of
 * file takes in the folders to scan, as WizTree or TreeSize show it. New on the PC.
 *
 * Read-only: it lists folders and file sizes; it never opens a file. Links and junctions are not
 * followed and hidden folders are left out, as everywhere; files a cloud folder keeps "online
 * only" take no space here and are counted apart. The map holds folder paths, so it is kept in
 * memory only, never written to the disk, and shown on the owner's screen only.
 */
class DiskMap(
    private val dataDir: File,
    private val folders: SortSettings,
    private val holdingRootFor: (File) -> File? = { HoldingArea.driveHolding(it) },
    private val now: () -> Long = System::currentTimeMillis
) {
    /** What a file is, by its name's ending; for the colours of the map. */
    enum class Type { PHOTOS, VIDEOS, MUSIC, PDF, DOCUMENTS, ARCHIVES, PROGRAMS, OTHER }

    /** One folder: its own files and everything below it. */
    class Node(val path: String, val name: String, val depth: Int) {
        var bytes = 0L
        var files = 0
        /** Bytes by type, this folder and below. */
        val types = LongArray(Type.entries.size)
        /** Bytes and count of the files directly in this folder. */
        var ownBytes = 0L
        var ownFiles = 0
        val children = mutableListOf<Node>()
    }

    class Map(val root: Node, private val byPath: kotlin.collections.Map<String, Node>, val finishedAt: Long, val onlineOnly: Int, val folders: Int) {
        fun node(path: String?): Node? = if (path.isNullOrEmpty()) root else byPath[path]
    }

    enum class Phase { IDLE, LISTING, DONE, STOPPED, FAILED }

    @Volatile var map: Map? = null
        private set
    @Volatile var phase = Phase.IDLE
        private set
    /** Files counted so far, while it runs. */
    @Volatile var counted = 0
        private set
    @Volatile var problem = ""
        private set
    private val running = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    val isRunning: Boolean get() = running.get()

    fun start(): String {
        if (folders.scanFolders.isEmpty()) return NO_FOLDER
        if (!running.compareAndSet(false, true)) return RUNNING
        stopRequested = false
        problem = ""
        phase = Phase.LISTING
        thread(isDaemon = true, name = "disk-map") {
            try {
                phase = build()
            } catch (e: Throwable) {
                problem = SafeText.of(e)
                phase = Phase.FAILED
            } finally {
                running.set(false)
            }
        }
        return ""
    }

    fun stop() {
        stopRequested = true
    }

    /** Builds the map in this thread (tests, Diagnostics). */
    fun build(): Phase {
        phase = Phase.LISTING
        counted = 0
        val roots = FolderWalk.roots(folders.scanFolders)
        val skip = FolderWalk.skipSet(dataDir, roots, holdingRootFor, listOfNotNull(folders.destination?.let { File(it) }))
        val top = Node("", "", -1)
        val byPath = linkedMapOf<String, Node>()
        var online = 0
        // Parents are visited before their children, so each child finds its parent's node.
        val parentOf = hashMapOf<String, String>()
        FolderWalk.folders(roots, skip, { stopRequested }) { folder, depth, kids ->
            val node = Node(folder.path, folder.name.ifEmpty { folder.path }, depth)
            byPath[folder.path] = node
            (parentOf[folder.path]?.let { byPath[it] } ?: top).children += node
            for (k in kids) {
                when (k.what) {
                    // A chosen folder inside another chosen folder, already listed on its own, stays where it is.
                    FolderWalk.What.FOLDER -> if (k.file.path !in byPath) parentOf[k.file.path] = folder.path
                    FolderWalk.What.FILE -> {
                        if (FolderWalk.isOnlineOnly(k.file)) {
                            online++
                            continue
                        }
                        node.ownBytes += k.size
                        node.ownFiles++
                        node.types[typeOf(k.file.name).ordinal] += k.size
                        counted++
                    }
                    FolderWalk.What.OTHER -> Unit
                }
            }
        }
        if (stopRequested) return Phase.STOPPED
        // Deepest first: each folder adds itself to its parent.
        for (n in byPath.values.sortedByDescending { it.depth }) {
            n.bytes += n.ownBytes
            n.files += n.ownFiles
            n.children.sortByDescending { it.bytes }
            val parent = parentOf[n.path]?.let { byPath[it] } ?: top
            parent.bytes += n.bytes
            parent.files += n.files
            for (i in n.types.indices) parent.types[i] += n.types[i]
        }
        top.children.sortByDescending { it.bytes }
        map = Map(top, byPath, now(), online, byPath.size)
        return Phase.DONE
    }

    /** Forgets the map (it holds paths); for example when the owner leaves the page for good. */
    fun clear() {
        map = null
        phase = Phase.IDLE
    }

    companion object {
        const val NO_FOLDER = "NO_FOLDER"
        const val RUNNING = "RUNNING_MAP"

        private val TYPES: kotlin.collections.Map<String, Type> = buildMap {
            fun add(t: Type, vararg ext: String) = ext.forEach { put(it, t) }
            add(Type.PHOTOS, "jpg", "jpeg", "png", "gif", "bmp", "tif", "tiff", "webp", "heic", "heif", "raw", "cr2", "cr3", "nef", "arw", "dng", "svg")
            add(Type.VIDEOS, "mp4", "mov", "avi", "mkv", "wmv", "m4v", "3gp", "webm", "mpg", "mpeg", "flv")
            add(Type.MUSIC, "mp3", "wav", "m4a", "aac", "flac", "ogg", "wma", "opus", "amr")
            add(Type.PDF, "pdf")
            add(
                Type.DOCUMENTS, "doc", "docx", "docm", "xls", "xlsx", "xlsm", "csv", "tsv", "ppt", "pptx", "pps", "ppsx",
                "odt", "ods", "odp", "rtf", "txt", "md", "htm", "html", "eml", "msg", "epub"
            )
            add(Type.ARCHIVES, "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "cab")
            add(Type.PROGRAMS, "exe", "msi", "dll", "apk", "bat", "cmd", "ps1", "jar", "sys")
        }

        fun typeOf(name: String): Type = TYPES[name.substringAfterLast('.', "").lowercase(Locale.ROOT)] ?: Type.OTHER
    }
}
