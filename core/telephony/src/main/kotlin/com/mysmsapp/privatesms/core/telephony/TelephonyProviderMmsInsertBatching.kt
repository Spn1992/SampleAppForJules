package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProviderOperation
import android.content.ContentProviderResult
import android.content.ContentResolver
import android.content.ContentValues
import android.content.OperationApplicationException
import android.net.Uri
import android.os.RemoteException
import android.provider.Telephony
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import java.io.IOException
import java.io.OutputStream
import java.util.Locale

internal class AndroidMmsInsertSessionState {
    var selfNumbersLoaded: Boolean = false
    var cachedSelfNumbers: Set<String> = emptySet()
    val threadIdCache: HashMap<Set<String>, Long> = HashMap()
    var applyBatchSupported: Boolean = true

    fun clear() {
        selfNumbersLoaded = false
        cachedSelfNumbers = emptySet()
        threadIdCache.clear()
    }
}

private data class MmsChildrenBatchRequest(
    val newPduId: Long,
    val addrUri: Uri,
    val addrValuesList: List<ContentValues>,
    val partContainerUri: Uri,
    val partValuesList: List<ContentValues>,
) {
    val totalChildOps: Int
        get() = addrValuesList.size + partValuesList.size
}

@Suppress("TooGenericExceptionCaught")
internal fun executeMmsBatchInsert(
    items: List<MmsBatchInsertItem>,
    openSession: () -> MmsInsertSession,
): List<InsertedProviderMessage> {
    if (items.isEmpty()) return emptyList()
    val inserted = ArrayList<InsertedProviderMessage>(items.size)
    val insertedByIndex = LinkedHashMap<Int, InsertedProviderMessage>(items.size)
    openSession().use { session ->
        for (index in items.indices) {
            val result =
                insertBatchItemOrThrowPartial(
                    session = session,
                    item = items[index],
                    index = index,
                    insertedByIndex = insertedByIndex,
                )
            inserted += result
            insertedByIndex[index] = result
        }
    }
    return inserted
}

@Suppress("TooGenericExceptionCaught")
private fun insertBatchItemOrThrowPartial(
    session: MmsInsertSession,
    item: MmsBatchInsertItem,
    index: Int,
    insertedByIndex: Map<Int, InsertedProviderMessage>,
): InsertedProviderMessage =
    try {
        session.insertMms(item.envelope, item.writeBinaryPart)
    } catch (t: Throwable) {
        if (insertedByIndex.isNotEmpty()) {
            throw PartialMmsBatchInsertException(insertedByIndex, index, t)
        }
        throw t
    }

internal fun resolveSelfNumbersForSession(
    activeSimProvider: ActiveSimProvider,
    sessionState: AndroidMmsInsertSessionState?,
): Set<String> {
    if (sessionState != null && sessionState.selfNumbersLoaded) {
        return sessionState.cachedSelfNumbers
    }
    val selfNumbers =
        if (activeSimProvider.hasReadPhoneStatePermission()) {
            activeSimProvider.getActiveSimPhoneNumbers()
        } else {
            emptySet()
        }
    if (sessionState != null) {
        sessionState.cachedSelfNumbers = selfNumbers
        sessionState.selfNumbersLoaded = true
    }
    return selfNumbers
}

internal fun resolveMmsThreadParticipants(
    addresses: List<MmsAddressEntry>,
    selfNumbers: Set<String>,
): Set<String> {
    val rawParticipants =
        addresses
            .sortedBy { it.seqOrder }
            .mapNotNull { entry ->
                entry.address
                    .trim()
                    .takeIf {
                        it.isNotEmpty() && !it.equals(INSERT_ADDRESS_TOKEN_SENTINEL, ignoreCase = true)
                    }
            }
    return ActiveSimProvider
        .filterOutSelfNumbers(rawParticipants, selfNumbers)
        .ifEmpty { rawParticipants.distinct() }
        .toSet()
}

