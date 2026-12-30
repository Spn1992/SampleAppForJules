package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.Lazy
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import java.util.Collections
import java.util.UUID
import java.util.WeakHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * SQLCipher-encrypted Room entity storing user-defined custom SMS financial parser rules.
 *
 * Rules are never persisted in plaintext SharedPreferences.
 */
@Entity(
    tableName = "custom_sms_parser_rules",
    indices = [
        Index(value = ["enabled", "updated_at_epoch_millis"]),
        Index(value = ["sender_match_mode", "sender_pattern"]),
    ],
)
data class CustomSmsParserRuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "rule_id")
    val ruleId: String,
    @ColumnInfo(name = "sender_pattern")
    val senderPattern: String,
    @ColumnInfo(name = "sender_match_mode")
    val senderMatchMode: String,
    @ColumnInfo(name = "debit_keywords_json")
    val debitKeywordsJson: String,
    @ColumnInfo(name = "credit_keywords_json")
    val creditKeywordsJson: String,
    @ColumnInfo(name = "custom_currency_tokens_json")
    val customCurrencyTokensJson: String,
    @ColumnInfo(name = "amount_token_index")
    val amountTokenIndex: Int?,
    @ColumnInfo(name = "account_kind")
    val accountKind: String?,
    @ColumnInfo(name = "enabled", defaultValue = "1")
    val enabled: Boolean = true,
    @ColumnInfo(name = "created_at_epoch_millis")
    val createdAtEpochMillis: Long,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
) {
    fun toDomain(): CustomSmsParserRule =
        CustomSmsParserRule(
            ruleId = ruleId,
            senderPattern = senderPattern,
            senderMatchMode = parseMatchMode(senderMatchMode),
            debitKeywords = CustomSmsRuleJsonListCodec.decode(debitKeywordsJson),
            creditKeywords = CustomSmsRuleJsonListCodec.decode(creditKeywordsJson),
            customCurrencyTokens = CustomSmsRuleJsonListCodec.decode(customCurrencyTokensJson),
            amountTokenIndex = amountTokenIndex,
            accountKind = parseAccountKind(accountKind),
            enabled = enabled,
            createdAtEpochMillis = createdAtEpochMillis,
            updatedAtEpochMillis = updatedAtEpochMillis,
        )

    companion object {
        fun fromDomain(rule: CustomSmsParserRule): CustomSmsParserRuleEntity =
            CustomSmsParserRuleEntity(
                ruleId = rule.ruleId,
                senderPattern = rule.senderPattern,
                senderMatchMode = rule.senderMatchMode.name,
                debitKeywordsJson = CustomSmsRuleJsonListCodec.encode(rule.debitKeywords),
                creditKeywordsJson = CustomSmsRuleJsonListCodec.encode(rule.creditKeywords),
                customCurrencyTokensJson = CustomSmsRuleJsonListCodec.encode(rule.customCurrencyTokens),
                amountTokenIndex = rule.amountTokenIndex,
                accountKind = rule.accountKind?.name,
                enabled = rule.enabled,
                createdAtEpochMillis = rule.createdAtEpochMillis,
                updatedAtEpochMillis = rule.updatedAtEpochMillis,
            )

        private fun parseMatchMode(raw: String): CustomSmsSenderMatchMode =
            CustomSmsSenderMatchMode.entries.firstOrNull { it.name == raw }
                ?: CustomSmsSenderMatchMode.WILDCARD_GLOB

        private fun parseAccountKind(raw: String?): AccountKind? =
            raw?.let { candidate -> AccountKind.entries.firstOrNull { it.name == candidate } }
    }
}

/**
 * Pure-Kotlin lossless JSON string-array serializer/deserializer with zero external dependencies.
 */
internal object CustomSmsRuleJsonListCodec {
    fun encode(items: List<String>): String {
        if (items.isEmpty()) return "[]"
        val sb = StringBuilder(items.size * 12 + 2)
        sb.append('[')
        for (i in items.indices) {
            if (i > 0) sb.append(',')
            sb.append('"')
            val item = items[i]
            for (c in item) {
                when (c) {
                    '\\' -> sb.append("\\\\")
                    '"' -> sb.append("\\\"")
                    '\n' -> sb.append("\\n")
                    '\r' -> sb.append("\\r")
                    '\t' -> sb.append("\\t")
                    else -> sb.append(c)
                }
            }
            sb.append('"')
        }
        sb.append(']')
        return sb.toString()
    }

