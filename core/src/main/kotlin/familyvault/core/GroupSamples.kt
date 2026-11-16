package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * Made-up documents that fit no head, for the grouping tests and Diagnostics (rule 2: nothing
 * from real life). The shops, studios and stations are invented. None of them matches a shipped
 * rule, and none names a member, so each waits in the holding list.
 */
object GroupSamples {

    class Doc(val name: String, vararg lines: String) {
        val text: String = lines.joinToString("\n")

        fun write(dir: File): File = File(dir, "$name.txt").also {
            dir.mkdirs()
            it.writeText(text, Charsets.UTF_8)
        }
    }

    /** Three receipts from one bakery: one group. */
    val BAKERY = listOf(
        Doc("bakery-may", "SUNRISE BAKERY AND CAFE", "Shop 4, Lake View Road", "Brown bread loaf Rs 45.00", "Butter cookies Rs 120.00", "Date: 03/05/2025"),
        Doc("bakery-june", "SUNRISE BAKERY AND CAFE", "Shop 4, Lake View Road", "Plum cake Rs 260.00", "Brown bread loaf Rs 45.00", "Date: 14/06/2025"),
        Doc("bakery-july", "SUNRISE BAKERY AND CAFE", "Shop 4, Lake View Road", "Butter cookies Rs 120.00", "Cheese buns Rs 90.00", "Date: 21/07/2025")
    )

    /** Two attendance cards from one studio: another group. */
    val YOGA = listOf(
        Doc("yoga-april", "LOTUS YOGA STUDIO", "Morning batch attendance card", "Sessions attended twelve", "Monthly plan Rs 1,500.00", "Date: 30/04/2025"),
        Doc("yoga-may", "LOTUS YOGA STUDIO", "Morning batch attendance card", "Sessions attended fourteen", "Monthly plan Rs 1,500.00", "Date: 31/05/2025")
    )

    /** Like nothing else: stays in Other/Unsorted. */
    val LONE = Doc("nursery", "GREEN LEAF PLANT NURSERY", "Care guide for indoor ferns", "Water them twice a week", "Keep away from direct sun")

    /** An advert from the same bakery: never grouped. */
    val ADVERT = Doc("bakery-offer", "SUNRISE BAKERY AND CAFE", "Shop 4, Lake View Road", "Festive offer on all cakes", "Apply now for our loyalty card. T&C apply.")

    /**
     * Two travel papers with few words in common: apart by key words alone, together once the
     * embedding model ([TinyModel]) sees that both are about a train journey.
     */
    val TRAVEL = listOf(
        Doc("train-ticket", "Train ticket", "Coach berth journey", "Hillstation express", "Fare Rs 640.00"),
        Doc("platform-pass", "Railway platform pass", "Seat coach", "Hillstation express", "Fare Rs 20.00")
    )

    val WORDS_ONLY: List<Doc> = BAKERY + YOGA + LONE + ADVERT

    // For the AI step: each names no head, date or amount the rules can use, so each waits for it.

    /** Names member A: the AI step's head and date file it, the member found by code. */
    val AI_REPAIR = Doc("repair-estimate", "KIRAN ELECTRICALS", "Repair estimate for kitchen wiring", "Customer: ${SortSamples.MEMBER_A}", "Work to start next week")

    /** Names nobody in the family: whatever the AI step says, it is not filed. */
    val AI_STRANGER = Doc("stranger-estimate", "KIRAN ELECTRICALS", "Repair estimate for garage wiring", "Customer: Somebody Else", "Work to start next month")

    /** The stand-in server always fails on this one. */
    val AI_GARBLED = Doc("garbled-scan", "XQZT VRRM PLOK", "Smudged page of a scan", "Customer: ${SortSamples.MEMBER_A}")

    /** The head the stand-in server answers with. */
    const val AI_HEAD = "Home (shared)/Warranties & Receipts/Other"

