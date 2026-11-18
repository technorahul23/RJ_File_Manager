// The reading half of Family Vault vault/src/main/java/com/familyvault/app/FilterJob.kt at commit
// ae75b70, rewritten for the PC (docs/REUSE_MAP.md). Kept: checkpoint files so the work carries
// on after any stop; outcomes appended and never rewritten (the last line for a path is the
// current one); unchanged files are not read again; shortest first; "Read fully" and "Skip as
// not needed" answers kept apart; locked PDFs tried again after a password is added; never
// frozen (a document started 3 times at the same page without reading one is stopped as too
// slow); a page that stopped the app twice is skipped. Changed: several documents are read at
// once, each with its own checkpoint file; outcomes are JSON lines with every count; the text
// of each page is handed on as it is read. Not here: finding files and the sorting rounds
// (Prompt 4).
package familyvault.core

import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread

/**
 * Reads a list of files in full, as a job that can stop at any moment (app closed, PC
 * restarted, paused) and carry on from the last checkpoint without counting twice.
 * Everything it needs to continue lives in [dir]:
 *
 * - queue.jsonl: this round's files (type, pages, path), shortest first.
 * - reads.jsonl: every reading outcome, one per line, never rewritten. Counts only, never
 *   text. For a path that appears more than once, the last line is the current one.
 * - parts/: one small file per document being read: the page reached and the counts so far.
 * - read-fully.txt, not-needed.txt: the owner's answers for books, slow and long documents.
 * - state.json: where the round stands.
 *
 * Several documents are read at once ([workers]); the heavy steps inside them (drawing a page,
 * text recognition) take turns through the heavy lane. Progress goes to the [board].
 *
 * Paths stay in the app's own data folder. They are shown on screen only and never go into a
 * report or a log. Files themselves are only read. Text is handed to [onText] and [onFinished]
 * in memory and is never written here.
 */
