package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics checks for sorting (Settings › Diagnostics): the made-up documents of
 * [SortSamples] are sorted in a temporary folder with keys of its own, applied, undone, applied
 * again in Move mode and undone again; then everything is removed. The lines show counts only:
 * never a name, a path or text (rule 5).
 */
object SortChecks {

    class Run(
        /** Documents planned for the head they belong to, of the documents with a rule. */
        val rightHead: Int,
        val withRule: Int,
        /** Adverts and other papers that must wait, and how many of them were planned anyway. */
        val mustWait: Int,
        val wronglyPlanned: Int,
        /** Planned files that name no member (must be none). */
        val plannedWithoutMember: Int,
        /** Copy mode: copies that match their original, of the planned files. */
        val copiesVerified: Int,
        val planned: Int,
        /** After undo: files left in the destination (must be none) and originals untouched. */
        val leftAfterUndo: Int,
        val originalsIntact: Int,
        /** Move mode: originals in the Holding area after Apply, and back in place after undo. */
        val movedToHolding: Int,
        val backAfterUndo: Int
    )

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-sort").toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val keys = File(root, "app/keys/dpapi")
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { error("the samples are handed in as text") }, holdingRootFor = { File(root, "Holding") }
        )
        try {
            val docs = File(root, "docs").apply { mkdirs() }
            val destination = File(root, "Sorted").apply { mkdirs() }
            SortSamples.addMembers(service)
            check(service.settings.addScanFolder(docs) == null && service.settings.setDestination(destination) == null) { "folders not saved" }

            // One document for each top-level head, to keep Diagnostics quick; the tests sort them all.
            val filed = SortSamples.FILED.filter { it.name in QUICK }
            val files = linkedMapOf<SortSamples.Sample, File>()
            for (s in filed + SortSamples.NOT_FILED + SortSamples.JOINT) {
                val f = s.write(docs)
                files[s] = f
                service.sortText(f, s.text)
            }
            val shas = files.values.associate { it.path to sha256Of(it) }
            val ready = service.plan().filter { it.state == SortService.RowState.READY }.associateBy { it.path }
            val rightHead = filed.count { ready[files.getValue(it).path]?.result?.category == it.head }
            val wrongly = SortSamples.NOT_FILED.count { files.getValue(it).path in ready }
            val noMember = ready.values.count { it.result?.memberIds.isNullOrEmpty() }

            fun copies() = destination.walkTopDown().filter { it.isFile }.toList()
            fun intact() = files.values.count { it.isFile && sha256Of(it) == shas[it.path] }

            // Copy mode: apply, check every copy against its original, undo.
            service.apply()
            val done = service.plan().filter { it.state == SortService.RowState.DONE }
            val verified = done.count { row -> row.to?.let { File(it) }?.takeIf { it.isFile }?.let { sha256Of(it) } == shas[row.path] }
            service.undoLast()
            val left = copies().size
            val originals = intact()

            // Move mode: the originals go to the Holding area, and undo brings each one back.
            service.settings.setMode(SortSettings.Mode.MOVE)
            service.apply()
            val moved = files.values.count { !it.exists() }
            service.undoLast()
            val back = if (copies().isEmpty()) ready.keys.count { File(it).isFile && sha256Of(File(it)) == shas[it] } else 0

            return Run(rightHead, filed.size, SortSamples.NOT_FILED.size, wrongly, noMember, verified, ready.size, left, originals, moved, back)
        } finally {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    private val QUICK = setOf("lab", "bank", "demat", "itr", "health", "aadhaar", "card", "school", "power", "vehicle", "washer")

    /** The sorting lines of Diagnostics. The samples are sorted once for all of them, when the first line runs. */
    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("sortHeads") { it.rightHead to it.withRule },
            line("sortAdverts") { it.wronglyPlanned to 0 },
            line("sortMemberNeeded") { it.plannedWithoutMember to 0 },
            line("sortCopies") { it.copiesVerified to it.planned },
            line("sortUndo") { r -> (if (r.leftAfterUndo == 0) r.originalsIntact else 0) to (r.withRule + r.mustWait + 1) },
            line("sortMove") { it.movedToHolding to it.planned },
            line("sortMoveUndo") { it.backAfterUndo to it.planned }
        )
    }
}
