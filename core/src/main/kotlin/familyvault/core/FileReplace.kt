package familyvault.core

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Shim for the copied Android code. On Android (Linux) `temp.renameTo(file)` replaces [this]
 * file in one step. On Windows `File.renameTo` refuses when the target exists, so every second
 * save of a sealed store would fail. This does what Android did: an atomic replace.
 * Used only where the Android code meant to replace the file.
 */
fun File.replaceFrom(temp: File): Boolean = try {
    Files.move(temp.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    true
} catch (e: Exception) {
    false
}
