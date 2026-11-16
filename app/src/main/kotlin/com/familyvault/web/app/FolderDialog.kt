package com.familyvault.web.app

import java.awt.GraphicsEnvironment
import java.io.File
import java.util.ResourceBundle
import javax.swing.JFileChooser
import javax.swing.JFrame
import javax.swing.SwingUtilities
import javax.swing.UIManager

/**
 * "Select folder" (docs/SPEC.md section 2): a folder dialog shown by the app on this PC. A web
 * page cannot learn a folder's real place on the disk, and the page never sends one; the owner
 * picks it here. Nothing is suggested: the dialog opens where Windows opens it.
 */
object FolderDialog {

    /** The dialog, or null when this PC session has no screen (tests, the packaged self-test). */
    fun orNull(): (() -> File?)? = if (GraphicsEnvironment.isHeadless()) null else ::pick

    /** Blocks until the owner picks a folder or cancels (null). */
    fun pick(): File? {
        var picked: File? = null
        SwingUtilities.invokeAndWait {
            runCatching { UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName()) }
            val strings = ResourceBundle.getBundle("app-strings")
            // A small helper window that stays on top, so the dialog is not hidden behind the browser.
            val owner = JFrame(strings.getString("folder.title")).apply {
                isUndecorated = true
                isAlwaysOnTop = true
                setSize(1, 1)
                setLocationRelativeTo(null)
                isVisible = true
            }
            try {
                val chooser = JFileChooser().apply {
                    dialogTitle = strings.getString("folder.title")
                    fileSelectionMode = JFileChooser.DIRECTORIES_ONLY
                    isAcceptAllFileFilterUsed = false
                    isMultiSelectionEnabled = false
                }
                if (chooser.showDialog(owner, strings.getString("folder.button")) == JFileChooser.APPROVE_OPTION) {
                    picked = chooser.selectedFile?.takeIf { it.isDirectory }
                }
            } finally {
                owner.dispose()
            }
        }
        return picked
    }
}
