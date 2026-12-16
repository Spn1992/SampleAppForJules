package com.mysmsapp.privatesms.core.telephony.mms.transport

import android.app.PendingIntent
import android.content.Context
import android.net.Uri
import android.os.Bundle
import com.mysmsapp.privatesms.core.telephony.SmsManagerResolver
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
        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? =
            SmsManagerResolver
                .resolve(
                    context = context,
                    subId = subscriptionId,
                    policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
                ).carrierConfigValues

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) {
            SmsManagerResolver
                .resolve(
                    context = context,
                    subId = subscriptionId,
                    policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
                ).sendMultimediaMessage(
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
            SmsManagerResolver
                .resolve(
                    context = context,
                    subId = subscriptionId,
                    policy = SmsManagerResolver.SubscriptionPolicy.VALIDATED_EXPLICIT,
                ).downloadMultimediaMessage(
                    context,
                    locationUrl,
                    contentUri,
                    configOverrides,
                    downloadedIntent,
                )
        }
    }
