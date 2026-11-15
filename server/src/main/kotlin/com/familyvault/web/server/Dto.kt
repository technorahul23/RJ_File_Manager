package com.familyvault.web.server

import kotlinx.serialization.Serializable

@Serializable
data class HealthDto(val status: String, val version: String)

/** Counts only (rule 5): no names, paths or text. */
@Serializable
data class CheckDto(val id: String, val passed: Boolean, val count: Long, val expected: Long? = null)

@Serializable
data class DiagnosticsDto(val version: String, val passed: Int, val total: Int, val checks: List<CheckDto>)

@Serializable
data class ErrorDto(val error: String)
