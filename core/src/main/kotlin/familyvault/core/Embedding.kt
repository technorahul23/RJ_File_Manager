package familyvault.core

import ai.onnxruntime.NodeInfo
import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.IntBuffer
import java.nio.LongBuffer
import java.security.MessageDigest
import java.util.Locale
import kotlin.math.sqrt

/**
 * The optional embedding model for grouping (Prompt 6, docs/SPEC.md section 6). New on the PC: it
 * replaces the phone's EmbeddingGemma (AI Edge RAG). The owner selects a folder that holds
 * `model.onnx` and its `vocab.txt` (a BERT-style sentence model exported to ONNX, for example a
 * small MiniLM or BGE model). The app never downloads a model, and the model runs on this PC only
 * (ONNX Runtime, on the processor). Text stays in memory; vectors are kept sealed.
 */
object EmbedModel {

    const val MODEL_FILE = "model.onnx"
    const val VOCAB_FILE = "vocab.txt"
    /** Smaller than any real model; keeps out empty and cut-off files. */
    private const val MIN_BYTES = 256L
    private const val MAX_BYTES = 2L * 1024 * 1024 * 1024

    /** Why a folder cannot be used as an embedding model. */
    enum class Refused { NOT_A_FOLDER, NO_MODEL, NO_VOCAB, NOT_USABLE }

    /** Null when the folder holds what is needed; else why not (the model is not opened here). */
    fun check(folder: File?): Refused? = when {
        folder == null || !folder.isDirectory -> Refused.NOT_A_FOLDER
        File(folder, MODEL_FILE).let { !it.isFile || it.length() !in MIN_BYTES..MAX_BYTES } -> Refused.NO_MODEL
        !File(folder, VOCAB_FILE).isFile -> Refused.NO_VOCAB
        else -> null
    }

    /**
     * Marks which model made a vector, so vectors of two models are never compared: a short hash
     * of the model file's size and time. Not secret, and no path in it.
     */
    fun tag(folder: File): String {
        val f = File(folder, MODEL_FILE)
        val d = MessageDigest.getInstance("SHA-256").digest("${f.length()}:${f.lastModified()}".toByteArray())
        return d.take(6).joinToString("") { "%02x".format(it) }
    }
}

/**
 * BERT's WordPiece splitter, from the model's `vocab.txt`: words and punctuation apart, then each
 * word into the longest pieces the vocabulary knows ("##" for a piece inside a word).
 */
class WordPiece(vocab: List<String>) {

    private val ids: Map<String, Int> = vocab.withIndex().associate { (i, w) -> w to i }
    val cls: Int = ids["[CLS]"] ?: error("no [CLS]")
    val sep: Int = ids["[SEP]"] ?: error("no [SEP]")
    private val unk: Int = ids["[UNK]"] ?: error("no [UNK]")
    /** An uncased vocabulary has (almost) no capital letters: the text is lowercased for it. */
    private val lower: Boolean = vocab.count { w -> !w.startsWith("[") && w.any { it.isUpperCase() } } * 100 < vocab.size

    /** [CLS] pieces [SEP], at most [max] in all. */
    fun encode(text: String, max: Int): IntArray {
        val out = ArrayList<Int>()
        out += cls
        for (word in words(if (lower) text.lowercase(Locale.ROOT) else text)) {
            if (out.size >= max - 1) break
            for (piece in pieces(word)) {
                if (out.size >= max - 1) break
                out += piece
            }
        }
        out += sep
        return out.toIntArray()
    }

    private fun words(text: String): List<String> {
        val out = ArrayList<String>()
        val b = StringBuilder()
        fun flush() {
            if (b.isNotEmpty()) out += b.toString()
            b.setLength(0)
        }
        for (c in text) {
            when {
                c.isWhitespace() || c.isISOControl() -> flush()
                isPunctuation(c) -> {
                    flush()
                    out += c.toString()
                }
                else -> b.append(c)
            }
        }
        flush()
        return out
    }

    private fun isPunctuation(c: Char): Boolean =
        (c in '!'..'/') || (c in ':'..'@') || (c in '['..'`') || (c in '{'..'~') ||
            Character.getType(c).let {
                it == Character.CONNECTOR_PUNCTUATION.toInt() || it == Character.DASH_PUNCTUATION.toInt() ||
                    it == Character.START_PUNCTUATION.toInt() || it == Character.END_PUNCTUATION.toInt() ||
                    it == Character.INITIAL_QUOTE_PUNCTUATION.toInt() || it == Character.FINAL_QUOTE_PUNCTUATION.toInt() ||
                    it == Character.OTHER_PUNCTUATION.toInt()
            }

