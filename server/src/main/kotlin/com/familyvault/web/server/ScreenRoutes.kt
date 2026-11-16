package com.familyvault.web.server

import familyvault.core.AppContext
import familyvault.core.DemoData
import familyvault.core.DuplicateService
import familyvault.core.Previews
import familyvault.core.SafeText
import familyvault.core.SearchIndex
import familyvault.core.SortService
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
import kotlinx.serialization.Serializable
import java.io.File
import java.util.Base64
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

// Prompt 7: search, previews and "Load demo data". Names, paths and text go to the owner's own
// screen only; they are never logged or put in a report (rule 5).

@Serializable
data class SearchRequestDto(
    val q: String = "",
    val memberId: String? = null,
    val head: String? = null,
    val year: String? = null,
    val type: String? = null,
    val page: Int = 0,
)

@Serializable
data class SearchHitDto(
    val path: String,
    val name: String,
    val folder: String,
    val to: String? = null,
    val members: List<String>,
    val head: String? = null,
    val year: String? = null,
    val type: String,
)

@Serializable
data class SearchPageDto(
    val hits: List<SearchHitDto>,
    val total: Int,
    val page: Int,
    val pages: Int,
    /** Documents in the index, and whether it is being brought up to date now. */
    val indexed: Int,
    val refreshing: Boolean,
    /** False when the index's key cannot be opened. */
    val usable: Boolean,
)

@Serializable
data class SearchMemberDto(val id: String, val name: String)

@Serializable
data class SearchFacetsDto(val members: List<SearchMemberDto>, val heads: List<String>, val years: List<String>, val types: List<String>)

@Serializable
data class SearchStatusDto(val indexed: Int, val refreshing: Boolean, val usable: Boolean)

@Serializable
data class PathOnlyDto(val path: String)

@Serializable
data class PreviewDto(
    /** "image", "text" or "none". */
    val kind: String,
    /** A JPEG as a data: address, made in memory; never saved. */
    val image: String? = null,
    val width: Int = 0,
    val height: Int = 0,
    val pages: Int = 0,
    val text: String? = null,
    /** For "none": NOT_ALLOWED, GONE or NO_PREVIEW. */
    val reason: String = "",
)

@Serializable
data class DemoDto(
    /** True while the screens show the made-up demo data. */
    val on: Boolean,
    /** OFF, WRITING, READING, DUPLICATES, HOLDING, INDEXING, READY or FAILED. */
    val phase: String,
    val problem: String,
)

/**
 * "Load demo data" (Settings › Diagnostics). The made-up files and the demo's own settings,
 * keys and Holding area live in `<app data>\demo`. While the demo is on, every screen works on
 * it; the owner's real settings and files are not touched. Leaving the demo switches back.
 */
class DemoRunner(private val ctx: ServerContext) {
    @Volatile var phase = "OFF"
        private set
    @Volatile var problem = ""
        private set
    private val busy = AtomicBoolean(false)

    private val appData: File get() = ctx.paths.root.toFile()
    private val root: File get() = File(appData, "demo")

    fun state() = DemoDto(ctx.inDemo, phase, problem)

    /** Empty when loading started; else why not. */
    fun load(): String {
        if (!busy.compareAndSet(false, true)) return "RUNNING"
        problem = ""
        phase = "WRITING"
        thread(isDaemon = true, name = "demo-data") {
            try {
                run()
            } catch (e: Throwable) {
                problem = SafeText.of(e)
                phase = "FAILED"
            } finally {
                busy.set(false)
            }
        }
        return ""
    }

    private fun fail(code: String) {
        problem = code
        phase = "FAILED"
    }

    private fun run() {
        ctx.switchDemo(null)
        val r = root
        if (r.exists()) {
            // Only the app's own demo folder, with its marker, is ever cleared: its files are made up.
            if (!DemoData.isDemoFolder(r, appData)) return fail("NOT_DEMO_FOLDER")
            if (!r.deleteRecursively()) return fail("OLD_DEMO_IN_USE")
        }
        val layout = DemoData.write(r)
        val service = ctx.makeDemo(AppContext(File(r, "data")), layout.holding)
        DemoData.setUp(service, layout)?.let {
            service.close()
            return fail(it)
        }
        ctx.switchDemo(service)

        phase = "READING"
        val refused = service.start()
        if (refused.isNotEmpty()) return fail(refused)
        while (service.isFinding) Thread.sleep(WAIT_MS)
        if (service.phase != SortService.Phase.DONE) return fail(service.phase.name)

        phase = "DUPLICATES"
        val dupRefused = service.duplicates.start()
        if (dupRefused.isNotEmpty()) return fail(dupRefused)
        while (service.duplicates.isFinding) Thread.sleep(WAIT_MS)

        // One exact copy into the Holding area, so the Holding page has something to put back.
        phase = "HOLDING"
        val exact = service.duplicates.groups().firstOrNull { v -> v.group.kind == DuplicateService.Kind.EXACT && v.rows.any { it.ticked } }
        if (exact != null) {
            val summary = service.duplicates.prepare(listOf(DuplicateService.Choice(exact.group.id, exact.rows.filter { it.ticked }.map { it.item.path })))
            if (summary.token.isNotEmpty()) service.duplicates.remove(summary.token)
        }

        phase = "INDEXING"
        service.refreshSearch()
        phase = "READY"
    }

