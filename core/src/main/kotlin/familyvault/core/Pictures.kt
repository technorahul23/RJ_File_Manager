package familyvault.core

import com.drew.imaging.ImageMetadataReader
import com.drew.metadata.Metadata
import com.drew.metadata.exif.ExifDirectoryBase
import com.drew.metadata.exif.ExifIFD0Directory
import com.drew.metadata.exif.ExifSubIFDDirectory
import com.drew.metadata.jfif.JfifDirectory
import com.drew.metadata.png.PngDirectory
import java.awt.Color
import java.awt.RenderingHints
import java.awt.geom.AffineTransform
import java.awt.image.BufferedImage
import java.io.File
import java.util.Locale
import javax.imageio.ImageIO
import javax.imageio.ImageReader

/**
 * Picture helpers for the PC (replace android.graphics.Bitmap, BitmapFactory, Matrix and
 * ExifInterface; docs/REUSE_MAP.md): size from the header only, decoding at a reduced size,
 * turning, and the facts the keep rules need.
 *
 * Read-only. Nothing is written to disk: Java's picture cache on disk is switched off, so no
 * temporary picture file is ever left behind (docs/SPEC.md section 9).
 */
object Pictures {

    init {
        ImageIO.setUseCache(false)
    }

    /** What the keep rules and the reader need to know about a picture, without its pixels. */
    class Facts(
        val width: Int,
        val height: Int,
        /** "jpeg", "png", "tiff", "webp", "bmp", "gif". */
        val format: String,
        /** Dots per inch as the file says; 0 when it does not. */
        val dpi: Int,
        /** The EXIF date (when the photo was taken), ms since 1970; 0 when none. */
        val takenAt: Long,
        /** Degrees to turn the picture clockwise so it is upright, from its EXIF note. */
        val rotation: Int
    )

    /** Size and format from the header only, plus the EXIF notes; null when no picture reader knows the file. */
    fun facts(file: File): Facts? {
        val size = withReader(file) { reader ->
            Triple(reader.getWidth(0), reader.getHeight(0), reader.formatName.lowercase(Locale.ROOT))
        } ?: return null
        if (size.first <= 0 || size.second <= 0) return null
        val meta = try {
            ImageMetadataReader.readMetadata(file)
        } catch (e: Exception) {
            null
        } catch (e: LinkageError) {
            null
        }
        return Facts(
            size.first, size.second, size.third,
            meta?.let { dpiOf(it) } ?: 0, meta?.let { dateOf(it) } ?: 0L, meta?.let { rotationOf(it) } ?: 0
        )
    }

    /**
     * Decodes [file], keeping every [sample]-th pixel each way (1 = all). Null when it cannot
     * be decoded. The result is plain RGB on white, so text recognition and turning always work.
     */
    fun decode(file: File, sample: Int = 1): BufferedImage? = withReader(file) { reader ->
        val param = reader.defaultReadParam
        if (sample > 1) param.setSourceSubsampling(sample, sample, 0, 0)
        reader.read(0, param)?.let { rgb(it) }
    }

    /** Decodes picture bytes (a picture inside a document); null when they are not a picture. */
    fun decode(bytes: ByteArray): BufferedImage? = try {
        ImageIO.read(bytes.inputStream())?.let { rgb(it) }
    } catch (e: Exception) {
        null
    }

    private fun <T> withReader(file: File, work: (ImageReader) -> T?): T? = try {
        ImageIO.createImageInputStream(file)?.use { input ->
            val readers = ImageIO.getImageReaders(input)
            if (!readers.hasNext()) return null
            val reader = readers.next()
            try {
                reader.setInput(input, true, true)
                work(reader)
            } finally {
                reader.dispose()
            }
        }
    } catch (e: Exception) {
        null
    }

    /** On white paper, without transparency: text recognition needs dark on light. */
    private fun rgb(image: BufferedImage): BufferedImage {
        if (image.type == BufferedImage.TYPE_INT_RGB) return image
        val out = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.color = Color.WHITE
        g.fillRect(0, 0, out.width, out.height)
        g.drawImage(image, 0, 0, null)
        g.dispose()
        return out
    }

