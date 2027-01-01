package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.core.util.Consumer
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean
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
    lateinit var telephonyThreadRepository: Lazy<TelephonyThreadRepository>

    @Inject
    lateinit var draftMmsAttachmentStore: Lazy<DraftMmsAttachmentStore>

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

    private val vaultTrashCoordinator: ConversationVaultTrashCoordinator by lazyConversationVaultTrashCoordinator(
        privateSmsDatabase = { privateSmsDatabase },
        vaultTrashStateMachine = { vaultTrashStateMachine },
        telephonySyncReconciler = { telephonySyncReconciler },
        backgroundInboxSorter = { backgroundInboxSorter },
        smsNotificationDispatcher = { smsNotificationDispatcher },
        telephonyThreadRepository = { telephonyThreadRepository },
        draftMmsAttachmentStore = { draftMmsAttachmentStore },
    )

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
            smsNotificationDispatcherProvider = {
                if (::smsNotificationDispatcher.isInitialized) smsNotificationDispatcher.get() else null
            },
        )
        super.onStop()
    }

    @Composable
    private fun BubbleConversationRoot(appName: String) {
        val themeState by themePreferenceStore.themeState.collectAsStateWithLifecycle()
        val target by conversationTarget.collectAsStateWithLifecycle()
        val authSessionManager = remember { vaultAuthSessionManager.get() }
        val isVaultUnlocked by authSessionManager.isUnlocked.collectAsStateWithLifecycle()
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
                val snackbarHostState = remember { SnackbarHostState() }
                val feedbackScope = rememberCoroutineScope()
                val onShowError =
                    remember(snackbarHostState, feedbackScope) {
                        { message: String ->
                            feedbackScope.launch {
                                snackbarHostState.showSnackbar(message)
                            }
                            Unit
                        }
                    }
                val actions =
                    remember(resolvedTarget, otpClipboardAutoClearSeconds, onShowError) {
                        createBubbleConversationHostActions(
                            target = resolvedTarget,
                            authSessionManager = authSessionManager,
                            otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                            onShowError = onShowError,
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
                    snackbarHostState = snackbarHostState,
                    privateSmsDatabase = privateSmsDatabase,
                    isPrivateVaultLocked = !isVaultUnlocked,
                )
            }
        }
    }

    private fun createBubbleConversationHostActions(
        target: BubbleConversationTarget,
        authSessionManager: VaultAuthSessionManager,
        otpClipboardAutoClearSeconds: Int,
        onShowError: (String) -> Unit,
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
                copyConversationOtpWithFeedback(this, otpCode, otpClipboardAutoClearSeconds)
            },
            onCopyMessage = { messageBody, isOtp ->
                copyConversationMessageWithFeedback(this, messageBody, isOtp, otpClipboardAutoClearSeconds)
            },
            onMoveMessagesToTrashBatch = vaultTrashCoordinator::moveMessagesToTrashBatch,
            onRestoreTrashedMessages = vaultTrashCoordinator::restoreTrashedMessages,
            onRestoreTrashedMetaIds = vaultTrashCoordinator::restoreTrashedMetaIds,
            onTransitionSenderInVaultTrash = { moveToTrash ->
                vaultTrashCoordinator.transitionSenderInVaultTrash(target.senderAddress, target.threadId, moveToTrash)
            },
            isVaultPinConfigured = { authSessionManager.isPinConfigured.value },
            isPrivateVaultLocked = { !authSessionManager.isUnlocked.value },
            onHandoffVaultPinSetup = {
                val intent =
                    BubbleMainActivityHandoff.createVaultPinSetupForConversationIntent(this, target.senderAddress, target.threadId)
                launchBubbleHandoffOrReport(intent, onShowError)
            },
            onHandoffForward = { body, attachmentUris ->
                handoffForwardToRecipients(recipients = null, body = body, attachmentUris = attachmentUris, onShowError = onShowError)
            },
            onHandoffForwardToRecipients = { recipients, body, attachmentUris ->
                handoffForwardToRecipients(recipients = recipients, body = body, attachmentUris = attachmentUris, onShowError = onShowError)
            },
            onHandoffBlocking = { sender, reportBody, openReport, incidentTimestampEpochMillis, subscriptionId ->
                handoffBlockingToMainActivity(sender, reportBody, openReport, incidentTimestampEpochMillis, subscriptionId, onShowError)
            },
            onHandoffScheduler = {
                launchBubbleHandoffOrReport(BubbleMainActivityHandoff.createSchedulerIntent(this), onShowError)
            },
            onHandoffMessageParticipant = { participantAddress ->
                handoffMessageParticipant(target.threadId, participantAddress, onShowError)
            },
            onHandoffAddPeopleToGroup = { handoffAddPeopleToGroup(it, onShowError) },
            onOpenSystemNotificationSettings = {
                val result = openAppSystemNotificationSettings(this)
                if (!result.isSuccess) {
                    onShowError(getString(R.string.inbox_feedback_notification_settings_unavailable))
                }
            },
            onFallbackOpenDefaultSmsSettings = { openBubbleDefaultSmsSettingsFallback(target, onShowError) },
            onUndoArchiveThread = { archivedThreadId, archivedSenderAddress ->
                unarchiveConversationThread(
                    threadId = archivedThreadId,
                    senderAddress = archivedSenderAddress,
                    privateSmsDatabase = privateSmsDatabase.get(),
                    backgroundInboxSorter = backgroundInboxSorter,
                )
            },
        )

    internal fun launchBubbleHandoffOrReport(
        intent: Intent,
        onShowError: (String) -> Unit,
    ): ActivityLaunchResult {
        val result = startBubbleMainActivityHandoff(this, intent)
        if (!result.isSuccess) {
            onShowError(getString(R.string.bubble_handoff_unavailable_error))
        }
        return result
    }

    private fun openBubbleDefaultSmsSettingsFallback(
        target: BubbleConversationTarget,
        onShowError: (String) -> Unit,
    ) {
        val openedDefaultAppsSettings =
            if (::defaultSmsRoleController.isInitialized) {
                SafeActivityLauncher
                    .startActivity(
                        context = this,
                        primaryIntent = defaultSmsRoleController.get().createSwitchDefaultSmsAppSettingsIntent(),
                    ).isSuccess
            } else {
                false
            }
        if (openedDefaultAppsSettings) return

        val openedAppInfo =
            if (::smsRoleController.isInitialized) {
                SafeActivityLauncher
                    .startActivity(
                        context = this,
                        primaryIntent = smsRoleController.createAppInfoSettingsIntent(),
                    ).isSuccess
            } else {
                false
            }
        if (openedAppInfo) return

        launchBubbleHandoffOrReport(
            intent =
                BubbleMainActivityHandoff.createConversationIntent(
                    context = this,
                    senderAddress = target.senderAddress,
                    threadId = target.threadId,
                ),
            onShowError = onShowError,
        )
    }

    private suspend fun handoffMessageParticipant(
        currentThreadId: Long,
        participantAddress: String,
        onShowError: (String) -> Unit,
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
        launchBubbleHandoffOrReport(handoffIntent, onShowError)
    }

    private fun handoffAddPeopleToGroup(
        recipientAddresses: List<String>,
        onShowError: (String) -> Unit,
    ) {
        val prefilledRecipients =
            recipientAddresses
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .joinToString(", ")
        val handoffIntent = BubbleMainActivityHandoff.createComposeToRecipientIntent(this, prefilledRecipients)
        launchBubbleHandoffOrReport(handoffIntent, onShowError)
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

internal fun startBubbleMainActivityHandoff(
    context: android.content.Context,
    intent: Intent,
): ActivityLaunchResult = SafeActivityLauncher.startActivity(context = context, primaryIntent = intent)

private fun BubbleConversationActivity.handoffForwardToRecipients(
    recipients: String?,
    body: String,
    attachmentUris: List<String>,
    onShowError: (String) -> Unit,
) {
    launchBubbleHandoffOrReport(
        BubbleMainActivityHandoff.createForwardIntent(
            context = this,
            body = body,
            attachmentUris = attachmentUris,
            recipients = recipients.orEmpty(),
        ),
        onShowError,
    )
}

@Suppress("LongParameterList")
private fun BubbleConversationActivity.handoffBlockingToMainActivity(
    sender: String,
    reportBody: String?,
    openReport: Boolean,
    incidentTimestampEpochMillis: Long?,
    subscriptionId: Int,
    onShowError: (String) -> Unit,
) {
    launchBubbleHandoffOrReport(
        BubbleMainActivityHandoff.createBlockingIntent(
            context = this,
            sender = sender,
            reportBody = reportBody,
            openReport = openReport,
            incidentTimestampEpochMillis = incidentTimestampEpochMillis,
            subscriptionId = subscriptionId,
        ),
        onShowError,
    )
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
    val isPrivateVaultLocked: () -> Boolean = { true },
    val onHandoffVaultPinSetup: () -> Unit,
    val onHandoffForward: (body: String, attachmentUris: List<String>) -> Unit,
    val onHandoffForwardToRecipients: ((recipients: String, body: String, attachmentUris: List<String>) -> Unit)? = null,
    val onHandoffBlocking: (
        sender: String,
        reportBody: String?,
        openReport: Boolean,
        incidentTimestampEpochMillis: Long?,
        subscriptionId: Int,
    ) -> Unit,
    val onHandoffScheduler: () -> Unit,
    val onHandoffMessageParticipant: suspend (participantAddress: String) -> Unit,
    val onHandoffAddPeopleToGroup: ((recipientAddresses: List<String>) -> Unit)? = null,
    val onOpenSystemNotificationSettings: () -> Unit,
    val onFallbackOpenDefaultSmsSettings: () -> Unit = {},
    val onUndoArchiveThread: (suspend (threadId: Long, senderAddress: String) -> Boolean)? = null,
)

internal class BubbleArchiveUndoController(
    private val snackbarHostState: SnackbarHostState,
    private val scope: CoroutineScope,
    private val context: Context,
    private val accessibilityManager: AccessibilityManager?,
    private val onClose: () -> Unit,
) {
    private val isArchiveFlowActive = AtomicBoolean(false)

    fun onThreadArchived(onUndo: suspend () -> Boolean): Boolean {
        if (!isArchiveFlowActive.compareAndSet(false, true)) {
            return false
        }
        scope.launch {
            try {
                val undoPerformed =
                    showConversationArchivedUndoSnackbar(
                        snackbarHostState = snackbarHostState,
                        accessibilityManager = accessibilityManager,
                        context = context,
                        onUndo = onUndo,
                    )
                if (!undoPerformed) {
                    onClose()
                }
            } finally {
                isArchiveFlowActive.set(false)
            }
        }
        return true
    }
}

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
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    privateSmsDatabase: Lazy<PrivateSmsDatabase>? = null,
    isPrivateVaultLocked: Boolean = actions.isPrivateVaultLocked(),
    conversationViewModel: LiveConversationViewModel = hiltViewModel(),
) {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
    val effectiveChatFontScaleState =
        rememberEffectiveChatFontScaleState(
            privateSmsDatabase = privateSmsDatabase,
            liveFontScale = conversationState.chatFontScale,
        )
    val trashSnackbarHostState = snackbarHostState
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
    val archiveUndoController =
        remember(trashSnackbarHostState, coroutineScope, context, accessibilityManager, actions.onClose) {
            BubbleArchiveUndoController(
                snackbarHostState = trashSnackbarHostState,
                scope = coroutineScope,
                context = context,
                accessibilityManager = accessibilityManager,
                onClose = actions.onClose,
            )
        }
    val callbacks =
        remember(
            actions,
            archiveUndoController,
            privateSmsDatabase,
            backgroundInboxSorter,
            conversationViewModel,
        ) {
            ConversationHostCallbacks(
                onClose = actions.onClose,
                onRefreshInbox = actions.onRefreshInbox,
                onReconcilePassbook = actions.onReconcilePassbook,
                onCopyOtp = actions.onCopyOtp,
                onCopyMessage = actions.onCopyMessage,
                onMoveMessagesToTrashBatch = actions.onMoveMessagesToTrashBatch,
                onRestoreTrashedMessages = actions.onRestoreTrashedMessages,
                onTransitionSenderInVaultTrash = actions.onTransitionSenderInVaultTrash,
                isVaultPinConfigured = actions.isVaultPinConfigured,
                isPrivateVaultLocked = actions.isPrivateVaultLocked,
                onSetupVaultPinForConversation = actions.onHandoffVaultPinSetup,
                onForwardMessage = actions.onHandoffForward,
                onForwardToRecipients = actions.onHandoffForwardToRecipients,
                onForwardToChats = { chats, body, attachmentUris ->
                    conversationViewModel.forwardPayloadToChats(
                        targets = chats,
                        body = body,
                        attachmentUris = attachmentUris,
                        isPrivateVaultLocked = actions.isPrivateVaultLocked(),
                        onCompleted = { actions.onRefreshInbox() },
                    )
                },
                onOpenBlocking = actions.onHandoffBlocking,
                onOpenScheduler = actions.onHandoffScheduler,
                onMessageParticipant = actions.onHandoffMessageParticipant,
                onAddPeopleToGroup = actions.onHandoffAddPeopleToGroup,
                onOpenSystemNotificationSettings = {
                    actions.onOpenSystemNotificationSettings()
                    ActivityLaunchResult.LaunchedPrimary
                },
                onThreadArchived = { archivedThreadId, archivedSenderAddress ->
                    archiveUndoController.onThreadArchived {
                        val customUndo = actions.onUndoArchiveThread
                        val restored =
                            if (customUndo != null) {
                                customUndo(archivedThreadId, archivedSenderAddress)
                            } else {
                                privateSmsDatabase?.let { dbLazy ->
                                    unarchiveConversationThread(
                                        threadId = archivedThreadId,
                                        senderAddress = archivedSenderAddress,
                                        privateSmsDatabase = dbLazy.get(),
                                        backgroundInboxSorter = backgroundInboxSorter,
                                    )
                                } ?: false
                            }
                        if (restored) {
                            conversationViewModel.refreshThreadAfterMutation()
                        }
                        restored
                    }
                },
            )
        }

    ConversationHostContent(
        senderAddress = senderAddress,
        threadId = threadId,
        isAppLocked = isAppLocked,
        callbacks = callbacks,
        trashUndoCoordinator = trashUndoCoordinator,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        onRequestDefaultSmsRole = onRequestDefaultSmsRole,
        mutationScope = coroutineScope,
        appName = appName,
        roleRefreshTrigger = roleRefreshTrigger,
        snackbarHostState = trashSnackbarHostState,
        chatFontScale = effectiveChatFontScaleState.fontScale,
        onChatFontScaleChanged = { scale ->
            effectiveChatFontScaleState.markLocalPinch()
            conversationViewModel.onChatFontScaleChanged(scale)
        },
        isPrivateVaultLocked = isPrivateVaultLocked,
        conversationViewModel = conversationViewModel,
    )
}
