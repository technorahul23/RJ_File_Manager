// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/Jobs.kt (and
// WorkGate.Wait from HeavyLane.kt) at commit ae75b70 (docs/REUSE_MAP.md, tier C). Kept unchanged:
// JobState, the JobBoard calls (start, moved, busy, waiting, finish, problem, clearStaleWaits,
// restarts), SafeText, JobLines.currentWait and Watchdog.stalled with its 2-minute rule.
// Changed: the board lives in memory and in one small file instead of SharedPreferences; the
// watchdog is a timer in the app that calls each job's own restart; waits for heat and battery
// are gone (phone only). Left for the screens (Prompt 7): the status-line texts, FindSteps,
// JobButtons. Dropped: WorkManager workers, notifications, Android buttons.
package familyvault.core

import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

/**
 * Every background job, by the name it uses in the heavy-work lane. Each one has a status line
 * with "last moved", so nothing runs invisibly, and a job waiting behind another one names it.
 */
enum class Job(val key: String) {
    READING("reading"),
    AI("ai"),
    SAVING("saving"),
    DUPLICATES("duplicates"),
    GROUPING("grouping"),
    SEARCH("search"),
    CHECKS("checks"),
    BACKUP("backup");

    companion object {
        fun of(key: String?): Job? = entries.firstOrNull { it.key == key }

        /** Jobs the watchdog restarts when they stop moving. */
        val RESTARTABLE = listOf(READING, AI, SAVING, SEARCH, DUPLICATES, GROUPING)
    }
}

/** Why a job waits (Android: WorkGate.Wait). [retryMs]: how long the wait is believed without news. */
enum class JobWait(val retryMs: Long, val label: String) {
    PAUSED(0, "paused by you"),
    MEMORY(5 * 60_000L, "not enough free memory"),
    STUCK(60_000L, "a stuck page is still closing"),
    LANE(30_000L, "another job is running")
}

/** What one job is doing, as the job last said. Counts only: never a file name or document text. */
class JobState(
    val active: Boolean,
    val startedAt: Long,
    val movedAt: Long,
    val done: Int,
    val total: Int,
    /** Counted from 1: the item being worked on now, or 0. */
    val current: Int,
    val wait: JobWait?,
    val waitAt: Long,
    /** For a lane wait: the job holding the lane then. */
    val behind: Job?,
    /** Inside one long step until then: not stuck. */
    val busyUntil: Long,
    val finishedAt: Long,
    /** What the job worked on when it last finished, to tell whether anything changed since. */
    val inputs: String,
    /** The last finished run's result, two counts (for example files read in full, files to check). */
    val resultA: Int,
    val resultB: Int,
    /** Why it could not run the last time (an error class and system code, never text from a file), or empty. */
    val problem: String
) {
    companion object {
        val NONE = JobState(false, 0L, 0L, 0, 0, 0, null, 0L, null, 0L, 0L, "", 0, 0, "")
    }
}

/**
 * The jobs' own reports. Each job says when it starts, moves, waits and finishes; the screen
 * and the watchdog read it. Kept in memory and, when [file] is given, in that small file in the
 * app data folder, so "last moved" and the last results survive closing the app.
 */
class JobBoard(private val file: File? = null) {

    private val values = ConcurrentHashMap<String, Any>()
    private var savedAt = 0L

    init {
        runCatching {
            val text = file?.takeIf { it.isFile }?.readText() ?: return@runCatching
            val json = JSONObject(text)
            for (key in json.keys()) values[key] = json.get(key)
            // Nothing runs right after the app starts: a job that was cut off starts again and says so.
            for (job in Job.entries) values[job.key + "." + ACTIVE] = false
        }
    }

    private fun bool(key: String) = values[key] as? Boolean ?: false
    private fun long(key: String) = (values[key] as? Number)?.toLong() ?: 0L
    private fun int(key: String) = (values[key] as? Number)?.toInt() ?: 0
    private fun string(key: String) = values[key] as? String

    fun state(job: Job): JobState {
        val k = job.key + "."
        return JobState(
            bool(k + ACTIVE), long(k + STARTED), long(k + MOVED), int(k + DONE), int(k + TOTAL), int(k + CURRENT),
            string(k + WAIT)?.let { n -> JobWait.entries.firstOrNull { it.name == n } },
            long(k + WAIT_AT), Job.of(string(k + BEHIND)), long(k + BUSY), long(k + FINISHED),
            string(k + INPUTS).orEmpty(), int(k + RESULT_A), int(k + RESULT_B), SafeText.stored(string(k + PROBLEM).orEmpty())
        )
    }

