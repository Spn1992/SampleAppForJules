package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.StringRes
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.CustomFolderDao
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleSaveResult
import com.mysmsapp.privatesms.core.database.DefaultInboxTabPreferencesStore
import com.mysmsapp.privatesms.core.database.KeywordRematerializationSpec
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferencesStore
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultMembershipSnapshot
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.UnlockChecklistPhase
import com.mysmsapp.privatesms.core.designsystem.labelRes
import com.mysmsapp.privatesms.core.designsystem.theme.InMemoryThemePreferenceStore
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.logging.DiagnosticLogger
import com.mysmsapp.privatesms.core.logging.SensitiveDataRedactor
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.BackupHealthProvider
import com.mysmsapp.privatesms.core.model.BackupHealthSnapshot
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.CustomSmsParserRule
import com.mysmsapp.privatesms.core.model.CustomSmsParserRuleValidationError
import com.mysmsapp.privatesms.core.model.CustomSmsSenderMatchMode
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.FolderRetentionWindow
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.OtpRetentionWindow
import com.mysmsapp.privatesms.core.model.PackageSourceKind
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SettingsAndRulesApplyResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesExportResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesParseResult
import com.mysmsapp.privatesms.core.model.SettingsAndRulesPreparedImport
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferError
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferGateway
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotOption
import com.mysmsapp.privatesms.core.notifications.NotificationActionSlotsConfig
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.notifications.NotificationChannelSupport
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.notifications.NotificationShadeMuteDuration
import com.mysmsapp.privatesms.core.notifications.NotificationShadeSnoozeDuration
import com.mysmsapp.privatesms.core.notifications.QuietHoursConfig
import com.mysmsapp.privatesms.core.notifications.QuietHoursPreferencesStore
import com.mysmsapp.privatesms.core.notifications.SimSlotChannelDescriptor
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeAudienceScope
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeExpirationScheduler
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyLogEntry
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.feature.settings.KeywordSortingRulesStore.Companion.toRematerializationSpec
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.io.OutputStream
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import javax.inject.Inject
import kotlin.math.ceil
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

