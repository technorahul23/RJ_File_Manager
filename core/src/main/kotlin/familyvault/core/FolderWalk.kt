package familyvault.core

import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.Locale

/**
 * Walking the folders the owner chose, the same way for every extra tool (Prompt 8: junk
 * finder, photo clean-up, disk map). Read-only: it lists, it never opens, moves or changes a
 * file.
 *
 * The rules are the duplicate finder's (review R1): a folder link, a junction or a file link is
 * never followed and never listed, so a walk cannot leave the folders the owner selected;
 * hidden folders (name starts with ".") are skipped; each real folder is visited once; a file a
 * cloud folder keeps "online only" is left out, because reading it would download it.
 */
object FolderWalk {

    enum class What { FILE, FOLDER, OTHER }

    /** One thing in a folder. [What.OTHER]: a link, a junction, or something that cannot be looked at. */
    class Child(val file: File, val what: What, val size: Long, val modified: Long)

    const val MAX_DEPTH = 24

    /** What is in [folder]; null when it cannot be listed. Nothing is followed. */
    fun children(folder: File): List<Child>? {
        val list = folder.listFiles() ?: return null
        val out = ArrayList<Child>(list.size)
        for (child in list) {
            val attrs = try {
                Files.readAttributes(child.toPath(), BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
            } catch (e: Exception) {
                out += Child(child, What.OTHER, 0, 0)
                continue
            }
            out += when {
                // A link or a junction (Windows reports a junction as "other").
                attrs.isSymbolicLink || attrs.isOther -> Child(child, What.OTHER, 0, 0)
                attrs.isDirectory -> Child(child, What.FOLDER, 0, attrs.lastModifiedTime().toMillis())
                attrs.isRegularFile -> Child(child, What.FILE, attrs.size(), attrs.lastModifiedTime().toMillis())
                else -> Child(child, What.OTHER, 0, 0)
            }
        }
        return out
    }

    /** A cloud folder's placeholder: opening it would make Windows download the file. */
    fun isOnlineOnly(file: File): Boolean = try {
        val bits = Files.getAttribute(file.toPath(), "dos:attributes", LinkOption.NOFOLLOW_LINKS) as? Int ?: 0
        bits and (ATTR_OFFLINE or ATTR_RECALL_ON_OPEN or ATTR_RECALL_ON_DATA_ACCESS) != 0
    } catch (e: Exception) {
        false
    }

    /** Each chosen folder by its real place on the disk, so every path listed is a real one. */
    fun roots(folders: List<String>): List<File> =
        folders.map { File(it) }.filter { it.isDirectory }.mapNotNull { runCatching { it.toPath().toRealPath().toFile() }.getOrNull() }

    /** Folders a walk never enters: the app's own data, the Holding folders, and [more]. By canonical path. */
    fun skipSet(appDir: File, roots: List<File>, holdingRootFor: (File) -> File?, more: List<File> = emptyList()): Set<String> =
        (listOf(appDir) + roots.mapNotNull { holdingRootFor(it) } + more).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }.toSet()

    /**
     * Every folder under [roots] (the roots too), parents before children, with what is in it.
     * [visit] gets the folder, how deep it is (0 = a chosen folder) and its children; folders in
     * [skip] and hidden folders are not visited and not listed among the children.
     */
    fun folders(roots: List<File>, skip: Set<String>, stopped: () -> Boolean = { false }, visit: (File, Int, List<Child>) -> Unit) {
        val visited = hashSetOf<String>()
        val pending = ArrayDeque<Pair<File, Int>>()
        for (r in roots) pending.addLast(r to 0)
        while (pending.isNotEmpty() && !stopped()) {
            val (folder, depth) = pending.removeFirst()
            val real = runCatching { folder.canonicalPath }.getOrNull() ?: continue
            if (real in skip || !visited.add(real)) continue
            val all = children(folder) ?: continue
            val shown = all.filter { c ->
                c.what != What.FOLDER || (!c.file.name.startsWith(".") && runCatching { c.file.canonicalPath }.getOrNull()?.let { it !in skip } == true)
            }
            visit(folder, depth, shown)
            if (depth < MAX_DEPTH) for (c in shown) if (c.what == What.FOLDER) pending.addLast(c.file to depth + 1)
        }
    }

    /**
     * Every file under [roots], once. Left out: hidden files (name starts with "."), files kept
     * online only (counted by [onOnlineOnly]), and everything [folders] leaves out.
     */
    fun files(roots: List<File>, skip: Set<String>, stopped: () -> Boolean = { false }, onOnlineOnly: () -> Unit = {}, visit: (Child) -> Unit) {
        val seen = hashSetOf<String>()
        folders(roots, skip, stopped) { _, _, children ->
            for (c in children) {
                if (c.what != What.FILE || c.file.name.startsWith(".")) continue
                if (isOnlineOnly(c.file)) {
                    onOnlineOnly()
                    continue
                }
                val canonical = runCatching { c.file.canonicalPath }.getOrNull() ?: continue
                if (seen.add(canonical.lowercase(Locale.ROOT))) visit(c)
            }
        }
    }

    private const val ATTR_OFFLINE = 0x1000
    private const val ATTR_RECALL_ON_OPEN = 0x40000
    private const val ATTR_RECALL_ON_DATA_ACCESS = 0x400000
}