    /** Back to the owner's own data. The demo folder stays until demo data is loaded again. */
    fun leave(): String {
        if (busy.get()) return "RUNNING"
        ctx.switchDemo(null)
        phase = "OFF"
        problem = ""
        return ""
    }

    private companion object {
        const val WAIT_MS = 300L
    }
}

class ScreenApi(private val ctx: ServerContext) {
    private val sorting: SortService get() = ctx.sorting

    /** The search index is brought up to date in the background, at most every [REFRESH_MS]. */
    private val refreshing = AtomicBoolean(false)
    @Volatile private var refreshedFor: SortService? = null
    @Volatile private var refreshedAt = 0L

    private fun refreshSoon(force: Boolean = false) {
        val service = sorting
        val now = System.currentTimeMillis()
        if (!force && refreshedFor === service && now - refreshedAt < REFRESH_MS) return
        if (!refreshing.compareAndSet(false, true)) return
        thread(isDaemon = true, name = "search-refresh") {
            try {
                service.refreshSearch()
            } catch (e: Exception) {
                // The index stays as it was; the next search tries again.
            } finally {
                refreshedFor = service
                refreshedAt = System.currentTimeMillis()
                refreshing.set(false)
            }
        }
    }

    private fun hit(h: SearchIndex.Hit) = SearchHitDto(h.path, h.name, h.folder, h.to, h.memberNames, h.head, h.year, h.type)

    private fun preview(path: String): PreviewDto {
        if (!sorting.isInChosenFolders(path)) return PreviewDto("none", reason = "NOT_ALLOWED")
        val file = File(path)
        if (!file.isFile) return PreviewDto("none", reason = "GONE")
        Previews.picture(file)?.let { p ->
            return PreviewDto(
                "image", "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(p.jpeg), p.width, p.height, p.pages,
            )
        }
        sorting.keptText(path)?.takeIf { it.isNotBlank() }?.let { return PreviewDto("text", text = it) }
        return PreviewDto("none", reason = "NO_PREVIEW")
    }

    fun install(route: Route) = with(route) {
        // ---- search
        post("/api/search") {
            val body = call.body<SearchRequestDto>() ?: return@post
            refreshSoon()
            val index = io { sorting.search }
            val page = io {
                index.search(
                    body.q.take(MAX_QUERY),
                    SearchIndex.Filter(body.memberId?.ifBlank { null }, body.head?.ifBlank { null }, body.year?.ifBlank { null }, body.type?.ifBlank { null }),
                    body.page,
                )
            }
            call.send(SearchPageDto(page.hits.map { hit(it) }, page.total, page.page, page.pages, index.count(), refreshing.get(), index.usable))
        }
        get("/api/search/facets") {
            val f = io { sorting.search.facets() }
            call.send(SearchFacetsDto(f.members.map { SearchMemberDto(it.first, it.second) }, f.heads, f.years, f.types))
        }
        get("/api/search/status") {
            val index = io { sorting.search }
            call.send(SearchStatusDto(index.count(), refreshing.get(), index.usable))
        }
        post("/api/search/refresh") {
            refreshSoon(force = true)
            call.send(OkDto(true))
        }

        // ---- previews: made on request, from memory, never saved
        post("/api/preview") {
            val body = call.body<PathOnlyDto>() ?: return@post
            call.send(
                try {
                    io { preview(body.path) }
                } catch (e: Exception) {
                    PreviewDto("none", reason = "NO_PREVIEW")
                },
            )
        }

        // ---- demo data
        get("/api/demo") { call.send(ctx.demo.state()) }
        post("/api/demo/load") {
            val refused = ctx.demo.load()
            call.send(OkDto(refused.isEmpty(), refused))
        }
        post("/api/demo/leave") {
            val refused = io { ctx.demo.leave() }
            call.send(OkDto(refused.isEmpty(), refused))
        }
    }

    private suspend fun <T> io(work: suspend () -> T): T = withContext(Dispatchers.IO) { work() }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }

    private suspend inline fun <reified T : Any> ApplicationCall.body(): T? = try {
        receive<T>()
    } catch (e: Exception) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
        null
    }

    private companion object {
        const val REFRESH_MS = 20_000L
        const val MAX_QUERY = 200
    }
}
