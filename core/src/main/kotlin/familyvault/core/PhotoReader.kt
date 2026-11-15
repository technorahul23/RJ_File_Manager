// Rewritten for the PC from Family Vault vault/src/main/java/com/familyvault/app/PhotoReader.kt at
// commit ae75b70 (docs/REUSE_MAP.md, tier C). Kept: upright from the EXIF note first, retry
// turned 90°, 270° and 180° under 20 words, then at full size in the best direction, keep the
// best; sampleFor and sampleAtMost unchanged. Changed: Bitmap/BitmapFactory -> ImageIO; ML Kit
// -> Tesseract, English first and Hindi only when needed (the phone ran both readers on every
// try; docs/SPEC.md section 3); the picture's size, DPI, format and EXIF date are recorded for
// the keep rules; a picture format Java cannot decode is UNREADABLE, not damaged; the read
// runs inside the heavy lane and under the stuck guard.
package familyvault.core

import java.awt.image.BufferedImage
import java.io.File

/**
 * Reads the text of a photo (spec section 3). Before reading, the photo is turned upright
 * using its rotation note (EXIF). If fewer than 20 words are found, it tries again turned
 * 90°, 270° and 180°, then at full resolution in the best direction, and keeps the best
 * result.
 *
 * Read-only: the photo is only decoded, never changed.
 */
class PhotoReader(private val ocr: Ocr) {

    private class Best(val result: Ocr.Result, val turned: Int, val fullResolution: Boolean)

    fun read(file: File, tally: ReadTally, control: ReadControl): ReadResult {
        tally.units = 1
        if (control.shouldStop()) return ReadResult.Paused(0)
        if (!control.beforeUnit(0)) {
            tally.failedUnits = 1
            control.afterUnit(1, tally)
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        val facts = Pictures.facts(file)
        if (facts == null) {
            // No decoder for this kind of picture (for example HEIC): the file may be fine.
            tally.failedUnits = 1
            control.afterUnit(1, tally)
            return ReadResult.Finished(ReadStatus.UNREADABLE)
        }
        tally.width = facts.width
        tally.height = facts.height
        tally.dpi = facts.dpi
        tally.takenAt = facts.takenAt
        tally.format = facts.format
        val stuck = control.stuck
        val best = try {
            if (stuck == null) {
                readBest(file, facts)
            } else {
                val guard = StuckGuard(ocr.lane, "photo")
                try {
                    // A photo may need several tries, so it gets twice a page's time.
                    guard.call(stuck.pageMs * 2) { readBest(file, facts) }
                } finally {
                    guard.close()
                }
            }
        } catch (e: StuckGuard.Stuck) {
            e.thread.shutdown()
            StuckPages.add(e.thread)
            return ReadResult.Finished(ReadStatus.TOO_SLOW)
        } catch (e: Exception) {
            null
        } catch (e: OutOfMemoryError) {
            // A picture too large for the memory at hand: counted as not read, never a crash.
            null
        }
        if (best == null) {
            tally.failedUnits = 1
            control.afterUnit(1, tally)
            return ReadResult.Finished(ReadStatus.DAMAGED)
        }
        tally.unitsRead = 1
        tally.ocrPages = 1
        tally.words += best.result.words
        tally.turned = best.turned
        tally.fullResolution = best.fullResolution
        if (best.result.hindiRan) tally.hindiRuns++
        control.text?.invoke(0, best.result.text)
        control.afterUnit(1, tally)
        return ReadResult.Finished(ReadStatus.READ)
    }

    /** One heavy step: decode and read, inside the lane. */
    private fun readBest(file: File, facts: Pictures.Facts): Best? = ocr.heavy {
        val upright = facts.rotation
        val longSide = maxOf(facts.width, facts.height)
        val sample = sampleFor(longSide, OCR_LONG_SIDE)
        val picture = Pictures.decode(file, sample) ?: return@heavy null
        var best = Best(ocr.englishThenHindi(turned(picture, upright), MIN_WORDS), 0, false)
        // Turned the wrong way, with no rotation note: try the other three directions.
        for (extra in TURNS) {
            if (best.result.solidWords >= MIN_WORDS) break
            val result = ocr.english(turned(picture, upright + extra))
            if (Ocr.better(best.result, result) === result) best = Best(result, extra, false)
        }
        // Small print: try the full picture in the best direction, when the first read was scaled down.
        val fullSample = sampleAtMost(longSide, FULL_LONG_SIDE_CAP)
        if (best.result.solidWords < MIN_WORDS && fullSample < sample) {
            val full = Pictures.decode(file, fullSample) ?: return@heavy best
            val result = ocr.englishThenHindi(turned(full, upright + best.turned), MIN_WORDS)
            if (Ocr.better(best.result, result) === result) best = Best(result, best.turned, true)
        }
        best
    }

    private fun turned(picture: BufferedImage, degrees: Int): BufferedImage = Pictures.rotate(picture, degrees % 360)

    companion object {
        /** Spec 3: fewer than this many words means try again. */
        const val MIN_WORDS = 20
        private const val OCR_LONG_SIDE = 1600
        /** Even "full resolution" is capped, so a 50-megapixel photo cannot exhaust memory. */
        private const val FULL_LONG_SIDE_CAP = 4096
        private val TURNS = listOf(90, 270, 180)

        /** The power-of-two step that keeps the long side at or above [target] but below twice it. */
        fun sampleFor(longSide: Int, target: Int): Int {
            var sample = 1
            while (longSide / (sample * 2) >= target) sample *= 2
            return sample
        }

        /** The smallest power-of-two step that brings the long side down to [cap] or less. */
        fun sampleAtMost(longSide: Int, cap: Int): Int {
            var sample = 1
            while (longSide / sample > cap) sample *= 2
            return sample
        }
    }
}
