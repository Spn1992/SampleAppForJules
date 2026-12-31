package com.mysmsapp.privatesms.core.telephony.custody

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.Telephony
import android.telephony.SubscriptionManager
import androidx.core.content.contentValuesOf
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.NormalizedMessageTimestamps
import com.mysmsapp.privatesms.core.telephony.putSmsTimestamps
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

data class SmsProviderRow(
    val recipient: String,
    val body: String,
    val subId: Int,
)

/**
 * Shared `Telephony.Sms` custody store used by both [OutboundSmsCustodyHandler] (immediate SMS)
 * and `ScheduledSmsRadioDispatcher` (scheduled SMS) so every outbound message persists an Outbox
 * row before radio dispatch, transitions to `MESSAGE_TYPE_SENT` or `MESSAGE_TYPE_FAILED` on
 * carrier outcome, and refreshes [BackgroundInboxSorter] to appear in All Messages.
 */
@Singleton
@Suppress("TooManyFunctions")
class TelephonySmsProviderStore
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val backgroundInboxSorter: BackgroundInboxSorter,
    ) {
        fun insertOutboxRow(
            recipient: String,
            body: String,
            subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            timestampEpochMs: Long = System.currentTimeMillis(),
            requestDeliveryReport: Boolean = false,
        ): Uri? =
            insertProviderSmsRow(
                targetUri = Telephony.Sms.Outbox.CONTENT_URI,
                messageType = Telephony.Sms.MESSAGE_TYPE_OUTBOX,
                recipient = recipient,
                body = body,
                subId = subId,
                timestampEpochMs = timestampEpochMs,
                requestDeliveryReport = requestDeliveryReport,
            )

        @JvmOverloads
        fun insertFailedRow(
            recipient: String,
            body: String,
            subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            timestampEpochMs: Long = System.currentTimeMillis(),
            errorCode: Int = 0,
        ): Uri? =
            insertProviderSmsRow(
                targetUri = TelephonyCustodyContract.SMS_FAILED_CONTENT_URI,
                messageType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                recipient = recipient,
                body = body,
                subId = subId,
                timestampEpochMs = timestampEpochMs,
                errorCode = errorCode,
            )

        @Suppress("LongParameterList")
        fun resetRowToOutbox(
            smsUri: Uri,
            subId: Int,
            timestampEpochMs: Long = System.currentTimeMillis(),
            requestDeliveryReport: Boolean = false,
            requireFailedType: Boolean = false,
            bodyOverride: String? = null,
        ): Int {
            val resetValues =
                ContentValues().apply {
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_OUTBOX)
                    put(Telephony.Sms.DATE, timestampEpochMs)
                    put(Telephony.Sms.DATE_SENT, 0L)
                    put(Telephony.Sms.ERROR_CODE, 0)
                    put(
                        Telephony.Sms.STATUS,
                        if (requestDeliveryReport) {
                            Telephony.Sms.STATUS_PENDING
                        } else {
                            Telephony.Sms.STATUS_NONE
                        },
                    )
                    put(Telephony.Sms.SUBSCRIPTION_ID, subId)
                    if (bodyOverride != null) {
                        put(Telephony.Sms.BODY, bodyOverride)
                    }
                }
            val selection = if (requireFailedType) "${Telephony.Sms.TYPE} = ?" else null
            val selectionArgs =
                if (requireFailedType) {
                    arrayOf(Telephony.Sms.MESSAGE_TYPE_FAILED.toString())
                } else {
                    null
                }
            return runCatching {
                context.contentResolver.update(smsUri, resetValues, selection, selectionArgs)
            }.getOrDefault(0)
        }

        fun markRowSent(
            smsUri: Uri,
            dateSentEpochMs: Long = System.currentTimeMillis(),
        ): Int =
            updateSmsRowType(
                smsUri = smsUri,
                messageType = Telephony.Sms.MESSAGE_TYPE_SENT,
                dateSentEpochMs = dateSentEpochMs,
                errorCode = 0,
            )

        @JvmOverloads
        fun markRowFailed(
            smsUri: Uri,
            errorCode: Int = 0,
        ): Int =
            updateSmsRowType(
                smsUri = smsUri,
                messageType = Telephony.Sms.MESSAGE_TYPE_FAILED,
                dateSentEpochMs = null,
                errorCode = errorCode,
            )

        fun readSmsErrorCode(smsUri: Uri): Int =
            runCatching {
                context.contentResolver
                    .query(
                        smsUri,
                        arrayOf(Telephony.Sms.ERROR_CODE),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use 0
                        val idx = cursor.getColumnIndex(Telephony.Sms.ERROR_CODE)
                        if (idx >= 0 && !cursor.isNull(idx)) cursor.getInt(idx) else 0
                    } ?: 0
            }.getOrDefault(0)

        fun markRowDeliveryStatus(
            smsUri: Uri,
            deliveryStatus: Int,
        ): Int {
            val values = contentValuesOf(Telephony.Sms.STATUS to deliveryStatus)
            return runCatching {
                context.contentResolver.update(smsUri, values, null, null)
            }.getOrDefault(0)
        }

        fun readSmsRowForRetry(smsUri: Uri): SmsProviderRow? {
            return runCatching {
                context.contentResolver
                    .query(
                        smsUri,
                        arrayOf(
                            Telephony.Sms.ADDRESS,
                            Telephony.Sms.BODY,
                            Telephony.Sms.SUBSCRIPTION_ID,
                            Telephony.Sms.TYPE,
                        ),
                        null,
                        null,
                        null,
                    )?.use { cursor ->
                        if (!cursor.moveToFirst()) return@use null
                        val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
                        val smsType = if (typeIdx >= 0 && !cursor.isNull(typeIdx)) cursor.getInt(typeIdx) else -1
                        if (smsType != Telephony.Sms.MESSAGE_TYPE_FAILED) return@use null
                        val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                        val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                        val subIdx = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                        SmsProviderRow(
                            recipient = if (addrIdx >= 0 && !cursor.isNull(addrIdx)) cursor.getString(addrIdx).orEmpty() else "",
                            body = if (bodyIdx >= 0 && !cursor.isNull(bodyIdx)) cursor.getString(bodyIdx).orEmpty() else "",
                            subId =
                                if (subIdx >= 0 &&
                                    !cursor.isNull(subIdx)
                                ) {
                                    cursor.getInt(subIdx)
                                } else {
                                    SubscriptionManager.INVALID_SUBSCRIPTION_ID
                                },
                        )
                    }
            }.getOrNull()
        }

        fun refreshInboxIfAuthorized() {
            backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
        }

        fun refreshSmsRowInPlaceIfAuthorized(smsUri: Uri) {
            val smsId = runCatching { ContentUris.parseId(smsUri) }.getOrDefault(-1L)
            if (smsId > 0L) {
                backgroundInboxSorter.refreshSmsRowInPlaceIfAuthorized(smsId)
            } else {
                refreshInboxIfAuthorized()
            }
        }

        private fun updateSmsRowType(
            smsUri: Uri,
            messageType: Int,
            dateSentEpochMs: Long?,
            errorCode: Int? = null,
        ): Int {
            val values =
                ContentValues().apply {
                    put(Telephony.Sms.TYPE, messageType)
                    if (dateSentEpochMs != null) {
                        put(Telephony.Sms.DATE_SENT, dateSentEpochMs)
                    }
                    if (errorCode != null) {
                        put(Telephony.Sms.ERROR_CODE, errorCode)
                    }
                }
            return runCatching {
                context.contentResolver.update(smsUri, values, null, null)
            }.getOrDefault(0)
        }

        @Suppress("LongParameterList")
        private fun insertProviderSmsRow(
            targetUri: Uri,
            messageType: Int,
            recipient: String,
            body: String,
            subId: Int,
            timestampEpochMs: Long,
            requestDeliveryReport: Boolean = false,
            errorCode: Int = 0,
        ): Uri? {
            val values =
                ContentValues().apply {
                    put(Telephony.Sms.ADDRESS, recipient)
                    put(Telephony.Sms.BODY, body)
                    putSmsTimestamps(
                        NormalizedMessageTimestamps(
                            date = EpochMillis(timestampEpochMs),
                            dateSent =
                                if (messageType == Telephony.Sms.MESSAGE_TYPE_SENT) {
                                    EpochMillis(timestampEpochMs)
                                } else {
                                    EpochMillis.ZERO
                                },
                        ),
                    )
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                    put(Telephony.Sms.TYPE, messageType)
                    put(Telephony.Sms.ERROR_CODE, errorCode)
                    put(
                        Telephony.Sms.STATUS,
                        if (messageType == Telephony.Sms.MESSAGE_TYPE_OUTBOX && requestDeliveryReport) {
                            Telephony.Sms.STATUS_PENDING
                        } else {
                            Telephony.Sms.STATUS_NONE
                        },
                    )
                    put(Telephony.Sms.SUBSCRIPTION_ID, subId)
                    runCatching { Telephony.Threads.getOrCreateThreadId(context, recipient) }
                        .getOrNull()
                        ?.takeIf { it > 0L }
                        ?.let { put(Telephony.Sms.THREAD_ID, it) }
                }
            return runCatching { context.contentResolver.insert(targetUri, values) }.getOrNull()
        }
    }
