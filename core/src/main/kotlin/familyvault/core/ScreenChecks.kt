package familyvault.core

import com.familyvault.web.core.SelfTest
import com.familyvault.web.core.SelfTestResult
import com.familyvault.web.core.selfTest
import java.io.File
import java.nio.file.Files

/**
 * Diagnostics lines for the screens (Prompt 7). Counts only (rule 5). Made-up data in a
 * temporary folder with keys of its own:
 * - searchWords: English, Hindi sound-alike, unfinished words and numbers find the right papers;
 * - searchFilters: member and year filters;
 * - searchSealed: none of the indexed words, names or paths can be read in the index files;
 * - previews: a photo and a PDF page give a small picture;
 * - demoFiles: "Load demo data" writes all its made-up files.
 */
object ScreenChecks {

    class Run(
        val found: Int, val expectedFound: Int,
        val filtered: Int, val expectedFiltered: Int,
        val plainWords: Int,
        val previews: Int,
        val demoFiles: Int, val demoExpected: Int,
        /** For the tests only: the made-up searches that found the wrong number. Never shown in Diagnostics. */
        val missed: List<String> = emptyList()
    )

    private val PLAIN = listOf("Testwal", "Electricity", "Statement", "NAVRANG", "bijli", "Downloads", "Bank Statements")

    fun run(): Run {
        val root = Files.createTempDirectory("fv-diag-screens").toFile()
        try {
            val ringFile = File(root, "app/keys/keyring.json")
            val keys = File(root, "app/keys/dpapi")
            val ring = KeyRing(ringFile) { DpapiBox(it, keys) }
            val searchDir = File(root, "app/search")
            val index = SearchIndex(File(searchDir, "index.db"), SealedJson(File(root, "app/secrets/search.bin"), RecoverableBox(SearchIndex.KEY_ALIAS, ring)))
            val a = SortSamples.MEMBER_A
            val b = SortSamples.MEMBER_B
            fun entry(name: String, member: Pair<String, String>, head: String, year: String, type: String, text: String) =
                SearchIndex.Entry(
                    "C:\\Made up\\Downloads\\$name", "1:1", name, "C:\\Made up\\Downloads", null, listOf(member.first), listOf(member.second),
                    head, null, year, type, text
                )
            index.update(
                listOf(
                    entry("power.txt", "a" to a, "Home (shared)/Bills/Electricity", "2025", "TXT", "NAVRANG POWER\nElectricity bill\nConsumer: $a"),
                    entry("hindi.txt", "a" to a, "Home (shared)/Bills/Electricity", "2024", "TXT", "नवरंग पावर\nबिजली बिल\nउपभोक्ता: ${SortSamples.MEMBER_A_HINDI}"),
                    entry("bank.pdf", "b" to b, "Bank Statements", "2025", "PDF", "NORTH RIVER BANK\nStatement of account\nClosing balance Rs 1,450.00\nHolder: $b"),
                )
            )
            val queries = mapOf("bijlee" to 2, "elec" to 2, "1450" to 1, "statement acc" to 1, "बिजली" to 2, "testwal" to 3, "xyzzy" to 0, "aaa" to 0, "t" to 3, "acco" to 2, "account" to 1)
            val missed = queries.filter { (q, n) -> index.search(q).total != n }.map { (q, n) -> "$q:${index.search(q).total}/$n" }
            val found = queries.size - missed.size
            val filtered = listOf(
                index.search("", SearchIndex.Filter(memberId = "b")).total == 1,
                index.search("", SearchIndex.Filter(year = "2024")).total == 1,
                index.search("bill", SearchIndex.Filter(head = "Home (shared)/Bills")).total == 2,
            ).count { it }
            index.close()
            val bytes = searchDir.listFiles().orEmpty().filter { it.isFile }.joinToString("") { String(it.readBytes(), Charsets.ISO_8859_1) + String(it.readBytes(), Charsets.UTF_8) }
            val plain = PLAIN.count { bytes.contains(it, ignoreCase = true) }

            val pics = File(root, "pictures").apply { mkdirs() }
            val photo = DuplicateSamples.write(DuplicateSamples.picture(5), File(pics, "photo.jpg"), "jpg")
            val pdf = File(pics, "paper.pdf").also { ReadSamples.textPdf(it, 2) { listOf("Made-up paper") } }
            val previews = listOf(photo, pdf).count { f ->
                val p = Previews.picture(f)
                p != null && p.jpeg.isNotEmpty() && maxOf(p.width, p.height) <= Previews.LONG_SIDE
            }

            val layout = DemoData.write(File(root, "demo"))
            val demoFiles = layout.files.walkTopDown().count { it.isFile }
            return Run(found, queries.size, filtered, 3, plain, previews, demoFiles, layout.written, missed)
        } finally {
            root.deleteRecursively()
        }
    }

    fun all(): List<SelfTest> {
        val run: Run? by lazy { runCatching { run() }.getOrNull() }
        fun line(id: String, value: (Run) -> Pair<Int, Int>): SelfTest = selfTest(id) {
            val r = run ?: return@selfTest SelfTestResult(id, false, 0)
            val (count, expected) = value(r)
            SelfTestResult(id, count == expected, count.toLong(), expected.toLong())
        }
        return listOf(
            line("searchWords") { it.found to it.expectedFound },
            line("searchFilters") { it.filtered to it.expectedFiltered },
            line("searchSealed") { it.plainWords to 0 },
            line("previews") { it.previews to 2 },
            line("demoFiles") { it.demoFiles to it.demoExpected },
        )
    }
}
