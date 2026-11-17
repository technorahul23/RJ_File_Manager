package familyvault.core

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: watch folders, with stand-ins for the sorting so each rule is seen on its own. */
class FolderWatchTest {
    private val root: File = Files.createTempDirectory("fv-watch-test").toRealPath().toFile()
    private val ringFile = File(root, "app/keys/keyring.json")
    private val ring = KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) }
    private val settings = WatchSettings(SealedJson(File(root, "app/secrets/watch.bin"), RecoverableBox(WatchSettings.KEY_ALIAS, ring)))
    private val inbox = File(root, "inbox").apply { mkdirs() }
    private val other = File(root, "other").apply { mkdirs() }
    private var scan = listOf(inbox.path, other.path)
    private val known = hashMapOf<String, Pair<Long, Long>>()
    private var busy: String? = null
    private var runs = 0
    private val applied = mutableListOf<Set<String>>()
    private var clock = System.currentTimeMillis()

    private val watch = FolderWatch(
        settings, { scan }, { emptySet() }, { known }, { busy },
        runSort = {
            runs++
            // The stand-in "reads" every listed file.
            for (dir in scan) File(dir).walkTopDown().filter { it.isFile }.forEach { known[it.path] = it.length() to it.lastModified() }
            true
        },
        autoApply = { applied += it; it.size },
        readyAmong = { it },
        now = { clock }
    )

    @AfterTest
    fun cleanUp() {
        watch.close()
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }

    private fun doc(dir: File, name: String, ageMs: Long = 60_000) = File(dir, name).apply {
        writeText("made-up $name")
        setLastModified(clock - ageMs)
    }

    @Test
    fun `nothing is watched until the owner says so`() {
        doc(inbox, "a.pdf")
        watch.look()
        watch.look()
        assertEquals(0, runs)
    }

    @Test
    fun `a new file is taken on the second look, once, and not applied without the owner`() {
        assertTrue(settings.set(inbox.path, watched = true, autoApply = false))
        doc(inbox, "a.pdf")
        assertEquals(0, watch.look(), "first look only notes it")
        assertEquals(1, watch.look())
        assertEquals(1, runs)
        assertTrue(applied.isEmpty())
        assertEquals(0, watch.look(), "already read")
        assertEquals(1, runs)
    }

    @Test
    fun `a file still changing waits`() {
        assertTrue(settings.set(inbox.path, watched = true, autoApply = true))
        val f = doc(inbox, "download.pdf", ageMs = 0)
        watch.look()
        f.appendText(" more")
        f.setLastModified(clock)
        watch.look()
        assertEquals(0, runs, "it changed between the looks")
        watch.look()
        assertEquals(0, runs, "not old enough yet")
        clock += FolderWatch.SETTLE_MS + 1
        watch.look()
        assertEquals(1, runs)
        assertEquals(listOf(setOf(f.path)), applied)
    }

    @Test
    fun `only the folders with Apply automatically are applied`() {
        assertTrue(settings.set(inbox.path, watched = true, autoApply = true))
        assertTrue(settings.set(other.path, watched = true, autoApply = false))
        val a = doc(inbox, "a.pdf")
        doc(other, "b.pdf")
        watch.look()
        assertEquals(2, watch.look())
        assertEquals(listOf(setOf(a.path)), applied)
    }

    @Test
    fun `busy work makes it wait, and a folder no longer scanned is not watched`() {
        assertTrue(settings.set(inbox.path, watched = true, autoApply = false))
        doc(inbox, "a.pdf")
        busy = "RUNNING"
        watch.look()
        watch.look()
        assertEquals(0, runs)
        assertEquals("RUNNING", watch.status.held)
        busy = null
        watch.look()
        assertEquals(1, runs)
        scan = listOf(other.path)
        assertTrue(watch.watched().isEmpty())
    }

    @Test
    fun `turning watching off also turns Apply automatically off`() {
        assertTrue(settings.set(inbox.path, watched = true, autoApply = true))
        assertTrue(settings.set(inbox.path, watched = false, autoApply = true))
        assertTrue(settings.folders().isEmpty())
        assertTrue(settings.set(inbox.path, watched = true, autoApply = false))
        assertFalse(settings.folders().single().autoApply)
    }

    @Test
    fun `the Diagnostics lines pass`() {
        val r = WatchChecks.run()
        assertEquals(2, r.added, "watchAdded ${r.notes}")
        assertEquals(0, r.copiedManual, "watchNotApplied ${r.notes}")
        assertEquals(2, r.autoApplied, "watchAutoApply ${r.notes}")
        assertEquals(0, r.copiedFresh, "watchSettling ${r.notes}")
    }
}