internal fun resolveMmsThreadIdForSession(
    participants: Set<String>,
    fallbackThreadId: Long,
    sessionState: AndroidMmsInsertSessionState?,
    tryResolveThreadId: (Set<String>) -> Long?,
): Long {
    if (participants.isEmpty()) return fallbackThreadId
    if (sessionState == null) {
        return tryResolveThreadId(participants) ?: fallbackThreadId
    }
    val cacheKey =
        participants.mapTo(HashSet(participants.size)) { address ->
            ActiveSimProvider.normalizePhoneKey(address).ifEmpty { address.trim().lowercase(Locale.ROOT) }
        }
    sessionState.threadIdCache[cacheKey]?.let { return it }
    val resolved = tryResolveThreadId(participants) ?: return fallbackThreadId
    sessionState.threadIdCache[cacheKey] = resolved
    return resolved
}

internal fun insertMmsChildrenAndStreamParts(
    resolver: ContentResolver,
    newPduId: Long,
    envelope: MmsEnvelope,
    writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
    sessionState: AndroidMmsInsertSessionState?,
) {
    val sortedAddresses = envelope.addresses.sortedBy { it.seqOrder }
    val sortedParts = envelope.parts.sortedBy { it.seqOrder }
    val request =
        MmsChildrenBatchRequest(
            newPduId = newPduId,
            addrUri = MmsUris.addrUriForMessage(newPduId),
            addrValuesList = sortedAddresses.map { addr -> buildMmsAddrContentValues(newPduId, addr) },
            partContainerUri = MmsUris.partUriForMessage(newPduId),
            partValuesList = sortedParts.map { part -> buildMmsPartContentValues(newPduId, part) },
        )

    val batchResults = tryApplyMmsChildrenInsertBatch(resolver, request, sessionState)
    for (addrIndex in request.addrValuesList.indices) {
        if (batchResults?.getOrNull(addrIndex)?.uri == null) {
            resolver.insert(request.addrUri, request.addrValuesList[addrIndex])
                ?: throw IOException("Failed to insert MMS addr row for PDU $newPduId")
        }
    }
    val insertedPartUris = ensureMmsPartRowsInserted(resolver, request, batchResults)
    streamMmsBinaryParts(resolver, sortedParts, insertedPartUris, writeBinaryPart)
}

private fun ensureMmsPartRowsInserted(
    resolver: ContentResolver,
    request: MmsChildrenBatchRequest,
    batchResults: Array<ContentProviderResult>?,
): Array<Uri> {
    val partOffset = request.addrValuesList.size
    return Array(request.partValuesList.size) { partIndex ->
        batchResults?.getOrNull(partOffset + partIndex)?.uri
            ?: resolver.insert(request.partContainerUri, request.partValuesList[partIndex])
            ?: throw IOException("Failed to insert MMS part row for PDU ${request.newPduId}")
    }
}

private fun streamMmsBinaryParts(
    resolver: ContentResolver,
    sortedParts: List<MmsPartEntry>,
    insertedPartUris: Array<Uri>,
    writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
) {
    for (partIndex in sortedParts.indices) {
        val part = sortedParts[partIndex]
        if (!part.isBinaryMediaPart) continue
        val insertedPartUri = insertedPartUris[partIndex]
        val out =
            resolver.openOutputStream(insertedPartUri)
                ?: throw IOException("Failed to open OutputStream for MMS part $insertedPartUri")
        out.use { stream ->
            writeBinaryPart(part, stream)
        }
    }
}

private fun tryApplyMmsChildrenInsertBatch(
    resolver: ContentResolver,
    request: MmsChildrenBatchRequest,
    sessionState: AndroidMmsInsertSessionState?,
): Array<ContentProviderResult>? {
    val allowBatch = sessionState?.applyBatchSupported ?: true
    if (!allowBatch || request.totalChildOps <= 1) return null
    val authority = Telephony.Mms.CONTENT_URI.authority ?: return null
    val ops = ArrayList<ContentProviderOperation>(request.totalChildOps)
    for (addrValues in request.addrValuesList) {
        ops.add(
            ContentProviderOperation
                .newInsert(request.addrUri)
                .withValues(addrValues)
                .build(),
        )
    }
    for (partValues in request.partValuesList) {
        ops.add(
            ContentProviderOperation
                .newInsert(request.partContainerUri)
                .withValues(partValues)
                .build(),
        )
    }
    return try {
        resolver.applyBatch(authority, ops)
    } catch (_: UnsupportedOperationException) {
        sessionState?.applyBatchSupported = false
        null
    } catch (_: OperationApplicationException) {
        null
    } catch (_: RemoteException) {
        null
    }
}

private const val INSERT_ADDRESS_TOKEN_SENTINEL = "insert-address-token"
