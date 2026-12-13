package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.database.ContentObserver
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.fragment.app.FragmentActivity
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.AccountBalanceWallet
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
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
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.util.Consumer
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.mysmsapp.privatesms.core.database.LegacyDatabaseImporter
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferences
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferencesStore
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.SharedVaultPinSheet
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ComposeDraftPayload
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligenceCapabilityFlags
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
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
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
import com.mysmsapp.privatesms.feature.applock.AppLockGateOverlay
import com.mysmsapp.privatesms.feature.applock.AppLockRoute
import com.mysmsapp.privatesms.feature.applock.ApplockDestination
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
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlin.math.ceil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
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
    const val CONVERSATION_ARG_SENDER = "senderAddress"
    const val CONVERSATION_ARG_THREAD_ID = "threadId"
    const val CONVERSATION_PATTERN =
        "$CONVERSATION?$CONVERSATION_ARG_SENDER={$CONVERSATION_ARG_SENDER}&$CONVERSATION_ARG_THREAD_ID={$CONVERSATION_ARG_THREAD_ID}"
    const val COMPOSE = ComposeDestination.ROUTE
    const val REMINDERS = RemindersDestination.ROUTE
    const val SCHEDULER = SchedulerDestination.ROUTE
    const val SETTINGS = "settings"
    const val APP_LOCK = ApplockDestination.ROUTE
    const val VAULT_AND_RECYCLE_BIN = "vault_and_recycle_bin"
    const val BACKUP = "backup"

    fun conversationRoute(senderAddress: String, threadId: Long = -1L): String =
        "$CONVERSATION?$CONVERSATION_ARG_SENDER=${Uri.encode(senderAddress)}&$CONVERSATION_ARG_THREAD_ID=$threadId"
}

object InboxTestTags {
    const val LOADING_GATE = "main_onboarding_loading_gate"
    const val OPEN_SETTINGS_BUTTON = "inbox_open_settings_button"
    const val SORTING_STATUS_CARD = "inbox_sorting_status_card"
    const val CAPABILITY_INFO_CARD = "inbox_capability_info_card"
    const val NEW_MESSAGE_FAB = "inbox_new_message_fab"
    const val THREADS_LIST = "inbox_threads_list"
    const val EMPTY_STATE = "inbox_empty_state"
    const val SELECTION_TOP_BAR = "inbox_selection_top_bar"
    const val SELECTION_CLOSE_BUTTON = "inbox_selection_close"
    const val SELECTION_COUNT_TEXT = "inbox_selection_count"
    const val SELECTION_LOCK_TO_VAULT_BUTTON = "inbox_action_lock_to_vault"
    const val SELECTION_MOVE_TO_TRASH_BUTTON = "inbox_action_move_to_trash"
    const val SELECTION_PIN_BUTTON = "inbox_action_pin"
    const val SELECTION_STAR_BUTTON = "inbox_action_star"
    const val SELECTION_ARCHIVE_BUTTON = "inbox_action_archive"
    const val SELECTION_MARK_READ_BUTTON = "inbox_action_mark_read"
    const val SELECTION_MOVE_TO_BUTTON = "inbox_action_move_to"
    const val UNREAD_FILTER_CHIP = "inbox_filter_chip_unread"
    const val VAULT_STATUS_BANNER = "inbox_vault_status_banner"
    const val STATUS_BANNER_UNDO_BUTTON = "inbox_status_banner_undo"
    const val MOVE_TO_SHEET = "inbox_move_to_sheet"
    const val MOVE_TO_SCOPE_SIMILAR = "inbox_move_to_scope_similar"
    const val MOVE_TO_SCOPE_ALL_NON_OTP = "inbox_move_to_scope_all_non_otp"
    const val MOVE_TO_CONFIRM_BUTTON = "inbox_move_to_confirm"
    const val MOVE_TO_CANCEL_BUTTON = "inbox_move_to_cancel"
    const val OFFLINE_SEARCH_INPUT = "offline_search_input"
    const val OFFLINE_SEARCH_RESULTS = "offline_search_results_list"

    fun filterChip(tab: InboxFilterTab): String =
        "inbox_filter_chip_${tab.name.lowercase()}"

    fun threadRow(threadKey: String): String =
        "inbox_thread_$threadKey"

    fun unreadBadge(threadKey: String): String =
        "inbox_unread_badge_$threadKey"

    fun pinIndicator(threadKey: String): String =
        "inbox_pin_indicator_$threadKey"

    fun starIndicator(threadKey: String): String =
        "inbox_star_indicator_$threadKey"

    fun moveToCategoryOption(category: SmsCategory): String =
        "inbox_move_to_category_${category.name.lowercase()}"

    fun retryMmsBadge(threadKey: String): String =
        "inbox_retry_mms_badge_$threadKey"
}

enum class PrimarySectionTab(val label: String) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search"),
}

private const val CONTENT_OBSERVER_DEBOUNCE_MS = 250L

