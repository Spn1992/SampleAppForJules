package com.mysmsapp.privatesms.feature.blocking

import com.mysmsapp.privatesms.core.database.BlockRuleDao
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.flow.Flow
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
class BlockingRepository
    @Inject
    constructor(
        private val blockRuleDao: BlockRuleDao,
    ) {
        fun observeRules(): Flow<List<BlockRuleItem>> =
            blockRuleDao.observeAllRules().map { entities ->
                entities.mapNotNull { entity -> entity.toDomainOrNull() }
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
    }

@Module
@InstallIn(SingletonComponent::class)
object BlockingModule {
    @Provides
    @Singleton
    fun provideReport1909Dispatcher(impl: TelephonyReport1909Dispatcher): Report1909Dispatcher = impl
}
