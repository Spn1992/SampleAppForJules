package com.mysmsapp.privatesms.core.database

import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import javax.inject.Inject
import javax.inject.Singleton

enum class CustomQuickReplyValidationError {
    EMPTY,
    TOO_LONG,
    DUPLICATE,
    LIMIT_REACHED,
    INVALID_INDEX,
}

data class CustomQuickReplyMutationResult(
    val templates: List<String>,
    val error: CustomQuickReplyValidationError? = null,
) {
    val isSuccess: Boolean get() = error == null
}

/**
 * Shared local encrypted persistence adapter for customizable quick reply templates backed by
 * [AppMetadataDao] inside SQLCipher under [KEY_CUSTOM_QUICK_REPLIES].
 *
 * Defaults to [QuickReplyDefaults.DEFAULT_TEMPLATES] when no custom list has been saved.
 */
@Singleton
class CustomQuickRepliesStore
    @Inject
    constructor(
        private val appMetadataDao: AppMetadataDao,
    ) {
        private val mutationMutex = Mutex()

        fun observeTemplates(): Flow<List<String>> =
            appMetadataDao
                .observeByKey(KEY_CUSTOM_QUICK_REPLIES)
                .map { entity ->
                    decodeTemplatesOrDefault(entity?.metadataValue)
                }.distinctUntilChanged()

        suspend fun getTemplates(): List<String> =
            decodeTemplatesOrDefault(appMetadataDao.getByKey(KEY_CUSTOM_QUICK_REPLIES)?.metadataValue)

        suspend fun addTemplate(
            rawText: String,
            nowMillis: Long = System.currentTimeMillis(),
        ): CustomQuickReplyMutationResult =
            mutationMutex.withLock {
                val current = getTemplates()
                val result = validateAndAdd(current = current, rawText = rawText)
                if (result.isSuccess) {
                    persistTemplates(result.templates, nowMillis)
                }
                result
            }

        suspend fun updateTemplate(
            index: Int,
            rawText: String,
            nowMillis: Long = System.currentTimeMillis(),
        ): CustomQuickReplyMutationResult =
            mutationMutex.withLock {
                val current = getTemplates()
                val result = validateAndUpdate(current = current, index = index, rawText = rawText)
                if (result.isSuccess) {
                    persistTemplates(result.templates, nowMillis)
                }
                result
            }

        suspend fun deleteTemplate(
            index: Int,
            nowMillis: Long = System.currentTimeMillis(),
        ): List<String> =
            mutationMutex.withLock {
                val current = getTemplates()
                if (index !in current.indices) return@withLock current
                val updated = current.filterIndexed { i, _ -> i != index }
                persistTemplates(updated, nowMillis)
                updated
            }

        suspend fun reorderTemplate(
            fromIndex: Int,
            toIndex: Int,
            nowMillis: Long = System.currentTimeMillis(),
        ): CustomQuickReplyMutationResult =
            mutationMutex.withLock {
                val current = getTemplates()
                val result = validateAndReorder(current = current, fromIndex = fromIndex, toIndex = toIndex)
                if (result.isSuccess && fromIndex != toIndex) {
                    persistTemplates(result.templates, nowMillis)
                }
                result
            }

        suspend fun resetToDefaults(): List<String> =
            mutationMutex.withLock {
                appMetadataDao.deleteByKey(KEY_CUSTOM_QUICK_REPLIES)
                QuickReplyDefaults.DEFAULT_TEMPLATES
            }

        private suspend fun persistTemplates(
            templates: List<String>,
            nowMillis: Long,
        ) {
            appMetadataDao.upsertValue(
                key = KEY_CUSTOM_QUICK_REPLIES,
                value = encodeTemplates(templates),
                nowMillis = nowMillis,
            )
        }

        companion object {
            const val KEY_CUSTOM_QUICK_REPLIES = "custom_quick_replies_v1"
            const val MAX_TEMPLATE_LENGTH = QuickReplyDefaults.MAX_TEMPLATE_LENGTH
            const val MAX_TEMPLATES_COUNT = QuickReplyDefaults.MAX_TEMPLATES_COUNT

            fun validateAndAdd(
                current: List<String>,
                rawText: String,
            ): CustomQuickReplyMutationResult {
                val trimmed = rawText.trim()
                if (trimmed.isEmpty()) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.EMPTY)
                }
                if (trimmed.length > MAX_TEMPLATE_LENGTH) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.TOO_LONG)
                }
                if (current.size >= MAX_TEMPLATES_COUNT) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.LIMIT_REACHED)
                }
                if (current.any { it.equals(trimmed, ignoreCase = true) }) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.DUPLICATE)
                }
                return CustomQuickReplyMutationResult(current + trimmed)
            }

            fun validateAndUpdate(
                current: List<String>,
                index: Int,
                rawText: String,
            ): CustomQuickReplyMutationResult {
                if (index !in current.indices) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.INVALID_INDEX)
                }
                val trimmed = rawText.trim()
                if (trimmed.isEmpty()) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.EMPTY)
                }
                if (trimmed.length > MAX_TEMPLATE_LENGTH) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.TOO_LONG)
                }
                val duplicateExists =
                    current.withIndex().any { (i, existing) ->
                        i != index && existing.equals(trimmed, ignoreCase = true)
                    }
                if (duplicateExists) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.DUPLICATE)
                }
                val updated =
                    current.mapIndexed { i, existing ->
                        if (i == index) trimmed else existing
                    }
                return CustomQuickReplyMutationResult(updated)
            }

            fun validateAndReorder(
                current: List<String>,
                fromIndex: Int,
                toIndex: Int,
            ): CustomQuickReplyMutationResult {
                if (fromIndex !in current.indices || toIndex !in current.indices) {
                    return CustomQuickReplyMutationResult(current, CustomQuickReplyValidationError.INVALID_INDEX)
                }
                if (fromIndex == toIndex) {
                    return CustomQuickReplyMutationResult(current)
                }
                val mutable = current.toMutableList()
                val moved = mutable.removeAt(fromIndex)
                mutable.add(toIndex, moved)
                return CustomQuickReplyMutationResult(mutable)
            }

            fun encodeTemplates(templates: List<String>): String {
                val array = JSONArray()
                templates.forEach { template ->
                    val cleaned = template.trim()
                    if (cleaned.isNotEmpty()) {
                        array.put(cleaned)
                    }
                }
                return array.toString()
            }

            fun decodeTemplatesOrDefault(rawJson: String?): List<String> {
                if (rawJson == null) return QuickReplyDefaults.DEFAULT_TEMPLATES
                return runCatching {
                    val array = JSONArray(rawJson)
                    val parsed = ArrayList<String>(array.length())
                    for (index in 0 until array.length()) {
                        val value = array.optString(index, "").trim()
                        if (value.isNotEmpty()) {
                            parsed.add(value)
                        }
                    }
                    parsed
                }.getOrDefault(QuickReplyDefaults.DEFAULT_TEMPLATES)
            }
        }
    }
