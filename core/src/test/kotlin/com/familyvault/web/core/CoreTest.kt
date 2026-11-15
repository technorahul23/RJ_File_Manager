package com.familyvault.web.core

import java.nio.file.Files
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

@OptIn(ExperimentalPathApi::class)
class CoreTest {

    @Test
    fun `app folders are created and never removed`() {
        val dir = Files.createTempDirectory("fv-core-test")
        try {
            val paths = AppPaths(dir.resolve("FamilyVaultWeb")).ensureCreated()
            assertEquals(5, paths.existingFolderCount())
            assertTrue(Files.exists(paths.settingsFile))
            Files.writeString(paths.settingsFile, "{\"version\":1,\"kept\":true}")
            paths.ensureCreated()
            assertTrue(Files.readString(paths.settingsFile).contains("kept"), "settings must not be overwritten")
            assertTrue(CoreSelfTests.appFolders(paths).run().passed)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `token is random, strong and compared safely`() {
        val a = SessionToken.create()
        val b = SessionToken.create()
        assertNotEquals(a.reveal(), b.reveal())
        assertTrue(a.matches(a.reveal()))
        assertFalse(a.matches(b.reveal()))
        assertFalse(a.matches(null))
        assertFalse(a.matches(""))
        assertFalse(a.toString().contains(a.reveal()), "token must not appear in logs")
        assertTrue(CoreSelfTests.tokenStrength(a).run().passed)
    }

    @Test
    fun `self tests report counts and survive failures`() {
        val boom = selfTest("boom") { error("a failure whose text is never shown") }
        val results = SelfTestRunner(
            listOf(boom, CoreSelfTests.javaVersion(), CoreSelfTests.noInternetLibraries()),
        ).runAll()
        assertEquals(listOf(false, true, true), results.map { it.passed })
        assertEquals(0L, results[2].count)
    }
}
