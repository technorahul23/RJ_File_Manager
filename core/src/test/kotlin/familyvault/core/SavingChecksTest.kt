package familyvault.core

import familyvault.core.Samples.MARKER
import familyvault.core.Samples.SAMPLE_MEMBER
import familyvault.core.Samples.TEST_PASSPHRASE
import familyvault.core.Samples.WRONG_PASSPHRASE
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Section 8 of the Android self-tests ("Saving and recovery", SaveChecks.kt), Keystore -> DPAPI. */
class SavingChecksTest {

    // Ported from SaveChecks.kt encryptedFormat ("Encrypted vault file (FVT1)").
    @Test
    fun `encrypted vault file FVT1`() {
        val plain = ByteArray(200_000).also { Random(7).nextBytes(it) } + MARKER.toByteArray()
        val key = Fvt1.newKey()
        val sealed = ByteArrayOutputStream().also { Fvt1.encrypt(ByteArrayInputStream(plain), it, key) }.toByteArray()
        val back = ByteArrayOutputStream()
        assertEquals(sha256Of(ByteArrayInputStream(plain)), Fvt1.decrypt(ByteArrayInputStream(sealed), back, key))
        assertTrue(back.toByteArray().contentEquals(plain))
        val tampered = sealed.copyOf().also { it[it.size / 2] = (it[it.size / 2].toInt() xor 1).toByte() }
        assertTrue(runCatching { Fvt1.decrypt(ByteArrayInputStream(tampered), null, key) }.isFailure, "a changed byte must be refused")
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains(MARKER), "plain text readable inside")
    }

    // Ported from SaveChecks.kt keysWrappedTwice ("Data keys wrapped twice"). Keystore -> DPAPI.
    @Test
    fun `data keys wrapped twice`() = TestVault("keys").use { env ->
        val id = env.members.add(SAMPLE_MEMBER) ?: error("member not saved")
        val before = env.ring.coverage()
        assertTrue(env.ring.setPassphrase(TEST_PASSPHRASE.toCharArray()), "passphrase not set")
        val entry = JSONObject(env.ringFile.readText()).getJSONObject("keys").getJSONObject(Members.KEY_ALIAS)
        assertTrue(entry.has("ks") && entry.has("rec"), "not wrapped twice")
        // As if the DPAPI key were lost (another PC): the store opens with the recovery key.
        TestKeys.box(Members.KEY_ALIAS, env.keyDir).deleteKey()
        KeyRing.forget(env.ringFile)
        assertEquals(SAMPLE_MEMBER, env.members.byId(id)?.name, "did not open without the DPAPI key")
        assertEquals(0, before.recoverable)
        assertTrue(env.ring.coverage().complete)
        assertTrue(env.ring.checkPassphrase(TEST_PASSPHRASE.toCharArray()))
        assertFalse(env.ring.checkPassphrase(WRONG_PASSPHRASE.toCharArray()))
        assertTrue(TestVault.absentFrom(env.root, TEST_PASSPHRASE), "passphrase stored")
    }

    // Ported from SaveChecks.kt savesPlainAndEncrypted ("Documents saved and checked").
    @Test
    fun `documents saved and checked`() = TestVault("save").use { env ->
        env.ring.setPassphrase(TEST_PASSPHRASE.toCharArray())
        val school = env.filed("school_fee.pdf", "Education", "Sample Member/Education/2025", "2025-10-31_Education_SB.pdf")
        val bank = env.filed("bank_statement.pdf", "Bank Statements", "Sample Member/Bank Statements/SB/2025", "2025-10-31_Bank-Statements_SB.pdf")
        // Something already has the school document's name: the copy gets "_2", the other file stays.
        val taken = File(env.vault, "Sample Member/Education/2025/2025-10-31_Education_SB.pdf").apply { parentFile?.mkdirs(); writeText("another file") }
        val before = listOf(school.path, bank.path).associateWith { sha256Of(File(it)) }
        assertTrue(env.saveAll(), "saving did not finish")
        val s = env.record(school.path)
        val b = env.record(bank.path)
        assertNotNull(s)
        assertNotNull(b)
        assertTrue(!s.encrypted && File(s.saved).name == "2025-10-31_Education_SB_2.pdf" && sha256Of(File(s.saved)) == before[school.path] && s.fingerprintMatch)
        assertEquals("another file", taken.readText())
        val bankFile = File(b.saved)
        assertTrue(b.encrypted && bankFile.name.endsWith(".pdf.fvt") && Fvt1.isFvt1(bankFile))
        assertFalse(String(bankFile.readBytes(), Charsets.ISO_8859_1).contains("%PDF"))
        assertTrue(env.job.verifySaved(b) && b.keyKs.isNotEmpty() && b.keyRec.isNotEmpty() && b.fingerprintMatch)
        assertTrue(before.all { (path, sha) -> File(path).isFile && sha256Of(File(path)) == sha }, "an original changed")
        assertTrue(s.pagesRead == 2 && s.pageCount == 2)
    }

    // Ported from SaveChecks.kt unlockAfterKeystoreLoss ("Unlock with recovery passphrase on this phone").
    // Change: every DPAPI key removed instead of every Keystore key.
    @Test
    fun `unlock with the recovery passphrase after the keys are lost`() = TestVault("unlock").use { env ->
        assertNotNull(env.recovery.setPassphrase(TEST_PASSPHRASE.toCharArray()), "passphrase not set")
        val id = env.members.add(SAMPLE_MEMBER) ?: error("member not saved")
        val bank = env.filed("bank_statement.pdf", "Bank Statements", "Sample Member/Bank Statements/SB/2025", "2025-10-31_Bank-Statements_SB.pdf")
        env.saveAll()
        val rec = env.record(bank.path) ?: error("not saved")
        env.loseKeys()
        assertTrue(env.members.byId(id) == null && env.ring.needsUnlock(), "should be locked")
        assertTrue(env.recovery.unlock(WRONG_PASSPHRASE.toCharArray()) == null && env.ring.needsUnlock(), "a wrong passphrase changed something")
        val done = env.recovery.unlock(TEST_PASSPHRASE.toCharArray())
        assertNotNull(done)
        assertEquals(0, done.stillLocked)
        assertTrue(done.files >= 1)
        val after = env.record(bank.path)
        assertNotNull(after)
        assertEquals(SAMPLE_MEMBER, env.members.byId(id)?.name)
        assertTrue(env.job.verifySaved(after) && after.keyKs != rec.keyKs && !env.ring.needsUnlock() && env.job.strandedFileKeys() == 0)
    }

    // New on the PC (DpapiBox replaces KeystoreBox): a key that can never open again is set
    // aside under a new name, never deleted (rule 6), and a new one is made.
    @Test
    fun `dead DPAPI key is set aside, never deleted`() {
        val dir = kotlin.io.path.createTempDirectory("fv-dpapi").toFile()
        try {
            val box = TestKeys.box("t", dir)
            val sealed = box.seal("synthetic".toByteArray())
            assertEquals("synthetic", String(box.open(sealed)))
            assertFalse(String(sealed, Charsets.ISO_8859_1).contains("synthetic"))
            // "Another PC": opens only keys it made itself.
            val broken = object : DpapiBox.Protector {
                val own = mutableListOf<ByteArray>()
                override fun protect(plain: ByteArray) = TestKeys.protector.protect(plain).also { own += it }
                override fun unprotect(sealed: ByteArray): ByteArray =
                    if (own.any { it.contentEquals(sealed) }) TestKeys.protector.unprotect(sealed)
                    else throw DpapiBox.DeadKeyException("another PC")
            }
            val onOtherPc = DpapiBox("t", dir, broken)
            val resealed = onOtherPc.sealReplacingDeadKey("new".toByteArray())
            assertTrue(resealed.isNotEmpty())
            assertEquals(1, dir.listFiles().orEmpty().count { it.name.startsWith("t.key.set-aside-") }, "old key not kept")
        } finally {
            dir.deleteRecursively()
        }
    }
}
