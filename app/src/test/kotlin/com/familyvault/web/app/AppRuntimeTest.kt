package com.familyvault.web.app

import com.familyvault.web.core.AppPaths
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AppRuntimeTest {

    @Test
    fun `app data folders are created`() {
        val paths = AppPaths(Files.createTempDirectory("fv-app-test").resolve("FamilyVaultWeb"))
        val rt = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        rt.use {
            for (f in listOf("settings", "database", "logs", "holding-index")) {
                assertTrue(Files.isDirectory(paths.root.resolve(f)), f)
            }
            assertTrue(Files.exists(paths.settingsFile))
        }
    }

    @Test
    fun `second start opens the browser on the first copy`() {
        val paths = AppPaths(Files.createTempDirectory("fv-app-test").resolve("FamilyVaultWeb"))
        val first = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        first.use {
            val opened = CountDownLatch(1)
            first.watchOpenRequests { opened.countDown() }

            val second = AppRuntime.start(paths)
            assertIs<AppRuntime.StartResult.AlreadyRunning>(second)
            assertTrue(opened.await(5, TimeUnit.SECONDS), "the first copy should open the browser")
        }
        // After the first copy quits, a new start works again.
        val again = AppRuntime.start(paths)
        assertIs<AppRuntime.StartResult.Started>(again).runtime.close()
    }

    @Test
    fun `a start by the daily task asks the open copy to scan, not to open the browser`() {
        val paths = AppPaths(Files.createTempDirectory("fv-app-test").resolve("FamilyVaultWeb"))
        val first = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        first.use {
            val scanned = CountDownLatch(1)
            var opened = 0
            first.watchOpenRequests(onScan = { scanned.countDown() }) { opened++ }

            assertIs<AppRuntime.StartResult.AlreadyRunning>(AppRuntime.start(paths, scheduled = true))
            assertTrue(scanned.await(5, TimeUnit.SECONDS), "the first copy should scan")
            assertEquals(0, opened)
        }
    }

    @Test
    fun `browser address goes to this computer only and the token opens the page`() {
        val paths = AppPaths(Files.createTempDirectory("fv-app-test").resolve("FamilyVaultWeb"))
        val rt = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        rt.use {
            val address = rt.browserAddress()
            assertTrue(address.startsWith("http://127.0.0.1:${rt.port}/?t="))
            val first = LoopbackHttp.get(rt.port, address.removePrefix("http://127.0.0.1:${rt.port}"))
            assertEquals(302, first.status)
            val cookie = first.header("Set-Cookie")!!.substringBefore(';')
            val home = LoopbackHttp.get(rt.port, "/", cookie)
            assertEquals(200, home.status)
            assertTrue(home.body.contains("<div id=\"root\">"))
            // Prompt 9: the address holds a one-time code, never the session token.
            val code = address.substringAfter("?t=")
            assertFalse(cookie.endsWith(code), "the address must not hold the session token")
            assertEquals(401, LoopbackHttp.get(rt.port, "/?t=$code").status, "a used address opens nothing")
        }
    }

    @Test
    fun `the server stops when the app quits`() {
        val paths = AppPaths(Files.createTempDirectory("fv-app-test").resolve("FamilyVaultWeb"))
        val rt = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        val port = rt.port
        rt.close()
        val refused = try {
            java.net.Socket().use { it.connect(java.net.InetSocketAddress(java.net.InetAddress.getLoopbackAddress(), port), 1_000) }
            false
        } catch (_: java.io.IOException) {
            true
        }
        assertTrue(refused, "nothing listens on the app's port after Quit")
    }
}