@AndroidEntryPoint
@Suppress("TooManyFunctions")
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

    @Inject
    lateinit var mmsTransportCoordinator: Lazy<MmsTransportCoordinator>

    @Inject
    lateinit var telephonyThreadRepository: Lazy<TelephonyThreadRepository>

    @Inject
    lateinit var scopedInboxRepository: Lazy<ScopedInboxRepository>

    @Inject
    lateinit var swipeGesturePreferencesStore: Lazy<SwipeGesturePreferencesStore>

    private data class ConversationDeepLinkPayload(
        val senderAddress: String,
        val threadId: Long,
    )

    private val pendingComposeDraft = MutableStateFlow<ComposeDraftPayload?>(null)
    private val pendingConversationDeepLink = MutableStateFlow<ConversationDeepLinkPayload?>(null)

    private val newIntentListener = Consumer<Intent> { incoming ->
        extractComposeDraftFromActivityIntent(incoming)?.let { draft ->
            pendingComposeDraft.value = draft
        }
        extractConversationDeepLinkFromActivityIntent(incoming)?.let { deepLink ->
            clearConversationDeepLinkExtras(incoming)
            pendingConversationDeepLink.value = deepLink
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
        extractConversationDeepLinkFromActivityIntent(intent)?.let { deepLink ->
            pendingConversationDeepLink.value = deepLink
        }
        addOnNewIntentListener(newIntentListener)

        setContent {
            MySmsTheme {
                val onboardingState by onboardingStateStore.completionState.collectAsStateWithLifecycle()
                val composeDraft by pendingComposeDraft.collectAsStateWithLifecycle()
                val conversationDeepLink by pendingConversationDeepLink.collectAsStateWithLifecycle()
                val authSessionManager = remember { vaultAuthSessionManager.get() }
                val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
                val isAppUnlocked by authSessionManager.isAppUnlocked.collectAsStateWithLifecycle()

                // Keep FLAG_SECURE active whenever whole-app lock is enabled so TaskSnapshotController
                // cannot capture unredacted Recents thumbnails before onStop() runs.
                FlagSecureScreenEffect(enabled = isAppLockEnabled)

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
                    val capabilities = IntelligenceCapabilityFlags.ReleaseDefault
                    val preLockScope = rememberCoroutineScope()
                    var pendingVaultLockAction by remember { mutableStateOf<PendingVaultLockAction?>(null) }
                    var preLockPinError by remember { mutableStateOf<String?>(null) }
                    var isConfiguringPreLockPin by remember { mutableStateOf(false) }
                    val isAppLocked = isAppLockEnabled && !isAppUnlocked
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

                    LaunchedEffect(conversationDeepLink) {
                        val target = conversationDeepLink ?: return@LaunchedEffect
                        pendingConversationDeepLink.value = null
                        clearConversationDeepLinkExtras(intent)
                        navController.navigate(
                            AppRoutes.conversationRoute(
                                senderAddress = target.senderAddress,
                                threadId = target.threadId,
                            ),
                        ) {
                            launchSingleTop = true
                        }
                    }

                    Box(modifier = Modifier.fillMaxSize()) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .then(
                                if (isAppLocked) {
                                    Modifier.clearAndSetSemantics { hideFromAccessibility() }
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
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
                            val passbookState by passbookViewModel.uiState.collectAsStateWithLifecycle()
                            val sortState by backgroundInboxSorter.sortingState.collectAsStateWithLifecycle()
                            val threads by backgroundInboxSorter.threads.collectAsStateWithLifecycle()
                            var isRoleHeld by remember { mutableStateOf(smsRoleController.isSmsRoleHeld()) }
                            var activeSection by remember { mutableStateOf(PrimarySectionTab.MESSAGES) }
                            var inboxStatusBanner by remember { mutableStateOf<String?>(null) }
                            var inboxUndoAction by remember { mutableStateOf<(() -> Unit)?>(null) }
                            var retryingMmsThreadKeys by remember { mutableStateOf(setOf<String>()) }
                            val resumeScope = rememberCoroutineScope()
                            val swipePrefsFlow = remember {
                                flow { emitAll(swipeGesturePreferencesStore.get().observePreferences()) }
                            }
                            val swipePrefs by swipePrefsFlow.collectAsStateWithLifecycle(
                                initialValue = SwipeGesturePreferences(),
                            )

                            LaunchedEffect(threads) {
                                val activeRetryableKeys = threads
                                    .filter { it.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE }
                                    .map { it.threadKey }
                                    .toSet()
                                retryingMmsThreadKeys = retryingMmsThreadKeys.intersect(activeRetryableKeys)
                            }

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

                            FlagSecureScreenEffect(enabled = activeSection == PrimarySectionTab.FINANCE)

                            val isPinConfigured by authSessionManager.isPinConfigured.collectAsStateWithLifecycle()
                            val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
                            var passbookAuthMode by remember { mutableStateOf<PassbookAuthMode?>(null) }
                            var passbookAuthFeedback by remember { mutableStateOf<String?>(null) }
                            var passbookPinError by remember { mutableStateOf<String?>(null) }
                            var isVerifyingPassbookPin by remember { mutableStateOf(false) }
                            var passbookThrottleSeconds by remember { mutableLongStateOf(0L) }
                            val inboxLifecycleOwner = LocalLifecycleOwner.current

                            DisposableEffect(inboxLifecycleOwner) {
                                val observer = LifecycleEventObserver { _, event ->
                                    if (event == Lifecycle.Event.ON_STOP) {
                                        passbookAuthMode = null
                                        passbookPinError = null
                                    }
                                }
                                inboxLifecycleOwner.lifecycle.addObserver(observer)
                                onDispose {
                                    inboxLifecycleOwner.lifecycle.removeObserver(observer)
                                }
                            }

                            LaunchedEffect(throttledUntilMillis, authSessionManager) {
                                while (true) {
                                    val remainingMs = authSessionManager.remainingThrottleMillis()
                                    passbookThrottleSeconds = if (remainingMs > 0L) {
                                        ceil(remainingMs / 1000.0).toLong()
                                    } else {
                                        0L
                                    }
                                    if (remainingMs <= 0L) break
                                    delay(250L)
                                }
                            }

                            fun launchPassbookBiometric(mode: PassbookAuthMode) {
                                val title = when (mode) {
                                    PassbookAuthMode.UNLOCK -> "Unlock Finance Passbook"
                                    PassbookAuthMode.DISABLE_LOCK -> "Disable Finance Passbook Lock"
                                }
                                val subtitle = when (mode) {
                                    PassbookAuthMode.UNLOCK -> "Verify your identity to view balances and transactions"
                                    PassbookAuthMode.DISABLE_LOCK -> "Verify your identity to turn off Passbook lock"
                                }
                                vaultBiometricAuthenticator.authenticate(
                                    activity = this@MainActivity,
                                    request = VaultBiometricPromptRequest(
                                        title = title,
                                        subtitle = subtitle,
                                        negativeButtonText = if (isPinConfigured) "Use Vault PIN" else "Cancel",
                                        allowDeviceCredentialFallback = true,
                                    ),
                                    onResult = { result ->
                                        val outcome = resolvePassbookBiometricOutcome(
                                            mode = mode,
                                            result = result,
                                            isPinConfigured = isPinConfigured,
                                        )
                                        if (outcome.biometricSucceeded) {
                                            authSessionManager.unlockWithBiometricSuccess()
                                            if (mode == PassbookAuthMode.DISABLE_LOCK) {
                                                passbookViewModel.disableFinanceLockAfterAuth()
                                            }
                                            passbookAuthMode = null
                                            passbookAuthFeedback = null
                                            passbookPinError = null
                                        } else {
                                            if (outcome.openPinSheetMode != null) {
                                                passbookAuthMode = outcome.openPinSheetMode
                                            }
                                            if (outcome.pinError != null) {
                                                passbookPinError = outcome.pinError
                                            }
                                            if (outcome.authFeedback != null) {
                                                passbookAuthFeedback = outcome.authFeedback
                                            }
                                        }
                                    },
                                )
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
                                val observerHandler = Handler(Looper.getMainLooper())
                                val debouncedRefresh = Runnable {
                                    backgroundInboxSorter.requestDebouncedRefreshIfAuthorized()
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
                                sortingState = sortState,
                                threads = threads,
                                vaultTrashInventory = vaultInventory,
                                statusBannerMessage = inboxStatusBanner,
                                onDismissStatusBanner = {
                                    inboxStatusBanner = null
                                    inboxUndoAction = null
                                },
                                onUndoStatusBanner = inboxUndoAction?.let { undo ->
                                    {
                                        inboxStatusBanner = null
                                        inboxUndoAction = null
                                        undo()
                                    }
                                },
                                leftSwipeAction = swipePrefs.leftSwipeAction,
                                rightSwipeAction = swipePrefs.rightSwipeAction,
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
                                onHeaderLockClick = {
                                    when {
                                        passbookState.isFinanceLocked -> launchPassbookBiometric(PassbookAuthMode.UNLOCK)
                                        passbookState.isFinanceLockEnabled -> launchPassbookBiometric(PassbookAuthMode.DISABLE_LOCK)
                                        else -> {
                                            passbookAuthFeedback = null
                                            passbookViewModel.enableFinanceLock()
                                        }
                                    }
                                },
                                onUnlockWithBiometrics = { launchPassbookBiometric(PassbookAuthMode.UNLOCK) },
                                onUnlockWithPin = {
                                    if (isPinConfigured) {
                                        passbookPinError = null
                                        passbookAuthMode = PassbookAuthMode.UNLOCK
                                    } else {
                                        passbookAuthFeedback =
                                            "No Vault PIN configured yet. Use Biometrics or set a Vault PIN in Settings."
                                    }
                                },
                                passbookAuthFeedbackMessage = passbookAuthFeedback,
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
                                                inboxUndoAction = null
                                                inboxStatusBanner = if (count > 0) {
                                                    "Moved $count message(s) to Recycle Bin (30-day recovery)."
                                                } else {
                                                    "Moved ${selectedThreads.size} conversation(s) to Recycle Bin."
                                                }
                                            }
                                        }
                                    },
                                onTogglePinThreads = { targetThreads, pinned ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        val previous = updateThreadTriageFlags(targetThreads) { existing, now ->
                                            existing.copy(
                                                isPinned = pinned,
                                                pinnedAtMillis = if (pinned) now else 0L,
                                                updatedAtMillis = now,
                                            )
                                        }
                                        withContext(Dispatchers.Main) {
                                            inboxStatusBanner = if (pinned) {
                                                "Pinned ${targetThreads.size} conversation(s)."
                                            } else {
                                                "Unpinned ${targetThreads.size} conversation(s)."
                                            }
                                            inboxUndoAction = {
                                                resumeScope.launch(Dispatchers.IO) {
                                                    restoreThreadTriageSnapshots(previous)
                                                }
                                            }
                                        }
                                    }
                                },
                                onToggleStarThreads = { targetThreads, starred ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        val previous = updateThreadTriageFlags(targetThreads) { existing, now ->
                                            existing.copy(
                                                isStarred = starred,
                                                updatedAtMillis = now,
                                            )
                                        }
                                        withContext(Dispatchers.Main) {
                                            inboxStatusBanner = if (starred) {
                                                "Starred ${targetThreads.size} conversation(s)."
                                            } else {
                                                "Removed star from ${targetThreads.size} conversation(s)."
                                            }
                                            inboxUndoAction = {
                                                resumeScope.launch(Dispatchers.IO) {
                                                    restoreThreadTriageSnapshots(previous)
                                                }
                                            }
                                        }
                                    }
                                },
                                onToggleArchiveThreads = { targetThreads, archived ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        val previous = updateThreadTriageFlags(targetThreads) { existing, now ->
                                            existing.copy(
                                                isArchived = archived,
                                                updatedAtMillis = now,
                                            )
                                        }
                                        withContext(Dispatchers.Main) {
                                            inboxStatusBanner = if (archived) {
                                                "Archived ${targetThreads.size} conversation(s). Reachable in Archived & All Messages."
                                            } else {
                                                "Unarchived ${targetThreads.size} conversation(s)."
                                            }
                                            inboxUndoAction = {
                                                resumeScope.launch(Dispatchers.IO) {
                                                    restoreThreadTriageSnapshots(previous)
                                                }
                                            }
                                        }
                                    }
                                },
                                onToggleReadThreads = { targetThreads, markRead ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        val updated = toggleThreadsReadState(targetThreads, markRead)
                                        withContext(Dispatchers.Main) {
                                            if (updated > 0) {
                                                inboxStatusBanner = if (markRead) {
                                                    "Marked ${targetThreads.size} conversation(s) as read."
                                                } else {
                                                    "Marked ${targetThreads.size} conversation(s) as unread."
                                                }
                                                inboxUndoAction = {
                                                    resumeScope.launch(Dispatchers.IO) {
                                                        toggleThreadsReadState(targetThreads, !markRead)
                                                    }
                                                }
                                            } else if (!smsRoleController.isSmsRoleHeld()) {
                                                inboxUndoAction = null
                                                inboxStatusBanner =
                                                    "Restore Default SMS access in Settings to change read status."
                                            }
                                        }
                                    }
                                },
                                onMoveThreadsToCategory = { targetThreads, destination, scope ->
                                    resumeScope.launch(Dispatchers.IO) {
                                        applyInboxMoveRule(
                                            threads = targetThreads,
                                            destination = destination,
                                            scope = scope,
                                        )
                                        withContext(Dispatchers.Main) {
                                            inboxUndoAction = null
                                            inboxStatusBanner =
                                                "Moved ${targetThreads.size} conversation(s) to ${destination.displayName} and saved rule."
                                        }
                                    }
                                },
                                )

                                val activePassbookAuthMode = passbookAuthMode
                                if (activePassbookAuthMode != null) {
                                    FlagSecureScreenEffect(enabled = true)
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .background(Color.Black.copy(alpha = 0.45f))
                                            .pointerInput(Unit) {
                                                awaitPointerEventScope {
                                                    while (true) {
                                                        val event = awaitPointerEvent()
                                                        event.changes.forEach { it.consume() }
                                                    }
                                                }
                                            }
                                            .testTag("passbook_vault_pin_gate_overlay"),
                                        contentAlignment = Alignment.BottomCenter,
                                    ) {
                                        SharedVaultPinSheet(
                                            isPinConfigured = true,
                                            remainingThrottleSeconds = passbookThrottleSeconds,
                                            errorMessage = passbookPinError,
                                            isBusy = isVerifyingPassbookPin,
                                            onClose = {
                                                passbookAuthMode = null
                                                passbookPinError = null
                                            },
                                            onRequestBiometricUnlock = {
                                                launchPassbookBiometric(activePassbookAuthMode)
                                            },
                                            onRequestDeviceLockRecovery = {
                                                launchPassbookBiometric(activePassbookAuthMode)
                                            },
                                            onSubmitPinForUnlock = { pin ->
                                                if (isVerifyingPassbookPin) {
                                                    SecretMemory.zeroize(pin)
                                                } else {
                                                    isVerifyingPassbookPin = true
                                                    resumeScope.launch {
                                                        try {
                                                            val matched = withContext(Dispatchers.Default) {
                                                                authSessionManager.unlockWithPin(pin)
                                                            }
                                                            if (matched) {
                                                                if (activePassbookAuthMode == PassbookAuthMode.DISABLE_LOCK) {
                                                                    passbookViewModel.disableFinanceLockAfterAuth()
                                                                }
                                                                passbookAuthMode = null
                                                                passbookPinError = null
                                                                passbookAuthFeedback = null
                                                            } else {
                                                                val remMs = authSessionManager.remainingThrottleMillis()
                                                                passbookThrottleSeconds = if (remMs > 0L) {
                                                                    ceil(remMs / 1000.0).toLong()
                                                                } else {
                                                                    0L
                                                                }
                                                                passbookPinError = "Incorrect Vault PIN. Try again."
                                                            }
                                                        } finally {
                                                            SecretMemory.zeroize(pin)
                                                            isVerifyingPassbookPin = false
                                                        }
                                                    }
                                                }
                                            },
                                            onConfigureNewPin = { pin -> SecretMemory.zeroize(pin) },
                                            modifier = Modifier.verticalScroll(rememberScrollState()),
                                        )
                                    }
                                }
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
                            val senderAddress = backStackEntry.arguments
                                ?.getString(AppRoutes.CONVERSATION_ARG_SENDER)
                                .orEmpty()
                            val threadId = backStackEntry.arguments
                                ?.getLong(AppRoutes.CONVERSATION_ARG_THREAD_ID)
                                ?: -1L
                            val conversationViewModel: LiveConversationViewModel = hiltViewModel()
                            val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
                            val conversationScope = rememberCoroutineScope()

                            val phoneStatePermissionLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                                contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission(),
                            ) { granted ->
                                conversationViewModel.onSimPermissionResult(granted)
                            }
                            val mmsAttachmentLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
                                contract = androidx.activity.result.contract.ActivityResultContracts.OpenDocument(),
                            ) { uri ->
                                if (uri != null) {
                                    conversationViewModel.onAddAttachment(uri)
                                }
                            }

                            LaunchedEffect(senderAddress, threadId) {
                                conversationViewModel.bindConversation(
                                    senderAddress = senderAddress,
                                    threadId = threadId,
                                )
                            }

                            ConversationMoveRuleScreen(
                                state = conversationState,
                                onBackClick = { navController.popBackStack() },
                                onSelectMessage = conversationViewModel::selectMessageForMove,
                                onSelectDestination = conversationViewModel::selectDestination,
                                onSelectScope = conversationViewModel::selectScope,
                                onApplyScopedMove = {
                                    conversationViewModel.applyScopedMove {
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                    }
                                },
                                onJustThisMessageClick = {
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
                                onAttachClick = {
                                    mmsAttachmentLauncher.launch(
                                        arrayOf("image/*", "video/*", "audio/*", "text/x-vcard", "application/pdf"),
                                    )
                                },
                                onRemoveAttachment = conversationViewModel::onRemoveAttachment,
                                onRetryMmsDownload = conversationViewModel::onRetryMmsDownload,
                                onDismissMmsStatus = conversationViewModel::onDismissMmsStatus,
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
                                            senderAddress = senderAddress,
                                            onLocked = { navController.popBackStack() },
                                        )
                                    } else {
                                        conversationScope.launch(Dispatchers.IO) {
                                            transitionSenderInVaultTrash(
                                                senderAddress = senderAddress,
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
                                            senderAddress = senderAddress,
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
                                onOpenAppLockClick = { navController.navigate(AppRoutes.APP_LOCK) },
                            )
                        }

                        composable(AppRoutes.APP_LOCK) {
                            val hasExistingVaultItems by produceState(initialValue = true) {
                                value = withContext(Dispatchers.IO) {
                                    runCatching {
                                        val dao = privateSmsDatabase.get().vaultTrashDao()
                                        dao.getMessagesByState(MessageStorageState.VAULT_OWNED).isNotEmpty() ||
                                            dao.getMessagesByState(MessageStorageState.TRASH_OWNED).any {
                                                it.originBeforeTrash == MessageStorageState.VAULT_OWNED
                                            }
                                    }.getOrDefault(true)
                                }
                            }
                            AppLockRoute(
                                authSessionManager = authSessionManager,
                                biometricAuthenticator = vaultBiometricAuthenticator,
                                hasExistingVaultItems = hasExistingVaultItems,
                                onBackClick = { navController.popBackStack() },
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
                                    authSessionManager.lockVaultSession()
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
                                authSessionManager = authSessionManager,
                                biometricAuthenticator = vaultBiometricAuthenticator,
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

                    if (isAppLocked) {
                        AppLockGateOverlay(
                            authSessionManager = authSessionManager,
                            biometricAuthenticator = vaultBiometricAuthenticator,
                            appName = bootstrapMetadata.appName,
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

    private suspend fun updateThreadTriageFlags(
        threads: List<InboxThreadSummary>,
        transform: (ThreadTriageStateEntity, Long) -> ThreadTriageStateEntity,
    ): List<Pair<String, ThreadTriageStateEntity?>> {
        if (threads.isEmpty()) return emptyList()
        val dao = privateSmsDatabase.get().threadTriageStateDao()
        val now = System.currentTimeMillis()
        val previous = mutableListOf<Pair<String, ThreadTriageStateEntity?>>()
        val updatedEntities = mutableListOf<ThreadTriageStateEntity>()
        for (thread in threads) {
            val existing = dao.getByThreadKey(thread.threadKey)
            previous += thread.threadKey to existing
            val base = existing ?: ThreadTriageStateEntity(
                threadKey = thread.threadKey,
                isPinned = thread.isPinned,
                pinnedAtMillis = thread.pinnedAtMillis,
                isStarred = thread.isStarred,
                isArchived = thread.isArchived,
                updatedAtMillis = now,
            )
            updatedEntities += transform(base, now)
        }
        dao.upsertAll(updatedEntities)
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return previous
    }

    private suspend fun restoreThreadTriageSnapshots(
        previous: List<Pair<String, ThreadTriageStateEntity?>>,
    ) {
        val dao = privateSmsDatabase.get().threadTriageStateDao()
        for ((threadKey, snapshot) in previous) {
            if (snapshot == null) {
                dao.deleteByThreadKey(threadKey)
            } else {
                dao.upsert(snapshot)
            }
        }
        backgroundInboxSorter.refreshInboxIfAuthorized()
    }

    private suspend fun toggleThreadsReadState(
        threads: List<InboxThreadSummary>,
        markRead: Boolean,
    ): Int {
        if (!smsRoleController.isSmsRoleHeld() || threads.isEmpty()) return 0
        val repo = telephonyThreadRepository.get()
        var total = 0
        for (thread in threads) {
            total += if (markRead) {
                repo.markThreadAsRead(threadId = thread.threadId, fallbackAddress = thread.senderAddress)
            } else {
                repo.markThreadAsUnread(threadId = thread.threadId, fallbackAddress = thread.senderAddress)
            }
        }
        return total
    }

    private suspend fun applyInboxMoveRule(
        threads: List<InboxThreadSummary>,
        destination: SmsCategory,
        scope: RuleScope,
    ) {
        if (threads.isEmpty()) return
        val repo = scopedInboxRepository.get()
        val now = System.currentTimeMillis()
        for (thread in threads) {
            val anchorSms = IncomingSms(
                messageId = "thread_anchor:${thread.threadKey}",
                sender = thread.senderAddress,
                body = thread.snippet,
                timestampEpochMs = thread.timestampEpochMs,
                formattedTime = thread.formattedTimestamp,
            )
            repo.applyMoveDecision(
                anchorSms = anchorSms,
                targetCategory = destination,
                scope = scope,
                nowEpochMs = now,
            )
        }
        backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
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

    private fun extractConversationDeepLinkFromActivityIntent(
        source: Intent?,
    ): ConversationDeepLinkPayload? {
        if (source == null) return null
        if (!source.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false)) {
            return null
        }
        val sender = source.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER)
            ?.trim()
            .orEmpty()
        if (sender.isEmpty()) return null
        val threadId = source.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L)
        return ConversationDeepLinkPayload(
            senderAddress = sender,
            threadId = threadId,
        )
    }

    private fun clearConversationDeepLinkExtras(target: Intent?) {
        target?.removeExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION)
        target?.removeExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER)
        target?.removeExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID)
    }
}

