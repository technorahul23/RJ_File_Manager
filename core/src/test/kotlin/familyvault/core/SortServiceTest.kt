package familyvault.core

import familyvault.core.SortService.RowState
import java.awt.image.BufferedImage
import java.io.Closeable
import java.io.File
import java.nio.file.Files
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Sorting into folders (Prompt 4): the plan, Apply in Copy and Move mode, Undo, the owner's
 * corrections and the Settings changes. Made-up documents only ([SortSamples]); everything
 * lives in a temporary folder with keys and a Holding folder of its own.
 */
class SortServiceTest {

    /** Reads nothing from pictures: every picture is a photo with no words. */
    private object BlindOcr : OcrEngine {
        override fun read(image: BufferedImage, language: String): OcrText = OcrText("", 0)
    }

    private class Env(name: String, members: Boolean = true) : Closeable {
        val root: File = Files.createTempDirectory("fv-$name").toFile()
        private val ringFile = File(root, "app/keys/keyring.json")
        private val keys = File(root, "app/keys/dpapi")
        val docs = File(root, "docs").apply { mkdirs() }
        val dest = File(root, "Sorted").apply { mkdirs() }
        val holdingDir = File(root, "Holding")
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { TestKeys.box(it, keys) }, TestKeys.box(SaveJob.FILE_KEY_ALIAS, keys),
            makeReader = { DocumentReader(Ocr(BlindOcr)) }, holdingRootFor = { holdingDir },
        )
        var a = ""
        var b = ""

        init {
            assertNull(service.settings.addScanFolder(docs))
            assertNull(service.settings.setDestination(dest))
            if (members) SortSamples.addMembers(service).let { a = it.first; b = it.second }
        }

        /** Writes the sample and sorts it from its text, as the reading job would. */
        fun sort(s: SortSamples.Sample, dir: File = docs): File = s.write(dir).also { service.sortText(it, s.text) }

        fun sortAll(samples: List<SortSamples.Sample>): Map<SortSamples.Sample, File> = samples.associateWith { sort(it) }

        fun rows(state: RowState) = service.plan().filter { it.state == state }

        fun row(file: File) = service.plan().firstOrNull { it.path == file.path }

        fun copies(): List<File> = dest.walkTopDown().filter { it.isFile }.toList()

        /** A path under the destination with forward slashes, to compare on any system. */
        fun under(path: String?): String = File(path!!).relativeTo(dest).path.replace('\\', '/')

