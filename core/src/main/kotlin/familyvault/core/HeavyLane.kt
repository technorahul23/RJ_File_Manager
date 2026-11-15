// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/HeavyLane.kt at
// commit ae75b70 (docs/REUSE_MAP.md, tier C). Kept: heavy work takes turns through one lane, the
// lane says who holds it and counts how many were inside at once, and pages left running by the
// stuck guard are counted (StuckPages). Changed: the phone let one job in at a time; the PC lets
// in a few at once, a number set by CPU cores and free memory (docs/SPEC.md section 10). Dropped:
// Android thread priorities, PSS sampling, battery and heat (WorkGate), WorkManager (WorkPause).
package familyvault.core

import java.lang.management.ManagementFactory
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The lane for heavy work: page drawing and text recognition now; hashing big files and the
 * optional AI later. At most [limit] heavy steps run at once, first come first served, so the PC
 * stays usable and memory stays free. Lighter work (text layers, Office files) does not use it.
 */
class HeavyLane(limit: Int = defaultLimit()) {

    /** How many heavy steps may run at once. */
    val limit: Int = limit.coerceAtLeast(1)

    private val permits = Semaphore(this.limit, true)
    private val active = AtomicInteger(0)
    private val holders = ConcurrentHashMap<String, AtomicInteger>()
    private val depth = ThreadLocal<Int>()

    /** Per thread: time spent waiting for a turn so far, and since when it is waiting now (0: not waiting). */
    private class Waits {
        @Volatile var totalMs = 0L
        @Volatile var since = 0L
    }

    private val waits: MutableMap<Thread, Waits> = Collections.synchronizedMap(WeakHashMap())

    /** The most steps ever seen inside the lane at once (never above [limit], unless something is wrong). */
    @Volatile var maxAtOnce = 0
        private set

    /** Heavy steps run so far. */
    val runs = AtomicInteger(0)

    /** Steps inside the lane now. */
    val activeNow: Int get() = active.get()

    /** A job holding the lane now, to name in another job's wait ("Waiting: reading is …"); null when free. */
    val holder: String? get() = holders.entries.firstOrNull { it.value.get() > 0 }?.key

    /** Runs [work] inside the lane, waiting for a turn as long as it takes. */
    fun <T> run(job: String, work: () -> T): T {
        // Already inside on this thread (a step that calls another): no second turn needed.
        if ((depth.get() ?: 0) > 0) return work()
        val mine = waits.getOrPut(Thread.currentThread()) { Waits() }
        mine.since = System.currentTimeMillis()
        try {
            permits.acquire()
        } finally {
            mine.totalMs += System.currentTimeMillis() - mine.since
            mine.since = 0L
        }
        return inside(job, work)
    }

    /** As [run], but gives up after [waitMs]: null when the lane stayed busy. */
    fun <T : Any> tryRun(job: String, waitMs: Long, work: () -> T): T? {
        if ((depth.get() ?: 0) > 0) return work()
        if (!permits.tryAcquire(waitMs, TimeUnit.MILLISECONDS)) return null
        return inside(job, work)
    }

    private fun <T> inside(job: String, work: () -> T): T {
        val count = holders.computeIfAbsent(job) { AtomicInteger(0) }
        try {
            depth.set(1)
            count.incrementAndGet()
            val now = active.incrementAndGet()
            if (now > maxAtOnce) maxAtOnce = now
            runs.incrementAndGet()
            return work()
        } finally {
            active.decrementAndGet()
            count.decrementAndGet()
            depth.set(0)
            permits.release()
        }
    }

    /**
     * How long [thread] has waited for a turn in total, the wait going on now included. The
     * stuck guard takes this off a page's time, so waiting in line never counts as "too slow".
     */
    fun waitedMs(thread: Thread): Long {
        val w = waits[thread] ?: return 0L
        val since = w.since
        return w.totalMs + if (since > 0L) System.currentTimeMillis() - since else 0L
    }

