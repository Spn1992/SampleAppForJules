package com.mysmsapp.privatesms.core.database

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import com.mysmsapp.privatesms.core.common.MerchantNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.rules.KeywordRuleMatchSpec
import kotlinx.coroutines.flow.Flow
import java.util.concurrent.CopyOnWriteArraySet

private const val PASSBOOK_CATEGORY_OVERRIDE_CHUNK_SIZE: Int = 500

/**
 * Encrypted Room entity persisting user-selected Passbook expense category overrides
 * inside SQLCipher (`passbook_category_overrides`), replacing legacy plaintext SharedPreferences.
 */
@Entity(
    tableName = "passbook_category_overrides",
    indices = [
        Index(value = ["updated_at_epoch_millis"]),
        Index(value = ["category_name"]),
    ],
)
data class PassbookCategoryOverrideEntity(
    @PrimaryKey
    @ColumnInfo(name = "transaction_id")
    val transactionId: String,
    @ColumnInfo(name = "category_name")
    val categoryName: String,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
)

@Dao
@Suppress("TooManyFunctions")
interface PassbookCategoryOverrideDao {
    @Query("SELECT * FROM passbook_category_overrides ORDER BY updated_at_epoch_millis DESC")
    fun observeAll(): Flow<List<PassbookCategoryOverrideEntity>>

    @Query("SELECT * FROM passbook_category_overrides ORDER BY updated_at_epoch_millis DESC")
    suspend fun getAllSnapshot(): List<PassbookCategoryOverrideEntity>

    @Query("SELECT * FROM passbook_category_overrides WHERE transaction_id IN (:transactionIds)")
    suspend fun getByTransactionIdsChunk(transactionIds: List<String>): List<PassbookCategoryOverrideEntity>

    suspend fun getByTransactionIds(transactionIds: List<String>): List<PassbookCategoryOverrideEntity> {
        val distinctIds = transactionIds.distinct()
        if (distinctIds.isEmpty()) return emptyList()
        if (distinctIds.size <= PASSBOOK_CATEGORY_OVERRIDE_CHUNK_SIZE) {
            return getByTransactionIdsChunk(distinctIds)
        }
        return distinctIds.chunked(PASSBOOK_CATEGORY_OVERRIDE_CHUNK_SIZE).flatMap { chunk ->
            getByTransactionIdsChunk(chunk)
        }
    }

    @Upsert
    suspend fun upsert(entity: PassbookCategoryOverrideEntity)

    @Transaction
    suspend fun upsertAll(entities: List<PassbookCategoryOverrideEntity>) {
        entities.forEach { upsert(it) }
    }

    @Query("DELETE FROM passbook_category_overrides WHERE transaction_id = :transactionId")
    suspend fun deleteByTransactionId(transactionId: String)

    @Query("DELETE FROM passbook_category_overrides WHERE transaction_id IN (:transactionIds)")
    suspend fun deleteByTransactionIdsChunk(transactionIds: List<String>)

    @Transaction
    suspend fun deleteByTransactionIds(transactionIds: List<String>) {
        if (transactionIds.isEmpty()) return
        for (chunk in transactionIds.distinct().chunked(PASSBOOK_CATEGORY_OVERRIDE_CHUNK_SIZE)) {
            deleteByTransactionIdsChunk(chunk)
        }
    }

    @Transaction
    suspend fun applyChanges(
        toUpsert: List<PassbookCategoryOverrideEntity>,
        toDelete: List<String>,
    ) {
        if (toUpsert.isNotEmpty()) {
            upsertAll(toUpsert)
        }
        if (toDelete.isNotEmpty()) {
            deleteByTransactionIds(toDelete)
        }
    }

    @Query("DELETE FROM passbook_category_overrides WHERE category_name = :categoryName")
    suspend fun deleteByCategoryName(categoryName: String)

    @Query("DELETE FROM passbook_category_overrides")
    suspend fun clearAll()
}

/**
 * Encrypted Room entity persisting monthly spend budget targets in paise (`Long`) for overall
 * monthly spend (`scope_key = "OVERALL"`), per-category targets (`"CATEGORY:<ENUM>"`), and
 * per-merchant targets (`"MERCHANT:<normalized_merchant>"`).
 *
 * `year_month = ""` represents a recurring default target applied to all months unless overridden
 * by a month-specific row with `year_month = "YYYY-MM"`.
 */