        override fun close() {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- the plan

    @Test
    fun `documents that would get the same name are numbered, skipping a name already on the disk`() = Env("same-name").use { env ->
        val power = SortSamples.FILED.first { it.name == "power" }
        val files = (1..6).map { i ->
            File(env.docs, "power copy $i.txt").also { it.writeText(power.text); env.service.sortText(it, power.text) }
        }
        val first = File(env.row(files[0])!!.to!!)
        val stem = first.nameWithoutExtension
        val ext = first.extension
        // A copy with the third number is already in the destination: it is skipped, never written over.
        File(first.parentFile, "${stem}_3.$ext").apply { parentFile.mkdirs(); writeText("already here") }
        val names = files.map { File(env.row(it)!!.to!!).name }.sorted()
        assertEquals(listOf("$stem.$ext", "${stem}_2.$ext", "${stem}_4.$ext", "${stem}_5.$ext", "${stem}_6.$ext", "${stem}_7.$ext").sorted(), names)
    }

    @Test
    fun `a document for each default head with a rule is planned for that head`() = Env("heads").use { env ->
        val files = env.sortAll(SortSamples.FILED)
        for ((sample, file) in files) {
            val row = env.row(file)
            assertNotNull(row, sample.name)
            assertEquals(RowState.READY, row.state, sample.name)
            assertEquals(sample.head, row.result?.category, sample.name)
            assertEquals(listOf(sample.member), row.memberNames, sample.name)
            assertEquals(Classifier.Settled.RULES, row.result?.settled, sample.name)
            assertTrue(row.result!!.rule.isNotEmpty(), "${sample.name}: the plan names the rule that matched")
            val top = if (sample.head.startsWith(Categories.HOME)) sample.head else "${sample.member}/${sample.head}"
            assertTrue(env.under(row.to).startsWith("$top/"), "${sample.name}: ${env.under(row.to)}")
        }
        // <root>\<Member>\<Head>\<Year or financial year>\<YYYY-MM-DD>_<Category>_<Issuer>.<ext>
        fun to(name: String) = env.under(env.row(files.entries.first { it.key.name == name }.value)?.to)
        assertEquals("Meera Testwal/Bank Statements/HDFC/2025/2025-04-30_Bank-Statements_HDFC.txt", to("bank"))
        assertEquals("Meera Testwal/Tax/ITR/2025-26/2025-07-20_ITR_IncomeTax.txt", to("itr"))
        assertEquals("Meera Testwal/Tax/Tax saving proofs/2024-25/2025-01-15_Tax-saving-proofs.txt", to("taxsaving"))
        assertEquals("Home (shared)/Bills/Electricity/2025/2025-06-05_Electricity.txt", to("power"))
        assertEquals("Arjun Testwal/Education/2025/2025-06-10_Education.txt", to("school"))
    }

    @Test
    fun `no member number is ever in a file name`() = Env("names").use { env ->
        env.sortAll(SortSamples.FILED + SortSamples.JOINT)
        for (row in env.rows(RowState.READY)) {
            val name = File(row.to!!).name
            assertTrue(Regex("^\\d{4}-\\d{2}-\\d{2}_").containsMatchIn(name), name)
            assertFalse(Regex("\\d{5,}").containsMatchIn(name.substring(10)), "a long number in $name")
            for (number in listOf(SortSamples.ACCOUNT_A, SortSamples.CONSUMER_A, SortSamples.CUSTOMER_B)) assertFalse(row.to!!.contains(number))
        }
    }

    @Test
    fun `nothing is planned without a member match`() {
        Env("nobody", members = false).use { env ->
            env.sortAll(SortSamples.FILED + SortSamples.JOINT)
            assertEquals(0, env.rows(RowState.READY).size, "no members are set up: nothing may be filed")
            assertEquals(SortSamples.FILED.size + 1, env.rows(RowState.CHECK).size)
            assertEquals(0, env.service.apply().copied)
            assertEquals(0, env.copies().size)
        }
        Env("strangers").use { env ->
            val files = env.sortAll(SortSamples.NOT_FILED + SortSamples.FILED.take(3))
            val why = SortSamples.NOT_FILED.associate { it.name to env.row(files.getValue(it))!! }
            for ((name, row) in why) assertEquals(RowState.CHECK, row.state, name)
            assertEquals("ADVERT", why.getValue("advert").check)
            assertEquals("ADVERT", why.getValue("advert-named").check, "an advert stays out even when it names a member")
            assertEquals("NO_MEMBER", why.getValue("stranger").check)
            assertEquals("NO_MEMBER", why.getValue("twonames").check, "two members by name only: not decided")
            assertTrue(env.rows(RowState.READY).all { it.result!!.memberIds.isNotEmpty() })
            // Apply copies the three filed ones and nothing else.
            assertEquals(3, env.service.apply().copied)
            assertEquals(3, env.copies().size)
            assertEquals(4, env.rows(RowState.CHECK).size)
        }
    }

    @Test
    fun `a document with two members is stored once and linked to both`() = Env("joint").use { env ->
        val file = env.sort(SortSamples.JOINT)
        val row = env.row(file)!!
        assertEquals(RowState.READY, row.state)
        assertEquals(listOf(env.a, env.b), row.result!!.memberIds)
        assertEquals(listOf(SortSamples.MEMBER_A, SortSamples.MEMBER_B), row.memberNames)
        assertEquals("identifier", row.result!!.memberBy)
        assertEquals("HIGH", row.confidence)
        assertEquals(1, env.service.apply().copied)
        assertEquals(listOf("Meera Testwal/Bank Statements/HDFC/2025/2025-05-31_Bank-Statements_HDFC.txt"), env.copies().map { env.under(it.path) })
    }

    @Test
    fun `heads without a rule are filed by the owner in Review`() = Env("byhand").use { env ->
        val files = env.sortAll(SortSamples.BY_HAND)
        for ((sample, file) in files) {
            assertEquals(RowState.CHECK, env.row(file)!!.state, sample.name)
            assertEquals(SortService.Corrected.OK, env.service.correct(file.path, env.a, sample.head, null, remember = false))
            val row = env.row(file)!!
            assertEquals(RowState.READY, row.state, sample.name)
            assertEquals(sample.head, row.result!!.category)
            assertEquals(Classifier.Settled.OWNER, row.result!!.settled)
            assertEquals("OWNER", row.confidence)
        }
        assertEquals(SortService.Corrected.UNKNOWN_HEAD, env.service.correct(files.values.first().path, env.a, "No such head", null, false))
        assertEquals(SortService.Corrected.UNKNOWN_MEMBER, env.service.correct(files.values.first().path, "nobody", "Education", null, false))
        val counts = env.service.counts()
        assertEquals(2, counts.byOwner)
        assertEquals(0, counts.waiting)
    }

    @Test
    fun `two files with the same name get _2`() = Env("clash").use { env ->
        val first = env.sort(SortSamples.FILED.first { it.name == "bank" })
        val second = File(env.docs, "bank-again.txt").also {
            it.writeText(SortSamples.FILED.first { s -> s.name == "bank" }.text + "\nPage 2", Charsets.UTF_8)
            env.service.sortText(it, it.readText(Charsets.UTF_8))
        }
        assertTrue(env.row(first)!!.to!!.endsWith("2025-04-30_Bank-Statements_HDFC.txt"))
        assertTrue(env.row(second)!!.to!!.endsWith("2025-04-30_Bank-Statements_HDFC_2.txt"), "the plan shows the name it will get")
        assertEquals(2, env.service.apply().copied)
        assertEquals(setOf("2025-04-30_Bank-Statements_HDFC.txt", "2025-04-30_Bank-Statements_HDFC_2.txt"), env.copies().map { it.name }.toSet())
    }

    // ---------------------------------------------------------------- apply and undo

    @Test
    fun `apply copies and verifies, undo restores everything`() = Env("copy").use { env ->
        val files = env.sortAll(SortSamples.FILED + SortSamples.NOT_FILED + SortSamples.JOINT).values.toList()
        val shas = files.associate { it.path to sha256Of(it) }
        val planned = env.rows(RowState.READY).size
        assertEquals(SortSamples.FILED.size + 1, planned)
        assertEquals(0, env.copies().size, "a plan alone copies nothing")

        val applied = env.service.apply()
        assertEquals("", applied.refused)
        assertEquals(planned, applied.copied)
        assertEquals(0, applied.failed)
        assertEquals(0, applied.moved, "Copy is the default")
        val done = env.rows(RowState.DONE)
        assertEquals(planned, done.size)
        assertEquals(0, env.rows(RowState.READY).size)
        for (row in done) assertEquals(shas[row.path], sha256Of(File(row.to!!)), "the copy is the same as its original")
        assertEquals(planned, env.copies().size)
        assertTrue(files.all { it.isFile && sha256Of(it) == shas[it.path] }, "Copy mode leaves every original as it was")
        assertEquals(0, env.service.apply().copied, "a second Apply has nothing to do")

        val run = env.service.lastRun()
        assertNotNull(run)
        assertEquals(planned, run.copied)
        val undone = env.service.undoLast()
        assertEquals("", undone.refused)
        assertEquals(planned, undone.copiesRemoved)
        assertEquals(0, undone.leftInPlace)
        assertEquals(0, env.copies().size, "no copy is left in the destination")
        assertEquals(emptyList(), env.dest.listFiles().orEmpty().toList(), "the folders the run made are gone too")
        assertTrue(files.all { it.isFile && sha256Of(it) == shas[it.path] })
        assertEquals(planned, env.service.holding.held().count { it.reason == "undo" }, "the copies are kept, not deleted")
        assertEquals(planned, env.rows(RowState.READY).size, "the plan is ready to apply again")
        assertNull(env.service.lastRun())
        assertEquals(SortService.NOTHING, env.service.undoLast().refused)

        assertEquals(planned, env.service.apply().copied)
        assertEquals(planned, env.copies().size)
    }

    @Test
    fun `apply only the chosen files`() = Env("some").use { env ->
        val files = env.sortAll(SortSamples.FILED.take(5)).values.toList()
        val chosen = files.take(2).map { it.path }.toSet()
        assertEquals(2, env.service.apply(chosen).copied)
        assertEquals(2, env.rows(RowState.DONE).size)
        assertEquals(3, env.rows(RowState.READY).size)
        assertEquals(2, env.service.undoLast().copiesRemoved)
    }

    @Test
    fun `move mode puts originals in the Holding area and undo brings them back`() = Env("move").use { env ->
        val shielded = File(env.root, "keep").apply { mkdirs() }
        assertNull(env.service.settings.addScanFolder(shielded))
        assertNull(env.service.settings.addProtectedFolder(shielded))
        val files = env.sortAll(SortSamples.FILED.take(6)).values.toList()
        val kept = env.sort(SortSamples.JOINT, shielded)
        val shas = (files + kept).associate { it.path to sha256Of(it) }
        assertTrue(env.service.settings.setMode(SortSettings.Mode.MOVE))

        val applied = env.service.apply()
        assertEquals(7, applied.copied)
        assertEquals(6, applied.moved)
        assertEquals(1, applied.keptInPlace, "a file in a protected folder is copied, never moved")
        assertTrue(files.none { it.exists() }, "the originals left their folders")
        assertTrue(kept.isFile)
        val held = env.service.holding.held()
        assertEquals(6, held.size)
        for (e in held) {
            assertTrue(SaveJob.isInside(File(e.held), env.holdingDir))
            assertEquals(shas[e.original], sha256Of(File(e.held)), "the held file is the original, untouched")
        }
        val done = env.rows(RowState.DONE)
        assertEquals(6, done.count { it.originalHeld })
        for (row in done) assertEquals(shas[row.path], sha256Of(File(row.to!!)))

        val undone = env.service.undoLast()
        assertEquals(6, undone.originalsRestored)
        assertEquals(7, undone.copiesRemoved)
        assertEquals(0, undone.leftInPlace)
        assertTrue((files + kept).all { it.isFile && sha256Of(it) == shas[it.path] }, "every original is back, the same as before")
        assertEquals(0, env.copies().size)
        assertEquals(7, env.rows(RowState.READY).size)
    }

    @Test
    fun `undo leaves a copy whose original is not safely back`() = Env("careful").use { env ->
        val files = env.sortAll(SortSamples.FILED.take(3)).values.toList()
        assertEquals(3, env.service.apply().copied)
        // The owner changed one original and one copy after Apply.
        files[0].appendText("\nchanged later")
        val changedCopy = File(env.rows(RowState.DONE).first { it.path == files[1].path }.to!!)
        changedCopy.appendText("\nnotes added to the copy")
        val undone = env.service.undoLast()
        assertEquals(1, undone.copiesRemoved)
        assertEquals(2, undone.leftInPlace)
        assertEquals(2, env.copies().size, "both doubtful copies stay where they are")
        assertTrue(changedCopy.isFile)
        assertTrue(files.all { it.isFile })
    }

    @Test
    fun `apply is refused without a destination and never runs twice at once`() {
        val root = Files.createTempDirectory("fv-nodest").toFile()
        val ringFile = File(root, "app/keys/keyring.json")
        val service = SortService(
            File(root, "app"), KeyRing(ringFile) { TestKeys.box(it, File(root, "app/keys/dpapi")) },
            TestKeys.box(SaveJob.FILE_KEY_ALIAS, File(root, "app/keys/dpapi")), { DocumentReader(Ocr(BlindOcr)) }, { File(root, "Holding") },
        )
        try {
            assertEquals(SortService.NO_FOLDER, service.start(), "no folder is ever assumed")
            assertEquals(SortService.NO_DESTINATION, service.apply().refused)
            assertEquals(emptyList(), service.settings.scanFolders)
            assertNull(service.settings.destination)
            assertEquals(SortSettings.Mode.COPY, service.settings.mode)
            val docs = File(root, "docs").apply { mkdirs() }
            val inside = File(docs, "Sorted").apply { mkdirs() }
            assertNull(service.settings.addScanFolder(docs))
            assertEquals(SortSettings.Refused.HOLDS_A_SCAN_FOLDER, service.settings.setDestination(root))
            assertNull(service.settings.setDestination(inside), "a destination inside a scanned folder is fine: it is skipped")
            assertEquals(SortSettings.Refused.INSIDE_DESTINATION, service.settings.addScanFolder(File(inside, "x").apply { mkdirs() }))
            assertEquals(SortSettings.Refused.NOT_A_FOLDER, service.settings.addScanFolder(File(root, "missing")))
        } finally {
            service.close()
            KeyRing.forget(ringFile)
            root.deleteRecursively()
        }
    }

    // ---------------------------------------------------------------- learning and settings

    @Test
    fun `a correction can become the owner's rule`() = Env("learn").use { env ->
        fun bill(name: String, date: String) = File(env.docs, name).also {
            it.writeText(listOf("NAVRANG POWER DISTRIBUTION CO", "Consumer No: ${SortSamples.CONSUMER_A}", "Bill date: $date", "Bill amount Rs 1,200.00").joinToString("\n"))
            env.service.sortText(it, it.readText())
        }
        val october = bill("oct.txt", "05/10/2025")
        val november = bill("nov.txt", "05/11/2025")
        assertEquals("NO_HEAD", env.row(october)!!.check, "the member is known but no rule names a head")
        assertEquals("NAVRANG POWER DISTRIBUTION CO", env.service.senderHint(october.path))
        val head = "Home (shared)/Bills/Electricity"

        assertEquals(SortService.Corrected.OK_RULE_NOT_FOUND, env.service.correct(october.path, env.a, head, "Some Other Company", remember = true))
        assertEquals(RowState.CHECK, env.row(november)!!.state, "a name that is not in the document teaches nothing")

        assertEquals(SortService.Corrected.OK_RULE_SAVED, env.service.correct(october.path, env.a, head, "Navrang Power Distribution", remember = true))
        assertEquals(1, env.service.ownerRules.senders().size)
        val next = env.row(november)!!
        assertEquals(RowState.READY, next.state, "the other bill from that sender is now filed by the rule")
        assertEquals(Classifier.Settled.RULES, next.result!!.settled)
        assertEquals(head, next.result!!.category)
        assertEquals("SENDER:Navrang Power Distribution", next.result!!.rule)
        val counts = env.service.counts()
        assertEquals(1, counts.byOwner)
        assertEquals(1, counts.byRules)
        assertEquals(0, counts.byAi)
        assertEquals(0, counts.waiting)
    }

    @Test
    fun `adding a member or a number sorts the waiting files again`() = Env("again", members = false).use { env ->
        val bank = env.sort(SortSamples.FILED.first { it.name == "bank" })
        assertEquals(RowState.CHECK, env.row(bank)!!.state)
        assertTrue(env.service.addMember(SortSamples.MEMBER_A, emptyList()))
        assertEquals(RowState.READY, env.row(bank)!!.state, "found by name once the member exists")
        assertEquals("name", env.row(bank)!!.result!!.memberBy)
        val id = env.service.members.all().single().id
        assertTrue(env.service.addNumber(id, Members.IdType.ACCOUNT, SortSamples.ACCOUNT_A))
        assertEquals("identifier", env.row(bank)!!.result!!.memberBy)
        val number = env.service.members.all().single().identifiers.single()
        assertEquals("0300", number.last4)
        assertFalse(number.hash.contains(SortSamples.ACCOUNT_A), "only a salted fingerprint and the last 4 are kept")
        assertTrue(TestVault.absentFrom(File(env.root, "app"), SortSamples.ACCOUNT_A))
        assertTrue(TestVault.absentFrom(File(env.root, "app"), "Statement of account"), "the kept text is sealed")
    }

    @Test
    fun `the owner adds a head with a rule`() = Env("newhead").use { env ->
        val card = File(env.docs, "pet.txt").also {
            it.writeText(listOf("HAPPY PAWS CLINIC", "Vaccination card", "Owner: ${SortSamples.MEMBER_A}", "Date: 01/02/2025", "Fee Rs 500.00").joinToString("\n"))
            env.service.sortText(it, it.readText())
        }
        assertEquals(RowState.CHECK, env.row(card)!!.state)
        assertEquals("Pets", env.service.addHead("Pets", shared = false))
        assertEquals("Home (shared)/Garden", env.service.addHead("Garden", shared = true))
        assertEquals("Medical/Dental", env.service.addHead("Medical/Dental", shared = false))
        assertNull(env.service.addHead("Pets", shared = false), "a name already used is refused")
        assertTrue(env.service.saveRule(null, Categories.Rule("Pets", Categories.Match.EXACT, "vaccination card", 2)))
        val row = env.row(card)!!
        assertEquals(RowState.READY, row.state)
        assertEquals("Meera Testwal/Pets/2025/2025-02-01_Pets.txt", env.under(row.to))
        assertEquals("EXACT:vaccination card", row.result!!.rule)
        assertFalse(env.service.saveRule(null, Categories.Rule("Pets", Categories.Match.REGEX, "([", 1)), "a pattern that does not work is refused")
    }

    @Test
    fun `removing a head or a member moves their files and deletes none`() = Env("remove").use { env ->
        val files = env.sortAll(SortSamples.FILED)
        val shas = files.values.associate { it.path to sha256Of(it) }
        assertEquals(SortSamples.FILED.size, env.service.apply().copied)
        fun copyOf(name: String) = env.under(env.row(files.entries.first { it.key.name == name }.value)!!.to)
        fun copyShas() = env.copies().map { sha256Of(it) }.sorted()
        val before = copyShas()

        assertTrue(env.service.removeHead("Bills/Mobile recharge", "Other/Unsorted"))
        assertEquals("Other/Unsorted/2025-06-02_Unsorted.txt", copyOf("recharge"))
        assertTrue(env.service.removeHead("Insurance/Life", "Insurance/Health"))
        assertTrue(copyOf("life").startsWith("Meera Testwal/Insurance/Health/2025/"))
        assertNull(env.service.lists.catalog().byLabel("Insurance/Life"))
        assertFalse(env.service.removeHead("Other/Unsorted", "Education"), "Other/Unsorted cannot be removed")

        assertTrue(env.service.renameHead("Education", "School"))
        assertEquals("Arjun Testwal/School/2025/2025-06-10_School.txt", copyOf("school"))
        assertTrue(env.service.removeMember(env.b, env.a))
        assertEquals("Meera Testwal/School/2025/2025-06-10_School.txt", copyOf("school"))
        assertEquals(listOf(SortSamples.MEMBER_A), env.service.members.all().map { it.name })

        assertEquals(before, copyShas(), "every copy is still there, only in another folder")
        assertTrue(files.values.all { it.isFile && sha256Of(it) == shas[it.path] })
        assertEquals(SortSamples.FILED.size, env.rows(RowState.DONE).size)
    }

    @Test
    fun `a template is chosen first and cannot be swapped under filed documents`() = Env("template").use { env ->
        assertEquals(listOf(Templates.FAMILY, Templates.WORK, Templates.PHOTOS, Templates.CUSTOM), Templates.ALL.map { it.id })
        assertEquals(SortService.TemplateChange.OK, env.service.chooseTemplate(Templates.CUSTOM))
        assertEquals(listOf("Other/Unsorted"), env.service.lists.catalog().labels())
        assertEquals(SortService.TemplateChange.OK, env.service.chooseTemplate(Templates.WORK))
        assertTrue("Finance/Invoices" in env.service.lists.catalog().labels())
        val invoice = File(env.docs, "invoice.txt").also {
            it.writeText(listOf("Tax invoice", "Bill to: ${SortSamples.MEMBER_A}", "Invoice date: 04/04/2025", "Total Rs 9,000.00").joinToString("\n"))
            env.service.sortText(it, it.readText())
        }
        assertEquals("Meera Testwal/Finance/Invoices/2025/2025-04-04_Invoices.txt", env.under(env.row(invoice)!!.to))
        assertEquals(SortService.TemplateChange.FILES_SORTED, env.service.chooseTemplate(Templates.FAMILY))
        assertEquals(SortService.TemplateChange.UNKNOWN, env.service.chooseTemplate("nope"))
        assertTrue(env.service.lists.catalog().entries.none { it.encrypted }, "no head is encrypted (owner, 16 Nov 2026)")
    }

    // ---------------------------------------------------------------- through the real reading job

    @Test
    fun `a mixed folder is found, read, planned, applied and undone`() = Env("mixed").use { env ->
        val sub = File(env.docs, "Old papers").apply { mkdirs() }
        val asPdf = SortSamples.FILED.filter { it.name in setOf("bank", "itr", "power") }
        val asText = SortSamples.FILED.filter { it.name in setOf("lab", "school") }
        for (s in asPdf) ReadSamples.textPdf(File(sub, "${s.name}.pdf"), 1) { s.lines }
        for (s in asText + SortSamples.NOT_FILED) s.write(env.docs)
        File(env.docs, "song.mp3").writeText("not a document")
        File(env.dest, "already.pdf").also { ReadSamples.textPdf(it, 1) { SortSamples.JOINT.lines } }
        val originals = env.docs.walkTopDown().filter { it.isFile }.associate { it.path to sha256Of(it) }

        assertEquals(SortService.Phase.DONE, env.service.findReadSort())
        assertEquals(asPdf.size + asText.size + SortSamples.NOT_FILED.size, env.service.found, "the song and the destination are not scanned")
        val ready = env.rows(RowState.READY)
        assertEquals((asPdf + asText).map { it.head }.sorted(), ready.map { it.result!!.category!! }.sorted())
        assertEquals(SortSamples.NOT_FILED.size, env.rows(RowState.CHECK).size)
        assertTrue(ready.any { it.to!!.endsWith("2025-04-30_Bank-Statements_HDFC.pdf") })

        assertEquals(5, env.service.apply().copied)
        assertEquals(6, env.copies().size, "five copies and the file that was there before")
        assertEquals(SortService.Phase.DONE, env.service.findReadSort())
        assertEquals(5, env.rows(RowState.DONE).size, "a second run reads nothing again and keeps the plan")
        assertEquals(5, env.service.undoLast().copiesRemoved)
        assertEquals(listOf("already.pdf"), env.copies().map { it.name })
        assertEquals(originals, env.docs.walkTopDown().filter { it.isFile }.associate { it.path to sha256Of(it) }, "no original was touched")
        val counts = env.service.counts()
        assertEquals(5, counts.byRules)
        assertEquals(4, counts.waiting)
    }

    @Test
    fun `the photo template sorts pictures by name and date`() = Env("photos", members = false).use { env ->
        fun picture(path: String): File = File(env.docs, path).also {
            it.parentFile.mkdirs()
            val img = BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB)
            val random = java.util.Random(path.hashCode().toLong())
            for (y in 0 until 480) for (x in 0 until 640) img.setRGB(x, y, random.nextInt(0xFFFFFF))
            ImageIO.write(img, "png", it)
            // 10 March 2024, noon: the same year and month in every time zone.
            it.setLastModified(1_710_072_000_000L)
        }
        val holiday = picture("Camera/holiday.png")
        val shot = picture("Screenshot_2024-03-10.png")
        val forwarded = picture("IMG-20240310-WA0007.png")

        // The family template: a picture with no words is a photo, not a document. Not planned.
        assertEquals(SortService.Phase.DONE, env.service.findReadSort())
        assertEquals(0, env.service.plan().size)
        assertEquals(3, env.service.counts().notDocuments)

        assertEquals(SortService.TemplateChange.OK, env.service.chooseTemplate(Templates.PHOTOS))
        assertEquals("Photos/2024/03/holiday.png", env.under(env.row(holiday)!!.to))
        assertEquals("Screenshots/2024/Screenshot_2024-03-10.png", env.under(env.row(shot)!!.to))
        assertEquals("WhatsApp images/2024/IMG-20240310-WA0007.png", env.under(env.row(forwarded)!!.to))
        assertEquals(3, env.service.apply().copied)
        assertEquals(sha256Of(holiday), sha256Of(File(env.dest, "Photos/2024/03/holiday.png")))

        assertTrue(env.service.renameHead("Home (shared)/Photos", "Pictures"))
        assertTrue(File(env.dest, "Pictures/2024/03/holiday.png").isFile, "the copy follows the new name and keeps its year and month")
        assertEquals(3, env.service.undoLast().copiesRemoved)
        assertEquals(0, env.copies().size)
        assertTrue(listOf(holiday, shot, forwarded).all { it.isFile })
    }