    /** [image] turned clockwise by [degrees] (0, 90, 180 or 270). */
    fun rotate(image: BufferedImage, degrees: Int): BufferedImage {
        val turn = ((degrees % 360) + 360) % 360
        if (turn == 0) return image
        val sideways = turn == 90 || turn == 270
        val out = BufferedImage(
            if (sideways) image.height else image.width, if (sideways) image.width else image.height, BufferedImage.TYPE_INT_RGB
        )
        val g = out.createGraphics()
        val t = AffineTransform()
        when (turn) {
            90 -> {
                t.translate(image.height.toDouble(), 0.0)
                t.rotate(Math.PI / 2)
            }
            180 -> {
                t.translate(image.width.toDouble(), image.height.toDouble())
                t.rotate(Math.PI)
            }
            else -> {
                t.translate(0.0, image.width.toDouble())
                t.rotate(-Math.PI / 2)
            }
        }
        g.drawImage(image, t, null)
        g.dispose()
        return out
    }

    /** [image] made smaller so its long side is at most [longSide]; unchanged when it already is. */
    fun fit(image: BufferedImage, longSide: Int): BufferedImage {
        val long = maxOf(image.width, image.height)
        if (long <= longSide) return image
        val scale = longSide.toDouble() / long
        val out = BufferedImage(
            (image.width * scale).toInt().coerceAtLeast(1), (image.height * scale).toInt().coerceAtLeast(1), BufferedImage.TYPE_INT_RGB
        )
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.drawImage(image, 0, 0, out.width, out.height, null)
        g.dispose()
        return out
    }

    /** Camera photos may be stored sideways with an EXIF note; text recognition needs them upright. */
    fun rotationOf(file: File): Int = try {
        rotationOf(ImageMetadataReader.readMetadata(file))
    } catch (e: Exception) {
        0
    } catch (e: LinkageError) {
        0
    }

    private fun rotationOf(meta: Metadata): Int {
        val dir = meta.getFirstDirectoryOfType(ExifIFD0Directory::class.java) ?: return 0
        if (!dir.containsTag(ExifDirectoryBase.TAG_ORIENTATION)) return 0
        return when (runCatching { dir.getInt(ExifDirectoryBase.TAG_ORIENTATION) }.getOrDefault(1)) {
            6 -> 90
            3 -> 180
            8 -> 270
            else -> 0
        }
    }

    private fun dateOf(meta: Metadata): Long {
        meta.getFirstDirectoryOfType(ExifSubIFDDirectory::class.java)?.dateOriginal?.let { return it.time }
        val base = meta.getFirstDirectoryOfType(ExifIFD0Directory::class.java) ?: return 0L
        return base.getDate(ExifDirectoryBase.TAG_DATETIME)?.time ?: 0L
    }

    private fun dpiOf(meta: Metadata): Int {
        meta.getFirstDirectoryOfType(ExifIFD0Directory::class.java)?.let { exif ->
            val x = runCatching { exif.getRational(ExifDirectoryBase.TAG_X_RESOLUTION)?.toDouble() }.getOrNull()
            if (x != null && x > 0) {
                // Unit 3 is dots per centimetre; 2 (and anything else) is dots per inch.
                val unit = runCatching { exif.getInt(ExifDirectoryBase.TAG_RESOLUTION_UNIT) }.getOrDefault(2)
                return Math.round(if (unit == 3) x * 2.54 else x).toInt()
            }
        }
        meta.getFirstDirectoryOfType(JfifDirectory::class.java)?.let { jfif ->
            val x = runCatching { jfif.getInt(JfifDirectory.TAG_RESX) }.getOrDefault(0)
            val unit = runCatching { jfif.getInt(JfifDirectory.TAG_UNITS) }.getOrDefault(0)
            if (x > 0 && unit == 1) return x
            if (x > 0 && unit == 2) return Math.round(x * 2.54).toInt()
        }
        for (png in meta.getDirectoriesOfType(PngDirectory::class.java)) {
            if (!png.containsTag(PngDirectory.TAG_PIXELS_PER_UNIT_X)) continue
            val x = runCatching { png.getInt(PngDirectory.TAG_PIXELS_PER_UNIT_X) }.getOrDefault(0)
            val perMetre = runCatching { png.getInt(PngDirectory.TAG_UNIT_SPECIFIER) }.getOrDefault(0) == 1
            if (x > 0 && perMetre) return Math.round(x * 0.0254).toInt()
        }
        return 0
    }
}
