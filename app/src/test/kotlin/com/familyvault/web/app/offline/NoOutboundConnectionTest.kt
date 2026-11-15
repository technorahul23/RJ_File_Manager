package com.familyvault.web.app.offline

import com.familyvault.web.app.AppRuntime
import com.familyvault.web.app.LoopbackHttp
import com.familyvault.web.core.AppPaths
import java.net.InetAddress
import java.net.UnknownHostException
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

/**
 * Offline proof (c): while the app starts, serves every page and runs Diagnostics, it makes
 * no connection to any computer other than this one.
 */
class NoOutboundConnectionTest {

    @BeforeTest
    fun setUp() {
        NetworkGuard.reset()
        NetworkGuard.installProxyGuard()
    }

    @AfterTest
    fun tearDown() {
        NetworkGuard.removeProxyGuard()
    }

    @Test
    fun `the guard itself works`() {
        // Proves the name-lookup guard is installed: this lookup must be refused without
        // touching the network.
        assertFailsWith<UnknownHostException> { InetAddress.getByName(NetworkGuard.SELF_CHECK_NAME) }
        assertTrue(NetworkGuard.resolverInstalled.get(), "the name-lookup guard is not installed")
        assertEquals(1, NetworkGuard.selfCheckHits.get())
        // And the proxy guard records an outside web address (nothing is opened).
        java.net.ProxySelector.getDefault().select(java.net.URI("https", "example.invalid", "/", null))
        assertEquals(1, NetworkGuard.violations.size)
        NetworkGuard.reset()
        // The connection table can be read and sees this process.
        if (ConnectionTable.isWindows) assertTrue(ConnectionTable.read().isNotEmpty())
    }

    @Test
    fun `app makes no outbound connection`() {
        val watcher = if (ConnectionTable.isWindows) ConnectionTable.Watcher() else null
        try {
            val paths = AppPaths(Files.createTempDirectory("fv-offline-c").resolve("FamilyVaultWeb"))
            val rt = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
            rt.use {
                val port = rt.port
                val first = LoopbackHttp.get(port, rt.browserAddress().removePrefix("http://127.0.0.1:$port"))
                assertEquals(302, first.status)
                val cookie = first.header("Set-Cookie")!!.substringBefore(';')

                val home = LoopbackHttp.get(port, "/", cookie)
                assertEquals(200, home.status)
                // Every file the page loads.
                val assets = Regex("""(?:src|href)="(/[^"]+)"""").findAll(home.body).map { it.groupValues[1] }.toList()
                assertTrue(assets.isNotEmpty())
                assets.forEach { assertEquals(200, LoopbackHttp.get(port, it, cookie).status, it) }
                for (page in listOf("/review", "/duplicates", "/settings", "/settings/diagnostics")) {
                    assertEquals(200, LoopbackHttp.get(port, page, cookie).status, page)
                }
                assertEquals(200, LoopbackHttp.get(port, "/api/health", cookie).status)
                val diag = LoopbackHttp.get(port, "/api/diagnostics", cookie)
                assertEquals(200, diag.status)
                assertTrue(!diag.body.contains("\"passed\":false"), diag.body)

                // A second start asks this copy to open the browser (file-based, no network).
                AppRuntime.start(paths)

                // Keep the app busy for a few seconds so Windows' table is read many times.
                val until = System.currentTimeMillis() + 4_000
                while (System.currentTimeMillis() < until) {
                    assertEquals(200, LoopbackHttp.get(port, "/api/diagnostics", cookie).status)
                    Thread.sleep(100)
                }
            }
        } finally {
            watcher?.close()
        }

        assertEquals(emptyList(), NetworkGuard.violations.toList(), "name lookups or web addresses outside this PC")
        if (watcher != null) {
            assertTrue(watcher.samples.get() >= 5, "the connection table was read only ${watcher.samples.get()} times")
            assertEquals(emptyList(), watcher.outside.toList(), "connections to another computer")
            println("Offline proof (c): ${watcher.samples.get()} snapshots of Windows' connection table, 0 connections outside this PC; 0 outside name lookups.")
        } else {
            println("Offline proof (c): 0 outside name lookups (connection table part skipped: not Windows).")
        }
    }
}
