// Copied from Family Vault vault/src/main/java/com/familyvault/app/UnlockedCopies.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; PdfBox-Android -> PDFBox 3
// (Loader.loadPDF(RandomAccessReadBuffer)); temp.renameTo(target) -> target.replaceFrom(temp) when
// re-sealing. Prompt 9 (PC): each index line can be sealed ([LineSeal]; the index holds the
// original's path); lines written before stay readable.
package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.io.RandomAccessReadBuffer
import org.apache.pdfbox.pdmodel.PDDocument
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Unlocked copies of password PDFs (spec section 4, step 2), kept encrypted in app storage
 * (excluded from backup and transfer) until T7 saves documents into the vault folders.
 * The original locked file is never changed, moved or deleted.
 *
 * Each copy has its own random 256-bit key, sealed with a [SecretBox]: since T7 a
 * [RecoverableBox], so the recovery passphrase opens the copies too (rule 5).
 * The copy is written in 64 KB parts, each sealed with AES-GCM (part number and a last-part
 * flag bound in), so a big statement never has to fit in memory and a cut-off or reordered
 * file is noticed when read. A copy is kept only after it was read back: not locked any more,
 * same page count, same fingerprint (SHA-256).
 *
 * index.txt (one line per copy, the last one for a path wins): id, SHA-256, pages, size and
 * last-modified time of the original, original path. In app storage only, never reported.
 */
class UnlockedCopies(private val dir: File, private val box: SecretBox, private val lines: LineSeal = LineSeal.Plain) {

    class Copy(val id: String, val sha256: String, val pages: Int, val size: Long, val modified: Long, val path: String)

    private val index = File(dir, "index.txt")

    /**
     * The saved copy of [original] as it is now (same size and time), if there is one and its
     * key still opens it. A copy whose Keystore key was lost does not count: a new one is saved
     * and the old file is kept, never deleted.
     */
    fun copyOf(original: File): Copy? =
        all()[original.path]?.takeIf { it.size == original.length() && it.modified == original.lastModified() && opens(it.id) }

    /** Copies that can still be opened. */
    fun count(): Int = all().values.count { opens(it.id) }

    /** Copies whose key no longer opens them (for example after a Keystore reset). Counted in the report. */
    fun unreadableCount(): Int = all().values.count { file(it.id).isFile && !opens(it.id) }

    /** The copy is there and its sealed key opens (a cheap check; [verify] reads it all). */
    private fun opens(id: String): Boolean = file(id).isFile && try {
        open(id).use { it.read() >= 0 }
    } catch (e: Exception) {
        false
    }

    /**
     * Saves [doc] (opened with its password) without its password, encrypted, then reads it
     * back to check it. True when the copy is saved and checked. The document stays open and
     * can still be read afterwards. On any failure nothing half-written is left behind.
     */
    fun save(original: File, doc: PDDocument): Boolean {
        dir.mkdirs()
        val id = UUID.randomUUID().toString()
        val target = file(id)
        val temp = File(dir, "$id.tmp")
        return try {
            doc.isAllSecurityToBeRemoved = true
            val sha = MessageDigest.getInstance("SHA-256")
            FileOutputStream(temp).use { out ->
                EncryptingStream(out, box).use { enc -> doc.save(DigestStream(enc, sha)) }
                out.fd.sync()
            }
            val fingerprint = sha.digest().toHex()
            val pages = doc.numberOfPages
            if (!temp.renameTo(target)) throw IOException("could not keep the copy")
            if (!verify(id, fingerprint, pages)) throw IOException("the copy did not read back")
            FileOutputStream(index, true).use {
                val line = "$id\t$fingerprint\t$pages\t${original.length()}\t${original.lastModified()}\t${original.path}"
                it.write((lines.seal(line) + "\n").toByteArray(Charsets.UTF_8))
            }
            true
        } catch (e: Exception) {
            // Only this attempt's own new files are removed; nothing else is touched.
            temp.delete()
            target.delete()
            false
        } catch (e: OutOfMemoryError) {
            temp.delete()
            target.delete()
            false
        } finally {
            doc.isAllSecurityToBeRemoved = false
        }
    }

    /** The copy saved for [original] when it was this size and time, if the index has one (it may no longer open). */
    fun indexed(original: File): Copy? = all()[original.path]