    /** The stand-in server's answers to the documents above. */
    fun aiReply(path: String, body: String): FakeModelServer.Reply = when {
        path == LocalModel.MODELS -> FakeModelServer.Reply(200, FakeModelServer.MODELS)
        body.contains("XQZT") -> FakeModelServer.Reply(500, "{\"error\":\"model failed\"}")
        body.contains("Somebody Else") -> FakeModelServer.Reply(
            200, FakeModelServer.chat(FakeModelServer.fields(AI_HEAD, "Kiran Electricals", "05/06/2025", "800", "Somebody Else", "none", "yes"))
        )
        body.contains("kitchen wiring") -> FakeModelServer.Reply(
            200, FakeModelServer.chat(FakeModelServer.fields(AI_HEAD, "Kiran Electricals", "05/06/2025", "1200", SortSamples.MEMBER_A, "none", "yes"))
        )
        else -> FakeModelServer.Reply(200, FakeModelServer.chat("I cannot tell."))
    }
}

/**
 * A stand-in for the owner's local model server, on 127.0.0.1 only, for the tests and
 * Diagnostics. Each request's body is kept; [answer] decides the reply. Nothing leaves the PC.
 */
class FakeModelServer(private val answer: (path: String, body: String) -> Reply) : Closeable {

    class Reply(val status: Int, val body: String, val chunked: Boolean = false, val delayMs: Long = 0, val hangUp: Boolean = false)

    private val server = ServerSocket(0, 50, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
    val port: Int get() = server.localPort
    val address: String get() = "http://127.0.0.1:$port"

    /** Every request: its path and body. */
    val requests = CopyOnWriteArrayList<Pair<String, String>>()

    init {
        thread(isDaemon = true, name = "fake-model-server") {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use { serve(it) } }
            }
        }
    }

    private fun serve(socket: Socket) {
        runCatching {
            socket.soTimeout = 10_000
            val input = BufferedInputStream(socket.getInputStream())
            val requestLine = line(input)
            var length = 0
            while (true) {
                val h = line(input)
                if (h.isEmpty()) break
                if (h.startsWith("content-length:", ignoreCase = true)) length = h.substringAfter(':').trim().toInt()
            }
            val body = ByteArray(length)
            var got = 0
            while (got < length) {
                val n = input.read(body, got, length - got)
                if (n < 0) break
                got += n
            }
            val path = requestLine.split(' ').getOrElse(1) { "" }
            val text = String(body, Charsets.UTF_8)
            requests += path to text
            val reply = answer(path, text)
            if (reply.delayMs > 0) Thread.sleep(reply.delayMs)
            if (reply.hangUp) return
            val out = socket.getOutputStream()
            val bytes = reply.body.toByteArray(Charsets.UTF_8)
            val head = StringBuilder("HTTP/1.1 ${reply.status} X\r\nContent-Type: application/json\r\nConnection: close\r\n")
            if (reply.chunked) head.append("Transfer-Encoding: chunked\r\n\r\n") else head.append("Content-Length: ${bytes.size}\r\n\r\n")
            out.write(head.toString().toByteArray(Charsets.US_ASCII))
            if (reply.chunked) {
                // Two chunks, to prove they are joined.
                val half = bytes.size / 2
                for (part in listOf(bytes.copyOfRange(0, half), bytes.copyOfRange(half, bytes.size))) {
                    out.write("${Integer.toHexString(part.size)}\r\n".toByteArray(Charsets.US_ASCII))
                    out.write(part)
                    out.write("\r\n".toByteArray(Charsets.US_ASCII))
                }
                out.write("0\r\n\r\n".toByteArray(Charsets.US_ASCII))
            } else {
                out.write(bytes)
            }
            out.flush()
        }
    }

    private fun line(input: InputStream): String {
        val b = ByteArrayOutputStream()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (c != '\r'.code) b.write(c)
        }
        return b.toString(Charsets.ISO_8859_1)
    }

    override fun close() {
        server.close()
    }

    companion object {
        /** An OpenAI-style chat answer (llama.cpp's server and Ollama both send this shape). */
        fun chat(content: String): String = JSONObject().put(
            "choices",
            JSONArray().put(JSONObject().put("index", 0).put("message", JSONObject().put("role", "assistant").put("content", content)))
        ).toString()

        /** The seven lines the prompt asks for. */
        fun fields(category: String, issuer: String, date: String, amount: String, names: String, identifiers: String, personal: String): String =
            "Category: $category\nIssuer: $issuer\nDate: $date\nAmount: $amount\nNames: $names\nIdentifiers: $identifiers\nPersonal: $personal"

        val MODELS: String = JSONObject().put("data", JSONArray().put(JSONObject().put("id", "local"))).toString()
    }
}
