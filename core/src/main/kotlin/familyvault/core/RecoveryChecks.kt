package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files

/**
 * Diagnostics for recovery (Prompt 9, rule 4), on made-up data in a temporary folder with real
 * Windows (DPAPI) keys of its own. Counts only:
 * - recoverPassphrase: a passphrase of 16+ characters is set and every key is wrapped for it;
 *   short ones are refused.
 * - recoverNoWindowsKeys: the Windows-wrapped keys are dropped (as on a new Windows account);
 *   the data no longer opens, "Unlock with recovery passphrase" opens it again.
 * - recoverBackupFile: a backup file (FVB1) restores everything on a "new PC" (a fresh folder
 *   with new Windows keys) with the passphrase alone; a wrong passphrase writes nothing.
 */
object RecoveryChecks {
    private val PASSPHRASE = "made up words for the self test only"

    class Run(val passphraseSteps: Int, val unlockSteps: Int, val backupSteps: Int)

    private fun service(app: File, holding: File): SortService {
        val keys = File(app, "keys/dpapi")
        return SortService(
            app, KeyRing(KeyRing.fileFor(AppContext(app))) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { error("not needed") }, holdingRootFor = { holding }
        )
    }

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-recovery").toRealPath().toFile()
        val app = File(root, "app")
        val holding = File(root, "Holding")
        val ringFile = KeyRing.fileFor(AppContext(app))
        var s = service(app, holding)
        try {
            // 1. The passphrase: refused when short, set when long enough; every key wrapped for it.
            var p = 0
            SortSamples.addMembers(s)
            val members = s.members.all().size
            if (RecoveryService.problem("short one") == RecoveryService.TOO_SHORT) p++
            if (RecoveryService.problem("aaaaaaaaaaaaaaaaaaaa") == RecoveryService.TOO_SIMPLE) p++
            if (s.recovery.setPassphrase(PASSPHRASE.toCharArray(), null).ok) p++
            val st = s.recovery.status()
            if (st.hasPassphrase && st.keys > 0 && st.recoverable == st.keys) p++

            // A backup file now, for step 3, in a folder outside the app's data.
            val usb = File(root, "usb").apply { mkdirs() }
            val made = s.recovery.backup(usb, PASSPHRASE.toCharArray())

            // 2. Drop the Windows-wrapped keys (a new Windows account), then unlock with the passphrase.
            s.close()
            KeyRing.forget(ringFile)
            var u = 0
            val keysDir = File(app, "keys/dpapi")
            if (keysDir.renameTo(File(root, "dropped-dpapi"))) u++
            s = service(app, holding)
            if (s.members.all().isEmpty() && s.recovery.status().needsUnlock) u++
            if (!s.recovery.unlock("not the passphrase at all, wrong".toCharArray()).ok) u++
            if (s.recovery.unlock(PASSPHRASE.toCharArray()).ok) u++
            KeyRing.forget(ringFile)
            s.close()
            s = service(app, holding)
            if (s.members.all().size == members && members > 0 && !s.recovery.status().needsUnlock) u++

            // 3. The backup file on a new PC: the passphrase alone; a wrong one writes nothing.
            var b = 0
            val file = made.file
            if (made.code == null && file != null && file.isFile) b++
            val wrongPc = File(root, "pc-wrong")
            val wrong = runCatching {
                FileInputStream(file!!).use { VaultBackup.restore(it, "not the passphrase at all, wrong".toCharArray(), wrongPc, KeyRing.fileFor(AppContext(wrongPc))) { a -> DpapiBox(a, File(wrongPc, "keys/dpapi")) } }
            }
            if ((wrong.exceptionOrNull() as? VaultBackup.Problem)?.code == VaultBackup.WRONG_PASSPHRASE && !wrongPc.exists()) b++
            val newPc = File(root, "pc-new")
            val restored = runCatching {
                FileInputStream(file!!).use { VaultBackup.restore(it, PASSPHRASE.toCharArray(), newPc, KeyRing.fileFor(AppContext(newPc))) { a -> DpapiBox(a, File(newPc, "keys/dpapi")) } }
            }.getOrNull()
            if (restored != null && restored.stores > 0) b++
            val other = service(newPc, holding)
            try {
                if (other.members.all().size == members) b++
            } finally {
                other.close()
                KeyRing.forget(KeyRing.fileFor(AppContext(newPc)))
            }
            return Run(p, u, b)
        } finally {
            s.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("recoverPassphrase") { it.passphraseSteps to 4 },
            line("recoverNoWindowsKeys") { it.unlockSteps to 5 },
            line("recoverBackupFile") { it.backupSteps to 4 },
        )
    }
}
