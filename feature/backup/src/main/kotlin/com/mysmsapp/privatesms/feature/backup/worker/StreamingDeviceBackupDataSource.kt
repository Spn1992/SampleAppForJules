@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.backup.worker

import android.content.Context
import android.provider.Telephony
import com.mysmsapp.privatesms.core.database.ArchivedMmsAddrEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPartEntity
import com.mysmsapp.privatesms.core.database.ArchivedMmsPduEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.EpochMillis
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.feature.backup.BackupDeviceDataReader
import com.mysmsapp.privatesms.feature.backup.BackupSettingsAllowlist
import com.mysmsapp.privatesms.feature.backup.BlockRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.ConversationNotificationPreferenceBackupRecord
import com.mysmsapp.privatesms.feature.backup.CustomFolderBackupRecord
import com.mysmsapp.privatesms.feature.backup.KeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.MmsMessageBackupSource
import com.mysmsapp.privatesms.feature.backup.MmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.PassbookCategoryOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookLocalMetadataBackupCodec
import com.mysmsapp.privatesms.feature.backup.PassbookManualCashExpenseBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookMonthlyBudgetBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionAnnotationBackupRecord
import com.mysmsapp.privatesms.feature.backup.PassbookTransactionOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsBackupRecord
import com.mysmsapp.privatesms.feature.backup.PendingScheduledSmsPartBackupRecord
import com.mysmsapp.privatesms.feature.backup.SavedOfferBookmarkBackupRecord
import com.mysmsapp.privatesms.feature.backup.ScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.SingleMessageOverrideBackupRecord
import com.mysmsapp.privatesms.feature.backup.SmsRecordWithThread
import com.mysmsapp.privatesms.feature.backup.StarredMessageBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupDataSource
import com.mysmsapp.privatesms.feature.backup.ThreadTriageStateBackupRecord
import com.mysmsapp.privatesms.feature.backup.TrustedSenderBackupRecord
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsBackupSource
import com.mysmsapp.privatesms.feature.backup.VaultTrashMmsPartBackupSource
import com.mysmsapp.privatesms.feature.backup.toFinanceTransactionRecord
import com.mysmsapp.privatesms.feature.backup.toKeywordSortingRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.toReminderRecord
import com.mysmsapp.privatesms.feature.backup.toScopedSenderRuleBackupRecord
import com.mysmsapp.privatesms.feature.backup.toSenderRuleRecord
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import java.util.concurrent.ConcurrentLinkedQueue

