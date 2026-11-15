package com.familyvault.web.app.offline

import java.io.Closeable
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Reads Windows' own table of TCP connections (netstat) for this process. */
object ConnectionTable {
    data class Entry(val localHost: String, val localPort: Int, val remoteHost: String, val remotePort: Int, val state: String, val pid: Long)

    val isWindows: Boolean = System.getProperty("os.name").lowercase().contains("windows")
    val ownPid: Long = ProcessHandle.current().pid()

    fun read(): List<Entry> = listOf("TCP", "TCPv6").flatMap { proto ->
        val p = ProcessBuilder("netstat", "-ano", "-p", proto).redirectErrorStream(true).start()
        val text = p.inputStream.bufferedReader().readText()
        p.waitFor()
        text.lines().mapNotNull(::parse)
    }

    fun ownEntries(): List<Entry> = read().filter { it.pid == ownPid }

    internal fun parse(line: String): Entry? {
        val cols = line.trim().split(Regex("\\s+"))
        if (cols.size < 5 || !cols[0].startsWith("TCP")) return null
        val (lh, lp) = splitAddress(cols[1]) ?: return null
        val (rh, rp) = splitAddress(cols[2]) ?: return null
        val pid = cols.last().toLongOrNull() ?: return null
        return Entry(lh, lp, rh, rp, cols[3], pid)
    }

    private fun splitAddress(s: String): Pair<String, Int>? {
        val i = s.lastIndexOf(':')
        if (i <= 0) return null
        val port = s.substring(i + 1).toIntOrNull() ?: 0
        return s.substring(0, i).trim('[', ']').lowercase() to port
    }

    fun isLoopback(host: String): Boolean =
        host.startsWith("127.") || host == "::1" || host == "::ffff:127.0.0.1"

    /** "No far end" (a listening socket) or this PC's loopback. */
    fun isLocalOrNone(host: String): Boolean =
        isLoopback(host) || host == "0.0.0.0" || host == "::" || host == "*"

    /** Polls the table in the background and records any connection to another computer. */
    class Watcher(private val everyMillis: Long = 100) : Closeable {
        private val running = AtomicBoolean(true)
        val samples = AtomicInteger()
        val outside: MutableList<Entry> = java.util.Collections.synchronizedList(mutableListOf())

        private val thread = Thread({
            while (running.get()) {
                try {
                    ownEntries().filter { !isLocalOrNone(it.remoteHost) }.forEach { outside += it }
                    samples.incrementAndGet()
                    Thread.sleep(everyMillis)
                } catch (_: InterruptedException) {
                    return@Thread
                }
            }
        }, "connection-table-watcher").apply { isDaemon = true; start() }

        override fun close() {
            running.set(false)
            thread.interrupt()
            thread.join(5_000)
        }
    }
}
