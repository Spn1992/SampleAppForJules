package com.mysmsapp.privatesms

import android.app.role.RoleManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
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
import com.mysmsapp.privatesms.core.designsystem.PrivateSmsTheme
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MmsCarrierLimits
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SimSubscriptionInfo
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.MmsEngineLocator
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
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
import com.mysmsapp.privatesms.feature.settings.LostDefaultSmsBanner
import com.mysmsapp.privatesms.feature.settings.SettingsRoute
import com.mysmsapp.privatesms.feature.settings.SettingsViewModel
import com.mysmsapp.privatesms.intelligence.extractors.PassbookExtractor
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

object AppRoutes {
    const val ONBOARDING = "onboarding"
    const val INBOX = "inbox"
    const val CONVERSATION = "conversation"
    const val SETTINGS = "settings"
    const val MMS_DIAGNOSTICS = "mms_diagnostics"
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
        val container = MmsEngineLocator.get(this)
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

                        LifecycleResumeEffect(isCompleted) {
                            isRoleHeld = smsRoleController.isSmsRoleHeld()
                            backgroundInboxSorter.syncAuthorizationState()
                            onPauseOrDispose { }
                        }

                        InboxHomeScreen(
                            appName = bootstrapMetadata.appName,
                            isSmsRoleHeld = isRoleHeld,
                            sortingState = sortState,
                            onOpenSettingsClick = {
                                navController.navigate(AppRoutes.SETTINGS)
                            },
                            onOpenMmsDiagnosticsClick = {
                                navController.navigate(AppRoutes.MMS_DIAGNOSTICS)
                            },
                            onOpenSampleConversationClick = {
                                navController.navigate(AppRoutes.CONVERSATION)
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

                    composable(AppRoutes.MMS_DIAGNOSTICS) {
                        var sims by remember { mutableStateOf(container.subscriptionProvider.listActiveSimSubscriptions()) }
                        var activeLimits by remember {
                            val subId = sims.firstOrNull()?.subscriptionId ?: -1
                            mutableStateOf(container.carrierConfigReader.getLimitsForSubscription(subId))
                        }
                        var lastSweptCount by remember { mutableIntStateOf(0) }
                        var isDefaultSms by remember { mutableStateOf(checkIsDefaultSmsApp()) }

                        val roleLauncher = rememberLauncherForActivityResult(
                            ActivityResultContracts.StartActivityForResult(),
                        ) {
                            isDefaultSms = checkIsDefaultSmsApp()
                        }

                        MmsArchitectureDashboardScreen(
                            isOfflineFlavor = BuildConfig.IS_OFFLINE_FLAVOR,
                            isDefaultSmsApp = isDefaultSms,
                            subscriptions = sims,
                            carrierLimits = activeLimits,
                            lastSweptFiles = lastSweptCount,
                            onRequestDefaultSmsRole = {
                                buildSmsRoleRequestIntent()?.let { roleLauncher.launch(it) }
                            },
                            onRefreshSimLimits = {
                                sims = container.subscriptionProvider.listActiveSimSubscriptions()
                                val subId = sims.firstOrNull()?.subscriptionId ?: -1
                                activeLimits = container.carrierConfigReader.getLimitsForSubscription(subId)
                            },
                            onSweepCache = {
                                lastSweptCount = container.stagingFileManager.sweepStaleFiles(maxAgeMillis = 0L)
                            },
                            onBackClick = { navController.popBackStack() },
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
                }
            }
        }
    }