@Suppress("TooManyFunctions")
internal class StreamingDeviceBackupDataSource(
    private val context: Context,
    private val database: PrivateSmsDatabase,
    private val providerGateway: TelephonyProviderGateway?,
    private val attachmentCrypto: TinkStreamingAttachmentCrypto?,
    override val createdAtEpochMs: Long,
) : StreamingBackupDataSource {
    private val openResources = ConcurrentLinkedQueue<AutoCloseable>()
    private val currentBatchSmsCustomFolders = HashMap<Long, String>()
    private val currentBatchSmsThreadIds = HashMap<Long, Long>()
    private val reminderSourceMessageIds = HashMap<String, Long>()
    private val addressNormalizer = SenderAddressNormalizer()
    private val hiddenMetasByProtocol: Pair<List<MessageMetaEntity>, List<MessageMetaEntity>> by lazy {
        loadHiddenMetasPartitioned(database, HIDDEN_PAGE_SIZE)
    }

    override val settings: Map<String, String> by lazy {
        runBlocking {
            val dao = database.appMetadataDao()
            val collected = LinkedHashMap<String, String>()
            for (key in BackupSettingsAllowlist.ALLOWED_KEYS) {
                val value = dao.getByKey(key)?.metadataValue
                if (value != null) {
                    collected[key] = value
                }
            }
            collectDynamicSimSignatureSettings(database, collected)
            BackupSettingsAllowlist.filterAllowed(collected)
        }
    }

    override fun close() {
        currentBatchSmsCustomFolders.clear()
        currentBatchSmsThreadIds.clear()
        reminderSourceMessageIds.clear()
        while (true) {
            val resource = openResources.poll() ?: break
            runCatching { resource.close() }
        }
    }

    override fun smsMessages(): Sequence<SmsMessageRecord> {
        val stream =
            BackupDeviceDataReader.openTelephonySmsStreamWithThreadId(context.contentResolver).also {
                openResources.add(it)
            }
        return stream
            .asSequence()
            .chunked(SMS_AUDIT_BATCH_SIZE)
            .flatMap { batch ->
                enrichSmsBatchWithAudits(database, batch, currentBatchSmsCustomFolders, currentBatchSmsThreadIds)
            }
    }

    override fun smsCustomFolderName(providerMessageId: Long): String? = currentBatchSmsCustomFolders[providerMessageId]

    override fun smsThreadId(providerMessageId: Long): Long? = currentBatchSmsThreadIds[providerMessageId]

    override fun mmsMessages(): Sequence<MmsMessageBackupSource> {
        val gateway = providerGateway ?: return emptySequence()
        val stream = gateway.openMmsRecordStream().also { openResources.add(it) }
        return stream.asSequence().map { record ->
            record.toBackupSource(gateway)
        }
    }

    override fun senderRules(): Sequence<SenderRuleRecord> =
        runBlocking {
            database.scopedMoveRuleDao().getAllRules().map { it.toSenderRuleRecord() }
        }.asSequence()

    override fun scopedSenderRules(): Sequence<ScopedSenderRuleBackupRecord> =
        runBlocking {
            database.scopedMoveRuleDao().getAllRules().map { it.toScopedSenderRuleBackupRecord() }
        }.asSequence()

    override fun blockRules(): Sequence<BlockRuleBackupRecord> =
        runBlocking {
            database.blockRuleDao().getAllRules().map { entity ->
                BlockRuleBackupRecord(
                    ruleId = entity.ruleId,
                    ruleType = entity.ruleType,
                    pattern = entity.pattern,
                    normalizedPattern = entity.normalizedPattern,
                    createdAtEpochMillis = entity.createdAtEpochMillis,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                )
            }
        }.asSequence()

    override fun keywordSortingRules(): Sequence<KeywordSortingRuleBackupRecord> =
        runBlocking {
            database.keywordSortingRuleDao().getAllSnapshot().map { it.toKeywordSortingRuleBackupRecord() }
        }.asSequence()

    override fun customFolders(): Sequence<CustomFolderBackupRecord> =
        runBlocking {
            database.customFolderDao().getAllFolders().map { entity ->
                CustomFolderBackupRecord(
                    folderId = entity.folderId,
                    displayName = entity.displayName,
                    normalizedName = entity.normalizedName,
                    createdAtEpochMillis = entity.createdAtEpochMillis,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                )
            }
        }.asSequence()

    override fun starredMessages(): Sequence<StarredMessageBackupRecord> =
        runBlocking {
            database.starredMessageDao().getStarredMessageIds().map { messageId ->
                StarredMessageBackupRecord(
                    messageId = messageId,
                    starredAtEpochMillis = createdAtEpochMs,
                )
            }
        }.asSequence()

    override fun singleMessageOverrides(): Sequence<SingleMessageOverrideBackupRecord> =
        runBlocking {
            database.singleMessageOverrideDao().getAllOverrides().map { entity ->
                SingleMessageOverrideBackupRecord(
                    messageId = entity.messageId,
                    targetCategory = entity.targetCategory,
                    customFolderName = entity.customFolderName,
                    updatedAtEpochMs = entity.updatedAtEpochMs,
                )
            }
        }.asSequence()

    override fun threadTriageStates(): Sequence<ThreadTriageStateBackupRecord> =
        runBlocking {
            val entities = database.threadTriageStateDao().getAll()
            val hasThreadIdKeys = entities.any { it.threadKey.startsWith(THREAD_KEY_PREFIX) }
            val addressByThreadId =
                if (hasThreadIdKeys) {
                    loadSourceNormalizedAddressByThreadId(context)
                } else {
                    emptyMap()
                }
            entities.map { entity ->
                val normalizedAddressKey =
                    if (entity.threadKey.startsWith(THREAD_KEY_PREFIX)) {
                        entity.threadKey
                            .removePrefix(THREAD_KEY_PREFIX)
                            .toLongOrNull()
                            ?.let { addressByThreadId[it] }
                    } else {
                        null
                    }
                ThreadTriageStateBackupRecord(
                    threadKey = entity.threadKey,
                    isPinned = entity.isPinned,
                    pinnedAtMillis = entity.pinnedAtMillis,
                    isStarred = entity.isStarred,
                    isArchived = entity.isArchived,
                    isMuted = entity.isMuted,
                    updatedAtMillis = entity.updatedAtMillis,
                    normalizedAddressKey = normalizedAddressKey,
                )
            }
        }.asSequence()

    override fun conversationNotificationPreferences(): Sequence<ConversationNotificationPreferenceBackupRecord> =
        runBlocking {
            val entities =
                database
                    .conversationNotificationPreferenceDao()
                    .observeAll(limit = Int.MAX_VALUE)
                    .first()
            val hasThreadIdKeys = entities.any { it.threadKey.startsWith(THREAD_KEY_PREFIX) }
            val addressByThreadId =
                if (hasThreadIdKeys) {
                    loadSourceNormalizedAddressByThreadId(context)
                } else {
                    emptyMap()
                }
            entities.map { entity ->
                val normalizedAddressKey =
                    if (entity.threadKey.startsWith(THREAD_KEY_PREFIX)) {
                        entity.threadKey
                            .removePrefix(THREAD_KEY_PREFIX)
                            .toLongOrNull()
                            ?.let { addressByThreadId[it] }
                    } else {
                        null
                    }
                ConversationNotificationPreferenceBackupRecord(
                    threadKey = entity.threadKey,
                    alertLevel = entity.alertLevel,
                    isMuted = entity.isMuted,
                    soundUri = entity.soundUri,
                    vibrationEnabled = entity.vibrationEnabled,
                    bypassDnd = entity.bypassDnd,
                    customChannelId = entity.customChannelId,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                    normalizedAddressKey = normalizedAddressKey,
                )
            }
        }.asSequence()

    override fun pendingScheduledSms(): Sequence<PendingScheduledSmsBackupRecord> =
        runBlocking {
            database
                .scheduledMessageLedgerDao()
                .getAllWithParts()
                .filter { it.message.state == ScheduledMessageState.SCHEDULED.name }
                .map { withParts ->
                    val entity = withParts.message
                    val normalizedRecipient =
                        addressNormalizer.normalize(entity.recipientAddress).takeIf { it.isNotEmpty() }
                    PendingScheduledSmsBackupRecord(
                        scheduleUuid = entity.scheduleUuid,
                        conversationId = entity.conversationId,
                        recipientAddress = entity.recipientAddress,
                        recipientDisplayName = entity.recipientDisplayName,
                        bodyText = entity.bodyText,
                        subId = entity.subId,
                        simLabel = entity.simLabel,
                        scheduledForEpochMillis = entity.scheduledForEpochMillis,
                        exactAlarmGranted = entity.exactAlarmGranted,
                        state = entity.state,
                        attemptCount = entity.attemptCount,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        normalizedRecipientAddress = normalizedRecipient,
                        parts =
                            withParts.orderedParts.map { part ->
                                PendingScheduledSmsPartBackupRecord(
                                    partIndex = part.partIndex,
                                    totalParts = part.totalParts,
                                    charStartOffset = part.charStartOffset,
                                    charEndOffset = part.charEndOffset,
                                    state = part.state,
                                    requestCode = part.requestCode,
                                    attemptCount = part.attemptCount,
                                    createdAtEpochMillis = part.createdAtEpochMillis,
                                    updatedAtEpochMillis = part.updatedAtEpochMillis,
                                )
                            },
                    )
                }
        }.asSequence()

    override fun reminders(): Sequence<ReminderRecord> =
        runBlocking {
            val bundles =
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
            reminderSourceMessageIds.clear()
            for (bundle in bundles) {
                val srcId = bundle.reminder.sourceMessageId
                if (srcId != null && srcId > 0L) {
                    reminderSourceMessageIds[bundle.reminder.reminderId] = srcId
                }
            }
            bundles.map { it.toReminderRecord() }
        }.asSequence()

    override fun reminderSourceMessageId(reminderId: String): Long? = reminderSourceMessageIds[reminderId]

    override fun financeTransactions(): Sequence<FinanceTransactionRecord> =
        runBlocking {
            database.passbookDao().getTransactionsSnapshot().map { it.toFinanceTransactionRecord() }
        }.asSequence()

    override fun passbookTransactionOverrides(): Sequence<PassbookTransactionOverrideBackupRecord> =
        runBlocking {
            database.passbookDao().getOverridesSnapshot().map { entity ->
                PassbookTransactionOverrideBackupRecord(
                    transactionId = entity.transactionId,
                    overriddenState = entity.overriddenState?.name,
                    overriddenMerchantName = entity.overriddenMerchantName,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                )
            }
        }.asSequence()

    override fun passbookCategoryOverrides(): Sequence<PassbookCategoryOverrideBackupRecord> =
        runBlocking {
            database.passbookCategoryOverrideDao().getAllSnapshot().map { entity ->
                PassbookCategoryOverrideBackupRecord(
                    transactionId = entity.transactionId,
                    categoryName = entity.categoryName,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                )
            }
        }.asSequence()

    override fun trustedSenders(): Sequence<TrustedSenderBackupRecord> =
        runBlocking {
            database.trustedSenderDao().getAll().map { entity ->
                TrustedSenderBackupRecord(
                    trustedId = entity.trustedId,
                    displayAddress = entity.displayAddress,
                    normalizedAddress = entity.normalizedAddress,
                    note = entity.note,
                    createdAtEpochMillis = entity.createdAtEpochMillis,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                )
            }
        }.asSequence()

    override fun passbookMonthlyBudgets(): Sequence<PassbookMonthlyBudgetBackupRecord> =
        runBlocking {
            database.passbookMonthlyBudgetDao().getAllSnapshot().map { entity ->
                PassbookMonthlyBudgetBackupRecord(
                    scopeKey = entity.scopeKey,
                    yearMonth = entity.yearMonth,
                    limitPaise = entity.limitPaise,
                    dismissedAlertLevel = entity.dismissedAlertLevel,
                    updatedAtEpochMillis = entity.updatedAtEpochMillis,
                )
            }
        }.asSequence()

    override fun passbookManualCashExpenses(): Sequence<PassbookManualCashExpenseBackupRecord> =
        runBlocking {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataBackupCodec.METADATA_KEY_MANUAL_EXPENSES)
                    ?.metadataValue
            PassbookLocalMetadataBackupCodec.decodeManualCashExpenses(raw)
        }.asSequence()

    override fun passbookTransactionAnnotations(): Sequence<PassbookTransactionAnnotationBackupRecord> =
        runBlocking {
            val raw =
                database
                    .appMetadataDao()
                    .getByKey(PassbookLocalMetadataBackupCodec.METADATA_KEY_ANNOTATIONS)
                    ?.metadataValue
            PassbookLocalMetadataBackupCodec.decodeTransactionAnnotations(raw)
        }.asSequence()

    override fun savedOfferBookmarks(): Sequence<SavedOfferBookmarkBackupRecord> =
        runBlocking {
            database
                .extractedOfferDao()
                .getAllOffersSnapshot()
                .filter { it.isSaved }
                .map { entity ->
                    SavedOfferBookmarkBackupRecord(
                        offerId = entity.offerId,
                        sourceSmsId = entity.sourceSmsId,
                        senderAddress = entity.senderAddress,
                        merchantNormalized = entity.merchantNormalized,
                        merchantDisplayName = entity.merchantDisplayName,
                        couponCode = entity.couponCode,
                        discountSummary = entity.discountSummary,
                        expiryEpochMillis = entity.expiryEpochMillis,
                        confidence = entity.confidence,
                        status = entity.status,
                        sourceBodyPreview = entity.sourceBodyPreview,
                        receivedAtEpochMillis = entity.receivedAtEpochMillis,
                        createdAtEpochMillis = entity.createdAtEpochMillis,
                        updatedAtEpochMillis = entity.updatedAtEpochMillis,
                        category = entity.category,
                        isSaved = entity.isSaved,
                        savedAtEpochMillis = entity.savedAtEpochMillis,
                    )
                }
        }.asSequence()

    override fun vaultTrashSmsMessages(): Sequence<VaultTrashSmsRecord> =
        sequence {
            val dao = database.vaultTrashDao()
            val (smsMetas, _) = hiddenMetasByProtocol
            for (chunk in smsMetas.chunked(HIDDEN_PAGE_SIZE)) {
                val ids = chunk.map { it.messageMetaId }
                val envelopesById =
                    runBlocking { dao.getArchivedSmsByIds(ids) }
                        .associateBy { it.messageMetaId }
                for (meta in chunk) {
                    val envelope = envelopesById[meta.messageMetaId] ?: continue
                    yield(meta.toVaultTrashSmsRecord(envelope))
                }
            }
        }

    override fun vaultTrashMmsMessages(): Sequence<VaultTrashMmsBackupSource> =
        sequence {
            val dao = database.vaultTrashDao()
            val (_, mmsMetas) = hiddenMetasByProtocol
            for (chunk in mmsMetas.chunked(HIDDEN_PAGE_SIZE)) {
                val ids = chunk.map { it.messageMetaId }
                val (pdusById, addrsById, partsById) =
                    runBlocking {
                        Triple(
                            dao.getArchivedMmsPdusByIds(ids).associateBy { it.messageMetaId },
                            dao.getArchivedMmsAddrsByIds(ids).groupBy { it.messageMetaId },
                            dao.getArchivedMmsPartsByIds(ids).groupBy { it.messageMetaId },
                        )
                    }
                for (meta in chunk) {
                    val pdu = pdusById[meta.messageMetaId] ?: continue
                    val addrs = addrsById[meta.messageMetaId].orEmpty()
                    val parts = partsById[meta.messageMetaId].orEmpty()
                    yield(meta.toVaultTrashMmsBackupSource(pdu, addrs, parts, attachmentCrypto))
                }
            }
        }

    override fun vaultedThreads(): Sequence<VaultedThreadRecord> =
        runBlocking {
            database.vaultTrashDao().getAllVaultedThreads().map { it.toVaultedThreadRecord() }
        }.asSequence()

    override fun suppressionTombstones(): Sequence<SuppressionTombstoneRecord> =
        runBlocking {
            database.vaultTrashDao().getAllSuppressionTombstones().map { it.toSuppressionTombstoneRecord() }
        }.asSequence()

    companion object {
        private const val HIDDEN_PAGE_SIZE = 100
        private const val SMS_AUDIT_BATCH_SIZE = 250
        private const val THREAD_KEY_PREFIX = "thread:"
    }
}

