package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.KeywordRematerializationMatchMode
import com.mysmsapp.privatesms.core.database.KeywordRematerializationSpec
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Local encrypted persistence adapter for cross-sender keyword sorting rules backed by
 * [KeywordSortingRuleDao] in the SQLCipher Room database.
 *
 * Performs a one-time idempotent migration of any legacy JSON rules stored in [AppMetadataDao]
 * under [KEY_KEYWORD_SORTING_RULES] into `keyword_sorting_rules`, then removes the legacy key.
 */
@Singleton
class KeywordSortingRulesStore private constructor(
    private val appMetadataDao: AppMetadataDao,
    private val keywordSortingRuleDao: KeywordSortingRuleDao,
    private val scopedInboxRepository: ScopedInboxRepository?,
    @Suppress("UNUSED_PARAMETER") internalMarker: Int,
) {
    @Inject
    constructor(
        appMetadataDao: AppMetadataDao,
        keywordSortingRuleDao: KeywordSortingRuleDao,
        scopedInboxRepository: ScopedInboxRepository,
    ) : this(
        appMetadataDao = appMetadataDao,
        keywordSortingRuleDao = keywordSortingRuleDao,
        scopedInboxRepository = scopedInboxRepository,
        internalMarker = 0,
    )

    constructor(
        appMetadataDao: AppMetadataDao,
        keywordSortingRuleDao: KeywordSortingRuleDao,
    ) : this(
        appMetadataDao = appMetadataDao,
        keywordSortingRuleDao = keywordSortingRuleDao,
        scopedInboxRepository = null,
        internalMarker = 0,
    )

    private val legacyMigrationCompleted = AtomicBoolean(false)
    private val migrationMutex = Mutex()

    fun observeRules(): Flow<List<SavedKeywordRuleSummary>> =
        keywordSortingRuleDao
            .observeAll()
            .onStart { migrateLegacyMetadataIfNeeded() }
            .map { entities -> entities.map { it.toSummary() } }
            .distinctUntilChanged()

    suspend fun getRules(): List<SavedKeywordRuleSummary> {
        migrateLegacyMetadataIfNeeded()
        return keywordSortingRuleDao.getAllSnapshot().map { it.toSummary() }
    }

    suspend fun upsertRule(
        rule: SavedKeywordRuleSummary,
        nowMillis: Long = System.currentTimeMillis(),
        rematerialize: Boolean = true,
    ): List<SavedKeywordRuleSummary> {
        migrateLegacyMetadataIfNeeded()
        val existing = keywordSortingRuleDao.getById(rule.ruleId)
        keywordSortingRuleDao.upsert(
            rule.toEntity(
                createdAtEpochMs = existing?.createdAtEpochMs ?: nowMillis,
                updatedAtEpochMs = nowMillis,
            ),
        )
        val updated = keywordSortingRuleDao.getAllSnapshot().map { it.toSummary() }
        if (rematerialize) {
            val keywordSpecs =
                buildList {
                    if (rule.isEnabled) {
                        add(rule.toRematerializationSpec())
                    }
                    if (existing != null && existing.isEnabled) {
                        add(existing.toSummary().toRematerializationSpec())
                    }
                }.takeIf { it.isNotEmpty() }
            scopedInboxRepository?.rematerializeEffectiveCategories(
                targetWinningRuleId = rule.ruleId,
                targetKeywordSpecs = keywordSpecs,
                nowEpochMs = nowMillis,
            )
        }
        return updated
    }

    suspend fun setRuleEnabled(
        ruleId: String,
        isEnabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
        rematerialize: Boolean = true,
    ): List<SavedKeywordRuleSummary> {
        migrateLegacyMetadataIfNeeded()
        keywordSortingRuleDao.setEnabled(
            ruleId = ruleId,
            isEnabled = isEnabled,
            updatedAtEpochMs = nowMillis,
        )
        val updated = keywordSortingRuleDao.getAllSnapshot().map { it.toSummary() }
        if (rematerialize) {
            val enabledSpecs =
                if (isEnabled) {
                    updated.firstOrNull { it.ruleId == ruleId }?.let { listOf(it.toRematerializationSpec()) }
                } else {
                    null
                }
            scopedInboxRepository?.rematerializeEffectiveCategories(
                targetWinningRuleId = ruleId,
                targetKeywordSpecs = enabledSpecs,
                nowEpochMs = nowMillis,
            )
        }
        return updated
    }

    suspend fun deleteRule(
        ruleId: String,
        nowMillis: Long = System.currentTimeMillis(),
        rematerialize: Boolean = true,
    ): List<SavedKeywordRuleSummary> {
        migrateLegacyMetadataIfNeeded()
        keywordSortingRuleDao.deleteById(ruleId)
        val updated = keywordSortingRuleDao.getAllSnapshot().map { it.toSummary() }
        if (rematerialize) {
            scopedInboxRepository?.rematerializeEffectiveCategories(
                targetWinningRuleId = ruleId,
                nowEpochMs = nowMillis,
            )
        }
        return updated
    }

    suspend fun rematerializeKeywordMutations(
        targetWinningRuleIds: Set<String>,
        targetKeywordSpecs: List<KeywordRematerializationSpec>,
        nowMillis: Long = System.currentTimeMillis(),
    ): Int {
        if (targetWinningRuleIds.isEmpty() && targetKeywordSpecs.isEmpty()) return 0
        return scopedInboxRepository?.rematerializeEffectiveCategories(
            targetWinningRuleIds = targetWinningRuleIds.takeIf { it.isNotEmpty() },
            targetKeywordSpecs = targetKeywordSpecs.takeIf { it.isNotEmpty() },
            nowEpochMs = nowMillis,
        ) ?: 0
    }

    suspend fun deleteRulesByCustomFolderName(
        folderName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val trimmed = folderName.trim()
        if (trimmed.isEmpty()) return getRules()
        migrateLegacyMetadataIfNeeded()
        keywordSortingRuleDao.deleteByCustomFolderName(trimmed)
        scopedInboxRepository?.rematerializeEffectiveCategories(
            targetCustomFolderName = trimmed,
            nowEpochMs = nowMillis,
        )
        return keywordSortingRuleDao.getAllSnapshot().map { it.toSummary() }
    }

    suspend fun renameCustomFolder(
        oldFolderName: String,
        newFolderName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val oldTrimmed = oldFolderName.trim()
        val newTrimmed = newFolderName.trim()
        if (oldTrimmed.isEmpty() || newTrimmed.isEmpty() || oldTrimmed == newTrimmed) return getRules()
        migrateLegacyMetadataIfNeeded()
        keywordSortingRuleDao.renameCustomFolder(
            oldFolderName = oldTrimmed,
            newFolderName = newTrimmed,
            updatedAtEpochMs = nowMillis,
        )
        scopedInboxRepository?.rematerializeEffectiveCategories(
            targetCustomFolderName = oldTrimmed,
            nowEpochMs = nowMillis,
        )
        return keywordSortingRuleDao.getAllSnapshot().map { it.toSummary() }
    }

    private suspend fun migrateLegacyMetadataIfNeeded() {
        if (legacyMigrationCompleted.get()) return
        migrationMutex.withLock {
            if (legacyMigrationCompleted.get()) return
            val legacyEntity = appMetadataDao.getByKey(KEY_KEYWORD_SORTING_RULES)
            if (legacyEntity != null) {
                val legacyRules = decodeRules(legacyEntity.metadataValue)
                val now = legacyEntity.updatedAtEpochMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
                legacyRules.forEach { legacyRule ->
                    if (keywordSortingRuleDao.getById(legacyRule.ruleId) == null) {
                        keywordSortingRuleDao.upsert(
                            legacyRule.toEntity(
                                createdAtEpochMs = legacyEntity.createdAtEpochMillis.takeIf { it > 0L } ?: now,
                                updatedAtEpochMs = now,
                            ),
                        )
                    }
                }
                appMetadataDao.deleteByKey(KEY_KEYWORD_SORTING_RULES)
            }
            legacyMigrationCompleted.set(true)
        }
    }

    companion object {
        const val KEY_KEYWORD_SORTING_RULES = "smart_sorting_keyword_rules_v1"
        const val MIN_KEYWORD_LENGTH = KeywordSortingRuleEntity.MIN_KEYWORD_LENGTH
        private const val MATCH_MODE_WHOLE_WORD = "WHOLE_WORD"
        private const val MATCH_MODE_CONTAINS = "CONTAINS"

        fun isValidKeyword(rawKeyword: String): Boolean = rawKeyword.trim().length >= MIN_KEYWORD_LENGTH

        internal fun SavedKeywordRuleSummary.toRematerializationSpec(): KeywordRematerializationSpec =
            KeywordRematerializationSpec(
                ruleId = ruleId,
                keyword = keyword.trim(),
                matchMode =
                    when (matchStrategy) {
                        KeywordRuleMatchStrategy.WHOLE_WORD -> KeywordRematerializationMatchMode.WHOLE_WORD
                        KeywordRuleMatchStrategy.CONTAINS -> KeywordRematerializationMatchMode.CONTAINS
                    },
            )

        internal fun KeywordSortingRuleEntity.toSummary(): SavedKeywordRuleSummary {
            val strategy =
                if (matchMode.equals(MATCH_MODE_WHOLE_WORD, ignoreCase = true)) {
                    KeywordRuleMatchStrategy.WHOLE_WORD
                } else {
                    KeywordRuleMatchStrategy.CONTAINS
                }
            val category =
                runCatching { SmsCategory.valueOf(targetCategory) }
                    .getOrDefault(SmsCategory.PERSONAL)
            return SavedKeywordRuleSummary(
                ruleId = ruleId,
                keyword = keyword,
                matchStrategy = strategy,
                destinationCategory = category,
                customFolderName = customFolderName?.takeIf { it.isNotBlank() },
                isEnabled = isEnabled,
            )
        }

        internal fun SavedKeywordRuleSummary.toEntity(
            createdAtEpochMs: Long,
            updatedAtEpochMs: Long,
        ): KeywordSortingRuleEntity =
            KeywordSortingRuleEntity(
                ruleId = ruleId,
                keyword = keyword.trim(),
                targetCategory = destinationCategory.name,
                customFolderName = customFolderName?.trim()?.takeIf { it.isNotEmpty() },
                matchMode =
                    when (matchStrategy) {
                        KeywordRuleMatchStrategy.WHOLE_WORD -> MATCH_MODE_WHOLE_WORD
                        KeywordRuleMatchStrategy.CONTAINS -> MATCH_MODE_CONTAINS
                    },
                isEnabled = isEnabled,
                createdAtEpochMs = createdAtEpochMs,
                updatedAtEpochMs = updatedAtEpochMs,
            )

        internal fun decodeRules(rawJson: String?): List<SavedKeywordRuleSummary> {
            if (rawJson.isNullOrBlank()) return emptyList()
            return runCatching {
                val array = JSONArray(rawJson)
                buildList {
                    for (index in 0 until array.length()) {
                        val obj = array.optJSONObject(index) ?: continue
                        val ruleId = obj.optString("ruleId", "").trim()
                        val keyword = obj.optString("keyword", "").trim()
                        if (ruleId.isEmpty() || !isValidKeyword(keyword)) continue
                        val strategy =
                            runCatching {
                                KeywordRuleMatchStrategy.valueOf(obj.optString("matchStrategy", ""))
                            }.getOrDefault(KeywordRuleMatchStrategy.CONTAINS)
                        val category =
                            runCatching {
                                SmsCategory.valueOf(obj.optString("destinationCategory", ""))
                            }.getOrDefault(SmsCategory.PERSONAL)
                        val customFolder =
                            obj
                                .optString("customFolderName", "")
                                .takeIf { !obj.isNull("customFolderName") && it.isNotBlank() }
                        val isEnabled = obj.optBoolean("isEnabled", true)
                        add(
                            SavedKeywordRuleSummary(
                                ruleId = ruleId,
                                keyword = keyword,
                                matchStrategy = strategy,
                                destinationCategory = category,
                                customFolderName = customFolder,
                                isEnabled = isEnabled,
                            ),
                        )
                    }
                }
            }.getOrDefault(emptyList())
        }
    }
}
