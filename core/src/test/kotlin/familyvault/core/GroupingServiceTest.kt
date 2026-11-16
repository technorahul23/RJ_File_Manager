package familyvault.core

import familyvault.core.SortService.RowState
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Grouping the documents that fit no head (Prompt 6, docs/SPEC.md section 6): with key words
 * alone, with an embedding model, and the owner's rename, merge, split and "Move this group to a
 * head". Made-up documents only ([GroupSamples]).
 */
class GroupingServiceTest {

    private fun GroupEnv.sortWordsOnly(): Map<String, File> = GroupSamples.WORDS_ONLY.associate { it.name to sort(it) }

    @Test
    fun `look-alike documents are grouped by key words and planned for Other`() = GroupEnv("group-words").use { env ->
        val files = env.sortWordsOnly()
        // Each waits in the holding list: no head, no member.
        for (doc in GroupSamples.BAKERY + GroupSamples.YOGA + GroupSamples.LONE) {
            assertTrue(GroupWork.isUnmatched(env.result(files.getValue(doc.name))!!, aiOn = false), doc.name)
        }
        val outcome = env.service.grouping.run()
        assertEquals("", outcome.refused)
        assertEquals(2, outcome.groups)
        assertEquals(0, outcome.byModel)
        val groups = env.groupsByName()
        val bakery = groups.entries.single { "bakery-may" in it.value }
        assertEquals(setOf("bakery-may", "bakery-june", "bakery-july"), bakery.value)
        assertTrue(bakery.key.contains("Sunrise Bakery", ignoreCase = true) && bakery.key.none { it.isDigit() }, bakery.key)
        assertEquals(setOf("yoga-april", "yoga-may"), groups.values.single { "yoga-may" in it })
        // A group of one stays in Other/Unsorted; an advert is never grouped.
        assertEquals(setOf("nursery"), env.unsorted())
        assertTrue(groups.values.none { "bakery-offer" in it })

        val row = env.row(files.getValue("bakery-may"))!!
        assertEquals(RowState.READY, row.state)
        assertEquals(SortService.GROUP, row.confidence)
        assertEquals(bakery.key, row.group)
        assertTrue(env.under(row.to).startsWith("${Folders.OTHER}/${bakery.key}/"), env.under(row.to))
        assertEquals(RowState.CHECK, env.row(files.getValue("nursery"))!!.state)
        assertEquals(RowState.CHECK, env.row(files.getValue("bakery-offer"))!!.state)
        assertEquals(5, env.service.counts().grouped)

        // Apply copies the grouped files into Other/<group> and checks each copy.
        val applied = env.service.apply()
        assertEquals(5, applied.copied)
        val inBakery = env.copies().filter { it.parentFile.name == bakery.key }
        assertEquals(3, inBakery.size)
        assertTrue(inBakery.all { it.parentFile.parentFile.name == Folders.OTHER })
        assertTrue(env.copies().none { it.name.contains("nursery") || it.name.contains("offer") })
    }

    @Test
    fun `with an embedding model the vectors count, and only that model's vectors`() = GroupEnv("group-model").use { env ->
        val travel = GroupSamples.TRAVEL.map { env.sort(it) }
        // Key words alone: two single documents.
        env.service.grouping.run()
        assertTrue(env.groupsByName().isEmpty())
        assertEquals(setOf("train-ticket", "platform-pass"), env.unsorted())

        // With the owner's model (a real ONNX model, made for the test): one group.
        assertTrue(env.service.ai.setEmbedFolder(env.modelFolder()))
        val outcome = env.service.grouping.run()
        assertEquals(2, outcome.byModel)
        assertEquals("", env.service.grouping.problem)
        assertEquals(listOf(setOf("train-ticket", "platform-pass")), env.groupsByName().values.toList())
        assertEquals(RowState.READY, env.row(travel[0])!!.state)

        // The model taken away: its vectors are not used any more.
        assertTrue(env.service.ai.setEmbedFolder(null))
        val again = env.service.grouping.run()
        assertEquals(0, again.byModel)
        assertTrue(env.groupsByName().isEmpty())
    }

