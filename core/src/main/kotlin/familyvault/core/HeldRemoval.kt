package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.util.UUID

/**
 * Removing files into the Holding area for a clean-up tool (Prompt 8), the way the duplicate
 * finder does it (CLAUDE.md rule 3):
 *
 * 1. [prepare]: the summary the owner sees (files, space, where they go, what is refused) and a
 *    one-time token. Nothing moves.
 * 2. [remove] with that token, within 15 minutes: each file is checked again and moved to the
 *    Holding area of its own drive. The run is written to a journal first.
 * 3. [undoLast]: every file of the last run that is still held goes back. Nothing is written over.
 *
 * A file may name a "twin": a copy that stays with the owner (for example the original of a
 * forwarded WhatsApp picture). Only then may the Holding area later hand it to the Recycle Bin,
 * and only while that twin is unchanged. A file with no twin stays held until put back.
 *
 * Paths are kept sealed; nothing here is logged (rule 5).
 */
class HeldRemoval(
    journalFile: File,
    box: SecretBox,
    private val holding: HoldingArea,
    /** The Holding area's reason code ("junk", "photo"). */
    private val reason: String,
    private val holdingRootFor: (File) -> File?,
    private val isProtected: (File) -> Boolean,
    /** Why files may not be moved now (another job moves files), or null. */
    private val busy: () -> String?,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** One file the owner chose, as it was when it was found. [twin]: a copy that stays, or null. */
    class Target(val path: String, val size: Long, val modified: Long, val twin: String? = null)

    class Refusal(val path: String, val reason: String)

    class Summary(val token: String, val files: Int, val bytes: Long, val destinations: Map<String, Int>, val refused: List<Refusal>)

    class Removed(val refused: String, val files: Int = 0, val bytes: Long = 0, val moved: Set<String> = emptySet(), val blocked: List<Refusal> = emptyList())

    class Undone(val refused: String, val files: Int = 0, val left: Int = 0, val back: Set<String> = emptySet())

    class Run(val id: String, val at: Long, val files: Int, val bytes: Long, val undoneAt: Long)

    private class Pending(val token: String, val at: Long, val targets: List<Target>)

    private val journal = SealedLog(journalFile, box, sync = true)
    @Volatile private var pending: Pending? = null
    private val tag = "$reason:"

    /** Why [t] may not go, as the disk is now; null when it may. [chosen]: every path in this removal. */
    private fun blockOf(t: Target, chosen: Set<String>): String? {
        val file = File(t.path)
        return when {
            isProtected(file) -> PROTECTED
            !file.isFile -> GONE
            file.length() != t.size || file.lastModified() != t.modified -> CHANGED
            t.twin != null && (t.twin in chosen || !twinOk(file, File(t.twin))) -> KEPT_COPY_GONE
            holdingRootFor(file) == null -> NO_HOLDING
            else -> null
        }
    }

    private fun twinOk(file: File, twin: File): Boolean =
        twin.isFile && runCatching { !Files.isSameFile(twin.toPath(), file.toPath()) }.getOrDefault(false)

    /** The summary the owner sees before confirming. Moves nothing. */
    fun prepare(targets: List<Target>, refusedBefore: List<Refusal> = emptyList()): Summary {
        val chosen = targets.map { it.path }.toSet()
        val refused = refusedBefore.toMutableList()
        val ok = mutableListOf<Target>()
        val destinations = sortedMapOf<String, Int>()
        for (t in targets.distinctBy { it.path }) {
            val block = blockOf(t, chosen)
            if (block != null) {
                refused += Refusal(t.path, block)
                continue
            }
            ok += t
            holdingRootFor(File(t.path))?.let { destinations[it.path] = (destinations[it.path] ?: 0) + 1 }
        }
        val token = if (ok.isEmpty()) "" else UUID.randomUUID().toString()
        pending = if (ok.isEmpty()) null else Pending(token, now(), ok)
        return Summary(token, ok.size, ok.sumOf { it.size }, destinations, refused)
    }

    /** Moves what the last summary listed, after the owner confirmed it. Never a delete. */
    fun remove(token: String): Removed {
        val asked = pending?.takeIf { it.token == token && token.isNotEmpty() && now() - it.at <= SUMMARY_VALID_MS } ?: return Removed(NO_SUMMARY)
        busy()?.let { return Removed(it) }
        pending = null
        val id = UUID.randomUUID().toString()
        val start = JSONObject().put("type", "start").put("id", id).put("at", now())
            .put("paths", JSONArray(asked.targets.map { it.path }))
        if (!journal.append(start)) return Removed(NOT_SAVED)
        val chosen = asked.targets.map { it.path }.toSet()
        val moved = hashSetOf<String>()
        val blocked = mutableListOf<Refusal>()
        var bytes = 0L
        for (t in asked.targets) {
            val block = synchronized(SaveJob.lock()) { moveOne(t, chosen, id) }
            if (block != null) blocked += Refusal(t.path, block) else {
                moved += t.path
                bytes += t.size
            }
        }
        journal.append(JSONObject().put("type", "end").put("id", id).put("at", now()).put("files", moved.size).put("bytes", bytes))
        return Removed("", moved.size, bytes, moved, blocked)
    }

    private fun moveOne(t: Target, chosen: Set<String>, runId: String): String? {
        blockOf(t, chosen)?.let { return it }
        val file = File(t.path)
        val twin = t.twin?.let { File(it) }
        val twinSha = twin?.let { runCatching { sha256Of(it) }.getOrNull() ?: return KEPT_COPY_GONE }
        holding.put(file, reason, tag + runId, twin = twin, twinSha = twinSha) ?: return NOT_MOVED
        return null
    }

    private fun runs(): List<Run> {
        val out = linkedMapOf<String, Run>()
        for (o in journal.readAll().first) {
            val id = o.optString("id")
            when (o.optString("type")) {
                "start" -> out[id] = Run(id, o.optLong("at"), 0, 0, 0)
                "end" -> out[id]?.let { out[id] = Run(id, it.at, o.optInt("files"), o.optLong("bytes"), it.undoneAt) }
                "undone" -> out[id]?.let { out[id] = Run(id, it.at, it.files, it.bytes, o.optLong("at")) }
            }
        }
        return out.values.toList()
    }

    /** The run "Undo" would put back: the latest one that moved a file and is not undone. */
    fun lastRun(): Run? = runs().lastOrNull { it.undoneAt == 0L && it.files > 0 }

    fun undoLast(): Undone {
        busy()?.let { return Undone(it) }
        val run = lastRun() ?: return Undone(NOTHING)
        var files = 0
        var left = 0
        val back = hashSetOf<String>()
        for (e in holding.entries().values.filter { it.tag == tag + run.id }) {
            if (e.state != HoldingArea.State.HELD) {
                if (e.state == HoldingArea.State.RECYCLED) left++
                continue
            }
            if (synchronized(SaveJob.lock()) { holding.restore(e.id) }) {
                files++
                back += e.original
            } else {
                left++
            }
        }
        journal.append(JSONObject().put("type", "undone").put("id", run.id).put("at", now()).put("files", files).put("left", left))
        return Undone("", files, left, back)
    }

    companion object {
        private const val SUMMARY_VALID_MS = 15 * 60_000L
        const val PROTECTED = "PROTECTED"
        const val GONE = "GONE"
        const val CHANGED = "CHANGED_JUNK"
        const val KEPT_COPY_GONE = "KEPT_COPY_GONE"
        const val NO_HOLDING = "NO_HOLDING"
        const val NOT_MOVED = "NOT_MOVED"
        const val NO_SUMMARY = "NO_SUMMARY"
        const val NOT_SAVED = "NOT_SAVED"
        const val NOTHING = "NOTHING"
        const val NOT_LISTED = "NOT_LISTED"
    }
}
