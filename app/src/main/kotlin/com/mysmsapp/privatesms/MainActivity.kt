package com.mysmsapp.privatesms

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Key
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.produceState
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
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.mysmsapp.privatesms.core.database.LegacyDatabaseImporter
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ComposeDraftPayload
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.GeneralSmartReminder
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.OtpCardModel
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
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
import com.mysmsapp.privatesms.feature.inbox.AllMessagesScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.DefaultSmsRoleBanner
import com.mysmsapp.privatesms.feature.inbox.InboxMessagesRepository
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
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
import com.mysmsapp.privatesms.feature.settings.VaultPinSheet
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import java.text.NumberFormat
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object AppRoutes {
    const val ONBOARDING = "onboarding"
    const val INBOX = "inbox"
    const val CONVERSATION = "conversation"
    const val CONVERSATION_ARG_THREAD_KEY = "threadKey"
    const val CONVERSATION_ARG_SENDER = "senderAddress"
    const val CONVERSATION_ARG_THREAD_ID = "threadId"
    const val CONVERSATION_PATTERN =
        "$CONVERSATION?$CONVERSATION_ARG_SENDER={$CONVERSATION_ARG_SENDER}&$CONVERSATION_ARG_THREAD_ID={$CONVERSATION_ARG_THREAD_ID}&$CONVERSATION_ARG_THREAD_KEY={$CONVERSATION_ARG_THREAD_KEY}"
    const val COMPOSE = ComposeDestination.ROUTE
    const val REMINDERS = RemindersDestination.ROUTE
    const val SCHEDULER = SchedulerDestination.ROUTE
    const val SETTINGS = "settings"
    const val VAULT_AND_RECYCLE_BIN = "vault_and_recycle_bin"
    const val BACKUP = "backup"

    fun conversationRoute(
        senderAddress: String,
        threadId: Long = -1L,
        threadKey: String = senderAddress,
    ): String =
        "$CONVERSATION?$CONVERSATION_ARG_SENDER=${Uri.encode(senderAddress)}&$CONVERSATION_ARG_THREAD_ID=$threadId&$CONVERSATION_ARG_THREAD_KEY=${Uri.encode(threadKey)}"
}

object InboxTestTags {
    const val LOADING_GATE = "main_onboarding_loading_gate"
    const val OPEN_SETTINGS_BUTTON = "inbox_open_settings_button"
    const val SORTING_STATUS_CARD = "inbox_sorting_status_card"
    const val RECENT_OTP_STRIP = "inbox_recent_otp_strip"
    const val CAPABILITY_INFO_CARD = "inbox_capability_info_card"
    const val NEW_MESSAGE_FAB = "inbox_new_message_fab"
    const val THREADS_LIST = "inbox_threads_list"
    const val EMPTY_STATE = "inbox_empty_state"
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
}

enum class PrimarySectionTab(val label: String) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search"),
}

