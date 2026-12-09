package com.mysmsapp.privatesms.pipeline

import com.mysmsapp.privatesms.core.database.ExtractedOtpEntity
import com.mysmsapp.privatesms.core.database.GeneralSmartReminderEntity
import com.mysmsapp.privatesms.core.database.IndexedMessageDao
import com.mysmsapp.privatesms.core.database.IndexedMessageEntity
import com.mysmsapp.privatesms.core.database.IndexingCheckpointEntity
import com.mysmsapp.privatesms.core.database.MessageExtractorStampEntity
import com.mysmsapp.privatesms.core.database.PipelinePassbookOverrideEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.GeneralSmartReminderCategory
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.ScamSeverity
import com.mysmsapp.privatesms.core.model.ScamSignalResult
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SingleMessageOverride
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VersionedIntelligencePlugin
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ProviderMessagePageItem
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyPageReader
import com.mysmsapp.privatesms.intelligence.classifier.MessageClassifierPlugin
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractionOutput
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractorPlugin
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalPlugin
import com.rupeevault.privatesms.core.model.UserTransactionOverride
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Outcome of a single checkpointed [MessageIntelligencePipeline] pass.
 */
data class PipelinePassResult(
    val status: String,
    val newlyIndexedMessages: Int,
    val reindexedMessages: Int,
    val processedCount: Int,
    val totalCount: Int,
    val pluginErrors: Int,
    val reachedEndOfInbox: Boolean,
)

/**
 * Durable, resumable, offline-only indexing pipeline orchestrating Hilt-multibound
 * [MessageClassifierPlugin], [SmartCardExtractorPlugin], and [ScamSignalPlugin] instances.
 *
 * Guarantees:
 * - Strictly gated by [TelephonyAccessGuard] before every Telephony page read.
 * - Persists checkpoints atomically after every page so process death resumes without duplicates.
 * - Isolates every plugin in `runCatching` so a throwing plugin never drops a message from All Messages.
 * - Stores per-message extractor version stamps so rule-pack upgrades trigger targeted re-indexing
 *   while preserving user Move rules and Passbook overrides.
 */
