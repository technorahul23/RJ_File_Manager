package familyvault.core

import org.junit.jupiter.api.Disabled
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.concurrent.thread
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Review R2 (security), docs/SECURITY_REVIEW.md. Made-up files and keys only, in a temporary
 * folder. "R2-Fn" tests prove a finding: they fail while it is open, so they are switched off
 * with @Disabled; remove @Disabled in the fixing PR. "R2-OK" tests guard what held up.
 */
class SecurityReviewR2CoreTest {

    private fun temp(): File = Files.createTempDirectory("fv-r2-core").toRealPath().toFile()

    private fun ring(root: File) = KeyRing(File(root, "keys/keyring.json")) { DpapiBox(it, File(root, "keys/dpapi")) }

    // ---------------------------------------------------------------- rule 4

    @Disabled("R2-F4 open: remove in the fixing PR")
    @Test
    fun `R2-F4 a data key made before the passphrase is set can be recovered without this PC`() {
        val root = temp()
        val ringFile = File(root, "keys/keyring.json")
        try {
            val ring = ring(root)
            // What the app does on first use: stores are sealed before any passphrase exists.
            SealedJson(File(root, "secrets/members.bin"), RecoverableBox("fv_members", ring)).save(org.json.JSONObject().put("n", 1))
            val c = ring.coverage()
            assertEquals(c.keys, c.recoverable, "data keys wrapped by DPAPI only (rule 4 wants both wraps)")
        } finally {
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- lock after idle

    @Disabled("R2-F7 open: remove in the fixing PR")
    @Test
    fun `R2-F7 a lock whose settings file cannot be opened stays locked`() {
        val root = temp()
        val ringFile = File(root, "keys/keyring.json")
        val store = File(root, "secrets/app-lock.bin")
        try {
            val lock = AppLock(SealedJson(store, RecoverableBox(AppLock.KEY_ALIAS, ring(root))), { false })
            assertEquals(null, lock.change(true, 10, "481937".toCharArray(), null))
            assertTrue(lock.lockNow() == null && lock.isLocked())
            // Someone at the PC damages (or deletes) the one file, and the app is started again.
            store.writeBytes(ByteArray(64) { 7 })
            KeyRing.forget(ringFile)
            val again = AppLock(SealedJson(store, RecoverableBox(AppLock.KEY_ALIAS, ring(root))), { false })
            assertTrue(again.isLocked(), "the app starts unlocked when the lock's file cannot be opened")
        } finally {
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- rule 1: hostile documents

    @Test
    fun `R2-OK reading documents that point at a web address makes no connection`() {
        val root = temp()
        val listener = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
        val hits = CopyOnWriteArrayList<String>()
        val accept = thread(isDaemon = true) {
            while (!listener.isClosed) {
                runCatching { listener.accept().use { s -> hits += s.getInputStream().bufferedReader().readLine().orEmpty() } }
            }
        }
        try {
            val url = "http://127.0.0.1:${listener.localPort}"
            val files = hostileFiles(root, url)
            val reader = DocumentReader(Ocr(WatchChecks.NoOcr))
            val results = files.map { (type, file) ->
                val tally = ReadTally()
                val r = reader.read(file, type, 0, tally, object : ReadControl {})
                "${file.name}=${(r as? ReadResult.Finished)?.status}/${tally.words} words"
            }
            Thread.sleep(500)
            println("R2 hostile documents: " + results.joinToString())
            assertEquals(emptyList(), hits.toList(), "the reader fetched an address named inside a document")
            // The files were really read (so the test would have seen a fetch), not refused at once.
            assertTrue(results.count { !it.contains("/0 words") } >= 4, results.joinToString())
        } finally {
            listener.close()
            accept.join(2_000)
            root.deleteRecursively()
        }
    }

    private fun hostileFiles(root: File, url: String): List<Pair<DocType, File>> {
        val entity = """<!DOCTYPE r [<!ENTITY e SYSTEM "$url/entity"><!ENTITY % p SYSTEM "$url/param"> %p;]>"""
        val html = File(root, "page.html").apply {
            writeText(
                """<!DOCTYPE html PUBLIC "-//W3C//DTD XHTML 1.0 Strict//EN" "$url/dtd">
                |<html><head><link rel="stylesheet" href="$url/css"><script src="$url/js"></script></head>
                |<body><img src="$url/img"><iframe src="$url/frame"></iframe>Hello statement</body></html>""".trimMargin()
            )
        }
        val xhtml = File(root, "page.xhtml").apply {
            writeText("""<?xml version="1.0"?>$entity<html xmlns="http://www.w3.org/1999/xhtml"><body>&e; text</body></html>""")
        }
        val eml = File(root, "mail.eml").apply {
            writeText(
                "From: a@example.invalid\r\nTo: b@example.invalid\r\nSubject: Bill\r\nMIME-Version: 1.0\r\n" +
                    "Content-Type: text/html; charset=utf-8\r\n\r\n<html><body><img src=\"$url/mailimg\">Your bill</body></html>\r\n"
            )
        }
        val docx = zip(
            File(root, "letter.docx"),
            "[Content_Types].xml" to """<?xml version="1.0"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/></Types>""",
            "_rels/.rels" to """<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/></Relationships>""",
            "word/_rels/document.xml.rels" to """<?xml version="1.0"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId9" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/image" Target="$url/relimg" TargetMode="External"/><Relationship Id="rId8" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/attachedTemplate" Target="$url/template.dotm" TargetMode="External"/></Relationships>""",
            "word/document.xml" to """<?xml version="1.0"?>$entity<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"><w:body><w:p><w:r><w:t>Hello &e;</w:t></w:r></w:p></w:body></w:document>""",
        )
        val odt = zip(
            File(root, "note.odt"),
            "mimetype" to "application/vnd.oasis.opendocument.text",
            "META-INF/manifest.xml" to """<?xml version="1.0"?><manifest:manifest xmlns:manifest="urn:oasis:names:tc:opendocument:xmlns:manifest:1.0"><manifest:file-entry manifest:full-path="/" manifest:media-type="application/vnd.oasis.opendocument.text"/><manifest:file-entry manifest:full-path="content.xml" manifest:media-type="text/xml"/></manifest:manifest>""",
            "content.xml" to """<?xml version="1.0"?>$entity<office:document-content xmlns:office="urn:oasis:names:tc:opendocument:xmlns:office:1.0" xmlns:text="urn:oasis:names:tc:opendocument:xmlns:text:1.0"><office:body><office:text><text:p>Hello &e;</text:p></office:text></office:body></office:document-content>""",
        )
        val rtf = File(root, "old.rtf").apply {
            writeText("{\\rtf1\\ansi {\\field{\\*\\fldinst INCLUDEPICTURE \"$url/rtfimg\" \\\\d}{\\fldrslt x}} Hello}")
        }
        return listOf(DocType.HTML to html, DocType.HTML to xhtml, DocType.EML to eml, DocType.DOCX to docx, DocType.ODT to odt, DocType.RTF to rtf)
    }

    private fun zip(file: File, vararg parts: Pair<String, String>): File {
        ZipOutputStream(file.outputStream()).use { z ->
            for ((name, text) in parts) {
                z.putNextEntry(ZipEntry(name))
                z.write(text.toByteArray(Charsets.UTF_8))
                z.closeEntry()
            }
        }
        return file
    }
}
