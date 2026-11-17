package familyvault.core

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Prompt 9, rule 4: the recovery passphrase, Unlock without the Windows keys, and the FVB1 backup file. */
class RecoveryTest {

    @Test
    fun `the passphrase rule is 16 characters or 5 words`() {
        assertEquals(RecoveryService.TOO_SHORT, RecoveryService.problem("short one"))
        assertEquals(RecoveryService.TOO_SHORT, RecoveryService.problem("fifteen letters"))
        assertNull(RecoveryService.problem("sixteen letters!"))
        assertNull(RecoveryService.problem("ab cd ef gh ij"), "5 words")
        assertEquals(RecoveryService.TOO_SHORT, RecoveryService.problem("ab cd ef gh"), "4 short words")
        assertEquals(RecoveryService.TOO_SIMPLE, RecoveryService.problem("aaaaaaaaaaaaaaaaaaaa"))
        assertEquals(RecoveryService.TOO_SIMPLE, RecoveryService.problem("1212121212121212"))
    }

    @Test
    fun `the Diagnostics lines pass on this PC`() {
        val run = RecoveryChecks.run()
        assertEquals(4, run.passphraseSteps, "passphrase")
        assertEquals(5, run.unlockSteps, "unlock without the Windows keys")
        assertEquals(4, run.backupSteps, "backup file on a new PC")
    }

    private fun ring(dir: File) = KeyRing(File(dir, "keys/keyring.json")) { DpapiBox(it, File(dir, "keys/dpapi")) }

    @Test
    fun `a changed byte, a wrong passphrase or another file is refused and nothing is written`() {
        val root = Files.createTempDirectory("fv-backup-test").toFile()
        try {
            val app = File(root, "app")
            val r = ring(app)
            val store = SealedJson(File(app, "secrets/members.bin"), RecoverableBox("fv_members", r))
            assertTrue(store.save(JSONObject().put("made", "up")))
            val pass = "made up words for this test".toCharArray()
            assertTrue(r.setPassphrase(pass.copyOf(), iterations = 10_000))
            val file = File(root, "b.fvb")
            VaultBackup(app, r).write(file, pass.copyOf())
            assertFalse(File(root, "b.fvb.tmp").exists())

            val bytes = file.readBytes()
            val changed = bytes.copyOf().also { it[it.size - 5] = (it[it.size - 5] + 1).toByte() }
            fun restoreFrom(data: ByteArray, p: CharArray, into: File) = runCatching {
                VaultBackup.restore(ByteArrayInputStream(data), p, into, File(into, "keys/keyring.json")) { DpapiBox(it, File(into, "keys/dpapi")) }
            }.exceptionOrNull() as? VaultBackup.Problem

            val a = File(root, "a")
            assertEquals(VaultBackup.DAMAGED, restoreFrom(changed, pass.copyOf(), a)?.code)
            assertEquals(VaultBackup.WRONG_PASSPHRASE, restoreFrom(bytes, "not it at all, not it".toCharArray(), a)?.code)
            assertEquals(VaultBackup.NOT_A_BACKUP, restoreFrom("PK not a backup".toByteArray(), pass.copyOf(), a)?.code)
            assertFalse(a.exists(), "nothing written")

            // Never over a file that is there already.
            val again = runCatching { VaultBackup(app, r).write(file, pass.copyOf()) }.exceptionOrNull() as? VaultBackup.Problem
            assertEquals(VaultBackup.NOT_SAVED, again?.code)
            assertTrue(file.readBytes().contentEquals(bytes))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `a phone backup restores the shared stores and skips the phone's search index`() {
        val root = Files.createTempDirectory("fv-backup-test").toFile()
        try {
            // A "phone": its stores, plus its encrypted search index under secrets/ (as on the phone).
            val phone = File(root, "phone")
            val r = ring(phone)
            assertTrue(SealedJson(File(phone, "secrets/members.bin"), RecoverableBox("fv_members", r)).save(JSONObject().put("people", 2)))
            File(phone, "secrets/search-index.db").writeBytes(ByteArray(64) { 9 })
            val pass = "made up words for this test".toCharArray()
            assertTrue(r.setPassphrase(pass.copyOf(), iterations = 10_000))
            // The phone's own backup puts the index in; here it is added the same way.
            val made = VaultBackup(phone, r)
            val files = made.storeFiles() + ("secrets/search-index.db" to File(phone, "secrets/search-index.db").readBytes())
            assertEquals(1, made.storeFiles().size, "a PC backup never holds an index")
            val file = File(root, "phone.fvb")
            writePhoneStyle(file, r, files, pass.copyOf())

            val pc = File(root, "pc")
            val restored = FileInputStream(file).use {
                VaultBackup.restore(it, pass.copyOf(), pc, File(pc, "keys/keyring.json")) { a -> DpapiBox(a, File(pc, "keys/dpapi")) }
            }
            assertEquals(1, restored.stores)
            assertFalse(File(pc, "secrets/search-index.db").exists())
            val back = SealedJson(File(pc, "secrets/members.bin"), RecoverableBox("fv_members", ring(pc))).load()
            assertEquals(2, back?.optInt("people"))
            KeyRing.forget(File(pc, "keys/keyring.json"))
        } finally {
            root.deleteRecursively()
        }
    }

    /** The phone's writer, byte for byte the same layout (header, wrapped key, body), with any files. */
    private fun writePhoneStyle(target: File, ring: KeyRing, files: Map<String, ByteArray>, passphrase: CharArray) {
        val keys = ring.backupKeys()!!
        val salt = KeyRing.unb64(keys.getString("salt"))
        val iterations = keys.getInt("iterations")
        val createdAt = 1_700_000_000_000L
        val header = java.io.ByteArrayOutputStream().also { b ->
            java.io.DataOutputStream(b).apply {
                write("FVB1".toByteArray()); writeInt(iterations); writeShort(salt.size); write(salt); writeLong(createdAt); flush()
            }
        }.toByteArray()
        val rk = KeyRing.deriveKey(passphrase, salt, iterations)
        val backupKey = ByteArray(32).also { java.security.SecureRandom().nextBytes(it) }
        val payload = JSONObject().put("createdAt", createdAt).put("keys", keys)
            .put("files", JSONObject().apply { for ((n, b) in files) put(n, KeyRing.b64(b)) }).toString().toByteArray()
        val wrapped = KeyRing.wrap(backupKey, rk, header)
        val body = KeyRing.wrap(payload, backupKey, header)
        java.io.DataOutputStream(target.outputStream()).use {
            it.write(header); it.writeInt(wrapped.size); it.write(wrapped); it.writeInt(body.size); it.write(body)
        }
    }
}
