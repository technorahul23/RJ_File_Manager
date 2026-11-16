package familyvault.core

import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import kotlin.test.assertNull

/** Reads nothing from pictures (the grouping and AI tests hand text in directly). */
private object NoOcr : OcrEngine {
    override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
}

/**
 * A sorting service in a temporary folder with keys and a Holding folder of its own, for the
 * grouping and AI tests (Prompt 6). Made-up documents only.
 */
class GroupEnv(name: String, members: Boolean = true, makeEmbedder: ((File) -> TextEmbedder)? = null) : Closeable {
    val root: File = Files.createTempDirectory("fv-$name").toFile().canonicalFile
    private val ringFile = File(root, "app/keys/keyring.json")
    private val keys = File(root, "app/keys/dpapi")
    val docs = File(root, "docs").apply { mkdirs() }
    val dest = File(root, "Sorted").apply { mkdirs() }
    val service = SortService(
        File(root, "app"), KeyRing(ringFile) { TestKeys.box(it, keys) }, TestKeys.box(SaveJob.FILE_KEY_ALIAS, keys),
        makeReader = { DocumentReader(Ocr(NoOcr)) }, holdingRootFor = { File(root, "Holding") },
        makeEmbedder = makeEmbedder ?: { OnnxEmbedder.open(it) }
    )
    var a = ""
    var b = ""

    init {
        assertNull(service.settings.addScanFolder(docs))
        assertNull(service.settings.setDestination(dest))
        if (members) SortSamples.addMembers(service).let { a = it.first; b = it.second }
    }

    /** Writes the document and sorts it from its text, as the reading job would. */
    fun sort(doc: GroupSamples.Doc): File = doc.write(docs).also { service.sortText(it, doc.text) }

    fun sort(name: String, vararg lines: String): File = sort(GroupSamples.Doc(name, *lines))

    fun row(file: File) = service.plan().firstOrNull { it.path == file.path }

    fun result(file: File) = row(file)?.result

    /** The groups as the screen shows them, by the names of their files. */
    fun groupsByName(): Map<String, Set<String>> =
        service.grouping.views().first.associate { v -> v.name to v.docs.map { File(it).nameWithoutExtension }.toSet() }

    fun unsorted(): Set<String> = service.grouping.views().second.map { File(it).nameWithoutExtension }.toSet()

    fun copies(): List<File> = dest.walkTopDown().filter { it.isFile }.toList()

    /** A path under the destination with forward slashes. */
    fun under(path: String?): String = File(path!!).relativeTo(dest).path.replace('\\', '/')

    /** A folder holding the tiny ONNX model as the owner would select it. */
    fun modelFolder(): File = File(root, "model").apply {
        mkdirs()
        File(this, EmbedModel.MODEL_FILE).writeBytes(TinyModel.bytes())
        File(this, EmbedModel.VOCAB_FILE).writeText(TinyModel.vocab.joinToString("\n"))
    }

    override fun close() {
        service.close()
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }
}