    private fun checkIsDefaultSmsApp(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_SMS) == true
        } else {
            Telephony.Sms.getDefaultSmsPackage(this) == packageName
        }
    }

    private fun buildSmsRoleRequestIntent(): Intent? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val roleManager = getSystemService(RoleManager::class.java)
            if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_SMS)) {
                roleManager.createRequestRoleIntent(RoleManager.ROLE_SMS)
            } else {
                null
            }
        } else {
            Intent(Telephony.Sms.Intents.ACTION_CHANGE_DEFAULT).apply {
                putExtra(Telephony.Sms.Intents.EXTRA_PACKAGE_NAME, packageName)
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
    onOpenMmsDiagnosticsClick: () -> Unit = {},
    onOpenSampleConversationClick: () -> Unit = {},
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

            OutlinedButton(
                onClick = onOpenMmsDiagnosticsClick,
                modifier = Modifier
                    .fillMaxWidth()
                    .sizeIn(minHeight = 48.dp)
                    .testTag("inbox_open_mms_diagnostics_button"),
            ) {
                Text(text = "SIM & MMS Carrier Configuration")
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

@Composable
fun MmsArchitectureDashboardScreen(
    isOfflineFlavor: Boolean,
    isDefaultSmsApp: Boolean,
    subscriptions: List<SimSubscriptionInfo>,
    carrierLimits: MmsCarrierLimits,
    lastSweptFiles: Int,
    onRequestDefaultSmsRole: () -> Unit,
    onRefreshSimLimits: () -> Unit,
    onSweepCache: () -> Unit,
    onBackClick: (() -> Unit)? = null,
) {
    Scaffold { innerPadding ->
        Surface(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.mms_arch_title),
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = stringResource(R.string.mms_arch_subtitle),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                    ),
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = if (isOfflineFlavor) "Build Flavor: offline (Zero INTERNET permission)" else "Build Flavor: standard",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Default SMS Role: ${if (isDefaultSmsApp) "Active" else "Not Held"}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = "Transport: OS SmsManager IPC + Scoped FileProvider (Apache-2.0 AOSP PDU)",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "SIM & Carrier MMS Configuration",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "Active SIMs detected: ${subscriptions.size}",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        subscriptions.forEach { sim ->
                            Text(
                                text = "Slot ${sim.simSlotIndex + 1}: ${sim.displayName.ifBlank { sim.carrierName.ifBlank { "SIM ${sim.subscriptionId}" } }} (subId=${sim.subscriptionId})",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = "Max MMS Size: ${carrierLimits.maxMessageSizeBytes / 1024} KiB | Image Max: ${carrierLimits.maxImageWidthPx}x${carrierLimits.maxImageHeightPx}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        Text(
                            text = "Group MMS: ${if (carrierLimits.isGroupMmsEnabled) "Supported" else "Disabled"} | Max Recipients: ${carrierLimits.recipientLimit}",
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!isDefaultSmsApp) {
                        Button(
                            onClick = onRequestDefaultSmsRole,
                            modifier = Modifier
                                .weight(1f)
                                .sizeIn(minHeight = 48.dp)
                                .semantics { contentDescription = "Request Default SMS Role" },
                        ) {
                            Text(text = stringResource(R.string.request_sms_role_cta))
                        }
                    }
                    OutlinedButton(
                        onClick = onRefreshSimLimits,
                        modifier = Modifier
                            .weight(1f)
                            .sizeIn(minHeight = 48.dp)
                            .semantics { contentDescription = "Refresh SIM Carrier MMS Limits" },
                    ) {
                        Text(text = stringResource(R.string.refresh_sim_limits_cta))
                    }
                }

                OutlinedButton(
                    onClick = onSweepCache,
                    modifier = Modifier
                        .fillMaxWidth()
                        .sizeIn(minHeight = 48.dp)
                        .semantics { contentDescription = "Sweep Staged PDU Cache" },
                ) {
                    Text(text = "${stringResource(R.string.sweep_pdu_cache_cta)} (Last removed: $lastSweptFiles)")
                }

                if (onBackClick != null) {
                    OutlinedButton(
                        onClick = onBackClick,
                        modifier = Modifier
                            .fillMaxWidth()
                            .sizeIn(minHeight = 48.dp),
                    ) {
                        Text(text = "Back to Inbox")
                    }
                }
            }
        }
    }
}