@Singleton
class MessageIntelligencePipeline @Inject constructor(
    private val classifierPlugins: Set<@JvmSuppressWildcards MessageClassifierPlugin>,
    private val extractorPlugins: Set<@JvmSuppressWildcards SmartCardExtractorPlugin>,
    private val scamPlugins: Set<@JvmSuppressWildcards ScamSignalPlugin>,
    private val indexedMessageDao: IndexedMessageDao,
    private val telephonyPageReader: TelephonyPageReader,
    private val telephonyAccessGuard: TelephonyAccessGuard,
    private val appLogger: AppLogger,
) {

    private val sortedClassifiers: List<MessageClassifierPlugin> by lazy {
        classifierPlugins.sortedBy { it.pluginId }
    }

    private val sortedExtractors: List<SmartCardExtractorPlugin> by lazy {
        extractorPlugins.sortedBy { it.pluginId }
    }

    private val sortedScamPlugins: List<ScamSignalPlugin> by lazy {
        scamPlugins.sortedBy { it.pluginId }
    }

    val activeRulePackVersion: String
        get() = (sortedClassifiers + sortedExtractors + sortedScamPlugins)
            .map { it.rulePackVersion }
            .maxOrNull()
            ?: DEFAULT_RULE_PACK_VERSION

    suspend fun runCheckpointedIndexPass(
        pageSize: Int = DEFAULT_PAGE_SIZE,
        maxPages: Int = Int.MAX_VALUE,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): PipelinePassResult {
        val existingCheckpoint = indexedMessageDao.getCheckpointSync()
            ?: IndexingCheckpointEntity(
                activeRulePackVersion = activeRulePackVersion,
                updatedAtEpochMs = nowEpochMs,
            )

        if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
            val pausedStatus = if (telephonyAccessGuard.canAcceptInboundCustody()) {
                IndexingCheckpointEntity.STATUS_BLOCKED_ONBOARDING
            } else {
                IndexingCheckpointEntity.STATUS_PAUSED_ROLE_LOST
            }
            val pausedCheckpoint = existingCheckpoint.copy(
                activeRulePackVersion = activeRulePackVersion,
                status = pausedStatus,
                updatedAtEpochMs = nowEpochMs,
            )
            indexedMessageDao.upsertCheckpoint(pausedCheckpoint)
            return PipelinePassResult(
                status = pausedStatus,
                newlyIndexedMessages = 0,
                reindexedMessages = 0,
                processedCount = pausedCheckpoint.processedCount,
                totalCount = pausedCheckpoint.totalCount,
                pluginErrors = 0,
                reachedEndOfInbox = false,
            )
        }

        val liveTotal = telephonyPageReader.countTotalMessages()
        var checkpoint = existingCheckpoint.copy(
            totalCount = maxOf(liveTotal, existingCheckpoint.processedCount),
            activeRulePackVersion = activeRulePackVersion,
            status = IndexingCheckpointEntity.STATUS_RUNNING,
            updatedAtEpochMs = nowEpochMs,
        )
        indexedMessageDao.upsertCheckpoint(checkpoint)

        val scopedRules = indexedMessageDao.getAllMoveRulesSync().map { it.toModel() }
        val singleOverrides = indexedMessageDao.getAllSingleOverridesSync()
            .associate { it.messageId to it.toModel() }

        var newlyIndexed = 0
        var pluginErrors = 0
        var pagesProcessed = 0
        var reachedEndOfInbox = false

        while (pagesProcessed < maxPages) {
            if (!telephonyAccessGuard.canReadHistoricalTelephony()) {
                checkpoint = checkpoint.copy(
                    status = IndexingCheckpointEntity.STATUS_PAUSED_ROLE_LOST,
                    updatedAtEpochMs = System.currentTimeMillis(),
                )
                indexedMessageDao.upsertCheckpoint(checkpoint)
                return PipelinePassResult(
                    status = IndexingCheckpointEntity.STATUS_PAUSED_ROLE_LOST,
                    newlyIndexedMessages = newlyIndexed,
                    reindexedMessages = 0,
                    processedCount = checkpoint.processedCount,
                    totalCount = checkpoint.totalCount,
                    pluginErrors = pluginErrors,
                    reachedEndOfInbox = false,
                )
            }

            val smsPage = telephonyPageReader.readSmsPage(
                afterRowId = checkpoint.lastProcessedSmsId,
                limit = pageSize,
            )
            val page = if (smsPage.isNotEmpty()) {
                smsPage
            } else {
                telephonyPageReader.readMmsPage(
                    afterRowId = checkpoint.lastProcessedMmsId,
                    limit = pageSize,
                )
            }

            if (page.isEmpty()) {
                reachedEndOfInbox = true
                break
            }

            val batchMessages = ArrayList<IndexedMessageEntity>(page.size)
            val batchStamps = ArrayList<MessageExtractorStampEntity>(
                page.size * (sortedClassifiers.size + sortedExtractors.size + sortedScamPlugins.size),
            )
            val batchOtps = ArrayList<ExtractedOtpEntity>()
            val batchReminders = ArrayList<GeneralSmartReminderEntity>()
            var nextSmsId = checkpoint.lastProcessedSmsId
            var nextMmsId = checkpoint.lastProcessedMmsId

            for (item in page) {
                val evaluated = evaluateProviderMessage(
                    item = item,
                    scopedRules = scopedRules,
                    singleOverride = singleOverrides[item.messageId],
                    nowEpochMs = nowEpochMs,
                )
                batchMessages += evaluated.entity
                batchStamps += evaluated.stamps
                evaluated.otpEntity?.let { batchOtps += it }
                batchReminders += evaluated.reminderEntities
                pluginErrors += evaluated.errorCount

                if (item.isMms) {
                    nextMmsId = maxOf(nextMmsId, item.providerRowId)
                } else {
                    nextSmsId = maxOf(nextSmsId, item.providerRowId)
                }
            }

            newlyIndexed += batchMessages.size
            val nextProcessed = checkpoint.processedCount + batchMessages.size
            checkpoint = checkpoint.copy(
                lastProcessedSmsId = nextSmsId,
                lastProcessedMmsId = nextMmsId,
                processedCount = nextProcessed,
                totalCount = maxOf(checkpoint.totalCount, nextProcessed),
                activeRulePackVersion = activeRulePackVersion,
                status = IndexingCheckpointEntity.STATUS_RUNNING,
                updatedAtEpochMs = System.currentTimeMillis(),
            )
            indexedMessageDao.persistIndexedBatch(
                messages = batchMessages,
                stamps = batchStamps,
                otps = batchOtps,
                reminders = batchReminders,
                checkpoint = checkpoint,
            )
            pagesProcessed++
        }

        val reindexedCount = if (reachedEndOfInbox) {
            val (reindexed, reindexErrors) = runTargetedReindexPass(
                pageSize = pageSize,
                scopedRules = scopedRules,
                singleOverrides = singleOverrides,
                nowEpochMs = nowEpochMs,
            )
            pluginErrors += reindexErrors
            reindexed
        } else {
            0
        }

        val finalStatus = if (reachedEndOfInbox) {
            IndexingCheckpointEntity.STATUS_COMPLETED
        } else {
            IndexingCheckpointEntity.STATUS_RUNNING
        }
        val persistedCount = indexedMessageDao.countAllMessagesSync()
        checkpoint = checkpoint.copy(
            processedCount = maxOf(checkpoint.processedCount, persistedCount),
            totalCount = maxOf(checkpoint.totalCount, persistedCount),
            activeRulePackVersion = activeRulePackVersion,
            status = finalStatus,
            updatedAtEpochMs = System.currentTimeMillis(),
        )
        indexedMessageDao.upsertCheckpoint(checkpoint)

        return PipelinePassResult(
            status = finalStatus,
            newlyIndexedMessages = newlyIndexed,
            reindexedMessages = reindexedCount,
            processedCount = checkpoint.processedCount,
            totalCount = checkpoint.totalCount,
            pluginErrors = pluginErrors,
            reachedEndOfInbox = reachedEndOfInbox,
        )
    }

    /**
     * Targeted background re-indexing when any individual rule pack version advances.
     * Re-runs ONLY the upgraded plugin(s) on messages whose stored stamp version differs,
     * preserving user Move rules, single-message overrides, and Passbook overrides.
     */
    suspend fun runTargetedReindexPass(
        pageSize: Int = DEFAULT_PAGE_SIZE,
        scopedRules: List<ScopedMoveRule>? = null,
        singleOverrides: Map<String, SingleMessageOverride>? = null,
        nowEpochMs: Long = System.currentTimeMillis(),
    ): Pair<Int, Int> {
        val rules = scopedRules ?: indexedMessageDao.getAllMoveRulesSync().map { it.toModel() }
        val overrides = singleOverrides ?: indexedMessageDao.getAllSingleOverridesSync()
            .associate { it.messageId to it.toModel() }
        val allPlugins: List<VersionedIntelligencePlugin> =
            sortedClassifiers + sortedExtractors + sortedScamPlugins

        var totalReindexed = 0
        var totalErrors = 0

        for (plugin in allPlugins) {
            while (true) {
                val staleRows = indexedMessageDao.getMessagesNeedingReindex(
                    pluginId = plugin.pluginId,
                    targetVersion = plugin.rulePackVersion,
                    limit = pageSize,
                )
                if (staleRows.isEmpty()) break

                val updatedRows = ArrayList<IndexedMessageEntity>(staleRows.size)
                val updatedStamps = ArrayList<MessageExtractorStampEntity>(staleRows.size)
                val newOtps = ArrayList<ExtractedOtpEntity>()
                val newReminders = ArrayList<GeneralSmartReminderEntity>()

                for (row in staleRows) {
                    val sms = row.toIncomingSms()
                    val baselineDecision = row.toFallbackClassificationDecision()
                    when (plugin) {
                        is MessageClassifierPlugin -> {
                            val result = runCatching {
                                plugin.classify(
                                    sms = sms,
                                    userRules = rules,
                                    singleOverride = overrides[row.messageId],
                                )
                            }
                            if (result.isSuccess) {
                                val decision = result.getOrThrow()
                                updatedRows += row.copy(
                                    category = decision.category.name,
                                    labelsCsv = decision.labels.map { it.name }.sorted().joinToString(","),
                                    winningRuleId = decision.winningRuleId,
                                    classifierRuleVersion = plugin.rulePackVersion,
                                    whySummary = decision.whyIsThisHere.compactCardSummary,
                                    visibleInAllMessages = true,
                                )
                                updatedStamps += stamp(row.messageId, plugin, STAMP_OK, nowEpochMs)
                            } else {
                                totalErrors++
                                logPluginError(plugin.pluginId, result.exceptionOrNull())
                                updatedStamps += stamp(row.messageId, plugin, STAMP_ERROR, nowEpochMs)
                            }
                        }

                        is SmartCardExtractorPlugin -> {
                            val result = runCatching { plugin.extract(sms, baselineDecision) }
                            if (result.isSuccess) {
                                val output = result.getOrThrow()
                                val updatedRow = applyExtractorOutputToRow(row, plugin.kind, output)
                                if (plugin.kind == IntelligencePluginKind.OTP_EXTRACTOR) {
                                    indexedMessageDao.deleteOtpForMessage(row.messageId)
                                    output.otpCard?.let { newOtps += ExtractedOtpEntity.fromModel(it) }
                                } else if (plugin.kind == IntelligencePluginKind.REMINDER_EXTRACTOR) {
                                    indexedMessageDao.deleteRemindersForSourceMessage(row.messageId)
                                    output.reminders.forEach {
                                        newReminders += GeneralSmartReminderEntity.fromModel(it)
                                    }
                                }
                                updatedRows += updatedRow
                                updatedStamps += stamp(row.messageId, plugin, STAMP_OK, nowEpochMs)
                            } else {
                                totalErrors++
                                logPluginError(plugin.pluginId, result.exceptionOrNull())
                                updatedStamps += stamp(row.messageId, plugin, STAMP_ERROR, nowEpochMs)
                            }
                        }

                        is ScamSignalPlugin -> {
                            val result = runCatching { plugin.evaluate(sms, baselineDecision) }
                            if (result.isSuccess) {
                                val signal = result.getOrNull()
                                updatedRows += applyScamSignalToRow(row, signal)
                                updatedStamps += stamp(row.messageId, plugin, STAMP_OK, nowEpochMs)
                            } else {
                                totalErrors++
                                logPluginError(plugin.pluginId, result.exceptionOrNull())
                                updatedStamps += stamp(row.messageId, plugin, STAMP_ERROR, nowEpochMs)
                            }
                        }
                    }
                    totalReindexed++
                }

                if (updatedRows.isNotEmpty()) indexedMessageDao.upsertMessages(updatedRows)
                if (newOtps.isNotEmpty()) indexedMessageDao.upsertOtps(newOtps)
                if (newReminders.isNotEmpty()) indexedMessageDao.upsertReminders(newReminders)
                if (updatedStamps.isNotEmpty()) indexedMessageDao.upsertStamps(updatedStamps)
            }
        }

        return totalReindexed to totalErrors
    }

    suspend fun saveScopedMoveRuleAndReclassify(
        rule: ScopedMoveRule,
        threadKey: String,
    ) {
        indexedMessageDao.upsertMoveRule(ScopedMoveRuleEntity.fromModel(rule))
        reclassifyThread(threadKey)
    }

    suspend fun saveSingleMessageOverrideAndReclassify(
        override: SingleMessageOverride,
        threadKey: String,
    ) {
        indexedMessageDao.upsertSingleOverride(SingleMessageOverrideEntity.fromModel(override))
        reclassifyThread(threadKey)
    }

    suspend fun savePassbookOverride(override: UserTransactionOverride) {
        indexedMessageDao.upsertPassbookOverride(
            PipelinePassbookOverrideEntity(
                transactionId = override.transactionId,
                overriddenState = override.overriddenState?.name,
                overriddenMerchantName = override.overriddenMerchantName,
                updatedAtEpochMillis = override.updatedAtEpochMillis,
            ),
        )
    }

    private suspend fun reclassifyThread(threadKey: String) {
        val threadRows = indexedMessageDao.getThreadMessagesSync(threadKey)
        if (threadRows.isEmpty()) return
        val rules = indexedMessageDao.getAllMoveRulesSync().map { it.toModel() }
        val overrides = indexedMessageDao.getAllSingleOverridesSync()
            .associate { it.messageId to it.toModel() }
        val primaryClassifier = sortedClassifiers.firstOrNull() ?: return
        val updated = threadRows.map { row ->
            val decision = runCatching {
                primaryClassifier.classify(
                    sms = row.toIncomingSms(),
                    userRules = rules,
                    singleOverride = overrides[row.messageId],
                )
            }.getOrNull() ?: return@map row
            row.copy(
                category = decision.category.name,
                labelsCsv = decision.labels.map { it.name }.sorted().joinToString(","),
                winningRuleId = decision.winningRuleId,
                classifierRuleVersion = primaryClassifier.rulePackVersion,
                whySummary = decision.whyIsThisHere.compactCardSummary,
                visibleInAllMessages = true,
            )
        }
        indexedMessageDao.upsertMessages(updated)
    }

    private fun evaluateProviderMessage(
        item: ProviderMessagePageItem,
        scopedRules: List<ScopedMoveRule>,
        singleOverride: SingleMessageOverride?,
        nowEpochMs: Long,
    ): EvaluatedBatchItem {
        val sms = IncomingSms(
            messageId = item.messageId,
            sender = item.senderAddress,
            body = item.body,
            timestampEpochMs = item.timestampEpochMs,
        )
        val stamps = mutableListOf<MessageExtractorStampEntity>()
        var errorCount = 0

        var decision: ClassificationDecision? = null
        var classifierVersion = activeRulePackVersion
        for (classifier in sortedClassifiers) {
            val result = runCatching {
                classifier.classify(
                    sms = sms,
                    userRules = scopedRules,
                    singleOverride = singleOverride,
                )
            }
            if (result.isSuccess) {
                if (decision == null) {
                    decision = result.getOrThrow()
                    classifierVersion = classifier.rulePackVersion
                }
                stamps += stamp(item.messageId, classifier, STAMP_OK, nowEpochMs)
            } else {
                errorCount++
                logPluginError(classifier.pluginId, result.exceptionOrNull())
                stamps += stamp(item.messageId, classifier, STAMP_ERROR, nowEpochMs)
            }
        }

        val resolvedDecision = decision ?: fallbackDecision(sms)
        var otpEntity: ExtractedOtpEntity? = null
        val reminderEntities = mutableListOf<GeneralSmartReminderEntity>()
        var hasOtp = MessageLabel.OTP in resolvedDecision.labels
        var hasPassbook = false
        var hasTravel = false

        for (extractor in sortedExtractors) {
            val result = runCatching { extractor.extract(sms, resolvedDecision) }
            if (result.isSuccess) {
                val output = result.getOrThrow()
                output.otpCard?.let { card ->
                    otpEntity = ExtractedOtpEntity.fromModel(card)
                    hasOtp = true
                }
                if (output.reminders.isNotEmpty()) {
                    output.reminders.forEach { reminder ->
                        reminderEntities += GeneralSmartReminderEntity.fromModel(reminder)
                        if (reminder.category == GeneralSmartReminderCategory.TRAIN_PNR ||
                            reminder.category == GeneralSmartReminderCategory.FLIGHT
                        ) {
                            hasTravel = true
                        }
                    }
                }
                if (output.passbookEntry != null) {
                    hasPassbook = true
                }
                stamps += stamp(item.messageId, extractor, STAMP_OK, nowEpochMs)
            } else {
                errorCount++
                logPluginError(extractor.pluginId, result.exceptionOrNull())
                stamps += stamp(item.messageId, extractor, STAMP_ERROR, nowEpochMs)
            }
        }

        var highestScam: ScamSignalResult? = null
        for (scamPlugin in sortedScamPlugins) {
            val result = runCatching { scamPlugin.evaluate(sms, resolvedDecision) }
            if (result.isSuccess) {
                val signal = result.getOrNull()
                if (signal != null && (highestScam == null || signal.severity.ordinal > highestScam.severity.ordinal)) {
                    highestScam = signal
                }
                stamps += stamp(item.messageId, scamPlugin, STAMP_OK, nowEpochMs)
            } else {
                errorCount++
                logPluginError(scamPlugin.pluginId, result.exceptionOrNull())
                stamps += stamp(item.messageId, scamPlugin, STAMP_ERROR, nowEpochMs)
            }
        }

        val entity = IndexedMessageEntity(
            messageId = item.messageId,
            providerRowId = item.providerRowId,
            isMms = item.isMms,
            threadId = item.threadId,
            threadKey = item.threadKey,
            senderAddress = item.senderAddress,
            body = item.body,
            timestampEpochMs = item.timestampEpochMs,
            isRead = item.isRead,
            subId = item.subId,
            category = resolvedDecision.category.name,
            labelsCsv = resolvedDecision.labels.map { it.name }.sorted().joinToString(","),
            winningRuleId = resolvedDecision.winningRuleId,
            classifierRuleVersion = classifierVersion,
            whySummary = resolvedDecision.whyIsThisHere.compactCardSummary,
            hasOtp = hasOtp,
            hasPassbook = hasPassbook,
            hasTravel = hasTravel,
            scamSeverity = highestScam?.severity?.name ?: ScamSeverity.NONE.name,
            scamLabel = highestScam?.categoryLabel,
            scamTitle = highestScam?.title,
            scamExplanation = highestScam?.explanation,
            scamRuleIdsCsv = highestScam?.matchedRuleIds?.joinToString(",").orEmpty(),
            scamRuleVersion = highestScam?.rulePackVersion,
            unknownSenderLinksDisabled = highestScam?.unknownSenderLinksDisabled == true,
            scamUrlsCsv = highestScam?.extractedUrls?.joinToString("|").orEmpty(),
            isStarred = false,
            mmsDownloadState = item.mmsDownloadState.name,
            visibleInAllMessages = true,
        )

        return EvaluatedBatchItem(
            entity = entity,
            stamps = stamps,
            otpEntity = otpEntity,
            reminderEntities = reminderEntities,
            errorCount = errorCount,
        )
    }

    private fun applyExtractorOutputToRow(
        row: IndexedMessageEntity,
        kind: IntelligencePluginKind,
        output: SmartCardExtractionOutput,
    ): IndexedMessageEntity = when (kind) {
        IntelligencePluginKind.OTP_EXTRACTOR -> row.copy(
            hasOtp = output.otpCard != null,
            visibleInAllMessages = true,
        )
        IntelligencePluginKind.REMINDER_EXTRACTOR -> row.copy(
            hasTravel = output.reminders.any {
                it.category == GeneralSmartReminderCategory.TRAIN_PNR ||
                    it.category == GeneralSmartReminderCategory.FLIGHT
            },
            visibleInAllMessages = true,
        )
        IntelligencePluginKind.PASSBOOK_EXTRACTOR -> row.copy(
            hasPassbook = output.passbookEntry != null,
            visibleInAllMessages = true,
        )
        else -> row
    }

    private fun applyScamSignalToRow(
        row: IndexedMessageEntity,
        signal: ScamSignalResult?,
    ): IndexedMessageEntity = row.copy(
        scamSeverity = signal?.severity?.name ?: ScamSeverity.NONE.name,
        scamLabel = signal?.categoryLabel,
        scamTitle = signal?.title,
        scamExplanation = signal?.explanation,
        scamRuleIdsCsv = signal?.matchedRuleIds?.joinToString(",").orEmpty(),
        scamRuleVersion = signal?.rulePackVersion,
        unknownSenderLinksDisabled = signal?.unknownSenderLinksDisabled == true,
        scamUrlsCsv = signal?.extractedUrls?.joinToString("|").orEmpty(),
        visibleInAllMessages = true,
    )

    private fun stamp(
        messageId: String,
        plugin: VersionedIntelligencePlugin,
        status: String,
        nowEpochMs: Long,
    ): MessageExtractorStampEntity = MessageExtractorStampEntity(
        messageId = messageId,
        pluginId = plugin.pluginId,
        rulePackVersion = plugin.rulePackVersion,
        status = status,
        evaluatedAtEpochMs = nowEpochMs,
    )

    private fun fallbackDecision(sms: IncomingSms): ClassificationDecision {
        val header = TraiHeaderParser.parse(sms.sender)
        return ClassificationDecision(
            messageId = sms.messageId,
            category = SmsCategory.GENERAL,
            labels = emptySet(),
            transactionScore = 0.0,
            promotionScore = 0.0,
            confidence = 0.5,
            traiHeader = header,
            normalizedTemplateHash = SmsTemplateNormalizer.computeTemplateHash(sms.body),
            winningRuleId = "fallback.safe_visible",
            rulePackVersion = activeRulePackVersion,
            whyIsThisHere = WhyIsThisHereInfo(
                traiSuffix = header.suffix,
                traiSignalSummary = "Fallback safe visibility",
                traiPriorWeight = 0.0,
                winningRuleId = "fallback.safe_visible",
                winningSignalSummary = "Kept visible in All Messages after extractor fallback.",
                compactCardSummary = "Kept visible in All Messages after extractor fallback.",
                passbookNote = "Not a Passbook debit/credit",
            ),
        )
    }

    private fun logPluginError(pluginId: String, error: Throwable?) {
        appLogger.error(
            tag = "MessagePipeline",
            event = LogEvent.CLASSIFICATION_RECORDED,
            throwable = error,
            attributes = mapOf(
                "plugin_error" to LogAttributeValue.of(true),
                "plugin_id_hash" to LogAttributeValue.of(pluginId.hashCode()),
            ),
        )
    }

    private data class EvaluatedBatchItem(
        val entity: IndexedMessageEntity,
        val stamps: List<MessageExtractorStampEntity>,
        val otpEntity: ExtractedOtpEntity?,
        val reminderEntities: List<GeneralSmartReminderEntity>,
        val errorCount: Int,
    )

    companion object {
        const val DEFAULT_PAGE_SIZE = 200
        const val DEFAULT_RULE_PACK_VERSION = "2.4"
        private const val STAMP_OK = "OK"
        private const val STAMP_ERROR = "ERROR"
    }
}

