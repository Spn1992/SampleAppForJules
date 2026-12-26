package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Checks cellular network roaming status for a subscription without requiring `INTERNET` or
 * `ACCESS_NETWORK_STATE` permissions (preserving zero network permissions in the `offline` flavor).
 */
fun interface CellularRoamingChecker {
    fun isNetworkRoaming(subId: Int): Boolean
}

@Singleton
class SystemCellularRoamingChecker internal constructor(
    private val context: Context,
    private val perSubRoamingQuery: ((TelephonyManager, Int) -> Boolean)? = null,
    private val defaultSmsSubIdProvider: () -> Int = {
        runCatching { SubscriptionManager.getDefaultSmsSubscriptionId() }
            .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
    },
) : CellularRoamingChecker {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(context = context, perSubRoamingQuery = null)

    override fun isNetworkRoaming(subId: Int): Boolean {
        val defaultManager =
            runCatching { context.getSystemService(TelephonyManager::class.java) }
                .getOrNull()
                ?: return false

        val targetSubId =
            if (isValidSubscriptionId(subId)) {
                subId
            } else {
                runCatching { defaultSmsSubIdProvider() }
                    .getOrDefault(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                    .takeIf(::isValidSubscriptionId)
            }

        if (targetSubId != null) {
            val perSubResult =
                runCatching {
                    perSubRoamingQuery?.invoke(defaultManager, targetSubId)
                        ?: defaultManager.createForSubscriptionId(targetSubId).isNetworkRoaming
                }
            if (perSubResult.isSuccess) {
                return perSubResult.getOrDefault(false)
            }
        }

        return runCatching { defaultManager.isNetworkRoaming }.getOrDefault(false)
    }

    private fun isValidSubscriptionId(subId: Int): Boolean =
        subId >= 0 &&
            subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
            subId != SubscriptionManager.DEFAULT_SUBSCRIPTION_ID
}
