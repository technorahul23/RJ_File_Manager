package com.familyvault.web.server

import familyvault.core.Categories
import familyvault.core.Members
import familyvault.core.Paging
import familyvault.core.SortService
import familyvault.core.SortSettings
import familyvault.core.Templates
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * The sorting routes (Prompt 4), all under /api/sort/. Every one passes the same Host, Origin
 * and token checks as the rest (rule 7).
 *
 * A folder is never typed or sent by the page: "Select folder" opens a dialog on the PC
 * ([ServerContext.pickFolder]) and the owner picks it there (docs/SPEC.md section 2).
 */
class SortApi(private val ctx: ServerContext) {
    private val sorting: SortService get() = ctx.sorting
    private val picking = AtomicBoolean(false)

    /** The plan is worked out from sealed files: kept for a moment, dropped on every change. */
    private val lock = Any()
    private var cached: List<SortService.Row>? = null
    private var cachedAt = 0L
    private var wasBusy = false

    private fun plan(): List<SortService.Row> = synchronized(lock) {
        val now = System.currentTimeMillis()
        val busy = sorting.isFinding || sorting.isApplying
        // The moment a run or an Apply ends, the kept plan is out of date.
        if (wasBusy && !busy) cached = null
        wasBusy = busy
        val keptFor = if (busy) PLAN_KEPT_BUSY_MS else PLAN_KEPT_MS
        cached?.takeIf { now - cachedAt < keptFor } ?: sorting.plan().also { cached = it; cachedAt = now }
    }

    private fun changed() = synchronized(lock) { cached = null }

    private fun setup() = SetupDto(
        template = sorting.settings.template,
        templates = Templates.ALL.map { TemplateDto(it.id, it.people) },
        scanFolders = sorting.settings.scanFolders,
        protectedFolders = sorting.settings.protectedFolders,
        destination = sorting.settings.destination,
        mode = sorting.settings.mode.name,
        canPick = ctx.pickFolder != null,
        keepPdfsLocked = sorting.settings.keepPdfsLocked,
    )

    private fun lists(): ListsDto {
        val catalog = sorting.lists.catalog()
        val files = sorting.filesPerHead()
        return ListsDto(
            heads = catalog.entries.map { HeadDto(it.label, it.category.home, it.fixed, files[it.label] ?: 0) },
            members = sorting.members.active().map { m ->
                MemberDto(m.id, m.name, m.spellings, m.identifiers.map { NumberDto(it.type.name, it.last4) })
            },
            issuers = catalog.issuers.mapIndexed { i, it -> IssuerDto(i, it.name, it.short, it.ifsc, it.phrases, it.gstins, it.category) },
            rules = catalog.rules.mapIndexed { i, it -> RuleDto(i, it.category, it.match.name, it.text, it.weight) },
            senders = sorting.ownerRules.senders().mapIndexed { i, it -> SenderDto(i, it.name, it.phrase, it.category.orEmpty()) },
            numberTypes = Members.IdType.entries.filter { it != Members.IdType.LEARNED }.map { it.name },
            matches = Categories.Match.entries.map { it.name },
        )
    }

    private fun status(): StatusDto {
        // Whether a run or an Apply is going is read before the counts. Read after, an Apply that
        // ended in between showed as finished with the counts from before its copies.
        val finding = sorting.isFinding
        val applying = sorting.isApplying
        val applied = sorting.lastApplied
        val rows = plan()
        val c = sorting.counts(rows)
        val p = sorting.readProgress()
        val run = sorting.lastRun()
        return StatusDto(
            phase = sorting.phase.name,
            running = finding,
            found = sorting.found,
            files = p?.files ?: 0,
            filesDone = p?.filesDone ?: 0,
            pagesTotal = p?.pagesTotal ?: 0,
            pagesDone = p?.pagesDone ?: 0,
            problem = sorting.problem,
            applying = applying,
            applyDone = sorting.applyDone,
            applyTotal = sorting.applyTotal,
            counts = CountsDto(c.byRules, c.byAi, c.byOwner, c.waiting, c.ready, c.done, c.notDocuments, c.grouped),
            lastApplied = applied?.let { AppliedDto(it.refused, it.copied, it.moved, it.failed, it.keptInPlace) },
            lastRun = run?.let { RunDto(it.startedAt, it.mode.name, it.copied, it.moved, it.failed) },
        )
    }

    private fun row(r: SortService.Row): RowDto {
        val file = File(r.path)
        val res = r.result
        return RowDto(
            path = r.path, name = file.name, folder = file.parent.orEmpty(), state = r.state.name, to = r.to,
            head = res?.category, members = r.memberNames, memberIds = res?.memberIds.orEmpty(), issuer = res?.issuer, date = res?.date,
            settled = res?.settled?.name, memberBy = res?.memberBy.orEmpty(), positives = res?.positives.orEmpty(),
            negatives = res?.negatives.orEmpty(), rule = res?.rule.orEmpty(), confidence = r.confidence, check = r.check,
            originalHeld = r.originalHeld,
            group = r.group,
        )
    }

