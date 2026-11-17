package com.familyvault.web.server

import kotlinx.serialization.Serializable

// What the sorting screens send and get (Prompt 4). Rows, names and folders go to the owner's
// own screen only; they are never logged or put in a report (rule 5). StatusDto and CountsDto
// hold counts only.

@Serializable
data class OkDto(val ok: Boolean, val reason: String = "")

@Serializable
data class TemplateDto(val id: String, val people: String)

@Serializable
data class SetupDto(
    /** Empty until the owner chooses one. */
    val template: String,
    val templates: List<TemplateDto>,
    val scanFolders: List<String>,
    val protectedFolders: List<String>,
    val destination: String?,
    val mode: String,
    /** False when this PC cannot show the folder dialog. */
    val canPick: Boolean,
    /** Password PDFs (Prompt 9): true copies the locked file as it is; false (default) saves it unlocked. */
    val keepPdfsLocked: Boolean = false,
)

/** [kind]: "scan", "protected" or "destination". The folder itself is chosen in a dialog on the PC. */
@Serializable
data class PickDto(val kind: String)

@Serializable
data class FolderDto(val kind: String, val path: String)

@Serializable
data class ModeDto(val mode: String)

/** Prompt 9: "keep sorted password PDFs locked". */
@Serializable
data class KeepLockedDto(val keep: Boolean)

/** Prompt 9: a password for a password PDF in "Check these". Body only, never logged. */
@Serializable
data class PdfPasswordDto(val path: String, val password: String)

@Serializable
data class IdDto(val id: String)

@Serializable
data class IndexDto(val index: Int)

@Serializable
data class PathDto(val path: String)

@Serializable
data class HeadDto(val label: String, val shared: Boolean, val fixed: Boolean, val files: Int)

@Serializable
data class NumberDto(val type: String, val last4: String)

@Serializable
data class MemberDto(val id: String, val name: String, val spellings: List<String>, val numbers: List<NumberDto>)

@Serializable
data class IssuerDto(
    val index: Int? = null,
    val name: String,
    val short: String = "",
    val ifsc: List<String> = emptyList(),
    val phrases: List<String> = emptyList(),
    val gstins: List<String> = emptyList(),
    val head: String? = null,
)

@Serializable
data class RuleDto(val index: Int? = null, val head: String, val match: String, val text: String, val weight: Int = 1)

@Serializable
data class SenderDto(val index: Int, val name: String, val phrase: String, val head: String)

@Serializable
data class ListsDto(
    val heads: List<HeadDto>,
    val members: List<MemberDto>,
    val issuers: List<IssuerDto>,
    val rules: List<RuleDto>,
    /** The owner's own rules, learned from corrections in Review. */
    val senders: List<SenderDto>,
    val numberTypes: List<String>,
    val matches: List<String>,
)

@Serializable
data class HeadAddDto(val name: String, val shared: Boolean = false)

@Serializable
data class HeadRenameDto(val label: String, val name: String)

@Serializable
data class HeadRemoveDto(val label: String, val to: String)

@Serializable
data class MemberAddDto(val name: String, val spellings: List<String> = emptyList())

@Serializable
data class MemberRenameDto(val id: String, val name: String)

@Serializable
data class MemberSpellingsDto(val id: String, val spellings: List<String>)

/** [value] is the number as typed; only its salted fingerprint and last 4 are kept. */
@Serializable
data class NumberAddDto(val id: String, val type: String, val value: String)

@Serializable
data class NumberRemoveDto(val id: String, val index: Int)

/** [to]: another member's id, or null for Other/Unsorted. */
@Serializable
data class MemberRemoveDto(val id: String, val to: String? = null)

@Serializable
data class CountsDto(
    val byRules: Int,
    val byAi: Int,
    val byOwner: Int,
    val waiting: Int,
    val ready: Int,
    val done: Int,
    val notDocuments: Int,
    /** Prompt 6: ready rows planned for a group in Other. */
    val grouped: Int = 0,
)

@Serializable
data class AppliedDto(val refused: String, val copied: Int, val moved: Int, val failed: Int, val keptInPlace: Int)

@Serializable
data class UndoneDto(val refused: String, val copiesRemoved: Int, val originalsRestored: Int, val leftInPlace: Int)

@Serializable
data class RunDto(val at: Long, val mode: String, val copied: Int, val moved: Int, val failed: Int)

/** Counts only. */
@Serializable
data class StatusDto(
    val phase: String,
    val running: Boolean,
    val found: Int,
    val files: Int,
    val filesDone: Int,
    val pagesTotal: Long,
    val pagesDone: Long,
    val problem: String,
    val applying: Boolean,
    val applyDone: Int,
    val applyTotal: Int,
    val counts: CountsDto,
    val lastApplied: AppliedDto?,
    /** The run "Undo last run" would undo, or null. */
    val lastRun: RunDto?,
)

@Serializable
data class RowDto(
    val path: String,
    val name: String,
    val folder: String,
    val state: String,
    val to: String?,
    val head: String?,
    val members: List<String>,
    val memberIds: List<String>,
    val issuer: String?,
    val date: String?,
    val settled: String?,
    val memberBy: String,
    val positives: List<String>,
    val negatives: List<String>,
    val rule: String,
    val confidence: String,
    val check: String,
    val originalHeld: Boolean,
    /** Prompt 6: the group it is planned for (Other/<group>), or null. */
    val group: String? = null,
)

@Serializable
data class PlanDto(
    val rows: List<RowDto>,
    val total: Int,
    val page: Int,
    val pages: Int,
    /** Prompt 7: files of this state before the filters, and "Check these" by kind (LOCKED, LONG, BOOK, UNREAD, OTHER). */
    val unfiltered: Int = 0,
    val kinds: Map<String, Int> = emptyMap(),
    /** The folders that rows of this state have, for the folder filter. */
    val heads: List<String> = emptyList(),
)

/** [paths]: only these files of the plan; null for every ready file. */
@Serializable
data class ApplyDto(val paths: List<String>? = null)

@Serializable
data class CorrectDto(val path: String, val memberId: String, val head: String, val issuer: String? = null, val remember: Boolean = false)

@Serializable
data class HintDto(val issuer: String)
