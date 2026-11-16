package com.familyvault.web.server

import kotlinx.serialization.Serializable

// What the grouping and AI screens send and get (Prompt 6). Group names, words and file names go
// to the owner's own screen only; they are never logged or put in a report (rule 5). The run
// and status objects hold counts and short codes only.

@Serializable
data class GroupFileDto(val path: String, val name: String, val folder: String)

@Serializable
data class GroupDto(
    val id: String,
    val name: String,
    /** `Other/<name>`. */
    val folder: String,
    /** The owner renamed, merged or split it: kept as it is. */
    val byOwner: Boolean,
    val files: List<GroupFileDto>,
    /** Words every file has, strongest first. */
    val shared: List<String>,
    /** The words a rule would use when the group is moved to a head, or null. */
    val rulePhrase: String?,
)

@Serializable
data class GroupRunDto(val refused: String, val documents: Int, val groups: Int, val grouped: Int, val single: Int, val byModel: Int)

@Serializable
data class ModelDto(
    /** The owner selected a model folder. */
    val chosen: Boolean,
    /** The folder, for the owner's screen only. */
    val folder: String?,
    /** Empty when the folder holds model.onnx and vocab.txt; else why not. */
    val refused: String,
)

@Serializable
data class GroupsDto(
    val groups: List<GroupDto>,
    /** Documents alike to none: they stay in Other/Unsorted. One page of them. */
    val unsorted: List<GroupFileDto>,
    val unsortedTotal: Int,
    val page: Int,
    val pages: Int,
    /** Documents in the holding list now (grouped or not yet). */
    val waiting: Int,
    val running: Boolean,
    val phase: String,
    val done: Int,
    val total: Int,
    val last: GroupRunDto?,
    /** The embedding model's last problem (a short code), or empty. */
    val problem: String,
    val percent: Int,
    val minPercent: Int,
    val maxPercent: Int,
    val model: ModelDto,
    val canPick: Boolean,
)

@Serializable
data class GroupRenameDto(val id: String, val name: String)

@Serializable
data class GroupMergeDto(val from: String, val into: String)

@Serializable
data class GroupSplitDto(val id: String, val paths: List<String>)

@Serializable
data class GroupMoveDto(val id: String, val memberId: String, val head: String, val addRule: Boolean)

@Serializable
data class PercentDto(val percent: Int)

@Serializable
data class AiRunDto(val refused: String, val asked: Int, val filed: Int, val notPersonal: Int, val toCheck: Int, val gaveUp: Int, val byRules: Int)

/** The AI step's settings and state. The address is always on this PC (127.0.0.1, localhost or [::1]). */
@Serializable
data class AiDto(
    val on: Boolean,
    val address: String,
    val model: String,
    val running: Boolean,
    val phase: String,
    val done: Int,
    val total: Int,
    val last: AiRunDto?,
    /** The last failure as a short code, or empty. */
    val problem: String,
)

@Serializable
data class AiServerDto(val address: String, val model: String = "")

@Serializable
data class OnDto(val on: Boolean)
