package com.mysmsapp.privatesms.core.telephony

import android.content.ContentUris
import android.net.Uri
import android.os.Build
import android.provider.Telephony

/**
 * `minSdk 26`–compatible URI builders for `Telephony.Mms` child tables (`addr` and `part`).
 *
 * `Telephony.Mms.Part.CONTENT_URI` was only exposed in API 29 and
 * `Telephony.Mms.Addr.getAddrUriForMessage` / `Telephony.Mms.Part.getPartUriForMessage` in API 30,
 * even though AOSP `MmsProvider` has served `content://mms/<id>/addr`, `content://mms/<id>/part`,
 * and `content://mms/part/<partId>` since API 19.
 */
object MmsUris {
    private const val PATH_ADDR = "addr"
    private const val PATH_PART = "part"

    /**
     * Returns `content://mms/<mmsId>/addr` across API 26+.
     */
    fun addrUriForMessage(mmsId: Long): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Telephony.Mms.Addr.getAddrUriForMessage(mmsId.toString())
        } else {
            Telephony.Mms.CONTENT_URI
                .buildUpon()
                .appendPath(mmsId.toString())
                .appendPath(PATH_ADDR)
                .build()
        }

    /**
     * Returns `content://mms/<mmsId>/part` across API 26+.
     */
    fun partUriForMessage(mmsId: Long): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Telephony.Mms.Part.getPartUriForMessage(mmsId.toString())
        } else {
            Telephony.Mms.CONTENT_URI
                .buildUpon()
                .appendPath(mmsId.toString())
                .appendPath(PATH_PART)
                .build()
        }

    /**
     * Returns `content://mms/addr` for batched per-page sender lookups across API 26+.
     */
    fun allAddrUri(): Uri =
        Telephony.Mms.CONTENT_URI
            .buildUpon()
            .appendPath(PATH_ADDR)
            .build()

    /**
     * Returns `content://mms/part` for batched per-page part lookups across API 26+.
     */
    fun allPartUri(): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            Telephony.Mms.Part.CONTENT_URI
        } else {
            Telephony.Mms.CONTENT_URI
                .buildUpon()
                .appendPath(PATH_PART)
                .build()
        }

    /**
     * Returns `content://mms/part/<partId>` across API 26+.
     */
    fun singlePartUri(partId: Long): Uri =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContentUris.withAppendedId(Telephony.Mms.Part.CONTENT_URI, partId)
        } else {
            Telephony.Mms.CONTENT_URI
                .buildUpon()
                .appendPath(PATH_PART)
                .appendPath(partId.toString())
                .build()
        }

    /**
     * Returns `content://mms-sms/conversations?simple=true` for thread `recipient_ids` lookup across API 26+.
     */
    fun simpleConversationsUri(): Uri =
        Telephony.Threads.CONTENT_URI
            .buildUpon()
            .appendQueryParameter("simple", "true")
            .build()

    /**
     * Returns `content://mms-sms/canonical-addresses` for resolving thread `recipient_ids` across API 26+.
     */
    fun canonicalAddressesUri(): Uri =
        Telephony.MmsSms.CONTENT_URI
            .buildUpon()
            .appendPath("canonical-addresses")
            .build()
}
