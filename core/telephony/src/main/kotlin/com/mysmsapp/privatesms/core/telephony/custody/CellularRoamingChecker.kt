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

        if (subId != SubscriptionManager.INVALID_SUBSCRIPTION_ID && subId > 0) {
            val perSubResult =
                runCatching {
                    perSubRoamingQuery?.invoke(defaultManager, subId)
                        ?: defaultManager.createForSubscriptionId(subId).isNetworkRoaming
                }
            if (perSubResult.isSuccess) {
                return perSubResult.getOrDefault(false)
            }
        }

        return runCatching { defaultManager.isNetworkRoaming }.getOrDefault(false)
    }
}
