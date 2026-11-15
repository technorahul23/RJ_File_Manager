package familyvault.core

import familyvault.core.Samples.GROUP_SAMPLES
import familyvault.core.Samples.PHARMACY_PATHS
import familyvault.core.Samples.SCHOOL_PATH
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Sections 9 and 12 of the Android self-tests (GroupChecks.kt, DuplicateChecks.kt): pure parts. */
class GroupAndDuplicateChecksTest {

    // Ported from GroupChecks.kt pharmacyReceiptsGroup ("Look-alike receipts grouped").
    @Test
    fun `look-alike receipts grouped`() {
        val docs = GROUP_SAMPLES.map { (path, text) -> DocFeatures.of(path, "1:1", text, null) }
        val (clusters, singles) = Grouper.group(docs, emptyList(), Grouper.DEFAULT_PERCENT)
        val pharmacy = clusters.firstOrNull { PHARMACY_PATHS.all { p -> p in it.docs } }
        assertNotNull(pharmacy)
        assertEquals(3, pharmacy.docs.size)
        assertTrue(SCHOOL_PATH in singles, "the school receipt joined the pharmacy")
        val name = Grouper.nameFromWords(docs.filter { it.path in pharmacy.docs })
        assertTrue(name.contains("Pharmacy", ignoreCase = true) && name.none { it.isDigit() }, "group name")
    }

    private fun item(path: String, size: Long, modified: Long, vault: String? = null) =
        DuplicateStore.Item(path, vault, size, modified, false, "abc", 100)

    // Ported from DuplicateChecks.kt lastCopyProtected ("Last copy protected"), the rule part:
    // every copy ticked removes nothing; a changed kept copy removes nothing; an extra copy may go.
    // Change: the rule is called directly (LastCopy.check); removal itself comes in Prompt 5.
    @Test
    fun `last copy protected`() {
        val a = item("/test/Download/photo.jpg", 500, 1)
        val b = item("/test/WhatsApp/photo-copy.jpg", 500, 2)
        val group = DuplicateStore.Group("g1", DuplicateStore.Kind.EXACT, listOf(a, b), a.path)
        assertEquals(DuplicateFinder.Block.LAST_COPY, DuplicateFinder.LastCopy.check(group, listOf(a, b)) { true })
        assertEquals(DuplicateFinder.Block.KEPT_COPY_GONE, DuplicateFinder.LastCopy.check(group, listOf(b)) { false })
        assertNull(DuplicateFinder.LastCopy.check(group, listOf(b)) { true })
    }

    // Ported from DuplicateChecks.kt lastCopyProtected, the keep suggestion: the vault copy is kept;
    // else the largest file; else the oldest.
    @Test
    fun `keep suggestion order`() {
        val small = item("/a/small.jpg", 100, 1)
        val big = item("/a/big.jpg", 900, 5)
        val bigOld = item("/a/big-old.jpg", 900, 2)
        val inVault = item("/vault/x.jpg", 50, 9, vault = "v1")
        assertEquals(inVault.path, DuplicateFinder.suggestKeep(listOf(small, big, inVault)))
        assertEquals(bigOld.path, DuplicateFinder.suggestKeep(listOf(small, big, bigOld)))
    }

    // Ported from DuplicateChecks.kt limits ("Duplicate limits"): the default and smallest limits.
    // Change: the settings themselves (VaultSettings.dupPhotoPercent) come with the duplicate finder.
    @Test
    fun `duplicate limits`() {
        assertEquals(90, DuplicateFinder.DEFAULT_PHOTO_PERCENT)
        assertEquals(80, DuplicateFinder.MIN_PHOTO_PERCENT)
        assertEquals(95, DuplicateFinder.DEFAULT_TEXT_PERCENT)
        assertEquals(90, DuplicateFinder.MIN_TEXT_PERCENT)
        assertEquals(100, DuplicateFinder.MAX_PERCENT)
    }

    // From DuplicateChecks.kt searchFinds, the text-fingerprint part: the same text matches 100 %,
    // two bills from one company with other numbers stay below the 95 % limit.
    @Test
    fun `same text matches, other bill does not`() {
        val oct = "NAVRANG POWER DISTRIBUTION CO Consumer No 4455667788 Bill date 05/10/2025 Bill amount Rs 1,200.00 units 240 due 20/10/2025"
        val nov = "NAVRANG POWER DISTRIBUTION CO Consumer No 4455667788 Bill date 05/11/2025 Bill amount Rs 1,180.00 units 236 due 20/11/2025"
        val a = TextPrint.of(oct, 1)
        val a2 = TextPrint.of(oct, 1)
        val b = TextPrint.of(nov, 1)
        assertNotNull(a); assertNotNull(a2); assertNotNull(b)
        assertEquals(100, TextPrint.percent(a, a2))
        assertTrue(TextPrint.percent(a, b) < DuplicateFinder.DEFAULT_TEXT_PERCENT)
        assertEquals(100, PhotoPrint.percent(0x0F0F0F0F0F0F0F0FL, 0x0F0F0F0F0F0F0F0FL))
        assertTrue(PhotoPrint.sameShape(1.333f, 1.34f) && !PhotoPrint.sameShape(1.333f, 1.5f))
    }

    // Ported from SelfTests.kt r1.actionNames ("One name per action"), with a lookup that
    // returns each key: no name twice, none without a line.
    @Test
    fun `one name per action`() {
        val (twice, bare) = ActionNames.problems { it }
        assertTrue(twice.isEmpty() && bare.isEmpty())
    }
}
