// Copied from Family Vault vault/src/main/java/com/familyvault/app/Actions.kt at commit ae75b70;
// changes: package name; Android string resource ids (R.string.x) -> string keys ("x"), and
// context.getString -> a lookup function, to be backed by the web strings file (REUSE_MAP).
package familyvault.core

/**
 * R1 #15 (owner's test round 1): one list of every action the owner can tap, each with one
 * name used nowhere else and one plain line saying what it does. The screens show these
 * names and lines; the self-test checks that no name is used twice and no line is missing.
 */
object ActionNames {

    /** Name and the line under it, in the order the screens show them. */
    val ALL: List<Pair<String, String>> = listOf(
        // Vault tab
        "find_button" to "find_explainer",
        "pause_all_button" to "pause_all_explainer",
        "scan_button" to "scan_explainer",
        "add_folder_button" to "add_folder_explainer",
        "restore_folders_button" to "restore_folders_explainer",
        "fast_switch" to "fast_explainer",
        "books_switch" to "books_explainer",
        "gemma_button" to "gemma_explainer",
        "results_button" to "results_explainer",
        "embedding_button" to "embedding_explainer",
        "groups_now_button" to "groups_now_explainer",
        "groups_button" to "groups_list_explainer",
        "passphrase_button" to "passphrase_explainer",
        "save_now_button" to "save_now_explainer",
        "backup_button" to "backup_explainer",
        "restore_button" to "restore_explainer",
        "originals_button" to "originals_explainer",
        "vault_change" to "vault_explainer",
        "keep_button" to "keep_explainer",
        "over_button" to "over_explainer",
        "check_list_button" to "check_list_explainer",
        "checks_button" to "checks_explainer",
        "save_button" to "save_explainer",
        "rem_done" to "rem_done_explainer",
        "rem_later" to "rem_later_explainer",
        "rem_allow_button" to "rem_allow_explainer",
        // Medical, Money and Settings tabs, and the screens they open
        "med_read_now" to "med_read_now_explainer",
        "money_read_now" to "money_read_now_explainer",
        "settings_open_members" to "settings_tab_members_explainer",
        "settings_open_categories" to "settings_tab_categories_explainer",
        "settings_open_rules" to "settings_tab_rules_explainer",
        "settings_tab_documents" to "settings_tab_documents_explainer",
        "dup_button" to "dup_button_explainer",
        "dup_now_button" to "dup_now_explainer",
        "export_button" to "export_explainer",
        "shots_switch" to "shots_explainer",
        "rem_switch_bill" to "rem_switches_explainer",
        "rem_switch_policy" to "rem_switches_explainer",
        "rem_switch_deposit" to "rem_switches_explainer",
        "rem_switch_tax" to "rem_switches_explainer",
        "rem_switch_statement" to "rem_switches_explainer",
        "rem_tax_button" to "rem_tax_explainer"
    )

    /** Names used more than once, and names without a line under them (both empty when all is well). */
    fun problems(text: (String) -> String): Pair<List<String>, List<String>> {
        val names = ALL.map { text(it.first) }
        val twice = names.groupingBy { it }.eachCount().filter { it.value > 1 }.keys.toList()
        val bare = ALL.filter { text(it.second).isBlank() }.map { text(it.first) }
        return twice to bare
    }
}
