package com.familyvault.web.app

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SelfTestRunner
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.file.Files
import java.nio.file.Paths
import kotlin.system.exitProcess

fun main(args: Array<String>) {
    if (args.contains("--self-test")) {
        exitProcess(selfTest(args))
    }
    // Prompt 10: run by the Windows uninstaller. Asks about the data; never starts the app.
    if (args.contains(Uninstall.FLAG)) {
        exitProcess(Uninstall.main(args))
    }

    val paths = AppPaths.default().ensureCreated()
    // Must be set before the first log line, so logback writes into the app data folder.
    System.setProperty("fv.logDir", paths.logs.toString())

    // Started by Windows' daily task (Prompt 8): scan quietly, then quit, unless the owner opens it meanwhile.
    val scheduled = args.contains(familyvault.core.ScheduledScan.FLAG)
    // Prompt 10: started by "Start with Windows": the tray icon only, no browser window.
    val background = args.contains(familyvault.core.StartWithWindows.FLAG)
    val runtime = when (val result = AppRuntime.start(paths, FolderDialog.orNull(), scheduled)) {
        is AppRuntime.StartResult.AlreadyRunning -> exitProcess(0) // the first copy opens the browser, or scans
        is AppRuntime.StartResult.Started -> result.runtime
    }

    val opened = java.util.concurrent.atomic.AtomicBoolean(false)
    val open = {
        opened.set(true)
        Browser.open(runtime.browserAddress())
    }
    lateinit var tray: Tray
    val quit = {
        tray.hide()
        runtime.close()
        exitProcess(0)
    }
    tray = Tray(onOpen = { open() }, onQuit = quit)
    Runtime.getRuntime().addShutdownHook(Thread({ runtime.close() }, "shutdown"))

    val scan = { runtime.server.context.startScheduledScan() }
    runtime.watchOpenRequests(onRequest = { open() }, onScan = { scan() })
    tray.show()
    if (scheduled) {
        Thread({
            runtime.server.context.runScheduledScan()
            if (!opened.get()) quit()
        }, "scheduled-scan").apply { isDaemon = true; start() }
    } else if (!background) {
        open()
    }
    // The web server's threads keep the app running until "Quit".
}

/**
 * Used by CI on the packaged app: starts everything except the tray and browser in a fresh
 * temporary data folder, checks it, stops, and returns 0 when all is well.
 * Optional `--report=<file>` writes the counts (no paths, no text) to that file.
 */
private fun selfTest(args: Array<String>): Int {
    val report = StringBuilder()
    var ok = true
    fun line(name: String, passed: Boolean, detail: Any) {
        report.append(if (passed) "PASS " else "FAIL ").append(name).append(' ').append(detail).append('\n')
        ok = ok && passed
    }
    val dir = Files.createTempDirectory("fv-self-test")
    val paths = AppPaths(dir.resolve("FamilyVaultWeb")).ensureCreated()
    System.setProperty("fv.logDir", paths.logs.toString())
    try {
        val result = AppRuntime.start(paths)
        val runtime = (result as? AppRuntime.StartResult.Started)?.runtime
        line("started", runtime != null, if (runtime != null) 1 else 0)
        if (runtime != null) {
            runtime.use { rt ->
                line("port", rt.port > 0, if (rt.port > 0) 1 else 0)
                val canConnect = try {
                    Socket().use { s ->
                        s.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), rt.port), 2_000)
                    }
                    true
                } catch (_: Exception) {
                    false
                }
                line("loopbackConnect", canConnect, if (canConnect) 1 else 0)
                // offline-proof:deny-list-start (checks that Java's web client is NOT bundled)
                val httpModule = ModuleLayer.boot().findModule("java.net.http").isPresent
                // offline-proof:deny-list-end
                line("noJavaWebClientModule", !httpModule, if (httpModule) 1 else 0)
                val checks = SelfTestRunner(rt.server.context.selfTests()).runAll()
                checks.forEach { line("diagnostics.${it.id}", it.passed, it.count) }
            }
        }
    } catch (e: Exception) {
        // Only the kind of error, never its message (it could hold a path; rule 5).
        line("noCrash", false, e.javaClass.simpleName)
    } finally {
        dir.toFile().deleteRecursively()
    }
    args.firstOrNull { it.startsWith("--report=") }?.let {
        Files.writeString(Paths.get(it.removePrefix("--report=")), report.toString())
    }
    print(report)
    return if (ok) 0 else 1
}