    private fun headOf(r: SortService.Row): String? = r.result?.category ?: r.group?.let { "${familyvault.core.Folders.OTHER}/$it" }

    /** "Check these" by kind (Prompt 7): password PDFs, long documents, books, unread pages, the rest. */
    private fun checkKind(r: SortService.Row): String = when (r.check) {
        "LOCKED" -> "LOCKED"
        "ASK_LONG", "TOO_SLOW" -> "LONG"
        "SKIPPED_BOOK" -> "BOOK"
        "PARTLY", "DAMAGED", "UNREADABLE", "NO_TEXT" -> "UNREAD"
        else -> "OTHER"
    }

    /** Opens the folder dialog on the PC and keeps what the owner picked. */
    private suspend fun pick(kind: String): OkDto {
        val dialog = ctx.pickFolder ?: return OkDto(false, "NO_PICKER")
        if (kind !in KINDS) return OkDto(false, "UNKNOWN")
        if (!picking.compareAndSet(false, true)) return OkDto(false, "BUSY")
        try {
            val folder = withContext(Dispatchers.IO) { dialog() } ?: return OkDto(false, "CANCELLED")
            val refused = when (kind) {
                "scan" -> sorting.settings.addScanFolder(folder)
                "protected" -> sorting.settings.addProtectedFolder(folder)
                else -> sorting.settings.setDestination(folder)
            }
            return OkDto(refused == null, refused?.name.orEmpty())
        } finally {
            picking.set(false)
        }
    }