internal enum class PassbookAuthMode {
    UNLOCK,
    DISABLE_LOCK,
}

internal data class PassbookBiometricOutcome(
    val biometricSucceeded: Boolean = false,
    val openPinSheetMode: PassbookAuthMode? = null,
    val pinError: String? = null,
    val authFeedback: String? = null,
)

internal fun resolvePassbookBiometricOutcome(
    mode: PassbookAuthMode,
    result: VaultBiometricAuthResult,
    isPinConfigured: Boolean,
): PassbookBiometricOutcome = when (result) {
    VaultBiometricAuthResult.Succeeded -> PassbookBiometricOutcome(biometricSucceeded = true)

    VaultBiometricAuthResult.Cancelled -> {
        if (mode == PassbookAuthMode.DISABLE_LOCK && isPinConfigured) {
            PassbookBiometricOutcome(
                openPinSheetMode = mode,
                pinError = "Biometric verification cancelled. Enter your Vault PIN to disable Passbook lock.",
            )
        } else {
            PassbookBiometricOutcome(
                authFeedback = "Biometric verification cancelled. Try again or use your Vault PIN.",
            )
        }
    }

    VaultBiometricAuthResult.Unavailable -> {
        if (isPinConfigured) {
            PassbookBiometricOutcome(
                openPinSheetMode = mode,
                pinError = "Biometrics unavailable. Enter your Vault PIN.",
            )
        } else {
            PassbookBiometricOutcome(
                authFeedback = "Biometrics unavailable on this device.",
            )
        }
    }

    is VaultBiometricAuthResult.Failed -> {
        if (mode == PassbookAuthMode.DISABLE_LOCK && isPinConfigured) {
            PassbookBiometricOutcome(
                openPinSheetMode = mode,
                pinError = "Biometric verification failed. Enter your Vault PIN to disable Passbook lock.",
            )
        } else {
            PassbookBiometricOutcome(
                authFeedback = "Biometric verification failed. Try again or use your Vault PIN.",
            )
        }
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
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        val event = awaitPointerEvent()
                        event.changes.forEach { it.consume() }
                    }
                }
            }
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
    onHeaderLockClick: () -> Unit,
    onUnlockWithBiometrics: () -> Unit,
    onUnlockWithPin: () -> Unit,
    passbookAuthFeedbackMessage: String? = null,
    onSelectTransaction: (String?) -> Unit,
    onApplyOverride: (String, FinancialTransactionState, String?) -> Unit,
    onHighlightSms: (String?) -> Unit,
    onOpenSettingsClick: () -> Unit,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    threads: List<InboxThreadSummary> = emptyList(),
    vaultTrashInventory: VaultTrashInventory = emptyVaultTrashInventory(),
    statusBannerMessage: String? = null,
    onDismissStatusBanner: () -> Unit = {},
    onUndoStatusBanner: (() -> Unit)? = null,
    leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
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
    onTogglePinThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleStarThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleArchiveThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleReadThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onMoveThreadsToCategory: (List<InboxThreadSummary>, SmsCategory, RuleScope) -> Unit = { _, _, _ -> },
    retryingMmsThreadKeys: Set<String> = emptySet(),
    onRetryMmsClick: (InboxThreadSummary) -> Unit = {},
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
                            vaultTrashInventory = vaultTrashInventory,
                            statusBannerMessage = statusBannerMessage,
                            onDismissStatusBanner = onDismissStatusBanner,
                            onUndoStatusBanner = onUndoStatusBanner,
                            leftSwipeAction = leftSwipeAction,
                            rightSwipeAction = rightSwipeAction,
                            capabilities = capabilities,
                            onOpenSettingsClick = onOpenSettingsClick,
                            onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
                            onOpenComposeClick = onOpenComposeClick,
                            onOpenRemindersClick = onOpenRemindersClick,
                            onOpenSchedulerClick = onOpenSchedulerClick,
                            onOpenThreadClick = onOpenThreadClick,
                            onLockThreadsToVault = onLockThreadsToVault,
                            onMoveThreadsToTrash = onMoveThreadsToTrash,
                            onTogglePinThreads = onTogglePinThreads,
                            onToggleStarThreads = onToggleStarThreads,
                            onToggleArchiveThreads = onToggleArchiveThreads,
                            onToggleReadThreads = onToggleReadThreads,
                            onMoveThreadsToCategory = onMoveThreadsToCategory,
                            retryingMmsThreadKeys = retryingMmsThreadKeys,
                            onRetryMmsClick = onRetryMmsClick,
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
                    onHeaderLockClick = onHeaderLockClick,
                    onUnlockWithBiometrics = onUnlockWithBiometrics,
                    onUnlockWithPin = onUnlockWithPin,
                    onSelectTransaction = onSelectTransaction,
                    onApplyOverride = onApplyOverride,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                    authFeedbackMessage = passbookAuthFeedbackMessage,
                )

                PrimarySectionTab.REMINDERS -> RemindersRoute(
                    viewModel = hiltViewModel(),
                    onBackClick = null,
                    onOpenSchedulerClick = onOpenSchedulerClick,
                    capabilities = capabilities,
                    onOpenSourceSms = { smsId ->
                        onHighlightSms(smsId)
                        onSelectSection(PrimarySectionTab.MESSAGES)
                    },
                    showBottomNavBar = false,
                )

                PrimarySectionTab.SEARCH -> OfflineSearchSection(
                    visibleInboxMessagesFlow = visibleInboxMessagesFlow,
                    searchInboxMessages = searchInboxMessages,
                    onOpenConversation = onOpenSearchConversation,
                )
            }
        }
    }
}