    // ---------------------------------------------------------------- the Holding area

    @Test
    fun `the Holding area moves, restores and never writes over a file`() {
        val root = Files.createTempDirectory("fv-holding").toFile()
        try {
            val keys = File(root, "keys")
            val holding = HoldingArea(SealedLog(File(root, "index/holding.log"), TestKeys.box("holding", keys), sync = true)) { File(root, "Holding") }
            val file = File(root, "papers/note.txt").apply { parentFile.mkdirs(); writeText("made-up note") }
            val sha = sha256Of(file)

            assertNull(holding.put(file, "sorted", "run-1", expectedSha = "0".repeat(64)), "a file that changed since it was checked is not moved")
            assertTrue(file.isFile)
            val entry = holding.put(file, "sorted", "run-1", expectedSha = sha)
            assertNotNull(entry)
            assertFalse(file.exists())
            assertEquals(sha, sha256Of(File(entry.held)))
            assertEquals("note.txt", File(entry.held).name, "the file keeps its name")
            assertNull(holding.put(File(entry.held), "again", "run-2"), "a held file is not moved into the Holding area again")

            file.writeText("another file took the place")
            assertFalse(holding.restore(entry.id), "the place is taken: nothing is written over")
            assertEquals("another file took the place", file.readText())
            assertTrue(file.delete())
            assertTrue(holding.restore(entry.id))
            assertEquals(sha, sha256Of(file))
            assertEquals(HoldingArea.State.RESTORED, holding.entries().getValue(entry.id).state)
            assertFalse(holding.restore(entry.id), "it is already back")
            assertTrue(TestVault.absentFrom(File(root, "index"), "note.txt"), "the index is sealed")
            assertEquals(0, holding.recover())
        } finally {
            root.deleteRecursively()
        }
    }
}
