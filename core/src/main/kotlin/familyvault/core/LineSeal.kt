package familyvault.core

import java.util.Base64

/**
 * Seals one line of a list file on its own (Prompt 9: the reading job's lists and the unlocked
 * copies' index hold file paths, sizes and dates). Lists stay append-only: a sealed line is
 * `~` + Base64 of a [SecretBox] seal, on one line, so a line cut off by a crash spoils only
 * itself.
 *
 * Lines written before sealing (plain, starting with anything but `~`) are still read as they
 * are, and never rewritten or deleted here (rule 6); new lines are sealed. A sealed line that
 * does not open (a wrong key, a damaged line) reads as null and is left in the file.
 */
interface LineSeal {
    fun seal(line: String): String
    fun open(line: String): String?

    /** No sealing: tests and checks that look at the raw files. */
    object Plain : LineSeal {
        override fun seal(line: String): String = line
        override fun open(line: String): String? = line
    }

    class Sealed(private val box: SecretBox) : LineSeal {
        override fun seal(line: String): String =
            MARK + Base64.getEncoder().encodeToString(box.seal(line.toByteArray(Charsets.UTF_8)))

        override fun open(line: String): String? {
            if (!line.startsWith(MARK)) return line
            return try {
                String(box.open(Base64.getDecoder().decode(line.substring(MARK.length))), Charsets.UTF_8)
            } catch (e: Exception) {
                null
            }
        }
    }

    companion object {
        const val MARK = "~"
        /** The reading job's lists (queue, outcomes, the owner's answers). */
        const val READ_LISTS_ALIAS = "fv_read_lists"
    }
}