@Entity(
    tableName = "passbook_monthly_budgets",
    primaryKeys = ["scope_key", "year_month"],
    indices = [
        Index(value = ["year_month"]),
        Index(value = ["updated_at_epoch_millis"]),
    ],
)
data class PassbookMonthlyBudgetEntity(
    @ColumnInfo(name = "scope_key")
    val scopeKey: String,
    @ColumnInfo(name = "year_month")
    val yearMonth: String,
    @ColumnInfo(name = "limit_paise")
    val limitPaise: Long,
    @ColumnInfo(name = "dismissed_alert_level")
    val dismissedAlertLevel: String? = null,
    @ColumnInfo(name = "updated_at_epoch_millis")
    val updatedAtEpochMillis: Long,
    @ColumnInfo(name = "dismissed_year_month")
    val dismissedYearMonth: String? = null,
    @ColumnInfo(name = "rollover_policy", defaultValue = "'NONE'")
    val rolloverPolicy: String = ROLLOVER_POLICY_NONE,
    @ColumnInfo(name = "rollover_start_year_month")
    val rolloverStartYearMonth: String? = null,
) {
    companion object {
        const val SCOPE_OVERALL: String = "OVERALL"
        const val CATEGORY_SCOPE_PREFIX: String = "CATEGORY:"
        const val MERCHANT_SCOPE_PREFIX: String = "MERCHANT:"
        const val RECURRING_YEAR_MONTH: String = ""
        const val ROLLOVER_POLICY_NONE: String = "NONE"
        const val ROLLOVER_POLICY_SURPLUS_ONLY: String = "SURPLUS_ONLY"
        const val ROLLOVER_POLICY_SURPLUS_AND_DEFICIT: String = "SURPLUS_AND_DEFICIT"

        fun categoryScopeKey(categoryName: String): String = "$CATEGORY_SCOPE_PREFIX${categoryName.trim()}"

        fun normalizeMerchantKey(rawMerchant: String): String {
            val trimmed = rawMerchant.trim()
            if (trimmed.isEmpty()) return ""
            val beforeVpaDomain = trimmed.substringBefore("@")
            val hasAsciiAlnum = beforeVpaDomain.any { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
            if (!hasAsciiAlnum) return ""
            return MerchantNormalizer.normalize(trimmed)
        }

        fun merchantScopeKey(merchantKey: String): String = "$MERCHANT_SCOPE_PREFIX${normalizeMerchantKey(merchantKey)}"

        fun merchantKeyFromScopeOrNull(scopeKey: String): String? {
            if (!scopeKey.startsWith(MERCHANT_SCOPE_PREFIX)) return null
            return normalizeMerchantKey(scopeKey.removePrefix(MERCHANT_SCOPE_PREFIX))
                .takeIf { it.isNotEmpty() }
        }

        fun canonicalizeScopeKey(scopeKey: String): String {
            if (scopeKey.startsWith(MERCHANT_SCOPE_PREFIX)) {
                val merchantKey = merchantKeyFromScopeOrNull(scopeKey) ?: return scopeKey
                return merchantScopeKey(merchantKey)
            }
            return scopeKey
        }
    }
}

@Dao
@Suppress("TooManyFunctions")
interface PassbookMonthlyBudgetDao {
    @Query("SELECT * FROM passbook_monthly_budgets ORDER BY year_month DESC, scope_key ASC")
    fun observeAll(): Flow<List<PassbookMonthlyBudgetEntity>>

    @Query("SELECT * FROM passbook_monthly_budgets ORDER BY year_month DESC, scope_key ASC")
    suspend fun getAllSnapshot(): List<PassbookMonthlyBudgetEntity>

    @Query(
        "SELECT * FROM passbook_monthly_budgets " +
            "WHERE year_month IN (:yearMonth, '${PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH}') " +
            "ORDER BY year_month DESC, scope_key ASC",
    )
    suspend fun getForYearMonthAndRecurring(yearMonth: String): List<PassbookMonthlyBudgetEntity>

    @Query(
        "SELECT * FROM passbook_monthly_budgets " +
            "WHERE year_month IN (:yearMonths) OR year_month = '${PassbookMonthlyBudgetEntity.RECURRING_YEAR_MONTH}' " +
            "ORDER BY year_month DESC, scope_key ASC",
    )
    suspend fun getForYearMonthsAndRecurring(yearMonths: List<String>): List<PassbookMonthlyBudgetEntity>

    @Upsert
    suspend fun upsert(entity: PassbookMonthlyBudgetEntity)

    @Upsert
    suspend fun upsertAll(entities: List<PassbookMonthlyBudgetEntity>)

    @Query("DELETE FROM passbook_monthly_budgets WHERE scope_key = :scopeKey AND year_month = :yearMonth")
    suspend fun deleteBudget(
        scopeKey: String,
        yearMonth: String,
    )

    @Query("DELETE FROM passbook_monthly_budgets WHERE scope_key = :scopeKey")
    suspend fun deleteBudgetsForScope(scopeKey: String)

    @Query(
        "UPDATE passbook_monthly_budgets " +
            "SET dismissed_alert_level = :dismissedAlertLevel, " +
            "dismissed_year_month = :dismissedYearMonth, " +
            "updated_at_epoch_millis = :updatedAtEpochMillis " +
            "WHERE scope_key = :scopeKey AND year_month = :yearMonth",
    )
    suspend fun updateDismissedAlertLevel(
        scopeKey: String,
        yearMonth: String,
        dismissedAlertLevel: String?,
        updatedAtEpochMillis: Long,
        dismissedYearMonth: String? = null,
    )

    @Query("DELETE FROM passbook_monthly_budgets")
    suspend fun clearAll()

    suspend fun getByScopeKeysAndYearMonths(
        scopeKeys: List<String>,
        yearMonths: List<String>,
    ): List<PassbookMonthlyBudgetEntity> {
        if (scopeKeys.isEmpty() || yearMonths.isEmpty()) return emptyList()
        val scopeSet = scopeKeys.toSet()
        val yearMonthSet = yearMonths.toSet()
        return getAllSnapshot().filter { it.scopeKey in scopeSet && it.yearMonth in yearMonthSet }
    }
}

@Dao
@Suppress("TooManyFunctions")
internal interface RoomPassbookMonthlyBudgetDao : PassbookMonthlyBudgetDao {
    @Query(
        "SELECT * FROM passbook_monthly_budgets " +
            "WHERE scope_key IN (:scopeKeys) AND year_month IN (:yearMonths)",
    )
    suspend fun getByScopeKeysAndYearMonthsChunk(
        scopeKeys: List<String>,
        yearMonths: List<String>,
    ): List<PassbookMonthlyBudgetEntity>

    override suspend fun getByScopeKeysAndYearMonths(
        scopeKeys: List<String>,
        yearMonths: List<String>,
    ): List<PassbookMonthlyBudgetEntity> {
        val distinctScopeKeys = scopeKeys.distinct()
        val distinctYearMonths = yearMonths.distinct()
        if (distinctScopeKeys.isEmpty() || distinctYearMonths.isEmpty()) return emptyList()
        if (distinctScopeKeys.size <= PASSBOOK_BUDGET_LOOKUP_CHUNK_SIZE &&
            distinctYearMonths.size <= PASSBOOK_BUDGET_LOOKUP_CHUNK_SIZE
        ) {
            return getByScopeKeysAndYearMonthsChunk(distinctScopeKeys, distinctYearMonths)
        }
        val results = ArrayList<PassbookMonthlyBudgetEntity>()
        for (scopeChunk in distinctScopeKeys.chunked(PASSBOOK_BUDGET_LOOKUP_CHUNK_SIZE)) {
            for (yearMonthChunk in distinctYearMonths.chunked(PASSBOOK_BUDGET_LOOKUP_CHUNK_SIZE)) {
                results.addAll(getByScopeKeysAndYearMonthsChunk(scopeChunk, yearMonthChunk))
            }
        }
        return results
    }
}

private const val PASSBOOK_BUDGET_LOOKUP_CHUNK_SIZE: Int = 200

/**
 * Encrypted Room entity persisting user-configured keyword sorting rules inside SQLCipher
 * (`keyword_sorting_rules`), mapping directly to [KeywordRuleMatchSpec] for deterministic
 * SMS classification.
 */
@Entity(
    tableName = "keyword_sorting_rules",
    indices = [
        Index(value = ["is_enabled"]),
        Index(value = ["updated_at_epoch_ms"]),
        Index(value = ["custom_folder_name"]),
        Index(
            value = ["is_enabled", "priority", "updated_at_epoch_ms"],
            orders = [Index.Order.ASC, Index.Order.DESC, Index.Order.DESC],
        ),
    ],
)
data class KeywordSortingRuleEntity(
    @PrimaryKey
    @ColumnInfo(name = "rule_id")
    val ruleId: String,
    @ColumnInfo(name = "keyword")
    val keyword: String,
    @ColumnInfo(name = "target_category")
    val targetCategory: String,
    @ColumnInfo(name = "custom_folder_name")
    val customFolderName: String? = null,
    @ColumnInfo(name = "match_mode")
    val matchMode: String,
    @ColumnInfo(name = "is_enabled")
    val isEnabled: Boolean = true,
    @ColumnInfo(name = "priority")
    val priority: Int = 0,
    @ColumnInfo(name = "created_at_epoch_ms")
    val createdAtEpochMs: Long,
    @ColumnInfo(name = "updated_at_epoch_ms")
    val updatedAtEpochMs: Long,
) {
    fun toMatchSpec(): KeywordRuleMatchSpec {
        val parsedCategory =
            runCatching { SmsCategory.valueOf(targetCategory) }
                .getOrDefault(SmsCategory.PERSONAL)
        val parsedMode =
            runCatching { KeywordMatchMode.valueOf(matchMode) }
                .getOrDefault(KeywordMatchMode.CONTAINS)
        return KeywordRuleMatchSpec(
            ruleId = ruleId,
            keyword = keyword,
            targetCategory = parsedCategory,
            customFolderName = customFolderName?.takeIf { it.isNotBlank() },
            matchMode = parsedMode,
            isEnabled = isEnabled,
            priority = priority,
        )
    }

    companion object {
        const val MIN_KEYWORD_LENGTH: Int = KeywordRuleMatchSpec.MIN_KEYWORD_LENGTH
    }
}

@Dao
@Suppress("TooManyFunctions")
interface KeywordSortingRuleDao {
    @Query("SELECT * FROM keyword_sorting_rules ORDER BY priority DESC, updated_at_epoch_ms DESC")
    fun observeAll(): Flow<List<KeywordSortingRuleEntity>>

    @Query("SELECT * FROM keyword_sorting_rules WHERE is_enabled = 1 ORDER BY priority DESC, updated_at_epoch_ms DESC")
    fun observeEnabled(): Flow<List<KeywordSortingRuleEntity>>

    @Query("SELECT * FROM keyword_sorting_rules ORDER BY priority DESC, updated_at_epoch_ms DESC")
    suspend fun getAllSnapshot(): List<KeywordSortingRuleEntity>

    @Query("SELECT * FROM keyword_sorting_rules WHERE is_enabled = 1 ORDER BY priority DESC, updated_at_epoch_ms DESC")
    suspend fun getEnabledSnapshot(): List<KeywordSortingRuleEntity>

    @Query("SELECT * FROM keyword_sorting_rules WHERE rule_id = :ruleId LIMIT 1")
    suspend fun getById(ruleId: String): KeywordSortingRuleEntity?

    @Upsert
    suspend fun upsert(entity: KeywordSortingRuleEntity)

    @Transaction
    suspend fun upsertAll(entities: List<KeywordSortingRuleEntity>) {
        entities.forEach { upsert(it) }
    }

    @Query(
        "UPDATE keyword_sorting_rules " +
            "SET is_enabled = :isEnabled, updated_at_epoch_ms = :updatedAtEpochMs " +
            "WHERE rule_id = :ruleId",
    )
    suspend fun setEnabled(
        ruleId: String,
        isEnabled: Boolean,
        updatedAtEpochMs: Long,
    )

    @Query("DELETE FROM keyword_sorting_rules WHERE rule_id = :ruleId")
    suspend fun deleteById(ruleId: String)

    @Query("DELETE FROM keyword_sorting_rules")
    suspend fun clearAll()

    @Query("SELECT COUNT(*) FROM keyword_sorting_rules")
    suspend fun countAll(): Int

    @Query("SELECT COALESCE(MAX(updated_at_epoch_ms), 0) FROM keyword_sorting_rules")
    suspend fun getMaxUpdatedAt(): Long

    @Query("DELETE FROM keyword_sorting_rules WHERE LOWER(custom_folder_name) = LOWER(:folderName)")
    suspend fun deleteByCustomFolderName(folderName: String)

    @Query(
        "UPDATE keyword_sorting_rules " +
            "SET custom_folder_name = :newFolderName, updated_at_epoch_ms = :updatedAtEpochMs " +
            "WHERE LOWER(custom_folder_name) = LOWER(:oldFolderName)",
    )
    suspend fun renameCustomFolder(
        oldFolderName: String,
        newFolderName: String,
        updatedAtEpochMs: Long,
    )
}

/**
 * Lightweight, thread-safe in-process notification bus so full data erasure
 * (`eraseAllAppManagedData`) can immediately clear in-memory caches held by feature modules
 * (such as Passbook category overrides and budgets) without introducing cross-feature Gradle
 * dependencies.
 */
object DatabaseDataErasureNotifier {
    private val listeners = CopyOnWriteArraySet<() -> Unit>()

    fun registerListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun unregisterListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun notifyAllAppDataErased() {
        for (listener in listeners) {
            runCatching { listener() }
        }
    }
}