    fun install(route: Route) = with(route) {
        // ---- reading the state
        get("/api/sort/setup") { call.send(setup()) }
        get("/api/sort/lists") { call.send(lists()) }
        get("/api/sort/status") { call.send(io { status() }) }
        get("/api/sort/plan") {
            val state = call.request.queryParameters["state"]?.let { s -> SortService.RowState.entries.firstOrNull { it.name == s } }
            val q = call.request.queryParameters
            val page = q["page"]?.toIntOrNull() ?: 0
            // Prompt 7: the Review filters (file name, folder, how sure, kind of check).
            val name = q["name"]?.trim()?.takeIf { it.isNotEmpty() }
            val head = q["head"]?.takeIf { it.isNotEmpty() }
            val sure = q["sure"]?.takeIf { it.isNotEmpty() }
            val kind = q["kind"]?.takeIf { it.isNotEmpty() }
            call.send(
                io {
                    val all = plan().filter { state == null || it.state == state }
                    val rows = all.filter { r ->
                        (name == null || File(r.path).name.contains(name, ignoreCase = true)) &&
                            (head == null || headOf(r) == head || headOf(r)?.startsWith("$head/") == true) &&
                            (sure == null || r.confidence == sure) &&
                            (kind == null || checkKind(r) == kind)
                    }
                    val range = Paging.range(rows.size, page)
                    PlanDto(
                        rows.slice(range).map { row(it) }, rows.size, Paging.clamp(rows.size, page), Paging.pages(rows.size),
                        unfiltered = all.size,
                        kinds = if (state == SortService.RowState.CHECK) all.groupingBy { checkKind(it) }.eachCount() else emptyMap(),
                        heads = all.mapNotNull { headOf(it) }.distinct().sorted(),
                    )
                },
            )
        }

        // ---- folders, mode, template
        post("/api/sort/pick") { call.change<PickDto> { pick(it.kind) } }
        post("/api/sort/folder/remove") {
            call.change<FolderDto> {
                when (it.kind) {
                    "scan" -> OkDto(sorting.settings.removeScanFolder(it.path))
                    "protected" -> OkDto(sorting.settings.removeProtectedFolder(it.path))
                    else -> OkDto(false, "UNKNOWN")
                }
            }
        }
        post("/api/sort/mode") {
            call.change<ModeDto> { m ->
                val mode = SortSettings.Mode.entries.firstOrNull { it.name == m.mode } ?: return@change OkDto(false, "UNKNOWN")
                OkDto(sorting.settings.setMode(mode))
            }
        }
        post("/api/sort/keep-pdfs-locked") {
            call.change<KeepLockedDto> { OkDto(sorting.settings.setKeepPdfsLocked(it.keep)) }
        }
        post("/api/sort/password") {
            call.change<PdfPasswordDto> { p ->
                val why = withContext(Dispatchers.IO) { sorting.addPdfPassword(p.path, p.password) }
                OkDto(why == null, why ?: "")
            }
        }
        post("/api/sort/template") {
            call.change<IdDto> {
                val done = sorting.chooseTemplate(it.id)
                OkDto(done == SortService.TemplateChange.OK, if (done == SortService.TemplateChange.OK) "" else done.name)
            }
        }

        // ---- heads
        post("/api/sort/head/add") { call.change<HeadAddDto> { OkDto(sorting.addHead(it.name, it.shared) != null) } }
        post("/api/sort/head/rename") { call.change<HeadRenameDto> { OkDto(sorting.renameHead(it.label, it.name)) } }
        post("/api/sort/head/remove") { call.change<HeadRemoveDto> { OkDto(sorting.removeHead(it.label, it.to)) } }

        // ---- members
        post("/api/sort/member/add") { call.change<MemberAddDto> { OkDto(sorting.addMember(it.name, it.spellings)) } }
        post("/api/sort/member/rename") { call.change<MemberRenameDto> { OkDto(sorting.renameMember(it.id, it.name)) } }
        post("/api/sort/member/spellings") { call.change<MemberSpellingsDto> { OkDto(sorting.setSpellings(it.id, it.spellings)) } }
        post("/api/sort/member/number/add") {
            call.change<NumberAddDto> { n ->
                val type = Members.IdType.entries.firstOrNull { it.name == n.type && it != Members.IdType.LEARNED } ?: return@change OkDto(false, "UNKNOWN")
                OkDto(sorting.addNumber(n.id, type, n.value))
            }
        }
        post("/api/sort/member/number/remove") { call.change<NumberRemoveDto> { OkDto(sorting.removeNumber(it.id, it.index)) } }
        post("/api/sort/member/remove") { call.change<MemberRemoveDto> { OkDto(sorting.removeMember(it.id, it.to?.takeIf { t -> t.isNotBlank() })) } }

        // ---- issuers and rules
        post("/api/sort/issuer/save") {
            call.change<IssuerDto> { i ->
                fun clean(list: List<String>) = list.map { it.trim() }.filter { it.isNotEmpty() }
                val short = i.short.trim().ifEmpty { familyvault.core.Classifier.shortOf(i.name) }
                val issuer = Categories.Issuer(i.name.trim(), short, clean(i.ifsc).map { it.uppercase() }, clean(i.phrases), clean(i.gstins), i.head?.takeIf { it.isNotBlank() })
                OkDto(sorting.saveIssuer(i.index, issuer))
            }
        }
        post("/api/sort/issuer/remove") { call.change<IndexDto> { OkDto(sorting.removeIssuer(it.index)) } }
        post("/api/sort/rule/save") {
            call.change<RuleDto> { r ->
                val match = Categories.Match.entries.firstOrNull { it.name == r.match } ?: return@change OkDto(false, "UNKNOWN")
                OkDto(sorting.saveRule(r.index, Categories.Rule(r.head, match, r.text.trim(), r.weight.coerceIn(1, 3))))
            }
        }
        post("/api/sort/rule/remove") { call.change<IndexDto> { OkDto(sorting.removeRule(it.index)) } }
        post("/api/sort/sender/remove") { call.change<IndexDto> { OkDto(sorting.removeSender(it.index)) } }

        // ---- find and sort, apply, undo, corrections
        post("/api/sort/start") {
            changed()
            val refused = io { sorting.start() }
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/sort/stop") {
            sorting.stop()
            call.send(OkDto(true))
        }
        post("/api/sort/apply") {
            call.change<ApplyDto> { a ->
                val started = sorting.applyAsync(a.paths?.toSet())
                OkDto(started, if (started) "" else sorting.lastApplied?.refused.orEmpty())
            }
        }
        post("/api/sort/undo") {
            changed()
            val u = io { sorting.undoLast() }
            changed()
            call.send(UndoneDto(u.refused, u.copiesRemoved, u.originalsRestored, u.leftInPlace))
        }
        post("/api/sort/correct") {
            call.change<CorrectDto> { c ->
                val done = sorting.correct(c.path, c.memberId, c.head, c.issuer, c.remember)
                OkDto(done.name.startsWith("OK"), done.name)
            }
        }
        post("/api/sort/hint") {
            val body = call.body<PathDto>() ?: return@post
            call.send(HintDto(io { sorting.senderHint(body.path) }))
        }
    }

    private suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }

    /** The request's JSON, or null after answering 400 for anything else. */
    private suspend inline fun <reified T : Any> ApplicationCall.body(): T? = try {
        receive<T>()
    } catch (e: Exception) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
        null
    }

    /** A change: read the JSON, do [work] off the request thread, drop the kept plan, answer. */
    private suspend inline fun <reified T : Any> ApplicationCall.change(crossinline work: suspend (T) -> OkDto) {
        val body = body<T>() ?: return
        val answer = try {
            io { work(body) }
        } catch (e: Exception) {
            // Never the error's own text: it could hold a path or a name (rule 5).
            OkDto(false, "FAILED")
        }
        changed()
        send(answer)
    }

    private companion object {
        const val PLAN_KEPT_MS = 1_500L
        /** While files are being read or copied the plan changes all the time; it is worked out less often. */
        const val PLAN_KEPT_BUSY_MS = 3_000L
        val KINDS = setOf("scan", "protected", "destination")
    }
}
