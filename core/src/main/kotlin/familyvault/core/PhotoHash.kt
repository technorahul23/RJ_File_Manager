// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/Duplicates.kt
// (PhotoPrint.of and PhotoPrint.hashOf) at commit ae75b70 (docs/REUSE_MAP.md, tier C).
// Kept unchanged: the difference hash itself (9 x 8 cells of grey, each bit says whether a cell
// is darker than the one on its right) and turning the picture upright first.
// Changed: android.graphics.Bitmap -> BufferedImage (Pictures); the picture is decoded at about
// 256 px instead of 64 px on its long side, so the second hash below has enough to work with.
// New on the PC: the perceptual hash (pHash) and the picture's facts for the keep rules.
package familyvault.core

import java.awt.image.BufferedImage
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * A picture's fingerprints for look-alike photos (docs/SPEC.md section 7): the difference hash
 * ported from the phone and a perceptual hash, 64 bits each, of the picture turned upright,
 * plus its width over height. A resized copy, a WhatsApp re-send, or the same picture saved as
 * JPEG and as PNG keeps almost the same two hashes; a different photo does not.
 */
object PhotoHash {

    class Print(val dhash: Long, val phash: Long, val aspect: Float)

    /** The picture is decoded at about this size on its long side (every n-th pixel, light on memory). */
    private const val DECODE_SIDE = 256
    private const val P_SIDE = 32

    /** The fingerprints and the picture's facts; null when no picture reader on this PC can open the file. */
    fun of(file: File): Pair<Print, Pictures.Facts>? {
        try {
            val facts = Pictures.facts(file) ?: return null
            var sample = 1
            while (maxOf(facts.width, facts.height) / (sample * 2) >= DECODE_SIDE) sample *= 2
            val decoded = Pictures.decode(file, sample) ?: return null
            val upright = Pictures.rotate(decoded, facts.rotation)
            return Print(dHash(upright), pHash(upright), upright.width.toFloat() / upright.height) to facts
        } catch (e: Exception) {
            return null
        } catch (e: OutOfMemoryError) {
            return null
        }
    }

    /** The picture averaged into [columns] x [rows] cells of grey. */
    private fun cells(image: BufferedImage, columns: Int, rows: Int): DoubleArray {
        val w = image.width
        val h = image.height
        val pixels = image.getRGB(0, 0, w, h, null, 0, w)
        val sum = DoubleArray(columns * rows)
        val count = IntArray(columns * rows)
        for (y in 0 until h) {
            val row = y * rows / h
            for (x in 0 until w) {
                val cell = row * columns + x * columns / w
                val p = pixels[y * w + x]
                sum[cell] += ((p shr 16) and 0xFF) * 0.299 + ((p shr 8) and 0xFF) * 0.587 + (p and 0xFF) * 0.114
                count[cell]++
            }
        }
        return DoubleArray(columns * rows) { sum[it] / maxOf(1, count[it]) }
    }

    /** Averages the picture into 9 × 8 cells of grey; each bit says whether a cell is darker than the one on its right. */
    fun dHash(image: BufferedImage): Long {
        val grey = cells(image, 9, 8)
        var hash = 0L
        for (row in 0 until 8) {
            for (x in 0 until 8) {
                hash = hash shl 1
                if (grey[row * 9 + x] < grey[row * 9 + x + 1]) hash = hash or 1L
            }
        }
        return hash
    }

    private val cosines = Array(8) { u -> DoubleArray(P_SIDE) { x -> cos((2 * x + 1) * u * Math.PI / (2 * P_SIDE)) } }

    /**
     * The perceptual hash: the picture as 32 × 32 cells of grey, its 8 × 8 slowest waves (a
     * discrete cosine transform), and one bit for each wave stronger than the middle one. It
     * looks at the picture's broad shapes, so it is steady where the difference hash is not
     * (and the other way round); a pair must agree on both.
     */
    fun pHash(image: BufferedImage): Long {
        val grey = cells(image, P_SIDE, P_SIDE)
        val waves = DoubleArray(64)
        for (u in 0 until 8) {
            for (v in 0 until 8) {
                var sum = 0.0
                for (y in 0 until P_SIDE) {
                    val cy = cosines[u][y]
                    for (x in 0 until P_SIDE) sum += grey[y * P_SIDE + x] * cy * cosines[v][x]
                }
                val scale = (if (u == 0) sqrt(1.0 / P_SIDE) else sqrt(2.0 / P_SIDE)) * (if (v == 0) sqrt(1.0 / P_SIDE) else sqrt(2.0 / P_SIDE))
                waves[u * 8 + v] = sum * scale
            }
        }
        // The first wave is the picture's overall brightness: left out of the middle value.
        val middle = waves.drop(1).sorted()[31]
        var hash = 0L
        for (i in 1 until 64) {
            hash = hash shl 1
            if (waves[i] > middle) hash = hash or 1L
        }
        return hash
    }

    /**
     * How alike two pictures are, 0 to 100: 100 minus the share of bits that differ, for each of
     * the two hashes, and the lower of the two (both must reach the owner's limit).
     */
    fun percent(a: Print, b: Print): Int = minOf(PhotoPrint.percent(a.dhash, b.dhash), PhotoPrint.percent(a.phash, b.phash))
}
