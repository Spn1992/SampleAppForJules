package com.mysmsapp.privatesms.core.telephony

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteException
import android.provider.Telephony
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

/**
 * Encapsulates `Telephony.Sms.MESSAGE_TYPE_DRAFT` persistence for
 * [AndroidTelephonyThreadRepository], guarded by [TelephonyAccessGuard].
 */
internal class TelephonyDraftStore(
    private val context: Context,
    private val accessGuard: TelephonyAccessGuard,
    private val ioDispatcher: CoroutineDispatcher,
    private val normalizeAddress: (String) -> String,
) {
    suspend fun loadDraftForThread(
        threadId: Long,
        fallbackAddress: String?,
    ): String? =
        withContext(ioDispatcher) {
            if (!accessGuard.canReadHistoricalTelephony()) {
                return@withContext null
            }
            val normalizedFallback = fallbackAddress?.trim().orEmpty()
            if (threadId <= 0L && normalizedFallback.isEmpty()) {
                return@withContext null
            }

            val (selection, selectionArgs) = buildDraftSelection(threadId, normalizedFallback)
            runCatching {
                context.contentResolver
                    .query(
                        Telephony.Sms.CONTENT_URI,
                        arrayOf(
                            Telephony.Sms.THREAD_ID,
                            Telephony.Sms.ADDRESS,
                            Telephony.Sms.BODY,
                            Telephony.Sms.TYPE,
                        ),
                        selection,
                        selectionArgs,
                        "${Telephony.Sms.DATE} DESC",
                    )?.use { cursor ->
                        extractMatchingDraftBody(cursor, threadId, normalizedFallback)
                    }
            }.getOrNull()
        }

    suspend fun saveDraft(
        threadId: Long,
        address: String,
        body: String,
    ): Boolean =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody()) {
                return@withContext false
            }
            val normalizedAddress = address.trim()
            if (threadId <= 0L && normalizedAddress.isEmpty()) {
                return@withContext false
            }
            if (body.isBlank()) {
                clearDraftInternal(threadId = threadId, normalizedFallback = normalizedAddress)
                return@withContext true
            }

            clearDraftInternal(threadId = threadId, normalizedFallback = normalizedAddress)
            val effectiveThreadId = resolveEffectiveThreadId(threadId, normalizedAddress)
            val values =
                ContentValues().apply {
                    if (effectiveThreadId > 0L) {
                        put(Telephony.Sms.THREAD_ID, effectiveThreadId)
                    }
                    if (normalizedAddress.isNotEmpty()) {
                        put(Telephony.Sms.ADDRESS, normalizedAddress)
                    }
                    put(Telephony.Sms.BODY, body)
                    put(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_DRAFT)
                    put(Telephony.Sms.DATE, System.currentTimeMillis())
                    put(Telephony.Sms.READ, 1)
                    put(Telephony.Sms.SEEN, 1)
                }
            runCatching {
                context.contentResolver.insert(Telephony.Sms.Draft.CONTENT_URI, values)
                    ?: context.contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
            }.getOrNull() != null
        }

    suspend fun clearDraft(
        threadId: Long,
        fallbackAddress: String?,
    ): Int =
        withContext(ioDispatcher) {
            if (!accessGuard.canAcceptInboundCustody()) {
                return@withContext 0
            }
            clearDraftInternal(
                threadId = threadId,
                normalizedFallback = fallbackAddress?.trim().orEmpty(),
            )
        }

    suspend fun clearDrafts(targets: List<ThreadDraftTarget>): Int =
        withContext(ioDispatcher) {
            if (targets.isEmpty() || !accessGuard.canAcceptInboundCustody()) {
                return@withContext 0
            }
            val positiveThreadIds = LinkedHashSet<Long>()
            val fallbackAddresses = LinkedHashSet<String>()
            for (target in targets) {
                if (target.threadId > 0L) {
                    positiveThreadIds += target.threadId
                } else {
                    val normalizedFallback = target.fallbackAddress?.trim().orEmpty()
                    if (normalizedFallback.isNotEmpty()) {
                        fallbackAddresses += normalizedFallback
                    }
                }
            }
            if (positiveThreadIds.isEmpty() && fallbackAddresses.isEmpty()) {
                return@withContext 0
            }
            var totalDeleted = 0
            for (chunk in positiveThreadIds.chunked(AndroidTelephonyThreadRepository.BULK_PROVIDER_IN_CHUNK_SIZE)) {
                totalDeleted +=
                    deleteDraftChunk(
                        column = Telephony.Sms.THREAD_ID,
                        values = chunk.map(Long::toString),
                        onFallback = {
                            chunk.sumOf { threadId ->
                                clearDraftInternal(threadId = threadId, normalizedFallback = "")
                            }
                        },
                    )
            }
            for (chunk in fallbackAddresses.chunked(AndroidTelephonyThreadRepository.BULK_PROVIDER_IN_CHUNK_SIZE)) {
                totalDeleted +=
                    deleteDraftChunk(
                        column = Telephony.Sms.ADDRESS,
                        values = chunk,
                        onFallback = {
                            chunk.sumOf { address ->
                                clearDraftInternal(threadId = -1L, normalizedFallback = address)
                            }
                        },
                    )
            }
            totalDeleted
        }

    private fun deleteDraftChunk(
        column: String,
        values: List<String>,
        onFallback: () -> Int,
    ): Int {
        val placeholders = List(values.size) { "?" }.joinToString(",")
        val selection = "$column IN ($placeholders) AND ${Telephony.Sms.TYPE} = ?"
        val draftType = Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        val args =
            Array(values.size + 1) { idx ->
                if (idx < values.size) values[idx] else draftType
            }
        return runCatching {
            try {
                context.contentResolver.delete(Telephony.Sms.CONTENT_URI, selection, args)
            } catch (_: IllegalArgumentException) {
                onFallback()
            } catch (_: SQLiteException) {
                onFallback()
            }
        }.getOrDefault(0)
    }

    private fun resolveEffectiveThreadId(
        threadId: Long,
        normalizedAddress: String,
    ): Long {
        if (threadId > 0L) return threadId
        return runCatching {
            Telephony.Threads.getOrCreateThreadId(context, normalizedAddress)
        }.getOrNull()?.takeIf { it > 0L } ?: 0L
    }

    private fun clearDraftInternal(
        threadId: Long,
        normalizedFallback: String,
    ): Int {
        if (threadId <= 0L && normalizedFallback.isEmpty()) return 0
        val (selection, selectionArgs) = buildDraftSelection(threadId, normalizedFallback)
        return runCatching {
            context.contentResolver.delete(
                Telephony.Sms.CONTENT_URI,
                selection,
                selectionArgs,
            )
        }.getOrDefault(0)
    }

    private fun buildDraftSelection(
        threadId: Long,
        normalizedFallback: String,
    ): Pair<String, Array<String>> {
        val draftType = Telephony.Sms.MESSAGE_TYPE_DRAFT.toString()
        return if (threadId > 0L) {
            "${Telephony.Sms.THREAD_ID} = ? AND ${Telephony.Sms.TYPE} = ?" to
                arrayOf(
                    threadId.toString(),
                    draftType,
                )
        } else {
            "${Telephony.Sms.ADDRESS} = ? AND ${Telephony.Sms.TYPE} = ?" to
                arrayOf(
                    normalizedFallback,
                    draftType,
                )
        }
    }

    private fun extractMatchingDraftBody(
        cursor: Cursor,
        threadId: Long,
        normalizedFallback: String,
    ): String? {
        val threadIdx = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
        val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
        val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
        val typeIdx = cursor.getColumnIndex(Telephony.Sms.TYPE)
        while (cursor.moveToNext()) {
            if (cursor.getIntOrDefault(typeIdx, -1) != Telephony.Sms.MESSAGE_TYPE_DRAFT) continue
            val rowThreadId = cursor.getLongOrDefault(threadIdx, 0L)
            val rowAddress = cursor.getStringOrEmpty(addrIdx).trim()
            if (!matchesDraftTarget(rowThreadId, rowAddress, threadId, normalizedFallback)) continue
            val body = cursor.getStringOrEmpty(bodyIdx)
            if (body.isNotBlank()) return body
        }
        return null
    }

    private fun matchesDraftTarget(
        rowThreadId: Long,
        rowAddress: String,
        targetThreadId: Long,
        normalizedFallback: String,
    ): Boolean {
        if (targetThreadId > 0L) return rowThreadId == targetThreadId
        return rowAddress.equals(normalizedFallback, ignoreCase = true) ||
            (
                normalizedFallback.isNotEmpty() &&
                    normalizeAddress(rowAddress) == normalizeAddress(normalizedFallback)
            )
    }
}