data class SettingsSnackbarEvent(
    val id: Long,
    val message: String,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

data class AwayModePickedExclusionEvent(
    val id: Long,
    val phoneNumber: String,
)

enum class AwayModeExclusionAddOutcome {
    ADDED,
    DUPLICATE,
    INVALID,
}

internal data class AwayModeExclusionValidation(
    val outcome: AwayModeExclusionAddOutcome,
    val normalizedEntry: String? = null,
)

internal fun validateAwayModeExclusionInput(
    rawAddress: String,
    existingExclusions: List<String>,
): AwayModeExclusionValidation {
    val normalized =
        AwayModePreferencesStore.normalizeExclusionEntry(rawAddress)
            ?: return AwayModeExclusionValidation(AwayModeExclusionAddOutcome.INVALID)
    val isDuplicate =
        existingExclusions.any { existing ->
            existing == normalized || AwayModePreferencesStore.normalizeExclusionEntry(existing) == normalized
        }
    return if (isDuplicate) {
        AwayModeExclusionValidation(
            outcome = AwayModeExclusionAddOutcome.DUPLICATE,
            normalizedEntry = normalized,
        )
    } else {
        AwayModeExclusionValidation(
            outcome = AwayModeExclusionAddOutcome.ADDED,
            normalizedEntry = normalized,
        )
    }
}

/**
 * In-memory UI state for the offline SMS parser tester sheet.
 * Intentionally NOT serialized to [SavedStateHandle] / Android Bundle to protect sensitive
 * financial SMS content covered by FLAG_SECURE.
 */
data class SmsParserTesterUiState(
    val isOpen: Boolean = false,
    val sender: String = "",
    val body: String = "",
    val diagnostic: SmsExtractionDiagnostic? = null,
    val isDiagnosing: Boolean = false,
    val showInlineRuleForm: Boolean = false,
    val debitKeywords: String = DEFAULT_DEBIT_KEYWORDS,
    val creditKeywords: String = DEFAULT_CREDIT_KEYWORDS,
    val selectedAmountIndex: Int? = null,
    val ruleError: CustomSmsParserRuleValidationError? = null,
    val ruleSaved: Boolean = false,
) {
    companion object {
        const val DEFAULT_DEBIT_KEYWORDS = "debited, paid, withdrawn, spent"
        const val DEFAULT_CREDIT_KEYWORDS = "credited, received, deposited"
    }
}

data class SettingsUiState(
    val appName: String = AppBrandConfig.DEFAULT_APP_NAME,
    val packageName: String = AppBrandConfig.DEFAULT_APPLICATION_ID,
    val isSmsRoleHeld: Boolean = false,
    val isNotificationsGranted: Boolean = false,
    val isContactsGranted: Boolean = true,
    val hasRequestedContactsPermission: Boolean = false,
    val isContactsPermissionPermanentlyDenied: Boolean = false,
    val appVersionLabel: String = "",
    val installSource: InstallSourceClassification,
    val selectedOemSkin: OemSkin = OemSkin.PIXEL,
    val isOemGuideExpanded: Boolean = false,
    val showRestrictedUnlockGuide: Boolean = false,
    val hasTriggeredRecoveryRolePrompt: Boolean = false,
    val awaitingReturnFromAppInfo: Boolean = false,
    val unlockPhase: UnlockChecklistPhase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
    val snackbarEvent: SettingsSnackbarEvent? = null,
    val restrictedUnlockStatusMessage: String? = null,
    val sortingState: InboxSortingState = InboxSortingState.BlockedUntilOnboardingComplete,
    val leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    val rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    val themePreference: ThemePreference = ThemePreference.SYSTEM,
    val dynamicColor: Boolean = false,
    val distributionFlavor: DistributionFlavor = DistributionFlavor.OFFLINE,
    val defaultInboxTab: InboxFilterTab = InboxFilterTab.ALL_MESSAGES,
    val notificationChannels: List<NotificationChannelStatus> = NotificationChannelStatusReader.defaultChannels(),
    val perSimNotificationChannelsEnabled: Boolean = false,
    val simNotificationChannels: List<NotificationChannelStatus> = emptyList(),
    val askSimEveryTimeEnabled: Boolean = false,
    val retentionPreferences: RetentionPreferences = RetentionPreferences(),
    val savedMoveRules: List<SavedMoveRuleSummary> = emptyList(),
    val customFolders: List<CustomFolderSummary> = emptyList(),
    val customFolderEditor: CustomFolderEditorState? = null,
    val smartSortingEditorState: SmartSortingEditorUiState = SmartSortingEditorUiState(),
    val smsDeliveryReportsEnabled: Boolean = SmsDeliveryReportPreferencesStore.DEFAULT_ENABLED,
    val wholeAppFlagSecureEnabled: Boolean = WholeAppFlagSecurePreferencesStore.DEFAULT_WHOLE_APP_FLAG_SECURE_ENABLED,
    val incognitoKeyboardEnabled: Boolean = WholeAppFlagSecurePreferencesStore.DEFAULT_INCOGNITO_KEYBOARD_ENABLED,
    val rootTamperStatus: RootTamperStatus = RootTamperStatus(),
    val isRootWarningDismissed: Boolean = false,
    val storageBreakdown: LocalStorageBreakdown = LocalStorageBreakdown(),
    val dbMaintenanceResult: DbMaintenanceResult = DbMaintenanceResult(),
    val databaseEncryptionState: DatabaseEncryptionUiState = DatabaseEncryptionUiState(),
    val otpClipboardAutoClearSeconds: Int = OtpClipboardAutoClearPreferencesStore.DEFAULT_DELAY_SECONDS,
    val isSmsSignatureEnabled: Boolean = true,
    val globalSmsSignature: String = "",
    val activeSims: List<ActiveSimSlot> = emptyList(),
    val perSimSignatures: Map<Int, String> = emptyMap(),
    val autoDownloadMmsEnabled: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS,
    val autoDownloadMmsWhenRoamingEnabled: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_AUTO_DOWNLOAD_MMS_ROAMING,
    val groupMmsDefaultEnabled: Boolean = MmsAutoDownloadPreferencesStore.DEFAULT_GROUP_MMS_ENABLED,
    val savedKeywordRules: List<SavedKeywordRuleSummary> = emptyList(),
    val isEraseAllAuthPending: Boolean = false,
    val hasConfiguredPinForErasure: Boolean = false,
    val eraseAllPinThrottledUntilMillis: Long = 0L,
    val notificationPreviewPrivacyMode: NotificationPreviewPrivacyMode = NotificationPreviewPrivacyMode.DEFAULT,
    val hideNotificationPreviews: Boolean =
        notificationPreviewPrivacyMode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
    val repeatUnreadIntervalMinutes: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_INTERVAL_MINUTES,
    val repeatUnreadMaxCount: Int = NotificationActionContract.DEFAULT_REPEAT_UNREAD_MAX_COUNT,
    val notificationActionSlots: NotificationActionSlotsConfig = NotificationActionSlotsConfig.DEFAULT,
    val quietHoursConfig: QuietHoursConfig = QuietHoursConfig(),
    val chatFontSize: ChatFontSizeOption = ChatFontSizeOption.NORMAL,
    val simpleCharactersEnabled: Boolean = false,
    val enterKeySendsMessage: Boolean = false,
    val longSmsToMmsMode: LongSmsToMmsModeOption = LongSmsToMmsModeOption.CARRIER_DEFAULT,
    val longSmsToMmsCustomThreshold: Int =
        SettingsExperiencePreferencesStore.DEFAULT_LONG_SMS_TO_MMS_CUSTOM_THRESHOLD,
    val smsSendDelay: SmsSendDelayOption = SmsSendDelayOption.OFF,
    val leftSwipeOption: SwipeActionUiOption = SwipeActionUiOption.fromCoreAction(leftSwipeAction),
    val rightSwipeOption: SwipeActionUiOption = SwipeActionUiOption.fromCoreAction(rightSwipeAction),
    val doubleTapMessageAction: ConversationDoubleTapAction = ConversationDoubleTapAction.DEFAULT,
    val batteryOptimizationStatus: BatteryOptimizationStatus = BatteryOptimizationStatus.UNKNOWN,
    val canScheduleExactAlarms: Boolean = true,
    val backupHealth: BackupHealthSnapshot = BackupHealthSnapshot(),
    val quickReplyTemplates: List<String> = QuickReplyDefaults.DEFAULT_TEMPLATES,
    val quickReplyErrorMessage: String? = null,
    val showIphoneReactionsAsEmoji: Boolean = InboxPreferencesStore.DEFAULT_SHOW_IPHONE_REACTIONS_AS_EMOJI,
    val unansweredNudgesEnabled: Boolean = InboxPreferencesStore.DEFAULT_UNANSWERED_NUDGES_ENABLED,
    val inboxPreviewLineDensity: InboxPreviewLineDensityOption = InboxPreviewLineDensityOption.DEFAULT,
    val inboxSortMode: InboxSortMode = InboxSortMode.DEFAULT,
    val keepArchivedChatsArchived: Boolean = InboxPreferencesStore.DEFAULT_KEEP_ARCHIVED_CHATS_ARCHIVED,
    val awayModeSettings: AwayModeSettings = AwayModeSettings(),
    val awayModeReplyLog: List<AwayModeReplyLogEntry> = emptyList(),
    val awayModeMultiNumberChoices: List<ContactSummary> = emptyList(),
    val awayModePickedExclusionEvent: AwayModePickedExclusionEvent? = null,
    val isFinanceLockedForParserTester: Boolean = false,
    val recentLocalSmsForParserTester: List<PassbookSmsRecord> = emptyList(),
    val smsParserTester: SmsParserTesterUiState = SmsParserTesterUiState(),
    val promoOptOutRecords: List<PromoOptOutRecord> = emptyList(),
    val promoOptOutErrorMessage: String? = null,
    val pendingSettingsRulesImport: SettingsAndRulesPreparedImport? = null,
    val isSettingsRulesTransferInProgress: Boolean = false,
    val settingsRulesImportApplyError: String? = null,
) {
    val systemHealthChecklist: SystemHealthChecklistState
        get() =
            SystemHealthEvaluator.evaluate(
                isSmsRoleHeld = isSmsRoleHeld,
                isNotificationsGranted = isNotificationsGranted,
                notificationChannels = notificationChannels,
                simNotificationChannels = simNotificationChannels,
                perSimNotificationChannelsEnabled = perSimNotificationChannelsEnabled,
                batteryOptimizationStatus = batteryOptimizationStatus,
                canScheduleExactAlarms = canScheduleExactAlarms,
                isContactsGranted = isContactsGranted,
                hasRequestedContactsPermission = hasRequestedContactsPermission,
                backupHealth = backupHealth,
                sdkInt = installSource.sdkInt,
            )
}

sealed interface SettingsEffect {
    data object LaunchSmsRoleRequest : SettingsEffect

    data object OpenAppInfoSettings : SettingsEffect

    data object OpenAppNotificationSettings : SettingsEffect

    data class OpenChannelNotificationSettings(
        val channelId: String,
    ) : SettingsEffect

    data object RequestContactsPermission : SettingsEffect

    data object OpenContactsAppInfoSettings : SettingsEffect

    data class CopyDiagnosticsReport(
        val report: String,
    ) : SettingsEffect

    data class ExportDiagnosticsReport(
        val suggestedFileName: String,
        val report: String,
    ) : SettingsEffect

    data object RequestEraseAllAuthentication : SettingsEffect

    data object OpenBatteryOptimizationSettings : SettingsEffect

    data object OpenExactAlarmSettings : SettingsEffect
}

@HiltViewModel
@Suppress("TooManyFunctions", "LongParameterList", "LargeClass")
class SettingsViewModel private constructor(
    private val context: Context,
    private val installSourceDetector: InstallSourceDetector,
    private val smsRoleController: SmsRoleController,
    private val backgroundInboxSorter: BackgroundInboxSorter,
    private val themePreferenceStore: ThemePreferenceStore = InMemoryThemePreferenceStore(),
    private val swipeGesturePreferencesStore: SwipeGesturePreferencesStore? = null,
    private val defaultInboxTabPreferencesStore: DefaultInboxTabPreferencesStore? = null,
    private val retentionPreferencesStore: RetentionPreferencesStore? = null,
    private val scopedMoveRuleDao: ScopedMoveRuleDao? = null,
    private val customFolderDao: CustomFolderDao? = null,
    private val scopedInboxRepository: ScopedInboxRepository? = null,
    private val retentionCleanupTrigger: RetentionCleanupTrigger? = null,
    private val distributionFlavor: DistributionFlavor = defaultDistributionFlavor(),
    private val contactsResolver: ContactsResolver? = null,
    private val refreshContactDisplayTitlesAction: (suspend (Boolean) -> Int)? = null,
    private val smsDeliveryReportPreferencesStore: SmsDeliveryReportPreferencesStore? = null,
    private val diagnosticLogger: DiagnosticLogger? = null,
    private val wholeAppFlagSecurePreferencesStore: WholeAppFlagSecurePreferencesStore? = null,
    private val localRootTamperChecker: LocalRootTamperChecker? = null,
    private val dataMaintenanceGateway: SettingsDataMaintenanceGateway? = null,
    private val databaseEncryptionGateway: SettingsDatabaseEncryptionGateway? = null,
    private val otpClipboardAutoClearPreferencesStore: OtpClipboardAutoClearPreferencesStore? = null,
    private val smsSignaturePreferencesStore: SmsSignaturePreferencesStore? = null,
    private val activeSimProvider: ActiveSimProvider? = null,
    private val mmsAutoDownloadPreferencesStore: MmsAutoDownloadPreferencesStore? = null,
    private val keywordSortingRulesStore: KeywordSortingRulesStore? = null,
    private val vaultAuthSessionManager: VaultAuthSessionManager? = null,
    private val financeAuthSessionManager: FinanceAuthSessionManager? = null,
    private val settingsExperiencePreferencesStore: SettingsExperiencePreferencesStore? = null,
    private val batteryOptimizationChecker: BatteryOptimizationChecker? = null,
    private val customQuickRepliesStore: CustomQuickRepliesStore? = null,
    private val inboxPreferencesStore: InboxPreferencesStore? = null,
    private val awayModePreferencesStore: AwayModePreferencesStore? = null,
    private val awayModeStatusNotifier: AwayModeStatusNotifier? = null,
    private val awayModeExpirationScheduler: AwayModeExpirationScheduler? = null,
    private val awayModeClockMillis: () -> Long = System::currentTimeMillis,
    private val quietHoursPreferencesStore: QuietHoursPreferencesStore? = null,
    private val exactAlarmCapability: ExactAlarmCapability? = null,
    private val backupHealthProvider: BackupHealthProvider? = null,
    private val notificationChannelReader: (Context) -> List<NotificationChannelStatus> =
        NotificationChannelStatusReader::readChannels,
    private val simNotificationChannelReader: (Context, List<ActiveSimSlot>) -> List<NotificationChannelStatus> =
        NotificationChannelStatusReader::readSimSlotChannels,
    private val customSmsParserRuleRepository: CustomSmsParserRuleRepository? = null,
    private val passbookRepository: OfflinePassbookRepository? = null,
    private val passbookLedgerEngine: PassbookLedgerEngine? = null,
    private val promoOptOutStore: PromoOptOutStore? = null,
    private val vaultMembershipResolver: VaultMembershipResolver? = null,
    private val vaultTrashDao: VaultTrashDao? = null,
    private val settingsAndRulesTransferGateway: SettingsAndRulesTransferGateway? = null,
    private val savedStateHandle: SavedStateHandle = SavedStateHandle(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    @Inject
    constructor(
        @ApplicationContext context: Context,
        savedStateHandle: SavedStateHandle,
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        themePreferenceStore: ThemePreferenceStore,
        swipeGesturePreferencesStore: SwipeGesturePreferencesStore,
        defaultInboxTabPreferencesStore: DefaultInboxTabPreferencesStore,
        retentionPreferencesStore: RetentionPreferencesStore,
        scopedMoveRuleDao: ScopedMoveRuleDao,
        customFolderDao: CustomFolderDao,
        scopedInboxRepository: ScopedInboxRepository,
        retentionCleanupTrigger: RetentionCleanupTrigger,
        contactsResolver: ContactsResolver,
        telephonySyncReconciler: Lazy<TelephonySyncReconciler>,
        smsDeliveryReportPreferencesStore: SmsDeliveryReportPreferencesStore,
        diagnosticLogger: DiagnosticLogger,
        wholeAppFlagSecurePreferencesStore: WholeAppFlagSecurePreferencesStore,
        localRootTamperChecker: LocalRootTamperChecker,
        dataMaintenanceGateway: SettingsDataMaintenanceGateway,
        databaseEncryptionGateway: SettingsDatabaseEncryptionGateway,
        otpClipboardAutoClearPreferencesStore: OtpClipboardAutoClearPreferencesStore,
        smsSignaturePreferencesStore: SmsSignaturePreferencesStore,
        activeSimProvider: ActiveSimProvider,
        mmsAutoDownloadPreferencesStore: MmsAutoDownloadPreferencesStore,
        keywordSortingRulesStore: KeywordSortingRulesStore,
        vaultAuthSessionManager: VaultAuthSessionManager,
        financeAuthSessionManager: FinanceAuthSessionManager,
        settingsExperiencePreferencesStore: SettingsExperiencePreferencesStore,
        batteryOptimizationChecker: BatteryOptimizationChecker,
        customQuickRepliesStore: CustomQuickRepliesStore,
        inboxPreferencesStore: InboxPreferencesStore,
        awayModePreferencesStore: AwayModePreferencesStore,
        awayModeStatusNotifier: AwayModeStatusNotifier,
        awayModeExpirationScheduler: AwayModeExpirationScheduler,
        quietHoursPreferencesStore: QuietHoursPreferencesStore,
        exactAlarmCapability: ExactAlarmCapability,
        backupHealthProvider: BackupHealthProvider,
        customSmsParserRuleRepository: CustomSmsParserRuleRepository,
        passbookRepository: OfflinePassbookRepository,
        passbookLedgerEngine: PassbookLedgerEngine,
        promoOptOutStore: PromoOptOutStore,
        vaultMembershipResolver: VaultMembershipResolver,
        vaultTrashDao: VaultTrashDao,
        settingsAndRulesTransferGateway: SettingsAndRulesTransferGateway,
    ) : this(
        context = context,
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = themePreferenceStore,
        swipeGesturePreferencesStore = swipeGesturePreferencesStore,
        defaultInboxTabPreferencesStore = defaultInboxTabPreferencesStore,
        retentionPreferencesStore = retentionPreferencesStore,
        scopedMoveRuleDao = scopedMoveRuleDao,
        customFolderDao = customFolderDao,
        scopedInboxRepository = scopedInboxRepository,
        retentionCleanupTrigger = retentionCleanupTrigger,
        contactsResolver = contactsResolver,
        refreshContactDisplayTitlesAction = { force ->
            telephonySyncReconciler.get().refreshContactDisplayTitlesIfNeeded(force = force)
        },
        smsDeliveryReportPreferencesStore = smsDeliveryReportPreferencesStore,
        diagnosticLogger = diagnosticLogger,
        wholeAppFlagSecurePreferencesStore = wholeAppFlagSecurePreferencesStore,
        localRootTamperChecker = localRootTamperChecker,
        dataMaintenanceGateway = dataMaintenanceGateway,
        databaseEncryptionGateway = databaseEncryptionGateway,
        otpClipboardAutoClearPreferencesStore = otpClipboardAutoClearPreferencesStore,
        smsSignaturePreferencesStore = smsSignaturePreferencesStore,
        activeSimProvider = activeSimProvider,
        mmsAutoDownloadPreferencesStore = mmsAutoDownloadPreferencesStore,
        keywordSortingRulesStore = keywordSortingRulesStore,
        vaultAuthSessionManager = vaultAuthSessionManager,
        financeAuthSessionManager = financeAuthSessionManager,
        settingsExperiencePreferencesStore = settingsExperiencePreferencesStore,
        batteryOptimizationChecker = batteryOptimizationChecker,
        customQuickRepliesStore = customQuickRepliesStore,
        inboxPreferencesStore = inboxPreferencesStore,
        awayModePreferencesStore = awayModePreferencesStore,
        awayModeStatusNotifier = awayModeStatusNotifier,
        awayModeExpirationScheduler = awayModeExpirationScheduler,
        quietHoursPreferencesStore = quietHoursPreferencesStore,
        exactAlarmCapability = exactAlarmCapability,
        backupHealthProvider = backupHealthProvider,
        customSmsParserRuleRepository = customSmsParserRuleRepository,
        passbookRepository = passbookRepository,
        passbookLedgerEngine = passbookLedgerEngine,
        promoOptOutStore = promoOptOutStore,
        vaultMembershipResolver = vaultMembershipResolver,
        vaultTrashDao = vaultTrashDao,
        settingsAndRulesTransferGateway = settingsAndRulesTransferGateway,
        savedStateHandle = savedStateHandle,
        ioDispatcher = Dispatchers.IO,
        defaultDispatcher = Dispatchers.Default,
    )

    constructor(
        context: Context,
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        themePreferenceStore: ThemePreferenceStore,
        swipeGesturePreferencesStore: SwipeGesturePreferencesStore,
    ) : this(
        context = context,
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = themePreferenceStore,
        swipeGesturePreferencesStore = swipeGesturePreferencesStore,
        contactsResolver = null,
        ioDispatcher = Dispatchers.Unconfined,
    )

    constructor(
        context: Context,
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        themePreferenceStore: ThemePreferenceStore,
    ) : this(
        context = context,
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = themePreferenceStore,
        contactsResolver = null,
        ioDispatcher = Dispatchers.Unconfined,
    )

    constructor(
        context: Context,
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        swipeGesturePreferencesStore: SwipeGesturePreferencesStore,
    ) : this(
        context = context,
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        swipeGesturePreferencesStore = swipeGesturePreferencesStore,
        contactsResolver = null,
        ioDispatcher = Dispatchers.Unconfined,
    )

    constructor(
        context: Context,
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        distributionFlavor: DistributionFlavor = defaultDistributionFlavor(),
    ) : this(
        context = context,
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        distributionFlavor = distributionFlavor,
        contactsResolver = null,
        ioDispatcher = Dispatchers.Unconfined,
    )

    internal constructor(
        context: Context,
        installSourceDetector: InstallSourceDetector,
        smsRoleController: SmsRoleController,
        backgroundInboxSorter: BackgroundInboxSorter,
        defaultInboxTabPreferencesStore: DefaultInboxTabPreferencesStore? = null,
        retentionPreferencesStore: RetentionPreferencesStore? = null,
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
        customFolderDao: CustomFolderDao? = null,
        scopedInboxRepository: ScopedInboxRepository? = null,
        retentionCleanupTrigger: RetentionCleanupTrigger? = null,
        contactsResolver: ContactsResolver? = null,
        telephonySyncReconciler: TelephonySyncReconciler? = null,
        refreshContactDisplayTitlesAction: (suspend (Boolean) -> Int)? = null,
        distributionFlavor: DistributionFlavor = defaultDistributionFlavor(),
        smsDeliveryReportPreferencesStore: SmsDeliveryReportPreferencesStore? = null,
        diagnosticLogger: DiagnosticLogger? = null,
        wholeAppFlagSecurePreferencesStore: WholeAppFlagSecurePreferencesStore? = null,
        localRootTamperChecker: LocalRootTamperChecker? = null,
        dataMaintenanceGateway: SettingsDataMaintenanceGateway? = null,
        databaseEncryptionGateway: SettingsDatabaseEncryptionGateway? = null,
        otpClipboardAutoClearPreferencesStore: OtpClipboardAutoClearPreferencesStore? = null,
        smsSignaturePreferencesStore: SmsSignaturePreferencesStore? = null,
        activeSimProvider: ActiveSimProvider? = null,
        mmsAutoDownloadPreferencesStore: MmsAutoDownloadPreferencesStore? = null,
        keywordSortingRulesStore: KeywordSortingRulesStore? = null,
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        settingsExperiencePreferencesStore: SettingsExperiencePreferencesStore? = null,
        batteryOptimizationChecker: BatteryOptimizationChecker? = null,
        customQuickRepliesStore: CustomQuickRepliesStore? = null,
        inboxPreferencesStore: InboxPreferencesStore? = null,
        awayModePreferencesStore: AwayModePreferencesStore? = null,
        awayModeStatusNotifier: AwayModeStatusNotifier? = null,
        awayModeExpirationScheduler: AwayModeExpirationScheduler? = null,
        awayModeClockMillis: () -> Long = System::currentTimeMillis,
        quietHoursPreferencesStore: QuietHoursPreferencesStore? = null,
        exactAlarmCapability: ExactAlarmCapability? = null,
        backupHealthProvider: BackupHealthProvider? = null,
        notificationChannelReader: (Context) -> List<NotificationChannelStatus> =
            NotificationChannelStatusReader::readChannels,
        simNotificationChannelReader: (Context, List<ActiveSimSlot>) -> List<NotificationChannelStatus> =
            NotificationChannelStatusReader::readSimSlotChannels,
        customSmsParserRuleRepository: CustomSmsParserRuleRepository? = null,
        passbookRepository: OfflinePassbookRepository? = null,
        passbookLedgerEngine: PassbookLedgerEngine? = null,
        promoOptOutStore: PromoOptOutStore? = null,
        vaultMembershipResolver: VaultMembershipResolver? = null,
        vaultTrashDao: VaultTrashDao? = null,
        settingsAndRulesTransferGateway: SettingsAndRulesTransferGateway? = null,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        ioDispatcher: CoroutineDispatcher = Dispatchers.Unconfined,
        defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    ) : this(
        context = context,
        installSourceDetector = installSourceDetector,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        themePreferenceStore = InMemoryThemePreferenceStore(),
        swipeGesturePreferencesStore = null,
        defaultInboxTabPreferencesStore = defaultInboxTabPreferencesStore,
        retentionPreferencesStore = retentionPreferencesStore,
        scopedMoveRuleDao = scopedMoveRuleDao,
        customFolderDao = customFolderDao,
        scopedInboxRepository = scopedInboxRepository,
        retentionCleanupTrigger = retentionCleanupTrigger,
        distributionFlavor = distributionFlavor,
        contactsResolver = contactsResolver,
        refreshContactDisplayTitlesAction =
            refreshContactDisplayTitlesAction
                ?: telephonySyncReconciler?.let { reconciler ->
                    { force -> reconciler.refreshContactDisplayTitlesIfNeeded(force = force) }
                },
        smsDeliveryReportPreferencesStore = smsDeliveryReportPreferencesStore,
        diagnosticLogger = diagnosticLogger,
        wholeAppFlagSecurePreferencesStore = wholeAppFlagSecurePreferencesStore,
        localRootTamperChecker = localRootTamperChecker,
        dataMaintenanceGateway = dataMaintenanceGateway,
        databaseEncryptionGateway = databaseEncryptionGateway,
        otpClipboardAutoClearPreferencesStore = otpClipboardAutoClearPreferencesStore,
        smsSignaturePreferencesStore = smsSignaturePreferencesStore,
        activeSimProvider = activeSimProvider,
        mmsAutoDownloadPreferencesStore = mmsAutoDownloadPreferencesStore,
        keywordSortingRulesStore = keywordSortingRulesStore,
        vaultAuthSessionManager = vaultAuthSessionManager,
        financeAuthSessionManager = financeAuthSessionManager,
        settingsExperiencePreferencesStore = settingsExperiencePreferencesStore,
        batteryOptimizationChecker = batteryOptimizationChecker,
        customQuickRepliesStore = customQuickRepliesStore,
        inboxPreferencesStore = inboxPreferencesStore,
        awayModePreferencesStore = awayModePreferencesStore,
        awayModeStatusNotifier = awayModeStatusNotifier,
        awayModeExpirationScheduler = awayModeExpirationScheduler,
        awayModeClockMillis = awayModeClockMillis,
        quietHoursPreferencesStore = quietHoursPreferencesStore,
        exactAlarmCapability = exactAlarmCapability,
        backupHealthProvider = backupHealthProvider,
        notificationChannelReader = notificationChannelReader,
        simNotificationChannelReader = simNotificationChannelReader,
        customSmsParserRuleRepository = customSmsParserRuleRepository,
        passbookRepository = passbookRepository,
        passbookLedgerEngine = passbookLedgerEngine,
        promoOptOutStore = promoOptOutStore,
        vaultMembershipResolver = vaultMembershipResolver,
        vaultTrashDao = vaultTrashDao,
        settingsAndRulesTransferGateway = settingsAndRulesTransferGateway,
        savedStateHandle = savedStateHandle,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
    )

    private val smartSortingStateController = SmartSortingEditorStateController(savedStateHandle)
    private val initialSkin = installSourceDetector.detectOemSkin()
    private val initialTheme = themePreferenceStore.currentThemeStateSync()
    private val keywordRematerializationLock = Any()
    private val pendingKeywordWinningRuleIds = LinkedHashSet<String>()
    private val pendingKeywordSpecsByRuleId = LinkedHashMap<String, KeywordRematerializationSpec>()
    private var keywordRematerializationGeneration = 0L
    private var keywordRematerializationJob: Job? = null
    private var preferenceSimChannelHydrationJob: Job? = null
    private var parserTesterLoadJob: Job? = null
    private var parserTesterDiagnosisJob: Job? = null
    private val parserTesterDiagnosisRequestId = AtomicLong(0L)

    private val _uiState =
        MutableStateFlow(
            SettingsUiState(
                appName = AppBrandConfig.DEFAULT_APP_NAME,
                packageName = smsRoleController.packageName,
                isSmsRoleHeld = false,
                isNotificationsGranted = false,
                isContactsGranted = true,
                installSource = defaultInstallSource(),
                selectedOemSkin = initialSkin,
                isOemGuideExpanded = initialSkin != OemSkin.PIXEL,
                sortingState = backgroundInboxSorter.sortingState.value,
                themePreference = initialTheme.themePreference,
                dynamicColor = initialTheme.dynamicColor,
                distributionFlavor = distributionFlavor,
                notificationChannels = NotificationChannelStatusReader.defaultChannels(context),
                customFolderEditor = smartSortingStateController.state.customFolderEditor,
                smartSortingEditorState = smartSortingStateController.state,
                hasConfiguredPinForErasure =
                    vaultAuthSessionManager?.isPinConfigured?.value == true ||
                        financeAuthSessionManager?.isPinConfigured?.value == true,
                eraseAllPinThrottledUntilMillis = currentEraseAllPinThrottledUntilMillis(),
                batteryOptimizationStatus = BatteryOptimizationStatus.UNKNOWN,
                isFinanceLockedForParserTester = isFinanceLockedForParserTester(),
            ),
        )
    val uiState: StateFlow<SettingsUiState> = _uiState.asStateFlow()

    private val nextSnackbarEventId = AtomicLong(1L)

    @Volatile
    private var pendingAwayModeContactUriAfterPermission: Uri? = null

    @Volatile
    private var lastFailedQuickReplyMutation: (() -> Unit)? = null

    private val _effects = Channel<SettingsEffect>(Channel.BUFFERED)
    val effects = _effects.receiveAsFlow()

    private fun newSnackbarEvent(
        message: String,
        actionLabel: String? = null,
        onAction: (() -> Unit)? = null,
    ): SettingsSnackbarEvent =
        SettingsSnackbarEvent(
            id = nextSnackbarEventId.getAndIncrement(),
            message = message,
            actionLabel = actionLabel,
            onAction = onAction,
        )

    fun onSnackbarEventConsumed(eventId: Long) {
        _uiState.update { current ->
            if (current.snackbarEvent?.id == eventId) {
                current.copy(snackbarEvent = null)
            } else {
                current
            }
        }
    }

    init {
        hydrateInitialSystemState()
        viewModelScope.launch {
            backgroundInboxSorter.sortingState.collect { sortState ->
                _uiState.update { it.copy(sortingState = sortState) }
            }
        }
        if (swipeGesturePreferencesStore != null) {
            viewModelScope.launch {
                swipeGesturePreferencesStore.observePreferences().collect { prefs ->
                    _uiState.update { current ->
                        current.copy(
                            leftSwipeAction = prefs.leftSwipeAction,
                            rightSwipeAction = prefs.rightSwipeAction,
                            leftSwipeOption =
                                if (current.leftSwipeOption.coreAction != null) {
                                    SwipeActionUiOption.fromCoreAction(prefs.leftSwipeAction)
                                } else {
                                    current.leftSwipeOption
                                },
                            rightSwipeOption =
                                if (current.rightSwipeOption.coreAction != null) {
                                    SwipeActionUiOption.fromCoreAction(prefs.rightSwipeAction)
                                } else {
                                    current.rightSwipeOption
                                },
                        )
                    }
                }
            }
        }
        viewModelScope.launch {
            themePreferenceStore.themeState.collect { themeState ->
                _uiState.update {
                    it.copy(
                        themePreference = themeState.themePreference,
                        dynamicColor = themeState.dynamicColor,
                    )
                }
            }
        }
        if (defaultInboxTabPreferencesStore != null) {
            viewModelScope.launch {
                defaultInboxTabPreferencesStore.observeDefaultTab().collect { tab ->
                    _uiState.update { it.copy(defaultInboxTab = tab) }
                }
            }
        }
        if (retentionPreferencesStore != null) {
            viewModelScope.launch {
                retentionPreferencesStore.observePreferences().collect { prefs ->
                    _uiState.update { it.copy(retentionPreferences = prefs) }
                }
            }
        }
        if (smsDeliveryReportPreferencesStore != null) {
            viewModelScope.launch {
                smsDeliveryReportPreferencesStore.observeEnabled().collect { enabled ->
                    _uiState.update { it.copy(smsDeliveryReportsEnabled = enabled) }
                }
            }
        }
        if (awayModePreferencesStore != null) {
            viewModelScope.launch {
                awayModePreferencesStore
                    .observeSettings()
                    .combineWithVaultVisibility { awaySettings, visibility ->
                        awaySettings to visibility
                    }.collect { (awaySettings, visibility) ->
                        val nowMillis = awayModeClockMillis()
                        val reconciled = reconcileObservedAwayModeSettings(awaySettings, nowMillis)
                        val filtered = filterAwayModeExclusions(reconciled, visibility)
                        _uiState.update { it.copy(awayModeSettings = filtered) }
                        syncAwayModeStatusAndExpiration(filtered, nowMillis)
                    }
            }
            viewModelScope.launch {
                awayModePreferencesStore
                    .observeReplyLog()
                    .combineWithVaultVisibility(::filterAwayModeReplyLog)
                    .collect { filteredReplyLog ->
                        _uiState.update { it.copy(awayModeReplyLog = filteredReplyLog) }
                    }
            }
        }
        if (quietHoursPreferencesStore != null) {
            viewModelScope.launch {
                quietHoursPreferencesStore.observeConfig().collect { quietHours ->
                    _uiState.update { it.copy(quietHoursConfig = quietHours) }
                }
            }
        }
        if (promoOptOutStore != null) {
            viewModelScope.launch {
                promoOptOutStore
                    .observeAllOptOuts()
                    .combineWithVaultVisibility { recordsBySender, visibility ->
                        filterPromoOptOutRecords(recordsBySender.values, visibility)
                    }.collect { sorted ->
                        _uiState.update { it.copy(promoOptOutRecords = sorted) }
                    }
            }
        }
        if (wholeAppFlagSecurePreferencesStore != null) {
            viewModelScope.launch {
                wholeAppFlagSecurePreferencesStore.observeWholeAppFlagSecureEnabled().collect { enabled ->
                    _uiState.update { it.copy(wholeAppFlagSecureEnabled = enabled) }
                }
            }
            viewModelScope.launch {
                wholeAppFlagSecurePreferencesStore.observeIncognitoKeyboardEnabled().collect { enabled ->
                    _uiState.update { it.copy(incognitoKeyboardEnabled = enabled) }
                }
            }
            viewModelScope.launch {
                wholeAppFlagSecurePreferencesStore.observeRootWarningDismissed().collect { dismissed ->
                    _uiState.update { it.copy(isRootWarningDismissed = dismissed) }
                }
            }
        }
        if (localRootTamperChecker != null) {
            viewModelScope.launch {
                val status = runCatching { localRootTamperChecker.evaluateAsync() }.getOrDefault(RootTamperStatus())
                _uiState.update { it.copy(rootTamperStatus = status) }
            }
        }
        if (vaultAuthSessionManager != null) {
            viewModelScope.launch {
                vaultAuthSessionManager.isPinConfigured.collect { configured ->
                    _uiState.update {
                        it.copy(
                            hasConfiguredPinForErasure =
                                configured || financeAuthSessionManager?.isPinConfigured?.value == true,
                            eraseAllPinThrottledUntilMillis = currentEraseAllPinThrottledUntilMillis(),
                        )
                    }
                }
            }
            viewModelScope.launch {
                vaultAuthSessionManager.throttledUntilMillis.collect {
                    _uiState.update {
                        it.copy(
                            eraseAllPinThrottledUntilMillis = currentEraseAllPinThrottledUntilMillis(),
                        )
                    }
                }
            }
        }
        if (financeAuthSessionManager != null) {
            viewModelScope.launch {
                financeAuthSessionManager.isPinConfigured.collect { configured ->
                    _uiState.update {
                        it.copy(
                            hasConfiguredPinForErasure =
                                configured || vaultAuthSessionManager?.isPinConfigured?.value == true,
                            eraseAllPinThrottledUntilMillis = currentEraseAllPinThrottledUntilMillis(),
                        )
                    }
                }
            }
            viewModelScope.launch {
                financeAuthSessionManager.throttledUntilMillis.collect {
                    _uiState.update {
                        it.copy(
                            eraseAllPinThrottledUntilMillis = currentEraseAllPinThrottledUntilMillis(),
                        )
                    }
                }
            }
            viewModelScope.launch {
                combine(
                    financeAuthSessionManager.isAuthStateHydrated,
                    financeAuthSessionManager.isFinanceLockEnabled,
                    financeAuthSessionManager.isFinanceUnlocked,
                    financeAuthSessionManager.hasPinStorageReadError,
                ) { hydrated, lockEnabled, unlocked, hasReadError ->
                    val effectiveLockEnabled = lockEnabled || hasReadError
                    !hydrated || (effectiveLockEnabled && !unlocked)
                }.distinctUntilChanged().collect { locked ->
                    if (locked) {
                        parserTesterLoadJob?.cancel()
                        parserTesterLoadJob = null
                        parserTesterDiagnosisJob?.cancel()
                        parserTesterDiagnosisJob = null
                        parserTesterDiagnosisRequestId.incrementAndGet()
                        _uiState.update {
                            it.copy(
                                isFinanceLockedForParserTester = true,
                                recentLocalSmsForParserTester = emptyList(),
                                smsParserTester = SmsParserTesterUiState(isOpen = it.smsParserTester.isOpen),
                            )
                        }
                    } else {
                        _uiState.update {
                            it.copy(isFinanceLockedForParserTester = false)
                        }
                        if (_uiState.value.smsParserTester.isOpen) {
                            onLoadSmsParserTesterData()
                        }
                    }
                }
            }
        }
        if (dataMaintenanceGateway != null) {
            onRefreshStorageUsage()
        }
        if (databaseEncryptionGateway != null) {
            onRefreshDatabaseEncryptionStatus()
        }
        if (otpClipboardAutoClearPreferencesStore != null) {
            viewModelScope.launch {
                otpClipboardAutoClearPreferencesStore.observeDelaySeconds().collect { seconds ->
                    _uiState.update { it.copy(otpClipboardAutoClearSeconds = seconds) }
                }
            }
        }
        if (smsSignaturePreferencesStore != null || activeSimProvider != null) {
            refreshSmsSignatureSettings()
        }
        if (scopedMoveRuleDao != null) {
            viewModelScope.launch {
                scopedMoveRuleDao
                    .observeAllRules()
                    .combineWithVaultVisibility(::filterSavedMoveRules)
                    .distinctUntilChanged()
                    .collect { summaries ->
                        val reconciled = smartSortingStateController.reconcileMoveRules(summaries)
                        _uiState.update {
                            it.copy(
                                savedMoveRules = summaries,
                                smartSortingEditorState = reconciled,
                                customFolderEditor = reconciled.customFolderEditor,
                            )
                        }
                    }
            }
        } else {
            val reconciled = smartSortingStateController.reconcileMoveRules(emptyList())
            _uiState.update {
                it.copy(
                    smartSortingEditorState = reconciled,
                    customFolderEditor = reconciled.customFolderEditor,
                )
            }
        }
        if (customFolderDao != null) {
            viewModelScope.launch {
                customFolderDao
                    .observeAllFolders()
                    .map { folders ->
                        folders.map { folder ->
                            CustomFolderSummary(
                                folderId = folder.folderId,
                                displayName = folder.displayName,
                                iconKey = folder.iconKey,
                                accentColorKey = folder.accentColorKey,
                                sortOrder = folder.sortOrder,
                            )
                        }
                    }.distinctUntilChanged()
                    .collect { summaries ->
                        val reconciled = smartSortingStateController.reconcileCustomFolders(summaries)
                        _uiState.update {
                            it.copy(
                                customFolders = summaries,
                                smartSortingEditorState = reconciled,
                                customFolderEditor = reconciled.customFolderEditor,
                            )
                        }
                    }
            }
        } else {
            val reconciled = smartSortingStateController.reconcileCustomFolders(emptyList())
            _uiState.update {
                it.copy(
                    smartSortingEditorState = reconciled,
                    customFolderEditor = reconciled.customFolderEditor,
                )
            }
        }
        if (mmsAutoDownloadPreferencesStore != null) {
            viewModelScope.launch {
                mmsAutoDownloadPreferencesStore.observePreferences().collect { prefs ->
                    _uiState.update {
                        it.copy(
                            autoDownloadMmsEnabled = prefs.autoDownloadMms,
                            autoDownloadMmsWhenRoamingEnabled = prefs.autoDownloadMmsWhenRoaming,
                            groupMmsDefaultEnabled = prefs.groupMmsDefaultEnabled,
                        )
                    }
                }
            }
        }
        if (keywordSortingRulesStore != null) {
            viewModelScope.launch {
                keywordSortingRulesStore.observeRules().collect { rules ->
                    val reconciled = smartSortingStateController.reconcileKeywordRules(rules)
                    _uiState.update {
                        it.copy(
                            savedKeywordRules = rules,
                            smartSortingEditorState = reconciled,
                            customFolderEditor = reconciled.customFolderEditor,
                        )
                    }
                }
            }
        } else {
            val reconciled = smartSortingStateController.reconcileKeywordRules(emptyList())
            _uiState.update {
                it.copy(
                    smartSortingEditorState = reconciled,
                    customFolderEditor = reconciled.customFolderEditor,
                )
            }
        }
        if (settingsExperiencePreferencesStore != null) {
            viewModelScope.launch {
                settingsExperiencePreferencesStore.observePreferences().collect { prefs ->
                    preferenceSimChannelHydrationJob?.cancel()
                    preferenceSimChannelHydrationJob = null
                    _uiState.update { current ->
                        val nextSimChannels =
                            if (!prefs.perSimNotificationChannelsEnabled) {
                                emptyList()
                            } else {
                                current.simNotificationChannels
                            }
                        current.copy(
                            notificationPreviewPrivacyMode = prefs.notificationPreviewPrivacyMode,
                            hideNotificationPreviews = prefs.hideNotificationPreviews,
                            repeatUnreadIntervalMinutes = prefs.repeatUnreadIntervalMinutes,
                            repeatUnreadMaxCount = prefs.repeatUnreadMaxCount,
                            notificationActionSlots = prefs.notificationActionSlots,
                            perSimNotificationChannelsEnabled = prefs.perSimNotificationChannelsEnabled,
                            simNotificationChannels = nextSimChannels,
                            askSimEveryTimeEnabled = prefs.askSimEveryTimeEnabled,
                            chatFontSize = prefs.chatFontSize,
                            simpleCharactersEnabled = prefs.simpleCharactersEnabled,
                            enterKeySendsMessage = prefs.enterKeySendsMessage,
                            longSmsToMmsMode = prefs.longSmsToMmsMode,
                            longSmsToMmsCustomThreshold = prefs.longSmsToMmsCustomThreshold,
                            smsSendDelay = prefs.smsSendDelay,
                            leftSwipeOption =
                                prefs.leftSwipeOverride
                                    ?: SwipeActionUiOption.fromCoreAction(current.leftSwipeAction),
                            rightSwipeOption =
                                prefs.rightSwipeOverride
                                    ?: SwipeActionUiOption.fromCoreAction(current.rightSwipeAction),
                            doubleTapMessageAction = prefs.doubleTapMessageAction,
                        )
                    }
                    val stateAfterPreferenceUpdate = _uiState.value
                    val simsToHydrate = stateAfterPreferenceUpdate.activeSims
                    if (
                        prefs.perSimNotificationChannelsEnabled &&
                        stateAfterPreferenceUpdate.simNotificationChannels.isEmpty() &&
                        simsToHydrate.isNotEmpty()
                    ) {
                        launchPreferenceSimChannelHydration(simsToHydrate)
                    }
                }
            }
        }
        if (customQuickRepliesStore != null) {
            viewModelScope.launch {
                customQuickRepliesStore
                    .observeTemplates()
                    .flowOn(ioDispatcher)
                    .collect { templates ->
                        _uiState.update { it.copy(quickReplyTemplates = templates) }
                    }
            }
        }
        if (inboxPreferencesStore != null) {
            viewModelScope.launch {
                inboxPreferencesStore.observePreferences().collect { prefs ->
                    _uiState.update {
                        it.copy(
                            showIphoneReactionsAsEmoji = prefs.showIphoneReactionsAsEmoji,
                            unansweredNudgesEnabled = prefs.unansweredNudgesEnabled,
                            inboxPreviewLineDensity = prefs.inboxPreviewLineDensity,
                            inboxSortMode = prefs.inboxSortMode,
                            keepArchivedChatsArchived = prefs.keepArchivedChatsArchived,
                        )
                    }
                }
            }
        }
    }

    private fun hydrateInitialSystemState() {
        viewModelScope.launch(ioDispatcher) {
            val source = installSourceDetector.classifyInstallSource()
            val roleHeld = smsRoleController.isSmsRoleHeld()
            val notifGranted = smsRoleController.isNotificationsPermissionGranted()
            val contactsGranted = contactsResolver?.hasReadContactsPermission() ?: true
            val batteryStatus = batteryOptimizationChecker?.checkStatus() ?: BatteryOptimizationStatus.UNKNOWN
            val exactAlarmsAllowed = readCanScheduleExactAlarms(source.sdkInt)
            val backupHealth = readBackupHealthSnapshot()
            val refreshedNotificationChannels = readNotificationChannels()
            backgroundInboxSorter.syncAuthorizationState()
            _uiState.update { current ->
                current.copy(
                    installSource = source,
                    isSmsRoleHeld = roleHeld,
                    isNotificationsGranted = notifGranted,
                    isContactsGranted = contactsGranted,
                    notificationChannels = refreshedNotificationChannels,
                    batteryOptimizationStatus = batteryStatus,
                    canScheduleExactAlarms = exactAlarmsAllowed,
                    backupHealth = backupHealth,
                )
            }
        }
    }

    fun onSelectThemePreference(preference: ThemePreference) {
        _uiState.update { it.copy(themePreference = preference) }
        viewModelScope.launch {
            themePreferenceStore.setThemePreference(preference)
        }
    }

    fun onToggleDynamicColor(enabled: Boolean) {
        _uiState.update { it.copy(dynamicColor = enabled) }
        viewModelScope.launch {
            themePreferenceStore.setDynamicColor(enabled)
        }
    }

    /**
     * Triggered from Settings or the lost-role recovery flow: requests `RoleManager.ROLE_SMS`
     * first (`Requirement 3` & `Requirement 7`) before showing App Info unlock steps if guarded.
     */
    fun onRestoreDefaultSmsClicked() {
        viewModelScope.launch(ioDispatcher) {
            if (smsRoleController.isSmsRoleHeld()) {
                refreshForegroundState()
                return@launch
            }
            val message = context.getString(R.string.settings_status_requesting_default_sms)
            _uiState.update {
                it.copy(
                    hasTriggeredRecoveryRolePrompt = true,
                    restrictedUnlockStatusMessage = if (it.showRestrictedUnlockGuide) message else null,
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
            _effects.trySend(SettingsEffect.LaunchSmsRoleRequest)
        }
    }

    fun onSmsRoleRequestResult() {
        viewModelScope.launch(ioDispatcher) {
            val roleHeld = smsRoleController.isSmsRoleHeld()
            backgroundInboxSorter.syncAuthorizationState()
            if (roleHeld) {
                _uiState.update {
                    it.copy(
                        isSmsRoleHeld = true,
                        showRestrictedUnlockGuide = false,
                        awaitingReturnFromAppInfo = false,
                        restrictedUnlockStatusMessage = null,
                        snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_default_sms_restored)),
                    )
                }
                return@launch
            }

            val refreshedSource = installSourceDetector.classifyInstallSource()
            val message =
                if (refreshedSource.isRestrictedSettingsGuarded) {
                    context.getString(R.string.settings_status_restricted_settings_blocked)
                } else {
                    context.getString(R.string.settings_status_default_sms_not_granted)
                }
            _uiState.update {
                it.copy(
                    installSource = refreshedSource,
                    isSmsRoleHeld = false,
                    showRestrictedUnlockGuide = refreshedSource.isRestrictedSettingsGuarded,
                    unlockPhase = UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS,
                    awaitingReturnFromAppInfo = false,
                    restrictedUnlockStatusMessage = if (refreshedSource.isRestrictedSettingsGuarded) message else null,
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
        }
    }

    fun onOpenAppInfoClicked() {
        if (!_uiState.value.hasTriggeredRecoveryRolePrompt) {
            onRestoreDefaultSmsClicked()
            return
        }
        _effects.trySend(SettingsEffect.OpenAppInfoSettings)
    }

    fun onAppInfoSettingsLaunchResult(result: ActivityLaunchResult) {
        if (result.isSuccess) {
            val message = context.getString(R.string.settings_status_opening_app_info_restricted)
            _uiState.update {
                it.copy(
                    awaitingReturnFromAppInfo = true,
                    restrictedUnlockStatusMessage = if (it.showRestrictedUnlockGuide) message else null,
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
        } else {
            _uiState.update {
                it.copy(
                    awaitingReturnFromAppInfo = false,
                    snackbarEvent =
                        newSnackbarEvent(context.getString(R.string.settings_status_app_info_unavailable)),
                )
            }
        }
    }

    fun onNotificationSettingsLaunchResult(result: ActivityLaunchResult) {
        if (!result.isSuccess) {
            _uiState.update {
                it.copy(
                    snackbarEvent =
                        newSnackbarEvent(
                            context.getString(R.string.settings_status_notification_settings_unavailable),
                        ),
                )
            }
        }
    }

    fun onForegroundResume() {
        viewModelScope.launch(ioDispatcher) {
            refreshForegroundState()
        }
    }

    private fun refreshForegroundState(completionSnackbarMessage: String? = null) {
        val refreshed = readForegroundRefreshSnapshot()
        backgroundInboxSorter.syncAuthorizationState()

        if (refreshed.contactsNewlyGranted) {
            refreshContactTitlesAfterGrant()
        }

        val previousSnapshot = _uiState.value
        val snackbarOverride = resolveRefreshSnackbarOverride(refreshed, completionSnackbarMessage)

        _uiState.update { current ->
            applyForegroundRefreshSnapshot(
                current = current,
                refreshed = refreshed,
                snackbarOverride = snackbarOverride,
            )
        }

        if (refreshed.contactsGranted) {
            val pendingUri = pendingAwayModeContactUriAfterPermission
            pendingAwayModeContactUriAfterPermission = null
            if (pendingUri != null) {
                onPickedAwayModeExclusionContactUri(pendingUri)
            }
        }

        if (!refreshed.roleHeld) {
            handleReturnFromAppInfoIfNeeded(previousSnapshot)
        }
    }

    private fun resolveRefreshSnackbarOverride(
        refreshed: ForegroundRefreshSnapshot,
        completionSnackbarMessage: String?,
    ): SettingsSnackbarEvent? =
        when {
            completionSnackbarMessage != null -> newSnackbarEvent(completionSnackbarMessage)
            refreshed.roleHeld && refreshed.contactsNewlyGranted ->
                newSnackbarEvent(context.getString(R.string.settings_status_contacts_granted))
            else -> null
        }

    private fun applyForegroundRefreshSnapshot(
        current: SettingsUiState,
        refreshed: ForegroundRefreshSnapshot,
        snackbarOverride: SettingsSnackbarEvent?,
    ): SettingsUiState {
        val nextSimChannels =
            when {
                !current.perSimNotificationChannelsEnabled -> emptyList()
                refreshed.simNotificationChannels != null -> refreshed.simNotificationChannels
                else -> current.simNotificationChannels
            }
        return current.copy(
            isSmsRoleHeld = refreshed.roleHeld,
            isNotificationsGranted = refreshed.notifGranted,
            isContactsGranted = refreshed.contactsGranted,
            hasRequestedContactsPermission =
                if (refreshed.contactsGranted) false else current.hasRequestedContactsPermission,
            isContactsPermissionPermanentlyDenied =
                if (refreshed.contactsGranted) false else current.isContactsPermissionPermanentlyDenied,
            showRestrictedUnlockGuide =
                if (refreshed.roleHeld) false else current.showRestrictedUnlockGuide,
            awaitingReturnFromAppInfo =
                if (refreshed.roleHeld) false else current.awaitingReturnFromAppInfo,
            restrictedUnlockStatusMessage =
                if (refreshed.roleHeld) null else current.restrictedUnlockStatusMessage,
            notificationChannels = refreshed.notificationChannels,
            activeSims = refreshed.activeSims ?: current.activeSims,
            simNotificationChannels = nextSimChannels,
            batteryOptimizationStatus = refreshed.batteryStatus,
            canScheduleExactAlarms = refreshed.exactAlarmsAllowed,
            backupHealth = refreshed.backupHealth,
            snackbarEvent = snackbarOverride ?: current.snackbarEvent,
        )
    }

    private fun readForegroundRefreshSnapshot(): ForegroundRefreshSnapshot {
        val current = _uiState.value
        val roleHeld = smsRoleController.isSmsRoleHeld()
        val notifGranted = smsRoleController.isNotificationsPermissionGranted()
        val contactsGranted = contactsResolver?.hasReadContactsPermission() ?: current.isContactsGranted
        val refreshedBatteryStatus =
            batteryOptimizationChecker?.checkStatus() ?: current.batteryOptimizationStatus
        val refreshedExactAlarms = readCanScheduleExactAlarms(current.installSource.sdkInt)
        val refreshedBackupHealth = readBackupHealthSnapshot()
        val refreshedNotificationChannels = readNotificationChannels()
        val refreshedSims = if (current.perSimNotificationChannelsEnabled) loadCurrentActiveSims() else null
        val refreshedSimChannels = refreshedSims?.let(::ensureAndReadSimSlotChannels)
        return ForegroundRefreshSnapshot(
            roleHeld = roleHeld,
            notifGranted = notifGranted,
            contactsGranted = contactsGranted,
            contactsNewlyGranted = !current.isContactsGranted && contactsGranted,
            batteryStatus = refreshedBatteryStatus,
            exactAlarmsAllowed = refreshedExactAlarms,
            backupHealth = refreshedBackupHealth,
            notificationChannels = refreshedNotificationChannels,
            activeSims = refreshedSims,
            simNotificationChannels = refreshedSimChannels,
        )
    }

    private fun readNotificationChannels(): List<NotificationChannelStatus> =
        runCatching {
            notificationChannelReader(context)
        }.onFailure { throwable ->
            if (throwable is kotlinx.coroutines.CancellationException) throw throwable
        }.getOrDefault(_uiState.value.notificationChannels)

    private fun handleReturnFromAppInfoIfNeeded(snapshot: SettingsUiState) {
        if (!snapshot.showRestrictedUnlockGuide || !snapshot.awaitingReturnFromAppInfo) return
        val message = context.getString(R.string.settings_status_returned_from_app_info)
        _uiState.update {
            it.copy(
                awaitingReturnFromAppInfo = false,
                unlockPhase = UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE,
                restrictedUnlockStatusMessage = message,
                snackbarEvent = newSnackbarEvent(message),
            )
        }
        _effects.trySend(SettingsEffect.LaunchSmsRoleRequest)
    }

    fun onAppVersionResolved(versionLabel: String) {
        val trimmed = versionLabel.trim()
        if (trimmed.isEmpty() || trimmed == _uiState.value.appVersionLabel) return
        _uiState.update { it.copy(appVersionLabel = trimmed) }
    }

    fun onRequestContactsPermissionClicked() {
        viewModelScope.launch(ioDispatcher) {
            if (contactsResolver?.hasReadContactsPermission() == true) {
                applyContactsPermissionResult(granted = true)
                return@launch
            }
            if (_uiState.value.isContactsPermissionPermanentlyDenied) {
                _effects.trySend(SettingsEffect.OpenContactsAppInfoSettings)
                return@launch
            }
            _uiState.update {
                it.copy(
                    hasRequestedContactsPermission = true,
                    snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_requesting_contacts)),
                )
            }
            _effects.trySend(SettingsEffect.RequestContactsPermission)
        }
    }

    fun onContactsPermissionResult(
        granted: Boolean,
        permanentlyDenied: Boolean = false,
    ) {
        viewModelScope.launch(ioDispatcher) {
            applyContactsPermissionResult(
                granted = granted,
                permanentlyDenied = permanentlyDenied,
            )
        }
    }

    private fun applyContactsPermissionResult(
        granted: Boolean,
        permanentlyDenied: Boolean = false,
    ) {
        val effectiveGranted = granted || (contactsResolver?.hasReadContactsPermission() == true)
        val wasGranted = _uiState.value.isContactsGranted
        _uiState.update {
            it.copy(
                isContactsGranted = effectiveGranted,
                hasRequestedContactsPermission = !effectiveGranted,
                isContactsPermissionPermanentlyDenied = !effectiveGranted && permanentlyDenied,
                snackbarEvent =
                    if (effectiveGranted) {
                        newSnackbarEvent(context.getString(R.string.settings_status_contacts_granted))
                    } else {
                        newSnackbarEvent(
                            message = context.getString(R.string.settings_status_contacts_not_granted),
                            actionLabel = context.getString(R.string.settings_contacts_app_info_cta),
                            onAction = ::onOpenContactsAppInfoClicked,
                        )
                    },
            )
        }
        if (effectiveGranted && !wasGranted) {
            refreshContactTitlesAfterGrant()
        } else if (effectiveGranted) {
            contactsResolver?.clearCache()
        }
        if (effectiveGranted) {
            val pendingUri = pendingAwayModeContactUriAfterPermission
            pendingAwayModeContactUriAfterPermission = null
            if (pendingUri != null) {
                onPickedAwayModeExclusionContactUri(pendingUri)
            }
        }
    }

    /**
     * Dedicated App Info handler for Contacts recovery. Unlike [onOpenAppInfoClicked], this never
     * redirects to the default SMS role prompt.
     */
    fun onOpenContactsAppInfoClicked() {
        _effects.trySend(SettingsEffect.OpenContactsAppInfoSettings)
    }

    fun onContactsAppInfoSettingsLaunchResult(result: ActivityLaunchResult) {
        val messageRes =
            if (result.isSuccess) {
                R.string.settings_status_opening_app_info_contacts
            } else {
                R.string.settings_status_app_info_unavailable
            }
        _uiState.update {
            it.copy(snackbarEvent = newSnackbarEvent(context.getString(messageRes)))
        }
    }

    fun buildDiagnosticsReport(): String =
        formatSettingsDiagnosticsReport(
            state = _uiState.value,
            diagnosticLogger = diagnosticLogger,
        )

    fun onCopyDiagnosticsClicked() {
        val report = buildDiagnosticsReport()
        _effects.trySend(SettingsEffect.CopyDiagnosticsReport(report))
    }

    fun onDiagnosticsCopied(result: ClipboardCopyResult) {
        val messageRes =
            if (result.isSuccess) {
                R.string.settings_status_diagnostics_copied
            } else {
                R.string.settings_status_diagnostics_copy_failed
            }
        _uiState.update {
            it.copy(snackbarEvent = newSnackbarEvent(context.getString(messageRes)))
        }
    }

    fun onExportDiagnosticsFileClicked() {
        val report = buildDiagnosticsReport()
        _effects.trySend(
            SettingsEffect.ExportDiagnosticsReport(
                suggestedFileName = "mysmsapp-diagnostics-redacted.txt",
                report = report,
            ),
        )
    }

    fun onDiagnosticsFileExported(success: Boolean) {
        _uiState.update {
            it.copy(
                snackbarEvent =
                    newSnackbarEvent(
                        if (success) {
                            context.getString(R.string.settings_status_diagnostics_exported)
                        } else {
                            context.getString(R.string.settings_status_diagnostics_export_failed)
                        },
                    ),
            )
        }
    }

    fun onToggleWholeAppFlagSecure(enabled: Boolean) {
        _uiState.update {
            it.copy(
                wholeAppFlagSecureEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_screenshot_protection_enabled)
                        } else {
                            context.getString(R.string.settings_status_screenshot_protection_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            wholeAppFlagSecurePreferencesStore?.setWholeAppFlagSecureEnabled(enabled)
        }
    }

    fun onToggleIncognitoKeyboard(enabled: Boolean) {
        _uiState.update {
            it.copy(
                incognitoKeyboardEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_incognito_keyboard_enabled)
                        } else {
                            context.getString(R.string.settings_status_incognito_keyboard_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            wholeAppFlagSecurePreferencesStore?.setIncognitoKeyboardEnabled(enabled)
        }
    }

    fun onDismissRootWarning() {
        _uiState.update {
            it.copy(
                isRootWarningDismissed = true,
                snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_root_notice_dismissed)),
            )
        }
        viewModelScope.launch {
            wholeAppFlagSecurePreferencesStore?.setRootWarningDismissed(true)
        }
    }

    fun onRefreshStorageUsage() {
        val gateway = dataMaintenanceGateway ?: return
        viewModelScope.launch {
            val breakdown = runCatching { gateway.computeStorageBreakdown() }.getOrDefault(LocalStorageBreakdown())
            _uiState.update { it.copy(storageBreakdown = breakdown) }
        }
    }

    fun onRunDatabaseIntegrityCheck() {
        val gateway = dataMaintenanceGateway ?: return
        _uiState.update {
            it.copy(
                dbMaintenanceResult =
                    DbMaintenanceResult(
                        status = DbMaintenanceStatus.RUNNING,
                        message = context.getString(R.string.settings_db_integrity_running),
                    ),
            )
        }
        viewModelScope.launch {
            val result = gateway.runIntegrityCheck()
            _uiState.update {
                it.copy(
                    dbMaintenanceResult = result,
                    snackbarEvent = newSnackbarEvent(result.message),
                )
            }
        }
    }

    fun onRunDatabaseVacuum() {
        val gateway = dataMaintenanceGateway ?: return
        _uiState.update {
            it.copy(
                dbMaintenanceResult =
                    DbMaintenanceResult(
                        status = DbMaintenanceStatus.RUNNING,
                        message = context.getString(R.string.settings_db_compact_running),
                    ),
            )
        }
        viewModelScope.launch {
            val result = gateway.runVacuum()
            val updatedStorage = runCatching { gateway.computeStorageBreakdown() }.getOrNull()
            _uiState.update { current ->
                current.copy(
                    dbMaintenanceResult = result,
                    storageBreakdown = updatedStorage ?: current.storageBreakdown,
                    snackbarEvent = newSnackbarEvent(result.message),
                )
            }
        }
    }

    fun onClearCachesClicked() {
        val gateway = dataMaintenanceGateway ?: return
        viewModelScope.launch {
            val message = gateway.clearCaches()
            val updatedStorage = runCatching { gateway.computeStorageBreakdown() }.getOrNull()
            _uiState.update { current ->
                current.copy(
                    storageBreakdown = updatedStorage ?: current.storageBreakdown,
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
        }
    }

    fun onClearSelectiveDataConfirmed(targets: Set<SelectiveClearTarget>) {
        val gateway = dataMaintenanceGateway ?: return
        viewModelScope.launch {
            val message = gateway.clearSelectiveData(targets)
            val updatedStorage = runCatching { gateway.computeStorageBreakdown() }.getOrNull()
            _uiState.update { current ->
                current.copy(
                    storageBreakdown = updatedStorage ?: current.storageBreakdown,
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
        }
    }

    fun requiresAuthenticationForDataErasure(isBiometricAvailable: Boolean = false): Boolean {
        val vaultManager = vaultAuthSessionManager
        val financeManager = financeAuthSessionManager
        val vaultProtected =
            vaultManager != null &&
                (
                    vaultManager.isAppLockEnabled.value ||
                        vaultManager.isPinConfigured.value ||
                        vaultManager.hasPinStorageReadError.value
                )
        val financeProtected =
            financeManager != null &&
                (
                    financeManager.isFinanceLockEnabled.value ||
                        financeManager.isPinConfigured.value ||
                        financeManager.hasPinStorageReadError.value
                )
        return vaultProtected ||
            financeProtected ||
            ((vaultManager != null || financeManager != null) && isBiometricAvailable)
    }

    fun onRequestEraseAllAppManagedData(isBiometricAvailable: Boolean = false) {
        val vaultManager = vaultAuthSessionManager
        val financeManager = financeAuthSessionManager
        if (vaultManager == null && financeManager == null) {
            executeEraseAllAppManagedData()
            return
        }
        viewModelScope.launch {
            vaultManager?.awaitHydration()
            financeManager?.awaitHydration()
            val hasPinStorageReadError =
                vaultManager?.hasPinStorageReadError?.value == true ||
                    financeManager?.hasPinStorageReadError?.value == true
            if (hasPinStorageReadError && !isBiometricAvailable) {
                _uiState.update {
                    it.copy(
                        isEraseAllAuthPending = false,
                        snackbarEvent =
                            newSnackbarEvent(
                                context.getString(R.string.settings_status_erase_pin_storage_error),
                            ),
                    )
                }
                return@launch
            }
            if (requiresAuthenticationForDataErasure(isBiometricAvailable = isBiometricAvailable)) {
                _uiState.update {
                    it.copy(
                        isEraseAllAuthPending = true,
                        snackbarEvent =
                            newSnackbarEvent(context.getString(R.string.settings_status_erase_verify_identity)),
                    )
                }
                _effects.trySend(SettingsEffect.RequestEraseAllAuthentication)
                return@launch
            }
            executeEraseAllAppManagedData()
        }
    }

    fun onEraseAllAuthenticationSucceeded() {
        if (!_uiState.value.isEraseAllAuthPending) return
        _uiState.update { it.copy(isEraseAllAuthPending = false) }
        executeEraseAllAppManagedData()
    }

    fun onEraseAllAuthenticationCancelled() {
        _uiState.update {
            it.copy(
                isEraseAllAuthPending = false,
                snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_erase_auth_cancelled)),
            )
        }
    }

    fun onEraseAllAuthenticationFailed(reason: String? = null) {
        val message =
            reason?.takeIf { it.isNotBlank() }
                ?: context.getString(R.string.settings_status_erase_auth_failed)
        _uiState.update {
            it.copy(
                isEraseAllAuthPending = false,
                snackbarEvent = newSnackbarEvent(message),
            )
        }
    }

    fun verifyPinForDataErasure(pin: CharArray): Boolean {
        val vaultManager = vaultAuthSessionManager
        val financeManager = financeAuthSessionManager
        val vaultPinConfigured = vaultManager?.isPinConfigured?.value == true
        val financePinConfigured = financeManager?.isPinConfigured?.value == true
        try {
            if (vaultPinConfigured) {
                return vaultManager.verifyPinForAction(pin)
            }
            if (financePinConfigured) {
                return verifyFinancePinForDataErasure(financeManager, pin)
            }
            return false
        } finally {
            pin.fill('\u0000')
        }
    }

    fun remainingEraseAllPinThrottleMillis(): Long {
        val vaultManager = vaultAuthSessionManager
        if (vaultManager?.isPinConfigured?.value == true) {
            return vaultManager.remainingThrottleMillis()
        }
        val financeManager = financeAuthSessionManager
        if (financeManager?.isPinConfigured?.value == true) {
            return financeManager.remainingThrottleMillis()
        }
        return 0L
    }

    fun remainingEraseAllPinThrottleSeconds(): Long {
        val remainingMs = remainingEraseAllPinThrottleMillis()
        return if (remainingMs > 0L) {
            ceil(remainingMs / 1000.0).toLong()
        } else {
            0L
        }
    }

    private fun currentEraseAllPinThrottledUntilMillis(): Long {
        val vaultManager = vaultAuthSessionManager
        if (vaultManager?.isPinConfigured?.value == true) {
            return vaultManager.throttledUntilMillis.value
        }
        val financeManager = financeAuthSessionManager
        if (financeManager?.isPinConfigured?.value == true) {
            return financeManager.throttledUntilMillis.value
        }
        return 0L
    }

    private fun verifyFinancePinForDataErasure(
        financeManager: FinanceAuthSessionManager,
        pin: CharArray,
    ): Boolean {
        val wasFinanceUnlocked = financeManager.isFinanceUnlocked.value
        val wasFinanceLockEnabled = financeManager.isFinanceLockEnabled.value
        val matched = financeManager.unlockWithPin(pin)
        if (matched && !wasFinanceUnlocked) {
            financeManager.lockSession()
        } else if (!matched && wasFinanceUnlocked && !financeManager.isFinanceUnlocked.value) {
            // Preserve an already-unlocked Finance session without clearing failedAttempts/throttle.
            financeManager.setFinanceLockEnabled(
                enabled = wasFinanceLockEnabled,
                unlockCurrentSession = true,
            )
        }
        return matched
    }

    private fun executeEraseAllAppManagedData() {
        val gateway = dataMaintenanceGateway ?: return
        viewModelScope.launch {
            val message = gateway.eraseAllAppManagedData()
            val updatedStorage = runCatching { gateway.computeStorageBreakdown() }.getOrNull()
            _uiState.update { current ->
                current.copy(
                    isEraseAllAuthPending = false,
                    storageBreakdown = updatedStorage ?: current.storageBreakdown,
                    isSmsSignatureEnabled = true,
                    globalSmsSignature = "",
                    perSimSignatures = emptyMap(),
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
            if (smsSignaturePreferencesStore != null || activeSimProvider != null) {
                refreshSmsSignatureSettings()
            }
        }
    }

    fun onRefreshDatabaseEncryptionStatus() {
        val gateway = databaseEncryptionGateway ?: return
        viewModelScope.launch {
            val status =
                runCatching { gateway.inspectStatus() }.getOrElse {
                    DatabaseEncryptionUiState(
                        statusLabel = context.getString(R.string.settings_db_encryption_status_inspect_error),
                        operationStatus = DatabaseKeyOperationStatus.ERROR,
                        operationMessage = context.getString(R.string.settings_db_encryption_operation_inspect_error),
                    )
                }
            _uiState.update { current ->
                current.copy(
                    databaseEncryptionState =
                        status.copy(
                            operationStatus = current.databaseEncryptionState.operationStatus,
                            operationMessage =
                                status.operationMessage.ifBlank {
                                    current.databaseEncryptionState.operationMessage
                                },
                        ),
                )
            }
        }
    }

    fun onRotateWrappingKeyClicked() {
        runDatabaseEncryptionMaintenance(
            inProgressStatus = DatabaseKeyOperationStatus.ROTATING_WRAPPING_KEY,
            progressMessageRes = R.string.settings_db_encryption_rotating_progress,
            unexpectedFailureMessageRes = R.string.settings_db_encryption_rotate_failed_unexpected,
            operation = SettingsDatabaseEncryptionGateway::rotateWrappingKey,
        )
    }

    fun onRekeySqlCipherDatabaseClicked() {
        runDatabaseEncryptionMaintenance(
            inProgressStatus = DatabaseKeyOperationStatus.REKEYING_DATABASE,
            progressMessageRes = R.string.settings_db_encryption_rekeying_progress,
            unexpectedFailureMessageRes = R.string.settings_db_encryption_rekey_failed_unexpected,
            operation = SettingsDatabaseEncryptionGateway::rekeyDatabase,
        )
    }

    private fun runDatabaseEncryptionMaintenance(
        inProgressStatus: DatabaseKeyOperationStatus,
        @StringRes progressMessageRes: Int,
        @StringRes unexpectedFailureMessageRes: Int,
        operation: suspend SettingsDatabaseEncryptionGateway.() -> DatabaseEncryptionOperationOutcome,
    ) {
        val gateway = databaseEncryptionGateway ?: return
        if (!_uiState.value.databaseEncryptionState.canRotateOrRekey) return
        _uiState.update { current ->
            current.copy(
                databaseEncryptionState =
                    current.databaseEncryptionState.copy(
                        operationStatus = inProgressStatus,
                        operationMessage = context.getString(progressMessageRes),
                    ),
            )
        }
        viewModelScope.launch {
            val outcome =
                runCatching { gateway.operation() }.getOrElse { throwable ->
                    if (throwable is CancellationException) throw throwable
                    DatabaseEncryptionOperationOutcome(
                        success = false,
                        message = context.getString(unexpectedFailureMessageRes),
                    )
                }
            val refreshed =
                runCatching { gateway.inspectStatus() }
                    .onFailure { throwable ->
                        if (throwable is CancellationException) throw throwable
                    }.getOrNull()
            _uiState.update { current ->
                val base = refreshed ?: current.databaseEncryptionState
                current.copy(
                    databaseEncryptionState =
                        base.copy(
                            operationStatus =
                                if (outcome.success) {
                                    DatabaseKeyOperationStatus.SUCCESS
                                } else {
                                    DatabaseKeyOperationStatus.ERROR
                                },
                            operationMessage = outcome.message,
                        ),
                    snackbarEvent = newSnackbarEvent(outcome.message),
                )
            }
        }
    }

    fun onSelectOtpClipboardAutoClearSeconds(seconds: Int) {
        val sanitized = OtpClipboardAutoClearPreferencesStore.normalizeDelaySeconds(seconds)
        val label = OtpClipboardAutoClearPreferencesStore.formatDelayLabel(context, sanitized)
        _uiState.update {
            it.copy(
                otpClipboardAutoClearSeconds = sanitized,
                snackbarEvent =
                    newSnackbarEvent(
                        if (sanitized <= 0) {
                            context.getString(R.string.settings_status_otp_clipboard_disabled)
                        } else {
                            context.getString(R.string.settings_status_otp_clipboard_set_format, label)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            otpClipboardAutoClearPreferencesStore?.setDelaySeconds(sanitized)
        }
    }

    fun onToggleSmsSignatureEnabled(enabled: Boolean) {
        _uiState.update {
            it.copy(
                isSmsSignatureEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_sms_signatures_enabled)
                        } else {
                            context.getString(R.string.settings_status_sms_signatures_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            smsSignaturePreferencesStore?.setSignatureEnabled(enabled)
        }
    }

    fun onSaveGlobalSmsSignature(signature: String) {
        val cleaned = signature.trim()
        _uiState.update {
            it.copy(
                globalSmsSignature = cleaned,
                snackbarEvent =
                    newSnackbarEvent(
                        if (cleaned.isEmpty()) {
                            context.getString(R.string.settings_status_global_signature_cleared)
                        } else {
                            context.getString(R.string.settings_status_global_signature_saved)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            smsSignaturePreferencesStore?.setGlobalSignature(cleaned)
        }
    }

    fun onSavePerSimSmsSignature(
        subscriptionId: Int,
        signature: String,
    ) {
        val cleaned = signature.trim()
        _uiState.update { current ->
            val updatedMap =
                if (cleaned.isEmpty()) {
                    current.perSimSignatures - subscriptionId
                } else {
                    current.perSimSignatures + (subscriptionId to cleaned)
                }
            val simLabel =
                current.activeSims.firstOrNull { it.subscriptionId == subscriptionId }?.chipLabel
                    ?: context.getString(R.string.settings_status_sim_fallback_label)
            current.copy(
                perSimSignatures = updatedMap,
                snackbarEvent =
                    newSnackbarEvent(
                        if (cleaned.isEmpty()) {
                            context.getString(R.string.settings_status_per_sim_signature_cleared_format, simLabel)
                        } else {
                            context.getString(R.string.settings_status_per_sim_signature_saved_format, simLabel)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            smsSignaturePreferencesStore?.setPerSimSignature(subscriptionId, cleaned)
        }
    }

    private fun refreshSmsSignatureSettings() {
        viewModelScope.launch(ioDispatcher) {
            val sims =
                if (activeSimProvider != null) {
                    runCatching {
                        activeSimProvider.getActiveSims()
                    }.onFailure { throwable ->
                        if (throwable is kotlinx.coroutines.CancellationException) throw throwable
                    }.getOrDefault(emptyList())
                } else {
                    _uiState.value.activeSims
                }
            val loaded =
                smsSignaturePreferencesStore?.loadSettings(
                    subscriptionIds = sims.map { it.subscriptionId },
                )
            val perSimEnabled = _uiState.value.perSimNotificationChannelsEnabled
            val simChannels =
                if (perSimEnabled) {
                    ensureAndReadSimSlotChannels(sims)
                } else {
                    emptyList()
                }
            _uiState.update { current ->
                current.copy(
                    activeSims = sims,
                    simNotificationChannels = if (current.perSimNotificationChannelsEnabled) simChannels else emptyList(),
                    isSmsSignatureEnabled = loaded?.isEnabled ?: current.isSmsSignatureEnabled,
                    globalSmsSignature = loaded?.globalSignature ?: current.globalSmsSignature,
                    perSimSignatures = loaded?.perSimSignatures ?: current.perSimSignatures,
                )
            }
        }
    }

    private fun refreshContactTitlesAfterGrant() {
        contactsResolver?.clearCache()
        val refreshAction = refreshContactDisplayTitlesAction ?: return
        viewModelScope.launch {
            runCatching {
                refreshAction(true)
            }
        }
    }

    fun onManualRetryRoleClicked() {
        viewModelScope.launch(ioDispatcher) {
            if (smsRoleController.isSmsRoleHeld()) {
                refreshForegroundState()
                return@launch
            }
            val message = context.getString(R.string.settings_status_retrying_default_sms)
            _uiState.update {
                it.copy(
                    unlockPhase = UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE,
                    awaitingReturnFromAppInfo = false,
                    restrictedUnlockStatusMessage = if (it.showRestrictedUnlockGuide) message else null,
                    snackbarEvent = newSnackbarEvent(message),
                )
            }
            _effects.trySend(SettingsEffect.LaunchSmsRoleRequest)
        }
    }

    fun onToggleOemGuide() {
        _uiState.update { it.copy(isOemGuideExpanded = !it.isOemGuideExpanded) }
    }

    fun onSelectOemSkin(skin: OemSkin) {
        _uiState.update {
            it.copy(
                selectedOemSkin = skin,
                isOemGuideExpanded = true,
            )
        }
    }

    fun onSelectLeftSwipeAction(action: InboxSwipeAction) {
        _uiState.update {
            it.copy(
                leftSwipeAction = action,
                leftSwipeOption = SwipeActionUiOption.fromCoreAction(action),
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_left_swipe_set_format,
                            context.getString(action.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setLeftSwipeOverride(null)
            swipeGesturePreferencesStore?.setLeftSwipeAction(action)
        }
    }

    fun onSelectRightSwipeAction(action: InboxSwipeAction) {
        _uiState.update {
            it.copy(
                rightSwipeAction = action,
                rightSwipeOption = SwipeActionUiOption.fromCoreAction(action),
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_right_swipe_set_format,
                            context.getString(action.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setRightSwipeOverride(null)
            swipeGesturePreferencesStore?.setRightSwipeAction(action)
        }
    }

    fun onSelectLeftSwipeOption(option: SwipeActionUiOption) {
        val coreAction = option.coreAction
        if (coreAction != null) {
            onSelectLeftSwipeAction(coreAction)
            return
        }
        _uiState.update {
            it.copy(
                leftSwipeOption = option,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_left_swipe_set_format,
                            context.getString(option.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setLeftSwipeOverride(option)
        }
    }

    fun onSelectRightSwipeOption(option: SwipeActionUiOption) {
        val coreAction = option.coreAction
        if (coreAction != null) {
            onSelectRightSwipeAction(coreAction)
            return
        }
        _uiState.update {
            it.copy(
                rightSwipeOption = option,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_right_swipe_set_format,
                            context.getString(option.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setRightSwipeOverride(option)
        }
    }

    fun onSelectDoubleTapMessageAction(action: ConversationDoubleTapAction) {
        _uiState.update {
            it.copy(
                doubleTapMessageAction = action,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_double_tap_message_set_format,
                            context.getString(action.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setDoubleTapMessageAction(action)
        }
    }

    fun onSelectNotificationPreviewPrivacyMode(mode: NotificationPreviewPrivacyMode) {
        _uiState.update {
            it.copy(
                notificationPreviewPrivacyMode = mode,
                hideNotificationPreviews = mode == NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_notification_preview_mode_set_format,
                            context.getString(mode.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setNotificationPreviewPrivacyMode(mode)
        }
    }

    fun onToggleHideNotificationPreviews(enabled: Boolean) {
        val mode =
            if (enabled) {
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT
            } else {
                NotificationPreviewPrivacyMode.HIDE_OTP_CODES
            }
        _uiState.update {
            it.copy(
                notificationPreviewPrivacyMode = mode,
                hideNotificationPreviews = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_lock_screen_previews_hidden)
                        } else {
                            context.getString(R.string.settings_status_lock_screen_previews_shown)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setHideNotificationPreviews(enabled)
        }
    }

    fun onUpdateQuietHours(config: QuietHoursConfig) {
        val normalized =
            config.copy(
                startMinutesOfDay = config.startMinutesOfDay.coerceIn(0, 1439),
                endMinutesOfDay = config.endMinutesOfDay.coerceIn(0, 1439),
            )
        _uiState.update { current ->
            current.copy(
                quietHoursConfig = normalized,
                snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_quiet_hours_updated)),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            quietHoursPreferencesStore?.updateConfig(normalized)
        }
    }

    fun onTogglePerSimNotificationChannels(enabled: Boolean) {
        _uiState.update { current ->
            current.copy(
                perSimNotificationChannelsEnabled = enabled,
                simNotificationChannels = if (enabled) current.simNotificationChannels else emptyList(),
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_per_sim_channels_enabled)
                        } else {
                            context.getString(R.string.settings_status_per_sim_channels_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            settingsExperiencePreferencesStore?.setPerSimNotificationChannelsEnabled(enabled)
            if (enabled) {
                val sims = loadCurrentActiveSims()
                val simChannels = ensureAndReadSimSlotChannels(sims)
                _uiState.update { current ->
                    current.copy(
                        activeSims = sims,
                        simNotificationChannels =
                            if (current.perSimNotificationChannelsEnabled) simChannels else emptyList(),
                    )
                }
            }
        }
    }

    fun onToggleAskSimEveryTime(enabled: Boolean) {
        _uiState.update {
            it.copy(
                askSimEveryTimeEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_ask_sim_every_time_enabled)
                        } else {
                            context.getString(R.string.settings_status_ask_sim_every_time_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setAskSimEveryTimeEnabled(enabled)
        }
    }

    private fun loadCurrentActiveSims(): List<ActiveSimSlot> {
        val provider = activeSimProvider ?: return _uiState.value.activeSims
        return runCatching {
            provider.getActiveSims()
        }.onFailure { throwable ->
            if (throwable is kotlinx.coroutines.CancellationException) throw throwable
        }.getOrDefault(emptyList())
    }

    private fun launchPreferenceSimChannelHydration(sims: List<ActiveSimSlot>) {
        preferenceSimChannelHydrationJob =
            viewModelScope.launch(ioDispatcher) {
                val simChannels = ensureAndReadSimSlotChannels(sims)
                if (!isActive) return@launch
                _uiState.update { current ->
                    if (
                        current.perSimNotificationChannelsEnabled &&
                        current.activeSims == sims
                    ) {
                        current.copy(simNotificationChannels = simChannels)
                    } else {
                        current
                    }
                }
            }
    }

    private fun ensureAndReadSimSlotChannels(sims: List<ActiveSimSlot>): List<NotificationChannelStatus> {
        if (sims.isEmpty()) return emptyList()
        val descriptors =
            sims.map { sim ->
                SimSlotChannelDescriptor(
                    slotNumber = sim.slotNumber,
                    carrierLabel = sim.carrierName.ifBlank { sim.displayName },
                )
            }
        NotificationChannelSupport.ensureSimSlotChannelsRegistered(context, descriptors)
        return simNotificationChannelReader(context, sims)
    }

    fun onSelectRepeatUnreadIntervalMinutes(intervalMinutes: Int) {
        val normalized = SettingsExperiencePreferencesStore.normalizeRepeatUnreadIntervalMinutes(intervalMinutes)
        val statusMessage =
            if (normalized <= 0) {
                context.getString(R.string.settings_status_repeat_unread_off)
            } else {
                context.resources.getQuantityString(
                    R.plurals.settings_status_repeat_unread_interval_minutes,
                    normalized,
                    normalized,
                )
            }
        _uiState.update {
            it.copy(
                repeatUnreadIntervalMinutes = normalized,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setRepeatUnreadIntervalMinutes(normalized)
        }
    }

    fun onSelectRepeatUnreadMaxCount(maxCount: Int) {
        val normalized = SettingsExperiencePreferencesStore.normalizeRepeatUnreadMaxCount(maxCount)
        val statusMessage =
            context.resources.getQuantityString(
                R.plurals.settings_status_repeat_unread_max_count,
                normalized,
                normalized,
            )
        _uiState.update {
            it.copy(
                repeatUnreadMaxCount = normalized,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setRepeatUnreadMaxCount(normalized)
        }
    }

    fun onSelectNotificationActionSlot(
        slotIndex: Int,
        action: NotificationActionSlotOption,
    ) {
        if (slotIndex !in NotificationActionSlotsConfig.SLOT_INDEX_1..NotificationActionSlotsConfig.SLOT_INDEX_3) {
            return
        }
        val assignment = _uiState.value.notificationActionSlots.assignSlot(slotIndex, action)
        val updated = assignment.config
        val swappedSlotIndex = assignment.swappedSlotIndex
        val displacedAction = assignment.displacedAction
        val statusMessage =
            if (swappedSlotIndex != null && displacedAction != null) {
                context.getString(
                    R.string.settings_status_notification_action_slot_swapped_format,
                    slotIndex + 1,
                    context.getString(action.labelRes()),
                    swappedSlotIndex + 1,
                    context.getString(displacedAction.labelRes()),
                )
            } else {
                context.getString(
                    R.string.settings_status_notification_action_slot_set_format,
                    slotIndex + 1,
                    context.getString(action.labelRes()),
                )
            }
        _uiState.update {
            it.copy(
                notificationActionSlots = updated,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setNotificationActionSlots(updated)
        }
    }

    fun onSelectNotificationShadeMuteDuration(duration: NotificationShadeMuteDuration) {
        val updated = _uiState.value.notificationActionSlots.copy(defaultMuteDuration = duration)
        val statusMessage =
            context.getString(
                R.string.settings_status_notification_mute_duration_set_format,
                context.getString(duration.labelRes()),
            )
        _uiState.update {
            it.copy(
                notificationActionSlots = updated,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setNotificationShadeMuteDuration(duration)
        }
    }

    fun onSelectNotificationShadeSnoozeDuration(duration: NotificationShadeSnoozeDuration) {
        val updated = _uiState.value.notificationActionSlots.copy(defaultSnoozeDuration = duration)
        val statusMessage =
            context.getString(
                R.string.settings_status_notification_snooze_duration_set_format,
                context.getString(duration.labelRes()),
            )
        _uiState.update {
            it.copy(
                notificationActionSlots = updated,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setNotificationShadeSnoozeDuration(duration)
        }
    }

    fun onResetNotificationActionSlots() {
        val statusMessage = context.getString(R.string.settings_status_notification_actions_reset)
        _uiState.update {
            it.copy(
                notificationActionSlots = NotificationActionSlotsConfig.DEFAULT,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.resetNotificationActionSlots()
        }
    }

    fun onSelectChatFontSize(fontSize: ChatFontSizeOption) {
        _uiState.update {
            it.copy(
                chatFontSize = fontSize,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_chat_text_size_set_format,
                            context.getString(fontSize.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setChatFontSize(fontSize)
        }
    }

    fun onToggleSimpleCharacters(enabled: Boolean) {
        _uiState.update {
            it.copy(
                simpleCharactersEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_simple_chars_enabled)
                        } else {
                            context.getString(R.string.settings_status_simple_chars_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setSimpleCharactersEnabled(enabled)
        }
    }

    fun onToggleEnterKeySendsMessage(enabled: Boolean) {
        _uiState.update {
            it.copy(
                enterKeySendsMessage = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_enter_key_sends_enabled)
                        } else {
                            context.getString(R.string.settings_status_enter_key_sends_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setEnterKeySendsMessage(enabled)
        }
    }

    fun onSelectLongSmsToMmsMode(mode: LongSmsToMmsModeOption) {
        val currentThreshold = _uiState.value.longSmsToMmsCustomThreshold
        val statusMessage =
            when (mode) {
                LongSmsToMmsModeOption.CARRIER_DEFAULT ->
                    context.getString(R.string.settings_status_long_sms_to_mms_carrier_default)

                LongSmsToMmsModeOption.CUSTOM_THRESHOLD ->
                    context.resources.getQuantityString(
                        R.plurals.settings_status_long_sms_to_mms_custom_threshold,
                        currentThreshold,
                        currentThreshold,
                    )

                LongSmsToMmsModeOption.ALWAYS_SMS ->
                    context.getString(R.string.settings_status_long_sms_to_mms_always_sms)
            }
        _uiState.update {
            it.copy(
                longSmsToMmsMode = mode,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setLongSmsToMmsMode(mode)
        }
    }

    fun onSelectLongSmsToMmsCustomThreshold(threshold: Int) {
        val normalized = SettingsExperiencePreferencesStore.normalizeCustomThreshold(threshold)
        val statusMessage =
            context.resources.getQuantityString(
                R.plurals.settings_status_long_sms_to_mms_custom_threshold,
                normalized,
                normalized,
            )
        _uiState.update {
            it.copy(
                longSmsToMmsMode = LongSmsToMmsModeOption.CUSTOM_THRESHOLD,
                longSmsToMmsCustomThreshold = normalized,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setLongSmsToMmsMode(LongSmsToMmsModeOption.CUSTOM_THRESHOLD)
            settingsExperiencePreferencesStore?.setLongSmsToMmsCustomThreshold(normalized)
        }
    }

    fun onSelectSmsSendDelay(option: SmsSendDelayOption) {
        val statusMessage =
            if (option == SmsSendDelayOption.OFF) {
                context.getString(R.string.settings_status_sms_send_delay_off)
            } else {
                context.resources.getQuantityString(
                    R.plurals.settings_status_sms_send_delay_seconds,
                    option.delaySeconds,
                    option.delaySeconds,
                )
            }
        _uiState.update {
            it.copy(
                smsSendDelay = option,
                snackbarEvent = newSnackbarEvent(statusMessage),
            )
        }
        viewModelScope.launch {
            settingsExperiencePreferencesStore?.setSmsSendDelay(option)
        }
    }

    fun onToggleShowIphoneReactionsAsEmoji(enabled: Boolean) {
        _uiState.update {
            it.copy(
                showIphoneReactionsAsEmoji = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_iphone_reactions_emoji)
                        } else {
                            context.getString(R.string.settings_status_iphone_reactions_original)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            inboxPreferencesStore?.setShowIphoneReactionsAsEmoji(enabled)
        }
    }

    fun onToggleUnansweredNudges(enabled: Boolean) {
        _uiState.update {
            it.copy(
                unansweredNudgesEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_unanswered_nudges_enabled)
                        } else {
                            context.getString(R.string.settings_status_unanswered_nudges_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            inboxPreferencesStore?.setUnansweredNudgesEnabled(enabled)
        }
    }

    fun onToggleKeepArchivedChatsArchived(enabled: Boolean) {
        _uiState.update {
            it.copy(
                keepArchivedChatsArchived = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_keep_archived_chats_enabled)
                        } else {
                            context.getString(R.string.settings_status_keep_archived_chats_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            inboxPreferencesStore?.setKeepArchivedChatsArchived(enabled)
        }
    }

    fun onSelectInboxPreviewLineDensity(density: InboxPreviewLineDensityOption) {
        _uiState.update {
            it.copy(
                inboxPreviewLineDensity = density,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_inbox_preview_density_set_format,
                            context.getString(density.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            inboxPreferencesStore?.setInboxPreviewLineDensity(density)
        }
    }

    fun onSelectInboxSortMode(sortMode: InboxSortMode) {
        _uiState.update {
            it.copy(
                inboxSortMode = sortMode,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_inbox_sort_mode_set_format,
                            context.getString(sortMode.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            inboxPreferencesStore?.setInboxSortMode(sortMode)
        }
    }

    fun onToggleSmsDeliveryReports(enabled: Boolean) {
        _uiState.update {
            it.copy(
                smsDeliveryReportsEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_delivery_reports_enabled)
                        } else {
                            context.getString(R.string.settings_status_delivery_reports_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            smsDeliveryReportPreferencesStore?.setEnabled(enabled)
        }
    }

    fun onToggleAutoDownloadMms(enabled: Boolean) {
        _uiState.update {
            it.copy(
                autoDownloadMmsEnabled = enabled,
                autoDownloadMmsWhenRoamingEnabled = if (enabled) it.autoDownloadMmsWhenRoamingEnabled else false,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_mms_auto_download_enabled)
                        } else {
                            context.getString(R.string.settings_status_mms_auto_download_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            mmsAutoDownloadPreferencesStore?.setAutoDownloadMms(enabled)
            if (!enabled) {
                mmsAutoDownloadPreferencesStore?.setAutoDownloadMmsWhenRoaming(false)
            }
        }
    }

    fun onToggleAutoDownloadMmsWhenRoaming(enabled: Boolean) {
        if (!_uiState.value.autoDownloadMmsEnabled && enabled) return
        _uiState.update {
            it.copy(
                autoDownloadMmsWhenRoamingEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_mms_roaming_enabled)
                        } else {
                            context.getString(R.string.settings_status_mms_roaming_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            mmsAutoDownloadPreferencesStore?.setAutoDownloadMmsWhenRoaming(enabled)
        }
    }

    fun onToggleGroupMmsDefault(enabled: Boolean) {
        _uiState.update {
            it.copy(
                groupMmsDefaultEnabled = enabled,
                snackbarEvent =
                    newSnackbarEvent(
                        if (enabled) {
                            context.getString(R.string.settings_status_group_mms_default_enabled)
                        } else {
                            context.getString(R.string.settings_status_group_mms_default_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            mmsAutoDownloadPreferencesStore?.setGroupMmsDefaultEnabled(enabled)
        }
    }

    fun onSelectDefaultInboxTab(tab: InboxFilterTab) {
        _uiState.update {
            it.copy(
                defaultInboxTab = tab,
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_default_tab_set_format,
                            context.getString(tab.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            defaultInboxTabPreferencesStore?.setDefaultTab(tab)
        }
    }

    fun onOpenAppNotificationSettingsClicked() {
        _effects.trySend(SettingsEffect.OpenAppNotificationSettings)
    }

    fun onOpenChannelNotificationSettingsClicked(channelId: String) {
        if (NotificationChannelRouter.isSimSlotChannelId(channelId)) {
            val matchingSim =
                _uiState.value.activeSims.firstOrNull { sim ->
                    NotificationChannelRouter.simSlotChannelId(sim.slotNumber) == channelId
                }
            if (matchingSim != null) {
                NotificationChannelSupport.ensureSimSlotChannelsRegistered(
                    context = context,
                    slots =
                        listOf(
                            SimSlotChannelDescriptor(
                                slotNumber = matchingSim.slotNumber,
                                carrierLabel = matchingSim.carrierName.ifBlank { matchingSim.displayName },
                            ),
                        ),
                )
            }
        }
        _effects.trySend(SettingsEffect.OpenChannelNotificationSettings(channelId))
    }

    fun onSelectOtpRetention(window: OtpRetentionWindow) {
        _uiState.update {
            it.copy(
                retentionPreferences = it.retentionPreferences.copy(otp = window),
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_otp_auto_delete_set_format,
                            context.getString(window.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            retentionPreferencesStore?.setOtpRetention(window)
        }
    }

    fun onSelectPromotionsRetention(window: FolderRetentionWindow) {
        _uiState.update {
            it.copy(
                retentionPreferences = it.retentionPreferences.copy(promotions = window),
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_promotions_auto_delete_set_format,
                            context.getString(window.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            retentionPreferencesStore?.setPromotionsRetention(window)
        }
    }

    fun onSelectBlockedRetention(window: FolderRetentionWindow) {
        _uiState.update {
            it.copy(
                retentionPreferences = it.retentionPreferences.copy(blocked = window),
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_blocked_auto_delete_set_format,
                            context.getString(window.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            retentionPreferencesStore?.setBlockedRetention(window)
        }
    }

    fun onSelectSpamRetention(window: FolderRetentionWindow) {
        _uiState.update {
            it.copy(
                retentionPreferences = it.retentionPreferences.copy(spam = window),
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_spam_auto_delete_set_format,
                            context.getString(window.labelRes()),
                        ),
                    ),
            )
        }
        viewModelScope.launch {
            retentionPreferencesStore?.setSpamRetention(window)
        }
    }

    fun onToggleKeepUnreadRetention(keepUnread: Boolean) {
        _uiState.update {
            it.copy(
                retentionPreferences = it.retentionPreferences.copy(keepUnread = keepUnread),
                snackbarEvent =
                    newSnackbarEvent(
                        if (keepUnread) {
                            context.getString(R.string.settings_status_retention_keep_unread_enabled)
                        } else {
                            context.getString(R.string.settings_status_retention_keep_unread_disabled)
                        },
                    ),
            )
        }
        viewModelScope.launch {
            retentionPreferencesStore?.setKeepUnread(keepUnread)
        }
    }

    fun onRunRetentionCleanupNow() {
        retentionCleanupTrigger?.enqueueImmediateCleanup()
        _uiState.update {
            it.copy(
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(
                            R.string.settings_status_retention_cleanup_scheduled,
                            it.retentionPreferences.recycleBin.days,
                        ),
                    ),
            )
        }
    }

    fun onDeleteMoveRule(ruleId: String) {
        viewModelScope.launch {
            val dao = scopedMoveRuleDao
            if (dao != null && isVaultLockedForSenderMetadata()) {
                val existing = loadMoveRuleForVaultGuardOrNull(dao, ruleId) ?: return@launch
                if (isSenderMutationBlockedByVaultLock(existing.normalizedSender)) {
                    return@launch
                }
            }
            dao?.deleteRuleById(ruleId)
            backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
            _uiState.update {
                it.copy(snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_move_rule_deleted)))
            }
        }
    }

    fun onUpdateMoveRule(
        ruleId: String,
        destinationCategory: SmsCategory,
        scope: RuleScope,
        customFolderName: String? = null,
    ) {
        if (scope == RuleScope.JUST_THIS_MESSAGE) return
        val cleanedFolder = customFolderName?.trim()?.takeIf { it.isNotEmpty() }
        viewModelScope.launch {
            val dao = scopedMoveRuleDao
            val existing =
                if (dao != null && isVaultLockedForSenderMetadata()) {
                    val found = loadMoveRuleForVaultGuardOrNull(dao, ruleId) ?: return@launch
                    if (isSenderMutationBlockedByVaultLock(found.normalizedSender)) {
                        return@launch
                    }
                    found
                } else {
                    dao?.getAllRules()?.firstOrNull { it.ruleId == ruleId }
                }
            if (existing != null) {
                dao?.upsertRule(
                    ScopedMoveRuleEntity.fromModel(
                        existing.toModel().copy(
                            scope = scope,
                            targetCategory = destinationCategory,
                            customFolderName = cleanedFolder,
                            updatedAtEpochMs = System.currentTimeMillis(),
                        ),
                    ),
                )
            }
            _uiState.update { current ->
                current.copy(
                    savedMoveRules =
                        current.savedMoveRules.map { rule ->
                            if (rule.ruleId == ruleId) {
                                rule.copy(
                                    scope = scope,
                                    destinationCategory = destinationCategory,
                                    customFolderName = cleanedFolder,
                                )
                            } else {
                                rule
                            }
                        },
                    snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_move_rule_updated)),
                )
            }
            backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
        }
    }

    fun onSaveKeywordRule(
        ruleId: String? = null,
        keyword: String,
        matchStrategy: KeywordRuleMatchStrategy = KeywordRuleMatchStrategy.CONTAINS,
        destinationCategory: SmsCategory = SmsCategory.PROMOTIONS,
        customFolderName: String? = null,
    ) {
        val trimmed = keyword.trim()
        if (!KeywordSortingRulesStore.isValidKeyword(trimmed)) {
            _uiState.update {
                it.copy(snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_keyword_min_length)))
            }
            return
        }
        val cleanedFolder = customFolderName?.trim()?.takeIf { it.isNotEmpty() }
        val isEditing = !ruleId.isNullOrBlank()
        val effectiveId = ruleId?.takeIf { it.isNotBlank() } ?: "kw_${UUID.randomUUID()}"
        val existingEnabled =
            if (isEditing) {
                _uiState.value.savedKeywordRules
                    .firstOrNull { it.ruleId == effectiveId }
                    ?.isEnabled
                    ?: true
            } else {
                true
            }
        val savedRule =
            SavedKeywordRuleSummary(
                ruleId = effectiveId,
                keyword = trimmed,
                matchStrategy = matchStrategy,
                destinationCategory = destinationCategory,
                customFolderName = cleanedFolder,
                isEnabled = existingEnabled,
            )
        viewModelScope.launch {
            val updated =
                keywordSortingRulesStore?.upsertRule(savedRule, rematerialize = false)
                    ?: upsertKeywordRuleInMemory(savedRule)
            val statusMessage =
                if (isEditing) {
                    context.getString(R.string.settings_status_keyword_rule_updated)
                } else {
                    context.getString(R.string.settings_status_keyword_rule_created)
                }
            _uiState.update {
                it.copy(
                    savedKeywordRules = updated,
                    snackbarEvent = newSnackbarEvent(statusMessage),
                )
            }
            scheduleKeywordRematerialization(
                ruleId = effectiveId,
                keywordSpec = if (savedRule.isEnabled) savedRule.toRematerializationSpec() else null,
            )
        }
    }

    private fun upsertKeywordRuleInMemory(savedRule: SavedKeywordRuleSummary): List<SavedKeywordRuleSummary> {
        val current = _uiState.value.savedKeywordRules.toMutableList()
        val existingIdx = current.indexOfFirst { it.ruleId == savedRule.ruleId }
        if (existingIdx >= 0) {
            current[existingIdx] = savedRule
        } else {
            current.add(0, savedRule)
        }
        return current
    }

    fun onToggleKeywordRuleEnabled(
        ruleId: String,
        isEnabled: Boolean,
    ) {
        viewModelScope.launch {
            val updated =
                if (keywordSortingRulesStore != null) {
                    keywordSortingRulesStore.setRuleEnabled(
                        ruleId = ruleId,
                        isEnabled = isEnabled,
                        rematerialize = false,
                    )
                } else {
                    _uiState.value.savedKeywordRules.map { existing ->
                        if (existing.ruleId == ruleId) existing.copy(isEnabled = isEnabled) else existing
                    }
                }
            _uiState.update {
                it.copy(
                    savedKeywordRules = updated,
                    snackbarEvent =
                        newSnackbarEvent(
                            if (isEnabled) {
                                context.getString(R.string.settings_status_keyword_rule_enabled)
                            } else {
                                context.getString(R.string.settings_status_keyword_rule_paused)
                            },
                        ),
                )
            }
            val toggledSpec =
                if (isEnabled) {
                    updated.firstOrNull { it.ruleId == ruleId }?.toRematerializationSpec()
                } else {
                    null
                }
            scheduleKeywordRematerialization(
                ruleId = ruleId,
                keywordSpec = toggledSpec,
            )
        }
    }

    fun onDeleteKeywordRule(ruleId: String) {
        viewModelScope.launch {
            val updated =
                if (keywordSortingRulesStore != null) {
                    keywordSortingRulesStore.deleteRule(ruleId, rematerialize = false)
                } else {
                    _uiState.value.savedKeywordRules.filterNot { it.ruleId == ruleId }
                }
            _uiState.update {
                it.copy(
                    savedKeywordRules = updated,
                    snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_keyword_rule_deleted)),
                )
            }
            scheduleKeywordRematerialization(
                ruleId = ruleId,
                keywordSpec = null,
            )
        }
    }

    private fun scheduleKeywordRematerialization(
        ruleId: String,
        keywordSpec: KeywordRematerializationSpec?,
    ) {
        val store = keywordSortingRulesStore
        if (store == null) {
            backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
            return
        }
        val jobToStart: Job
        synchronized(keywordRematerializationLock) {
            pendingKeywordWinningRuleIds += ruleId
            if (keywordSpec != null) {
                pendingKeywordSpecsByRuleId[ruleId] = keywordSpec
            } else {
                pendingKeywordSpecsByRuleId.remove(ruleId)
            }
            keywordRematerializationGeneration += 1L
            val generation = keywordRematerializationGeneration
            val winningRuleIdsSnapshot = pendingKeywordWinningRuleIds.toSet()
            val keywordSpecsSnapshot = pendingKeywordSpecsByRuleId.values.toList()
            keywordRematerializationJob?.cancel()
            val newJob =
                viewModelScope.launch(context = ioDispatcher, start = CoroutineStart.LAZY) {
                    store.rematerializeKeywordMutations(
                        targetWinningRuleIds = winningRuleIdsSnapshot,
                        targetKeywordSpecs = keywordSpecsSnapshot,
                    )
                    val shouldRefresh =
                        synchronized(keywordRematerializationLock) {
                            if (keywordRematerializationGeneration == generation) {
                                pendingKeywordWinningRuleIds.clear()
                                pendingKeywordSpecsByRuleId.clear()
                                true
                            } else {
                                false
                            }
                        }
                    if (shouldRefresh) {
                        backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
                    }
                }
            keywordRematerializationJob = newJob
            jobToStart = newJob
        }
        jobToStart.start()
    }

    internal suspend fun awaitPendingKeywordRematerialization() {
        while (true) {
            val activeJob = synchronized(keywordRematerializationLock) { keywordRematerializationJob } ?: return
            activeJob.join()
            val nextJob = synchronized(keywordRematerializationLock) { keywordRematerializationJob }
            if (nextJob === activeJob) return
        }
    }

    private fun syncSmartSortingState(
        nextState: SmartSortingEditorUiState,
        snackbarEvent: SettingsSnackbarEvent? = null,
        updateSnackbar: Boolean = false,
    ) {
        _uiState.update { current ->
            current.copy(
                smartSortingEditorState = nextState,
                customFolderEditor = nextState.customFolderEditor,
                snackbarEvent = if (updateSnackbar) snackbarEvent else current.snackbarEvent,
            )
        }
    }

    fun onToggleSmartSortingExpanded(expanded: Boolean) {
        syncSmartSortingState(smartSortingStateController.setManagerExpanded(expanded))
    }

    fun onUpdateCustomFolderDraft(draft: CustomFolderEditorDraft) {
        syncSmartSortingState(smartSortingStateController.updateCustomFolderDraft(draft))
    }

    fun onOpenEditMoveRule(rule: SavedMoveRuleSummary) {
        syncSmartSortingState(smartSortingStateController.openEditMoveRule(rule))
    }

    fun onUpdateMoveRuleDraft(draft: MoveRuleEditorDraft) {
        syncSmartSortingState(smartSortingStateController.updateMoveRuleDraft(draft))
    }

    fun onDismissMoveRuleEditor() {
        syncSmartSortingState(smartSortingStateController.dismissMoveRuleEditor())
    }

    fun onOpenCreateKeywordRule() {
        syncSmartSortingState(smartSortingStateController.openCreateKeywordRule())
    }

    fun onOpenEditKeywordRule(rule: SavedKeywordRuleSummary) {
        syncSmartSortingState(smartSortingStateController.openEditKeywordRule(rule))
    }

    fun onUpdateKeywordRuleDraft(draft: KeywordRuleEditorDraft) {
        syncSmartSortingState(smartSortingStateController.updateKeywordRuleDraft(draft))
    }

    fun onDismissKeywordRuleEditor() {
        syncSmartSortingState(smartSortingStateController.dismissKeywordRuleEditor())
    }

    fun onRequestDeleteMoveRule(ruleId: String) {
        syncSmartSortingState(smartSortingStateController.requestDeleteMoveRule(ruleId))
    }

    fun onDismissDeleteMoveRule() {
        syncSmartSortingState(smartSortingStateController.dismissDeleteMoveRule())
    }

    fun onRequestDeleteKeywordRule(ruleId: String) {
        syncSmartSortingState(smartSortingStateController.requestDeleteKeywordRule(ruleId))
    }

    fun onDismissDeleteKeywordRule() {
        syncSmartSortingState(smartSortingStateController.dismissDeleteKeywordRule())
    }

    fun onRequestDeleteFolder(folderId: String) {
        syncSmartSortingState(smartSortingStateController.requestDeleteFolder(folderId))
    }

    fun onDismissDeleteFolder() {
        syncSmartSortingState(smartSortingStateController.dismissDeleteFolder())
    }

    fun onOpenCreateCustomFolderDialog() {
        syncSmartSortingState(smartSortingStateController.openCreateCustomFolder())
    }

    fun onOpenEditCustomFolderDialog(folder: CustomFolderSummary) {
        syncSmartSortingState(smartSortingStateController.openEditCustomFolder(folder))
    }

    fun onDismissCustomFolderDialog() {
        syncSmartSortingState(smartSortingStateController.dismissCustomFolderDialog())
    }

    fun onClearCustomFolderEditorError() {
        syncSmartSortingState(smartSortingStateController.clearCustomFolderError())
    }

    fun onCreateCustomFolder(
        folderName: String,
        iconKey: String? = null,
        accentColorKey: String? = null,
    ) {
        if (_uiState.value.customFolderEditor?.isSaving == true) return
        val trimmed = folderName.trim()
        if (trimmed.isEmpty()) {
            val emptyMessage = context.getString(R.string.settings_status_folder_name_empty)
            val next = smartSortingStateController.setCustomFolderSaveResultError(emptyMessage)
            syncSmartSortingState(
                nextState = next,
                snackbarEvent = newSnackbarEvent(emptyMessage),
                updateSnackbar = true,
            )
            return
        }
        val normalized = trimmed.lowercase(Locale.ROOT)
        val normalizedIconKey = iconKey?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedAccentKey = accentColorKey?.trim()?.takeIf { it.isNotEmpty() }
        markCustomFolderEditorSaving()
        viewModelScope.launch {
            runCatching {
                if (isDuplicateCustomFolderName(normalized = normalized, excludeFolderId = null)) {
                    return@runCatching false
                }
                persistCreatedCustomFolder(
                    displayName = trimmed,
                    normalizedName = normalized,
                    iconKey = normalizedIconKey,
                    accentColorKey = normalizedAccentKey,
                )
                true
            }.onSuccess { created ->
                if (!created) {
                    recordDuplicateCustomFolderError(trimmed)
                } else {
                    val next = smartSortingStateController.dismissCustomFolderDialog(force = true)
                    syncSmartSortingState(
                        nextState = next,
                        snackbarEvent =
                            newSnackbarEvent(
                                context.getString(R.string.settings_status_folder_created_format, trimmed),
                            ),
                        updateSnackbar = true,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordCustomFolderSaveFailure()
            }
        }
    }

    private suspend fun isDuplicateCustomFolderName(
        normalized: String,
        excludeFolderId: String?,
    ): Boolean {
        val duplicateInState =
            _uiState.value.customFolders.any { other ->
                other.folderId != excludeFolderId &&
                    other.displayName.trim().lowercase(Locale.ROOT) == normalized
            }
        val conflictingInDao =
            customFolderDao?.let { dao ->
                withContext(ioDispatcher) { dao.getByNormalizedName(normalized) }
            }
        val duplicateInDao =
            conflictingInDao != null && conflictingInDao.folderId != excludeFolderId
        return duplicateInState || duplicateInDao
    }

    private fun markCustomFolderEditorSaving() {
        syncSmartSortingState(smartSortingStateController.markCustomFolderSaving())
    }

    private fun recordDuplicateCustomFolderError(displayName: String) {
        val duplicateMessage =
            context.getString(R.string.settings_status_folder_duplicate_format, displayName)
        val next = smartSortingStateController.setCustomFolderSaveResultError(duplicateMessage)
        syncSmartSortingState(
            nextState = next,
            snackbarEvent = newSnackbarEvent(duplicateMessage),
            updateSnackbar = true,
        )
    }

    private fun recordCustomFolderSaveFailure() {
        val failureMessage = context.getString(R.string.settings_status_folder_save_failed)
        val hadEditor = smartSortingStateController.state.customFolderEditor != null
        val next = smartSortingStateController.setCustomFolderSaveResultError(failureMessage)
        syncSmartSortingState(
            nextState = next,
            snackbarEvent = if (!hadEditor) newSnackbarEvent(failureMessage) else _uiState.value.snackbarEvent,
            updateSnackbar = !hadEditor,
        )
    }

    private suspend fun persistCreatedCustomFolder(
        displayName: String,
        normalizedName: String,
        iconKey: String?,
        accentColorKey: String?,
    ) {
        val now = System.currentTimeMillis()
        val newId = "folder_${UUID.randomUUID().toString().take(8)}"
        if (customFolderDao != null) {
            withContext(ioDispatcher) {
                val nextSortOrder =
                    (customFolderDao.getAllFolders().maxOfOrNull { it.sortOrder } ?: -1) + 1
                customFolderDao.upsertFolder(
                    CustomFolderEntity(
                        folderId = newId,
                        displayName = displayName,
                        normalizedName = normalizedName,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        iconKey = iconKey,
                        accentColorKey = accentColorKey,
                        sortOrder = nextSortOrder,
                    ),
                )
            }
        } else {
            _uiState.update { current ->
                val nextSortOrder = (current.customFolders.maxOfOrNull { it.sortOrder } ?: -1) + 1
                current.copy(
                    customFolders =
                        current.customFolders +
                            CustomFolderSummary(
                                folderId = newId,
                                displayName = displayName,
                                iconKey = iconKey,
                                accentColorKey = accentColorKey,
                                sortOrder = nextSortOrder,
                            ),
                )
            }
        }
    }

    fun onOpenBatteryOptimizationSettingsClicked() {
        _effects.trySend(SettingsEffect.OpenBatteryOptimizationSettings)
    }

    fun onBatteryOptimizationSettingsUnavailable() {
        _uiState.update {
            it.copy(
                snackbarEvent =
                    newSnackbarEvent(context.getString(R.string.settings_status_battery_settings_unavailable)),
            )
        }
    }

    fun onAddQuickReply(rawText: String) {
        applyQuickReplyMutation(
            successMessageRes = R.string.settings_status_quick_reply_added,
            failureMessageRes = DesignSystemR.string.quick_reply_persistence_error_add,
            retryAction = { onAddQuickReply(rawText) },
        ) {
            if (customQuickRepliesStore != null) {
                withContext(ioDispatcher) { customQuickRepliesStore.addTemplate(rawText) }
            } else {
                CustomQuickRepliesStore.validateAndAdd(_uiState.value.quickReplyTemplates, rawText)
            }
        }
    }

    fun onEditQuickReply(
        index: Int,
        newText: String,
    ) {
        applyQuickReplyMutation(
            successMessageRes = R.string.settings_status_quick_reply_updated,
            failureMessageRes = DesignSystemR.string.quick_reply_persistence_error_edit,
            retryAction = { onEditQuickReply(index = index, newText = newText) },
        ) {
            if (customQuickRepliesStore != null) {
                withContext(ioDispatcher) { customQuickRepliesStore.updateTemplate(index = index, rawText = newText) }
            } else {
                CustomQuickRepliesStore.validateAndUpdate(_uiState.value.quickReplyTemplates, index, newText)
            }
        }
    }

    private fun applyQuickReplyMutation(
        @StringRes successMessageRes: Int,
        @StringRes failureMessageRes: Int,
        retryAction: () -> Unit,
        mutate: suspend () -> CustomQuickReplyMutationResult,
    ) {
        viewModelScope.launch {
            runCatching {
                mutate()
            }.onSuccess { result ->
                lastFailedQuickReplyMutation = null
                val feedbackMessage =
                    when (result.error) {
                        null -> context.getString(successMessageRes)
                        CustomQuickReplyValidationError.EMPTY ->
                            context.getString(R.string.settings_status_quick_reply_empty)
                        CustomQuickReplyValidationError.DUPLICATE ->
                            context.getString(R.string.settings_status_quick_reply_duplicate)
                        CustomQuickReplyValidationError.TOO_LONG ->
                            context.getString(
                                R.string.settings_status_quick_reply_too_long_format,
                                CustomQuickRepliesStore.MAX_TEMPLATE_LENGTH,
                            )
                        CustomQuickReplyValidationError.LIMIT_REACHED ->
                            context.getString(
                                R.string.settings_status_quick_reply_limit_reached_format,
                                CustomQuickRepliesStore.MAX_TEMPLATES_COUNT,
                            )
                        CustomQuickReplyValidationError.INVALID_INDEX -> null
                    }
                _uiState.update { current ->
                    current.copy(
                        quickReplyTemplates = result.templates,
                        quickReplyErrorMessage = null,
                        snackbarEvent = feedbackMessage?.let(::newSnackbarEvent) ?: current.snackbarEvent,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordQuickReplyPersistenceFailure(
                    failureMessageRes = failureMessageRes,
                    retryAction = retryAction,
                )
            }
        }
    }

    fun onDeleteQuickReply(index: Int) {
        viewModelScope.launch {
            runCatching {
                if (customQuickRepliesStore != null) {
                    withContext(ioDispatcher) { customQuickRepliesStore.deleteTemplate(index) }
                } else {
                    _uiState.value.quickReplyTemplates.filterIndexed { i, _ -> i != index }
                }
            }.onSuccess { updated ->
                lastFailedQuickReplyMutation = null
                _uiState.update {
                    it.copy(
                        quickReplyTemplates = updated,
                        quickReplyErrorMessage = null,
                        snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_quick_reply_deleted)),
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordQuickReplyPersistenceFailure(
                    failureMessageRes = DesignSystemR.string.quick_reply_persistence_error_delete,
                    retryAction = { onDeleteQuickReply(index) },
                )
            }
        }
    }

    fun onReorderQuickReply(
        fromIndex: Int,
        toIndex: Int,
    ) {
        viewModelScope.launch {
            runCatching {
                if (customQuickRepliesStore != null) {
                    withContext(ioDispatcher) {
                        customQuickRepliesStore.reorderTemplate(fromIndex = fromIndex, toIndex = toIndex)
                    }
                } else {
                    CustomQuickRepliesStore.validateAndReorder(
                        _uiState.value.quickReplyTemplates,
                        fromIndex,
                        toIndex,
                    )
                }
            }.onSuccess { result ->
                lastFailedQuickReplyMutation = null
                _uiState.update { current ->
                    current.copy(
                        quickReplyTemplates = if (result.isSuccess) result.templates else current.quickReplyTemplates,
                        quickReplyErrorMessage = null,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordQuickReplyPersistenceFailure(
                    failureMessageRes = DesignSystemR.string.quick_reply_persistence_error_reorder,
                    retryAction = { onReorderQuickReply(fromIndex = fromIndex, toIndex = toIndex) },
                )
            }
        }
    }

    fun onResetQuickRepliesToDefaults() {
        viewModelScope.launch {
            runCatching {
                if (customQuickRepliesStore != null) {
                    withContext(ioDispatcher) { customQuickRepliesStore.resetToDefaults() }
                } else {
                    QuickReplyDefaults.DEFAULT_TEMPLATES
                }
            }.onSuccess { defaults ->
                lastFailedQuickReplyMutation = null
                _uiState.update {
                    it.copy(
                        quickReplyTemplates = defaults,
                        quickReplyErrorMessage = null,
                        snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_quick_replies_reset)),
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordQuickReplyPersistenceFailure(
                    failureMessageRes = DesignSystemR.string.quick_reply_persistence_error_reset,
                    retryAction = { onResetQuickRepliesToDefaults() },
                )
            }
        }
    }

    fun onRetryQuickReplyMutation() {
        val action = lastFailedQuickReplyMutation ?: return
        action()
    }

    fun onDismissQuickReplyError() {
        lastFailedQuickReplyMutation = null
        _uiState.update { current ->
            if (current.quickReplyErrorMessage == null) {
                current
            } else {
                current.copy(quickReplyErrorMessage = null)
            }
        }
    }

    private fun recordQuickReplyPersistenceFailure(
        @StringRes failureMessageRes: Int,
        retryAction: () -> Unit,
    ) {
        lastFailedQuickReplyMutation = retryAction
        val errorMessage = context.getString(failureMessageRes)
        val retryLabel = context.getString(DesignSystemR.string.quick_reply_manager_retry_cta)
        _uiState.update { current ->
            current.copy(
                quickReplyErrorMessage = errorMessage,
                snackbarEvent =
                    newSnackbarEvent(
                        message = errorMessage,
                        actionLabel = retryLabel,
                        onAction = ::onRetryQuickReplyMutation,
                    ),
            )
        }
    }

    fun onDeleteCustomFolder(
        folderId: String,
        folderName: String,
    ) {
        viewModelScope.launch {
            if (scopedInboxRepository != null) {
                scopedInboxRepository.deleteCustomFolderAndRules(
                    folderId = folderId,
                    folderDisplayName = folderName,
                )
            } else {
                customFolderDao?.deleteFolderById(folderId)
                keywordSortingRulesStore?.deleteRulesByCustomFolderName(folderName)
            }
            backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
            _uiState.update {
                it.copy(snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_folder_deleted)))
            }
        }
    }

    fun onRenameCustomFolder(
        oldName: String,
        newName: String,
    ) {
        if (_uiState.value.customFolderEditor?.isSaving == true) return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            recordEmptyEditCustomFolderError()
            return
        }
        markCustomFolderEditorSaving()
        viewModelScope.launch {
            val normalizedOld = oldName.trim().lowercase(Locale.ROOT)
            val normalizedNew = trimmed.lowercase(Locale.ROOT)
            runCatching {
                val dao = customFolderDao ?: return@runCatching CustomFolderRenameOutcome.NOT_FOUND
                val existing =
                    withContext(ioDispatcher) { dao.getByNormalizedName(normalizedOld) }
                        ?: return@runCatching CustomFolderRenameOutcome.NOT_FOUND
                if (isDuplicateCustomFolderName(normalized = normalizedNew, excludeFolderId = existing.folderId)) {
                    return@runCatching CustomFolderRenameOutcome.DUPLICATE
                }
                withContext(ioDispatcher) {
                    if (scopedInboxRepository != null) {
                        scopedInboxRepository.renameCustomFolderAndRules(
                            folder = existing,
                            newDisplayName = trimmed,
                        )
                    } else {
                        dao.upsertFolder(
                            existing.copy(
                                displayName = trimmed,
                                normalizedName = normalizedNew,
                                updatedAtEpochMillis = System.currentTimeMillis(),
                            ),
                        )
                        keywordSortingRulesStore?.renameCustomFolder(
                            oldFolderName = existing.displayName,
                            newFolderName = trimmed,
                        )
                    }
                }
                backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
                CustomFolderRenameOutcome.RENAMED
            }.onSuccess { outcome ->
                handleCustomFolderRenameOutcome(outcome = outcome, trimmedName = trimmed)
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordCustomFolderSaveFailure()
            }
        }
    }

    private fun handleCustomFolderRenameOutcome(
        outcome: CustomFolderRenameOutcome,
        trimmedName: String,
    ) {
        when (outcome) {
            CustomFolderRenameOutcome.NOT_FOUND ->
                syncSmartSortingState(
                    smartSortingStateController.setCustomFolderSaveResultError(
                        smartSortingStateController.state.customFolderEditor?.errorMessage,
                    ),
                )
            CustomFolderRenameOutcome.DUPLICATE -> recordDuplicateCustomFolderError(trimmedName)
            CustomFolderRenameOutcome.RENAMED -> {
                val next = smartSortingStateController.dismissCustomFolderDialog(force = true)
                syncSmartSortingState(
                    nextState = next,
                    snackbarEvent =
                        newSnackbarEvent(
                            context.getString(R.string.settings_status_folder_renamed_format, trimmedName),
                        ),
                    updateSnackbar = true,
                )
            }
        }
    }

    private fun recordEmptyEditCustomFolderError() {
        val emptyMessage = context.getString(R.string.settings_smart_sorting_rename_empty_error)
        syncSmartSortingState(smartSortingStateController.setCustomFolderSaveResultError(emptyMessage))
    }

    fun onUpdateCustomFolder(
        folderId: String,
        oldName: String,
        newName: String,
        iconKey: String?,
        accentColorKey: String?,
    ) {
        if (_uiState.value.customFolderEditor?.isSaving == true) return
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) {
            recordEmptyEditCustomFolderError()
            return
        }
        val normalizedIconKey = iconKey?.trim()?.takeIf { it.isNotEmpty() }
        val normalizedAccentKey = accentColorKey?.trim()?.takeIf { it.isNotEmpty() }
        markCustomFolderEditorSaving()
        viewModelScope.launch {
            val normalizedOld = oldName.trim().lowercase(Locale.ROOT)
            val normalizedNew = trimmed.lowercase(Locale.ROOT)
            runCatching {
                val existing =
                    customFolderDao?.let { dao ->
                        withContext(ioDispatcher) { dao.getByNormalizedName(normalizedOld) }
                    }
                val targetFolderId = existing?.folderId ?: folderId
                if (isDuplicateCustomFolderName(normalized = normalizedNew, excludeFolderId = targetFolderId)) {
                    return@runCatching false
                }
                persistUpdatedCustomFolder(
                    folderId = folderId,
                    existing = existing,
                    newDisplayName = trimmed,
                    normalizedNew = normalizedNew,
                    iconKey = normalizedIconKey,
                    accentColorKey = normalizedAccentKey,
                )
                true
            }.onSuccess { updated ->
                if (!updated) {
                    recordDuplicateCustomFolderError(trimmed)
                } else {
                    val statusMessage =
                        if (trimmed != oldName) {
                            context.getString(R.string.settings_status_folder_renamed_format, trimmed)
                        } else {
                            context.getString(R.string.settings_custom_folder_updated_format, trimmed)
                        }
                    val next = smartSortingStateController.dismissCustomFolderDialog(force = true)
                    syncSmartSortingState(
                        nextState = next,
                        snackbarEvent = newSnackbarEvent(statusMessage),
                        updateSnackbar = true,
                    )
                }
            }.onFailure { throwable ->
                if (throwable is CancellationException) throw throwable
                recordCustomFolderSaveFailure()
            }
        }
    }

    private suspend fun persistUpdatedCustomFolder(
        folderId: String,
        existing: CustomFolderEntity?,
        newDisplayName: String,
        normalizedNew: String,
        iconKey: String?,
        accentColorKey: String?,
    ) {
        val dao = customFolderDao
        if (dao != null && existing != null) {
            val styledExisting = existing.copy(iconKey = iconKey, accentColorKey = accentColorKey)
            withContext(ioDispatcher) {
                if (scopedInboxRepository != null && newDisplayName != existing.displayName) {
                    scopedInboxRepository.renameCustomFolderAndRules(
                        folder = styledExisting,
                        newDisplayName = newDisplayName,
                    )
                } else {
                    dao.upsertFolder(
                        styledExisting.copy(
                            displayName = newDisplayName,
                            normalizedName = normalizedNew,
                            updatedAtEpochMillis = System.currentTimeMillis(),
                        ),
                    )
                    if (newDisplayName != existing.displayName) {
                        keywordSortingRulesStore?.renameCustomFolder(
                            oldFolderName = existing.displayName,
                            newFolderName = newDisplayName,
                        )
                    }
                }
            }
            backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
            return
        }
        _uiState.update { current ->
            current.copy(
                customFolders =
                    current.customFolders.map { summary ->
                        if (summary.folderId == folderId) {
                            summary.copy(
                                displayName = newDisplayName,
                                iconKey = iconKey,
                                accentColorKey = accentColorKey,
                            )
                        } else {
                            summary
                        }
                    },
            )
        }
    }

    private enum class CustomFolderRenameOutcome {
        NOT_FOUND,
        DUPLICATE,
        RENAMED,
    }

    fun onMoveCustomFolder(
        folderId: String,
        moveUp: Boolean,
    ) {
        viewModelScope.launch {
            val dao = customFolderDao
            if (dao != null) {
                val current = dao.getAllFolders()
                val index = current.indexOfFirst { it.folderId == folderId }
                val targetIndex = if (moveUp) index - 1 else index + 1
                if (index < 0 || targetIndex !in current.indices) return@launch
                val reorderedIds = current.map { it.folderId }.toMutableList()
                val moved = reorderedIds.removeAt(index)
                reorderedIds.add(targetIndex, moved)
                dao.updateSortOrders(
                    orderedFolderIds = reorderedIds,
                    updatedAtEpochMillis = System.currentTimeMillis(),
                )
            } else {
                _uiState.update { state ->
                    val current = state.customFolders
                    val index = current.indexOfFirst { it.folderId == folderId }
                    val targetIndex = if (moveUp) index - 1 else index + 1
                    if (index < 0 || targetIndex !in current.indices) return@update state
                    val mutable = current.toMutableList()
                    val moved = mutable.removeAt(index)
                    mutable.add(targetIndex, moved)
                    state.copy(
                        customFolders =
                            mutable.mapIndexed { order, summary -> summary.copy(sortOrder = order) },
                    )
                }
            }
        }
    }

    fun onResortAllMessages() {
        backgroundInboxSorter.invalidateAndRefreshIfAuthorized()
        _uiState.update {
            it.copy(snackbarEvent = newSnackbarEvent(context.getString(R.string.settings_status_resorting_inbox)))
        }
    }

    fun onToggleAwayModeEnabled(enabled: Boolean) {
        val current = _uiState.value.awayModeSettings
        if (enabled && !current.carrierCostAcknowledged) return
        val nowMillis = awayModeClockMillis()
        val hadStalePastExpiry = enabled && current.isExpiredAt(nowMillis)
        val validExpiresAt = if (enabled) current.expiresAtEpochMillis?.takeIf { it > nowMillis } else null
        val updated =
            if (enabled) {
                current.copy(isEnabled = true, expiresAtEpochMillis = validExpiresAt)
            } else {
                current.copy(isEnabled = false, expiresAtEpochMillis = null)
            }
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent = newSnackbarEvent(awayModeStatusMessage(updated)),
            )
        }
        syncAwayModeStatusAndExpiration(updated, nowMillis)
        viewModelScope.launch(ioDispatcher) {
            if (enabled) {
                if (hadStalePastExpiry) {
                    awayModePreferencesStore?.setExpiresAtEpochMillis(null, nowMillis)
                }
                awayModePreferencesStore?.setEnabled(true, nowMillis)
            } else {
                awayModePreferencesStore?.deactivateAwayMode(nowMillis)
            }
        }
    }

    fun onConfirmAwayModeCarrierCostAndEnable() {
        val current = _uiState.value.awayModeSettings
        val nowMillis = awayModeClockMillis()
        val hadStalePastExpiry = current.isExpiredAt(nowMillis)
        val validExpiresAt = current.expiresAtEpochMillis?.takeIf { it > nowMillis }
        val updated =
            current.copy(
                carrierCostAcknowledged = true,
                isEnabled = true,
                expiresAtEpochMillis = validExpiresAt,
            )
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent = newSnackbarEvent(awayModeStatusMessage(updated)),
            )
        }
        syncAwayModeStatusAndExpiration(updated, nowMillis)
        viewModelScope.launch(ioDispatcher) {
            if (hadStalePastExpiry) {
                awayModePreferencesStore?.setExpiresAtEpochMillis(null, nowMillis)
            }
            awayModePreferencesStore?.setCarrierCostAcknowledged(true, nowMillis)
            awayModePreferencesStore?.setEnabled(true, nowMillis)
        }
    }

    fun onSelectAwayModePreset(preset: AwayModePreset) {
        val updated = _uiState.value.awayModeSettings.copy(activePreset = preset)
        _uiState.update { it.copy(awayModeSettings = updated) }
        if (updated.isEnabled) {
            awayModeStatusNotifier?.showOrUpdate(updated)
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setActivePreset(preset)
        }
    }

    fun onSaveAwayModePresetMessage(
        preset: AwayModePreset,
        message: String,
    ) {
        val cleaned = message.trim().take(AwayModeSettings.MAX_REPLY_MESSAGE_LENGTH)
        val effective = cleaned.ifEmpty { preset.defaultReplyText }
        val updatedMessages =
            _uiState.value.awayModeSettings.presetMessages.toMutableMap().apply {
                put(preset, effective)
            }
        val updated = _uiState.value.awayModeSettings.copy(presetMessages = updatedMessages)
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent =
                    newSnackbarEvent(context.getString(R.string.settings_status_auto_reply_message_saved)),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setPresetMessage(preset, effective)
        }
    }

    fun onSetAwayModeExpiryDurationMinutes(durationMinutes: Int?) {
        val nowMillis = awayModeClockMillis()
        val expiresAt = durationMinutes?.takeIf { it > 0 }?.let { nowMillis + it * 60_000L }
        val updated = _uiState.value.awayModeSettings.copy(expiresAtEpochMillis = expiresAt)
        _uiState.update { it.copy(awayModeSettings = updated) }
        if (updated.isEnabled) {
            syncAwayModeStatusAndExpiration(updated, nowMillis)
        } else {
            awayModeExpirationScheduler?.cancelExpiration()
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setExpiresAtEpochMillis(expiresAt, nowMillis)
        }
    }

    private fun reconcileObservedAwayModeSettings(
        awaySettings: AwayModeSettings,
        nowMillis: Long,
    ): AwayModeSettings =
        when {
            awaySettings.isEnabled && awaySettings.isExpiredAt(nowMillis) -> {
                viewModelScope.launch(ioDispatcher) {
                    awayModePreferencesStore?.deactivateAwayMode(nowMillis)
                }
                awaySettings.copy(isEnabled = false, expiresAtEpochMillis = null)
            }

            !awaySettings.isEnabled && awaySettings.isExpiredAt(nowMillis) -> {
                viewModelScope.launch(ioDispatcher) {
                    awayModePreferencesStore?.setExpiresAtEpochMillis(null, nowMillis)
                }
                awaySettings.copy(expiresAtEpochMillis = null)
            }

            else -> awaySettings
        }

    private fun syncAwayModeStatusAndExpiration(
        settings: AwayModeSettings,
        nowMillis: Long,
    ) {
        val activation = settings.resolveActiveActivation(nowMillis)
        if (activation != null) {
            awayModeStatusNotifier?.showOrUpdate(settings, nowMillis)
        } else {
            awayModeStatusNotifier?.cancel()
        }
        val futureExpiry = activation?.nextExpirationEpochMillis?.takeIf { it > nowMillis }
        if (futureExpiry != null) {
            awayModeExpirationScheduler?.scheduleExpiration(futureExpiry, nowMillis)
        } else {
            awayModeExpirationScheduler?.cancelExpiration()
        }
    }

    fun onSelectAwayModeAudienceScope(scope: AwayModeAudienceScope) {
        val updated = _uiState.value.awayModeSettings.copy(audienceScope = scope)
        _uiState.update { it.copy(awayModeSettings = updated) }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setAudienceScope(scope)
        }
    }

    fun onAddAwayModeDoNotReplyExclusion(rawAddress: String): AwayModeExclusionAddOutcome {
        val current = _uiState.value.awayModeSettings
        val validation = validateAwayModeExclusionInput(rawAddress, current.doNotReplyExclusions)
        if (validation.outcome != AwayModeExclusionAddOutcome.ADDED || validation.normalizedEntry == null) {
            return validation.outcome
        }
        val updatedList = current.doNotReplyExclusions + validation.normalizedEntry
        val updated = current.copy(doNotReplyExclusions = updatedList)
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent =
                    newSnackbarEvent(context.getString(R.string.settings_status_auto_reply_exclusion_added)),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.addDoNotReplyExclusion(validation.normalizedEntry)
        }
        return AwayModeExclusionAddOutcome.ADDED
    }

    fun onRemoveAwayModeDoNotReplyExclusion(entry: String) {
        val normalized = AwayModePreferencesStore.normalizeExclusionEntry(entry) ?: entry.trim()
        if (isVaultLockedForSenderMetadata()) {
            viewModelScope.launch {
                val blocked =
                    isSenderMutationBlockedByVaultLock(entry) ||
                        (normalized != entry && isSenderMutationBlockedByVaultLock(normalized))
                if (blocked) return@launch
                applyRemoveAwayModeDoNotReplyExclusion(entry = entry, normalized = normalized)
            }
            return
        }
        applyRemoveAwayModeDoNotReplyExclusion(entry = entry, normalized = normalized)
    }

    private fun applyRemoveAwayModeDoNotReplyExclusion(
        entry: String,
        normalized: String,
    ) {
        val updatedList =
            _uiState.value.awayModeSettings.doNotReplyExclusions
                .filterNot { it == entry || it == normalized }
        val updated = _uiState.value.awayModeSettings.copy(doNotReplyExclusions = updatedList)
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent =
                    newSnackbarEvent(context.getString(R.string.settings_status_auto_reply_exclusion_removed)),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.removeDoNotReplyExclusion(entry)
        }
    }

    fun onPickedAwayModeExclusionContactUri(contactUri: Uri?) {
        if (contactUri == null) return
        viewModelScope.launch {
            val resolver = contactsResolver
            val matches =
                withContext(ioDispatcher) {
                    resolver?.resolveContactFromPickedUri(contactUri).orEmpty()
                }
            when {
                matches.isEmpty() -> {
                    if (resolver != null && !resolver.hasReadContactsPermission()) {
                        pendingAwayModeContactUriAfterPermission = contactUri
                        onRequestContactsPermissionClicked()
                    } else {
                        _uiState.update {
                            it.copy(
                                awayModeMultiNumberChoices = emptyList(),
                                snackbarEvent =
                                    newSnackbarEvent(
                                        context.getString(R.string.settings_auto_reply_contact_no_phone_number),
                                    ),
                            )
                        }
                    }
                }

                matches.size == 1 -> {
                    pendingAwayModeContactUriAfterPermission = null
                    addPickedAwayModeExclusion(matches.first().phoneNumber)
                }

                else -> {
                    pendingAwayModeContactUriAfterPermission = null
                    _uiState.update { it.copy(awayModeMultiNumberChoices = matches) }
                }
            }
        }
    }

    fun onSelectAwayModeMultiNumberContact(contact: ContactSummary) {
        addPickedAwayModeExclusion(contact.phoneNumber)
    }

    private fun addPickedAwayModeExclusion(phoneNumber: String) {
        _uiState.update { it.copy(awayModeMultiNumberChoices = emptyList()) }
        when (onAddAwayModeDoNotReplyExclusion(phoneNumber)) {
            AwayModeExclusionAddOutcome.ADDED -> Unit
            AwayModeExclusionAddOutcome.DUPLICATE -> {
                _uiState.update {
                    it.copy(
                        snackbarEvent =
                            newSnackbarEvent(
                                context.getString(R.string.settings_status_auto_reply_exclusion_duplicate),
                            ),
                    )
                }
            }
            AwayModeExclusionAddOutcome.INVALID -> {
                _uiState.update {
                    it.copy(
                        snackbarEvent =
                            newSnackbarEvent(
                                context.getString(R.string.settings_auto_reply_contact_no_phone_number),
                            ),
                    )
                }
            }
        }
    }

    fun onDismissAwayModeMultiNumberContactDialog() {
        _uiState.update { it.copy(awayModeMultiNumberChoices = emptyList()) }
    }

    fun onAwayModePickedExclusionEventConsumed(eventId: Long) {
        _uiState.update { current ->
            if (current.awayModePickedExclusionEvent?.id == eventId) {
                current.copy(awayModePickedExclusionEvent = null)
            } else {
                current
            }
        }
    }

    fun onAwayModeContactPickerUnavailable() {
        _uiState.update {
            it.copy(
                snackbarEvent =
                    newSnackbarEvent(
                        context.getString(R.string.settings_auto_reply_contact_picker_unavailable),
                    ),
            )
        }
    }

    fun onSelectAwayModeCooldownMinutes(minutes: Int) {
        val clamped = AwayModeSettings.clampCooldownMinutes(minutes)
        val updated = _uiState.value.awayModeSettings.copy(cooldownMinutes = clamped)
        _uiState.update { it.copy(awayModeSettings = updated) }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setCooldownMinutes(clamped)
        }
    }

    fun onToggleAwayModePauseWhileRoaming(enabled: Boolean) {
        val updated = _uiState.value.awayModeSettings.copy(pauseWhileRoaming = enabled)
        _uiState.update { it.copy(awayModeSettings = updated) }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setPauseWhileRoaming(enabled)
        }
    }

    fun onToggleAwayModeSimEnabled(
        subscriptionId: Int,
        enabled: Boolean,
    ) {
        val currentDisabled =
            _uiState.value.awayModeSettings.disabledSubscriptionIds
                .toMutableSet()
        if (enabled) {
            currentDisabled.remove(subscriptionId)
        } else {
            currentDisabled.add(subscriptionId)
        }
        val updated = _uiState.value.awayModeSettings.copy(disabledSubscriptionIds = currentDisabled)
        _uiState.update { it.copy(awayModeSettings = updated) }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.setSimEnabled(subscriptionId, enabled)
        }
    }

    fun onUpsertAwayModeScheduleRule(rule: AwayModeScheduleRule) {
        val current = _uiState.value.awayModeSettings
        if (rule.enabled && !current.carrierCostAcknowledged) return
        applyUpsertAwayModeScheduleRule(rule = rule, acknowledgeCarrierCost = false)
    }

    fun onConfirmAwayModeCarrierCostAndUpsertScheduleRule(rule: AwayModeScheduleRule) {
        applyUpsertAwayModeScheduleRule(rule = rule, acknowledgeCarrierCost = true)
    }

    private fun applyUpsertAwayModeScheduleRule(
        rule: AwayModeScheduleRule,
        acknowledgeCarrierCost: Boolean,
    ) {
        val current = _uiState.value.awayModeSettings
        val sanitizedId = rule.id.trim()
        if (sanitizedId.isEmpty() || rule.activeDays.isEmpty()) return
        val sanitized =
            rule.copy(
                id = sanitizedId,
                label = rule.label.trim().take(AwayModeSettings.MAX_SCHEDULE_RULE_LABEL_LENGTH),
                startMinutesOfDay = AwayModeScheduleRule.normalizeMinutesOfDay(rule.startMinutesOfDay),
                endMinutesOfDay = AwayModeScheduleRule.normalizeMinutesOfDay(rule.endMinutesOfDay),
            )
        val existingIndex = current.scheduleRules.indexOfFirst { it.id == sanitized.id }
        val updatedRules =
            when {
                existingIndex >= 0 -> current.scheduleRules.toMutableList().apply { set(existingIndex, sanitized) }
                current.scheduleRules.size < AwayModeSettings.MAX_SCHEDULE_RULES -> current.scheduleRules + sanitized
                else -> return
            }
        val updated =
            current.copy(
                carrierCostAcknowledged = current.carrierCostAcknowledged || acknowledgeCarrierCost,
                scheduleRules = updatedRules,
                schedulePausedUntilEpochMillis = if (sanitized.enabled) null else current.schedulePausedUntilEpochMillis,
            )
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent =
                    newSnackbarEvent(context.getString(R.string.settings_status_auto_reply_schedule_saved)),
            )
        }
        syncAwayModeStatusAndExpiration(updated, awayModeClockMillis())
        viewModelScope.launch(ioDispatcher) {
            if (acknowledgeCarrierCost) {
                awayModePreferencesStore?.setCarrierCostAcknowledged(true)
            }
            awayModePreferencesStore?.upsertScheduleRule(sanitized)
        }
    }

    fun onToggleAwayModeScheduleRuleEnabled(
        ruleId: String,
        enabled: Boolean,
    ) {
        val current = _uiState.value.awayModeSettings
        if (enabled && !current.carrierCostAcknowledged) return
        applyToggleAwayModeScheduleRule(ruleId = ruleId, enabled = enabled, acknowledgeCarrierCost = false)
    }

    fun onConfirmAwayModeCarrierCostAndEnableScheduleRule(ruleId: String) {
        applyToggleAwayModeScheduleRule(ruleId = ruleId, enabled = true, acknowledgeCarrierCost = true)
    }

    private fun applyToggleAwayModeScheduleRule(
        ruleId: String,
        enabled: Boolean,
        acknowledgeCarrierCost: Boolean,
    ) {
        val current = _uiState.value.awayModeSettings
        if (current.scheduleRules.none { it.id == ruleId }) return
        val updatedRules =
            current.scheduleRules.map { rule ->
                if (rule.id == ruleId) rule.copy(enabled = enabled) else rule
            }
        val updated =
            current.copy(
                carrierCostAcknowledged = current.carrierCostAcknowledged || acknowledgeCarrierCost,
                scheduleRules = updatedRules,
                schedulePausedUntilEpochMillis = if (enabled) null else current.schedulePausedUntilEpochMillis,
            )
        _uiState.update { it.copy(awayModeSettings = updated) }
        syncAwayModeStatusAndExpiration(updated, awayModeClockMillis())
        viewModelScope.launch(ioDispatcher) {
            if (acknowledgeCarrierCost) {
                awayModePreferencesStore?.setCarrierCostAcknowledged(true)
            }
            awayModePreferencesStore?.setScheduleRuleEnabled(ruleId, enabled)
        }
    }

    fun onDeleteAwayModeScheduleRule(ruleId: String) {
        val current = _uiState.value.awayModeSettings
        val removedIndex = current.scheduleRules.indexOfFirst { it.id == ruleId }
        if (removedIndex < 0) return
        val removedRule = current.scheduleRules[removedIndex]
        val updatedRules = current.scheduleRules.filterNot { it.id == ruleId }
        val updated = current.copy(scheduleRules = updatedRules)
        _uiState.update {
            it.copy(
                awayModeSettings = updated,
                snackbarEvent =
                    newSnackbarEvent(
                        message = context.getString(R.string.settings_status_auto_reply_schedule_deleted),
                        actionLabel = context.getString(R.string.vault_action_undo),
                        onAction = {
                            restoreDeletedAwayModeScheduleRule(
                                rule = removedRule,
                                originalIndex = removedIndex,
                            )
                        },
                    ),
            )
        }
        syncAwayModeStatusAndExpiration(updated, awayModeClockMillis())
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.deleteScheduleRule(ruleId)
        }
    }

    private fun restoreDeletedAwayModeScheduleRule(
        rule: AwayModeScheduleRule,
        originalIndex: Int,
    ) {
        val current = _uiState.value.awayModeSettings
        val withoutExisting = current.scheduleRules.filterNot { it.id == rule.id }
        if (withoutExisting.size >= AwayModeSettings.MAX_SCHEDULE_RULES) return
        val targetIndex = originalIndex.coerceIn(0, withoutExisting.size)
        val restoredRules =
            withoutExisting.toMutableList().apply {
                add(targetIndex, rule)
            }
        val restored = current.copy(scheduleRules = restoredRules)
        _uiState.update { it.copy(awayModeSettings = restored) }
        syncAwayModeStatusAndExpiration(restored, awayModeClockMillis())
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.restoreScheduleRule(rule = rule, index = originalIndex)
        }
    }

    fun onClearAwayModeReplyLog() {
        if (isVaultLockedForSenderMetadata()) {
            clearPublicAwayModeReplyLogWhileVaultLocked()
            return
        }
        val previousLog = _uiState.value.awayModeReplyLog
        if (previousLog.isEmpty()) return
        _uiState.update {
            it.copy(
                awayModeReplyLog = emptyList(),
                snackbarEvent =
                    newSnackbarEvent(
                        message = context.getString(R.string.settings_status_auto_reply_log_cleared),
                        actionLabel = context.getString(R.string.vault_action_undo),
                        onAction = { restoreClearedAwayModeReplyLog(previousLog) },
                    ),
            )
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.clearReplyLog()
        }
    }

    private fun clearPublicAwayModeReplyLogWhileVaultLocked() {
        val store = awayModePreferencesStore ?: return
        val resolver = vaultMembershipResolver ?: return
        viewModelScope.launch {
            val publicEntries =
                withContext(ioDispatcher) {
                    val snapshot = loadVaultMembershipSnapshotOrNull(resolver) ?: return@withContext null
                    val persisted = store.loadReplyLog()
                    val (vaultedEntries, nonVaultedEntries) =
                        persisted.partition { entry ->
                            snapshot.isVaulted(threadId = null, address = entry.normalizedSender)
                        }
                    if (nonVaultedEntries.isEmpty()) {
                        return@withContext emptyList()
                    }
                    store.clearReplyLog()
                    if (vaultedEntries.isNotEmpty()) {
                        store.restoreReplyLog(vaultedEntries)
                    }
                    nonVaultedEntries
                }
            if (publicEntries.isNullOrEmpty()) return@launch
            _uiState.update {
                it.copy(
                    awayModeReplyLog = emptyList(),
                    snackbarEvent =
                        newSnackbarEvent(
                            message = context.getString(R.string.settings_status_auto_reply_log_cleared),
                            actionLabel = context.getString(R.string.vault_action_undo),
                            onAction = { restoreClearedAwayModeReplyLog(publicEntries) },
                        ),
                )
            }
        }
    }

    private fun restoreClearedAwayModeReplyLog(previousEntries: List<AwayModeReplyLogEntry>) {
        if (previousEntries.isEmpty()) return
        if (isVaultLockedForSenderMetadata()) {
            val resolver = vaultMembershipResolver ?: return
            viewModelScope.launch {
                val allowedEntries =
                    withContext(ioDispatcher) {
                        val snapshot = loadVaultMembershipSnapshotOrNull(resolver) ?: return@withContext null
                        previousEntries.filterNot { entry ->
                            snapshot.isVaulted(threadId = null, address = entry.normalizedSender)
                        }
                    }
                if (allowedEntries.isNullOrEmpty()) return@launch
                applyRestoreClearedAwayModeReplyLog(allowedEntries)
            }
            return
        }
        applyRestoreClearedAwayModeReplyLog(previousEntries)
    }

    private fun applyRestoreClearedAwayModeReplyLog(entriesToRestore: List<AwayModeReplyLogEntry>) {
        _uiState.update { state ->
            val merged =
                (state.awayModeReplyLog + entriesToRestore)
                    .distinct()
                    .take(AwayModeSettings.MAX_REPLY_LOG_ENTRIES)
            state.copy(awayModeReplyLog = merged)
        }
        viewModelScope.launch(ioDispatcher) {
            awayModePreferencesStore?.restoreReplyLog(entriesToRestore)
        }
    }

    private fun awayModeStatusMessage(settings: AwayModeSettings): String =
        if (settings.isEnabled) {
            val presetLabel =
                when (settings.activePreset) {
                    AwayModePreset.DRIVING -> context.getString(R.string.settings_auto_reply_preset_driving)
                    AwayModePreset.MEETING -> context.getString(R.string.settings_auto_reply_preset_meeting)
                    AwayModePreset.VACATION -> context.getString(R.string.settings_auto_reply_preset_vacation)
                }
            context.getString(R.string.settings_status_auto_reply_enabled_format, presetLabel)
        } else {
            context.getString(R.string.settings_status_auto_reply_disabled)
        }

    fun buildRequestSmsRoleIntent() = smsRoleController.createRequestSmsRoleIntent()

    fun buildAppInfoSettingsIntent() = smsRoleController.createAppInfoSettingsIntent()

    fun buildRequestExactAlarmIntent() =
        exactAlarmCapability?.createRequestExactAlarmIntent()
            ?: smsRoleController.createAppInfoSettingsIntent()

    fun onOpenExactAlarmSettingsClicked() {
        _effects.trySend(SettingsEffect.OpenExactAlarmSettings)
    }

    fun onExactAlarmSettingsLaunchResult(result: ActivityLaunchResult) {
        if (!result.isSuccess) {
            _uiState.update {
                it.copy(
                    snackbarEvent =
                        newSnackbarEvent(
                            context.getString(R.string.settings_health_exact_alarm_settings_unavailable),
                        ),
                )
            }
        }
    }

    fun onRefreshSystemHealthClicked() {
        viewModelScope.launch(ioDispatcher) {
            refreshForegroundState(
                completionSnackbarMessage = context.getString(R.string.settings_health_status_refreshed),
            )
        }
    }

    private fun readCanScheduleExactAlarms(sdkInt: Int): Boolean {
        if (sdkInt < Build.VERSION_CODES.S) return true
        return runCatching {
            exactAlarmCapability?.canScheduleExactAlarms()
        }.getOrNull() ?: true
    }

    private fun readBackupHealthSnapshot(): BackupHealthSnapshot =
        runCatching {
            backupHealthProvider?.readBackupHealth()
        }.getOrNull() ?: BackupHealthSnapshot()

    private fun isFinanceLockedForParserTester(): Boolean {
        val manager = financeAuthSessionManager ?: return false
        val lockEnabled = manager.isFinanceLockEnabled.value || manager.hasPinStorageReadError.value
        return !manager.isAuthStateHydrated.value || (lockEnabled && !manager.isFinanceUnlocked.value)
    }

    fun onLoadSmsParserTesterData() {
        parserTesterLoadJob?.cancel()
        parserTesterLoadJob = null
        val locked = isFinanceLockedForParserTester()
        if (locked) {
            _uiState.update {
                it.copy(
                    isFinanceLockedForParserTester = true,
                    recentLocalSmsForParserTester = emptyList(),
                )
            }
            return
        }
        parserTesterLoadJob =
            viewModelScope.launch(ioDispatcher) {
                customSmsParserRuleRepository?.syncRulesIntoEngine()
                val recentSms =
                    passbookRepository
                        ?.getRecentMessagesSnapshot(MAX_PARSER_TESTER_RECENT_SMS)
                        .orEmpty()
                _uiState.update { current ->
                    if (isFinanceLockedForParserTester()) {
                        current.copy(
                            isFinanceLockedForParserTester = true,
                            recentLocalSmsForParserTester = emptyList(),
                        )
                    } else {
                        current.copy(
                            isFinanceLockedForParserTester = false,
                            recentLocalSmsForParserTester = recentSms,
                        )
                    }
                }
            }
    }

    suspend fun diagnoseSmsOffline(
        sender: String,
        body: String,
    ): SmsExtractionDiagnostic {
        val engine = passbookLedgerEngine ?: PassbookLedgerEngine()
        val isLocked = isFinanceLockedForParserTester()
        val now = System.currentTimeMillis()
        return withContext(defaultDispatcher) {
            if (isLocked) {
                engine.diagnoseSms(
                    sms =
                        PassbookSmsRecord(
                            smsId = "settings_tester_locked",
                            senderAddress = "",
                            body = "",
                            timestampEpochMillis = now,
                        ),
                    overrideCustomRules = emptyList(),
                )
            } else {
                engine.diagnoseSms(
                    sms =
                        PassbookSmsRecord(
                            smsId = "settings_tester",
                            senderAddress = sender,
                            body = body,
                            timestampEpochMillis = now,
                        ),
                )
            }
        }
    }

    fun onSaveCustomSmsRuleFromTester(
        rule: CustomSmsParserRule,
        onResult: (CustomSmsParserRuleSaveResult) -> Unit,
    ) {
        if (isFinanceLockedForParserTester()) return
        val ruleRepo = customSmsParserRuleRepository
        if (ruleRepo == null) {
            val sanitized = rule.sanitized()
            val error = sanitized.validate()
            if (error != null) {
                onResult(CustomSmsParserRuleSaveResult.Invalid(error))
            } else {
                passbookLedgerEngine?.setCustomSmsRules(listOf(sanitized))
                onResult(CustomSmsParserRuleSaveResult.Saved(sanitized))
            }
            return
        }
        viewModelScope.launch(ioDispatcher) {
            val result = ruleRepo.saveRule(rule)
            withContext(Dispatchers.Main.immediate) {
                onResult(result)
            }
        }
    }

    fun onOpenSmsParserTester() {
        _uiState.update { current ->
            current.copy(
                smsParserTester = current.smsParserTester.copy(isOpen = true),
            )
        }
        if (!isFinanceLockedForParserTester()) {
            onLoadSmsParserTesterData()
        }
    }

    fun onDismissSmsParserTester() {
        parserTesterDiagnosisJob?.cancel()
        parserTesterDiagnosisJob = null
        parserTesterDiagnosisRequestId.incrementAndGet()
        _uiState.update { current ->
            current.copy(smsParserTester = SmsParserTesterUiState())
        }
    }

    fun onSelectRecentSmsForParserTester(sms: PassbookSmsRecord) {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        sender = sms.senderAddress,
                        body = sms.body,
                        selectedAmountIndex = null,
                        showInlineRuleForm = false,
                        ruleSaved = false,
                        ruleError = null,
                    ),
            )
        }
        runParserTesterDiagnosis(targetSender = sms.senderAddress, targetBody = sms.body)
    }

    fun onSmsParserTesterSenderChanged(sender: String) {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        sender = sender,
                        ruleSaved = false,
                        ruleError = null,
                    ),
            )
        }
    }

    fun onSmsParserTesterBodyChanged(body: String) {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        body = body,
                        selectedAmountIndex = null,
                        showInlineRuleForm = false,
                        ruleSaved = false,
                        ruleError = null,
                    ),
            )
        }
    }

    fun onRunSmsParserTesterDiagnosis() {
        if (isFinanceLockedForParserTester()) return
        val state = _uiState.value.smsParserTester
        if (state.body.isBlank() || state.isDiagnosing) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        selectedAmountIndex = null,
                        showInlineRuleForm = false,
                        ruleSaved = false,
                        ruleError = null,
                    ),
            )
        }
        runParserTesterDiagnosis(targetSender = state.sender, targetBody = state.body)
    }

    fun onToggleSmsParserTesterAmountIndex(index: Int) {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            val currentIndex = current.smsParserTester.selectedAmountIndex
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        selectedAmountIndex = if (currentIndex == index) null else index,
                        ruleError = null,
                    ),
            )
        }
    }

    fun onOpenSmsParserTesterInlineRuleForm() {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        showInlineRuleForm = true,
                        ruleError = null,
                    ),
            )
        }
    }

    fun onSmsParserTesterDebitKeywordsChanged(value: String) {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        debitKeywords = value,
                        ruleError = null,
                    ),
            )
        }
    }

    fun onSmsParserTesterCreditKeywordsChanged(value: String) {
        if (isFinanceLockedForParserTester()) return
        _uiState.update { current ->
            current.copy(
                smsParserTester =
                    current.smsParserTester.copy(
                        creditKeywords = value,
                        ruleError = null,
                    ),
            )
        }
    }

    fun onSaveSmsParserTesterCustomRule() {
        if (isFinanceLockedForParserTester()) return
        val state = _uiState.value.smsParserTester
        val validAmountIndex =
            resolveValidAmountTokenIndex(
                selectedAmountIndex = state.selectedAmountIndex,
                diagnostic = state.diagnostic,
            )
        val now = System.currentTimeMillis()
        val rule =
            CustomSmsParserRule(
                ruleId = "custom_sms_rule_${UUID.randomUUID()}",
                senderPattern = state.sender.trim(),
                senderMatchMode = CustomSmsSenderMatchMode.EXACT,
                debitKeywords =
                    state.debitKeywords
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() },
                creditKeywords =
                    state.creditKeywords
                        .split(",")
                        .map { it.trim() }
                        .filter { it.isNotBlank() },
                amountTokenIndex = validAmountIndex,
                enabled = true,
                createdAtEpochMillis = now,
                updatedAtEpochMillis = now,
            )
        onSaveCustomSmsRuleFromTester(rule) { saveResult ->
            if (isFinanceLockedForParserTester()) return@onSaveCustomSmsRuleFromTester
            when (saveResult) {
                is CustomSmsParserRuleSaveResult.Saved -> {
                    val latest = _uiState.value.smsParserTester
                    _uiState.update { current ->
                        current.copy(
                            smsParserTester =
                                current.smsParserTester.copy(
                                    ruleError = null,
                                    showInlineRuleForm = false,
                                    ruleSaved = true,
                                ),
                        )
                    }
                    runParserTesterDiagnosis(targetSender = latest.sender, targetBody = latest.body)
                }
                is CustomSmsParserRuleSaveResult.Invalid -> {
                    _uiState.update { current ->
                        current.copy(
                            smsParserTester = current.smsParserTester.copy(ruleError = saveResult.error),
                        )
                    }
                }
            }
        }
    }

    private fun runParserTesterDiagnosis(
        targetSender: String,
        targetBody: String,
    ) {
        parserTesterDiagnosisJob?.cancel()
        val requestId = parserTesterDiagnosisRequestId.incrementAndGet()
        _uiState.update { current ->
            current.copy(
                smsParserTester = current.smsParserTester.copy(isDiagnosing = true),
            )
        }
        parserTesterDiagnosisJob =
            viewModelScope.launch {
                try {
                    val result = diagnoseSmsOffline(sender = targetSender, body = targetBody)
                    if (parserTesterDiagnosisRequestId.get() == requestId && !isFinanceLockedForParserTester()) {
                        _uiState.update { current ->
                            current.copy(
                                smsParserTester =
                                    current.smsParserTester.copy(
                                        diagnostic = result,
                                        isDiagnosing = false,
                                        selectedAmountIndex =
                                            resolveValidAmountTokenIndex(
                                                selectedAmountIndex = current.smsParserTester.selectedAmountIndex,
                                                diagnostic = result,
                                            ),
                                    ),
                            )
                        }
                    }
                } finally {
                    if (parserTesterDiagnosisRequestId.get() == requestId) {
                        _uiState.update { current ->
                            if (current.smsParserTester.isDiagnosing) {
                                current.copy(
                                    smsParserTester = current.smsParserTester.copy(isDiagnosing = false),
                                )
                            } else {
                                current
                            }
                        }
                    }
                }
            }
    }

    fun clearPromoOptOut(senderAddress: String) {
        val store = promoOptOutStore ?: return
        val normalizedKey = PromoOptOutClassifier.normalizeSenderKey(senderAddress)
        if (normalizedKey.isEmpty()) return
        val previousRecord =
            _uiState.value.promoOptOutRecords.firstOrNull { it.normalizedSenderKey == normalizedKey }
        val displaySender =
            previousRecord?.rawSender?.takeIf { it.isNotBlank() }
                ?: senderAddress.trim().ifBlank { normalizedKey }
        viewModelScope.launch {
            if (isSenderMutationBlockedByVaultLock(senderAddress) ||
                (previousRecord != null && isSenderMutationBlockedByVaultLock(previousRecord.rawSender))
            ) {
                return@launch
            }
            try {
                withContext(ioDispatcher) {
                    store.clearOptOut(senderAddress)
                }
                _uiState.update { current ->
                    current.copy(
                        promoOptOutErrorMessage = null,
                        snackbarEvent =
                            newSnackbarEvent(
                                message =
                                    context.getString(
                                        R.string.settings_promo_opt_outs_reenabled_snackbar,
                                        displaySender,
                                    ),
                                actionLabel =
                                    previousRecord?.let {
                                        context.getString(R.string.settings_promo_opt_outs_undo_cta)
                                    },
                                onAction =
                                    previousRecord?.let { record ->
                                        { restorePromoOptOut(record) }
                                    },
                            ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught")
                _: Exception,
            ) {
                _uiState.update { current ->
                    current.copy(
                        promoOptOutErrorMessage =
                            context.getString(
                                R.string.settings_promo_opt_outs_clear_failed_error,
                                displaySender,
                            ),
                    )
                }
            }
        }
    }

    fun restorePromoOptOut(record: PromoOptOutRecord) {
        val store = promoOptOutStore ?: return
        val displaySender = record.rawSender.ifBlank { record.normalizedSenderKey }
        viewModelScope.launch {
            if (isPromoOptOutRestoreBlockedByVaultLock(record = record, displaySender = displaySender)) {
                return@launch
            }
            try {
                val restored =
                    withContext(ioDispatcher) {
                        store.recordOptOut(
                            senderAddress = displaySender,
                            mode = record.mode,
                            nowMillis = record.optedOutAtEpochMillis,
                        )
                    }
                if (restored == null) {
                    _uiState.update { current ->
                        current.copy(
                            promoOptOutErrorMessage =
                                context.getString(
                                    R.string.settings_promo_opt_outs_restore_failed_error,
                                    displaySender,
                                ),
                        )
                    }
                    return@launch
                }
                _uiState.update { current ->
                    current.copy(
                        promoOptOutErrorMessage = null,
                        snackbarEvent =
                            newSnackbarEvent(
                                message =
                                    context.getString(
                                        R.string.settings_promo_opt_outs_restored_snackbar,
                                        displaySender,
                                    ),
                            ),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (
                @Suppress("TooGenericExceptionCaught")
                _: Exception,
            ) {
                _uiState.update { current ->
                    current.copy(
                        promoOptOutErrorMessage =
                            context.getString(
                                R.string.settings_promo_opt_outs_restore_failed_error,
                                displaySender,
                            ),
                    )
                }
            }
        }
    }

    private sealed interface VaultVisibilityState {
        data object Unrestricted : VaultVisibilityState

        data object FailClosed : VaultVisibilityState

        data class Filtered(
            val snapshot: VaultMembershipSnapshot,
        ) : VaultVisibilityState
    }

    private val isVaultIsolationConfigured: Boolean
        get() = vaultAuthSessionManager != null || vaultMembershipResolver != null || vaultTrashDao != null

    private fun isVaultLockedForSenderMetadata(): Boolean = isVaultIsolationConfigured && vaultAuthSessionManager?.isUnlocked?.value != true

    private fun <T, R> Flow<T>.combineWithVaultVisibility(transform: (T, VaultVisibilityState) -> R): Flow<R> =
        if (!isVaultIsolationConfigured) {
            map { value -> transform(value, VaultVisibilityState.Unrestricted) }
        } else {
            combine(this, observeVaultVisibility(), transform)
        }

    private fun observeVaultVisibility(): Flow<VaultVisibilityState> {
        if (!isVaultIsolationConfigured) {
            return flowOf(VaultVisibilityState.Unrestricted)
        }
        val isUnlockedFlow: Flow<Boolean> = vaultAuthSessionManager?.isUnlocked ?: flowOf(false)
        val resolver = vaultMembershipResolver
        val trashDao = vaultTrashDao
        val snapshotFlow: Flow<VaultMembershipSnapshot?> =
            if (resolver == null || trashDao == null) {
                flowOf(null)
            } else {
                try {
                    resolver
                        .observeSnapshot(trashDao.observeAllVaultedThreads())
                        .map<VaultMembershipSnapshot, VaultMembershipSnapshot?> { it }
                        .catch { throwable ->
                            if (throwable is CancellationException) throw throwable
                            emit(null)
                        }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (
                    @Suppress("TooGenericExceptionCaught")
                    _: Throwable,
                ) {
                    flowOf(null)
                }
            }
        return combine(isUnlockedFlow, snapshotFlow) { unlocked, snapshot ->
            when {
                unlocked -> VaultVisibilityState.Unrestricted
                snapshot != null -> VaultVisibilityState.Filtered(snapshot)
                else -> VaultVisibilityState.FailClosed
            }
        }.distinctUntilChanged()
    }

    private suspend fun isSenderMutationBlockedByVaultLock(senderAddress: String?): Boolean {
        if (!isVaultLockedForSenderMetadata()) return false
        val resolver = vaultMembershipResolver ?: return true
        return withContext(ioDispatcher) {
            resolver.isThreadOrAddressVaulted(
                threadId = null,
                address = senderAddress,
                failClosed = true,
            )
        }
    }

    private suspend fun isPromoOptOutRestoreBlockedByVaultLock(
        record: PromoOptOutRecord,
        displaySender: String,
    ): Boolean {
        if (isSenderMutationBlockedByVaultLock(displaySender)) return true
        val normalizedKey = record.normalizedSenderKey
        return normalizedKey.isNotBlank() &&
            normalizedKey != displaySender &&
            isSenderMutationBlockedByVaultLock(normalizedKey)
    }

    private suspend fun loadMoveRuleForVaultGuardOrNull(
        dao: ScopedMoveRuleDao,
        ruleId: String,
    ): ScopedMoveRuleEntity? =
        try {
            withContext(ioDispatcher) { dao.getRuleById(ruleId) }
        } catch (ce: CancellationException) {
            throw ce
        } catch (
            @Suppress("TooGenericExceptionCaught")
            _: Throwable,
        ) {
            null
        }

    private suspend fun loadVaultMembershipSnapshotOrNull(resolver: VaultMembershipResolver): VaultMembershipSnapshot? =
        try {
            resolver.loadSnapshot()
        } catch (ce: CancellationException) {
            throw ce
        } catch (
            @Suppress("TooGenericExceptionCaught")
            _: Throwable,
        ) {
            null
        }

    private fun filterPromoOptOutRecords(
        records: Collection<PromoOptOutRecord>,
        visibility: VaultVisibilityState,
    ): List<PromoOptOutRecord> {
        val visible =
            when (visibility) {
                VaultVisibilityState.Unrestricted -> records
                VaultVisibilityState.FailClosed -> return emptyList()
                is VaultVisibilityState.Filtered ->
                    records.filterNot { record ->
                        visibility.snapshot.isVaulted(threadId = null, address = record.rawSender) ||
                            visibility.snapshot.isVaulted(threadId = null, address = record.normalizedSenderKey)
                    }
            }
        return visible.sortedWith(
            compareByDescending<PromoOptOutRecord> { it.optedOutAtEpochMillis }
                .thenBy { it.rawSender.lowercase(Locale.ROOT) },
        )
    }

    private fun filterSavedMoveRules(
        entities: List<ScopedMoveRuleEntity>,
        visibility: VaultVisibilityState,
    ): List<SavedMoveRuleSummary> {
        val visible =
            when (visibility) {
                VaultVisibilityState.Unrestricted -> entities
                VaultVisibilityState.FailClosed -> return emptyList()
                is VaultVisibilityState.Filtered ->
                    entities.filterNot { entity ->
                        visibility.snapshot.isVaulted(threadId = null, address = entity.normalizedSender)
                    }
            }
        return visible.map { entity ->
            SavedMoveRuleSummary(
                ruleId = entity.ruleId,
                sender = entity.normalizedSender,
                scope = runCatching { RuleScope.valueOf(entity.scope) }.getOrDefault(RuleScope.SIMILAR_MESSAGES),
                destinationCategory =
                    runCatching { SmsCategory.valueOf(entity.targetCategory) }
                        .getOrDefault(SmsCategory.PERSONAL),
                customFolderName = entity.customFolderName,
            )
        }
    }

    private fun filterAwayModeReplyLog(
        replyLog: List<AwayModeReplyLogEntry>,
        visibility: VaultVisibilityState,
    ): List<AwayModeReplyLogEntry> =
        when (visibility) {
            VaultVisibilityState.Unrestricted -> replyLog
            VaultVisibilityState.FailClosed -> emptyList()
            is VaultVisibilityState.Filtered ->
                replyLog.filterNot { entry ->
                    visibility.snapshot.isVaulted(threadId = null, address = entry.normalizedSender)
                }
        }

    private fun filterAwayModeExclusions(
        settings: AwayModeSettings,
        visibility: VaultVisibilityState,
    ): AwayModeSettings =
        when (visibility) {
            VaultVisibilityState.Unrestricted -> settings
            VaultVisibilityState.FailClosed -> settings.copy(doNotReplyExclusions = emptyList())
            is VaultVisibilityState.Filtered ->
                settings.copy(
                    doNotReplyExclusions =
                        settings.doNotReplyExclusions.filterNot { entry ->
                            visibility.snapshot.isVaulted(threadId = null, address = entry)
                        },
                )
        }

    private val settingsRulesTransferInFlight = AtomicBoolean(false)

    fun onExportSettingsAndRulesToStream(openOutputStream: () -> OutputStream?) {
        val gateway = settingsAndRulesTransferGateway
        if (gateway == null) {
            emitSettingsRulesSnackbar(context.getString(R.string.settings_export_settings_rules_failed))
            return
        }
        if (!settingsRulesTransferInFlight.compareAndSet(false, true)) return
        _uiState.update { it.copy(isSettingsRulesTransferInProgress = true) }
        viewModelScope.launch {
            try {
                val result =
                    withContext(ioDispatcher) {
                        runSuspendCatching {
                            val stream = openOutputStream()
                            if (stream == null) {
                                SettingsAndRulesExportResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
                            } else {
                                stream.use { output -> gateway.exportToStream(output) }
                            }
                        }.getOrElse {
                            SettingsAndRulesExportResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
                        }
                    }
                val message =
                    when (result) {
                        is SettingsAndRulesExportResult.Success ->
                            context.getString(
                                R.string.settings_export_settings_rules_success,
                                result.counts.settingsCount,
                                result.counts.customFoldersCount + result.counts.totalRulesCount,
                            )

                        is SettingsAndRulesExportResult.Failure ->
                            context.getString(R.string.settings_export_settings_rules_failed)
                    }
                _uiState.update {
                    it.copy(
                        isSettingsRulesTransferInProgress = false,
                        snackbarEvent = newSnackbarEvent(message),
                    )
                }
            } finally {
                releaseSettingsRulesTransferLock()
            }
        }
    }

    private fun releaseSettingsRulesTransferLock() {
        settingsRulesTransferInFlight.set(false)
        _uiState.update {
            if (it.isSettingsRulesTransferInProgress) {
                it.copy(isSettingsRulesTransferInProgress = false)
            } else {
                it
            }
        }
    }

    fun onPrepareSettingsAndRulesImport(openInputStream: () -> InputStream?) {
        val gateway = settingsAndRulesTransferGateway
        if (gateway == null) {
            emitSettingsRulesSnackbar(context.getString(R.string.settings_import_settings_rules_io_failed))
            return
        }
        if (!settingsRulesTransferInFlight.compareAndSet(false, true)) return
        _uiState.update {
            it.copy(
                isSettingsRulesTransferInProgress = true,
                settingsRulesImportApplyError = null,
            )
        }
        viewModelScope.launch {
            try {
                val result =
                    withContext(ioDispatcher) {
                        runSuspendCatching {
                            val stream = openInputStream()
                            if (stream == null) {
                                SettingsAndRulesParseResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
                            } else {
                                stream.use { input -> gateway.parseImportPreview(input) }
                            }
                        }.getOrElse {
                            SettingsAndRulesParseResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
                        }
                    }
                when (result) {
                    is SettingsAndRulesParseResult.Success -> {
                        _uiState.update {
                            it.copy(
                                isSettingsRulesTransferInProgress = false,
                                pendingSettingsRulesImport = result.prepared,
                                settingsRulesImportApplyError = null,
                            )
                        }
                    }

                    is SettingsAndRulesParseResult.Failure -> {
                        val errorMsg = mapSettingsRulesTransferError(result.reason)
                        _uiState.update {
                            it.copy(
                                isSettingsRulesTransferInProgress = false,
                                pendingSettingsRulesImport = null,
                                settingsRulesImportApplyError = null,
                                snackbarEvent = newSnackbarEvent(errorMsg),
                            )
                        }
                    }
                }
            } finally {
                releaseSettingsRulesTransferLock()
            }
        }
    }

    fun onConfirmSettingsAndRulesImport() {
        val gateway = settingsAndRulesTransferGateway
        val prepared = _uiState.value.pendingSettingsRulesImport ?: return
        if (gateway == null) {
            emitSettingsRulesSnackbar(context.getString(R.string.settings_import_settings_rules_io_failed))
            return
        }
        if (!settingsRulesTransferInFlight.compareAndSet(false, true)) return
        _uiState.update {
            it.copy(
                isSettingsRulesTransferInProgress = true,
                settingsRulesImportApplyError = null,
            )
        }
        viewModelScope.launch {
            try {
                val result =
                    withContext(ioDispatcher) {
                        runSuspendCatching {
                            gateway.applyPreparedImport(prepared)
                        }.getOrElse {
                            SettingsAndRulesApplyResult.Failure(SettingsAndRulesTransferError.IO_ERROR)
                        }
                    }
                when (result) {
                    is SettingsAndRulesApplyResult.Success -> {
                        val message =
                            context.getString(
                                R.string.settings_import_settings_rules_success,
                                result.appliedCounts.settingsCount,
                                result.appliedCounts.customFoldersCount + result.appliedCounts.totalRulesCount,
                            )
                        _uiState.update {
                            it.copy(
                                isSettingsRulesTransferInProgress = false,
                                pendingSettingsRulesImport = null,
                                settingsRulesImportApplyError = null,
                                snackbarEvent = newSnackbarEvent(message),
                            )
                        }
                        refreshSmsSignatureSettings()
                    }

                    is SettingsAndRulesApplyResult.Failure -> {
                        val errorMsg = mapSettingsRulesTransferError(result.reason)
                        _uiState.update {
                            it.copy(
                                isSettingsRulesTransferInProgress = false,
                                settingsRulesImportApplyError = errorMsg,
                            )
                        }
                    }
                }
            } finally {
                releaseSettingsRulesTransferLock()
            }
        }
    }

    fun onDismissSettingsAndRulesImport() {
        if (settingsRulesTransferInFlight.get()) return
        _uiState.update {
            it.copy(
                pendingSettingsRulesImport = null,
                settingsRulesImportApplyError = null,
            )
        }
    }

    fun onSettingsAndRulesPickerUnavailable() {
        emitSettingsRulesSnackbar(context.getString(R.string.settings_import_settings_rules_picker_unavailable))
    }

    private fun emitSettingsRulesSnackbar(message: String) {
        _uiState.update { it.copy(snackbarEvent = newSnackbarEvent(message)) }
    }

    private fun mapSettingsRulesTransferError(reason: SettingsAndRulesTransferError): String =
        when (reason) {
            SettingsAndRulesTransferError.FILE_TOO_LARGE,
            SettingsAndRulesTransferError.TOO_MANY_ITEMS,
            -> context.getString(R.string.settings_import_settings_rules_file_too_large)

            SettingsAndRulesTransferError.EMPTY_FILE,
            SettingsAndRulesTransferError.INVALID_JSON,
            -> context.getString(R.string.settings_import_settings_rules_invalid_json)

            SettingsAndRulesTransferError.UNSUPPORTED_SCHEMA_VERSION ->
                context.getString(R.string.settings_import_settings_rules_unsupported_version)

            SettingsAndRulesTransferError.IO_ERROR ->
                context.getString(R.string.settings_import_settings_rules_io_failed)
        }

    private companion object {
        private const val MAX_PARSER_TESTER_RECENT_SMS: Int = 25

        fun defaultInstallSource(): InstallSourceClassification =
            if (Build.VERSION.SDK_INT >= PackageSourceKind.ANDROID_13_API_LEVEL) {
                InstallSourceClassification.fromApi33InstallSource(
                    sdkInt = Build.VERSION.SDK_INT,
                    rawPackageSource = PackageSourceKind.UNSPECIFIED.code,
                )
            } else {
                InstallSourceClassification.preAndroid13(sdkInt = Build.VERSION.SDK_INT)
            }

        fun defaultDistributionFlavor(): DistributionFlavor =
            if (BuildConfig.OFFLINE_ONLY) {
                DistributionFlavor.OFFLINE
            } else {
                DistributionFlavor.STANDARD
            }
    }
}

private data class ForegroundRefreshSnapshot(
    val roleHeld: Boolean,
    val notifGranted: Boolean,
    val contactsGranted: Boolean,
    val contactsNewlyGranted: Boolean,
    val batteryStatus: BatteryOptimizationStatus,
    val exactAlarmsAllowed: Boolean,
    val backupHealth: BackupHealthSnapshot,
    val notificationChannels: List<NotificationChannelStatus>,
    val activeSims: List<ActiveSimSlot>?,
    val simNotificationChannels: List<NotificationChannelStatus>?,
)

internal fun formatSettingsDiagnosticsReport(
    state: SettingsUiState,
    diagnosticLogger: DiagnosticLogger? = null,
): String {
    val version = state.appVersionLabel.ifBlank { "Unavailable" }
    val runtimeLines =
        diagnosticLogger
            ?.exportRedactedLogLines()
            ?.map { SensitiveDataRedactor.scrubDiagnosticLine(it) }
            .orEmpty()
    val classificationLines =
        diagnosticLogger
            ?.formattedLines()
            ?.map { SensitiveDataRedactor.scrubDiagnosticLine(it) }
            .orEmpty()

    return buildString {
        appendLine("${state.appName} Privacy-Safe Diagnostics")
        appendLine("App version: $version")
        appendLine("Package: ${state.packageName}")
        appendLine("Install source: ${state.installSource.sourceKind.name} (API ${state.installSource.sdkInt})")
        appendLine("Distribution flavor: ${state.distributionFlavor.name}")
        appendLine("Default SMS role held: ${state.isSmsRoleHeld}")
        appendLine("Notifications granted: ${state.isNotificationsGranted}")
        appendLine("Contacts granted: ${state.isContactsGranted}")
        appendLine("Whole-app FLAG_SECURE enabled: ${state.wholeAppFlagSecureEnabled}")
        appendLine("Incognito keyboard enabled: ${state.incognitoKeyboardEnabled}")
        appendLine("Local root/tamper risk detected: ${state.rootTamperStatus.isRiskDetected}")
        val checklist = state.systemHealthChecklist
        appendLine("System health warnings: ${checklist.warningCount}")
        checklist.items.forEach { item ->
            appendLine("Health check [${item.id.diagnosticsKey}]: pass=${item.isPassing} (${item.severity.name})")
        }
        append("Sorting state: ${state.sortingState}")
        if (runtimeLines.isNotEmpty()) {
            appendLine()
            appendLine()
            appendLine("Redacted Runtime Logs (${runtimeLines.size}):")
            runtimeLines.forEach { line -> appendLine(line) }
        }
        if (classificationLines.isNotEmpty()) {
            appendLine()
            appendLine("Redacted Classification Audit (${classificationLines.size}):")
            classificationLines.forEach { line -> appendLine(line) }
        }
    }.trimEnd()
}
