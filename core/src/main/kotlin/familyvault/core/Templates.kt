package familyvault.core

import familyvault.core.Categories.Category
import familyvault.core.Categories.Match
import familyvault.core.Categories.Rule

/**
 * The folder templates the owner chooses from on first run (Prompt 4, docs/SPEC.md section 4).
 * New on the PC. A template is a starting [Catalog]: heads, issuers and rules, which the owner
 * then edits in Settings. Generic names only: never a real person, client or company.
 *
 * The level above the heads is always the owner's own list ([Members]): family members in the
 * family template, clients and projects in the office one. A file is filed automatically only
 * when it matches one of them, in every template.
 */
object Templates {

    /** [people]: what the level above the heads holds, for the words on screen. */
    class Template(val id: String, val people: String, val catalog: () -> Catalog)

    const val FAMILY = "family"
    const val WORK = "work"
    const val PHOTOS = "photos"
    const val CUSTOM = "custom"

    private fun entries(own: List<String>, shared: List<String>, encrypted: Set<String>): List<Catalog.Entry> =
        own.map { Catalog.Entry(Category(it), it in encrypted) } +
            shared.map { Catalog.Entry(Category(it, home = true), it in encrypted) } +
            Catalog.Entry(Categories.UNSORTED, true)

    private fun work(): Catalog {
        val shared = { path: String -> "${Categories.HOME}/$path" }
        return Catalog(
            entries(
                own = listOf("Finance/Invoices", "Finance/Purchase orders", "Contracts & Agreements", "Presentations", "Reports"),
                shared = listOf("Finance/Expenses", "Finance/Payslips", "HR"),
                encrypted = setOf("Contracts & Agreements", "Finance/Payslips", "HR")
            ),
            emptyList(),
            listOf(
                Rule("Finance/Invoices", Match.EXACT, "tax invoice", 2),
                Rule("Finance/Invoices", Match.ANY, "invoice", 1),
                Rule("Finance/Purchase orders", Match.EXACT, "purchase order", 2),
                Rule("Contracts & Agreements", Match.EXACT, "non-disclosure agreement", 2),
                Rule("Contracts & Agreements", Match.EXACT, "memorandum of understanding", 2),
                Rule("Contracts & Agreements", Match.ANY, "agreement contract", 1),
                Rule("Reports", Match.EXACT, "monthly report", 1),
                Rule("Reports", Match.EXACT, "progress report", 1),
                Rule(shared("Finance/Expenses"), Match.EXACT, "expense claim", 2),
                Rule(shared("Finance/Expenses"), Match.EXACT, "expense report", 2),
                Rule(shared("Finance/Expenses"), Match.ANY, "reimbursement", 1),
                Rule(shared("Finance/Payslips"), Match.ANY, "payslip", 2),
                Rule(shared("Finance/Payslips"), Match.EXACT, "salary slip", 2),
                Rule(shared("Finance/Payslips"), Match.EXACT, "pay slip", 2),
                Rule(shared("HR"), Match.EXACT, "appointment letter", 2),
                Rule(shared("HR"), Match.EXACT, "leave application", 1)
            )
        )
    }

    private fun photos(): Catalog = Catalog(
        entries(own = emptyList(), shared = listOf("Photos", "Screenshots", "WhatsApp images", "Scans", "Videos"), encrypted = emptySet()),
        emptyList(), emptyList()
    )

    private fun custom(): Catalog = Catalog(listOf(Catalog.Entry(Categories.UNSORTED, true)), emptyList(), emptyList())

    val ALL: List<Template> = listOf(
        Template(FAMILY, "family") { Catalog.defaults() },
        Template(WORK, "clients") { work() },
        Template(PHOTOS, "people") { photos() },
        Template(CUSTOM, "people") { custom() }
    )

    fun byId(id: String): Template? = ALL.firstOrNull { it.id == id }
}
