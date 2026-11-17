package com.familyvault.web.core

import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.Paths

/**
 * The app's own data folder: %LOCALAPPDATA%\FamilyVaultWeb on Windows.
 *
 * This is the only folder the app picks by itself. Folders to scan and the destination are
 * always chosen by the owner (docs/SPEC.md section 2).
 */
class AppPaths(val root: Path) {
    val settings: Path = root.resolve("settings")
    val database: Path = root.resolve("database")
    val logs: Path = root.resolve("logs")

    /** Index of files in the Holding area. The Holding area itself lives on each drive. */
    val holdingIndex: Path = root.resolve("holding-index")

    val settingsFile: Path = settings.resolve("settings.json")
    val lockFile: Path = root.resolve("app.lock")

    /** A second start of the app creates this file; the running app then opens the browser. */
    val openRequestFile: Path = root.resolve(OPEN_REQUEST_NAME)

    /** Windows' daily task started the app while it was open: the running app then does the scan (Prompt 8). */
    val scanRequestFile: Path = root.resolve(SCAN_REQUEST_NAME)

    val folders: List<Path> get() = listOf(root, settings, database, logs, holdingIndex)

    /** Creates any missing folder and an empty settings file. Never deletes anything. */
    fun ensureCreated(): AppPaths {
        folders.forEach { Files.createDirectories(it) }
        if (!Files.exists(settingsFile)) {
            Files.writeString(settingsFile, "{\"version\":1}\n")
        }
        return this
    }

    fun existingFolderCount(): Int = folders.count { Files.isDirectory(it) }

    companion object {
        const val FOLDER_NAME = "FamilyVaultWeb"
        const val OPEN_REQUEST_NAME = "open.request"
        const val SCAN_REQUEST_NAME = "scan.request"

        /** Override for tests and the packaged self-test: -Dfv.dataDir=<folder>. */
        const val OVERRIDE_PROPERTY = "fv.dataDir"

        fun default(): AppPaths {
            System.getProperty(OVERRIDE_PROPERTY)?.takeIf { it.isNotBlank() }?.let {
                return AppPaths(Paths.get(it))
            }
            val local = System.getenv("LOCALAPPDATA")?.takeIf { it.isNotBlank() }
                ?: Paths.get(System.getProperty("user.home"), "AppData", "Local").toString()
            return AppPaths(Paths.get(local, FOLDER_NAME))
        }
    }
}
