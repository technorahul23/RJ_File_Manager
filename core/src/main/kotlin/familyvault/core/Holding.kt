package familyvault.core

import com.sun.jna.platform.win32.Kernel32
import com.sun.jna.platform.win32.WinBase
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
 * file: a held file can only be put back ([restore]) or, after 30 days, handed to the Windows
 * Recycle Bin ([expire], Prompt 5), and that only while the copy that made it safe to remove
 * (its "twin") is still there and unchanged. Never a permanent delete.
 *
 * The index holds file paths, so it is a sealed log; it is shown on screen only.
 */
class HoldingArea(
    private val log: SealedLog,
    /** The Holding folder for a file, or null when the drive has no place for one. */
    private val rootFor: (File) -> File? = ::driveHolding
) {

    enum class State { MOVING, HELD, RESTORING, RESTORED, FAILED, RECYCLING, RECYCLED }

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
        val restoredAt: Long = 0,
        /**
         * The copy that stays with the owner and made this file safe to remove (the kept
         * duplicate, the sorted copy, the original that is back), and its SHA-256 then. Empty
         * when none was noted: such a file is never handed to the Recycle Bin.
         */
        val twin: String = "",
        val twinSha: String = "",
        val recycledAt: Long = 0
    ) {
        fun toJson(): JSONObject = JSONObject().put("id", id).put("original", original).put("held", held).put("size", size)
            .put("sha256", sha256).put("heldAt", heldAt).put("reason", reason).put("tag", tag).put("state", state.name)
            .put("restoredAt", restoredAt).put("twin", twin).put("twinSha", twinSha).put("recycledAt", recycledAt)

        companion object {
            fun fromJson(o: JSONObject): Entry? {
                val state = runCatching { State.valueOf(o.optString("state")) }.getOrNull() ?: return null
                val id = o.optString("id").ifEmpty { return null }
                return Entry(
                    id, o.optString("original"), o.optString("held"), o.optLong("size"), o.optString("sha256"), o.optLong("heldAt"),
                    o.optString("reason"), o.optString("tag"), state, o.optLong("restoredAt"),
                    o.optString("twin"), o.optString("twinSha"), o.optLong("recycledAt")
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
     * any more (it changed since it was checked). [twin]: the copy the owner keeps, with its
     * SHA-256 now ([twinSha]); see [Entry.twin].
     */
    fun put(file: File, reason: String, tag: String, expectedSha: String? = null, twin: File? = null, twinSha: String? = null): Entry? = synchronized(LOCK) {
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
            val entry = Entry(
                id, file.absolutePath, target.absolutePath, file.length(), sha, System.currentTimeMillis(), reason, tag, State.MOVING,
                twin = twin?.absolutePath.orEmpty(), twinSha = twinSha.orEmpty()
            )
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
            // Written and on the disk before the file moves back, as for every move here (review R1-F5).
            if (!log.append(entry.copy(state = State.RESTORING).toJson())) return false
            if (!move(held, original, entry.sha256)) {
                log.append(entry.toJson())
                return false
            }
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
     * file is either in the Holding area, whole (then it is marked held, whatever is at its old
     * place now, so it stays listed and can be put back), or not (then the move is marked as
     * not done). A restore cut off the same way is settled by where the file is. Returns how
     * many entries were settled.
     */
    fun recover(): Int = synchronized(LOCK) {
        var settled = 0
        for (e in entries().values.filter { it.state == State.MOVING }) {
            // Review R1-F4: judged by the held file alone; a new file at the old place does not hide it.
            val state = if (isWhole(File(e.held), e)) State.HELD else State.FAILED
            if (log.append(e.copy(state = state).toJson())) settled++
        }
        // Review R1-F5: cut off while a file went back. Still in the Holding area: still held.
        for (e in entries().values.filter { it.state == State.RESTORING }) {
            val next = if (File(e.held).isFile) e.copy(state = State.HELD) else e.copy(state = State.RESTORED, restoredAt = System.currentTimeMillis())
            if (log.append(next.toJson())) settled++
        }
        // A restore by an older build (nothing written before the move): the file is back in its
        // place, the same as it was, and no longer in the Holding area.
        for (e in entries().values.filter { it.state == State.HELD && !File(it.held).exists() }) {
            if (!isWhole(File(e.original), e)) continue
            if (log.append(e.copy(state = State.RESTORED, restoredAt = System.currentTimeMillis()).toJson())) settled++
        }
        // Cut off while a file went to the Recycle Bin: it is there, or still held.
        for (e in entries().values.filter { it.state == State.RECYCLING }) {
            val next = if (File(e.held).exists()) e.copy(state = State.HELD) else e.copy(state = State.RECYCLED, recycledAt = System.currentTimeMillis())
            if (log.append(next.toJson())) settled++
        }
        settled
    }

    /** What [expire] did. Counts only. */
    class Expired(
        val recycled: Int = 0,
        val bytes: Long = 0,
        /**
         * Old enough, but kept: the copy that made it safe to remove is gone or changed, or none
         * was noted, or the held file itself changed since it was checked.
         */
        val keptNoOtherCopy: Int = 0,
        /** Old enough, but kept: this drive has no Recycle Bin to take it, or Windows refused. */
        val keptNoRecycleBin: Int = 0
    )

    /** Held files that have been here for [days] or longer. */
    fun expired(now: Long = System.currentTimeMillis(), days: Int = KEEP_DAYS): List<Entry> =
        held().filter { now - it.heldAt >= days * DAY_MS }

    /**
     * Empties the Holding area into the Windows Recycle Bin (docs/SPEC.md section 7): only files
     * held for [days] or longer, and each one only while its twin (the copy the owner keeps) is
     * still there with the same SHA-256, so this never removes the last copy. [recycle] must
     * move the file to the Recycle Bin or do nothing and say false; a file it does not take
     * stays here. Nothing is ever deleted for good.
     */
    fun expire(recycle: (File) -> Boolean, now: Long = System.currentTimeMillis(), days: Int = KEEP_DAYS): Expired = synchronized(LOCK) {
        var recycled = 0
        var bytes = 0L
        var noCopy = 0
        var noBin = 0
        for (e in expired(now, days)) {
            try {
                val held = File(e.held)
                if (!held.isFile) continue
                val twin = e.twin.takeIf { it.isNotEmpty() }?.let { File(it) }
                // Review R1-F2: the held file must still be the content that was checked; if it
                // changed since, that content is nowhere else and it stays here.
                // Review R1-F7: "not the held file itself" by the file system (Files.isSameFile),
                // not by canonical paths, which do not resolve a junction on every Java build.
                val safe = twin != null && e.twinSha.isNotEmpty() && twin.isFile &&
                    !Files.isSameFile(twin.toPath(), held.toPath()) && sha256Of(twin) == e.twinSha &&
                    held.length() == e.size && sha256Of(held) == e.sha256
                if (!safe) {
                    noCopy++
                    continue
                }
                // Written and on the disk before the file leaves (as for every move here).
                if (!log.append(e.copy(state = State.RECYCLING).toJson())) continue
                val gone = runCatching { recycle(held) }.getOrDefault(false) && !held.exists()
                if (gone) {
                    log.append(e.copy(state = State.RECYCLED, recycledAt = System.currentTimeMillis()).toJson())
                    held.parentFile?.delete()
                    recycled++
                    bytes += e.size
                } else {
                    log.append(e.copy(state = State.HELD).toJson())
                    noBin++
                }
            } catch (ex: Exception) {
                noCopy++
            }
        }
        Expired(recycled, bytes, noCopy, noBin)
    }

    /** [file] is there with the size and SHA-256 [e] noted. */
    private fun isWhole(file: File, e: Entry): Boolean =
        runCatching { file.isFile && file.length() == e.size && sha256Of(file) == e.sha256 }.getOrDefault(false)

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
        /** How long a file stays in the Holding area before it may go to the Recycle Bin. */
        const val KEEP_DAYS = 30
        private const val DAY_MS = 24L * 60 * 60 * 1000
        private val LOCK = Any()

        /**
         * `<drive>:\FamilyVault Holding` for the drive [file] is on. Null for a network share or a
         * mapped network drive (docs/SPEC.md section 2: network drives are read-only), and for
         * a drive that cannot be told apart: nothing there is ever moved (review R1-F3).
         */
        fun driveHolding(file: File): File? {
            val root = runCatching { file.toPath().toAbsolutePath().root }.getOrNull() ?: return null
            if (!isLocalDrive(root.toString())) return null
            return root.resolve(FOLDER).toFile()
        }

        private val isWindows = System.getProperty("os.name").orEmpty().lowercase().contains("windows")

        /** A drive letter of this PC: a fixed or removable drive (not a share, a network drive or a CD). */
        fun isLocalDrive(root: String): Boolean {
            if (!isWindows) return root == "/"
            if (!Regex("^[A-Za-z]:\\\\$").matches(root)) return false
            return try {
                Kernel32.INSTANCE.GetDriveType(root) in setOf(WinBase.DRIVE_FIXED, WinBase.DRIVE_REMOVABLE, WinBase.DRIVE_RAMDISK)
            } catch (e: Exception) {
                false
            } catch (e: LinkageError) {
                false
            }
        }
    }
}
