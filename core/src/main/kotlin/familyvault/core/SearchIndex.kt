package familyvault.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.security.SecureRandom
import java.sql.Connection
import java.sql.DriverManager
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * The search index (Prompt 7, docs/SPEC.md section 8): instant search as you type, in English
 * and Hindi with sound-alike keys ([SearchWords]), over a SQLite FTS5 table. New on the PC.
 *
 * Encrypted: no word, name or path is ever written in plain form.
 * - Every word of a document goes into FTS5 only as a keyed hash (HMAC-SHA-256, 80 bits,
 *   written as a "t…" token), and so do its first 1 to 6 letters, which is what makes search
 *   as you type work without the words themselves.
 * - What the screen shows for a hit (name, folder, head, people, year, type) is sealed with
 *   AES-256-GCM in the `docs` table, and the path only as a keyed hash.
 * - The secret for both is sealed in a side file ([SealedJson] under a [RecoverableBox]: DPAPI
 *   and the recovery passphrase).
 *
 * The sealed rows are opened once into memory when the index opens; the filters (member, head,
 * year, type) and the 50-row pages work on those. The index can always be built again from the
 * kept texts, so a damaged file is set aside under a new name (rule 6) and a new one started.
 */
class SearchIndex(private val file: File, secretStore: SealedJson) : Closeable {

    /** One document to index. [text] stays in memory; only its hashed words are written. */
    class Entry(
        val path: String,
        /** "size:modified": a changed file is indexed again. */
        val key: String,
        val name: String,
        val folder: String,
        /** Where its sorted copy is or would go; null when it waits. */
        val to: String?,
        val memberIds: List<String>,
        val memberNames: List<String>,
        val head: String?,
        val date: String?,
        val year: String?,
        val type: String,
        val text: String?
    )

    /** One result, for the owner's own screen only. */
    class Hit(
        val path: String,
        val name: String,
        val folder: String,
        val to: String?,
        val memberIds: List<String>,
        val memberNames: List<String>,
        val head: String?,
        val year: String?,
        val type: String
    )

    class Filter(val memberId: String? = null, val head: String? = null, val year: String? = null, val type: String? = null)

    class Page(val hits: List<Hit>, val total: Int, val page: Int, val pages: Int)

    class Facets(val members: List<Pair<String, String>>, val heads: List<String>, val years: List<String>, val types: List<String>)

    private var conn: Connection? = null
    private val wordKey: ByteArray?
    private val pathKey: ByteArray?
    private val bodyKey: ByteArray?
    private val shown = HashMap<Long, Hit>()

    /** False when the secret cannot be opened: search then finds nothing and says so. */
    val usable: Boolean get() = conn != null && wordKey != null

    init {
        val secret = secretOf(secretStore)
        wordKey = secret?.let { hmac(it, "words".toByteArray()) }
        pathKey = secret?.let { hmac(it, "path".toByteArray()) }
        bodyKey = secret?.let { hmac(it, "body".toByteArray()) }
        if (secret != null) {
            conn = open() ?: run {
                setAside()
                open()
            }
            if (conn != null && !loadShown()) {
                // Rows that cannot be opened: the whole file is set aside and built again.
                runCatching { conn?.close() }
                setAside()
                shown.clear()
                conn = open()
            }
        }
    }

    private fun setAside() {
        if (file.exists()) file.renameTo(File(file.parentFile, "${file.name}.damaged-${System.currentTimeMillis()}"))
        for (side in listOf("-wal", "-shm")) File(file.path + side).takeIf { it.exists() }?.let {
            it.renameTo(File(file.parentFile, "${it.name}.damaged-${System.currentTimeMillis()}"))
        }
    }

    private fun secretOf(store: SealedJson): ByteArray? = try {
        val state = store.load()
        val kept = state?.optString("secret").orEmpty()
        when {
            state == null -> null
            kept.isNotEmpty() -> Base64.getDecoder().decode(kept)
            else -> ByteArray(32).also { SecureRandom().nextBytes(it) }
                .takeIf { store.save(JSONObject().put("secret", Base64.getEncoder().encodeToString(it))) }
        }
    } catch (e: Exception) {
        null
    }

    private fun open(): Connection? = try {
        file.parentFile?.mkdirs()
        val c = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        try {
            c.createStatement().use {
                it.execute("PRAGMA journal_mode=WAL")
                it.execute("PRAGMA synchronous=NORMAL")
                it.execute(
                    "CREATE TABLE IF NOT EXISTS docs (id INTEGER PRIMARY KEY, path_key BLOB NOT NULL UNIQUE, " +
                        "stamp BLOB NOT NULL, body BLOB NOT NULL)"
                )
                // Contentless: FTS5 keeps only its own index of the hashed tokens, never a copy of them.
                it.execute("CREATE VIRTUAL TABLE IF NOT EXISTS words USING fts5(t, content='', contentless_delete=1)")
                it.executeQuery("SELECT count(*) FROM docs").use { r -> r.next() }
            }
            c.autoCommit = false
            c
        } catch (e: Exception) {
            runCatching { c.close() }
            null
        }
    } catch (e: Exception) {
        null
    } catch (e: LinkageError) {
        null
    }

