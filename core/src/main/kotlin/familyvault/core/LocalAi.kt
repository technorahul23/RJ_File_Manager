// AiPrompt (tokensOf, KEY_LINES, fit, cut, prompt, parse) copied from Family Vault
// vault/src/main/java/com/familyvault/app/Gemma.kt at commit ae75b70 (tier D: only the prompt
// shape and the ~1,500-token cut are reused, docs/REUSE_MAP.md); changes: package name; moved out
// of GemmaReader's companion into AiPrompt; "Other/Unsorted" left out through Categories.label as
// before. Everything else in this file is new on the PC.
package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.Locale

/**
 * The address of the owner's local model server (llama.cpp server or Ollama). Loopback only
 * (CLAUDE.md rule 1): `127.x.x.x`, `localhost` or `[::1]`, written out, with a port. The name
 * "localhost" is never looked up: it means 127.0.0.1. Anything else is refused, so the app can
 * never send a document to another computer, even when its settings file is edited by hand.
 */
class LoopbackAddress private constructor(val host: String, val port: Int) {

    /** The exact address to connect to, built from its digits: no name lookup. */
    fun inet(): InetAddress =
        if (host == IPV6) InetAddress.getByAddress(ByteArray(16).also { it[15] = 1 })
        else InetAddress.getByAddress(host.split('.').map { it.toInt().toByte() }.toByteArray())

    /** For the Host line of a request. */
    val hostHeader: String get() = if (host == IPV6) "[::1]:$port" else "$host:$port"

    override fun toString(): String = "http://$hostHeader"

    enum class Refused { EMPTY, NOT_LOOPBACK, NOT_HTTP, NO_PORT, BAD_PORT, HAS_PATH }

    companion object {
        private const val IPV6 = "::1"
        private val IPV4 = Regex("127\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})")
        /** Paths the owner may paste after the address; nothing is kept of them. */
        private val PATHS = setOf("", "/", "/v1", "/v1/")

        /** The address, or why it is refused. */
        fun parse(text: String?): Pair<LoopbackAddress?, Refused?> {
            var s = text?.trim().orEmpty()
            if (s.isEmpty()) return null to Refused.EMPTY
            val scheme = s.indexOf("://")
            if (scheme >= 0) {
                if (!s.substring(0, scheme).equals("http", ignoreCase = true)) return null to Refused.NOT_HTTP
                s = s.substring(scheme + 3)
            }
            val slash = s.indexOf('/')
            val authority = if (slash >= 0) s.substring(0, slash) else s
            val path = if (slash >= 0) s.substring(slash) else ""
            if (path !in PATHS) return null to Refused.HAS_PATH
            // A user name ("me@host") or anything odd in front of the host is never accepted.
            if (authority.any { it == '@' || it.isWhitespace() || it == '\\' || it == '%' }) return null to Refused.NOT_LOOPBACK
            val host: String
            val portText: String?
            if (authority.startsWith("[")) {
                val end = authority.indexOf(']')
                if (end < 0) return null to Refused.NOT_LOOPBACK
                val inside = authority.substring(1, end).lowercase(Locale.ROOT)
                if (inside != IPV6 && inside != "0:0:0:0:0:0:0:1") return null to Refused.NOT_LOOPBACK
                host = IPV6
                val rest = authority.substring(end + 1)
                portText = if (rest.isEmpty()) null else if (rest.startsWith(":")) rest.substring(1) else return null to Refused.NOT_LOOPBACK
            } else {
                val colon = authority.lastIndexOf(':')
                val name = if (colon >= 0) authority.substring(0, colon) else authority
                portText = if (colon >= 0) authority.substring(colon + 1) else null
                host = when {
                    name.equals("localhost", ignoreCase = true) -> "127.0.0.1"
                    IPV4.matches(name) && name.split('.').all { it.toInt() <= 255 && (it == "0" || !it.startsWith("0")) } -> name
                    else -> return null to Refused.NOT_LOOPBACK
                }
            }
            if (portText == null) return null to Refused.NO_PORT
            val port = portText.takeIf { p -> p.isNotEmpty() && p.length <= 5 && p.all { it in '0'..'9' } }?.toInt()
            if (port == null || port !in 1..65535) return null to Refused.BAD_PORT
            return LoopbackAddress(host, port) to null
        }

        fun of(text: String?): LoopbackAddress? = parse(text).first
    }
}