    companion object {
        /** Memory left for Windows and other programs (docs/SPEC.md section 10: keep 1.5 GB free). */
        const val SPARE_BYTES = 1536L * 1024 * 1024

        /** Rough memory one heavy step needs: a page drawn at 2,400 px and the text recogniser. */
        const val STEP_BYTES = 400L * 1024 * 1024

        /** Never more than this many at once, however large the PC. */
        const val MAX_LIMIT = 8

        /**
         * One core is left for the screen and the rest of the PC; free memory above
         * [SPARE_BYTES] is shared out at [STEP_BYTES] a step. Always at least 1.
         */
        fun limitFor(cores: Int, freeBytes: Long?): Int {
            val byCores = (cores - 1).coerceIn(1, MAX_LIMIT)
            if (freeBytes == null) return byCores
            val byMemory = ((freeBytes - SPARE_BYTES) / STEP_BYTES).coerceIn(1L, MAX_LIMIT.toLong()).toInt()
            return minOf(byCores, byMemory)
        }

        fun defaultLimit(): Int = limitFor(Runtime.getRuntime().availableProcessors(), freeMemory())

        /** Free physical memory in bytes; null when Java cannot tell on this system. */
        fun freeMemory(): Long? = try {
            (ManagementFactory.getOperatingSystemMXBean() as? com.sun.management.OperatingSystemMXBean)
                ?.freeMemorySize?.takeIf { it > 0 }
        } catch (e: Throwable) {
            null
        }
    }
}

/**
 * Pages left running on a helper thread by the stuck guard. Each one still holds its turn in
 * the lane until it ends, so fewer heavy steps run meanwhile; the count is shown in Diagnostics.
 */
object StuckPages {
    private val left = mutableListOf<ExecutorService>()

    @Synchronized fun add(thread: ExecutorService) {
        left.removeAll { it.isTerminated }
        left += thread
    }

    @Synchronized fun alive(): Int {
        left.removeAll { it.isTerminated }
        return left.size
    }
}

/**
 * The stuck guard (Android: inside PdfReader): runs one step at a time on a helper thread with
 * a time limit. A step over the limit is left behind on that thread ([Stuck]) and the caller
 * moves on; the next step gets a fresh thread. Time spent waiting for the heavy lane does not
 * count towards the limit.
 */
class StuckGuard(private val lane: HeavyLane?, private val name: String) {

    /** A step over its time limit; [thread] is still running it. */
    class Stuck(val thread: ExecutorService) : Exception()

    // Ends by itself after 30 idle seconds, so readers left unused hold no thread.
    private fun newHelper(): ExecutorService = java.util.concurrent.ThreadPoolExecutor(
        0, 1, 30, TimeUnit.SECONDS, java.util.concurrent.LinkedBlockingQueue()
    ) { task ->
        Thread(task, name).apply {
            isDaemon = true
            // Below the screen and the web server.
            priority = Thread.NORM_PRIORITY - 1
        }
    }

    private var helper: ExecutorService? = null

    /** Runs [work] with a limit of [limitMs]. Throws [Stuck] when it runs over, or what [work] threw. */
    fun <T> call(limitMs: Long, work: () -> T): T {
        val h = helper ?: newHelper().also { helper = it }
        val start = System.currentTimeMillis()
        val runner = java.util.concurrent.atomic.AtomicReference<Thread>()
        val waitedAtStart = java.util.concurrent.atomic.AtomicLong(0L)
        val job = h.submit<T> {
            val me = Thread.currentThread()
            waitedAtStart.set(lane?.waitedMs(me) ?: 0L)
            runner.set(me)
            work()
        }
        while (true) {
            // The step's own time so far: the wait for a turn in the lane is taken off.
            val waited = runner.get()?.let { (lane?.waitedMs(it) ?: 0L) - waitedAtStart.get() } ?: 0L
            val left = limitMs - (System.currentTimeMillis() - start - waited.coerceAtLeast(0L))
            if (left <= 0L) {
                // Too slow: the step stays on its thread; the next one gets a new thread.
                job.cancel(true)
                helper = null
                throw Stuck(h)
            }
            try {
                return job.get(left.coerceAtLeast(MIN_WAIT_MS), TimeUnit.MILLISECONDS)
            } catch (e: java.util.concurrent.TimeoutException) {
                // Look again: it may have been waiting in line.
            } catch (e: java.util.concurrent.ExecutionException) {
                throw e.cause ?: e
            }
        }
    }

    /** The helper thread ends now instead of after its idle time. */
    fun close() {
        helper?.shutdown()
        helper = null
    }

    private companion object {
        const val MIN_WAIT_MS = 50L
    }
}