    private fun loadShown(): Boolean = try {
        conn!!.createStatement().use { s ->
            s.executeQuery("SELECT id, body FROM docs").use { r ->
                while (r.next()) shown[r.getLong(1)] = hitOf(JSONObject(String(unseal(r.getBytes(2)), Charsets.UTF_8)))
            }
        }
        true
    } catch (e: Exception) {
        false
    }

    // ---------------------------------------------------------------- building

    /**
     * Brings the index in line with [entries]: new and changed documents are indexed, gone ones
     * taken out, unchanged ones left. Returns how many rows changed (a count only).
     */
    @Synchronized fun update(entries: List<Entry>): Int {
        val c = conn ?: return 0
        val existing = HashMap<String, Pair<Long, ByteArray>>()
        c.createStatement().use { s ->
            s.executeQuery("SELECT id, path_key, stamp FROM docs").use { r ->
                while (r.next()) existing[hex(r.getBytes(2))] = r.getLong(1) to r.getBytes(3)
            }
        }
        var changed = 0
        val wanted = HashSet<String>()
        try {
            for (e in entries) {
                val pk = keyOf(e.path)
                val pkHex = hex(pk)
                if (!wanted.add(pkHex)) continue
                val body = bodyOf(e)
                val stamp = mac(wordKey!!, "stamp\n${e.key}\n$body")
                val old = existing[pkHex]
                if (old != null && old.second.contentEquals(stamp)) continue
                if (old != null) remove(c, old.first)
                val id = c.prepareStatement("INSERT INTO docs (path_key, stamp, body) VALUES (?,?,?)").use { s ->
                    s.setBytes(1, pk)
                    s.setBytes(2, stamp)
                    s.setBytes(3, seal(body.toByteArray(Charsets.UTF_8)))
                    s.executeUpdate()
                    c.createStatement().use { q -> q.executeQuery("SELECT last_insert_rowid()").use { r -> r.next(); r.getLong(1) } }
                }
                c.prepareStatement("INSERT INTO words (rowid, t) VALUES (?,?)").use { s ->
                    s.setLong(1, id)
                    s.setString(2, tokensOf(e).joinToString(" "))
                    s.executeUpdate()
                }
                shown[id] = hitOf(JSONObject(body))
                changed++
            }
            for ((pkHex, old) in existing) {
                if (pkHex in wanted) continue
                remove(c, old.first)
                changed++
            }
            c.commit()
        } catch (e: Exception) {
            runCatching { c.rollback() }
            // What is in memory may now be ahead of the file: read it again.
            shown.clear()
            loadShown()
            throw e
        }
        return changed
    }

    private fun remove(c: Connection, id: Long) {
        c.prepareStatement("DELETE FROM words WHERE rowid=?").use { it.setLong(1, id); it.executeUpdate() }
        c.prepareStatement("DELETE FROM docs WHERE id=?").use { it.setLong(1, id); it.executeUpdate() }
        shown.remove(id)
    }

    private fun bodyOf(e: Entry): String = JSONObject()
        .put("path", e.path).put("name", e.name).put("folder", e.folder).put("to", e.to ?: JSONObject.NULL)
        .put("memberIds", JSONArray(e.memberIds)).put("memberNames", JSONArray(e.memberNames))
        .put("head", e.head ?: JSONObject.NULL).put("year", e.year ?: JSONObject.NULL).put("type", e.type)
        .toString()

    private fun hitOf(o: JSONObject): Hit {
        fun list(k: String) = o.optJSONArray(k)?.let { a -> (0 until a.length()).map { a.getString(it) } }.orEmpty()
        fun text(k: String) = if (o.isNull(k)) null else o.optString(k).takeIf { it.isNotEmpty() }
        return Hit(
            o.getString("path"), o.optString("name"), o.optString("folder"), text("to"), list("memberIds"), list("memberNames"),
            text("head"), text("year"), o.optString("type")
        )
    }

    /** The hashed words of a document: each whole word, and its first 1 to 6 letters. */
    private fun tokensOf(e: Entry): Set<String> {
        val source = buildString {
            e.text?.let { append(it.take(MAX_TEXT)).append('\n') }
            append(e.name.substringBeforeLast('.').replace(NAME_BREAKS, " ")).append('\n')
            e.head?.let { append(it.replace('/', ' ')).append('\n') }
            e.memberNames.forEach { append(it).append('\n') }
            append(SearchWords.dateWords(e.date))
        }
        val out = LinkedHashSet<String>()
        for (word in SearchWords.key(source).split(' ')) {
            if (word.isEmpty() || word.length > MAX_WORD) continue
            out += token("w", word)
            // Its first 1 to 6 letters: a typed word of 2 letters or more can have a 1-letter key ("acc" is "k").
            for (n in 1..minOf(PREFIX, word.length)) out += token("p", word.take(n))
        }
        return out
    }

