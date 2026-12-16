package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Dispatches privacy-hardened system notifications on channels declared in
 * [NotificationChannelsContract] (`SPEC.md` Sections 2 & 4.1).
 *
 * All notifications set `VISIBILITY_PRIVATE` with an explicit redacted `publicVersion` so lock
 * screens never expose sender headers, phone numbers, message bodies, or OTP values.
 */
interface SmsNotificationDispatcher {
    fun ensureChannelsRegistered()

    fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
    )

    @Suppress("LongParameterList")
    fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String?,
    ) = notifyIncomingSms(
        messageUri = messageUri,
        sender = sender,
        body = body,
        subId = subId,
        threadId = threadId,
    )

    fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int = -1,
        threadId: Long? = null,
    )

    @Suppress("LongParameterList")
    fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String?,
    ) = notifyIncomingMms(
        mmsUri = mmsUri,
        sender = sender,
        subject = subject,
        retryableDownloadPending = retryableDownloadPending,
        subId = subId,
        threadId = threadId,
    )

    fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
    )

    fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
        threadId: Long?,
        recipientDisplayName: String? = null,
    ) = notifyFailedMessage(messageUri, recipient)

    @Suppress("LongParameterList")
    fun appendInlineReply(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long? = null,
        subId: Int = -1,
        senderDisplayName: String? = null,
    ) = Unit

    fun cancelThreadNotification(notificationId: Int) = Unit

    fun cancelAllActiveNotifications() = Unit
}

/**
 * Shared fail-closed Whole-App Lock state check for notifications and quick actions.
 * Returns `true` whenever auth state has not yet hydrated, Whole-App Lock is enabled, or
 * persisted lock state failed to read, and the current session is not unlocked.
 */
fun VaultAuthSessionManager.isWholeAppLocked(): Boolean =
    (!isAuthStateHydrated.value || isAppLockEnabled.value || hasPinStorageReadError.value) && !isAppUnlocked.value

object NotificationChannelRouter {
    const val CHANNEL_PERSONAL = "messages_personal"
    const val CHANNEL_TRANSACTIONS = "messages_transactions"
    const val CHANNEL_OTP = "messages_otp"
    const val CHANNEL_PROMOTIONS = "messages_promotions"
    const val CHANNEL_FAILED = "failed_messages"

    private val otpKeywordRegex =
        Regex(
            pattern = "\\b(otp|one[-\\s]?time\\s+password|verification\\s+code|login\\s+code|passcode)\\b",
            option = RegexOption.IGNORE_CASE,
        )
    private val otpDigitsRegex = Regex("\\b\\d{4,8}\\b")

    fun isOtpMessage(body: String): Boolean = otpKeywordRegex.containsMatchIn(body) && otpDigitsRegex.containsMatchIn(body)

    fun extractOtpCode(body: String): String? = if (isOtpMessage(body)) otpDigitsRegex.find(body)?.value else null

    fun selectIncomingChannelId(
        sender: String?,
        body: String?,
    ): String {
        val text = body.orEmpty()
        if (isOtpMessage(text)) {
            return CHANNEL_OTP
        }
        val normalizedSender = sender.orEmpty().trim().uppercase(Locale.ROOT)
        return when {
            normalizedSender.endsWith("-P") || normalizedSender.startsWith("140") -> CHANNEL_PROMOTIONS
            normalizedSender.endsWith("-T") ||
                normalizedSender.endsWith("-S") ||
                normalizedSender.endsWith("-G") -> CHANNEL_TRANSACTIONS
            else -> CHANNEL_PERSONAL
        }
    }
}

