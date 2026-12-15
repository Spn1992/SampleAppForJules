package com.mysmsapp.privatesms.core.telephony.mms.transport

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Per-SIM wrapper over Android's platform [SmsManager] multimedia IPC methods.
 *
 * All carrier MMSC HTTP/radio socket operations execute inside the Android OS telephony
 * service process — never inside the app process — allowing both `standard` and `offline`
 * flavors to send and download MMS with zero app-level `INTERNET`, `CHANGE_NETWORK_STATE`,
 * or `FOREGROUND_SERVICE` permissions.
 */
interface MmsSmsManagerGateway {
    fun getCarrierConfigValues(subscriptionId: Int): Bundle?

    fun sendMultimediaMessage(
        subscriptionId: Int,
        contentUri: Uri,
        locationUrl: String? = null,
        configOverrides: Bundle? = null,
        sentIntent: PendingIntent?,
    )

    fun downloadMultimediaMessage(
        subscriptionId: Int,
        locationUrl: String,
        contentUri: Uri,
        configOverrides: Bundle? = null,
        downloadedIntent: PendingIntent?,
    )
}

@Singleton
class AndroidMmsSmsManagerGateway
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : MmsSmsManagerGateway {
        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = resolveSmsManager(subscriptionId).carrierConfigValues

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            resolveSmsManager(subscriptionId).sendMultimediaMessage(
                context,
                contentUri,
                locationUrl,
                configOverrides,
                sentIntent,
            )
        }

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) {
            resolveSmsManager(subscriptionId).downloadMultimediaMessage(
                context,
                locationUrl,
                contentUri,
                configOverrides,
                downloadedIntent,
            )
        }

        @Suppress("DEPRECATION")
        private fun resolveSmsManager(subscriptionId: Int): SmsManager {
            val hasExplicitSub =
                subscriptionId != SubscriptionManager.INVALID_SUBSCRIPTION_ID &&
                    subscriptionId >= 0
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val systemSmsManager = context.getSystemService(SmsManager::class.java)
                if (systemSmsManager != null) {
                    return if (hasExplicitSub) {
                        systemSmsManager.createForSubscriptionId(subscriptionId)
                    } else {
                        systemSmsManager
                    }
                }
            }
            return if (hasExplicitSub) {
                SmsManager.getSmsManagerForSubscriptionId(subscriptionId)
            } else {
                SmsManager.getDefault()
            }
        }
    }
