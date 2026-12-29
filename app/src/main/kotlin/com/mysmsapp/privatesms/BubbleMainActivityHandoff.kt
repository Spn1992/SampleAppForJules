package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.telephony.SubscriptionManager
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

internal data class PendingBlockingHandoff(
    val sender: String,
    val reportBody: String? = null,
    val openReport: Boolean = false,
    val incidentTimestampEpochMillis: Long? = null,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
)

internal data class PendingVaultLockPinSetupHandoff(
    val senderAddress: String,
    val threadId: Long = -1L,
)

private enum class HandoffTokenKind {
    BLOCKING,
    VAULT_LOCK_PIN_SETUP,
    COMPOSE_ATTACHMENTS,
}

private data class IssuedHandoffToken(
    val kind: HandoffTokenKind,
    val expiresAtMs: Long,
)

private class SingleUseHandoffTokenStore(
    private val ttlMillis: Long = DEFAULT_TOKEN_TTL_MS,
    private val maxEntries: Int = MAX_PENDING_TOKENS,
) {
    private val secureRandom = SecureRandom()
    private val tokens = ConcurrentHashMap<String, IssuedHandoffToken>()

    @Volatile
    var nowMillisProvider: () -> Long = System::currentTimeMillis

    fun issue(kind: HandoffTokenKind): String {
        val now = nowMillisProvider()
        evictExpired(now)
        trimToCapacity()
        val token = generateRandomHexToken()
        tokens[token] = IssuedHandoffToken(kind = kind, expiresAtMs = now + ttlMillis)
        return token
    }

    fun consume(
        rawToken: String?,
        expectedKind: HandoffTokenKind,
    ): Boolean {
        val token = rawToken?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        val now = nowMillisProvider()
        evictExpired(now)
        val issued = tokens.remove(token) ?: return false
        return issued.kind == expectedKind && issued.expiresAtMs > now
    }

    private fun evictExpired(nowMillis: Long) {
        val iterator = tokens.entries.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().value.expiresAtMs <= nowMillis) {
                iterator.remove()
            }
        }
    }

    private fun trimToCapacity() {
        while (tokens.size >= maxEntries) {
            val oldestKey = tokens.entries.minByOrNull { it.value.expiresAtMs }?.key ?: break
            tokens.remove(oldestKey)
        }
    }

    private fun generateRandomHexToken(): String {
        val bytes = ByteArray(TOKEN_BYTE_LENGTH)
        secureRandom.nextBytes(bytes)
        return bytes.toHexString()
    }

    companion object {
        private const val TOKEN_BYTE_LENGTH = 16
        private const val DEFAULT_TOKEN_TTL_MS = 60_000L
        private const val MAX_PENDING_TOKENS = 64
    }
}

private val sharedHandoffTokenStore = SingleUseHandoffTokenStore()

/**
 * Single-use in-process handoff token helpers for authorized internal compose attachment handoffs
 * ([ComposeSmsEntryActivity] and [BubbleMainActivityHandoff.createForwardIntent]) into [MainActivity].
 */
internal object ComposeAttachmentHandoff {
    const val EXTRA_HANDOFF_TOKEN = BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN

    fun attachToken(target: Intent): Intent =
        target.apply {
            putExtra(EXTRA_HANDOFF_TOKEN, sharedHandoffTokenStore.issue(HandoffTokenKind.COMPOSE_ATTACHMENTS))
        }

    fun consumeToken(source: Intent?): Boolean =
        sharedHandoffTokenStore.consume(source?.getStringExtra(EXTRA_HANDOFF_TOKEN), HandoffTokenKind.COMPOSE_ATTACHMENTS)

