package com.mysmsapp.privatesms

import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.util.Consumer
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ComposeDraftPayload
import com.mysmsapp.privatesms.core.model.ExtractedOtp
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadSmartTag
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyContentObserver
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeRoute
import com.mysmsapp.privatesms.feature.compose.ComposeViewModel
import com.mysmsapp.privatesms.feature.finance.PassbookScreen
import com.mysmsapp.privatesms.feature.finance.PassbookUiState
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.inbox.ActiveSheetMode
import com.mysmsapp.privatesms.feature.inbox.AllMessagesScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveUiState
import com.mysmsapp.privatesms.feature.inbox.DefaultSmsRoleBanner
import com.mysmsapp.privatesms.feature.inbox.InboxMessagesRepository
import com.mysmsapp.privatesms.feature.onboarding.OnboardingRoute
import com.mysmsapp.privatesms.feature.onboarding.OnboardingViewModel
import com.mysmsapp.privatesms.feature.reminders.RemindersDestination
import com.mysmsapp.privatesms.feature.reminders.RemindersRoute
import com.mysmsapp.privatesms.feature.reminders.RemindersScreen
import com.mysmsapp.privatesms.feature.reminders.RemindersViewModel
import com.mysmsapp.privatesms.feature.scheduler.SchedulerDestination
import com.mysmsapp.privatesms.feature.scheduler.SchedulerRoute
import com.mysmsapp.privatesms.feature.scheduler.SchedulerViewModel
import com.mysmsapp.privatesms.feature.search.MessageSearchRepository
import com.mysmsapp.privatesms.feature.settings.LostDefaultSmsBanner
import com.mysmsapp.privatesms.feature.settings.SettingsRoute
import com.mysmsapp.privatesms.feature.settings.SettingsViewModel
import com.mysmsapp.privatesms.feature.settings.VaultAndRecycleBinStatefulRoute
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object AppRoutes {
    const val ONBOARDING = "onboarding"
    const val INBOX = "inbox"
    const val CONVERSATION = "conversation"
    const val CONVERSATION_ARG_THREAD_KEY = "threadKey"
    const val CONVERSATION_PATTERN = "conversation/{$CONVERSATION_ARG_THREAD_KEY}"
    const val COMPOSE = ComposeDestination.ROUTE
    const val REMINDERS = RemindersDestination.ROUTE
    const val SCHEDULER = SchedulerDestination.ROUTE
    const val SETTINGS = "settings"
    const val VAULT_AND_RECYCLE_BIN = "vault_and_recycle_bin"
    const val BACKUP = "backup"

    fun conversationRoute(threadKey: String): String =
        "$CONVERSATION/${Uri.encode(threadKey)}"
}

object InboxTestTags {
    const val LOADING_GATE = "main_onboarding_loading_gate"
    const val OPEN_SETTINGS_BUTTON = "inbox_open_settings_button"
    const val SORTING_STATUS_CARD = "inbox_sorting_status_card"
    const val CAPABILITY_INFO_CARD = "inbox_capability_info_card"
    const val NEW_MESSAGE_FAB = "inbox_new_message_fab"
    const val THREADS_LIST = "inbox_threads_list"
    const val EMPTY_STATE = "inbox_empty_state"
    const val RECENT_OTPS_SECTION = "inbox_recent_otps_section"
    const val SELECTION_TOP_BAR = "inbox_selection_top_bar"
    const val SELECTION_CLOSE_BUTTON = "inbox_selection_close"
    const val SELECTION_COUNT_TEXT = "inbox_selection_count"
    const val SELECTION_LOCK_TO_VAULT_BUTTON = "inbox_action_lock_to_vault"
    const val SELECTION_MOVE_TO_TRASH_BUTTON = "inbox_action_move_to_trash"
    const val VAULT_STATUS_BANNER = "inbox_vault_status_banner"
    const val OFFLINE_SEARCH_INPUT = "offline_search_input"
    const val OFFLINE_SEARCH_RESULTS = "offline_search_results_list"

    fun filterChip(tab: InboxFilterTab): String =
        "inbox_filter_chip_${tab.name.lowercase()}"

    fun threadRow(threadKey: String): String =
        "inbox_thread_$threadKey"

    fun otpCopyButton(messageId: String): String =
        "otp_copy_$messageId"

    fun otpCopyDeleteButton(messageId: String): String =
        "otp_copy_delete_$messageId"

    fun inboxPhishingWhyButton(threadKey: String): String =
        "inbox_phishing_why_$threadKey"
}

enum class PrimarySectionTab(val label: String) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search"),
}

@AndroidEntryPoint
class MainActivity : FragmentActivity() {

    @Inject
    lateinit var getBootstrapMetadataUseCase: GetBootstrapMetadataUseCase

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var smsRoleController: SmsRoleController

    @Inject
    lateinit var backgroundInboxSorter: BackgroundInboxSorter

    @Inject
    lateinit var liveInboxCoordinator: LiveInboxIntelligenceCoordinator

    @Inject
    lateinit var offlinePassbookRepository: OfflinePassbookRepository

    @Inject
    lateinit var privacySafeLogger: PrivacySafeLogger

    @Inject
    lateinit var directBootScheduleCoordinator: DirectBootScheduleCoordinator

    @Inject
    lateinit var privateSmsDatabase: Lazy<PrivateSmsDatabase>

    @Inject
    lateinit var vaultTrashStateMachine: Lazy<VaultTrashStateMachine>

    @Inject
    lateinit var telephonySyncReconciler: Lazy<TelephonySyncReconciler>

    @Inject
    lateinit var messageSearchRepository: Lazy<MessageSearchRepository>

    @Inject
    lateinit var inboxMessagesRepository: Lazy<InboxMessagesRepository>

    @Inject
    lateinit var vaultAuthSessionManager: Lazy<VaultAuthSessionManager>

    @Inject
    lateinit var defaultSmsRoleController: Lazy<DefaultSmsRoleController>

    @Inject
    lateinit var vaultBiometricAuthenticator: VaultBiometricAuthenticator

    private val pendingComposeDraft = MutableStateFlow<ComposeDraftPayload?>(null)