private fun loadSourceNormalizedAddressByThreadId(context: Context): Map<Long, String> {
    val normalizer = SenderAddressNormalizer()
    val result = HashMap<Long, String>()
    runCatching {
        context.contentResolver
            .query(
                Telephony.Sms.CONTENT_URI,
                arrayOf(Telephony.Sms.THREAD_ID, Telephony.Sms.ADDRESS),
                null,
                null,
                null,
            )?.use { cursor ->
                val threadIdCol = cursor.getColumnIndex(Telephony.Sms.THREAD_ID)
                val addressCol = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                if (threadIdCol < 0 || addressCol < 0) return@use
                while (cursor.moveToNext()) {
                    if (cursor.isNull(threadIdCol) || cursor.isNull(addressCol)) continue
                    val threadId = cursor.getLong(threadIdCol)
                    if (threadId <= 0L || threadId in result) continue
                    val normalized = normalizer.normalize(cursor.getString(addressCol).orEmpty())
                    if (normalized.isNotEmpty()) {
                        result[threadId] = normalized
                    }
                }
            }
    }
    return result
}

private fun collectDynamicSimSignatureSettings(
    database: PrivateSmsDatabase,
    destination: MutableMap<String, String>,
) {
    runCatching {
        database.openHelper.readableDatabase
            .query(
                "SELECT metadata_key, metadata_value FROM app_metadata WHERE metadata_key LIKE ?",
                arrayOf("${BackupSettingsAllowlist.SIM_SIGNATURE_KEY_PREFIX}%"),
            ).use { cursor ->
                while (cursor.moveToNext()) {
                    val key = cursor.getString(0) ?: continue
                    val value = cursor.getString(1) ?: continue
                    if (BackupSettingsAllowlist.isAllowedKey(key)) {
                        destination[key] = value
                    }
                }
            }
    }
}

