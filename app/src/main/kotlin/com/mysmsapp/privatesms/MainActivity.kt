package com.mysmsapp.privatesms

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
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
import com.mysmsapp.privatesms.feature.reminders.RemindersDestination
import com.mysmsapp.privatesms.feature.reminders.RemindersRoute
import com.mysmsapp.privatesms.feature.reminders.RemindersViewModel
import com.mysmsapp.privatesms.feature.scheduler.SchedulerDestination
import com.mysmsapp.privatesms.feature.scheduler.SchedulerRoute
import com.mysmsapp.privatesms.feature.scheduler.SchedulerViewModel
import com.mysmsapp.privatesms.feature.settings.LostDefaultSmsBanner
import com.mysmsapp.privatesms.feature.settings.SettingsRoute
import com.mysmsapp.privatesms.feature.settings.SettingsViewModel
import com.mysmsapp.privatesms.intelligence.extractors.PassbookExtractor
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

object AppRoutes {
    const val ONBOARDING = "onboarding"
    const val INBOX = "inbox"
    const val CONVERSATION = "conversation"
    const val REMINDERS = RemindersDestination.ROUTE
    const val SCHEDULER = SchedulerDestination.ROUTE
    const val SETTINGS = "settings"
    const val BACKUP = "backup"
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
    lateinit var directBootScheduleCoordinator: DirectBootScheduleCoordinator

    private val backupViewModel: BackupSettingsViewModel by lazy {
        val logger = RedactingPrivacySafeLogger()
        val configRepo = SharedPrefsBackupConfigRepository(applicationContext)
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
            store = InMemorySmsRestoreStore(),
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

        setContent {
            MySmsTheme {
                val navController = rememberNavController()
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
                        val sortState by backgroundInboxSorter.sortingState.collectAsStateWithLifecycle()
                        var isRoleHeld by remember { mutableStateOf(smsRoleController.isSmsRoleHeld()) }
                        val resumeScope = rememberCoroutineScope()

                        LifecycleResumeEffect(isCompleted) {
                            isRoleHeld = smsRoleController.isSmsRoleHeld()
                            backgroundInboxSorter.syncAuthorizationState()
                            resumeScope.launch(Dispatchers.IO) {
                                runCatching {
                                    directBootScheduleCoordinator.reconcileAll(
                                        ReconcileReason.FOREGROUND_RESUME,
                                    )
                                }
                            }
                            onPauseOrDispose { }
                        }

                        InboxHomeScreen(
                            appName = bootstrapMetadata.appName,
                            isSmsRoleHeld = isRoleHeld,
                            sortingState = sortState,
                            onOpenSettingsClick = {
                                navController.navigate(AppRoutes.SETTINGS)
                            },
                            onOpenSampleConversationClick = {
                                navController.navigate(AppRoutes.CONVERSATION)
                            },
                            onOpenRemindersClick = {
                                navController.navigate(AppRoutes.REMINDERS)
                            },
                            onOpenSchedulerClick = {
                                navController.navigate(AppRoutes.SCHEDULER)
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
                        )
                    }

                    composable(AppRoutes.REMINDERS) {
                        PrivateSmsTheme(useSchedulerPalette = true) {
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
                    }

                    composable(AppRoutes.SCHEDULER) {
                        PrivateSmsTheme(useSchedulerPalette = true) {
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
                    }

                    composable(AppRoutes.BACKUP) {
                        PrivateSmsTheme(useBackupPalette = true) {
                            BackupSettingsRoute(
                                viewModel = backupViewModel,
                                onNavigateBack = { navController.popBackStack() },
                            )
                        }
                    }
                }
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
    onOpenRemindersClick: () -> Unit = {},
    onOpenSchedulerClick: () -> Unit = {},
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