    private val newIntentListener = Consumer<Intent> { incoming ->
        extractComposeDraftFromActivityIntent(incoming)?.let { draft ->
            pendingComposeDraft.value = draft
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        backgroundInboxSorter.setIngestionHook(liveInboxCoordinator)
        val bootstrapMetadata = getBootstrapMetadataUseCase()

        extractComposeDraftFromActivityIntent(intent)?.let { draft ->
            pendingComposeDraft.value = draft
        }
        addOnNewIntentListener(newIntentListener)

        setContent {
            MySmsTheme {
                val onboardingState by onboardingStateStore.completionState.collectAsStateWithLifecycle()
                val composeDraft by pendingComposeDraft.collectAsStateWithLifecycle()
                val liveMessages by liveInboxCoordinator.liveMessages.collectAsStateWithLifecycle()
                val recentOtps by liveInboxCoordinator.recentOtps.collectAsStateWithLifecycle()
                val coroutineScope = rememberCoroutineScope()

                // Hold NavHost creation until OnboardingCompletionState leaves Loading (Requirement 14)
                if (onboardingState == OnboardingCompletionState.Loading) {
                    Surface(
                        modifier = Modifier
                            .fillMaxSize()
                            .testTag(InboxTestTags.LOADING_GATE),
                        color = MaterialTheme.colorScheme.surface,
                    ) {}
                } else {
                    val navController = rememberNavController()
                    val passbookViewModel: PassbookViewModel = hiltViewModel()
                    val passbookState by passbookViewModel.uiState.collectAsStateWithLifecycle()
                    val capabilities = IntelligenceCapabilityFlags.ReleaseDefault

                    LaunchedEffect(liveMessages) {
                        if (liveMessages.isNotEmpty()) {
                            passbookViewModel.updateLiveMessages(liveMessages)
                        }
                    }
                    val startDestination = remember {
                        if (onboardingState == OnboardingCompletionState.Completed) {
                            AppRoutes.INBOX
                        } else {
                            AppRoutes.ONBOARDING
                        }
                    }

                    LaunchedEffect(composeDraft) {
                        val draft = composeDraft ?: return@LaunchedEffect
                        pendingComposeDraft.value = null
                        clearComposeExtras(intent)
                        navController.navigate(
                            ComposeDestination.createRoute(
                                recipients = draft.recipients,
                                body = draft.body,
                            ),
                        )
                    }

                    NavHost(
                        navController = navController,
                        startDestination = startDestination,
                    ) {
                        composable(AppRoutes.ONBOARDING) {
                            val vm: OnboardingViewModel = hiltViewModel()
                            OnboardingRoute(
                                viewModel = vm,
                                onOnboardingCompleted = {
                                    navController.navigate(AppRoutes.INBOX) {
                                        popUpTo(AppRoutes.ONBOARDING) { inclusive = true }
                                    }
                                },
                            )
                        }

                        composable(AppRoutes.INBOX) {
                            val context = LocalContext.current
                            val sortState by backgroundInboxSorter.sortingState.collectAsStateWithLifecycle()
                            val threads by backgroundInboxSorter.threads.collectAsStateWithLifecycle()
                            var isRoleHeld by remember { mutableStateOf(smsRoleController.isSmsRoleHeld()) }
                            var activeSection by remember { mutableStateOf(PrimarySectionTab.MESSAGES) }
                            var inboxStatusBanner by remember { mutableStateOf<String?>(null) }
                            val resumeScope = rememberCoroutineScope()

                            val vaultInventoryFlow = remember {
                                val authMgr = vaultAuthSessionManager.get()
                                val lockedFlow = authMgr.isUnlocked.map { unlocked -> !unlocked }
                                vaultTrashStateMachine.get().observeInventory(lockedFlow)
                            }
                            val vaultInventory by vaultInventoryFlow.collectAsStateWithLifecycle(
                                initialValue = emptyVaultTrashInventory(),
                            )
                            val visibleInboxMessagesFlow = remember {
                                inboxMessagesRepository.get().observeVisibleInboxMessages()
                            }

                            DisposableEffect(activeSection) {
                                if (activeSection == PrimarySectionTab.FINANCE) {
                                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                } else {
                                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                }
                                onDispose {
                                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                                }
                            }

                            LifecycleResumeEffect(onboardingState) {
                                isRoleHeld = smsRoleController.isSmsRoleHeld()
                                backgroundInboxSorter.syncAuthorizationState()
                                resumeScope.launch(Dispatchers.IO) {
                                    runCatching {
                                        directBootScheduleCoordinator.reconcileAll(
                                            ReconcileReason.FOREGROUND_RESUME,
                                        )
                                    }
                                    if (onboardingState == OnboardingCompletionState.Completed && isRoleHeld) {
                                        runCatching {
                                            telephonySyncReconciler.get().reconcileWithProvider()
                                        }
                                    }
                                }
                                onPauseOrDispose { }
                            }

                            DisposableEffect(onboardingState, isRoleHeld) {
                                val sorterObserver = if (
                                    onboardingState == OnboardingCompletionState.Completed &&
                                    isRoleHeld
                                ) {
                                    object : ContentObserver(Handler(Looper.getMainLooper())) {
                                        override fun onChange(selfChange: Boolean) {
                                            backgroundInboxSorter.refreshInboxIfAuthorized()
                                        }
                                    }.also { obs ->
                                        runCatching {
                                            context.contentResolver.registerContentObserver(
                                                Telephony.Sms.CONTENT_URI,
                                                true,
                                                obs,
                                            )
                                            context.contentResolver.registerContentObserver(
                                                Telephony.Mms.CONTENT_URI,
                                                true,
                                                obs,
                                            )
                                        }
                                    }
                                } else {
                                    null
                                }
                                val syncObserver = if (
                                    onboardingState == OnboardingCompletionState.Completed &&
                                    isRoleHeld
                                ) {
                                    TelephonyContentObserver(
                                        reconciler = telephonySyncReconciler.get(),
                                        scope = resumeScope,
                                    ).also { obs ->
                                        runCatching { obs.registerOn(context.contentResolver) }
                                    }
                                } else {
                                    null
                                }
                                onDispose {
                                    if (sorterObserver != null) {
                                        runCatching {
                                            context.contentResolver.unregisterContentObserver(sorterObserver)
                                        }
                                    }
                                    if (syncObserver != null) {
                                        runCatching {
                                            syncObserver.unregisterFrom(context.contentResolver)
                                        }
                                    }
                                }
                            }

                            MainWorkspaceShell(
                                appName = bootstrapMetadata.appName,
                                isSmsRoleHeld = isRoleHeld,
                                sortingState = sortState,
                                threads = threads,
                                recentOtps = recentOtps,
                                onCopyOtp = { otp, deleteAfterCopy ->
                                    coroutineScope.launch {
                                        liveInboxCoordinator.copyOtpToClipboard(
                                            otp = otp,
                                            deleteAfterCopy = deleteAfterCopy,
                                        )
                                        if (deleteAfterCopy) {
                                            backgroundInboxSorter.refreshInboxIfAuthorized()
                                        }
                                    }
                                },
                                onSearchFts = { query ->
                                    liveInboxCoordinator.searchOfflineFts(query)
                                },
                                vaultTrashInventory = vaultInventory,
                                statusBannerMessage = inboxStatusBanner,
                                onDismissStatusBanner = { inboxStatusBanner = null },
                                activeSection = activeSection,
                                onSelectSection = { activeSection = it },
                                passbookState = passbookState,
                                visibleInboxMessagesFlow = visibleInboxMessagesFlow,
                                searchInboxMessages = { query ->
                                    withContext(Dispatchers.IO) {
                                        messageSearchRepository.get().searchInboxMessages(query)
                                    }
                                },
                                capabilities = capabilities,
                                onToggleHideBalances = passbookViewModel::toggleHideBalances,
                                onToggleFinanceLock = passbookViewModel::toggleFinanceLock,
                                onSelectTransaction = passbookViewModel::selectTransaction,
                                onApplyOverride = passbookViewModel::applyTransactionOverride,
                                onConfirmReminder = passbookViewModel::confirmReminder,
                                onDismissReminder = passbookViewModel::dismissReminder,
                                onHighlightSms = passbookViewModel::highlightSourceSms,
                                onOpenSettingsClick = {
                                    navController.navigate(AppRoutes.SETTINGS)
                                },
                                onOpenVaultAndRecycleBinClick = {
                                    navController.navigate(AppRoutes.VAULT_AND_RECYCLE_BIN)
                                },
                                onOpenComposeClick = {
                                    navController.navigate(ComposeDestination.ROUTE)
                                },
                                onOpenRemindersClick = {
                                    navController.navigate(AppRoutes.REMINDERS)
                                },
                                onOpenSchedulerClick = {
                                    navController.navigate(AppRoutes.SCHEDULER)
                                },
                                onOpenThreadClick = { thread ->
                                    navController.navigate(AppRoutes.conversationRoute(thread.threadKey))
                                },
                                onOpenSearchConversation = { sender ->
                                    navController.navigate(AppRoutes.conversationRoute(sender))
                                },
                                onLockThreadsToVault = { selectedThreads ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        val count = transitionThreadsInVaultTrash(
                                            threads = selectedThreads,
                                            moveToTrash = false,
                                        )
                                        withContext(Dispatchers.Main) {
                                            inboxStatusBanner = if (count > 0) {
                                                "Locked $count message(s) into Private Vault."
                                            } else {
                                                "Locked ${selectedThreads.size} conversation(s) to Private Vault."
                                            }
                                        }
                                    }
                                },
                                onMoveThreadsToTrash = { selectedThreads ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        val count = transitionThreadsInVaultTrash(
                                            threads = selectedThreads,
                                            moveToTrash = true,
                                        )
                                        withContext(Dispatchers.Main) {
                                            inboxStatusBanner = if (count > 0) {
                                                "Moved $count message(s) to Recycle Bin (30-day recovery)."
                                            } else {
                                                "Moved ${selectedThreads.size} conversation(s) to Recycle Bin."
                                            }
                                        }
                                    }
                                },
                            )
                        }

                        composable(
                            route = ComposeDestination.ROUTE_PATTERN,
                            arguments = listOf(
                                navArgument(ComposeDestination.ARG_RECIPIENTS) {
                                    type = NavType.StringType
                                    defaultValue = ""
                                },
                                navArgument(ComposeDestination.ARG_BODY) {
                                    type = NavType.StringType
                                    defaultValue = ""
                                },
                            ),
                        ) { backStackEntry ->
                            val vm: ComposeViewModel = hiltViewModel()
                            val recipientsArg = backStackEntry.arguments
                                ?.getString(ComposeDestination.ARG_RECIPIENTS)
                                .orEmpty()
                            val bodyArg = backStackEntry.arguments
                                ?.getString(ComposeDestination.ARG_BODY)
                                .orEmpty()
                            ComposeRoute(
                                viewModel = vm,
                                initialRecipients = recipientsArg,
                                initialBody = bodyArg,
                                onBackClick = { navController.popBackStack() },
                            )
                        }

                        composable(
                            route = AppRoutes.CONVERSATION_PATTERN,
                            arguments = listOf(
                                navArgument(AppRoutes.CONVERSATION_ARG_THREAD_KEY) {
                                    type = NavType.StringType
                                },
                            ),
                        ) { backStackEntry ->
                            val encodedKey = backStackEntry.arguments
                                ?.getString(AppRoutes.CONVERSATION_ARG_THREAD_KEY)
                                .orEmpty()
                            val threadKey = remember(encodedKey) { Uri.decode(encodedKey) }
                            val threadVersion by liveInboxCoordinator.threadVersion.collectAsStateWithLifecycle()
                            val conversationScope = rememberCoroutineScope()

                            val (header, evaluatedMessages) = remember(threadKey, threadVersion) {
                                liveInboxCoordinator.getThreadMessages(threadKey)
                            }

                            var selectedMessageId by remember(threadKey) {
                                mutableStateOf(evaluatedMessages.lastOrNull()?.sms?.messageId)
                            }
                            var activeSheetMode by remember(threadKey) {
                                mutableStateOf(ActiveSheetMode.NONE)
                            }
                            var selectedDestination by remember(threadKey) {
                                mutableStateOf(SmsCategory.PROMOTIONS)
                            }
                            var selectedScope by remember(threadKey) {
                                mutableStateOf(RuleScope.SIMILAR_MESSAGES)
                            }

                            val uiState = ConversationMoveUiState(
                                threadHeader = header,
                                messages = evaluatedMessages,
                                selectedMessageId = selectedMessageId
                                    ?: evaluatedMessages.lastOrNull()?.sms?.messageId,
                                activeSheetMode = activeSheetMode,
                                selectedDestination = selectedDestination,
                                selectedScope = selectedScope,
                            )

                            ConversationMoveRuleScreen(
                                state = uiState,
                                onBackClick = { navController.popBackStack() },
                                onSelectMessage = { id ->
                                    selectedMessageId = id
                                    activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE
                                },
                                onSelectDestination = { dest ->
                                    selectedDestination = dest
                                },
                                onSelectScope = { scope ->
                                    selectedScope = scope
                                },
                                onApplyScopedMove = {
                                    val anchor = uiState.selectedItem?.sms ?: return@ConversationMoveRuleScreen
                                    coroutineScope.launch {
                                        liveInboxCoordinator.applyScopedMove(
                                            threadKey = threadKey,
                                            anchorSms = anchor,
                                            targetCategory = selectedDestination,
                                            scope = selectedScope,
                                        )
                                        activeSheetMode = ActiveSheetMode.NONE
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onJustThisMessageClick = {
                                    val anchor = uiState.selectedItem?.sms ?: return@ConversationMoveRuleScreen
                                    coroutineScope.launch {
                                        liveInboxCoordinator.applyScopedMove(
                                            threadKey = threadKey,
                                            anchorSms = anchor,
                                            targetCategory = selectedDestination,
                                            scope = RuleScope.JUST_THIS_MESSAGE,
                                        )
                                        activeSheetMode = ActiveSheetMode.NONE
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onOpenWhyIsThisHere = {
                                    activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE
                                },
                                onOpenPhishingWhy = {
                                    activeSheetMode = ActiveSheetMode.PHISHING_WHY
                                },
                                onEditRuleFromWhySheet = {
                                    activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE
                                },
                                onDeleteActiveRule = { ruleId ->
                                    coroutineScope.launch {
                                        liveInboxCoordinator.deleteScopedRule(
                                            threadKey = threadKey,
                                            ruleId = ruleId,
                                        )
                                        activeSheetMode = ActiveSheetMode.NONE
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onDismissSheet = {
                                    activeSheetMode = ActiveSheetMode.NONE
                                },
                                onCopySafeUrl = { url ->
                                    liveInboxCoordinator.copyUrlToClipboard(url)
                                },
                                onSendReply = { body ->
                                    liveInboxCoordinator.sendReply(
                                        recipient = header.rawSender,
                                        body = body,
                                    )
                                    backgroundInboxSorter.refreshInboxIfAuthorized()
                                },
                                onLockConversationToVault = {
                                    conversationScope.launch(Dispatchers.IO) {
                                        transitionSenderInVaultTrash(
                                            senderAddress = header.rawSender,
                                            moveToTrash = false,
                                        )
                                        withContext(Dispatchers.Main) {
                                            navController.popBackStack()
                                        }
                                    }
                                },
                                onMoveConversationToTrash = {
                                    conversationScope.launch(Dispatchers.IO) {
                                        transitionSenderInVaultTrash(
                                            senderAddress = header.rawSender,
                                            moveToTrash = true,
                                        )
                                        withContext(Dispatchers.Main) {
                                            navController.popBackStack()
                                        }
                                    }
                                },
                            )
                        }

                        composable(AppRoutes.SETTINGS) {
                            val vm: SettingsViewModel = hiltViewModel()
                            SettingsRoute(
                                viewModel = vm,
                                onBackClick = { navController.popBackStack() },
                                onOpenVaultAndRecycleBinClick = {
                                    navController.navigate(AppRoutes.VAULT_AND_RECYCLE_BIN)
                                },
                                onOpenBackupClick = { navController.navigate(AppRoutes.BACKUP) },
                            )
                        }

                        composable(AppRoutes.REMINDERS) {
                            val vm: RemindersViewModel = hiltViewModel()
                            RemindersRoute(
                                viewModel = vm,
                                onBackClick = { navController.popBackStack() },
                                onOpenSchedulerClick = { navController.navigate(AppRoutes.SCHEDULER) },
                                onNavigateBottomTab = { tab ->
                                    when (tab) {
                                        PrimaryBottomNavTab.MESSAGES -> navController.navigate(AppRoutes.INBOX) {
                                            launchSingleTop = true
                                        }
                                        PrimaryBottomNavTab.REMINDERS -> Unit
                                        PrimaryBottomNavTab.FINANCE,
                                        PrimaryBottomNavTab.SEARCH,
                                        -> Unit
                                    }
                                },
                            )
                        }

                        composable(AppRoutes.SCHEDULER) {
                            val vm: SchedulerViewModel = hiltViewModel()
                            SchedulerRoute(
                                viewModel = vm,
                                onBackClick = { navController.popBackStack() },
                                onNavigateBottomTab = { tab ->
                                    when (tab) {
                                        PrimaryBottomNavTab.MESSAGES -> navController.navigate(AppRoutes.INBOX) {
                                            launchSingleTop = true
                                        }
                                        PrimaryBottomNavTab.REMINDERS -> navController.navigate(AppRoutes.REMINDERS) {
                                            launchSingleTop = true
                                        }
                                        PrimaryBottomNavTab.FINANCE,
                                        PrimaryBottomNavTab.SEARCH,
                                        -> Unit
                                    }
                                },
                            )
                        }

                        composable(AppRoutes.VAULT_AND_RECYCLE_BIN) {
                            val authSessionManager = remember { vaultAuthSessionManager.get() }
                            DisposableEffect(authSessionManager) {
                                onDispose {
                                    authSessionManager.lockSession()
                                }
                            }
                            VaultAndRecycleBinStatefulRoute(
                                stateMachine = vaultTrashStateMachine.get(),
                                dao = privateSmsDatabase.get().vaultTrashDao(),
                                authSessionManager = authSessionManager,
                                roleController = defaultSmsRoleController.get(),
                                biometricAuthenticator = vaultBiometricAuthenticator,
                                onNavigateUpFromHub = { navController.popBackStack() },
                                onLaunchSystemDefaultSmsPicker = {
                                    runCatching {
                                        startActivity(
                                            defaultSmsRoleController.get()
                                                .createSwitchDefaultSmsAppSettingsIntent(),
                                        )
                                    }
                                },
                                onRequestEncryptedSafBackup = {
                                    navController.navigate(AppRoutes.BACKUP)
                                },
                            )
                        }

                        composable(AppRoutes.BACKUP) {
                            val vm: BackupSettingsViewModel = hiltViewModel()
                            BackupSettingsRoute(
                                viewModel = vm,
                                onNavigateBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        vaultAuthSessionManager.get().lockSession()
        super.onStop()
    }

    override fun onDestroy() {
        removeOnNewIntentListener(newIntentListener)
        super.onDestroy()
    }

    private suspend fun transitionThreadsInVaultTrash(
        threads: List<InboxThreadSummary>,
        moveToTrash: Boolean,
    ): Int {
        if (threads.isEmpty()) return 0
        runCatching { telephonySyncReconciler.get().reconcileWithProvider() }
        val dao = privateSmsDatabase.get().vaultTrashDao()
        val targetThreadIds = threads.mapNotNull { it.threadId.takeIf { id -> id > 0L } }.toSet()
        val targetAddresses = threads.map { it.senderAddress.trim() }.filter { it.isNotEmpty() }.toSet()
        val matchingIds = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            .filter { meta ->
                meta.threadId in targetThreadIds ||
                    targetAddresses.any { addr -> meta.address.equals(addr, ignoreCase = true) }
            }
            .map { it.messageMetaId }
        if (matchingIds.isNotEmpty()) {
            runCatching {
                if (moveToTrash) {
                    vaultTrashStateMachine.get().moveToTrash(matchingIds)
                } else {
                    vaultTrashStateMachine.get().lockToVault(matchingIds)
                }
            }
        }
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return matchingIds.size
    }

    private suspend fun transitionSenderInVaultTrash(
        senderAddress: String,
        moveToTrash: Boolean,
    ): Int {
        val normalized = senderAddress.trim()
        if (normalized.isEmpty()) return 0
        runCatching { telephonySyncReconciler.get().reconcileWithProvider() }
        val dao = privateSmsDatabase.get().vaultTrashDao()
        val matchingIds = dao.getMessagesByState(MessageStorageState.PROVIDER_BACKED)
            .filter { meta -> meta.address.equals(normalized, ignoreCase = true) }
            .map { it.messageMetaId }
        if (matchingIds.isNotEmpty()) {
            runCatching {
                if (moveToTrash) {
                    vaultTrashStateMachine.get().moveToTrash(matchingIds)
                } else {
                    vaultTrashStateMachine.get().lockToVault(matchingIds)
                }
            }
        }
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return matchingIds.size
    }

    private fun extractComposeDraftFromActivityIntent(source: Intent?): ComposeDraftPayload? {
        if (source == null) return null
        if (!source.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false)) {
            return null
        }
        return ComposeDraftPayload(
            recipients = source.getStringExtra(ComposeDestination.EXTRA_RECIPIENTS).orEmpty(),
            body = source.getStringExtra(ComposeDestination.EXTRA_BODY).orEmpty(),
        )
    }

    private fun clearComposeExtras(target: Intent?) {
        target?.removeExtra(ComposeDestination.EXTRA_OPEN_COMPOSE)
        target?.removeExtra(ComposeDestination.EXTRA_RECIPIENTS)
        target?.removeExtra(ComposeDestination.EXTRA_BODY)
    }
}

private fun emptyVaultTrashInventory(): VaultTrashInventory = VaultTrashInventory(
    vaultConversationCount = 0,
    vaultMessageCount = 0,
    vaultMmsPhotoCount = 0,
    isVaultBiometricLocked = true,
    recycleBinMessageCount = 0,
    recycleBinMmsCount = 0,
    recycleBinLeadItemTitle = null,
    hiddenThreads = emptyList(),
)

@Composable
private fun MainWorkspaceShell(
    appName: String,
    isSmsRoleHeld: Boolean,
    sortingState: InboxSortingState,
    activeSection: PrimarySectionTab,
    onSelectSection: (PrimarySectionTab) -> Unit,
    passbookState: PassbookUiState,
    onToggleHideBalances: () -> Unit,
    onToggleFinanceLock: () -> Unit,
    onSelectTransaction: (String?) -> Unit,
    onApplyOverride: (String, FinancialTransactionState, String?) -> Unit,
    onConfirmReminder: (String) -> Unit = {},
    onDismissReminder: (String) -> Unit = {},
    onHighlightSms: (String?) -> Unit,
    onOpenSettingsClick: () -> Unit,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    threads: List<InboxThreadSummary> = emptyList(),
    recentOtps: List<ExtractedOtp> = emptyList(),
    onCopyOtp: (ExtractedOtp, Boolean) -> Unit = { _, _ -> },
    onSearchFts: suspend (String) -> List<PassbookSmsRecord> = { emptyList() },
    vaultTrashInventory: VaultTrashInventory = emptyVaultTrashInventory(),
    statusBannerMessage: String? = null,
    onDismissStatusBanner: () -> Unit = {},
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    visibleInboxMessagesFlow: Flow<List<MessageMetaRecord>> = flowOf(emptyList()),
    searchInboxMessages: suspend (String) -> List<MessageMetaRecord> = { emptyList() },
    onOpenComposeClick: () -> Unit = {},
    onOpenRemindersClick: () -> Unit = {},
    onOpenSchedulerClick: () -> Unit = {},
    onOpenThreadClick: (InboxThreadSummary) -> Unit = {},
    onOpenSearchConversation: (String) -> Unit = {},
    onLockThreadsToVault: (List<InboxThreadSummary>) -> Unit = {},
    onMoveThreadsToTrash: (List<InboxThreadSummary>) -> Unit = {},
) {
    var searchQuery by remember { mutableStateOf("") }
    val visibleInboxMessages by visibleInboxMessagesFlow.collectAsStateWithLifecycle(
        initialValue = emptyList(),
    )
    var searchResults by remember { mutableStateOf<List<MessageMetaRecord>>(emptyList()) }
    var resolvedSearchQuery by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(searchQuery, visibleInboxMessages) {
        val nextResults = if (searchQuery.isBlank()) {
            visibleInboxMessages.filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
        } else {
            runCatching { searchInboxMessages(searchQuery) }
                .getOrDefault(emptyList())
                .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
        }
        searchResults = nextResults
        resolvedSearchQuery = searchQuery
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        bottomBar = {
            PrimaryBottomNavigation(
                currentTab = activeSection,
                onSelectTab = onSelectSection,
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            when (activeSection) {
                PrimarySectionTab.MESSAGES -> {
                    if (passbookState.highlightedSmsId != null) {
                        Column(modifier = Modifier.fillMaxSize()) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = "All Messages",
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                FilterChip(
                                    selected = false,
                                    onClick = { onHighlightSms(null) },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                    label = { Text("Back to Inbox") },
                                )
                            }
                            AllMessagesScreen(
                                messages = passbookState.messages,
                                highlightedSmsId = passbookState.highlightedSmsId,
                            )
                        }
                    } else {
                        InboxHomeScreen(
                            appName = appName,
                            isSmsRoleHeld = isSmsRoleHeld,
                            sortingState = sortingState,
                            threads = threads,
                            recentOtps = recentOtps,
                            onCopyOtp = onCopyOtp,
                            vaultTrashInventory = vaultTrashInventory,
                            statusBannerMessage = statusBannerMessage,
                            onDismissStatusBanner = onDismissStatusBanner,
                            capabilities = capabilities,
                            onOpenSettingsClick = onOpenSettingsClick,
                            onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
                            onOpenComposeClick = onOpenComposeClick,
                            onOpenRemindersClick = onOpenRemindersClick,
                            onOpenSchedulerClick = onOpenSchedulerClick,
                            onOpenThreadClick = onOpenThreadClick,
                            onLockThreadsToVault = onLockThreadsToVault,
                            onMoveThreadsToTrash = onMoveThreadsToTrash,
                            onOpenGuidedOffboarding = {
                                onOpenVaultAndRecycleBinClick?.invoke()
                            },
                            onRequestDefaultSmsRole = onOpenSettingsClick,
                        )
                    }
                }

                PrimarySectionTab.FINANCE -> PassbookScreen(
                    state = passbookState,
                    onToggleHideBalances = onToggleHideBalances,
                    onToggleFinanceLock = onToggleFinanceLock,
                    onSelectTransaction = onSelectTransaction,
                    onApplyOverride = onApplyOverride,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                )

                PrimarySectionTab.REMINDERS -> RemindersScreen(
                    reminders = passbookState.allReminders,
                    capabilities = capabilities,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                    onConfirmReminder = onConfirmReminder,
                    onDismissReminder = onDismissReminder,
                )

                PrimarySectionTab.SEARCH -> OfflineSearchTab(
                    results = if (resolvedSearchQuery == searchQuery) searchResults else emptyList(),
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onOpenConversation = onOpenSearchConversation,
                    passbookState = passbookState,
                    onSearchFts = onSearchFts,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                )
            }
        }
    }
}

@Composable
fun InboxHomeScreen(
    appName: String,
    isSmsRoleHeld: Boolean,
    sortingState: InboxSortingState,
    onOpenSettingsClick: () -> Unit,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    onOpenSampleConversationClick: () -> Unit = {},
    onOpenRemindersClick: () -> Unit = {},
    onOpenSchedulerClick: () -> Unit = {},
    threads: List<InboxThreadSummary> = emptyList(),
    recentOtps: List<ExtractedOtp> = emptyList(),
    onCopyOtp: (ExtractedOtp, Boolean) -> Unit = { _, _ -> },
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    onOpenComposeClick: () -> Unit = {},
    onOpenThreadClick: (InboxThreadSummary) -> Unit = { onOpenSampleConversationClick() },
    vaultTrashInventory: VaultTrashInventory = emptyVaultTrashInventory(),
    statusBannerMessage: String? = null,
    onDismissStatusBanner: () -> Unit = {},
    onLockThreadsToVault: (List<InboxThreadSummary>) -> Unit = {},
    onMoveThreadsToTrash: (List<InboxThreadSummary>) -> Unit = {},
    onOpenGuidedOffboarding: () -> Unit = { onOpenVaultAndRecycleBinClick?.invoke() },
    onRequestDefaultSmsRole: () -> Unit = onOpenSettingsClick,
    modifier: Modifier = Modifier,
) {
    var selectedTab by remember { mutableStateOf(InboxFilterTab.ALL_MESSAGES) }
    var phishingWhyThread by remember { mutableStateOf<InboxThreadSummary?>(null) }
    var selectedThreadKeys by remember { mutableStateOf(setOf<String>()) }
    val visibleThreads = remember(threads, selectedTab) {
        threads.filter { it.matchesFilter(selectedTab) }
    }
    val selectedThreads = remember(threads, selectedThreadKeys) {
        threads.filter { it.threadKey in selectedThreadKeys }
    }
    val isSelectionMode = selectedThreadKeys.isNotEmpty()

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (isSelectionMode) {
                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(InboxTestTags.SELECTION_TOP_BAR),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 64.dp)
                            .padding(horizontal = 8.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            IconButton(
                                onClick = { selectedThreadKeys = emptySet() },
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_CLOSE_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Close,
                                    contentDescription = "Close selection",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                            Text(
                                text = "${selectedThreadKeys.size} selected",
                                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.onPrimary,
                                modifier = Modifier.testTag(InboxTestTags.SELECTION_COUNT_TEXT),
                            )
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    onLockThreadsToVault(targets)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Lock to Vault",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                            TextButton(
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    onMoveThreadsToTrash(targets)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_MOVE_TO_TRASH_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Move to Trash",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }
                        }
                    }
                }
            } else {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = appName,
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OfflinePrivateBadge()
                        if (onOpenVaultAndRecycleBinClick != null) {
                            IconButton(
                                onClick = onOpenVaultAndRecycleBinClick,
                                modifier = Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("inbox_open_vault_button"),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Lock,
                                    contentDescription = "Vault & Recycle Bin",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        IconButton(
                            onClick = onOpenSettingsClick,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(InboxTestTags.OPEN_SETTINGS_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Settings,
                                contentDescription = "Open Settings",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        floatingActionButton = {
            ExtendedFloatingActionButton(
                onClick = onOpenComposeClick,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag(InboxTestTags.NEW_MESSAGE_FAB),
                shape = CircleShape,
                containerColor = MaterialTheme.colorScheme.primaryContainer,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                icon = {
                    Icon(
                        imageVector = Icons.Filled.Edit,
                        contentDescription = null,
                    )
                },
                text = {
                    Text(
                        text = "New message",
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!isSmsRoleHeld && !vaultTrashInventory.hasHiddenItems) {
                LostDefaultSmsBanner(
                    appName = appName,
                    onRestoreClick = onOpenSettingsClick,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                InboxFilterTab.entries.forEach { tab ->
                    val isSelected = selectedTab == tab
                    InboxCategoryChip(
                        label = tab.label,
                        isSelected = isSelected,
                        onClick = { selectedTab = tab },
                        modifier = Modifier.testTag(InboxTestTags.filterChip(tab)),
                    )
                }
            }

            if (vaultTrashInventory.hasHiddenItems) {
                DefaultSmsRoleBanner(
                    isDefaultSmsApp = isSmsRoleHeld,
                    inventory = vaultTrashInventory,
                    onOpenGuidedOffboarding = onOpenGuidedOffboarding,
                    onRequestDefaultSmsRole = onRequestDefaultSmsRole,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            if (!statusBannerMessage.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 4.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                        .testTag(InboxTestTags.VAULT_STATUS_BANNER),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            text = statusBannerMessage,
                            style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.Medium),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.weight(1f),
                        )
                        TextButton(
                            onClick = onDismissStatusBanner,
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = "Dismiss",
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            InboxSortingStatusCard(
                sortingState = sortingState,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (recentOtps.isNotEmpty() && selectedTab == InboxFilterTab.ALL_MESSAGES) {
                RecentOtpsStrip(
                    otps = recentOtps,
                    onCopyOtp = onCopyOtp,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            if (visibleThreads.isEmpty()) {
                InboxEmptyThreadsCard(
                    selectedTab = selectedTab,
                    onShowAllClick = { selectedTab = InboxFilterTab.ALL_MESSAGES },
                    modifier = Modifier
                        .padding(horizontal = 16.dp, vertical = 8.dp)
                        .testTag(InboxTestTags.EMPTY_STATE),
                )
                if (capabilities.hasUpcomingGatedCapabilities) {
                    InboxCapabilityNoticeCard(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .testTag(InboxTestTags.THREADS_LIST),
                    contentPadding = PaddingValues(bottom = 96.dp),
                ) {
                    itemsIndexed(
                        items = visibleThreads,
                        key = { _, item -> item.threadKey },
                    ) { index, thread ->
                        val isThreadSelected = thread.threadKey in selectedThreadKeys
                        InboxThreadRow(
                            thread = thread,
                            paletteIndex = index,
                            isSelected = isThreadSelected,
                            onClick = {
                                if (isSelectionMode) {
                                    selectedThreadKeys = if (isThreadSelected) {
                                        selectedThreadKeys - thread.threadKey
                                    } else {
                                        selectedThreadKeys + thread.threadKey
                                    }
                                } else {
                                    onOpenThreadClick(thread)
                                }
                            },
                            onLongClick = {
                                selectedThreadKeys = if (isThreadSelected) {
                                    selectedThreadKeys - thread.threadKey
                                } else {
                                    selectedThreadKeys + thread.threadKey
                                }
                            },
                            onPhishingWhyClick = { phishingWhyThread = thread },
                        )
                        if (index < visibleThreads.lastIndex) {
                            HorizontalDivider(
                                color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                            )
                        }
                    }
                    if (capabilities.hasUpcomingGatedCapabilities) {
                        item(key = "gated_capabilities_notice") {
                            InboxCapabilityNoticeCard(
                                modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                            )
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Open Smart Reminders",
                            onClick = onOpenRemindersClick,
                        )
                        .testTag("inbox_open_reminders_card"),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Reminders",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Direct Boot travel & bill alerts",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                Surface(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 56.dp)
                        .clickable(
                            role = Role.Button,
                            onClickLabel = "Open Scheduled Messages queue",
                            onClick = onOpenSchedulerClick,
                        )
                        .testTag("inbox_open_scheduler_card"),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = "Scheduled SMS",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = "Per-segment radio ledger",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }

    phishingWhyThread?.let { flaggedThread ->
        AlertDialog(
            onDismissRequest = { phishingWhyThread = null },
            modifier = Modifier.testTag("inbox_phishing_why_dialog"),
            title = {
                Text(
                    text = flaggedThread.phishingWarningTitle ?: "Possible phishing detected",
                    style = MaterialTheme.typography.titleMedium,
                )
            },
            text = {
                Text(
                    text = flaggedThread.phishingWarningDescription
                        ?: "This message triggered on-device scam heuristics. Auto-linking is disabled.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        phishingWhyThread = null
                        onOpenThreadClick(flaggedThread)
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Inspect thread")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { phishingWhyThread = null },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text("Close")
                }
            },
        )
    }
}

@Composable
private fun RecentOtpsStrip(
    otps: List<ExtractedOtp>,
    onCopyOtp: (ExtractedOtp, Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val nowMs = System.currentTimeMillis()
    Column(
        modifier = modifier
            .fillMaxWidth()
            .testTag(InboxTestTags.RECENT_OTPS_SECTION),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = "Recent OTPs",
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            otps.take(4).forEach { otp ->
                val remainingMins = otp.remainingMinutes(nowMs)
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)),
                    shadowElevation = 2.dp,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = otp.serviceName,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Surface(
                                shape = CircleShape,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                            ) {
                                Text(
                                    text = "Expires in ${remainingMins}m",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }

                        Text(
                            text = otp.formattedCode,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )

                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Button(
                                onClick = { onCopyOtp(otp, false) },
                                shape = CircleShape,
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                                    contentColor = MaterialTheme.colorScheme.onPrimary,
                                ),
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.otpCopyButton(otp.messageId)),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.ContentCopy,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Copy",
                                    modifier = Modifier.padding(start = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }

                            OutlinedButton(
                                onClick = { onCopyOtp(otp, true) },
                                shape = CircleShape,
                                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.otpCopyDeleteButton(otp.messageId)),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.DeleteOutline,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Text(
                                    text = "Copy & Delete",
                                    modifier = Modifier.padding(start = 6.dp),
                                    style = MaterialTheme.typography.labelLarge,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxCapabilityNoticeCard(
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(InboxTestTags.CAPABILITY_INFO_CARD),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Icon(
                imageVector = Icons.Outlined.Info,
                contentDescription = null,
                modifier = Modifier
                    .padding(top = 1.dp)
                    .size(18.dp),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = "OTP strip, travel reminders, and extended scam shield are coming in a future update. Only TRAI sorting, Passbook, and AutoPay reminders are active now.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun OfflineSearchTab(
    results: List<MessageMetaRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    passbookState: PassbookUiState? = null,
    onSearchFts: (suspend (String) -> List<PassbookSmsRecord>)? = null,
    onOpenSourceSms: ((String) -> Unit)? = null,
) {
    val providerBackedResults = remember(results) {
        results.filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
    }
    var ftsResults by remember { mutableStateOf<List<PassbookSmsRecord>>(emptyList()) }
    var resolvedFtsQuery by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(query, passbookState?.messages) {
        val messages = passbookState?.messages.orEmpty()
        val nextResults = when {
            passbookState == null || onSearchFts == null -> emptyList()
            query.isBlank() -> messages
            else -> {
                val dbMatches = runCatching { onSearchFts(query) }.getOrDefault(emptyList())
                if (dbMatches.isNotEmpty()) {
                    dbMatches
                } else {
                    messages.filter {
                        it.body.contains(query, ignoreCase = true) ||
                            it.senderAddress.contains(query, ignoreCase = true) ||
                            it.category.contains(query, ignoreCase = true) ||
                            it.smsId.contains(query, ignoreCase = true)
                    }
                }
            }
        }
        ftsResults = nextResults
        resolvedFtsQuery = query
    }

    val visibleFtsResults = if (resolvedFtsQuery == query) ftsResults else emptyList()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("Offline Search (RRN, UMN, Merchant, Sender)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(InboxTestTags.OFFLINE_SEARCH_INPUT),
        )
        if (providerBackedResults.isNotEmpty()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .testTag(InboxTestTags.OFFLINE_SEARCH_RESULTS),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(
                    items = providerBackedResults,
                    key = { it.messageMetaId },
                ) { record ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 56.dp)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "Open ${record.displayTitle} conversation",
                                onClick = { onOpenConversation(record.address) },
                            )
                            .testTag("offline_search_result_${record.messageMetaId}"),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)),
                    ) {
                        Column(
                            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = record.displayTitle.ifBlank { record.address },
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = record.previewSummary,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        } else if (passbookState != null && visibleFtsResults.isNotEmpty()) {
            AllMessagesScreen(
                messages = visibleFtsResults,
                highlightedSmsId = passbookState.highlightedSmsId,
                modifier = Modifier.clickable {
                    visibleFtsResults.firstOrNull()?.let { sms ->
                        onOpenSourceSms?.invoke(sms.smsId)
                    }
                },
            )
        } else {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Text(
                    text = if (query.isBlank()) {
                        "Search visible inbox messages offline. Vault and Recycle Bin items are excluded."
                    } else {
                        "No matching inbox messages found."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(16.dp),
                )
            }
        }
    }
}

@Composable
private fun PrimaryBottomNavigation(
    currentTab: PrimarySectionTab,
    onSelectTab: (PrimarySectionTab) -> Unit,
) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        shadowElevation = 2.dp,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceAround,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BottomNavPill(
                tab = PrimarySectionTab.MESSAGES,
                icon = Icons.Outlined.Sms,
                selected = currentTab == PrimarySectionTab.MESSAGES,
                onClick = { onSelectTab(PrimarySectionTab.MESSAGES) },
            )
            BottomNavPill(
                tab = PrimarySectionTab.REMINDERS,
                icon = Icons.Outlined.NotificationsActive,
                selected = currentTab == PrimarySectionTab.REMINDERS,
                onClick = { onSelectTab(PrimarySectionTab.REMINDERS) },
            )
            BottomNavPill(
                tab = PrimarySectionTab.FINANCE,
                icon = if (currentTab == PrimarySectionTab.FINANCE) {
                    Icons.Filled.AccountBalanceWallet
                } else {
                    Icons.Outlined.AccountBalanceWallet
                },
                selected = currentTab == PrimarySectionTab.FINANCE,
                onClick = { onSelectTab(PrimarySectionTab.FINANCE) },
            )
            BottomNavPill(
                tab = PrimarySectionTab.SEARCH,
                icon = Icons.Outlined.Search,
                selected = currentTab == PrimarySectionTab.SEARCH,
                onClick = { onSelectTab(PrimarySectionTab.SEARCH) },
            )
        }
    }
}

@Composable
private fun BottomNavPill(
    tab: PrimarySectionTab,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val bgColor = if (selected) MaterialTheme.colorScheme.primaryContainer else Color.Transparent
    val fgColor = if (selected) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant

    Column(
        modifier = Modifier
            .sizeIn(minWidth = 64.dp, minHeight = 48.dp)
            .background(bgColor, RoundedCornerShape(50))
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp)
            .testTag("nav_tab_${tab.name}"),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Icon(
            imageVector = icon,
            contentDescription = tab.label,
            tint = fgColor,
            modifier = Modifier.size(22.dp),
        )
        Text(
            text = tab.label,
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = fgColor,
        )
    }
}

@Composable
private fun InboxCategoryChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .heightIn(min = 48.dp)
            .semantics {
                role = Role.Tab
                selected = isSelected
            },
        shape = CircleShape,
        color = if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = if (isSelected) {
            null
        } else {
            BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
        },
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge.copy(
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                ),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.onSurfaceVariant
                },
            )
        }
    }
}

@Composable
private fun InboxSortingStatusCard(
    sortingState: InboxSortingState,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(InboxTestTags.SORTING_STATUS_CARD),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.VerifiedUser,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primaryContainer,
                )
                val statusText = when (sortingState) {
                    InboxSortingState.BlockedUntilOnboardingComplete ->
                        "Setup pending · Inbox sorting waits until default SMS setup completes."
                    InboxSortingState.PausedDefaultSmsRoleLost ->
                        "Background inbox sorting paused · Restore default SMS access in Settings."
                    is InboxSortingState.SortingInBackground ->
                        "Sorting inbox on-device · ${sortingState.processedMessages} SMS & MMS scanned"
                    is InboxSortingState.UpToDate ->
                        "Smart inbox up to date · ${sortingState.categorizedMessages} SMS & MMS stored in Android Telephony"
                }
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (sortingState is InboxSortingState.SortingInBackground) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun InboxThreadRow(
    thread: InboxThreadSummary,
    paletteIndex: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onPhishingWhyClick: () -> Unit = {},
) {
    val (avatarBg, avatarFg) = avatarPaletteFor(paletteIndex)
    val rowBg = if (isSelected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.70f)
    } else {
        MaterialTheme.colorScheme.surface
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 76.dp)
            .background(rowBg)
            .combinedClickable(
                role = Role.Button,
                onClickLabel = if (isSelected) {
                    "Deselect ${thread.displayTitle}"
                } else {
                    "Open ${thread.displayTitle} conversation"
                },
                onLongClickLabel = "Select ${thread.displayTitle} for Vault or Trash",
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .semantics { selected = isSelected }
            .padding(horizontal = 16.dp, vertical = 14.dp)
            .testTag(InboxTestTags.threadRow(thread.threadKey)),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .size(48.dp)
                .background(
                    color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else avatarBg,
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            if (isSelected) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
            } else {
                Text(
                    text = thread.avatarInitials,
                    style = MaterialTheme.typography.titleMedium,
                    color = avatarFg,
                )
            }
        }

        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = thread.displayTitle,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (thread.isUnread) FontWeight.Bold else FontWeight.Medium,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.padding(start = 8.dp),
                ) {
                    if (thread.isUnread) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .background(
                                    color = MaterialTheme.colorScheme.primaryContainer,
                                    shape = CircleShape,
                                )
                                .semantics { contentDescription = "Unread" },
                        )
                    }
                    if (thread.formattedTimestamp.isNotEmpty()) {
                        Text(
                            text = thread.formattedTimestamp,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontWeight = if (thread.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                            ),
                            color = if (thread.isUnread) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                if (thread.isMms) {
                    Icon(
                        imageVector = Icons.Filled.Image,
                        contentDescription = "MMS attachment",
                        modifier = Modifier
                            .padding(top = 2.dp)
                            .size(16.dp),
                        tint = MaterialTheme.colorScheme.primaryContainer,
                    )
                }
                Text(
                    text = thread.snippet,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontWeight = if (thread.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                    ),
                    color = if (thread.isUnread) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val hasBadges = thread.isOtp ||
                thread.smartTags.isNotEmpty() ||
                thread.hasAutoPayNotice ||
                thread.simBadgeLabel != null ||
                thread.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE
            if (hasBadges) {
                Row(
                    modifier = Modifier
                        .padding(top = 4.dp)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val showOtpTag = thread.isOtp || thread.smartTags.contains(ThreadSmartTag.OTP)
                    if (showOtpTag) {
                        InboxThreadBadge(
                            text = "OTP",
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                            bold = true,
                        )
                    }
                    if (thread.smartTags.contains(ThreadSmartTag.PASSBOOK)) {
                        InboxThreadBadge(
                            text = "Passbook",
                            backgroundColor = Color(0xFFD7F4EB),
                            contentColor = Color(0xFF00513D),
                            bold = true,
                        )
                    }
                    if (thread.smartTags.contains(ThreadSmartTag.REMINDER)) {
                        InboxThreadBadge(
                            text = "Reminder",
                            backgroundColor = Color(0xFFFFEFC7),
                            contentColor = Color(0xFF6B4700),
                            bold = true,
                        )
                    }
                    if (thread.smartTags.contains(ThreadSmartTag.BILL)) {
                        InboxThreadBadge(
                            text = "Bill",
                            backgroundColor = Color(0xFFE3E8FF),
                            contentColor = Color(0xFF1E3A8A),
                            bold = true,
                        )
                    }
                    if (thread.hasAutoPayNotice) {
                        InboxThreadBadge(
                            text = "AutoPay",
                            backgroundColor = Color(0xFFFFDCC3),
                            contentColor = Color(0xFF6E3900),
                            bold = true,
                        )
                    }
                    if (thread.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE) {
                        InboxThreadBadge(
                            text = "Retry MMS",
                            backgroundColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            bold = true,
                        )
                    }
                    thread.simBadgeLabel?.let { simLabel ->
                        InboxThreadBadge(
                            text = simLabel,
                            backgroundColor = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            bold = false,
                        )
                    }
                }
            }

            if (thread.phishingWarningTitle != null) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.45f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = "Phishing warning",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = thread.phishingWarningTitle!!,
                            modifier = Modifier.weight(1f),
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        TextButton(
                            onClick = onPhishingWhyClick,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(InboxTestTags.inboxPhishingWhyButton(thread.threadKey)),
                        ) {
                            Text(
                                text = "Why",
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxThreadBadge(
    text: String,
    backgroundColor: Color,
    contentColor: Color,
    bold: Boolean,
) {
    Surface(
        shape = CircleShape,
        color = backgroundColor,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style = MaterialTheme.typography.labelSmall.copy(
                fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
            ),
            color = contentColor,
        )
    }
}

@Composable
private fun InboxEmptyThreadsCard(
    selectedTab: InboxFilterTab,
    onShowAllClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = "No conversations in ${selectedTab.label}",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Incoming SMS and MMS saved to Android Telephony appear here automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (selectedTab != InboxFilterTab.ALL_MESSAGES) {
                Surface(
                    onClick = onShowAllClick,
                    modifier = Modifier
                        .padding(top = 6.dp)
                        .heightIn(min = 48.dp),
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Box(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = "View All Messages",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun avatarPaletteFor(index: Int): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    return when (index % 4) {
        0 -> scheme.secondaryContainer to scheme.primary
        1 -> Color(0xFFABF0E3) to Color(0xFF00201C)
        2 -> scheme.surfaceContainerHigh to scheme.onSurfaceVariant
        else -> Color(0xFFFFDBD0) to Color(0xFF370E02)
    }
}
