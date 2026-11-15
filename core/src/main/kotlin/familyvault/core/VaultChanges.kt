// Copied from Family Vault vault/src/main/java/com/familyvault/app/VaultChanges.kt at commit ae75b70;
// changes: package name; android Context -> AppContext; forApp takes the SaveJob and a
// rulesChanged hook (was GemmaWorker.rulesChanged).
package familyvault.core


/**
 * The Settings changes (T9, spec sections 4b and 6) that touch more than one store. Removing a
 * member or a category never deletes files: their documents are filed again where the owner
 * chose, and the saved copies are moved there ([SaveJob.tidy]); a category's "Encrypted"
 * switch re-saves its copies in the new form, checked before the old copy goes. Every change
 * has the waiting documents tried with the rules again ([rulesChanged]).
 *
 * Results are counts only ([Done]); names, numbers and paths stay in the sealed stores.
 */
class VaultChanges(
    private val members: Members,
    private val rules: OwnerRules,
    private val lists: VaultLists,
    private val results: ClassResults,
    private val classifier: Classifier,
    private val job: SaveJob,
    private val groups: GroupStore,
    /** Raises the rules version and queues the rules-again pass ([GemmaWorker.rulesChanged]). */
    private val rulesChanged: () -> Unit
) {

    /** [ok]: the change was saved. [refiled]: documents filed again. [tidy]: copies moved or re-saved. */
    class Done(val ok: Boolean, val refiled: Int = 0, val tidy: SaveJob.Tidy = SaveJob.Tidy(0, 0, 0))

    /** Where a removed member's documents go. */
    sealed class MemberTarget {
        class ToMember(val memberId: String) : MemberTarget()
        object Former : MemberTarget()
        object Unsorted : MemberTarget()
    }

    private val unsortedLabel = Categories.label(Categories.UNSORTED)

    // ---------------------------------------------------------------- family members

    fun addMember(name: String, spellings: List<String>): Done = rulesDone(name.isNotBlank() && members.add(name, spellings) != null)

    fun renameMember(id: String, name: String): Done {
        if (!members.rename(id, name)) return Done(false)
        // The member's name is their folder: their documents move with it.
        return refileAndTidy(results.latest().first.values.filter { it.memberIds.firstOrNull() == id }) { classifier.refile(it) }
    }

    fun setSpellings(id: String, spellings: List<String>): Done = rulesDone(members.setSpellings(id, spellings))

    fun addNumber(id: String, type: Members.IdType, raw: String): Done = rulesDone(members.addIdentifier(id, type, raw))

    fun removeNumber(id: String, index: Int): Done = rulesDone(members.removeIdentifier(id, index))

    /**
     * Removes a member. Their documents go to another member, stay under
     * `Other/Former members/<name>`, or go to `Other/Unsorted` (a joint document stays with the
     * other member). Their saved copies move with them; nothing is deleted.
     */
    fun removeMember(id: String, to: MemberTarget): Done {
        val member = members.byId(id) ?: return Done(false)
        if (to is MemberTarget.ToMember && (to.memberId == id || members.byId(to.memberId)?.former != false)) return Done(false)
        val theirs = results.latest().first.values.filter { id in it.memberIds }
        if (to == MemberTarget.Former) {
            if (!member.former && !members.retire(id)) return Done(false)
            return refileAndTidy(theirs) { classifier.refile(it) }
        }
        val done = refileAndTidy(theirs) { r ->
            when (to) {
                is MemberTarget.ToMember -> classifier.refile(r, r.memberIds.map { m -> if (m == id) to.memberId else m }.distinct())
                else -> {
                    val others = r.memberIds.filter { it != id }
                    if (others.isNotEmpty() || !r.filed) classifier.refile(r, others)
                    else classifier.refile(r, others, unsortedLabel, Classifier.Settled.OWNER)
                }
            }
        }
        // Taken off the list only once every document points elsewhere.
        val ok = done.ok && members.delete(id)
        return Done(ok, done.refiled, done.tidy)
    }

    // ---------------------------------------------------------------- categories

    fun addCategory(name: String, home: Boolean, encrypted: Boolean): Pair<Done, String?> {
        val label = lists.addCategory(name, home, encrypted)
        return rulesDone(label != null) to label
    }

    fun renameCategory(old: String, newName: String): Done {
        val label = lists.renameCategory(old, newName) ?: return Done(false)
        if (!label.equals(old, ignoreCase = true)) rules.renameCategory(old, label)
        return refileAndTidy(results.latest().first.values.filter { it.category.equals(old, ignoreCase = true) }) {
            classifier.refile(it, category = label)
        }
    }

    /** Removes a category; its documents go to [to] (another category or `Other/Unsorted`) first. */
    fun removeCategory(label: String, to: String): Done {
        val catalog = lists.catalog()
        val entry = catalog.entries.firstOrNull { it.label.equals(label, ignoreCase = true) } ?: return Done(false)
        val target = catalog.byLabel(to) ?: return Done(false)
        if (entry.fixed || Categories.label(target).equals(label, ignoreCase = true)) return Done(false)
        val targetLabel = Categories.label(target)
        val theirs = results.latest().first.values.filter { it.category.equals(label, ignoreCase = true) }
        val moved = theirs.count { results.add(classifier.refile(it, category = targetLabel)) }
        if (moved < theirs.size || !lists.removeCategory(label, targetLabel)) return Done(false, moved)
        rules.removeCategory(label, if (target.other) null else targetLabel)
        rulesChanged()
        return Done(true, moved, job.tidy())
    }

    /** The "Encrypted" switch: every saved copy of the category is re-saved in the new form, checked first. */
    fun setEncrypted(label: String, on: Boolean): Done {
        if (!lists.setEncrypted(label, on)) return Done(false)
        rulesChanged()
        return Done(true, 0, job.tidy())
    }

    // ---------------------------------------------------------------- senders, issuers and rules

    fun setIssuer(index: Int?, issuer: Categories.Issuer) = rulesDone(lists.setIssuer(index, issuer))
    fun removeIssuer(index: Int) = rulesDone(lists.removeIssuer(index))
    fun setRule(index: Int?, rule: Categories.Rule) = rulesDone(lists.setRule(index, rule))
    fun removeRule(index: Int) = rulesDone(lists.removeRule(index))
    fun setSender(index: Int, name: String, phrase: String, category: String) = rulesDone(rules.setSender(index, name, phrase, category))
    fun removeSender(index: Int) = rulesDone(rules.removeSender(index))
    fun setPhrase(index: Int, phrase: String, category: String) = rulesDone(rules.setPhrase(index, phrase, category))
    fun removePhrase(index: Int) = rulesDone(rules.removePhrase(index))

    // ---------------------------------------------------------------- documents

    /** The owner moves a document to [memberId] and [category]; its saved copy follows. */
    fun moveDocument(r: Classifier.Result, memberId: String, category: String): Done =
        refileAndTidy(listOf(r)) { classifier.refile(it, listOf(memberId), category, Classifier.Settled.OWNER) }

    /**
     * The owner renames a document: `<date>_<words>.<ext>`. Refused with a long number in it
     * (6 digits or more in a row), so no account or ID number gets into a file name.
     */
    fun renameDocument(r: Classifier.Result, words: String): Done {
        val name = fileNameFor(r, words) ?: return Done(false)
        return refileAndTidy(listOf(r)) { it.named(name) }
    }

    fun trash(recordId: String): Done = Done(job.trash(recordId))

    fun putBack(recordId: String): Done {
        if (!job.putBack(recordId)) return Done(false)
        return Done(true, 0, job.tidy())
    }

    // ---------------------------------------------------------------- groups (T8)

    fun renameGroup(id: String, name: String): Done {
        if (!groups.rename(id, name)) return Done(false)
        return Done(true, 0, job.tidy())
    }

    fun mergeGroup(fromId: String, intoId: String): Done {
        if (!groups.merge(fromId, intoId)) return Done(false)
        return Done(true, 0, job.tidy())
    }

    /**
     * T8 "Create a new category" from a group: a real category named [name] (the group's name
     * by default), every document of the group filed there for [memberId], and (if ticked) a
     * rule so future look-alikes go there too. The group's copies move from `Other/<group>`.
     */
    fun groupToNewCategory(move: GroupMove, groupId: String, memberId: String, name: String, home: Boolean, encrypted: Boolean, addRule: Boolean): Pair<GroupMove.Outcome?, String?> {
        val label = lists.addCategory(name, home, encrypted) ?: return null to null
        val outcome = move.move(groupId, memberId, label, addRule)
        rulesChanged()
        job.tidy()
        return outcome to label
    }

    // ---------------------------------------------------------------- helpers

    private fun rulesDone(ok: Boolean): Done {
        if (ok) rulesChanged()
        return Done(ok)
    }

    private fun refileAndTidy(docs: Collection<Classifier.Result>, change: (Classifier.Result) -> Classifier.Result): Done {
        val refiled = docs.count { results.add(change(it)) }
        rulesChanged()
        return Done(refiled == docs.size, refiled, job.tidy())
    }

    companion object {
        /** PC: the save job and the "rules changed" hook (was GemmaWorker.rulesChanged) are passed in. */
        fun forApp(context: AppContext, saveJob: SaveJob, rulesChanged: () -> Unit = {}): VaultChanges {
            val ring = KeyRing.forApp(context)
            val members = Members.forApp(context)
            val rules = OwnerRules.forApp(context)
            val lists = VaultLists.forApp(context, ring)
            return VaultChanges(
                members, rules, lists, ClassResults.forApp(context), Classifier(members, rules, lists), saveJob,
                GroupStore.forApp(context, ring), rulesChanged
            )
        }

        /** `<YYYY-MM-DD>_<words>.<ext>` from what the owner typed, or null when empty or holding a long number. */
        fun fileNameFor(r: Classifier.Result, words: String): String? {
            // Digits written apart ("1234 5678") count as one number too.
            if (Regex("\\d{6,}").containsMatchIn(words.replace(Regex("[\\s./-]"), ""))) return null
            val clean = words.replace("&", "and").replace(Regex("[^\\p{L}\\p{Nd}]+"), "-").trim('-')
            if (clean.isEmpty()) return null
            val ext = r.path.substringAfterLast('.', "pdf").lowercase()
            return "${r.date ?: "undated"}_${clean.take(60).trim('-')}.$ext"
        }
    }
}
