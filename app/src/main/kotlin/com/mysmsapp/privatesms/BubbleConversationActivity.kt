package com.mysmsapp.privatesms

import android.Manifest
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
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
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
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

    @Inject
    lateinit var getBootstrapMetadataUseCase: GetBootstrapMetadataUseCase

    @Inject
    lateinit var smsRoleController: SmsRoleController

    @Inject
    lateinit var defaultSmsRoleController: Lazy<DefaultSmsRoleController>

    private data class BubbleConversationTarget(
        val senderAddress: String,
        val threadId: Long,
    )

    private val conversationTarget = MutableStateFlow<BubbleConversationTarget?>(null)

    private val vaultTrashCoordinator: ConversationVaultTrashCoordinator by lazy {
        ConversationVaultTrashCoordinator(
            context = this,
            privateSmsDatabase = privateSmsDatabase,
            vaultTrashStateMachine = vaultTrashStateMachine,
            telephonySyncReconciler = telephonySyncReconciler,
            backgroundInboxSorter = backgroundInboxSorter,
            smsNotificationDispatcher =
                if (::smsNotificationDispatcher.isInitialized) smsNotificationDispatcher else null,
        )
    }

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

        val appName =
            if (::getBootstrapMetadataUseCase.isInitialized) {
                getBootstrapMetadataUseCase().appName
            } else {
                AppBrandConfig.DEFAULT_APP_NAME
            }

        setContent {
            BubbleConversationRoot(appName = appName)
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        handleActivityUserInteraction(
            vaultAuthSessionManager =
                if (::vaultAuthSessionManager.isInitialized) vaultAuthSessionManager.get() else null,
            financeAuthSessionManager =
                if (::financeAuthSessionManager.isInitialized) financeAuthSessionManager.get() else null,
        )
    }

    override fun onStop() {
        handleActivityStopSessionLock(
            activity = this,
            foregroundActivityTracker =
                if (::foregroundActivityTracker.isInitialized) foregroundActivityTracker else null,
            vaultAuthSessionManager =
                if (::vaultAuthSessionManager.isInitialized) vaultAuthSessionManager.get() else null,
            financeAuthSessionManager =
                if (::financeAuthSessionManager.isInitialized) financeAuthSessionManager.get() else null,
            smsNotificationDispatcher =
                if (::smsNotificationDispatcher.isInitialized) smsNotificationDispatcher.get() else null,
        )
        super.onStop()
    }

    @Composable
    private fun BubbleConversationRoot(appName: String) {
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
                appName = appName,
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
                    appName = appName,
                    smsRoleController = smsRoleController,
                    defaultSmsRoleController = defaultSmsRoleController,
                    backgroundInboxSorter = backgroundInboxSorter,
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
                SensitiveClipboardCopier.copyOtp(this, otpCode, otpClipboardAutoClearSeconds)
                getString(R.string.inbox_feedback_code_copied)
            },
            onCopyMessage = { messageBody, isOtp ->
                copyBubbleMessageWithFeedback(this, messageBody, isOtp, otpClipboardAutoClearSeconds)
            },
            onMoveMessagesToTrashBatch = vaultTrashCoordinator::moveMessagesToTrashBatch,
            onRestoreTrashedMessages = vaultTrashCoordinator::restoreTrashedMessages,
            onRestoreTrashedMetaIds = vaultTrashCoordinator::restoreTrashedMetaIds,
            onTransitionSenderInVaultTrash = { moveToTrash ->
                vaultTrashCoordinator.transitionSenderInVaultTrash(target.senderAddress, target.threadId, moveToTrash)
            },
            isVaultPinConfigured = { authSessionManager.isPinConfigured.value },
            onHandoffVaultPinSetup = {
                val intent =
                    BubbleMainActivityHandoff.createVaultPinSetupForConversationIntent(this, target.senderAddress, target.threadId)
                startBubbleMainActivityHandoff(this, intent)
            },
            onHandoffForward = { body, attachmentUris ->
                startBubbleMainActivityHandoff(this, BubbleMainActivityHandoff.createForwardIntent(this, body, attachmentUris))
            },
            onHandoffBlocking = { sender, reportBody, openReport ->
                startBubbleMainActivityHandoff(this, BubbleMainActivityHandoff.createBlockingIntent(this, sender, reportBody, openReport))
            },
            onHandoffScheduler = {
                startBubbleMainActivityHandoff(this, BubbleMainActivityHandoff.createSchedulerIntent(this))
            },
            onHandoffMessageParticipant = { participantAddress ->
                handoffMessageParticipant(target.threadId, participantAddress)
            },
            onOpenSystemNotificationSettings = { openBubbleSystemNotificationSettings(this) },
            onFallbackOpenDefaultSmsSettings = { openBubbleDefaultSmsSettingsFallback(target) },
        )

    private fun openBubbleDefaultSmsSettingsFallback(target: BubbleConversationTarget) {
        val openedDefaultAppsSettings =
            if (::defaultSmsRoleController.isInitialized) {
                runCatching {
                    startActivity(defaultSmsRoleController.get().createSwitchDefaultSmsAppSettingsIntent())
                }.isSuccess
            } else {
                false
            }
        if (openedDefaultAppsSettings) return

        val openedAppInfo =
            if (::smsRoleController.isInitialized) {
                runCatching {
                    startActivity(smsRoleController.createAppInfoSettingsIntent())
                }.isSuccess
            } else {
                false
            }
        if (openedAppInfo) return

        startBubbleMainActivityHandoff(
            this,
            BubbleMainActivityHandoff.createConversationIntent(
                context = this,
                senderAddress = target.senderAddress,
                threadId = target.threadId,
            ),
        )
    }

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
    val onRestoreTrashedMetaIds: suspend (List<Long>) -> Boolean = { true },
    val onTransitionSenderInVaultTrash: suspend (moveToTrash: Boolean) -> List<Long>,
    val isVaultPinConfigured: () -> Boolean,
    val onHandoffVaultPinSetup: () -> Unit,
    val onHandoffForward: (body: String, attachmentUris: List<String>) -> Unit,
    val onHandoffBlocking: (sender: String, reportBody: String?, openReport: Boolean) -> Unit,
    val onHandoffScheduler: () -> Unit,
    val onHandoffMessageParticipant: suspend (participantAddress: String) -> Unit,
    val onOpenSystemNotificationSettings: () -> Unit,
    val onFallbackOpenDefaultSmsSettings: () -> Unit = {},
)

