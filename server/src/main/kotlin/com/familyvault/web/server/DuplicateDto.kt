package com.familyvault.web.server

import kotlinx.serialization.Serializable

// What the Duplicates screens send and get (Prompt 5). File names and folders go to the owner's
// own screen only; they are never logged or put in a report (rule 5). DupStatusDto and
// DupCountsDto hold counts only.

@Serializable
data class DupCountsDto(
    val groups: Int,
    val exact: Int,
    val images: Int,
    val documents: Int,
    val versions: Int,
    /** Files looked at by the last search, and files that are in a group. */
    val files: Int,
    val inGroups: Int,
    /** Bytes the ticked files take. */
    val freeable: Long,
    val removed: Int,
    val freed: Long,
    /** In the Holding area now, their bytes, and how many have been there 30 days. */
    val held: Int,
    val heldBytes: Long,
    val heldExpired: Int,
    val finishedAt: Long,
)

@Serializable
data class DupRemovalDto(val at: Long, val moved: Int, val freed: Long)

@Serializable
data class DupStatusDto(
    /** IDLE, LISTING, HASHING, FINGERPRINTS, GROUPING, DONE, STOPPED or FAILED. */
    val phase: String,
    val running: Boolean,
    val removing: Boolean,
    val done: Int,
    val total: Int,
    /** Files left out because they are kept online only. */
    val onlineOnlySkipped: Int,
    /** An error's kind only, never a file name. */
    val problem: String,
    val counts: DupCountsDto,
    /** The removal "Undo" would put back, or null. */
    val lastRemoval: DupRemovalDto? = null,
)

@Serializable
data class DupSettingsDto(
    val imageLimit: Int,
    val textLimit: Int,
    val exactOnly: Boolean,
    /** The Selection assistant's order: LARGEST, HIGHEST_RESOLUTION, NEWEST, OLDEST, IN_FOLDER. */
    val prefer: List<String>,
    /** "In folder X": chosen in the folder dialog on the PC, never sent by the page. */
    val preferFolder: String? = null,
    val minLimit: Int = 70,
    val maxLimit: Int = 100,
    val preferChoices: List<String> = emptyList(),
)

@Serializable
data class DupSettingsChangeDto(
    val imageLimit: Int? = null,
    val textLimit: Int? = null,
    val exactOnly: Boolean? = null,
    val prefer: List<String>? = null,
    /** True: forget the Selection assistant's folder. */
    val clearPreferFolder: Boolean = false,
)

@Serializable
data class DupFileDto(
    val path: String,
    val name: String,
    val folder: String,
    val size: Long,
    val modified: Long,
    /** How alike it is to the group's first file, 0 to 100. */
    val percent: Int,
    /** Ticked for removal by the keep suggestion. The owner may change it on the screen. */
    val ticked: Boolean,
    val keep: Boolean,
    /** Why it is not ticked: KEEP, PROTECTED, VERSION, NOT_EXACT; empty when ticked. */
    val why: String,
    val protected: Boolean,
    val inDestination: Boolean,
    val width: Int,
    val height: Int,
    val format: String,
    val dpi: Int,
    val hasPhotoDate: Boolean,
    val pages: Int,
    val allPagesReadable: Boolean,
    val textLayer: Boolean,
)

@Serializable
data class DupGroupDto(
    val id: String,
    /** EXACT, IMAGE, DOCUMENT or VERSIONS. */
    val kind: String,
    /** Why these files are together: SAME_CONTENT, LOOKS_SAME, SAME_TEXT, VERSION_WORD, DATES_DIFFER. */
    val reason: String,
    /** The rule that chose the copy to keep (MOST_PIXELS, LARGER, …) or NO_DIFFERENCE. */
    val keepReason: String,
    val freeable: Long,
    /** The copy to keep first. */
    val files: List<DupFileDto>,
)

@Serializable
data class DupGroupsDto(val groups: List<DupGroupDto>, val total: Int, val page: Int, val pages: Int)

@Serializable
data class DupChoiceDto(val id: String, val paths: List<String>)

@Serializable
data class DupSelectionDto(val groups: List<DupChoiceDto>)

@Serializable
data class DupRefusalDto(val path: String, val reason: String)

@Serializable
data class DupDestinationDto(val folder: String, val files: Int)

/** Shown before the owner confirms: how many files, how much space, where they go. */
@Serializable
data class DupSummaryDto(
    /** Handed back to /api/duplicates/remove; empty when nothing can be removed. */
    val token: String,
    val files: Int,
    val bytes: Long,
    val destinations: List<DupDestinationDto>,
    val refused: List<DupRefusalDto>,
    /** Days a file stays in the Holding area before it goes to the Recycle Bin. */
    val keptDays: Int,
)

@Serializable
data class DupTokenDto(val token: String)

@Serializable
data class DupRemovedDto(val refused: String, val moved: Int = 0, val freed: Long = 0, val blocked: List<DupRefusalDto> = emptyList())

@Serializable
data class DupUndoneDto(val refused: String, val restored: Int = 0, val left: Int = 0)

@Serializable
data class HeldDto(
    val id: String,
    val name: String,
    /** Where the file was, and will go back to. */
    val from: String,
    val size: Long,
    val heldAt: Long,
    /** A short code: duplicate, sorted, undo. */
    val reason: String,
    /** When it may go to the Recycle Bin. */
    val expiresAt: Long,
)

@Serializable
data class HeldListDto(val files: List<HeldDto>, val total: Int, val page: Int, val pages: Int)

@Serializable
data class HoldingEmptiedDto(val recycled: Int, val bytes: Long, val keptNoOtherCopy: Int, val keptNoRecycleBin: Int)

/** A request with nothing in it: a folder sent along is refused (it is picked on the PC). */
@Serializable
class DupEmptyDto
