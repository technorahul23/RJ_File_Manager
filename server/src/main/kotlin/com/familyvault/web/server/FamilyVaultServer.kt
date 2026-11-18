package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.CoreSelfTests
import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.SelfTestRunner
import com.familyvault.web.core.SessionToken
import com.familyvault.web.core.selfTest
import io.ktor.http.ContentType
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.defaultForFilePath
import io.ktor.serialization.kotlinx.json.json
import io.ktor.server.application.Application
import io.ktor.server.application.ApplicationCallPipeline
import io.ktor.server.application.install
import io.ktor.server.engine.EmbeddedServer
import io.ktor.server.engine.embeddedServer
import io.ktor.server.netty.Netty
import io.ktor.server.netty.NettyApplicationEngine
import io.ktor.server.plugins.contentnegotiation.ContentNegotiation
import io.ktor.server.request.httpMethod
import io.ktor.server.request.path
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.runBlocking
import java.net.InetAddress
import java.util.Properties
import java.util.ResourceBundle

/** Everything the web server needs. The port is known only after the server has started. */
class ServerContext(
    val paths: AppPaths,
    val token: SessionToken,
    val port: () -> Int,
    /** Addresses the server is listening on, for the Diagnostics check. */
    val boundHosts: () -> List<String>,
    val version: String = appVersion(),
    /**
     * "Select folder": opens a folder dialog on this PC and returns what the owner picked, or
     * null when cancelled. Null here when no dialog can be shown (tests, the packaged self-test).
     * The page never sends a folder itself (docs/SPEC.md section 2).
     */
    val pickFolder: (() -> java.io.File?)? = null,
    /** How sorting is made. Tests pass one with a Holding folder of its own. */
    private val makeSorting: (familyvault.core.AppContext) -> familyvault.core.SortService = { familyvault.core.SortService.forApp(it) },
    /** How the demo's sorting is made (Prompt 7): its own data folder and its own Holding folder. */
    internal val makeDemo: (familyvault.core.AppContext, java.io.File) -> familyvault.core.SortService =
        { context, holding -> familyvault.core.SortService.forApp(context) { holding } },
    /** Diagnostics lines from the launcher (the log sanitiser, Prompt 9). */
    private val extraChecks: List<SelfTest> = emptyList(),
) {
    /** One-time codes for the browser address; the token itself never goes in an address (Prompt 9). */
    val launch = LaunchCodes()
    val guard = LocalhostGuard(token, port, launch)

    // The owner's own sorting; watched folders (Prompt 8) are looked at from the moment it exists.
    private fun newSorting() = lazy { makeSorting(familyvault.core.AppContext(paths.root.toFile())).also { it.watch.start() } }

    @Volatile private var sortingLazy = newSorting()

    /**
     * "Lock after idle" (Prompt 9). Its PIN hash is sealed in the owner's own data with a key the
     * recovery passphrase also opens. Made on the first request; when the lock is on, the app
     * starts locked.
     */
    val appLock: familyvault.core.AppLock by lazy {
        val data = paths.root.toFile()
        val ring = familyvault.core.KeyRing(familyvault.core.KeyRing.fileFor(familyvault.core.AppContext(data))) {
            familyvault.core.DpapiBox(it, java.io.File(data, "keys/dpapi"))
        }
        familyvault.core.AppLock(
            familyvault.core.SealedJson(java.io.File(data, "secrets/app-lock.bin"), familyvault.core.RecoverableBox(familyvault.core.AppLock.KEY_ALIAS, ring)),
            { ring.checkPassphrase(it) },
        )
    }

    /** The owner's own data, also while the demo is shown (recovery, Prompt 9). */
    val ownSorting: familyvault.core.SortService get() = sortingLazy.value

    /**
     * Prompt 9: after Unlock or a restore, the owner's sorting is started again so every store is
     * opened with the keys as they are now. Background work carries on from its checkpoints.
     */
    @Synchronized fun restartOwnSorting() {
        val old = sortingLazy
        sortingLazy = newSorting()
        if (old.isInitialized()) runCatching { old.value.close() }
    }

    /**
     * Prompt 9: restores a backup file into this PC's app data with the passphrase alone (a new
     * PC or Windows account). The owner's sorting is stopped first and started again after.
     * Anything made here before is set aside, never deleted ([familyvault.core.VaultBackup.restore]).
     */
    @Synchronized fun restoreBackup(file: java.io.File, passphrase: CharArray): familyvault.core.VaultBackup.Companion.Restored {
        val data = paths.root.toFile()
        val ringFile = familyvault.core.KeyRing.fileFor(familyvault.core.AppContext(data))
        val keys = java.io.File(data, "keys/dpapi")
        val old = sortingLazy
        if (old.isInitialized()) runCatching { old.value.close() }
        try {
            return java.io.FileInputStream(file).use {
                familyvault.core.VaultBackup.restore(it, passphrase, data, ringFile) { alias -> familyvault.core.DpapiBox(alias, keys) }
            }
        } finally {
            familyvault.core.KeyRing.forget(ringFile)
            sortingLazy = newSorting()
        }
    }

    @Volatile private var demoSorting: familyvault.core.SortService? = null

    /**
     * Sorting into folders (Prompt 4). Made on first use. While the demo data is on (Prompt 7),
     * the demo's own sorting, so every screen works on the made-up files instead.
     */
    val sorting: familyvault.core.SortService get() = demoSorting ?: sortingLazy.value

    /** True while the screens show the made-up demo data. */
    val inDemo: Boolean get() = demoSorting != null

    /** "Load demo data" in Diagnostics. */
    val demo = DemoRunner(this)

    /** Switches the screens to [service] (the demo), or back to the owner's own data with null. */
    @Synchronized internal fun switchDemo(service: familyvault.core.SortService?) {
        val old = demoSorting
        demoSorting = service
        if (old != null && old !== service) old.close()
    }

    /** The first-run guide on Home (Prompt 10). Keeps only "hidden" and "a run has finished". */
    val guide = familyvault.core.FirstRunGuide(paths.settings.resolve(familyvault.core.FirstRunGuide.FILE_NAME).toFile())

    /** "Start with Windows" (Prompt 10): off until the owner switches it on. */
    val startup = familyvault.core.StartWithWindows()

    /** The daily scan and its Windows task (Prompt 8). */
    val schedule = familyvault.core.ScheduledScan(paths.root.toFile())
    private val scanning = java.util.concurrent.atomic.AtomicBoolean(false)
    val isScheduledScanRunning: Boolean get() = scanning.get()

    /** The scheduled scan on the owner's own data (never the demo), in this thread. False when one is already running. */
    fun runScheduledScan(): Boolean {
        if (!scanning.compareAndSet(false, true)) return false
        try {
            return schedule.run(sortingLazy.value)
        } finally {
            scanning.set(false)
        }
    }

    /** The same, in the background. */
    fun startScheduledScan() {
        if (scanning.get()) return
        kotlin.concurrent.thread(isDaemon = true, name = "scheduled-scan") { runScheduledScan() }
    }

    /** Stops the background work when the app quits; the next start carries on from the checkpoints. */
    fun close() {
        switchDemo(null)
        if (sortingLazy.isInitialized()) sortingLazy.value.close()
    }

    fun selfTests(): List<SelfTest> = listOf(
        CoreSelfTests.appFolders(paths),
        selfTest("loopbackOnly") {
            val hosts = boundHosts()
            val outside = hosts.count { !InetAddress.getByName(it).isLoopbackAddress }.toLong()
            SelfTestResult("loopbackOnly", hosts.isNotEmpty() && outside == 0L, outside, 0)
        },
        selfTest("requestChecks") {
            val (rejected, goodAllowed) = guard.selfCheck()
            val bad = LocalhostGuard.BAD_CASES
            SelfTestResult("requestChecks", rejected == bad && goodAllowed, rejected.toLong(), bad.toLong())
        },
        CoreSelfTests.tokenStrength(token),
        CoreSelfTests.noInternetLibraries(),
        selfTest("webPages") {
            val found = if (resource("static/index.html") != null) 1L else 0L
            SelfTestResult("webPages", found == 1L, found, 1)
        },
        CoreSelfTests.javaVersion(),
        familyvault.core.CoreChecks.copiedRules(),
        familyvault.core.CoreChecks.windowsKeys(),
        // The reader: made-up files of every type are read, with real text recognition.
    ) + familyvault.core.ReadChecks.all(paths.root.resolve("tessdata").toFile()) +
        // Sorting: made-up documents are planned, applied and undone in a temporary folder.
        familyvault.core.SortChecks.all() +
        // Duplicates: made-up pictures and papers are found, ranked, removed and put back.
        familyvault.core.DuplicateChecks.all() +
        // Grouping and the optional AI: made-up documents grouped (also with a tiny model), outside
        // addresses refused, and the AI step against a stand-in server on 127.0.0.1.
        familyvault.core.GroupChecks.all() +
        // The screens (Prompt 7): the encrypted search index, previews and the demo files.
        familyvault.core.ScreenChecks.all() +
        // Extra tools (Prompt 8): the junk finder on made-up files.
        familyvault.core.JunkChecks.all() +
        // Photo clean-up: made-up blurry, screenshot and forwarded pictures.
        familyvault.core.PhotoChecks.all() +
        // Watch folders: new made-up documents planned, applied only where allowed, as copies.
        familyvault.core.WatchChecks.all() +
        // Scheduled scan: the Windows task's conditions, made only with the owner's OK; a scan that moves nothing.
        familyvault.core.ScheduleChecks.all() +
        // Disk map: made-up files of known sizes add up by folder and by kind.
        familyvault.core.DiskMapChecks.all() +
        // Searchable copies: a made-up scanned page gets a copy with a text layer; the original stays.
        familyvault.core.SearchableChecks.all(paths.root.resolve("tessdata").toFile()) +
        // Rename templates: made-up documents get the pattern's names, never a long number, copies keep theirs.
        familyvault.core.RenameChecks.all() +
        // Export: the summary and the duplicate plan hold counts only, never a name or a folder.
        ExportChecks.all() +
        // Prompt 9: a made-up error with a path, a name and a card number comes out with none of them.
        familyvault.core.CrashTextChecks.all() +
        // Recovery: the passphrase, Unlock without the Windows keys, a backup file on a "new PC".
        familyvault.core.RecoveryChecks.all() +
        // Password PDFs: a made-up locked statement is unlocked with its password and sorted as chosen.
        familyvault.core.PdfPasswordChecks.all() +
        // Lock after idle: a made-up clock; it locks after the minutes, opens with the PIN, makes wrong tries wait.
        familyvault.core.AppLockChecks.all() +
        // Sealed lists: the reading job's lists and the unlocked copies' index show no file or folder name on disk.
        familyvault.core.SealedListChecks.all() +
        // Prompt 10: the first-run guide's five steps, and "Start with Windows" on a stand-in registry.
        listOf(familyvault.core.FirstRunGuide.check(), familyvault.core.StartWithWindows.check()) + extraChecks

    companion object {
        fun appVersion(): String {
            val p = Properties()
            ServerContext::class.java.classLoader.getResourceAsStream("familyvault-version.properties")?.use { p.load(it) }
            return p.getProperty("version") ?: "1.0.0"
        }

        internal fun resource(name: String) = ServerContext::class.java.classLoader.getResource(name)

        /** Reads a file bundled inside the app (never from the network). */
        internal fun readResource(name: String): ByteArray? =
            ServerContext::class.java.classLoader.getResourceAsStream(name)?.use { it.readBytes() }
    }
}