    fun clearToken(target: Intent?) {
        target?.removeExtra(EXTRA_HANDOFF_TOKEN)
    }
}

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
    const val EXTRA_BLOCKING_INCIDENT_TIMESTAMP = "com.mysmsapp.privatesms.extra.BLOCKING_INCIDENT_TIMESTAMP"
    const val EXTRA_BLOCKING_SUBSCRIPTION_ID = "com.mysmsapp.privatesms.extra.BLOCKING_SUBSCRIPTION_ID"

    const val EXTRA_OPEN_VAULT_LOCK_PIN_SETUP = "com.mysmsapp.privatesms.extra.OPEN_VAULT_LOCK_PIN_SETUP"
    const val EXTRA_VAULT_LOCK_SENDER = "com.mysmsapp.privatesms.extra.VAULT_LOCK_SENDER"
    const val EXTRA_VAULT_LOCK_THREAD_ID = "com.mysmsapp.privatesms.extra.VAULT_LOCK_THREAD_ID"

    internal const val EXTRA_HANDOFF_TOKEN = "com.mysmsapp.privatesms.extra.HANDOFF_TOKEN"

    private const val HANDOFF_FLAGS =
        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP

    private val tokenStore = sharedHandoffTokenStore

    internal var nowMillisProvider: () -> Long
        get() = tokenStore.nowMillisProvider
        set(value) {
            tokenStore.nowMillisProvider = value
        }

    fun createForwardIntent(
        context: Context,
        body: String,
        attachmentUris: List<String> = emptyList(),
        recipients: String = "",
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
            val trimmedRecipients = recipients.trim()
            if (trimmedRecipients.isNotEmpty()) {
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, trimmedRecipients)
            }
            putExtra(ComposeDestination.EXTRA_BODY, body)
            if (attachmentUris.isNotEmpty()) {
                putStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS, ArrayList(attachmentUris))
                ComposeAttachmentHandoff.attachToken(this)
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

    @Suppress("LongParameterList")
    fun createBlockingIntent(
        context: Context,
        sender: String,
        reportBody: String? = null,
        openReport: Boolean = false,
        incidentTimestampEpochMillis: Long? = null,
        subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            flags = HANDOFF_FLAGS
            putExtra(EXTRA_OPEN_BLOCKING, true)
            putExtra(EXTRA_BLOCKING_SENDER, sender.trim())
            if (!reportBody.isNullOrBlank()) {
                putExtra(EXTRA_BLOCKING_REPORT_BODY, reportBody)
            }
            putExtra(EXTRA_BLOCKING_OPEN_REPORT, openReport)
            if (incidentTimestampEpochMillis != null && incidentTimestampEpochMillis > 0L) {
                putExtra(EXTRA_BLOCKING_INCIDENT_TIMESTAMP, incidentTimestampEpochMillis)
            }
            if (subscriptionId >= 0) {
                putExtra(EXTRA_BLOCKING_SUBSCRIPTION_ID, subscriptionId)
            }
            putExtra(EXTRA_HANDOFF_TOKEN, tokenStore.issue(HandoffTokenKind.BLOCKING))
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
            putExtra(EXTRA_HANDOFF_TOKEN, tokenStore.issue(HandoffTokenKind.VAULT_LOCK_PIN_SETUP))
        }

    fun extractBlockingHandoff(source: Intent?): PendingBlockingHandoff? {
        if (source == null || !source.getBooleanExtra(EXTRA_OPEN_BLOCKING, false)) {
            return null
        }
        val tokenValid = tokenStore.consume(source.getStringExtra(EXTRA_HANDOFF_TOKEN), HandoffTokenKind.BLOCKING)
        if (!tokenValid) return null
        val sender = source.getStringExtra(EXTRA_BLOCKING_SENDER)?.trim().orEmpty()
        val reportBody = source.getStringExtra(EXTRA_BLOCKING_REPORT_BODY)?.takeIf { it.isNotBlank() }
        val openReport = source.getBooleanExtra(EXTRA_BLOCKING_OPEN_REPORT, false)
        val incidentTimestampEpochMillis =
            source.getLongExtra(EXTRA_BLOCKING_INCIDENT_TIMESTAMP, 0L).takeIf { it > 0L }
        val subscriptionId =
            source.getIntExtra(EXTRA_BLOCKING_SUBSCRIPTION_ID, SubscriptionManager.INVALID_SUBSCRIPTION_ID)
        return PendingBlockingHandoff(
            sender = sender,
            reportBody = reportBody,
            openReport = openReport,
            incidentTimestampEpochMillis = incidentTimestampEpochMillis,
            subscriptionId = subscriptionId,
        )
    }

    fun clearBlockingHandoffExtras(target: Intent?) {
        target?.removeExtra(EXTRA_OPEN_BLOCKING)
        target?.removeExtra(EXTRA_BLOCKING_SENDER)
        target?.removeExtra(EXTRA_BLOCKING_REPORT_BODY)
        target?.removeExtra(EXTRA_BLOCKING_OPEN_REPORT)
        target?.removeExtra(EXTRA_BLOCKING_INCIDENT_TIMESTAMP)
        target?.removeExtra(EXTRA_BLOCKING_SUBSCRIPTION_ID)
        target?.removeExtra(EXTRA_HANDOFF_TOKEN)
    }

    fun extractVaultLockPinSetupHandoff(source: Intent?): PendingVaultLockPinSetupHandoff? {
        if (source == null || !source.getBooleanExtra(EXTRA_OPEN_VAULT_LOCK_PIN_SETUP, false)) {
            return null
        }
        val tokenValid =
            tokenStore.consume(source.getStringExtra(EXTRA_HANDOFF_TOKEN), HandoffTokenKind.VAULT_LOCK_PIN_SETUP)
        if (!tokenValid) return null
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
        target?.removeExtra(EXTRA_HANDOFF_TOKEN)
    }
}
