package com.mysmsapp.privatesms.feature.applock

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.ContentObserver
import android.database.Cursor
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.BaseColumns
import android.provider.Telephony
import android.util.Base64
import com.mysmsapp.privatesms.core.database.MessageMetaDao
import com.mysmsapp.privatesms.core.database.DualModeMessageMetaEntity
import com.mysmsapp.privatesms.core.database.RestoredProviderMessageCommit
import com.mysmsapp.privatesms.core.database.StagedVaultMessageCommit
import com.mysmsapp.privatesms.core.database.VaultEnvelopeDao
import com.mysmsapp.privatesms.core.database.VaultMmsAddrEntity
import com.mysmsapp.privatesms.core.database.VaultMmsPartEntity
import com.mysmsapp.privatesms.core.database.VaultMmsPduEntity
import com.mysmsapp.privatesms.core.database.VaultSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.TrashedItemSummary
import com.mysmsapp.privatesms.core.model.VaultCandidateSummary
import com.mysmsapp.privatesms.core.model.VaultThreadSummary
import com.mysmsapp.privatesms.core.model.VaultedMmsAddrBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedMmsPartBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.security.VaultMediaCryptoEngine
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.MmsUris
import com.mysmsapp.privatesms.core.telephony.RetentionPolicy
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.putMmsDate
import com.mysmsapp.privatesms.core.telephony.putMmsDateSent
import com.mysmsapp.privatesms.core.telephony.readMmsDate
import com.mysmsapp.privatesms.core.telephony.readMmsDateSent
import com.mysmsapp.privatesms.core.telephony.readSmsDate
import com.mysmsapp.privatesms.core.telephony.readSmsDateSent
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

sealed interface TelephonySyncResult {
    data object SkippedRoleNotHeld : TelephonySyncResult
    data class Synced(
        val activeSmsCount: Int,
        val activeMmsCount: Int,
        val prunedStaleCount: Int,
        val preservedVaultedCount: Int,
        val preservedTrashedCount: Int,
    ) : TelephonySyncResult
}

sealed interface PermanentDeleteOutcome {
    data object PausedRoleNotHeld : PermanentDeleteOutcome
    data class Deleted(
        val providerRowsDeleted: Int,
        val localRowsDeleted: Int,
    ) : PermanentDeleteOutcome
}

sealed interface TrashPurgeOutcome {
    data object PausedRoleNotHeld : TrashPurgeOutcome
    data class Purged(val deletedMessageCount: Int) : TrashPurgeOutcome
}

sealed interface VaultMigrationOutcome {
    data object ConfirmationRequired : VaultMigrationOutcome
    data object RoleSmsRequired : VaultMigrationOutcome
    data object NothingToVault : VaultMigrationOutcome
    data class MovedToVault(
        val vaultedMessageCount: Int,
        val encryptedMediaBlobCount: Int,
        val providerRowsRemoved: Int,
    ) : VaultMigrationOutcome
}

sealed interface UnvaultOutcome {
    data object RoleSmsRequired : UnvaultOutcome
    data object NothingToUnvault : UnvaultOutcome
    data class RestoredToTelephony(
        val restoredMessageCount: Int,
        val restoredAttachmentCount: Int,
    ) : UnvaultOutcome
}

/**
 * Coordinates Dual-Mode Storage Custody across Android's `TelephonyProvider` and app-private
 * encrypted `SQLCipher` + `Tink StreamingAead` storage (`SPEC.md` Sections 4.1, 4.11, 4.15, 5.1, 6):
 *
 * 1. **30-Day Recycle Bin (Soft-Hide Tombstone)**:
 *    - Marks `is_trashed = 1`, `trashed_at`, and `purge_after` (`+30 days`) on `DualModeMessageMetaEntity`
 *      while keeping underlying `content://sms` and `content://mms` rows intact in `TelephonyProvider`
 *      so trashed items survive app uninstall or default-SMS role changes.
 *    - Restores within 30 days complete via a pure local SQLCipher update (`0` `TelephonyProvider` writes).
 *    - `"Delete permanently now"` and 30-day `WorkManager` expiry purge both `TelephonyProvider`
 *      and SQLCipher rows immediately when `ROLE_SMS` is held, and pause provider deletes if
 *      `ROLE_SMS` is lost (`Guardrail 5`).
 *
 * 2. **Private Conversations (Hard Encrypted Archive)**:
 *    - Requires explicit user confirmation (`confirmedByUser == true`) before migrating (`Requirement 5`).
 *    - Snapshots full SMS fields and MMS `pdu`, `addr`, SMIL/text `part`, and Tink-encrypted
 *      (`fd.sync()`-flushed) `_data` attachment blobs, commits the SQLCipher transaction, and
 *      verifies durability BEFORE deleting any row from `TelephonyProvider` (`Guardrail 2`).
 *    - Exempts `is_vaulted = 1` records from `ContentObserver` pruning (`Requirement 7`).
 *    - Re-materializes vaulted SMS and MMS (`pdu` in epoch seconds, `addr`, SMIL `part`, and
 *      SHA-256-verified `_data` attachments) back into `TelephonyProvider` on unvault (`Requirement 7`).
 */
