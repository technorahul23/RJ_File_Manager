package familyvault.core

import familyvault.core.Samples.ADVERT_TEXT
import familyvault.core.Samples.BILL_TEXT_NOV
import familyvault.core.Samples.BILL_TEXT_OCT
import familyvault.core.Samples.BLANK_FORM_TEXT
import familyvault.core.Samples.STATEMENT_TEXT
import familyvault.core.Samples.TEST_ACCOUNT
import familyvault.core.Samples.TEST_CONSUMER
import familyvault.core.Samples.TEST_MEMBER
import familyvault.core.Samples.TEST_MEMBER_HINDI
import familyvault.core.Samples.UNCLEAR_TEXT
import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/** Section 7 of the Android SelfTests.kt ("Sorting into folders"), with the same synthetic documents. */
class SortingChecksTest {

    private class Sorting(val root: File, val members: Members, val rules: OwnerRules, val results: ClassResults, val memberId: String) {
        val classifier = Classifier(members, rules)
        val correction = Correction(classifier, members, rules, results)
    }

    /** Android `withSorting`: stores with keys of their own and one synthetic member; removed after. */
    private fun withSorting(block: (Sorting) -> Unit) {
        val root = Files.createTempDirectory("fv-sorting").toFile()
        try {
            val keys = File(root, "keys")
            val members = Members(SealedJson(File(root, "secrets/members.bin"), TestKeys.box("members", keys)))
            val rules = OwnerRules(SealedJson(File(root, "secrets/owner-rules.bin"), TestKeys.box("rules", keys)))
            val results = ClassResults(SealedLog(File(root, "secrets/class-results.log"), TestKeys.box("results", keys)))
            val id = members.add(TEST_MEMBER, listOf(TEST_MEMBER_HINDI)) ?: error("member not saved")
            check(members.addIdentifier(id, Members.IdType.ACCOUNT, TEST_ACCOUNT)) { "number not saved" }
            block(Sorting(root, members, rules, results, id))
        } finally {
            root.deleteRecursively()
        }
    }

    // Ported from SelfTests.kt statementFiledByRules ("Bank statement filed by rules").
    @Test
    fun `bank statement filed by rules`() = withSorting { s ->
        val r = s.classifier.classify("/test/statement.pdf", "1:1", STATEMENT_TEXT)
        assertEquals(Classifier.Settled.RULES, r.settled)
        assertEquals(listOf(s.memberId), r.memberIds)
        assertEquals("identifier", r.memberBy)
        assertEquals("Bank Statements", r.category)
        assertEquals("SBI", r.issuerShort)
        assertEquals("2025-10-31", r.date)
        assertEquals("$TEST_MEMBER/Bank Statements/SBI/2025", r.folder)
        assertEquals("2025-10-31_Bank-Statements_SBI.pdf", r.fileName)
    }

    // Ported from SelfTests.kt advertNotFiled ("Bank advert not filed").
    @Test
    fun `bank advert not filed`() = withSorting { s ->
        val r = s.classifier.classify("/test/advert.pdf", "1:1", ADVERT_TEXT)
        assertTrue(!r.filed && r.memberIds.isEmpty() && r.negatives.isNotEmpty(), "an advert was filed")
    }

    // Ported from SelfTests.kt blankFormNotFiled ("Blank form not filed").
    @Test
    fun `blank form not filed`() = withSorting { s ->
        val r = s.classifier.classify("/test/form.pdf", "1:1", BLANK_FORM_TEXT)
        assertTrue(!r.filed && Classifier.BLANK_FORM in r.negatives, "a blank form was filed")
    }

    // Ported from SelfTests.kt unclearGoesToGemma ("Unclear document goes to Gemma").
    // Change: the AI answer is built directly; the Android GemmaReader.parse/prompt come with
    // the optional local AI (Prompt 6).
    @Test
    fun `unclear document waits for the AI step`() = withSorting { s ->
        val r = s.classifier.classify("/test/letter.pdf", "1:1", UNCLEAR_TEXT)
        assertEquals(Classifier.Settled.WAITING, r.settled)
        assertEquals(listOf(s.memberId), r.memberIds)
        val answer = Classifier.GemmaAnswer("Medical/Prescriptions", "Test Clinic", "12/09/2025", null, listOf(TEST_MEMBER), emptyList(), true)
        val settled = s.classifier.settleWithGemma(r, UNCLEAR_TEXT, answer)
        assertEquals(Classifier.Settled.GEMMA, settled.settled)
        assertEquals(listOf(s.memberId), settled.memberIds, "code, not the AI, picks the member")
        assertEquals("Medical/Prescriptions", settled.category)
        val advert = s.classifier.settleWithGemma(r, UNCLEAR_TEXT, Classifier.GemmaAnswer(null, null, null, null, emptyList(), emptyList(), false))
        assertEquals(Classifier.Settled.NOT_PERSONAL, advert.settled)
    }

    // Ported from SelfTests.kt correctionBecomesRule ("Owner correction becomes a rule").
    @Test
    fun `owner correction becomes a rule`() = withSorting { s ->
        val first = s.classifier.classify("/test/bill-oct.pdf", "1:1", BILL_TEXT_OCT)
        val numbers = Correction.learnable(BILL_TEXT_OCT).filter { it == TEST_CONSUMER }
        val saved = s.correction.apply(
            first, s.memberId, "Home (shared)/Bills/Electricity", "Navrang Power", "Navrang Power Distribution",
            rememberSender = true, numbersToLearn = numbers,
        )
        val owner = s.results.latest().first["/test/bill-oct.pdf"]
        val next = s.classifier.classify("/test/bill-nov.pdf", "1:1", BILL_TEXT_NOV)
        assertEquals(Classifier.Settled.WAITING, first.settled)
        assertEquals(1, numbers.size)
        assertTrue(saved)
        assertEquals(Classifier.Settled.OWNER, owner?.settled)
        assertEquals(1, s.rules.senders().size)
        assertEquals(Classifier.Settled.RULES, next.settled)
        assertEquals(listOf(s.memberId), next.memberIds)
        assertEquals("identifier", next.memberBy)
        assertEquals("Home (shared)/Bills/Electricity", next.category)
        assertEquals("2025-11-05_Electricity_NavrangPower.pdf", next.fileName)
    }

    // Ported from SelfTests.kt identifiersSealed ("Identifiers stored as fingerprints only").
    @Test
    fun `identifiers stored as fingerprints only`() = withSorting { s ->
        val id = s.members.byId(s.memberId)?.identifiers?.firstOrNull()
        assertNotNull(id)
        assertEquals(TEST_ACCOUNT.takeLast(4), id.last4)
        assertEquals(64, id.hash.length)
        assertFalse(id.hash.contains(TEST_ACCOUNT))
        val files = File(s.root, "secrets")
        for (secret in listOf(TEST_ACCOUNT, TEST_MEMBER, "Bank Statements")) {
            assertTrue(TestVault.absentFrom(files, secret), "readable in the sealed files")
        }
    }

    // Ported from SelfTests.kt pagedLists ("Lists 50 rows a page").
    @Test
    fun `lists 50 rows a page`() {
        assertTrue(
            Paging.ROWS == 50 && Paging.pages(0) == 1 && Paging.pages(50) == 1 && Paging.pages(51) == 2 && Paging.pages(924) == 19 &&
                Paging.range(924, 0) == 0 until 50 && Paging.range(924, 18) == 900 until 924 && Paging.range(924, 99) == 900 until 924 &&
                Paging.range(10, -1) == 0 until 10 && Paging.range(0, 0).isEmpty(),
        )
    }
}