    private fun pieces(word: String): List<Int> {
        if (word.length > MAX_WORD) return listOf(unk)
        val out = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var found = -1
            while (start < end) {
                val sub = (if (start > 0) "##" else "") + word.substring(start, end)
                val id = ids[sub]
                if (id != null) {
                    found = id
                    break
                }
                end--
            }
            if (found < 0) return listOf(unk)
            out += found
            start = end
        }
        return out
    }

    companion object {
        private const val MAX_WORD = 100

        fun load(file: File): WordPiece = WordPiece(file.readLines(Charsets.UTF_8).map { it.trimEnd('\r') })
    }
}

/**
 * A sentence vector from the owner's ONNX model: the start of the document, split by
 * [WordPiece], through the model; the model's own sentence output when it has one, else the
 * average of its token outputs (the usual "mean pooling"); scaled to length 1.
 */
class OnnxEmbedder private constructor(
    private val env: OrtEnvironment,
    private val session: OrtSession,
    private val words: WordPiece,
    private val maxTokens: Int
) : TextEmbedder {

    private val output: String = session.outputNames.let { names ->
        names.firstOrNull { it == "sentence_embedding" } ?: names.firstOrNull { it == "last_hidden_state" } ?: names.first()
    }

    override fun embed(text: String): FloatArray {
        val ids = words.encode(text.take(MAX_CHARS), maxTokens)
        val n = ids.size
        val tensors = LinkedHashMap<String, OnnxTensor>()
        try {
            for ((name, info) in session.inputInfo) {
                val values = when (name) {
                    "input_ids" -> LongArray(n) { ids[it].toLong() }
                    "attention_mask" -> LongArray(n) { 1L }
                    "token_type_ids" -> LongArray(n) { 0L }
                    else -> throw IllegalStateException("UNSUPPORTED_INPUT")
                }
                tensors[name] = tensorOf(info, values)
            }
            session.run(tensors).use { result ->
                @Suppress("UNCHECKED_CAST")
                val vector = when (val v = result.get(output).get().value) {
                    is Array<*> -> when (val first = v.firstOrNull()) {
                        // [1, D]: already one vector.
                        is FloatArray -> first
                        // [1, N, D]: one vector per token, averaged.
                        is Array<*> -> mean(first as Array<FloatArray>)
                        else -> throw IllegalStateException("UNSUPPORTED_OUTPUT")
                    }
                    else -> throw IllegalStateException("UNSUPPORTED_OUTPUT")
                }
                return unit(vector)
            }
        } finally {
            tensors.values.forEach { it.close() }
        }
    }

    private fun tensorOf(info: NodeInfo, values: LongArray): OnnxTensor {
        val shape = longArrayOf(1, values.size.toLong())
        val type = (info.info as? TensorInfo)?.type
        return if (type == OnnxJavaType.INT32) OnnxTensor.createTensor(env, IntBuffer.wrap(IntArray(values.size) { values[it].toInt() }), shape)
        else OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)
    }

    private fun mean(tokens: Array<FloatArray>): FloatArray {
        if (tokens.isEmpty()) return FloatArray(0)
        val out = FloatArray(tokens[0].size)
        for (t in tokens) for (i in out.indices) out[i] += t[i]
        for (i in out.indices) out[i] /= tokens.size
        return out
    }

    private fun unit(v: FloatArray): FloatArray {
        var sum = 0.0
        for (x in v) sum += x * x
        if (sum == 0.0) return v
        val s = (1 / sqrt(sum)).toFloat()
        return FloatArray(v.size) { v[it] * s }
    }

    override fun close() {
        session.close()
    }

    companion object {
        /** The first part of a document says what it is; the model sees at most this much. */
        const val MAX_CHARS = 4000
        const val MAX_TOKENS = 256

        /** Opens the model in [folder]. Throws when it cannot be used (the caller then groups by key words). */
        fun open(folder: File, maxTokens: Int = MAX_TOKENS): OnnxEmbedder {
            EmbedModel.check(folder)?.let { throw IllegalStateException(it.name) }
            val words = WordPiece.load(File(folder, EmbedModel.VOCAB_FILE))
            return open(File(folder, EmbedModel.MODEL_FILE).readBytes(), words, maxTokens)
        }

        fun open(model: ByteArray, words: WordPiece, maxTokens: Int = MAX_TOKENS): OnnxEmbedder {
            val env = OrtEnvironment.getEnvironment()
            val options = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads((Runtime.getRuntime().availableProcessors() / 2).coerceAtLeast(1))
            }
            val session = options.use { env.createSession(model, it) }
            return OnnxEmbedder(env, session, words, maxTokens)
        }
    }
}