private fun loadHiddenMetasPartitioned(
    database: PrivateSmsDatabase,
    pageSize: Int,
): Pair<List<MessageMetaEntity>, List<MessageMetaEntity>> {
    val dao = database.vaultTrashDao()
    val smsMetas = ArrayList<MessageMetaEntity>()
    val mmsMetas = ArrayList<MessageMetaEntity>()
    var lastId = 0L
    while (true) {
        val page = runBlocking { dao.getHiddenMessageMetasPage(lastId, pageSize) }
        if (page.isEmpty()) break
        for (meta in page) {
            lastId = meta.messageMetaId
            when (meta.protocol) {
                MessageProtocol.SMS -> smsMetas.add(meta)
                MessageProtocol.MMS -> mmsMetas.add(meta)
            }
        }
        if (page.size < pageSize) break
    }
    return smsMetas to mmsMetas
}

private fun enrichSmsBatchWithAudits(
    database: PrivateSmsDatabase,
    batch: List<SmsRecordWithThread>,
    currentBatchCustomFolders: MutableMap<Long, String>,
    currentBatchThreadIds: MutableMap<Long, Long>,
): Sequence<SmsMessageRecord> {
    currentBatchCustomFolders.clear()
    currentBatchThreadIds.clear()
    for (item in batch) {
        val providerId = item.record.providerMessageId
        val threadId = item.threadId
        if (providerId != null && threadId != null) {
            currentBatchThreadIds[providerId] = threadId
        }
    }
    val messageIds = batch.mapNotNull { it.record.providerMessageId?.toString() }.distinct()
    val auditsByMessageId =
        if (messageIds.isEmpty()) {
            emptyMap()
        } else {
            runBlocking {
                database
                    .classificationAuditDao()
                    .getByMessageIds(messageIds)
                    .associateBy { it.messageId }
            }
        }
    return batch.asSequence().map { item ->
        val record = item.record
        val providerId = record.providerMessageId
        val audit = providerId?.let { auditsByMessageId[it.toString()] }
        if (audit != null) {
            val customFolder = audit.customFolderName?.trim()?.takeIf { it.isNotEmpty() }
            if (customFolder != null) {
                currentBatchCustomFolders[providerId] = customFolder
            }
            val parsedLabels =
                audit.labelsCsv
                    .split(",")
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
            record.copy(category = audit.category, labels = parsedLabels)
        } else {
            record
        }
    }
}