    @Test
    fun `a model that cannot run leaves grouping to the key words`() = GroupEnv("group-badmodel").use { env ->
        env.sortWordsOnly()
        val folder = File(env.root, "broken").apply { mkdirs() }
        File(folder, EmbedModel.MODEL_FILE).writeBytes(ByteArray(4096) { 7 })
        File(folder, EmbedModel.VOCAB_FILE).writeText(TinyModel.vocab.joinToString("\n"))
        assertTrue(env.service.ai.setEmbedFolder(folder))
        val outcome = env.service.grouping.run()
        assertEquals("", outcome.refused)
        assertEquals(GroupWork.MODEL_NOT_USABLE, env.service.grouping.problem)
        assertEquals(2, outcome.groups)
        // A folder that is gone is said too.
        folder.deleteRecursively()
        env.service.grouping.run()
        assertEquals(GroupWork.MODEL_MISSING, env.service.grouping.problem)
    }

    @Test
    fun `stand-in vectors join documents the key words keep apart`() {
        // Any embedder works through the same door: one that sees "travel" in both papers.
        val travel = object : TextEmbedder {
            override fun embed(text: String) = floatArrayOf(1f, 0f, 0f)
            override fun close() {}
        }
        GroupEnv("group-standin", makeEmbedder = { travel }).use { env ->
            GroupSamples.TRAVEL.forEach { env.sort(it) }
            assertTrue(env.service.ai.setEmbedFolder(env.modelFolder()))
            env.service.grouping.run()
            assertEquals(1, env.groupsByName().size)
        }
    }

    @Test
    fun `the owner's limit decides how alike is alike enough`() = GroupEnv("group-limit").use { env ->
        env.sortWordsOnly()
        assertTrue(env.service.grouping.setPercent(95))
        assertEquals(Grouper.MAX_PERCENT, env.service.ai.groupPercent)
        assertTrue(env.service.grouping.setPercent(10))
        assertEquals(Grouper.MIN_PERCENT, env.service.ai.groupPercent)
    }

    @Test
    fun `rename and merge are kept, and copies follow the new name`() = GroupEnv("group-rename").use { env ->
        env.sortWordsOnly()
        env.service.grouping.run()
        val (bakery, yoga) = env.service.grouping.views().first.sortedBy { it.docs.size }.reversed()
        assertTrue(env.service.renameGroup(bakery.id, "Bread and cakes"))
        env.service.apply()
        assertEquals(3, env.copies().count { it.parentFile.name == "Bread and cakes" })
        // A second run keeps the owner's name.
        env.service.grouping.run()
        assertTrue("Bread and cakes" in env.groupsByName())
        // Renamed again after Apply: the copies move with it, none is left behind.
        assertTrue(env.service.renameGroup(bakery.id, "Bakery"))
        assertEquals(3, env.copies().count { it.parentFile.name == "Bakery" })
        assertEquals(0, env.copies().count { it.parentFile.name == "Bread and cakes" })

        assertTrue(env.service.mergeGroups(yoga.id, bakery.id))
        val merged = env.groupsByName()
        assertEquals(1, merged.size)
        assertEquals(5, merged.getValue("Bakery").size)
        // Kept as the owner made it on the next run.
        env.service.grouping.run()
        assertEquals(5, env.groupsByName().getValue("Bakery").size)
    }

    @Test
    fun `a document split off a group stays out of it`() = GroupEnv("group-split").use { env ->
        val files = env.sortWordsOnly()
        env.service.grouping.run()
        val bakery = env.service.grouping.views().first.single { it.docs.size == 3 }
        val july = files.getValue("bakery-july").path
        assertFalse(env.service.splitGroup(bakery.id, bakery.docs.toSet()), "nothing would be left")
        assertTrue(env.service.splitGroup(bakery.id, setOf(july)))
        assertEquals(setOf("bakery-may", "bakery-june"), env.groupsByName().values.single { "bakery-may" in it })
        assertTrue("bakery-july" in env.unsorted())
        env.service.grouping.run()
        assertTrue("bakery-july" in env.unsorted(), "joined the group again")
        assertEquals(RowState.CHECK, env.row(files.getValue("bakery-july"))!!.state)
    }

