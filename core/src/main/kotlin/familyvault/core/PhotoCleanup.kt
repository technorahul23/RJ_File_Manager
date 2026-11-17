package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * Clean-up suggestions for photos (Prompt 8, docs/SPEC.md section 11), in the style of Google
 * "Files": blurry photos, screenshots, and pictures forwarded on WhatsApp that have a
 * look-alike elsewhere. New on the PC.
 *
 * - **Blurry:** the variance of the Laplacian (how much the brightness changes from one pixel
 *   to its neighbours) of the photo made 800 px on its long side, in grey. A sharp photo has
 *   strong edges, so a high value; a blurred one a low value. Below the owner's limit
 *   ([PhotoSettings.blurLimit]) the photo is suggested. A plain picture (a clear sky, a white
 *   wall) is low too, so these are suggestions only and never ticked beforehand.
 * - **Screenshots:** a name that starts with "Screenshot" / "Screen Shot", or a picture in a
 *   folder called "Screenshots". Never ticked beforehand.
 * - **Forwarded WhatsApp pictures:** a name like `IMG-20250314-WA0007.jpg` with a look-alike
 *   picture (at least the duplicate finder's picture limit) somewhere else in the chosen folders
 *   or among the sorted files. Ticked beforehand, because the look-alike stays: it is noted as
 *   the "twin", so after 30 days in the Holding area the file may go to the Recycle Bin, but only
 *   while that look-alike is still there unchanged.
 *
 * Only lists. Removal is [HeldRemoval]: a summary and a one-time token first, the Holding area,
 * one-click undo. A photo in a protected folder is never removed.
 */
class PhotoCleanup(
    private val dataDir: File,
    box: (String) -> SecretBox,
    private val folders: SortSettings,
    holding: HoldingArea,
    private val holdingRootFor: (File) -> File? = { HoldingArea.driveHolding(it) },
    /** The duplicate finder's picture limit, for "a look-alike elsewhere". */
    private val imageLimit: () -> Int = { DuplicateSettings.DEFAULT_IMAGE },
    busy: () -> String? = { null },
    private val now: () -> Long = System::currentTimeMillis
) {
    enum class Kind { BLURRY, SCREENSHOT, WHATSAPP }

    class Item(
        val path: String, val kind: Kind, val size: Long, val modified: Long,
        /** Blurry: the sharpness measured; WhatsApp: how alike the look-alike is (percent). */
        val score: Int,
        /** WhatsApp: the look-alike that stays. */
        val twin: String? = null
    ) {
        fun toJson(): JSONObject = JSONObject().put("path", path).put("kind", kind.name).put("size", size).put("modified", modified)
            .put("score", score).put("twin", twin.orEmpty())

        companion object {
            fun fromJson(o: JSONObject): Item? {
                val kind = runCatching { Kind.valueOf(o.optString("kind")) }.getOrNull() ?: return null
                val path = o.optString("path").ifEmpty { return null }
                return Item(path, kind, o.optLong("size"), o.optLong("modified"), o.optInt("score"), o.optString("twin").ifEmpty { null })
            }
        }
    }

    /** [gone]: items moved to the Holding area by a removal, so Undo can list them again. */
    class State(val items: List<Item>, val pictures: Int, val finishedAt: Long, val removed: Int, val removedBytes: Long, val gone: List<Item> = emptyList())

    val settings = PhotoSettings(SealedJson(File(dataDir, "secrets/photo-settings.bin"), box(PhotoSettings.KEY_ALIAS)))
    private val store = SealedJson(File(dataDir, "photos/found.bin"), box(FOUND_ALIAS))
    private val stateLock = Any()
    private val removal = HeldRemoval(
        File(dataDir, "photos/removals.log"), box(JOURNAL_ALIAS), holding, REASON, holdingRootFor,
        isProtected = { folders.isProtected(it) }, busy = busy, now = now
    )

    fun state(): State? = synchronized(stateLock) {
        val o = store.load() ?: return null
        fun list(key: String): List<Item> = (o.optJSONArray(key) ?: JSONArray()).let { a -> (0 until a.length()).mapNotNull { Item.fromJson(a.getJSONObject(it)) } }
        State(list("items"), o.optInt("pictures"), o.optLong("finishedAt"), o.optInt("removed"), o.optLong("removedBytes"), list("gone"))
    }

    private fun save(s: State): Boolean = synchronized(stateLock) {
        store.save(
            JSONObject().put("items", JSONArray(s.items.map { it.toJson() })).put("pictures", s.pictures).put("finishedAt", s.finishedAt)
                .put("removed", s.removed).put("removedBytes", s.removedBytes).put("gone", JSONArray(s.gone.map { it.toJson() }))
        )
    }

    // ---------------------------------------------------------------- the list

    /** [ticked]: suggested for removal: only a forwarded WhatsApp picture whose look-alike stays, never a protected one. */
    class Row(val item: Item, val protected: Boolean, val ticked: Boolean)

    fun rows(): List<Row> = state()?.items.orEmpty().map { item ->
        val protected = folders.isProtected(File(item.path))
        Row(item, protected, !protected && item.kind == Kind.WHATSAPP && item.twin != null)
    }

    class Counts(val byKind: Map<Kind, Int>, val bytes: Long, val ticked: Int, val tickedBytes: Long, val pictures: Int, val finishedAt: Long, val removed: Int, val removedBytes: Long)

    fun counts(rows: List<Row> = rows()): Counts {
        val s = state()
        return Counts(
            Kind.entries.associateWith { k -> rows.count { it.item.kind == k } }, rows.sumOf { it.item.size },
            rows.count { it.ticked }, rows.filter { it.ticked }.sumOf { it.item.size },
            s?.pictures ?: 0, s?.finishedAt ?: 0L, s?.removed ?: 0, s?.removedBytes ?: 0L
        )
    }

    // ---------------------------------------------------------------- finding

    enum class Phase { IDLE, LISTING, LOOKING, DONE, STOPPED, FAILED }

    private val finding = AtomicBoolean(false)
    private val working = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    @Volatile var phase = Phase.IDLE
        private set
    @Volatile var done = 0
        private set
    @Volatile var total = 0
        private set
    @Volatile var problem = ""
        private set
    val isFinding: Boolean get() = finding.get()
    val isRemoving: Boolean get() = working.get()

    fun start(): String {
        if (folders.scanFolders.isEmpty()) return NO_FOLDER
        if (working.get()) return REMOVING
        if (!finding.compareAndSet(false, true)) return FINDING
        stopRequested = false
        problem = ""
        phase = Phase.LISTING
        thread(isDaemon = true, name = "photo-cleanup") {
            try {
                phase = run()
            } finally {
                finding.set(false)
            }
        }
        return ""
    }

    fun stop() {
        stopRequested = true
    }

    /** The search in this thread, for tests and Diagnostics. */
    fun find(): Phase {
        if (folders.scanFolders.isEmpty()) return Phase.IDLE
        if (working.get() || !finding.compareAndSet(false, true)) return phase
        stopRequested = false
        problem = ""
        try {
            phase = run()
            return phase
        } finally {
            finding.set(false)
        }
    }

    private fun run(): Phase = try {
        search()
    } catch (e: Throwable) {
        problem = SafeText.of(e)
        Phase.FAILED
    }

    /** One picture, and what was worked out about it. */
    private class Pic(val file: File, val size: Long, val modified: Long, val inScan: Boolean) {
        @Volatile var sharpness = -1
        @Volatile var print: PhotoHash.Print? = null
        @Volatile var pixels = 0L
    }

    private fun search(): Phase {
        phase = Phase.LISTING
        done = 0
        total = 0
        val scanRoots = FolderWalk.roots(folders.scanFolders)
        val destRoots = FolderWalk.roots(listOfNotNull(folders.destination))
        val skipScan = FolderWalk.skipSet(dataDir, scanRoots + destRoots, holdingRootFor, destRoots)
        val skipDest = FolderWalk.skipSet(dataDir, scanRoots + destRoots, holdingRootFor)
        val pics = linkedMapOf<String, Pic>()
        FolderWalk.files(scanRoots, skipScan, { stopRequested }) { c ->
            if (isPicture(c.file.name)) pics[c.file.path] = Pic(c.file, c.size, c.modified, true)
        }
        val forwarded = pics.values.filter { isWhatsApp(it.file.name) }
        // The sorted files are looked at only to find look-alikes of forwarded pictures.
        if (forwarded.isNotEmpty()) FolderWalk.files(destRoots, skipDest, { stopRequested }) { c ->
            if (isPicture(c.file.name) && c.file.path !in pics) pics[c.file.path] = Pic(c.file, c.size, c.modified, false)
        }
        if (stopRequested) return Phase.STOPPED

        phase = Phase.LOOKING
        val all = pics.values.toList()
        total = all.size
        val count = AtomicInteger(0)
        val pool = Executors.newFixedThreadPool((Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, MAX_THREADS)) { r ->
            Thread(r, "photo-cleanup-work").apply { isDaemon = true }
        }
        try {
            for (p in all) pool.execute {
                if (!stopRequested) runCatching { look(p, forwarded.isNotEmpty()) }
                done = count.incrementAndGet()
            }
            pool.shutdown()
            while (!pool.awaitTermination(WAIT_MS, TimeUnit.MILLISECONDS)) Unit
        } finally {
            pool.shutdownNow()
        }
        if (stopRequested) return Phase.STOPPED

        val limit = settings.blurLimit
        val same = imageLimit()
        val items = mutableListOf<Item>()
        val listed = hashSetOf<String>()
        // WhatsApp first: a forwarded picture with a look-alike that stays.
        for (p in forwarded) {
            val print = p.print ?: continue
            val alike = all.filter { o -> o !== p && o.print != null && PhotoHash.percent(print, o.print!!).let { it >= same } && aspectClose(print, o.print!!) }
            if (alike.isEmpty()) continue
            // The copy that stays: not a forwarded one if there is one, then the most pixels, then the largest file.
            val keep = alike.sortedWith(compareBy<Pic> { isWhatsApp(it.file.name) }.thenByDescending { it.pixels }.thenByDescending { it.size }).first()
            // Among forwarded copies of each other only, the best one stays and is not listed.
            if (isWhatsApp(keep.file.name) && better(p, keep)) continue
            items += Item(p.file.path, Kind.WHATSAPP, p.size, p.modified, PhotoHash.percent(print, keep.print!!), keep.file.path)
            listed += p.file.path
        }
        for (p in all) {
            if (!p.inScan || p.file.path in listed) continue
            if (isScreenshot(p.file)) {
                items += Item(p.file.path, Kind.SCREENSHOT, p.size, p.modified, 0)
            } else if (p.sharpness in 0 until limit) {
                items += Item(p.file.path, Kind.BLURRY, p.size, p.modified, p.sharpness)
            }
        }
        val before = state() ?: return Phase.FAILED.also { problem = "STORE_UNREADABLE" }
        val sorted = items.sortedWith(compareBy<Item> { it.kind.ordinal }.thenBy { it.path.lowercase(Locale.ROOT) })
        if (!save(State(sorted, all.count { it.inScan }, now(), before.removed, before.removedBytes, before.gone))) return Phase.FAILED.also { problem = "NOT_SAVED" }
        return Phase.DONE
    }

    /** [a] is the better of two forwarded copies (more pixels, then larger, then by name). */
    private fun better(a: Pic, b: Pic): Boolean =
        compareValuesBy(a, b, { it.pixels }, { it.size }, { it.file.path }) > 0

    private fun aspectClose(a: PhotoHash.Print, b: PhotoHash.Print): Boolean =
        kotlin.math.abs(a.aspect - b.aspect) <= 0.03f * maxOf(a.aspect, b.aspect)

    /** Decodes [p] once at about 800 px: its sharpness, and its fingerprints when they are needed. */
    private fun look(p: Pic, needPrints: Boolean) {
        val facts = Pictures.facts(p.file) ?: return
        p.pixels = facts.width.toLong() * facts.height
        var sample = 1
        while (maxOf(facts.width, facts.height) / (sample * 2) >= SHARP_SIDE) sample *= 2
        val decoded = Pictures.decode(p.file, sample) ?: return
        val upright = Pictures.rotate(decoded, facts.rotation)
        if (needPrints) p.print = PhotoHash.Print(PhotoHash.dHash(upright), PhotoHash.pHash(upright), upright.width.toFloat() / upright.height)
        // Small pictures (icons, stickers) are not judged for sharpness; nor are screenshots.
        if (p.inScan && minOf(facts.width, facts.height) >= MIN_SIDE && !isScreenshot(p.file)) {
            p.sharpness = sharpness(Pictures.fit(upright, SHARP_SIDE))
        }
    }

    // ---------------------------------------------------------------- removing

    fun prepare(paths: List<String>): HeldRemoval.Summary {
        val byPath = state()?.items.orEmpty().associateBy { it.path }
        val missing = paths.filter { it !in byPath }.map { HeldRemoval.Refusal(it, HeldRemoval.NOT_LISTED) }
        val targets = paths.mapNotNull { byPath[it] }.map { HeldRemoval.Target(it.path, it.size, it.modified, it.twin) }
        return removal.prepare(targets, missing)
    }

    fun remove(token: String): HeldRemoval.Removed {
        if (finding.get()) return HeldRemoval.Removed(FINDING)
        if (!working.compareAndSet(false, true)) return HeldRemoval.Removed(REMOVING)
        try {
            val state = state() ?: return HeldRemoval.Removed(HeldRemoval.NOT_SAVED)
            val r = removal.remove(token)
            if (r.files > 0) {
                val moved = state.items.filter { it.path in r.moved }
                save(
                    State(
                        state.items.filter { it.path !in r.moved }, state.pictures, state.finishedAt, state.removed + r.files, state.removedBytes + r.bytes,
                        state.gone.filter { it.path !in r.moved } + moved
                    )
                )
            }
            return r
        } finally {
            working.set(false)
        }
    }

    fun lastRemoval(): HeldRemoval.Run? = removal.lastRun()

    /** Puts the last removal back. The photos come back into the list. */
    fun undoLast(): HeldRemoval.Undone {
        if (finding.get()) return HeldRemoval.Undone(FINDING)
        if (!working.compareAndSet(false, true)) return HeldRemoval.Undone(REMOVING)
        try {
            val u = removal.undoLast()
            val state = state()
            if (state != null && u.files > 0) {
                val back = state.gone.filter { it.path in u.back }
                val bytes = back.sumOf { it.size }
                save(
                    State(
                        (state.items.filter { it.path !in u.back } + back).sortedWith(compareBy<Item> { it.kind.ordinal }.thenBy { it.path.lowercase(Locale.ROOT) }),
                        state.pictures, state.finishedAt, (state.removed - u.files).coerceAtLeast(0), (state.removedBytes - bytes).coerceAtLeast(0),
                        state.gone.filter { it.path !in u.back }
                    )
                )
            }
            return u
        } finally {
            working.set(false)
        }
    }

    companion object {
        const val FOUND_ALIAS = "fv_photo_found"
        const val JOURNAL_ALIAS = "fv_photo_removals"
        const val REASON = "photo"
        const val NO_FOLDER = "NO_FOLDER"
        const val FINDING = "FINDING_PHOTOS"
        const val REMOVING = "REMOVING"
        private const val MAX_THREADS = 4
        private const val WAIT_MS = 250L
        /** Sharpness is measured with the photo at this size on its long side, so every photo is judged alike. */
        const val SHARP_SIDE = 800
        /** Pictures smaller than this on their short side are not judged for sharpness. */
        const val MIN_SIDE = 400

        private val PICTURE = setOf("jpg", "jpeg", "png", "webp", "bmp", "tif", "tiff")
        private val SCREENSHOT_NAME = Regex("(?i)^screen[ _-]?shot")
        private val WHATSAPP_NAME = Regex("(?i)^IMG-\\d{8}-WA\\d+")

        fun isPicture(name: String): Boolean = !name.startsWith(".") && name.substringAfterLast('.', "").lowercase(Locale.ROOT) in PICTURE

        fun isScreenshot(file: File): Boolean =
            SCREENSHOT_NAME.containsMatchIn(file.name) || file.parentFile?.name.equals("Screenshots", ignoreCase = true)

        fun isWhatsApp(name: String): Boolean = WHATSAPP_NAME.containsMatchIn(name)

        /**
         * The variance of the Laplacian of [image] in grey: for each inner pixel, four times its
         * brightness minus its four neighbours'; then how far those values spread. Rounded.
         */
        fun sharpness(image: BufferedImage): Int {
            val w = image.width
            val h = image.height
            if (w < 3 || h < 3) return 0
            val rgb = image.getRGB(0, 0, w, h, null, 0, w)
            val grey = DoubleArray(w * h) { i ->
                val p = rgb[i]
                ((p shr 16) and 0xFF) * 0.299 + ((p shr 8) and 0xFF) * 0.587 + (p and 0xFF) * 0.114
            }
            var sum = 0.0
            var squares = 0.0
            var n = 0
            for (y in 1 until h - 1) {
                for (x in 1 until w - 1) {
                    val i = y * w + x
                    val lap = 4 * grey[i] - grey[i - 1] - grey[i + 1] - grey[i - w] - grey[i + w]
                    sum += lap
                    squares += lap * lap
                    n++
                }
            }
            val mean = sum / n
            return Math.round(squares / n - mean * mean).toInt().coerceAtLeast(0)
        }
    }
}

/** The owner's limit for "blurry" (Prompt 8). Sealed like the other settings. */
class PhotoSettings(private val store: SealedJson) {
    /** A photo whose sharpness is below this is suggested as blurry. */
    val blurLimit: Int get() = (store.load()?.optInt(BLUR, DEFAULT_BLUR) ?: DEFAULT_BLUR).coerceIn(MIN_BLUR, MAX_BLUR)

    fun setBlurLimit(limit: Int): Boolean = synchronized(this) {
        if (limit !in MIN_BLUR..MAX_BLUR) return false
        val state = store.load() ?: return false
        store.save(state.put(BLUR, limit))
    }

    companion object {
        const val KEY_ALIAS = "fv_photo_settings"
        const val DEFAULT_BLUR = 60
        const val MIN_BLUR = 10
        const val MAX_BLUR = 300
        private const val BLUR = "blurLimit"
    }
}
