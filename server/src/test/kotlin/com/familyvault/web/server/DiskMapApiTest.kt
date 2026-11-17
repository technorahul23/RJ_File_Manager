package com.familyvault.web.server

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Prompt 8: the disk map driven as the screen drives it: build, the top, a folder inside, a path it does not know. */
class DiskMapApiTest {
    @Test
    fun `build, look inside a folder, and an unknown path is not read from the disk`() = ExtrasApi.run(41_245) {
        val docs = File(root, "docs").apply { mkdirs() }
        File(docs, "trip/day1").mkdirs()
        File(docs, "trip/day1/a.jpg").writeBytes(ByteArray(3000))
        File(docs, "trip/b.mp4").writeBytes(ByteArray(5000))
        File(docs, "bills.pdf").writeBytes(ByteArray(700))
        assertEquals(null, ctx.sorting.settings.addScanFolder(docs))

        assertTrue(json.decodeFromString<OkDto>(post("/api/diskmap/build")).ok)
        var status: DiskMapStatusDto = json.decodeFromString(read("/api/diskmap/status"))
        val until = System.currentTimeMillis() + 60_000
        while (!status.ready && System.currentTimeMillis() < until) {
            Thread.sleep(100)
            status = json.decodeFromString(read("/api/diskmap/status"))
        }
        assertTrue(status.ready, status.problem)
        assertEquals(8, status.typeNames.size)

        val top: DiskMapNodeDto = json.decodeFromString(read("/api/diskmap/node?path="))
        assertEquals(8700L, top.bytes)
        val chosen = top.children.single()
        val inside: DiskMapNodeDto = json.decodeFromString(read("/api/diskmap/node?path=${java.net.URLEncoder.encode(chosen.path, "UTF-8")}"))
        assertEquals(700L, inside.ownBytes)
        val trip = inside.children.single()
        assertEquals(8000L, trip.bytes)
        val tripNode: DiskMapNodeDto = json.decodeFromString(read("/api/diskmap/node?path=${java.net.URLEncoder.encode(trip.path, "UTF-8")}"))
        assertEquals(listOf(chosen.path), tripNode.trail.map { it.path })

        // A folder outside the map: answered "not found" without looking at the disk.
        val outside = read("/api/diskmap/node?path=${java.net.URLEncoder.encode(root.path, "UTF-8")}")
        assertTrue(outside.contains("notFound"))
        assertFalse(outside.contains("bytes"))
    }
}
