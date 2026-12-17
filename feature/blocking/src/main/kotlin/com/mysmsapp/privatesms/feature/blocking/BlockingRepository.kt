package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

data class BlockRuleItem(
    val ruleId: String,
    val type: BlockRuleType,
    val pattern: String,
    val createdAtEpochMillis: Long,
)

sealed interface QuarantineReason {
    data object Spam : QuarantineReason

    data class BlockedRule(
        val ruleId: String,
        val ruleType: BlockRuleType,
        val pattern: String,
    ) : QuarantineReason
}

data class QuarantinedMessageItem(
    val smsId: String,
    val senderAddress: String,
    val body: String,
    val timestampEpochMillis: Long,
    val reason: QuarantineReason,
)

sealed interface Report1909DispatchResult {
    data object Queued : Report1909DispatchResult

    data class Failed(
        val reason: String,
    ) : Report1909DispatchResult
}

fun interface Report1909Dispatcher {
    suspend fun queueReportSms(payload: String): Report1909DispatchResult
}

@Singleton
class TelephonyReport1909Dispatcher
    @Inject
    constructor(
        private val outboundSmsCustodyHandler: OutboundSmsCustodyHandler,
    ) : Report1909Dispatcher {
        override suspend fun queueReportSms(payload: String): Report1909DispatchResult =
            when (
                val result =
                    outboundSmsCustodyHandler.sendAndPersistSms(
                        recipients = listOf(TRAI_DND_SHORT_CODE),
                        body = payload,
                    )
            ) {
                is OutboundSmsResult.Sent -> Report1909DispatchResult.Queued
                is OutboundSmsResult.Failed -> Report1909DispatchResult.Failed(result.reason)
            }

        companion object {
            const val TRAI_DND_SHORT_CODE = "1909"
        }
    }

