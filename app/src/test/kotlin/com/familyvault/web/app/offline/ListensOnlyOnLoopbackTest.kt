package com.familyvault.web.app.offline

import com.familyvault.web.app.AppRuntime
import com.familyvault.web.core.AppPaths
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.Socket
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.test.fail

/** Offline proof (b): the started app listens on 127.0.0.1 only. */
class ListensOnlyOnLoopbackTest {

    @Test
    fun `app listens only on 127_0_0_1`() {
        val paths = AppPaths(Files.createTempDirectory("fv-offline-b").resolve("FamilyVaultWeb"))
        val rt = (AppRuntime.start(paths) as AppRuntime.StartResult.Started).runtime
        rt.use {
            val port = rt.port
            assertTrue(port > 0)

            // 1. What the server itself reports.
            val diag = rt.server.context.selfTests().first { it.id == "loopbackOnly" }.run()
            assertTrue(diag.passed, "server reports a non-loopback address")

            // 2. What Windows reports: every listening socket on the app's port is 127.0.0.1.
            if (ConnectionTable.isWindows) {
                val listening = ConnectionTable.ownEntries().filter { it.state == "LISTENING" && it.localPort == port }
                assertTrue(listening.isNotEmpty(), "Windows shows no listening socket for the app")
                listening.forEach {
                    assertEquals("127.0.0.1", it.localHost, "the app listens on ${it.localHost}")
                }
                val wideOpen = ConnectionTable.ownEntries()
                    .filter { it.state == "LISTENING" && (it.localHost == "0.0.0.0" || it.localHost == "::") }
                assertEquals(0, wideOpen.size, "this process listens on every network card: $wideOpen")
                println("Offline proof (b): ${listening.size} listening socket(s), all on 127.0.0.1; 0 on all network cards.")
            } else {
                println("Offline proof (b): netstat part skipped (not Windows).")
            }

            // 3. Knocking on this PC's own network addresses is refused.
            val ownAddresses = NetworkInterface.networkInterfaces().toList()
                .filter { runCatching { it.isUp && !it.isLoopback }.getOrDefault(false) }
                .flatMap { it.inetAddresses.toList() }
                .filter { !it.isLoopbackAddress && !it.isLinkLocalAddress }
            ownAddresses.forEach { addr ->
                try {
                    Socket().use { s -> s.connect(InetSocketAddress(addr, port), 1_000) }
                    fail("The app answered on a network address")
                } catch (_: java.io.IOException) {
                    // Refused or timed out: correct.
                }
            }
            println("Offline proof (b): ${ownAddresses.size} network address(es) of this PC refused the connection.")
        }
    }
}
