package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Sorting into folders on the PC (Prompt 4, docs/SPEC.md sections 4 and 5). New on the PC; it
 * drives the code copied from the Android app and adds what the phone did not have:
 *
 * - **Plan, then apply.** "Find and sort my files" finds, reads and classifies ([Classifier],
 *   rules first). That gives a plan ([plan]): each file, where it would go, why. Nothing is
 *   copied or moved until the owner presses Apply ([apply]).
 * - **Copy or Move.** Apply copies each file into its folder and checks the copy's SHA-256
 *   ([SaveJob]). In Move mode the original then goes to the Holding area ([HoldingArea]),
 *   after the copy and the original are checked once more. Never a delete.
 * - **Undo.** Every Apply is one journal entry; [undoLast] puts the originals back and takes
 *   that run's copies out (into the Holding area, never deleted).
 * - **Learning.** A correction in Review can be kept as the owner's rule ([correct]).
 * - **AI and groups (Prompt 6).** After reading, the optional local AI step ([askAi]) reads the
 *   documents the rules left waiting; then the documents that fit no head are grouped
 *   ([grouping]) and planned for `Other/<group name>`.
 *
 * A file is in the plan as "ready" only when the classifier filed it, which needs a member
 * match; everything else is listed to check and is never copied by Apply.
 *
 * Paths, names and document data are kept in sealed stores and returned for the screen only.
 * Counts ([counts]) are the only thing a report gets.
 *
 * No encrypted heads (owner, 16 Nov 2026): every sorted copy is a normal file that opens in
 * any program. The "Encrypted" switch of the copied code is not offered and never used.
 */