private fun ProviderMmsRecord.toBackupSource(gateway: TelephonyProviderGateway): MmsMessageBackupSource =
    MmsMessageBackupSource(
        timestampEpochMs = EpochMillis.fromMmsProvider(pdu.dateSeconds).value,
        messageBox = pdu.msgBox,
        messageId = pdu.messageIdHeader,
        subject = pdu.subject,
        addresses = addresses.map { MmsAddressRecord(type = it.addrType, address = it.address) },
        parts =
            parts.map { part ->
                val resolvedFileName = part.fileName ?: part.name ?: part.contentLocation ?: ""
                MmsPartBackupSource(
                    seq = part.seq,
                    contentType = part.contentType,
                    fileName = resolvedFileName,
                    inlineText = if (!part.hasBinaryDataStream) part.textContent else null,
                    openBinaryStream =
                        if (part.hasBinaryDataStream) {
                            { gateway.openMmsPartInputStream(part.partId) }
                        } else {
                            null
                        },
                )
            },
        simSlot = if (pdu.subId >= 0) pdu.subId else 1,
        isStarred = pdu.locked,
        providerMessageId = pdu.originalPduId,
    )

private fun MessageMetaEntity.toVaultTrashSmsRecord(envelope: ArchivedSmsEnvelopeEntity): VaultTrashSmsRecord =
    VaultTrashSmsRecord(
        originalMessageMetaId = messageMetaId,
        threadId = threadId,
        address = address,
        storageState = storageState.name,
        originBeforeTrash = originBeforeTrash?.name,
        timestampMillis = timestampMillis,
        isRead = isRead,
        displayTitle = displayTitle,
        previewSummary = previewSummary,
        trashedAtMillis = trashedAtMillis,
        purgeEligibleAtMillis = purgeEligibleAtMillis,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        subscriptionId = subscriptionId,
        simSlot = simSlot,
        originalProviderId = envelope.originalProviderId,
        originalThreadId = envelope.originalThreadId,
        body = envelope.body,
        dateMillis = envelope.dateMillis,
        dateSentMillis = envelope.dateSentMillis,
        smsType = envelope.smsType,
        seen = envelope.seen,
        status = envelope.status,
        subject = envelope.subject,
        serviceCenter = envelope.serviceCenter,
        protocolId = envelope.protocolId,
        replyPathPresent = envelope.replyPathPresent,
        locked = envelope.locked,
        subId = envelope.subId,
        errorCode = envelope.errorCode,
        creator = envelope.creator,
        person = envelope.person,
    )