/**
 * The smallest HTTP/1.1 client there can be, for the local model server only: one request per
 * connection, over a plain socket to a [LoopbackAddress]. There is no web client library in the
 * app (rule 1), and this one cannot reach any other computer: the address is built from loopback
 * digits and checked again once connected. Bodies are capped; nothing is logged.
 */
object LocalHttp {

    class Response(val status: Int, val body: String)

    /** Why a request failed, as a short code (never a path, text or the server's own words). */
    class Failed(val code: String, cause: Throwable? = null) : IOException(code, cause)

    const val CONNECT_MS = 3_000
    private const val MAX_HEADER = 64 * 1024
    private const val MAX_BODY = 4 * 1024 * 1024

    fun request(address: LoopbackAddress, method: String, path: String, json: String?, timeoutMs: Int): Response {
        val ip = address.inet()
        if (!ip.isLoopbackAddress) throw Failed("NOT_LOOPBACK")
        val deadline = System.nanoTime() + timeoutMs * 1_000_000L
        Socket().use { socket ->
            try {
                socket.connect(InetSocketAddress(ip, address.port), CONNECT_MS)
            } catch (e: ConnectException) {
                throw Failed(NOT_RUNNING, e)
            } catch (e: SocketTimeoutException) {
                throw Failed(NOT_RUNNING, e)
            }
            if (socket.inetAddress?.isLoopbackAddress != true) throw Failed("NOT_LOOPBACK")
            socket.soTimeout = timeoutMs
            val body = json?.toByteArray(Charsets.UTF_8)
            val head = StringBuilder()
                .append(method).append(' ').append(path).append(" HTTP/1.1\r\n")
                .append("Host: ").append(address.hostHeader).append("\r\n")
                .append("Accept: application/json\r\n")
                .append("Connection: close\r\n")
            if (body != null) {
                head.append("Content-Type: application/json\r\n")
                head.append("Content-Length: ").append(body.size).append("\r\n")
            }
            head.append("\r\n")
            try {
                val out = socket.getOutputStream()
                out.write(head.toString().toByteArray(Charsets.US_ASCII))
                body?.let { out.write(it) }
                out.flush()
                return read(BufferedInputStream(socket.getInputStream()), socket, deadline)
            } catch (e: SocketTimeoutException) {
                throw Failed(NO_ANSWER, e)
            } catch (e: Failed) {
                throw e
            } catch (e: IOException) {
                throw Failed(BROKEN, e)
            }
        }
    }

    private fun read(input: InputStream, socket: Socket, deadline: Long): Response {
        fun tick() {
            val left = (deadline - System.nanoTime()) / 1_000_000L
            if (left <= 0) throw Failed(NO_ANSWER)
            socket.soTimeout = left.toInt().coerceAtLeast(1)
        }
        var headerBytes = 0
        fun line(): String {
            val b = ByteArrayOutputStream()
            while (true) {
                tick()
                val c = input.read()
                if (c < 0) throw Failed(BROKEN)
                if (++headerBytes > MAX_HEADER) throw Failed(BROKEN)
                if (c == '\n'.code) break
                if (c != '\r'.code) b.write(c)
            }
            return b.toString(Charsets.ISO_8859_1)
        }
        val statusLine = line()
        val status = Regex("^HTTP/1\\.[01] (\\d{3})").find(statusLine)?.groupValues?.get(1)?.toInt() ?: throw Failed(BROKEN)
        var length = -1L
        var chunked = false
        while (true) {
            val h = line()
            if (h.isEmpty()) break
            val colon = h.indexOf(':')
            if (colon <= 0) continue
            val name = h.substring(0, colon).trim().lowercase(Locale.ROOT)
            val value = h.substring(colon + 1).trim()
            when (name) {
                "content-length" -> length = value.toLongOrNull() ?: throw Failed(BROKEN)
                "transfer-encoding" -> chunked = value.lowercase(Locale.ROOT).contains("chunked")
            }
        }
        val body = ByteArrayOutputStream()
        fun take(n: Long) {
            if (body.size() + n > MAX_BODY) throw Failed(TOO_LONG)
            val buf = ByteArray(8192)
            var left = n
            while (left > 0) {
                tick()
                val got = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (got < 0) throw Failed(BROKEN)
                body.write(buf, 0, got)
                left -= got
            }
        }
        when {
            chunked -> while (true) {
                val size = line().substringBefore(';').trim().toLongOrNull(16) ?: throw Failed(BROKEN)
                if (size == 0L) break
                take(size)
                line()
            }
            length >= 0 -> take(length)
            else -> {
                val buf = ByteArray(8192)
                while (true) {
                    tick()
                    val got = input.read(buf)
                    if (got < 0) break
                    if (body.size() + got > MAX_BODY) throw Failed(TOO_LONG)
                    body.write(buf, 0, got)
                }
            }
        }
        return Response(status, body.toString(Charsets.UTF_8))
    }

