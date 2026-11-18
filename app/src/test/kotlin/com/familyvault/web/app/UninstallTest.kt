package com.familyvault.web.app

import com.familyvault.web.core.AppPaths
import familyvault.core.ScheduleChecks
import familyvault.core.ScheduledScan
import familyvault.core.StartWithWindows
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Prompt 10: what the uninstaller runs. Stand-ins for the registry, Task Scheduler, the Holding
 * folders and the Recycle Bin; a made-up data folder in a temporary place. Nothing real is touched.
 */
class UninstallTest {

    private class Env : AutoCloseable {
        val root: File = Files.createTempDirectory("fv-uninstall").toFile()
        val paths = AppPaths(root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
        val data: File = paths.root.toFile()
        val startup = StartWithWindows.FakeRegistry().apply { value = "\"C:\\made up\\Family Vault.exe\" --background" }
        val tasks = ScheduleChecks.FakeTasks().apply { made[ScheduledScan.TASK_NAME] = "<Task/>" }
        val recycled = mutableListOf<File>()
        var asked: Uninstall.Question? = null
        var told: Uninstall.Outcome? = null

        fun run(quiet: Boolean = false, tick: Boolean, held: Int = 0, binTakes: Boolean = true) = Uninstall.run(
            paths, quiet,
            ask = { asked = it; tick },
            tell = { o, _ -> told = o },
            startup = startup, tasks = tasks, heldFiles = { held },
            recycle = { recycled += it; binTakes },
        )

        override fun close() {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a silent uninstall removes start with windows and the daily task, and keeps the data without asking`() = Env().use { env ->
        assertEquals(Uninstall.Outcome.KEPT, env.run(quiet = true, tick = true))
        assertNull(env.startup.value)
        assertTrue(env.tasks.made.isEmpty())
        assertNull(env.asked, "a silent uninstall asks nothing")
        assertTrue(env.recycled.isEmpty())
        assertTrue(env.data.isDirectory)
    }

    @Test
    fun `the data is kept unless the owner ticks remove my data`() = Env().use { env ->
        assertEquals(Uninstall.Outcome.KEPT, env.run(tick = false))
        assertEquals(0, env.asked?.heldFiles)
        assertTrue(env.recycled.isEmpty())
        assertNull(env.startup.value, "start with windows goes either way")
    }

    @Test
    fun `ticked, the data folder goes to the recycle bin`() = Env().use { env ->
        assertEquals(Uninstall.Outcome.REMOVED, env.run(tick = true))
        assertEquals(listOf(env.data), env.recycled)
        assertEquals(Uninstall.Outcome.REMOVED, env.told)
    }

    @Test
    fun `nothing is removed when the recycle bin cannot take it`() = Env().use { env ->
        assertEquals(Uninstall.Outcome.KEPT_NO_BIN, env.run(tick = true, binTakes = false))
        assertTrue(env.data.isDirectory)
    }

    @Test
    fun `nothing is removed while files are in a holding area`() = Env().use { env ->
        assertEquals(Uninstall.Outcome.KEPT_HELD, env.run(tick = true, held = 3))
        assertEquals(3, env.asked?.heldFiles)
        assertTrue(env.recycled.isEmpty())
    }

    @Test
    fun `nothing is removed while the app is still running`() = Env().use { env ->
        val running = SingleInstance(env.paths)
        assertTrue(running.tryAcquire())
        try {
            assertEquals(Uninstall.Outcome.KEPT_RUNNING, env.run(tick = true))
            assertTrue(env.recycled.isEmpty())
        } finally {
            running.close()
        }
    }

    @Test
    fun `with no data folder nothing is asked`() = Env().use { env ->
        env.data.deleteRecursively()
        assertEquals(Uninstall.Outcome.KEPT, env.run(tick = true))
        assertNull(env.asked)
        assertFalse(env.data.exists())
    }
}
