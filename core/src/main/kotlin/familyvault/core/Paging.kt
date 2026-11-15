// Copied from Family Vault vault/src/main/java/com/familyvault/app/Paging.kt at commit ae75b70;
// changes: package name only.
package familyvault.core

/** Long lists on screen are shown [ROWS] rows a page with Previous and Next (build-51 report). */
object Paging {
    const val ROWS = 50

    /** Pages for [size] rows; at least 1, so an empty list still has its header page. */
    fun pages(size: Int): Int = maxOf(1, (size + ROWS - 1) / ROWS)

    /** [page] kept inside the list. */
    fun clamp(size: Int, page: Int): Int = page.coerceIn(0, pages(size) - 1)

    /** The rows on [page], as indexes from (inclusive) to (exclusive). */
    fun range(size: Int, page: Int): IntRange {
        val p = clamp(size, page)
        return p * ROWS until minOf(size, (p + 1) * ROWS)
    }
}
