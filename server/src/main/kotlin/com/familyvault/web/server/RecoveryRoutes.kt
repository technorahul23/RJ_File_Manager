package com.familyvault.web.server

import familyvault.core.RecoveryService
import familyvault.core.VaultBackup
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.ApplicationCall
import io.ktor.server.request.receive
import io.ktor.server.response.header
import io.ktor.server.response.respond
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

// Recovery (Prompt 9, rule 4): the recovery passphrase, "Unlock with recovery passphrase" and
// the backup file. Always the owner's own data, also while the demo is shown. Passphrases come
// in the request body only (never an address), are never logged, and are wiped after use.

@Serializable
data class RecoveryDto(
    val hasPassphrase: Boolean,
    val needsUnlock: Boolean,
    val unreadable: Boolean,
    val keys: Int,
    val recoverable: Int,
    val passphraseSetAt: Long,
    val lastBackupAt: Long,
    val backupBehind: Boolean,
    val minLength: Int,
    val minWords: Int,
)

@Serializable
data class PassphraseBody(val passphrase: String = "", val current: String = "")

@Serializable
data class RecoveryDoneDto(val ok: Boolean, val reason: String = "", val count: Int = 0, val left: Int = 0, val fileName: String = "", val folder: String = "")

@Serializable
data class BackupFileDto(val name: String, val bytes: Long, val modified: Long)

@Serializable
data class BackupListDto(val ok: Boolean, val reason: String = "", val folder: String = "", val files: List<BackupFileDto> = emptyList())

@Serializable
data class RestoreBody(val name: String = "", val passphrase: String = "")

class RecoveryApi(private val ctx: ServerContext) {
    /** One slow passphrase step at a time (each takes about a second on purpose). */
    private val busy = AtomicBoolean(false)

    /** The folder the owner last picked to restore from. Kept in memory only; the page sends only a name from its list. */
    @Volatile private var restoreFolder: File? = null

    private fun status(): RecoveryDto {
        val s = ctx.ownSorting.recovery.status()
        return RecoveryDto(
            s.hasPassphrase, s.needsUnlock, s.unreadable, s.keys, s.recoverable, s.passphraseSetAt, s.lastBackupAt,
            s.backupBehind, RecoveryService.MIN_LENGTH, RecoveryService.MIN_WORDS,
        )
    }

    private suspend fun <T> slow(onBusy: T, block: () -> T): T {
        if (!busy.compareAndSet(false, true)) return onBusy
        try {
            return withContext(Dispatchers.IO) { block() }
        } finally {
            busy.set(false)
        }
    }

    private suspend fun pick(): Pair<File?, String> {
        val dialog = ctx.pickFolder ?: return null to "NO_PICKER"
        val folder = withContext(Dispatchers.IO) { dialog() } ?: return null to "CANCELLED"
        if (!folder.isDirectory) return null to "NOT_A_FOLDER"
        return folder to ""
    }

    fun install(route: Route) = with(route) {
        get("/api/recovery") {
            call.send(withContext(Dispatchers.IO) { status() })
        }
        post("/api/recovery/passphrase") {
            val body = runCatching { call.receive<PassphraseBody>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            val done = slow(RecoveryDoneDto(false, "WORKING")) {
                val o = ctx.ownSorting.recovery.setPassphrase(body.passphrase.toCharArray(), body.current.takeIf { it.isNotEmpty() }?.toCharArray())
                RecoveryDoneDto(o.ok, o.code ?: "", o.count, o.left)
            }
            call.send(done)
        }
        post("/api/recovery/unlock") {
            val body = runCatching { call.receive<PassphraseBody>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            val done = slow(RecoveryDoneDto(false, "WORKING")) {
                val o = ctx.ownSorting.recovery.unlock(body.passphrase.toCharArray())
                if (o.ok) ctx.restartOwnSorting()
                RecoveryDoneDto(o.ok, o.code ?: "", o.count, o.left)
            }
            call.send(done)
        }
        post("/api/recovery/backup") {
            val body = runCatching { call.receive<PassphraseBody>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            if (!ctx.ownSorting.recovery.status().hasPassphrase) return@post call.send(RecoveryDoneDto(false, RecoveryService.NO_PASSPHRASE))
            val (folder, why) = pick()
            if (folder == null) return@post call.send(RecoveryDoneDto(false, why))
            val done = slow(RecoveryDoneDto(false, "WORKING")) {
                val b = ctx.ownSorting.recovery.backup(folder, body.passphrase.toCharArray())
                RecoveryDoneDto(b.code == null, b.code ?: "", b.stores, 0, b.file?.name ?: "", if (b.code == null) folder.path else "")
            }
            call.send(done)
        }
        post("/api/recovery/backups/find") {
            val (folder, why) = pick()
            if (folder == null) return@post call.send(BackupListDto(false, why))
            restoreFolder = folder
            val files = withContext(Dispatchers.IO) { RecoveryService.backupsIn(folder) }
            call.send(BackupListDto(true, if (files.isEmpty()) "NO_BACKUP_FILE" else "", folder.path, files.map { BackupFileDto(it.name, it.length(), it.lastModified()) }))
        }
        post("/api/recovery/restore") {
            val body = runCatching { call.receive<RestoreBody>() }.getOrNull()
                ?: return@post call.respond(HttpStatusCode.BadRequest, ErrorDto("badRequest"))
            val folder = restoreFolder ?: return@post call.send(RecoveryDoneDto(false, "NO_RESTORE_FOLDER"))
            // Only a name from the list just shown: never a path from the page.
            val file = RecoveryService.backupsIn(folder).firstOrNull { it.name == body.name }
                ?: return@post call.send(RecoveryDoneDto(false, "NO_BACKUP_FILE"))
            val done = slow(RecoveryDoneDto(false, "WORKING")) {
                val pass = body.passphrase.toCharArray()
                try {
                    val r = ctx.restoreBackup(file, pass)
                    RecoveryDoneDto(true, if (r.setAside) "SET_ASIDE" else "", r.stores, 0, file.name)
                } catch (e: VaultBackup.Problem) {
                    RecoveryDoneDto(false, e.code)
                } catch (e: Exception) {
                    RecoveryDoneDto(false, "FAILED")
                } finally {
                    pass.fill(' ')
                }
            }
            call.send(done)
        }
    }

    private suspend inline fun <reified T : Any> ApplicationCall.send(body: T) {
        response.header(HttpHeaders.CacheControl, "no-store")
        respond(body)
    }
}