    // Short codes for the screen; the words are in the strings file.
    const val NOT_RUNNING = "NOT_RUNNING"
    const val NO_ANSWER = "NO_ANSWER"
    const val BROKEN = "BROKEN"
    const val TOO_LONG = "TOO_LONG"
}

/** What the AI step needs from a model: one question per document, and a short reply for a group's name. */
interface AiAsker : Closeable {
    fun ask(text: String, categories: List<String>): Classifier.GemmaAnswer
    fun reply(prompt: String): String
    override fun close() {}
}

/**
 * The owner's local model server, through its OpenAI-style chat route (`/v1/chat/completions`),
 * which both llama.cpp's server and Ollama offer. One request per document, so documents never
 * mix. At most ~1,500 tokens of a document are sent ([AiPrompt.fit]). Answers stay in memory.
 */
class LocalModel(
    private val address: LoopbackAddress,
    /** Ollama needs the model's name; llama.cpp's server ignores it. */
    private val model: String,
    private val timeoutMs: Int = TIMEOUT_MS
) : AiAsker {

    override fun reply(prompt: String): String {
        val body = JSONObject()
            .put("model", model.trim().ifEmpty { "local" })
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            .put("temperature", 0)
            .put("max_tokens", ANSWER_TOKENS)
            .put("stream", false)
        val r = LocalHttp.request(address, "POST", CHAT, body.toString(), timeoutMs)
        if (r.status != 200) throw LocalHttp.Failed("HTTP_${r.status}")
        val o = try {
            JSONObject(r.body)
        } catch (e: Exception) {
            throw LocalHttp.Failed(NOT_JSON)
        }
        val content = o.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")?.optString("content")
            ?: o.optJSONObject("message")?.optString("content")
        if (content.isNullOrBlank()) throw LocalHttp.Failed(EMPTY)
        return content
    }

    /** The fields of one document. An answer with none of the fields counts as a failure. */
    override fun ask(text: String, categories: List<String>): Classifier.GemmaAnswer {
        val answer = AiPrompt.parse(reply(AiPrompt.prompt(text, categories)))
        val empty = answer.category == null && answer.issuer == null && answer.date == null && answer.amount == null &&
            answer.names.isEmpty() && answer.identifiers.isEmpty() && answer.personal == null
        if (empty) throw LocalHttp.Failed(NO_FIELDS)
        return answer
    }

    /** Is a model server there? Empty when it answers its list of models; else a short code. */
    fun check(): String = try {
        val r = LocalHttp.request(address, "GET", MODELS, null, CHECK_MS)
        when {
            r.status != 200 -> "HTTP_${r.status}"
            runCatching { JSONObject(r.body) }.isFailure -> NOT_JSON
            else -> ""
        }
    } catch (e: LocalHttp.Failed) {
        e.code
    } catch (e: Exception) {
        LocalHttp.BROKEN
    }

    companion object {
        const val CHAT = "/v1/chat/completions"
        const val MODELS = "/v1/models"
        /** A local model on a PC's processor can be slow: two minutes per document. */
        const val TIMEOUT_MS = 120_000
        const val CHECK_MS = 5_000
        const val ANSWER_TOKENS = 300
        const val NOT_JSON = "NOT_JSON"
        const val EMPTY = "EMPTY_ANSWER"
        const val NO_FIELDS = "NO_FIELDS"
    }
}

/** The prompt sent to the local model, and how its answer is read (copied, see the header). */
object AiPrompt {
    /** Gemma.kt R1: a document's part of any prompt is cut to this many tokens. */
    const val DOC_TOKENS = 1500
    private const val MAX_LINE = 300

    /** About how many tokens [s] takes: one per 3 Latin characters, one per other character (Hindi). Errs high. */
    fun tokensOf(s: CharSequence): Int {
        var latin = 0
        var other = 0
        for (c in s) if (c.code < 128) latin++ else other++
        return (latin + 2) / 3 + other
    }

