package com.mysmsapp.privatesms.feature.backup.restore

import com.mysmsapp.privatesms.feature.backup.RestoreSimRemappingReport
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord

/**
 * User-configurable dataset selection for selective restore from `.psmsbak` archives.
 *
 * Defaults to restoring all datasets for backwards compatibility with non-interactive callers.
 */
data class RestoreContentSelection(
    val includeSms: Boolean = true,
    val includeMmsAttachments: Boolean = true,
    val includeRules: Boolean = true,
    val includeReminders: Boolean = true,
    val includeFinance: Boolean = true,
    val includeSettings: Boolean = true,
) {
    val hasAnySelection: Boolean
        get() =
            includeSms ||
                includeMmsAttachments ||
                includeRules ||
                includeReminders ||
                includeFinance ||
                includeSettings
}

/**
 * Post-unlock summary of an authenticated `.psmsbak` archive computed during Pass 1 decryption.
 *
 * Preserves zero-knowledge encryption: counts are computed only after authenticated decryption
 * and are never stored in plaintext headers or Drive metadata.
 */
data class RestoreArchivePreview(
    val smsCount: Int = 0,
    val mmsCount: Int = 0,
    val attachmentCount: Int = 0,
    val rulesCount: Int = 0,
    val remindersCount: Int = 0,
    val financeCount: Int = 0,
    val settingsCount: Int = 0,
    val vaultAndTrashCount: Int = 0,
    val conflictingMessageCount: Int = 0,
    val schemaVersion: Int = 1,
    val simSubscriptions: List<SimSubscriptionBackupRecord> = emptyList(),
    val simRemappingReport: RestoreSimRemappingReport = RestoreSimRemappingReport(),
) {
    val totalMessageCount: Int
        get() = smsCount + mmsCount + vaultAndTrashCount

    fun defaultSelection(): RestoreContentSelection =
        RestoreContentSelection(
            includeSms = totalMessageCount > 0,
            includeMmsAttachments = attachmentCount > 0,
            includeRules = rulesCount > 0,
            includeReminders = remindersCount > 0,
            includeFinance = financeCount > 0,
            includeSettings = settingsCount > 0,
        )
}
