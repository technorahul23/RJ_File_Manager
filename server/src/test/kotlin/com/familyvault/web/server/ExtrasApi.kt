package com.familyvault.web.server

import com.familyvault.web.core.AppPaths
import com.familyvault.web.core.SessionToken
import familyvault.core.AppContext
import familyvault.core.DocumentReader
import familyvault.core.DpapiBox
import familyvault.core.KeyRing
import familyvault.core.Ocr
import familyvault.core.SaveJob
import familyvault.core.SortService
import familyvault.core.WatchChecks
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlinx.serialization.json.Json
import java.io.File
import java.nio.file.Files
import kotlin.test.assertEquals

/**
 * For the Prompt 8 route tests: the app's server on a made-up data folder, with a Holding folder
 * and a picker of its own, and requests that pass the Host, Origin and token checks.
 */
class ExtrasApi(val root: File, val ctx: ServerContext, private val port: Int, private val token: SessionToken, private val app: ApplicationTestBuilder) {
    val json = Json { ignoreUnknownKeys = true }
    private val ownHost = "127.0.0.1:$port"
    private val cookie = "fv_session_$port=${token.reveal()}"

    suspend fun read(path: String): String {
        val r = app.client.get(path) {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Cookie, cookie)
        }
        assertEquals(HttpStatusCode.OK, r.status, path)
        return r.bodyAsText()
    }

    /** The answer's status only (Prompt 9: 423 while locked). */
    suspend fun statusOf(path: String): HttpStatusCode = app.client.get(path) {
        header(HttpHeaders.Host, ownHost)
        header(HttpHeaders.Cookie, cookie)
    }.status

    suspend fun post(path: String, body: String = "{}"): String {
        val r = app.client.post(path) {
            header(HttpHeaders.Host, ownHost)
            header(HttpHeaders.Origin, "http://$ownHost")
            header(HttpHeaders.Cookie, cookie)
            contentType(ContentType.Application.Json)
            setBody(body)
        }
        assertEquals(HttpStatusCode.OK, r.status, path)
        return r.bodyAsText()
    }

    companion object {
        /** [picked]: what the folder window "returns" in the test (null: cancelled). */
        fun run(port: Int, picked: () -> File? = { null }, block: suspend ExtrasApi.() -> Unit) = testApplication {
            val root = Files.createTempDirectory("fv-extras-api").toRealPath().toFile()
            val paths = AppPaths(root.toPath().resolve("FamilyVaultWeb")).ensureCreated()
            val holding = File(root, "Holding")
            val token = SessionToken.create()
            val ctx = ServerContext(
                paths, token, port = { port }, boundHosts = { listOf("127.0.0.1") }, pickFolder = picked,
                makeSorting = { app ->
                    val keys = File(app.dataDir, "keys/dpapi")
                    SortService(
                        app.dataDir, KeyRing(KeyRing.fileFor(app)) { DpapiBox(it, keys) }, DpapiBox(SaveJob.FILE_KEY_ALIAS, keys),
                        makeReader = { DocumentReader(Ocr(WatchChecks.NoOcr)) }, holdingRootFor = { holding },
                    )
                },
            )
            application { familyVaultModule(ctx) }
            try {
                ExtrasApi(root, ctx, port, token, this).block()
            } finally {
                ctx.close()
                KeyRing.forget(KeyRing.fileFor(AppContext(paths.root.toFile())))
                root.deleteRecursively()
            }
        }
    }
}
