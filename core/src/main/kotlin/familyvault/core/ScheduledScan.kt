package familyvault.core

import org.json.JSONObject
import java.io.File
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * The scheduled scan (Prompt 8, docs/SPEC.md sections 7 and 11): once a day, while the PC is
 * idle and on mains power, Windows starts the app with [FLAG]; it finds, reads and sorts the
 * files into the plan and looks for duplicates. It never applies the plan, never removes a
 * duplicate and never moves a file: what it found waits for the owner in Review and
 * Duplicates.
 *
 * The Windows Task Scheduler entry is made only with the owner's OK: [prepare] shows exactly
 * what will be created and gives a one-time token; only [create] with that token runs
 * `schtasks`. [remove] deletes only the app's own task, by its fixed name.
 */
class ScheduledScan(
    private val dataDir: File,
    /** The installed app's own program file, or null when this is not the installed app. */
    private val appExe: () -> File? = ::installedExe,
    private val tasks: Tasks = SchTasks,
    private val now: () -> Long = System::currentTimeMillis
) {
    /** Talks to Windows Task Scheduler. Tests pass a stand-in. */
    interface Tasks {
        /** The task's XML as Windows has it, or null when there is no such task. */
        fun query(name: String): String?
        fun create(name: String, xmlFile: File): Boolean
        fun delete(name: String): Boolean
    }

    class State(
        val exists: Boolean,
        /** The hour the task runs (0 to 23), or -1. */
        val hour: Int,
        /** The task starts this copy of the app (not another one installed elsewhere). */
        val pointsHere: Boolean,
        val canCreate: Boolean,
        val lastRunAt: Long,
        val lastFound: Int,
        val lastDuplicateGroups: Int,
        val lastProblem: String
    )

    /** What the owner sees before saying yes. [command] is the program the task starts; shown on screen only. */
    class Plan(val token: String, val name: String, val hour: Int, val command: String, val refused: String)

    private val lastFile = File(dataDir, "schedule/last.json")
    @Volatile private var pending: Pair<String, Long>? = null
    @Volatile private var pendingHour = DEFAULT_HOUR

    fun state(): State {
        val xml = runCatching { tasks.query(TASK_NAME) }.getOrNull()
        val exe = appExe()
        val last = runCatching { JSONObject(lastFile.readText()) }.getOrNull()
        return State(
            exists = xml != null,
            hour = xml?.let { hourOf(it) } ?: -1,
            pointsHere = xml != null && exe != null && commandOf(xml)?.equals(exe.path, ignoreCase = true) == true,
            canCreate = exe != null,
            lastRunAt = last?.optLong("at") ?: 0,
            lastFound = last?.optInt("found") ?: 0,
            lastDuplicateGroups = last?.optInt("groups") ?: 0,
            lastProblem = last?.optString("problem").orEmpty()
        )
    }

    /** The summary before the owner's OK. Creates nothing. */
    fun prepare(hour: Int): Plan {
        if (hour !in 0..23) return Plan("", TASK_NAME, hour, "", BAD_HOUR)
        val exe = appExe() ?: return Plan("", TASK_NAME, hour, "", NOT_INSTALLED)
        val token = UUID.randomUUID().toString()
        pending = token to now()
        pendingHour = hour
        return Plan(token, TASK_NAME, hour, "\"${exe.path}\" $FLAG", "")
    }

    /** Creates (or replaces) the app's own task, with the owner's OK from [prepare]. Empty when done; else why not. */
    fun create(token: String): String {
        pending?.takeIf { it.first == token && token.isNotEmpty() && now() - it.second <= VALID_MS } ?: return NO_OK
        pending = null
        val exe = appExe() ?: return NOT_INSTALLED
        val file = File(dataDir, "schedule/task.xml")
        return try {
            file.parentFile?.mkdirs()
            // Task Scheduler reads its XML files as UTF-16 with a byte-order mark.
            file.writeBytes(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + taskXml(exe, pendingHour, LocalDate.now()).toByteArray(StandardCharsets.UTF_16LE))
            if (tasks.create(TASK_NAME, file) && tasks.query(TASK_NAME) != null) "" else NOT_CREATED
        } catch (e: Exception) {
            NOT_CREATED
        } finally {
            // The file holds the program's folder: it is not kept.
            file.delete()
        }
    }

    /** Removes the app's own task. Nothing else in Task Scheduler is touched. */
    fun remove(): String = if (runCatching { tasks.delete(TASK_NAME) }.getOrDefault(false)) "" else NOT_REMOVED

    /**
     * The scan itself, in this thread: find → read → sort into the plan, then look for
     * duplicates. Nothing is applied, removed or moved. Counts are kept for the screen.
     */
    fun run(sorting: SortService): Boolean {
        var problem = ""
        var found = 0
        var groups = 0
        try {
            if (!sorting.runQuietly()) problem = sorting.problem.ifEmpty { "NOT_FINISHED" }
            found = sorting.found
            if (sorting.duplicates.find() == DuplicateService.Phase.DONE) groups = sorting.duplicates.state()?.groups?.size ?: 0
        } catch (e: Throwable) {
            problem = SafeText.of(e)
        }
        runCatching {
            lastFile.parentFile?.mkdirs()
            // Counts and a time only (rule 5).
            lastFile.writeText(JSONObject().put("at", now()).put("found", found).put("groups", groups).put("problem", problem).toString())
        }
        return problem.isEmpty()
    }

    companion object {
        const val FLAG = "--scheduled-scan"
        const val TASK_NAME = "RJ File Manager\\Daily scan"
        const val DEFAULT_HOUR = 13
        /** Idle this long before it starts. */
        const val IDLE_MINUTES = 10
        private const val VALID_MS = 15 * 60_000L

        const val NOT_INSTALLED = "NOT_INSTALLED"
        const val BAD_HOUR = "BAD_HOUR"
        const val NO_OK = "NO_SUMMARY"
        const val NOT_CREATED = "NOT_CREATED"
        const val NOT_REMOVED = "NOT_REMOVED"

        /** The installed app's own program ("RJ File Manager.exe"); null when run from Java directly (tests, a developer build). */
        fun installedExe(): File? {
            val cmd = ProcessHandle.current().info().command().orElse(null) ?: return null
            val f = File(cmd)
            val name = f.name.lowercase()
            return f.takeIf { it.isFile && name.endsWith(".exe") && name !in setOf("java.exe", "javaw.exe") }
        }

        private fun escape(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

        /**
         * The task: every day at [hour], only after the PC has been idle for [IDLE_MINUTES]
         * (waiting up to 23 hours for that), never on battery and stopped when the PC goes on
         * battery, paused when the owner comes back and restarted when the PC is idle again,
         * started later if the PC was off at that hour, one at a time, for the signed-in owner
         * only and without raised rights.
         */
        fun taskXml(exe: File, hour: Int, today: LocalDate): String = """<?xml version="1.0" encoding="UTF-16"?>
<Task version="1.2" xmlns="http://schemas.microsoft.com/windows/2004/02/mit/task">
  <RegistrationInfo>
    <Description>RJ File Manager looks for new files and duplicates. It only makes a plan: nothing is moved until you say so.</Description>
  </RegistrationInfo>
  <Triggers>
    <CalendarTrigger>
      <StartBoundary>${today}T${"%02d".format(hour)}:00:00</StartBoundary>
      <Enabled>true</Enabled>
      <ScheduleByDay>
        <DaysInterval>1</DaysInterval>
      </ScheduleByDay>
    </CalendarTrigger>
  </Triggers>
  <Principals>
    <Principal id="Author">
      <LogonType>InteractiveToken</LogonType>
      <RunLevel>LeastPrivilege</RunLevel>
    </Principal>
  </Principals>
  <Settings>
    <MultipleInstancesPolicy>IgnoreNew</MultipleInstancesPolicy>
    <DisallowStartIfOnBatteries>true</DisallowStartIfOnBatteries>
    <StopIfGoingOnBatteries>true</StopIfGoingOnBatteries>
    <AllowHardTerminate>true</AllowHardTerminate>
    <StartWhenAvailable>true</StartWhenAvailable>
    <RunOnlyIfNetworkAvailable>false</RunOnlyIfNetworkAvailable>
    <IdleSettings>
      <Duration>PT${IDLE_MINUTES}M</Duration>
      <WaitTimeout>PT23H</WaitTimeout>
      <StopOnIdleEnd>true</StopOnIdleEnd>
      <RestartOnIdle>true</RestartOnIdle>
    </IdleSettings>
    <AllowStartOnDemand>true</AllowStartOnDemand>
    <Enabled>true</Enabled>
    <Hidden>false</Hidden>
    <RunOnlyIfIdle>true</RunOnlyIfIdle>
    <WakeToRun>false</WakeToRun>
    <ExecutionTimeLimit>PT8H</ExecutionTimeLimit>
    <Priority>7</Priority>
  </Settings>
  <Actions Context="Author">
    <Exec>
      <Command>${escape(exe.path)}</Command>
      <Arguments>$FLAG</Arguments>
    </Exec>
  </Actions>
</Task>
"""

        fun hourOf(xml: String): Int? = Regex("<StartBoundary>[^<]*T(\\d{2}):").find(xml)?.groupValues?.get(1)?.toIntOrNull()

        fun commandOf(xml: String): String? = Regex("<Command>([^<]*)</Command>").find(xml)?.groupValues?.get(1)
            ?.replace("&quot;", "\"")?.replace("&lt;", "<")?.replace("&gt;", ">")?.replace("&amp;", "&")?.trim('"')
    }
}

/** Windows' own `schtasks.exe`, from the Windows folder (never from the search path). Local only; no network. */
object SchTasks : ScheduledScan.Tasks {
    private fun exe(): String = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\schtasks.exe").path

    private fun run(vararg args: String): Pair<Int, String> {
        val p = ProcessBuilder(listOf(exe()) + args).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes()
        if (!p.waitFor(30, TimeUnit.SECONDS)) {
            p.destroyForcibly()
            return -1 to ""
        }
        // /XML output is UTF-16 on some Windows versions; plain output is the console's code page.
        val text = if (out.size > 1 && out[1] == 0.toByte()) String(out, StandardCharsets.UTF_16LE) else String(out)
        return p.exitValue() to text
    }

    override fun query(name: String): String? = runCatching { run("/Query", "/TN", name, "/XML") }.getOrNull()?.takeIf { it.first == 0 }?.second

    override fun create(name: String, xmlFile: File): Boolean = runCatching { run("/Create", "/TN", name, "/XML", xmlFile.path, "/F").first == 0 }.getOrDefault(false)

    override fun delete(name: String): Boolean = runCatching { run("/Delete", "/TN", name, "/F").first == 0 }.getOrDefault(false)
}
