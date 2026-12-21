package com.mysmsapp.privatesms

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.core.util.Consumer
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject

/**
 * Lightweight embedded activity for Android conversation Bubbles (`android:allowEmbedded="true"`,
 * `android:resizeableActivity="true"`, `android:documentLaunchMode="always"`).
 *
 * Strictly enforces Whole-App Lock gating, inactivity timeout and coordinated background locking,
 * and `FLAG_SECURE` screen protection (during hydration, when Whole-App Lock or whole-app
 * `FLAG_SECURE` is active, or when displaying OTPs), and safely finishes if launched without
 * a valid conversation target.
 */
@AndroidEntryPoint
class BubbleConversationActivity : FragmentActivity() {
    @Inject
    lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject
    lateinit var vaultAuthSessionManager: Lazy<VaultAuthSessionManager>

    @Inject
    lateinit var financeAuthSessionManager: Lazy<FinanceAuthSessionManager>

    @Inject
    lateinit var smsNotificationDispatcher: Lazy<SmsNotificationDispatcher>

    @Inject
    lateinit var appSecurityPreferencesStore: Lazy<AppSecurityPreferencesStore>

    @Inject
    lateinit var vaultBiometricAuthenticator: VaultBiometricAuthenticator

    @Inject
    lateinit var backgroundInboxSorter: BackgroundInboxSorter

    @Inject
    lateinit var privateSmsDatabase: Lazy<PrivateSmsDatabase>

    @Inject
    lateinit var vaultTrashStateMachine: Lazy<VaultTrashStateMachine>

    @Inject
    lateinit var telephonySyncReconciler: Lazy<TelephonySyncReconciler>

    @Inject
    lateinit var smsBatchIngestor: Lazy<SqlCipherTelephonySmsBatchIngestor>

    @Inject
    lateinit var foregroundActivityTracker: AppForegroundActivityTracker

    private data class BubbleConversationTarget(
        val senderAddress: String,
        val threadId: Long,
    )

    private val conversationTarget = MutableStateFlow<BubbleConversationTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialTarget = extractBubbleTarget(intent)
        if (initialTarget == null) {
            finish()
            return
        }
        conversationTarget.value = initialTarget

        val newIntentListener =
            Consumer<Intent> { incomingIntent ->
                extractBubbleTarget(incomingIntent)?.let { updated ->
                    conversationTarget.value = updated
                }
            }
        addOnNewIntentListener(newIntentListener)

