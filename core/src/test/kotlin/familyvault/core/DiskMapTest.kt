package familyvault.core

import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Prompt 8: the disk map. Made-up files of known sizes in a temporary folder. */
class DiskMapTest {
    private val root: File = Files.createTempDirectory("fv-diskmap-test").toRealPath().toFile()
    private val ringFile = File(root, "app/keys/keyring.json")
    private val ring = KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) }
    private val folders = SortSettings(SealedJson(File(root, "app/secrets/sort-settings.bin"), RecoverableBox(SortSettings.KEY_ALIAS, ring)))
    private val map = DiskMap(File(root, "app"), folders, holdingRootFor = { File(root, "Holding") })

    @AfterTest
    fun cleanUp() {
        KeyRing.forget(ringFile)
        root.deleteRecursively()
    }

    private fun file(dir: File, path: String, size: Int) = File(dir, path).apply { parentFile.mkdirs(); writeBytes(ByteArray(size)) }

    @Test
    fun `the Diagnostics lines pass`() {
        val r = DiskMapChecks.run()
        assertEquals(4, r.totals)
        assertEquals(4, r.types)
        assertEquals(0L, r.skipped)
    }

    @Test
    fun `a chosen folder inside another one is counted once`() {
        val outer = File(root, "outer").apply { mkdirs() }
        val inner = File(outer, "inner")
        file(inner, "x.mp3", 100)
        file(outer, "y.zip", 50)
        assertEquals(null, folders.addScanFolder(inner))
        assertEquals(null, folders.addScanFolder(outer))
        map.build()
        val m = map.map!!
        assertEquals(150L, m.root.bytes)
        assertEquals(2, m.root.files)
        assertEquals(100L, m.root.types[DiskMap.Type.MUSIC.ordinal])
        assertEquals(50L, m.root.types[DiskMap.Type.ARCHIVES.ordinal])
    }

    @Test
    fun `folders are listed biggest first, and the map is kept in memory only`() {
        val docs = File(root, "docs").apply { mkdirs() }
        file(docs, "small/a.txt", 10)
        file(docs, "big/b.mov", 1000)
        file(docs, "middle/c.pdf", 100)
        assertEquals(null, folders.addScanFolder(docs))
        map.build()
        val top = map.map!!.root.children.single()
        assertEquals(listOf("big", "middle", "small"), top.children.map { it.name })
        val written = File(root, "app").walkTopDown().filter { it.isFile }.map { it.name }.toList()
        assertTrue(written.none { it.contains("map", ignoreCase = true) }, "nothing of the map on the disk: $written")
    }
}