private const val CONTENT_OBSERVER_DEBOUNCE_MS = 250L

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
    lateinit var privacySafeLogger: PrivacySafeLogger

    @Inject
    lateinit var legacyDatabaseImporter: Lazy<LegacyDatabaseImporter>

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
        val bootstrapMetadata = getBootstrapMetadataUseCase()

        lifecycleScope.launch(Dispatchers.IO) {
            runCatching {
                legacyDatabaseImporter.get().importIfNeeded()
            }
        }

        extractComposeDraftFromActivityIntent(intent)?.let { draft ->
            pendingComposeDraft.value = draft
        }
        addOnNewIntentListener(newIntentListener)

        setContent {
            MySmsTheme {
                val onboardingState by onboardingStateStore.completionState.collectAsStateWithLifecycle()
                val composeDraft by pendingComposeDraft.collectAsStateWithLifecycle()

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
                    val workspaceViewModel: LiveWorkspaceViewModel = hiltViewModel()
                    val liveMessages by workspaceViewModel.liveMessages.collectAsStateWithLifecycle()
                    val passbookOverrides by workspaceViewModel.passbookOverrides.collectAsStateWithLifecycle()
                    val recentOtps by workspaceViewModel.recentOtps.collectAsStateWithLifecycle()
                    val generalReminders by workspaceViewModel.generalReminders.collectAsStateWithLifecycle()
                    val capabilities = IntelligenceCapabilityFlags.ReleaseDefault
                    val preLockScope = rememberCoroutineScope()
                    var pendingVaultLockAction by remember { mutableStateOf<PendingVaultLockAction?>(null) }
                    var preLockPinError by remember { mutableStateOf<String?>(null) }
                    var isConfiguringPreLockPin by remember { mutableStateOf(false) }
                    val passbookViewModel = remember {
                        PassbookViewModel(
                            onOverridePersisted = workspaceViewModel::savePassbookOverride,
                        )
                    }
                    LaunchedEffect(liveMessages, passbookOverrides) {
                        passbookViewModel.updateLiveCorpus(
                            messages = liveMessages,
                            persistedOverrides = passbookOverrides,
                        )
                    }
                    val passbookState by passbookViewModel.uiState.collectAsStateWithLifecycle()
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

                    Box(modifier = Modifier.fillMaxSize()) {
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
                            val liveSortState by workspaceViewModel.sortingState.collectAsStateWithLifecycle()
                            val pagedThreads = workspaceViewModel.pagedThreads.collectAsLazyPagingItems()
                            val pagedSearchResults = workspaceViewModel.pagedSearchResults.collectAsLazyPagingItems()
                            val fallbackThreads by backgroundInboxSorter.threads.collectAsStateWithLifecycle()
                            var isRoleHeld by remember { mutableStateOf(smsRoleController.isSmsRoleHeld()) }
                            var activeSection by remember { mutableStateOf(PrimarySectionTab.MESSAGES) }
                            var inboxStatusBanner by remember { mutableStateOf<String?>(null) }
                            val resumeScope = rememberCoroutineScope()

                            val vaultInventory by produceState(initialValue = emptyVaultTrashInventory()) {
                                val inventoryFlow = withContext(Dispatchers.IO) {
                                    val authMgr = vaultAuthSessionManager.get()
                                    val lockedFlow = authMgr.isUnlocked.map { unlocked -> !unlocked }
                                    vaultTrashStateMachine.get().observeInventory(lockedFlow)
                                }
                                inventoryFlow.collect { value = it }
                            }
                            val visibleInboxMessagesFlow = remember {
                                flow {
                                    val repo = withContext(Dispatchers.IO) {
                                        inboxMessagesRepository.get()
                                    }
                                    emitAll(repo.observeVisibleInboxMessages())
                                }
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
                                workspaceViewModel.refreshIndexing()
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
                                val observerHandler = Handler(Looper.getMainLooper())
                                val debouncedRefresh = Runnable {
                                    backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
                                    workspaceViewModel.refreshIndexing()
                                }
                                val sorterObserver = if (
                                    onboardingState == OnboardingCompletionState.Completed &&
                                    isRoleHeld
                                ) {
                                    object : ContentObserver(observerHandler) {
                                        override fun onChange(selfChange: Boolean) {
                                            observerHandler.removeCallbacks(debouncedRefresh)
                                            observerHandler.postDelayed(
                                                debouncedRefresh,
                                                CONTENT_OBSERVER_DEBOUNCE_MS,
                                            )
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
                                var disposed = false
                                var syncObserver: TelephonyContentObserver? = null
                                val syncRegistrationJob = if (
                                    onboardingState == OnboardingCompletionState.Completed &&
                                    isRoleHeld
                                ) {
                                    resumeScope.launch(Dispatchers.IO) {
                                        val reconciler = telephonySyncReconciler.get()
                                        if (disposed) return@launch
                                        val obs = TelephonyContentObserver(
                                            reconciler = reconciler,
                                            scope = resumeScope,
                                            ioDispatcher = Dispatchers.IO,
                                        )
                                        syncObserver = obs
                                        runCatching { obs.registerOn(context.contentResolver) }
                                        if (disposed) {
                                            runCatching { obs.unregisterFrom(context.contentResolver) }
                                        }
                                    }
                                } else {
                                    null
                                }
                                onDispose {
                                    disposed = true
                                    syncRegistrationJob?.cancel()
                                    observerHandler.removeCallbacks(debouncedRefresh)
                                    if (sorterObserver != null) {
                                        runCatching {
                                            context.contentResolver.unregisterContentObserver(sorterObserver)
                                        }
                                    }
                                    syncObserver?.let { obs ->
                                        runCatching {
                                            obs.unregisterFrom(context.contentResolver)
                                        }
                                    }
                                }
                            }

                            MainWorkspaceShell(
                                appName = bootstrapMetadata.appName,
                                isSmsRoleHeld = isRoleHeld,
                                sortingState = liveSortState,
                                threads = fallbackThreads,
                                pagedThreads = pagedThreads,
                                pagedSearchResults = pagedSearchResults,
                                recentOtps = recentOtps,
                                generalReminders = generalReminders,
                                vaultTrashInventory = vaultInventory,
                                statusBannerMessage = inboxStatusBanner,
                                onDismissStatusBanner = { inboxStatusBanner = null },
                                activeSection = activeSection,
                                onSelectSection = { activeSection = it },
                                onSelectInboxTab = workspaceViewModel::setSelectedTab,
                                onSearchQueryChanged = workspaceViewModel::setSearchQuery,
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
                                onHighlightSms = passbookViewModel::highlightSourceSms,
                                onOpenSettingsClick = {
                                    navController.navigate(AppRoutes.SETTINGS) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenVaultAndRecycleBinClick = {
                                    navController.navigate(AppRoutes.VAULT_AND_RECYCLE_BIN) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenComposeClick = {
                                    navController.navigate(ComposeDestination.ROUTE) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenRemindersClick = {
                                    navController.navigate(AppRoutes.REMINDERS) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenSchedulerClick = {
                                    navController.navigate(AppRoutes.SCHEDULER) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenThreadClick = { thread ->
                                    navController.navigate(
                                        AppRoutes.conversationRoute(
                                            threadKey = thread.threadKey,
                                            senderAddress = thread.senderAddress,
                                            threadId = thread.threadId,
                                        ),
                                    ) {
                                        launchSingleTop = true
                                    }
                                },
                                onOpenSearchConversation = { sender, threadId ->
                                    navController.navigate(
                                        AppRoutes.conversationRoute(
                                            senderAddress = sender,
                                            threadId = threadId,
                                        ),
                                    ) {
                                        launchSingleTop = true
                                    }
                                },
                                onLockThreadsToVault = { selectedThreads ->
                                    if (!vaultAuthSessionManager.get().isPinConfigured.value) {
                                        preLockPinError = null
                                        pendingVaultLockAction = PendingVaultLockAction.Threads(
                                            threads = selectedThreads,
                                            onLocked = { count ->
                                                inboxStatusBanner = if (count > 0) {
                                                    "Locked $count message(s) into Private Vault."
                                                } else {
                                                    "Locked ${selectedThreads.size} conversation(s) to Private Vault."
                                                }
                                            },
                                        )
                                    } else {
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
                                navArgument(ComposeDestination.ARG_SCHEDULE_UUID) {
                                    type = NavType.StringType
                                    defaultValue = ""
                                },
                                navArgument(ComposeDestination.ARG_OPEN_SCHEDULE_SHEET) {
                                    type = NavType.BoolType
                                    defaultValue = false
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
                                onMessageScheduled = { navController.popBackStack() },
                            )
                        }

                        composable(
                            route = AppRoutes.CONVERSATION_PATTERN,
                            arguments = listOf(
                                navArgument(AppRoutes.CONVERSATION_ARG_THREAD_KEY) {
                                    type = NavType.StringType
                                    defaultValue = ""
                                },
                                navArgument(AppRoutes.CONVERSATION_ARG_SENDER) {
                                    type = NavType.StringType
                                    defaultValue = ""
                                },
                                navArgument(AppRoutes.CONVERSATION_ARG_THREAD_ID) {
                                    type = NavType.LongType
                                    defaultValue = -1L
                                },
                            ),
                        ) { backStackEntry ->
                            // Navigation Compose decodes query parameter arguments once automatically.
                            val rawKey = backStackEntry.arguments
                                ?.getString(AppRoutes.CONVERSATION_ARG_THREAD_KEY)
                                .orEmpty()
                            val senderAddress = backStackEntry.arguments
                                ?.getString(AppRoutes.CONVERSATION_ARG_SENDER)
                                .orEmpty()
                            val threadKey = rawKey.ifBlank { senderAddress }
                            val senderArg = senderAddress.ifBlank { threadKey }
                            val threadId = backStackEntry.arguments
                                ?.getLong(AppRoutes.CONVERSATION_ARG_THREAD_ID)
                                ?: -1L
                            val conversationViewModel: LiveConversationViewModel = hiltViewModel()
                            val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
                            val conversationScope = rememberCoroutineScope()
                            val conversationFlow = remember(threadKey) {
                                workspaceViewModel.observeConversation(threadKey)
                            }
                            val conversation by conversationFlow.collectAsStateWithLifecycle(
                                initialValue = LiveConversationPayload(
                                    threadKey = threadKey,
                                    senderAddress = senderArg,
                                    messages = emptyList(),
                                    scamSignals = emptyMap(),
                                ),
                            )
                            val resolvedSender = conversation.senderAddress.ifBlank { senderArg }

                            val phoneStatePermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                                contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
                            ) { granted ->
                                conversationViewModel.onSimPermissionResult(granted)
                            }

                            LaunchedEffect(resolvedSender, threadId) {
                                conversationViewModel.bindConversation(
                                    senderAddress = resolvedSender,
                                    threadId = threadId,
                                )
                            }

                            val effectiveMessages = if (conversationState.messages.isNotEmpty()) {
                                conversationState.messages
                            } else {
                                conversation.messages
                            }
                            val uiState = conversationState.copy(
                                threadHeader = if (resolvedSender.isNotBlank()) {
                                    TraiHeaderParser.parse(resolvedSender)
                                } else {
                                    conversationState.threadHeader
                                },
                                messages = effectiveMessages,
                                selectedMessageId = conversationState.selectedMessageId
                                    ?: effectiveMessages.lastOrNull()?.sms?.messageId,
                                scamSignals = conversation.scamSignals,
                            )

                            ConversationMoveRuleScreen(
                                state = uiState,
                                onBackClick = { navController.popBackStack() },
                                onSelectMessage = conversationViewModel::selectMessageForMove,
                                onSelectDestination = conversationViewModel::selectDestination,
                                onSelectScope = conversationViewModel::selectScope,
                                onApplyScopedMove = {
                                    uiState.selectedItem?.let { target ->
                                        workspaceViewModel.applyScopedMove(
                                            threadKey = threadKey,
                                            item = target,
                                            destination = uiState.selectedDestination,
                                            scope = uiState.selectedScope,
                                        )
                                    }
                                    conversationViewModel.applyScopedMove {
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onJustThisMessageClick = {
                                    uiState.selectedItem?.let { target ->
                                        workspaceViewModel.applyScopedMove(
                                            threadKey = threadKey,
                                            item = target,
                                            destination = uiState.selectedDestination,
                                            scope = RuleScope.JUST_THIS_MESSAGE,
                                        )
                                    }
                                    conversationViewModel.applyJustThisMessageMove {
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onOpenWhyIsThisHere = conversationViewModel::openWhyIsThisHere,
                                onEditRuleFromWhySheet = conversationViewModel::openEditRuleSheet,
                                onDeleteActiveRule = { ruleId ->
                                    conversationViewModel.removeRule(ruleId) {
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onDismissSheet = conversationViewModel::dismissSheet,
                                onReplyDraftChanged = conversationViewModel::onReplyDraftChanged,
                                onSendReply = conversationViewModel::onSendReply,
                                onRetryFailedMessage = conversationViewModel::onRetryFailedMessage,
                                onSelectSim = conversationViewModel::onSelectSim,
                                onRequestSimPermissionRationale = conversationViewModel::onRequestSimPermissionRationale,
                                onConfirmSimPermissionRequest = {
                                    conversationViewModel.dismissSimPermissionRationale()
                                    phoneStatePermissionLauncher.launch(
                                        android.Manifest.permission.READ_PHONE_STATE,
                                    )
                                },
                                onDismissSimPermissionRationale = conversationViewModel::dismissSimPermissionRationale,
                                onLockConversationToVault = {
                                    if (!vaultAuthSessionManager.get().isPinConfigured.value) {
                                        preLockPinError = null
                                        pendingVaultLockAction = PendingVaultLockAction.Conversation(
                                            senderAddress = resolvedSender,
                                            onLocked = { navController.popBackStack() },
                                        )
                                    } else {
                                        conversationScope.launch(Dispatchers.IO) {
                                            transitionSenderInVaultTrash(
                                                senderAddress = resolvedSender,
                                                moveToTrash = false,
                                            )
                                            withContext(Dispatchers.Main) {
                                                navController.popBackStack()
                                            }
                                        }
                                    }
                                },
                                onMoveConversationToTrash = {
                                    conversationScope.launch(Dispatchers.IO) {
                                        transitionSenderInVaultTrash(
                                            senderAddress = resolvedSender,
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
                                capabilities = capabilities,
                                onOpenSourceSms = { smsId ->
                                    passbookViewModel.highlightSourceSms(smsId)
                                    navController.navigate(AppRoutes.INBOX) {
                                        launchSingleTop = true
                                    }
                                },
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
                                onScheduleSmsClick = {
                                    navController.navigate(
                                        ComposeDestination.createRoute(openSchedule = true),
                                    )
                                },
                                onEditScheduledSmsClick = { scheduleUuid ->
                                    navController.navigate(
                                        ComposeDestination.createRoute(scheduleUuid = scheduleUuid),
                                    )
                                },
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

                    val activePendingLock = pendingVaultLockAction
                    if (activePendingLock != null) {
                        PreLockVaultPinGateOverlay(
                            errorMessage = preLockPinError,
                            isBusy = isConfiguringPreLockPin,
                            onDismiss = {
                                pendingVaultLockAction = null
                                preLockPinError = null
                            },
                            onRequestBiometricUnlock = {
                                vaultBiometricAuthenticator.authenticate(
                                    activity = this@MainActivity,
                                    request = VaultBiometricPromptRequest(
                                        title = "Unlock Private Vault",
                                        subtitle = "Verify your identity before setting a Vault PIN",
                                        negativeButtonText = "Cancel",
                                        allowDeviceCredentialFallback = true,
                                    ),
                                    onResult = { result ->
                                        if (result == VaultBiometricAuthResult.Succeeded) {
                                            vaultAuthSessionManager.get().unlockWithBiometricSuccess()
                                            preLockPinError = null
                                        }
                                    },
                                )
                            },
                            onConfirmNewPin = { pin ->
                                if (isConfiguringPreLockPin) {
                                    SecretMemory.zeroize(pin)
                                } else {
                                    isConfiguringPreLockPin = true
                                    preLockScope.launch {
                                        try {
                                            val configured = withContext(Dispatchers.Default) {
                                                val dao = privateSmsDatabase.get().vaultTrashDao()
                                                val hasLegacyVaultItems =
                                                    dao.getMessagesByState(MessageStorageState.VAULT_OWNED).isNotEmpty() ||
                                                        dao.getMessagesByState(MessageStorageState.TRASH_OWNED).any {
                                                            it.originBeforeTrash == MessageStorageState.VAULT_OWNED
                                                        }
                                                runCatching {
                                                    vaultAuthSessionManager.get().configureVaultPin(
                                                        pin = pin,
                                                        hasExistingVaultItems = hasLegacyVaultItems,
                                                    )
                                                }
                                            }
                                            if (configured.isSuccess) {
                                                pendingVaultLockAction = null
                                                preLockPinError = null
                                                when (activePendingLock) {
                                                    is PendingVaultLockAction.Threads -> {
                                                        val count = withContext(Dispatchers.IO) {
                                                            transitionThreadsInVaultTrash(
                                                                threads = activePendingLock.threads,
                                                                moveToTrash = false,
                                                            )
                                                        }
                                                        activePendingLock.onLocked(count)
                                                    }

                                                    is PendingVaultLockAction.Conversation -> {
                                                        withContext(Dispatchers.IO) {
                                                            transitionSenderInVaultTrash(
                                                                senderAddress = activePendingLock.senderAddress,
                                                                moveToTrash = false,
                                                            )
                                                        }
                                                        activePendingLock.onLocked()
                                                    }
                                                }
                                            } else {
                                                preLockPinError =
                                                    "Authenticate with biometrics or device lock before setting a Vault PIN for existing private items."
                                            }
                                        } finally {
                                            SecretMemory.zeroize(pin)
                                            isConfiguringPreLockPin = false
                                        }
                                    }
                                }
                            },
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

private sealed interface PendingVaultLockAction {
    data class Threads(
        val threads: List<InboxThreadSummary>,
        val onLocked: (Int) -> Unit,
    ) : PendingVaultLockAction

    data class Conversation(
        val senderAddress: String,
        val onLocked: () -> Unit,
    ) : PendingVaultLockAction
}

@Composable
internal fun PreLockVaultPinGateOverlay(
    errorMessage: String?,
    isBusy: Boolean,
    onDismiss: () -> Unit,
    onRequestBiometricUnlock: () -> Unit,
    onConfirmNewPin: (CharArray) -> Unit,
) {
    FlagSecureScreenEffect(enabled = true)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.45f))
            .testTag("pre_lock_vault_pin_gate_overlay"),
        contentAlignment = Alignment.BottomCenter,
    ) {
        VaultPinSheet(
            isPinConfigured = false,
            remainingThrottleSeconds = 0L,
            errorMessage = errorMessage,
            isBusy = isBusy,
            onClose = onDismiss,
            onRequestBiometricUnlock = onRequestBiometricUnlock,
            onRequestDeviceLockRecovery = onRequestBiometricUnlock,
            onSubmitPinForUnlock = { pin -> SecretMemory.zeroize(pin) },
            onConfigureNewPin = onConfirmNewPin,
            modifier = Modifier.verticalScroll(rememberScrollState()),
        )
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
    onHighlightSms: (String?) -> Unit,
    onOpenSettingsClick: () -> Unit,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    threads: List<InboxThreadSummary> = emptyList(),
    pagedThreads: LazyPagingItems<InboxThreadSummary>? = null,
    pagedSearchResults: LazyPagingItems<PassbookSmsRecord>? = null,
    recentOtps: List<OtpCardModel> = emptyList(),
    generalReminders: List<GeneralSmartReminder> = emptyList(),
    onSelectInboxTab: (InboxFilterTab) -> Unit = {},
    onSearchQueryChanged: (String) -> Unit = {},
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
    onOpenSearchConversation: (String, Long) -> Unit = { _, _ -> },
    onLockThreadsToVault: (List<InboxThreadSummary>) -> Unit = {},
    onMoveThreadsToTrash: (List<InboxThreadSummary>) -> Unit = {},
) {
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
                            pagedThreads = pagedThreads,
                            recentOtps = recentOtps,
                            onSelectInboxTab = onSelectInboxTab,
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
                    reminders = passbookState.summary.syncedReminders,
                    generalReminders = generalReminders,
                    capabilities = capabilities,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                )

                PrimarySectionTab.SEARCH -> OfflineSearchSection(
                    visibleInboxMessagesFlow = visibleInboxMessagesFlow,
                    searchInboxMessages = searchInboxMessages,
                    onSearchQueryChanged = onSearchQueryChanged,
                    onOpenConversation = onOpenSearchConversation,
                    pagedResults = pagedSearchResults,
                    highlightedSmsId = passbookState.highlightedSmsId,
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
    pagedThreads: LazyPagingItems<InboxThreadSummary>? = null,
    recentOtps: List<OtpCardModel> = emptyList(),
    onSelectInboxTab: (InboxFilterTab) -> Unit = {},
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
    val context = LocalContext.current
    var selectedTab by remember { mutableStateOf(InboxFilterTab.ALL_MESSAGES) }
    val usePagedSource = pagedThreads != null && pagedThreads.itemCount > 0
    var selectedThreadKeys by remember { mutableStateOf(setOf<String>()) }
    val visibleThreads = remember(threads, selectedTab) {
        threads.filter { it.matchesFilter(selectedTab) }
    }
    val selectedThreads = remember(threads, pagedThreads?.itemCount, selectedThreadKeys) {
        val byKey = LinkedHashMap<String, InboxThreadSummary>()
        if (pagedThreads != null) {
            for (i in 0 until pagedThreads.itemCount) {
                val item = pagedThreads.peek(i)
                if (item != null && item.threadKey in selectedThreadKeys) {
                    byKey[item.threadKey] = item
                }
            }
        }
        threads.forEach { thread ->
            if (thread.threadKey in selectedThreadKeys) {
                byKey.putIfAbsent(thread.threadKey, thread)
            }
        }
        byKey.values.toList()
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
                        onClick = {
                            selectedTab = tab
                            onSelectInboxTab(tab)
                        },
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

            if (recentOtps.isNotEmpty()) {
                RecentOtpStrip(
                    otps = recentOtps,
                    onCopyOtp = { otp -> copySensitiveOtpToClipboard(context, otp.code) },
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            if (!usePagedSource && visibleThreads.isEmpty()) {
                InboxEmptyThreadsCard(
                    selectedTab = selectedTab,
                    onShowAllClick = {
                        selectedTab = InboxFilterTab.ALL_MESSAGES
                        onSelectInboxTab(InboxFilterTab.ALL_MESSAGES)
                    },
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
                    if (usePagedSource && pagedThreads != null) {
                        items(
                            count = pagedThreads.itemCount,
                            key = { index -> pagedThreads.peek(index)?.threadKey ?: "paged_$index" },
                        ) { index ->
                            val thread = pagedThreads[index] ?: return@items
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
                            )
                            if (index < pagedThreads.itemCount - 1) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
                        }
                    } else {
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
                            )
                            if (index < visibleThreads.lastIndex) {
                                HorizontalDivider(
                                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                )
                            }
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
private fun OfflineSearchSection(
    visibleInboxMessagesFlow: Flow<List<MessageMetaRecord>>,
    searchInboxMessages: suspend (String) -> List<MessageMetaRecord>,
    onOpenConversation: (String, Long) -> Unit,
    onSearchQueryChanged: (String) -> Unit = {},
    pagedResults: LazyPagingItems<PassbookSmsRecord>? = null,
    highlightedSmsId: String? = null,
    onOpenSourceSms: ((String) -> Unit)? = null,
) {
    var searchQuery by remember { mutableStateOf("") }
    val visibleInboxMessages by visibleInboxMessagesFlow.collectAsStateWithLifecycle(
        initialValue = emptyList(),
    )
    var searchResults by remember { mutableStateOf<List<MessageMetaRecord>>(emptyList()) }

    LaunchedEffect(searchQuery, visibleInboxMessages) {
        searchResults = if (searchQuery.isBlank()) {
            visibleInboxMessages.filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
        } else {
            runCatching { searchInboxMessages(searchQuery) }
                .getOrDefault(emptyList())
                .filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
        }
    }

    OfflineSearchTab(
        results = searchResults,
        query = searchQuery,
        onQueryChange = { next ->
            searchQuery = next
            onSearchQueryChanged(next)
        },
        onOpenConversation = { sender -> onOpenConversation(sender, -1L) },
        pagedResults = pagedResults,
        highlightedSmsId = highlightedSmsId,
        onOpenSourceSms = onOpenSourceSms,
        onOpenConversationThread = onOpenConversation,
    )
}

@Composable
internal fun OfflineSearchTab(
    results: List<MessageMetaRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    pagedResults: LazyPagingItems<PassbookSmsRecord>? = null,
    highlightedSmsId: String? = null,
    onOpenSourceSms: ((String) -> Unit)? = null,
    onOpenConversationThread: ((String, Long) -> Unit)? = null,
) {
    val providerBackedResults = remember(results) {
        results.filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
    }
    val pagedSnapshot = remember(pagedResults?.itemCount, query) {
        if (pagedResults != null && pagedResults.itemCount > 0) {
            (0 until pagedResults.itemCount).mapNotNull { pagedResults[it] }
        } else {
            emptyList()
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            label = { Text("Offline FTS4 Search (RRN, UMN, Merchant, Sender)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(InboxTestTags.OFFLINE_SEARCH_INPUT),
        )
        if (providerBackedResults.isEmpty() && pagedSnapshot.isNotEmpty()) {
            AllMessagesScreen(
                messages = pagedSnapshot,
                highlightedSmsId = highlightedSmsId,
                modifier = Modifier.clickable {
                    pagedSnapshot.firstOrNull()?.let { record ->
                        onOpenSourceSms?.invoke(record.smsId) ?: onOpenConversation(record.senderAddress)
                    }
                },
            )
        } else if (providerBackedResults.isEmpty()) {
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
        } else {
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
                                onClick = {
                                    if (onOpenConversationThread != null) {
                                        onOpenConversationThread(record.address, record.threadId)
                                    } else {
                                        onOpenConversation(record.address)
                                    }
                                },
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
        }
    }
}

@Composable
internal fun PrimaryBottomNavigation(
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
                .navigationBarsPadding()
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
    val numberFormat = remember { NumberFormat.getIntegerInstance(Locale.US) }
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(InboxTestTags.SORTING_STATUS_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (sortingState) {
                is InboxSortingState.SortingInBackground -> {
                    val processed = numberFormat.format(sortingState.processedMessages)
                    val total = numberFormat.format(maxOf(sortingState.totalMessages, sortingState.processedMessages))
                    val percent = sortingState.progressPercent
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier.weight(1f),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.VerifiedUser,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                            Text(
                                text = "Indexing inbox offline ($processed / $total)",
                                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        Text(
                            text = "$percent%",
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    if (sortingState.totalMessages > 0) {
                        LinearProgressIndicator(
                            progress = { percent / 100f },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    Text(
                        text = "Rule packs v${sortingState.rulePackVersion} · Safe to close app, resumes automatically",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> {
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
                            is InboxSortingState.UpToDate ->
                                "Smart inbox up to date · ${sortingState.categorizedMessages} SMS & MMS stored in Android Telephony"
                            is InboxSortingState.SortingInBackground -> ""
                        }
                        Text(
                            text = statusText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun RecentOtpStrip(
    otps: List<OtpCardModel>,
    onCopyOtp: (OtpCardModel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeOtp = otps.firstOrNull() ?: return
    val formattedCode = remember(activeOtp.code) {
        if (activeOtp.code.length == 6) {
            "${activeOtp.code.substring(0, 3)} ${activeOtp.code.substring(3)}"
        } else {
            activeOtp.code
        }
    }
    val remainingMin = remember(activeOtp.expiresAtEpochMs) {
        val diffMin = ((activeOtp.expiresAtEpochMs - System.currentTimeMillis()) / 60_000L).coerceAtLeast(1L)
        "${diffMin}m"
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(InboxTestTags.RECENT_OTP_STRIP),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.weight(1f),
            ) {
                Icon(
                    imageVector = Icons.Filled.Key,
                    contentDescription = "Recent OTP",
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = "OTP $formattedCode · ${activeOtp.serviceName} ($remainingMin)",
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Surface(
                onClick = { onCopyOtp(activeOtp) },
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .testTag("copy_recent_otp_button"),
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(14.dp),
                        tint = MaterialTheme.colorScheme.onPrimary,
                    )
                    Text(
                        text = "Copy",
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onPrimary,
                    )
                }
            }
        }
    }
}

private fun copySensitiveOtpToClipboard(context: Context, otpCode: String) {
    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return
    val clip = ClipData.newPlainText("OTP", otpCode)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
        }
    }
    clipboard.setPrimaryClip(clip)
}

@Composable
private fun InboxThreadRow(
    thread: InboxThreadSummary,
    paletteIndex: Int,
    isSelected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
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
                    color = when {
                        isSelected -> MaterialTheme.colorScheme.primaryContainer
                        thread.scamLabel != null -> MaterialTheme.colorScheme.errorContainer
                        else -> avatarBg
                    },
                    shape = CircleShape,
                ),
            contentAlignment = Alignment.Center,
        ) {
            when {
                isSelected -> Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = "Selected",
                    tint = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.size(22.dp),
                )
                thread.scamLabel != null -> Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = "Scam Shield warning",
                    tint = MaterialTheme.colorScheme.error,
                    modifier = Modifier.size(22.dp),
                )
                else -> Text(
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
                thread.hasPassbook ||
                thread.hasTravel ||
                thread.scamLabel != null ||
                thread.hasAutoPayNotice ||
                thread.simBadgeLabel != null ||
                thread.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE
            if (hasBadges) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    thread.scamLabel?.let { scam ->
                        InboxThreadBadge(
                            text = "Scam Shield · $scam",
                            backgroundColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            bold = true,
                        )
                    }
                    if (thread.hasPassbook) {
                        InboxThreadBadge(
                            text = "Passbook",
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
                            bold = true,
                        )
                    }
                    if (thread.hasTravel) {
                        InboxThreadBadge(
                            text = "Travel",
                            backgroundColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            bold = true,
                        )
                    }
                    if (thread.isOtp) {
                        InboxThreadBadge(
                            text = "OTP",
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.primary,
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