    @Suppress("CyclomaticComplexMethod")
    fun decode(rawJson: String): List<String> {
        val trimmed = rawJson.trim()
        if (trimmed.length < 2 || trimmed.first() != '[' || trimmed.last() != ']') {
            return emptyList()
        }
        val result = ArrayList<String>()
        var i = 1
        val end = trimmed.length - 1
        while (i < end) {
            while (i < end && (trimmed[i].isWhitespace() || trimmed[i] == ',')) i++
            if (i >= end || trimmed[i] != '"') break
            i++
            val sb = StringBuilder()
            while (i < end) {
                val c = trimmed[i]
                if (c == '\\' && i + 1 < end) {
                    appendEscapedChar(sb, trimmed[i + 1])
                    i += 2
                } else if (c == '"') {
                    i++
                    break
                } else {
                    sb.append(c)
                    i++
                }
            }
            val value = sb.toString().trim()
            if (value.isNotEmpty()) {
                result.add(value)
            }
        }
        return result
    }

    private fun appendEscapedChar(
        sb: StringBuilder,
        escaped: Char,
    ) {
        when (escaped) {
            '\\', '"', '/' -> sb.append(escaped)
            'n' -> sb.append('\n')
            'r' -> sb.append('\r')
            't' -> sb.append('\t')
            else -> sb.append(escaped)
        }
    }
}

@Dao
interface CustomSmsParserRuleDao {
    @Query(
        """
        SELECT * FROM custom_sms_parser_rules
        ORDER BY updated_at_epoch_millis DESC, rule_id ASC
        """,
    )
    fun observeAll(): Flow<List<CustomSmsParserRuleEntity>>

    @Query(
        """
        SELECT * FROM custom_sms_parser_rules
        ORDER BY updated_at_epoch_millis DESC, rule_id ASC
        """,
    )
    suspend fun getAllSnapshot(): List<CustomSmsParserRuleEntity>

    @Query(
        """
        SELECT * FROM custom_sms_parser_rules
        WHERE enabled = 1
        ORDER BY updated_at_epoch_millis DESC, rule_id ASC
        """,
    )
    suspend fun getEnabledSnapshot(): List<CustomSmsParserRuleEntity>

    @Query("SELECT * FROM custom_sms_parser_rules WHERE rule_id = :ruleId LIMIT 1")
    suspend fun getById(ruleId: String): CustomSmsParserRuleEntity?

    @Query("SELECT * FROM custom_sms_parser_rules WHERE rule_id IN (:ruleIds)")
    suspend fun getByIds(ruleIds: List<String>): List<CustomSmsParserRuleEntity>

    @Upsert
    suspend fun upsert(entity: CustomSmsParserRuleEntity)

    @Upsert
    suspend fun upsertAll(entities: List<CustomSmsParserRuleEntity>)

    @Query(
        """
        UPDATE custom_sms_parser_rules
        SET enabled = :enabled, updated_at_epoch_millis = :updatedAtEpochMillis
        WHERE rule_id = :ruleId
        """,
    )
    suspend fun setEnabled(
        ruleId: String,
        enabled: Boolean,
        updatedAtEpochMillis: Long,
    ): Int

    @Query("DELETE FROM custom_sms_parser_rules WHERE rule_id = :ruleId")
    suspend fun deleteById(ruleId: String): Int
}

sealed interface CustomSmsParserRuleSaveResult {
    data class Saved(
        val rule: CustomSmsParserRule,
    ) : CustomSmsParserRuleSaveResult

    data class Invalid(
        val error: CustomSmsParserRuleValidationError,
    ) : CustomSmsParserRuleSaveResult
}

/**
 * Encrypted Room-backed repository for [CustomSmsParserRule] definitions.
 *
 * Synchronizes active rules into [PassbookLedgerEngine] (invalidating its extraction cache) and
 * triggers an automatic local Passbook ledger backfill whenever a rule is created, edited,
 * toggled, or deleted.
 */
@Singleton
class CustomSmsParserRuleRepository {
    private val dao: CustomSmsParserRuleDao
    private val ledgerEngine: PassbookLedgerEngine
    private val scopedInboxRepositoryProvider: (() -> ScopedInboxRepository?)?

    @Inject
    constructor(
        dao: CustomSmsParserRuleDao,
        ledgerEngine: PassbookLedgerEngine,
        scopedInboxRepository: Lazy<ScopedInboxRepository>,
    ) {
        this.dao = dao
        this.ledgerEngine = ledgerEngine
        this.scopedInboxRepositoryProvider = { scopedInboxRepository.get() }
        registerEngineForErasure(ledgerEngine)
    }