@Singleton
class BlockingRepository private constructor(
    private val blockRuleDao: BlockRuleDao,
    private val passbookDao: PassbookDao?,
    private val singleMessageOverrideDao: SingleMessageOverrideDao?,
    private val blockRuleMatcher: BlockRuleMatcher,
    private val appMetadataDao: AppMetadataDao?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Boolean,
) {
    private val fallbackQuarantineUnknownSenders = MutableStateFlow(false)

    @Inject
    constructor(
        blockRuleDao: BlockRuleDao,
        passbookDao: PassbookDao,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        blockRuleMatcher: BlockRuleMatcher,
        appMetadataDao: AppMetadataDao,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = passbookDao,
        singleMessageOverrideDao = singleMessageOverrideDao,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = appMetadataDao,
        internalMarker = true,
    )

    constructor(
        blockRuleDao: BlockRuleDao,
        passbookDao: PassbookDao,
        singleMessageOverrideDao: SingleMessageOverrideDao,
        blockRuleMatcher: BlockRuleMatcher,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = passbookDao,
        singleMessageOverrideDao = singleMessageOverrideDao,
        blockRuleMatcher = blockRuleMatcher,
        appMetadataDao = null,
        internalMarker = true,
    )

    constructor(
        blockRuleDao: BlockRuleDao,
    ) : this(
        blockRuleDao = blockRuleDao,
        passbookDao = null,
        singleMessageOverrideDao = null,
        blockRuleMatcher = BlockRuleMatcher(blockRuleDao),
        appMetadataDao = null,
        internalMarker = true,
    )

    fun observeQuarantineUnknownSenders(): Flow<Boolean> =
        appMetadataDao
            ?.observeByKey(KEY_QUARANTINE_UNKNOWN_SENDERS)
            ?.map { entity -> entity?.metadataValue.equals("true", ignoreCase = true) }
            ?: fallbackQuarantineUnknownSenders.asStateFlow()

    suspend fun setQuarantineUnknownSenders(
        enabled: Boolean,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        fallbackQuarantineUnknownSenders.value = enabled
        val dao = appMetadataDao ?: return
        val existing = dao.getByKey(KEY_QUARANTINE_UNKNOWN_SENDERS)
        dao.upsert(
            AppMetadataEntity(
                metadataKey = KEY_QUARANTINE_UNKNOWN_SENDERS,
                metadataValue = enabled.toString(),
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            ),
        )
    }

    fun observeRules(): Flow<List<BlockRuleItem>> =
        blockRuleDao.observeAllRules().map { entities ->
            entities.mapNotNull { entity -> entity.toDomainOrNull() }
        }

    fun observeQuarantinedMessages(): Flow<List<QuarantinedMessageItem>> {
        val messageDao = passbookDao ?: return flowOf(emptyList())
        return combine(
            messageDao.observeAllMessages(),
            blockRuleDao.observeAllRules(),
        ) { messages, rules ->
            messages
                .mapNotNull { message ->
                    val matchedRule =
                        blockRuleMatcher.findMatchingRule(
                            rules = rules,
                            senderAddress = message.senderAddress,
                            messageBody = message.previewBody,
                        )
                    val reason =
                        when {
                            matchedRule != null -> {
                                val parsedType =
                                    runCatching { BlockRuleType.valueOf(matchedRule.ruleType) }
                                        .getOrDefault(BlockRuleType.SENDER)
                                QuarantineReason.BlockedRule(
                                    ruleId = matchedRule.ruleId,
                                    ruleType = parsedType,
                                    pattern = matchedRule.pattern,
                                )
                            }

                            message.category.equals(SmsCategory.SPAM.name, ignoreCase = true) -> {
                                QuarantineReason.Spam
                            }

                            else -> null
                        }
                    reason?.let {
                        QuarantinedMessageItem(
                            smsId = message.smsId,
                            senderAddress = message.senderAddress,
                            body = message.previewBody,
                            timestampEpochMillis = message.timestampEpochMillis,
                            reason = it,
                        )
                    }
                }.sortedByDescending { it.timestampEpochMillis }
        }
    }

    suspend fun restoreQuarantinedMessage(
        item: QuarantinedMessageItem,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ) {
        singleMessageOverrideDao?.upsertOverride(
            SingleMessageOverrideEntity(
                messageId = item.smsId,
                targetCategory = SmsCategory.PERSONAL.name,
                customFolderName = null,
                updatedAtEpochMs = nowEpochMillis,
            ),
        )
        val existing = passbookDao?.getSmsById(item.smsId)
        if (existing != null) {
            passbookDao.upsertSmsMessages(
                listOf(
                    existing.copy(
                        category = SmsCategory.PERSONAL.name,
                        updatedAt = nowEpochMillis,
                    ),
                ),
            )
        }
        val reason = item.reason
        if (reason is QuarantineReason.BlockedRule) {
            blockRuleDao.deleteRuleById(reason.ruleId)
        }
    }

    suspend fun deleteQuarantinedMessage(smsId: String) {
        passbookDao?.deleteMessagesAndDerivedByIds(listOf(smsId))
    }

    suspend fun addRule(
        type: BlockRuleType,
        rawPattern: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): BlockRuleItem {
        val cleaned = rawPattern.trim()
        require(cleaned.isNotEmpty()) { "Pattern cannot be blank" }
        val normalized = normalizePattern(type, cleaned)
        val existing =
            blockRuleDao
                .getRulesByType(type.name)
                .firstOrNull { it.normalizedPattern == normalized }
        val entity =
            BlockRuleEntity(
                ruleId = existing?.ruleId ?: UUID.randomUUID().toString(),
                ruleType = type.name,
                pattern = cleaned,
                normalizedPattern = normalized,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowEpochMillis,
                updatedAtEpochMillis = nowEpochMillis,
            )
        blockRuleDao.upsertRule(entity)
        return BlockRuleItem(
            ruleId = entity.ruleId,
            type = type,
            pattern = entity.pattern,
            createdAtEpochMillis = entity.createdAtEpochMillis,
        )
    }

    suspend fun removeRule(ruleId: String) {
        blockRuleDao.deleteRuleById(ruleId)
    }

    private fun normalizePattern(
        type: BlockRuleType,
        value: String,
    ): String =
        when (type) {
            BlockRuleType.SENDER, BlockRuleType.PREFIX -> value.replace(Regex("[\\s-]+"), "").uppercase(Locale.US)
            BlockRuleType.HEADER -> value.trim().uppercase(Locale.US)
            BlockRuleType.KEYWORD -> value.trim().lowercase(Locale.US)
        }

    private fun BlockRuleEntity.toDomainOrNull(): BlockRuleItem? {
        val parsedType = runCatching { BlockRuleType.valueOf(ruleType) }.getOrNull() ?: return null
        return BlockRuleItem(
            ruleId = ruleId,
            type = parsedType,
            pattern = pattern,
            createdAtEpochMillis = createdAtEpochMillis,
        )
    }

    companion object {
        const val KEY_QUARANTINE_UNKNOWN_SENDERS = "blocking_quarantine_unknown_senders"
    }
}

@Module
@InstallIn(SingletonComponent::class)
object BlockingModule {
    @Provides
    @Singleton
    fun provideReport1909Dispatcher(impl: TelephonyReport1909Dispatcher): Report1909Dispatcher = impl
}