private fun MessageMetaEntity.toVaultTrashMmsBackupSource(
    pdu: ArchivedMmsPduEntity,
    addrs: List<ArchivedMmsAddrEntity>,
    parts: List<ArchivedMmsPartEntity>,
    attachmentCrypto: TinkStreamingAttachmentCrypto?,
): VaultTrashMmsBackupSource =
    VaultTrashMmsBackupSource(
        originalMessageMetaId = messageMetaId,
        threadId = threadId,
        address = address,
        storageState = storageState.name,
        originBeforeTrash = originBeforeTrash?.name,
        timestampMillis = timestampMillis,
        isRead = isRead,
        displayTitle = displayTitle,
        previewSummary = previewSummary,
        attachmentCount = attachmentCount,
        mmsPhotoCount = mmsPhotoCount,
        trashedAtMillis = trashedAtMillis,
        purgeEligibleAtMillis = purgeEligibleAtMillis,
        createdAtMillis = createdAtMillis,
        updatedAtMillis = updatedAtMillis,
        subscriptionId = subscriptionId,
        simSlot = simSlot,
        pdu = pdu.toArchivedMmsPduRecord(),
        addresses =
            addrs.map { addr ->
                ArchivedMmsAddrRecord(
                    seqOrder = addr.seqOrder,
                    address = addr.address,
                    addrType = addr.addrType,
                    charset = addr.charset,
                )
            },
        parts = parts.map { part -> part.toBackupSource(attachmentCrypto) },
    )

