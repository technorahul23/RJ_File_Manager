package familyvault.core

import java.io.File
import java.nio.file.Files
import java.time.LocalDate
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: the scheduled scan's Windows task, with a stand-in for Task Scheduler. */
class ScheduledScanTest {
    private val root: File = Files.createTempDirectory("fv-schedule-test").toFile()
    private val exe = File(root, "Program & Files/Family Vault.exe").apply { parentFile.mkdirs(); writeText("stand-in") }
    private val tasks = ScheduleChecks.FakeTasks()

    @AfterTest
    fun cleanUp() {
        root.deleteRecursively()
    }

    @Test
    fun `the Diagnostics lines pass`() {
        val r = ScheduleChecks.run()
        assertEquals(6, r.taskParts, "scheduleTask ${r.notes}")
        assertEquals(0, r.withoutOk, "scheduleNeedsOk ${r.notes}")
        assertEquals(1, r.withOk, "scheduleNeedsOk ${r.notes}")
        assertEquals(2, r.scan, "scheduledRun ${r.notes}")
    }

    @Test
    fun `a token works once, and the task file is not kept`() {
        val s = ScheduledScan(File(root, "app"), { exe }, tasks)
        val plan = s.prepare(7)
        assertTrue(plan.command.contains(ScheduledScan.FLAG))
        assertEquals("", s.create(plan.token))
        assertEquals(ScheduledScan.NO_OK, s.create(plan.token))
        assertEquals(1, tasks.creates)
        assertFalse(File(root, "app/schedule/task.xml").exists())
        val state = s.state()
        assertTrue(state.exists && state.pointsHere)
        assertEquals(7, state.hour)
    }

    @Test
    fun `not the installed app, or a wrong hour - nothing to create`() {
        assertEquals(ScheduledScan.NOT_INSTALLED, ScheduledScan(File(root, "app"), { null }, tasks).prepare(7).refused)
        assertEquals(ScheduledScan.BAD_HOUR, ScheduledScan(File(root, "app"), { exe }, tasks).prepare(24).refused)
        assertEquals(0, tasks.creates)
    }

    @Test
    fun `remove deletes only the app's own task`() {
        tasks.made["Another program's task"] = "<Task/>"
        val s = ScheduledScan(File(root, "app"), { exe }, tasks)
        assertEquals("", s.create(s.prepare(9).token))
        assertEquals("", s.remove())
        assertEquals(setOf("Another program's task"), tasks.made.keys)
        assertEquals(ScheduledScan.NOT_REMOVED, s.remove())
    }

    @Test
    fun `a program path with special characters is written safely and read back`() {
        val xml = ScheduledScan.taskXml(exe, 0, LocalDate.of(2026, 3, 1))
        assertTrue(xml.contains("Program &amp; Files"))
        assertEquals(exe.path, ScheduledScan.commandOf(xml))
        assertEquals(0, ScheduledScan.hourOf(xml))
    }
}