@Singleton
class DualModeCustodyRepository(
    private val context: Context,
    private val contentResolver: ContentResolver,
    private val messageMetaDao: MessageMetaDao,
    private val vaultEnvelopeDao: VaultEnvelopeDao,
    private val vaultMediaCryptoEngine: VaultMediaCryptoEngine,
    private val canAccessTelephonyProvider: () -> Boolean,
    private val logger: PrivacySafeLogger = RedactingPrivacySafeLogger(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val beforeVaultDatabaseCommitHook: (() -> Unit)? = null,
) {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        messageMetaDao: MessageMetaDao,
        vaultEnvelopeDao: VaultEnvelopeDao,
        vaultMediaCryptoEngine: VaultMediaCryptoEngine,
        accessGuard: TelephonyAccessGuard,
    ) : this(
        context = context,
        contentResolver = context.contentResolver,
        messageMetaDao = messageMetaDao,
        vaultEnvelopeDao = vaultEnvelopeDao,
        vaultMediaCryptoEngine = vaultMediaCryptoEngine,
        canAccessTelephonyProvider = accessGuard::canAccessTelephonyProvider,
        logger = RedactingPrivacySafeLogger(),
        ioDispatcher = Dispatchers.IO,
        beforeVaultDatabaseCommitHook = null,
    )

    private val custodyMutex = Mutex()
    private val providerMutationCount = AtomicInteger(0)

    /**
     * Number of `insert` / `update` / `delete` / `openOutputStream` mutations executed against
     * `TelephonyProvider` by this repository instance (used by tests to verify zero provider
     * writes during soft-delete and 30-day Recycle Bin restore).
     */
    val telephonyProviderWriteCount: Int
        get() = providerMutationCount.get()

    fun observeActiveInboxMessages(): Flow<List<DualModeMessageMetaEntity>> =
        messageMetaDao.observeActiveInboxMessages()

    suspend fun getActiveInboxMessages(): List<DualModeMessageMetaEntity> =
        withContext(ioDispatcher) { messageMetaDao.getActiveInboxMessages() }

    suspend fun searchActiveInboxMessages(query: String): List<DualModeMessageMetaEntity> =
        withContext(ioDispatcher) {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) {
                messageMetaDao.getActiveInboxMessages()
            } else {
                messageMetaDao.searchActiveInboxMessages(trimmed)
            }
        }

    fun observeRecycleBinSummaries(
        nowProvider: () -> Long = { System.currentTimeMillis() },
    ): Flow<List<TrashedItemSummary>> =
        messageMetaDao.observeRecycleBinMessages().map { list ->
            val nowMs = nowProvider()
            list.map { it.toTrashedItemSummary(nowMs) }
        }

    suspend fun getRecycleBinSummaries(
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): List<TrashedItemSummary> = withContext(ioDispatcher) {
        messageMetaDao.getRecycleBinMessages().map { it.toTrashedItemSummary(nowEpochMillis) }
    }

    fun observeVaultThreadSummaries(): Flow<List<VaultThreadSummary>> =
        messageMetaDao.observeVaultedMessages().map { vaultedList ->
            vaultedList.toVaultThreadSummaries()
        }

    suspend fun getVaultThreadSummaries(): List<VaultThreadSummary> = withContext(ioDispatcher) {
        messageMetaDao.getVaultedMessages().toVaultThreadSummaries()
    }

    suspend fun buildVaultCandidateSummary(conversationKey: String): VaultCandidateSummary? =
        withContext(ioDispatcher) {
            val rows = messageMetaDao.getNonVaultedByConversation(conversationKey)
            if (rows.isEmpty()) return@withContext null
            val latest = rows.maxBy { it.receivedAtEpochMillis }
            val totalMmsAttachments = rows.sumOf { it.attachmentCount }
            val hasMms = rows.any { it.protocol == MessageProtocol.MMS.name } || totalMmsAttachments > 0
            VaultCandidateSummary(
                conversationKey = conversationKey,
                displayTitle = latest.displayTitle,
                messageCount = rows.size,
                mmsAttachmentCount = totalMmsAttachments,
                hasMms = hasMms,
            )
        }

    /**
     * Synchronizes `content://sms` and `content://mms` into `message_meta`:
     * - Preserves soft-delete Recycle Bin tombstones (`is_trashed = 1`) so trashed messages stay
     *   hidden from Inbox tabs and Search (`Acceptance Criterion 4`).
     * - Prunes non-vaulted rows removed externally from `TelephonyProvider` while strictly
     *   exempting all `is_vaulted = 1` Private Vault records (`Requirement 7`, `Acceptance Criterion 4`).
     */
    suspend fun syncFromTelephonyProvider(
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): TelephonySyncResult = withContext(ioDispatcher) {
        if (!canAccessTelephonyProvider()) {
            return@withContext TelephonySyncResult.SkippedRoleNotHeld
        }
        custodyMutex.withLock {
            if (!canAccessTelephonyProvider()) {
                return@withLock TelephonySyncResult.SkippedRoleNotHeld
            }

            val observedKeys = HashSet<String>()
            var smsCount = 0
            var mmsCount = 0

            // 1. Sync SMS rows from content://sms
            contentResolver.query(
                Telephony.Sms.CONTENT_URI,
                SMS_SYNC_PROJECTION,
                null,
                null,
                "${Telephony.Sms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val providerId = cursor.getLong(cursor.getColumnIndexOrThrow(BaseColumns._ID))
                    val threadId = cursor.readLongOrDefault(Telephony.Sms.THREAD_ID, 0L)
                    val address = cursor.readStringOrEmpty(Telephony.Sms.ADDRESS)
                    val body = cursor.readStringOrEmpty(Telephony.Sms.BODY)
                    val date = cursor.readSmsDate()
                    val dateSent = cursor.readSmsDateSent()
                    val read = cursor.readIntOrDefault(Telephony.Sms.READ, 1) != 0
                    val subId = cursor.readIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1)
                    val msgType = cursor.readIntOrDefault(
                        Telephony.Sms.TYPE,
                        Telephony.Sms.MESSAGE_TYPE_INBOX,
                    )
                    val fingerprint = CustodyMessageFingerprinter.fingerprintSms(
                        address = address,
                        timestamp = date,
                        body = body,
                        messageType = msgType,
                    )
                    val conversationKey = CustodyMessageFingerprinter.buildConversationKey(address)
                    val displayTitle = address.ifBlank { "Unknown sender" }

                    upsertSyncedProviderRow(
                        protocol = MessageProtocol.SMS.name,
                        providerMessageId = providerId,
                        systemThreadId = threadId,
                        conversationKey = conversationKey,
                        senderAddress = address,
                        displayTitle = displayTitle,
                        previewSnippet = body.take(MAX_PREVIEW_CHARS),
                        subId = subId,
                        receivedAtEpochMillis = date.value,
                        sentAtEpochMillis = dateSent.value,
                        isRead = read,
                        restoreFingerprint = fingerprint,
                        attachmentCount = 0,
                        nowEpochMillis = now.value,
                    )
                    observedKeys.add("${MessageProtocol.SMS.name}:$providerId")
                    smsCount++
                }
            }

            // 2. Sync MMS rows from content://mms
            contentResolver.query(
                Telephony.Mms.CONTENT_URI,
                MMS_SYNC_PROJECTION,
                null,
                null,
                "${Telephony.Mms.DATE} DESC",
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val mmsId = cursor.getLong(cursor.getColumnIndexOrThrow(BaseColumns._ID))
                    val threadId = cursor.readLongOrDefault(Telephony.Mms.THREAD_ID, 0L)
                    val date = cursor.readMmsDate()
                    val dateSent = cursor.readMmsDateSent()
                    val read = cursor.readIntOrDefault(Telephony.Mms.READ, 1) != 0
                    val subId = cursor.readIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1)
                    val msgBox = cursor.readIntOrDefault(
                        Telephony.Mms.MESSAGE_BOX,
                        Telephony.Mms.MESSAGE_BOX_INBOX,
                    )
                    val mmsMessageId = cursor.readNullableString(Telephony.Mms.MESSAGE_ID)
                    val subject = cursor.readNullableString(Telephony.Mms.SUBJECT)

                    val addrSummary = inspectMmsAddresses(mmsId, msgBox)
                    val partSummary = inspectMmsPartsForSync(mmsId)

                    val fingerprint = CustodyMessageFingerprinter.fingerprintMms(
                        timestamp = date,
                        messageBox = msgBox,
                        messageId = mmsMessageId,
                        subject = subject,
                        addresses = addrSummary.allAddresses,
                        parts = partSummary.partDigests,
                    )

                    val primaryAddress = addrSummary.primaryAddress
                    val conversationKey = CustodyMessageFingerprinter.buildConversationKey(primaryAddress)
                    val displayTitle = primaryAddress.ifBlank { "MMS Conversation" }
                    val snippet = when {
                        partSummary.textPreview.isNotBlank() -> partSummary.textPreview.take(MAX_PREVIEW_CHARS)
                        !subject.isNullOrBlank() -> subject.take(MAX_PREVIEW_CHARS)
                        partSummary.attachmentCount == 1 -> "MMS attachment"
                        partSummary.attachmentCount > 1 -> "${partSummary.attachmentCount} MMS attachments"
                        else -> "Multimedia message"
                    }

                    upsertSyncedProviderRow(
                        protocol = MessageProtocol.MMS.name,
                        providerMessageId = mmsId,
                        systemThreadId = threadId,
                        conversationKey = conversationKey,
                        senderAddress = primaryAddress,
                        displayTitle = displayTitle,
                        previewSnippet = snippet,
                        subId = subId,
                        receivedAtEpochMillis = date.value,
                        sentAtEpochMillis = dateSent.value,
                        isRead = read,
                        restoreFingerprint = fingerprint,
                        attachmentCount = partSummary.attachmentCount,
                        nowEpochMillis = now.value,
                    )
                    observedKeys.add("${MessageProtocol.MMS.name}:$mmsId")
                    mmsCount++
                }
            }

            // 3. Prune non-vaulted rows missing from TelephonyProvider; strictly exempt is_vaulted = 1!
            val allMeta = messageMetaDao.getAll()
            val staleNonVaultedIds = mutableListOf<Long>()
            var preservedVaulted = 0
            var preservedTrashed = 0

            for (meta in allMeta) {
                if (meta.isVaulted) {
                    // Requirement 7: Vaulted records live exclusively in SQLCipher + Tink and MUST NEVER
                    // be pruned when absent from TelephonyProvider.
                    preservedVaulted++
                    continue
                }
                val providerId = meta.providerMessageId
                val key = if (providerId != null) "${meta.protocol}:$providerId" else null
                if (key == null || key !in observedKeys) {
                    staleNonVaultedIds.add(meta.messageId)
                } else if (meta.isTrashed) {
                    preservedTrashed++
                }
            }

            if (staleNonVaultedIds.isNotEmpty()) {
                staleNonVaultedIds.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                    messageMetaDao.deleteByIds(chunk)
                }
            }

            logger.info(
                event = "custody_provider_sync_completed",
                attributes = mapOf(
                    "smsCount" to smsCount.toString(),
                    "mmsCount" to mmsCount.toString(),
                    "prunedCount" to staleNonVaultedIds.size.toString(),
                    "preservedVaultedCount" to preservedVaulted.toString(),
                ),
            )

            TelephonySyncResult.Synced(
                activeSmsCount = smsCount,
                activeMmsCount = mmsCount,
                prunedStaleCount = staleNonVaultedIds.size,
                preservedVaultedCount = preservedVaulted,
                preservedTrashedCount = preservedTrashed,
            )
        }
    }

    /**
     * Soft-deletes the specified message IDs into the 30-day Recycle Bin (`Requirement 1 & 2`):
     * sets `is_trashed = 1`, `trashed_at`, and `purge_after = now + 30 days` in SQLCipher while
     * leaving `TelephonyProvider` completely untouched (`0` provider writes).
     */
    suspend fun softDeleteMessagesToRecycleBin(
        messageIds: List<Long>,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): Int = withContext(ioDispatcher) {
        if (messageIds.isEmpty()) return@withContext 0
        val purgeAfter = now.plusMillis(TRASH_RETENTION_WINDOW_MILLIS)
        custodyMutex.withLock {
            var updated = 0
            messageIds.distinct().chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                updated += messageMetaDao.markTrashedByIds(
                    messageIds = chunk,
                    trashedAtEpochMillis = now.value,
                    purgeAfterEpochMillis = purgeAfter.value,
                )
            }
            logger.info(
                event = "recycle_bin_soft_deleted",
                attributes = mapOf("count" to updated.toString()),
            )
            updated
        }
    }

    /**
     * Soft-deletes an entire non-vaulted conversation into the 30-day Recycle Bin without
     * modifying `TelephonyProvider`.
     */
    suspend fun softDeleteConversationToRecycleBin(
        conversationKey: String,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): Int = withContext(ioDispatcher) {
        val purgeAfter = now.plusMillis(TRASH_RETENTION_WINDOW_MILLIS)
        custodyMutex.withLock {
            messageMetaDao.markConversationTrashed(
                conversationKey = conversationKey,
                trashedAtEpochMillis = now.value,
                purgeAfterEpochMillis = purgeAfter.value,
            )
        }
    }

    /**
     * Restores soft-deleted Recycle Bin messages back to the active Inbox via a local SQLCipher
     * update with **zero** `TelephonyProvider` rewrites (`Success metric 2`).
     */
    suspend fun restoreMessagesFromRecycleBin(
        messageIds: List<Long>,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): Int = withContext(ioDispatcher) {
        if (messageIds.isEmpty()) return@withContext 0
        custodyMutex.withLock {
            var restored = 0
            messageIds.distinct().chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
                restored += messageMetaDao.restoreFromTrashByIds(
                    messageIds = chunk,
                    updatedAtEpochMillis = now.value,
                )
            }
            logger.info(
                event = "recycle_bin_restored_locally",
                attributes = mapOf("count" to restored.toString()),
            )
            restored
        }
    }

    /**
     * Restores a soft-deleted Recycle Bin conversation back to the active Inbox via a pure local
     * SQLCipher update (`0` `TelephonyProvider` writes).
     */
    suspend fun restoreConversationFromRecycleBin(
        conversationKey: String,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): Int = withContext(ioDispatcher) {
        custodyMutex.withLock {
            messageMetaDao.restoreConversationFromTrash(
                conversationKey = conversationKey,
                updatedAtEpochMillis = now.value,
            )
        }
    }

    /**
     * Immediately deletes the specified Recycle Bin (or active) messages from BOTH
     * `TelephonyProvider` and SQLCipher (`Requirement 3`, `Acceptance Criterion 2`).
     * Pauses if `ROLE_SMS` is not currently held (`Guardrail 5`).
     */
    suspend fun deletePermanentlyNow(
        messageIds: List<Long>,
    ): PermanentDeleteOutcome = withContext(ioDispatcher) {
        if (!canAccessTelephonyProvider()) {
            return@withContext PermanentDeleteOutcome.PausedRoleNotHeld
        }
        if (messageIds.isEmpty()) {
            return@withContext PermanentDeleteOutcome.Deleted(0, 0)
        }
        custodyMutex.withLock {
            if (!canAccessTelephonyProvider()) {
                return@withLock PermanentDeleteOutcome.PausedRoleNotHeld
            }
            val targets = messageIds.distinct().mapNotNull { messageMetaDao.getById(it) }
            deleteProviderAndLocalEntities(targets)
        }
    }

    /**
     * Immediately deletes ALL items currently in the Recycle Bin from both `TelephonyProvider`
     * and SQLCipher (`"Delete all permanently"` / `"Empty now"` action in `RecycleBinScreen`).
     */
    suspend fun emptyRecycleBinNow(): PermanentDeleteOutcome = withContext(ioDispatcher) {
        if (!canAccessTelephonyProvider()) {
            return@withContext PermanentDeleteOutcome.PausedRoleNotHeld
        }
        custodyMutex.withLock {
            if (!canAccessTelephonyProvider()) {
                return@withLock PermanentDeleteOutcome.PausedRoleNotHeld
            }
            val targets = messageMetaDao.getRecycleBinMessages()
            deleteProviderAndLocalEntities(targets)
        }
    }

    /**
     * Purges Recycle Bin rows whose 30-day retention window has expired (`purge_after <= now`)
     * from both `TelephonyProvider` and SQLCipher (`Requirement 4`).
     *
     * **Guardrail 5**: Strictly pauses all expired provider and SQLCipher deletes whenever the app
     * does not hold `ROLE_SMS`, preserving sync parity until default SMS status returns.
     */
    suspend fun purgeExpiredRecycleBin(
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): TrashPurgeOutcome = withContext(ioDispatcher) {
        if (!canAccessTelephonyProvider()) {
            logger.info(
                event = "trash_purge_paused_role_lost",
                attributes = emptyMap(),
            )
            return@withContext TrashPurgeOutcome.PausedRoleNotHeld
        }
        custodyMutex.withLock {
            if (!canAccessTelephonyProvider()) {
                return@withLock TrashPurgeOutcome.PausedRoleNotHeld
            }
            val expired = messageMetaDao.getExpiredRecycleBinMessages(now.value)
            if (expired.isEmpty()) {
                return@withLock TrashPurgeOutcome.Purged(0)
            }
            val outcome = deleteProviderAndLocalEntities(expired)
            when (outcome) {
                PermanentDeleteOutcome.PausedRoleNotHeld -> TrashPurgeOutcome.PausedRoleNotHeld
                is PermanentDeleteOutcome.Deleted -> {
                    logger.info(
                        event = "trash_purge_completed",
                        attributes = mapOf("deletedCount" to outcome.localRowsDeleted.toString()),
                    )
                    TrashPurgeOutcome.Purged(outcome.localRowsDeleted)
                }
            }
        }
    }

    /**
     * Migrates a conversation from Android's `TelephonyProvider` into Private Conversations
     * (`SQLCipher` + `Tink StreamingAead`):
     *
     * 1. Requires `confirmedByUser == true` (`Requirement 5`).
     * 2. Requires `ROLE_SMS` (`canAccessTelephonyProvider()`).
     * 3. Snapshots SMS columns and MMS `pdu`, `addr`, SMIL/text `part`, and streams `_data`
     *    attachments through `VaultMediaCryptoEngine.encryptAndFlushToDisk` (`fd.sync()`).
     * 4. Atomically commits `VaultEnvelopeDao.commitVaultMigrationBatch` in SQLCipher and verifies
     *    both SQLCipher rows and encrypted media files exist on disk (`Guardrail 2`).
     * 5. Only AFTER steps 3 & 4 succeed, deletes `sms`, `part` (`_data`), `addr`, and `pdu` rows
     *    from `TelephonyProvider` (`Requirement 6`, `Acceptance Criterion 3`).
     */
    suspend fun moveConversationToPrivateVault(
        conversationKey: String,
        confirmedByUser: Boolean,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): VaultMigrationOutcome = withContext(ioDispatcher) {
        if (!confirmedByUser) {
            return@withContext VaultMigrationOutcome.ConfirmationRequired
        }
        if (!canAccessTelephonyProvider()) {
            return@withContext VaultMigrationOutcome.RoleSmsRequired
        }

        custodyMutex.withLock {
            if (!canAccessTelephonyProvider()) {
                return@withLock VaultMigrationOutcome.RoleSmsRequired
            }

            val candidates = messageMetaDao.getNonVaultedByConversation(conversationKey)
            if (candidates.isEmpty()) {
                return@withLock VaultMigrationOutcome.NothingToVault
            }

            val stagedBlobs = mutableListOf<String>()
            val stagedCommits = ArrayList<StagedVaultMessageCommit>(candidates.size)
            val providerTargetsToDelete = ArrayList<Pair<MessageProtocol, Long>>(candidates.size)

            try {
                for (meta in candidates) {
                    val providerId = meta.providerMessageId
                        ?: throw IOException("Cannot vault message ${meta.messageId} without providerMessageId")

                    when (meta.protocol) {
                        MessageProtocol.SMS.name -> {
                            val smsSnapshot = snapshotSmsFromProvider(meta.messageId, providerId)
                            val updatedMeta = meta.copy(
                                providerMessageId = null,
                                isTrashed = false,
                                trashedAtEpochMillis = null,
                                purgeAfterEpochMillis = null,
                                isVaulted = true,
                                vaultedAtEpochMillis = now.value,
                                updatedAtEpochMillis = now.value,
                            )
                            stagedCommits.add(
                                StagedVaultMessageCommit(
                                    updatedMeta = updatedMeta,
                                    smsEnvelope = smsSnapshot,
                                ),
                            )
                            providerTargetsToDelete.add(MessageProtocol.SMS to providerId)
                        }

                        MessageProtocol.MMS.name -> {
                            val mmsSnapshot = snapshotMmsFromProvider(
                                localMessageId = meta.messageId,
                                conversationKey = meta.conversationKey,
                                providerMmsId = providerId,
                                stagedBlobTracker = stagedBlobs,
                            )
                            val updatedMeta = meta.copy(
                                providerMessageId = null,
                                isTrashed = false,
                                trashedAtEpochMillis = null,
                                purgeAfterEpochMillis = null,
                                isVaulted = true,
                                vaultedAtEpochMillis = now.value,
                                attachmentCount = mmsSnapshot.attachmentCount,
                                updatedAtEpochMillis = now.value,
                            )
                            stagedCommits.add(
                                StagedVaultMessageCommit(
                                    updatedMeta = updatedMeta,
                                    mmsPdu = mmsSnapshot.pdu,
                                    mmsAddresses = mmsSnapshot.addresses,
                                    mmsParts = mmsSnapshot.parts,
                                ),
                            )
                            providerTargetsToDelete.add(MessageProtocol.MMS to providerId)
                        }

                        else -> throw IllegalStateException("Unsupported message protocol: ${meta.protocol}")
                    }
                }

                // Optional deterministic failure-injection point for Guardrail 2 unit tests
                beforeVaultDatabaseCommitHook?.invoke()

                // Hard durability barrier 1: SQLCipher atomic transaction commit
                vaultEnvelopeDao.commitVaultMigrationBatch(stagedCommits)

                // Hard durability barrier 2: Verify SQLCipher envelope rows and Tink disk blobs exist
                for (commit in stagedCommits) {
                    val persistedMeta = messageMetaDao.getById(commit.updatedMeta.messageId)
                    check(persistedMeta != null && persistedMeta.isVaulted && persistedMeta.providerMessageId == null) {
                        "SQLCipher post-commit verification failed for message ${commit.updatedMeta.messageId}"
                    }
                    if (commit.smsEnvelope != null) {
                        check(vaultEnvelopeDao.getSmsEnvelope(commit.updatedMeta.messageId) != null) {
                            "SQLCipher SMS envelope missing after commit"
                        }
                    }
                    if (commit.mmsPdu != null) {
                        check(vaultEnvelopeDao.getMmsPdu(commit.updatedMeta.messageId) != null) {
                            "SQLCipher MMS PDU missing after commit"
                        }
                        val persistedParts = vaultEnvelopeDao.getMmsParts(commit.updatedMeta.messageId)
                        check(persistedParts.size == commit.mmsParts.size) {
                            "SQLCipher MMS part count mismatch after commit"
                        }
                        for (part in persistedParts) {
                            val blobPath = part.encryptedBlobRelativePath
                            if (blobPath != null) {
                                check(vaultMediaCryptoEngine.blobExists(blobPath)) {
                                    "Encrypted Tink vault blob missing on disk: $blobPath"
                                }
                            }
                        }
                    }
                }
            } catch (t: Throwable) {
                // Guardrail 2: Roll back staged Tink blobs and NEVER touch TelephonyProvider
                stagedBlobs.forEach { vaultMediaCryptoEngine.secureDeleteBlob(it) }
                throw t
            }

            // Step 5: Only AFTER Tink fd.sync() + SQLCipher commit succeed, delete from TelephonyProvider
            var providerDeleted = 0
            for ((protocol, providerId) in providerTargetsToDelete) {
                providerDeleted += when (protocol) {
                    MessageProtocol.SMS -> deleteSmsFromProvider(providerId)
                    MessageProtocol.MMS -> deleteMmsFromProvider(providerId)
                }
            }

            logger.info(
                event = "conversation_moved_to_private_vault",
                attributes = mapOf(
                    "vaultedMessages" to stagedCommits.size.toString(),
                    "encryptedBlobs" to stagedBlobs.size.toString(),
                    "providerRowsRemoved" to providerDeleted.toString(),
                ),
            )

            VaultMigrationOutcome.MovedToVault(
                vaultedMessageCount = stagedCommits.size,
                encryptedMediaBlobCount = stagedBlobs.size,
                providerRowsRemoved = providerDeleted,
            )
        }
    }

    /**
     * Re-materializes a vaulted conversation from `SQLCipher` + `Tink` back into Android's
     * `TelephonyProvider` (`content://sms` and `content://mms` `pdu`, `addr`, SMIL/text `part`,
     * and binary `_data` streams), then clears vault custody and securely wipes Tink blobs
     * (`Requirement 7`, `Acceptance Criterion 5`).
     */
    suspend fun unvaultConversationToTelephony(
        conversationKey: String,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): UnvaultOutcome = withContext(ioDispatcher) {
        if (!canAccessTelephonyProvider()) {
            return@withContext UnvaultOutcome.RoleSmsRequired
        }

        custodyMutex.withLock {
            if (!canAccessTelephonyProvider()) {
                return@withLock UnvaultOutcome.RoleSmsRequired
            }

            val vaultedMessages = messageMetaDao.getVaultedByConversation(conversationKey)
            if (vaultedMessages.isEmpty()) {
                return@withLock UnvaultOutcome.NothingToUnvault
            }

            val restoredCommits = ArrayList<RestoredProviderMessageCommit>(vaultedMessages.size)
            val blobsToWipeAfterCommit = mutableListOf<String>()
            val insertedProviderRollbacks = mutableListOf<Pair<MessageProtocol, Long>>()
            var restoredAttachmentCount = 0

            try {
                for (meta in vaultedMessages) {
                    when (meta.protocol) {
                        MessageProtocol.SMS.name -> {
                            val envelope = vaultEnvelopeDao.getSmsEnvelope(meta.messageId)
                                ?: throw IOException("Missing vaulted SMS envelope for message ${meta.messageId}")
                            val targetThreadId = resolveOrFallbackThreadId(
                                addresses = listOf(envelope.address),
                                fallbackThreadId = envelope.originalThreadId,
                            )
                            val newSmsId = rematerializeSmsToProvider(envelope, targetThreadId)
                            insertedProviderRollbacks.add(MessageProtocol.SMS to newSmsId)
                            restoredCommits.add(
                                RestoredProviderMessageCommit(
                                    messageId = meta.messageId,
                                    newProviderMessageId = newSmsId,
                                    newSystemThreadId = targetThreadId,
                                    updatedAtEpochMillis = now.value,
                                ),
                            )
                        }

                        MessageProtocol.MMS.name -> {
                            val pdu = vaultEnvelopeDao.getMmsPdu(meta.messageId)
                                ?: throw IOException("Missing vaulted MMS PDU for message ${meta.messageId}")
                            val addrs = vaultEnvelopeDao.getMmsAddresses(meta.messageId)
                            val parts = vaultEnvelopeDao.getMmsParts(meta.messageId)

                            val threadAddresses = addrs.map { it.address }.filter { it.isNotBlank() }
                                .ifEmpty { listOf(meta.senderAddress).filter { it.isNotBlank() } }
                            val targetThreadId = resolveOrFallbackThreadId(
                                addresses = threadAddresses,
                                fallbackThreadId = pdu.originalThreadId,
                            )

                            val (newMmsId, binaryCount) = rematerializeMmsToProvider(
                                conversationKey = meta.conversationKey,
                                pdu = pdu,
                                addresses = addrs,
                                parts = parts,
                                targetThreadId = targetThreadId,
                            )
                            insertedProviderRollbacks.add(MessageProtocol.MMS to newMmsId)
                            restoredAttachmentCount += binaryCount
                            parts.mapNotNullTo(blobsToWipeAfterCommit) { it.encryptedBlobRelativePath }
                            restoredCommits.add(
                                RestoredProviderMessageCommit(
                                    messageId = meta.messageId,
                                    newProviderMessageId = newMmsId,
                                    newSystemThreadId = targetThreadId,
                                    updatedAtEpochMillis = now.value,
                                ),
                            )
                        }

                        else -> throw IllegalStateException("Unsupported vaulted protocol: ${meta.protocol}")
                    }
                }

                vaultEnvelopeDao.commitUnvaultBatch(restoredCommits)
            } catch (t: Throwable) {
                // Clean up any partially inserted provider rows so vaults remain consistent on error
                for ((protocol, insertedId) in insertedProviderRollbacks) {
                    runCatching {
                        when (protocol) {
                            MessageProtocol.SMS -> deleteSmsFromProvider(insertedId)
                            MessageProtocol.MMS -> deleteMmsFromProvider(insertedId)
                        }
                    }
                }
                throw t
            }

            // Securely zero-wipe Tink encrypted media blobs now that TelephonyProvider owns the chat
            blobsToWipeAfterCommit.forEach { vaultMediaCryptoEngine.secureDeleteBlob(it) }

            logger.info(
                event = "conversation_unvaulted_to_telephony",
                attributes = mapOf(
                    "restoredMessages" to restoredCommits.size.toString(),
                    "restoredAttachments" to restoredAttachmentCount.toString(),
                ),
            )

            UnvaultOutcome.RestoredToTelephony(
                restoredMessageCount = restoredCommits.size,
                restoredAttachmentCount = restoredAttachmentCount,
            )
        }
    }

    /**
     * Exports all Private Vault SMS records for inclusion inside E2E encrypted `.psmsbak` SAF
     * and Google Drive backups (`Guardrail 4`, `SPEC.md` Section 4.11).
     */
    suspend fun exportVaultedSmsForBackup(): List<VaultedSmsBackupRecord> = withContext(ioDispatcher) {
        custodyMutex.withLock {
            val vaulted = messageMetaDao.getVaultedMessages()
                .filter { it.protocol == MessageProtocol.SMS.name }
            vaulted.mapNotNull { meta ->
                val env = vaultEnvelopeDao.getSmsEnvelope(meta.messageId) ?: return@mapNotNull null
                VaultedSmsBackupRecord(
                    conversationKey = meta.conversationKey,
                    displayTitle = meta.displayTitle,
                    originalThreadId = env.originalThreadId,
                    address = env.address,
                    body = env.body,
                    dateEpochMillis = env.dateEpochMillis,
                    dateSentEpochMillis = env.dateSentEpochMillis,
                    messageType = env.messageType,
                    readFlag = env.readFlag,
                    seen = env.seen,
                    statusCode = env.statusCode,
                    protocolCode = env.protocolCode,
                    subject = env.subject,
                    serviceCenter = env.serviceCenter,
                    replyPathPresent = env.replyPathPresent,
                    locked = env.locked,
                    errorCode = env.errorCode,
                    subId = env.subId,
                    isStarred = meta.isStarred,
                    restoreFingerprint = meta.restoreFingerprint,
                    vaultedAtEpochMillis = meta.vaultedAtEpochMillis ?: meta.updatedAtEpochMillis,
                )
            }
        }
    }

    /**
     * Exports all Private Vault MMS records (including `pdu`, `addr`, SMIL/text `part`, and
     * SHA-256-verified decrypted attachment payloads encoded as Base64 for `.psmsbak` AEAD
     * encryption) (`Guardrail 4`, `SPEC.md` Section 4.11).
     */
    suspend fun exportVaultedMmsForBackup(): List<VaultedMmsBackupRecord> = withContext(ioDispatcher) {
        custodyMutex.withLock {
            val vaulted = messageMetaDao.getVaultedMessages()
                .filter { it.protocol == MessageProtocol.MMS.name }
            vaulted.mapNotNull { meta ->
                val pdu = vaultEnvelopeDao.getMmsPdu(meta.messageId) ?: return@mapNotNull null
                val addrs = vaultEnvelopeDao.getMmsAddresses(meta.messageId)
                val parts = vaultEnvelopeDao.getMmsParts(meta.messageId)

                val backupParts = parts.map { part ->
                    val binaryBase64 = part.encryptedBlobRelativePath?.let { relPath ->
                        val aad = vaultMediaCryptoEngine.buildPartAssociatedData(
                            conversationKey = meta.conversationKey,
                            partIdentifier = relPath,
                            contentType = part.contentType,
                        )
                        val bytes = vaultMediaCryptoEngine.decryptAndVerifyBytes(
                            relativePath = relPath,
                            associatedData = aad,
                            expectedSha256Hex = part.plaintextSha256Hex,
                        )
                        Base64.encodeToString(bytes, Base64.NO_WRAP)
                    }
                    VaultedMmsPartBackupRecord(
                        seq = part.seq,
                        contentType = part.contentType,
                        name = part.name,
                        charset = part.charset,
                        contentDisposition = part.contentDisposition,
                        fileName = part.fileName,
                        contentId = part.contentId,
                        contentLocation = part.contentLocation,
                        contentTypeStart = part.contentTypeStart,
                        contentTypeType = part.contentTypeType,
                        inlineText = part.inlineText,
                        binaryPayloadBase64 = binaryBase64,
                        plaintextSha256Hex = part.plaintextSha256Hex,
                        plaintextByteSize = part.plaintextByteSize,
                    )
                }

                VaultedMmsBackupRecord(
                    conversationKey = meta.conversationKey,
                    displayTitle = meta.displayTitle,
                    previewSnippet = meta.previewSnippet,
                    originalThreadId = pdu.originalThreadId,
                    senderAddress = meta.senderAddress,
                    dateEpochMillis = pdu.dateEpochMillis,
                    dateSentEpochMillis = pdu.dateSentEpochMillis,
                    messageBox = pdu.messageBox,
                    readFlag = pdu.readFlag,
                    seen = pdu.seen,
                    mmsMessageId = pdu.mmsMessageId,
                    subject = pdu.subject,
                    subjectCharset = pdu.subjectCharset,
                    contentType = pdu.contentType,
                    contentLocation = pdu.contentLocation,
                    expiry = pdu.expiry,
                    messageClass = pdu.messageClass,
                    messageTypePdu = pdu.messageTypePdu,
                    mmsVersion = pdu.mmsVersion,
                    messageSize = pdu.messageSize,
                    priority = pdu.priority,
                    readReport = pdu.readReport,
                    reportAllowed = pdu.reportAllowed,
                    responseStatus = pdu.responseStatus,
                    status = pdu.status,
                    transactionId = pdu.transactionId,
                    deliveryReport = pdu.deliveryReport,
                    locked = pdu.locked,
                    subId = pdu.subId,
                    textOnly = pdu.textOnly,
                    isStarred = meta.isStarred,
                    restoreFingerprint = meta.restoreFingerprint,
                    vaultedAtEpochMillis = meta.vaultedAtEpochMillis ?: meta.updatedAtEpochMillis,
                    addresses = addrs.map {
                        VaultedMmsAddrBackupRecord(
                            address = it.address,
                            addrType = it.addrType,
                            charset = it.charset,
                            contactId = it.contactId,
                        )
                    },
                    parts = backupParts,
                )
            }
        }
    }

    /**
     * Restores vaulted SMS and MMS conversations from an E2E encrypted `.psmsbak` archive directly
     * into Private Vault custody (`SQLCipher` + `Tink`), deduplicating by `restoreFingerprint` and
     * never leaking vaulted chats into cleartext `TelephonyProvider` (`Guardrail 4`).
     */
    suspend fun importVaultedFromBackup(
        vaultedSms: List<VaultedSmsBackupRecord>,
        vaultedMms: List<VaultedMmsBackupRecord>,
        now: EpochMillis = EpochMillis(System.currentTimeMillis()),
    ): Int = withContext(ioDispatcher) {
        custodyMutex.withLock {
            var restoredCount = 0

            for (sms in vaultedSms) {
                val fp = sms.restoreFingerprint.ifBlank {
                    CustodyMessageFingerprinter.fingerprintSms(
                        address = sms.address,
                        timestamp = EpochMillis(sms.dateEpochMillis),
                        body = sms.body,
                        messageType = sms.messageType,
                    )
                }
                if (messageMetaDao.getByRestoreFingerprint(fp) != null) {
                    continue
                }
                val meta = DualModeMessageMetaEntity(
                    protocol = MessageProtocol.SMS.name,
                    providerMessageId = null,
                    systemThreadId = sms.originalThreadId,
                    conversationKey = sms.conversationKey.ifBlank {
                        CustodyMessageFingerprinter.buildConversationKey(sms.address)
                    },
                    senderAddress = sms.address,
                    displayTitle = sms.displayTitle.ifBlank { sms.address },
                    previewSnippet = sms.body.take(MAX_PREVIEW_CHARS),
                    subId = sms.subId,
                    receivedAtEpochMillis = sms.dateEpochMillis,
                    sentAtEpochMillis = sms.dateSentEpochMillis,
                    isRead = sms.readFlag != 0,
                    isStarred = sms.isStarred,
                    restoreFingerprint = fp,
                    isTrashed = false,
                    trashedAtEpochMillis = null,
                    purgeAfterEpochMillis = null,
                    isVaulted = true,
                    vaultedAtEpochMillis = sms.vaultedAtEpochMillis.takeIf { it > 0L } ?: now.value,
                    attachmentCount = 0,
                    createdAtEpochMillis = now.value,
                    updatedAtEpochMillis = now.value,
                )
                vaultEnvelopeDao.insertRestoredVaultMessage(
                    meta = meta,
                    smsBuilder = { insertedId ->
                        VaultSmsEnvelopeEntity(
                            messageId = insertedId,
                            originalProviderSmsId = 0L,
                            originalThreadId = sms.originalThreadId,
                            address = sms.address,
                            person = null,
                            dateEpochMillis = sms.dateEpochMillis,
                            dateSentEpochMillis = sms.dateSentEpochMillis,
                            protocolCode = sms.protocolCode,
                            readFlag = sms.readFlag,
                            statusCode = sms.statusCode,
                            messageType = sms.messageType,
                            replyPathPresent = sms.replyPathPresent,
                            subject = sms.subject,
                            body = sms.body,
                            serviceCenter = sms.serviceCenter,
                            locked = sms.locked,
                            errorCode = sms.errorCode,
                            subId = sms.subId,
                            creatorPackage = null,
                            seen = sms.seen,
                        )
                    },
                )
                restoredCount++
            }

            for (mms in vaultedMms) {
                val fp = mms.restoreFingerprint.ifBlank {
                    CustodyMessageFingerprinter.fingerprintMms(
                        timestamp = EpochMillis(mms.dateEpochMillis),
                        messageBox = mms.messageBox,
                        messageId = mms.mmsMessageId,
                        subject = mms.subject,
                        addresses = mms.addresses.map { CustodyMmsAddressInput(it.addrType, it.address) },
                        parts = mms.parts.map {
                            CustodyMmsPartDigestInput(
                                contentType = it.contentType,
                                fileName = it.fileName ?: it.name ?: it.contentLocation.orEmpty(),
                                byteSize = it.plaintextByteSize,
                                payloadSha256Hex = it.plaintextSha256Hex,
                            )
                        },
                    )
                }
                if (messageMetaDao.getByRestoreFingerprint(fp) != null) {
                    continue
                }

                val conversationKey = mms.conversationKey.ifBlank {
                    CustodyMessageFingerprinter.buildConversationKey(mms.senderAddress)
                }
                val stagedBlobs = mutableListOf<String>()
                try {
                    val preparedParts = mms.parts.mapIndexed { idx, partRecord ->
                        val encryptedResult = partRecord.binaryPayloadBase64?.let { encoded ->
                            val rawBytes = Base64.decode(encoded, Base64.DEFAULT)
                            val relPath = "restored/${UUID.randomUUID()}/part_${idx}_${partRecord.seq}.bin.enc"
                            val aad = vaultMediaCryptoEngine.buildPartAssociatedData(
                                conversationKey = conversationKey,
                                partIdentifier = relPath,
                                contentType = partRecord.contentType,
                            )
                            val result = vaultMediaCryptoEngine.encryptAndFlushToDisk(
                                plaintextSource = ByteArrayInputStream(rawBytes),
                                relativePath = relPath,
                                associatedData = aad,
                            )
                            if (!result.plaintextSha256Hex.equals(partRecord.plaintextSha256Hex, ignoreCase = true)) {
                                vaultMediaCryptoEngine.secureDeleteBlob(relPath)
                                throw IOException("Restored vaulted MMS part SHA-256 mismatch")
                            }
                            stagedBlobs.add(relPath)
                            result
                        }
                        partRecord to encryptedResult
                    }

                    val binaryAttachmentCount = preparedParts.count { (part, enc) ->
                        enc != null && !isPresentationOrPlainTextType(part.contentType)
                    }
                    val meta = DualModeMessageMetaEntity(
                        protocol = MessageProtocol.MMS.name,
                        providerMessageId = null,
                        systemThreadId = mms.originalThreadId,
                        conversationKey = conversationKey,
                        senderAddress = mms.senderAddress,
                        displayTitle = mms.displayTitle.ifBlank { mms.senderAddress.ifBlank { "MMS Conversation" } },
                        previewSnippet = mms.previewSnippet,
                        subId = mms.subId,
                        receivedAtEpochMillis = mms.dateEpochMillis,
                        sentAtEpochMillis = mms.dateSentEpochMillis,
                        isRead = mms.readFlag != 0,
                        isStarred = mms.isStarred,
                        restoreFingerprint = fp,
                        isTrashed = false,
                        trashedAtEpochMillis = null,
                        purgeAfterEpochMillis = null,
                        isVaulted = true,
                        vaultedAtEpochMillis = mms.vaultedAtEpochMillis.takeIf { it > 0L } ?: now.value,
                        attachmentCount = binaryAttachmentCount,
                        createdAtEpochMillis = now.value,
                        updatedAtEpochMillis = now.value,
                    )

                    vaultEnvelopeDao.insertRestoredVaultMessage(
                        meta = meta,
                        mmsPduBuilder = { insertedId ->
                            VaultMmsPduEntity(
                                messageId = insertedId,
                                originalProviderMmsId = 0L,
                                originalThreadId = mms.originalThreadId,
                                dateEpochMillis = mms.dateEpochMillis,
                                dateSentEpochMillis = mms.dateSentEpochMillis,
                                messageBox = mms.messageBox,
                                readFlag = mms.readFlag,
                                seen = mms.seen,
                                mmsMessageId = mms.mmsMessageId,
                                subject = mms.subject,
                                subjectCharset = mms.subjectCharset,
                                contentType = mms.contentType,
                                contentLocation = mms.contentLocation,
                                expiry = mms.expiry,
                                messageClass = mms.messageClass,
                                messageTypePdu = mms.messageTypePdu,
                                mmsVersion = mms.mmsVersion,
                                messageSize = mms.messageSize,
                                priority = mms.priority,
                                readReport = mms.readReport,
                                reportAllowed = mms.reportAllowed,
                                responseStatus = mms.responseStatus,
                                status = mms.status,
                                transactionId = mms.transactionId,
                                deliveryReport = mms.deliveryReport,
                                locked = mms.locked,
                                subId = mms.subId,
                                creatorPackage = null,
                                textOnly = mms.textOnly,
                            )
                        },
                        mmsAddressesBuilder = { insertedId ->
                            mms.addresses.map { addr ->
                                VaultMmsAddrEntity(
                                    messageId = insertedId,
                                    address = addr.address,
                                    addrType = addr.addrType,
                                    charset = addr.charset,
                                    contactId = addr.contactId,
                                )
                            }
                        },
                        mmsPartsBuilder = { insertedId ->
                            preparedParts.map { (part, enc) ->
                                VaultMmsPartEntity(
                                    messageId = insertedId,
                                    originalPartId = 0L,
                                    seq = part.seq,
                                    contentType = part.contentType,
                                    name = part.name,
                                    charset = part.charset,
                                    contentDisposition = part.contentDisposition,
                                    fileName = part.fileName,
                                    contentId = part.contentId,
                                    contentLocation = part.contentLocation,
                                    contentTypeStart = part.contentTypeStart,
                                    contentTypeType = part.contentTypeType,
                                    inlineText = part.inlineText,
                                    encryptedBlobRelativePath = enc?.relativePath,
                                    plaintextSha256Hex = enc?.plaintextSha256Hex ?: part.plaintextSha256Hex,
                                    plaintextByteSize = enc?.plaintextByteSize ?: part.plaintextByteSize,
                                )
                            }
                        },
                    )
                    restoredCount++
                } catch (t: Throwable) {
                    stagedBlobs.forEach { vaultMediaCryptoEngine.secureDeleteBlob(it) }
                    throw t
                }
            }

            restoredCount
        }
    }

    private suspend fun upsertSyncedProviderRow(
        protocol: String,
        providerMessageId: Long,
        systemThreadId: Long,
        conversationKey: String,
        senderAddress: String,
        displayTitle: String,
        previewSnippet: String,
        subId: Int,
        receivedAtEpochMillis: Long,
        sentAtEpochMillis: Long,
        isRead: Boolean,
        restoreFingerprint: String,
        attachmentCount: Int,
        nowEpochMillis: Long,
    ) {
        val existing = messageMetaDao.getByProviderId(protocol, providerMessageId)
        if (existing != null) {
            // Preserve soft-hide tombstone fields (is_trashed, trashed_at, purge_after) and star state!
            val updated = existing.copy(
                systemThreadId = systemThreadId,
                conversationKey = conversationKey,
                senderAddress = senderAddress,
                displayTitle = displayTitle,
                previewSnippet = previewSnippet,
                subId = subId,
                receivedAtEpochMillis = receivedAtEpochMillis,
                sentAtEpochMillis = sentAtEpochMillis,
                isRead = isRead,
                restoreFingerprint = restoreFingerprint,
                attachmentCount = attachmentCount,
                updatedAtEpochMillis = nowEpochMillis,
            )
            if (updated != existing) {
                messageMetaDao.update(updated)
            }
        } else {
            messageMetaDao.insert(
                DualModeMessageMetaEntity(
                    protocol = protocol,
                    providerMessageId = providerMessageId,
                    systemThreadId = systemThreadId,
                    conversationKey = conversationKey,
                    senderAddress = senderAddress,
                    displayTitle = displayTitle,
                    previewSnippet = previewSnippet,
                    subId = subId,
                    receivedAtEpochMillis = receivedAtEpochMillis,
                    sentAtEpochMillis = sentAtEpochMillis,
                    isRead = isRead,
                    isStarred = false,
                    restoreFingerprint = restoreFingerprint,
                    isTrashed = false,
                    trashedAtEpochMillis = null,
                    purgeAfterEpochMillis = null,
                    isVaulted = false,
                    vaultedAtEpochMillis = null,
                    attachmentCount = attachmentCount,
                    createdAtEpochMillis = nowEpochMillis,
                    updatedAtEpochMillis = nowEpochMillis,
                ),
            )
        }
    }

    private suspend fun deleteProviderAndLocalEntities(
        targets: List<DualModeMessageMetaEntity>,
    ): PermanentDeleteOutcome {
        if (targets.isEmpty()) {
            return PermanentDeleteOutcome.Deleted(0, 0)
        }
        var providerDeleted = 0
        val blobsToDelete = mutableListOf<String>()

        for (meta in targets) {
            if (!meta.isVaulted && meta.providerMessageId != null) {
                providerDeleted += when (meta.protocol) {
                    MessageProtocol.SMS.name -> deleteSmsFromProvider(meta.providerMessageId!!)
                    MessageProtocol.MMS.name -> deleteMmsFromProvider(meta.providerMessageId!!)
                    else -> 0
                }
            } else if (meta.isVaulted && meta.protocol == MessageProtocol.MMS.name) {
                vaultEnvelopeDao.getMmsParts(meta.messageId)
                    .mapNotNullTo(blobsToDelete) { it.encryptedBlobRelativePath }
            }
        }

        var localDeleted = 0
        targets.map { it.messageId }.chunked(SQLITE_BIND_CHUNK_SIZE).forEach { chunk ->
            localDeleted += messageMetaDao.deleteByIds(chunk)
        }
        blobsToDelete.forEach { vaultMediaCryptoEngine.secureDeleteBlob(it) }

        return PermanentDeleteOutcome.Deleted(
            providerRowsDeleted = providerDeleted,
            localRowsDeleted = localDeleted,
        )
    }

    private fun snapshotSmsFromProvider(
        localMessageId: Long,
        providerSmsId: Long,
    ): VaultSmsEnvelopeEntity {
        val rowUri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerSmsId)
        return contentResolver.query(rowUri, null, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) {
                throw IOException("SMS row $providerSmsId not found in TelephonyProvider")
            }
            VaultSmsEnvelopeEntity(
                messageId = localMessageId,
                originalProviderSmsId = providerSmsId,
                originalThreadId = cursor.readLongOrDefault(Telephony.Sms.THREAD_ID, 0L),
                address = cursor.readStringOrEmpty(Telephony.Sms.ADDRESS),
                person = cursor.readNullableInt(Telephony.Sms.PERSON),
                dateEpochMillis = cursor.readSmsDate().value,
                dateSentEpochMillis = cursor.readSmsDateSent().value,
                protocolCode = cursor.readNullableInt(Telephony.Sms.PROTOCOL),
                readFlag = cursor.readIntOrDefault(Telephony.Sms.READ, 1),
                statusCode = cursor.readIntOrDefault(Telephony.Sms.STATUS, Telephony.Sms.STATUS_NONE),
                messageType = cursor.readIntOrDefault(Telephony.Sms.TYPE, Telephony.Sms.MESSAGE_TYPE_INBOX),
                replyPathPresent = cursor.readNullableInt(Telephony.Sms.REPLY_PATH_PRESENT),
                subject = cursor.readNullableString(Telephony.Sms.SUBJECT),
                body = cursor.readStringOrEmpty(Telephony.Sms.BODY),
                serviceCenter = cursor.readNullableString(Telephony.Sms.SERVICE_CENTER),
                locked = cursor.readIntOrDefault(Telephony.Sms.LOCKED, 0),
                errorCode = cursor.readIntOrDefault(Telephony.Sms.ERROR_CODE, 0),
                subId = cursor.readIntOrDefault(Telephony.Sms.SUBSCRIPTION_ID, -1),
                creatorPackage = cursor.readNullableString(Telephony.Sms.CREATOR),
                seen = cursor.readIntOrDefault(Telephony.Sms.SEEN, 1),
            )
        } ?: throw IOException("Unable to query SMS row $providerSmsId from TelephonyProvider")
    }

    private data class MmsVaultSnapshot(
        val pdu: VaultMmsPduEntity,
        val addresses: List<VaultMmsAddrEntity>,
        val parts: List<VaultMmsPartEntity>,
        val attachmentCount: Int,
    )

    private fun snapshotMmsFromProvider(
        localMessageId: Long,
        conversationKey: String,
        providerMmsId: Long,
        stagedBlobTracker: MutableList<String>,
    ): MmsVaultSnapshot {
        val mmsRowUri = ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerMmsId)
        val pdu = contentResolver.query(mmsRowUri, null, null, null, null)?.use { cursor ->
            if (!cursor.moveToFirst()) {
                throw IOException("MMS PDU row $providerMmsId not found in TelephonyProvider")
            }
            VaultMmsPduEntity(
                messageId = localMessageId,
                originalProviderMmsId = providerMmsId,
                originalThreadId = cursor.readLongOrDefault(Telephony.Mms.THREAD_ID, 0L),
                dateEpochMillis = cursor.readMmsDate().value,
                dateSentEpochMillis = cursor.readMmsDateSent().value,
                messageBox = cursor.readIntOrDefault(Telephony.Mms.MESSAGE_BOX, Telephony.Mms.MESSAGE_BOX_INBOX),
                readFlag = cursor.readIntOrDefault(Telephony.Mms.READ, 1),
                seen = cursor.readIntOrDefault(Telephony.Mms.SEEN, 1),
                mmsMessageId = cursor.readNullableString(Telephony.Mms.MESSAGE_ID),
                subject = cursor.readNullableString(Telephony.Mms.SUBJECT),
                subjectCharset = cursor.readNullableInt(Telephony.Mms.SUBJECT_CHARSET),
                contentType = cursor.readNullableString(Telephony.Mms.CONTENT_TYPE),
                contentLocation = cursor.readNullableString(Telephony.Mms.CONTENT_LOCATION),
                expiry = cursor.readNullableLong(Telephony.Mms.EXPIRY),
                messageClass = cursor.readNullableString(Telephony.Mms.MESSAGE_CLASS),
                messageTypePdu = cursor.readNullableInt(Telephony.Mms.MESSAGE_TYPE),
                mmsVersion = cursor.readNullableInt(Telephony.Mms.MMS_VERSION),
                messageSize = cursor.readNullableLong(Telephony.Mms.MESSAGE_SIZE),
                priority = cursor.readNullableInt(Telephony.Mms.PRIORITY),
                readReport = cursor.readNullableInt(Telephony.Mms.READ_REPORT),
                reportAllowed = cursor.readNullableInt(Telephony.Mms.REPORT_ALLOWED),
                responseStatus = cursor.readNullableInt(Telephony.Mms.RESPONSE_STATUS),
                status = cursor.readNullableInt(Telephony.Mms.STATUS),
                transactionId = cursor.readNullableString(Telephony.Mms.TRANSACTION_ID),
                deliveryReport = cursor.readNullableInt(Telephony.Mms.DELIVERY_REPORT),
                locked = cursor.readIntOrDefault(Telephony.Mms.LOCKED, 0),
                subId = cursor.readIntOrDefault(Telephony.Mms.SUBSCRIPTION_ID, -1),
                creatorPackage = cursor.readNullableString(Telephony.Mms.CREATOR),
                textOnly = cursor.readIntOrDefault(Telephony.Mms.TEXT_ONLY, 0),
            )
        } ?: throw IOException("Unable to query MMS PDU row $providerMmsId from TelephonyProvider")

        val addresses = contentResolver.query(
            MmsUris.addrUriForMessage(providerMmsId),
            null,
            null,
            null,
            null,
        )?.use { addrCursor ->
            val list = ArrayList<VaultMmsAddrEntity>(addrCursor.count.coerceAtLeast(0))
            while (addrCursor.moveToNext()) {
                val addr = addrCursor.readStringOrEmpty(Telephony.Mms.Addr.ADDRESS)
                if (addr.isNotBlank()) {
                    list.add(
                        VaultMmsAddrEntity(
                            messageId = localMessageId,
                            address = addr,
                            addrType = addrCursor.readIntOrDefault(Telephony.Mms.Addr.TYPE, MMS_ADDR_TYPE_FROM),
                            charset = addrCursor.readIntOrDefault(Telephony.Mms.Addr.CHARSET, UTF8_MIB_ENUM),
                            contactId = addrCursor.readNullableLong(Telephony.Mms.Addr.CONTACT_ID),
                        ),
                    )
                }
            }
            list
        } ?: emptyList()

        val rawParts = contentResolver.query(
            MmsUris.partUriForMessage(providerMmsId),
            null,
            null,
            null,
            "${Telephony.Mms.Part.SEQ} ASC, ${BaseColumns._ID} ASC",
        )?.use { partCursor ->
            val list = ArrayList<RawProviderPart>(partCursor.count.coerceAtLeast(0))
            while (partCursor.moveToNext()) {
                list.add(
                    RawProviderPart(
                        partId = partCursor.getLong(partCursor.getColumnIndexOrThrow(BaseColumns._ID)),
                        seq = partCursor.readIntOrDefault(Telephony.Mms.Part.SEQ, 0),
                        contentType = partCursor.readNullableString(Telephony.Mms.Part.CONTENT_TYPE)
                            ?: DEFAULT_OCTET_STREAM,
                        name = partCursor.readNullableString(Telephony.Mms.Part.NAME),
                        charset = partCursor.readNullableInt(Telephony.Mms.Part.CHARSET),
                        contentDisposition = partCursor.readNullableString(Telephony.Mms.Part.CONTENT_DISPOSITION),
                        fileName = partCursor.readNullableString(Telephony.Mms.Part.FILENAME),
                        contentId = partCursor.readNullableString(Telephony.Mms.Part.CONTENT_ID),
                        contentLocation = partCursor.readNullableString(Telephony.Mms.Part.CONTENT_LOCATION),
                        contentTypeStart = partCursor.readNullableInt(Telephony.Mms.Part.CT_START),
                        contentTypeType = partCursor.readNullableString(Telephony.Mms.Part.CT_TYPE),
                        inlineText = partCursor.readNullableString(Telephony.Mms.Part.TEXT),
                        dataPath = partCursor.readNullableString(Telephony.Mms.Part._DATA),
                    ),
                )
            }
            list
        }?.sortedWith(compareBy<RawProviderPart>({ it.seq }, { it.partId })) ?: emptyList()

        var binaryAttachmentCount = 0
        val partEntities = rawParts.map { raw ->
            val hasBinaryData = !raw.dataPath.isNullOrBlank() ||
                (!isPresentationOrPlainTextType(raw.contentType) && raw.inlineText == null)

            if (hasBinaryData) {
                val inputStream = openMmsPartStream(raw.partId, raw.dataPath)
                    ?: throw IOException(
                        "Unable to open MMS attachment stream for part ${raw.partId} (mmsId=$providerMmsId)",
                    )
                val relPath = "msg_${localMessageId}/mms_${providerMmsId}_part_${raw.partId}_${UUID.randomUUID()}.enc"
                val aad = vaultMediaCryptoEngine.buildPartAssociatedData(
                    conversationKey = conversationKey,
                    partIdentifier = relPath,
                    contentType = raw.contentType,
                )
                val encrypted = inputStream.use { stream ->
                    vaultMediaCryptoEngine.encryptAndFlushToDisk(
                        plaintextSource = stream,
                        relativePath = relPath,
                        associatedData = aad,
                    )
                }
                stagedBlobTracker.add(encrypted.relativePath)
                if (!isPresentationOrPlainTextType(raw.contentType)) {
                    binaryAttachmentCount++
                }
                VaultMmsPartEntity(
                    messageId = localMessageId,
                    originalPartId = raw.partId,
                    seq = raw.seq,
                    contentType = raw.contentType,
                    name = raw.name,
                    charset = raw.charset,
                    contentDisposition = raw.contentDisposition,
                    fileName = raw.fileName,
                    contentId = raw.contentId,
                    contentLocation = raw.contentLocation,
                    contentTypeStart = raw.contentTypeStart,
                    contentTypeType = raw.contentTypeType,
                    inlineText = raw.inlineText,
                    encryptedBlobRelativePath = encrypted.relativePath,
                    plaintextSha256Hex = encrypted.plaintextSha256Hex,
                    plaintextByteSize = encrypted.plaintextByteSize,
                )
            } else {
                val text = raw.inlineText.orEmpty()
                val (shaHex, byteLen) = CustodyMessageFingerprinter.sha256Utf8Hex(text)
                VaultMmsPartEntity(
                    messageId = localMessageId,
                    originalPartId = raw.partId,
                    seq = raw.seq,
                    contentType = raw.contentType,
                    name = raw.name,
                    charset = raw.charset,
                    contentDisposition = raw.contentDisposition,
                    fileName = raw.fileName,
                    contentId = raw.contentId,
                    contentLocation = raw.contentLocation,
                    contentTypeStart = raw.contentTypeStart,
                    contentTypeType = raw.contentTypeType,
                    inlineText = raw.inlineText,
                    encryptedBlobRelativePath = null,
                    plaintextSha256Hex = shaHex,
                    plaintextByteSize = byteLen,
                )
            }
        }

        return MmsVaultSnapshot(
            pdu = pdu,
            addresses = addresses,
            parts = partEntities,
            attachmentCount = binaryAttachmentCount,
        )
    }

    private fun openMmsPartStream(partId: Long, dataPath: String?): InputStream? {
        val partUri = MmsUris.singlePartUri(partId)
        val resolverStream = runCatching { contentResolver.openInputStream(partUri) }.getOrNull()
        if (resolverStream != null) {
            return resolverStream
        }
        if (!dataPath.isNullOrBlank()) {
            val file = File(dataPath)
            if (file.exists() && file.isFile) {
                return FileInputStream(file)
            }
        }
        return null
    }

    private fun rematerializeSmsToProvider(
        envelope: VaultSmsEnvelopeEntity,
        targetThreadId: Long,
    ): Long {
        val values = ContentValues().apply {
            put(Telephony.Sms.ADDRESS, envelope.address)
            put(Telephony.Sms.BODY, envelope.body)
            put(Telephony.Sms.DATE, envelope.dateEpochMillis)
            put(Telephony.Sms.DATE_SENT, envelope.dateSentEpochMillis)
            put(Telephony.Sms.READ, envelope.readFlag)
            put(Telephony.Sms.SEEN, envelope.seen)
            put(Telephony.Sms.STATUS, envelope.statusCode)
            put(Telephony.Sms.TYPE, envelope.messageType)
            put(Telephony.Sms.LOCKED, envelope.locked)
            put(Telephony.Sms.ERROR_CODE, envelope.errorCode)
            put(Telephony.Sms.SUBSCRIPTION_ID, envelope.subId)
            if (targetThreadId > 0L) {
                put(Telephony.Sms.THREAD_ID, targetThreadId)
            }
            envelope.person?.let { put(Telephony.Sms.PERSON, it) }
            envelope.protocolCode?.let { put(Telephony.Sms.PROTOCOL, it) }
            envelope.replyPathPresent?.let { put(Telephony.Sms.REPLY_PATH_PRESENT, it) }
            envelope.subject?.let { put(Telephony.Sms.SUBJECT, it) }
            envelope.serviceCenter?.let { put(Telephony.Sms.SERVICE_CENTER, it) }
            envelope.creatorPackage?.let { put(Telephony.Sms.CREATOR, it) }
        }
        providerMutationCount.incrementAndGet()
        val insertedUri = contentResolver.insert(Telephony.Sms.CONTENT_URI, values)
            ?: throw IOException("Failed to insert unvaulted SMS row into TelephonyProvider")
        return ContentUris.parseId(insertedUri)
    }

    private fun rematerializeMmsToProvider(
        conversationKey: String,
        pdu: VaultMmsPduEntity,
        addresses: List<VaultMmsAddrEntity>,
        parts: List<VaultMmsPartEntity>,
        targetThreadId: Long,
    ): Pair<Long, Int> {
        val pduValues = ContentValues().apply {
            // Convert normalized millisecond EpochMillis back to whole epoch seconds for content://mms
            putMmsDate(EpochMillis(pdu.dateEpochMillis))
            putMmsDateSent(EpochMillis(pdu.dateSentEpochMillis))
            put(Telephony.Mms.MESSAGE_BOX, pdu.messageBox)
            put(Telephony.Mms.READ, pdu.readFlag)
            put(Telephony.Mms.SEEN, pdu.seen)
            put(Telephony.Mms.LOCKED, pdu.locked)
            put(Telephony.Mms.SUBSCRIPTION_ID, pdu.subId)
            put(Telephony.Mms.TEXT_ONLY, pdu.textOnly)
            if (targetThreadId > 0L) {
                put(Telephony.Mms.THREAD_ID, targetThreadId)
            }
            pdu.mmsMessageId?.let { put(Telephony.Mms.MESSAGE_ID, it) }
            pdu.subject?.let { put(Telephony.Mms.SUBJECT, it) }
            pdu.subjectCharset?.let { put(Telephony.Mms.SUBJECT_CHARSET, it) }
            pdu.contentType?.let { put(Telephony.Mms.CONTENT_TYPE, it) }
            pdu.contentLocation?.let { put(Telephony.Mms.CONTENT_LOCATION, it) }
            pdu.expiry?.let { put(Telephony.Mms.EXPIRY, it) }
            pdu.messageClass?.let { put(Telephony.Mms.MESSAGE_CLASS, it) }
            pdu.messageTypePdu?.let { put(Telephony.Mms.MESSAGE_TYPE, it) }
            pdu.mmsVersion?.let { put(Telephony.Mms.MMS_VERSION, it) }
            pdu.messageSize?.let { put(Telephony.Mms.MESSAGE_SIZE, it) }
            pdu.priority?.let { put(Telephony.Mms.PRIORITY, it) }
            pdu.readReport?.let { put(Telephony.Mms.READ_REPORT, it) }
            pdu.reportAllowed?.let { put(Telephony.Mms.REPORT_ALLOWED, it) }
            pdu.responseStatus?.let { put(Telephony.Mms.RESPONSE_STATUS, it) }
            pdu.status?.let { put(Telephony.Mms.STATUS, it) }
            pdu.transactionId?.let { put(Telephony.Mms.TRANSACTION_ID, it) }
            pdu.deliveryReport?.let { put(Telephony.Mms.DELIVERY_REPORT, it) }
            pdu.creatorPackage?.let { put(Telephony.Mms.CREATOR, it) }
        }

        providerMutationCount.incrementAndGet()
        val pduUri = contentResolver.insert(Telephony.Mms.CONTENT_URI, pduValues)
            ?: throw IOException("Failed to insert unvaulted MMS PDU into TelephonyProvider")
        val newMmsId = ContentUris.parseId(pduUri)

        val addrUri = MmsUris.addrUriForMessage(newMmsId)
        for (addr in addresses) {
            val addrValues = ContentValues().apply {
                put(Telephony.Mms.Addr.MSG_ID, newMmsId)
                put(Telephony.Mms.Addr.ADDRESS, addr.address)
                put(Telephony.Mms.Addr.TYPE, addr.addrType)
                put(Telephony.Mms.Addr.CHARSET, addr.charset)
                addr.contactId?.let { put(Telephony.Mms.Addr.CONTACT_ID, it) }
            }
            providerMutationCount.incrementAndGet()
            contentResolver.insert(addrUri, addrValues)
                ?: throw IOException("Failed to insert unvaulted MMS Addr row for mmsId=$newMmsId")
        }

        val partUri = MmsUris.partUriForMessage(newMmsId)
        var restoredBinaryAttachments = 0
        for (part in parts) {
            val partValues = ContentValues().apply {
                put(Telephony.Mms.Part.MSG_ID, newMmsId)
                put(Telephony.Mms.Part.SEQ, part.seq)
                put(Telephony.Mms.Part.CONTENT_TYPE, part.contentType)
                part.name?.let { put(Telephony.Mms.Part.NAME, it) }
                part.charset?.let { put(Telephony.Mms.Part.CHARSET, it) }
                part.contentDisposition?.let { put(Telephony.Mms.Part.CONTENT_DISPOSITION, it) }
                part.fileName?.let { put(Telephony.Mms.Part.FILENAME, it) }
                part.contentId?.let { put(Telephony.Mms.Part.CONTENT_ID, it) }
                part.contentLocation?.let { put(Telephony.Mms.Part.CONTENT_LOCATION, it) }
                part.contentTypeStart?.let { put(Telephony.Mms.Part.CT_START, it) }
                part.contentTypeType?.let { put(Telephony.Mms.Part.CT_TYPE, it) }
                part.inlineText?.let { put(Telephony.Mms.Part.TEXT, it) }
            }
            providerMutationCount.incrementAndGet()
            val insertedPartUri = contentResolver.insert(partUri, partValues)
                ?: throw IOException("Failed to insert unvaulted MMS Part row for mmsId=$newMmsId")
            val newPartId = ContentUris.parseId(insertedPartUri)

            val relPath = part.encryptedBlobRelativePath
            if (relPath != null) {
                val singlePartUri = MmsUris.singlePartUri(newPartId)
                val aad = vaultMediaCryptoEngine.buildPartAssociatedData(
                    conversationKey = conversationKey,
                    partIdentifier = relPath,
                    contentType = part.contentType,
                )
                providerMutationCount.incrementAndGet()
                val outStream = contentResolver.openOutputStream(singlePartUri)
                    ?: throw IOException("Failed to open MMS Part output stream for partId=$newPartId")
                outStream.use { dest ->
                    vaultMediaCryptoEngine.decryptAndVerifyToStream(
                        relativePath = relPath,
                        associatedData = aad,
                        expectedSha256Hex = part.plaintextSha256Hex,
                        destination = dest,
                    )
                }
                if (!isPresentationOrPlainTextType(part.contentType)) {
                    restoredBinaryAttachments++
                }
            }
        }

        return newMmsId to restoredBinaryAttachments
    }

    private fun deleteSmsFromProvider(providerSmsId: Long): Int {
        providerMutationCount.incrementAndGet()
        val uri = ContentUris.withAppendedId(Telephony.Sms.CONTENT_URI, providerSmsId)
        return contentResolver.delete(uri, null, null)
    }

    private fun deleteMmsFromProvider(providerMmsId: Long): Int {
        // Query any direct _data file paths on part rows first so local/test providers that store
        // attachments on disk without unlinking on delete leave zero cleartext file residue.
        val partUri = MmsUris.partUriForMessage(providerMmsId)
        val dataFilesToCleanup = mutableListOf<File>()
        runCatching {
            contentResolver.query(
                partUri,
                arrayOf(BaseColumns._ID, Telephony.Mms.Part._DATA),
                null,
                null,
                null,
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val path = cursor.readNullableString(Telephony.Mms.Part._DATA)
                    if (!path.isNullOrBlank()) {
                        dataFilesToCleanup.add(File(path))
                    }
                }
            }
        }

        var deleted = 0
        providerMutationCount.incrementAndGet()
        deleted += runCatching { contentResolver.delete(partUri, null, null) }.getOrDefault(0)
        providerMutationCount.incrementAndGet()
        deleted += runCatching {
            contentResolver.delete(MmsUris.addrUriForMessage(providerMmsId), null, null)
        }.getOrDefault(0)
        providerMutationCount.incrementAndGet()
        deleted += contentResolver.delete(
            ContentUris.withAppendedId(Telephony.Mms.CONTENT_URI, providerMmsId),
            null,
            null,
        )

        dataFilesToCleanup.forEach { file ->
            runCatching { if (file.exists()) file.delete() }
        }
        return deleted
    }

    private fun resolveOrFallbackThreadId(
        addresses: List<String>,
        fallbackThreadId: Long,
    ): Long {
        val recipients = addresses.map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        if (recipients.isEmpty()) return fallbackThreadId
        val resolved = runCatching {
            Telephony.Threads.getOrCreateThreadId(context, recipients)
        }.getOrNull()
        return if (resolved != null && resolved > 0L) resolved else fallbackThreadId
    }

    private data class MmsAddrInspection(
        val primaryAddress: String,
        val allAddresses: List<CustodyMmsAddressInput>,
    )

    private fun inspectMmsAddresses(mmsId: Long, messageBox: Int): MmsAddrInspection {
        val list = mutableListOf<CustodyMmsAddressInput>()
        contentResolver.query(
            MmsUris.addrUriForMessage(mmsId),
            arrayOf(Telephony.Mms.Addr.TYPE, Telephony.Mms.Addr.ADDRESS),
            null,
            null,
            null,
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                val type = cursor.readIntOrDefault(Telephony.Mms.Addr.TYPE, MMS_ADDR_TYPE_FROM)
                val addr = cursor.readStringOrEmpty(Telephony.Mms.Addr.ADDRESS)
                if (addr.isNotBlank() && !addr.equals("insert-address-token", ignoreCase = true)) {
                    list.add(CustodyMmsAddressInput(type = type, address = addr))
                }
            }
        }
        val preferred = if (messageBox == Telephony.Mms.MESSAGE_BOX_INBOX) {
            list.firstOrNull { it.type == MMS_ADDR_TYPE_FROM } ?: list.firstOrNull()
        } else {
            list.firstOrNull { it.type != MMS_ADDR_TYPE_FROM } ?: list.firstOrNull()
        }
        return MmsAddrInspection(
            primaryAddress = preferred?.address.orEmpty(),
            allAddresses = list,
        )
    }

    private data class MmsPartsSyncInspection(
        val textPreview: String,
        val attachmentCount: Int,
        val partDigests: List<CustodyMmsPartDigestInput>,
    )

    private fun inspectMmsPartsForSync(mmsId: Long): MmsPartsSyncInspection {
        val rows = mutableListOf<RawProviderPart>()
        contentResolver.query(
            MmsUris.partUriForMessage(mmsId),
            arrayOf(
                BaseColumns._ID,
                Telephony.Mms.Part.SEQ,
                Telephony.Mms.Part.CONTENT_TYPE,
                Telephony.Mms.Part.TEXT,
                Telephony.Mms.Part.FILENAME,
                Telephony.Mms.Part.NAME,
                Telephony.Mms.Part.CONTENT_LOCATION,
                Telephony.Mms.Part._DATA,
            ),
            null,
            null,
            "${Telephony.Mms.Part.SEQ} ASC, ${BaseColumns._ID} ASC",
        )?.use { cursor ->
            while (cursor.moveToNext()) {
                rows.add(
                    RawProviderPart(
                        partId = cursor.getLong(cursor.getColumnIndexOrThrow(BaseColumns._ID)),
                        seq = cursor.readIntOrDefault(Telephony.Mms.Part.SEQ, 0),
                        contentType = cursor.readNullableString(Telephony.Mms.Part.CONTENT_TYPE)
                            ?: DEFAULT_OCTET_STREAM,
                        name = cursor.readNullableString(Telephony.Mms.Part.NAME),
                        charset = null,
                        contentDisposition = null,
                        fileName = cursor.readNullableString(Telephony.Mms.Part.FILENAME),
                        contentId = null,
                        contentLocation = cursor.readNullableString(Telephony.Mms.Part.CONTENT_LOCATION),
                        contentTypeStart = null,
                        contentTypeType = null,
                        inlineText = cursor.readNullableString(Telephony.Mms.Part.TEXT),
                        dataPath = cursor.readNullableString(Telephony.Mms.Part._DATA),
                    ),
                )
            }
        }

        val ordered = rows.sortedWith(compareBy<RawProviderPart>({ it.seq }, { it.partId }))
        val textSnippets = mutableListOf<String>()
        var attachments = 0
        val digests = ordered.map { row ->
            val ctNorm = row.contentType.trim().lowercase(Locale.ROOT)
            if (ctNorm == "text/plain" && !row.inlineText.isNullOrBlank()) {
                textSnippets.add(row.inlineText)
            }
            if (!isPresentationOrPlainTextType(ctNorm)) {
                attachments++
            }
            val coalescedFileName = row.fileName?.takeIf { it.isNotBlank() }
                ?: row.name?.takeIf { it.isNotBlank() }
                ?: row.contentLocation.orEmpty()

            val (shaHex, byteLen) = hashPartForSync(row)
            CustodyMmsPartDigestInput(
                contentType = ctNorm,
                fileName = coalescedFileName,
                byteSize = byteLen,
                payloadSha256Hex = shaHex,
            )
        }

        return MmsPartsSyncInspection(
            textPreview = textSnippets.joinToString(" ").trim(),
            attachmentCount = attachments,
            partDigests = digests,
        )
    }

    private fun hashPartForSync(part: RawProviderPart): Pair<String, Long> {
        val hasBinary = !part.dataPath.isNullOrBlank() ||
            (!isPresentationOrPlainTextType(part.contentType) && part.inlineText == null)
        if (hasBinary) {
            val stream = openMmsPartStream(part.partId, part.dataPath)
            if (stream != null) {
                stream.use { input ->
                    val digest = MessageDigest.getInstance("SHA-256")
                    val buf = ByteArray(16_384)
                    var total = 0L
                    while (true) {
                        val r = input.read(buf)
                        if (r < 0) break
                        if (r == 0) continue
                        digest.update(buf, 0, r)
                        total += r
                    }
                    val hex = digest.digest().joinToString("") { "%02x".format(it) }
                    return hex to total
                }
            }
        }
        return CustodyMessageFingerprinter.sha256Utf8Hex(part.inlineText.orEmpty())
    }

    private data class RawProviderPart(
        val partId: Long,
        val seq: Int,
        val contentType: String,
        val name: String?,
        val charset: Int?,
        val contentDisposition: String?,
        val fileName: String?,
        val contentId: String?,
        val contentLocation: String?,
        val contentTypeStart: Int?,
        val contentTypeType: String?,
        val inlineText: String?,
        val dataPath: String?,
    )

    companion object {
        const val TRASH_RETENTION_DAYS: Long = 30L
        const val TRASH_RETENTION_WINDOW_MILLIS: Long =
            TRASH_RETENTION_DAYS * RetentionPolicy.MILLIS_PER_DAY

        private const val MAX_PREVIEW_CHARS = 240
        private const val SQLITE_BIND_CHUNK_SIZE = 500
        private const val MMS_ADDR_TYPE_FROM = 137
        private const val UTF8_MIB_ENUM = 106
        private const val DEFAULT_OCTET_STREAM = "application/octet-stream"

        private val SMS_SYNC_PROJECTION = arrayOf(
            BaseColumns._ID,
            Telephony.Sms.THREAD_ID,
            Telephony.Sms.ADDRESS,
            Telephony.Sms.BODY,
            Telephony.Sms.DATE,
            Telephony.Sms.DATE_SENT,
            Telephony.Sms.READ,
            Telephony.Sms.SUBSCRIPTION_ID,
            Telephony.Sms.TYPE,
        )

        private val MMS_SYNC_PROJECTION = arrayOf(
            BaseColumns._ID,
            Telephony.Mms.THREAD_ID,
            Telephony.Mms.DATE,
            Telephony.Mms.DATE_SENT,
            Telephony.Mms.READ,
            Telephony.Mms.SUBSCRIPTION_ID,
            Telephony.Mms.MESSAGE_BOX,
            Telephony.Mms.MESSAGE_ID,
            Telephony.Mms.SUBJECT,
        )

        internal fun isPresentationOrPlainTextType(contentType: String): Boolean {
            val norm = contentType.trim().lowercase(Locale.ROOT)
            return norm == "application/smil" || norm == "text/plain"
        }

        internal fun formatRelativeTimeLabel(timestampMs: Long, nowMs: Long): String {
            val deltaMs = (nowMs - timestampMs).coerceAtLeast(0L)
            val days = deltaMs / RetentionPolicy.MILLIS_PER_DAY
            val hours = deltaMs / (60L * 60L * 1_000L)
            val minutes = deltaMs / (60L * 1_000L)
            return when {
                days == 1L -> "Yesterday"
                days > 1L -> "$days days ago"
                hours >= 1L -> "${hours}h ago"
                minutes >= 1L -> "${minutes}m ago"
                else -> "Just now"
            }
        }
    }
}