@Composable
@Suppress("CyclomaticComplexMethod")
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
    capabilities: IntelligenceCapabilityFlags = IntelligenceCapabilityFlags.ReleaseDefault,
    onOpenComposeClick: () -> Unit = {},
    onOpenThreadClick: (InboxThreadSummary) -> Unit = { onOpenSampleConversationClick() },
    vaultTrashInventory: VaultTrashInventory = emptyVaultTrashInventory(),
    statusBannerMessage: String? = null,
    onDismissStatusBanner: () -> Unit = {},
    onUndoStatusBanner: (() -> Unit)? = null,
    leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    onLockThreadsToVault: (List<InboxThreadSummary>) -> Unit = {},
    onMoveThreadsToTrash: (List<InboxThreadSummary>) -> Unit = {},
    onTogglePinThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleStarThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleArchiveThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleReadThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onMoveThreadsToCategory: (List<InboxThreadSummary>, SmsCategory, RuleScope) -> Unit = { _, _, _ -> },
    retryingMmsThreadKeys: Set<String> = emptySet(),
    onRetryMmsClick: (InboxThreadSummary) -> Unit = {},
    onOpenGuidedOffboarding: () -> Unit = { onOpenVaultAndRecycleBinClick?.invoke() },
    onRequestDefaultSmsRole: () -> Unit = onOpenSettingsClick,
    modifier: Modifier = Modifier,
) {
    var selectedTab by remember { mutableStateOf(InboxFilterTab.ALL_MESSAGES) }
    var unreadOnly by remember { mutableStateOf(false) }
    var selectedThreadKeys by remember { mutableStateOf(setOf<String>()) }
    var moveToSheetThreads by remember { mutableStateOf<List<InboxThreadSummary>>(emptyList()) }

    val tabMatchingUnreadCount = remember(threads, selectedTab) {
        threads.count { it.matchesFilter(selectedTab) && it.isUnread }
    }
    val visibleThreads = remember(threads, selectedTab, unreadOnly) {
        threads.filter { it.matchesFilter(selectedTab, unreadOnly) }
    }
    val selectedThreads = remember(threads, selectedThreadKeys) {
        threads.filter { it.threadKey in selectedThreadKeys }
    }
    val isSelectionMode = selectedThreadKeys.isNotEmpty()

    val triggerThreadAction: (InboxThreadSummary, InboxSwipeAction) -> Unit = { thread, action ->
        when (action) {
            InboxSwipeAction.MARK_READ_UNREAD -> {
                if (isSmsRoleHeld) {
                    onToggleReadThreads(listOf(thread), thread.isUnread)
                }
            }
            InboxSwipeAction.ARCHIVE -> onToggleArchiveThreads(listOf(thread), !thread.isArchived)
            InboxSwipeAction.MOVE_TO -> moveToSheetThreads = listOf(thread)
            InboxSwipeAction.STAR -> onToggleStarThreads(listOf(thread), !thread.isStarred)
            InboxSwipeAction.MOVE_TO_TRASH -> {
                if (isSmsRoleHeld) {
                    onMoveThreadsToTrash(listOf(thread))
                }
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (isSelectionMode) {
                val allPinned = selectedThreads.isNotEmpty() && selectedThreads.all { it.isPinned }
                val allStarred = selectedThreads.isNotEmpty() && selectedThreads.all { it.isStarred }
                val allArchived = selectedThreads.isNotEmpty() && selectedThreads.all { it.isArchived }
                val anyUnread = selectedThreads.any { it.isUnread }

                Surface(
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag(InboxTestTags.SELECTION_TOP_BAR),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 4.dp),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 52.dp),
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

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                                .padding(horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    onTogglePinThreads(targets, !allPinned)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_PIN_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.PushPin,
                                    contentDescription = if (allPinned) "Unpin selected" else "Pin selected",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (allPinned) "Unpin" else "Pin",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }

                            TextButton(
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    onToggleStarThreads(targets, !allStarred)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_STAR_BUTTON),
                            ) {
                                Icon(
                                    imageVector = if (allStarred) Icons.Outlined.StarOutline else Icons.Filled.Star,
                                    contentDescription = if (allStarred) "Unstar selected" else "Star selected",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (allStarred) "Unstar" else "Star",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }

                            TextButton(
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    onToggleArchiveThreads(targets, !allArchived)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_ARCHIVE_BUTTON),
                            ) {
                                Icon(
                                    imageVector = if (allArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                                    contentDescription = if (allArchived) "Unarchive selected" else "Archive selected",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (allArchived) "Unarchive" else "Archive",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }

                            TextButton(
                                enabled = isSmsRoleHeld,
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    onToggleReadThreads(targets, anyUnread)
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_MARK_READ_BUTTON),
                            ) {
                                val contentTint = if (isSmsRoleHeld) {
                                    MaterialTheme.colorScheme.onPrimary
                                } else {
                                    MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.45f)
                                }
                                Icon(
                                    imageVector = if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
                                    contentDescription = if (anyUnread) "Mark selected as read" else "Mark selected as unread",
                                    tint = contentTint,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = if (anyUnread) "Mark read" else "Mark unread",
                                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                                    color = contentTint,
                                    modifier = Modifier.padding(start = 4.dp),
                                )
                            }

                            TextButton(
                                onClick = {
                                    val targets = selectedThreads
                                    selectedThreadKeys = emptySet()
                                    moveToSheetThreads = targets
                                },
                                modifier = Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_MOVE_TO_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                                    contentDescription = "Move selected to category",
                                    tint = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = "Move to",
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
                verticalAlignment = Alignment.CenterVertically,
            ) {
                InboxUnreadFilterChip(
                    unreadCount = tabMatchingUnreadCount,
                    isActive = unreadOnly,
                    onClick = { unreadOnly = !unreadOnly },
                    modifier = Modifier.testTag(InboxTestTags.UNREAD_FILTER_CHIP),
                )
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
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            if (onUndoStatusBanner != null) {
                                TextButton(
                                    onClick = onUndoStatusBanner,
                                    modifier = Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON),
                                ) {
                                    Text(
                                        text = "Undo",
                                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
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
            }

            InboxSortingStatusCard(
                sortingState = sortingState,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            )

            if (visibleThreads.isEmpty()) {
                InboxEmptyThreadsCard(
                    selectedTab = selectedTab,
                    unreadOnly = unreadOnly,
                    onShowAllClick = {
                        selectedTab = InboxFilterTab.ALL_MESSAGES
                        unreadOnly = false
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
                    itemsIndexed(
                        items = visibleThreads,
                        key = { _, item -> item.threadKey },
                    ) { index, thread ->
                        val isThreadSelected = thread.threadKey in selectedThreadKeys
                        val isThreadRetryingMms = thread.threadKey in retryingMmsThreadKeys
                        InboxSwipeableThreadRow(
                            thread = thread,
                            isSelectionMode = isSelectionMode,
                            isSmsRoleHeld = isSmsRoleHeld,
                            leftSwipeAction = leftSwipeAction,
                            rightSwipeAction = rightSwipeAction,
                            onTriggerSwipeAction = triggerThreadAction,
                        ) {
                            InboxThreadRow(
                                thread = thread,
                                paletteIndex = index,
                                isSelected = isThreadSelected,
                                isRetryingMms = isThreadRetryingMms,
                                leftSwipeAction = leftSwipeAction,
                                rightSwipeAction = rightSwipeAction,
                                isSmsRoleHeld = isSmsRoleHeld,
                                onTriggerSwipeAction = { action -> triggerThreadAction(thread, action) },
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
                                onRetryMmsClick = { onRetryMmsClick(thread) },
                            )
                        }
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

    if (moveToSheetThreads.isNotEmpty()) {
        InboxMoveToBottomSheet(
            targetThreads = moveToSheetThreads,
            onDismiss = { moveToSheetThreads = emptyList() },
            onConfirmMove = { destination, scope ->
                val targets = moveToSheetThreads
                moveToSheetThreads = emptyList()
                onMoveThreadsToCategory(targets, destination, scope)
            },
        )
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
        onQueryChange = { searchQuery = it },
        onOpenConversation = { sender -> onOpenConversation(sender, -1L) },
        onOpenConversationThread = onOpenConversation,
    )
}

@Composable
internal fun OfflineSearchTab(
    results: List<MessageMetaRecord>,
    query: String,
    onQueryChange: (String) -> Unit,
    onOpenConversation: (String) -> Unit,
    onOpenConversationThread: ((String, Long) -> Unit)? = null,
) {
    val providerBackedResults = remember(results) {
        results.filter { it.storageState == MessageStorageState.PROVIDER_BACKED }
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
            label = { Text("Offline Search (RRN, UMN, Merchant, Sender)") },
            singleLine = true,
            modifier = Modifier
                .fillMaxWidth()
                .testTag(InboxTestTags.OFFLINE_SEARCH_INPUT),
        )
        if (providerBackedResults.isEmpty()) {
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

private fun decodeInboxContactPhoto(
    context: Context,
    uriString: String,
): ImageBitmap? {
    val uri = runCatching { Uri.parse(uriString) }.getOrNull() ?: return null
    return runCatching {
        context.contentResolver.openInputStream(uri)?.use { stream ->
            BitmapFactory.decodeStream(stream)?.asImageBitmap()
        }
    }.getOrNull()
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
@Suppress("CyclomaticComplexMethod")
internal fun InboxThreadRow(
    thread: InboxThreadSummary,
    paletteIndex: Int,
    isSelected: Boolean,
    isRetryingMms: Boolean = false,
    leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    isSmsRoleHeld: Boolean = true,
    onTriggerSwipeAction: (InboxSwipeAction) -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRetryMmsClick: () -> Unit = {},
) {
    val (avatarBg, avatarFg) = avatarPaletteFor(paletteIndex)
    val context = LocalContext.current
    val contactPhotoBitmap by produceState<ImageBitmap?>(
        initialValue = null,
        key1 = thread.contactPhotoUri,
    ) {
        val uriString = thread.contactPhotoUri
        value = if (uriString.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.IO) {
                decodeInboxContactPhoto(context, uriString)
            }
        }
    }
    val rowBg = if (isSelected) {
        MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.70f)
    } else {
        MaterialTheme.colorScheme.surface
    }

    val accessibilityActions = remember(thread, leftSwipeAction, rightSwipeAction, isSmsRoleHeld) {
        buildList {
            if (!leftSwipeAction.requiresDefaultSmsRole || isSmsRoleHeld) {
                add(
                    CustomAccessibilityAction(
                        label = swipeActionLabelForThread(leftSwipeAction, thread),
                    ) {
                        onTriggerSwipeAction(leftSwipeAction)
                        true
                    },
                )
            }
            if (rightSwipeAction != leftSwipeAction && (!rightSwipeAction.requiresDefaultSmsRole || isSmsRoleHeld)) {
                add(
                    CustomAccessibilityAction(
                        label = swipeActionLabelForThread(rightSwipeAction, thread),
                    ) {
                        onTriggerSwipeAction(rightSwipeAction)
                        true
                    },
                )
            }
        }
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
                onLongClickLabel = "Select ${thread.displayTitle} for triage actions",
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .semantics {
                selected = isSelected
                if (accessibilityActions.isNotEmpty()) {
                    customActions = accessibilityActions
                }
            }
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
                val photo = contactPhotoBitmap
                if (photo != null) {
                    Image(
                        bitmap = photo,
                        contentDescription = thread.displayTitle,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .fillMaxSize()
                            .clip(CircleShape),
                    )
                } else {
                    Text(
                        text = thread.avatarInitials,
                        style = MaterialTheme.typography.titleMedium,
                        color = avatarFg,
                    )
                }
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
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                ) {
                    Text(
                        text = thread.displayTitle,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium.copy(
                            fontWeight = if (thread.isUnread) FontWeight.Bold else FontWeight.Medium,
                        ),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (thread.isPinned) {
                        Icon(
                            imageVector = Icons.Filled.PushPin,
                            contentDescription = "Pinned",
                            tint = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier
                                .size(15.dp)
                                .testTag(InboxTestTags.pinIndicator(thread.threadKey)),
                        )
                    }
                    if (thread.isStarred) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = "Starred",
                            tint = Color(0xFFFFB95F),
                            modifier = Modifier
                                .size(15.dp)
                                .testTag(InboxTestTags.starIndicator(thread.threadKey)),
                        )
                    }
                }

                if (thread.formattedTimestamp.isNotEmpty()) {
                    Text(
                        text = thread.formattedTimestamp,
                        modifier = Modifier.padding(start = 8.dp),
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.weight(1f),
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
                if (thread.isUnread) {
                    InboxNumericUnreadBadge(
                        unreadCount = thread.unreadCount,
                        modifier = Modifier.testTag(InboxTestTags.unreadBadge(thread.threadKey)),
                    )
                }
            }

            val isMmsDownloading = isRetryingMms || thread.mmsDownloadState == MmsDownloadState.DOWNLOADING
            val showMmsBadge = isMmsDownloading || thread.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE
            val hasBadges = thread.isOtp ||
                thread.hasAutoPayNotice ||
                thread.simBadgeLabel != null ||
                showMmsBadge
            if (hasBadges) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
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
                    if (showMmsBadge) {
                        Box(
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clickable(
                                    enabled = !isMmsDownloading,
                                    role = Role.Button,
                                    onClickLabel = "Retry MMS download for ${thread.displayTitle}",
                                    onClick = onRetryMmsClick,
                                )
                                .testTag(InboxTestTags.retryMmsBadge(thread.threadKey)),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            InboxThreadBadge(
                                text = if (isMmsDownloading) "Downloading…" else "Retry MMS",
                                backgroundColor = if (isMmsDownloading) {
                                    MaterialTheme.colorScheme.secondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.errorContainer
                                },
                                contentColor = if (isMmsDownloading) {
                                    MaterialTheme.colorScheme.onSecondaryContainer
                                } else {
                                    MaterialTheme.colorScheme.onErrorContainer
                                },
                                bold = true,
                            )
                        }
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
    unreadOnly: Boolean = false,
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
                text = if (unreadOnly) {
                    "No unread conversations in ${selectedTab.label}"
                } else {
                    "No conversations in ${selectedTab.label}"
                },
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = "Incoming SMS and MMS saved to Android Telephony appear here automatically.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (selectedTab != InboxFilterTab.ALL_MESSAGES || unreadOnly) {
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
