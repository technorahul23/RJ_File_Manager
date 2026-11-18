package familyvault.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Prompt 9: "Lock after idle", opened with a short app PIN (owner, 17 Nov 2026). */
class AppLockTest {
    @Test
    fun `the PIN rule`() {
        assertEquals(AppLock.BAD_PIN, AppLock.pinProblem("12345".toCharArray()))
        assertEquals(AppLock.BAD_PIN, AppLock.pinProblem("12a456".toCharArray()))
        assertEquals(AppLock.SIMPLE_PIN, AppLock.pinProblem("111111".toCharArray()))
        assertEquals(AppLock.SIMPLE_PIN, AppLock.pinProblem("987654".toCharArray()))
        assertNull(AppLock.pinProblem("481937".toCharArray()))
    }

    @Test
    fun `the Diagnostics line passes`() {
        assertEquals(7, AppLockChecks.run())
    }
}