    /** Queued or started: the job counts as running until [finish]. */
    @Synchronized fun start(job: Job, now: Long = System.currentTimeMillis()) {
        val k = job.key + "."
        if (!bool(k + ACTIVE)) {
            values[k + STARTED] = now
            values[k + DONE] = 0
            values[k + TOTAL] = 0
            values[k + CURRENT] = 0
        }
        values[k + ACTIVE] = true
        values[k + MOVED] = now
        values.remove(k + WAIT)
        values.remove(k + BEHIND)
        save(force = true)
    }

    /** One step moved: [done] of [total] (0 when not known), and the item worked on now. */
    @Synchronized fun moved(job: Job, done: Int, total: Int, current: Int = 0, now: Long = System.currentTimeMillis()) {
        val k = job.key + "."
        // The busy window stays: a step that moves is still inside it.
        values[k + ACTIVE] = true
        values[k + MOVED] = now
        values[k + DONE] = done
        values[k + TOTAL] = total
        values[k + CURRENT] = current
        values.remove(k + WAIT)
        values.remove(k + BEHIND)
        save(force = false)
    }

    /** Inside one long step until [forMs] from now. */
    @Synchronized fun busy(job: Job, forMs: Long, now: Long = System.currentTimeMillis()) {
        val k = job.key + "."
        values[k + ACTIVE] = true
        values[k + MOVED] = now
        values[k + BUSY] = now + forMs
        values.remove(k + WAIT)
        values.remove(k + BEHIND)
        save(force = false)
    }

    /** Waiting for [wait]; [behind] is the job holding the lane for a lane wait. */
    @Synchronized fun waiting(job: Job, wait: JobWait, behind: Job? = null, now: Long = System.currentTimeMillis()) {
        val k = job.key + "."
        values[k + ACTIVE] = true
        values[k + WAIT] = wait.name
        values[k + WAIT_AT] = now
        if (behind != null) values[k + BEHIND] = behind.key else values.remove(k + BEHIND)
        values[k + BUSY] = 0L
        save(force = false)
    }

    @Synchronized fun finish(job: Job, inputs: String? = null, resultA: Int? = null, resultB: Int? = null, now: Long = System.currentTimeMillis()) {
        val k = job.key + "."
        values[k + ACTIVE] = false
        values[k + FINISHED] = now
        values[k + MOVED] = now
        values.remove(k + WAIT)
        values.remove(k + BEHIND)
        values[k + BUSY] = 0L
        values[k + CURRENT] = 0
        inputs?.let { values[k + INPUTS] = it }
        resultA?.let { values[k + RESULT_A] = it }
        resultB?.let { values[k + RESULT_B] = it }
        save(force = true)
    }

    /** Stopped before the end (paused, or the app is closing): not running, and not finished either. */
    @Synchronized fun stopped(job: Job, now: Long = System.currentTimeMillis()) {
        val k = job.key + "."
        values[k + ACTIVE] = false
        values[k + MOVED] = now
        values[k + BUSY] = 0L
        save(force = true)
    }

    /** Why the job could not run (from [describe]), or empty when it ran. */
    @Synchronized fun problem(job: Job, text: String) {
        values[job.key + "." + PROBLEM] = text
        save(force = true)
    }

    /** Waits whose time has passed: their message goes. True when one was cleared. */
    @Synchronized fun clearStaleWaits(now: Long = System.currentTimeMillis()): Boolean {
        var cleared = false
        for (job in Job.entries) {
            val s = state(job)
            if (s.wait != null && JobLines.currentWait(s, now) == null) {
                values.remove(job.key + "." + WAIT)
                values.remove(job.key + "." + BEHIND)
                cleared = true
            }
        }
        if (cleared) save(force = false)
        return cleared
    }

    @Synchronized fun clear() {
        values.clear()
        save(force = true)
    }

    /** Restarts by the watchdog, for the report. */
    val restarts: Int get() = int(RESTARTS)

    @Synchronized fun noteRestart() {
        values[RESTARTS] = restarts + 1
        save(force = true)
    }