private fun ArchivedMmsPartEntity.toBackupSource(attachmentCrypto: TinkStreamingAttachmentCrypto?): VaultTrashMmsPartBackupSource {
    val encryptedMetadata = toDomainPart().encryptedAttachment
    val streamOpener =
        if (encryptedMetadata != null && attachmentCrypto != null) {
            { attachmentCrypto.openDecryptingInputStream(encryptedMetadata) }
        } else {
            null
        }
    return VaultTrashMmsPartBackupSource(
        seqOrder = seqOrder,
        seq = seq,
        contentType = contentType,
        name = name,
        charset = charset,
        contentDisposition = contentDisposition,
        fileName = fileName,
        contentId = contentId,
        contentLocation = contentLocation,
        contentTransferEncoding = contentTransferEncoding,
        textContent = textContent,
        originalPartId = originalPartId,
        expectedPlaintextSha256 = encryptedMetadata?.plaintextSha256,
        expectedPlaintextByteSize = encryptedMetadata?.plaintextByteSize,
        associatedData = encryptedMetadata?.associatedData,
        openBinaryStream = streamOpener,
    )
}

private fun ArchivedMmsPduEntity.toArchivedMmsPduRecord(): ArchivedMmsPduRecord =
    ArchivedMmsPduRecord(
        originalPduId = originalPduId,
        originalThreadId = originalThreadId,
        msgBox = msgBox,
        dateSeconds = dateSeconds,
        dateSentSeconds = dateSentSeconds,
        read = read,
        seen = seen,
        messageIdHeader = messageIdHeader,
        subject = subject,
        subjectCharset = subjectCharset,
        contentType = contentType,
        contentLocation = contentLocation,
        expiry = expiry,
        messageClass = messageClass,
        pduMessageType = pduMessageType,
        mmsVersion = mmsVersion,
        messageSize = messageSize,
        priority = priority,
        readReport = readReport,
        reportAllowed = reportAllowed,
        responseStatus = responseStatus,
        status = status,
        transactionId = transactionId,
        retrieveStatus = retrieveStatus,
        retrieveText = retrieveText,
        retrieveTextCharset = retrieveTextCharset,
        readStatus = readStatus,
        contentClass = contentClass,
        responseText = responseText,
        deliveryTime = deliveryTime,
        deliveryReport = deliveryReport,
        locked = locked,
        subId = subId,
        textOnly = textOnly,
        creator = creator,
    )

private fun VaultedThreadEntity.toVaultedThreadRecord(): VaultedThreadRecord =
    VaultedThreadRecord(
        threadId = threadId,
        normalizedAddressKey = normalizedAddressKey,
        lockedAtMillis = lockedAtMillis,
    )

private fun SuppressionTombstoneEntity.toSuppressionTombstoneRecord(): SuppressionTombstoneRecord =
    SuppressionTombstoneRecord(
        originalMessageMetaId = messageMetaId,
        protocol = protocol.name,
        suppressedProviderId = suppressedProviderId,
        suppressedProviderUri = suppressedProviderUri,
        envelopeFingerprint = envelopeFingerprint,
        ownershipState = ownershipState.name,
        createdAtMillis = createdAtMillis,
    )