        setContent {
            BubbleConversationRoot()
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::vaultAuthSessionManager.isInitialized) {
            vaultAuthSessionManager.get().onAppUserInteraction()
        }
    }

    override fun onStop() {
        val shouldLock =
            if (::foregroundActivityTracker.isInitialized) {
                foregroundActivityTracker.shouldLockOnActivityStop(this)
            } else {
                !isChangingConfigurations
            }
        if (shouldLock) {
            lockAppSessionsOnBackground(
                vaultAuthSessionManager =
                    if (::vaultAuthSessionManager.isInitialized) vaultAuthSessionManager.get() else null,
                financeAuthSessionManager =
                    if (::financeAuthSessionManager.isInitialized) financeAuthSessionManager.get() else null,
                smsNotificationDispatcher =
                    if (::smsNotificationDispatcher.isInitialized) smsNotificationDispatcher.get() else null,
            )
        }
        super.onStop()
    }

    @Composable
    private fun BubbleConversationRoot() {
        val themeState by themePreferenceStore.themeState.collectAsStateWithLifecycle()
        val target by conversationTarget.collectAsStateWithLifecycle()
        val authSessionManager = remember { vaultAuthSessionManager.get() }
        val securityPreferencesStore = remember { appSecurityPreferencesStore.get() }
        val otpClipboardAutoClearSeconds by
            securityPreferencesStore.otpClipboardAutoClearSeconds.collectAsStateWithLifecycle()

        MySmsTheme(
            themePreference = themeState.themePreference,
            dynamicColor = themeState.dynamicColor,
        ) {
            BubbleConversationRootHost(
                authSessionManager = authSessionManager,
                securityPreferencesStore = securityPreferencesStore,
                biometricAuthenticator = vaultBiometricAuthenticator,
                hasTarget = target != null,
            ) { isLocked ->
                val resolvedTarget = target ?: return@BubbleConversationRootHost
                val actions =
                    remember(resolvedTarget, otpClipboardAutoClearSeconds) {
                        createBubbleConversationHostActions(
                            target = resolvedTarget,
                            authSessionManager = authSessionManager,
                            otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                        )
                    }
                BubbleConversationContent(
                    senderAddress = resolvedTarget.senderAddress,
                    threadId = resolvedTarget.threadId,
                    isAppLocked = isLocked,
                    actions = actions,
                )
            }
        }
    }

    private fun createBubbleConversationHostActions(
        target: BubbleConversationTarget,
        authSessionManager: VaultAuthSessionManager,
        otpClipboardAutoClearSeconds: Int,
    ): BubbleConversationHostActions =
        BubbleConversationHostActions(
            onClose = ::finish,
            onRefreshInbox = backgroundInboxSorter::refreshInboxIfAuthorized,
            onReconcilePassbook = { smsIds ->
                runCatching {
                    smsBatchIngestor.get().reconcilePassbookForSmsIds(smsIds)
                }
            },
            onCopyOtp = { otpCode ->
                SensitiveClipboardCopier.copyOtp(
                    context = this,
                    otpCode = otpCode,
                    autoClearDelaySeconds = otpClipboardAutoClearSeconds,
                )
                getString(R.string.inbox_feedback_code_copied)
            },
            onCopyMessage = { messageBody, isOtp ->
                copyBubbleMessageWithFeedback(this, messageBody, isOtp, otpClipboardAutoClearSeconds)
            },
            onMoveMessagesToTrashBatch = ::moveMessagesToTrashBatch,
            onRestoreTrashedMessages = ::restoreTrashedMessages,
            onTransitionSenderInVaultTrash = { moveToTrash ->
                transitionSenderInVaultTrash(target.senderAddress, target.threadId, moveToTrash)
            },
            isVaultPinConfigured = { authSessionManager.isPinConfigured.value },
            onHandoffVaultPinSetup = {
                startBubbleMainActivityHandoff(
                    this,
                    BubbleMainActivityHandoff.createVaultPinSetupForConversationIntent(
                        context = this,
                        senderAddress = target.senderAddress,
                        threadId = target.threadId,
                    ),
                )
            },
            onHandoffForward = { body, attachmentUris ->
                startBubbleMainActivityHandoff(
                    this,
                    BubbleMainActivityHandoff.createForwardIntent(this, body, attachmentUris),
                )
            },
            onHandoffBlocking = { sender, reportBody, openReport ->
                startBubbleMainActivityHandoff(
                    this,
                    BubbleMainActivityHandoff.createBlockingIntent(this, sender, reportBody, openReport),
                )
            },
            onHandoffScheduler = {
                startBubbleMainActivityHandoff(this, BubbleMainActivityHandoff.createSchedulerIntent(this))
            },
            onHandoffMessageParticipant = { participantAddress ->
                handoffMessageParticipant(target.threadId, participantAddress)
            },
            onOpenSystemNotificationSettings = { openBubbleSystemNotificationSettings(this) },
        )

    private suspend fun handoffMessageParticipant(
        currentThreadId: Long,
        participantAddress: String,
    ) {
        val existingThreadId =
            withContext(Dispatchers.IO) {
                findExistingOneToOneThreadId(
                    participantAddress = participantAddress,
                    excludeThreadId = currentThreadId,
                    cachedThreads = backgroundInboxSorter.threads.value,
                    boundedMessageQueryDao = privateSmsDatabase.get().boundedMessageQueryDao(),
                )
            }
        val handoffIntent =
            if (existingThreadId != null && existingThreadId > 0L) {
                BubbleMainActivityHandoff.createConversationIntent(this, participantAddress, existingThreadId)
            } else {
                BubbleMainActivityHandoff.createComposeToRecipientIntent(this, participantAddress)
            }
        startBubbleMainActivityHandoff(this, handoffIntent)
    }

    private suspend fun moveMessagesToTrashBatch(messageIds: List<String>): Map<String, List<Long>> {
        if (messageIds.isEmpty()) return emptyMap()
        val resolvedByMessageId =
            resolveBatchMessageMetaIdsForTrash(
                messageIds = messageIds,
                vaultTrashDao = privateSmsDatabase.get().vaultTrashDao(),
                reconcileSingleUri = { uri ->
                    telephonySyncReconciler.get().reconcileWithProvider(triggeredUri = uri)
                },
            )
        val allMetaIds = resolvedByMessageId.values.distinct()
        if (allMetaIds.isEmpty()) return emptyMap()
        val moved =
            runCatchingNonCancellation {
                vaultTrashStateMachine.get().moveToTrash(allMetaIds)
                true
            }.getOrDefault(false)
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return if (moved) {
            resolvedByMessageId.mapValues { (_, metaId) -> listOf(metaId) }
        } else {
            emptyMap()
        }
    }

    private suspend fun restoreTrashedMessages(
        messageIds: List<String>,
        trashedMetaIdsByMessageId: MutableMap<String, Deferred<List<Long>>>,
    ): List<Long> {
        val vaultTrashDao = privateSmsDatabase.get().vaultTrashDao()
        val inFlightDeferreds =
            buildMap {
                for (messageId in messageIds) {
                    trashedMetaIdsByMessageId.remove(messageId)?.let { put(messageId, it) }
                }
            }
        val allIdsToRestore =
            resolveBatchTrashedMetaIdsForUndo(
                messageIds = messageIds,
                inFlightTrashDeferreds = inFlightDeferreds,
                vaultTrashDao = vaultTrashDao,
            )
        if (allIdsToRestore.isNotEmpty()) {
            runCatchingNonCancellation {
                vaultTrashStateMachine.get().restoreFromTrash(allIdsToRestore)
            }
            backgroundInboxSorter.refreshInboxIfAuthorized()
        }
        return allIdsToRestore
    }

    private suspend fun transitionSenderInVaultTrash(
        senderAddress: String,
        threadId: Long,
        moveToTrash: Boolean,
    ): List<Long> {
        val normalized = senderAddress.trim()
        if (threadId <= 0L && normalized.isEmpty()) return emptyList()
        val matchingIds =
            resolveConversationMetaIdsBounded(
                boundedMessageQueryDao = privateSmsDatabase.get().boundedMessageQueryDao(),
                senderAddress = normalized,
                threadId = threadId,
                reconcileFull = { telephonySyncReconciler.get().reconcileWithProvider() },
            )
        val transitioned =
            if (matchingIds.isNotEmpty()) {
                runCatchingNonCancellation {
                    if (moveToTrash) {
                        vaultTrashStateMachine.get().moveToTrash(matchingIds)
                    } else {
                        vaultTrashStateMachine.get().lockToVault(matchingIds)
                    }
                    matchingIds
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return transitioned
    }

    internal companion object {
        internal fun extractSenderAndThreadId(source: Intent?): Pair<String, Long>? {
            if (source == null) return null
            val sender =
                source
                    .getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER)
                    ?.trim()
                    .orEmpty()
            val threadId = source.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L)
            if (sender.isEmpty() && threadId <= 0L) return null
            return sender to threadId
        }
    }

    private fun extractBubbleTarget(source: Intent?): BubbleConversationTarget? =
        extractSenderAndThreadId(source)?.let { (sender, threadId) ->
            BubbleConversationTarget(
                senderAddress = sender,
                threadId = threadId,
            )
        }
}