    /** Writes the board to its file: at once for a start or a finish, else at most once a second. */
    private fun save(force: Boolean) {
        val target = file ?: return
        val now = System.currentTimeMillis()
        if (!force && now - savedAt < SAVE_EVERY_MS) return
        savedAt = now
        runCatching {
            target.parentFile?.mkdirs()
            val temp = File(target.path + ".tmp")
            temp.writeText(JSONObject(values.toMap()).toString())
            if (!target.replaceFrom(temp)) temp.delete()
        }
    }

    companion object {
        private const val ACTIVE = "active"
        private const val STARTED = "startedAt"
        private const val MOVED = "movedAt"
        private const val DONE = "done"
        private const val TOTAL = "total"
        private const val CURRENT = "current"
        private const val WAIT = "wait"
        private const val WAIT_AT = "waitAt"
        private const val BEHIND = "behind"
        private const val BUSY = "busyUntil"
        private const val FINISHED = "finishedAt"
        private const val INPUTS = "inputs"
        private const val RESULT_A = "resultA"
        private const val RESULT_B = "resultB"
        private const val PROBLEM = "problem"
        private const val RESTARTS = "watchdogRestarts"
        private const val SAVE_EVERY_MS = 1_000L

        /** The app's one board, in the app data folder. */
        fun forApp(context: AppContext): JobBoard = JobBoard(File(context.dataDir, "jobs/board.json"))

        /** An error for the report and the screen ([SafeText.of]: its class and system error code only). */
        fun describe(t: Throwable): String = SafeText.of(t)
    }
}

/**
 * The one way an error becomes text for the report, a job line or a log (rule 5). A message can
 * hold a file path, a file name or a number (an I/O error names the file it failed on), so only
 * the error's class and its system error code are kept.
 */
object SafeText {
    /** A fixed list, never a pattern, so a folder or file name in the message can never be copied out. */
    private val CODE = Regex(
        "\\b(EACCES|ENOENT|ENOSPC|EROFS|EIO|EEXIST|EISDIR|ENOTDIR|EPERM|EBUSY|EMFILE|ENFILE|EAGAIN|EINVAL|" +
            "ENAMETOOLONG|EFBIG|EXDEV|ETXTBSY|EDQUOT|ENOMEM|EINTR|EPIPE|ECONNREFUSED|ETIMEDOUT)\\b|\\b(INVALID_ARGUMENT|RESOURCE_EXHAUSTED|OUT_OF_RANGE|FAILED_PRECONDITION|DEADLINE_EXCEEDED|" +
            "UNIMPLEMENTED|UNAVAILABLE|INTERNAL|NOT_FOUND|ABORTED|CANCELLED|UNKNOWN)\\b"
    )

    fun of(t: Throwable): String {
        val code = t.message?.let { CODE.find(it)?.value }
        return if (code == null) t.javaClass.simpleName else "${t.javaClass.simpleName} ($code)"
    }

    /**
     * Prompt 9: free text bound for a log line (a library's message, a request line), with
     * anything that could be the owner's data taken out: folder and file paths (Windows, network
     * and `/` paths, `file:` addresses), e-mail addresses, quoted text, and runs of 4 or more
     * digits (account and ID numbers). What is left is the shape of the message only.
     */
    fun clean(text: String?): String {
        if (text.isNullOrEmpty()) return ""
        var s: String = text
        for ((pattern, mark) in CLEANERS) s = pattern.replace(s, mark)
        // Short numbers stay (a status code, a count); runs of 4 or more digits go, also with spaces or dashes inside.
        s = DIGITS.replace(s) { m -> if (m.value.count { it.isDigit() } >= 4) "#" else m.value }
        return if (s.length > MAX_LINE) s.take(MAX_LINE) + "…" else s
    }

    /**
     * An error for a log, without any message: per error in the "caused by" chain, its class (and
     * a code from the fixed list), then where it happened in this program's code. Stack lines name
     * only classes and methods, never data.
     */
    fun trace(t: Throwable, maxFrames: Int = 12): String {
        val out = StringBuilder()
        var e: Throwable? = t
        var depth = 0
        val seen = HashSet<Throwable>()
        while (e != null && depth < 6 && seen.add(e)) {
            out.append(if (depth == 0) "! " else "! caused by ").append(of(e)).append('\n')
            for (f in e.stackTrace.take(maxFrames)) {
                out.append("    at ").append(f.className).append('.').append(f.methodName)
                if (f.lineNumber > 0) out.append(':').append(f.lineNumber)
                out.append('\n')
            }
            e = e.cause
            depth++
        }
        return out.toString()
    }