class ReadJob(
    private val dir: File,
    private val reader: DocumentReader,
    private val board: JobBoard? = null,
    /** Password PDFs: saved passwords to try and where the unlocked copy goes. Null: they stay locked. */
    private val unlock: PdfUnlock? = null,
    /**
     * Prompt 9: how each line of the lists is kept (the queue, the outcomes, the owner's
     * answers hold file paths). The app seals them; lines written before stay readable.
     */
    private val lines: LineSeal = LineSeal.Plain,
    /** Documents read at the same time. */
    private val workers: Int = reader.ocr.lane?.limit ?: 1,
    /** "Skip books" limits; null reads every page of every PDF. */
    private val books: () -> BookCheck.Limits? = { DEFAULT_BOOKS },
    /** The stuck guard's limits; null never stops a slow document. */
    private val stuck: StuckLimits? = StuckLimits.DEFAULT,
    /** Each page's or sheet's text as it is read, for the encrypted search index. In memory only. */
    private val onText: ((path: String, key: String, unit: Int, text: String) -> Unit)? = null,
    /**
     * Each finished document's outcome, with its text when the whole of it was read in this go
     * (null when it was carried on part-way: its earlier pages went to [onText] before).
     */
    private val onFinished: ((record: ReadRecord, text: String?) -> Unit)? = null
) {

    /** Where the reading stands. Counts only. */
    class Progress(
        val phase: String,
        /** Files in this round, and those finished (read, or stopped with a status). */
        val files: Int,
        val filesDone: Int,
        /** Pages to read in this round and pages read (a sheet, slide or photo counts as 1). */
        val pagesTotal: Long,
        val pagesDone: Long,
        /** Files already read in an earlier round and unchanged, so not read again. */
        val alreadyRead: Int,
        /** Files that could not be read in full and wait in "Check these". */
        val toCheck: Int,
        val running: Boolean,
        val finishedAt: Long
    ) {
        val isDone: Boolean get() = phase == DONE
        val percent: Int
            get() = when {
                isDone -> 100
                pagesTotal > 0 -> (pagesDone.coerceAtMost(pagesTotal) * 100 / pagesTotal).toInt()
                files > 0 -> (filesDone.toLong() * 100 / files).toInt()
                else -> 0
            }
    }

    private val queueFile = File(dir, "queue.jsonl")
    private val readsFile = File(dir, "reads.jsonl")
    private val stateFile = File(dir, "state.json")
    private val partsDir = File(dir, "parts")
    private val readFullyFile = File(dir, "read-fully.txt")
    private val notNeededFile = File(dir, "not-needed.txt")

    /** Guards the state file, the outcomes file and the cache of outcomes. */
    private val lock = Any()

    /** Guards the owner's answer files only, so a click never waits for the reading. */
    private val answerLock = Any()

    private val running = AtomicBoolean(false)

    /** Goes up when the watchdog restarts the job: workers of an older run stop and write nothing more. */
    private val generation = AtomicInteger(0)
    @Volatile private var pauseRequested = false

    /** Pages read so far in documents not finished yet, in this run. */
    private val livePages = AtomicLong(0)

    /** The latest outcome per path, loaded once and kept up to date. */
    private var cache: LinkedHashMap<String, ReadRecord>? = null

    private class Item(val type: DocType, val pages: Int, val source: String, val mime: String, val wrongExtension: Boolean, val path: String) {
        fun toLine(): String = JSONObject().put("type", type.name).put("pages", pages).put("source", source)
            .put("mime", mime).put("wrongExtension", wrongExtension).put("path", path).toString() + "\n"

        companion object {
            fun parse(line: String): Item? = runCatching {
                val o = JSONObject(line)
                Item(
                    DocType.valueOf(o.getString("type")), o.optInt("pages", 1), o.optString("source"),
                    o.optString("mime"), o.optBoolean("wrongExtension"), o.getString("path")
                )
            }.getOrNull()
        }
    }

    /** One document's place: saved before it opens and after every page. Counts only. */
    private class Part(
        val key: String,
        val unit: Int,
        val tally: JSONObject,
        /** The page this start began at, and how many starts began there. */
        val startUnit: Int,
        val starts: Int,
        /** The page tried now, and how many times it was tried. */
        val tryUnit: Int,
        val tries: Int,
        /** Pages an earlier round's outcome already counted ("Read fully" carries on after them). */
        val baseUnits: Int
    ) {
        fun toJson(): JSONObject = JSONObject().put("key", key).put("unit", unit).put("tally", tally)
            .put("startUnit", startUnit).put("starts", starts).put("tryUnit", tryUnit).put("tries", tries).put("baseUnits", baseUnits)

        companion object {
            fun parse(text: String): Part? = runCatching {
                val o = JSONObject(text)
                Part(
                    o.getString("key"), o.getInt("unit"), o.getJSONObject("tally"), o.optInt("startUnit"), o.optInt("starts"),
                    o.optInt("tryUnit"), o.optInt("tries"), o.optInt("baseUnits")
                )
            }.getOrNull()
        }
    }

    // ---------------------------------------------------------------- planning a round

    /**
     * Starts a round for [files]: tells each file's real type, counts its pages, and queues
     * the ones not read yet or changed since, shortest first. Files read before and unchanged
     * are skipped, except a book or slow document the owner asked to "Read fully", and locked
     * PDFs after a password was added. Returns the number queued; -1 while a round is running.
     */
    fun plan(files: Collection<File>, sourceOf: (File) -> String = { "" }, passwordsVersion: Int = (unlock as? StoredUnlock)?.version() ?: 0): Int {
        if (running.get()) return -1
        synchronized(lock) {
            dir.mkdirs()
            val read = recordsLocked()
            val full = readFullyPaths()
            val before = loadState()
            val retryLocked = passwordsVersion > (before?.optInt(LOCKED_TRIED) ?: 0)
            val items = mutableListOf<Item>()
            var already = 0
            for (file in files) {
                val path = file.path
                val earlier = read[path]
                val unchanged = earlier != null && earlier.size == file.length() && earlier.modified == file.lastModified()
                val again = (earlier?.status?.canReadFully == true && path in full) ||
                    (retryLocked && earlier?.status == ReadStatus.LOCKED && earlier.tally.unlock != ReadTally.CERTIFICATE)
                if (unchanged && !again) {
                    already++
                    continue
                }
                val detected = FileTypes.detect(file)
                // Carrying on from where it stopped: only the pages still to read count in the total.
                val pages = if (unchanged && earlier?.status?.canReadFully == true) {
                    (earlier.tally.units - earlier.tally.unitsRead - earlier.tally.failedUnits).coerceAtLeast(0)
                } else {
                    pagesOf(detected.type, file)
                }
                items += Item(detected.type, pages, sourceOf(file), detected.mime, detected.wrongExtension, path)
            }
            // Fewest pages first; equal ones keep their order.
            val sorted = items.sortedBy { it.pages }
            writeAtomically(queueFile, sorted.joinToString("") { lines.seal(it.toLine().trimEnd('\n')) + "\n" })
            partsDir.mkdirs()
            saveState(
                JSONObject().put(PHASE, if (sorted.isEmpty()) DONE else READING)
                    .put(READS_AT, if (readsFile.exists()) readsFile.length() else 0L)
                    .put(FILES, sorted.size).put(FILES_DONE, 0)
                    .put(PAGES_TOTAL, sorted.sumOf { it.pages.toLong() }).put(PAGES_DONE, 0L)
                    .put(ALREADY, already).put(LOCKED_TRIED, passwordsVersion)
                    .put(STARTED, System.currentTimeMillis())
                    .put(FINISHED, if (sorted.isEmpty()) System.currentTimeMillis() else 0L)
            )
            return sorted.size
        }
    }

    /** A password PDF is counted with the saved passwords, so the bar's total includes its pages. */
    private fun pagesOf(type: DocType, file: File): Int =
        if (type == DocType.PDF) PdfReader.pageCount(file) { unlock?.passwords(file).orEmpty() } else 1

    // ---------------------------------------------------------------- running

    val isRunning: Boolean get() = running.get()

    /** Reads on a background thread. False when the job is already running. */
    fun startAsync(isStopped: () -> Boolean = { false }): Boolean {
        if (running.get()) return false
        thread(isDaemon = true, name = "read-job") { run(isStopped) }
        return true
    }

    /** Asks the reading to stop at the next page. The next [run] carries on from there. */
    fun pause() {
        pauseRequested = true
    }

    /**
     * For the watchdog: the run that stopped moving is given up (its workers write nothing
     * more) and a new one starts from the checkpoints. A document that never gets past the
     * same page is then stopped as too slow by the start count.
     */
    fun restart(isStopped: () -> Boolean = { false }) {
        generation.incrementAndGet()
        running.set(false)
        startAsync(isStopped)
    }

    /**
     * Reads the queued documents until all are finished, [isStopped] says stop, or [pause] is
     * called. Returns true when the round is done. Only one run at a time; a second call
     * returns false at once.
     */
    fun run(isStopped: () -> Boolean = { false }): Boolean {
        if (!running.compareAndSet(false, true)) return false
        val gen = generation.get()
        pauseRequested = false
        try {
            val state = synchronized(lock) { loadState() } ?: return true
            if (state.optString(PHASE) == DONE) return true
            val items = queue()
            val finished = finishedThisRound(state.optLong(READS_AT))
            val pending = items.filter { it.path !in finished }
            livePages.set(0)
            board?.start(Job.READING)
            board?.moved(Job.READING, items.size - pending.size, items.size)
            val next = AtomicInteger(0)
            val stop = { generation.get() != gen || pauseRequested || isStopped() }
            val threads = (1..workers.coerceIn(1, maxOf(1, pending.size))).map { n ->
                thread(isDaemon = true, name = "reader-$n") {
                    while (!stop()) {
                        val i = next.getAndIncrement()
                        if (i >= pending.size) break
                        try {
                            readOne(pending[i], gen, stop)
                        } catch (e: Throwable) {
                            // Never stops the other documents; this one is tried again next run.
                            board?.problem(Job.READING, JobBoard.describe(e))
                        }
                    }
                }
            }
            for (t in threads) {
                // A run the watchdog gave up is not waited for: its threads may never come back.
                while (t.isAlive && generation.get() == gen) t.join(JOIN_MS)
            }
            if (generation.get() != gen) return false
            synchronized(lock) {
                val now = loadState() ?: return true
                val done = finishedThisRound(now.optLong(READS_AT))
                if (!items.all { it.path in done }) {
                    board?.stopped(Job.READING)
                    return false
                }
                val current = recordsLocked().values.filter { it.status != ReadStatus.GONE }
                val toCheck = current.count { it.status.toCheck }
                now.put(PHASE, DONE).put(FINISHED, System.currentTimeMillis())
                saveState(now)
                board?.finish(Job.READING, resultA = current.count { it.status == ReadStatus.READ }, resultB = toCheck)
                return true
            }
        } finally {
            if (generation.get() == gen) running.set(false)
        }
    }

    /** Reads one document from its saved place. Writes its outcome when it finishes. */
    private fun readOne(item: Item, gen: Int, stop: () -> Boolean) {
        val path = item.path
        val file = File(path)
        val size = file.length()
        val modified = file.lastModified()
        val key = "$size:$modified"
        val readFully = path in readFullyPaths()
        // A document stopped part-way carries on from its next page, unless it changed since.
        val part = loadPart(path)?.takeIf { it.key == key }
        // "Read fully" on an unchanged book or slow document: carry on after the pages already read.
        val earlier = if (part == null && readFully) {
            synchronized(lock) { recordsLocked()[path] }?.takeIf { it.status.canReadFully && it.size == size && it.modified == modified }
        } else {
            null
        }
        val tally = when {
            part != null -> ReadTally.fromJson(part.tally)
            earlier != null -> ReadTally.fromJson(earlier.tally.toJson())
            else -> ReadTally()
        }
        val from = when {
            part != null -> part.unit
            earlier != null -> earlier.tally.unitsRead + earlier.tally.failedUnits
            else -> 0
        }
        val baseUnits = part?.baseUnits ?: (earlier?.let { it.tally.unitsRead + it.tally.failedUnits } ?: 0)
        tally.detected = item.mime
        tally.wrongExtension = item.wrongExtension

        // Counted before the file is opened, so a start that never comes back counts too.
        val starts = if (part != null && part.startUnit == from) part.starts + 1 else 1
        val tries = if (part != null && part.tryUnit == from) part.tries + 1 else 1
        savePart(path, Part(key, from, tally.toJson(), from, starts, from, tries, baseUnits))
        val allowed = starts <= MAX_STARTS

        // Pages of this document counted in the live total, so they can be taken off when it finishes.
        var counted = (from - baseUnits).coerceAtLeast(0).toLong()
        livePages.addAndGet(counted)
        var movedHere = false
        var tryUnit = from
        var triesNow = tries
        val keepText = onFinished != null && from == 0
        val collected = StringBuilder()
        val pageLimit = if (readFully) null else stuck
        busy(pageLimit)
        val control = object : ReadControl {
            // A page that stopped the app twice already is skipped, so the rest can be read.
            override fun beforeUnit(unit: Int): Boolean = unit != tryUnit || triesNow <= MAX_TRIES

            override fun shouldStop(): Boolean = stop()

            override fun afterUnit(nextUnit: Int, tally: ReadTally) {
                if (generation.get() != gen) return
                movedHere = true
                tryUnit = nextUnit
                triesNow = 1
                savePart(path, Part(key, nextUnit, tally.toJson(), from, starts, nextUnit, 1, baseUnits))
                counted++
                livePages.incrementAndGet()
                busy(pageLimit)
            }

            override val text: ((Int, String) -> Unit)? =
                if (onText == null && !keepText) null else { unit, t ->
                    if (generation.get() == gen) {
                        runCatching { onText?.invoke(path, key, unit, t) }
                        if (keepText) synchronized(collected) { if (collected.length < MAX_KEPT_TEXT) collected.append(t).append('\n') }
                    }
                }

            override val bookLimits: BookCheck.Limits? get() = if (readFully) null else books()

            override val unlock: PdfUnlock? get() = this@ReadJob.unlock

            override val stuck: StuckLimits? get() = pageLimit
        }
        val result = when {
            // Started here MAX_STARTS times without reading a page: stopped, the next one goes on.
            !allowed -> ReadResult.Finished(ReadStatus.TOO_SLOW)
            else -> reader.read(file, item.type, from, tally, control)
        }
        // The watchdog gave this run up meanwhile: the new run reads the document again.
        if (generation.get() != gen) return
        if (result is ReadResult.Paused) {
            // Stopped on request before a page was read: that start does not count against it.
            if (!movedHere) savePart(path, Part(key, from, tally.toJson(), from, starts - 1, from, tries - 1, baseUnits))
            return
        }
        val status = (result as ReadResult.Finished).status
        val record = ReadRecord(status, item.type, tally, size, modified, item.source, path)
        synchronized(lock) {
            appendLine(readsFile, lines.seal(toLine(record).trimEnd('\n')))
            recordsLocked()[path] = record
            partFile(path).delete()
            livePages.addAndGet(-counted)
            val state = loadState() ?: JSONObject()
            // Pages read in this round count as done; the rest (a book, locked, damaged, failed or
            // slow pages) come off the total now, so the bar reaches 100 % when nothing is left.
            val listed = item.pages.coerceAtLeast(0)
            val readNow = (tally.unitsRead - baseUnits).coerceIn(0, listed)
            state.put(FILES_DONE, state.optInt(FILES_DONE) + 1)
                .put(PAGES_DONE, state.optLong(PAGES_DONE) + readNow)
                .put(PAGES_TOTAL, (state.optLong(PAGES_TOTAL) - (listed - readNow)).coerceAtLeast(0))
            saveState(state)
            board?.moved(Job.READING, state.optInt(FILES_DONE), state.optInt(FILES))
        }
        // Never stops the reading: a failure here leaves the document unsorted, nothing more.
        runCatching { onFinished?.invoke(record, if (keepText) synchronized(collected) { collected.toString() } else null) }
    }

    /** Tells the watchdog how long one page may take, so a slow page is never cut off by a restart. */
    private fun busy(limit: StuckLimits?) {
        board?.busy(Job.READING, if (limit == null) NO_LIMIT_BUSY_MS else limit.pageMs * 2 + BUSY_SPARE_MS)
    }

    // ---------------------------------------------------------------- the owner's answers

    /**
     * "Read fully" for a PDF skipped as a book, stopped as too slow, or waiting for the answer
     * to "Read all N pages?": the next round reads it from where it stopped, with no book check
     * and no time limit.
     */
    fun readFully(path: String) {
        synchronized(answerLock) {
            dir.mkdirs()
            if (path !in readFullyPaths()) appendLine(readFullyFile, lines.seal(path))
        }
    }

    /** "Skip as not needed" for a long PDF waiting for the owner's answer. Nothing is deleted. */
    fun skipNotNeeded(path: String) {
        synchronized(answerLock) {
            dir.mkdirs()
            if (path !in notNeededPaths()) appendLine(notNeededFile, lines.seal(path))
        }
    }

    private fun readFullyPaths(): Set<String> =
        if (readFullyFile.exists()) readFullyFile.readLines().mapNotNull { lines.open(it) }.filter { it.isNotEmpty() }.toSet() else emptySet()

    private fun notNeededPaths(): Set<String> =
        if (notNeededFile.exists()) notNeededFile.readLines().mapNotNull { lines.open(it) }.filter { it.isNotEmpty() }.toSet() else emptySet()

    // ---------------------------------------------------------------- results

    fun progress(): Progress? {
        val state = synchronized(lock) { loadState() } ?: return null
        val total = state.optLong(PAGES_TOTAL)
        return Progress(
            state.optString(PHASE), state.optInt(FILES), state.optInt(FILES_DONE), total,
            (state.optLong(PAGES_DONE) + livePages.get().coerceAtLeast(0)).coerceAtMost(total),
            state.optInt(ALREADY), records().values.count { it.status.toCheck }, running.get(), state.optLong(FINISHED)
        )
    }

    /** The latest reading outcome for every path read so far. Paths are for the screen only. */
    fun records(): Map<String, ReadRecord> = synchronized(lock) {
        val skipped = notNeededPaths()
        val out = LinkedHashMap<String, ReadRecord>()
        for ((path, r) in recordsLocked()) {
            // The owner's "Skip as not needed" answers are kept apart, so the reading never writes over them.
            out[path] = if (r.status == ReadStatus.ASK_LONG && path in skipped) {
                ReadRecord(ReadStatus.NOT_NEEDED, r.type, r.tally, r.size, r.modified, r.source, r.path)
            } else {
                r
            }
        }
        out
    }

    /** Pages, sheets or slides read against their total, per file type. Counts only. */
    fun summary(): Map<DocType, TypeSummary> {
        val out = sortedMapOf<DocType, TypeSummary>()
        for (record in records().values) {
            if (record.status == ReadStatus.GONE) continue
            out.getOrPut(record.type) { TypeSummary(record.type) }.add(record)
        }
        return out
    }

    /** How many files ended with each status. Counts only. */
    fun statusCounts(): Map<ReadStatus, Int> {
        val out = sortedMapOf<ReadStatus, Int>()
        for (record in records().values) out[record.status] = (out[record.status] ?: 0) + 1
        return out
    }

    /** Documents that could not be read in full. Their paths are for the screen only. */
    fun filesToCheck(): List<ReadRecord> = records().values.filter { it.status.toCheck }

    // ---------------------------------------------------------------- files

    private fun recordsLocked(): LinkedHashMap<String, ReadRecord> {
        cache?.let { return it }
        val out = LinkedHashMap<String, ReadRecord>()
        out.putAll(readRecords(readsFile, lines))
        cache = out
        return out
    }

    /** Paths whose outcome was written since this round began. */
    private fun finishedThisRound(readsAt: Long): Set<String> {
        if (!readsFile.exists() || readsFile.length() <= readsAt) return emptySet()
        val out = HashSet<String>()
        java.io.RandomAccessFile(readsFile, "r").use { raf ->
            raf.seek(readsAt)
            val bytes = ByteArray((raf.length() - readsAt).toInt())
            raf.readFully(bytes)
            for (line in String(bytes, Charsets.UTF_8).lineSequence()) lines.open(line)?.let(::parseLine)?.let { out += it.path }
        }
        return out
    }

    private fun queue(): List<Item> =
        if (queueFile.exists()) queueFile.readLines().filter { it.isNotEmpty() }.mapNotNull { lines.open(it)?.let(Item::parse) } else emptyList()

    private fun loadState(): JSONObject? = try {
        if (stateFile.exists()) JSONObject(stateFile.readText()) else null
    } catch (e: Exception) {
        null
    }

    private fun saveState(state: JSONObject) = writeAtomically(stateFile, state.toString())

    private fun partFile(path: String): File {
        val digest = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
        return File(partsDir, digest.take(16).joinToString("") { "%02x".format(it) } + ".json")
    }

    private fun loadPart(path: String): Part? = try {
        partFile(path).takeIf { it.isFile }?.readText()?.let { Part.parse(it) }
    } catch (e: Exception) {
        null
    }

    private fun savePart(path: String, part: Part) {
        runCatching { writeAtomically(partFile(path), part.toJson().toString()) }
    }

    /**
     * Adds one line. A line cut off by a crash is ended first, so it spoils only itself and not
     * the record written after it (phone review A12).
     */
    private fun appendLine(file: File, line: String) {
        file.parentFile?.mkdirs()
        val endsOpen = file.isFile && file.length() > 0 && java.io.RandomAccessFile(file, "r").use { raf ->
            raf.seek(raf.length() - 1)
            raf.read() != '\n'.code
        }
        FileOutputStream(file, true).use { out ->
            out.write(((if (endsOpen) "\n" else "") + line + "\n").toByteArray(Charsets.UTF_8))
        }
    }

    private fun writeAtomically(target: File, text: String) {
        target.parentFile?.mkdirs()
        val temp = File(target.path + "." + Thread.currentThread().id + ".tmp")
        temp.writeText(text)
        if (!target.replaceFrom(temp)) {
            temp.copyTo(target, overwrite = true)
            temp.delete()
        }
    }

    companion object {
        const val READING = "reading"
        const val DONE = "done"
        private const val PHASE = "phase"
        private const val READS_AT = "readsAt"
        private const val FILES = "files"
        private const val FILES_DONE = "filesDone"
        private const val PAGES_TOTAL = "pagesTotal"
        private const val PAGES_DONE = "pagesDone"
        private const val ALREADY = "alreadyRead"
        private const val LOCKED_TRIED = "lockedTried"
        private const val STARTED = "startedAt"
        private const val FINISHED = "finishedAt"

        /** A document may be started this many times at the same page without reading one; then it is stopped as too slow. */
        const val MAX_STARTS = 3
        /** A page may stop the app this many times; then it is skipped. */
        const val MAX_TRIES = 2
        /** Spec section 3: a PDF over 10 pages is checked after its first 4; one over 100 that passes asks first. */
        val DEFAULT_BOOKS = BookCheck.Limits(minPages = 10, samplePages = 4)
        /** Text kept in memory for [onFinished], per document. */
        private const val MAX_KEPT_TEXT = 2_000_000
        private const val JOIN_MS = 200L
        private const val BUSY_SPARE_MS = 30_000L
        private const val NO_LIMIT_BUSY_MS = 10 * 60_000L

        /** One outcome as a line of reads.jsonl. Counts and the path only. */
        fun toLine(record: ReadRecord): String = JSONObject()
            .put("status", record.status.name).put("type", record.type.name).put("tally", record.tally.toJson())
            .put("size", record.size).put("modified", record.modified).put("source", record.source).put("path", record.path)
            .toString() + "\n"

        /** Null for a line cut off by a crash, or written by a newer build with names this one does not know. */
        fun parseLine(line: String): ReadRecord? {
            if (line.isBlank()) return null
            return runCatching {
                val o = JSONObject(line)
                ReadRecord(
                    ReadStatus.valueOf(o.getString("status")), DocType.valueOf(o.getString("type")),
                    ReadTally.fromJson(o.getJSONObject("tally")), o.optLong("size", -1L), o.optLong("modified", -1L),
                    o.optString("source"), o.getString("path")
                )
            }.getOrNull()
        }

        /** Every outcome in [file] (reads.jsonl), the last line per path winning. Lines that do not open are skipped. */
        fun readRecords(file: File, lines: LineSeal): LinkedHashMap<String, ReadRecord> {
            val out = LinkedHashMap<String, ReadRecord>()
            if (file.exists()) file.forEachLine { line -> lines.open(line)?.let(::parseLine)?.let { out[it.path] = it } }
            return out
        }

        /** The app's own reading job, in the app data folder. */
        fun forApp(context: AppContext, reader: DocumentReader, board: JobBoard, unlock: PdfUnlock? = null): ReadJob =
            ReadJob(File(context.dataDir, "jobs/reading"), reader, board, unlock)
    }
}
