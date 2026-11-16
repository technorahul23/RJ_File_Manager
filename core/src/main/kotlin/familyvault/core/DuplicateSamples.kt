package familyvault.core

import java.awt.Color
import java.awt.GradientPaint
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.io.File
import java.util.Random
import javax.imageio.ImageIO

/**
 * Made-up pictures and papers for the duplicate finder's tests and Diagnostics lines (Prompt 5).
 * Everything is drawn or written here: no real photo, name or number (rule 2).
 */
object DuplicateSamples {

    /** A picture of coloured shapes on a colour wash; the same [seed] always gives the same picture. */
    fun picture(seed: Int, width: Int = 1600, height: Int = 1200): BufferedImage {
        val image = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = image.createGraphics()
        val r = Random(seed.toLong())
        fun colour() = Color(r.nextInt(256), r.nextInt(256), r.nextInt(256))
        g.paint = GradientPaint(0f, 0f, colour(), width.toFloat(), height.toFloat(), colour())
        g.fillRect(0, 0, width, height)
        repeat(14) { n ->
            g.color = colour()
            val size = width / 10 + r.nextInt(width / 4)
            val x = r.nextInt(width) - size / 2
            val y = r.nextInt(height) - size / 2
            if (n % 2 == 0) g.fillOval(x, y, size, size) else g.fillRect(x, y, size, size * 2 / 3)
        }
        g.dispose()
        return image
    }

    /** [image] at another size, as a photo program would resize it. */
    fun scaled(image: BufferedImage, width: Int, height: Int): BufferedImage {
        val out = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val g = out.createGraphics()
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
        g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY)
        // In halves first, so a much smaller copy is averaged and not just picked from.
        var from = image
        while (from.width / 2 >= width && from.height / 2 >= height) {
            val half = BufferedImage(from.width / 2, from.height / 2, BufferedImage.TYPE_INT_RGB)
            val h = half.createGraphics()
            h.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            h.drawImage(from, 0, 0, half.width, half.height, null)
            h.dispose()
            from = half
        }
        g.drawImage(from, 0, 0, width, height, null)
        g.dispose()
        return out
    }

    /** Saves [image] as "png" or "jpg". */
    fun write(image: BufferedImage, file: File, format: String): File {
        file.parentFile?.mkdirs()
        check(ImageIO.write(image, format, file)) { "no writer for the picture format" }
        return file
    }

    private val WORDS = listOf(
        "river", "garden", "window", "morning", "letter", "bridge", "lantern", "meadow", "harbour", "silver", "copper", "orchard",
        "valley", "candle", "market", "thunder", "feather", "marble", "pepper", "saddle", "violet", "walnut", "yellow", "zephyr",
        "anchor", "basket", "cotton", "dragon", "ember", "forest", "ginger", "hollow", "island", "jasmine", "kettle", "lemon"
    )

    /** A paper of [words] made-up words; the same [seed] always gives the same paper. */
    fun paper(seed: Int, words: Int = 400): List<String> {
        val r = Random(seed.toLong())
        return List(words) { WORDS[r.nextInt(WORDS.size)] + (if (it % 7 == 0) "s" else "") }
    }

    /** [paper] with [changes] of its words replaced, spread evenly: a later version of it. */
    fun edited(paper: List<String>, changes: Int): List<String> {
        val out = paper.toMutableList()
        // Words without digits: a digit would make it a number, and numbers are compared on their own.
        for (n in 0 until changes) out[(n * 2 + 1) * paper.size / (changes * 2)] = "amended" + ('a' + n % 26) + ('a' + n / 26)
        return out
    }

    /** The paper as lines of text, ten words a line. */
    fun text(paper: List<String>): String = paper.chunked(10).joinToString("\n") { it.joinToString(" ") }

    /** A bill of a made-up company: the same words every month, other numbers, dates and amounts. */
    fun bill(number: Int, month: String, day: Int, units: Int, rupees: Int): List<String> = listOf(
        "NORTH RIVER POWER COMPANY LIMITED",
        "Electricity bill for the month of $month 2025",
        "Bill number $number        Bill date $day $month 2025",
        "Consumer number 7700123456   Connection type domestic",
        "Meter reading previous ${units * 31}   present ${units * 32}",
        "Units consumed $units   Rate per unit as per the tariff order",
        "Energy charges Rs $rupees.00   Fixed charges Rs ${100 + day}.00",
        "Amount payable by the due date Rs ${rupees + 100 + day}.00",
        "Due date ${day + 14} $month 2025",
        "Please pay on or before the due date to avoid a late payment charge.",
        "This is a computer generated bill and needs no signature."
    )
}