class SortService(
    private val dataDir: File,
    private val ring: KeyRing,
    fileBox: DpapiBox,
    /** Made on first use: loading the text recognition is slow. */
    makeReader: () -> DocumentReader,
    private val holdingRootFor: (File) -> File? = { HoldingArea.driveHolding(it) },
    /** The owner's local model server (Prompt 6). Tests pass a stand-in. */
    private val makeAsker: (LoopbackAddress, String) -> AiAsker = { address, model -> LocalModel(address, model) },
    /** The owner's embedding model (Prompt 6). Tests pass a stand-in. */
    makeEmbedder: (File) -> TextEmbedder = { OnnxEmbedder.open(it) }
) : Closeable {

    private fun box(alias: String) = RecoverableBox(alias, ring)
    private fun secret(name: String) = File(dataDir, "secrets/$name")

    // The same files as each class's own forApp(), so later prompts find the same data.
    val members = Members(SealedJson(secret("members.bin"), box(Members.KEY_ALIAS)))
    val ownerRules = OwnerRules(SealedJson(secret("owner-rules.bin"), box(OwnerRules.KEY_ALIAS)))
    val lists = VaultLists(SealedJson(secret("vault-lists.bin"), box(VaultLists.KEY_ALIAS)))
    val settings = SortSettings(SealedJson(secret("sort-settings.bin"), box(SortSettings.KEY_ALIAS)))
    private val results = ClassResults(SealedLog(secret("class-results.log"), box(ClassResults.KEY_ALIAS)))
    private val texts = DocTexts(File(dataDir, "secrets/texts"), box(DocTexts.KEY_ALIAS))
    private val groups = GroupStore(SealedJson(secret("groups.bin"), box(GroupStore.KEY_ALIAS)))
    private val journal = SealedLog(secret("sort-journal.log"), box(JOURNAL_ALIAS), sync = true)
    val holding = HoldingArea(SealedLog(File(dataDir, "holding-index/holding.log"), box(HoldingArea.KEY_ALIAS), sync = true), holdingRootFor)
    val board = JobBoard(File(dataDir, "jobs/board.json"))
    val classifier = Classifier(members, ownerRules, lists)

    /** The optional AI step and the grouping settings (Prompt 6). */
    val ai = AiSettings(SealedJson(secret("ai-settings.bin"), box(AiSettings.KEY_ALIAS)))
    private val aiFailures = AiFailures(SealedJson(secret("ai-failures.bin"), box(AiFailures.KEY_ALIAS)))
    private val features = GroupFeatures(SealedLog(secret("group-features.log"), box(GroupFeatures.KEY_ALIAS)))

    /** Grouping the documents that fit no head (Prompt 6). */
    val grouping = GroupWork(groups, features, ai, { latestResults().values.toList() }, { path, key -> texts.get(path, key) }, board, makeEmbedder)

    private val duplicatesLazy = lazy {
        DuplicateService(
            dataDir, ::box, settings, holding, holdingRootFor, board,
            reads = { readRecords() },
            textOf = { file, type -> DuplicateService.readText(readerLazy.value, file, type) },
            busy = { if (isApplying) RUNNING else null }
        )
    }

    /** The duplicate finder (Prompt 5). It shares this service's folders and Holding area. */
    val duplicates: DuplicateService get() = duplicatesLazy.value

    /** Why the extra tools may not move files right now: Apply or a duplicate removal is running. */
    private fun movingFiles(): String? = when {
        isApplying -> RUNNING
        duplicatesLazy.isInitialized() && duplicates.isRemoving -> DuplicateService.REMOVING
        else -> null
    }

    /** The junk finder (Prompt 8). It shares this service's folders and Holding area. */
    val junk: JunkFinder by lazy { JunkFinder(dataDir, ::box, settings, holding, holdingRootFor, busy = ::movingFiles) }

    /**
     * "Make searchable copy" (Prompt 8): new copies of scanned PDFs with a text layer, in a folder
     * the owner picks (never the app's data or a Holding folder). The originals are only read.
     */
    val searchable: SearchableCopies by lazy {
        SearchableCopies(
            dataDir, ::box, settings, { readRecords() },
            words = { image, language -> readerLazy.value.ocr.words(image, language) },
            forbidden = { f -> SaveJob.isInside(f, dataDir) || holdingRootFor(f)?.let { SaveJob.isInside(f, it) } == true }
        )
    }

    /** The disk map (Prompt 8): space by folder and kind of file in the folders to scan. In memory only. */
    val diskMap: DiskMap by lazy { DiskMap(dataDir, settings, holdingRootFor) }

    /** Photo clean-up suggestions (Prompt 8): blurry, screenshots, forwarded WhatsApp pictures. */
    val photos: PhotoCleanup by lazy {
        PhotoCleanup(dataDir, ::box, settings, holding, holdingRootFor, imageLimit = { duplicates.settings.imageLimit }, busy = ::movingFiles)
    }

    private val searchLazy = lazy {
        SearchIndex(File(dataDir, "search/index.db"), SealedJson(secret("search-secret.bin"), box(SearchIndex.KEY_ALIAS)))
    }

    /** The encrypted search index (Prompt 7). Brought up to date by [refreshSearch]. */
    val search: SearchIndex get() = searchLazy.value

    private val readDir = File(dataDir, "jobs/reading")
    private val readerLazy = lazy(makeReader)
    // Password PDFs (Prompt 9): saved passwords are tried, and an unlocked copy is kept sealed until sorted.
    /** Prompt 9: the reading job's lists hold file paths, so each line is sealed. */
    private val readLines = LineSeal.Sealed(box(LineSeal.READ_LISTS_ALIAS))
    private val readJobLazy = lazy {
        ReadJob(readDir, readerLazy.value, board, unlock = StoredUnlock(pdfPasswords, copies), lines = readLines, onFinished = ::onRead)
    }
    private val watchdog = Watchdog(board)

    /** Unlocked copies of password PDFs, sealed until a copy is made from them (T5). */
    private val copies = UnlockedCopies(
        File(dataDir, "unlocked"), box(UnlockedCopies.KEY_ALIAS),
        // Prompt 9: the index holds each original's path, so its lines are sealed too.
        LineSeal.Sealed(box(UnlockedCopies.KEY_ALIAS))
    )

    /** Saved PDF passwords, sealed; tried first on later files from the same sender (T5). */
    val pdfPasswords = PdfPasswords(secret("pdf-passwords.bin"), box(PdfPasswords.KEY_ALIAS))

    private val job = SaveJob(
        // Before a destination is chosen there is no folder to save into; no copy is inside this one.
        vaultRoot = { settings.destination?.let { File(it) } ?: File(dataDir, "no-destination") },
        results = results,
        reads = { readRecords() },
        copies = copies,
        saved = SavedFiles(SealedLog(secret("vault-saved.log"), box(SavedFiles.KEY_ALIAS), sync = true)),
        ring = ring,
        fileBox = fileBox,
        groups = { groups.load() },
        // Owner, 17 Nov 2026: a password PDF's sorted copy is saved unlocked unless "keep locked" is on.
        saveUnlocked = { !settings.keepPdfsLocked },
        // Owner, 16 Nov 2026: sorted copies are never encrypted.
        encrypted = { false }
    )

    /**
     * Review › Check these › a password PDF (Prompt 9): the owner's password for [path]. It is
     * checked on the file, kept in the sealed password list (tried first on later files from the
     * same sender), the unlocked copy is made, and the file is read again. Null when it worked,
     * or a short code. The password is never logged or shown.
     */
    fun addPdfPassword(path: String, password: String, readAgain: Boolean = true): String? {
        val file = File(path)
        val record = readRecords()[path]
        if (record == null || record.status != ReadStatus.LOCKED || !file.isFile || !isInChosenFolders(path)) return NOT_LOCKED
        if (password.isEmpty() || password.length > 256) return WRONG_PASSWORD
        // Review L7: an unreadable list is never set aside to start a new one here; the owner is told.
        if (pdfPasswords.isUnreadable()) return PASSWORDS_UNREADABLE
        if (!PdfPasswords.check(file, password)) return WRONG_PASSWORD
        if (!pdfPasswords.add(PdfPasswords.issuerGuess(file.name), password, file)) return NOT_SAVED
        runCatching {
            org.apache.pdfbox.Loader.loadPDF(file, password, PdfScratch.memory().streamCache).use { doc ->
                if (copies.copyOf(file) == null) copies.save(file, doc)
            }
        }
        // Read again: the reading job retries locked files when the password list has changed. A run
        // already going (or other work) is fine: the next run reads it.
        if (readAgain) start()
        return null
    }

    /**
     * The recovery passphrase, "Unlock with recovery passphrase" and the backup file (Prompt 9,
     * rule 4). Every store above uses a key from [ring], so the passphrase opens them all.
     */
    val recovery: RecoveryService by lazy {
        RecoveryService(dataDir, ring, Recovery(ring, members, ownerRules, results, pdfPasswords, copies, job))
    }

    /** True while a rule change may also move files that are planned but not copied yet. */
    @Volatile private var plannedToo = true

    private val changes = VaultChanges(members, ownerRules, lists, results, classifier, job, groups) {
        invalidate()
        reclassify(plannedToo)
    }

    // ---------------------------------------------------------------- results, kept in memory

    private val lock = Any()
    private var latest: LinkedHashMap<String, Classifier.Result>? = null

    private fun latestResults(): LinkedHashMap<String, Classifier.Result> = synchronized(lock) {
        latest ?: LinkedHashMap(results.latest().first).also { latest = it }
    }

    private fun invalidate() = synchronized(lock) { latest = null }

    /** Writes [r] unless it says the same as the last result for that file. */
    private fun store(r: Classifier.Result): Boolean = synchronized(lock) {
        val map = latestResults()
        if (map[r.path]?.toJson()?.similar(r.toJson()) == true) return true
        if (!results.add(r)) return false
        map[r.path] = r
        true
    }

    /** The reading outcomes, without loading the text recognition just to look at them. */
    private fun readRecords(): Map<String, ReadRecord> {
        if (readJobLazy.isInitialized()) return readJobLazy.value.records()
        return ReadJob.readRecords(File(readDir, "reads.jsonl"), readLines)
    }

    private fun savedRecords(): Collection<SavedFiles.Record> = job.saved.latest().first.values

    // ---------------------------------------------------------------- classifying

    /** Called by the reading job for every finished document; [text] stays in memory. */
    private fun onRead(record: ReadRecord, text: String?) {
        if (record.status != ReadStatus.READ) return
        if (record.type == DocType.ZIP) return
        val key = "${record.size}:${record.modified}"
        val whole = text ?: texts.get(record.path, key)
        if (record.type == DocType.PHOTO && settings.template == Templates.PHOTOS) {
            photoResult(record)?.let { store(it) }
            return
        }
        if (record.type == DocType.PHOTO) {
            // Spec section 3: a picture with fewer than 15 words is a photo, not a document.
            if (whole == null || Ocr.wordCount(whole) < PHOTO_WORDS) return
        }
        if (whole != null) texts.put(record.path, key, whole)
        // Read in parts across a restart and its text is gone: listed to check, never guessed.
        classifyAndStore(record.path, key, whole.orEmpty())
    }

    /** For tests and Diagnostics: a document's text handed in directly, as the reading job would. */
    fun sortText(file: File, text: String): Classifier.Result? {
        val key = ReadRecord.keyOf(file)
        texts.put(file.path, key, text)
        classifyAndStore(file.path, key, text)
        return latestResults()[file.path]
    }

    private fun classifyAndStore(path: String, key: String, text: String, keep: Set<Pair<String, String>>? = null) {
        val before = latestResults()[path]
        if (before != null && before.key == key) {
            // The owner's own choice and files already in their folder are not sorted again.
            if (before.settled == Classifier.Settled.OWNER) return
            if ((keep ?: handledKeys()).contains(path to key)) return
        }
        store(classifier.classify(path, key, text))
    }

    private fun handledKeys(): Set<Pair<String, String>> =
        savedRecords().filter { it.state in HANDLED }.map { it.path to it.key }.toSet()

    /**
     * Tries the rules again (spec section 5: whenever members, numbers or rules change): every
     * waiting document, and with [planned] the ones filed by rules but not copied yet. The
     * owner's own choices and files already in their folders stay.
     */
    fun reclassify(planned: Boolean = true): Int {
        val keep = handledKeys()
        var changed = 0
        for (r in latestResults().values.toList()) {
            val again = r.settled == Classifier.Settled.WAITING || r.settled == Classifier.Settled.CHECK ||
                (planned && r.settled == Classifier.Settled.RULES && (r.path to r.key) !in keep)
            if (!again) continue
            val text = texts.get(r.path, r.key) ?: continue
            val next = classifier.classify(r.path, r.key, text)
            // The AI step's answer is not kept: only a rule that now files the document replaces it,
            // so a document the AI step has read is not sent to it again.
            if ((r.rule.startsWith(AI_RULE) || AI_FAILED in r.negatives) && next.settled != Classifier.Settled.RULES) continue
            if (!next.toJson().similar(r.toJson()) && store(next)) changed++
        }
        return changed
    }

    // ---------------------------------------------------------------- photos (the "Photos & media" template)

    /**
     * With the "Photos & media" template a picture is sorted by what the file itself says
     * (docs/SPEC.md section 4, decided 16 Nov 2026): a screenshot by its name, a WhatsApp
     * picture by its name or folder, a picture with 15 words or more as a scan, every other one
     * by the date inside the photo (else the file's date). No member is needed, here only: a
     * photo has no text to match. The file keeps its own name. Null when the template's photo
     * heads are gone.
     */
    private fun photoResult(record: ReadRecord): Classifier.Result? {
        val file = File(record.path)
        val kind = when {
            SCREENSHOT.containsMatchIn(file.name) -> PhotoKind.SCREENSHOT
            WHATSAPP.containsMatchIn(file.name) || file.parentFile?.path?.contains("WhatsApp", ignoreCase = true) == true -> PhotoKind.WHATSAPP
            record.tally.words >= PHOTO_WORDS -> PhotoKind.SCAN
            else -> PhotoKind.PHOTO
        }
        val catalog = lists.catalog()
        val category = catalog.byLabel("${Categories.HOME}/${kind.head}") ?: catalog.byLabel("${Categories.HOME}/${PhotoKind.PHOTO.head}") ?: return null
        val date = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .format(java.util.Date(record.tally.takenAt.takeIf { it > 0 } ?: record.modified))
        return Classifier.Result(
            record.path, "${record.size}:${record.modified}", Classifier.Settled.RULES, emptyList(), "", Categories.label(category), null, null, date, null,
            0, emptyList(), emptyList(), photoFolder(category, kind, date), SaveJob.safeName(file.name), ownerNamed = true, rule = "PHOTO:${kind.name}"
        )
    }

    private enum class PhotoKind(val head: String) { PHOTO("Photos"), SCREENSHOT("Screenshots"), WHATSAPP("WhatsApp images"), SCAN("Scans") }

    /** `Photos/2025/03` for photos by date; `Screenshots/2025` and the like for the others. */
    private fun photoFolder(category: Categories.Category, kind: PhotoKind, date: String): String =
        if (kind == PhotoKind.PHOTO) "${category.path}/${date.substring(0, 4)}/${date.substring(5, 7)}" else "${category.path}/${date.substring(0, 4)}"

    /** Pictures read before the photo template was chosen, or not sorted yet. */
    private fun sortPhotos() {
        if (settings.template != Templates.PHOTOS) return
        for (record in readRecords().values) {
            if (record.type != DocType.PHOTO || record.status != ReadStatus.READ) continue
            val existing = latestResults()[record.path]
            if (existing != null && existing.key == "${record.size}:${record.modified}" && existing.filed) continue
            photoResult(record)?.let { store(it) }
        }
    }

    /**
     * After a head is renamed, the copied code works a photo's folder out as it would a
     * document's. This puts each photo back into its own kind of folder under the new name,
     * and moves the copies that are already saved.
     */
    private fun fixPhotoFolders() {
        val catalog = lists.catalog()
        var changed = false
        for (r in latestResults().values.toList()) {
            if (!r.rule.startsWith("PHOTO:") || r.date == null) continue
            val kind = runCatching { PhotoKind.valueOf(r.rule.removePrefix("PHOTO:")) }.getOrNull() ?: continue
            val category = catalog.byLabel(r.category) ?: continue
            if (category.other) continue
            val folder = photoFolder(category, kind, r.date)
            val name = SaveJob.safeName(File(r.path).name)
            if (r.folder == folder && r.fileName == name) continue
            val fixed = Classifier.Result(
                r.path, r.key, r.settled, r.memberIds, r.memberBy, r.category, r.issuer, r.issuerShort, r.date, r.amount, r.score,
                r.positives, r.negatives, folder, name, ownerNamed = true, rule = r.rule
            )
            if (store(fixed)) changed = true
        }
        if (changed) job.tidy()
    }

    // ---------------------------------------------------------------- the plan

    enum class RowState { READY, CHECK, DONE }

    /** One file in the plan. For the screen only: it holds a path and document data. */
    class Row(
        val path: String,
        val key: String,
        val state: RowState,
        /** Where it would go (READY) or where its copy is (DONE). */
        val to: String?,
        val result: Classifier.Result?,
        val memberNames: List<String>,
        /** HIGH, MEDIUM, LOW, or OWNER for the owner's own choice. */
        val confidence: String,
        /** For CHECK: a code saying why it was not filed. */
        val check: String,
        /** DONE in Move mode: the original is in the Holding area. */
        val originalHeld: Boolean,
        /** Prompt 6: the name of the group it is planned for (`Other/<group>`), or null. */
        val group: String? = null
    )

    /** Counts for the report (spec section 5). Counts only. */
    class Counts(
        val byRules: Int, val byAi: Int, val byOwner: Int, val waiting: Int, val ready: Int, val done: Int, val notDocuments: Int,
        /** Prompt 6: ready rows planned for a group in `Other`. */
        val grouped: Int = 0
    )

    // ---------------------------------------------------------------- rename templates (Prompt 8)

    /**
     * The name [r]'s copy gets under [pattern] (empty: the standard name the copied Classifier
     * makes), or null when its name is not the pattern's to give: a name the owner typed, a photo
     * keeping its own name, or a file that is not filed.
     */
    private fun nameUnder(pattern: String, r: Classifier.Result, names: Map<String, String>): String? {
        if (!r.filed || r.ownerNamed || r.fileName == null || r.folder == null || r.category == null) return null
        if (pattern.isEmpty()) {
            val c = lists.catalog().byLabel(r.category) ?: return null
            return Classifier.fileNameOf(c, r.issuerShort, r.date, r.path)
        }
        return NamePattern.nameFor(pattern, r, r.memberIds.mapNotNull { names[it] })
    }

    /**
     * Gives every filed file that is not copied yet the name the owner's pattern says. Files
     * already copied keep their names (their copies are not renamed). Returns how many changed.
     */
    fun applyNamePattern(): Int {
        val pattern = settings.namePattern
        val names = members.all().associate { it.id to it.name }
        val copied = handledKeys()
        var changed = 0
        for (r in latestResults().values.toList()) {
            if ((r.path to r.key) in copied) continue
            val name = nameUnder(pattern, r, names) ?: continue
            if (name == r.fileName) continue
            val renamed = Classifier.Result(
                r.path, r.key, r.settled, r.memberIds, r.memberBy, r.category, r.issuer, r.issuerShort, r.date, r.amount,
                r.score, r.positives, r.negatives, r.folder, name, false, r.rule
            )
            if (store(renamed)) changed++
        }
        return changed
    }

    /** One line of the rename preview: the name now, the name under the new pattern. For the screen only. */
    class NameRow(val path: String, val now: String, val next: String, val copied: Boolean, val ownerNamed: Boolean)

    /** What [pattern] would do to the names of up to [max] files of the plan (not copied first). Changes nothing. */
    fun namePreview(pattern: String, max: Int = 12): Pair<NamePattern.Problem?, List<NameRow>> {
        val p = pattern.trim().let { if (it == NamePattern.DEFAULT) "" else it }
        if (p.isNotEmpty()) NamePattern.check(p)?.let { return it to emptyList() }
        val names = members.all().associate { it.id to it.name }
        val rows = plan().filter { (it.state == RowState.READY || it.state == RowState.DONE) && it.result != null }
            .sortedBy { if (it.state == RowState.READY) 0 else 1 }.take(max)
        return null to rows.map { row ->
            val r = row.result!!
            val copied = row.state == RowState.DONE
            val now = if (copied) File(row.to.orEmpty()).name else r.fileName.orEmpty()
            NameRow(row.path, now, if (copied || r.ownerNamed) now else nameUnder(p, r, names) ?: now, copied, r.ownerNamed)
        }
    }

    /** The plan: every file that was read, with where it would go or why it waits. */
    fun plan(): List<Row> {
        // Rename templates (Prompt 8): files not copied yet carry the name the owner's pattern gives.
        applyNamePattern()
        val root = settings.destination?.let { File(it) }
        val reads = readRecords()
        val byDoc = savedRecords().groupBy { it.path to it.key }
        val names = members.all().associate { it.id to it.name }
        // Prompt 6: documents in a group go to Other/<group name>, while they still fit no head.
        val aiOn = ai.on
        val groupOf = groups.load()?.groups.orEmpty().flatMap { g -> g.docs.map { it to g.name } }.toMap()
        val taken = hashSetOf<String>()
        val nextNumber = hashMapOf<String, Int>()
        val rows = mutableListOf<Row>()
        val seen = hashSetOf<String>()
        for (r in latestResults().values.toList()) {
            seen += r.path
            val mine = byDoc[r.path to r.key].orEmpty()
            val kept = mine.lastOrNull { it.inVault }
            val who = r.memberIds.mapNotNull { names[it] }
            if (kept != null) {
                rows += Row(r.path, r.key, RowState.DONE, kept.saved, r, who, confidence(r), "", kept.state == SavedFiles.State.DELETED)
                continue
            }
            val file = File(r.path)
            // Gone or changed since it was read: the next run reads it again.
            if (!file.isFile || ReadRecord.keyOf(file) != r.key) continue
            if (mine.any { it.state == SavedFiles.State.TRASHED || it.state == SavedFiles.State.ERASED }) continue
            val group = if (!r.filed) groupOf[r.path]?.takeIf { GroupWork.isUnmatched(r, aiOn) } else null
            val placed = when {
                r.filed && r.folder != null && r.fileName != null -> r
                group != null -> Classifier.inGroup(r, group)
                else -> null
            }
            if (placed != null) {
                val failures = mine.takeLastWhile { it.state == SavedFiles.State.FAILED }
                val sure = if (group != null) GROUP else confidence(r)
                rows += if (failures.size >= SaveJob.MAX_TRIES) {
                    Row(r.path, r.key, RowState.CHECK, null, r, who, sure, COPY_FAILED, false, group)
                } else {
                    Row(r.path, r.key, RowState.READY, root?.let { preview(it, placed, taken, nextNumber) }, r, who, sure, "", false, group)
                }
            } else {
                rows += Row(r.path, r.key, RowState.CHECK, null, r, who, confidence(r), whyNot(r), false)
            }
        }
        // Files the reader could not finish: password PDFs, books, long or damaged files.
        for ((path, read) in reads) {
            if (path in seen || !read.status.toCheck || !File(path).isFile) continue
            rows += Row(path, "${read.size}:${read.modified}", RowState.CHECK, null, null, emptyList(), "LOW", read.status.name, false)
        }
        return rows
    }

    fun counts(rows: List<Row> = plan()): Counts {
        fun settled(s: Classifier.Settled) = rows.count { it.state != RowState.CHECK && it.result?.settled == s }
        val known = latestResults().keys
        return Counts(
            byRules = settled(Classifier.Settled.RULES),
            byAi = settled(Classifier.Settled.GEMMA),
            byOwner = settled(Classifier.Settled.OWNER),
            waiting = rows.count { it.state == RowState.CHECK },
            ready = rows.count { it.state == RowState.READY },
            done = rows.count { it.state == RowState.DONE },
            notDocuments = readRecords().values.count { it.status == ReadStatus.READ && it.path !in known },
            grouped = rows.count { it.state == RowState.READY && it.group != null }
        )
    }

    /** The name the copy would get: `_2`, `_3` when taken on the disk or by an earlier row of this plan. */
    /**
     * Where [r]'s copy would go: its name, or `name_2`, `name_3`… when that is taken on the disk
     * or by an earlier row of this plan. Prompt 10: [nextNumber] remembers, per name, the number
     * after the last one given, so 50,000 files that share a few names are not checked from
     * `_2` each time (the answer is the same: a number skipped once stays taken in this plan).
     */
    private fun preview(root: File, r: Classifier.Result, taken: MutableSet<String>, nextNumber: MutableMap<String, Int>): String {
        val dir = File(root, SaveJob.safePath(r.folder!!))
        val name = SaveJob.safeName(r.fileName!!)
        val dot = name.lastIndexOf('.')
        val stem = if (dot > 0) name.substring(0, dot) else name
        val ext = if (dot > 0) name.substring(dot) else ""
        val base = File(dir, name).path.lowercase()
        val start = nextNumber[base]
        var n = start ?: 2
        var file = if (start == null) File(dir, name) else File(dir, "${stem}_${n++}$ext")
        while (file.exists() || !taken.add(file.path.lowercase())) file = File(dir, "${stem}_${n++}$ext")
        nextNumber[base] = n
        return file.path
    }

    private fun confidence(r: Classifier.Result): String = when {
        r.settled == Classifier.Settled.OWNER -> "OWNER"
        !r.filed -> "LOW"
        r.memberBy == "identifier" && r.score >= 3 -> "HIGH"
        else -> "MEDIUM"
    }

    private fun whyNot(r: Classifier.Result): String = when {
        r.settled == Classifier.Settled.NOT_PERSONAL -> "NOT_PERSONAL"
        AI_FAILED in r.negatives -> "AI_FAILED"
        // The classifier answers "to check" only for a document with no text at all.
        r.settled == Classifier.Settled.CHECK && r.memberIds.isEmpty() && r.category == null -> "NO_TEXT"
        Classifier.BLANK_FORM in r.negatives -> "BLANK_FORM"
        r.memberIds.isEmpty() && r.negatives.isEmpty() -> "NO_MEMBER"
        // "Apply now", "T&C apply", "specimen" and the like: an advert or general information.
        r.negatives.isNotEmpty() -> "ADVERT"
        r.category == null || r.folder == null -> "NO_HEAD"
        else -> "NOT_SURE"
    }

    // ---------------------------------------------------------------- apply

    /** One Apply, as the journal has it. */
    class Run(
        val id: String,
        val mode: SortSettings.Mode,
        val root: String,
        val startedAt: Long,
        val targets: Set<Pair<String, String>>,
        /** Folders this run made, so an undo can take the empty ones away again. */
        val dirs: List<String>
    ) {
        var finishedAt = 0L
        var undoneAt = 0L
        var copied = 0
        var moved = 0
        var failed = 0
    }

    /** [refused]: why nothing was done, or empty. The rest are counts. */
    class Applied(val refused: String, val copied: Int = 0, val moved: Int = 0, val failed: Int = 0, val keptInPlace: Int = 0)

    class Undone(val refused: String, val copiesRemoved: Int = 0, val originalsRestored: Int = 0, val leftInPlace: Int = 0)

    private val working = AtomicBoolean(false)
    @Volatile var applyDone = 0
        private set
    @Volatile var applyTotal = 0
        private set
    @Volatile var lastApplied: Applied? = null
        private set
    val isApplying: Boolean get() = working.get()

    /** Every Apply so far, oldest first. */
    fun runs(): List<Run> {
        val out = linkedMapOf<String, Run>()
        for (o in journal.readAll().first) {
            val id = o.optString("run")
            when (o.optString("type")) {
                "start" -> {
                    val t = o.optJSONArray("targets") ?: JSONArray()
                    val d = o.optJSONArray("dirs") ?: JSONArray()
                    out[id] = Run(
                        id, runCatching { SortSettings.Mode.valueOf(o.optString("mode")) }.getOrDefault(SortSettings.Mode.COPY),
                        o.optString("root"), o.optLong("at"),
                        (0 until t.length()).map { t.getJSONObject(it).let { e -> e.optString("path") to e.optString("key") } }.toSet(),
                        (0 until d.length()).map { d.getString(it) }
                    )
                }
                "end" -> out[id]?.apply {
                    finishedAt = o.optLong("at"); copied = o.optInt("copied"); moved = o.optInt("moved"); failed = o.optInt("failed")
                }
                "undone" -> out[id]?.undoneAt = o.optLong("at")
            }
        }
        return out.values.toList()
    }

    /** The run "Undo last run" would undo: the latest one not undone yet. */
    fun lastRun(): Run? = runs().lastOrNull { it.undoneAt == 0L }

    /** Starts [apply] in the background. False when it could not start; [lastApplied] says why. */
    fun applyAsync(paths: Set<String>? = null): Boolean {
        precheck()?.let {
            lastApplied = Applied(it)
            return false
        }
        thread(isDaemon = true, name = "sort-apply") { apply(paths) }
        return true
    }

    private fun precheck(): String? = when {
        settings.destination?.let { File(it).isDirectory } != true -> NO_DESTINATION
        isFinding -> READING
        working.get() -> RUNNING
        else -> null
    }

    /**
     * Copies the plan's ready files (all, or only [paths]) into their folders and checks each
     * copy; in Move mode each original then goes to the Holding area. Runs only when the owner
     * pressed Apply. One journal entry for the whole run.
     */
    fun apply(paths: Set<String>? = null, copyOnly: Boolean = false, isStopped: () -> Boolean = { false }): Applied {
        precheck()?.let { return Applied(it).also { a -> lastApplied = a } }
        if (!working.compareAndSet(false, true)) return Applied(RUNNING).also { lastApplied = it }
        try {
            val root = File(settings.destination!!)
            // Pressing Apply again is the owner asking to try failed copies once more.
            retryFailed(paths)
            val ready = plan().filter { it.state == RowState.READY && (paths == null || it.path in paths) }
            if (ready.isEmpty()) return Applied("").also { lastApplied = it }
            val targets = ready.map { it.path to it.key }.toSet()
            // Watched folders' "Apply automatically" always copies (Prompt 8): the original stays.
            val mode = if (copyOnly) SortSettings.Mode.COPY else settings.mode
            val runId = UUID.randomUUID().toString()
            val startedAt = System.currentTimeMillis()
            val start = JSONObject().put("type", "start").put("run", runId).put("mode", mode.name).put("root", root.path).put("at", startedAt)
                .put("targets", JSONArray(targets.map { JSONObject().put("path", it.first).put("key", it.second) }))
                .put("dirs", JSONArray(newFolders(root, ready)))
            // On the disk before the first copy, so an undo knows what this run was to do.
            if (!journal.append(start)) return Applied(NOT_SAVED).also { lastApplied = it }
            applyDone = 0
            applyTotal = targets.size
            board.start(Job.SAVING)
            fun made() = savedRecords().filter { (it.path to it.key) in targets && it.state == SavedFiles.State.SAVED && it.savedAt >= startedAt }
            var finished = false
            while (!finished && !isStopped()) {
                finished = job.step(STEP, Long.MAX_VALUE, only = { (it.path to it.key) in targets }) { isStopped() }
                applyDone = made().size
                board.moved(Job.SAVING, applyDone, applyTotal)
            }
            val copies = made()
            var moved = 0
            var kept = 0
            if (mode == SortSettings.Mode.MOVE) {
                for (r in copies) {
                    if (isStopped()) break
                    if (moveOriginal(r, runId)) moved++ else kept++
                    board.moved(Job.SAVING, applyDone, applyTotal)
                }
            }
            val failed = targets.size - copies.size
            journal.append(
                JSONObject().put("type", "end").put("run", runId).put("at", System.currentTimeMillis())
                    .put("copied", copies.size).put("moved", moved).put("failed", failed)
            )
            board.finish(Job.SAVING, resultA = copies.size, resultB = failed)
            return Applied("", copies.size, moved, failed, kept).also { lastApplied = it }
        } catch (e: Exception) {
            board.problem(Job.SAVING, JobBoard.describe(e))
            board.stopped(Job.SAVING)
            return Applied(FAILED).also { lastApplied = it }
        } finally {
            working.set(false)
        }
    }

    /** Folders under [root] that the run will have to make. */
    private fun newFolders(root: File, ready: List<Row>): List<String> {
        val out = linkedSetOf<String>()
        for (row in ready) {
            var dir = row.to?.let { File(it).parentFile }
            while (dir != null && dir != root && SaveJob.isInside(dir, root) && !dir.exists()) {
                out += dir.path
                dir = dir.parentFile
            }
        }
        return out.toList()
    }

    /** A document whose copy failed [SaveJob.MAX_TRIES] times gets a fresh set of tries. */
    private fun retryFailed(paths: Set<String>?) {
        val byDoc = savedRecords().groupBy { it.path to it.key }
        for ((doc, mine) in byDoc) {
            if (paths != null && doc.first !in paths) continue
            if (mine.any { it.state in HANDLED } || mine.takeLastWhile { it.state == SavedFiles.State.FAILED }.size < SaveJob.MAX_TRIES) continue
            job.saved.add(SavedFiles.Record(UUID.randomUUID().toString(), doc.first, doc.second, SavedFiles.State.UNDONE, reason = "retry"))
        }
    }

    /**
     * Move mode: the original goes to the Holding area, only after its copy is read from the disk
     * again and matches, and the original is still the file that was copied. A file in a
     * protected folder stays where it is (copy only). False when it stayed.
     */
    private fun moveOriginal(record: SavedFiles.Record, runId: String): Boolean = synchronized(SaveJob.lock()) {
        val original = File(record.path)
        if (settings.isProtected(original)) return false
        val r = job.saved.latest().first[record.id]?.takeIf { it.state == SavedFiles.State.SAVED } ?: return false
        if (!job.verifySaved(r) || ReadRecord.keyOf(original) != r.key) return false
        // The sorted copy is noted as the twin: the original leaves the Holding area for the
        // Recycle Bin only while that copy is still there and unchanged.
        val twin = File(r.saved).takeIf { !r.encrypted }
        val entry = holding.put(original, "sorted", runId, expectedSha = r.originalSha, twin = twin, twinSha = r.sha256.takeIf { twin != null }) ?: return false
        if (!job.saved.add(r.copy(state = SavedFiles.State.DELETED, deletedAt = System.currentTimeMillis()))) {
            holding.restore(entry.id)
            return false
        }
        true
    }

    // ---------------------------------------------------------------- undo

    /**
     * "Undo last run": every original the run moved comes back to its place, and every copy the
     * run made goes out of the destination into the Holding area. A copy is taken out only when
     * its original is back (or still there) with the same fingerprint and the copy itself is
     * unchanged; otherwise it is left where it is, so nothing can be lost. Nothing is deleted.
     */
    fun undoLast(): Undone {
        if (isFinding) return Undone(READING)
        if (!working.compareAndSet(false, true)) return Undone(RUNNING)
        try {
            val run = lastRun() ?: return Undone(NOTHING)
            val heldByPath = holding.entries().values.filter { it.tag == run.id && it.state == HoldingArea.State.HELD }.associateBy { it.original }
            var removed = 0
            var restored = 0
            var left = 0
            val theirs = savedRecords().filter { (it.path to it.key) in run.targets && it.inVault && it.savedAt >= run.startedAt }
            for (record in theirs) {
                synchronized(SaveJob.lock()) {
                    var r = record
                    val original = File(r.path)
                    heldByPath[original.absolutePath]?.let { entry ->
                        if (holding.restore(entry.id)) {
                            restored++
                            r = r.copy(state = SavedFiles.State.SAVED, deletedAt = 0)
                            job.saved.add(r)
                        }
                    }
                    val originalBack = original.isFile && runCatching { sha256Of(original) == r.originalSha }.getOrDefault(false)
                    val copy = File(r.saved)
                    when {
                        // The original is not safely back: its copy stays, it may be the only one.
                        !originalBack -> left++
                        !copy.exists() -> job.saved.add(r.copy(state = SavedFiles.State.UNDONE))
                        // Changed since it was saved: not this run's copy any more.
                        !job.verifySaved(r) -> left++
                        else -> {
                            val entry = holding.put(
                                copy, "undo", "undo:${run.id}", expectedSha = if (r.encrypted) null else r.sha256,
                                twin = original, twinSha = r.originalSha
                            )
                            if (entry == null) {
                                left++
                            } else if (!job.saved.add(r.copy(state = SavedFiles.State.UNDONE))) {
                                holding.restore(entry.id)
                                left++
                            } else {
                                removed++
                            }
                        }
                    }
                }
            }
            // Folders the run made, deepest first. A folder with anything in it is not removed.
            val root = File(run.root)
            for (path in run.dirs.sortedByDescending { it.length }) {
                val dir = File(path)
                if (dir.isDirectory && dir != root && SaveJob.isInside(dir, root)) dir.delete()
            }
            journal.append(
                JSONObject().put("type", "undone").put("run", run.id).put("at", System.currentTimeMillis())
                    .put("removed", removed).put("restored", restored).put("left", left)
            )
            return Undone("", removed, restored, left)
        } catch (e: Exception) {
            return Undone(FAILED)
        } finally {
            working.set(false)
        }
    }

    // ---------------------------------------------------------------- the owner's corrections

    enum class Corrected { OK, OK_RULE_SAVED, OK_RULE_NOT_FOUND, UNKNOWN_FILE, UNKNOWN_MEMBER, UNKNOWN_HEAD, NOT_SAVED }

    /**
     * The owner files one document by hand in Review. With [remember] and a sender's name, the
     * choice is kept as the owner's rule "always file this sender under this head" (spec
     * section 5, learning), and the waiting documents are tried again with it.
     */
    fun correct(path: String, memberId: String, head: String, issuerName: String?, remember: Boolean): Corrected {
        if (members.byId(memberId)?.former != false) return Corrected.UNKNOWN_MEMBER
        val label = lists.catalog().byLabel(head)?.let { Categories.label(it) } ?: return Corrected.UNKNOWN_HEAD
        val before = latestResults()[path] ?: readRecords()[path]?.let {
            Classifier.Result(path, "${it.size}:${it.modified}", Classifier.Settled.CHECK, emptyList(), "", null, null, null, null, null, 0, emptyList(), emptyList(), null, null)
        } ?: return Corrected.UNKNOWN_FILE
        val name = issuerName?.trim()?.takeIf { it.isNotEmpty() }
        val inFolder = savedRecords().lastOrNull { it.path == path && it.key == before.key && it.inVault }
        val filed = if (inFolder != null) {
            // Already in its folder: the copy moves with the choice.
            plannedToo = false
            try {
                changes.moveDocument(before, memberId, label).ok
            } finally {
                plannedToo = true
            }
        } else {
            Correction(classifier, members, ownerRules, results).apply(before, memberId, label, name, null, rememberSender = false, numbersToLearn = emptyList())
        }
        if (!filed) return Corrected.NOT_SAVED
        val learned = if (remember && name != null) rememberSender(name, label, texts.get(path, before.key).orEmpty()) else null
        invalidate()
        reclassify()
        return when (learned) {
            null -> Corrected.OK
            true -> Corrected.OK_RULE_SAVED
            false -> Corrected.OK_RULE_NOT_FOUND
        }
    }

    /**
     * "Always file [name] under [label]." A sender on the issuers list gets that head as its
     * usual one; any other sender is known by its name as written in the document, so the
     * name must be in [text].
     */
    private fun rememberSender(name: String, label: String, text: String): Boolean {
        val catalog = lists.catalog()
        val index = catalog.issuers.indexOfFirst { it.name.equals(name, ignoreCase = true) }
        if (index >= 0) {
            val issuer = catalog.issuers[index]
            return lists.setIssuer(index, VaultLists.withCategory(issuer, label)) && ownerRules.addSender(issuer.name, issuer.name, label)
        }
        if (!text.contains(name, ignoreCase = true)) return false
        return ownerRules.addSender(name, name, label)
    }

    /** What Review offers when the owner corrects [path]: the sender found, or the document's first line. */
    fun senderHint(path: String): String {
        val r = latestResults()[path] ?: return ""
        r.issuer?.let { return it }
        return texts.get(path, r.key)?.lineSequence()?.map { it.trim() }?.firstOrNull { it.length in 3..60 }.orEmpty()
    }

    // ---------------------------------------------------------------- settings

    enum class TemplateChange { OK, UNKNOWN, FILES_SORTED, NOT_SAVED }

    /**
     * The owner chooses a folder template. Once files are filed the heads are edited one by one
     * instead, so no filed document is left pointing at a head that is gone.
     */
    fun chooseTemplate(id: String): TemplateChange {
        val template = Templates.byId(id) ?: return TemplateChange.UNKNOWN
        val first = settings.template.isEmpty() && id == Templates.FAMILY && !lists.edited()
        if (!first) {
            if (latestResults().values.any { it.filed } || savedRecords().any { it.inVault }) return TemplateChange.FILES_SORTED
            if (!lists.replaceAll(template.catalog())) return TemplateChange.NOT_SAVED
        }
        if (!settings.setTemplate(id)) return TemplateChange.NOT_SAVED
        invalidate()
        reclassify()
        sortPhotos()
        return TemplateChange.OK
    }

    /**
     * Adds a head, as many as the owner likes: "Pets", or "Medical/Dental" for a head inside
     * another (up to three levels). [shared]: under "Home (shared)" instead of under each member.
     * Returns its label, or null when the name is empty or already used.
     */
    fun addHead(name: String, shared: Boolean): String? = changes.addCategory(name, shared, false).second
    fun renameHead(label: String, name: String): Boolean = changes.renameCategory(label, name).ok.also { fixPhotoFolders() }
    /** The head's files go to [to] first (another head or `Other/Unsorted`); nothing is deleted. */
    fun removeHead(label: String, to: String): Boolean = changes.removeCategory(label, to).ok.also { fixPhotoFolders() }

    fun addMember(name: String, spellings: List<String>): Boolean = changes.addMember(name, spellings).ok
    fun renameMember(id: String, name: String): Boolean = changes.renameMember(id, name).ok
    fun setSpellings(id: String, spellings: List<String>): Boolean = changes.setSpellings(id, spellings).ok
    fun addNumber(id: String, type: Members.IdType, raw: String): Boolean = changes.addNumber(id, type, raw).ok
    fun removeNumber(id: String, index: Int): Boolean = changes.removeNumber(id, index).ok

    /** The member's files go to [toMemberId], or to `Other/Unsorted` when null; nothing is deleted. */
    fun removeMember(id: String, toMemberId: String?): Boolean {
        // The files handed to someone else stay with them: only waiting files are tried again.
        plannedToo = false
        try {
            val to = toMemberId?.let { VaultChanges.MemberTarget.ToMember(it) } ?: VaultChanges.MemberTarget.Unsorted
            return changes.removeMember(id, to).ok
        } finally {
            plannedToo = true
        }
    }

    fun saveIssuer(index: Int?, issuer: Categories.Issuer): Boolean = changes.setIssuer(index, issuer).ok
    fun removeIssuer(index: Int): Boolean = changes.removeIssuer(index).ok
    fun saveRule(index: Int?, rule: Categories.Rule): Boolean = changes.setRule(index, rule).ok
    fun removeRule(index: Int): Boolean = changes.removeRule(index).ok
    fun removeSender(index: Int): Boolean = changes.removeSender(index).ok
    fun removePhrase(index: Int): Boolean = changes.removePhrase(index).ok

    /** How many documents are filed under each head now. Counts only. */
    fun filesPerHead(): Map<String, Int> =
        latestResults().values.filter { it.filed && it.category != null }.groupingBy { it.category!! }.eachCount()

    // ---------------------------------------------------------------- the optional AI step (Prompt 6)

    /** Counts of the last AI step, for the screen and the report. [refused]: why it did not run, or empty. */
    class AiRun(
        val refused: String,
        val asked: Int = 0,
        val filed: Int = 0,
        val notPersonal: Int = 0,
        val toCheck: Int = 0,
        val gaveUp: Int = 0,
        val byRules: Int = 0
    )

    @Volatile var lastAi: AiRun? = null
        private set
    @Volatile var aiDone = 0
        private set
    @Volatile var aiTotal = 0
        private set
    /** The last failure's short code ([LocalHttp], [LocalModel]), or empty. Never the server's words. */
    @Volatile var aiProblem = ""
        private set

    /**
     * The optional AI step (spec section 5, step 5): the rules first, then each document still
     * waiting goes to the owner's local model server (at most ~1,500 tokens of it). Plain code
     * still decides the member ([Classifier.settleWithGemma]). One failure never stops the queue:
     * the document is tried once more at the end; after two failures it is set aside as "AI could
     * not read this one". Only a server that is not running stops the step (everything keeps
     * waiting). Off unless the owner turned it on with a loopback address.
     */
    fun askAi(isStopped: () -> Boolean = { false }): AiRun {
        // Rules first: a rule, person or number added since may settle a document without the AI.
        reclassify(planned = false)
        val address = ai.address
        if (!ai.on || address == null) return AiRun(AI_OFF).also { lastAi = it }
        val keep = handledKeys()
        val queue = latestResults().values.filter { it.settled == Classifier.Settled.WAITING && (it.path to it.key) !in keep }
        aiDone = 0
        aiTotal = queue.size
        if (queue.isEmpty()) return AiRun("").also { lastAi = it }
        board.start(Job.AI)
        var asked = 0
        var filed = 0
        var notPersonal = 0
        var toCheck = 0
        var gaveUp = 0
        var byRules = 0
        var refused = ""
        aiProblem = ""
        makeAsker(address, ai.model).use { asker ->
            val again = mutableListOf<Classifier.Result>()

            /** False when the server is not there at all: the step stops. */
            fun one(item: Classifier.Result, lastTry: Boolean): Boolean {
                val file = File(item.path)
                if (!file.isFile || ReadRecord.keyOf(file) != item.key) return true
                // Settled meanwhile (the owner filed it in Review): left as it is.
                if (latestResults()[item.path]?.let { it.key == item.key && it.settled == Classifier.Settled.WAITING } != true) return true
                val text = texts.get(item.path, item.key) ?: return true
                val ruled = classifier.classify(item.path, item.key, text)
                if (ruled.filed) {
                    store(ruled)
                    byRules++
                    return true
                }
                val answer = try {
                    asker.ask(text, classifier.catalog().labels())
                } catch (e: Exception) {
                    val code = (e as? LocalHttp.Failed)?.code ?: LocalHttp.BROKEN
                    aiProblem = code
                    if (code == LocalHttp.NOT_RUNNING) return false
                    val tries = aiFailures.fail(item.path, item.key)
                    if (tries >= AiFailures.MAX_FAILS) {
                        if (store(gaveUp(ruled))) gaveUp++
                        aiFailures.clear(item.path)
                    } else if (!lastTry) {
                        again += item
                    }
                    return true
                }
                aiFailures.clear(item.path)
                asked++
                val settled = classifier.settleWithGemma(ruled, text, answer)
                store(settled)
                when (settled.settled) {
                    Classifier.Settled.GEMMA -> filed++
                    Classifier.Settled.NOT_PERSONAL -> notPersonal++
                    else -> toCheck++
                }
                return true
            }

            for (item in queue) {
                if (isStopped()) break
                if (!one(item, lastTry = false)) {
                    refused = LocalHttp.NOT_RUNNING
                    break
                }
                aiDone++
                board.moved(Job.AI, aiDone, aiTotal)
            }
            // A document that failed once is tried once more now: one failure never stops the queue.
            if (refused.isEmpty()) {
                for (item in again) {
                    if (isStopped()) break
                    if (!one(item, lastTry = true)) {
                        refused = LocalHttp.NOT_RUNNING
                        break
                    }
                }
            }
        }
        if (refused.isEmpty()) board.finish(Job.AI, resultA = filed, resultB = gaveUp) else board.stopped(Job.AI)
        return AiRun(refused, asked, filed, notPersonal, toCheck, gaveUp, byRules).also { lastAi = it }
    }

    /** [r] set aside for the owner to check, marked "AI could not read this one". */
    private fun gaveUp(r: Classifier.Result): Classifier.Result = Classifier.Result(
        r.path, r.key, Classifier.Settled.CHECK, r.memberIds, r.memberBy, r.category, r.issuer, r.issuerShort, r.date, r.amount,
        r.score, r.positives, r.negatives + AI_FAILED, r.folder, r.fileName, r.ownerNamed, r.rule
    )

    /** Is the owner's model server there? Empty when it answers; else a short code. */
    fun checkAi(): String {
        val address = ai.address ?: return AI_OFF
        return (makeAsker(address, ai.model) as? LocalModel)?.check() ?: ""
    }

    enum class Step { AI, GROUPS }

    /** "Ask the AI now" or "Group now" in the background. Empty when it started; else why not. */
    fun startStep(step: Step): String {
        if (working.get()) return RUNNING
        if (step == Step.AI && !ai.on) return AI_OFF
        if (!finding.compareAndSet(false, true)) return READING
        stopRequested = false
        problem = ""
        phase = if (step == Step.AI) Phase.ASKING_AI else Phase.GROUPING
        thread(isDaemon = true, name = "sort-${step.name.lowercase()}") {
            try {
                if (step == Step.AI) askAi { stopRequested } else grouping.run { stopRequested }
                phase = if (stopRequested) Phase.STOPPED else Phase.DONE
            } catch (e: Throwable) {
                problem = SafeText.of(e)
                phase = Phase.FAILED
            } finally {
                finding.set(false)
            }
        }
        return ""
    }

    // ---------------------------------------------------------------- the owner's groups (Prompt 6)

    fun renameGroup(id: String, name: String): Boolean = changes.renameGroup(id, name).ok

    /** [fromId]'s documents join [intoId]. */
    fun mergeGroups(fromId: String, intoId: String): Boolean = changes.mergeGroup(fromId, intoId).ok

    /** [paths] leave group [id] (see [GroupWork.split]); copies already in `Other` follow. */
    fun splitGroup(id: String, paths: Set<String>): Boolean = grouping.split(id, paths).also { if (it) job.tidy() }

    enum class GroupMoved { OK, OK_RULE_SAVED, OK_NO_RULE, UNKNOWN_GROUP, UNKNOWN_MEMBER, UNKNOWN_HEAD, NOT_SAVED }

    /**
     * "Move this group to a head": each of its documents still waiting is filed under [head] for
     * [memberId], as the owner's own choice (copies already in `Other` move with it). With
     * [addRule], the words the documents share at the top become a rule for that head, so future
     * files like these go there; then the waiting files are tried with the rules again.
     */
    fun moveGroup(id: String, memberId: String, head: String, addRule: Boolean): GroupMoved {
        if (members.byId(memberId)?.former != false) return GroupMoved.UNKNOWN_MEMBER
        val label = lists.catalog().byLabel(head)?.let { Categories.label(it) } ?: return GroupMoved.UNKNOWN_HEAD
        if (label == Categories.label(Categories.UNSORTED)) return GroupMoved.UNKNOWN_HEAD
        // Only the documents still waiting are moved: one filed by a rule since keeps its head.
        if (!grouping.keepOnlyWaiting(id)) return GroupMoved.UNKNOWN_GROUP
        val outcome = GroupMove(groups, features, results, Correction(classifier, members, ownerRules, results), ownerRules)
            .move(id, memberId, label, addRule)
        invalidate()
        outcome ?: return GroupMoved.NOT_SAVED
        job.tidy()
        reclassify()
        return when {
            !addRule -> GroupMoved.OK
            outcome.ruleSaved -> GroupMoved.OK_RULE_SAVED
            else -> GroupMoved.OK_NO_RULE
        }
    }

    // ---------------------------------------------------------------- find, read, sort

    enum class Phase { IDLE, FINDING, READING, SORTING, ASKING_AI, GROUPING, DONE, STOPPED, FAILED }

    private val finding = AtomicBoolean(false)
    @Volatile private var stopRequested = false
    @Volatile var phase = Phase.IDLE
        private set
    @Volatile var found = 0
        private set
    /** An error's class and system code only, never a path or text ([SafeText]). */
    @Volatile var problem = ""
        private set
    val isFinding: Boolean get() = finding.get()

    /** Reading progress: counts only. Null before the first run in this session. */
    fun readProgress(): ReadJob.Progress? = if (readJobLazy.isInitialized()) readJobLazy.value.progress() else null

    /** Empty when the run started; else why not. */
    fun start(): String {
        if (settings.scanFolders.isEmpty()) return NO_FOLDER
        if (working.get()) return RUNNING
        if (!finding.compareAndSet(false, true)) return READING
        stopRequested = false
        problem = ""
        phase = Phase.FINDING
        found = 0
        thread(isDaemon = true, name = "sort-run") {
            try {
                phase = findReadSort()
            } catch (e: Throwable) {
                problem = SafeText.of(e)
                phase = Phase.FAILED
            } finally {
                finding.set(false)
            }
        }
        return ""
    }

    /**
     * Find, read and sort in this thread, for the watched folders and the scheduled scan
     * (Prompt 8). False when it could not run (other work is running) or did not finish.
     */
    fun runQuietly(): Boolean {
        if (settings.scanFolders.isEmpty() || working.get()) return false
        if (!finding.compareAndSet(false, true)) return false
        stopRequested = false
        problem = ""
        found = 0
        try {
            phase = findReadSort()
        } catch (e: Throwable) {
            problem = SafeText.of(e)
            phase = Phase.FAILED
        } finally {
            finding.set(false)
        }
        return phase == Phase.DONE
    }

    /** Watch folders (Prompt 8). [FolderWatch.start] is called by the app; tests call [FolderWatch.look]. */
    val watch: FolderWatch by lazy {
        FolderWatch(
            WatchSettings(SealedJson(secret("watch-settings.bin"), box(WatchSettings.KEY_ALIAS))),
            scanFolders = { settings.scanFolders },
            skip = {
                val roots = settings.scanFolders.map { File(it) }
                FolderWalk.skipSet(dataDir, roots, holdingRootFor, listOfNotNull(settings.destination?.let { File(it) }))
            },
            known = { readRecords().mapValues { it.value.size to it.value.modified } },
            busy = { if (isFinding) READING else movingFiles() },
            runSort = ::runQuietly,
            autoApply = { paths -> apply(paths, copyOnly = true).copied },
            readyAmong = { paths -> plan().filter { it.state == RowState.READY && it.path in paths }.map { it.path }.toSet() }
        )
    }

    /** Stops at the next page; "Find and sort my files" carries on from there. */
    fun stop() {
        stopRequested = true
        if (readJobLazy.isInitialized()) readJobLazy.value.pause()
    }

    /** Find, read, sort, in this thread. For the app's background run and for tests. */
    fun findReadSort(): Phase {
        phase = Phase.FINDING
        holding.recover()
        val folders = settings.scanFolders.map { File(it) }.filter { it.isDirectory }
        // Never scanned: the destination, the Holding areas and the app's own data.
        val skip = buildSet {
            add(dataDir)
            settings.destination?.let { add(File(it)) }
            for (f in folders + listOfNotNull(settings.destination?.let { File(it) })) holdingRootFor(f)?.let { add(it) }
        }
        val scanner = FolderScanner(skip)
        val files = mutableListOf<File>()
        val source = hashMapOf<String, String>()
        for (folder in folders) {
            if (stopRequested) return Phase.STOPPED
            val before = files.size
            val result = scanner.scan(folder) { found = before + it }
            files += result.candidates
            for (c in result.candidates) source[c.path] = folder.name
            found = files.size
        }
        phase = Phase.READING
        val reading = readJobLazy.value
        watchdog.register(Job.READING) { reading.restart { stopRequested } }
        watchdog.start()
        reading.plan(files, { source[it.path].orEmpty() })
        var done = reading.run { stopRequested }
        // The watchdog may have started the reading again on its own thread: wait for that one.
        while (!done && !stopRequested) {
            Thread.sleep(WAIT_MS)
            if (!reading.isRunning) done = reading.run { stopRequested }
        }
        if (!done) return Phase.STOPPED
        phase = Phase.SORTING
        sweep()
        // Spec section 10: find → read → sort → AI (optional) → plan; then the groups.
        phase = Phase.ASKING_AI
        askAi { stopRequested }
        if (stopRequested) return Phase.STOPPED
        phase = Phase.GROUPING
        if (grouping.run { stopRequested }.refused == GroupWork.STOPPED) return Phase.STOPPED
        return Phase.DONE
    }

    /** Documents read earlier whose result is missing, then the rules once more for what waits. */
    private fun sweep() {
        val keep = handledKeys()
        for ((path, record) in readRecords()) {
            if (record.status != ReadStatus.READ) continue
            val key = "${record.size}:${record.modified}"
            if (latestResults()[path]?.key == key) continue
            val text = texts.get(path, key) ?: continue
            classifyAndStore(path, key, text, keep)
        }
        reclassify()
        sortPhotos()
    }

    // ---------------------------------------------------------------- search and previews (Prompt 7)

    /** Every file in the plan, with its kept text, for the search index. For the owner's screen only. */
    fun searchEntries(rows: List<Row> = plan()): List<SearchIndex.Entry> {
        val reads = readRecords()
        return rows.map { row ->
            val r = row.result
            val file = File(row.path)
            val read = reads[row.path]
            val modified = row.key.substringAfter(':').toLongOrNull() ?: file.lastModified()
            val year = r?.date?.take(4)?.takeIf { y -> y.length == 4 && y.all { it.isDigit() } }
                ?: java.time.Instant.ofEpochMilli(modified).atZone(java.time.ZoneId.systemDefault()).year.toString()
            SearchIndex.Entry(
                path = row.path, key = row.key, name = file.name, folder = file.parent.orEmpty(), to = row.to,
                memberIds = r?.memberIds.orEmpty(), memberNames = row.memberNames,
                head = r?.category?.takeIf { row.state != RowState.CHECK } ?: row.group?.let { "${Folders.OTHER}/$it" },
                date = r?.date, year = year, type = read?.type?.name ?: DocType.OTHER.name,
                text = texts.get(row.path, row.key)
            )
        }
    }

    /** Brings the search index in line with the plan. Returns the rows that changed (a count). */
    fun refreshSearch(): Int = search.update(searchEntries())

    /** The first [max] letters kept from reading [path], while the file is unchanged; for a preview on screen. */
    fun keptText(path: String, max: Int = 1_500): String? {
        val file = File(path)
        if (!file.isFile) return null
        return texts.get(path, ReadRecord.keyOf(file))?.take(max)
    }

    /** True when [path] is inside a folder the owner chose (to scan, protected, or the destination). */
    fun isInChosenFolders(path: String): Boolean {
        val real = runCatching { File(path).canonicalFile }.getOrNull() ?: return false
        val roots = settings.scanFolders + settings.protectedFolders + listOfNotNull(settings.destination)
        return roots.any { root ->
            val r = runCatching { File(root).canonicalFile }.getOrNull() ?: return@any false
            generateSequence(real.parentFile) { it.parentFile }.any { it == r }
        }
    }

    override fun close() {
        stop()
        watch.close()
        if (searchLazy.isInitialized()) searchLazy.value.close()
        if (duplicatesLazy.isInitialized()) duplicatesLazy.value.close()
        watchdog.close()
        if (readerLazy.isInitialized()) runCatching { readerLazy.value.ocr.close() }
    }

    companion object {
        const val JOURNAL_ALIAS = "fv_sort_journal"
        private const val PHOTO_WORDS = 15
        private val SCREENSHOT = Regex("(?i)^screen[ _-]?shot")
        private val WHATSAPP = Regex("(?i)^(IMG|VID)-\\d{8}-WA\\d+")
        private const val STEP = 20
        private const val WAIT_MS = 300L

        // Why something was refused or not filed: short codes, the screen has the words.
        const val NO_FOLDER = "NO_FOLDER"
        const val NO_DESTINATION = "NO_DESTINATION"
        const val READING = "READING"
        const val RUNNING = "RUNNING"
        const val NOT_SAVED = "NOT_SAVED"
        const val NOT_LOCKED = "NOT_LOCKED"
        const val WRONG_PASSWORD = "WRONG_PASSWORD"
        const val PASSWORDS_UNREADABLE = "PASSWORDS_UNREADABLE"
        const val FAILED = "FAILED"
        const val NOTHING = "NOTHING"
        const val COPY_FAILED = "COPY_FAILED"
        const val AI_OFF = "AI_OFF"
        /** Plan confidence of a document planned for a group in `Other`. */
        const val GROUP = "GROUP"
        /** Marks a document the AI step could not read, in the list to check (Gemma.kt R1). */
        const val AI_FAILED = "AI could not read this one"
        /** The start of [Classifier.Result.rule] for a document the AI step settled. */
        const val AI_RULE = "AI:"

        /** A copy is (or was) in its folder for these: the document is not copied again. */
        private val HANDLED = setOf(SavedFiles.State.SAVED, SavedFiles.State.DELETED, SavedFiles.State.TRASHED, SavedFiles.State.ERASED)

        /** The app's own sorting, in the app data folder, with Windows key protection. */
        fun forApp(context: AppContext, holdingRootFor: (File) -> File? = { HoldingArea.driveHolding(it) }): SortService {
            val keys = File(context.dataDir, "keys/dpapi")
            return SortService(
                context.dataDir,
                KeyRing(KeyRing.fileFor(context)) { DpapiBox(it, keys) },
                DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                { DocumentReader.forApp(context, HeavyLane()) },
                holdingRootFor
            )
        }
    }
}
