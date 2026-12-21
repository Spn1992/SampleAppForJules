package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.database.Cursor
import android.net.Uri
import android.provider.Telephony

/**
 * Shared chunked `content://mms/addr` resolver with automatic per-message
 * `content://mms/<id>/addr` fallback when a custom provider returns null, omits required columns,
 * or throws a [RuntimeException] / [SecurityException].
 */
internal object MmsThreadAddressBatchResolver {
    const val MMS_ADDR_BATCH_CHUNK_SIZE: Int = 200

    private val MMS_ALL_ADDR_URI: Uri =
        Telephony.Mms.CONTENT_URI
            .buildUpon()
            .appendPath("addr")
            .build()

    private val MMS_BATCH_ADDR_PROJECTION: Array<String> =
        arrayOf(
            Telephony.Mms.Addr.MSG_ID,
            Telephony.Mms.Addr.ADDRESS,
        )

    private val MMS_SINGLE_ADDR_PROJECTION: Array<String> =
        arrayOf(Telephony.Mms.Addr.ADDRESS)

    fun resolveMmsAddressesBatch(
        contentResolver: ContentResolver,
        mmsIds: List<Long>,
        chunkSize: Int = MMS_ADDR_BATCH_CHUNK_SIZE,
    ): Map<Long, List<String>> {
        val distinctIds = mmsIds.distinct()
        if (distinctIds.isEmpty()) return emptyMap()

        val resolved = HashMap<Long, MutableList<String>>(distinctIds.size)
        var collectionSupported = true

        for (chunk in distinctIds.chunked(chunkSize.coerceIn(1, 500))) {
            if (collectionSupported && tryQueryAddrBatchChunk(contentResolver, chunk, resolved)) {
                continue
            }
            collectionSupported = false
            for (mmsId in chunk) {
                resolved[mmsId] = querySingleMmsAddresses(contentResolver, mmsId)
            }
        }
        return resolved
    }

    @Suppress("TooGenericExceptionCaught")
    private fun tryQueryAddrBatchChunk(
        contentResolver: ContentResolver,
        chunk: List<Long>,
        resolved: MutableMap<Long, MutableList<String>>,
    ): Boolean {
        val idSet = chunk.toHashSet()
        val placeholders = chunk.joinToString(",") { "?" }
        val selection = "${Telephony.Mms.Addr.MSG_ID} IN ($placeholders)"
        val selectionArgs = chunk.map { it.toString() }.toTypedArray()

        return try {
            contentResolver
                .query(
                    MMS_ALL_ADDR_URI,
                    MMS_BATCH_ADDR_PROJECTION,
                    selection,
                    selectionArgs,
                    null,
                )?.use { cursor ->
                    readBatchAddrCursor(cursor, idSet, resolved)
                } ?: false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun readBatchAddrCursor(
        cursor: Cursor,
        idSet: Set<Long>,
        resolved: MutableMap<Long, MutableList<String>>,
    ): Boolean {
        val msgIdCol = cursor.getColumnIndex(Telephony.Mms.Addr.MSG_ID)
        val addressCol = cursor.getColumnIndex(Telephony.Mms.Addr.ADDRESS)
        if (msgIdCol < 0 || addressCol < 0) return false

        while (cursor.moveToNext()) {
            if (cursor.isNull(msgIdCol) || cursor.isNull(addressCol)) continue
            val msgId = cursor.getLong(msgIdCol)
            if (msgId !in idSet) continue
            val address = cursor.getString(addressCol).orEmpty()
            resolved.getOrPut(msgId) { ArrayList() }.add(address)
        }
        return true
    }

    @Suppress("TooGenericExceptionCaught")
    private fun querySingleMmsAddresses(
        contentResolver: ContentResolver,
        mmsId: Long,
    ): MutableList<String> {
        val addrUri =
            Telephony.Mms.CONTENT_URI
                .buildUpon()
                .appendPath(mmsId.toString())
                .appendPath("addr")
                .build()
        val cursor =
            try {
                try {
                    contentResolver.query(addrUri, MMS_SINGLE_ADDR_PROJECTION, null, null, null)
                } catch (_: IllegalArgumentException) {
                    contentResolver.query(addrUri, null, null, null, null)
                }
            } catch (_: RuntimeException) {
                null
            } ?: return ArrayList()

        val rawAddresses = ArrayList<String>()
        cursor.use { c ->
            val addressCol = c.getColumnIndex(Telephony.Mms.Addr.ADDRESS)
            if (addressCol < 0) return rawAddresses
            while (c.moveToNext()) {
                if (!c.isNull(addressCol)) {
                    rawAddresses.add(c.getString(addressCol).orEmpty())
                }
            }
        }
        return rawAddresses
    }
}
