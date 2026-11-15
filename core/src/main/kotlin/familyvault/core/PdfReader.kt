// Partly copied from Family Vault vault/src/main/java/com/familyvault/app/PdfReader.kt at commit ae75b70;
// changes: only the pure helper PdfReader.words (unchanged), needed by Classifier. The reader
// itself is ported in Prompt 3.
package familyvault.core

class PdfReader {
    companion object {
        /** Words in lower case without punctuation, for comparing reads. */
        fun words(text: String): Set<String> =
            text.lowercase().split(Regex("[^\\p{L}\\p{Nd}]+")).filter { it.isNotEmpty() }.toSet()
    }
}