/**
 * `ContentObserver` watching `content://mms-sms`, `content://sms`, and `content://mms` so external
 * or system provider changes sync into `message_meta` while preserving Recycle Bin tombstones and
 * strictly exempting Private Vault chats (`Requirement 7`, `Acceptance Criterion 4`).
 */
class TelephonySyncContentObserver(
    private val contentResolver: ContentResolver,
    private val custodyRepository: DualModeCustodyRepository,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    handler: Handler = Handler(Looper.getMainLooper()),
) : ContentObserver(handler) {

    @Volatile
    private var isRegistered = false

    fun register() {
        if (isRegistered) return
        contentResolver.registerContentObserver(Telephony.MmsSms.CONTENT_URI, true, this)
        contentResolver.registerContentObserver(Telephony.Sms.CONTENT_URI, true, this)
        contentResolver.registerContentObserver(Telephony.Mms.CONTENT_URI, true, this)
        isRegistered = true
    }

    fun unregister() {
        if (!isRegistered) return
        runCatching { contentResolver.unregisterContentObserver(this) }
        isRegistered = false
    }

    override fun onChange(selfChange: Boolean) {
        onChange(selfChange, null)
    }

    override fun onChange(selfChange: Boolean, uri: Uri?) {
        scope.launch {
            custodyRepository.syncFromTelephonyProvider()
        }
    }
}

