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
        return true
    }

    /** Called by the second copy: asks the first copy to open the browser. */
    fun requestOpen() {
        val tmp = Files.createTempFile(paths.root, "open", ".tmp")
        Files.writeString(tmp, System.currentTimeMillis().toString())
        Files.move(tmp, paths.openRequestFile, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    /** Called by the first copy: runs [onRequest] each time a second copy starts. */
    fun watchOpenRequests(onRequest: () -> Unit) {
        if (!watching.compareAndSet(false, true)) return
        watcher = Thread({
            while (watching.get()) {
                try {
                    if (Files.deleteIfExists(paths.openRequestFile)) onRequest()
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
