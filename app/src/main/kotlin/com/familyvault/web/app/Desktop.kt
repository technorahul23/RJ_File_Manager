package com.familyvault.web.app

import java.awt.BasicStroke
import java.awt.Color
import java.awt.Desktop
import java.awt.Image
import java.awt.MenuItem
import java.awt.PopupMenu
import java.awt.RenderingHints
import java.awt.SystemTray
import java.awt.TrayIcon
import java.awt.image.BufferedImage
import java.net.URI
import java.util.ResourceBundle

/** Opens the owner's default browser. Only ever at http://127.0.0.1. */
object Browser {
    fun open(address: String): Boolean {
        require(address.startsWith("http://127.0.0.1:")) { "Only the app's own address may be opened" }
        try {
            if (Desktop.isDesktopSupported() && Desktop.getDesktop().isSupported(Desktop.Action.BROWSE)) {
                Desktop.getDesktop().browse(URI(address))
                return true
            }
        } catch (_: Exception) {
            // Fall through to the Windows way below.
        }
        return try {
            ProcessBuilder("rundll32", "url.dll,FileProtocolHandler", address).start()
            true
        } catch (_: Exception) {
            false
        }
    }
}

/** The icon next to the clock, with "Open" and "Quit". */
class Tray(private val onOpen: () -> Unit, private val onQuit: () -> Unit) {
    private var icon: TrayIcon? = null

    fun show(): Boolean {
        if (!SystemTray.isSupported()) return false
        val strings = ResourceBundle.getBundle("app-strings")
        val menu = PopupMenu().apply {
            add(MenuItem(strings.getString("tray.open")).apply { addActionListener { onOpen() } })
            addSeparator()
            add(MenuItem(strings.getString("tray.quit")).apply { addActionListener { onQuit() } })
        }
        val tray = SystemTray.getSystemTray()
        val size = tray.trayIconSize
        val trayIcon = TrayIcon(drawIcon(maxOf(size.width, size.height, 16)), strings.getString("tray.tooltip"), menu).apply {
            isImageAutoSize = true
            addActionListener { onOpen() } // double-click
        }
        tray.add(trayIcon)
        icon = trayIcon
        return true
    }

    fun hide() {
        icon?.let { SystemTray.getSystemTray().remove(it) }
        icon = null
    }

    /** A simple drawn vault icon, so no image file is needed. */
    private fun drawIcon(px: Int): Image {
        val img = BufferedImage(px, px, BufferedImage.TYPE_INT_ARGB)
        val g = img.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
        val pad = px / 10f
        g.color = Color(0x2f, 0x6f, 0x5e)
        g.fillRoundRect(pad.toInt(), (pad * 1.5f).toInt(), (px - 2 * pad).toInt(), (px - 3 * pad).toInt(), px / 4, px / 4)
        g.color = Color.WHITE
        g.stroke = BasicStroke(maxOf(1.5f, px / 12f))
        val r = px / 4.5f
        val c = px / 2f
        g.drawOval((c - r).toInt(), (c - r).toInt(), (2 * r).toInt(), (2 * r).toInt())
        g.dispose()
        return img
    }
}
