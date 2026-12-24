package com.mysmsapp.privatesms.core.telephony

import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyCustodyContract

/**
 * Single source of truth for mapping `Telephony.Mms` (`MESSAGE_TYPE`, `STATUS`) columns
 * into [MmsDownloadState] across both inbox sorting and conversation hydration.
 */
object MmsDownloadStateResolver {
    fun resolve(
        messageType: Int,
        status: Int,
    ): MmsDownloadState =
        when {
            status == TelephonyCustodyContract.MMS_STATUS_TRANSIENT_FAILURE ||
                status == TelephonyCustodyContract.MMS_STATUS_PERMANENT_FAILURE ->
                MmsDownloadState.RETRYABLE_FAILURE
            messageType == TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND &&
                status == TelephonyCustodyContract.MMS_STATUS_DOWNLOADING ->
                MmsDownloadState.DOWNLOADING
            messageType == TelephonyCustodyContract.MMS_MESSAGE_TYPE_NOTIFICATION_IND ->
                MmsDownloadState.RETRYABLE_FAILURE
            else -> MmsDownloadState.DOWNLOADED
        }
}
