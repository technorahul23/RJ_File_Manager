package com.familyvault.web.app

import com.familyvault.web.core.AppPaths
import familyvault.core.HoldingArea
import familyvault.core.RecycleBin
import familyvault.core.ScheduledScan
import familyvault.core.SchTasks
import familyvault.core.StartWithWindows
import java.awt.BorderLayout
import java.awt.GraphicsEnvironment
import java.io.File
import java.util.ResourceBundle
import javax.swing.BorderFactory
import javax.swing.BoxLayout
import javax.swing.JButton
import javax.swing.JCheckBox
import javax.swing.JDialog
import javax.swing.JLabel
import javax.swing.JOptionPane
import javax.swing.JPanel
import javax.swing.SwingUtilities
import javax.swing.UIManager

/**
 * What the Windows uninstaller runs (Prompt 10), just before it removes the app's own files:
 * `Family Vault.exe --uninstall` (or `--uninstall --quiet` for a silent uninstall).
 *
 * 1. Always: the "Start with Windows" entry and the daily-scan task are removed, so Windows does
 *    not try to start a program that is gone.
 * 2. The owner's data (`%LOCALAPPDATA%\FamilyVaultWeb`: settings, members, search index, keys)
 *    is **kept** unless the owner ticks "Remove my data" (unticked at first). A silent uninstall
 *    never removes it.
 * 3. Ticked: the data folder goes to the Recycle Bin in one piece, never a permanent delete
 *    (rule 3). If the Recycle Bin might not take it, nothing is removed and the owner is told.
 * 4. Never while files are in a Holding area: their list is in the data folder, and without it
 *    they could not be put back. The tick is then switched off, with the reason.
 *
 * The owner's own files, the sorted copies and the Holding folders are never touched here.
 * Nothing is written to a log (the screen may show the data folder; rule 5 allows that on screen).
 */
object Uninstall {
    const val FLAG = "--uninstall"
    const val QUIET = "--quiet"

    enum class Outcome {
        /** The owner kept the data (or nothing asked: a silent uninstall, no data folder). */
        KEPT,
        /** The data folder is in the Recycle Bin. */
        REMOVED,
        /** Kept: files are still in a Holding area. */
        KEPT_HELD,
        /** Kept: Family Vault is still running. */
        KEPT_RUNNING,
        /** Kept: the Recycle Bin might not take it (rule 3: never a permanent delete). */
        KEPT_NO_BIN,
    }

    /** What the question shows. [heldFiles] > 0 switches the tick off. */
    class Question(val dataFolder: File, val heldFiles: Int)

    fun main(args: Array<String>): Int {
        val quiet = args.contains(QUIET) || GraphicsEnvironment.isHeadless()
        val outcome = run(
            paths = AppPaths.default(),
            quiet = quiet,
            ask = Dialogs::ask,
            tell = Dialogs::tell,
        )
        return if (outcome == Outcome.KEPT || outcome == Outcome.REMOVED) 0 else 1
    }

    /**
     * The steps above, with every part that touches Windows passed in so the tests use stand-ins.
     * [ask] returns true only when "Remove my data" was ticked and OK pressed.
     */
    fun run(
        paths: AppPaths,
        quiet: Boolean,
        ask: (Question) -> Boolean,
        tell: (Outcome, File) -> Unit,
        startup: StartWithWindows.Registry = StartWithWindows.WindowsRun,
        tasks: ScheduledScan.Tasks = SchTasks,
        heldFiles: () -> Int = ::heldFilesOnThisPc,
        recycle: (File) -> Boolean = RecycleBin::moveFolderTo,
    ): Outcome {
        StartWithWindows.removeAny(startup)
        runCatching { if (tasks.query(ScheduledScan.TASK_NAME) != null) tasks.delete(ScheduledScan.TASK_NAME) }

        val data = paths.root.toFile()
        if (quiet || !data.isDirectory) return Outcome.KEPT
        val held = runCatching { heldFiles() }.getOrDefault(Int.MAX_VALUE)
        val remove = ask(Question(data, held))
        if (!remove) return Outcome.KEPT
        val outcome = when {
            held != 0 -> Outcome.KEPT_HELD
            else -> {
                // The app must not be running: it keeps files in the data folder open.
                val instance = SingleInstance(paths)
                val free = runCatching { instance.tryAcquire() }.getOrDefault(false)
                if (!free) {
                    Outcome.KEPT_RUNNING
                } else {
                    instance.close()
                    if (recycle(data)) Outcome.REMOVED else Outcome.KEPT_NO_BIN
                }
            }
        }
        tell(outcome, data)
        return outcome
    }

    /** Files in the Holding folders of this PC's own drives (`<drive>:\FamilyVault Holding`). */
    fun heldFilesOnThisPc(): Int =
        File.listRoots().filter { HoldingArea.isLocalDrive(it.path) }.sumOf { root ->
            val dir = File(root, HoldingArea.FOLDER)
            if (dir.isDirectory) dir.walkTopDown().count { it.isFile } else 0
        }

    /** The two small windows. Plain Swing, on top of the uninstaller's own window. */
    private object Dialogs {
        private val strings by lazy { ResourceBundle.getBundle("app-strings") }

        private fun html(text: String) = "<html><body style='width:380px'>" +
            text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\n", "<br>") + "</body></html>"

        fun ask(q: Question): Boolean {
            var ticked = false
            SwingUtilities.invokeAndWait {
                runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
                val dialog = JDialog(null as java.awt.Frame?, strings.getString("uninstall.title"), true)
                dialog.isAlwaysOnTop = true
                dialog.defaultCloseOperation = JDialog.DISPOSE_ON_CLOSE
                val box = JCheckBox(strings.getString("uninstall.remove")).apply { isSelected = false }
                val panel = JPanel().apply {
                    layout = BoxLayout(this, BoxLayout.Y_AXIS)
                    border = BorderFactory.createEmptyBorder(16, 16, 8, 16)
                    add(JLabel(html(strings.getString("uninstall.text"))))
                    add(javax.swing.Box.createVerticalStrut(12))
                    add(box)
                    add(JLabel(html(strings.getString("uninstall.removeHint"))))
                    if (q.heldFiles != 0) {
                        box.isEnabled = false
                        add(javax.swing.Box.createVerticalStrut(8))
                        val n = if (q.heldFiles == Int.MAX_VALUE) "?" else q.heldFiles.toString()
                        add(JLabel(html(strings.getString("uninstall.held").replace("{n}", n))))
                    }
                }
                val ok = JButton(strings.getString("uninstall.ok")).apply {
                    addActionListener {
                        ticked = box.isEnabled && box.isSelected
                        dialog.dispose()
                    }
                }
                dialog.contentPane.add(panel, BorderLayout.CENTER)
                dialog.contentPane.add(JPanel().apply { add(ok) }, BorderLayout.SOUTH)
                dialog.rootPane.defaultButton = ok
                dialog.pack()
                dialog.setLocationRelativeTo(null)
                dialog.isVisible = true
            }
            return ticked
        }

        fun tell(outcome: Outcome, data: File) {
            val key = "uninstall.outcome.${outcome.name}"
            val text = strings.getString(key).replace("{folder}", data.path)
            SwingUtilities.invokeAndWait {
                val pane = JOptionPane(html(text), JOptionPane.INFORMATION_MESSAGE)
                val dialog = pane.createDialog(strings.getString("uninstall.title"))
                dialog.isAlwaysOnTop = true
                dialog.isVisible = true
                dialog.dispose()
            }
        }
    }
}
