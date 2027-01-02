package com.mysmsapp.privatesms.feature.backup.worker

import android.content.res.Resources
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.feature.backup.R
import kotlinx.serialization.Serializable

/**
 * Date-range preset for bounding local backup scope.
 */
@Serializable
enum class BackupDateRangePreset {
    ALL_TIME,
    LAST_30_DAYS,
    LAST_90_DAYS,
    LAST_YEAR,
    CUSTOM,
}

/**
 * Resolved timestamp, conversation thread, and optional SMS clutter exclusion filter
 * evaluated during estimation and streaming export.
 */
data class BackupScopeFilter(
    val startEpochMs: Long? = null,
    val endEpochMs: Long? = null,
    val includedThreadIds: Set<Long> = emptySet(),
    val excludeOtp: Boolean = false,
    val excludePromotions: Boolean = false,
    val excludeSpam: Boolean = false,
) {
    val hasClutterExclusions: Boolean
        get() = excludeOtp || excludePromotions || excludeSpam

    val hasDateOrThreadScope: Boolean
        get() = startEpochMs != null || endEpochMs != null || includedThreadIds.isNotEmpty()

    val isDatasetScopeUnfiltered: Boolean
        get() = !hasDateOrThreadScope

    val isUnfiltered: Boolean
        get() = isDatasetScopeUnfiltered && !hasClutterExclusions

    fun withoutClutterExclusions(): BackupScopeFilter =
        if (!hasClutterExclusions) {
            this
        } else {
            copy(
                excludeOtp = false,
                excludePromotions = false,
                excludeSpam = false,
            )
        }

    fun matchesMessage(
        timestampEpochMs: Long,
        threadId: Long?,
        category: String? = null,
        labels: Collection<String> = emptyList(),
    ): Boolean {
        val afterStart = startEpochMs == null || timestampEpochMs >= startEpochMs
        val beforeEnd = endEpochMs == null || timestampEpochMs <= endEpochMs
        val matchesThread = includedThreadIds.isEmpty() || (threadId != null && threadId in includedThreadIds)
        if (!afterStart || !beforeEnd || !matchesThread) return false
        return !isExcludedClutter(category = category, labels = labels)
    }

    private fun isExcludedClutter(
        category: String?,
        labels: Collection<String>,
    ): Boolean {
        if (!hasClutterExclusions) return false
        val normalizedCategory = category?.trim().orEmpty()
        val isPromo =
            excludePromotions &&
                (
                    normalizedCategory.equals(SmsCategory.PROMOTIONS.name, ignoreCase = true) ||
                        normalizedCategory.equals(SmsCategory.PROMOTIONS.displayName, ignoreCase = true)
                )
        val isSpam =
            excludeSpam &&
                (
                    normalizedCategory.equals(SmsCategory.SPAM.name, ignoreCase = true) ||
                        normalizedCategory.equals(SmsCategory.SPAM.displayName, ignoreCase = true)
                )
        val isOtp =
            excludeOtp &&
                labels.any { label ->
                    label.trim().equals(MessageLabel.OTP.name, ignoreCase = true)
                }
        return isPromo || isSpam || isOtp
    }
}

/**
 * User-configurable dataset selection and optional message scope for encrypted `PSMSBK01` backups.
 * SMS messages are always included to preserve core messaging integrity; MMS attachments,
 * optional app-managed datasets, date-range cutoffs, selected conversations, and opt-in
 * SMS clutter exclusions can be configured cleanly.
 */
@Serializable
data class BackupContentSelection(
    val includeMmsAttachments: Boolean = true,
    val includeRules: Boolean = true,
    val includeReminders: Boolean = true,
    val includeFinance: Boolean = true,
    val includeSettings: Boolean = true,
    val dateRangePreset: BackupDateRangePreset = BackupDateRangePreset.ALL_TIME,
    val customDateRangeStartEpochMs: Long? = null,
    val customDateRangeEndEpochMs: Long? = null,
    val includedThreadIds: Set<Long> = emptySet(),
    val excludeOtp: Boolean = false,
    val excludePromotions: Boolean = false,
    val excludeSpam: Boolean = false,
) {
    val hasClutterExclusions: Boolean
        get() = excludeOtp || excludePromotions || excludeSpam

    val hasScopeFilters: Boolean
        get() =
            dateRangePreset != BackupDateRangePreset.ALL_TIME ||
                includedThreadIds.isNotEmpty() ||
                hasClutterExclusions

    fun resolveScopeFilter(nowEpochMs: Long): BackupScopeFilter {
        val (startMs, endMs) =
            when (dateRangePreset) {
                BackupDateRangePreset.ALL_TIME -> null to null
                BackupDateRangePreset.LAST_30_DAYS -> (nowEpochMs - DAYS_30_MS).coerceAtLeast(0L) to null
                BackupDateRangePreset.LAST_90_DAYS -> (nowEpochMs - DAYS_90_MS).coerceAtLeast(0L) to null
                BackupDateRangePreset.LAST_YEAR -> (nowEpochMs - DAYS_365_MS).coerceAtLeast(0L) to null
                BackupDateRangePreset.CUSTOM -> {
                    val rawStart = customDateRangeStartEpochMs
                    val rawEnd = customDateRangeEndEpochMs
                    if (rawStart != null && rawEnd != null && rawStart > rawEnd) {
                        rawEnd to rawStart
                    } else {
                        rawStart to rawEnd
                    }
                }
            }
        return BackupScopeFilter(
            startEpochMs = startMs,
            endEpochMs = endMs,
            includedThreadIds = includedThreadIds,
            excludeOtp = excludeOtp,
            excludePromotions = excludePromotions,
            excludeSpam = excludeSpam,
        )
    }

    fun summaryLabel(resources: Resources? = null): String {
        val parts = mutableListOf(resources?.getString(R.string.backup_content_sms) ?: "SMS")
        if (includeMmsAttachments) {
            parts += resources?.getString(R.string.backup_content_mms_attachments) ?: "MMS attachments"
        }
        if (includeRules) {
            parts += resources?.getString(R.string.backup_content_rules) ?: "Rules"
        }
        if (includeReminders) {
            parts += resources?.getString(R.string.backup_content_reminders) ?: "Reminders"
        }
        if (includeFinance) {
            parts += resources?.getString(R.string.backup_content_finance) ?: "Finance"
        }
        if (includeSettings) {
            parts += resources?.getString(R.string.backup_content_settings) ?: "Settings"
        }
        return parts.joinToString(" · ")
    }

    companion object {
        private const val MILLIS_PER_DAY = 24L * 60L * 60L * 1000L
        const val DAYS_30_MS: Long = 30L * MILLIS_PER_DAY
        const val DAYS_90_MS: Long = 90L * MILLIS_PER_DAY
        const val DAYS_365_MS: Long = 365L * MILLIS_PER_DAY
    }

    fun toArchiveScopeSummary(scopeFilter: BackupScopeFilter): com.mysmsapp.privatesms.feature.backup.BackupArchiveScopeSummary =
        com.mysmsapp.privatesms.feature.backup.BackupArchiveScopeSummary(
            dateRangePreset = dateRangePreset.name,
            startEpochMs = scopeFilter.startEpochMs,
            endEpochMs = scopeFilter.endEpochMs,
            selectedConversationCount = scopeFilter.includedThreadIds.size.takeIf { it > 0 },
            includeMmsAttachments = includeMmsAttachments,
            excludeOtp = excludeOtp,
            excludePromotions = excludePromotions,
            excludeSpam = excludeSpam,
        )
}