    private const val MAX_LINE = 2_000

    private val CLEANERS = listOf(
        Regex("(?i)\\bfile:/{0,3}\\S+") to "[path]",
        // A drive letter path, also with spaces in folder names, up to the end of the name part.
        Regex("(?i)\\b[a-z]:[\\\\/][^\"'<>|\\r\\n]*") to "[path]",
        Regex("\\\\\\\\[^\\s\"'<>|]+") to "[path]",
        Regex("(?<![\\w.])/(?:[^\\s/\"']+/)+[^\\s\"']*") to "[path]",
        Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+") to "[email]",
        Regex("\"[^\"]*\"|'[^']*'|“[^”]*”") to "\"…\""
    )

    private val DIGITS = Regex("\\d[\\d ,.-]{2,}\\d|\\d{4,}")

    /** Text saved earlier, cleaned the same way: the class name in front, and a code from the fixed list. Empty stays empty. */
    fun stored(text: String): String {
        if (text.isBlank()) return ""
        val name = Regex("^[A-Za-z_$][A-Za-z0-9_$.]*").find(text.trim())?.value?.substringAfterLast('.') ?: return "error"
        val code = CODE.find(text)?.value
        return if (code == null) name else "$name ($code)"
    }
}

/** A job's wait, from its state. The status-line texts come with the screens. */
object JobLines {

    /** A wait counts until its retry time has passed, plus a minute; "paused by you" until Resume. */
    const val WAIT_GRACE_MS = 60_000L

    fun currentWait(s: JobState, now: Long): JobWait? {
        val wait = s.wait ?: return null
        if (wait == JobWait.PAUSED) return wait
        return if (now - s.waitAt <= wait.retryMs + WAIT_GRACE_MS && now >= s.waitAt) wait else null
    }
}

/**
 * If a job has not moved for 2 minutes and is not waiting for a reason, it is started again
 * (docs/SPEC.md section 10). A job inside one long step says how long it may take
 * ([JobBoard.busy]), so a slow page is never cut off; the 2 minutes count from the end of that
 * window. Each job registers how to restart itself; [start] checks every 30 seconds.
 */
class Watchdog(
    private val board: JobBoard,
    private val paused: () -> Boolean = { false },
    private val everyMs: Long = CHECK_MS
) : Closeable {

    private val restarters = ConcurrentHashMap<Job, () -> Unit>()
    private var timer: ScheduledExecutorService? = null

    /** [restart] starts [job] again from its last checkpoint. */
    fun register(job: Job, restart: () -> Unit) {
        restarters[job] = restart
    }

    /** Restarts every stalled job that registered; returns them. */
    fun check(now: Long = System.currentTimeMillis()): List<Job> {
        board.clearStaleWaits(now)
        val restarted = mutableListOf<Job>()
        for (job in Job.RESTARTABLE) {
            val restart = restarters[job] ?: continue
            if (!stalled(board.state(job), now, paused())) continue
            board.noteRestart()
            // The job is counted as moving again from now, so it is not restarted twice in a row.
            board.moved(job, board.state(job).done, board.state(job).total, now = now)
            runCatching(restart).onFailure { board.problem(job, JobBoard.describe(it)) }
            restarted += job
        }
        return restarted
    }

    @Synchronized fun start() {
        if (timer != null) return
        timer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "watchdog").apply { isDaemon = true } }.also {
            it.scheduleWithFixedDelay({ runCatching { check() } }, everyMs, everyMs, TimeUnit.MILLISECONDS)
        }
    }

    @Synchronized override fun close() {
        timer?.shutdownNow()
        timer = null
    }

    companion object {
        const val STALL_MS = 2 * 60_000L
        const val CHECK_MS = 30_000L

        /** True when [s] should be restarted: running, not paused, not inside a long step, not waiting, and still for 2 minutes. */
        fun stalled(s: JobState, now: Long, paused: Boolean, movedElsewhere: Long = 0L): Boolean {
            if (!s.active || paused) return false
            if (now < s.busyUntil) return false
            if (JobLines.currentWait(s, now) != null) return false
            val last = maxOf(s.movedAt, s.startedAt, movedElsewhere)
            return now - last > STALL_MS
        }
    }
}
