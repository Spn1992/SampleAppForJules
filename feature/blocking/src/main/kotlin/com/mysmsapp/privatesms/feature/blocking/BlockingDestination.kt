package com.mysmsapp.privatesms.feature.blocking

import android.telephony.SubscriptionManager
import kotlinx.serialization.Serializable

/**
 * Typed navigation destination descriptor for `:feature:blocking`.
 */
@Serializable
data class BlockingDestination(
    val sender: String = "",
    val reportBody: String = "",
    val openReport: Boolean = false,
    val incidentTimestampEpochMillis: Long = 0L,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
)
