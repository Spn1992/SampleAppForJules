package com.mysmsapp.privatesms

import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultCandidateSummary
import com.mysmsapp.privatesms.core.model.VaultedMmsBackupRecord
import com.mysmsapp.privatesms.core.model.VaultedSmsBackupRecord
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
import com.mysmsapp.privatesms.feature.applock.ApplockDestination
import com.mysmsapp.privatesms.feature.applock.DualModeCustodyRepository
import com.mysmsapp.privatesms.feature.applock.TelephonySyncContentObserver
import com.mysmsapp.privatesms.feature.applock.TrashPurgeScheduler
import com.mysmsapp.privatesms.feature.applock.ui.DualModeCustodyViewModel
import com.mysmsapp.privatesms.feature.applock.ui.MoveToPrivateVaultSheetOverlay
import com.mysmsapp.privatesms.feature.applock.ui.PrivateVaultScreen
import com.mysmsapp.privatesms.feature.applock.ui.RecycleBinScreen
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.inbox.ActiveSheetMode
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveUiState
import com.mysmsapp.privatesms.feature.onboarding.OnboardingRoute
import com.mysmsapp.privatesms.feature.onboarding.OnboardingViewModel
import com.mysmsapp.privatesms.feature.settings.LostDefaultSmsBanner
import com.mysmsapp.privatesms.feature.settings.SettingsRoute
import com.mysmsapp.privatesms.feature.settings.SettingsViewModel
import com.mysmsapp.privatesms.intelligence.extractors.PassbookExtractor
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.rupeevault.privatesms.core.designsystem.PassbookColors
import com.rupeevault.privatesms.feature.finance.PassbookScreen
import com.rupeevault.privatesms.feature.finance.PassbookUiState
import com.rupeevault.privatesms.feature.finance.PassbookViewModel
import com.rupeevault.privatesms.feature.inbox.AllMessagesScreen
import com.rupeevault.privatesms.feature.reminders.RemindersScreen
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking

object AppRoutes {
    const val ONBOARDING = "onboarding"
    const val INBOX = "inbox"
    const val CONVERSATION = "conversation"
    const val SETTINGS = "settings"
    const val BACKUP = "backup"
    const val RECYCLE_BIN = ApplockDestination.RECYCLE_BIN_ROUTE
    const val PRIVATE_VAULT = ApplockDestination.ROUTE
}

