package com.mysmsapp.privatesms.core.telephony.custody

import android.content.Context
import android.net.Uri
import android.provider.Telephony

internal data class MmsNotificationIndRowMetadata(
    val pduMessageType: Int,
    val status: Int?,
    val expirySeconds: Long?,
)

internal fun readMmsNotificationIndRowMetadata(
    context: Context?,
    mmsUri: Uri,
): MmsNotificationIndRowMetadata? {
    val appContext = context ?: return null
    return runCatchingNonCancellation {
        appContext.contentResolver
            .query(
                mmsUri,
                arrayOf(
                    Telephony.Mms.MESSAGE_TYPE,
                    Telephony.Mms.STATUS,
                    Telephony.Mms.EXPIRY,
                ),
                null,
                null,
                null,
            )?.use { cursor ->
                if (!cursor.moveToFirst()) return@use null
                val typeIdx = cursor.getColumnIndex(Telephony.Mms.MESSAGE_TYPE)
                if (typeIdx < 0 || cursor.isNull(typeIdx)) return@use null
                val messageType = cursor.getInt(typeIdx)
                val statusIdx = cursor.getColumnIndex(Telephony.Mms.STATUS)
                val status = if (statusIdx >= 0 && !cursor.isNull(statusIdx)) cursor.getInt(statusIdx) else null
                val expiryIdx = cursor.getColumnIndex(Telephony.Mms.EXPIRY)
                val expiry = if (expiryIdx >= 0 && !cursor.isNull(expiryIdx)) cursor.getLong(expiryIdx) else null
                MmsNotificationIndRowMetadata(
                    pduMessageType = messageType,
                    status = status,
                    expirySeconds = expiry,
                )
            }
    }.getOrNull()
}
