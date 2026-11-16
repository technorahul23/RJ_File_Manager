package familyvault.core

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.encryption.InvalidPasswordException
import org.apache.pdfbox.rendering.ImageType
import org.apache.pdfbox.rendering.PDFRenderer
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.File
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageOutputStream

/**
 * Previews for the screens (Prompt 7, docs/SPEC.md section 9): a small picture of a photo or of
 * a PDF's first page, made when the screen asks and handed over from memory. Nothing is written
 * to the disk: the JPEG is made through a memory-only stream (ImageIO's own cache file is not
 * used), and PDFBox 3 keeps its scratch in memory by default. New on the PC.
 */
object Previews {

    class Picture(val jpeg: ByteArray, val width: Int, val height: Int, val pages: Int)

    /** Long side of a preview, in pixels. */
    const val LONG_SIDE = 900

    /** Null when the file is not a picture or a PDF, is locked, or cannot be read. */
    fun picture(file: File, longSide: Int = LONG_SIDE): Picture? {
        if (!file.isFile) return null
        return try {
            if (isPdf(file)) pdf(file, longSide) else photo(file, longSide)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            null
        }
    }

    private fun isPdf(file: File): Boolean = file.inputStream().use { s ->
        val head = ByteArray(5)
        s.read(head) == 5 && String(head, Charsets.US_ASCII) == "%PDF-"
    }

    private fun pdf(file: File, longSide: Int): Picture? = try {
        Loader.loadPDF(file).use { doc ->
            if (doc.numberOfPages == 0) return null
            val box = doc.getPage(0).mediaBox
            val inches = maxOf(box.width, box.height) / 72f
            val dpi = (longSide / inches).coerceIn(24f, 200f)
            val image = PDFRenderer(doc).renderImageWithDPI(0, dpi, ImageType.RGB)
            encode(image, doc.numberOfPages)
        }
    } catch (e: InvalidPasswordException) {
        // A password PDF: no preview without the password.
        null
    }

    private fun photo(file: File, longSide: Int): Picture? {
        val facts = Pictures.facts(file) ?: return null
        // Big photos are read at a lower sample rate: quicker, and less memory.
        val sample = maxOf(1, maxOf(facts.width, facts.height) / (longSide * 2))
        val decoded = Pictures.decode(file, sample) ?: return null
        val turned = Pictures.rotate(decoded, Pictures.rotationOf(file))
        return encode(Pictures.fit(turned, longSide), 1)
    }

    private fun encode(image: BufferedImage, pages: Int): Picture {
        val rgb = if (image.type == BufferedImage.TYPE_INT_RGB) image else
            BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).also { out ->
                val g = out.createGraphics()
                g.color = java.awt.Color.WHITE
                g.fillRect(0, 0, image.width, image.height)
                g.drawImage(image, 0, 0, null)
                g.dispose()
            }
        val bytes = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(bytes).use { out ->
                writer.output = out
                val param = writer.defaultWriteParam.apply {
                    compressionMode = ImageWriteParam.MODE_EXPLICIT
                    compressionQuality = 0.82f
                }
                writer.write(null, IIOImage(rgb, null, null), param)
            }
        } finally {
            writer.dispose()
        }
        return Picture(bytes.toByteArray(), rgb.width, rgb.height, pages)
    }
}