    private fun token(kind: String, word: String): String = "t" + hex(mac(wordKey!!, "$kind:$word").copyOf(TOKEN_BYTES))

    // ---------------------------------------------------------------- searching

    /**
     * The documents that have every typed word (or a word that means the same, [SearchWords.alike]).
     * The last word may be unfinished: it matches the start of a word. Sorted by name, 50 a page.
     */
    @Synchronized fun search(query: String, filter: Filter = Filter(), page: Int = 0): Page {
        val ids: Set<Long>? = matchIds(query)
        val hits = shown.entries.asSequence()
            .filter { ids == null || it.key in ids }
            .map { it.value }
            .filter { h ->
                (filter.memberId == null || filter.memberId in h.memberIds) &&
                    (filter.head == null || h.head == filter.head || h.head?.startsWith(filter.head + "/") == true) &&
                    (filter.year == null || h.year == filter.year) &&
                    (filter.type == null || h.type == filter.type)
            }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { h: Hit -> h.name }.thenBy { it.path })
            .toList()
        val range = Paging.range(hits.size, page)
        return Page(hits.slice(range), hits.size, Paging.clamp(hits.size, page), Paging.pages(hits.size))
    }

    /** Null: no words typed (every document). Empty: nothing matches. */
    private fun matchIds(query: String): Set<Long>? {
        val c = conn ?: return if (query.isBlank()) null else emptySet()
        val terms = SearchWords.terms(query)
        if (terms.isEmpty()) return null
        val groups = mutableListOf<String>()
        for ((i, term) in terms.withIndex()) {
            val last = i == terms.lastIndex && !query.last().isWhitespace()
            // A single letter still being typed narrows nothing yet.
            if (last && SearchWords.length(term) < 2) continue
            val options = mutableListOf<String>()
            for ((n, alt) in SearchWords.alike(term).withIndex()) {
                val words = SearchWords.key(alt).trim().split(' ').filter { it.isNotEmpty() }
                if (words.isEmpty()) continue
                val parts = words.mapIndexed { w, word ->
                    // Only the typed word itself may be unfinished, and only its last part.
                    if (last && n == 0 && w == words.lastIndex) token("p", word.take(PREFIX)) else token("w", word)
                }
                options += parts.joinToString(" AND ", "(", ")") { "\"$it\"" }
            }
            // A word with nothing left to look for ("aaa" has no sound-alike key) finds nothing.
            if (options.isEmpty()) return emptySet()
            groups += options.joinToString(" OR ", "(", ")")
        }
        if (groups.isEmpty()) return null
        val out = HashSet<Long>()
        c.prepareStatement("SELECT rowid FROM words WHERE words MATCH ?").use { s ->
            s.setString(1, groups.joinToString(" AND "))
            s.executeQuery().use { r -> while (r.next()) out += r.getLong(1) }
        }
        return out
    }

    /** The choices for the filters, from what is indexed. */
    @Synchronized fun facets(): Facets {
        val members = LinkedHashMap<String, String>()
        val heads = sortedSetOf<String>()
        val years = sortedSetOf<String>(reverseOrder())
        val types = sortedSetOf<String>()
        for (h in shown.values) {
            h.memberIds.zip(h.memberNames).forEach { (id, name) -> members.putIfAbsent(id, name) }
            h.head?.let { heads += it }
            h.year?.let { years += it }
            types += h.type
        }
        return Facets(members.entries.map { it.key to it.value }.sortedBy { it.second }, heads.toList(), years.toList(), types.toList())
    }

    /** Documents in the index. For Diagnostics and the screen: a count only. */
    @Synchronized fun count(): Int = shown.size

    @Synchronized override fun close() {
        runCatching { conn?.commit() }
        runCatching { conn?.close() }
        conn = null
    }

    // ---------------------------------------------------------------- keys and sealing

    private fun keyOf(path: String): ByteArray = mac(pathKey!!, path)

    private fun mac(key: ByteArray, text: String): ByteArray = hmac(key, text.toByteArray(Charsets.UTF_8))

    private fun seal(plain: ByteArray): ByteArray {
        val iv = ByteArray(12).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(bodyKey, "AES"), GCMParameterSpec(128, iv))
        return iv + cipher.doFinal(plain)
    }

    private fun unseal(sealed: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(bodyKey, "AES"), GCMParameterSpec(128, sealed, 0, 12))
        return cipher.doFinal(sealed, 12, sealed.size - 12)
    }

    companion object {
        const val KEY_ALIAS = "fv_search_index"
        private const val PREFIX = 6
        private const val MAX_WORD = 40
        private const val MAX_TEXT = 40_000
        private const val TOKEN_BYTES = 10
        private val NAME_BREAKS = Regex("[_\\-.()\\[\\]]+")

        private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
            Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(key, "HmacSHA256")) }.doFinal(data)

        private fun hex(b: ByteArray): String = b.joinToString("") { "%02x".format(it) }
    }
}