    /**
     * Lines worth keeping when a document is too long, most useful first: IFSC codes and the
     * lines that name a person or an account; then dates and amounts; then any other number.
     * English or Hindi labels.
     */
    private val KEY_LINES = listOf(
        Regex(
            "\\b[A-Z]{4}0[A-Z0-9]{6}\\b|(?i)\\b(name|mr|mrs|ms|shri|smt|kumari|dear|patient|customer|holder|nominee|a/c|account|acct|" +
                "ifsc|pan|aadhaar|policy|consumer|folio|member)\\b|नाम|खाता"
        ),
        Regex(
            "\\b\\d{1,2}[/.-]\\d{1,2}[/.-]\\d{2,4}\\b|₹|(?i)\\b(rs|inr|amount|total|balance|due|premium|date|dated|period|statement|" +
                "invoice|bill)\\b|राशि|दिनांक|तारीख"
        ),
        Regex("\\d")
    )

    /**
     * The part of [text] that goes into a prompt, at most [maxTokens]: the start of page 1 (two
     * fifths of the room), then the lines with IFSC codes, names and account numbers, then
     * those with dates and amounts, then other numbers, while they fit; kept in their order.
     * In memory only.
     */
    fun fit(text: String, maxTokens: Int = DOC_TOKENS): String {
        if (tokensOf(text) <= maxTokens) return text
        val lines = text.lineSequence().map { it.trim().take(MAX_LINE) }.filter { it.isNotEmpty() }.toList()
        val kept = sortedMapOf<Int, String>()
        var used = 0
        var next = 0
        val head = maxTokens * 2 / 5
        while (next < lines.size) {
            val cost = tokensOf(lines[next]) + 1
            if (used + cost > head) break
            kept[next] = lines[next]
            used += cost
            next++
        }
        for (key in KEY_LINES) {
            for (i in next until lines.size) {
                if (i in kept) continue
                val line = lines[i]
                if (!key.containsMatchIn(line)) continue
                val cost = tokensOf(line) + 1
                if (used + cost > maxTokens) continue
                kept[i] = line
                used += cost
            }
        }
        // Nothing fitted (one very long line): its start, cut to the room.
        if (kept.isEmpty() && lines.isNotEmpty()) return cut(lines[0], maxTokens)
        return kept.values.joinToString("\n")
    }

    private fun cut(line: String, maxTokens: Int): String {
        var end = line.length
        while (end > 0 && tokensOf(line.substring(0, end)) > maxTokens) end = end * 3 / 4
        return line.substring(0, end)
    }

    /** [categories]: the owner's heads, "Other/Unsorted" left out: the model suggests a new one instead. */
    fun prompt(text: String, categories: List<String>): String = buildString {
        append("You sort a family's documents. Read the document below and reply with only these seven lines:\n")
        append("Category: <one category from the list, or new: <suggested name>>\n")
        append("Issuer: <bank, company or office that issued it>\n")
        append("Date: <document date, DD/MM/YYYY>\n")
        append("Amount: <main amount in rupees, or none>\n")
        append("Names: <person names found, separated by ;>\n")
        append("Identifiers: <every account, customer ID, card last 4, policy, PAN, Aadhaar last 4, voter ID, mobile and consumer number found, separated by ;>\n")
        append("Personal: <yes if it is a personal record of someone, no if it is general information or an advert>\n\n")
        append("Categories:\n")
        for (c in categories.filter { it != Categories.label(Categories.UNSORTED) }) append("- ").append(c).append('\n')
        append("\nDocument:\n")
        append(fit(text))
    }

    /** Reads the seven lines. Missing or "none" fields are null. */
    fun parse(answer: String): Classifier.GemmaAnswer {
        val fields = mutableMapOf<String, String>()
        for (line in answer.lines()) {
            val cut = line.indexOf(':')
            if (cut <= 0) continue
            val key = line.substring(0, cut).trim().trim('*', '-', ' ').lowercase(Locale.US)
            val value = line.substring(cut + 1).trim().trim('*', ' ')
            if (key in KEYS && key !in fields) fields[key] = value
        }
        fun field(k: String) = fields[k]?.takeUnless { it.isEmpty() || it.equals("none", true) || it.equals("unknown", true) || it == "-" }
        fun list(k: String) = field(k)?.split(';', ',')?.map { it.trim() }?.filter { it.isNotEmpty() && !it.equals("none", true) }.orEmpty()
        val personal = field("personal")?.lowercase(Locale.US)?.let {
            when {
                it.startsWith("yes") -> true
                it.startsWith("no") -> false
                else -> null
            }
        }
        return Classifier.GemmaAnswer(
            field("category")?.removePrefix("new:")?.trim(), field("issuer"), field("date"), field("amount"),
            list("names"), list("identifiers"), personal
        )
    }

