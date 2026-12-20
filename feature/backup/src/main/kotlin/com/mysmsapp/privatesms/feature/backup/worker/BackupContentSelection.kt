package com.mysmsapp.privatesms.feature.backup.worker

import android.content.res.Resources
import com.mysmsapp.privatesms.feature.backup.R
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
}
