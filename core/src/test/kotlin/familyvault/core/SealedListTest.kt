package familyvault.core

import kotlin.test.Test
import kotlin.test.assertEquals

/** Prompt 9: the reading job's lists and the unlocked copies' index are sealed line by line. */
class SealedListTest {
    @Test
    fun `no file or folder name on disk, the app still reads its lists, old plain lines still count`() {
        assertEquals(5, SealedListChecks.run())
    }
}