/**
 * A very small embedding model made in memory, for the tests and Diagnostics only (rule 2:
 * nothing from real life, and no model file in the repository): each word of a short
 * vocabulary has a fixed vector, and the model returns them per token (`Gather`), so the
 * embedder's averaging, the splitter and ONNX Runtime itself are all exercised.
 */
object TinyModel {

    /** Words of the same theme get vectors pointing the same way. */
    val THEMES: Map<String, List<String>> = linkedMapOf(
        "medicine" to listOf("pharmacy", "chemist", "tablet", "syrup", "medicine", "capsule", "drug", "store"),
        "travel" to listOf("train", "ticket", "coach", "berth", "journey", "platform", "railway", "seat"),
        "school" to listOf("school", "fee", "tuition", "student", "class", "term", "exam", "uniform")
    )

    val vocab: List<String> = listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]") + THEMES.values.flatten()

    const val DIM = 4

    /** The fixed vector of each vocabulary entry: one axis per theme, a small shared part for the rest. */
    fun vectors(): FloatArray {
        val out = FloatArray(vocab.size * DIM)
        for ((i, word) in vocab.withIndex()) {
            val theme = THEMES.values.indexOfFirst { word in it }
            if (theme >= 0) out[i * DIM + theme] = 1f else out[i * DIM + 3] = 0.05f
        }
        return out
    }

    fun words(): WordPiece = WordPiece(vocab)

    /** The model file's bytes: input_ids [1, N] (int64) → last_hidden_state [1, N, 4] (Gather). */
    fun bytes(): ByteArray {
        val table = vectors()
        val raw = ByteBuffer.allocate(table.size * 4).order(ByteOrder.LITTLE_ENDIAN).also { b -> table.forEach { b.putFloat(it) } }.array()
        val initializer = Proto().apply {
            int(1, vocab.size.toLong()); int(1, DIM.toLong()) // dims
            int(2, 1) // FLOAT
            str(8, "table")
            bytes(9, raw)
        }
        val node = Proto().apply {
            str(1, "table"); str(1, "input_ids"); str(2, "last_hidden_state"); str(3, "lookup"); str(4, "Gather")
        }
        fun valueInfo(name: String, elem: Int, dims: List<Any>) = Proto().apply {
            str(1, name)
            msg(2, Proto().apply {
                msg(1, Proto().apply {
                    int(1, elem.toLong())
                    msg(2, Proto().apply { for (d in dims) msg(1, Proto().apply { if (d is Long) int(1, d) else str(2, d.toString()) }) })
                })
            })
        }
        val graph = Proto().apply {
            msg(1, node)
            str(2, "tiny")
            msg(5, initializer)
            msg(11, valueInfo("input_ids", 7, listOf(1L, "n")))
            msg(12, valueInfo("last_hidden_state", 1, listOf(1L, "n", DIM.toLong())))
        }
        return Proto().apply {
            int(1, 8) // ir_version
            str(2, "family-vault-tests")
            msg(7, graph)
            msg(8, Proto().apply { str(1, ""); int(2, 13) }) // opset 13
        }.toByteArray()
    }

    fun open(): OnnxEmbedder = OnnxEmbedder.open(bytes(), words())

    /** Just enough of the protobuf wire format for [bytes]. */
    private class Proto {
        private val out = ByteArrayOutputStream()

        private fun varint(v: Long) {
            var x = v
            while (x and 0x7FL.inv() != 0L) {
                out.write(((x and 0x7F) or 0x80).toInt())
                x = x ushr 7
            }
            out.write(x.toInt())
        }

        fun int(field: Int, v: Long) {
            varint((field shl 3).toLong())
            varint(v)
        }

        fun bytes(field: Int, b: ByteArray) {
            varint(((field shl 3) or 2).toLong())
            varint(b.size.toLong())
            out.write(b)
        }

        fun str(field: Int, s: String) = bytes(field, s.toByteArray(Charsets.UTF_8))

        fun msg(field: Int, m: Proto) = bytes(field, m.toByteArray())

        fun toByteArray(): ByteArray = out.toByteArray()
    }
}