@Singleton
class AndroidSmsNotificationDispatcher private constructor(
    private val context: Context,
    private val privacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
) : SmsNotificationDispatcher {
    private data class ThreadMessageEntry(
        val text: String,
        val timestampMs: Long,
        val senderName: String?,
    )

    private data class ThreadNotificationState(
        val channelId: String,
        val sender: String,
        val senderDisplayName: String? = null,
        val threadId: Long?,
        val subId: Int,
        val messages: List<ThreadMessageEntry> = emptyList(),
    )

    private val threadStates = ConcurrentHashMap<Int, ThreadNotificationState>()

    @Inject
    constructor(
        @ApplicationContext context: Context,
        privacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
    ) : this(
        context = context,
        privacyFilterProvider = { privacyFilter.get() },
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ) : this(
        context = context,
        privacyFilterProvider = null,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
    )

    constructor(
        context: Context,
        privacyFilter: MessageNotificationPrivacyFilter,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ) : this(
        context = context,
        privacyFilterProvider = { privacyFilter },
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
    )

    override fun ensureChannelsRegistered() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (spec in NotificationChannelsContract.allChannels) {
            val importance =
                if (spec.silentByDefault) {
                    NotificationManager.IMPORTANCE_LOW
                } else {
                    NotificationManager.IMPORTANCE_HIGH
                }
            val channel =
                NotificationChannel(
                    spec.channelId,
                    channelDisplayName(spec.channelId),
                    importance,
                ).apply {
                    if (spec.silentByDefault) {
                        setSound(null, null)
                        enableVibration(false)
                    }
                    lockscreenVisibility =
                        if (spec.redactSensitiveLockScreenPreview) {
                            Notification.VISIBILITY_PRIVATE
                        } else {
                            Notification.VISIBILITY_PUBLIC
                        }
                }
            manager.createNotificationChannel(channel)
        }
    }

    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
    ) {
        notifyIncomingSms(
            messageUri = messageUri,
            sender = sender,
            body = body,
            subId = subId,
            threadId = threadId,
            senderDisplayName = null,
        )
    }

    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
    ) {
        if (!isIncomingNotificationPermitted(threadId, sender, messageUri, body)) return
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.selectIncomingChannelId(sender, body)
        val notificationId = threadNotificationId(threadId = threadId, sender = sender)
        if (isWholeAppLocked()) {
            threadStates.remove(notificationId)
            val notification =
                buildRedactedLockedNotification(
                    notificationId = notificationId,
                    channelId = channelId,
                    redactedText = "New message",
                    silentOverride = false,
                )
            postGroupSummaryNotification(channelId = channelId)
            postSafely(notificationId, notification)
            return
        }
        val cleanDisplayName = senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        val displayTitle = cleanDisplayName ?: sender.ifBlank { "New message" }
        val otpCode = NotificationChannelRouter.extractOtpCode(body)

        val entries =
            recordThreadMessage(
                notificationId = notificationId,
                channelId = channelId,
                sender = sender,
                senderDisplayName = cleanDisplayName,
                threadId = threadId,
                subId = subId,
                entry =
                    ThreadMessageEntry(
                        text = body,
                        timestampMs = System.currentTimeMillis(),
                        senderName = displayTitle,
                    ),
            )

        val notification =
            buildIncomingMessagingNotification(
                notificationId = notificationId,
                channelId = channelId,
                sender = sender,
                displayTitle = displayTitle,
                previewText = body,
                redactedText = "New message",
                threadId = threadId,
                subId = subId,
                entries = entries,
                otpCode = otpCode,
                messageUri = messageUri,
                silentOverride = false,
            )

        postGroupSummaryNotification(channelId = channelId)
        postSafely(notificationId, notification)
    }

    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
    ) {
        notifyIncomingMms(
            mmsUri = mmsUri,
            sender = sender,
            subject = subject,
            retryableDownloadPending = retryableDownloadPending,
            subId = subId,
            threadId = threadId,
            senderDisplayName = null,
        )
    }

    @Suppress("LongMethod")
    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
    ) {
        if (!isIncomingNotificationPermitted(threadId, sender, mmsUri, subject)) return
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.selectIncomingChannelId(sender, subject)
        val normalizedSender = sender.orEmpty().trim()
        val notificationId = threadNotificationId(threadId = threadId, sender = normalizedSender)
        if (isWholeAppLocked()) {
            threadStates.remove(notificationId)
            val notification =
                buildRedactedLockedNotification(
                    notificationId = notificationId,
                    channelId = channelId,
                    redactedText = "New multimedia message",
                    silentOverride = false,
                )
            postGroupSummaryNotification(channelId = channelId)
            postSafely(notificationId, notification)
            return
        }
        val cleanDisplayName = senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        val displayTitle = cleanDisplayName ?: normalizedSender.ifBlank { "New MMS" }
        val preview =
            when {
                retryableDownloadPending -> "MMS ready to download when mobile data is available"
                !subject.isNullOrBlank() -> "MMS · $subject"
                else -> "New multimedia message"
            }
        val otpCode = subject?.let(NotificationChannelRouter::extractOtpCode)

        val entries =
            recordThreadMessage(
                notificationId = notificationId,
                channelId = channelId,
                sender = normalizedSender,
                senderDisplayName = cleanDisplayName,
                threadId = threadId,
                subId = subId,
                entry =
                    ThreadMessageEntry(
                        text = preview,
                        timestampMs = System.currentTimeMillis(),
                        senderName = displayTitle,
                    ),
            )

        val notification =
            buildIncomingMessagingNotification(
                notificationId = notificationId,
                channelId = channelId,
                sender = normalizedSender,
                displayTitle = displayTitle,
                previewText = preview,
                redactedText = "New multimedia message",
                threadId = threadId,
                subId = subId,
                entries = entries,
                otpCode = otpCode,
                messageUri = mmsUri,
                silentOverride = false,
            )

        postGroupSummaryNotification(channelId = channelId)
        postSafely(notificationId, notification)
    }

    override fun appendInlineReply(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long?,
        subId: Int,
        senderDisplayName: String?,
    ) {
        if (replyText.isBlank()) return
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val existing = threadStates[notificationId]
        val channelId = existing?.channelId ?: NotificationChannelRouter.CHANNEL_PERSONAL
        if (isWholeAppLocked()) {
            threadStates.remove(notificationId)
            val notification =
                buildRedactedLockedNotification(
                    notificationId = notificationId,
                    channelId = channelId,
                    redactedText = "New message",
                    silentOverride = true,
                )
            postSafely(notificationId, notification)
            return
        }
        val effectiveSender = sender.ifBlank { existing?.sender.orEmpty() }
        val effectiveThreadId = threadId?.takeIf { it > 0L } ?: existing?.threadId
        val effectiveSubId = if (subId >= 0) subId else (existing?.subId ?: -1)
        val effectiveDisplayName =
            senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing?.senderDisplayName?.takeIf { it.isNotBlank() }
        val displayTitle = effectiveDisplayName ?: effectiveSender.ifBlank { "Conversation" }

        val entries =
            recordThreadMessage(
                notificationId = notificationId,
                channelId = channelId,
                sender = effectiveSender,
                senderDisplayName = effectiveDisplayName,
                threadId = effectiveThreadId,
                subId = effectiveSubId,
                entry =
                    ThreadMessageEntry(
                        text = replyText,
                        timestampMs = System.currentTimeMillis(),
                        senderName = null,
                    ),
            )

        val notification =
            buildIncomingMessagingNotification(
                notificationId = notificationId,
                channelId = channelId,
                sender = effectiveSender,
                displayTitle = displayTitle,
                previewText = replyText,
                redactedText = "New message",
                threadId = effectiveThreadId,
                subId = effectiveSubId,
                entries = entries,
                otpCode = null,
                silentOverride = true,
            )

        postSafely(notificationId, notification)
    }

    override fun cancelThreadNotification(notificationId: Int) {
        threadStates.remove(notificationId)
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (notificationId > 0) {
            manager.cancel(notificationId)
        }
        val remainingGroupChildren =
            runCatching {
                manager.activeNotifications.count { sbn ->
                    sbn.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID &&
                        sbn.notification.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES
                }
            }.getOrDefault(0)
        if (remainingGroupChildren == 0) {
            manager.cancel(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID)
        }
    }

    override fun cancelAllActiveNotifications() {
        val trackedIds = threadStates.keys.toList()
        threadStates.clear()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        for (id in trackedIds) {
            if (id > 0) {
                manager.cancel(id)
            }
        }
        val activeIdsToCancel =
            runCatching {
                manager.activeNotifications
                    .filter { sbn ->
                        sbn.id == NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID ||
                            sbn.notification.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES ||
                            sbn.notification.channelId in MESSAGE_NOTIFICATION_CHANNEL_IDS
                    }.map { it.id }
            }.getOrDefault(emptyList())
        for (id in activeIdsToCancel) {
            manager.cancel(id)
        }
        manager.cancel(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID)
    }

    override fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
    ) = notifyFailedMessage(
        messageUri = messageUri,
        recipient = recipient,
        threadId = null,
        recipientDisplayName = null,
    )

    override fun notifyFailedMessage(
        messageUri: Uri?,
        recipient: String,
        threadId: Long?,
        recipientDisplayName: String?,
    ) {
        ensureChannelsRegistered()
        if (!canPostNotifications()) return

        val channelId = NotificationChannelRouter.CHANNEL_FAILED
        val isLocked = isWholeAppLocked()
        val displayRecipient =
            recipientDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: recipient.trim()
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = "Message not sent",
            )
        val notification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(if (isLocked) AppBrandConfig.DEFAULT_APP_NAME else "Message not sent")
                .setContentText(
                    when {
                        isLocked -> "Message not sent"
                        displayRecipient.isNotBlank() -> "Tap to review failed reply to $displayRecipient"
                        else -> "Tap to review failed message"
                    },
                ).setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .apply {
                    buildLaunchPendingIntent(
                        requestCode = notificationIdFor(messageUri, "failed"),
                        sender = if (isLocked) null else recipient.takeIf { it.isNotBlank() },
                        threadId = if (isLocked) null else threadId,
                    )?.let {
                        setContentIntent(it)
                    }
                }.build()

        postSafely(notificationIdFor(messageUri, "failed"), notification)
    }

    private fun buildRedactedLockedNotification(
        notificationId: Int,
        channelId: String,
        redactedText: String,
        silentOverride: Boolean,
    ): Notification {
        val channelSpec = NotificationChannelsContract.allChannels.firstOrNull { it.channelId == channelId }
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = redactedText,
            )
        val builder =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
                .setContentText(redactedText)
                .setGroup(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .setSilent(silentOverride || channelSpec?.silentByDefault == true)

        buildLaunchPendingIntent(requestCode = notificationId)?.let { builder.setContentIntent(it) }
        return builder.build()
    }

    private fun isWholeAppLocked(): Boolean {
        val provider = vaultAuthSessionManagerProvider ?: return false
        return runCatching { provider.invoke() }.fold(
            onSuccess = { manager -> manager?.isWholeAppLocked() == true },
            onFailure = { true },
        )
    }

    @Suppress("LongMethod", "LongParameterList")
    private fun buildIncomingMessagingNotification(
        notificationId: Int,
        channelId: String,
        sender: String,
        displayTitle: String,
        previewText: String,
        redactedText: String,
        threadId: Long?,
        subId: Int,
        entries: List<ThreadMessageEntry>,
        otpCode: String?,
        messageUri: Uri? = null,
        silentOverride: Boolean,
    ): Notification {
        val channelSpec = NotificationChannelsContract.allChannels.firstOrNull { it.channelId == channelId }
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = redactedText,
            )
        val selfPerson =
            Person
                .Builder()
                .setName("Me")
                .setKey("self")
                .build()
        val messagingStyle = NotificationCompat.MessagingStyle(selfPerson)
        for (entry in entries) {
            val senderPerson =
                entry.senderName?.let { name ->
                    Person
                        .Builder()
                        .setName(name)
                        .setKey(sender.ifBlank { name })
                        .build()
                }
            messagingStyle.addMessage(entry.text, entry.timestampMs, senderPerson)
        }

        val builder =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(displayTitle)
                .setContentText(previewText)
                .setStyle(messagingStyle)
                .setGroup(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .setSilent(silentOverride || channelSpec?.silentByDefault == true)

        buildLaunchPendingIntent(
            requestCode = notificationId,
            sender = sender.takeIf { it.isNotBlank() },
            threadId = threadId,
        )?.let { builder.setContentIntent(it) }

        if (otpCode != null) {
            builder.addAction(
                buildCopyOtpAction(
                    notificationId = notificationId,
                    otpCode = otpCode,
                    sender = sender,
                    threadId = threadId,
                ),
            )
            builder.addAction(
                buildCopyAndDeleteOtpAction(
                    notificationId = notificationId,
                    otpCode = otpCode,
                    sender = sender,
                    threadId = threadId,
                    messageUri = messageUri,
                ),
            )
        } else if (channelId != NotificationChannelRouter.CHANNEL_OTP && sender.isNotBlank()) {
            builder.addAction(
                buildReplyAction(
                    notificationId = notificationId,
                    sender = sender,
                    threadId = threadId,
                    subId = subId,
                ),
            )
        }

        builder.addAction(
            buildMarkAsReadAction(
                notificationId = notificationId,
                sender = sender,
                threadId = threadId,
            ),
        )

        if (otpCode == null && channelId != NotificationChannelRouter.CHANNEL_OTP && sender.isNotBlank()) {
            builder.addAction(
                buildBlockSenderAction(
                    notificationId = notificationId,
                    sender = sender,
                    threadId = threadId,
                ),
            )
        }

        return builder.build()
    }

    private fun postGroupSummaryNotification(channelId: String) {
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = "New messages",
            )
        val summary =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
                .setContentText("New messages")
                .setStyle(
                    NotificationCompat
                        .InboxStyle()
                        .setSummaryText("New messages"),
                ).setGroup(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES)
                .setGroupSummary(true)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .setSilent(true)
                .apply {
                    buildLaunchPendingIntent(
                        requestCode = NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID,
                    )?.let { setContentIntent(it) }
                }.build()

        postSafely(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID, summary)
    }

    private fun buildReplyAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
        subId: Int,
    ): NotificationCompat.Action {
        val remoteInput =
            RemoteInput
                .Builder(NotificationActionContract.KEY_TEXT_REPLY)
                .setLabel("Reply")
                .build()
        val replyIntent =
            Intent(NotificationActionContract.ACTION_REPLY).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SUB_ID, subId)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val mutabilityFlag =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else {
                0
            }
        val replyPendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCodeForAction(notificationId, ACTION_SALT_REPLY),
                replyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or mutabilityFlag,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_send,
                "Reply",
                replyPendingIntent,
            ).addRemoteInput(remoteInput)
            .setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_REPLY)
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildMarkAsReadAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
    ): NotificationCompat.Action {
        val markReadIntent =
            Intent(NotificationActionContract.ACTION_MARK_AS_READ).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val markReadPendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCodeForAction(notificationId, ACTION_SALT_MARK_READ),
                markReadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_view,
                "Mark as read",
                markReadPendingIntent,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildCopyOtpAction(
        notificationId: Int,
        otpCode: String,
        sender: String,
        threadId: Long?,
    ): NotificationCompat.Action {
        val copyIntent =
            Intent(NotificationActionContract.ACTION_COPY_OTP).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_OTP_CODE, otpCode)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val copyPendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCodeForAction(notificationId, ACTION_SALT_COPY_OTP),
                copyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_save,
                "Copy OTP",
                copyPendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    private fun buildCopyAndDeleteOtpAction(
        notificationId: Int,
        otpCode: String,
        sender: String,
        threadId: Long?,
        messageUri: Uri?,
    ): NotificationCompat.Action {
        val copyAndDeleteIntent =
            Intent(NotificationActionContract.ACTION_COPY_AND_DELETE_OTP).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_OTP_CODE, otpCode)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                messageUri?.toString()?.let { uriString ->
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, uriString)
                }
            }
        val copyAndDeletePendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCodeForAction(notificationId, ACTION_SALT_COPY_AND_DELETE_OTP),
                copyAndDeleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_delete,
                "Copy & Delete",
                copyAndDeletePendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    private fun buildBlockSenderAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
    ): NotificationCompat.Action {
        val blockIntent =
            Intent(NotificationActionContract.ACTION_BLOCK_SENDER).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val blockPendingIntent =
            PendingIntent.getBroadcast(
                context,
                requestCodeForAction(notificationId, ACTION_SALT_BLOCK_SENDER),
                blockIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                "Block sender",
                blockPendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    private fun pruneInactiveThreadStates() {
        if (threadStates.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val activeIds =
            runCatching {
                manager.activeNotifications.mapTo(HashSet()) { it.id }
            }.getOrNull() ?: return
        threadStates.keys.retainAll(activeIds)
    }

    @Suppress("LongParameterList")
    private fun recordThreadMessage(
        notificationId: Int,
        channelId: String,
        sender: String,
        senderDisplayName: String? = null,
        threadId: Long?,
        subId: Int,
        entry: ThreadMessageEntry,
    ): List<ThreadMessageEntry> {
        pruneInactiveThreadStates()
        val state =
            threadStates.compute(notificationId) { _, existing ->
                val updatedMessages =
                    (existing?.messages.orEmpty() + entry)
                        .takeLast(MAX_THREAD_HISTORY_MESSAGES)
                existing?.copy(
                    channelId = channelId,
                    sender = sender.ifBlank { existing.sender },
                    senderDisplayName = senderDisplayName?.takeIf { it.isNotBlank() } ?: existing.senderDisplayName,
                    threadId = threadId?.takeIf { it > 0L } ?: existing.threadId,
                    subId = if (subId >= 0) subId else existing.subId,
                    messages = updatedMessages,
                ) ?: ThreadNotificationState(
                    channelId = channelId,
                    sender = sender,
                    senderDisplayName = senderDisplayName?.takeIf { it.isNotBlank() },
                    threadId = threadId?.takeIf { it > 0L },
                    subId = subId,
                    messages = updatedMessages,
                )
            }
        return state?.messages ?: listOf(entry)
    }

    private fun buildRedactedPublicNotification(
        channelId: String,
        redactedText: String,
    ): Notification =
        NotificationCompat
            .Builder(context, channelId)
            .setSmallIcon(android.R.drawable.sym_action_chat)
            .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
            .setContentText(redactedText)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()

    private fun buildLaunchPendingIntent(
        requestCode: Int,
        sender: String? = null,
        threadId: Long? = null,
    ): PendingIntent? {
        val launchIntent =
            context.packageManager
                .getLaunchIntentForPackage(context.packageName)
                ?.apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP
                    if (!sender.isNullOrBlank()) {
                        putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                        putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, sender)
                        putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, threadId ?: -1L)
                    }
                } ?: return null
        return PendingIntent.getActivity(
            context,
            requestCode,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun isIncomingNotificationPermitted(
        threadId: Long?,
        sender: String?,
        messageUri: Uri?,
        messageBody: String? = null,
    ): Boolean {
        val filter = privacyFilterProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return false
        return runCatching {
            runBlocking(Dispatchers.IO) {
                filter.shouldPostIncomingNotification(
                    threadId = threadId,
                    senderAddress = sender,
                    providerMessageUri = messageUri?.toString(),
                    messageBody = messageBody,
                )
            }
        }.getOrDefault(false)
    }

    private fun canPostNotifications(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }

    private fun postSafely(
        id: Int,
        notification: Notification,
    ) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        try {
            manager.notify(id, notification)
        } catch (_: SecurityException) {
            // Permission revoked concurrently; message is already safely persisted in TelephonyProvider.
        }
    }

    internal fun threadNotificationId(
        threadId: Long?,
        sender: String?,
    ): Int {
        val key =
            when {
                threadId != null && threadId > 0L -> "thread:$threadId"
                !sender.isNullOrBlank() -> "sender:${sender.trim().lowercase(Locale.ROOT)}"
                else -> "fallback:${System.nanoTime()}"
            }
        return (key.hashCode() and THREAD_ID_HASH_MASK) + THREAD_ID_OFFSET
    }

    private fun requestCodeForAction(
        notificationId: Int,
        salt: Int,
    ): Int = ((notificationId * 31) + salt) and 0x7FFFFFFF

    private fun notificationIdFor(
        uri: Uri?,
        prefix: String,
    ): Int {
        val key = "$prefix:${uri?.toString() ?: System.nanoTime()}"
        return (key.hashCode() and THREAD_ID_HASH_MASK) + THREAD_ID_OFFSET
    }

    private fun channelDisplayName(channelId: String): String =
        when (channelId) {
            "messages_personal" -> "Personal Messages"
            "messages_transactions" -> "Transactions & Service Alerts"
            "messages_otp" -> "One-Time Passwords (OTP)"
            "messages_promotions" -> "Promotions"
            "reminders" -> "Smart Reminders"
            "bills" -> "Bill Reminders"
            "scheduled_messages" -> "Scheduled Messages"
            "failed_messages" -> "Failed Messages"
            "backup_status" -> "Backup Status"
            else -> channelId
        }

    companion object {
        private const val MAX_THREAD_HISTORY_MESSAGES = 20
        private const val THREAD_ID_HASH_MASK = 0x3FFFFFFF
        private const val THREAD_ID_OFFSET = 1000
        private const val ACTION_SALT_REPLY = 1
        private const val ACTION_SALT_MARK_READ = 2
        private const val ACTION_SALT_COPY_OTP = 3
        private const val ACTION_SALT_COPY_AND_DELETE_OTP = 4
        private const val ACTION_SALT_BLOCK_SENDER = 5
        private val MESSAGE_NOTIFICATION_CHANNEL_IDS =
            setOf(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                NotificationChannelRouter.CHANNEL_OTP,
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                NotificationChannelRouter.CHANNEL_FAILED,
                ScheduleNotificationHelper.CHANNEL_REMINDERS,
                ScheduleNotificationHelper.CHANNEL_BILLS,
                ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES,
            )
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationsModule {
    @Binds
    @Singleton
    abstract fun bindSmsNotificationDispatcher(impl: AndroidSmsNotificationDispatcher): SmsNotificationDispatcher
}