private fun copyBubbleMessageWithFeedback(
    context: android.content.Context,
    messageBody: String,
    isOtp: Boolean,
    otpClipboardAutoClearSeconds: Int,
): String {
    copyConversationMessageToClipboard(
        context = context,
        label = context.getString(R.string.inbox_feedback_message_clipboard_label),
        messageBody = messageBody,
        isOtp = isOtp,
        otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
    )
    return if (isOtp) {
        context.getString(R.string.inbox_feedback_code_copied)
    } else {
        context.getString(R.string.inbox_feedback_message_copied)
    }
}

private fun openBubbleSystemNotificationSettings(context: android.content.Context) {
    runCatching {
        context.startActivity(
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            },
        )
    }
}

private fun startBubbleMainActivityHandoff(
    context: android.content.Context,
    intent: Intent,
) {
    runCatching { context.startActivity(intent) }
}

@Immutable
internal data class BubbleConversationHostActions(
    val onClose: () -> Unit,
    val onRefreshInbox: () -> Unit,
    val onReconcilePassbook: suspend (List<String>) -> Unit = {},
    val onCopyOtp: (otpCode: String) -> String,
    val onCopyMessage: (messageBody: String, isOtp: Boolean) -> String,
    val onMoveMessagesToTrashBatch: suspend (List<String>) -> Map<String, List<Long>>,
    val onRestoreTrashedMessages: suspend (List<String>, MutableMap<String, Deferred<List<Long>>>) -> List<Long>,
    val onTransitionSenderInVaultTrash: suspend (moveToTrash: Boolean) -> List<Long>,
    val isVaultPinConfigured: () -> Boolean,
    val onHandoffVaultPinSetup: () -> Unit,
    val onHandoffForward: (body: String, attachmentUris: List<String>) -> Unit,
    val onHandoffBlocking: (sender: String, reportBody: String?, openReport: Boolean) -> Unit,
    val onHandoffScheduler: () -> Unit,
    val onHandoffMessageParticipant: suspend (participantAddress: String) -> Unit,
    val onOpenSystemNotificationSettings: () -> Unit,
)

