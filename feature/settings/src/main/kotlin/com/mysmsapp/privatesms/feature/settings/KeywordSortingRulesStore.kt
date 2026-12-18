package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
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
class KeywordSortingRulesStore {
    private val appMetadataDao: AppMetadataDao
    private val keywordSortingRuleDao: KeywordSortingRuleDao?

    @Inject
    constructor(
        appMetadataDao: AppMetadataDao,
        keywordSortingRuleDao: KeywordSortingRuleDao,
    ) {
        this.appMetadataDao = appMetadataDao
        this.keywordSortingRuleDao = keywordSortingRuleDao
    }

    /** Backward-compatible constructor for unit tests that only supply [AppMetadataDao]. */
    constructor(appMetadataDao: AppMetadataDao) {
        this.appMetadataDao = appMetadataDao
        this.keywordSortingRuleDao = null
    }

    private val legacyMigrationCompleted = AtomicBoolean(false)
    private val migrationMutex = Mutex()

    fun observeRules(): Flow<List<SavedKeywordRuleSummary>> {
        val dao = keywordSortingRuleDao
        if (dao != null) {
            return dao
                .observeAll()
                .onStart { migrateLegacyMetadataIfNeeded(dao) }
                .map { entities -> entities.map { it.toSummary() } }
        }
        return appMetadataDao.observeByKey(KEY_KEYWORD_SORTING_RULES).map { entity ->
            decodeRules(entity?.metadataValue)
        }
    }

    suspend fun getRules(): List<SavedKeywordRuleSummary> {
        val dao = keywordSortingRuleDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            return dao.getAllSnapshot().map { it.toSummary() }
        }
        return decodeRules(appMetadataDao.getByKey(KEY_KEYWORD_SORTING_RULES)?.metadataValue)
    }

    suspend fun upsertRule(
        rule: SavedKeywordRuleSummary,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val dao = keywordSortingRuleDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            val existing = dao.getById(rule.ruleId)
            dao.upsert(
                rule.toEntity(
                    createdAtEpochMs = existing?.createdAtEpochMs ?: nowMillis,
                    updatedAtEpochMs = nowMillis,
                ),
            )
            return dao.getAllSnapshot().map { it.toSummary() }
        }
        val current = getRules().toMutableList()
        val existingIndex = current.indexOfFirst { it.ruleId == rule.ruleId }
        if (existingIndex >= 0) {
            current[existingIndex] = rule
        } else {
            current.add(0, rule)
        }
        saveRulesToLegacyMetadata(current, nowMillis)
        return current
    }

    suspend fun setRuleEnabled(
        ruleId: String,
        isEnabled: Boolean,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val dao = keywordSortingRuleDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            dao.setEnabled(
                ruleId = ruleId,
                isEnabled = isEnabled,
                updatedAtEpochMs = nowMillis,
            )
            return dao.getAllSnapshot().map { it.toSummary() }
        }
        val updated =
            getRules().map { existing ->
                if (existing.ruleId == ruleId) existing.copy(isEnabled = isEnabled) else existing
            }
        saveRulesToLegacyMetadata(updated, nowMillis)
        return updated
    }

    suspend fun deleteRule(
        ruleId: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val dao = keywordSortingRuleDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            dao.deleteById(ruleId)
            return dao.getAllSnapshot().map { it.toSummary() }
        }
        val updated = getRules().filterNot { it.ruleId == ruleId }
        saveRulesToLegacyMetadata(updated, nowMillis)
        return updated
    }

    suspend fun deleteRulesByCustomFolderName(
        folderName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val trimmed = folderName.trim()
        if (trimmed.isEmpty()) return getRules()
        val dao = keywordSortingRuleDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            dao.deleteByCustomFolderName(trimmed)
            return dao.getAllSnapshot().map { it.toSummary() }
        }
        val updated = getRules().filterNot { it.customFolderName.equals(trimmed, ignoreCase = true) }
        saveRulesToLegacyMetadata(updated, nowMillis)
        return updated
    }

    suspend fun renameCustomFolder(
        oldFolderName: String,
        newFolderName: String,
        nowMillis: Long = System.currentTimeMillis(),
    ): List<SavedKeywordRuleSummary> {
        val oldTrimmed = oldFolderName.trim()
        val newTrimmed = newFolderName.trim()
        if (oldTrimmed.isEmpty() || newTrimmed.isEmpty() || oldTrimmed == newTrimmed) return getRules()
        val dao = keywordSortingRuleDao
        if (dao != null) {
            migrateLegacyMetadataIfNeeded(dao)
            dao.renameCustomFolder(
                oldFolderName = oldTrimmed,
                newFolderName = newTrimmed,
                updatedAtEpochMs = nowMillis,
            )
            return dao.getAllSnapshot().map { it.toSummary() }
        }
        val updated =
            getRules().map { existing ->
                if (existing.customFolderName.equals(oldTrimmed, ignoreCase = true)) {
                    existing.copy(customFolderName = newTrimmed)
                } else {
                    existing
                }
            }
        saveRulesToLegacyMetadata(updated, nowMillis)
        return updated
    }

    private suspend fun migrateLegacyMetadataIfNeeded(dao: KeywordSortingRuleDao) {
        if (legacyMigrationCompleted.get()) return
        migrationMutex.withLock {
            if (legacyMigrationCompleted.get()) return
            val legacyEntity = appMetadataDao.getByKey(KEY_KEYWORD_SORTING_RULES)
            if (legacyEntity != null) {
                val legacyRules = decodeRules(legacyEntity.metadataValue)
                val now = legacyEntity.updatedAtEpochMillis.takeIf { it > 0L } ?: System.currentTimeMillis()
                legacyRules.forEach { legacyRule ->
                    if (dao.getById(legacyRule.ruleId) == null) {
                        dao.upsert(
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

    private suspend fun saveRulesToLegacyMetadata(
        rules: List<SavedKeywordRuleSummary>,
        nowMillis: Long,
    ) {
        appMetadataDao.upsertValue(
            key = KEY_KEYWORD_SORTING_RULES,
            value = encodeRules(rules),
            nowMillis = nowMillis,
        )
    }

    companion object {
        const val KEY_KEYWORD_SORTING_RULES = "smart_sorting_keyword_rules_v1"
        const val MIN_KEYWORD_LENGTH = KeywordSortingRuleEntity.MIN_KEYWORD_LENGTH
        private const val MATCH_MODE_WHOLE_WORD = "WHOLE_WORD"
        private const val MATCH_MODE_CONTAINS = "CONTAINS"

        fun isValidKeyword(rawKeyword: String): Boolean = rawKeyword.trim().length >= MIN_KEYWORD_LENGTH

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

        internal fun encodeRules(rules: List<SavedKeywordRuleSummary>): String {
            val array = JSONArray()
            rules.forEach { rule ->
                val obj =
                    JSONObject().apply {
                        put("ruleId", rule.ruleId)
                        put("keyword", rule.keyword)
                        put("matchStrategy", rule.matchStrategy.name)
                        put("destinationCategory", rule.destinationCategory.name)
                        put("customFolderName", rule.customFolderName ?: JSONObject.NULL)
                        put("isEnabled", rule.isEnabled)
                    }
                array.put(obj)
            }
            return array.toString()
        }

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
