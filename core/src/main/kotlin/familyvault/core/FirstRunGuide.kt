package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/**
 * The first-run guide on Home (Prompt 10): five steps, each ticked when it is done.
 * 1) pick folders, 2) pick a template, 3) add family members, 4) set the recovery passphrase,
 * 5) Find and sort.
 *
 * Whether a step is done is worked out from the settings each time ([Facts]); only "hidden" and
 * "a run has finished" are kept, in [file] (two true/false values: no names, no folders).
 */
class FirstRunGuide(private val file: File) {

    enum class Step { FOLDERS, TEMPLATE, MEMBERS, PASSPHRASE, FIND_AND_SORT }

    /** What the guide looks at. Counts and yes/no only. */
    class Facts(
        val scanFolders: Int,
        val hasDestination: Boolean,
        val template: String,
        val members: Int,
        val hasPassphrase: Boolean,
        /** A "Find and sort" run is finished right now. */
        val runFinished: Boolean,
    )

    /** [needed]: false when the template does not use family members (Photos & media). */
    class StepState(val step: Step, val done: Boolean, val needed: Boolean = true)

    fun steps(f: Facts): List<StepState> {
        if (f.runFinished && !ranOnce()) save(ran = true)
        val membersNeeded = f.template != Templates.PHOTOS
        return listOf(
            StepState(Step.FOLDERS, f.scanFolders > 0 && f.hasDestination),
            StepState(Step.TEMPLATE, f.template.isNotEmpty()),
            StepState(Step.MEMBERS, f.members > 0 || (f.template.isNotEmpty() && !membersNeeded), membersNeeded),
            StepState(Step.PASSPHRASE, f.hasPassphrase),
            StepState(Step.FIND_AND_SORT, f.runFinished || ranOnce()),
        )
    }

    fun isHidden(): Boolean = state().optBoolean("hidden", false)

    fun setHidden(hidden: Boolean): Boolean = save(hidden = hidden)

    private fun ranOnce(): Boolean = state().optBoolean("ran", false)

    private fun state(): JSONObject = runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())

    private fun save(hidden: Boolean? = null, ran: Boolean? = null): Boolean = synchronized(this) {
        runCatching {
            val s = state()
            hidden?.let { s.put("hidden", it) }
            ran?.let { s.put("ran", it) }
            file.parentFile?.mkdirs()
            val temp = File(file.path + ".tmp")
            temp.writeText(s.toString())
            file.replaceFrom(temp)
        }.getOrDefault(false)
    }

    companion object {
        const val FILE_NAME = "first-run-guide.json"

        /**
         * Diagnostics line "firstRunGuide" (counts only), on made-up settings in a temporary
         * folder: a new PC has 0 of 5 steps done; everything set has 5 of 5; with the Photos
         * template no members are needed; "hide" is remembered after a restart; a finished run
         * stays ticked. Should be 5 of 5.
         */
        fun check(): SelfTest = selfTest("firstRunGuide") {
            val dir = Files.createTempDirectory("fv-diag-guide").toFile()
            try {
                val file = File(dir, FILE_NAME)
                val guide = FirstRunGuide(file)
                var passed = 0
                if (guide.steps(Facts(0, false, "", 0, false, false)).none { it.done } && !guide.isHidden()) passed++
                val all = guide.steps(Facts(2, true, Templates.FAMILY, 3, true, true))
                if (all.size == 5 && all.all { it.done }) passed++
                val photos = guide.steps(Facts(1, true, Templates.PHOTOS, 0, false, false)).first { it.step == Step.MEMBERS }
                if (photos.done && !photos.needed) passed++
                if (guide.setHidden(true) && FirstRunGuide(file).isHidden()) passed++
                if (FirstRunGuide(file).steps(Facts(0, false, "", 0, false, false)).first { it.step == Step.FIND_AND_SORT }.done) passed++
                SelfTestResult("firstRunGuide", passed == 5, passed.toLong(), 5)
            } finally {
                dir.deleteRecursively()
            }
        }
    }
}