enum class PrimarySectionTab(val label: String) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search"),
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {

    @Inject
    lateinit var getBootstrapMetadataUseCase: GetBootstrapMetadataUseCase

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var smsRoleController: SmsRoleController

    @Inject
    lateinit var backgroundInboxSorter: BackgroundInboxSorter

    @Inject
    lateinit var dualModeCustodyRepository: DualModeCustodyRepository

    private val backupViewModel: BackupSettingsViewModel by lazy {
        val logger = RedactingPrivacySafeLogger()
        val delegateStore = InMemorySmsRestoreStore()
        val vaultAwareStore = object : SmsRestoreStore by delegateStore {
            override fun currentVaultedSms(): List<VaultedSmsBackupRecord> =
                runBlocking(Dispatchers.IO) { dualModeCustodyRepository.exportVaultedSmsForBackup() }

            override fun currentVaultedMms(): List<VaultedMmsBackupRecord> =
                runBlocking(Dispatchers.IO) { dualModeCustodyRepository.exportVaultedMmsForBackup() }

            override fun importVaultedRecords(
                vaultedSms: List<VaultedSmsBackupRecord>,
                vaultedMms: List<VaultedMmsBackupRecord>,
            ): Int = runBlocking(Dispatchers.IO) {
                dualModeCustodyRepository.importVaultedFromBackup(
                    vaultedSms = vaultedSms,
                    vaultedMms = vaultedMms,
                )
            }
        }
        val configRepo = SharedPrefsBackupConfigRepository(
            context = applicationContext,
            payloadProvider = { now ->
                val vaultedSms = runBlocking(Dispatchers.IO) {
                    dualModeCustodyRepository.exportVaultedSmsForBackup()
                }
                val vaultedMms = runBlocking(Dispatchers.IO) {
                    dualModeCustodyRepository.exportVaultedMmsForBackup()
                }
                BackupPayload(
                    createdAtEpochMs = now,
                    messages = vaultAwareStore.currentMessages(),
                    senderRules = vaultAwareStore.currentSenderRules(),
                    reminders = vaultAwareStore.currentReminders(),
                    financeTransactions = vaultAwareStore.currentFinanceTransactions(),
                    vaultedSmsMessages = vaultedSms,
                    vaultedMmsMessages = vaultedMms,
                )
            },
        )
        val safStorage = SafBackupStorage(
            gateway = AndroidDocumentFileTreeGateway(applicationContext),
            logger = logger,
        )
        val driveClient = DriveSyncClientFactory.create(logger)
        val orchestrator = BackupOrchestrator(
            configRepository = configRepo,
            safStorage = safStorage,
            driveSyncClient = driveClient,
            logger = logger,
        )
        val restoreManager = BackupRestoreManager(
            store = vaultAwareStore,
            logger = logger,
        )
        BackupSettingsViewModel(
            configRepository = configRepo,
            orchestrator = orchestrator,
            restoreManager = restoreManager,
            onScheduleUpdated = { schedule ->
                BackupScheduler.applySchedule(WorkManager.getInstance(applicationContext), schedule)
            },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val bootstrapMetadata = getBootstrapMetadataUseCase()
        runCatching {
            val wm = WorkManager.getInstance(applicationContext)
            TrashPurgeScheduler.ensurePeriodicPurgeScheduled(wm)
        }

        setContent {
            MySmsTheme {
                val navController = rememberNavController()
                val passbookViewModel = remember { PassbookViewModel() }
                val passbookState by passbookViewModel.uiState.collectAsState()
                val isCompleted by onboardingStateStore.isOnboardingCompleted.collectAsStateWithLifecycle()
                val startDestination = remember {
                    if (onboardingStateStore.isOnboardingCompletedSync()) {
                        AppRoutes.INBOX
                    } else {
                        AppRoutes.ONBOARDING
                    }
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
                        val custodyVm: DualModeCustodyViewModel = hiltViewModel()
                        val activeInboxMessages by custodyVm.activeInboxMessages.collectAsStateWithLifecycle()
                        val recycleBinState by custodyVm.recycleBinState.collectAsStateWithLifecycle()
                        val sortState by backgroundInboxSorter.sortingState.collectAsStateWithLifecycle()
                        var isRoleHeld by remember { mutableStateOf(smsRoleController.isSmsRoleHeld()) }
                        var activeSection by remember { mutableStateOf(PrimarySectionTab.MESSAGES) }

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

                        DisposableEffect(isCompleted, isRoleHeld) {
                            val observer = if (isCompleted && isRoleHeld) {
                                TelephonySyncContentObserver(
                                    contentResolver = applicationContext.contentResolver,
                                    custodyRepository = dualModeCustodyRepository,
                                ).also { it.register() }
                            } else {
                                null
                            }
                            onDispose {
                                observer?.unregister()
                            }
                        }

                        LifecycleResumeEffect(isCompleted) {
                            val nowHeld = smsRoleController.isSmsRoleHeld()
                            isRoleHeld = nowHeld
                            backgroundInboxSorter.syncAuthorizationState()
                            custodyVm.refreshRoleAndSync()
                            if (isCompleted && nowHeld) {
                                runCatching {
                                    TrashPurgeScheduler.enqueueImmediateCatchUpPurge(
                                        WorkManager.getInstance(applicationContext),
                                    )
                                }
                            }
                            onPauseOrDispose { }
                        }

                        MainWorkspaceShell(
                            appName = bootstrapMetadata.appName,
                            isSmsRoleHeld = isRoleHeld,
                            sortingState = sortState,
                            activeSection = activeSection,
                            onSelectSection = { activeSection = it },
                            passbookState = passbookState,
                            activeCustodyMessages = activeInboxMessages,
                            pendingVaultCandidate = recycleBinState.pendingVaultCandidate,
                            onRequestMoveToVault = custodyVm::requestMoveToPrivateVault,
                            onConfirmMoveToVault = custodyVm::confirmMoveToPrivateVault,
                            onDismissMoveToVault = custodyVm::dismissMoveToPrivateVaultSheet,
                            onSoftDeleteConversation = custodyVm::softDeleteConversation,
                            onToggleHideBalances = passbookViewModel::toggleHideBalances,
                            onToggleFinanceLock = passbookViewModel::toggleFinanceLock,
                            onSelectTransaction = passbookViewModel::selectTransaction,
                            onApplyOverride = passbookViewModel::applyTransactionOverride,
                            onHighlightSms = passbookViewModel::highlightSourceSms,
                            onOpenSettingsClick = {
                                navController.navigate(AppRoutes.SETTINGS)
                            },
                            onOpenSampleConversationClick = {
                                navController.navigate(AppRoutes.CONVERSATION)
                            },
                            onOpenRecycleBinClick = {
                                navController.navigate(AppRoutes.RECYCLE_BIN)
                            },
                            onOpenPrivateVaultClick = {
                                navController.navigate(AppRoutes.PRIVATE_VAULT)
                            },
                        )
                    }

                    composable(AppRoutes.CONVERSATION) {
                        PrivateSmsTheme {
                            val initialEvaluated = remember {
                                val scorer = JointSmsScorer()
                                val extractor = PassbookExtractor(scorer)
                                listOf(
                                    IncomingSms(
                                        messageId = "msg-debit-1",
                                        sender = "AX-HDFCBK-S",
                                        body = "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. To check EMI eligibility log on hdfcbk.io/emi T&C Apply",
                                        timestampEpochMs = 1_764_920_040_000L,
                                        formattedTime = "10:14 AM",
                                    ),
                                    IncomingSms(
                                        messageId = "msg-loan-2",
                                        sender = "AX-HDFCBK-S",
                                        body = "Dear Customer, Pre-approved Personal Loan of Rs. 5,00,000 on A/c XX1902. Check eligibility: hdfcbk.io/pl",
                                        timestampEpochMs = 1_764_925_320_000L,
                                        formattedTime = "11:42 AM",
                                    ),
                                ).map { sms ->
                                    val decision = scorer.classify(sms)
                                    EvaluatedSmsMessage(
                                        sms = sms,
                                        decision = decision,
                                        passbookEntry = extractor.extract(sms, decision),
                                    )
                                }
                            }

                            var uiState by remember {
                                mutableStateOf(
                                    ConversationMoveUiState(
                                        threadHeader = TraiHeaderParser.parse("AX-HDFCBK-S"),
                                        messages = initialEvaluated,
                                        selectedMessageId = "msg-loan-2",
                                        activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                                        selectedDestination = SmsCategory.PROMOTIONS,
                                        selectedScope = RuleScope.SIMILAR_MESSAGES,
                                    ),
                                )
                            }

                            ConversationMoveRuleScreen(
                                state = uiState,
                                onBackClick = { navController.popBackStack() },
                                onSelectMessage = { id ->
                                    uiState = uiState.copy(
                                        selectedMessageId = id,
                                        activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
                                    )
                                },
                                onSelectDestination = { dest ->
                                    uiState = uiState.copy(selectedDestination = dest)
                                },
                                onSelectScope = { scope ->
                                    uiState = uiState.copy(selectedScope = scope)
                                },
                                onOpenWhyIsThisHere = {
                                    uiState = uiState.copy(activeSheetMode = ActiveSheetMode.WHY_IS_THIS_HERE)
                                },
                                onEditRuleFromWhySheet = {
                                    uiState = uiState.copy(activeSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE)
                                },
                                onDismissSheet = {
                                    uiState = uiState.copy(activeSheetMode = ActiveSheetMode.NONE)
                                },
                            )
                        }
                    }

                    composable(AppRoutes.SETTINGS) {
                        val vm: SettingsViewModel = hiltViewModel()
                        SettingsRoute(
                            viewModel = vm,
                            onBackClick = { navController.popBackStack() },
                            onOpenBackupClick = { navController.navigate(AppRoutes.BACKUP) },
                            onOpenRecycleBinClick = { navController.navigate(AppRoutes.RECYCLE_BIN) },
                            onOpenPrivateVaultClick = { navController.navigate(AppRoutes.PRIVATE_VAULT) },
                        )
                    }

                    composable(AppRoutes.BACKUP) {
                        PrivateSmsTheme(useBackupPalette = true) {
                            BackupSettingsRoute(
                                viewModel = backupViewModel,
                                onNavigateBack = { navController.popBackStack() },
                            )
                        }
                    }

                    composable(AppRoutes.RECYCLE_BIN) {
                        val custodyVm: DualModeCustodyViewModel = hiltViewModel()
                        val state by custodyVm.recycleBinState.collectAsStateWithLifecycle()
                        LifecycleResumeEffect(custodyVm) {
                            custodyVm.refreshRoleAndSync()
                            onPauseOrDispose { }
                        }
                        RecycleBinScreen(
                            state = state,
                            onBackClick = { navController.popBackStack() },
                            onEmptyNowClick = custodyVm::emptyRecycleBinNow,
                            onDeleteAllPermanentlyClick = custodyVm::emptyRecycleBinNow,
                            onRestoreItemClick = custodyVm::restoreTrashedItem,
                            onDeletePermanentlyNowClick = custodyVm::deletePermanentlyNow,
                            onConfirmMoveToVault = custodyVm::confirmMoveToPrivateVault,
                            onDismissMoveToVault = custodyVm::dismissMoveToPrivateVaultSheet,
                        )
                    }

                    composable(AppRoutes.PRIVATE_VAULT) {
                        val custodyVm: DualModeCustodyViewModel = hiltViewModel()
                        val state by custodyVm.privateVaultState.collectAsStateWithLifecycle()
                        LifecycleResumeEffect(custodyVm) {
                            custodyVm.refreshRoleAndSync()
                            onPauseOrDispose { }
                        }
                        PrivateVaultScreen(
                            state = state,
                            onBackClick = { navController.popBackStack() },
                            onUnlockWithPin = custodyVm::unlockVaultWithPin,
                            onLockVaultClick = custodyVm::lockVault,
                            onUnvaultConversationClick = custodyVm::unvaultConversation,
                            onConfirmMoveToVault = custodyVm::confirmMoveToPrivateVault,
                            onDismissMoveToVault = custodyVm::dismissMoveToPrivateVaultSheet,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MainWorkspaceShell(
    appName: String,
    isSmsRoleHeld: Boolean,
    sortingState: InboxSortingState,
    activeSection: PrimarySectionTab,
    onSelectSection: (PrimarySectionTab) -> Unit,
    passbookState: PassbookUiState,
    activeCustodyMessages: List<MessageMetaEntity> = emptyList(),
    pendingVaultCandidate: VaultCandidateSummary? = null,
    onRequestMoveToVault: (String) -> Unit = {},
    onConfirmMoveToVault: () -> Unit = {},
    onDismissMoveToVault: () -> Unit = {},
    onSoftDeleteConversation: (String) -> Unit = {},
    onToggleHideBalances: () -> Unit,
    onToggleFinanceLock: () -> Unit,
    onSelectTransaction: (String?) -> Unit,
    onApplyOverride: (String, com.rupeevault.privatesms.core.model.FinancialTransactionState, String?) -> Unit,
    onHighlightSms: (String?) -> Unit,
    onOpenSettingsClick: () -> Unit,
    onOpenSampleConversationClick: () -> Unit = {},
    onOpenRecycleBinClick: () -> Unit = {},
    onOpenPrivateVaultClick: () -> Unit = {},
) {
    var searchQuery by remember { mutableStateOf("") }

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
                .padding(innerPadding),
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
                            onOpenSettingsClick = onOpenSettingsClick,
                            onOpenSampleConversationClick = onOpenSampleConversationClick,
                            onOpenRecycleBinClick = onOpenRecycleBinClick,
                            onOpenPrivateVaultClick = onOpenPrivateVaultClick,
                            activeCustodyMessages = activeCustodyMessages,
                            onSoftDeleteConversation = onSoftDeleteConversation,
                            onRequestMoveToVault = onRequestMoveToVault,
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
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                )

                PrimarySectionTab.SEARCH -> OfflineSearchTab(
                    state = passbookState,
                    activeCustodyMessages = activeCustodyMessages,
                    query = searchQuery,
                    onQueryChange = { searchQuery = it },
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                )
            }

            if (pendingVaultCandidate != null) {
                MoveToPrivateVaultSheetOverlay(
                    candidate = pendingVaultCandidate,
                    onConfirmMoveToVault = onConfirmMoveToVault,
                    onCancel = onDismissMoveToVault,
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
    onOpenSampleConversationClick: () -> Unit = {},
    onOpenRecycleBinClick: () -> Unit = {},
    onOpenPrivateVaultClick: () -> Unit = {},
    activeCustodyMessages: List<MessageMetaEntity> = emptyList(),
    onSoftDeleteConversation: (String) -> Unit = {},
    onRequestMoveToVault: (String) -> Unit = {},
    modifier: Modifier = Modifier,
) {
    var selectedTab by remember { mutableStateOf("Personal") }
    val tabs = listOf("Personal", "Transactions", "Promotions", "Starred")

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = appName,
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OfflinePrivateBadge()
                    IconButton(
                        onClick = onOpenSettingsClick,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag("inbox_open_settings_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Settings,
                            contentDescription = "Open Settings",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (!isSmsRoleHeld) {
                LostDefaultSmsBanner(
                    appName = appName,
                    onRestoreClick = onOpenSettingsClick,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                tabs.forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text(tab) },
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = false,
                    onClick = onOpenRecycleBinClick,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("inbox_open_recycle_bin_chip"),
                    label = { Text("Recycle Bin") },
                )
                FilterChip(
                    selected = false,
                    onClick = onOpenPrivateVaultClick,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("inbox_open_private_vault_chip"),
                    label = { Text("Private Vault") },
                )
            }

            InboxSortingStatusCard(sortingState = sortingState)

            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 64.dp)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = "Open AX-HDFCBK-S conversation",
                        onClick = onOpenSampleConversationClick,
                    )
                    .testTag("inbox_sample_trai_thread_card"),
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = "AX-HDFCBK-S · Service (-S)",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = "Inspect joint TRAI header + intent classification & scoped Move rules",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            val activeConversations = remember(activeCustodyMessages, selectedTab) {
                activeCustodyMessages
                    .filter { if (selectedTab == "Starred") it.isStarred else true }
                    .groupBy { it.conversationKey }
                    .map { (_, rows) -> rows.maxBy { it.receivedAtEpochMillis } }
                    .take(3)
            }
            activeConversations.forEach { thread ->
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("inbox_active_thread_${thread.conversationKey}"),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = thread.displayTitle,
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            text = thread.previewSnippet,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = false,
                                onClick = { onSoftDeleteConversation(thread.conversationKey) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = { Text("Move to Trash") },
                            )
                            FilterChip(
                                selected = false,
                                onClick = { onRequestMoveToVault(thread.conversationKey) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = { Text("Move to Private Vault") },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun OfflineSearchTab(
    state: PassbookUiState,
    activeCustodyMessages: List<MessageMetaEntity> = emptyList(),
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenSourceSms: (String) -> Unit,
) {
    // Active SQLCipher message_meta rows strictly exclude trashed (is_trashed = 1) and vaulted (is_vaulted = 1).
    val filteredCustody = remember(activeCustodyMessages, query) {
        if (query.isBlank()) {
            activeCustodyMessages
        } else {
            activeCustodyMessages.filter {
                it.displayTitle.contains(query, ignoreCase = true) ||
                    it.senderAddress.contains(query, ignoreCase = true) ||
                    it.previewSnippet.contains(query, ignoreCase = true)
            }
        }
    }
    val filtered = remember(state.messages, query) {
        if (query.isBlank()) {
            state.messages
        } else {
            state.messages.filter {
                it.body.contains(query, ignoreCase = true) ||
                    it.senderAddress.contains(query, ignoreCase = true) ||
                    it.smsId.contains(query, ignoreCase = true)
            }
        }
    }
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
            modifier = Modifier.fillMaxWidth(),
        )
        if (filteredCustody.isNotEmpty()) {
            Text(
                text = "${filteredCustody.size} active inbox messages matched",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        AllMessagesScreen(
            messages = filtered,
            highlightedSmsId = state.highlightedSmsId,
            modifier = Modifier.clickable { filtered.firstOrNull()?.let { onOpenSourceSms(it.smsId) } },
        )
    }
}

@Composable
private fun PrimaryBottomNavigation(
    currentTab: PrimarySectionTab,
    onSelectTab: (PrimarySectionTab) -> Unit,
) {
    Surface(
        color = PassbookColors.SurfaceContainerLowest,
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
    val bgColor = if (selected) PassbookColors.PrimaryContainer else Color.Transparent
    val fgColor = if (selected) PassbookColors.OnPrimaryContainer else PassbookColors.OnSurfaceVariant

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
private fun InboxSortingStatusCard(
    sortingState: InboxSortingState,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("inbox_sorting_status_card"),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (sortingState) {
                InboxSortingState.BlockedUntilOnboardingComplete -> {
                    Text(
                        text = "Setup pending",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Inbox sorting waits until default SMS setup completes.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                InboxSortingState.PausedDefaultSmsRoleLost -> {
                    Text(
                        text = "Background inbox sorting paused",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Restore default SMS access in Settings to resume sorting.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is InboxSortingState.SortingInBackground -> {
                    Text(
                        text = "Sorting inbox on-device...",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    Text(
                        text = "Processed ${sortingState.processedMessages} messages offline.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                is InboxSortingState.UpToDate -> {
                    Text(
                        text = "Smart inbox up to date",
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = "Categorized ${sortingState.categorizedMessages} messages locally with zero network activity.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