private fun DualModeMessageMetaEntity.toTrashedItemSummary(nowEpochMillis: Long): TrashedItemSummary {
    val trashedAt = trashedAtEpochMillis ?: updatedAtEpochMillis
    val purgeAfter = purgeAfterEpochMillis
        ?: (trashedAt + DualModeCustodyRepository.TRASH_RETENTION_WINDOW_MILLIS)
    return TrashedItemSummary(
        messageId = messageId,
        conversationKey = conversationKey,
        displayTitle = displayTitle,
        relativeTimeLabel = DualModeCustodyRepository.formatRelativeTimeLabel(
            timestampMs = trashedAt,
            nowMs = nowEpochMillis,
        ),
        previewSnippet = previewSnippet,
        protocol = if (protocol == MessageProtocol.MMS.name) MessageProtocol.MMS else MessageProtocol.SMS,
        attachmentCount = attachmentCount,
        trashedAtEpochMillis = trashedAt,
        purgeAfterEpochMillis = purgeAfter,
    )
}

private fun List<DualModeMessageMetaEntity>.toVaultThreadSummaries(): List<VaultThreadSummary> =
    groupBy { it.conversationKey }
        .map { (conversationKey, items) ->
            val newest = items.maxBy { it.receivedAtEpochMillis }
            VaultThreadSummary(
                conversationKey = conversationKey,
                displayTitle = newest.displayTitle,
                previewSnippet = newest.previewSnippet,
                messageCount = items.size,
                mmsAttachmentCount = items.sumOf { it.attachmentCount },
                lastMessageAtEpochMillis = newest.receivedAtEpochMillis,
            )
        }
        .sortedByDescending { it.lastMessageAtEpochMillis }

private fun Cursor.readNullableString(columnName: String): String? {
    val idx = getColumnIndex(columnName)
    if (idx < 0 || isNull(idx)) return null
    return getString(idx)
}

private fun Cursor.readStringOrEmpty(columnName: String): String =
    readNullableString(columnName).orEmpty()

private fun Cursor.readNullableInt(columnName: String): Int? {
    val idx = getColumnIndex(columnName)
    if (idx < 0 || isNull(idx)) return null
    return getInt(idx)
}

private fun Cursor.readIntOrDefault(columnName: String, defaultValue: Int): Int =
    readNullableInt(columnName) ?: defaultValue

private fun Cursor.readNullableLong(columnName: String): Long? {
    val idx = getColumnIndex(columnName)
    if (idx < 0 || isNull(idx)) return null
    return getLong(idx)
}

private fun Cursor.readLongOrDefault(columnName: String, defaultValue: Long): Long =
    readNullableLong(columnName) ?: defaultValue