private fun IndexedMessageEntity.toIncomingSms(): IncomingSms = IncomingSms(
    messageId = messageId,
    sender = senderAddress,
    body = body,
    timestampEpochMs = timestampEpochMs,
)

private fun IndexedMessageEntity.toFallbackClassificationDecision(): ClassificationDecision {
    val parsedCategory = runCatching { SmsCategory.valueOf(category) }
        .getOrDefault(SmsCategory.GENERAL)
    val parsedLabels = if (labelsCsv.isBlank()) {
        emptySet()
    } else {
        labelsCsv.split(",")
            .mapNotNull { token -> runCatching { MessageLabel.valueOf(token.trim()) }.getOrNull() }
            .toSet()
    }
    val header = TraiHeaderParser.parse(senderAddress)
    return ClassificationDecision(
        messageId = messageId,
        category = parsedCategory,
        labels = parsedLabels,
        transactionScore = if (parsedCategory == SmsCategory.TRANSACTIONS) 0.9 else 0.1,
        promotionScore = if (parsedCategory == SmsCategory.PROMOTIONS) 0.9 else 0.1,
        confidence = 0.9,
        traiHeader = header,
        passbookEligible = hasPassbook,
        normalizedTemplateHash = SmsTemplateNormalizer.computeTemplateHash(body),
        winningRuleId = winningRuleId,
        rulePackVersion = classifierRuleVersion,
        whyIsThisHere = WhyIsThisHereInfo(
            traiSuffix = header.suffix,
            traiSignalSummary = "Header: ${header.normalizedSender}",
            traiPriorWeight = 0.0,
            winningRuleId = winningRuleId,
            winningSignalSummary = whySummary,
            compactCardSummary = whySummary,
            passbookNote = if (hasPassbook) "Included in Passbook" else "Not a Passbook entry",
        ),
    )
}
