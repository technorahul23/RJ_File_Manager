package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files
import java.time.LocalDate

/**
 * Diagnostics lines for the scheduled scan (Prompt 8). Nothing is put in the real Task
 * Scheduler here: a stand-in takes the task. Counts only (rule 5):
 * - scheduleTask: the task says daily, idle first, not on battery, stop on battery, no raised
 *   rights, and starts the app with the scan flag (6 of 6);
 * - scheduleNeedsOk: tasks made without the owner's OK, or not made with it (should be none);
 * - scheduledRun: a scan on made-up documents plans them and moves nothing (2 of 2).
 */
object ScheduleChecks {

    class Run(val taskParts: Int, val withoutOk: Int, val withOk: Int, val scan: Int, val notes: List<String> = emptyList())

    /** Keeps the task in memory instead of in Windows. */
    class FakeTasks : ScheduledScan.Tasks {
        val made = linkedMapOf<String, String>()
        var creates = 0
        override fun query(name: String): String? = made[name]
        override fun create(name: String, xmlFile: File): Boolean {
            creates++
            val bytes = xmlFile.readBytes()
            made[name] = String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE)
            return true
        }
        override fun delete(name: String): Boolean = made.remove(name) != null
    }

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-schedule").toRealPath().toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(WatchChecks.NoOcr)) }, holdingRootFor = { File(root, "Holding") }
        )
        try {
            val notes = mutableListOf<String>()
            val exe = File(root, "Family Vault.exe").apply { writeText("stand-in") }
            val xml = ScheduledScan.taskXml(exe, 13, LocalDate.of(2026, 1, 1))
            val parts = listOf(
                "<DaysInterval>1</DaysInterval>", "<RunOnlyIfIdle>true</RunOnlyIfIdle>", "<DisallowStartIfOnBatteries>true</DisallowStartIfOnBatteries>",
                "<StopIfGoingOnBatteries>true</StopIfGoingOnBatteries>", "<RunLevel>LeastPrivilege</RunLevel>", "<Arguments>${ScheduledScan.FLAG}</Arguments>"
            ).count { xml.contains(it) }

            val tasks = FakeTasks()
            val schedule = ScheduledScan(File(root, "app"), { exe }, tasks)
            schedule.create("")
            schedule.create("made-up-token")
            val without = tasks.creates
            val plan = schedule.prepare(13)
            val made = if (schedule.create(plan.token).isEmpty() && schedule.state().let { it.exists && it.hour == 13 && it.pointsHere }) tasks.creates - without else 0
            if (made != 1) notes += "made:$made:${tasks.made.size}"

            val docs = File(root, "docs").apply { mkdirs() }
            val destination = File(root, "Sorted").apply { mkdirs() }
            SortSamples.addMembers(service)
            check(service.settings.addScanFolder(docs) == null && service.settings.setDestination(destination) == null) { "folders not saved" }
            val files = SortSamples.FILED.filter { it.name in setOf("bank", "power") }.map { it.write(docs) }
            val shas = files.associate { it.path to sha256Of(it) }
            schedule.run(service)
            val planned = service.plan().count { it.path in shas }
            val untouched = files.all { it.isFile && sha256Of(it) == shas[it.path] } && destination.walkTopDown().none { it.isFile }
            val scan = listOf(planned == 2, untouched).count { it }
            if (scan < 2) notes += "scan:$planned:$untouched:${schedule.state().lastProblem}"
            return Run(parts, without, made, scan, notes)
        } finally {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("scheduleTask") { it.taskParts to 6 },
            line("scheduleNeedsOk") { (it.withoutOk + (1 - it.withOk)) to 0 },
            line("scheduledRun") { it.scan to 2 }
        )
    }
}
