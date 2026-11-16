// Copied from Family Vault vault/src/main/java/com/familyvault/app/FolderScanner.kt at commit ae75b70;
// changes: package name; Prompt 4 (separate commit): the PC's other file types (Word, slides,
// text, web pages, mail, zip, more picture and sheet formats) are listed too, as Kind.DOCUMENT.
// Review R1 fix (PC): folder links, junctions and file links are not followed (was: followed,
// so a junction led the walk out of the chosen folders).
package familyvault.core

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.Path

/**
 * Walks a folder and counts the files that could be documents: PDFs, photos and
 * spreadsheets (.xlsx, .xls, .csv).
 * GIFs are listed too, so the relevance filter can count them as dropped.
 * Read-only: it never opens, moves or changes a file, it only lists them.
 *
 * Hidden folders (name starts with ".") are skipped, so are the vault's own folders.
 * Each folder is visited once by its real path, across every scan made with the same
 * scanner, so overlapping sources count once. A link or junction inside a chosen folder is
 * never followed, so the walk cannot leave the folders the owner chose.
 */
class FolderScanner(
    private val skip: Set<File> = emptySet(),
    private val maxDepth: Int = MAX_DEPTH
) {

    class Counts {
        var pdfs = 0
        var photos = 0
        var sheets = 0
        /** PC: Word, slides, text, web pages, mail and zip files. */
        var documents = 0
        var bytes = 0L
        val total: Int get() = pdfs + photos + sheets + documents
    }

    class Result(val root: File) {
        val all = Counts()

        /** Counts per sub-folder, keyed by the path relative to [root] ("" = the root itself). */
        val perFolder = sortedMapOf<String, Counts>()
        val candidates = mutableListOf<File>()
        var hiddenFoldersSkipped = 0
        var unreadableFolders = 0
        var foldersSeenBefore = 0
        /** PC: folder links, junctions and file links inside the chosen folders, not followed. */
        var linksSkipped = 0
    }

    private val visited = mutableSetOf<String>()

    fun scan(root: File, onProgress: (Int) -> Unit = {}): Result {
        val result = Result(root)
        val skipPaths = skip.mapNotNull { canonical(it) }.toSet()
        val pending = ArrayDeque<Pair<File, Int>>()
        pending.addLast(root to 0)
        while (pending.isNotEmpty()) {
            val (folder, depth) = pending.removeFirst()
            val real = canonical(folder) ?: continue
            if (real in skipPaths) continue
            if (!visited.add(real)) {
                result.foldersSeenBefore++
                continue
            }
            val children = folder.listFiles()
            val parentReal = runCatching { folder.toPath().toRealPath() }.getOrNull()
            if (children == null || parentReal == null) {
                result.unreadableFolders++
                continue
            }
            for (child in children) {
                // PC (review R1-F1): a folder link or junction, or a file link, is never followed:
                // the walk stays inside the folders the owner chose (the chosen folder itself may be one).
                if (isLink(child, parentReal)) {
                    result.linksSkipped++
                    continue
                }
                if (child.isDirectory) {
                    if (child.name.startsWith(".")) result.hiddenFoldersSkipped++
                    else if (depth < maxDepth) pending.addLast(child to depth + 1)
                    continue
                }
                val kind = kindOf(child.name) ?: continue
                val counts = result.perFolder.getOrPut(relative(root, folder)) { Counts() }
                for (c in listOf(result.all, counts)) {
                    when (kind) {
                        Kind.PDF -> c.pdfs++
                        Kind.PHOTO -> c.photos++
                        Kind.SHEET -> c.sheets++
                        Kind.DOCUMENT -> c.documents++
                    }
                    c.bytes += child.length()
                }
                result.candidates += child
                if (result.candidates.size % PROGRESS_EVERY == 0) onProgress(result.candidates.size)
            }
        }
        return result
    }

    enum class Kind { PDF, PHOTO, SHEET, DOCUMENT }

    companion object {
        private const val MAX_DEPTH = 12
        private const val PROGRESS_EVERY = 500
        private val PHOTO_EXTENSIONS = setOf("jpg", "jpeg", "png", "webp", "heic", "heif", "gif")
        private val SHEET_EXTENSIONS = setOf("xlsx", "xls", "csv")
        /** PC: every other type the reader knows by its extension ([DocType.of]). */
        private val SHEET_TYPES = setOf(DocType.XLSX, DocType.XLS, DocType.CSV, DocType.ODS)

        fun kindOf(name: String): Kind? {
            if (name.startsWith(".")) return null
            val ext = name.substringAfterLast('.', "").lowercase()
            return when {
                ext == "pdf" -> Kind.PDF
                ext in SHEET_EXTENSIONS -> Kind.SHEET
                ext in PHOTO_EXTENSIONS -> Kind.PHOTO
                else -> when (DocType.of(name)) {
                    null, DocType.OTHER -> null
                    DocType.PDF -> Kind.PDF
                    DocType.PHOTO -> Kind.PHOTO
                    in SHEET_TYPES -> Kind.SHEET
                    else -> Kind.DOCUMENT
                }
            }
        }

        /**
         * True when [child] (in the folder whose real place is [parentReal]) is a link: a file
         * link, or a folder whose real place is somewhere else (a junction or a folder link).
         * Judged by where it really is, not by the "reparse point" mark, which OneDrive's own
         * folders carry too. Anything that cannot be found out counts as a link (not followed).
         */
        private fun isLink(child: File, parentReal: Path): Boolean = try {
            val path = child.toPath()
            Files.isSymbolicLink(path) ||
                (Files.isDirectory(path) && path.toRealPath() != parentReal.resolve(child.name))
        } catch (e: Exception) {
            true
        }

        private fun canonical(file: File): String? =
            try {
                file.canonicalPath
            } catch (e: IOException) {
                null
            }

        private fun relative(root: File, folder: File): String =
            folder.path.removePrefix(root.path).trimStart('/')
    }
}
