package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.UserManager
import android.service.notification.StatusBarNotification
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.core.app.NotificationCompat
import androidx.core.app.PendingIntentCompat
import androidx.core.app.Person
import androidx.core.app.RemoteInput
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.intelligence.rules.DeterministicSmartReplyEngine
import com.mysmsapp.privatesms.intelligence.rules.SmartReplyContext
import com.mysmsapp.privatesms.intelligence.rules.SmartReplyGenerator
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.lang.ref.WeakReference
import java.time.ZoneId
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
@Suppress("TooManyFunctions")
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
        category: SmsCategory? = null,
    ) = notifyIncomingSms(
        messageUri = messageUri,
        sender = sender,
        body = body,
        subId = subId,
        threadId = threadId,
    )

    @Suppress("LongParameterList")
    fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String?,
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata,
    ) = notifyIncomingSms(
        messageUri = messageUri,
        sender = sender,
        body = body,
        subId = subId,
        threadId = threadId,
        senderDisplayName = senderDisplayName,
        category = category,
    )

    @Suppress("LongParameterList")
    fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String?,
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        smartRepliesEnabled: Boolean,
        isScamFlagged: Boolean = false,
    ) = notifyIncomingSms(
        messageUri = messageUri,
        sender = sender,
        body = body,
        subId = subId,
        threadId = threadId,
        senderDisplayName = senderDisplayName,
        category = category,
        otpMetadata = otpMetadata,
    )

    @Suppress("LongParameterList")
    fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String? = null,
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        smartRepliesEnabled: Boolean = true,
        isScamFlagged: Boolean = false,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        if (routingOptions.isMutedSender) return
        val effectiveScamFlag = isScamFlagged || routingOptions.phishingBanner != null
        notifyIncomingSms(
            messageUri = messageUri,
            sender = sender,
            body = body,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = routingOptions.categoryOverride ?: category,
            otpMetadata = otpMetadata,
            smartRepliesEnabled = smartRepliesEnabled && !effectiveScamFlag,
            isScamFlagged = effectiveScamFlag,
        )
    }

    @Suppress("LongParameterList")
    suspend fun notifyIncomingSmsSuspend(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String? = null,
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        smartRepliesEnabled: Boolean = true,
        isScamFlagged: Boolean = false,
        routingOptions: IncomingNotificationRoutingOptions = IncomingNotificationRoutingOptions(),
    ) = notifyIncomingSms(
        messageUri = messageUri,
        sender = sender,
        body = body,
        subId = subId,
        threadId = threadId,
        senderDisplayName = senderDisplayName,
        category = category,
        otpMetadata = otpMetadata,
        smartRepliesEnabled = smartRepliesEnabled,
        isScamFlagged = isScamFlagged,
        routingOptions = routingOptions,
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
        category: SmsCategory? = null,
    ) = notifyIncomingMms(
        mmsUri = mmsUri,
        sender = sender,
        subject = subject,
        retryableDownloadPending = retryableDownloadPending,
        subId = subId,
        threadId = threadId,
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
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata,
    ) = notifyIncomingMms(
        mmsUri = mmsUri,
        sender = sender,
        subject = subject,
        retryableDownloadPending = retryableDownloadPending,
        subId = subId,
        threadId = threadId,
        senderDisplayName = senderDisplayName,
        category = category,
    )

    @Suppress("LongParameterList")
    fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String? = null,
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        isScamFlagged: Boolean = false,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        if (routingOptions.isMutedSender) return
        notifyIncomingMms(
            mmsUri = mmsUri,
            sender = sender,
            subject = subject,
            retryableDownloadPending = retryableDownloadPending,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = routingOptions.categoryOverride ?: category,
            otpMetadata = otpMetadata,
        )
    }

    @Suppress("LongParameterList")
    suspend fun notifyIncomingMmsSuspend(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int = -1,
        threadId: Long? = null,
        senderDisplayName: String? = null,
        category: SmsCategory? = null,
        otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        isScamFlagged: Boolean = false,
        routingOptions: IncomingNotificationRoutingOptions = IncomingNotificationRoutingOptions(),
        mediaAttachment: NotificationMediaAttachment? = null,
        mediaAttachmentProvider: (suspend () -> NotificationMediaAttachment?)? = null,
    ) = notifyIncomingMms(
        mmsUri = mmsUri,
        sender = sender,
        subject = subject,
        retryableDownloadPending = retryableDownloadPending,
        subId = subId,
        threadId = threadId,
        senderDisplayName = senderDisplayName,
        category = category,
        otpMetadata = otpMetadata,
        isScamFlagged = isScamFlagged,
        routingOptions = routingOptions,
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

    suspend fun notifyFailedMessageSuspend(
        messageUri: Uri?,
        recipient: String,
    ) = notifyFailedMessage(messageUri, recipient)

    suspend fun notifyFailedMessageSuspend(
        messageUri: Uri?,
        recipient: String,
        threadId: Long?,
        recipientDisplayName: String? = null,
    ) = notifyFailedMessage(
        messageUri = messageUri,
        recipient = recipient,
        threadId = threadId,
        recipientDisplayName = recipientDisplayName,
    )

    @Suppress("LongParameterList")
    fun appendInlineReply(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long? = null,
        subId: Int = -1,
        senderDisplayName: String? = null,
    ) = Unit

    @Suppress("LongParameterList")
    suspend fun appendInlineReplySuspend(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long? = null,
        subId: Int = -1,
        senderDisplayName: String? = null,
    ) = appendInlineReply(
        notificationId = notificationId,
        sender = sender,
        replyText = replyText,
        threadId = threadId,
        subId = subId,
        senderDisplayName = senderDisplayName,
    )

    @Suppress("LongParameterList")
    fun notifyInlineReplyFailed(
        notificationId: Int,
        sender: String,
        threadId: Long? = null,
        senderDisplayName: String? = null,
        failureReason: String? = null,
        failedMessageUri: Uri? = null,
    ) = Unit

    @Suppress("LongParameterList")
    suspend fun notifyInlineReplyFailedSuspend(
        notificationId: Int,
        sender: String,
        threadId: Long? = null,
        senderDisplayName: String? = null,
        failureReason: String? = null,
        failedMessageUri: Uri? = null,
    ) = notifyInlineReplyFailed(
        notificationId = notificationId,
        sender = sender,
        threadId = threadId,
        senderDisplayName = senderDisplayName,
        failureReason = failureReason,
        failedMessageUri = failedMessageUri,
    )

    fun cancelThreadNotification(notificationId: Int) = Unit

    fun cancelConversationNotification(
        threadId: Long? = null,
        sender: String? = null,
    ) = Unit

    fun cancelConversationNotifications(conversations: Collection<Pair<Long?, String?>>) {
        for ((threadId, sender) in conversations) {
            cancelConversationNotification(threadId = threadId, sender = sender)
        }
    }

    fun cancelAllActiveNotifications() = Unit

    fun activeStagedThumbnailUris(): Set<Uri> = emptySet()

    fun cancelActiveBudgetAlertNotifications() = Unit

    fun cancelActiveBillReminderNotifications() = Unit

    @Suppress("LongParameterList")
    suspend fun notifyDiscreetVaultMessageSuspend(
        threadId: Long? = null,
        sender: String? = null,
        messageUri: Uri? = null,
        messageBody: String? = null,
        routingOptions: IncomingNotificationRoutingOptions = IncomingNotificationRoutingOptions(),
    ): Boolean = false

    fun clearDiscreetVaultNotification() = Unit

    @Suppress("LongParameterList")
    suspend fun handleRepeatingUnreadAlertSuspend(
        notificationId: Int,
        threadId: Long? = null,
        attemptIndex: Int,
        maxRepeats: Int,
        intervalMinutes: Int,
    ): Boolean = false
}

/**
 * Shared fail-closed Whole-App Lock state check for notifications and quick actions.
 * Returns `true` whenever auth state has not yet hydrated, Whole-App Lock is enabled, or
 * persisted lock state failed to read, and the current session is not unlocked.
 */
fun VaultAuthSessionManager.isWholeAppLocked(): Boolean =
    (!isAuthStateHydrated.value || isAppLockEnabled.value || hasPinStorageReadError.value) && !isAppUnlocked.value

/**
 * Shared fail-closed Finance Lock state check for notifications and background session cleanup.
 * Returns `true` whenever auth state has not yet hydrated, Finance Lock is enabled, or
 * persisted lock state failed to read, and the current session is not unlocked.
 */
fun FinanceAuthSessionManager.isFinanceLocked(): Boolean =
    (!isAuthStateHydrated.value || isFinanceLockEnabled.value || hasPinStorageReadError.value) && !isFinanceUnlocked.value

object NotificationChannelRouter {
    const val CHANNEL_PERSONAL = "messages_personal"
    const val CHANNEL_TRANSACTIONS = "messages_transactions"
    const val CHANNEL_OTP = "messages_otp"
    const val CHANNEL_PROMOTIONS = "messages_promotions"
    const val CHANNEL_FAILED = "failed_messages"
    const val CHANNEL_BUDGET_ALERTS = "budget_alerts"
    const val CHANNEL_VAULT_DISCREET = "vault_updates"
    const val CHANNEL_SIM_SLOT_PREFIX = "messages_sim_slot_"
    const val MAX_PER_SIM_SLOTS = 4

    fun simSlotChannelId(slotNumber: Int): String? =
        if (slotNumber in 1..MAX_PER_SIM_SLOTS) {
            "$CHANNEL_SIM_SLOT_PREFIX$slotNumber"
        } else {
            null
        }

    fun isSimSlotChannelId(channelId: String): Boolean =
        channelId.startsWith(CHANNEL_SIM_SLOT_PREFIX) &&
            channelId.removePrefix(CHANNEL_SIM_SLOT_PREFIX).toIntOrNull()?.let { it in 1..MAX_PER_SIM_SLOTS } == true

    fun isEligibleForPerSimChannelRouting(baseChannelId: String): Boolean =
        baseChannelId == CHANNEL_PERSONAL || baseChannelId == CHANNEL_TRANSACTIONS

    fun isOtpMessage(body: String): Boolean = OtpCodeExtractor.isOtpMessage(body)

    fun extractOtpCode(body: String): String? = OtpCodeExtractor.extractOtpCode(body)

