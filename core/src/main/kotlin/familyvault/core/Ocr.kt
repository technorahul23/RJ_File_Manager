// Partly copied from Family Vault vault/src/main/java/com/familyvault/app/Ocr.kt at commit ae75b70;
// changes: only the pure helper Ocr.wordCount (unchanged), needed by SheetReader. The OCR itself
// (ML Kit on Android, Tess4J here) is ported in Prompt 3.
package familyvault.core

class Ocr {
    companion object {
        /**
         * A word is a run of non-space characters with at least one letter or digit. Counted
         * in one pass without regular expressions, because spreadsheets call this per cell.
         */
        fun wordCount(text: CharSequence): Int {
            var count = 0
            var inWord = false
            var hasLetter = false
            for (c in text) {
                if (c.isWhitespace()) {
                    if (inWord && hasLetter) count++
                    inWord = false
                    hasLetter = false
                } else {
                    inWord = true
                    if (!hasLetter && c.isLetterOrDigit()) hasLetter = true
                }
            }
            if (inWord && hasLetter) count++
            return count
        }
    }
}