@Composable
internal fun BubbleConversationRootHost(
    authSessionManager: VaultAuthSessionManager,
    securityPreferencesStore: AppSecurityPreferencesStore,
    biometricAuthenticator: VaultBiometricAuthenticator,
    hasTarget: Boolean,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    conversationContent: @Composable (isLocked: Boolean) -> Unit,
) {
    AppLockSecurityGateHost(
        authSessionManager = authSessionManager,
        securityPreferencesStore = securityPreferencesStore,
        biometricAuthenticator = biometricAuthenticator,
        appName = appName,
        presentation = AppLockGatePresentation.REPLACE,
    ) { securityState ->
        if (hasTarget) {
            conversationContent(securityState.isGated)
        }
    }
}

@Composable
@Suppress("LongParameterList")
internal fun BubbleConversationContent(
    senderAddress: String,
    threadId: Long,
    isAppLocked: Boolean,
    actions: BubbleConversationHostActions,
    smsRoleController: SmsRoleController,
    defaultSmsRoleController: Lazy<DefaultSmsRoleController>,
    backgroundInboxSorter: BackgroundInboxSorter,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    conversationViewModel: LiveConversationViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
    val coroutineScope = rememberCoroutineScope()
    val trashSnackbarHostState = remember { SnackbarHostState() }
    val trashUndoMessages = remember(context) { context.trashUndoMessages() }
    val accessibilityManager = LocalAccessibilityManager.current
    val trashUndoCoordinator =
        remember(trashSnackbarHostState, coroutineScope, trashUndoMessages, actions, accessibilityManager) {
            TrashUndoCoordinator(
                snackbarHostState = trashSnackbarHostState,
                scope = coroutineScope,
                messages = trashUndoMessages,
                restoreTrashedMetaIds = actions.onRestoreTrashedMetaIds,
                dismissMode = TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO,
                accessibilityManager = accessibilityManager,
            )
        }
    var roleRefreshTrigger by remember { mutableIntStateOf(0) }
    val onRequestDefaultSmsRole =
        rememberInlineDefaultSmsRoleRestoreAction(
            smsRoleController = smsRoleController,
            defaultSmsRoleController = defaultSmsRoleController,
            backgroundInboxSorter = backgroundInboxSorter,
            onRefreshInbox = actions.onRefreshInbox,
            onRolePickerReturned = { roleRefreshTrigger += 1 },
            onFallbackOpenSettings = actions.onFallbackOpenDefaultSmsSettings,
        )
    val trashedMetaIdsByMessageId = remember(senderAddress, threadId) { ConcurrentHashMap<String, Deferred<List<Long>>>() }

    val phoneStatePermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            conversationViewModel.onSimPermissionResult(granted)
        }
    val attachmentLaunchers =
        rememberConversationAttachmentLaunchers(
            onAddAttachment = conversationViewModel::onAddAttachment,
        )

    ConversationSecurityBindingEffect(
        senderAddress = senderAddress,
        threadId = threadId,
        isAppLocked = isAppLocked,
        messages = conversationState.messages,
        onBindConversation = conversationViewModel::bindConversation,
        onMarkBoundThreadAsRead = conversationViewModel::markBoundThreadAsRead,
    )

    val latestSelectedItem by rememberUpdatedState(conversationState.selectedItem)

    val launchVisualMediaPicker: () -> Unit = attachmentLaunchers.launchVisualMediaPicker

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
    val onAttachDocumentClick = attachmentLaunchers.launchDocumentPicker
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
        remember(trashUndoCoordinator, actions, conversationViewModel) {
            {
                trashUndoCoordinator.moveConversationToTrash(
                    transitionToTrash = { actions.onTransitionSenderInVaultTrash(true) },
                    onRestored = conversationViewModel::refreshThreadAfterMutation,
                    onDismissHost = actions.onClose,
                )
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

    ConversationHostChrome(
        appName = appName,
        isConversationSmsRoleHeld = conversationState.isSmsRoleHeld,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        onRefreshConversationRoleState = conversationViewModel::refreshSimAndRoleState,
        onRequestDefaultSmsRole = onRequestDefaultSmsRole,
        roleRefreshTrigger = roleRefreshTrigger,
        snackbarHostState = trashSnackbarHostState,
    ) {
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
}
