package com.familyvault.web.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 9: the recovery routes. Passphrases go in the body only; answers are codes and counts. */
class RecoveryApiTest {
    private val pass = "made up words for the route test"

    @Test
    fun `set a passphrase, make a backup file, find it and restore it on this PC's fresh copy`() {
        var picked: File? = null
        ExtrasApi.run(41_251, picked = { picked }) {
            val before = json.decodeFromString<RecoveryDto>(read("/api/recovery"))
            assertFalse(before.hasPassphrase)
            assertEquals(16, before.minLength)
            assertEquals(5, before.minWords)

            val short = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/passphrase", """{"passphrase":"too short"}"""))
            assertEquals("TOO_SHORT", short.reason)
            assertEquals("NO_PASSPHRASE", json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/backup", """{"passphrase":"x"}""")).reason)

            val set = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/passphrase", """{"passphrase":"$pass"}"""))
            assertTrue(set.ok, set.reason)
            val after = json.decodeFromString<RecoveryDto>(read("/api/recovery"))
            assertTrue(after.hasPassphrase && after.backupBehind && !after.needsUnlock)
            assertEquals(after.keys, after.recoverable)

            // Changing needs the one in use.
            val wrong = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/passphrase", """{"passphrase":"another made up long one","current":"not it, not it, not it"}"""))
            assertEquals("WRONG_PASSPHRASE", wrong.reason)

            // The backup goes to a folder outside the app's data, picked in the folder window.
            val usb = File(root, "usb").apply { mkdirs() }
            picked = usb
            val wrongBackup = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/backup", """{"passphrase":"not it, not it, not it"}"""))
            assertEquals("WRONG_PASSPHRASE", wrongBackup.reason)
            assertEquals(0, usb.listFiles()!!.count { it.name.endsWith(".fvb") })
            val made = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/backup", """{"passphrase":"$pass"}"""))
            assertTrue(made.ok, made.reason)
            assertTrue(File(usb, made.fileName).isFile && made.fileName.endsWith(".fvb"))
            assertFalse(json.decodeFromString<RecoveryDto>(read("/api/recovery")).backupBehind)

            val list = json.decodeFromString<BackupListDto>(post("/api/recovery/backups/find"))
            assertEquals(listOf(made.fileName), list.files.map { it.name })
            // Only a name from that list: a path from the page is refused.
            val path = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/restore", """{"name":"..\\\\x.fvb","passphrase":"$pass"}"""))
            assertEquals("NO_BACKUP_FILE", path.reason)
            // This PC has the data with a passphrase already: nothing is changed.
            val has = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/restore", """{"name":"${made.fileName}","passphrase":"$pass"}"""))
            assertEquals("HAS_DATA", has.reason)
            assertTrue(json.decodeFromString<RecoveryDto>(read("/api/recovery")).hasPassphrase)
        }
    }

    @Test
    fun `unlock with no passphrase set says so`() = ExtrasApi.run(41_252) {
        val r = json.decodeFromString<RecoveryDoneDto>(post("/api/recovery/unlock", """{"passphrase":"$pass"}"""))
        assertEquals("NO_PASSPHRASE", r.reason)
    }
}
