package familyvault.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** Prompt 7: the Diagnostics lines for search, previews and the demo files all pass. */
class ScreenChecksTest {
    @Test
    fun `search, previews and demo files pass their checks`() {
        val r = ScreenChecks.run()
        assertEquals(r.expectedFound, r.found, "searchWords ${r.missed}")
        assertEquals(r.expectedFiltered, r.filtered, "searchFilters")
        assertEquals(0, r.plainWords, "searchSealed")
        assertEquals(2, r.previews, "previews")
        assertEquals(r.demoExpected, r.demoFiles, "demoFiles")
    }
}
