package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.feature.compose.ComposeDestination

internal data class PendingBlockingHandoff(
    val sender: String,
    val reportBody: String? = null,
    val openReport: Boolean = false,
)

internal data class PendingVaultLockPinSetupHandoff(
    val senderAddress: String,
    val threadId: Long = -1L,
)

/**
 * Explicit [MainActivity] intent handoff builders and extractors used by
 * [BubbleConversationActivity] for cross-screen flows (Forward, Compose to participant, Open
 * conversation, Open Scheduler, Block sender / Report spam 1909, and Vault PIN setup).
 */
internal object BubbleMainActivityHandoff {
    const val EXTRA_OPEN_BLOCKING = "com.mysmsapp.privatesms.extra.OPEN_BLOCKING"
    const val EXTRA_BLOCKING_SENDER = "com.mysmsapp.privatesms.extra.BLOCKING_SENDER"
    const val EXTRA_BLOCKING_REPORT_BODY = "com.mysmsapp.privatesms.extra.BLOCKING_REPORT_BODY"
    const val EXTRA_BLOCKING_OPEN_REPORT = "com.mysmsapp.privatesms.extra.BLOCKING_OPEN_REPORT"

    const val EXTRA_OPEN_VAULT_LOCK_PIN_SETUP = "com.mysmsapp.privatesms.extra.OPEN_VAULT_LOCK_PIN_SETUP"
    const val EXTRA_VAULT_LOCK_SENDER = "com.mysmsapp.privatesms.extra.VAULT_LOCK_SENDER"
    const val EXTRA_VAULT_LOCK_THREAD_ID = "com.mysmsapp.privatesms.extra.VAULT_LOCK_THREAD_ID"

    private const val HANDOFF_FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP

    fun createForwardIntent(
        context: Context,
        body: String,
        attachmentUris: List<String> = emptyList(),
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
            putExtra(ComposeDestination.EXTRA_BODY, body)
            if (attachmentUris.isNotEmpty()) {
                putStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS, ArrayList(attachmentUris))
            }
        }

    fun createComposeToRecipientIntent(
        context: Context,
        recipient: String,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
            putExtra(ComposeDestination.EXTRA_RECIPIENTS, recipient.trim())
        }

    fun createConversationIntent(
        context: Context,
        senderAddress: String,
        threadId: Long,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, senderAddress.trim())
            putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, threadId)
        }

    fun createSchedulerIntent(context: Context): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(
                NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION,
                NotificationActionContract.DESTINATION_SCHEDULER,
            )
        }

    fun createBlockingIntent(
        context: Context,
        sender: String,
        reportBody: String? = null,
        openReport: Boolean = false,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(EXTRA_OPEN_BLOCKING, true)
            putExtra(EXTRA_BLOCKING_SENDER, sender.trim())
            if (!reportBody.isNullOrBlank()) {
                putExtra(EXTRA_BLOCKING_REPORT_BODY, reportBody)
            }
            putExtra(EXTRA_BLOCKING_OPEN_REPORT, openReport)
        }

    fun createVaultPinSetupForConversationIntent(
        context: Context,
        senderAddress: String,
        threadId: Long,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(EXTRA_OPEN_VAULT_LOCK_PIN_SETUP, true)
            putExtra(EXTRA_VAULT_LOCK_SENDER, senderAddress.trim())
            putExtra(EXTRA_VAULT_LOCK_THREAD_ID, threadId)
        }

    fun extractBlockingHandoff(source: Intent?): PendingBlockingHandoff? {
        if (source == null || !source.getBooleanExtra(EXTRA_OPEN_BLOCKING, false)) {
            return null
        }
        val sender = source.getStringExtra(EXTRA_BLOCKING_SENDER)?.trim().orEmpty()
        val reportBody = source.getStringExtra(EXTRA_BLOCKING_REPORT_BODY)?.takeIf { it.isNotBlank() }
        val openReport = source.getBooleanExtra(EXTRA_BLOCKING_OPEN_REPORT, false)
        return PendingBlockingHandoff(
            sender = sender,
            reportBody = reportBody,
            openReport = openReport,
        )
    }

    fun clearBlockingHandoffExtras(target: Intent?) {
        target?.removeExtra(EXTRA_OPEN_BLOCKING)
        target?.removeExtra(EXTRA_BLOCKING_SENDER)
        target?.removeExtra(EXTRA_BLOCKING_REPORT_BODY)
        target?.removeExtra(EXTRA_BLOCKING_OPEN_REPORT)
    }

    fun extractVaultLockPinSetupHandoff(source: Intent?): PendingVaultLockPinSetupHandoff? {
        if (source == null || !source.getBooleanExtra(EXTRA_OPEN_VAULT_LOCK_PIN_SETUP, false)) {
            return null
        }
        val sender = source.getStringExtra(EXTRA_VAULT_LOCK_SENDER)?.trim().orEmpty()
        val threadId = source.getLongExtra(EXTRA_VAULT_LOCK_THREAD_ID, -1L)
        if (sender.isEmpty() && threadId <= 0L) return null
        return PendingVaultLockPinSetupHandoff(
            senderAddress = sender,
            threadId = threadId,
        )
    }

    fun clearVaultLockPinSetupHandoffExtras(target: Intent?) {
        target?.removeExtra(EXTRA_OPEN_VAULT_LOCK_PIN_SETUP)
        target?.removeExtra(EXTRA_VAULT_LOCK_SENDER)
        target?.removeExtra(EXTRA_VAULT_LOCK_THREAD_ID)
    }
}
