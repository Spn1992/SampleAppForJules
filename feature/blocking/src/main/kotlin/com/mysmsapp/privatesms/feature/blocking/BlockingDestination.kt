package com.mysmsapp.privatesms.feature.blocking

import kotlinx.serialization.Serializable

/**
 * Typed navigation destination descriptor for `:feature:blocking`.
 */
@Serializable
data class BlockingDestination(
    val sender: String = "",
    val reportBody: String = "",
    val openReport: Boolean = false,
)