    constructor(
        dao: CustomSmsParserRuleDao,
        ledgerEngine: PassbookLedgerEngine,
        scopedInboxRepository: ScopedInboxRepository? = null,
    ) {
        this.dao = dao
        this.ledgerEngine = ledgerEngine
        this.scopedInboxRepositoryProvider = scopedInboxRepository?.let { repo -> { repo } }
        registerEngineForErasure(ledgerEngine)
    }

    fun observeAllRules(): Flow<List<CustomSmsParserRule>> =
        dao.observeAll().distinctUntilChanged().map { list -> list.map { it.toDomain() } }

    suspend fun getAllRulesSnapshot(): List<CustomSmsParserRule> = dao.getAllSnapshot().map { it.toDomain() }

    suspend fun getEnabledRulesSnapshot(): List<CustomSmsParserRule> = dao.getEnabledSnapshot().map { it.toDomain() }

    suspend fun syncRulesIntoEngine(): List<CustomSmsParserRule> {
        val enabled = getEnabledRulesSnapshot()
        ledgerEngine.setCustomSmsRules(enabled)
        return enabled
    }

    suspend fun saveRule(
        rule: CustomSmsParserRule,
        nowMillis: Long = System.currentTimeMillis(),
        triggerBackfill: Boolean = true,
    ): CustomSmsParserRuleSaveResult {
        val sanitized = rule.sanitized()
        val validationError = sanitized.validate()
        if (validationError != null) {
            return CustomSmsParserRuleSaveResult.Invalid(validationError)
        }
        val effectiveId = sanitized.ruleId.trim().ifEmpty { "custom_sms_rule_${UUID.randomUUID()}" }
        val existing = dao.getById(effectiveId)
        val persisted =
            sanitized.copy(
                ruleId = effectiveId,
                createdAtEpochMillis = existing?.createdAtEpochMillis ?: nowMillis,
                updatedAtEpochMillis = nowMillis,
            )
        dao.upsert(CustomSmsParserRuleEntity.fromDomain(persisted))
        syncAndBackfillIfRequested(nowMillis = nowMillis, triggerBackfill = triggerBackfill)
        return CustomSmsParserRuleSaveResult.Saved(persisted)
    }

    suspend fun setRuleEnabled(
        ruleId: String,
        enabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        triggerBackfill: Boolean = true,
    ): Boolean {
        val updatedRows = dao.setEnabled(ruleId = ruleId, enabled = enabled, updatedAtEpochMillis = nowMillis)
        if (updatedRows <= 0) return false
        syncAndBackfillIfRequested(nowMillis = nowMillis, triggerBackfill = triggerBackfill)
        return true
    }

    suspend fun deleteRule(
        ruleId: String,
        nowMillis: Long = System.currentTimeMillis(),
        triggerBackfill: Boolean = true,
    ): Boolean {
        val deletedRows = dao.deleteById(ruleId)
        if (deletedRows <= 0) return false
        syncAndBackfillIfRequested(nowMillis = nowMillis, triggerBackfill = triggerBackfill)
        return true
    }

    private suspend fun syncAndBackfillIfRequested(
        nowMillis: Long,
        triggerBackfill: Boolean,
    ) {
        val enabledRules = syncRulesIntoEngine()
        if (triggerBackfill) {
            scopedInboxRepositoryProvider?.invoke()?.rebuildPassbookForCustomRules(
                nowEpochMs = nowMillis,
                preSyncedEnabledRules = enabledRules,
            )
        }
    }

    companion object {
        private val trackedEnginesLock = Any()
        private val trackedEngines: MutableSet<PassbookLedgerEngine> =
            Collections.newSetFromMap(WeakHashMap())

        init {
            DatabaseDataErasureNotifier.registerListener {
                clearTrackedEnginesForErasure()
            }
        }

        private fun registerEngineForErasure(engine: PassbookLedgerEngine) {
            synchronized(trackedEnginesLock) {
                trackedEngines.add(engine)
            }
        }

        private fun clearTrackedEnginesForErasure() {
            val snapshot =
                synchronized(trackedEnginesLock) {
                    trackedEngines.toList()
                }
            for (engine in snapshot) {
                runCatching { engine.clearAllForErasure() }
            }
        }
    }
}
