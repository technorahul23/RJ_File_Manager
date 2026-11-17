package com.familyvault.web.app

import com.familyvault.web.core.AppPaths
import java.io.Closeable
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Only one copy of the app runs. The first copy holds a lock on app.lock in the app data
 * folder. A second copy cannot get the lock, so it leaves a small "open.request" file and
 * quits; the first copy sees the file and opens the browser.
 *
 * No network is used for this, and the session token never touches the disk.
 */
class SingleInstance(private val paths: AppPaths) : Closeable {
    private var channel: FileChannel? = null
    private var lock: FileLock? = null
    private val watching = AtomicBoolean(false)
    private var watcher: Thread? = null

    /** True when this is the first copy. */
    fun tryAcquire(): Boolean {
        val ch = FileChannel.open(paths.lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE)
        val l = try {
            ch.tryLock()
        } catch (_: OverlappingFileLockException) {
            null // Another copy inside this same Java process (tests).
        }
        if (l == null) {
            ch.close()
            return false
        }
        channel = ch
        lock = l
        // A request left over from before is old news.
        Files.deleteIfExists(paths.openRequestFile)
        Files.deleteIfExists(paths.scanRequestFile)
        return true
    }

    /** Called by the second copy: asks the first copy to open the browser. */
    fun requestOpen() = request(paths.openRequestFile)

    /** Called by a copy Windows' daily task started (Prompt 8): asks the first copy to do the scheduled scan. */
    fun requestScan() = request(paths.scanRequestFile)

    private fun request(file: java.nio.file.Path) {
        val tmp = Files.createTempFile(paths.root, "request", ".tmp")
        Files.writeString(tmp, System.currentTimeMillis().toString())
        Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Called by the first copy: runs [onRequest] each time a second copy starts, [onScan] when the daily task asks for a scan. */
    fun watchOpenRequests(onScan: () -> Unit = {}, onRequest: () -> Unit) {
        if (!watching.compareAndSet(false, true)) return
        watcher = Thread({
            while (watching.get()) {
                try {
                    if (Files.deleteIfExists(paths.openRequestFile)) onRequest()
                    if (Files.deleteIfExists(paths.scanRequestFile)) onScan()
                    Thread.sleep(POLL_MILLIS)
                } catch (_: InterruptedException) {
                    return@Thread
                } catch (_: Exception) {
                    // Keep watching; a locked file is retried on the next round.
                }
            }
        }, "open-request-watcher").apply { isDaemon = true; start() }
    }

    override fun close() {
        watching.set(false)
        watcher?.interrupt()
        watcher = null
        lock?.release()
        lock = null
        channel?.close()
        channel = null
    }

    companion object {
        const val POLL_MILLIS = 400L
    }
}