    fun selectIncomingChannelId(
        sender: String?,
        body: String?,
        category: SmsCategory? = null,
        categoryOverride: SmsCategory? = null,
        isMutedSender: Boolean = false,
    ): String {
        if (isMutedSender) {
            return CHANNEL_PROMOTIONS
        }
        val text = body.orEmpty()
        if (isOtpMessage(text)) {
            return CHANNEL_OTP
        }
        val effectiveCategory = categoryOverride ?: category
        if (effectiveCategory != null) {
            return when (effectiveCategory) {
                SmsCategory.PROMOTIONS,
                SmsCategory.SPAM,
                -> CHANNEL_PROMOTIONS
                SmsCategory.TRANSACTIONS -> CHANNEL_TRANSACTIONS
                SmsCategory.PERSONAL,
                SmsCategory.CUSTOM_FOLDER,
                SmsCategory.GENERAL,
                -> CHANNEL_PERSONAL
            }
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

/**
 * Ephemeral, privacy-gated media attachment preview (such as a bounded, EXIF-stripped MMS image
 * thumbnail vended via `FileProvider`) attached to a `MessagingStyle.Message` via `setData`.
 */
data class NotificationMediaAttachment(
    val mimeType: String,
    val contentUri: Uri,
)

/**
 * Optional routing and safety metadata passed to [SmsNotificationDispatcher] for incoming
 * SMS/MMS notifications.
 */
data class IncomingNotificationRoutingOptions(
    val categoryOverride: SmsCategory? = null,
    val isMutedSender: Boolean = false,
    val phishingBanner: PhishingBanner? = null,
    val privacyFilterPreVerified: Boolean = false,
    val isGroupThread: Boolean = false,
)

@Singleton
@Suppress("LongParameterList")
class AndroidSmsNotificationDispatcher private constructor(
    private val context: Context,
    private val privacyFilterProvider: (() -> MessageNotificationPrivacyFilter?)?,
    private val vaultAuthSessionManagerProvider: (() -> VaultAuthSessionManager?)?,
    private val smartReplyGenerator: SmartReplyGenerator = DeterministicSmartReplyEngine(),
    private val smartRepliesEnabledDefault: Boolean = true,
    private val routingStoresProvider: (() -> NotificationRoutingStores?)? = null,
    private val previewPreferencesStoreProvider: (() -> NotificationPreviewPreferencesStore?)? = null,
    private val clockMillis: () -> Long = System::currentTimeMillis,
    private val discreetVaultPreferencesStoreProvider: (() -> DiscreetVaultNotificationPreferencesStore?)? = null,
    private val repeatAlertSchedulerProvider: (() -> RepeatingUnreadAlertScheduler?)? = null,
    private val unreadThreadChecker: (suspend (Long?, String?) -> Boolean?)? = null,
    private val simSlotResolver: ((Int) -> SimSlotChannelDescriptor?)? = null,
    private val quietHoursPreferencesStoreProvider: (() -> QuietHoursPreferencesStore?)? = null,
    private val zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
    private val promoOptOutStoreProvider: (() -> PromoOptOutStore?)? = null,
) : SmsNotificationDispatcher {
    private data class ThreadMessageEntry(
        val text: String,
        val timestampMs: Long,
        val senderName: String?,
        val mediaAttachment: NotificationMediaAttachment? = null,
    )

    private data class ThreadNotificationState(
        val channelId: String,
        val baseChannelId: String = channelId,
        val sender: String,
        val senderDisplayName: String? = null,
        val threadId: Long?,
        val subId: Int,
        val messages: List<ThreadMessageEntry> = emptyList(),
        val isScamOrPhishing: Boolean = false,
        val isGroupThread: Boolean = false,
        val isMms: Boolean = false,
        val silentOverride: Boolean = false,
    )

    private data class RedactedRepeatContext(
        val channelId: String,
        val baseChannelId: String,
        val threadId: Long?,
        val sender: String,
        val senderDisplayName: String? = null,
        val isMms: Boolean,
        val silentOverride: Boolean,
    )

    private data class IncomingNotificationDispatchRequest(
        val isMms: Boolean,
        val messageUri: Uri?,
        val rawSender: String?,
        val normalizedSender: String,
        val bodyOrSubject: String?,
        val subId: Int,
        val threadId: Long?,
        val senderDisplayName: String?,
        val category: SmsCategory?,
        val otpMetadata: OtpNotificationMetadata,
        val isScamFlagged: Boolean,
        val routingOptions: IncomingNotificationRoutingOptions,
        val redactedText: String,
        val fallbackDisplayTitle: String,
        val previewText: String,
        val otpExtractionInput: String?,
        val smartRepliesEnabled: Boolean,
        val mediaAttachment: NotificationMediaAttachment? = null,
        val mediaAttachmentProvider: (suspend () -> NotificationMediaAttachment?)? = null,
    )

    private data class ResolvedIncomingDispatchContext(
        val stores: NotificationRoutingStores?,
        val effectiveCategory: SmsCategory?,
        val scamOrPhishing: Boolean,
        val baseChannelId: String,
        val channelId: String,
        val silentOverride: Boolean,
        val notificationId: Int,
        val previewPrivacyMode: NotificationPreviewPrivacyMode,
        val repeatEligible: Boolean,
    )

    private data class ResolvedIncomingDisplayPayload(
        val cleanDisplayName: String?,
        val displayTitle: String,
        val displayText: String,
        val otpCode: String?,
        val isPersonalReplyEligible: Boolean,
        val smartReplyChoices: List<String>,
        val suppressReplyAction: Boolean,
        val allowBubble: Boolean,
    )

    private data class SenderOnlySummaryState(
        val channelId: String,
        val threadId: Long?,
        val sender: String,
        val displayTitle: String,
        val messageCount: Int,
        val latestTimestampMs: Long,
    )

    private val threadStates = ConcurrentHashMap<Int, ThreadNotificationState>()
    private val senderOnlySummaryStates = ConcurrentHashMap<Int, SenderOnlySummaryState>()
    private val redactedRepeatContexts = ConcurrentHashMap<Int, RedactedRepeatContext>()

    @Volatile
    private var lastGroupSummaryPrivacyMode: NotificationPreviewPrivacyMode =
        NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT

    @Volatile
    private var lastGroupSummaryChannelId: String = NotificationChannelRouter.CHANNEL_PERSONAL
    private val defaultRepeatAlertScheduler: RepeatingUnreadAlertScheduler by lazy {
        WorkManagerRepeatingUnreadAlertScheduler(context)
    }
    private val erasureListener: () -> Unit

    init {
        val weakSelf = WeakReference(this)
        lateinit var listener: () -> Unit
        listener = {
            val dispatcher = weakSelf.get()
            if (dispatcher == null) {
                DatabaseDataErasureNotifier.unregisterListener(listener)
            } else {
                runCatching { dispatcher.cancelAllActiveNotifications() }
                wipeNotificationState(dispatcher.context)
            }
        }
        erasureListener = listener
        DatabaseDataErasureNotifier.registerListener(listener)
    }

    internal fun unregisterDataErasureListener() {
        DatabaseDataErasureNotifier.unregisterListener(erasureListener)
    }

    @Inject
    @Suppress("LongParameterList")
    constructor(
        @ApplicationContext context: Context,
        privacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
        routingStores: Lazy<NotificationRoutingStores>,
        previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
        discreetVaultPreferencesStore: Lazy<DiscreetVaultNotificationPreferencesStore>,
        repeatAlertScheduler: Lazy<RepeatingUnreadAlertScheduler>,
        quietHoursPreferencesStore: Lazy<QuietHoursPreferencesStore>,
        promoOptOutStore: Lazy<PromoOptOutStore>,
    ) : this(
        context = context,
        privacyFilterProvider = { privacyFilter.get() },
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
        routingStoresProvider = { routingStores.get() },
        previewPreferencesStoreProvider = { previewPreferencesStore.get() },
        discreetVaultPreferencesStoreProvider = { discreetVaultPreferencesStore.get() },
        repeatAlertSchedulerProvider = { repeatAlertScheduler.get() },
        quietHoursPreferencesStoreProvider = { quietHoursPreferencesStore.get() },
        promoOptOutStoreProvider = { promoOptOutStore.get() },
    )

    constructor(
        context: Context,
        privacyFilter: Lazy<MessageNotificationPrivacyFilter>,
        vaultAuthSessionManager: Lazy<VaultAuthSessionManager>,
        routingStores: Lazy<NotificationRoutingStores>,
        previewPreferencesStore: Lazy<NotificationPreviewPreferencesStore>,
    ) : this(
        context = context,
        privacyFilterProvider = { privacyFilter.get() },
        vaultAuthSessionManagerProvider = { vaultAuthSessionManager.get() },
        routingStoresProvider = { routingStores.get() },
        previewPreferencesStoreProvider = { previewPreferencesStore.get() },
    )

    constructor(
        context: Context,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
    ) : this(
        context = context,
        privacyFilterProvider = null,
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
    )

    @Suppress("LongParameterList")
    constructor(
        context: Context,
        privacyFilter: MessageNotificationPrivacyFilter,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        smartReplyGenerator: SmartReplyGenerator = DeterministicSmartReplyEngine(),
        smartRepliesEnabled: Boolean = true,
        routingStores: NotificationRoutingStores = NotificationRoutingStores(),
        previewPreferencesStore: NotificationPreviewPreferencesStore? = null,
        clockMillis: () -> Long = System::currentTimeMillis,
        discreetVaultPreferencesStore: DiscreetVaultNotificationPreferencesStore? = null,
        repeatAlertScheduler: RepeatingUnreadAlertScheduler? = null,
        unreadThreadChecker: (suspend (Long?, String?) -> Boolean?)? = null,
        simSlotResolver: ((Int) -> SimSlotChannelDescriptor?)? = null,
        quietHoursPreferencesStore: QuietHoursPreferencesStore? = null,
        zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
        promoOptOutStore: PromoOptOutStore? = null,
    ) : this(
        context = context,
        privacyFilterProvider = { privacyFilter },
        vaultAuthSessionManagerProvider = vaultAuthSessionManager?.let { manager -> { manager } },
        smartReplyGenerator = smartReplyGenerator,
        smartRepliesEnabledDefault = smartRepliesEnabled,
        routingStoresProvider = { routingStores },
        previewPreferencesStoreProvider = previewPreferencesStore?.let { store -> { store } },
        clockMillis = clockMillis,
        discreetVaultPreferencesStoreProvider = discreetVaultPreferencesStore?.let { store -> { store } },
        repeatAlertSchedulerProvider = repeatAlertScheduler?.let { scheduler -> { scheduler } },
        unreadThreadChecker = unreadThreadChecker,
        simSlotResolver = simSlotResolver,
        quietHoursPreferencesStoreProvider = quietHoursPreferencesStore?.let { store -> { store } },
        zoneIdProvider = zoneIdProvider,
        promoOptOutStoreProvider = promoOptOutStore?.let { store -> { store } },
    )

    private suspend fun evaluateQuietHoursDecisionSuspend(
        stores: NotificationRoutingStores?,
        baseChannelId: String,
        conversationPreference: ConversationNotificationPreferenceEntity?,
        resolvedAlertLevel: ConversationAlertLevel,
    ): QuietHoursDecision {
        val store = quietHoursPreferencesStoreProvider?.invoke()
        val config =
            QuietHoursPreferencesResolver.resolveSuspend(
                preferencesStore = store,
                stores = stores,
            )
        val isOtp = baseChannelId == NotificationChannelRouter.CHANNEL_OTP
        val isVipConversation =
            conversationPreference?.bypassDnd == true ||
                resolvedAlertLevel == ConversationAlertLevel.HIGH_PRIORITY
        return config.evaluateNotification(
            epochMillis = clockMillis(),
            zoneId = zoneIdProvider(),
            isOtp = isOtp,
            isVipConversation = isVipConversation,
        )
    }

    override fun ensureChannelsRegistered() {
        NotificationChannelSupport.ensureChannelsRegistered(context)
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
            category = null,
        )
    }

    @Suppress("LongParameterList")
    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
    ) {
        notifyIncomingSms(
            messageUri = messageUri,
            sender = sender,
            body = body,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = category,
            otpMetadata = OtpNotificationMetadata(),
        )
    }

    @Suppress("LongParameterList")
    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
    ) {
        notifyIncomingSms(
            messageUri = messageUri,
            sender = sender,
            body = body,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = category,
            otpMetadata = otpMetadata,
            smartRepliesEnabled = smartRepliesEnabledDefault,
            isScamFlagged = false,
        )
    }