    @Test
    fun `a group moved to a head is filed there, and the rule files look-alikes later`() = GroupEnv("group-move").use { env ->
        val files = env.sortWordsOnly()
        env.service.grouping.run()
        val bakery = env.service.grouping.views().first.single { it.docs.size == 3 }
        assertNotNull(bakery.rulePhrase, "the words the group shares")
        val head = "Home (shared)/Warranties & Receipts/Other"
        assertEquals(SortService.GroupMoved.UNKNOWN_MEMBER, env.service.moveGroup(bakery.id, "nobody", head, false))
        assertEquals(SortService.GroupMoved.UNKNOWN_HEAD, env.service.moveGroup(bakery.id, env.a, "No such head", false))
        assertEquals(SortService.GroupMoved.OK_RULE_SAVED, env.service.moveGroup(bakery.id, env.a, head, addRule = true))
        for (name in listOf("bakery-may", "bakery-june", "bakery-july")) {
            val r = env.result(files.getValue(name))!!
            assertEquals(Classifier.Settled.OWNER, r.settled, name)
            assertEquals(head, r.category, name)
        }
        assertTrue(env.service.grouping.views().first.none { it.id == bakery.id })
        // A new receipt from the same shop gets that head by the rule.
        val later = env.sort("bakery-august", "SUNRISE BAKERY AND CAFE", "Shop 4, Lake View Road", "Fruit cake Rs 300.00", "Date: 02/08/2025")
        val r = env.result(later)!!
        assertEquals(head, r.category)
        assertTrue(r.rule.startsWith("TAUGHT:"), r.rule)
        assertFalse(GroupWork.isUnmatched(r, aiOn = false))
    }

    @Test
    fun `a document filed by a rule since is not moved with its old group`() = GroupEnv("group-stale").use { env ->
        val files = env.sortWordsOnly()
        env.service.grouping.run()
        val yoga = env.service.grouping.views().first.single { it.docs.size == 2 }
        // A rule the owner adds files the yoga cards under Education: they leave the holding list.
        assertTrue(env.service.saveRule(null, Categories.Rule("Education", Categories.Match.EXACT, "yoga studio", 2)))
        assertNull(env.service.grouping.views().first.firstOrNull { it.id == yoga.id }, "a group shows only waiting documents")
        assertEquals(SortService.GroupMoved.UNKNOWN_GROUP, env.service.moveGroup(yoga.id, env.a, "Medical/Reports", false))
        assertEquals("Education", env.result(files.getValue("yoga-may"))!!.category)
    }

    @Test
    fun `while the AI step is on, documents waiting for it are not grouped yet`() {
        val waiting = Classifier.Result("/x.txt", "1:1", Classifier.Settled.WAITING, emptyList(), "", null, null, null, null, null, 0, emptyList(), emptyList(), null, null)
        assertTrue(GroupWork.isUnmatched(waiting, aiOn = false))
        assertFalse(GroupWork.isUnmatched(waiting, aiOn = true))
        assertTrue(GroupWork.isUnmatched(waiting.with(Classifier.Settled.CHECK), aiOn = true))
        assertFalse(GroupWork.isUnmatched(waiting.with(Classifier.Settled.NOT_PERSONAL), aiOn = false))
        val advert = Classifier.Result("/y.txt", "1:1", Classifier.Settled.CHECK, emptyList(), "", null, null, null, null, null, 0, emptyList(), listOf("apply now"), null, null)
        assertFalse(GroupWork.isUnmatched(advert, aiOn = false))
        val aiFailed = Classifier.Result("/z.txt", "1:1", Classifier.Settled.CHECK, emptyList(), "", null, null, null, null, null, 0, emptyList(), listOf(SortService.AI_FAILED), null, null)
        assertTrue(GroupWork.isUnmatched(aiFailed, aiOn = true))
    }

    @Test
    fun `Diagnostics grouping and AI lines pass`() {
        val run = GroupChecks.run()
        assertEquals(run.wordsExpected, run.wordsRight)
        assertEquals(2, run.modelRight)
        assertEquals(run.outsideTotal, run.outsideRefused)
        assertEquals(run.aiExpected, run.aiRight)
    }
}