    /**
     * T7: copies whose key was sealed before the key ring existed get their key sealed again
     * under the recoverable data key. Each new file is checked (decrypted in full, same
     * fingerprint) before it takes the old one's place. Returns (sealed again, could not).
     */
    fun reseal(): Pair<Int, Int> {
        var done = 0
        var failed = 0
        for (copy in all().values.distinctBy { it.id }) {
            val target = file(copy.id)
            if (!target.isFile) continue
            val temp = File(dir, "${copy.id}.reseal")
            try {
                val current = DataInputStream(FileInputStream(target)).use { data ->
                    val magic = ByteArray(MAGIC.size).also { data.readFully(it) }
                    if (!magic.contentEquals(MAGIC)) throw IOException("not an unlocked copy")
                    val length = data.readInt()
                    if (length !in 1..1024) throw IOException("damaged copy")
                    val sealed = ByteArray(length).also { data.readFully(it) }
                    if (box.isCurrent(sealed)) {
                        true
                    } else {
                        val key = box.open(sealed)
                        try {
                            FileOutputStream(temp).use { out ->
                                val newSealed = box.seal(key)
                                DataOutputStream(out).apply {
                                    write(MAGIC)
                                    writeInt(newSealed.size)
                                    write(newSealed)
                                    flush()
                                }
                                data.copyTo(out)
                                out.fd.sync()
                            }
                        } finally {
                            key.fill(0)
                        }
                        false
                    }
                }
                if (current) continue
                val sha = MessageDigest.getInstance("SHA-256")
                DecryptingStream(FileInputStream(temp), box).use { input ->
                    val buffer = ByteArray(PART)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        sha.update(buffer, 0, n)
                    }
                }
                if (sha.digest().toHex() != copy.sha256 || !target.replaceFrom(temp)) throw IOException("the copy did not read back")
                done++
            } catch (e: Exception) {
                // The old copy stays exactly as it was; only this attempt's own file is removed.
                temp.delete()
                failed++
            }
        }
        return done to failed
    }

    /** Decrypts copy [id] and checks it opens with no password, has [pages] pages and fingerprint [sha256]. */
    fun verify(id: String, sha256: String, pages: Int): Boolean = try {
        val sha = MessageDigest.getInstance("SHA-256")
        val opened = open(id).use { input ->
            Loader.loadPDF(RandomAccessReadBuffer(DigestInput(input, sha)), PdfScratch.memory().streamCache).use {
                !it.isEncrypted && it.numberOfPages == pages
            }
        }
        opened && sha.digest().toHex() == sha256
    } catch (e: Exception) {
        false
    } catch (e: OutOfMemoryError) {
        false
    }

    /** The plain PDF bytes of copy [id], decrypted part by part. Throws if the copy was changed or cut off. */
    fun open(id: String): InputStream {
        val input = FileInputStream(file(id))
        return try {
            DecryptingStream(input, box)
        } catch (e: Exception) {
            input.close()
            throw e
        }
    }

    private fun file(id: String) = File(dir, "$id.fvu")

    private fun all(): Map<String, Copy> {
        val out = linkedMapOf<String, Copy>()
        if (!index.exists()) return out
        index.forEachLine { raw ->
            val line = lines.open(raw) ?: return@forEachLine
            val p = line.split('\t', limit = 6)
            if (p.size == 6) {
                out[p[5]] = Copy(p[0], p[1], p[2].toIntOrNull() ?: 0, p[3].toLongOrNull() ?: -1, p[4].toLongOrNull() ?: -1, p[5])
            }
        }
        return out
    }

    /** Format FVU1: magic, sealed key length and sealed key, 8-byte nonce prefix, then parts. */
    private class EncryptingStream(private val out: OutputStream, box: SecretBox) : OutputStream() {
        private val key = ByteArray(32).also { random.nextBytes(it) }
        private val prefix = ByteArray(8).also { random.nextBytes(it) }
        private val buffer = ByteArray(PART)
        private var filled = 0
        private var part = 0
        private var closed = false
        private val data = DataOutputStream(out)

        init {
            val sealed = box.seal(key)
            data.write(MAGIC)
            data.writeInt(sealed.size)
            data.write(sealed)
            data.write(prefix)
        }

        override fun write(b: Int) {
            if (filled == PART) flushPart(last = false)
            buffer[filled++] = b.toByte()
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            var at = off
            var left = len
            while (left > 0) {
                if (filled == PART) flushPart(last = false)
                val n = minOf(left, PART - filled)
                System.arraycopy(b, at, buffer, filled, n)
                filled += n
                at += n
                left -= n
            }
        }

        private fun flushPart(last: Boolean) {
            val sealed = sealPart(key, prefix, part++, last, buffer, filled)
            data.writeInt(sealed.size)
            data.write(sealed)
            filled = 0
        }

        override fun close() {
            if (closed) return
            closed = true
            // Always ends with a part marked last (possibly empty): a cut-off file is noticed.
            flushPart(last = true)
            data.flush()
            key.fill(0)
        }
    }

    private class DecryptingStream(input: InputStream, box: SecretBox) : InputStream() {
        private val data = DataInputStream(input)
        private val key: ByteArray
        private val prefix = ByteArray(8)
        private var plain = ByteArray(0)
        private var at = 0
        private var part = 0
        private var ended = false

        init {
            val magic = ByteArray(MAGIC.size)
            data.readFully(magic)
            if (!magic.contentEquals(MAGIC)) throw IOException("not an unlocked copy")
            val sealedLength = data.readInt()
            if (sealedLength !in 1..1024) throw IOException("damaged copy")
            val sealed = ByteArray(sealedLength).also { data.readFully(it) }
            key = box.open(sealed)
            data.readFully(prefix)
        }

        private fun next(): Boolean {
            while (at >= plain.size) {
                if (ended) return false
                val length = try {
                    data.readInt()
                } catch (e: EOFException) {
                    throw IOException("the copy is cut off")
                }
                if (length !in TAG_BYTES..PART + TAG_BYTES) throw IOException("damaged copy")
                val sealed = ByteArray(length).also { data.readFully(it) }
                // The last-part flag is bound in: try "not last" first, as almost every part is.
                plain = openPart(key, prefix, part, false, sealed) ?: openPart(key, prefix, part, true, sealed)?.also { ended = true }
                    ?: throw IOException("damaged copy")
                part++
                at = 0
            }
            return true
        }

        override fun read(): Int = if (next()) plain[at++].toInt() and 0xFF else -1

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!next()) return -1
            val n = minOf(len, plain.size - at)
            System.arraycopy(plain, at, b, off, n)
            at += n
            return n
        }

        override fun close() {
            key.fill(0)
            data.close()
        }
    }

    private class DigestStream(out: OutputStream, private val sha: MessageDigest) : FilterOutputStream(out) {
        override fun write(b: Int) {
            sha.update(b.toByte())
            out.write(b)
        }

        override fun write(b: ByteArray, off: Int, len: Int) {
            sha.update(b, off, len)
            out.write(b, off, len)
        }

        // PdfBox closes the stream it saves to; the encrypting stream is closed by its owner.
        override fun close() = flush()
    }

    private class DigestInput(private val input: InputStream, private val sha: MessageDigest) : InputStream() {
        override fun read(): Int = input.read().also { if (it >= 0) sha.update(it.toByte()) }

        override fun read(b: ByteArray, off: Int, len: Int): Int =
            input.read(b, off, len).also { if (it > 0) sha.update(b, off, it) }

        override fun close() = input.close()
    }

    companion object {
        const val KEY_ALIAS = "fv_unlocked_copies"
        private val MAGIC = "FVU1".toByteArray(Charsets.US_ASCII)
        private const val PART = 64 * 1024
        private const val TAG_BYTES = 16
        private val random = SecureRandom()

        fun forApp(context: AppContext): UnlockedCopies =
            UnlockedCopies(File(context.noBackupFilesDir, "unlocked"), RecoverableBox(KEY_ALIAS, KeyRing.forApp(context)))

        private fun nonce(prefix: ByteArray, part: Int): ByteArray = ByteBuffer.allocate(12).put(prefix).putInt(part).array()

        private fun aad(part: Int, last: Boolean): ByteArray = ByteBuffer.allocate(5).putInt(part).put(if (last) 1 else 0).array()

        private fun sealPart(key: ByteArray, prefix: ByteArray, part: Int, last: Boolean, plain: ByteArray, length: Int): ByteArray {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(prefix, part)))
            cipher.updateAAD(aad(part, last))
            return cipher.doFinal(plain, 0, length)
        }

        private fun openPart(key: ByteArray, prefix: ByteArray, part: Int, last: Boolean, sealed: ByteArray): ByteArray? = try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, nonce(prefix, part)))
            cipher.updateAAD(aad(part, last))
            cipher.doFinal(sealed)
        } catch (e: javax.crypto.AEADBadTagException) {
            null
        }

        private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it) }
    }
}
