package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import com.sun.jna.platform.win32.Advapi32Util
import com.sun.jna.platform.win32.WinReg
import java.io.File
import java.nio.file.Files

/**
 * "Start with Windows" (Prompt 10). Off until the owner switches it on in Settings. On means one
 * value, "RJ File Manager", under this Windows user's
 * `HKEY_CURRENT_USER\Software\Microsoft\Windows\CurrentVersion\Run`. It starts the installed
 * app with [FLAG]: the tray icon only, no browser window. No raised rights, no other user.
 * The uninstaller removes the value ([removeAny]).
 */
class StartWithWindows(
    /** The installed app's program; null when this is not the installed app (tests, a developer build). */
    private val exe: () -> File? = { ScheduledScan.installedExe() },
    private val registry: Registry = WindowsRun,
) {
    /** The one registry value this feature reads and writes. */
    interface Registry {
        fun read(): String?
        fun write(command: String): Boolean
        fun remove(): Boolean
    }

    /** [on]: the value is there. [pointsHere]: it starts this copy of the app. [canSet]: this is the installed app. */
    class State(val on: Boolean, val pointsHere: Boolean, val canSet: Boolean)

    fun state(): State {
        val command = runCatching { registry.read() }.getOrNull()
        val program = exe()
        return State(command != null, program != null && command == commandFor(program), program != null)
    }

    /** Empty when done; else why not. Switching off always works, also outside the installed app. */
    fun set(on: Boolean): String {
        if (!on) return if (removeAny(registry)) "" else NOT_CHANGED
        val program = exe() ?: return ScheduledScan.NOT_INSTALLED
        val command = commandFor(program)
        val ok = runCatching { registry.write(command) && registry.read() == command }.getOrDefault(false)
        return if (ok) "" else NOT_CHANGED
    }

    /** The registry value under this user's Run key. */
    object WindowsRun : Registry {
        override fun read(): String? =
            if (Advapi32Util.registryValueExists(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME)) {
                Advapi32Util.registryGetStringValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME)
            } else {
                null
            }

        override fun write(command: String): Boolean {
            Advapi32Util.registrySetStringValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME, command)
            return true
        }

        override fun remove(): Boolean {
            Advapi32Util.registryDeleteValue(WinReg.HKEY_CURRENT_USER, RUN_KEY, VALUE_NAME)
            return true
        }
    }

    /** Keeps the value in memory, for the tests and Diagnostics. */
    class FakeRegistry : Registry {
        var value: String? = null
        override fun read() = value
        override fun write(command: String): Boolean { value = command; return true }
        override fun remove(): Boolean { value = null; return true }
    }

    companion object {
        const val FLAG = "--background"
        const val VALUE_NAME = "RJ File Manager"
        const val RUN_KEY = "Software\\Microsoft\\Windows\\CurrentVersion\\Run"
        const val NOT_CHANGED = "NOT_CHANGED"

        fun commandFor(exe: File): String = "\"${exe.path}\" $FLAG"

        /** Removes the value, whatever program it names. True when it is gone (or was never there). */
        fun removeAny(registry: Registry = WindowsRun): Boolean =
            runCatching { registry.read() == null || (registry.remove() && registry.read() == null) }.getOrDefault(false)

        /**
         * Diagnostics line "startWithWindows" (counts only), on a stand-in registry and a stand-in
         * program, never the real ones: off at first; on writes one value that starts the app in
         * the tray; off removes it; outside the installed app it is refused and nothing is
         * written. Should be 4 of 4.
         */
        fun check(): SelfTest = selfTest("startWithWindows") {
            val dir = Files.createTempDirectory("fv-diag-startup").toFile()
            try {
                val exe = File(dir, "RJ File Manager.exe").apply { writeText("stand-in") }
                val reg = FakeRegistry()
                val startup = StartWithWindows({ exe }, reg)
                var passed = 0
                if (!startup.state().on && reg.value == null) passed++
                if (startup.set(true).isEmpty() && startup.state().let { it.on && it.pointsHere } && reg.value == "\"${exe.path}\" $FLAG") passed++
                if (startup.set(false).isEmpty() && !startup.state().on && reg.value == null) passed++
                val notInstalled = StartWithWindows({ null }, reg)
                if (notInstalled.set(true) == ScheduledScan.NOT_INSTALLED && reg.value == null && !notInstalled.state().canSet) passed++
                SelfTestResult("startWithWindows", passed == 4, passed.toLong(), 4)
            } finally {
                dir.deleteRecursively()
            }
        }
    }
}