/** Content Security Policy: only this app's own address (docs/SPEC.md section 9). */
const val CONTENT_SECURITY_POLICY =
    "default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data: blob:; " +
        "font-src 'self'; connect-src 'self'; object-src 'none'; frame-ancestors 'none'; " +
        "base-uri 'none'; form-action 'self'"

fun Application.familyVaultModule(ctx: ServerContext) {
    install(ContentNegotiation) { json() }

    val messages = ResourceBundle.getBundle("server-messages")
    val log = org.slf4j.LoggerFactory.getLogger("requests")

    // Prompt 9: an error inside a route never reaches the page or the log with its message (an
    // I/O error's message is the path it failed on). The page gets "failed"; the log gets the
    // error's class and where it happened ([familyvault.core.SafeText]).
    intercept(ApplicationCallPipeline.Monitoring) {
        try {
            proceed()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: io.ktor.server.plugins.BadRequestException) {
            throw e // Ktor answers these itself (400), with no message.
        } catch (e: io.ktor.server.plugins.NotFoundException) {
            throw e
        } catch (e: io.ktor.server.plugins.UnsupportedMediaTypeException) {
            throw e
        } catch (e: Throwable) {
            log.warn("A request failed: {}", familyvault.core.SafeText.of(e))
            val call = context
            if (!call.response.isCommitted) {
                call.response.header(HttpHeaders.CacheControl, "no-store")
                call.respond(HttpStatusCode.InternalServerError, ErrorDto("failed"))
            }
            finish()
        }
    }

    intercept(ApplicationCallPipeline.Plugins) {
        val call = context
        val r = call.response
        r.header("Content-Security-Policy", CONTENT_SECURITY_POLICY)
        r.header("X-Content-Type-Options", "nosniff")
        r.header("X-Frame-Options", "DENY")
        r.header("Referrer-Policy", "no-referrer")
        r.header("Cross-Origin-Opener-Policy", "same-origin")
        r.header("Cross-Origin-Resource-Policy", "same-origin")

        val req = call.request
        val path = req.path()
        val decision = ctx.guard.decide(
            method = req.httpMethod.value,
            path = path,
            host = req.headers[HttpHeaders.Host],
            origin = req.headers[HttpHeaders.Origin],
            secFetchSite = req.headers["Sec-Fetch-Site"],
            queryToken = req.queryParameters["t"],
            cookieToken = req.cookies[ctx.guard.cookieName, CookieEncoding.RAW],
            contentType = req.headers[HttpHeaders.ContentType],
        )
        // Nothing the API answers is kept by the browser (Prompt 9).
        if (path.startsWith("/api/")) r.header(HttpHeaders.CacheControl, "no-store")
        when (decision) {
            LocalhostGuard.Decision.Allow -> {
                // Prompt 9: while locked, only the lock's own questions are answered.
                if (path.startsWith("/api/") && path !in LOCK_OPEN_ROUTES && ctx.appLock.isLocked()) {
                    r.header(HttpHeaders.CacheControl, "no-store")
                    call.respond(HttpStatusCode.Locked, ErrorDto("locked"))
                    finish()
                }
            }
            is LocalhostGuard.Decision.SetCookieAndRedirect -> {
                r.cookies.append(
                    Cookie(
                        name = ctx.guard.cookieName,
                        value = ctx.token.reveal(),
                        encoding = CookieEncoding.RAW,
                        path = "/",
                        httpOnly = true,
                        extensions = mapOf("SameSite" to "Strict"),
                    ),
                )
                r.header(HttpHeaders.CacheControl, "no-store")
                call.respondRedirect(decision.cleanPath, permanent = false)
                finish()
            }
            is LocalhostGuard.Decision.Reject -> {
                r.header(HttpHeaders.CacheControl, "no-store")
                val status = HttpStatusCode.fromValue(decision.status)
                if (path.startsWith("/api/")) {
                    call.respond(status, ErrorDto(decision.reason.name.lowercase()))
                } else {
                    val body = if (decision.status == 401) messages.getString("notSignedIn.body")
                    else messages.getString("blocked.body")
                    call.respondText(
                        "<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><title>" +
                            messages.getString("notSignedIn.title") + "</title></head><body><p>" +
                            body + "</p></body></html>",
                        ContentType.Text.Html,
                        status,
                    )
                }
                finish()
            }
        }
    }

    routing {
        get("/api/health") {
            call.response.header(HttpHeaders.CacheControl, "no-store")
            call.respond(HealthDto("ok", ctx.version))
        }
        get("/api/diagnostics") {
            call.response.header(HttpHeaders.CacheControl, "no-store")
            val results = SelfTestRunner(ctx.selfTests()).runAll()
            call.respond(
                DiagnosticsDto(
                    version = ctx.version,
                    passed = results.count { it.passed },
                    total = results.size,
                    checks = results.map { CheckDto(it.id, it.passed, it.count, it.expected) },
                ),
            )
        }
        SortApi(ctx).install(this)
        DuplicateApi(ctx).install(this)
        GroupApi(ctx).install(this)
        ScreenApi(ctx).install(this)
        JunkApi(ctx).install(this)
        PhotoApi(ctx).install(this)
        WatchApi(ctx).install(this)
        ScheduleApi(ctx).install(this)
        DiskMapApi(ctx).install(this)
        SearchableApi(ctx).install(this)
        RenameApi(ctx).install(this)
        ExportApi(ctx).install(this)
        RecoveryApi(ctx).install(this)
        LockApi(ctx).install(this)
        GuideApi(ctx).install(this)
        get("/api/{...}") {
            call.respond(HttpStatusCode.NotFound, ErrorDto("notFound"))
        }
        post("/api/{...}") {
            call.respond(HttpStatusCode.NotFound, ErrorDto("notFound"))
        }
        // The built web app. Unknown page addresses get index.html so the page router works.
        get("/{path...}") {
            val parts = call.parameters.getAll("path").orEmpty()
            if (parts.any { it == ".." || it.contains('\\') || it.contains(':') }) {
                call.respond(HttpStatusCode.NotFound, "")
                return@get
            }
            val rel = parts.joinToString("/")
            val direct = rel.takeIf { it.isNotEmpty() }?.let { ServerContext.resource("static/$it") }
            val looksLikePage = parts.lastOrNull()?.contains('.') != true
            val name = when {
                direct != null -> rel
                looksLikePage -> "index.html"
                else -> null
            }
            val bytes = name?.let { ServerContext.readResource("static/$it") }
            if (name == null || bytes == null) {
                call.respond(HttpStatusCode.NotFound, "")
                return@get
            }
            call.response.header(
                HttpHeaders.CacheControl,
                if (name.startsWith("assets/")) "private, max-age=31536000, immutable" else "no-store",
            )
            call.respondBytes(bytes, ContentType.defaultForFilePath(name))
        }
    }
}