    @Suppress("LongParameterList")
    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
        smartRepliesEnabled: Boolean,
        isScamFlagged: Boolean,
    ) {
        notifyIncomingSms(
            messageUri = messageUri,
            sender = sender,
            body = body,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = category,
            otpMetadata = otpMetadata,
            smartRepliesEnabled = smartRepliesEnabled,
            isScamFlagged = isScamFlagged,
            routingOptions = IncomingNotificationRoutingOptions(),
        )
    }

    @Suppress("LongMethod", "LongParameterList")
    override fun notifyIncomingSms(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
        smartRepliesEnabled: Boolean,
        isScamFlagged: Boolean,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        runBlocking(Dispatchers.IO) {
            notifyIncomingSmsSuspend(
                messageUri = messageUri,
                sender = sender,
                body = body,
                subId = subId,
                threadId = threadId,
                senderDisplayName = senderDisplayName,
                category = category,
                otpMetadata = otpMetadata,
                smartRepliesEnabled = smartRepliesEnabled,
                isScamFlagged = isScamFlagged,
                routingOptions = routingOptions,
            )
        }
    }

    @Suppress("LongParameterList")
    override suspend fun notifyIncomingSmsSuspend(
        messageUri: Uri?,
        sender: String,
        body: String,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
        smartRepliesEnabled: Boolean,
        isScamFlagged: Boolean,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        val redactedNewMessage = context.getString(R.string.notification_redacted_new_message)
        dispatchIncomingNotificationSuspend(
            IncomingNotificationDispatchRequest(
                isMms = false,
                messageUri = messageUri,
                rawSender = sender,
                normalizedSender = sender.trim(),
                bodyOrSubject = body,
                subId = subId,
                threadId = threadId,
                senderDisplayName = senderDisplayName,
                category = category,
                otpMetadata = otpMetadata,
                isScamFlagged = isScamFlagged,
                routingOptions = routingOptions,
                redactedText = redactedNewMessage,
                fallbackDisplayTitle = redactedNewMessage,
                previewText = body,
                otpExtractionInput = body,
                smartRepliesEnabled = smartRepliesEnabled,
            ),
        )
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
            category = null,
        )
    }

    @Suppress("LongParameterList")
    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
    ) {
        notifyIncomingMms(
            mmsUri = mmsUri,
            sender = sender,
            subject = subject,
            retryableDownloadPending = retryableDownloadPending,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = category,
            otpMetadata = OtpNotificationMetadata(),
        )
    }

    @Suppress("LongParameterList")
    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
    ) {
        notifyIncomingMms(
            mmsUri = mmsUri,
            sender = sender,
            subject = subject,
            retryableDownloadPending = retryableDownloadPending,
            subId = subId,
            threadId = threadId,
            senderDisplayName = senderDisplayName,
            category = category,
            otpMetadata = otpMetadata,
            isScamFlagged = false,
            routingOptions = IncomingNotificationRoutingOptions(),
        )
    }

    @Suppress("LongMethod", "LongParameterList")
    override fun notifyIncomingMms(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
        isScamFlagged: Boolean,
        routingOptions: IncomingNotificationRoutingOptions,
    ) {
        runBlocking(Dispatchers.IO) {
            notifyIncomingMmsSuspend(
                mmsUri = mmsUri,
                sender = sender,
                subject = subject,
                retryableDownloadPending = retryableDownloadPending,
                subId = subId,
                threadId = threadId,
                senderDisplayName = senderDisplayName,
                category = category,
                otpMetadata = otpMetadata,
                isScamFlagged = isScamFlagged,
                routingOptions = routingOptions,
            )
        }
    }

    @Suppress("LongParameterList")
    override suspend fun notifyIncomingMmsSuspend(
        mmsUri: Uri?,
        sender: String?,
        subject: String?,
        retryableDownloadPending: Boolean,
        subId: Int,
        threadId: Long?,
        senderDisplayName: String?,
        category: SmsCategory?,
        otpMetadata: OtpNotificationMetadata,
        isScamFlagged: Boolean,
        routingOptions: IncomingNotificationRoutingOptions,
        mediaAttachment: NotificationMediaAttachment?,
        mediaAttachmentProvider: (suspend () -> NotificationMediaAttachment?)?,
    ) {
        val redactedNewMms = context.getString(R.string.notification_redacted_new_mms)
        val preview =
            when {
                retryableDownloadPending -> context.getString(R.string.notification_mms_download_pending)
                !subject.isNullOrBlank() -> context.getString(R.string.notification_mms_subject_format, subject)
                else -> redactedNewMms
            }
        dispatchIncomingNotificationSuspend(
            IncomingNotificationDispatchRequest(
                isMms = true,
                messageUri = mmsUri,
                rawSender = sender,
                normalizedSender = sender.orEmpty().trim(),
                bodyOrSubject = subject,
                subId = subId,
                threadId = threadId,
                senderDisplayName = senderDisplayName,
                category = category,
                otpMetadata = otpMetadata,
                isScamFlagged = isScamFlagged,
                routingOptions = routingOptions,
                redactedText = redactedNewMms,
                fallbackDisplayTitle = context.getString(R.string.notification_default_mms_title),
                previewText = preview,
                otpExtractionInput = subject,
                smartRepliesEnabled = false,
                mediaAttachment = mediaAttachment,
                mediaAttachmentProvider = mediaAttachmentProvider,
            ),
        )
    }

    private suspend fun dispatchIncomingNotificationSuspend(request: IncomingNotificationDispatchRequest) {
        val dispatchContext = resolveIncomingDispatchContextSuspend(request) ?: return
        if (dispatchContext.previewPrivacyMode.hidesSenderIdentity) {
            dispatchRedactedIncomingNotificationSuspend(
                request = request,
                dispatchContext = dispatchContext,
            )
            return
        }
        if (dispatchContext.previewPrivacyMode.hidesMessageContent) {
            dispatchSenderOnlyIncomingNotificationSuspend(
                request = request,
                dispatchContext = dispatchContext,
            )
            return
        }
        redactedRepeatContexts.remove(dispatchContext.notificationId)
        dispatchStandardIncomingNotificationSuspend(
            request = request,
            dispatchContext = dispatchContext,
        )
    }

    private suspend fun passesIncomingDispatchGatesSuspend(
        request: IncomingNotificationDispatchRequest,
        stores: NotificationRoutingStores?,
    ): Boolean {
        if (
            reconcileChatSnoozeBeforeDispatchSuspend(
                stores = stores,
                threadId = request.threadId,
                sender = request.normalizedSender,
            )
        ) {
            return false
        }
        if (
            !request.routingOptions.privacyFilterPreVerified &&
            !isIncomingNotificationPermittedSuspend(
                threadId = request.threadId,
                sender = request.rawSender,
                messageUri = request.messageUri,
                messageBody = request.bodyOrSubject,
            )
        ) {
            return false
        }
        ensureChannelsRegistered()
        return NotificationChannelSupport.canPostNotifications(context)
    }

    private suspend fun resolveSafetyAndRoutingSuspend(
        request: IncomingNotificationDispatchRequest,
        stores: NotificationRoutingStores?,
    ) = NotificationSafetyAndRoutingResolver.resolveSuspend(
        messageUri = request.messageUri,
        sender = request.normalizedSender,
        body = request.bodyOrSubject.orEmpty(),
        category = request.category,
        categoryOverride = request.routingOptions.categoryOverride,
        isScamFlagged = request.isScamFlagged,
        phishingBanner = request.routingOptions.phishingBanner,
        stores = stores,
    )

    private suspend fun resolveConversationPreferenceSuspend(
        request: IncomingNotificationDispatchRequest,
        stores: NotificationRoutingStores?,
    ): Pair<ConversationNotificationPreferenceEntity?, ConversationAlertLevel> {
        val preference =
            PerThreadNotificationChannelManager.resolveEffectivePreferenceForConversation(
                preferenceDao = stores?.conversationNotificationPreferenceDaoOrNull(),
                appMetadataDao = stores?.appMetadataDaoOrNull(),
                threadId = request.threadId,
                sender = request.normalizedSender,
            )
        val alertLevel =
            preference?.let { pref ->
                PerThreadNotificationChannelManager.resolveEffectiveAlertLevel(pref, clockMillis())
            } ?: ConversationAlertLevel.DEFAULT
        return preference to alertLevel
    }

    private suspend fun isPromoOptOutSuppressedSuspend(
        resolvedCategory: SmsCategory?,
        stores: NotificationRoutingStores?,
        rawSender: String?,
    ): Boolean {
        if (resolvedCategory != SmsCategory.PROMOTIONS || rawSender.isNullOrBlank()) return false
        val store = promoOptOutStoreProvider?.let { runCatching { it.invoke() }.getOrNull() }
        if (store != null) {
            return store.isOptedOut(rawSender)
        }
        return PromoOptOutStore.isSenderOptedOut(
            appMetadataDao = stores?.appMetadataDaoOrNull(),
            senderAddress = rawSender,
        )
    }

    private suspend fun resolveIncomingDispatchContextSuspend(
        request: IncomingNotificationDispatchRequest,
    ): ResolvedIncomingDispatchContext? {
        if (request.routingOptions.isMutedSender) return null
        val stores = resolveRoutingStores()
        if (!passesIncomingDispatchGatesSuspend(request = request, stores = stores)) return null
        val routing = resolveSafetyAndRoutingSuspend(request = request, stores = stores)
        if (isPromoOptOutSuppressedSuspend(routing.resolvedCategory, stores, request.rawSender)) return null
        val (conversationPreference, resolvedAlertLevel) =
            resolveConversationPreferenceSuspend(request = request, stores = stores)
        if (resolvedAlertLevel == ConversationAlertLevel.MUTED) return null
        val baseChannelId =
            NotificationChannelRouter.selectIncomingChannelId(
                sender = request.normalizedSender,
                body = request.bodyOrSubject,
                category = routing.resolvedCategory,
                categoryOverride = request.routingOptions.categoryOverride,
                isMutedSender = request.routingOptions.isMutedSender,
            )
        val quietHoursDecision =
            evaluateQuietHoursDecisionSuspend(
                stores = stores,
                baseChannelId = baseChannelId,
                conversationPreference = conversationPreference,
                resolvedAlertLevel = resolvedAlertLevel,
            )
        if (quietHoursDecision == QuietHoursDecision.SUPPRESS) return null
        val channelId =
            resolveTargetChannelId(
                baseChannelId = baseChannelId,
                conversationPreference = conversationPreference,
                threadId = request.threadId,
                sender = request.normalizedSender,
                subId = request.subId,
                perSimChannelsEnabled = resolvePerSimChannelsEnabledSuspend(stores),
            )
        val silentOverride =
            resolvedAlertLevel == ConversationAlertLevel.SILENT ||
                quietHoursDecision == QuietHoursDecision.DELIVER_SILENTLY
        val repeatEligible =
            quietHoursDecision != QuietHoursDecision.DELIVER_SILENTLY &&
                RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                    baseChannelId = baseChannelId,
                    resolvedAlertLevel = resolvedAlertLevel,
                    isMutedSender = request.routingOptions.isMutedSender,
                    isScamOrPhishing = routing.isScamOrPhishing,
                    effectiveCategory = routing.resolvedCategory,
                )
        return ResolvedIncomingDispatchContext(
            stores = stores,
            effectiveCategory = routing.resolvedCategory,
            scamOrPhishing = routing.isScamOrPhishing,
            baseChannelId = baseChannelId,
            channelId = channelId,
            silentOverride = silentOverride,
            notificationId = threadNotificationId(threadId = request.threadId, sender = request.normalizedSender),
            previewPrivacyMode = resolveEffectivePreviewPrivacyModeSuspend(),
            repeatEligible = repeatEligible,
        )
    }

    private suspend fun dispatchRedactedIncomingNotificationSuspend(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
    ) {
        val notificationId = dispatchContext.notificationId
        removeAndReleaseThreadState(notificationId)
        senderOnlySummaryStates.remove(notificationId)
        val notification =
            buildRedactedLockedNotification(
                notificationId = notificationId,
                channelId = dispatchContext.channelId,
                redactedText = request.redactedText,
                silentOverride = dispatchContext.silentOverride,
            )
        postSafely(notificationId, notification)
        postGroupSummaryNotification(
            channelId = dispatchContext.channelId,
            previewPrivacyMode = NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
        )
        if (dispatchContext.repeatEligible) {
            redactedRepeatContexts[notificationId] =
                RedactedRepeatContext(
                    channelId = dispatchContext.channelId,
                    baseChannelId = dispatchContext.baseChannelId,
                    threadId = request.threadId,
                    sender = request.normalizedSender,
                    senderDisplayName = request.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() },
                    isMms = request.isMms,
                    silentOverride = dispatchContext.silentOverride,
                )
        } else {
            redactedRepeatContexts.remove(notificationId)
        }
        scheduleOrCancelRepeatingUnreadAlertSuspend(
            notificationId = notificationId,
            threadId = request.threadId,
            sender = request.normalizedSender,
            isEligible = dispatchContext.repeatEligible,
            stores = dispatchContext.stores,
        )
    }

    private suspend fun dispatchSenderOnlyIncomingNotificationSuspend(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
    ) {
        val notificationId = dispatchContext.notificationId
        removeAndReleaseThreadState(notificationId)
        val cleanDisplayName = request.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        val displayTitle = cleanDisplayName ?: request.normalizedSender.ifBlank { request.fallbackDisplayTitle }
        val nowEpochMs = clockMillis()
        senderOnlySummaryStates.compute(notificationId) { _, existing ->
            SenderOnlySummaryState(
                channelId = dispatchContext.channelId,
                threadId = request.threadId ?: existing?.threadId,
                sender = request.normalizedSender.ifBlank { existing?.sender.orEmpty() },
                displayTitle = displayTitle,
                messageCount = (existing?.messageCount ?: 0) + 1,
                latestTimestampMs = nowEpochMs,
            )
        }
        val notification =
            buildSenderOnlyNotification(
                notificationId = notificationId,
                channelId = dispatchContext.channelId,
                sender = request.normalizedSender,
                displayTitle = displayTitle,
                redactedText = request.redactedText,
                threadId = request.threadId,
                silentOverride = dispatchContext.silentOverride,
            )
        postSafely(notificationId, notification)
        postGroupSummaryNotification(
            channelId = dispatchContext.channelId,
            previewPrivacyMode = dispatchContext.previewPrivacyMode,
        )
        if (dispatchContext.repeatEligible) {
            redactedRepeatContexts[notificationId] =
                RedactedRepeatContext(
                    channelId = dispatchContext.channelId,
                    baseChannelId = dispatchContext.baseChannelId,
                    threadId = request.threadId,
                    sender = request.normalizedSender,
                    senderDisplayName = cleanDisplayName,
                    isMms = request.isMms,
                    silentOverride = dispatchContext.silentOverride,
                )
        } else {
            redactedRepeatContexts.remove(notificationId)
        }
        scheduleOrCancelRepeatingUnreadAlertSuspend(
            notificationId = notificationId,
            threadId = request.threadId,
            sender = request.normalizedSender,
            isEligible = dispatchContext.repeatEligible,
            stores = dispatchContext.stores,
        )
    }

    private fun isPersonalReplyEligible(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
        otpCode: String?,
    ): Boolean {
        val isPersonalCategory =
            dispatchContext.effectiveCategory == null || dispatchContext.effectiveCategory == SmsCategory.PERSONAL
        return request.smartRepliesEnabled &&
            !request.routingOptions.isGroupThread &&
            !dispatchContext.scamOrPhishing &&
            otpCode == null &&
            dispatchContext.baseChannelId == NotificationChannelRouter.CHANNEL_PERSONAL &&
            isPersonalCategory
    }

    private fun resolveIncomingDisplayPayload(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
    ): ResolvedIncomingDisplayPayload {
        val cleanDisplayName = request.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
        val displayTitle = cleanDisplayName ?: request.normalizedSender.ifBlank { request.fallbackDisplayTitle }
        val otpCode = request.otpExtractionInput?.let(NotificationChannelRouter::extractOtpCode)
        val displayText = maskTextIfNeeded(request.previewText, otpCode, dispatchContext.previewPrivacyMode)
        val smartReplyChoices =
            if (request.smartRepliesEnabled && !request.routingOptions.isGroupThread) {
                resolveSmartReplyChoices(
                    channelId = dispatchContext.baseChannelId,
                    sender = request.normalizedSender,
                    body = request.bodyOrSubject.orEmpty(),
                    category = dispatchContext.effectiveCategory,
                    otpCode = otpCode,
                    smartRepliesEnabled = request.smartRepliesEnabled,
                    isScamFlagged = dispatchContext.scamOrPhishing,
                )
            } else {
                emptyList()
            }
        val personalReplyEligible = isPersonalReplyEligible(request, dispatchContext, otpCode)
        val isSpamOrScam = dispatchContext.scamOrPhishing || dispatchContext.effectiveCategory == SmsCategory.SPAM
        val hasBubbleTarget = request.normalizedSender.isNotBlank() || (request.threadId != null && request.threadId > 0L)
        return ResolvedIncomingDisplayPayload(
            cleanDisplayName = cleanDisplayName,
            displayTitle = displayTitle,
            displayText = displayText,
            otpCode = otpCode,
            isPersonalReplyEligible = personalReplyEligible,
            smartReplyChoices = smartReplyChoices,
            suppressReplyAction = request.routingOptions.isGroupThread || isSpamOrScam,
            allowBubble = otpCode == null && !isSpamOrScam && hasBubbleTarget,
        )
    }

    private fun recordIncomingThreadMessage(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
        display: ResolvedIncomingDisplayPayload,
        nowEpochMs: Long,
        mediaAttachment: NotificationMediaAttachment?,
    ): List<ThreadMessageEntry> =
        recordThreadMessage(
            notificationId = dispatchContext.notificationId,
            channelId = dispatchContext.channelId,
            baseChannelId = dispatchContext.baseChannelId,
            sender = request.normalizedSender,
            senderDisplayName = display.cleanDisplayName,
            threadId = request.threadId,
            subId = request.subId,
            entry =
                ThreadMessageEntry(
                    text = display.displayText,
                    timestampMs = nowEpochMs,
                    senderName = display.displayTitle,
                    mediaAttachment = mediaAttachment,
                ),
            isScamOrPhishing = dispatchContext.scamOrPhishing || dispatchContext.effectiveCategory == SmsCategory.SPAM,
            isGroupThread = request.routingOptions.isGroupThread,
            isMms = request.isMms,
            silentOverride = dispatchContext.silentOverride,
        )

    private suspend fun resolveEligibleMediaAttachmentSuspend(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
    ): NotificationMediaAttachment? {
        val eligible =
            request.isMms &&
                !request.isScamFlagged &&
                !dispatchContext.scamOrPhishing &&
                dispatchContext.effectiveCategory != SmsCategory.SPAM &&
                !isWholeAppLocked() &&
                !dispatchContext.previewPrivacyMode.hidesMessageContent
        if (!eligible) return null
        val candidate =
            request.mediaAttachment
                ?: request.mediaAttachmentProvider?.let { provider ->
                    runCatching { provider.invoke() }
                        .onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                        }.getOrNull()
                }
        return candidate?.takeIf { isAttachableImagePreview(it) }
    }

    private fun isAttachableImagePreview(attachment: NotificationMediaAttachment): Boolean {
        val mime =
            attachment.mimeType
                .substringBefore(';')
                .trim()
                .lowercase(Locale.ROOT)
        return mime.startsWith("image/") && attachment.contentUri.scheme == "content"
    }

    private fun shouldAttachMessageMedia(
        attachment: NotificationMediaAttachment?,
        previewPrivacyMode: NotificationPreviewPrivacyMode,
    ): Boolean =
        attachment != null &&
            !isWholeAppLocked() &&
            !previewPrivacyMode.hidesMessageContent &&
            isAttachableImagePreview(attachment) &&
            NotificationThumbnailFileSupport.thumbnailFileExists(context, attachment.contentUri)

    private fun grantSystemUiReadPermission(contentUri: Uri) {
        if (contentUri.scheme != "content") return
        runCatching {
            context.grantUriPermission(
                SYSTEM_UI_PACKAGE_NAME,
                contentUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun revokeSystemUiReadPermission(contentUri: Uri) {
        if (contentUri.scheme != "content") return
        runCatching {
            context.revokeUriPermission(
                SYSTEM_UI_PACKAGE_NAME,
                contentUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }

    private fun removeAndReleaseThreadState(notificationId: Int): ThreadNotificationState? {
        val removed = threadStates.remove(notificationId) ?: return null
        releaseThumbnailsForMessages(removed.messages)
        return removed
    }

    private fun releaseThumbnailsForMessages(messages: Collection<ThreadMessageEntry>) {
        if (messages.isEmpty()) return
        val candidateUris =
            messages
                .mapNotNull { it.mediaAttachment?.contentUri }
                .distinct()
        for (uri in candidateUris) {
            if (!isThumbnailUriStillReferenced(uri)) {
                releaseStagedThumbnail(uri)
            }
        }
    }

    private fun isThumbnailUriStillReferenced(contentUri: Uri): Boolean =
        threadStates.values.any { state ->
            state.messages.any { entry -> entry.mediaAttachment?.contentUri == contentUri }
        }

    private fun releaseStagedThumbnail(contentUri: Uri) {
        revokeSystemUiReadPermission(contentUri)
        NotificationThumbnailFileSupport.deleteConfinedThumbnailFile(context, contentUri)
    }

    private suspend fun resolveConfiguredClipboardDelaySecondsSuspend(
        otpCode: String?,
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
    ): Int? =
        if (otpCode != null && !request.otpMetadata.clipboardAutoClearExplicitlyConfigured) {
            OtpClipboardAutoClearDelayResolver.resolveConfiguredDelaySecondsSuspend(context, dispatchContext.stores)
        } else {
            null
        }

    private suspend fun dispatchStandardIncomingNotificationSuspend(
        request: IncomingNotificationDispatchRequest,
        dispatchContext: ResolvedIncomingDispatchContext,
    ) {
        val display = resolveIncomingDisplayPayload(request = request, dispatchContext = dispatchContext)
        val configuredClipboardDelaySeconds =
            resolveConfiguredClipboardDelaySecondsSuspend(display.otpCode, request, dispatchContext)
        val nowEpochMs = clockMillis()
        val entries =
            recordIncomingThreadMessage(
                request = request,
                dispatchContext = dispatchContext,
                display = display,
                nowEpochMs = nowEpochMs,
                mediaAttachment = resolveEligibleMediaAttachmentSuspend(request, dispatchContext),
            )
        val actionSlotsConfig =
            if (display.otpCode == null) {
                resolveNotificationActionSlotsConfigSuspend(dispatchContext.stores)
            } else {
                NotificationActionSlotsConfig.DEFAULT
            }
        val notification =
            buildIncomingMessagingNotification(
                notificationId = dispatchContext.notificationId,
                channelId = dispatchContext.channelId,
                sender = request.normalizedSender,
                displayTitle = display.displayTitle,
                previewText = display.displayText,
                redactedText = request.redactedText,
                threadId = request.threadId,
                subId = request.subId,
                entries = entries,
                otpCode = display.otpCode,
                messageUri = request.messageUri,
                silentOverride = dispatchContext.silentOverride,
                otpMetadata = request.otpMetadata,
                receivedAtEpochMs = nowEpochMs,
                allowGeneratedReplies = display.isPersonalReplyEligible,
                smartReplyChoices = display.smartReplyChoices,
                suppressReplyAction = display.suppressReplyAction,
                allowSystemGeneratedContextualActions = display.isPersonalReplyEligible,
                previewPrivacyMode = dispatchContext.previewPrivacyMode,
                preResolvedClipboardDelaySeconds = configuredClipboardDelaySeconds,
                isGroupThread = request.routingOptions.isGroupThread,
                allowBubble = display.allowBubble,
                actionSlotsConfig = actionSlotsConfig,
            )
        senderOnlySummaryStates.remove(dispatchContext.notificationId)
        postSafely(dispatchContext.notificationId, notification)
        postGroupSummaryNotification(
            channelId = dispatchContext.channelId,
            previewPrivacyMode = dispatchContext.previewPrivacyMode,
        )
        scheduleOrCancelRepeatingUnreadAlertSuspend(
            notificationId = dispatchContext.notificationId,
            threadId = request.threadId,
            sender = request.normalizedSender,
            isEligible = dispatchContext.repeatEligible,
            stores = dispatchContext.stores,
        )
    }

    override fun appendInlineReply(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long?,
        subId: Int,
        senderDisplayName: String?,
    ) {
        runBlocking(Dispatchers.IO) {
            appendInlineReplySuspend(
                notificationId = notificationId,
                sender = sender,
                replyText = replyText,
                threadId = threadId,
                subId = subId,
                senderDisplayName = senderDisplayName,
            )
        }
    }

    @Suppress("ReturnCount")
    override suspend fun appendInlineReplySuspend(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long?,
        subId: Int,
        senderDisplayName: String?,
    ) {
        if (replyText.isBlank()) return
        val existing = threadStates[notificationId]
        val effectiveThreadId = threadId?.takeIf { it > 0L } ?: existing?.threadId
        val effectiveSender = sender.ifBlank { existing?.sender.orEmpty() }
        if (
            !isFailedMessageNotificationPermittedSuspend(
                threadId = effectiveThreadId,
                recipient = effectiveSender,
                messageUri = null,
            )
        ) {
            if (notificationId > 0) {
                cancelThreadNotification(notificationId)
            }
            return
        }
        redactedRepeatContexts.remove(notificationId)
        resolveRepeatAlertScheduler().cancelRepeat(notificationId)
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return
        val previewPrivacyMode = resolveEffectivePreviewPrivacyModeSuspend()
        val actionSlotsConfig = resolveNotificationActionSlotsConfigSuspend(resolveRoutingStores())
        postInlineReplyNotification(
            notificationId = notificationId,
            sender = sender,
            replyText = replyText,
            threadId = threadId,
            subId = subId,
            senderDisplayName = senderDisplayName,
            previewPrivacyMode = previewPrivacyMode,
            actionSlotsConfig = actionSlotsConfig,
        )
    }

    @Suppress("LongMethod", "LongParameterList")
    private fun postInlineReplyNotification(
        notificationId: Int,
        sender: String,
        replyText: String,
        threadId: Long?,
        subId: Int,
        senderDisplayName: String?,
        previewPrivacyMode: NotificationPreviewPrivacyMode,
        actionSlotsConfig: NotificationActionSlotsConfig = NotificationActionSlotsConfig.DEFAULT,
    ) {
        val existing = threadStates[notificationId]
        val channelId = existing?.channelId ?: NotificationChannelRouter.CHANNEL_PERSONAL
        val redactedNewMessage = context.getString(R.string.notification_redacted_new_message)
        if (isWholeAppLocked() || previewPrivacyMode.hidesSenderIdentity) {
            removeAndReleaseThreadState(notificationId)
            postSafely(
                notificationId,
                buildRedactedLockedNotification(notificationId, channelId, redactedNewMessage, silentOverride = true),
            )
            return
        }
        val effectiveSender = sender.ifBlank { existing?.sender.orEmpty() }
        val effectiveThreadId = threadId?.takeIf { it > 0L } ?: existing?.threadId
        val effectiveSubId = if (subId >= 0) subId else (existing?.subId ?: -1)
        val effectiveDisplayName =
            senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing?.senderDisplayName?.takeIf { it.isNotBlank() }
        val displayTitle =
            effectiveDisplayName ?: effectiveSender.ifBlank {
                context.getString(R.string.notification_default_conversation_title)
            }
        if (previewPrivacyMode.hidesMessageContent) {
            removeAndReleaseThreadState(notificationId)
            postSafely(
                notificationId,
                buildSenderOnlyNotification(
                    notificationId = notificationId,
                    channelId = channelId,
                    sender = effectiveSender,
                    displayTitle = displayTitle,
                    redactedText = redactedNewMessage,
                    threadId = effectiveThreadId,
                    silentOverride = true,
                ),
            )
            return
        }
        val displayReplyText =
            maskTextIfNeeded(replyText, NotificationChannelRouter.extractOtpCode(replyText), previewPrivacyMode)

        val entry = ThreadMessageEntry(text = displayReplyText, timestampMs = System.currentTimeMillis(), senderName = null)
        val entries =
            recordThreadMessage(
                notificationId = notificationId,
                channelId = channelId,
                sender = effectiveSender,
                senderDisplayName = effectiveDisplayName,
                threadId = effectiveThreadId,
                subId = effectiveSubId,
                entry = entry,
            )

        val notification =
            buildIncomingMessagingNotification(
                notificationId = notificationId,
                channelId = channelId,
                sender = effectiveSender,
                displayTitle = displayTitle,
                previewText = displayReplyText,
                redactedText = redactedNewMessage,
                threadId = effectiveThreadId,
                subId = effectiveSubId,
                entries = entries,
                otpCode = null,
                silentOverride = true,
                suppressReplyAction = existing?.isScamOrPhishing == true || existing?.isGroupThread == true,
                previewPrivacyMode = previewPrivacyMode,
                isGroupThread = existing?.isGroupThread == true,
                allowBubble =
                    existing?.isScamOrPhishing != true &&
                        (effectiveSender.isNotBlank() || (effectiveThreadId != null && effectiveThreadId > 0L)),
                actionSlotsConfig = actionSlotsConfig,
            )

        postSafely(notificationId, notification)
    }

    override fun cancelThreadNotification(notificationId: Int) {
        removeAndReleaseThreadState(notificationId)
        senderOnlySummaryStates.remove(notificationId)
        redactedRepeatContexts.remove(notificationId)
        runCatching { resolveRepeatAlertScheduler().cancelRepeat(notificationId) }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (notificationId > 0) {
            runCatching { manager.cancel(notificationId) }
        }
        refreshOrCancelGroupSummary(manager)
    }

    override fun cancelConversationNotification(
        threadId: Long?,
        sender: String?,
    ) {
        cancelConversationNotifications(listOf(threadId to sender))
    }

    override fun cancelConversationNotifications(conversations: Collection<Pair<Long?, String?>>) {
        if (conversations.isEmpty()) return
        val keys = resolveConversationKeys(conversations)
        if (keys.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java)
        val idsToCancel = collectConversationNotificationIdsBatch(keys = keys, manager = manager)
        for (id in idsToCancel) {
            removeAndReleaseThreadState(id)
            senderOnlySummaryStates.remove(id)
            redactedRepeatContexts.remove(id)
            runCatching { resolveRepeatAlertScheduler().cancelRepeat(id) }
            if (id > 0 && manager != null) {
                runCatching { manager.cancel(id) }
            }
        }
        if (manager != null) {
            refreshOrCancelGroupSummary(manager)
        }
    }

    private data class NormalizedConversationKey(
        val validThreadId: Long?,
        val trimmedSender: String?,
        val normalizedSender: String?,
    )

    private fun resolveConversationKeys(conversations: Collection<Pair<Long?, String?>>): Set<NormalizedConversationKey> {
        val keys = LinkedHashSet<NormalizedConversationKey>(conversations.size)
        for ((threadId, sender) in conversations) {
            val validThreadId = threadId?.takeIf { it > 0L }
            val trimmedSender = sender?.trim()?.takeIf { it.isNotEmpty() }
            if (validThreadId == null && trimmedSender == null) continue
            val normalizedSender =
                trimmedSender?.let { SenderAddressNormalizer.DEFAULT.normalize(it).takeIf(String::isNotEmpty) }
            keys.add(
                NormalizedConversationKey(
                    validThreadId = validThreadId,
                    trimmedSender = trimmedSender,
                    normalizedSender = normalizedSender,
                ),
            )
        }
        return keys
    }

    private fun collectConversationNotificationIdsBatch(
        keys: Set<NormalizedConversationKey>,
        manager: NotificationManager?,
    ): Set<Int> {
        val ids = LinkedHashSet<Int>()
        for (key in keys) {
            if (key.validThreadId != null) {
                ids.add(threadNotificationId(threadId = key.validThreadId, sender = null))
            }
            if (key.trimmedSender != null) {
                ids.add(threadNotificationId(threadId = null, sender = key.trimmedSender))
            }
            if (key.normalizedSender != null && key.normalizedSender != key.trimmedSender) {
                ids.add(threadNotificationId(threadId = null, sender = key.normalizedSender))
            }
        }
        collectTrackedIdsMatchingConversations(keys = keys, destination = ids)
        if (manager != null) {
            collectActiveShortcutIdsMatchingConversations(keys = keys, manager = manager, destination = ids)
        }
        return ids
    }

    private fun collectTrackedIdsMatchingConversations(
        keys: Set<NormalizedConversationKey>,
        destination: MutableSet<Int>,
    ) {
        for ((id, state) in threadStates.entries) {
            if (keys.any { key -> matchesConversationKey(state.threadId, state.sender, key) }) {
                destination.add(id)
            }
        }
        for ((id, repeatContext) in redactedRepeatContexts.entries) {
            if (keys.any { key -> matchesConversationKey(repeatContext.threadId, repeatContext.sender, key) }) {
                destination.add(id)
            }
        }
        for ((id, senderOnlyState) in senderOnlySummaryStates.entries) {
            if (keys.any { key -> matchesConversationKey(senderOnlyState.threadId, senderOnlyState.sender, key) }) {
                destination.add(id)
            }
        }
    }

    private fun matchesConversationKey(
        candidateThreadId: Long?,
        candidateSender: String,
        key: NormalizedConversationKey,
    ): Boolean {
        if (key.validThreadId != null && candidateThreadId == key.validThreadId) return true
        val candidateTrimmed = candidateSender.trim()
        if (key.trimmedSender != null && candidateTrimmed.equals(key.trimmedSender, ignoreCase = true)) return true
        if (key.normalizedSender != null && candidateTrimmed.isNotEmpty()) {
            val candidateNormalized = SenderAddressNormalizer.DEFAULT.normalize(candidateTrimmed)
            if (candidateNormalized.isNotEmpty() && candidateNormalized == key.normalizedSender) return true
        }
        return false
    }

    private fun collectActiveShortcutIdsMatchingConversations(
        keys: Set<NormalizedConversationKey>,
        manager: NotificationManager,
        destination: MutableSet<Int>,
    ) {
        val shortcutIds =
            buildSet {
                for (key in keys) {
                    if (key.validThreadId != null) {
                        ConversationBubbleSupport.shortcutIdForConversation(key.validThreadId, null)?.let(::add)
                    }
                    if (key.trimmedSender != null) {
                        ConversationBubbleSupport.shortcutIdForConversation(null, key.trimmedSender)?.let(::add)
                    }
                    if (key.normalizedSender != null) {
                        ConversationBubbleSupport.shortcutIdForConversation(null, key.normalizedSender)?.let(::add)
                    }
                }
            }
        if (shortcutIds.isEmpty()) return
        runCatching {
            for (sbn in manager.activeNotifications) {
                val activeShortcutId = sbn.notification.shortcutId
                if (activeShortcutId != null && activeShortcutId in shortcutIds) {
                    destination.add(sbn.id)
                }
            }
        }
    }

    private fun refreshOrCancelGroupSummary(manager: NotificationManager) {
        val remainingChildren = collectActiveGroupChildren(manager)
        if (remainingChildren.isEmpty()) {
            runCatching { manager.cancel(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID) }
            return
        }
        val channelId =
            remainingChildren
                .firstOrNull()
                ?.notification
                ?.channelId
                ?.takeIf { it.isNotBlank() }
                ?: lastGroupSummaryChannelId
        postGroupSummaryNotification(
            channelId = channelId,
            previewPrivacyMode = lastGroupSummaryPrivacyMode,
            activeChildIdsOverride = remainingChildren.mapTo(LinkedHashSet()) { it.id },
        )
    }

    override fun cancelAllActiveNotifications() {
        val trackedIds = threadStates.keys.toList()
        val removedStates = ArrayList<ThreadNotificationState>(trackedIds.size)
        for (id in trackedIds) {
            threadStates.remove(id)?.let(removedStates::add)
        }
        for (remainingId in threadStates.keys.toList()) {
            threadStates.remove(remainingId)?.let(removedStates::add)
        }
        for (state in removedStates) {
            releaseThumbnailsForMessages(state.messages)
        }
        senderOnlySummaryStates.clear()
        redactedRepeatContexts.clear()
        resolveRepeatAlertScheduler().cancelAllRepeats()
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val targetsToCancel = LinkedHashSet<Pair<String?, Int>>()
        for (id in trackedIds) {
            if (id > 0) {
                targetsToCancel.add(null to id)
            }
        }
        runCatching {
            manager.activeNotifications
                .filter { sbn ->
                    sbn.id == NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID ||
                        sbn.id == NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID ||
                        sbn.notification.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES ||
                        sbn.notification.channelId in MESSAGE_NOTIFICATION_CHANNEL_IDS ||
                        PerThreadNotificationChannelManager.isPerThreadChannelId(sbn.notification.channelId)
                }.forEach { sbn ->
                    targetsToCancel.add(sbn.tag to sbn.id)
                }
        }
        targetsToCancel.add(null to NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID)
        targetsToCancel.add(null to NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID)
        for ((tag, id) in targetsToCancel) {
            if (tag != null) {
                manager.cancel(tag, id)
            } else {
                manager.cancel(id)
            }
        }
    }

    override fun activeStagedThumbnailUris(): Set<Uri> {
        pruneInactiveThreadStates()
        val activeUris = LinkedHashSet<Uri>()
        for (state in threadStates.values) {
            for (entry in state.messages) {
                val uri = entry.mediaAttachment?.contentUri ?: continue
                if (NotificationThumbnailFileSupport.thumbnailFileExists(context, uri)) {
                    activeUris.add(uri)
                }
            }
        }
        return activeUris
    }

    override fun cancelActiveBudgetAlertNotifications() {
        BudgetAlertNotificationHelper.cancelActiveBudgetAlertNotifications(context)
    }

    override fun cancelActiveBillReminderNotifications() {
        ScheduleNotificationHelper.cancelActiveBillReminderNotifications(context)
    }

    @Suppress("LongParameterList", "ReturnCount")
    override suspend fun notifyDiscreetVaultMessageSuspend(
        threadId: Long?,
        sender: String?,
        messageUri: Uri?,
        messageBody: String?,
        routingOptions: IncomingNotificationRoutingOptions,
    ): Boolean {
        if (routingOptions.isMutedSender) return false
        val stores = resolveRoutingStores()
        val preferences = resolveDiscreetVaultPreferencesSuspend(stores)
        if (!preferences.enabled) return false
        val normalizedSender = sender.orEmpty().trim()
        if (reconcileChatSnoozeBeforeDispatchSuspend(stores = stores, threadId = threadId, sender = normalizedSender)) {
            return false
        }
        val conversationPreference =
            PerThreadNotificationChannelManager.resolveEffectivePreferenceForConversation(
                preferenceDao = stores?.conversationNotificationPreferenceDaoOrNull(),
                appMetadataDao = stores?.appMetadataDaoOrNull(),
                threadId = threadId,
                sender = normalizedSender,
            )
        val resolvedAlertLevel =
            conversationPreference?.let(PerThreadNotificationChannelManager::resolveEffectiveAlertLevel)
                ?: ConversationAlertLevel.DEFAULT
        if (resolvedAlertLevel == ConversationAlertLevel.MUTED) {
            return false
        }
        if (
            !routingOptions.privacyFilterPreVerified &&
            !isDiscreetVaultNotificationPermittedSuspend(threadId, sender, messageUri, messageBody)
        ) {
            return false
        }
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false

        val defaultLabel = context.getString(R.string.notification_discreet_vault_default_label)
        val displayLabel =
            DiscreetVaultNotificationLabelSanitizer.resolveDisplayLabel(
                raw = preferences.customLabel,
                defaultLabel = defaultLabel,
            )
        val notification = buildDiscreetVaultNotification(displayLabel = displayLabel)
        postSafely(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID, notification)
        return true
    }

    override fun clearDiscreetVaultNotification() {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID) }
    }

    @Suppress("CyclomaticComplexMethod", "LongMethod", "ReturnCount")
    override suspend fun handleRepeatingUnreadAlertSuspend(
        notificationId: Int,
        threadId: Long?,
        attemptIndex: Int,
        maxRepeats: Int,
        intervalMinutes: Int,
    ): Boolean {
        if (notificationId <= 0 || intervalMinutes <= 0) {
            return false
        }
        if (attemptIndex <= 0 || maxRepeats <= 0) {
            return false
        }
        val trackedState = threadStates[notificationId]
        val redactedState = redactedRepeatContexts[notificationId]
        if (trackedState == null && redactedState == null) {
            return false
        }
        val effectiveThreadId = threadId?.takeIf { it > 0L } ?: trackedState?.threadId ?: redactedState?.threadId
        val effectiveSender = trackedState?.sender ?: redactedState?.sender.orEmpty()
        val effectiveChannelId = trackedState?.channelId ?: redactedState?.channelId ?: return false
        val effectiveBaseChannelId = trackedState?.baseChannelId ?: redactedState?.baseChannelId ?: effectiveChannelId
        val isMms = trackedState?.isMms ?: redactedState?.isMms ?: false
        val stores = resolveRoutingStores()

        val stillUnread =
            isThreadStillUnreadForRepeatSuspend(
                notificationId = notificationId,
                threadId = effectiveThreadId,
                sender = effectiveSender,
                stores = stores,
            )
        if (!stillUnread) {
            resolveRepeatAlertScheduler().cancelRepeat(notificationId)
            return false
        }

        if (reconcileChatSnoozeBeforeDispatchSuspend(stores = stores, threadId = effectiveThreadId, sender = effectiveSender)) {
            resolveRepeatAlertScheduler().cancelRepeat(notificationId)
            return false
        }
        val conversationPreference =
            PerThreadNotificationChannelManager.resolveEffectivePreferenceForConversation(
                preferenceDao = stores?.conversationNotificationPreferenceDaoOrNull(),
                appMetadataDao = stores?.appMetadataDaoOrNull(),
                threadId = effectiveThreadId,
                sender = effectiveSender,
            )
        val resolvedAlertLevel =
            conversationPreference?.let(PerThreadNotificationChannelManager::resolveEffectiveAlertLevel)
                ?: ConversationAlertLevel.DEFAULT
        val eligible =
            RepeatingUnreadAlertPreferencesResolver.isEligibleForRepeatingUnreadAlert(
                baseChannelId = effectiveBaseChannelId,
                resolvedAlertLevel = resolvedAlertLevel,
                isMutedSender = false,
                isScamOrPhishing = trackedState?.isScamOrPhishing == true,
                effectiveCategory = null,
            )
        if (!eligible) {
            resolveRepeatAlertScheduler().cancelRepeat(notificationId)
            return false
        }
        if (!isIncomingNotificationPermittedSuspend(effectiveThreadId, effectiveSender, null, null)) {
            resolveRepeatAlertScheduler().cancelRepeat(notificationId)
            return false
        }
        val effectiveConfig =
            RepeatingUnreadAlertPreferencesResolver.resolveEffectiveConfigSuspend(
                appMetadataDao = stores?.appMetadataDaoOrNull(),
                threadId = effectiveThreadId,
                sender = effectiveSender,
            )
        val effectiveMaxRepeats =
            if (stores?.appMetadataDaoOrNull() != null) {
                if (!effectiveConfig.isEnabled) {
                    resolveRepeatAlertScheduler().cancelRepeat(notificationId)
                    return false
                }
                minOf(maxRepeats, effectiveConfig.maxRepeats)
            } else {
                maxRepeats
            }
        val effectiveIntervalMinutes =
            if (stores?.appMetadataDaoOrNull() != null && effectiveConfig.intervalMinutes > 0) {
                effectiveConfig.intervalMinutes
            } else {
                intervalMinutes
            }
        if (attemptIndex > effectiveMaxRepeats) {
            return false
        }

        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return false

        val previewPrivacyMode = resolveEffectivePreviewPrivacyModeSuspend()
        val redactedText =
            if (isMms) {
                context.getString(R.string.notification_redacted_new_mms)
            } else {
                context.getString(R.string.notification_redacted_new_message)
            }
        val notification =
            when {
                previewPrivacyMode.hidesSenderIdentity -> {
                    if (trackedState != null) {
                        redactedRepeatContexts.putIfAbsent(
                            notificationId,
                            RedactedRepeatContext(
                                channelId = effectiveChannelId,
                                baseChannelId = effectiveBaseChannelId,
                                threadId = effectiveThreadId,
                                sender = effectiveSender,
                                senderDisplayName = trackedState.senderDisplayName,
                                isMms = isMms,
                                silentOverride = trackedState.silentOverride,
                            ),
                        )
                        removeAndReleaseThreadState(notificationId)
                    }
                    buildRedactedLockedNotification(
                        notificationId = notificationId,
                        channelId = effectiveChannelId,
                        redactedText = redactedText,
                        silentOverride = false,
                    )
                }

                previewPrivacyMode.hidesMessageContent -> {
                    val repeatDisplayName =
                        trackedState?.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                            ?: redactedState?.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                    if (trackedState != null) {
                        redactedRepeatContexts[notificationId] =
                            RedactedRepeatContext(
                                channelId = effectiveChannelId,
                                baseChannelId = effectiveBaseChannelId,
                                threadId = effectiveThreadId,
                                sender = effectiveSender,
                                senderDisplayName = repeatDisplayName,
                                isMms = isMms,
                                silentOverride = trackedState.silentOverride,
                            )
                        removeAndReleaseThreadState(notificationId)
                    }
                    val fallbackTitle =
                        if (isMms) {
                            context.getString(R.string.notification_default_mms_title)
                        } else {
                            redactedText
                        }
                    val displayTitle = repeatDisplayName ?: effectiveSender.ifBlank { fallbackTitle }
                    buildSenderOnlyNotification(
                        notificationId = notificationId,
                        channelId = effectiveChannelId,
                        sender = effectiveSender,
                        displayTitle = displayTitle,
                        redactedText = redactedText,
                        threadId = effectiveThreadId,
                        silentOverride = false,
                    )
                }

                trackedState == null -> {
                    buildRedactedLockedNotification(
                        notificationId = notificationId,
                        channelId = effectiveChannelId,
                        redactedText = redactedText,
                        silentOverride = false,
                    )
                }

                else -> {
                    val displayTitle =
                        trackedState.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                            ?: trackedState.sender.ifBlank { redactedText }
                    val latestText = trackedState.messages.lastOrNull()?.text ?: redactedText
                    val actionSlotsConfig = resolveNotificationActionSlotsConfigSuspend(stores)
                    buildIncomingMessagingNotification(
                        notificationId = notificationId,
                        channelId = effectiveChannelId,
                        sender = trackedState.sender,
                        displayTitle = displayTitle,
                        previewText = latestText,
                        redactedText = redactedText,
                        threadId = effectiveThreadId,
                        subId = trackedState.subId,
                        entries = trackedState.messages,
                        otpCode = null,
                        silentOverride = false,
                        suppressReplyAction = trackedState.isScamOrPhishing || trackedState.isGroupThread,
                        previewPrivacyMode = previewPrivacyMode,
                        isGroupThread = trackedState.isGroupThread,
                        allowBubble = false,
                        actionSlotsConfig = actionSlotsConfig,
                    )
                }
            }
        postSafely(notificationId, notification)
        postGroupSummaryNotification(
            channelId = effectiveChannelId,
            previewPrivacyMode = previewPrivacyMode,
        )

        if (attemptIndex < effectiveMaxRepeats) {
            resolveRepeatAlertScheduler().scheduleNextRepeat(
                notificationId = notificationId,
                threadId = effectiveThreadId,
                attemptIndex = attemptIndex + 1,
                maxRepeats = effectiveMaxRepeats,
                intervalMinutes = effectiveIntervalMinutes,
            )
        }
        return true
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
        runBlocking(Dispatchers.IO) {
            notifyFailedMessageSuspend(
                messageUri = messageUri,
                recipient = recipient,
                threadId = threadId,
                recipientDisplayName = recipientDisplayName,
            )
        }
    }

    override suspend fun notifyFailedMessageSuspend(
        messageUri: Uri?,
        recipient: String,
    ) = notifyFailedMessageSuspend(
        messageUri = messageUri,
        recipient = recipient,
        threadId = null,
        recipientDisplayName = null,
    )

    override suspend fun notifyFailedMessageSuspend(
        messageUri: Uri?,
        recipient: String,
        threadId: Long?,
        recipientDisplayName: String?,
    ) {
        if (!isFailedMessageNotificationPermittedSuspend(
                threadId = threadId,
                recipient = recipient,
                messageUri = messageUri,
            )
        ) {
            cancelFailedMessageNotification(messageUri)
            return
        }
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return

        val isRedacted = resolveEffectivePreviewPrivacyModeSuspend().hidesSenderIdentity
        postFailedMessageNotification(
            messageUri = messageUri,
            recipient = recipient,
            threadId = threadId,
            recipientDisplayName = recipientDisplayName,
            isRedacted = isRedacted,
        )
    }

    override suspend fun notifyInlineReplyFailedSuspend(
        notificationId: Int,
        sender: String,
        threadId: Long?,
        senderDisplayName: String?,
        failureReason: String?,
        failedMessageUri: Uri?,
    ) {
        if (!isFailedMessageNotificationPermittedSuspend(
                threadId = threadId,
                recipient = sender,
                messageUri = failedMessageUri,
            )
        ) {
            if (notificationId > 0) {
                cancelThreadNotification(notificationId)
            }
            cancelFailedMessageNotification(failedMessageUri)
            return
        }
        val existing = if (notificationId > 0) removeAndReleaseThreadState(notificationId) else null
        if (notificationId > 0) {
            redactedRepeatContexts.remove(notificationId)
            resolveRepeatAlertScheduler().cancelRepeat(notificationId)
        }
        ensureChannelsRegistered()
        if (!NotificationChannelSupport.canPostNotifications(context)) return

        val effectiveSender = sender.ifBlank { existing?.sender.orEmpty() }
        val effectiveThreadId = threadId?.takeIf { it > 0L } ?: existing?.threadId
        val effectiveDisplayName =
            senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: existing?.senderDisplayName?.takeIf { it.isNotBlank() }
        val isRedacted = resolveEffectivePreviewPrivacyModeSuspend().hidesSenderIdentity
        val targetNotificationId =
            if (notificationId > 0) {
                cancelFailedMessageNotification(failedMessageUri)
                notificationId
            } else {
                notificationIdFor(failedMessageUri, "failed")
            }
        postInlineReplyFailedNotification(
            targetNotificationId = targetNotificationId,
            recipient = effectiveSender,
            threadId = effectiveThreadId,
            recipientDisplayName = effectiveDisplayName,
            failureReason = failureReason,
            failedMessageUri = failedMessageUri,
            isRedacted = isRedacted,
        )
        context.getSystemService(NotificationManager::class.java)?.let { manager ->
            refreshOrCancelGroupSummary(manager)
        }
    }

    @Suppress("LongParameterList")
    override fun notifyInlineReplyFailed(
        notificationId: Int,
        sender: String,
        threadId: Long?,
        senderDisplayName: String?,
        failureReason: String?,
        failedMessageUri: Uri?,
    ) {
        runBlocking(Dispatchers.IO) {
            notifyInlineReplyFailedSuspend(
                notificationId = notificationId,
                sender = sender,
                threadId = threadId,
                senderDisplayName = senderDisplayName,
                failureReason = failureReason,
                failedMessageUri = failedMessageUri,
            )
        }
    }

    @Suppress("LongParameterList")
    private fun postInlineReplyFailedNotification(
        targetNotificationId: Int,
        recipient: String,
        threadId: Long?,
        recipientDisplayName: String?,
        failureReason: String?,
        failedMessageUri: Uri?,
        isRedacted: Boolean,
    ) {
        val channelId = NotificationChannelRouter.CHANNEL_FAILED
        val displayRecipient =
            recipientDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: recipient.trim()
        val failedTitle = context.getString(R.string.notification_failed_message_title)
        val contentText =
            if (isRedacted) {
                failedTitle
            } else {
                resolveInlineReplyFailedBody(
                    displayRecipient = displayRecipient,
                    failureReason = failureReason,
                )
            }
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = failedTitle,
            )
        val notification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(if (isRedacted) AppBrandConfig.DEFAULT_APP_NAME else failedTitle)
                .setContentText(contentText)
                .setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .apply {
                    if (!isRedacted) {
                        setStyle(NotificationCompat.BigTextStyle().bigText(contentText))
                    }
                    buildLaunchPendingIntent(
                        requestCode = targetNotificationId,
                        sender = if (isRedacted) null else recipient.takeIf { it.isNotBlank() },
                        threadId = if (isRedacted) null else threadId,
                    )?.let {
                        setContentIntent(it)
                    }
                    if (!isRedacted && failedMessageUri != null) {
                        addAction(
                            buildRetryFailedSmsAction(
                                notificationId = targetNotificationId,
                                messageUri = failedMessageUri,
                                sender = recipient,
                                threadId = threadId,
                            ),
                        )
                    }
                }.build()

        postSafely(targetNotificationId, notification)
    }

    private fun resolveInlineReplyFailedBody(
        displayRecipient: String,
        failureReason: String?,
    ): String {
        val normalizedReason = failureReason?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val hasRecipient = displayRecipient.isNotBlank()
        return when {
            normalizedReason.contains("default sms role") || normalizedReason.contains("role_sms") ->
                if (hasRecipient) {
                    context.getString(R.string.notification_failed_reply_default_role_to_recipient, displayRecipient)
                } else {
                    context.getString(R.string.notification_failed_reply_default_role_body)
                }
            normalizedReason.contains("sim") &&
                (normalizedReason.contains("active") || normalizedReason.contains("inactive")) ->
                if (hasRecipient) {
                    context.getString(R.string.notification_failed_reply_inactive_sim_to_recipient, displayRecipient)
                } else {
                    context.getString(R.string.notification_failed_reply_inactive_sim_body)
                }
            hasRecipient ->
                context.getString(R.string.notification_failed_reply_to_recipient, displayRecipient)
            else ->
                context.getString(R.string.notification_failed_message_body)
        }
    }

    private fun cancelFailedMessageNotification(messageUri: Uri?) {
        if (messageUri == null) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        runCatching { manager.cancel(notificationIdFor(messageUri, "failed")) }
    }

    private fun postFailedMessageNotification(
        messageUri: Uri?,
        recipient: String,
        threadId: Long?,
        recipientDisplayName: String?,
        isRedacted: Boolean,
    ) {
        val channelId = NotificationChannelRouter.CHANNEL_FAILED
        val displayRecipient =
            recipientDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                ?: recipient.trim()
        val failedTitle = context.getString(R.string.notification_failed_message_title)
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = failedTitle,
            )
        val notificationId = notificationIdFor(messageUri, "failed")
        val notification =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.stat_notify_error)
                .setContentTitle(if (isRedacted) AppBrandConfig.DEFAULT_APP_NAME else failedTitle)
                .setContentText(
                    when {
                        isRedacted -> failedTitle
                        displayRecipient.isNotBlank() ->
                            context.getString(R.string.notification_failed_reply_to_recipient, displayRecipient)
                        else -> context.getString(R.string.notification_failed_message_body)
                    },
                ).setCategory(NotificationCompat.CATEGORY_ERROR)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .apply {
                    buildLaunchPendingIntent(
                        requestCode = notificationId,
                        sender = if (isRedacted) null else recipient.takeIf { it.isNotBlank() },
                        threadId = if (isRedacted) null else threadId,
                    )?.let {
                        setContentIntent(it)
                    }
                    if (!isRedacted && messageUri != null) {
                        addAction(
                            buildRetryFailedSmsAction(
                                notificationId = notificationId,
                                messageUri = messageUri,
                                sender = recipient,
                                threadId = threadId,
                            ),
                        )
                    }
                }.build()

        postSafely(notificationId, notification)
    }

    private suspend fun reconcileChatSnoozeBeforeDispatchSuspend(
        stores: NotificationRoutingStores?,
        threadId: Long?,
        sender: String?,
    ): Boolean {
        val status =
            PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                appMetadataDao = stores?.appMetadataDaoOrNull(),
                threadTriageStateDao = stores?.threadTriageStateDaoOrNull(),
                conversationNotificationPreferenceDao = stores?.conversationNotificationPreferenceDaoOrNull(),
                threadId = threadId,
                sender = sender,
                nowMillis = clockMillis(),
            )
        return status == ChatSnoozeStatus.ACTIVE
    }

    private suspend fun resolvePerSimChannelsEnabledSuspend(stores: NotificationRoutingStores?): Boolean {
        val dao = stores?.appMetadataDaoOrNull() ?: return false
        return runCatching {
            dao
                .getByKey(NotificationActionContract.METADATA_KEY_PER_SIM_NOTIFICATION_CHANNELS_ENABLED)
                ?.metadataValue
                ?.trim()
                ?.equals("true", ignoreCase = true) == true
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            false
        }
    }

    private suspend fun resolveNotificationActionSlotsConfigSuspend(stores: NotificationRoutingStores?): NotificationActionSlotsConfig {
        val metadataDao = stores?.appMetadataDaoOrNull() ?: return NotificationActionSlotsConfig.DEFAULT
        return runCatching {
            val entries = metadataDao.getByKeys(NOTIFICATION_ACTION_SLOT_KEYS)
            if (entries.isEmpty()) {
                return@runCatching NotificationActionSlotsConfig.DEFAULT
            }
            val byKey = entries.associateBy { it.metadataKey }
            NotificationActionSlotsConfig.fromRawSlots(
                slot1Raw = byKey[NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1]?.metadataValue,
                slot2Raw = byKey[NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2]?.metadataValue,
                slot3Raw = byKey[NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3]?.metadataValue,
                muteDurationRaw =
                    byKey[NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION]?.metadataValue,
                snoozeDurationRaw =
                    byKey[NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION]?.metadataValue,
            )
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            NotificationActionSlotsConfig.DEFAULT
        }
    }

    @Suppress("LongParameterList")
    private fun resolveTargetChannelId(
        baseChannelId: String,
        conversationPreference: com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity?,
        threadId: Long?,
        sender: String?,
        subId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
        perSimChannelsEnabled: Boolean = false,
    ): String {
        if (
            conversationPreference != null &&
            PerThreadNotificationChannelManager.hasEffectiveCustomChannelOverrides(conversationPreference)
        ) {
            return PerThreadNotificationChannelManager.ensurePerThreadChannel(
                context = context,
                preference = conversationPreference,
            )
        }
        val existingPerThreadId =
            PerThreadNotificationChannelManager.findExistingPerThreadChannelId(
                context = context,
                threadId = threadId,
                sender = sender,
                includeSilentOrMuted = false,
            )
        if (existingPerThreadId != null && !PerThreadNotificationChannelManager.isSilentOrMutedChannelId(existingPerThreadId)) {
            val existingChannel =
                context
                    .getSystemService(NotificationManager::class.java)
                    ?.let { manager -> runCatching { manager.getNotificationChannel(existingPerThreadId) }.getOrNull() }
            if (existingChannel != null && PerThreadNotificationChannelManager.isAudibleChannel(existingChannel)) {
                return existingPerThreadId
            }
        }
        if (perSimChannelsEnabled && NotificationChannelRouter.isEligibleForPerSimChannelRouting(baseChannelId)) {
            val slotDescriptor = resolveActiveSimSlotForSubId(subId)
            val simChannelId = slotDescriptor?.let { NotificationChannelRouter.simSlotChannelId(it.slotNumber) }
            if (slotDescriptor != null && simChannelId != null) {
                NotificationChannelSupport.ensureSimSlotChannelsRegistered(context, listOf(slotDescriptor))
                return simChannelId
            }
        }
        return baseChannelId
    }

    @SuppressLint("MissingPermission")
    private fun resolveActiveSimSlotForSubId(subId: Int): SimSlotChannelDescriptor? {
        if (subId < 0 || subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        if (simSlotResolver != null) {
            return simSlotResolver.invoke(subId)
        }
        val hasPermission =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return null
        val subscriptionManager =
            context.getSystemService(SubscriptionManager::class.java) ?: return null
        val matchingInfo =
            runCatching {
                subscriptionManager.activeSubscriptionInfoList
                    .orEmpty()
                    .firstOrNull { it.subscriptionId == subId }
            }.getOrNull() ?: return null
        return toSimSlotDescriptor(matchingInfo)
    }

    @SuppressLint("MissingPermission")
    private fun resolveIncomingSimSubText(subId: Int): String? {
        if (subId < 0 || subId == SubscriptionManager.INVALID_SUBSCRIPTION_ID) return null
        val descriptor =
            if (simSlotResolver != null) {
                simSlotResolver.invoke(subId)
            } else {
                val hasPermission =
                    ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.READ_PHONE_STATE,
                    ) == PackageManager.PERMISSION_GRANTED
                if (!hasPermission) return null
                val subscriptionManager =
                    context.getSystemService(SubscriptionManager::class.java) ?: return null
                val activeSubs =
                    runCatching {
                        subscriptionManager.activeSubscriptionInfoList.orEmpty()
                    }.getOrDefault(emptyList())
                if (activeSubs.size < MIN_DUAL_SIM_SUBSCRIPTIONS) return null
                val matchingInfo = activeSubs.firstOrNull { it.subscriptionId == subId } ?: return null
                toSimSlotDescriptor(matchingInfo)
            } ?: return null
        return NotificationChannelSupport.buildSimSlotChannelDisplayName(
            context = context,
            slotNumber = descriptor.slotNumber,
            carrierLabel = descriptor.carrierLabel,
        )
    }

    private fun toSimSlotDescriptor(info: SubscriptionInfo): SimSlotChannelDescriptor? {
        val slotNumber =
            (info.simSlotIndex + 1).takeIf { it in 1..NotificationChannelRouter.MAX_PER_SIM_SLOTS }
                ?: return null
        val carrierLabel =
            info.carrierName
                ?.toString()
                ?.trim()
                ?.takeIf { it.isNotEmpty() }
                ?: info.displayName
                    ?.toString()
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
        return SimSlotChannelDescriptor(
            slotNumber = slotNumber,
            carrierLabel = carrierLabel,
        )
    }

    private fun buildRedactedLockedNotification(
        notificationId: Int,
        channelId: String,
        redactedText: String,
        silentOverride: Boolean,
    ): Notification {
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
                .setSilent(silentOverride)

        buildLaunchPendingIntent(requestCode = notificationId)?.let { builder.setContentIntent(it) }
        return builder.build()
    }

    @Suppress("LongParameterList")
    private fun buildSenderOnlyNotification(
        notificationId: Int,
        channelId: String,
        sender: String,
        displayTitle: String,
        redactedText: String,
        threadId: Long?,
        silentOverride: Boolean,
    ): Notification {
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = redactedText,
            )
        val builder =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(displayTitle)
                .setContentText(redactedText)
                .setGroup(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES)
                .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_CHILDREN)
                .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                .setPublicVersion(publicRedacted)
                .setAutoCancel(true)
                .setSilent(silentOverride)
                .setAllowSystemGeneratedContextualActions(false)

        buildLaunchPendingIntent(
            requestCode = notificationId,
            sender = sender.takeIf { it.isNotBlank() },
            threadId = threadId,
        )?.let { builder.setContentIntent(it) }
        builder.setDeleteIntent(buildDismissNotificationPendingIntent(notificationId))
        return builder.build()
    }

    private fun isWholeAppLocked(): Boolean = NotificationPrivacyLockSupport.isWholeAppLocked(vaultAuthSessionManagerProvider)

    private suspend fun resolveEffectivePreviewPrivacyModeSuspend(): NotificationPreviewPrivacyMode =
        if (isWholeAppLocked()) {
            NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
        } else {
            resolvePreviewPrivacyModeSuspend()
        }

    private fun maskTextIfNeeded(
        text: String,
        otpCode: String?,
        mode: NotificationPreviewPrivacyMode,
    ): String =
        if (mode.masksOtpCodes) {
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText(text, otpCode)
        } else {
            text
        }

    private suspend fun resolvePreviewPrivacyModeSuspend(): NotificationPreviewPrivacyMode =
        NotificationPreviewPrivacyModeResolver.resolveSuspendFailClosed(
            provider = previewPreferencesStoreProvider,
            stores = resolveRoutingStores(),
        )

    @Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList")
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
        otpMetadata: OtpNotificationMetadata = OtpNotificationMetadata(),
        receivedAtEpochMs: Long = System.currentTimeMillis(),
        allowGeneratedReplies: Boolean = false,
        smartReplyChoices: List<String> = emptyList(),
        suppressReplyAction: Boolean = false,
        allowSystemGeneratedContextualActions: Boolean = allowGeneratedReplies,
        previewPrivacyMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.DEFAULT,
        preResolvedClipboardDelaySeconds: Int? = null,
        isGroupThread: Boolean = false,
        allowBubble: Boolean = false,
        actionSlotsConfig: NotificationActionSlotsConfig = NotificationActionSlotsConfig.DEFAULT,
    ): Notification {
        if (previewPrivacyMode.hidesSenderIdentity) {
            return buildRedactedLockedNotification(
                notificationId = notificationId,
                channelId = channelId,
                redactedText = redactedText,
                silentOverride = silentOverride,
            )
        }
        if (previewPrivacyMode.hidesMessageContent) {
            return buildSenderOnlyNotification(
                notificationId = notificationId,
                channelId = channelId,
                sender = sender,
                displayTitle = displayTitle,
                redactedText = redactedText,
                threadId = threadId,
                silentOverride = silentOverride,
            )
        }
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = redactedText,
            )
        val selfPerson =
            Person
                .Builder()
                .setName(context.getString(R.string.notification_self_person_name))
                .setKey("self")
                .build()
        val messagingStyle = NotificationCompat.MessagingStyle(selfPerson)
        if (isGroupThread) {
            messagingStyle.setGroupConversation(true)
            val conversationTitle =
                displayTitle.trim().ifBlank {
                    context.getString(R.string.notification_default_conversation_title)
                }
            messagingStyle.setConversationTitle(conversationTitle)
        }
        for (entry in entries) {
            val senderPerson =
                entry.senderName?.let { name ->
                    Person
                        .Builder()
                        .setName(name)
                        .setKey(sender.ifBlank { name })
                        .build()
                }
            val entryText =
                if (previewPrivacyMode.masksOtpCodes) {
                    maskTextIfNeeded(
                        text = entry.text,
                        otpCode = NotificationChannelRouter.extractOtpCode(entry.text),
                        mode = previewPrivacyMode,
                    )
                } else {
                    entry.text
                }
            val message = NotificationCompat.MessagingStyle.Message(entryText, entry.timestampMs, senderPerson)
            val attachment = entry.mediaAttachment
            if (shouldAttachMessageMedia(attachment, previewPrivacyMode) && attachment != null) {
                grantSystemUiReadPermission(attachment.contentUri)
                message.setData(attachment.mimeType, attachment.contentUri)
            }
            messagingStyle.addMessage(message)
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
                .setSilent(silentOverride)
                .setAllowSystemGeneratedContextualActions(allowSystemGeneratedContextualActions)

        resolveIncomingSimSubText(subId)?.let { builder.setSubText(it) }

        buildLaunchPendingIntent(
            requestCode = notificationId,
            sender = sender.takeIf { it.isNotBlank() },
            threadId = threadId,
        )?.let { builder.setContentIntent(it) }
        builder.setDeleteIntent(buildDismissNotificationPendingIntent(notificationId))

        attachConversationBubbleIfEligible(
            builder = builder,
            allowBubble = allowBubble,
            otpCode = otpCode,
            sender = sender,
            displayTitle = displayTitle,
            threadId = threadId,
            notificationId = notificationId,
            previewPrivacyMode = previewPrivacyMode,
        )

        if (otpCode != null) {
            val effectiveReceivedAt = otpMetadata.receivedAtEpochMs ?: receivedAtEpochMs
            val expiresAtEpochMs = otpMetadata.resolveExpiresAtEpochMs(effectiveReceivedAt)
            val effectiveAutoClearSeconds =
                otpMetadata.resolveClipboardAutoClearSeconds(preResolvedClipboardDelaySeconds)
            val otpExtras =
                Bundle().apply {
                    putInt(
                        NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS,
                        effectiveAutoClearSeconds,
                    )
                    putLong(
                        NotificationActionContract.EXTRA_OTP_RECEIVED_AT_EPOCH_MS,
                        effectiveReceivedAt,
                    )
                    if (expiresAtEpochMs != null) {
                        putLong(
                            NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS,
                            expiresAtEpochMs,
                        )
                    }
                }
            builder.addExtras(otpExtras)
            if (otpMetadata.otpExpiryDurationMillis > 0L) {
                builder.setTimeoutAfter(otpMetadata.otpExpiryDurationMillis)
            }
            builder.addAction(
                buildCopyOtpAction(
                    notificationId = notificationId,
                    otpCode = otpCode,
                    sender = sender,
                    threadId = threadId,
                    clipboardAutoClearSeconds = effectiveAutoClearSeconds,
                    receivedAtEpochMs = effectiveReceivedAt,
                    expiresAtEpochMs = expiresAtEpochMs,
                ),
            )
            builder.addAction(
                buildCopyAndDeleteOtpAction(
                    notificationId = notificationId,
                    otpCode = otpCode,
                    sender = sender,
                    threadId = threadId,
                    messageUri = messageUri,
                    clipboardAutoClearSeconds = effectiveAutoClearSeconds,
                    receivedAtEpochMs = effectiveReceivedAt,
                    expiresAtEpochMs = expiresAtEpochMs,
                ),
            )
            builder.addAction(
                buildMarkAsReadAction(
                    notificationId = notificationId,
                    sender = sender,
                    threadId = threadId,
                ),
            )
        } else {
            attachConfiguredNonOtpActions(
                builder = builder,
                actionSlotsConfig = actionSlotsConfig,
                notificationId = notificationId,
                channelId = channelId,
                sender = sender,
                displayTitle = displayTitle,
                threadId = threadId,
                subId = subId,
                messageUri = messageUri,
                suppressReplyAction = suppressReplyAction,
                allowGeneratedReplies = allowGeneratedReplies,
                smartReplyChoices = smartReplyChoices,
            )
        }

        return builder.build()
    }

    @Suppress("LongParameterList")
    private fun attachConfiguredNonOtpActions(
        builder: NotificationCompat.Builder,
        actionSlotsConfig: NotificationActionSlotsConfig,
        notificationId: Int,
        channelId: String,
        sender: String,
        displayTitle: String,
        threadId: Long?,
        subId: Int,
        messageUri: Uri?,
        suppressReplyAction: Boolean,
        allowGeneratedReplies: Boolean,
        smartReplyChoices: List<String>,
    ) {
        val normalized = actionSlotsConfig.normalize()
        val attached = LinkedHashSet<NotificationActionSlotOption>(NotificationActionSlotsConfig.MAX_SLOTS)
        for (slotAction in normalized.orderedSlots) {
            if (attached.size >= NotificationActionSlotsConfig.MAX_SLOTS) break
            if (slotAction == NotificationActionSlotOption.NONE || slotAction in attached) continue
            val builtAction =
                buildConfiguredSlotAction(
                    slotAction = slotAction,
                    normalized = normalized,
                    notificationId = notificationId,
                    channelId = channelId,
                    sender = sender,
                    displayTitle = displayTitle,
                    threadId = threadId,
                    subId = subId,
                    messageUri = messageUri,
                    suppressReplyAction = suppressReplyAction,
                    allowGeneratedReplies = allowGeneratedReplies,
                    smartReplyChoices = smartReplyChoices,
                )
            if (builtAction != null) {
                builder.addAction(builtAction)
                attached.add(slotAction)
            }
        }
        val canAttachLegacyDefaultBlockFallback =
            normalized.isDefaultSlots &&
                attached.size < NotificationActionSlotsConfig.MAX_SLOTS &&
                NotificationActionSlotOption.BLOCK_SENDER !in attached &&
                channelId != NotificationChannelRouter.CHANNEL_OTP &&
                sender.isNotBlank()
        if (canAttachLegacyDefaultBlockFallback) {
            builder.addAction(
                buildBlockSenderAction(
                    notificationId = notificationId,
                    sender = sender,
                    threadId = threadId,
                ),
            )
        }
    }

    @Suppress("CyclomaticComplexMethod", "LongParameterList")
    private fun buildConfiguredSlotAction(
        slotAction: NotificationActionSlotOption,
        normalized: NotificationActionSlotsConfig,
        notificationId: Int,
        channelId: String,
        sender: String,
        displayTitle: String,
        threadId: Long?,
        subId: Int,
        messageUri: Uri?,
        suppressReplyAction: Boolean,
        allowGeneratedReplies: Boolean,
        smartReplyChoices: List<String>,
    ): NotificationCompat.Action? {
        val isNonOtpChannel = channelId != NotificationChannelRouter.CHANNEL_OTP
        val hasConversationTarget = sender.isNotBlank() || (threadId != null && threadId > 0L)
        return when (slotAction) {
            NotificationActionSlotOption.REPLY ->
                if (canAttachReplyAction(suppressReplyAction, channelId, sender)) {
                    buildReplyAction(
                        notificationId = notificationId,
                        sender = sender,
                        threadId = threadId,
                        subId = subId,
                        allowGeneratedReplies = allowGeneratedReplies,
                        smartReplyChoices = smartReplyChoices,
                    )
                } else {
                    null
                }
            NotificationActionSlotOption.MARK_AS_READ ->
                buildMarkAsReadAction(notificationId = notificationId, sender = sender, threadId = threadId)
            NotificationActionSlotOption.MUTE,
            NotificationActionSlotOption.SNOOZE,
            NotificationActionSlotOption.ARCHIVE,
            NotificationActionSlotOption.BLOCK_SENDER,
            ->
                buildNonOtpConversationSlotAction(
                    slotAction = slotAction,
                    normalized = normalized,
                    notificationId = notificationId,
                    isNonOtpChannel = isNonOtpChannel,
                    hasConversationTarget = hasConversationTarget,
                    sender = sender,
                    displayTitle = displayTitle,
                    threadId = threadId,
                    messageUri = messageUri,
                )
            NotificationActionSlotOption.DELETE ->
                messageUri?.let { uri ->
                    buildDeleteAction(
                        notificationId = notificationId,
                        sender = sender,
                        threadId = threadId,
                        messageUri = uri,
                    )
                }
            NotificationActionSlotOption.NONE -> null
        }
    }

    @Suppress("LongParameterList")
    private fun buildNonOtpConversationSlotAction(
        slotAction: NotificationActionSlotOption,
        normalized: NotificationActionSlotsConfig,
        notificationId: Int,
        isNonOtpChannel: Boolean,
        hasConversationTarget: Boolean,
        sender: String,
        displayTitle: String,
        threadId: Long?,
        messageUri: Uri?,
    ): NotificationCompat.Action? {
        if (!isNonOtpChannel) return null
        return when (slotAction) {
            NotificationActionSlotOption.MUTE ->
                if (hasConversationTarget) {
                    buildMuteConversationAction(
                        notificationId = notificationId,
                        sender = sender,
                        threadId = threadId,
                        muteDurationMillis = normalized.defaultMuteDuration.durationMillis,
                    )
                } else {
                    null
                }
            NotificationActionSlotOption.SNOOZE ->
                if (hasConversationTarget) {
                    buildSnoozeConversationAction(
                        notificationId = notificationId,
                        sender = sender,
                        displayTitle = displayTitle,
                        threadId = threadId,
                        messageUri = messageUri,
                        snoozeDuration = normalized.defaultSnoozeDuration,
                    )
                } else {
                    null
                }
            NotificationActionSlotOption.ARCHIVE ->
                if (hasConversationTarget) {
                    buildArchiveConversationAction(notificationId = notificationId, sender = sender, threadId = threadId)
                } else {
                    null
                }
            NotificationActionSlotOption.BLOCK_SENDER ->
                if (sender.isNotBlank()) {
                    buildBlockSenderAction(notificationId = notificationId, sender = sender, threadId = threadId)
                } else {
                    null
                }
            else -> null
        }
    }

    @Suppress("LongParameterList")
    private fun attachConversationBubbleIfEligible(
        builder: NotificationCompat.Builder,
        allowBubble: Boolean,
        otpCode: String?,
        sender: String,
        displayTitle: String,
        threadId: Long?,
        notificationId: Int,
        previewPrivacyMode: NotificationPreviewPrivacyMode,
    ) {
        val hasValidTarget = sender.isNotBlank() || (threadId != null && threadId > 0L)
        if (!allowBubble || otpCode != null || !hasValidTarget) return
        if (previewPrivacyMode.hidesMessageContent) {
            return
        }
        val shortcutId =
            ConversationBubbleSupport.shortcutIdForConversation(
                threadId = threadId,
                sender = sender,
            ) ?: return
        val conversationPerson =
            Person
                .Builder()
                .setName(displayTitle)
                .setKey(
                    sender.ifBlank {
                        threadId?.takeIf { it > 0L }?.let { "thread:$it" } ?: displayTitle
                    },
                ).build()
        ConversationBubbleSupport.publishConversationShortcut(
            context = context,
            shortcutId = shortcutId,
            sender = sender,
            displayTitle = displayTitle,
            senderPerson = conversationPerson,
            threadId = threadId,
        )
        builder.setShortcutId(shortcutId)
        builder.setBubbleMetadata(
            ConversationBubbleSupport.buildBubbleMetadata(
                context = context,
                notificationId = notificationId,
                sender = sender,
                threadId = threadId,
            ),
        )
    }

    private fun isDirectBootLocked(): Boolean {
        val userManager = context.getSystemService(UserManager::class.java)
        return userManager != null && !userManager.isUserUnlocked
    }

    private fun collectActiveGroupChildren(manager: NotificationManager?): List<StatusBarNotification> {
        if (manager == null) return emptyList()
        return runCatching {
            manager.activeNotifications.filter { sbn ->
                sbn.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID &&
                    sbn.id != NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID &&
                    sbn.notification.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES
            }
        }.getOrDefault(emptyList())
    }

    private fun collectTrackedGroupSummarySnapshots(): List<GroupSummaryThreadSnapshot> {
        val snapshots = ArrayList<GroupSummaryThreadSnapshot>(threadStates.size + senderOnlySummaryStates.size)
        for ((notificationId, state) in threadStates.entries) {
            val latestEntry = state.messages.lastOrNull()
            val displayTitle =
                state.senderDisplayName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: latestEntry?.senderName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: state.sender.trim()
            snapshots +=
                GroupSummaryThreadSnapshot(
                    notificationId = notificationId,
                    threadId = state.threadId,
                    sender = state.sender,
                    displayTitle = displayTitle,
                    latestPreviewText = latestEntry?.text.orEmpty(),
                    messageCount = state.messages.size.coerceAtLeast(1),
                    latestTimestampMs = latestEntry?.timestampMs ?: 0L,
                )
        }
        for ((notificationId, state) in senderOnlySummaryStates.entries) {
            if (threadStates.containsKey(notificationId)) continue
            snapshots +=
                GroupSummaryThreadSnapshot(
                    notificationId = notificationId,
                    threadId = state.threadId,
                    sender = state.sender,
                    displayTitle = state.displayTitle,
                    latestPreviewText = "",
                    messageCount = state.messageCount.coerceAtLeast(1),
                    latestTimestampMs = state.latestTimestampMs,
                )
        }
        return snapshots
    }

    private fun postGroupSummaryNotification(
        channelId: String,
        previewPrivacyMode: NotificationPreviewPrivacyMode = lastGroupSummaryPrivacyMode,
        activeChildIdsOverride: Set<Int>? = null,
    ) {
        lastGroupSummaryChannelId = channelId
        lastGroupSummaryPrivacyMode = previewPrivacyMode
        val activeChildIds =
            activeChildIdsOverride
                ?: collectActiveGroupChildren(context.getSystemService(NotificationManager::class.java))
                    .mapTo(LinkedHashSet()) { it.id }
        val presentation =
            GroupSummaryNotificationSupport.buildPresentation(
                context = context,
                activeChildIds = activeChildIds,
                trackedSnapshots = collectTrackedGroupSummarySnapshots(),
                previewPrivacyMode = previewPrivacyMode,
                isLocked = isDirectBootLocked() || isWholeAppLocked(),
            )
        val redactedSummaryText = context.getString(R.string.notification_group_summary_text)
        val publicRedacted =
            buildRedactedPublicNotification(
                channelId = channelId,
                redactedText = redactedSummaryText,
            )
        val inboxStyle =
            NotificationCompat
                .InboxStyle()
                .setSummaryText(presentation.summaryText)
                .also { style ->
                    for (line in presentation.inboxLines) {
                        style.addLine(line)
                    }
                }
        val summary =
            NotificationCompat
                .Builder(context, channelId)
                .setSmallIcon(android.R.drawable.sym_action_chat)
                .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
                .setContentText(presentation.summaryText)
                .setStyle(inboxStyle)
                .setGroup(NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES)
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
                    presentation.markAllPayload?.let { payload ->
                        addAction(buildMarkAllAsReadAction(payload))
                    }
                }.build()

        postSafely(NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID, summary)
    }

    private fun buildMarkAllAsReadAction(payload: GroupSummaryMarkAllPayload): NotificationCompat.Action {
        val markAllIntent =
            Intent(NotificationActionContract.ACTION_MARK_ALL_AS_READ).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_MARK_ALL_THREAD_IDS, payload.threadIds)
                putExtra(NotificationActionContract.EXTRA_MARK_ALL_SENDERS, payload.senders)
                putExtra(NotificationActionContract.EXTRA_MARK_ALL_NOTIFICATION_IDS, payload.notificationIds)
            }
        val markAllPendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(
                    NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID,
                    ACTION_SALT_MARK_ALL_READ,
                ),
                markAllIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_view,
                context.getString(R.string.notification_action_mark_all_as_read),
                markAllPendingIntent,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildRetryFailedSmsAction(
        notificationId: Int,
        messageUri: Uri,
        sender: String,
        threadId: Long?,
    ): NotificationCompat.Action {
        val retryIntent =
            Intent(NotificationActionContract.ACTION_RETRY_FAILED_SMS).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, messageUri.toString())
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
            }
        val retryPendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_RETRY_FAILED_SMS),
                retryIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_popup_sync,
                context.getString(R.string.notification_action_retry),
                retryPendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    private fun canAttachReplyAction(
        suppressReplyAction: Boolean,
        channelId: String,
        sender: String,
    ): Boolean = !suppressReplyAction && channelId != NotificationChannelRouter.CHANNEL_OTP && sender.isNotBlank()

    @Suppress("LongParameterList")
    private fun resolveSmartReplyChoices(
        channelId: String,
        sender: String,
        body: String,
        category: SmsCategory?,
        otpCode: String?,
        smartRepliesEnabled: Boolean,
        isScamFlagged: Boolean,
    ): List<String> {
        if (!smartRepliesEnabled || isScamFlagged || otpCode != null) {
            return emptyList()
        }
        if (channelId != NotificationChannelRouter.CHANNEL_PERSONAL) {
            return emptyList()
        }
        if (category != null && category != SmsCategory.PERSONAL) {
            return emptyList()
        }
        return smartReplyGenerator.generateReplies(
            SmartReplyContext(
                body = body,
                sender = sender,
                category = category,
                isScamFlagged = false,
                isOtp = false,
            ),
        )
    }

    @Suppress("LongParameterList")
    private fun buildReplyAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
        subId: Int,
        allowGeneratedReplies: Boolean = false,
        smartReplyChoices: List<String> = emptyList(),
    ): NotificationCompat.Action {
        val replyLabel = context.getString(R.string.notification_action_reply)
        val remoteInput =
            RemoteInput
                .Builder(NotificationActionContract.KEY_TEXT_REPLY)
                .setLabel(replyLabel)
                .apply {
                    if (smartReplyChoices.isNotEmpty()) {
                        setChoices(
                            smartReplyChoices
                                .take(SmartReplyContext.MAX_SUGGESTIONS)
                                .toTypedArray(),
                        )
                    }
                }.build()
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
        val replyPendingIntent =
            requireNotNull(
                PendingIntentCompat.getBroadcast(
                    context,
                    NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_REPLY),
                    replyIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT,
                    true,
                ),
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_send,
                replyLabel,
                replyPendingIntent,
            ).addRemoteInput(remoteInput)
            .setAllowGeneratedReplies(allowGeneratedReplies)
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
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_MARK_READ),
                markReadIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_view,
                context.getString(R.string.notification_action_mark_as_read),
                markReadPendingIntent,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MARK_AS_READ)
            .setShowsUserInterface(false)
            .build()
    }

    @Suppress("LongParameterList")
    private fun buildCopyOtpAction(
        notificationId: Int,
        otpCode: String,
        sender: String,
        threadId: Long?,
        clipboardAutoClearSeconds: Int = NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
        receivedAtEpochMs: Long? = null,
        expiresAtEpochMs: Long? = null,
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
                putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, clipboardAutoClearSeconds)
                receivedAtEpochMs?.let {
                    putExtra(NotificationActionContract.EXTRA_OTP_RECEIVED_AT_EPOCH_MS, it)
                }
                expiresAtEpochMs?.let {
                    putExtra(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS, it)
                }
            }
        val copyPendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_COPY_OTP),
                copyIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_save,
                context.getString(R.string.notification_action_copy_otp),
                copyPendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    @Suppress("LongParameterList")
    private fun buildCopyAndDeleteOtpAction(
        notificationId: Int,
        otpCode: String,
        sender: String,
        threadId: Long?,
        messageUri: Uri?,
        clipboardAutoClearSeconds: Int = NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
        receivedAtEpochMs: Long? = null,
        expiresAtEpochMs: Long? = null,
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
                putExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, clipboardAutoClearSeconds)
                receivedAtEpochMs?.let {
                    putExtra(NotificationActionContract.EXTRA_OTP_RECEIVED_AT_EPOCH_MS, it)
                }
                expiresAtEpochMs?.let {
                    putExtra(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS, it)
                }
                messageUri?.toString()?.let { uriString ->
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, uriString)
                }
            }
        val copyAndDeletePendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_COPY_AND_DELETE_OTP),
                copyAndDeleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_delete,
                context.getString(R.string.notification_action_copy_and_delete),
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
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_BLOCK_SENDER),
                blockIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_close_clear_cancel,
                context.getString(R.string.notification_action_block_sender),
                blockPendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    private fun buildDeleteAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
        messageUri: Uri,
    ): NotificationCompat.Action {
        val deleteIntent =
            Intent(NotificationActionContract.ACTION_DELETE).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, messageUri.toString())
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val deletePendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_DELETE),
                deleteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_delete,
                context.getString(R.string.notification_action_delete),
                deletePendingIntent,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_DELETE)
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildMuteConversationAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
        muteDurationMillis: Long,
    ): NotificationCompat.Action {
        val effectiveMuteDurationMillis =
            NotificationActionContract.resolveShadeMuteDurationMillis(muteDurationMillis)
        val muteIntent =
            Intent(NotificationActionContract.ACTION_MUTE_CONVERSATION).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(
                    NotificationActionContract.EXTRA_MUTE_DURATION_MILLIS,
                    effectiveMuteDurationMillis,
                )
            }
        val mutePendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_MUTE_CONVERSATION),
                muteIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val actionLabel =
            formatMuteActionLabel(
                context = context,
                muteDurationMillis = effectiveMuteDurationMillis,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_lock_silent_mode,
                actionLabel,
                mutePendingIntent,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_MUTE)
            .setShowsUserInterface(false)
            .build()
    }

    @Suppress("LongParameterList")
    private fun buildSnoozeConversationAction(
        notificationId: Int,
        sender: String,
        displayTitle: String? = null,
        threadId: Long?,
        messageUri: Uri? = null,
        snoozeDuration: NotificationShadeSnoozeDuration = NotificationShadeSnoozeDuration.DEFAULT,
    ): NotificationCompat.Action {
        val effectiveDurationMillis =
            NotificationActionContract.resolveSnoozeDurationMillis(snoozeDuration.durationMillis)
        val trimmedDisplayTitle = displayTitle?.trim()?.takeIf { it.isNotEmpty() }
        val snoozeIntent =
            Intent(NotificationActionContract.ACTION_SNOOZE_CONVERSATION).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                if (trimmedDisplayTitle != null) {
                    putExtra(NotificationActionContract.EXTRA_DISPLAY_TITLE, trimmedDisplayTitle)
                }
                if (messageUri != null) {
                    putExtra(NotificationActionContract.EXTRA_MESSAGE_URI, messageUri.toString())
                }
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(
                    NotificationActionContract.EXTRA_SNOOZE_DURATION_MILLIS,
                    effectiveDurationMillis,
                )
            }
        val snoozePendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_SNOOZE_CONVERSATION),
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        val actionLabel =
            formatSnoozeActionLabel(
                context = context,
                snoozeDurationMillis = effectiveDurationMillis,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_popup_reminder,
                actionLabel,
                snoozePendingIntent,
            ).setShowsUserInterface(false)
            .build()
    }

    private fun buildArchiveConversationAction(
        notificationId: Int,
        sender: String,
        threadId: Long?,
    ): NotificationCompat.Action {
        val archiveIntent =
            Intent(NotificationActionContract.ACTION_ARCHIVE_CONVERSATION).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId ?: -1L)
                putExtra(NotificationActionContract.EXTRA_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val archivePendingIntent =
            PendingIntent.getBroadcast(
                context,
                NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_ARCHIVE_CONVERSATION),
                archiveIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        return NotificationCompat.Action
            .Builder(
                android.R.drawable.ic_menu_save,
                context.getString(R.string.notification_action_archive),
                archivePendingIntent,
            ).setSemanticAction(NotificationCompat.Action.SEMANTIC_ACTION_ARCHIVE)
            .setShowsUserInterface(false)
            .build()
    }

    private fun buildDismissNotificationPendingIntent(notificationId: Int): PendingIntent {
        val dismissIntent =
            Intent(NotificationActionContract.ACTION_DISMISS_NOTIFICATION).apply {
                component =
                    ComponentName(
                        context.packageName,
                        NotificationActionContract.ACTION_RECEIVER_CLASS_NAME,
                    )
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        return PendingIntent.getBroadcast(
            context,
            NotificationChannelSupport.requestCodeForAction(notificationId, ACTION_SALT_DISMISS_NOTIFICATION),
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun pruneInactiveThreadStates() {
        if (threadStates.isEmpty()) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        val activeIds =
            runCatching {
                manager.activeNotifications.mapTo(HashSet()) { it.id }
            }.getOrNull() ?: return
        for (id in threadStates.keys.toList()) {
            if (id !in activeIds) {
                removeAndReleaseThreadState(id)
            }
        }
    }

    @Suppress("LongParameterList")
    private fun recordThreadMessage(
        notificationId: Int,
        channelId: String,
        baseChannelId: String = channelId,
        sender: String,
        senderDisplayName: String? = null,
        threadId: Long?,
        subId: Int,
        entry: ThreadMessageEntry,
        isScamOrPhishing: Boolean = false,
        isGroupThread: Boolean = false,
        isMms: Boolean = false,
        silentOverride: Boolean = false,
    ): List<ThreadMessageEntry> {
        pruneInactiveThreadStates()
        var evictedMessages: List<ThreadMessageEntry> = emptyList()
        val state =
            threadStates.compute(notificationId) { _, existing ->
                val combined = existing?.messages.orEmpty() + entry
                evictedMessages =
                    if (combined.size > MAX_THREAD_HISTORY_MESSAGES) {
                        combined.dropLast(MAX_THREAD_HISTORY_MESSAGES)
                    } else {
                        emptyList()
                    }
                val updatedMessages = combined.takeLast(MAX_THREAD_HISTORY_MESSAGES)
                existing?.copy(
                    channelId = channelId,
                    baseChannelId = baseChannelId,
                    sender = sender.ifBlank { existing.sender },
                    senderDisplayName = senderDisplayName?.takeIf { it.isNotBlank() } ?: existing.senderDisplayName,
                    threadId = threadId?.takeIf { it > 0L } ?: existing.threadId,
                    subId = if (subId >= 0) subId else existing.subId,
                    messages = updatedMessages,
                    isScamOrPhishing = existing.isScamOrPhishing || isScamOrPhishing,
                    isGroupThread = existing.isGroupThread || isGroupThread,
                    isMms = isMms,
                    silentOverride = silentOverride,
                ) ?: ThreadNotificationState(
                    channelId = channelId,
                    baseChannelId = baseChannelId,
                    sender = sender,
                    senderDisplayName = senderDisplayName?.takeIf { it.isNotBlank() },
                    threadId = threadId?.takeIf { it > 0L },
                    subId = subId,
                    messages = updatedMessages,
                    isScamOrPhishing = isScamOrPhishing,
                    isGroupThread = isGroupThread,
                    isMms = isMms,
                    silentOverride = silentOverride,
                )
            }
        releaseThumbnailsForMessages(evictedMessages)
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
    ): PendingIntent? =
        NotificationLaunchIntentSupport.buildLaunchPendingIntent(
            context = context,
            requestCode = requestCode,
        ) {
            if (!sender.isNullOrBlank()) {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, sender)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, threadId ?: -1L)
            }
        }

    private fun resolveRoutingStores(): NotificationRoutingStores? = routingStoresProvider?.let { runCatching { it.invoke() }.getOrNull() }

    private suspend fun isIncomingNotificationPermittedSuspend(
        threadId: Long?,
        sender: String?,
        messageUri: Uri?,
        messageBody: String? = null,
    ): Boolean {
        val filter = privacyFilterProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return false
        return runCatching {
            filter.shouldPostIncomingNotification(
                threadId = threadId,
                senderAddress = sender,
                providerMessageUri = messageUri?.toString(),
                messageBody = messageBody,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(false)
    }

    private suspend fun isFailedMessageNotificationPermittedSuspend(
        threadId: Long?,
        recipient: String?,
        messageUri: Uri?,
    ): Boolean {
        val filter = privacyFilterProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return false
        return runCatching {
            filter.shouldPostFailedMessageNotification(
                threadId = threadId,
                recipientAddress = recipient,
                providerMessageUri = messageUri?.toString(),
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(false)
    }

    private suspend fun isDiscreetVaultNotificationPermittedSuspend(
        threadId: Long?,
        sender: String?,
        messageUri: Uri?,
        messageBody: String? = null,
    ): Boolean {
        val filter = privacyFilterProvider?.let { runCatching { it.invoke() }.getOrNull() } ?: return false
        return runCatching {
            filter.shouldPostDiscreetVaultNotification(
                threadId = threadId,
                senderAddress = sender,
                providerMessageUri = messageUri?.toString(),
                messageBody = messageBody,
            )
        }.onFailure { throwable ->
            if (throwable is CancellationException) throw throwable
        }.getOrDefault(false)
    }

    private suspend fun resolveDiscreetVaultPreferencesSuspend(stores: NotificationRoutingStores?): DiscreetVaultNotificationPreferences {
        val store =
            discreetVaultPreferencesStoreProvider?.let { provider ->
                runCatching { provider.invoke() }.getOrNull()
            }
        return DiscreetVaultNotificationPreferencesResolver.resolveSuspend(
            preferencesStore = store,
            stores = stores,
        )
    }

    private fun resolveRepeatAlertScheduler(): RepeatingUnreadAlertScheduler =
        repeatAlertSchedulerProvider?.let { provider ->
            runCatching { provider.invoke() }.getOrNull()
        } ?: defaultRepeatAlertScheduler

    private suspend fun scheduleOrCancelRepeatingUnreadAlertSuspend(
        notificationId: Int,
        threadId: Long?,
        sender: String?,
        isEligible: Boolean,
        stores: NotificationRoutingStores?,
    ) {
        val scheduler = resolveRepeatAlertScheduler()
        if (!isEligible) {
            scheduler.cancelRepeat(notificationId)
            return
        }
        val config =
            RepeatingUnreadAlertPreferencesResolver.resolveEffectiveConfigSuspend(
                appMetadataDao = stores?.appMetadataDaoOrNull(),
                threadId = threadId,
                sender = sender,
            )
        if (!config.isEnabled) {
            scheduler.cancelRepeat(notificationId)
            return
        }
        scheduler.scheduleNextRepeat(
            notificationId = notificationId,
            threadId = threadId,
            attemptIndex = 1,
            maxRepeats = config.maxRepeats,
            intervalMinutes = config.intervalMinutes,
        )
    }

    @Suppress("ReturnCount")
    private suspend fun isThreadStillUnreadForRepeatSuspend(
        notificationId: Int,
        threadId: Long?,
        sender: String?,
        stores: NotificationRoutingStores?,
    ): Boolean {
        val checker = unreadThreadChecker
        if (checker != null) {
            val customResult =
                runCatching { checker.invoke(threadId, sender) }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrNull()
            if (customResult != null) return customResult
        }
        val summaryDao = stores?.inboxThreadSummaryDaoOrNull()
        if (summaryDao != null) {
            val normalizedSender = sender?.trim().orEmpty()
            val match =
                runCatching {
                    val byThreadId =
                        if (threadId != null && threadId > 0L) {
                            summaryDao.findUnreadStatusByThreadId(threadId)
                        } else {
                            null
                        }
                    byThreadId
                        ?: if (normalizedSender.isNotEmpty()) {
                            summaryDao.findUnreadStatusBySenderAddress(normalizedSender)
                        } else {
                            null
                        }
                }.onFailure { throwable ->
                    if (throwable is CancellationException) throw throwable
                }.getOrNull()
            if (match != null) {
                return match.unreadCount > 0 || !match.latestMessageIsRead
            }
        }
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        return runCatching {
            manager.activeNotifications.any { it.id == notificationId }
        }.getOrDefault(false)
    }

    private fun buildDiscreetVaultNotification(displayLabel: String): Notification {
        val builder =
            NotificationCompat
                .Builder(context, NotificationChannelRouter.CHANNEL_VAULT_DISCREET)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(AppBrandConfig.DEFAULT_APP_NAME)
                .setContentText(displayLabel)
                .setVisibility(NotificationCompat.VISIBILITY_SECRET)
                .setOnlyAlertOnce(true)
                .setSilent(true)
                .setAutoCancel(true)
                .setNumber(0)

        NotificationLaunchIntentSupport
            .buildDestinationLaunchPendingIntent(
                context = context,
                requestCode = NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID,
                destination = NotificationActionContract.DESTINATION_VAULT_DISCREET,
            )?.let { builder.setContentIntent(it) }
        return builder.build()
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

    private fun notificationIdFor(
        uri: Uri?,
        prefix: String,
    ): Int {
        val key = "$prefix:${uri?.toString() ?: System.nanoTime()}"
        return (key.hashCode() and THREAD_ID_HASH_MASK) + THREAD_ID_OFFSET
    }

    companion object {
        private const val SYSTEM_UI_PACKAGE_NAME = "com.android.systemui"
        private const val MAX_THREAD_HISTORY_MESSAGES = 20
        private const val THREAD_ID_HASH_MASK = 0x3FFFFFFF
        private const val THREAD_ID_OFFSET = 1000
        private const val ACTION_SALT_REPLY = 1
        private const val ACTION_SALT_MARK_READ = 2
        private const val ACTION_SALT_COPY_OTP = 3
        private const val ACTION_SALT_COPY_AND_DELETE_OTP = 4
        private const val ACTION_SALT_BLOCK_SENDER = 5
        private const val ACTION_SALT_DELETE = 6
        private const val ACTION_SALT_MUTE_CONVERSATION = 7
        private const val ACTION_SALT_ARCHIVE_CONVERSATION = 8
        private const val ACTION_SALT_DISMISS_NOTIFICATION = 9
        private const val ACTION_SALT_SNOOZE_CONVERSATION = 10
        private const val ACTION_SALT_RETRY_FAILED_SMS = 11
        private const val ACTION_SALT_MARK_ALL_READ = 12
        private const val MIN_DUAL_SIM_SUBSCRIPTIONS = 2
        private val NOTIFICATION_ACTION_SLOT_KEYS =
            listOf(
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_1,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_2,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_ACTION_SLOT_3,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_MUTE_DURATION,
                NotificationActionContract.METADATA_KEY_NOTIFICATION_SHADE_SNOOZE_DURATION,
            )
        private val MESSAGE_NOTIFICATION_CHANNEL_IDS =
            setOf(
                NotificationChannelRouter.CHANNEL_PERSONAL,
                NotificationChannelRouter.CHANNEL_TRANSACTIONS,
                NotificationChannelRouter.CHANNEL_OTP,
                NotificationChannelRouter.CHANNEL_PROMOTIONS,
                NotificationChannelRouter.CHANNEL_FAILED,
                NotificationChannelRouter.CHANNEL_BUDGET_ALERTS,
                NotificationChannelRouter.CHANNEL_VAULT_DISCREET,
                ScheduleNotificationHelper.CHANNEL_REMINDERS,
                ScheduleNotificationHelper.CHANNEL_BILLS,
                ScheduleNotificationHelper.CHANNEL_SCHEDULED_MESSAGES,
            )

        private fun wipeNotificationState(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java)
            runCatching { manager?.cancel(NotificationActionContract.DISCREET_VAULT_NOTIFICATION_ID) }
            runCatching { manager?.cancelAll() }
            WorkManagerRepeatingUnreadAlertScheduler.cancelAllRepeats(context)
            PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context)
            ConversationBubbleSupport.clearConversationShortcuts(context)
            runCatching {
                val prefs =
                    context.getSharedPreferences(
                        NotificationActionContract.SECURITY_PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                if (prefs.contains(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)) {
                    prefs.edit(commit = true) {
                        remove(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)
                    }
                }
            }
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class NotificationsModule {
    @Binds
    @Singleton
    abstract fun bindSmsNotificationDispatcher(impl: AndroidSmsNotificationDispatcher): SmsNotificationDispatcher

    @Binds
    @Singleton
    abstract fun bindNotificationPreviewPreferencesStore(
        impl: AppMetadataNotificationPreviewPreferencesStore,
    ): NotificationPreviewPreferencesStore

    @Binds
    @Singleton
    abstract fun bindDiscreetVaultNotificationPreferencesStore(
        impl: AppMetadataDiscreetVaultNotificationPreferencesStore,
    ): DiscreetVaultNotificationPreferencesStore

    @Binds
    @Singleton
    abstract fun bindRepeatingUnreadAlertScheduler(impl: WorkManagerRepeatingUnreadAlertScheduler): RepeatingUnreadAlertScheduler

    @Binds
    @Singleton
    abstract fun bindQuietHoursPreferencesStore(impl: AppMetadataQuietHoursPreferencesStore): QuietHoursPreferencesStore
}
