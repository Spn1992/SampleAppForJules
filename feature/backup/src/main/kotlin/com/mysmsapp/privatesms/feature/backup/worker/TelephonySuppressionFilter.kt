package com.mysmsapp.privatesms.feature.backup.worker

import android.content.ContentResolver
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.feature.backup.MmsThreadAddressBatchResolver
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Point-in-time snapshot of suppressed TelephonyProvider IDs (Vault / Recycle Bin tombstones)
 * and vaulted thread IDs / normalized sender addresses (including pre-registered Private Vault
 * contacts) used to prevent hidden messages or senders from leaking out of raw Telephony queries
 * during plaintext export, count estimation, and conversation-picker aggregation.
 */
internal data class TelephonySuppressionFilter(
    val suppressedSmsProviderIds: Set<Long> = emptySet(),
    val suppressedMmsProviderIds: Set<Long> = emptySet(),
    val vaultedThreadIds: Set<Long> = emptySet(),
    val vaultedNormalizedAddresses: Set<String> = emptySet(),
    val failClosed: Boolean = false,
) {
    val isEmpty: Boolean
        get() =
            !failClosed &&
                suppressedSmsProviderIds.isEmpty() &&
                suppressedMmsProviderIds.isEmpty() &&
                vaultedThreadIds.isEmpty() &&
                vaultedNormalizedAddresses.isEmpty()

    val hasVaultedAddresses: Boolean
        get() = vaultedNormalizedAddresses.isNotEmpty()

    fun isSmsSuppressed(
        providerMessageId: Long?,
        threadId: Long?,
        address: String?,
    ): Boolean {
        if (failClosed) return true
        if (providerMessageId != null && providerMessageId > 0L && providerMessageId in suppressedSmsProviderIds) {
            return true
        }
        if (threadId != null && threadId > 0L && threadId in vaultedThreadIds) {
            return true
        }
        return isAddressVaulted(address)
    }

    fun isMmsHeaderSuppressed(
        providerPduId: Long?,
        threadId: Long?,
    ): Boolean {
        if (failClosed) return true
        if (providerPduId != null && providerPduId > 0L && providerPduId in suppressedMmsProviderIds) {
            return true
        }
        return threadId != null && threadId > 0L && threadId in vaultedThreadIds
    }

    fun isMmsSuppressed(
        providerPduId: Long?,
        threadId: Long?,
        addresses: Collection<String>,
    ): Boolean {
        if (isMmsHeaderSuppressed(providerPduId, threadId)) return true
        if (vaultedNormalizedAddresses.isEmpty()) return false
        return addresses.any { addr -> isMmsAddressVaulted(addr) }
    }

    fun hasVaultedMmsAddress(addresses: Collection<String>): Boolean {
        if (failClosed) return true
        if (vaultedNormalizedAddresses.isEmpty()) return false
        return addresses.any { addr -> isMmsAddressVaulted(addr) }
    }

    fun findVaultedMmsIdsByAddress(
        contentResolver: ContentResolver,
        candidateMmsIds: Collection<Long>,
    ): Set<Long> {
        if (candidateMmsIds.isEmpty()) return emptySet()
        if (failClosed) return candidateMmsIds.toSet()
        if (vaultedNormalizedAddresses.isEmpty()) return emptySet()
        val addressesByMmsId =
            MmsThreadAddressBatchResolver.resolveMmsAddressesBatch(
                contentResolver = contentResolver,
                mmsIds = candidateMmsIds.toList(),
            )
        val vaultedIds = HashSet<Long>()
        for (mmsId in candidateMmsIds) {
            val addresses = addressesByMmsId[mmsId].orEmpty()
            if (addresses.any { addr -> isMmsAddressVaulted(addr) }) {
                vaultedIds.add(mmsId)
            }
        }
        return vaultedIds
    }

    private fun isAddressVaulted(address: String?): Boolean {
        if (vaultedNormalizedAddresses.isEmpty() || address.isNullOrBlank()) return false
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(address)
        return normalized.isNotEmpty() && normalized in vaultedNormalizedAddresses
    }

    private fun isMmsAddressVaulted(rawAddress: String?): Boolean {
        val trimmed = rawAddress?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.equals(INSERT_ADDRESS_TOKEN, ignoreCase = true)) {
            return false
        }
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
        return normalized.isNotEmpty() && normalized in vaultedNormalizedAddresses
    }

    companion object {
        private const val INSERT_ADDRESS_TOKEN = "insert-address-token"

        val EMPTY = TelephonySuppressionFilter()
        val FAIL_CLOSED = TelephonySuppressionFilter(failClosed = true)

        @Suppress("TooGenericExceptionCaught")
        suspend fun loadFromDatabase(database: PrivateSmsDatabase): TelephonySuppressionFilter {
            currentCoroutineContext().ensureActive()
            return try {
                val vaultTrashDao = database.vaultTrashDao()
                val tombstones = vaultTrashDao.getAllSuppressionTombstones()
                val smsIds = HashSet<Long>()
                val mmsIds = HashSet<Long>()
                for (tombstone in tombstones) {
                    if (tombstone.suppressedProviderId <= 0L) continue
                    when (tombstone.protocol) {
                        MessageProtocol.SMS -> smsIds.add(tombstone.suppressedProviderId)
                        MessageProtocol.MMS -> mmsIds.add(tombstone.suppressedProviderId)
                    }
                }
                val vaultSnapshot =
                    VaultMembershipResolver(
                        vaultTrashDao = vaultTrashDao,
                        appMetadataDao = database.appMetadataDao(),
                    ).loadSnapshot()
                TelephonySuppressionFilter(
                    suppressedSmsProviderIds = smsIds,
                    suppressedMmsProviderIds = mmsIds,
                    vaultedThreadIds = vaultSnapshot.vaultedThreadIds,
                    vaultedNormalizedAddresses = vaultSnapshot.vaultedNormalizedAddresses,
                    failClosed = false,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Fail closed on database or JSON decode errors so hidden Vault/Trash rows never leak.
                FAIL_CLOSED
            }
        }

        @Suppress("TooGenericExceptionCaught")
        suspend fun loadFromDataSource(dataSource: StreamingBackupDataSource): TelephonySuppressionFilter {
            currentCoroutineContext().ensureActive()
            return try {
                val smsIds = HashSet<Long>()
                val mmsIds = HashSet<Long>()
                dataSource.suppressionTombstones().collect { tombstone ->
                    currentCoroutineContext().ensureActive()
                    if (tombstone.suppressedProviderId <= 0L) return@collect
                    when (tombstone.protocol.uppercase()) {
                        MessageProtocol.SMS.name -> smsIds.add(tombstone.suppressedProviderId)
                        MessageProtocol.MMS.name -> mmsIds.add(tombstone.suppressedProviderId)
                    }
                }
                val vaultedThreadIds = HashSet<Long>()
                val vaultedAddresses = HashSet<String>()
                dataSource.vaultedThreads().collect { vaultedThread ->
                    currentCoroutineContext().ensureActive()
                    if (vaultedThread.threadId > 0L) {
                        vaultedThreadIds.add(vaultedThread.threadId)
                    }
                    val normalized = SenderAddressNormalizer.DEFAULT.normalize(vaultedThread.normalizedAddressKey)
                    if (normalized.isNotEmpty()) {
                        vaultedAddresses.add(normalized)
                    }
                }
                TelephonySuppressionFilter(
                    suppressedSmsProviderIds = smsIds,
                    suppressedMmsProviderIds = mmsIds,
                    vaultedThreadIds = vaultedThreadIds,
                    vaultedNormalizedAddresses = vaultedAddresses,
                    failClosed = false,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                FAIL_CLOSED
            }
        }
    }
}