/**
 * Starts and stops the web server. It listens on 127.0.0.1 only, on a free port chosen by
 * Windows (rule 1).
 */
class FamilyVaultServer(
    private val paths: AppPaths,
    private val token: SessionToken,
    /** See [ServerContext.pickFolder]. */
    pickFolder: (() -> java.io.File?)? = null,
    /** Diagnostics lines from the launcher (the log sanitiser, Prompt 9). */
    extraChecks: List<SelfTest> = emptyList(),
) {
    private var server: EmbeddedServer<NettyApplicationEngine, NettyApplicationEngine.Configuration>? = null

    @Volatile
    var port: Int = -1
        private set

    @Volatile
    private var hosts: List<String> = emptyList()

    val context = ServerContext(paths, token, port = { port }, boundHosts = { hosts }, pickFolder = pickFolder, extraChecks = extraChecks)

    fun start(): Int {
        check(server == null) { "already started" }
        val s = embeddedServer(Netty, host = LOOPBACK, port = 0) { familyVaultModule(context) }
        s.start(wait = false)
        val connectors = runBlocking { s.engine.resolvedConnectors() }
        hosts = connectors.map { it.host }
        port = connectors.first().port
        server = s
        return port
    }

    fun stop() {
        context.close()
        server?.stop(gracePeriodMillis = 200, timeoutMillis = 2_000)
        server = null
    }

    companion object {
        const val LOOPBACK = "127.0.0.1"
    }
}
