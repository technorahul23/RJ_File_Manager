package familyvault.core

import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The optional embedding model (Prompt 6): the word splitter, a real ONNX model run through ONNX
 * Runtime ([TinyModel], made in memory), and grouping with and without its vectors.
 */
class EmbeddingTest {

    private fun features(doc: GroupSamples.Doc, vector: FloatArray?) = DocFeatures.of("/test/${doc.name}.txt", "1:1", doc.text, vector)

    @Test
    fun `the word splitter finds the longest known pieces`() {
        val wp = WordPiece(listOf("[PAD]", "[UNK]", "[CLS]", "[SEP]", "train", "ticket", "rail", "##way", "."))
        val ids = wp.encode("Railway TICKET. Zebra", 16)
        // [CLS] rail ##way ticket . [UNK] [SEP]
        assertEquals(listOf(2, 6, 7, 5, 8, 1, 3), ids.toList())
        assertEquals(4, wp.encode("train train train train train", 4).size, "cut to the limit, [SEP] kept")
    }

    @Test
    fun `the tiny model runs in ONNX Runtime and tells themes apart`() {
        TinyModel.open().use { model ->
            val ticket = model.embed(GroupSamples.TRAVEL[0].text)
            val pass = model.embed(GroupSamples.TRAVEL[1].text)
            val school = model.embed("School fee for the term\nTuition and exam\nStudent uniform")
            assertEquals(TinyModel.DIM, ticket.size)
            assertTrue(Grouper.cosine(ticket, pass) > 0.9, "two travel papers: ${Grouper.cosine(ticket, pass)}")
            assertTrue(Grouper.cosine(ticket, school) < 0.5, "travel and school: ${Grouper.cosine(ticket, school)}")
        }
    }

    @Test
    fun `with the model two travel papers group, by key words alone they do not`() {
        val (a, b) = GroupSamples.TRAVEL
        val words = KeyWords.similarity(features(a, null).words, features(b, null).words)
        assertTrue(words < Grouper.DEFAULT_PERCENT / 100.0, "key words alone: $words")
        val (without, singles) = Grouper.group(listOf(features(a, null), features(b, null)), emptyList(), Grouper.DEFAULT_PERCENT)
        assertTrue(without.isEmpty() && singles.size == 2, "apart without the model")
        TinyModel.open().use { model ->
            val docs = listOf(features(a, model.embed(a.text)), features(b, model.embed(b.text)))
            val mixed = Grouper.similarity(docs[0], docs[1])
            assertTrue(mixed >= Grouper.DEFAULT_PERCENT / 100.0, "0.6 x vector + 0.4 x key words: $mixed")
            val (with, _) = Grouper.group(docs, emptyList(), Grouper.DEFAULT_PERCENT)
            assertEquals(1, with.size)
            assertEquals(2, with[0].docs.size)
        }
    }

    @Test
    fun `a model folder needs model onnx and vocab txt`() {
        val dir = Files.createTempDirectory("fv-model").toFile()
        try {
            assertEquals(EmbedModel.Refused.NO_MODEL, EmbedModel.check(dir))
            java.io.File(dir, EmbedModel.MODEL_FILE).writeBytes(TinyModel.bytes())
            assertEquals(EmbedModel.Refused.NO_VOCAB, EmbedModel.check(dir))
            java.io.File(dir, EmbedModel.VOCAB_FILE).writeText(TinyModel.vocab.joinToString("\n"))
            assertNull(EmbedModel.check(dir))
            OnnxEmbedder.open(dir).use { assertNotNull(it.embed("train ticket")) }
            assertEquals(EmbedModel.Refused.NOT_A_FOLDER, EmbedModel.check(java.io.File(dir, "missing")))
        } finally {
            dir.deleteRecursively()
        }
    }
}