@Composable
internal fun BubbleConversationRootHost(
    authSessionManager: VaultAuthSessionManager,
    securityPreferencesStore: AppSecurityPreferencesStore,
    biometricAuthenticator: VaultBiometricAuthenticator,
    hasTarget: Boolean,
    conversationContent: @Composable (isLocked: Boolean) -> Unit,
) {
    AppLockSecurityGateHost(
        authSessionManager = authSessionManager,
        securityPreferencesStore = securityPreferencesStore,
        biometricAuthenticator = biometricAuthenticator,
        appName = AppBrandConfig.DEFAULT_APP_NAME,
        presentation = AppLockGatePresentation.REPLACE,
    ) { securityState ->
        if (hasTarget) {
            conversationContent(securityState.isGated)
        }
    }
}

@Composable
internal fun BubbleConversationContent(
    senderAddress: String,
    threadId: Long,
    isAppLocked: Boolean,
    actions: BubbleConversationHostActions,
    conversationViewModel: LiveConversationViewModel = hiltViewModel(),
) {
    val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val trashedMetaIdsByMessageId = remember(senderAddress, threadId) { ConcurrentHashMap<String, Deferred<List<Long>>>() }

    val phoneStatePermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            conversationViewModel.onSimPermissionResult(granted)
        }
    val mmsVisualMediaLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.PickVisualMedia(),
        ) { uri ->
            if (uri != null) {
                conversationViewModel.onAddAttachment(uri)
            }
        }
    val mmsDocumentLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { uri ->
            if (uri != null) {
                conversationViewModel.onAddAttachment(uri)
            }
        }

    ConversationSecurityBindingEffect(
        senderAddress = senderAddress,
        threadId = threadId,
        isAppLocked = isAppLocked,
        messages = conversationState.messages,
        onBindConversation = conversationViewModel::bindConversation,
        onMarkBoundThreadAsRead = conversationViewModel::markBoundThreadAsRead,
    )

    val latestSelectedItem by rememberUpdatedState(conversationState.selectedItem)

    val launchVisualMediaPicker: () -> Unit =
        remember(mmsVisualMediaLauncher) {
            {
                mmsVisualMediaLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                )
            }
        }

    val batchMoveToTrash: (List<EvaluatedSmsMessage>) -> Unit =
        remember(coroutineScope, actions, trashedMetaIdsByMessageId) {
            { messages ->
                val messageIds = messages.map { it.sms.messageId }
                val batchJob =
                    coroutineScope.async(Dispatchers.IO) {
                        actions.onMoveMessagesToTrashBatch(messageIds)
                    }
                messages.forEach { msg ->
                    trashedMetaIdsByMessageId[msg.sms.messageId] =
                        coroutineScope.async(Dispatchers.IO) {
                            batchJob.await()[msg.sms.messageId].orEmpty()
                        }
                }
            }
        }

    val onForwardMessage =
        remember(conversationViewModel, actions) {
            { msg: EvaluatedSmsMessage ->
                conversationViewModel.dismissSheet()
                actions.onHandoffForward(msg.sms.body, emptyList())
            }
        }
    val onForwardMessageWithAttachments =
        remember(conversationViewModel, actions) {
            { msg: EvaluatedSmsMessage, attachmentUris: List<String> ->
                conversationViewModel.dismissSheet()
                actions.onHandoffForward(msg.sms.body, attachmentUris)
            }
        }
    val onDeleteMessage =
        remember(conversationViewModel, coroutineScope, actions, trashedMetaIdsByMessageId) {
            { msg: EvaluatedSmsMessage ->
                conversationViewModel.dismissSheet()
                val trashJob =
                    coroutineScope.async(Dispatchers.IO) {
                        val movedIds = actions.onMoveMessagesToTrashBatch(listOf(msg.sms.messageId))[msg.sms.messageId].orEmpty()
                        conversationViewModel.refreshThreadAfterMutation()
                        movedIds
                    }
                trashedMetaIdsByMessageId[msg.sms.messageId] = trashJob
            }
        }
    val onUndoDeleteMessage =
        remember(conversationViewModel, coroutineScope, actions, trashedMetaIdsByMessageId) {
            { msg: EvaluatedSmsMessage ->
                coroutineScope.launch(Dispatchers.IO) {
                    val restored = actions.onRestoreTrashedMessages(listOf(msg.sms.messageId), trashedMetaIdsByMessageId)
                    if (restored.isNotEmpty()) {
                        conversationViewModel.refreshThreadAfterMutation()
                    }
                }
                Unit
            }
        }
    val onApplyScopedMove =
        remember(conversationViewModel, coroutineScope, actions) {
            {
                conversationViewModel.applyScopedMove {
                    val affectedSmsIds = conversationViewModel.currentThreadSmsIds()
                    coroutineScope.launch(Dispatchers.IO) {
                        actions.onReconcilePassbook(affectedSmsIds)
                    }
                    actions.onRefreshInbox()
                }
            }
        }
    val onJustThisMessageClick =
        remember(conversationViewModel, coroutineScope, actions) {
            {
                conversationViewModel.applyJustThisMessageMove {
                    val affectedSmsIds = conversationViewModel.currentThreadSmsIds()
                    coroutineScope.launch(Dispatchers.IO) {
                        actions.onReconcilePassbook(affectedSmsIds)
                    }
                    actions.onRefreshInbox()
                }
            }
        }
    val onDeleteActiveRule =
        remember(conversationViewModel, coroutineScope, actions) {
            { ruleId: String ->
                conversationViewModel.removeRule(ruleId) {
                    val affectedSmsIds = conversationViewModel.currentThreadSmsIds()
                    coroutineScope.launch(Dispatchers.IO) {
                        actions.onReconcilePassbook(affectedSmsIds)
                    }
                    actions.onRefreshInbox()
                }
            }
        }
    val onAttachDocumentClick =
        remember(mmsDocumentLauncher) {
            {
                mmsDocumentLauncher.launch(
                    arrayOf("audio/*", "text/x-vcard", "text/vcard", "application/pdf"),
                )
            }
        }
    val onConfirmSimPermissionRequest =
        remember(conversationViewModel, phoneStatePermissionLauncher) {
            {
                conversationViewModel.dismissSimPermissionRationale()
                phoneStatePermissionLauncher.launch(Manifest.permission.READ_PHONE_STATE)
            }
        }
    val onCopyOtp =
        remember(conversationViewModel, actions) {
            { otpCode: String ->
                val feedback = actions.onCopyOtp(otpCode)
                conversationViewModel.dismissSheet()
                conversationViewModel.showActionFeedback(feedback)
            }
        }
    val onCopyMessage =
        remember(conversationViewModel, actions) {
            { messageBody: String ->
                val isOtp =
                    latestSelectedItem?.let { selected ->
                        MessageLabel.OTP in selected.decision.labels
                    } == true ||
                        OtpCodeExtractor.isOtpMessage(messageBody)
                val feedback = actions.onCopyMessage(messageBody, isOtp)
                conversationViewModel.dismissSheet()
                conversationViewModel.showActionFeedback(feedback)
            }
        }
    val onBlockSender =
        remember(actions, senderAddress) {
            { actions.onHandoffBlocking(senderAddress, null, false) }
        }
    val onReportSpam1909 =
        remember(actions, senderAddress) {
            { actions.onHandoffBlocking(senderAddress, latestSelectedItem?.sms?.body, true) }
        }
    val onBlockSenderAddress =
        remember(actions, senderAddress) {
            { targetAddress: String ->
                val resolvedSender = targetAddress.trim().ifEmpty { senderAddress }
                actions.onHandoffBlocking(resolvedSender, null, false)
            }
        }
    val onReportSpam1909Address =
        remember(actions, senderAddress) {
            { targetAddress: String ->
                val resolvedSender = targetAddress.trim().ifEmpty { senderAddress }
                actions.onHandoffBlocking(resolvedSender, latestSelectedItem?.sms?.body, true)
            }
        }
    val onMessageParticipant =
        remember(conversationViewModel, coroutineScope, actions) {
            { participant: com.mysmsapp.privatesms.feature.inbox.GroupParticipantUiModel ->
                val targetAddress = participant.address.trim()
                if (targetAddress.isNotEmpty()) {
                    conversationViewModel.dismissSheet()
                    coroutineScope.launch {
                        actions.onHandoffMessageParticipant(targetAddress)
                    }
                }
            }
        }
    val onLockConversationToVault =
        remember(actions, coroutineScope) {
            {
                if (!actions.isVaultPinConfigured()) {
                    actions.onHandoffVaultPinSetup()
                } else {
                    coroutineScope.launch(Dispatchers.IO) {
                        actions.onTransitionSenderInVaultTrash(false)
                        withContext(Dispatchers.Main) {
                            actions.onClose()
                        }
                    }
                }
                Unit
            }
        }
    val onLockConversationToVaultResult: suspend () -> Result<Unit> =
        remember(actions) {
            {
                if (!actions.isVaultPinConfigured()) {
                    actions.onHandoffVaultPinSetup()
                    Result.success(Unit)
                } else {
                    runCatchingNonCancellation {
                        val lockedIds =
                            withContext(Dispatchers.IO) {
                                actions.onTransitionSenderInVaultTrash(false)
                            }
                        check(lockedIds.isNotEmpty())
                        actions.onClose()
                        Unit
                    }
                }
            }
        }
    val onMoveConversationToTrash =
        remember(actions, coroutineScope) {
            {
                coroutineScope.launch(Dispatchers.IO) {
                    actions.onTransitionSenderInVaultTrash(true)
                    withContext(Dispatchers.Main) {
                        actions.onClose()
                    }
                }
                Unit
            }
        }
    val onBatchDeleteSelected =
        remember(conversationViewModel, batchMoveToTrash) {
            { conversationViewModel.deleteSelectedMessages(batchMoveToTrash) }
        }
    val onUndoLastAction =
        remember(conversationViewModel, coroutineScope, actions, trashedMetaIdsByMessageId) {
            {
                conversationViewModel.undoLastAction { restoredMessages ->
                    coroutineScope.launch(Dispatchers.IO) {
                        val restored =
                            actions.onRestoreTrashedMessages(
                                restoredMessages.map { it.sms.messageId },
                                trashedMetaIdsByMessageId,
                            )
                        if (restored.isNotEmpty()) {
                            conversationViewModel.refreshThreadAfterMutation()
                        }
                    }
                }
            }
        }
    val onEmptySpam =
        remember(conversationViewModel, batchMoveToTrash) {
            { conversationViewModel.emptySpamMessages(batchMoveToTrash) }
        }

    ConversationMoveRuleScreen(
        state = conversationState,
        onBackClick = actions.onClose,
        onSelectMessage = conversationViewModel::openMessageActions,
        onLongPressMessage = conversationViewModel::openMessageActionBar,
        onForwardMessage = onForwardMessage,
        onForwardMessageWithAttachments = onForwardMessageWithAttachments,
        onToggleStarMessage = conversationViewModel::toggleStarMessage,
        onDeleteMessage = onDeleteMessage,
        onUndoDeleteMessage = onUndoDeleteMessage,
        onMoveSelectedMessage = conversationViewModel::openMoveRuleForSelectedMessage,
        onSelectDestination = conversationViewModel::selectDestination,
        onSelectScope = conversationViewModel::selectScope,
        onApplyScopedMove = onApplyScopedMove,
        onJustThisMessageClick = onJustThisMessageClick,
        onOpenWhyIsThisHere = conversationViewModel::openWhyIsThisHere,
        onEditRuleFromWhySheet = conversationViewModel::openEditRuleSheet,
        onDeleteActiveRule = onDeleteActiveRule,
        onDismissSheet = conversationViewModel::dismissSheet,
        onLoadOlderMessages = conversationViewModel::loadOlderMessages,
        onReplyDraftChanged = conversationViewModel::onReplyDraftChanged,
        onSendReply = conversationViewModel::onSendReply,
        onAttachClick = launchVisualMediaPicker,
        onAttachVisualMediaClick = launchVisualMediaPicker,
        onAttachDocumentClick = onAttachDocumentClick,
        onAddAttachments = conversationViewModel::onAddAttachments,
        onRemoveAttachment = conversationViewModel::onRemoveAttachment,
        onRetryMmsDownload = conversationViewModel::onRetryMmsDownload,
        onDismissMmsStatus = conversationViewModel::onDismissMmsStatus,
        onReportMmsStatus = conversationViewModel::onReportMmsStatus,
        onRetryFailedMessage = conversationViewModel::onRetryFailedMessage,
        onSelectSim = conversationViewModel::onSelectSim,
        onRequestSimPermissionRationale = conversationViewModel::onRequestSimPermissionRationale,
        onConfirmSimPermissionRequest = onConfirmSimPermissionRequest,
        onDismissSimPermissionRationale = conversationViewModel::dismissSimPermissionRationale,
        onCopyOtp = onCopyOtp,
        onCopyMessage = onCopyMessage,
        onOpenMoveAndSetRuleFromActions = conversationViewModel::openMoveAndSetRuleFromActions,
        onBlockSender = onBlockSender,
        onReportSpam1909 = onReportSpam1909,
        onBlockSenderAddress = onBlockSenderAddress,
        onReportSpam1909Address = onReportSpam1909Address,
        onMessageParticipant = onMessageParticipant,
        onSelectCustomFolder = conversationViewModel::selectCustomFolder,
        onDismissCustomFolderDialog = conversationViewModel::dismissCustomFolderDialog,
        onDismissActionFeedback = conversationViewModel::dismissActionFeedback,
        onLockConversationToVault = onLockConversationToVault,
        onLockConversationToVaultResult = onLockConversationToVaultResult,
        onMoveConversationToTrash = onMoveConversationToTrash,
        onOpenScheduleSheet = conversationViewModel::onOpenScheduleSheet,
        onDismissScheduleSheet = conversationViewModel::onDismissScheduleSheet,
        onSelectSchedulePreset = conversationViewModel::onSelectSchedulePreset,
        onAdjustCustomSchedule = conversationViewModel::onAdjustCustomSchedule,
        onConfirmScheduleReply = conversationViewModel::onConfirmScheduleReply,
        onDismissScheduleConfirmation = conversationViewModel::onDismissScheduleConfirmation,
        onOpenSchedulerClick = actions.onHandoffScheduler,
        onToggleSignatureEnabled = conversationViewModel::setSignatureEnabled,
        replyDraftStateFlow = conversationViewModel.replyDraftState,
        onOpenGroupParticipants = conversationViewModel::openGroupParticipantsSheet,
        onShowActionFeedback = conversationViewModel::showActionFeedback,
        onOpenThreadSearch = conversationViewModel::openThreadSearch,
        onCloseThreadSearch = conversationViewModel::closeThreadSearch,
        onThreadSearchQueryChange = conversationViewModel::onThreadSearchQueryChange,
        onNavigateToPreviousThreadMatch = conversationViewModel::navigateToPreviousThreadMatch,
        onNavigateToNextThreadMatch = conversationViewModel::navigateToNextThreadMatch,
        onEnterSelectionMode = conversationViewModel::enterSelectionMode,
        onToggleMessageSelection = conversationViewModel::toggleMessageSelection,
        onSelectAllMessages = conversationViewModel::selectAllMessages,
        onClearMessageSelection = conversationViewModel::clearMessageSelection,
        onBatchToggleStarSelected = conversationViewModel::batchToggleStarSelectedMessages,
        onBatchDeleteSelected = onBatchDeleteSelected,
        onUndoLastAction = onUndoLastAction,
        onDismissPendingUndo = conversationViewModel::dismissPendingUndoAction,
        onInsertQuickReplyTemplate = conversationViewModel::onInsertQuickReplyTemplate,
        onVoiceTypingResult = conversationViewModel::onVoiceTypingTextRecognized,
        onOpenMessageDetails = conversationViewModel::openMessageDetails,
        onOpenThreadGallery = conversationViewModel::openThreadGallery,
        onCloseThreadGallery = conversationViewModel::closeThreadGallery,
        onJumpToMessageFromGallery = conversationViewModel::jumpToMessageFromGallery,
        onToggleSimpleCharacters = conversationViewModel::setSimpleCharactersEnabled,
        onChatFontScaleChanged = conversationViewModel::onChatFontScaleChanged,
        onReportNotSpam = conversationViewModel::reportNotSpam,
        onSnoozeChat = conversationViewModel::snoozeChat,
        onClearChatSnooze = conversationViewModel::clearChatSnooze,
        onScheduleRemindMe = conversationViewModel::scheduleRemindMe,
        onEmptySpam = onEmptySpam,
        onSetCustomScheduleEpochMillis = conversationViewModel::onSetCustomScheduleEpochMillis,
        onEditScheduledMessage = conversationViewModel::onEditScheduledMessage,
        onSendScheduledMessageNow = conversationViewModel::onSendScheduledMessageNow,
        onCancelScheduledMessage = conversationViewModel::onCancelScheduledMessage,
        onToggleMuteChat = conversationViewModel::setChatMuted,
        onSelectNotificationMode = conversationViewModel::setChatNotificationMode,
        onOpenSystemNotificationSettings = actions.onOpenSystemNotificationSettings,
        onSelectChatThemeColor = conversationViewModel::setChatThemeColor,
    )
}
