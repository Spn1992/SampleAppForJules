package com.mysmsapp.privatesms.core.telephony

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.provider.BaseColumns
import android.provider.Telephony

/**
 * Normalized received/created (`date`) and carrier-sent (`dateSent`) timestamps for an SMS or MMS.
 */
data class NormalizedMessageTimestamps(
    val date: EpochMillis,
    val dateSent: EpochMillis = EpochMillis.ZERO,
)

/**
 * Reads and normalizes `Telephony.Mms.DATE` from a `content://mms` [Cursor].
 * Returns [EpochMillis.ZERO] when the column is absent or `NULL`.
 */
fun Cursor.readMmsDate(columnName: String = Telephony.Mms.DATE): EpochMillis = EpochMillis.fromMmsProvider(readLongOrZero(columnName))

/**
 * Reads and normalizes `Telephony.Mms.DATE_SENT` from a `content://mms` [Cursor].
 * Preserves [EpochMillis.ZERO] (`0L`) when `DATE_SENT` is `0L`, `NULL`, or absent.
 */
fun Cursor.readMmsDateSent(columnName: String = Telephony.Mms.DATE_SENT): EpochMillis =
    EpochMillis.fromMmsProvider(readLongOrZero(columnName))

/**
 * Reads both `Telephony.Mms.DATE` and `Telephony.Mms.DATE_SENT` as normalized [EpochMillis].
 */
fun Cursor.readMmsTimestamps(): NormalizedMessageTimestamps =
    NormalizedMessageTimestamps(
        date = readMmsDate(),
        dateSent = readMmsDateSent(),
    )

/**
 * Reads `Telephony.Sms.DATE` from a `content://sms` [Cursor] as [EpochMillis] without scaling.
 */
fun Cursor.readSmsDate(columnName: String = Telephony.Sms.DATE): EpochMillis = EpochMillis.fromSmsProvider(readLongOrZero(columnName))

/**
 * Reads `Telephony.Sms.DATE_SENT` from a `content://sms` [Cursor] as [EpochMillis] without scaling.
 */
fun Cursor.readSmsDateSent(columnName: String = Telephony.Sms.DATE_SENT): EpochMillis =
    EpochMillis.fromSmsProvider(readLongOrZero(columnName))

/**
 * Reads both `Telephony.Sms.DATE` and `Telephony.Sms.DATE_SENT` as [EpochMillis].
 */
fun Cursor.readSmsTimestamps(): NormalizedMessageTimestamps =
    NormalizedMessageTimestamps(
        date = readSmsDate(),
        dateSent = readSmsDateSent(),
    )

/**
 * Writes [date] into [Telephony.Mms.DATE] divided by `1000L` (whole epoch seconds) so values
 * persisted to `content://mms` match AOSP `MmsProvider.java:L479`.
 */
fun ContentValues.putMmsDate(date: EpochMillis) {
    put(Telephony.Mms.DATE, date.toMmsProviderSeconds())
}

/**
 * Writes [dateSent] into [Telephony.Mms.DATE_SENT] divided by `1000L` (whole epoch seconds).
 * `EpochMillis.ZERO` writes `0L`.
 */
fun ContentValues.putMmsDateSent(dateSent: EpochMillis) {
    put(Telephony.Mms.DATE_SENT, dateSent.toMmsProviderSeconds())
}

/**
 * Writes both [Telephony.Mms.DATE] and [Telephony.Mms.DATE_SENT] in epoch seconds for `content://mms`.
 */
fun ContentValues.putMmsTimestamps(timestamps: NormalizedMessageTimestamps) {
    putMmsDate(timestamps.date)
    putMmsDateSent(timestamps.dateSent)
}

/**
 * Writes both [Telephony.Sms.DATE] and [Telephony.Sms.DATE_SENT] in milliseconds for `content://sms`.
 */
fun ContentValues.putSmsTimestamps(timestamps: NormalizedMessageTimestamps) {
    put(Telephony.Sms.DATE, timestamps.date.value)
    put(Telephony.Sms.DATE_SENT, timestamps.dateSent.value)
}

private fun Cursor.readLongOrZero(columnName: String): Long {
    val index = getColumnIndex(columnName)
    if (index < 0 || isNull(index)) {
        return 0L
    }
    return getLong(index)
}

/**
 * Gateway for reading and writing normalized MMS timestamps against Android's `content://mms`
 * [Telephony.Mms.CONTENT_URI] provider.
 */
object MmsTimestampStore {
    private val TIMESTAMP_PROJECTION =
        arrayOf(
            BaseColumns._ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
        )

    /**
     * Queries a single MMS row by [mmsId] from `content://mms/<id>` and normalizes its timestamps.
     */
    fun readTimestamps(
        contentResolver: ContentResolver,
        mmsId: Long,
        baseUri: Uri = Telephony.Mms.CONTENT_URI,
    ): NormalizedMessageTimestamps? {
        val rowUri = ContentUris.withAppendedId(baseUri, mmsId)
        return contentResolver.query(rowUri, TIMESTAMP_PROJECTION, null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) {
                cursor.readMmsTimestamps()
            } else {
                null
            }
        }
    }

    /**
     * Builds [ContentValues] suitable for inserting or updating an MMS row in `content://mms`,
     * converting [EpochMillis] back to whole seconds (`value / 1000L`).
     */
    fun buildMmsContentValues(
        date: EpochMillis,
        dateSent: EpochMillis = EpochMillis.ZERO,
        messageBox: Int = Telephony.Mms.MESSAGE_BOX_INBOX,
        threadId: Long? = null,
        messageId: String? = null,
        transactionId: String? = null,
    ): ContentValues =
        ContentValues().apply {
            putMmsDate(date)
            putMmsDateSent(dateSent)
            put(Telephony.Mms.MESSAGE_BOX, messageBox)
            if (threadId != null) {
                put(Telephony.Mms.THREAD_ID, threadId)
            }
            if (messageId != null) {
                put(Telephony.Mms.MESSAGE_ID, messageId)
            }
            if (transactionId != null) {
                put(Telephony.Mms.TRANSACTION_ID, transactionId)
            }
        }
}
