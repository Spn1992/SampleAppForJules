package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import java.util.Locale

internal fun SidecarBlobReference.storageId(): String =
    SidecarBlobCipher.blobStorageId(
        sha256Hex = sha256Hex,
        originBackupId = originBackupId,
        keyBase64 = keyBase64,
    )

@Suppress("TooGenericExceptionCaught")
internal fun SidecarBlobReference.storageIdOrNull(): String? =
    try {
        storageId()
    } catch (_: Exception) {
        null
    }

/**
 * Builds the complete set of blob storage IDs (both key-bound `<sha256>-<keyTag>` and legacy
 * `<sha256>` stems) referenced by [referencedBlobTable] for mark-and-sweep GC retention.
 */
internal fun buildReferencedBlobStorageIds(referencedBlobTable: Map<String, SidecarBlobReference>): Set<String> {
    if (referencedBlobTable.isEmpty()) return emptySet()
    val ids = LinkedHashSet<String>(referencedBlobTable.size * 2)
    for ((sha, ref) in referencedBlobTable) {
        val normalizedSha = sha.trim().lowercase(Locale.ROOT)
        if (normalizedSha.isNotEmpty()) {
            ids.add(normalizedSha)
        }
        ref.storageIdOrNull()?.let { ids.add(it) }
    }
    return ids
}
