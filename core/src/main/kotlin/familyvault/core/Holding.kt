package familyvault.core

import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/**
 * The Holding area (CLAUDE.md rule 3, docs/SPEC.md sections 5 and 7): where a file goes instead
 * of being deleted. It is a folder on the same drive as the file (`<drive>:\FamilyVault
 * Holding\`), so the move is one rename and never a copy across drives. New on the PC.
 *
 * Every move is written to the index and flushed to the disk first, then done, then marked
 * done; a move cut off by a crash is found again by [recover]. Nothing here ever deletes a
 * file: a held file can only be put back ([restore]). Emptying the Holding area into the
 * Windows Recycle Bin after 30 days comes with the duplicate finder (Prompt 5).
 *
 * The index holds file paths, so it is a sealed log; it is shown on screen only.
 */
class HoldingArea(
    private val log: SealedLog,
    /** The Holding folder for a file, or null when the drive has no place for one. */
    private val rootFor: (File) -> File? = ::driveHolding
) {

    enum class State { MOVING, HELD, RESTORED, FAILED }

    data class Entry(
        val id: String,
        /** Where the file was. */
        val original: String,
        /** Where it is kept. */
        val held: String,
        val size: Long,
        val sha256: String,
        val heldAt: Long,
        /** A short code: why it was moved here ("sorted", "undo"). Never a name. */
        val reason: String,
        /** What moved it, for example an apply run's id, so the run can be undone as a whole. */
        val tag: String,
        val state: State,
        val restoredAt: Long = 0
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("original", original).put("held", held).put("size", size)
            .put("sha256", sha256).put("heldAt", heldAt).put("reason", reason).put("tag", tag).put("state", state.name)
            .put("restoredAt", restoredAt)

        companion object {
            fun fromJson(o: JSONObject): Entry? {
                val state = runCatching { State.valueOf(o.optString("state")) }.getOrNull() ?: return null
                val id = o.optString("id").ifEmpty { return null }
                return Entry(
                    id, o.optString("original"), o.optString("held"), o.optLong("size"), o.optString("sha256"), o.optLong("heldAt"),
                    o.optString("reason"), o.optString("tag"), state, o.optLong("restoredAt")
                )
            }
        }
    }

    /** The latest state of every entry, oldest first. */
    fun entries(): Map<String, Entry> {
        val out = linkedMapOf<String, Entry>()
        for (o in log.readAll().first) Entry.fromJson(o)?.let { out[it.id] = it }
        return out
    }

    /** Files in the Holding area now. */
    fun held(): List<Entry> = entries().values.filter { it.state == State.HELD }

    /**
     * Moves [file] into the Holding area. Null when it was not moved; the file is then exactly
     * where and as it was. [expectedSha]: the move is refused if the file is not this content
     * any more (it changed since it was checked).
     */
    fun put(file: File, reason: String, tag: String, expectedSha: String? = null): Entry? = synchronized(LOCK) {
        try {
            if (!file.isFile) return null
            val root = rootFor(file) ?: return null
            // The Holding area itself is never moved into the Holding area.
            if (SaveJob.isInside(file, root)) return null
            val sha = sha256Of(file)
            if (expectedSha != null && sha != expectedSha) return null
            val id = UUID.randomUUID().toString()
            val dir = File(root, "${SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date())}/$id")
            if (!dir.isDirectory && !dir.mkdirs()) return null
            val target = File(dir, file.name)
            val entry = Entry(id, file.absolutePath, target.absolutePath, file.length(), sha, System.currentTimeMillis(), reason, tag, State.MOVING)
            // Written and on the disk before the file moves (rule 3; review point "journal first").
            if (!log.append(entry.toJson())) {
                dir.delete()
                return null
            }
            if (!move(file, target, sha)) {
                log.append(entry.copy(state = State.FAILED).toJson())
                dir.delete()
                return null
            }
            val done = entry.copy(state = State.HELD)
            log.append(done.toJson())
            done
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Puts a held file back where it was. False when it cannot be done: the place is taken by
     * another file, or the held file is gone. Nothing is ever written over.
     */
    fun restore(id: String): Boolean = synchronized(LOCK) {
        try {
            val entry = entries()[id]?.takeIf { it.state == State.HELD } ?: return false
            val held = File(entry.held)
            val original = File(entry.original)
            if (!held.isFile || original.exists()) return false
            original.parentFile?.let { if (!it.isDirectory && !it.mkdirs()) return false }
            if (!move(held, original, entry.sha256)) return false
            log.append(entry.copy(state = State.RESTORED, restoredAt = System.currentTimeMillis()).toJson())
            // The entry's own folder, now empty; the delete does nothing if anything is in it.
            held.parentFile?.delete()
            true
        } catch (e: Exception) {
            false
        }
    }

    /**
     * After a crash: a move that was written down but not marked done is looked at again. The
     * file is either in the Holding area (then it is marked held) or still in its place (then
     * the move is marked as not done). Returns how many entries were settled.
     */
    fun recover(): Int = synchronized(LOCK) {
        var settled = 0
        for (e in entries().values.filter { it.state == State.MOVING }) {
            val held = File(e.held)
            val state = if (held.isFile && held.length() == e.size && !File(e.original).exists()) State.HELD else State.FAILED
            if (log.append(e.copy(state = state).toJson())) settled++
        }
        settled
    }

    /**
     * One rename on the same drive. Across drives (only when the Holding folder was put
     * elsewhere on purpose): a copy that is checked against [sha] before the first file goes.
     */
    private fun move(from: File, to: File, sha: String): Boolean {
        if (to.exists()) return false
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
            return true
        } catch (e: Exception) {
            // Not one drive, or the rename was refused: fall through to copy and check.
        }
        if (to.exists()) return false
        return try {
            Files.copy(from.toPath(), to.toPath(), StandardCopyOption.COPY_ATTRIBUTES)
            if (to.length() == from.length() && sha256Of(to) == sha && from.delete()) {
                true
            } else {
                to.delete()
                false
            }
        } catch (e: Exception) {
            to.delete()
            false
        }
    }

    companion object {
        const val FOLDER = "FamilyVault Holding"
        const val KEY_ALIAS = "fv_holding"
        private val LOCK = Any()

        /** `<drive>:\FamilyVault Holding` for the drive (or network share) [file] is on. */
        fun driveHolding(file: File): File? = file.toPath().toAbsolutePath().root?.resolve(FOLDER)?.toFile()
    }
}
