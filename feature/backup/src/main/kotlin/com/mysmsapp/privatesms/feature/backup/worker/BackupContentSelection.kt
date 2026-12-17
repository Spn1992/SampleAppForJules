package com.mysmsapp.privatesms.feature.backup.worker

import kotlinx.serialization.Serializable

/**
 * User-configurable dataset selection for encrypted `PSMSBK01` backups.
 * SMS messages are always included to preserve core messaging integrity; MMS attachments and
 * optional app-managed datasets can be excluded cleanly.
 */
@Serializable
data class BackupContentSelection(
    val includeMmsAttachments: Boolean = true,
    val includeRules: Boolean = true,
    val includeReminders: Boolean = true,
    val includeFinance: Boolean = true,
    val includeSettings: Boolean = true,
) {
    fun summaryLabel(): String {
        val parts = mutableListOf("SMS")
        if (includeMmsAttachments) parts += "MMS attachments"
        if (includeRules) parts += "Rules"
        if (includeReminders) parts += "Reminders"
        if (includeFinance) parts += "Finance"
        if (includeSettings) parts += "Settings"
        return parts.joinToString(" · ")
    }
}