    private val KEYS = setOf("category", "issuer", "date", "amount", "names", "identifiers", "personal")
}

/**
 * The owner's choices for the optional AI step and for grouping (Prompt 6, docs/SPEC.md sections
 * 5 and 6). Sealed like the other settings. The AI step is off until the owner turns it on with
 * a loopback address; the grouping limit is 70 % (70 to 90); no embedding model until the owner
 * selects its folder.
 */
class AiSettings(private val store: SealedJson) {

    /** On only with an address that is still loopback (a file edited by hand cannot point elsewhere). */
    val on: Boolean get() = store.load()?.optBoolean(ON) == true && address != null

    val addressText: String get() = store.load()?.optString(ADDRESS).orEmpty()

    /** The saved address, checked again each time it is read. */
    val address: LoopbackAddress? get() = LoopbackAddress.of(addressText)

    val model: String get() = store.load()?.optString(MODEL).orEmpty()

    val groupPercent: Int get() = (store.load()?.optInt(PERCENT, Grouper.DEFAULT_PERCENT) ?: Grouper.DEFAULT_PERCENT).coerceIn(Grouper.MIN_PERCENT, Grouper.MAX_PERCENT)

    /** The folder holding the embedding model the owner chose (model.onnx and vocab.txt), or null. */
    val embedFolder: File? get() = store.load()?.optString(EMBED)?.takeIf { it.isNotEmpty() }?.let { File(it) }

    /** Saves the server's address and model name. A non-loopback address is refused and nothing is saved. */
    fun setServer(addressText: String, model: String): LoopbackAddress.Refused? {
        val (address, refused) = LoopbackAddress.parse(addressText)
        if (address == null) return refused
        val clean = model.trim().take(MODEL_MAX).filter { it.isLetterOrDigit() || it in MODEL_CHARS }
        return if (edit { it.put(ADDRESS, address.toString()).put(MODEL, clean) }) null else LoopbackAddress.Refused.EMPTY
    }

    /** False when it cannot be turned on (no loopback address saved) or not saved. */
    fun setOn(on: Boolean): Boolean {
        if (on && address == null) return false
        return edit { it.put(ON, on) }
    }

    fun setGroupPercent(percent: Int): Boolean = edit { it.put(PERCENT, percent.coerceIn(Grouper.MIN_PERCENT, Grouper.MAX_PERCENT)) }

    fun setEmbedFolder(folder: File?): Boolean = edit { it.put(EMBED, folder?.absolutePath.orEmpty()) }

    private fun edit(change: (JSONObject) -> Unit): Boolean = synchronized(this) {
        val state = store.load() ?: return false
        change(state)
        store.save(state)
    }

    companion object {
        const val KEY_ALIAS = "fv_ai_settings"
        private const val ON = "aiOn"
        private const val ADDRESS = "aiAddress"
        private const val MODEL = "aiModel"
        private const val PERCENT = "groupPercent"
        private const val EMBED = "embedFolder"
        private const val MODEL_MAX = 100
        private const val MODEL_CHARS = ".:-_/"
    }
}

/**
 * How often the AI step failed on each waiting document: path, file key and tries, sealed (the
 * phone kept this in a plain file; paths stay sealed on the PC). A changed file starts again.
 */
class AiFailures(private val store: SealedJson) {

    /** Adds one failure for [path] at [key]; returns its tries so far. */
    fun fail(path: String, key: String): Int = synchronized(this) {
        val state = store.load() ?: return MAX_FAILS
        val earlier = state.optJSONObject(path)?.takeIf { it.optString("key") == key }?.optInt("tries") ?: 0
        state.put(path, JSONObject().put("key", key).put("tries", earlier + 1))
        // A store that cannot be written must not make the queue ask forever: count it as given up.
        if (!store.save(state)) return MAX_FAILS
        earlier + 1
    }

    fun tries(path: String, key: String): Int = store.load()?.optJSONObject(path)?.takeIf { it.optString("key") == key }?.optInt("tries") ?: 0

    fun clear(path: String) {
        synchronized(this) {
            val state = store.load() ?: return
            if (state.remove(path) != null) store.save(state)
        }
    }

    companion object {
        const val KEY_ALIAS = "fv_ai_failures"
        /** The AI step tries a document this many times before it is set aside for the owner (Gemma.kt R1). */
        const val MAX_FAILS = 2
    }
}
