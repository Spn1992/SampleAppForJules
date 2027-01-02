package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Resources
import android.os.Bundle
import android.provider.Settings
import android.telephony.SubscriptionManager
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.PluralsRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.ScheduleSend
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.Drafts
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.LocalOffer
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MarkEmailRead
import androidx.compose.material.icons.outlined.MarkEmailUnread
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material.icons.outlined.Snooze
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Unarchive
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.isShiftPressed
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.core.util.Consumer
import androidx.fragment.app.FragmentActivity
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.common.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.launchGuarded
import com.mysmsapp.privatesms.core.common.parseKeepArchivedChatsArchived
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.CustomFolderDao
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseRecoveryController
import com.mysmsapp.privatesms.core.database.DefaultInboxTabPreferencesStore
import com.mysmsapp.privatesms.core.database.LegacyDatabaseImporter
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferences
import com.mysmsapp.privatesms.core.database.SwipeGesturePreferencesStore
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.hasExistingProtectedVaultItems
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveReflowChip
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.DecorativeInitialsCircle
import com.mysmsapp.privatesms.core.designsystem.component.MySmsBottomNavBar
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrimaryBottomNavTab
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentIcon
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsExtendedFloatingActionButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSelectionTopBar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.localizedLabel
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderPalette
import com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderStyle
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.designsystem.theme.resolveUseDarkTheme
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxSwipeAction
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.VaultTrashInventory
import com.mysmsapp.privatesms.core.model.computeRemainingSnoozeDelayMillis
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.PerThreadNotificationChannelManager
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.SecretMemory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.security.rememberBiometricAvailability
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ComposeSmsUriParser
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SharedTelephonyContentObserver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadDraftSummary
import com.mysmsapp.privatesms.core.telephony.ThreadReadTarget
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSubmissionResult
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ReconcileReason
import com.mysmsapp.privatesms.core.telephony.schedule.ReminderScheduleRequest
import com.mysmsapp.privatesms.domain.GetBootstrapMetadataUseCase
import com.mysmsapp.privatesms.feature.applock.AppLockRoute
import com.mysmsapp.privatesms.feature.applock.ApplockDestination
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.blocking.BatchBlockSendersResult
import com.mysmsapp.privatesms.feature.blocking.BlockRuleItem
import com.mysmsapp.privatesms.feature.blocking.BlockingDestination
import com.mysmsapp.privatesms.feature.blocking.BlockingRepository
import com.mysmsapp.privatesms.feature.blocking.BlockingRoute
import com.mysmsapp.privatesms.feature.blocking.BlockingRuleKind
import com.mysmsapp.privatesms.feature.blocking.CompiledTrustedSenders
import com.mysmsapp.privatesms.feature.blocking.RollbackBlockedSendersResult
import com.mysmsapp.privatesms.feature.blocking.TrustedSenderMatcher
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeRoute
import com.mysmsapp.privatesms.feature.compose.ComposeViewModel
import com.mysmsapp.privatesms.feature.finance.PassbookViewModel
import com.mysmsapp.privatesms.feature.inbox.AllMessagesDeleteResult
import com.mysmsapp.privatesms.feature.inbox.AllMessagesScreen
import com.mysmsapp.privatesms.feature.inbox.ChatSnoozeBottomSheet
import com.mysmsapp.privatesms.feature.inbox.ChatSnoozePreset
import com.mysmsapp.privatesms.feature.inbox.DefaultSmsRoleBanner
import com.mysmsapp.privatesms.feature.inbox.InboxConfirmationDialog
import com.mysmsapp.privatesms.feature.inbox.InboxPreviewDensity
import com.mysmsapp.privatesms.feature.inbox.InboxPreviewDensityStore
import com.mysmsapp.privatesms.feature.inbox.InboxSimColorResolver
import com.mysmsapp.privatesms.feature.inbox.InboxUnreadBadgeCalculator
import com.mysmsapp.privatesms.feature.inbox.InboxUnreadCountBadge
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeBadge
import com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeResult
import com.mysmsapp.privatesms.feature.inbox.computeChatSnoozeUntilEpochMillis
import com.mysmsapp.privatesms.feature.offers.OffersDestination
import com.mysmsapp.privatesms.feature.offers.OffersRoute
import com.mysmsapp.privatesms.feature.onboarding.OnboardingRoute
import com.mysmsapp.privatesms.feature.onboarding.OnboardingViewModel
import com.mysmsapp.privatesms.feature.reminders.RemindersDestination
import com.mysmsapp.privatesms.feature.reminders.RemindersRoute
import com.mysmsapp.privatesms.feature.scheduler.SchedulerDestination
import com.mysmsapp.privatesms.feature.scheduler.SchedulerRoute
import com.mysmsapp.privatesms.feature.scheduler.SchedulerViewModel
import com.mysmsapp.privatesms.feature.search.OfflineSearchRoute
import com.mysmsapp.privatesms.feature.search.OfflineSearchViewModel
import com.mysmsapp.privatesms.feature.settings.AppIconDisguiseRoute
import com.mysmsapp.privatesms.feature.settings.InboxPreferencesStore
import com.mysmsapp.privatesms.feature.settings.LauncherIconSwitchResult
import com.mysmsapp.privatesms.feature.settings.LocalSettingsQuickReplyReorderHandler
import com.mysmsapp.privatesms.feature.settings.LostDefaultSmsBanner
import com.mysmsapp.privatesms.feature.settings.OtpClipboardAutoClearPreferencesStore
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferences
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferencesStore
import com.mysmsapp.privatesms.feature.settings.SettingsRoute
import com.mysmsapp.privatesms.feature.settings.SettingsViewModel
import com.mysmsapp.privatesms.feature.settings.VaultAndRecycleBinStatefulRoute
import com.mysmsapp.privatesms.feature.settings.VaultPinSheet
import com.mysmsapp.privatesms.feature.settings.WholeAppFlagSecurePreferencesStore
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject
import com.mysmsapp.privatesms.feature.search.OfflineSearchTab as FeatureOfflineSearchTab

object AppRoutes {
    @Serializable
    data object Onboarding

    @Serializable
    data object Inbox

    @Serializable
    data class Conversation(
        val senderAddress: String = "",
        val threadId: Long = -1L,
        val highlightSmsId: String? = null,
    )

    @Serializable
    data object Settings

    @Serializable
    data object AppIconDisguise

    @Serializable
    data object VaultAndRecycleBin

    @Serializable
    data object Backup

    val Reminders: RemindersDestination = RemindersDestination
    val Offers: OffersDestination = OffersDestination
    val AppLock: ApplockDestination = ApplockDestination

    fun conversationRoute(
        senderAddress: String,
        threadId: Long = -1L,
        highlightSmsId: String? = null,
    ): Conversation =
        Conversation(
            senderAddress = senderAddress,
            threadId = threadId,
            highlightSmsId = highlightSmsId?.takeIf { it.isNotBlank() },
        )

    fun schedulerRoute(scheduleUuid: String? = null): SchedulerDestination =
        SchedulerDestination(scheduleUuid = scheduleUuid?.takeIf { it.isNotBlank() })

    fun blockingRoute(
        sender: String? = null,
        reportBody: String? = null,
        openReport: Boolean = false,
        incidentTimestampEpochMillis: Long? = null,
        subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    ): BlockingDestination =
        BlockingDestination(
            sender = sender.orEmpty(),
            reportBody = reportBody.orEmpty(),
            openReport = openReport,
            incidentTimestampEpochMillis = incidentTimestampEpochMillis?.takeIf { it > 0L } ?: 0L,
            subscriptionId = subscriptionId,
        )

    fun composeRouteWithAttachments(
        recipients: String = "",
        body: String = "",
        attachmentUris: List<String> = emptyList(),
    ): ComposeDestination =
        ComposeDestination.withAttachments(
            recipients = recipients,
            body = body,
            attachmentUris = attachmentUris,
        )
}

internal suspend fun switchLauncherIconPreset(
    aliasManager: LauncherAliasManager,
    target: LauncherIconPreset,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): LauncherIconSwitchResult =
    withContext(ioDispatcher) {
        runCatchingNonCancellation {
            aliasManager.selectPreset(target)
        }.fold(
            onSuccess = { applied -> LauncherIconSwitchResult.Success(applied) },
            onFailure = { error -> LauncherIconSwitchResult.Failure(preset = target, cause = error) },
        )
    }

@Suppress("TooManyFunctions")
object InboxTestTags {
    const val LOADING_GATE = "main_onboarding_loading_gate"
    const val TOP_BAR_TITLE = "inbox_top_bar_title"
    const val OPEN_SETTINGS_BUTTON = "inbox_open_settings_button"
    const val OPEN_VAULT_BUTTON = "inbox_open_vault_button"
    const val PROMOTIONS_OFFERS_BUTTON = "inbox_promotions_offers_button"
    const val MORE_MENU_BUTTON = "inbox_more_menu_button"
    const val MORE_MENU_SCHEDULED = "inbox_more_menu_scheduled"
    const val MORE_MENU_BLOCKED = "inbox_more_menu_blocked"
    const val SORTING_STATUS_CARD = "inbox_sorting_status_card"
    const val NEW_MESSAGE_FAB = "inbox_new_message_fab"
    const val THREADS_LIST = "inbox_threads_list"
    const val EMPTY_STATE = "inbox_empty_state"
    const val SELECTION_TOP_BAR = "inbox_selection_top_bar"
    const val SELECTION_CLOSE_BUTTON = "inbox_selection_close"
    const val SELECTION_COUNT_TEXT = "inbox_selection_count"
    const val SELECTION_SELECT_ALL_BUTTON = "inbox_selection_select_all"
    const val SELECTION_LOCK_TO_VAULT_BUTTON = "inbox_action_lock_to_vault"
    const val VAULT_LOCK_CONFIRM_DIALOG = "inbox_vault_lock_confirm_dialog"
    const val VAULT_LOCK_CONFIRM_BUTTON = "inbox_vault_lock_confirm_btn"
    const val VAULT_LOCK_CANCEL_BUTTON = "inbox_vault_lock_cancel_btn"
    const val SELECTION_MOVE_TO_TRASH_BUTTON = "inbox_action_move_to_trash"
    const val SELECTION_BLOCK_BUTTON = "inbox_action_block"
    const val BLOCK_SENDERS_CONFIRM_DIALOG = "inbox_block_senders_confirm_dialog"
    const val BLOCK_SENDERS_CONFIRM_BUTTON = "inbox_block_senders_confirm_btn"
    const val BLOCK_SENDERS_CANCEL_BUTTON = "inbox_block_senders_cancel_btn"
    const val SELECTION_PIN_BUTTON = "inbox_action_pin"
    const val SELECTION_STAR_BUTTON = "inbox_action_star"
    const val SELECTION_MUTE_BUTTON = "inbox_action_mute"
    const val SELECTION_SNOOZE_BUTTON = "inbox_action_snooze"
    const val SELECTION_DISCARD_DRAFT_BUTTON = "inbox_action_discard_draft"
    const val DISCARD_DRAFT_CONFIRM_DIALOG = "inbox_discard_draft_confirm_dialog"
    const val DISCARD_DRAFT_CONFIRM_BUTTON = "inbox_discard_draft_confirm_btn"
    const val DISCARD_DRAFT_CANCEL_BUTTON = "inbox_discard_draft_cancel_btn"
    const val SELECTION_ARCHIVE_BUTTON = "inbox_action_archive"
    const val SELECTION_MARK_READ_BUTTON = "inbox_action_mark_read"
    const val SELECTION_MOVE_TO_BUTTON = "inbox_action_move_to"
    const val SELECTION_MORE_BUTTON = "inbox_action_more"
    const val SELECTION_MORE_MENU = "inbox_selection_more_menu"
    const val UNREAD_FILTER_CHIP = "inbox_filter_chip_unread"
    const val DRAFTS_FILTER_CHIP = "inbox_filter_chip_drafts"
    const val FAILED_FILTER_CHIP = "inbox_filter_chip_failed"
    const val SORT_FILTER_CHIP = "inbox_filter_chip_sort"
    const val SORT_MENU = "inbox_sort_menu"
    const val VAULT_STATUS_BANNER = "inbox_vault_status_banner"
    const val STATUS_BANNER_UNDO_BUTTON = "inbox_status_banner_undo"
    const val MOVE_TO_SHEET = "inbox_move_to_sheet"
    const val MOVE_TO_SCOPE_SIMILAR = "inbox_move_to_scope_similar"
    const val MOVE_TO_SCOPE_ALL_NON_OTP = "inbox_move_to_scope_all_non_otp"
    const val MOVE_TO_CONFIRM_BUTTON = "inbox_move_to_confirm"
    const val MOVE_TO_CANCEL_BUTTON = "inbox_move_to_cancel"
    const val DEVICE_INTEGRITY_WARNING_BANNER = "device_integrity_warning_banner"
    const val DEVICE_INTEGRITY_DISMISS_BUTTON = "device_integrity_dismiss_button"
    const val MARK_ALL_READ_BUTTON = "inbox_mark_all_read_button"
    const val LOCK_APP_NOW_BUTTON = "inbox_lock_app_now_button"
    const val SIM_FILTER_ROW = "inbox_sim_filter_row"
    const val SIM_FILTER_ALL = "inbox_sim_filter_all"
    const val STARRED_MESSAGES_SECTION_HEADER = "inbox_starred_messages_section_header"
    const val STARRED_CONVERSATIONS_SECTION_HEADER = "inbox_starred_conversations_section_header"
    const val STARRED_SELECTION_TOP_BAR = "inbox_starred_selection_top_bar"
    const val STARRED_SELECTION_COPY_BUTTON = "inbox_starred_action_copy"
    const val STARRED_SELECTION_FORWARD_BUTTON = "inbox_starred_action_forward"
    const val STARRED_SELECTION_UNSTAR_BUTTON = "inbox_starred_action_unstar"
    const val PROMO_CLEANUP_BANNER = "inbox_promo_cleanup_banner"
    const val PROMO_CLEANUP_BUTTON = "inbox_promo_cleanup_btn"
    const val EXPIRED_OTP_CLEANUP_BANNER = "inbox_expired_otp_cleanup_banner"
    const val EXPIRED_OTP_CLEANUP_BUTTON = "inbox_expired_otp_cleanup_btn"
    const val CLEANUP_CONFIRM_DIALOG = "inbox_cleanup_confirm_dialog"
    const val CLEANUP_CONFIRM_BUTTON = "inbox_cleanup_confirm_btn"
    const val CLEANUP_CANCEL_BUTTON = "inbox_cleanup_cancel_btn"

    fun starredMessageRow(messageId: String): String = "inbox_starred_message_$messageId"

    fun starredMessageUnstarButton(messageId: String): String = "inbox_starred_message_unstar_$messageId"

    fun starredMessageStarIcon(messageId: String): String = "inbox_starred_message_star_icon_$messageId"

    fun filterChip(tab: InboxFilterTab): String = "inbox_filter_chip_${tab.name.lowercase()}"

    fun sortOption(mode: InboxSortMode): String = "inbox_sort_option_${mode.storageValue}"

    fun customFolderChip(folderName: String): String = "inbox_custom_folder_chip_${folderName.trim().lowercase()}"

    fun simFilterChip(subscriptionId: Int): String = "inbox_sim_filter_$subscriptionId"

    fun simBadge(threadKey: String): String = "inbox_sim_badge_$threadKey"

    fun threadRow(threadKey: String): String = "inbox_thread_$threadKey"

    fun threadSelectAvatar(threadKey: String): String = "inbox_thread_select_avatar_$threadKey"

    fun threadOverflowMenu(threadKey: String): String = "inbox_thread_overflow_menu_$threadKey"

    fun threadOverflowAction(
        threadKey: String,
        action: String,
    ): String = "inbox_thread_overflow_${action}_$threadKey"

    fun unreadBadge(threadKey: String): String = "inbox_unread_badge_$threadKey"

    fun draftBadge(threadKey: String): String = "inbox_draft_badge_$threadKey"

    fun draftPreview(threadKey: String): String = "inbox_draft_preview_$threadKey"

    fun archivedBadge(threadKey: String): String = "inbox_archived_badge_$threadKey"

    fun pinIndicator(threadKey: String): String = "inbox_pin_indicator_$threadKey"

    fun starIndicator(threadKey: String): String = "inbox_star_indicator_$threadKey"

    fun muteIndicator(threadKey: String): String = "inbox_mute_indicator_$threadKey"

    fun snoozeIndicator(threadKey: String): String = "inbox_snooze_indicator_$threadKey"

    fun moveToCategoryOption(category: SmsCategory): String = "inbox_move_to_category_${category.name.lowercase()}"

    fun moveToCustomFolderOption(folderName: String): String = "inbox_move_to_custom_folder_${folderName.trim().lowercase()}"

    fun retryMmsBadge(threadKey: String): String = "inbox_retry_mms_badge_$threadKey"

    fun failedSendBadge(threadKey: String): String = "inbox_failed_send_badge_$threadKey"
}

enum class PrimarySectionTab(
    val label: String,
) {
    MESSAGES("Messages"),
    REMINDERS("Reminders"),
    FINANCE("Finance"),
    SEARCH("Search"),
}

private const val CONTENT_OBSERVER_DEBOUNCE_MS = 200L
internal const val LAUNCHER_SHORTCUT_SYNC_DEBOUNCE_MS = 300L
private const val RESUME_RECONCILE_MIN_INTERVAL_MS = 60_000L
private const val STARRED_TIMESTAMP_REFRESH_INTERVAL_MS = 60_000L
private const val STATE_PENDING_NOTIFICATION_DESTINATION = "pending_notification_destination"
private const val STATE_PENDING_NOTIFICATION_REMINDER_ID = "pending_notification_reminder_id"

internal fun extractNotificationReminderIdFromIntent(source: Intent?): String? {
    if (source == null) return null
    return source
        .getStringExtra(NotificationActionContract.EXTRA_REMINDER_ID)
        ?.trim()
        ?.takeIf { it.isNotEmpty() }
}

internal fun clearNotificationDestinationIntentExtras(target: Intent?) {
    target?.removeExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION)
    target?.removeExtra(NotificationActionContract.EXTRA_REMINDER_ID)
}

internal fun shouldObserveStarredMessageItems(
    activeSection: PrimarySectionTab,
    highlightedSmsId: String?,
    isStarredInboxTabActive: Boolean,
): Boolean = activeSection == PrimarySectionTab.MESSAGES && highlightedSmsId == null && isStarredInboxTabActive

internal data class BulkBlockSenderSelection(
    val uniqueSenderAddresses: List<String>,
    val skippedNonBlockableCount: Int,
)

internal data class BulkBlockBannerPresentation(
    val message: String,
    val isError: Boolean,
    val offerUndo: Boolean,
)

data class InboxBlockedSenderFilter(
    private val enabledCompactSenders: Set<String> = emptySet(),
    private val enabledCanonicalSenders: Set<String> = emptySet(),
    val trustedSenders: List<String> = emptyList(),
) {
    private val compiledTrustedSenders: CompiledTrustedSenders =
        TrustedSenderMatcher.compile(trustedSenders)

    val hasEnabledSenderRules: Boolean
        get() = enabledCompactSenders.isNotEmpty() || enabledCanonicalSenders.isNotEmpty()

    fun isBlockedSingleSender(senderAddress: String?): Boolean {
        if (!hasEnabledSenderRules || senderAddress.isNullOrBlank()) return false
        val trimmed = senderAddress.trim()
        if (!InboxBulkBlockHelper.isSingleSenderAddress(trimmed)) return false
        if (compiledTrustedSenders.isTrusted(trimmed)) return false
        val compact = BlockRuleMatcher.compactSender(trimmed)
        if (compact.isEmpty()) return false
        if (compact in enabledCompactSenders) return true
        val canonical = SenderAddressNormalizer.DEFAULT.normalize(compact)
        return canonical.isNotEmpty() && canonical in enabledCanonicalSenders
    }

    fun filterVisibleThreads(threads: List<InboxThreadSummary>): List<InboxThreadSummary> {
        if (!hasEnabledSenderRules || threads.isEmpty()) return threads
        return threads.filterNot { isBlockedSingleSender(it.senderAddress) }
    }

    fun filterVisibleSearchMessages(messages: List<MessageMetaRecord>): List<MessageMetaRecord> {
        if (!hasEnabledSenderRules || messages.isEmpty()) return messages
        return messages.filterNot { isBlockedSingleSender(it.address) }
    }

    fun filterVisibleStarredMessages(messages: List<InboxStarredMessageItem>): List<InboxStarredMessageItem> {
        if (!hasEnabledSenderRules || messages.isEmpty()) return messages
        return messages.filterNot { isBlockedSingleSender(it.senderAddress) }
    }

    companion object {
        val EMPTY = InboxBlockedSenderFilter()

        fun compile(
            rules: List<BlockRuleItem>,
            trustedSenders: List<String>,
        ): InboxBlockedSenderFilter {
            val compact = HashSet<String>()
            val canonical = HashSet<String>()
            for (rule in rules) {
                if (!rule.isEnabled || rule.kind != BlockingRuleKind.SENDER) continue
                val normalized = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, rule.pattern)
                if (normalized.isEmpty()) continue
                compact.add(normalized)
                val canon = SenderAddressNormalizer.DEFAULT.normalize(normalized)
                if (canon.isNotEmpty()) {
                    canonical.add(canon)
                }
            }
            return InboxBlockedSenderFilter(
                enabledCompactSenders = compact,
                enabledCanonicalSenders = canonical,
                trustedSenders = trustedSenders.toList(),
            )
        }
    }
}

internal object InboxBulkBlockHelper {
    fun extractBlockableSenders(threads: List<InboxThreadSummary>): BulkBlockSenderSelection {
        val uniqueByNormalized = LinkedHashMap<String, String>()
        var skippedNonBlockableCount = 0
        for (rawAddress in threads.map { it.senderAddress }) {
            val cleaned = rawAddress.trim()
            if (!isSingleSenderAddress(cleaned)) {
                skippedNonBlockableCount += 1
                continue
            }
            val normalized = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, cleaned)
            if (normalized.isBlank()) {
                skippedNonBlockableCount += 1
            } else {
                uniqueByNormalized.putIfAbsent(normalized, cleaned)
            }
        }
        return BulkBlockSenderSelection(
            uniqueSenderAddresses = uniqueByNormalized.values.toList(),
            skippedNonBlockableCount = skippedNonBlockableCount,
        )
    }

    fun isSingleSenderAddress(trimmedAddress: String): Boolean =
        trimmedAddress.isNotEmpty() && trimmedAddress.indexOf(',') < 0 && trimmedAddress.indexOf(';') < 0

    fun countTrustedSenders(
        senderAddresses: List<String>,
        trustedSenders: Collection<String>,
    ): Int {
        if (senderAddresses.isEmpty() || trustedSenders.isEmpty()) return 0
        val compiled = TrustedSenderMatcher.compile(trustedSenders)
        return senderAddresses.count { compiled.isTrusted(it) }
    }

    fun formatBlockConfirmBody(
        resources: Resources,
        uniqueSenderCount: Int,
        trustedSenderCount: Int = 0,
        skippedNonBlockableCount: Int = 0,
    ): String =
        buildList {
            add(
                resources.getQuantityString(
                    R.plurals.inbox_block_senders_confirm_body,
                    uniqueSenderCount,
                    uniqueSenderCount,
                ),
            )
            if (trustedSenderCount > 0) {
                add(
                    resources.getQuantityString(
                        R.plurals.inbox_block_senders_confirm_trusted_warning,
                        trustedSenderCount,
                        trustedSenderCount,
                    ),
                )
            }
            if (skippedNonBlockableCount > 0) {
                add(
                    resources.getQuantityString(
                        R.plurals.inbox_block_senders_confirm_skipped_groups,
                        skippedNonBlockableCount,
                        skippedNonBlockableCount,
                    ),
                )
            }
        }.joinToString(separator = " ")

    fun formatBlockResultBanner(
        resources: Resources,
        result: BatchBlockSendersResult,
        skippedNonBlockableCount: Int = 0,
    ): BulkBlockBannerPresentation {
        val baseMessage =
            formatBlockResultBaseMessage(resources, result)
                ?: return BulkBlockBannerPresentation(
                    message = resources.getString(R.string.inbox_feedback_block_senders_none_blockable),
                    isError = true,
                    offerUndo = false,
                )
        val removedTrusted = result.removedTrustedCount
        val offerUndo = (result.newlyActiveCount > 0 || removedTrusted > 0) && result.canUndo
        val fullMessage =
            buildList {
                add(baseMessage)
                if (removedTrusted > 0) {
                    add(
                        resources.getQuantityString(
                            R.plurals.inbox_feedback_blocked_senders_untrusted_suffix,
                            removedTrusted,
                            removedTrusted,
                        ),
                    )
                }
                if (skippedNonBlockableCount > 0) {
                    add(
                        resources.getQuantityString(
                            R.plurals.inbox_feedback_blocked_senders_skipped_groups_suffix,
                            skippedNonBlockableCount,
                            skippedNonBlockableCount,
                        ),
                    )
                }
            }.joinToString(separator = " ")
        return BulkBlockBannerPresentation(
            message = fullMessage,
            isError = false,
            offerUndo = offerUndo,
        )
    }

    private fun formatBlockResultBaseMessage(
        resources: Resources,
        result: BatchBlockSendersResult,
    ): String? {
        val newlyActive = result.newlyActiveCount
        val alreadyBlocked = result.alreadyBlockedCount
        return when {
            newlyActive > 0 && alreadyBlocked > 0 ->
                resources.getQuantityString(
                    R.plurals.inbox_feedback_blocked_senders_with_already,
                    newlyActive,
                    newlyActive,
                    alreadyBlocked,
                )

            newlyActive > 0 ->
                resources.getQuantityString(
                    R.plurals.inbox_feedback_blocked_senders,
                    newlyActive,
                    newlyActive,
                )

            alreadyBlocked > 0 ->
                resources.getQuantityString(
                    R.plurals.inbox_feedback_senders_already_blocked,
                    alreadyBlocked,
                    alreadyBlocked,
                )

            else -> null
        }
    }

    fun formatUndoBlockResultMessage(
        resources: Resources,
        rollbackResult: RollbackBlockedSendersResult,
    ): String? {
        if (!rollbackResult.hasAnyReverted) return null
        return buildList {
            if (rollbackResult.revertedCount > 0) {
                add(
                    resources.getQuantityString(
                        R.plurals.inbox_feedback_unblocked_senders,
                        rollbackResult.revertedCount,
                        rollbackResult.revertedCount,
                    ),
                )
            }
            if (rollbackResult.restoredTrustedSenderCount > 0) {
                add(
                    resources.getQuantityString(
                        R.plurals.inbox_feedback_restored_trusted_senders,
                        rollbackResult.restoredTrustedSenderCount,
                        rollbackResult.restoredTrustedSenderCount,
                    ),
                )
            }
        }.joinToString(separator = " ")
    }

    suspend fun blockSenders(
        senderAddresses: List<String>,
        blockAction: suspend (List<String>) -> BatchBlockSendersResult,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<BatchBlockSendersResult> =
        withContext(ioDispatcher) {
            runCatchingNonCancellation { blockAction(senderAddresses) }
        }

    suspend fun rollbackSenders(
        createdRuleIds: List<String>,
        reEnabledRuleIds: List<String>,
        removedTrustedSenders: List<String> = emptyList(),
        rollbackAction: suspend (List<String>, List<String>, List<String>) -> RollbackBlockedSendersResult,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<RollbackBlockedSendersResult> =
        withContext(ioDispatcher) {
            runCatchingNonCancellation { rollbackAction(createdRuleIds, reEnabledRuleIds, removedTrustedSenders) }
        }
}

@AndroidEntryPoint
@Suppress("TooManyFunctions")
class MainActivity : FragmentActivity() {
    @Inject
    lateinit var getBootstrapMetadataUseCase: GetBootstrapMetadataUseCase

    @Inject
    lateinit var onboardingStateStore: OnboardingStateStore

    @Inject
    lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject
    lateinit var smsRoleController: SmsRoleController

    @Inject
    lateinit var backgroundInboxSorter: BackgroundInboxSorter

    @Inject
    lateinit var legacyDatabaseImporter: Lazy<LegacyDatabaseImporter>

    @Inject
    lateinit var directBootScheduleCoordinator: DirectBootScheduleCoordinator

    @Inject
    lateinit var privateSmsDatabase: Lazy<PrivateSmsDatabase>

    @Inject
    lateinit var vaultPreRegisteredContactsStore: Lazy<VaultPreRegisteredContactsStore>

    @Inject
    lateinit var vaultTrashStateMachine: Lazy<VaultTrashStateMachine>

    @Inject
    lateinit var telephonySyncReconciler: Lazy<TelephonySyncReconciler>

    @Inject
    lateinit var smsBatchIngestor: Lazy<SqlCipherTelephonySmsBatchIngestor>

    @Inject
    lateinit var vaultAuthSessionManager: Lazy<VaultAuthSessionManager>

    @Inject
    lateinit var launcherAliasManager: Lazy<LauncherAliasManager>

    @Inject
    lateinit var financeAuthSessionManager: Lazy<FinanceAuthSessionManager>

    @Inject
    lateinit var defaultSmsRoleController: Lazy<DefaultSmsRoleController>

    @Inject
    lateinit var vaultBiometricAuthenticator: VaultBiometricAuthenticator

    @Inject
    lateinit var mmsTransportCoordinator: Lazy<MmsTransportCoordinator>

    @Inject
    lateinit var draftMmsAttachmentStore: Lazy<DraftMmsAttachmentStore>

    @Inject
    lateinit var telephonyThreadRepository: Lazy<TelephonyThreadRepository>

    @Inject
    lateinit var sharedTelephonyContentObserver: Lazy<SharedTelephonyContentObserver>

    @Volatile
    internal var isVaultRouteActive: Boolean = false
        private set

    @Inject
    lateinit var scopedInboxRepository: Lazy<ScopedInboxRepository>

    @Inject
    lateinit var swipeGesturePreferencesStore: Lazy<SwipeGesturePreferencesStore>

    @Inject
    lateinit var settingsExperiencePreferencesStore: Lazy<SettingsExperiencePreferencesStore>

    @Inject
    lateinit var defaultInboxTabPreferencesStore: Lazy<DefaultInboxTabPreferencesStore>

    @Inject
    lateinit var customFolderDao: Lazy<CustomFolderDao>

    @Inject
    lateinit var smsNotificationDispatcher: Lazy<SmsNotificationDispatcher>

    @Inject
    lateinit var contactsResolver: ContactsResolver

    @Inject
    lateinit var appSecurityPreferencesStore: Lazy<AppSecurityPreferencesStore>

    @Inject
    lateinit var localDeviceIntegrityDetector: Lazy<LocalDeviceIntegrityDetector>

    @Inject
    lateinit var otpExpiryPreferencesStore: Lazy<OtpExpiryPreferencesStore>

    @Inject
    lateinit var databaseRecoveryController: DatabaseRecoveryController

    @Inject
    lateinit var wholeAppFlagSecurePreferencesStore: Lazy<WholeAppFlagSecurePreferencesStore>

    @Inject
    lateinit var otpClipboardAutoClearPreferencesStore: Lazy<OtpClipboardAutoClearPreferencesStore>

    @Inject
    lateinit var activeSimProvider: Lazy<ActiveSimProvider>

    @Inject
    lateinit var outboundSmsCustodyHandler: Lazy<OutboundSmsCustodyHandler>

    @Inject
    lateinit var mmsAttachmentUriLoader: Lazy<MmsAttachmentUriLoader>

    @Inject
    lateinit var mmsCarrierConfigResolver: Lazy<MmsCarrierConfigResolver>

    @Inject
    lateinit var mmsAttachmentPreparer: Lazy<MmsAttachmentPreparer>

    @Inject
    lateinit var foregroundActivityTracker: AppForegroundActivityTracker

    @Inject
    lateinit var blockRuleMatcher: Lazy<BlockRuleMatcher>

    @Inject
    lateinit var blockingRepository: Lazy<BlockingRepository>

    @Inject
    lateinit var retentionCleanupWorkerFactory: Lazy<RetentionCleanupWorkerFactory>

    private val lastSyncedShortcutSignature = AtomicReference<LauncherShortcutSyncSignature?>(null)
    private val lastScheduleReconcileEpochMs = AtomicLong(0L)
    private val resumeSyncCoordinator = ResumeSyncCoordinator(RESUME_RECONCILE_MIN_INTERVAL_MS)
    private val vaultTrashCoordinator: ConversationVaultTrashCoordinator by lazyConversationVaultTrashCoordinator(
        privateSmsDatabase = { privateSmsDatabase },
        vaultTrashStateMachine = { vaultTrashStateMachine },
        telephonySyncReconciler = { telephonySyncReconciler },
        backgroundInboxSorter = { backgroundInboxSorter },
        smsNotificationDispatcher = { smsNotificationDispatcher },
        telephonyThreadRepository = { telephonyThreadRepository },
        draftMmsAttachmentStore = { draftMmsAttachmentStore },
    )

    private data class ConversationDeepLinkPayload(
        val senderAddress: String,
        val threadId: Long,
    )

    internal data class PendingComposeLaunchDraft(
        val recipients: String,
        val body: String,
        val attachmentUris: List<String> = emptyList(),
        val directShareShortcutId: String = "",
    )

    private val pendingComposeDraft = MutableStateFlow<PendingComposeLaunchDraft?>(null)
    internal val pendingComposeDraftState: StateFlow<PendingComposeLaunchDraft?> = pendingComposeDraft.asStateFlow()
    private val pendingConversationDeepLink = MutableStateFlow<ConversationDeepLinkPayload?>(null)
    private val pendingNotificationDestination = MutableStateFlow<String?>(null)
    private val pendingNotificationReminderId = MutableStateFlow<String?>(null)
    private val pendingBlockingHandoff = MutableStateFlow<PendingBlockingHandoff?>(null)
    private val pendingVaultLockPinSetupHandoff = MutableStateFlow<PendingVaultLockPinSetupHandoff?>(null)
    private var pendingComposeIntentJob: Job? = null
    internal var composeGrantIoDispatcher: CoroutineDispatcher = Dispatchers.IO
    internal var composePackageManagerProvider: () -> PackageManager = { packageManager }

    private val newIntentListener =
        Consumer<Intent> { incoming ->
            handleComposeIntentAsync(
                source = incoming,
                clearExtrasAfterSnapshot = true,
            )
            extractConversationDeepLinkFromActivityIntent(incoming)?.let { deepLink ->
                clearConversationDeepLinkExtras(incoming)
                pendingConversationDeepLink.value = deepLink
            }
            extractNotificationDestinationFromActivityIntent(incoming)?.let { destination ->
                setIntent(incoming)
                pendingNotificationDestination.value = destination
                pendingNotificationReminderId.value = extractNotificationReminderIdFromIntent(incoming)
            }
            BubbleMainActivityHandoff.extractBlockingHandoff(incoming)?.let { handoff ->
                BubbleMainActivityHandoff.clearBlockingHandoffExtras(incoming)
                pendingBlockingHandoff.value = handoff
            }
            BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(incoming)?.let { handoff ->
                BubbleMainActivityHandoff.clearVaultLockPinSetupHandoffExtras(incoming)
                pendingVaultLockPinSetupHandoff.value = handoff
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

        handleComposeIntentAsync(
            source = intent,
            clearExtrasAfterSnapshot = false,
        )
        extractConversationDeepLinkFromActivityIntent(intent)?.let { deepLink ->
            pendingConversationDeepLink.value = deepLink
        }
        extractNotificationDestinationFromActivityIntent(intent)?.let { destination ->
            pendingNotificationDestination.value = destination
            pendingNotificationReminderId.value = extractNotificationReminderIdFromIntent(intent)
        }
        BubbleMainActivityHandoff.extractBlockingHandoff(intent)?.let { handoff ->
            BubbleMainActivityHandoff.clearBlockingHandoffExtras(intent)
            pendingBlockingHandoff.value = handoff
        }
        BubbleMainActivityHandoff.extractVaultLockPinSetupHandoff(intent)?.let { handoff ->
            BubbleMainActivityHandoff.clearVaultLockPinSetupHandoffExtras(intent)
            pendingVaultLockPinSetupHandoff.value = handoff
        }
        if (pendingNotificationDestination.value == null) {
            savedInstanceState
                ?.getString(STATE_PENDING_NOTIFICATION_DESTINATION)
                ?.takeIf { it.isNotBlank() }
                ?.let { restoredDestination ->
                    pendingNotificationDestination.value = restoredDestination
                }
        }
        if (pendingNotificationReminderId.value == null) {
            savedInstanceState
                ?.getString(STATE_PENDING_NOTIFICATION_REMINDER_ID)
                ?.takeIf { it.isNotBlank() }
                ?.let { restoredReminderId ->
                    pendingNotificationReminderId.value = restoredReminderId
                }
        }
        addOnNewIntentListener(newIntentListener)

        setContent {
            val themeState by themePreferenceStore.themeState.collectAsStateWithLifecycle()
            val systemDark = isSystemInDarkTheme()
            val useDark =
                resolveUseDarkTheme(
                    themePreference = themeState.themePreference,
                    systemDark = systemDark,
                )

            LaunchedEffect(useDark) {
                enableEdgeToEdge(
                    statusBarStyle =
                        if (useDark) {
                            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                            )
                        },
                    navigationBarStyle =
                        if (useDark) {
                            SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                        } else {
                            SystemBarStyle.light(
                                android.graphics.Color.TRANSPARENT,
                                android.graphics.Color.TRANSPARENT,
                            )
                        },
                )
            }

            MySmsTheme(
                themePreference = themeState.themePreference,
                dynamicColor = themeState.dynamicColor,
            ) {
                val onboardingState by onboardingStateStore.completionState.collectAsStateWithLifecycle()
                val composeDraft by pendingComposeDraft.collectAsStateWithLifecycle()
                val conversationDeepLink by pendingConversationDeepLink.collectAsStateWithLifecycle()
                val notificationDestination by pendingNotificationDestination.collectAsStateWithLifecycle()
                val notificationReminderId by pendingNotificationReminderId.collectAsStateWithLifecycle()
                val blockingHandoff by pendingBlockingHandoff.collectAsStateWithLifecycle()
                val vaultLockPinSetupHandoff by pendingVaultLockPinSetupHandoff.collectAsStateWithLifecycle()
                val authSessionManager = remember { vaultAuthSessionManager.get() }
                val isVaultUnlocked by authSessionManager.isUnlocked.collectAsStateWithLifecycle()
                val vaultSessionMode by authSessionManager.vaultSessionMode.collectAsStateWithLifecycle()
                val hideVaultEntryPoints by authSessionManager.isHideVaultEntryPointsEnabled.collectAsStateWithLifecycle()
                val activeLauncherIconPreset by
                    produceState(initialValue = LauncherIconPreset.DEFAULT) {
                        val presetFlow =
                            withContext(Dispatchers.IO) {
                                runCatchingNonCancellation {
                                    launcherAliasManager.get().selectedPreset
                                }.getOrNull()
                            }
                        presetFlow?.collect { nextPreset ->
                            if (nextPreset != value) {
                                value = nextPreset
                            }
                        }
                    }
                val securityPreferencesStore = remember { appSecurityPreferencesStore.get() }
                val otpClipboardAutoClearSeconds by securityPreferencesStore.otpClipboardAutoClearSeconds.collectAsStateWithLifecycle()
                val databaseRecoveryState by databaseRecoveryController.recoveryState.collectAsStateWithLifecycle()
                var dismissedKeyRecoveryForSession by rememberSaveable { mutableStateOf(false) }
                val otpExpiryStore = remember { otpExpiryPreferencesStore.get() }
                val otpExpiryMinutes by otpExpiryStore.expiryMinutes.collectAsStateWithLifecycle()
                val deviceIntegrityAssessment by
                    produceState(initialValue = DeviceIntegrityAssessment()) {
                        value =
                            withContext(Dispatchers.IO) {
                                localDeviceIntegrityDetector.get().assess()
                            }
                    }
                var isDeviceIntegrityWarningDismissed by rememberSaveable { mutableStateOf(false) }
                var isRootWarningDismissalHydrated by remember { mutableStateOf(false) }

                // Clear app-layer caches, preferences, and unlocked session state when "Erase all app data" runs.
                DisposableEffect(securityPreferencesStore, otpExpiryStore, authSessionManager) {
                    val erasureListener: () -> Unit = {
                        InboxAvatarBitmapCache.clear()
                        InboxUnreadWidgetProvider.clearWidgetsForErasure(this@MainActivity)
                        UpcomingBillsWidgetProvider.clearWidgetsForErasure(this@MainActivity)
                        PassbookQuickAddWidgetProvider.clearWidgetsForErasure(this@MainActivity)
                        ConversationShortcutManager.clearAllShortcuts(this@MainActivity)
                        securityPreferencesStore.clearAll()
                        otpExpiryStore.clearAll()
                        authSessionManager.lockSession()
                        runCatching { financeAuthSessionManager.get().lockSession() }
                        isDeviceIntegrityWarningDismissed = false
                        dismissedKeyRecoveryForSession = false
                    }
                    DatabaseDataErasureNotifier.registerListener(erasureListener)
                    onDispose {
                        DatabaseDataErasureNotifier.unregisterListener(erasureListener)
                    }
                }

                // Surface explicit user-confirmed SQLCipher key-unwrap recovery before normal workspace UI.
                val shouldShowDatabaseRecovery =
                    databaseRecoveryState is DatabaseKeyRecoveryState.ResetCompleted ||
                        (databaseRecoveryState is DatabaseKeyRecoveryState.KeyUnwrapFailed && !dismissedKeyRecoveryForSession)

                AppLockSecurityGateHost(
                    authSessionManager = authSessionManager,
                    securityPreferencesStore = securityPreferencesStore,
                    biometricAuthenticator = vaultBiometricAuthenticator,
                    appName = bootstrapMetadata.appName,
                    presentation = AppLockGatePresentation.OVERLAY,
                    extraTimerActive = isVaultUnlocked,
                    onResumeTimeoutCheck = { financeAuthSessionManager.get().checkAutoLockOnTimeout() },
                    bypassGate = shouldShowDatabaseRecovery,
                    isAdditionalLoadingActive = onboardingState == OnboardingCompletionState.Loading,
                    loadingContent = {
                        AccessibleStatePlaceholder(
                            kind = AccessibleStatePlaceholderKind.Loading,
                            message = stringResource(R.string.app_loading_state_message),
                            containerColor = MaterialTheme.colorScheme.surface,
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .testTag(InboxTestTags.LOADING_GATE),
                        )
                    },
                ) { securityState ->
                    val isAuthStateHydrated = securityState.isAuthStateHydrated
                    val isAppLockRequired = securityState.isAppLockRequired
                    val isAppLocked = securityState.isAppLocked

                    // Reconcile explicit SQLCipher-persisted security settings into AppSecurityPreferencesStore
                    // once cold-start onboarding/auth hydration completes so Settings and MainActivity stay unified.
                    // SettingsRoute updates AppSecurityPreferencesStore directly on user changes, so a single
                    // sequential one-shot read avoids concurrent DB initialization and extra Room Flow observers
                    // during cold start.
                    LaunchedEffect(onboardingState, isAuthStateHydrated, securityPreferencesStore) {
                        if (onboardingState == OnboardingCompletionState.Completed && isAuthStateHydrated) {
                            reconcileSecurityPreferencesFromMetadata(securityPreferencesStore)
                        }
                    }

                    // Hydrate and observe persisted root/tamper warning dismissal from WholeAppFlagSecurePreferencesStore
                    // once onboarding and auth hydration complete so Inbox and Settings stay in sync across cold restarts.
                    LaunchedEffect(onboardingState, isAuthStateHydrated) {
                        if (onboardingState == OnboardingCompletionState.Completed && isAuthStateHydrated) {
                            val dismissedFlow =
                                withContext(Dispatchers.IO) {
                                    runCatchingNonCancellation {
                                        wholeAppFlagSecurePreferencesStore.get().observeRootWarningDismissed()
                                    }.getOrNull()
                                }
                            if (dismissedFlow != null) {
                                dismissedFlow.collect { dismissed ->
                                    if (dismissed) {
                                        isDeviceIntegrityWarningDismissed = true
                                    }
                                    isRootWarningDismissalHydrated = true
                                }
                            } else {
                                isRootWarningDismissalHydrated = true
                            }
                        }
                    }

                    if (shouldShowDatabaseRecovery) {
                        DatabaseRecoveryOverlay(
                            recoveryState = databaseRecoveryState,
                            onConfirmReset = { databaseRecoveryController.resetCorruptedAppDatabase() },
                            onContinueTemporarySession = { dismissedKeyRecoveryForSession = true },
                            onRestartApp = {
                                restartApplicationProcess(this@MainActivity)
                            },
                        )
                    } else {
                        val navController = rememberNavController()
                        val preLockScope = rememberCoroutineScope()
                        val inboxSnackbarHostState = remember { SnackbarHostState() }
                        var isRoleHeld by remember { mutableStateOf(true) }
                        var roleRefreshGeneration by remember { mutableIntStateOf(0) }
                        val roleRefreshCoordinator =
                            remember(preLockScope) {
                                AsyncRoleRefreshCoordinator(scope = preLockScope)
                            }
                        val defaultSmsRoleLauncher =
                            androidx.activity.compose.rememberLauncherForActivityResult(
                                contract = ActivityResultContracts.StartActivityForResult(),
                            ) {
                                val previouslyHeld = isRoleHeld
                                val onboardingCompleted = onboardingState == OnboardingCompletionState.Completed
                                roleRefreshCoordinator.launchRolePickerReturn(
                                    readRoleAndSync = {
                                        val currentlyHeld = smsRoleController.isSmsRoleHeld()
                                        backgroundInboxSorter.syncAuthorizationState()
                                        if (onboardingCompleted && currentlyHeld) {
                                            backgroundInboxSorter.refreshInboxIfAuthorized()
                                        }
                                        currentlyHeld
                                    },
                                    onResultOnMain = { currentlyHeld, isLatestGeneration ->
                                        if (isLatestGeneration) {
                                            isRoleHeld = currentlyHeld
                                        }
                                        roleRefreshGeneration += 1
                                        if (onboardingCompleted && currentlyHeld && !previouslyHeld) {
                                            preLockScope.launchGuarded(Dispatchers.IO) {
                                                resumeSyncCoordinator.reconcileOnResumeIfNeeded(
                                                    roleRestored = true,
                                                    readFingerprint = {
                                                        readTelephonyProviderFingerprint(
                                                            this@MainActivity.contentResolver,
                                                        )
                                                    },
                                                    reconcileFull = {
                                                        telephonySyncReconciler.get().reconcileWithProvider()
                                                    },
                                                )
                                            }
                                        }
                                    },
                                )
                            }

                        fun requestDefaultSmsRoleInline() {
                            launchInlineDefaultSmsRolePicker(
                                smsRoleController = smsRoleController,
                                roleLauncher = defaultSmsRoleLauncher,
                                createFallbackPickerIntent = {
                                    defaultSmsRoleController.get().createSwitchDefaultSmsAppSettingsIntent()
                                },
                                onFallbackOpenSettings = {
                                    navController.navigate(AppRoutes.Settings) {
                                        launchSingleTop = true
                                    }
                                },
                            )
                        }
                        var highlightedSmsId by remember { mutableStateOf<String?>(null) }
                        var focusedBillReminderId by remember { mutableStateOf<String?>(null) }
                        var focusedPassbookTransactionId by rememberSaveable { mutableStateOf<String?>(null) }
                        var pendingPassbookAddCashRequest by rememberSaveable { mutableStateOf(false) }
                        var pendingVaultLockAction by remember { mutableStateOf<PendingVaultLockAction?>(null) }
                        var preLockPinError by remember { mutableStateOf<String?>(null) }
                        var isConfiguringPreLockPin by remember { mutableStateOf(false) }
                        var activeSection by rememberSaveable { mutableStateOf(PrimarySectionTab.MESSAGES) }
                        var launchedBackupFromOnboarding by rememberSaveable { mutableStateOf(false) }
                        var completedBackupRestoreDuringOnboarding by rememberSaveable { mutableStateOf(false) }
                        val launchRemindersFinanceUnlock =
                            rememberFinanceUnlockLauncher(
                                activity = this@MainActivity,
                                financeAuthSessionManager = financeAuthSessionManager.get(),
                                vaultBiometricAuthenticator = vaultBiometricAuthenticator,
                            )

                        fun selectHubSection(nextSection: PrimarySectionTab) {
                            val leavingFinance =
                                activeSection == PrimarySectionTab.FINANCE && nextSection != PrimarySectionTab.FINANCE
                            val leavingRemindersToNonFinance =
                                activeSection == PrimarySectionTab.REMINDERS &&
                                    nextSection != PrimarySectionTab.REMINDERS &&
                                    nextSection != PrimarySectionTab.FINANCE
                            if (leavingFinance || leavingRemindersToNonFinance) {
                                financeAuthSessionManager.get().lockSession()
                            }
                            if (leavingFinance) {
                                pendingPassbookAddCashRequest = false
                            }
                            activeSection = nextSection
                        }

                        fun navigateToHub(section: PrimarySectionTab) {
                            selectHubSection(section)
                            navController.navigateToInboxHub()
                        }

                        val trashUndoMessages = remember { this@MainActivity.trashUndoMessages() }
                        val accessibilityManager = LocalAccessibilityManager.current
                        val trashUndoCoordinator =
                            remember(
                                inboxSnackbarHostState,
                                preLockScope,
                                trashUndoMessages,
                                vaultTrashCoordinator,
                                accessibilityManager,
                            ) {
                                TrashUndoCoordinator(
                                    snackbarHostState = inboxSnackbarHostState,
                                    scope = preLockScope,
                                    messages = trashUndoMessages,
                                    restoreTrashedMetaIds = vaultTrashCoordinator::restoreTrashedMetaIds,
                                    dismissMode = TrashUndoDismissMode.DISMISS_IMMEDIATELY,
                                    accessibilityManager = accessibilityManager,
                                )
                            }

                        fun showTrashUndoSnackbar(movedIds: List<Long>) {
                            trashUndoCoordinator.showTrashUndoSnackbar(movedIds = movedIds)
                        }
                        val startDestination: Any =
                            remember {
                                if (onboardingState == OnboardingCompletionState.Completed) {
                                    AppRoutes.Inbox
                                } else {
                                    AppRoutes.Onboarding
                                }
                            }

                        LaunchedEffect(composeDraft, onboardingState, isAuthStateHydrated, isAppLocked) {
                            if (onboardingState != OnboardingCompletionState.Completed || !isAuthStateHydrated || isAppLocked) {
                                return@LaunchedEffect
                            }
                            val draft = composeDraft ?: return@LaunchedEffect
                            pendingComposeDraft.value = null
                            clearComposeExtras(intent)
                            val resolvedRecipients =
                                if (draft.recipients.isNotBlank() || draft.directShareShortcutId.isBlank()) {
                                    draft.recipients
                                } else {
                                    withContext(composeGrantIoDispatcher) {
                                        val isDisguisedAlias =
                                            runCatchingNonCancellation {
                                                launcherAliasManager.get().selectedPreset.value != LauncherIconPreset.DEFAULT
                                            }.getOrDefault(true)
                                        resolveDirectShareShortcutRecipient(
                                            shortcutId = draft.directShareShortcutId,
                                            policy =
                                                DirectShareResolutionPolicy(
                                                    isAuthStateHydrated = isAuthStateHydrated,
                                                    isAppLocked = isAppLocked,
                                                    isAppLockEnabled = securityState.isAppLockEnabled,
                                                    hasPinStorageReadError = securityState.hasPinStorageReadError,
                                                    isDecoyVaultActive =
                                                        authSessionManager.vaultSessionMode.value == VaultSessionMode.UNLOCKED_DECOY,
                                                    isDisguisedLauncherAliasActive = isDisguisedAlias,
                                                ),
                                            sources =
                                                DirectShareLookupSources(
                                                    inboxThreadSummaryDaoProvider = {
                                                        privateSmsDatabase.get().inboxThreadSummaryDao()
                                                    },
                                                    vaultTrashDaoProvider = { privateSmsDatabase.get().vaultTrashDao() },
                                                    blockRuleMatcherProvider = { blockRuleMatcher.get() },
                                                    vaultMembershipResolverProvider = {
                                                        val db = privateSmsDatabase.get()
                                                        VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
                                                    },
                                                    contactsResolverProvider = { contactsResolver },
                                                    threadParticipantsLoader = { threadId ->
                                                        telephonyThreadRepository.get().loadThreadParticipants(threadId)
                                                    },
                                                    selfNumbersProvider = {
                                                        activeSimProvider.get().getActiveSims().mapNotNull { slot ->
                                                            slot.phoneNumber?.trim()?.takeIf(String::isNotEmpty)
                                                        }
                                                    },
                                                ),
                                        )
                                    }
                                }
                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                navController.navigate(AppRoutes.Inbox) {
                                    popUpTo<AppRoutes.Onboarding> { inclusive = true }
                                }
                            }
                            navController.navigate(
                                AppRoutes.composeRouteWithAttachments(
                                    recipients = resolvedRecipients,
                                    body = draft.body,
                                    attachmentUris = draft.attachmentUris,
                                ),
                            ) {
                                launchSingleTop = true
                            }
                        }

                        LaunchedEffect(conversationDeepLink, onboardingState, isAppLocked) {
                            if (onboardingState != OnboardingCompletionState.Completed || isAppLocked) {
                                return@LaunchedEffect
                            }
                            val target = conversationDeepLink ?: return@LaunchedEffect
                            pendingConversationDeepLink.value = null
                            clearConversationDeepLinkExtras(intent)
                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                navController.navigate(AppRoutes.Inbox) {
                                    popUpTo<AppRoutes.Onboarding> { inclusive = true }
                                }
                            }
                            navController.navigate(
                                AppRoutes.conversationRoute(
                                    senderAddress = target.senderAddress,
                                    threadId = target.threadId,
                                ),
                            ) {
                                launchSingleTop = true
                            }
                        }

                        LaunchedEffect(notificationDestination, notificationReminderId, onboardingState, isAppLocked) {
                            if (onboardingState != OnboardingCompletionState.Completed || isAppLocked) {
                                return@LaunchedEffect
                            }
                            val destination = notificationDestination ?: return@LaunchedEffect
                            val targetReminderId = notificationReminderId
                            pendingNotificationDestination.value = null
                            pendingNotificationReminderId.value = null
                            clearNotificationDestinationExtras(intent)
                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                navController.navigate(AppRoutes.Inbox) {
                                    popUpTo<AppRoutes.Onboarding> { inclusive = true }
                                }
                            }
                            when (destination) {
                                NotificationActionContract.DESTINATION_REMINDERS -> {
                                    if (targetReminderId != null) {
                                        focusedBillReminderId = targetReminderId
                                    }
                                    navigateToHub(PrimarySectionTab.REMINDERS)
                                }
                                NotificationActionContract.DESTINATION_SCHEDULER -> {
                                    navController.navigate(SchedulerDestination()) {
                                        launchSingleTop = true
                                    }
                                }
                                NotificationActionContract.DESTINATION_PASSBOOK -> {
                                    navigateToHub(PrimarySectionTab.FINANCE)
                                }
                                NotificationActionContract.DESTINATION_PASSBOOK_ADD_CASH -> {
                                    pendingPassbookAddCashRequest = true
                                    navigateToHub(PrimarySectionTab.FINANCE)
                                }
                                NotificationActionContract.DESTINATION_BACKUP_SETTINGS -> {
                                    navController.navigate(AppRoutes.Backup) {
                                        launchSingleTop = true
                                    }
                                }
                            }
                        }

                        LaunchedEffect(blockingHandoff, onboardingState, isAppLocked) {
                            if (onboardingState != OnboardingCompletionState.Completed || isAppLocked) {
                                return@LaunchedEffect
                            }
                            val handoff = blockingHandoff ?: return@LaunchedEffect
                            pendingBlockingHandoff.value = null
                            BubbleMainActivityHandoff.clearBlockingHandoffExtras(intent)
                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                navController.navigate(AppRoutes.Inbox) {
                                    popUpTo<AppRoutes.Onboarding> { inclusive = true }
                                }
                            }
                            navController.navigate(
                                AppRoutes.blockingRoute(
                                    sender = handoff.sender,
                                    reportBody = handoff.reportBody,
                                    openReport = handoff.openReport,
                                    incidentTimestampEpochMillis = handoff.incidentTimestampEpochMillis,
                                    subscriptionId = handoff.subscriptionId,
                                ),
                            ) {
                                launchSingleTop = true
                            }
                        }

                        LaunchedEffect(vaultLockPinSetupHandoff, onboardingState, isAppLocked) {
                            if (onboardingState != OnboardingCompletionState.Completed || isAppLocked) {
                                return@LaunchedEffect
                            }
                            val handoff = vaultLockPinSetupHandoff ?: return@LaunchedEffect
                            pendingVaultLockPinSetupHandoff.value = null
                            BubbleMainActivityHandoff.clearVaultLockPinSetupHandoffExtras(intent)
                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                navController.navigate(AppRoutes.Inbox) {
                                    popUpTo<AppRoutes.Onboarding> { inclusive = true }
                                }
                            }
                            if (!vaultAuthSessionManager.get().isPinConfigured.value) {
                                preLockPinError = null
                                pendingVaultLockAction =
                                    PendingVaultLockAction.Conversation(
                                        senderAddress = handoff.senderAddress,
                                        threadId = handoff.threadId,
                                        onLocked = {},
                                    )
                            } else {
                                preLockScope.launchGuarded(Dispatchers.IO) {
                                    vaultTrashCoordinator.transitionSenderInVaultTrash(
                                        senderAddress = handoff.senderAddress,
                                        threadId = handoff.threadId,
                                        moveToTrash = false,
                                    )
                                }
                            }
                        }

                        var lastReadContactsPerm by remember {
                            mutableStateOf(contactsResolver.hasReadContactsPermission())
                        }
                        var lastContactsCacheGen by remember {
                            mutableLongStateOf((contactsResolver as? AndroidContactsResolver)?.cacheGeneration ?: 0L)
                        }
                        LifecycleResumeEffect(contactsResolver, onboardingState) {
                            val currentPerm = contactsResolver.hasReadContactsPermission()
                            val currentGen = (contactsResolver as? AndroidContactsResolver)?.cacheGeneration ?: 0L
                            val permChanged = currentPerm != lastReadContactsPerm
                            val cacheChanged = currentGen != lastContactsCacheGen
                            if (permChanged || cacheChanged) {
                                lastReadContactsPerm = currentPerm
                                lastContactsCacheGen = currentGen
                                if (permChanged) {
                                    contactsResolver.clearCache()
                                }
                                InboxAvatarBitmapCache.clear()
                                if (onboardingState == OnboardingCompletionState.Completed) {
                                    preLockScope.launchGuarded(Dispatchers.IO) {
                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                        runSuspendCatching {
                                            telephonySyncReconciler
                                                .get()
                                                .refreshContactDisplayTitlesIfNeeded(force = permChanged)
                                        }
                                    }
                                }
                            }
                            onPauseOrDispose { }
                        }

                        var availableSims by remember { mutableStateOf<List<ActiveSimSlot>>(emptyList()) }
                        var selectedSimSubscriptionId by rememberSaveable { mutableStateOf<Int?>(null) }
                        LifecycleResumeEffect(activeSimProvider) {
                            preLockScope.launch(Dispatchers.IO) {
                                val sims =
                                    runCatchingNonCancellation {
                                        activeSimProvider.get().getActiveSims()
                                    }.getOrDefault(emptyList())
                                withContext(Dispatchers.Main) {
                                    availableSims = sims
                                    if (selectedSimSubscriptionId != null &&
                                        sims.none { it.subscriptionId == selectedSimSubscriptionId }
                                    ) {
                                        selectedSimSubscriptionId = null
                                    }
                                }
                            }
                            onPauseOrDispose { }
                        }

                        LifecycleResumeEffect(directBootScheduleCoordinator) {
                            val nowMs = System.currentTimeMillis()
                            val previousMs = lastScheduleReconcileEpochMs.get()
                            val shouldReconcileSchedule =
                                previousMs == 0L || nowMs - previousMs >= RESUME_RECONCILE_MIN_INTERVAL_MS
                            if (shouldReconcileSchedule && lastScheduleReconcileEpochMs.compareAndSet(previousMs, nowMs)) {
                                preLockScope.launchGuarded(Dispatchers.IO) {
                                    directBootScheduleCoordinator.reconcileAll(
                                        ReconcileReason.FOREGROUND_RESUME,
                                    )
                                }
                            }
                            onPauseOrDispose { }
                        }

                        HostRoleResumeRefreshEffect(
                            onboardingState = onboardingState,
                            smsRoleController = smsRoleController,
                            backgroundInboxSorter = backgroundInboxSorter,
                            roleRefreshCoordinator = roleRefreshCoordinator,
                            currentIsRoleHeld = { isRoleHeld },
                            onRoleStateUpdated = { currentlyHeld, previouslyHeld ->
                                isRoleHeld = currentlyHeld
                                if (onboardingState == OnboardingCompletionState.Completed && currentlyHeld) {
                                    val nowMs = System.currentTimeMillis()
                                    val roleRestored = !previouslyHeld
                                    if (
                                        resumeSyncCoordinator.tryClaimResumeSyncWindow(
                                            nowMs = nowMs,
                                            roleRestored = roleRestored,
                                        )
                                    ) {
                                        preLockScope.launchGuarded(Dispatchers.IO) {
                                            resumeSyncCoordinator.reconcileOnResumeIfNeeded(
                                                roleRestored = roleRestored,
                                                readFingerprint = {
                                                    readTelephonyProviderFingerprint(this@MainActivity.contentResolver)
                                                },
                                                reconcileFull = {
                                                    telephonySyncReconciler.get().reconcileWithProvider()
                                                },
                                            )
                                        }
                                    }
                                }
                            },
                        )

                        val reducedMotion = rememberReducedMotionEnabled()
                        val onboardingTransitions = remember(reducedMotion) { AppNavigationTransitions.onboardingSpecs(reducedMotion) }
                        val modalTransitions = remember(reducedMotion) { AppNavigationTransitions.modalSpecs(reducedMotion) }
                        val securityTransitions = AppNavigationTransitions.securitySpecs()
                        var inboxFilterResetToken by rememberSaveable { mutableIntStateOf(0) }
                        val currentSecuritySnapshot =
                            SecuritySessionSnapshot(
                                isAppLocked = isAppLocked,
                                isVaultUnlocked = isVaultUnlocked,
                                isDecoyMode = vaultSessionMode == VaultSessionMode.UNLOCKED_DECOY,
                            )
                        var previousSecuritySnapshot by remember { mutableStateOf(currentSecuritySnapshot) }
                        LaunchedEffect(currentSecuritySnapshot) {
                            val shouldReset =
                                shouldResetInboxFiltersForSecurityTransition(
                                    previous = previousSecuritySnapshot,
                                    current = currentSecuritySnapshot,
                                )
                            previousSecuritySnapshot = currentSecuritySnapshot
                            if (shouldReset) {
                                selectedSimSubscriptionId = null
                                inboxFilterResetToken += 1
                            }
                        }

                        Box(modifier = Modifier.fillMaxSize()) {
                            NavHost(
                                navController = navController,
                                startDestination = startDestination,
                                enterTransition = {
                                    AppNavigationTransitions.defaultSpecs(this, reducedMotion).enter
                                },
                                exitTransition = {
                                    AppNavigationTransitions.defaultSpecs(this, reducedMotion).exit
                                },
                                popEnterTransition = {
                                    AppNavigationTransitions.defaultSpecs(this, reducedMotion).popEnter
                                },
                                popExitTransition = {
                                    AppNavigationTransitions.defaultSpecs(this, reducedMotion).popExit
                                },
                            ) {
                                composable<AppRoutes.Onboarding>(
                                    enterTransition = { onboardingTransitions.enter },
                                    exitTransition = { onboardingTransitions.exit },
                                    popEnterTransition = { onboardingTransitions.popEnter },
                                    popExitTransition = { onboardingTransitions.popExit },
                                ) {
                                    val vm: OnboardingViewModel = hiltViewModel()
                                    LaunchedEffect(completedBackupRestoreDuringOnboarding) {
                                        if (completedBackupRestoreDuringOnboarding) {
                                            launchedBackupFromOnboarding = false
                                            completedBackupRestoreDuringOnboarding = false
                                            vm.onBackupRestoreCompleted()
                                        }
                                    }
                                    OnboardingRoute(
                                        viewModel = vm,
                                        onOnboardingCompleted = {
                                            launchedBackupFromOnboarding = false
                                            completedBackupRestoreDuringOnboarding = false
                                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                                navController.navigate(AppRoutes.Inbox) {
                                                    popUpTo<AppRoutes.Onboarding> { inclusive = true }
                                                }
                                            }
                                        },
                                        onOpenBackupRestore = {
                                            if (navController.currentDestination?.hasRoute<AppRoutes.Onboarding>() == true) {
                                                launchedBackupFromOnboarding = true
                                                completedBackupRestoreDuringOnboarding = false
                                                navController.navigate(AppRoutes.Backup) {
                                                    launchSingleTop = true
                                                }
                                            }
                                        },
                                        cloudBackupEnabled = !BuildConfig.OFFLINE_ONLY,
                                    )
                                }

                                composable<AppRoutes.Inbox> { inboxBackStackEntry ->
                                    val context = LocalContext.current
                                    val sortState by backgroundInboxSorter.sortingState.collectAsStateWithLifecycle()
                                    val threads by backgroundInboxSorter.threads.collectAsStateWithLifecycle()
                                    val draftsByThreadKey by backgroundInboxSorter.draftsByThreadKey.collectAsStateWithLifecycle()
                                    var inboxStatusBanner by remember { mutableStateOf<String?>(null) }
                                    var inboxStatusBannerIsError by remember { mutableStateOf(false) }
                                    var inboxUndoAction by remember { mutableStateOf<(() -> Unit)?>(null) }
                                    var inboxBannerActionLabel by remember { mutableStateOf<String?>(null) }
                                    var inboxBannerAction by remember { mutableStateOf<(() -> Unit)?>(null) }
                                    var retryingMmsThreadKeys by remember { mutableStateOf(setOf<String>()) }
                                    val pendingUnstarredMessageIdsState = remember { mutableStateOf(emptySet<String>()) }
                                    val resumeScope = rememberCoroutineScope()

                                    fun showInboxStatus(
                                        message: String,
                                        isError: Boolean = false,
                                        undoAction: (() -> Unit)? = null,
                                        actionLabel: String? = null,
                                        action: (() -> Unit)? = null,
                                    ) {
                                        inboxStatusBanner = message
                                        inboxStatusBannerIsError = isError
                                        inboxUndoAction = undoAction
                                        inboxBannerActionLabel = actionLabel
                                        inboxBannerAction = action
                                    }

                                    fun clearInboxStatus() {
                                        inboxStatusBanner = null
                                        inboxStatusBannerIsError = false
                                        inboxUndoAction = null
                                        inboxBannerActionLabel = null
                                        inboxBannerAction = null
                                    }

                                    fun runThreadTriageAction(
                                        targetThreads: List<InboxThreadSummary>,
                                        @PluralsRes feedbackPluralsRes: Int,
                                        updateAction: suspend () -> ThreadTriageRollbackSnapshot,
                                    ) {
                                        resumeScope.launch(Dispatchers.IO) {
                                            val result = runSuspendCatching { updateAction() }
                                            withContext(Dispatchers.Main) {
                                                val previous = result.getOrNull()
                                                if (previous == null) {
                                                    showInboxStatus(
                                                        message = getString(R.string.inbox_feedback_update_conversations_failed),
                                                        isError = true,
                                                    )
                                                } else {
                                                    showInboxStatus(
                                                        message =
                                                            resources.getQuantityString(
                                                                feedbackPluralsRes,
                                                                targetThreads.size,
                                                                targetThreads.size,
                                                            ),
                                                        undoAction = {
                                                            resumeScope.launchGuarded(Dispatchers.IO) {
                                                                restoreThreadTriageSnapshots(previous)
                                                            }
                                                        },
                                                    )
                                                }
                                            }
                                        }
                                    }

                                    ConsumeComposeExitConfirmationEffect(
                                        backStackEntry = inboxBackStackEntry,
                                        onConfirmation = { confirmation -> showInboxStatus(message = confirmation) },
                                    )

                                    ConsumeConversationMarkedUnreadExitEffect(
                                        backStackEntry = inboxBackStackEntry,
                                        onMarkedUnread = { markedThreadId, markedSenderAddress ->
                                            showInboxStatus(
                                                message =
                                                    resources.getQuantityString(
                                                        R.plurals.inbox_feedback_marked_unread,
                                                        1,
                                                        1,
                                                    ),
                                                undoAction = {
                                                    resumeScope.launchGuarded(Dispatchers.IO) {
                                                        if (!smsRoleController.isSmsRoleHeld()) {
                                                            withContext(Dispatchers.Main) {
                                                                isRoleHeld = false
                                                                showInboxStatus(
                                                                    message = getString(R.string.inbox_feedback_read_role_required),
                                                                    isError = true,
                                                                    actionLabel = getString(R.string.action_set_default_sms),
                                                                    action = ::requestDefaultSmsRoleInline,
                                                                )
                                                            }
                                                            return@launchGuarded
                                                        }
                                                        val undoResult =
                                                            runSuspendCatching {
                                                                telephonyThreadRepository.get().markThreadAsRead(
                                                                    threadId = markedThreadId,
                                                                    fallbackAddress = markedSenderAddress,
                                                                )
                                                            }
                                                        val updated = undoResult.getOrNull()
                                                        when {
                                                            updated == null -> {
                                                                withContext(Dispatchers.Main) {
                                                                    showInboxStatus(
                                                                        message =
                                                                            getString(
                                                                                R.string.inbox_feedback_update_conversations_failed,
                                                                            ),
                                                                        isError = true,
                                                                    )
                                                                }
                                                            }

                                                            updated == 0 && !smsRoleController.isSmsRoleHeld() -> {
                                                                withContext(Dispatchers.Main) {
                                                                    isRoleHeld = false
                                                                    showInboxStatus(
                                                                        message = getString(R.string.inbox_feedback_read_role_required),
                                                                        isError = true,
                                                                        actionLabel = getString(R.string.action_set_default_sms),
                                                                        action = ::requestDefaultSmsRoleInline,
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        },
                                    )

                                    ConsumeConversationArchivedExitEffect(
                                        backStackEntry = inboxBackStackEntry,
                                        onArchived = { archivedThreadId, archivedSenderAddress ->
                                            showInboxStatus(
                                                message =
                                                    resources.getQuantityString(
                                                        R.plurals.inbox_feedback_archived_conversations,
                                                        1,
                                                        1,
                                                    ),
                                                undoAction = {
                                                    resumeScope.launchGuarded(Dispatchers.IO) {
                                                        val restored =
                                                            unarchiveConversationThread(
                                                                threadId = archivedThreadId,
                                                                senderAddress = archivedSenderAddress,
                                                                privateSmsDatabase = privateSmsDatabase.get(),
                                                                backgroundInboxSorter = backgroundInboxSorter,
                                                            )
                                                        if (!restored) {
                                                            withContext(Dispatchers.Main) {
                                                                showInboxStatus(
                                                                    message =
                                                                        getString(
                                                                            R.string.inbox_feedback_update_conversations_failed,
                                                                        ),
                                                                    isError = true,
                                                                )
                                                            }
                                                        }
                                                    }
                                                },
                                            )
                                        },
                                    )

                                    fun showRetryableMmsFailure(
                                        thread: InboxThreadSummary,
                                        message: String = getString(R.string.inbox_feedback_mms_retry_failed),
                                        retryAction: () -> Unit,
                                    ) {
                                        retryingMmsThreadKeys = retryingMmsThreadKeys - thread.threadKey
                                        showInboxStatus(
                                            message = message,
                                            isError = true,
                                            actionLabel = getString(R.string.action_retry),
                                            action = retryAction,
                                        )
                                    }

                                    fun handleMmsRetryOutcome(
                                        thread: InboxThreadSummary,
                                        submissionResult: Result<MmsSubmissionResult>,
                                        retryAction: () -> Unit,
                                    ) {
                                        val outcome = submissionResult.getOrNull()
                                        when {
                                            submissionResult.isFailure ->
                                                showRetryableMmsFailure(thread, retryAction = retryAction)
                                            outcome is MmsSubmissionResult.Rejected ->
                                                showRetryableMmsFailure(
                                                    thread = thread,
                                                    message =
                                                        outcome.error.userMessage.ifBlank {
                                                            getString(R.string.inbox_feedback_mms_retry_failed)
                                                        },
                                                    retryAction = retryAction,
                                                )
                                            else ->
                                                showInboxStatus(
                                                    message = getString(R.string.inbox_feedback_mms_retry_started),
                                                )
                                        }
                                    }

                                    fun triggerRetryMmsDownload(thread: InboxThreadSummary) {
                                        if (!smsRoleController.isSmsRoleHeld()) {
                                            isRoleHeld = false
                                            showInboxStatus(
                                                message = getString(R.string.inbox_feedback_mms_role_required),
                                                isError = true,
                                                actionLabel = getString(R.string.action_set_default_sms),
                                                action = ::requestDefaultSmsRoleInline,
                                            )
                                            return
                                        }
                                        if (thread.threadKey in retryingMmsThreadKeys) return
                                        retryingMmsThreadKeys = retryingMmsThreadKeys + thread.threadKey
                                        resumeScope.launch(Dispatchers.IO) {
                                            val pendingMeta =
                                                runSuspendCatching {
                                                    telephonyThreadRepository
                                                        .get()
                                                        .findPendingMmsNotificationForThread(
                                                            threadId = thread.threadId,
                                                            fallbackAddress = thread.senderAddress,
                                                        )
                                                }
                                            val meta = pendingMeta.getOrNull()
                                            if (pendingMeta.isFailure || meta == null) {
                                                withContext(Dispatchers.Main) {
                                                    if (pendingMeta.isFailure) {
                                                        showRetryableMmsFailure(thread) { triggerRetryMmsDownload(thread) }
                                                    } else {
                                                        retryingMmsThreadKeys = retryingMmsThreadKeys - thread.threadKey
                                                        showInboxStatus(
                                                            message = getString(R.string.inbox_feedback_mms_retry_unavailable),
                                                            isError = true,
                                                        )
                                                    }
                                                }
                                                return@launch
                                            }
                                            val submissionResult =
                                                runSuspendCatching {
                                                    mmsTransportCoordinator.get().retryDownloadNotification(
                                                        notificationMmsId = meta.mmsId,
                                                        contentLocation = meta.contentLocation,
                                                        transactionId = meta.transactionId,
                                                        subscriptionId = meta.subscriptionId,
                                                    )
                                                }
                                            runSuspendCatching { backgroundInboxSorter.refreshInboxIfAuthorized() }
                                            withContext(Dispatchers.Main) {
                                                handleMmsRetryOutcome(thread, submissionResult) {
                                                    triggerRetryMmsDownload(thread)
                                                }
                                            }
                                        }
                                    }
                                    val swipePrefsFlow =
                                        remember {
                                            lazyIoFlow { swipeGesturePreferencesStore.get().observePreferences() }
                                        }
                                    val swipePrefs by swipePrefsFlow.collectAsStateWithLifecycle(
                                        initialValue = SwipeGesturePreferences(),
                                    )
                                    val experiencePrefsFlow =
                                        remember {
                                            lazyIoFlow {
                                                settingsExperiencePreferencesStore.get().observePreferences()
                                            }
                                        }
                                    val experiencePrefs by experiencePrefsFlow.collectAsStateWithLifecycle(
                                        initialValue = SettingsExperiencePreferences(),
                                    )
                                    val effectiveLeftSwipeAction =
                                        resolveEffectiveSwipeAction(
                                            baseAction = swipePrefs.leftSwipeAction,
                                            overrideOption = experiencePrefs.leftSwipeOverride,
                                        )
                                    val effectiveRightSwipeAction =
                                        resolveEffectiveSwipeAction(
                                            baseAction = swipePrefs.rightSwipeAction,
                                            overrideOption = experiencePrefs.rightSwipeOverride,
                                        )
                                    var draftHydrationRevision by remember { mutableIntStateOf(0) }
                                    val hydratedThreads by
                                        rememberHydratedThreadDraftPreviews(
                                            threads = threads,
                                            draftsByThreadKey = draftsByThreadKey,
                                            isRoleHeld = isRoleHeld,
                                            draftHydrationRevision = draftHydrationRevision,
                                            hydrateFallback = ::hydrateThreadDraftPreviews,
                                        )
                                    LaunchedEffect(threads) {
                                        val archivedThreads = threads.filter { it.isArchived }
                                        if (archivedThreads.isNotEmpty()) {
                                            withContext(Dispatchers.IO) {
                                                autoUnarchiveThreadsWithNewActivity(archivedThreads)
                                            }
                                        }
                                    }
                                    val defaultInboxTabFlow =
                                        remember {
                                            lazyIoFlow { defaultInboxTabPreferencesStore.get().observeDefaultTab() }
                                        }
                                    val defaultInboxTab by defaultInboxTabFlow.collectAsStateWithLifecycle(
                                        initialValue = InboxFilterTab.ALL_MESSAGES,
                                    )
                                    val customFolderEntitiesFlow =
                                        remember {
                                            lazyIoFlow {
                                                customFolderDao.get().observeAllFolders()
                                            }
                                        }
                                    val customFolderEntities by customFolderEntitiesFlow.collectAsStateWithLifecycle(
                                        initialValue = emptyList(),
                                    )
                                    val customFolders =
                                        remember(customFolderEntities) {
                                            customFolderEntities.map { it.displayName }
                                        }
                                    val customFolderStyles =
                                        remember(customFolderEntities) {
                                            customFolderEntities.associate { entity ->
                                                entity.normalizedName to
                                                    CustomFolderStyle(
                                                        iconKey = entity.iconKey,
                                                        accentColorKey = entity.accentColorKey,
                                                    )
                                            }
                                        }

                                    LaunchedEffect(threads) {
                                        val activeRetryableKeys =
                                            threads
                                                .filter { it.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE }
                                                .map { it.threadKey }
                                                .toSet()
                                        retryingMmsThreadKeys = retryingMmsThreadKeys.intersect(activeRetryableKeys)
                                    }

                                    val vaultInventory by produceState(initialValue = emptyVaultTrashInventory()) {
                                        val inventoryFlow =
                                            withContext(Dispatchers.IO) {
                                                val db = privateSmsDatabase.get()
                                                val authMgr = vaultAuthSessionManager.get()
                                                observeVaultBannerInventorySummary(
                                                    database = db,
                                                    vaultSessionModeFlow = authMgr.vaultSessionMode,
                                                )
                                            }
                                        inventoryFlow.collect { nextInventory ->
                                            if (nextInventory != value) {
                                                value = nextInventory
                                            }
                                        }
                                    }

                                    val starredMessageIndex by produceState(
                                        initialValue = StarredMessageThreadIndex.Empty,
                                    ) {
                                        val db = withContext(Dispatchers.IO) { privateSmsDatabase.get() }
                                        observeStarredMessageThreadIndex(database = db).collect { nextIndex ->
                                            if (nextIndex != value) {
                                                value = nextIndex
                                            }
                                        }
                                    }

                                    var isStarredInboxTabActive by remember {
                                        mutableStateOf(defaultInboxTab == InboxFilterTab.STARRED)
                                    }
                                    val shouldObserveStarredMessages =
                                        shouldObserveStarredMessageItems(
                                            activeSection = activeSection,
                                            highlightedSmsId = highlightedSmsId,
                                            isStarredInboxTabActive = isStarredInboxTabActive,
                                        )
                                    val starredMessages by produceState(
                                        initialValue = emptyList<InboxStarredMessageItem>(),
                                        key1 = shouldObserveStarredMessages,
                                    ) {
                                        if (!shouldObserveStarredMessages) return@produceState
                                        val db = withContext(Dispatchers.IO) { privateSmsDatabase.get() }
                                        observeStarredMessageItems(database = db).collect { nextItems ->
                                            if (nextItems != value) {
                                                value = nextItems
                                            }
                                        }
                                    }

                                    LaunchedEffect(starredMessages) {
                                        val currentPending = pendingUnstarredMessageIdsState.value
                                        if (currentPending.isNotEmpty()) {
                                            val activeIds = starredMessages.mapTo(HashSet()) { it.messageId }
                                            val stillPending = currentPending.filterTo(HashSet()) { it in activeIds }
                                            if (stillPending.size != currentPending.size) {
                                                pendingUnstarredMessageIdsState.value = stillPending
                                            }
                                        }
                                    }

                                    val previewDensity by produceState(initialValue = InboxPreviewDensity.DEFAULT) {
                                        val densityFlow =
                                            withContext(Dispatchers.IO) {
                                                InboxPreviewDensityStore(privateSmsDatabase.get().appMetadataDao())
                                                    .observePreviewDensity()
                                            }
                                        densityFlow.collect { nextDensity ->
                                            if (nextDensity != value) {
                                                value = nextDensity
                                            }
                                        }
                                    }

                                    var inboxSortMode by remember { mutableStateOf(InboxSortMode.DEFAULT) }
                                    LaunchedEffect(Unit) {
                                        val sortModeFlow =
                                            withContext(Dispatchers.IO) {
                                                InboxPreferencesStore(privateSmsDatabase.get().appMetadataDao())
                                                    .observePreferences()
                                            }
                                        sortModeFlow.collect { prefs ->
                                            if (prefs.inboxSortMode != inboxSortMode) {
                                                inboxSortMode = prefs.inboxSortMode
                                            }
                                        }
                                    }
                                    val handleSelectInboxSortMode: (InboxSortMode) -> Unit = { nextMode ->
                                        inboxSortMode = nextMode
                                        resumeScope.launch(Dispatchers.IO) {
                                            runCatchingNonCancellation {
                                                InboxPreferencesStore(privateSmsDatabase.get().appMetadataDao())
                                                    .setInboxSortMode(nextMode)
                                            }
                                        }
                                    }

                                    val customGroupNamesByKey by produceState(initialValue = emptyMap<String, String>()) {
                                        val db = withContext(Dispatchers.IO) { privateSmsDatabase.get() }
                                        observeCustomGroupNamesByThreadKey(database = db).collect { nextNames ->
                                            if (nextNames != value) {
                                                value = nextNames
                                            }
                                        }
                                    }

                                    val displayThreads =
                                        remember(hydratedThreads, customGroupNamesByKey) {
                                            applyCustomGroupNames(
                                                threads = hydratedThreads,
                                                customGroupNamesByKey = customGroupNamesByKey,
                                            )
                                        }

                                    val blockedSenderFilter by produceState(
                                        initialValue = InboxBlockedSenderFilter.EMPTY,
                                    ) {
                                        val repo = withContext(Dispatchers.IO) { blockingRepository.get() }
                                        combine(
                                            repo.observeRules(),
                                            repo.observeTrustedSenders(),
                                        ) { rules, trustedSenders ->
                                            InboxBlockedSenderFilter.compile(
                                                rules = rules,
                                                trustedSenders = trustedSenders,
                                            )
                                        }.flowOn(Dispatchers.Default)
                                            .distinctUntilChanged()
                                            .collect { nextFilter ->
                                                if (nextFilter != value) {
                                                    value = nextFilter
                                                }
                                            }
                                    }

                                    val visibleDisplayThreads by produceState(
                                        initialValue = displayThreads,
                                        key1 = displayThreads,
                                        key2 = blockedSenderFilter,
                                    ) {
                                        value =
                                            if (!blockedSenderFilter.hasEnabledSenderRules || displayThreads.isEmpty()) {
                                                displayThreads
                                            } else {
                                                withContext(Dispatchers.Default) {
                                                    blockedSenderFilter.filterVisibleThreads(displayThreads)
                                                }
                                            }
                                    }

                                    LaunchedEffect(
                                        visibleDisplayThreads,
                                        isAppLockRequired,
                                        isAuthStateHydrated,
                                        securityState.hasPinStorageReadError,
                                        activeLauncherIconPreset,
                                        vaultSessionMode,
                                    ) {
                                        val isDisguisedAlias = activeLauncherIconPreset != LauncherIconPreset.DEFAULT
                                        val isDecoyVaultActive = vaultSessionMode == VaultSessionMode.UNLOCKED_DECOY
                                        val suppressionPolicy =
                                            ShortcutSuppressionPolicy(
                                                isAuthStateHydrated = isAuthStateHydrated,
                                                isAppLockEnabled = isAppLockRequired,
                                                hasPinStorageReadError = securityState.hasPinStorageReadError,
                                                isDisguisedLauncherAliasActive = isDisguisedAlias,
                                                isDecoyVaultActive = isDecoyVaultActive,
                                            )
                                        if (!suppressionPolicy.isSuppressed) {
                                            delay(LAUNCHER_SHORTCUT_SYNC_DEBOUNCE_MS)
                                        }
                                        withContext(Dispatchers.IO) {
                                            syncLauncherShortcutsAndWidget(
                                                threads = visibleDisplayThreads,
                                                isAppLockEnabled = isAppLockRequired,
                                                isAuthStateHydrated = isAuthStateHydrated,
                                                hasPinStorageReadError = securityState.hasPinStorageReadError,
                                                isDisguisedLauncherAliasActive = isDisguisedAlias,
                                                isDecoyVaultActive = isDecoyVaultActive,
                                            )
                                        }
                                    }

                                    val unansweredNudgesEnabled by produceState(initialValue = true) {
                                        val db = withContext(Dispatchers.IO) { privateSmsDatabase.get() }
                                        observeUnansweredNudgesEnabled(database = db).collect { enabled ->
                                            if (enabled != value) {
                                                value = enabled
                                            }
                                        }
                                    }

                                    val unansweredNudgeSuppressionsByThreadKey by produceState(
                                        initialValue = emptyMap<String, com.mysmsapp.privatesms.feature.inbox.UnansweredNudgeSuppression>(),
                                    ) {
                                        val db = withContext(Dispatchers.IO) { privateSmsDatabase.get() }
                                        observeUnansweredNudgeSuppressionsByThreadKey(database = db).collect { suppressions ->
                                            if (suppressions != value) {
                                                value = suppressions
                                            }
                                        }
                                    }

                                    val unansweredNudgesByThreadKey =
                                        remember(
                                            visibleDisplayThreads,
                                            unansweredNudgesEnabled,
                                            isRoleHeld,
                                            unansweredNudgeSuppressionsByThreadKey,
                                        ) {
                                            if (!unansweredNudgesEnabled || !isRoleHeld || visibleDisplayThreads.isEmpty()) {
                                                emptyMap()
                                            } else {
                                                evaluateInboxUnansweredNudgesFromSummaries(
                                                    threads = visibleDisplayThreads,
                                                    nudgesEnabled = true,
                                                    nowMillis = System.currentTimeMillis(),
                                                    suppressionsByThreadKey = unansweredNudgeSuppressionsByThreadKey,
                                                )
                                            }
                                        }

                                    FlagSecureScreenEffect(enabled = activeSection == PrimarySectionTab.FINANCE)

                                    var cleanupRefreshToken by remember { mutableIntStateOf(0) }
                                    var isCleanupRunning by remember { mutableStateOf(false) }
                                    val promoCleanupPreview by produceState<ScopedCleanupPreview?>(
                                        initialValue = null,
                                        key1 = visibleDisplayThreads.size,
                                        key2 = isRoleHeld,
                                        key3 = cleanupRefreshToken,
                                    ) {
                                        if (onboardingState != OnboardingCompletionState.Completed || isAppLocked) {
                                            value = null
                                        } else {
                                            value =
                                                withContext(Dispatchers.IO) {
                                                    runCatchingNonCancellation {
                                                        retentionCleanupWorkerFactory
                                                            .get()
                                                            .createCoordinator()
                                                            .previewScopedCleanup(OnDemandCleanupScope.PROMOTIONS)
                                                    }.getOrNull()
                                                }
                                        }
                                    }
                                    val expiredOtpCleanupPreview by produceState<ScopedCleanupPreview?>(
                                        initialValue = null,
                                        key1 = visibleDisplayThreads.size,
                                        key2 = isRoleHeld,
                                        key3 = cleanupRefreshToken,
                                    ) {
                                        if (onboardingState != OnboardingCompletionState.Completed || isAppLocked) {
                                            value = null
                                        } else {
                                            value =
                                                withContext(Dispatchers.IO) {
                                                    runCatchingNonCancellation {
                                                        retentionCleanupWorkerFactory
                                                            .get()
                                                            .createCoordinator()
                                                            .previewScopedCleanup(OnDemandCleanupScope.EXPIRED_OTPS)
                                                    }.getOrNull()
                                                }
                                        }
                                    }

                                    DisposableEffect(onboardingState, isRoleHeld) {
                                        val observerLock = Any()
                                        val uriBatcher = TelephonyObserverUriBatcher()
                                        var pendingObserverJob: Job? = null
                                        val observerHandle =
                                            if (
                                                onboardingState == OnboardingCompletionState.Completed &&
                                                isRoleHeld
                                            ) {
                                                sharedTelephonyContentObserver.get().registerListener { uri ->
                                                    uriBatcher.record(uri?.toString())
                                                    synchronized(observerLock) {
                                                        pendingObserverJob?.cancel()
                                                        pendingObserverJob =
                                                            resumeScope.launchGuarded(Dispatchers.IO) {
                                                                delay(CONTENT_OBSERVER_DEBOUNCE_MS)
                                                                val batch = uriBatcher.drain()
                                                                backgroundInboxSorter.refreshInboxIfAuthorized()
                                                                val reconciler = telephonySyncReconciler.get()
                                                                when (batch) {
                                                                    ObserverReconcileBatch.Empty -> Unit
                                                                    ObserverReconcileBatch.FullCollection -> {
                                                                        runSuspendCatching {
                                                                            reconciler.reconcileWithProvider(triggeredUri = null)
                                                                        }
                                                                        resumeSyncCoordinator.recordExternalSync(
                                                                            nowMs = System.currentTimeMillis(),
                                                                            fingerprint =
                                                                                readTelephonyProviderFingerprint(
                                                                                    context.contentResolver,
                                                                                ),
                                                                        )
                                                                    }
                                                                    is ObserverReconcileBatch.TargetedUris -> {
                                                                        for (targetUri in batch.uris) {
                                                                            runSuspendCatching {
                                                                                reconciler.reconcileWithProvider(
                                                                                    triggeredUri = targetUri,
                                                                                )
                                                                            }
                                                                        }
                                                                        resumeSyncCoordinator.recordExternalSyncWithoutFingerprint(
                                                                            nowMs = System.currentTimeMillis(),
                                                                        )
                                                                    }
                                                                }
                                                            }
                                                    }
                                                }
                                            } else {
                                                null
                                            }
                                        onDispose {
                                            synchronized(observerLock) {
                                                pendingObserverJob?.cancel()
                                                pendingObserverJob = null
                                            }
                                            uriBatcher.clear()
                                            observerHandle?.close()
                                        }
                                    }

                                    MainWorkspaceShell(
                                        appName = bootstrapMetadata.appName,
                                        isSmsRoleHeld = isRoleHeld,
                                        sortingState = sortState,
                                        showDeviceIntegrityWarning =
                                            shouldShowDeviceIntegrityWarning(
                                                isRootOrTamperDetected = deviceIntegrityAssessment.isRootOrTamperDetected,
                                                isDismissalStateHydrated = isRootWarningDismissalHydrated,
                                                isDismissed = isDeviceIntegrityWarningDismissed,
                                            ),
                                        onDismissDeviceIntegrityWarning = {
                                            isDeviceIntegrityWarningDismissed = true
                                            resumeScope.launch(Dispatchers.IO) {
                                                runCatchingNonCancellation {
                                                    wholeAppFlagSecurePreferencesStore.get().setRootWarningDismissed(true)
                                                }
                                            }
                                        },
                                        threads = visibleDisplayThreads,
                                        blockedSenderFilter = blockedSenderFilter,
                                        starredMessageIndex = starredMessageIndex,
                                        starredMessages = starredMessages,
                                        pendingUnstarredMessageIds = pendingUnstarredMessageIdsState.value,
                                        defaultInboxTab = defaultInboxTab,
                                        onStarredTabActiveChange = { isStarredInboxTabActive = it },
                                        customFolders = customFolders,
                                        customFolderStyles = customFolderStyles,
                                        previewDensity = previewDensity,
                                        sortMode = inboxSortMode,
                                        onSelectSortMode = handleSelectInboxSortMode,
                                        unansweredNudgesByThreadKey = unansweredNudgesByThreadKey,
                                        vaultTrashInventory = vaultInventory,
                                        statusBannerMessage = inboxStatusBanner,
                                        statusBannerIsError = inboxStatusBannerIsError,
                                        onDismissStatusBanner = ::clearInboxStatus,
                                        onUndoStatusBanner =
                                            inboxUndoAction?.let { undo ->
                                                {
                                                    clearInboxStatus()
                                                    undo()
                                                }
                                            },
                                        statusBannerActionLabel = inboxBannerActionLabel,
                                        onStatusBannerAction =
                                            inboxBannerAction?.let { action ->
                                                {
                                                    clearInboxStatus()
                                                    action()
                                                }
                                            },
                                        retryingMmsThreadKeys = retryingMmsThreadKeys,
                                        onRetryMmsClick = ::triggerRetryMmsDownload,
                                        leftSwipeAction = effectiveLeftSwipeAction,
                                        rightSwipeAction = effectiveRightSwipeAction,
                                        snackbarHostState = inboxSnackbarHostState,
                                        activeSection = activeSection,
                                        onSelectSection = ::selectHubSection,
                                        onUnlockFinanceClick = launchRemindersFinanceUnlock,
                                        isAppLockEnabled = isAppLockRequired,
                                        onLockAppNow = {
                                            SensitiveClipboardCopier.clearTrackedSensitiveClipboard(this@MainActivity)
                                            lockAppSessionsImmediately(
                                                vaultAuthSessionManager =
                                                    if (::vaultAuthSessionManager.isInitialized) {
                                                        vaultAuthSessionManager.get()
                                                    } else {
                                                        null
                                                    },
                                                financeAuthSessionManager =
                                                    if (::financeAuthSessionManager.isInitialized) {
                                                        financeAuthSessionManager.get()
                                                    } else {
                                                        null
                                                    },
                                                smsNotificationDispatcherProvider = {
                                                    if (::smsNotificationDispatcher.isInitialized) {
                                                        smsNotificationDispatcher.get()
                                                    } else {
                                                        null
                                                    }
                                                },
                                            )
                                        },
                                        highlightedSmsId = highlightedSmsId,
                                        onHighlightSms = { highlightedSmsId = it },
                                        focusedReminderId = focusedBillReminderId,
                                        onFocusedReminderConsumed = { focusedBillReminderId = null },
                                        onOpenPassbookTransaction = { transactionId ->
                                            focusedPassbookTransactionId = transactionId
                                            selectHubSection(PrimarySectionTab.FINANCE)
                                        },
                                        financeContent = {
                                            FinancePassbookSection(
                                                activity = this@MainActivity,
                                                financeAuthSessionManager = financeAuthSessionManager.get(),
                                                vaultBiometricAuthenticator = vaultBiometricAuthenticator,
                                                onOpenSourceSms = { smsId ->
                                                    financeAuthSessionManager.get().lockSession()
                                                    highlightedSmsId = smsId
                                                    activeSection = PrimarySectionTab.MESSAGES
                                                },
                                                onOpenOffersClick = {
                                                    navController.navigate(OffersDestination) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onOpenBillReminder = { reminderId ->
                                                    focusedBillReminderId = reminderId
                                                    selectHubSection(PrimarySectionTab.REMINDERS)
                                                },
                                                focusedTransactionId = focusedPassbookTransactionId,
                                                onFocusedTransactionConsumed = { focusedPassbookTransactionId = null },
                                                openManualCashEditorRequested = pendingPassbookAddCashRequest,
                                                onOpenManualCashEditorConsumed = { pendingPassbookAddCashRequest = false },
                                                onDraftIouReminderSms = { draftBody ->
                                                    financeAuthSessionManager.get().lockSession()
                                                    navController.navigate(ComposeDestination(body = draftBody)) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onShareIouSummary = { summaryText ->
                                                    val sendIntent =
                                                        Intent(Intent.ACTION_SEND).apply {
                                                            type = "text/plain"
                                                            putExtra(Intent.EXTRA_TEXT, summaryText)
                                                        }
                                                    val chooser =
                                                        Intent.createChooser(
                                                            sendIntent,
                                                            getString(R.string.passbook_iou_share_chooser_title),
                                                        )
                                                    SafeActivityLauncher.startActivity(
                                                        context = this@MainActivity,
                                                        primaryIntent = chooser,
                                                    )
                                                },
                                                passbookReceiptViewModel = hiltViewModel(),
                                            )
                                        },
                                        highlightedAllMessagesContent = { smsId ->
                                            val movePassbookRecordsToTrash: suspend (List<PassbookSmsRecord>) -> AllMessagesDeleteResult =
                                                { records ->
                                                    preLockScope
                                                        .async(Dispatchers.IO) {
                                                            movePassbookRecordsToTrashBatch(
                                                                records = records,
                                                                moveMessagesToTrashBatch = { ids ->
                                                                    vaultTrashCoordinator.moveMessagesToTrashBatch(ids)
                                                                },
                                                                refreshInbox = {
                                                                    backgroundInboxSorter.refreshInboxIfAuthorized()
                                                                },
                                                                onShowUndoSnackbar = { movedMetaIds ->
                                                                    withContext(Dispatchers.Main) {
                                                                        showTrashUndoSnackbar(movedMetaIds)
                                                                    }
                                                                },
                                                                onClearStatus = {
                                                                    withContext(Dispatchers.Main) {
                                                                        clearInboxStatus()
                                                                    }
                                                                },
                                                                onShowErrorStatus = { errorMessage ->
                                                                    withContext(Dispatchers.Main) {
                                                                        showInboxStatus(
                                                                            message = errorMessage,
                                                                            isError = true,
                                                                        )
                                                                    }
                                                                },
                                                                totalFailureMessage =
                                                                    getString(R.string.inbox_feedback_move_trash_failed),
                                                                partialFailureMessage = { failedCount ->
                                                                    resources.getQuantityString(
                                                                        R.plurals.inbox_feedback_move_trash_partial_failed,
                                                                        failedCount,
                                                                        failedCount,
                                                                    )
                                                                },
                                                            )
                                                        }.await()
                                                }
                                            HighlightedAllMessagesSection(
                                                highlightedSmsId = smsId,
                                                contactsResolver = contactsResolver,
                                                availableSims = availableSims,
                                                previewDensity = previewDensity,
                                                onBackToInbox = { highlightedSmsId = null },
                                                onEmptySpam = movePassbookRecordsToTrash,
                                                onBulkDeleteMessages = movePassbookRecordsToTrash,
                                                onOpenHighlightedMessage = { sender, messageId ->
                                                    navController.navigate(
                                                        AppRoutes.conversationRoute(
                                                            senderAddress = sender,
                                                            highlightSmsId = messageId,
                                                        ),
                                                    ) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                            )
                                        },
                                        onOpenSettingsClick = {
                                            navController.navigate(AppRoutes.Settings) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onRequestDefaultSmsRole = ::requestDefaultSmsRoleInline,
                                        onOpenVaultAndRecycleBinClick = {
                                            navController.navigate(AppRoutes.VaultAndRecycleBin) {
                                                launchSingleTop = true
                                            }
                                        },
                                        hideVaultEntryPoints = hideVaultEntryPoints,
                                        onOpenComposeClick = {
                                            navController.navigate(ComposeDestination()) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onCopyRecentOtp = { otpItem ->
                                            SensitiveClipboardCopier.copyOtp(
                                                context = this@MainActivity,
                                                otpCode = otpItem.code,
                                                autoClearDelaySeconds = otpClipboardAutoClearSeconds,
                                            )
                                            showInboxStatus(getString(R.string.inbox_feedback_code_copied))
                                            if (otpItem.isUnread && smsRoleController.isSmsRoleHeld()) {
                                                preLockScope.launch(Dispatchers.IO) {
                                                    runCatchingNonCancellation {
                                                        telephonyThreadRepository.get().markThreadAsRead(
                                                            threadId = otpItem.threadId,
                                                            fallbackAddress = otpItem.senderAddress,
                                                        )
                                                        backgroundInboxSorter.refreshInboxIfAuthorized()
                                                    }
                                                }
                                            }
                                        },
                                        onMarkRecentOtpRead = { otpItem ->
                                            if (!smsRoleController.isSmsRoleHeld()) {
                                                isRoleHeld = false
                                                showInboxStatus(
                                                    message = getString(R.string.inbox_feedback_read_role_required),
                                                    isError = true,
                                                    actionLabel = getString(R.string.action_set_default_sms),
                                                    action = ::requestDefaultSmsRoleInline,
                                                )
                                            } else {
                                                preLockScope.launch(Dispatchers.IO) {
                                                    val updated =
                                                        runCatchingNonCancellation {
                                                            val count =
                                                                telephonyThreadRepository.get().markThreadAsRead(
                                                                    threadId = otpItem.threadId,
                                                                    fallbackAddress = otpItem.senderAddress,
                                                                )
                                                            backgroundInboxSorter.refreshInboxIfAuthorized()
                                                            count
                                                        }.getOrNull()
                                                    withContext(Dispatchers.Main) {
                                                        if (updated == null) {
                                                            showInboxStatus(
                                                                message = getString(R.string.inbox_feedback_update_conversations_failed),
                                                                isError = true,
                                                            )
                                                        } else {
                                                            showInboxStatus(
                                                                resources.getQuantityString(
                                                                    R.plurals.inbox_feedback_marked_read,
                                                                    1,
                                                                    1,
                                                                ),
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onDeleteRecentOtp = { otpItem ->
                                            val targetMessageId = otpItem.messageId?.takeIf { it.isNotBlank() }
                                            if (targetMessageId == null) {
                                                showInboxStatus(
                                                    message = getString(R.string.inbox_feedback_move_trash_failed),
                                                    isError = true,
                                                )
                                            } else {
                                                preLockScope.launch(Dispatchers.IO) {
                                                    val result =
                                                        runCatchingNonCancellation {
                                                            vaultTrashCoordinator.moveSingleMessageToTrash(targetMessageId)
                                                        }
                                                    withContext(Dispatchers.Main) {
                                                        val movedIds = result.getOrNull()
                                                        if (movedIds.isNullOrEmpty()) {
                                                            showInboxStatus(
                                                                message = getString(R.string.inbox_feedback_move_trash_failed),
                                                                isError = true,
                                                            )
                                                        } else {
                                                            clearInboxStatus()
                                                            showTrashUndoSnackbar(movedIds)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onOpenRecentOtpThread = { otpItem ->
                                            navController.navigate(
                                                AppRoutes.conversationRoute(
                                                    senderAddress = otpItem.senderAddress.ifBlank { otpItem.senderTitle },
                                                    threadId = otpItem.threadId,
                                                ),
                                            ) {
                                                launchSingleTop = true
                                            }
                                        },
                                        availableSims = availableSims,
                                        selectedSimSubscriptionId = selectedSimSubscriptionId,
                                        onSelectSimFilter = { selectedSimSubscriptionId = it },
                                        filterResetToken = inboxFilterResetToken,
                                        otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                        otpExpiryMinutes = otpExpiryMinutes,
                                        onOtpExpiryMinutesChange = { minutes ->
                                            otpExpiryStore.setExpiryMinutes(minutes)
                                        },
                                        onOpenOffersClick = {
                                            navController.navigate(OffersDestination) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onOpenSchedulerClick = {
                                            navController.navigate(SchedulerDestination()) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onOpenBlockingClick = {
                                            navController.navigate(BlockingDestination()) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onOpenSchedulerForSchedule = { scheduleUuid ->
                                            navController.navigate(AppRoutes.schedulerRoute(scheduleUuid)) {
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
                                        onOpenStarredMessageClick = { item ->
                                            navController.navigate(
                                                AppRoutes.conversationRoute(
                                                    senderAddress = item.senderAddress,
                                                    threadId = item.threadId,
                                                    highlightSmsId = item.messageId,
                                                ),
                                            ) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onUnstarMessageClick = { item ->
                                            launchStarredMessageUnstar(
                                                item = item,
                                                scope = resumeScope,
                                                pendingUnstarredMessageIds = pendingUnstarredMessageIdsState,
                                                dependencies =
                                                    StarredMessageUnstarDependencies(
                                                        unstarMessage = { messageId ->
                                                            privateSmsDatabase
                                                                .get()
                                                                .starredMessageDao()
                                                                .unstar(messageId)
                                                        },
                                                        restarMessage = { entity ->
                                                            privateSmsDatabase
                                                                .get()
                                                                .starredMessageDao()
                                                                .star(entity)
                                                        },
                                                        messages =
                                                            StarredMessageUnstarMessages(
                                                                unstarredMessage =
                                                                    getString(R.string.inbox_feedback_unstarred_message),
                                                                unstarFailedMessage =
                                                                    getString(R.string.inbox_feedback_unstar_message_failed),
                                                                restarFailedMessage =
                                                                    getString(R.string.inbox_feedback_restar_message_failed),
                                                            ),
                                                        showStatus = { message, isError, undoAction ->
                                                            showInboxStatus(
                                                                message = message,
                                                                isError = isError,
                                                                undoAction = undoAction,
                                                            )
                                                        },
                                                    ),
                                            )
                                        },
                                        onUnstarMessagesClick = { items ->
                                            launchStarredMessagesBatchUnstar(
                                                items = items,
                                                scope = resumeScope,
                                                pendingUnstarredMessageIds = pendingUnstarredMessageIdsState,
                                                dependencies =
                                                    StarredMessagesBatchUnstarDependencies(
                                                        unstarMessages = { messageIds ->
                                                            privateSmsDatabase
                                                                .get()
                                                                .starredMessageDao()
                                                                .unstarAll(messageIds)
                                                        },
                                                        restarMessages = { entities ->
                                                            privateSmsDatabase
                                                                .get()
                                                                .starredMessageDao()
                                                                .starAll(entities)
                                                        },
                                                        messages =
                                                            StarredMessagesBatchUnstarMessages(
                                                                unstarredMessage = { count ->
                                                                    resources.getQuantityString(
                                                                        R.plurals.inbox_feedback_unstarred_messages,
                                                                        count,
                                                                        count,
                                                                    )
                                                                },
                                                                unstarFailedMessage =
                                                                    getString(R.string.inbox_feedback_unstar_messages_failed),
                                                                restarFailedMessage =
                                                                    getString(R.string.inbox_feedback_restar_messages_failed),
                                                            ),
                                                        showStatus = { message, isError, undoAction ->
                                                            showInboxStatus(
                                                                message = message,
                                                                isError = isError,
                                                                undoAction = undoAction,
                                                            )
                                                        },
                                                    ),
                                            )
                                        },
                                        onCopyStarredMessagesWithResult = { items, onSuccess ->
                                            resumeScope.launch {
                                                when (
                                                    val result =
                                                        loadStarredMessagesBatchResult(
                                                            database = privateSmsDatabase.get(),
                                                            selectedItems = items,
                                                        )
                                                ) {
                                                    StarredMessagesBatchLoadResult.ReadError -> {
                                                        showInboxStatus(
                                                            getString(R.string.inbox_feedback_starred_batch_load_failed),
                                                            isError = true,
                                                        )
                                                    }
                                                    StarredMessagesBatchLoadResult.Unavailable -> {
                                                        showInboxStatus(
                                                            getString(R.string.inbox_feedback_starred_batch_unavailable),
                                                            isError = true,
                                                        )
                                                    }
                                                    is StarredMessagesBatchLoadResult.Ready -> {
                                                        val copied =
                                                            copyConversationMessageToClipboard(
                                                                context = this@MainActivity,
                                                                label =
                                                                    getString(R.string.inbox_feedback_message_clipboard_label),
                                                                messageBody = result.text,
                                                                isOtp = result.containsOtp,
                                                                otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                                            )
                                                        if (copied) {
                                                            onSuccess()
                                                            showInboxStatus(
                                                                resources.getQuantityString(
                                                                    R.plurals.inbox_feedback_messages_copied,
                                                                    result.copiedCount,
                                                                    result.copiedCount,
                                                                ),
                                                            )
                                                        } else {
                                                            showInboxStatus(
                                                                getString(R.string.inbox_feedback_copy_failed),
                                                                isError = true,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onForwardStarredMessagesWithResult = { items, onSuccess ->
                                            resumeScope.launch {
                                                when (
                                                    val result =
                                                        loadStarredMessagesBatchResult(
                                                            database = privateSmsDatabase.get(),
                                                            selectedItems = items,
                                                        )
                                                ) {
                                                    StarredMessagesBatchLoadResult.ReadError -> {
                                                        showInboxStatus(
                                                            getString(R.string.inbox_feedback_starred_batch_load_failed),
                                                            isError = true,
                                                        )
                                                    }
                                                    StarredMessagesBatchLoadResult.Unavailable -> {
                                                        showInboxStatus(
                                                            getString(R.string.inbox_feedback_starred_batch_unavailable),
                                                            isError = true,
                                                        )
                                                    }
                                                    is StarredMessagesBatchLoadResult.Ready -> {
                                                        val route =
                                                            AppRoutes.composeRouteWithAttachments(
                                                                body = result.text,
                                                            )
                                                        navController.navigate(route) {
                                                            launchSingleTop = true
                                                        }
                                                        onSuccess()
                                                    }
                                                }
                                            }
                                        },
                                        promoCleanupPreview = promoCleanupPreview,
                                        expiredOtpCleanupPreview = expiredOtpCleanupPreview,
                                        isCleanupRunning = isCleanupRunning,
                                        onConfirmScopedCleanup = { scope ->
                                            if (!smsRoleController.isSmsRoleHeld()) {
                                                showInboxStatus(
                                                    message = getString(R.string.inbox_cleanup_default_sms_required_feedback),
                                                    isError = true,
                                                )
                                            } else if (!isCleanupRunning) {
                                                isCleanupRunning = true
                                                preLockScope.launch(Dispatchers.IO) {
                                                    val result =
                                                        runCatchingNonCancellation {
                                                            retentionCleanupWorkerFactory
                                                                .get()
                                                                .createCoordinator()
                                                                .runScopedCleanup(scope)
                                                        }
                                                    if (result.getOrNull()?.movedMetaIds?.isNotEmpty() == true) {
                                                        runCatchingNonCancellation {
                                                            backgroundInboxSorter.refreshInboxIfAuthorized()
                                                        }
                                                    }
                                                    withContext(Dispatchers.Main) {
                                                        isCleanupRunning = false
                                                        cleanupRefreshToken++
                                                        val execution = result.getOrNull()
                                                        when {
                                                            execution == null -> {
                                                                showInboxStatus(
                                                                    message = getString(R.string.inbox_feedback_move_trash_failed),
                                                                    isError = true,
                                                                )
                                                            }
                                                            execution.skippedNoRole -> {
                                                                showInboxStatus(
                                                                    message =
                                                                        getString(
                                                                            R.string.inbox_cleanup_default_sms_required_feedback,
                                                                        ),
                                                                    isError = true,
                                                                )
                                                            }
                                                            execution.movedMetaIds.isNotEmpty() -> {
                                                                clearInboxStatus()
                                                                showTrashUndoSnackbar(execution.movedMetaIds)
                                                            }
                                                            else -> {
                                                                showInboxStatus(
                                                                    message = getString(R.string.inbox_cleanup_nothing_moved_feedback),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onConfirmClearExpiredRecentOtps = { expiredItems ->
                                            if (!smsRoleController.isSmsRoleHeld()) {
                                                showInboxStatus(
                                                    message = getString(R.string.inbox_cleanup_default_sms_required_feedback),
                                                    isError = true,
                                                )
                                            } else if (!isCleanupRunning) {
                                                val messageIds =
                                                    expiredItems
                                                        .mapNotNull { it.messageId?.takeIf(String::isNotBlank) }
                                                        .distinct()
                                                if (messageIds.isEmpty()) {
                                                    showInboxStatus(
                                                        message = getString(R.string.inbox_cleanup_nothing_moved_feedback),
                                                    )
                                                } else {
                                                    isCleanupRunning = true
                                                    preLockScope.launch(Dispatchers.IO) {
                                                        val movedIds =
                                                            runCatchingNonCancellation {
                                                                val db = privateSmsDatabase.get()
                                                                val starredIds = db.starredMessageDao().getStarredMessageIds().toHashSet()
                                                                val pinnedIds = db.pinnedMessageDao().getPinnedMessageIds().toHashSet()
                                                                val unprotectedIds =
                                                                    messageIds.filter { id ->
                                                                        id !in starredIds && id !in pinnedIds
                                                                    }
                                                                if (unprotectedIds.isEmpty()) {
                                                                    emptyList<Long>()
                                                                } else {
                                                                    vaultTrashCoordinator
                                                                        .moveMessagesToTrashBatch(unprotectedIds)
                                                                        .values
                                                                        .flatten()
                                                                }
                                                            }
                                                        if (movedIds.getOrNull()?.isNotEmpty() == true) {
                                                            runCatchingNonCancellation {
                                                                backgroundInboxSorter.refreshInboxIfAuthorized()
                                                            }
                                                        }
                                                        withContext(Dispatchers.Main) {
                                                            isCleanupRunning = false
                                                            cleanupRefreshToken++
                                                            val moved = movedIds.getOrNull()
                                                            when {
                                                                moved == null -> {
                                                                    showInboxStatus(
                                                                        message = getString(R.string.inbox_feedback_move_trash_failed),
                                                                        isError = true,
                                                                    )
                                                                }
                                                                moved.isNotEmpty() -> {
                                                                    clearInboxStatus()
                                                                    showTrashUndoSnackbar(moved)
                                                                }
                                                                else -> {
                                                                    showInboxStatus(
                                                                        message = getString(R.string.inbox_cleanup_nothing_moved_feedback),
                                                                    )
                                                                }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onOpenSearchConversation = { sender, threadId, highlightSmsId ->
                                            navController.navigate(
                                                AppRoutes.conversationRoute(
                                                    senderAddress = sender,
                                                    threadId = threadId,
                                                    highlightSmsId = highlightSmsId,
                                                ),
                                            ) {
                                                launchSingleTop = true
                                            }
                                        },
                                        isVaultPinConfigured = { vaultAuthSessionManager.get().isPinConfigured.value },
                                        onLockThreadsToVault = { selectedThreads ->
                                            if (!vaultAuthSessionManager.get().isPinConfigured.value) {
                                                preLockPinError = null
                                                pendingVaultLockAction =
                                                    PendingVaultLockAction.Threads(
                                                        threads = selectedThreads,
                                                        onLocked = { count ->
                                                            val message =
                                                                if (count > 0) {
                                                                    resources.getQuantityString(
                                                                        R.plurals.inbox_feedback_locked_messages,
                                                                        count,
                                                                        count,
                                                                    )
                                                                } else {
                                                                    resources.getQuantityString(
                                                                        R.plurals.inbox_feedback_locked_conversations,
                                                                        selectedThreads.size,
                                                                        selectedThreads.size,
                                                                    )
                                                                }
                                                            showInboxStatus(message)
                                                        },
                                                    )
                                            } else {
                                                resumeScope.launch(Dispatchers.IO) {
                                                    val result =
                                                        runCatchingNonCancellation {
                                                            vaultTrashCoordinator.transitionThreadsInVaultTrash(
                                                                threads = selectedThreads,
                                                                moveToTrash = false,
                                                            )
                                                        }
                                                    withContext(Dispatchers.Main) {
                                                        val movedIds = result.getOrNull()
                                                        if (movedIds == null) {
                                                            showInboxStatus(
                                                                message = getString(R.string.inbox_feedback_lock_vault_failed),
                                                                isError = true,
                                                            )
                                                        } else {
                                                            val message =
                                                                if (movedIds.isNotEmpty()) {
                                                                    resources.getQuantityString(
                                                                        R.plurals.inbox_feedback_locked_messages,
                                                                        movedIds.size,
                                                                        movedIds.size,
                                                                    )
                                                                } else {
                                                                    resources.getQuantityString(
                                                                        R.plurals.inbox_feedback_locked_conversations,
                                                                        selectedThreads.size,
                                                                        selectedThreads.size,
                                                                    )
                                                                }
                                                            showInboxStatus(message)
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onMoveThreadsToTrash = { selectedThreads ->
                                            preLockScope.launch(Dispatchers.IO) {
                                                val result =
                                                    runCatchingNonCancellation {
                                                        vaultTrashCoordinator.transitionThreadsInVaultTrash(
                                                            threads = selectedThreads,
                                                            moveToTrash = true,
                                                        )
                                                    }
                                                withContext(Dispatchers.Main) {
                                                    val movedIds = result.getOrNull()
                                                    if (movedIds == null) {
                                                        showInboxStatus(
                                                            message = getString(R.string.inbox_feedback_move_trash_failed),
                                                            isError = true,
                                                        )
                                                    } else {
                                                        clearInboxStatus()
                                                        showTrashUndoSnackbar(movedIds)
                                                    }
                                                }
                                            }
                                        },
                                        onBlockThreads = { selectedThreads ->
                                            val selection = InboxBulkBlockHelper.extractBlockableSenders(selectedThreads)
                                            if (selection.uniqueSenderAddresses.isEmpty()) {
                                                showInboxStatus(
                                                    message = getString(R.string.inbox_feedback_block_senders_none_blockable),
                                                    isError = true,
                                                )
                                            } else {
                                                resumeScope.launch {
                                                    val result =
                                                        InboxBulkBlockHelper.blockSenders(
                                                            senderAddresses = selection.uniqueSenderAddresses,
                                                            blockAction = { addresses ->
                                                                blockingRepository.get().blockQuarantinedSenders(addresses)
                                                            },
                                                        )
                                                    val batchResult = result.getOrNull()
                                                    if (batchResult == null) {
                                                        showInboxStatus(
                                                            message = getString(R.string.inbox_feedback_block_senders_failed),
                                                            isError = true,
                                                        )
                                                    } else {
                                                        val presentation =
                                                            InboxBulkBlockHelper.formatBlockResultBanner(
                                                                resources = resources,
                                                                result = batchResult,
                                                                skippedNonBlockableCount = selection.skippedNonBlockableCount,
                                                            )
                                                        val undoCallback: (() -> Unit)? =
                                                            if (presentation.offerUndo) {
                                                                {
                                                                    clearInboxStatus()
                                                                    resumeScope.launch {
                                                                        val rollback =
                                                                            InboxBulkBlockHelper.rollbackSenders(
                                                                                createdRuleIds = batchResult.createdRuleIds,
                                                                                reEnabledRuleIds = batchResult.reEnabledRuleIds,
                                                                                removedTrustedSenders = batchResult.removedTrustedSenders,
                                                                                rollbackAction = { created, reEnabled, removedTrusted ->
                                                                                    blockingRepository.get().rollbackBlockedSenders(
                                                                                        createdRuleIds = created,
                                                                                        reEnabledRuleIds = reEnabled,
                                                                                        removedTrustedSenders = removedTrusted,
                                                                                    )
                                                                                },
                                                                            )
                                                                        val rollbackResult = rollback.getOrNull()
                                                                        if (rollbackResult == null) {
                                                                            showInboxStatus(
                                                                                message =
                                                                                    getString(
                                                                                        R.string.inbox_feedback_undo_block_senders_failed,
                                                                                    ),
                                                                                isError = true,
                                                                            )
                                                                        } else {
                                                                            InboxBulkBlockHelper
                                                                                .formatUndoBlockResultMessage(
                                                                                    resources = resources,
                                                                                    rollbackResult = rollbackResult,
                                                                                )?.let { undoMessage ->
                                                                                    showInboxStatus(message = undoMessage)
                                                                                }
                                                                        }
                                                                    }
                                                                }
                                                            } else {
                                                                null
                                                            }
                                                        showInboxStatus(
                                                            message = presentation.message,
                                                            isError = presentation.isError,
                                                            undoAction = undoCallback,
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        onTogglePinThreads = { targetThreads, pinned ->
                                            runThreadTriageAction(
                                                targetThreads = targetThreads,
                                                feedbackPluralsRes =
                                                    if (pinned) {
                                                        R.plurals.inbox_feedback_pinned_conversations
                                                    } else {
                                                        R.plurals.inbox_feedback_unpinned_conversations
                                                    },
                                            ) {
                                                updateThreadTriageFlags(targetThreads) { existing, now ->
                                                    existing.copy(
                                                        isPinned = pinned,
                                                        pinnedAtMillis = if (pinned) now else 0L,
                                                        updatedAtMillis = now,
                                                    )
                                                }
                                            }
                                        },
                                        onToggleStarThreads = { targetThreads, starred ->
                                            runThreadTriageAction(
                                                targetThreads = targetThreads,
                                                feedbackPluralsRes =
                                                    if (starred) {
                                                        R.plurals.inbox_feedback_starred_conversations
                                                    } else {
                                                        R.plurals.inbox_feedback_unstarred_conversations
                                                    },
                                            ) {
                                                updateThreadTriageFlags(targetThreads) { existing, now ->
                                                    existing.copy(
                                                        isStarred = starred,
                                                        updatedAtMillis = now,
                                                    )
                                                }
                                            }
                                        },
                                        onToggleArchiveThreads = { targetThreads, archived ->
                                            runThreadTriageAction(
                                                targetThreads = targetThreads,
                                                feedbackPluralsRes =
                                                    if (archived) {
                                                        R.plurals.inbox_feedback_archived_conversations
                                                    } else {
                                                        R.plurals.inbox_feedback_unarchived_conversations
                                                    },
                                            ) {
                                                val timestampByKey =
                                                    targetThreads.associate {
                                                        it.threadKey to it.timestampEpochMs
                                                    }
                                                updateThreadTriageFlags(targetThreads) { existing, now ->
                                                    val latestMsgMs =
                                                        timestampByKey[existing.threadKey] ?: 0L
                                                    val effectiveUpdatedAt =
                                                        if (archived) maxOf(now, latestMsgMs) else now
                                                    existing.copy(
                                                        isArchived = archived,
                                                        updatedAtMillis = effectiveUpdatedAt,
                                                    )
                                                }
                                            }
                                        },
                                        onToggleMuteThreads = { targetThreads, muted ->
                                            runThreadTriageAction(
                                                targetThreads = targetThreads,
                                                feedbackPluralsRes =
                                                    if (muted) {
                                                        R.plurals.inbox_feedback_muted_conversations
                                                    } else {
                                                        R.plurals.inbox_feedback_unmuted_conversations
                                                    },
                                            ) {
                                                if (muted) {
                                                    muteThreads(targetThreads)
                                                } else {
                                                    clearSnoozeThreads(targetThreads)
                                                }
                                            }
                                        },
                                        onSnoozeThreads = { targetThreads, preset ->
                                            runThreadTriageAction(
                                                targetThreads = targetThreads,
                                                feedbackPluralsRes = R.plurals.inbox_feedback_snoozed_conversations,
                                            ) {
                                                snoozeThreads(targetThreads, preset)
                                            }
                                        },
                                        onClearSnoozeThreads = { targetThreads ->
                                            runThreadTriageAction(
                                                targetThreads = targetThreads,
                                                feedbackPluralsRes = R.plurals.inbox_feedback_unsnoozed_conversations,
                                            ) {
                                                clearSnoozeThreads(targetThreads)
                                            }
                                        },
                                        onDiscardDraftThreads = { targetThreads ->
                                            if (targetThreads.isNotEmpty()) {
                                                val providerDraftKeys = draftsByThreadKey.keys.toSet()
                                                resumeScope.launch(Dispatchers.IO) {
                                                    val result =
                                                        runSuspendCatching {
                                                            discardInboxThreadDrafts(
                                                                threads = targetThreads,
                                                                appMetadataDao = privateSmsDatabase.get().appMetadataDao(),
                                                                draftMmsAttachmentStore = draftMmsAttachmentStore.get(),
                                                                appPackageName = packageName,
                                                                isSmsRoleHeld = smsRoleController.isSmsRoleHeld(),
                                                                providerDraftThreadKeys = providerDraftKeys,
                                                                clearProviderDrafts = { targets ->
                                                                    telephonyThreadRepository.get().clearDrafts(targets)
                                                                },
                                                            ).also {
                                                                backgroundInboxSorter.refreshInboxIfAuthorized()
                                                            }
                                                        }
                                                    withContext(Dispatchers.Main) {
                                                        val discardResult = result.getOrNull()
                                                        if (discardResult == null) {
                                                            showInboxStatus(
                                                                message = getString(R.string.inbox_feedback_discard_draft_failed),
                                                                isError = true,
                                                            )
                                                        } else {
                                                            draftHydrationRevision += 1
                                                            if (discardResult.hasRemainingProviderDrafts) {
                                                                showInboxStatus(
                                                                    message =
                                                                        getString(
                                                                            R.string.inbox_feedback_discard_draft_requires_role,
                                                                        ),
                                                                    actionLabel = getString(R.string.action_set_default_sms),
                                                                    action = ::requestDefaultSmsRoleInline,
                                                                )
                                                            } else {
                                                                showInboxStatus(
                                                                    message =
                                                                        resources.getQuantityString(
                                                                            R.plurals.inbox_feedback_discarded_drafts,
                                                                            targetThreads.size,
                                                                            targetThreads.size,
                                                                        ),
                                                                )
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onToggleReadThreads = { targetThreads, markRead ->
                                            resumeScope.launch(Dispatchers.IO) {
                                                val result = runSuspendCatching { toggleThreadsReadState(targetThreads, markRead) }
                                                withContext(Dispatchers.Main) {
                                                    val updated = result.getOrNull()
                                                    when {
                                                        updated == null -> {
                                                            showInboxStatus(
                                                                message = getString(R.string.inbox_feedback_update_conversations_failed),
                                                                isError = true,
                                                            )
                                                        }

                                                        updated > 0 -> {
                                                            val msgRes =
                                                                if (markRead) {
                                                                    R.plurals.inbox_feedback_marked_read
                                                                } else {
                                                                    R.plurals.inbox_feedback_marked_unread
                                                                }
                                                            showInboxStatus(
                                                                message =
                                                                    resources.getQuantityString(
                                                                        msgRes,
                                                                        targetThreads.size,
                                                                        targetThreads.size,
                                                                    ),
                                                                undoAction = {
                                                                    resumeScope.launchGuarded(Dispatchers.IO) {
                                                                        toggleThreadsReadState(targetThreads, !markRead)
                                                                    }
                                                                },
                                                            )
                                                        }

                                                        !smsRoleController.isSmsRoleHeld() -> {
                                                            isRoleHeld = false
                                                            showInboxStatus(
                                                                message = getString(R.string.inbox_feedback_read_role_required),
                                                                isError = true,
                                                                actionLabel = getString(R.string.action_set_default_sms),
                                                                action = ::requestDefaultSmsRoleInline,
                                                            )
                                                        }
                                                    }
                                                }
                                            }
                                        },
                                        onMoveThreadsToCategory = { targetThreads, destination, scope ->
                                            resumeScope.launch(Dispatchers.IO) {
                                                val result =
                                                    runCatchingNonCancellation {
                                                        applyInboxMoveRule(
                                                            threads = targetThreads,
                                                            destination = destination,
                                                            scope = scope,
                                                        )
                                                    }
                                                withContext(Dispatchers.Main) {
                                                    if (result.isFailure) {
                                                        showInboxStatus(
                                                            message = getString(R.string.inbox_feedback_move_rule_failed),
                                                            isError = true,
                                                        )
                                                    } else {
                                                        showInboxStatus(
                                                            message =
                                                                resources.getQuantityString(
                                                                    R.plurals.inbox_feedback_moved_category,
                                                                    targetThreads.size,
                                                                    targetThreads.size,
                                                                    destination.displayName,
                                                                ),
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                        onMoveThreadsToCustomFolder = { targetThreads, destination, scope, customFolderName ->
                                            resumeScope.launch(Dispatchers.IO) {
                                                val result =
                                                    runCatchingNonCancellation {
                                                        applyInboxMoveRule(
                                                            threads = targetThreads,
                                                            destination = destination,
                                                            scope = scope,
                                                            customFolderName = customFolderName,
                                                        )
                                                    }
                                                withContext(Dispatchers.Main) {
                                                    if (result.isFailure) {
                                                        showInboxStatus(
                                                            message = getString(R.string.inbox_feedback_move_rule_failed),
                                                            isError = true,
                                                        )
                                                    } else {
                                                        val destinationLabel =
                                                            customFolderName?.trim()?.takeIf { it.isNotEmpty() }
                                                                ?: destination.displayName
                                                        showInboxStatus(
                                                            message =
                                                                resources.getQuantityString(
                                                                    R.plurals.inbox_feedback_moved_category,
                                                                    targetThreads.size,
                                                                    targetThreads.size,
                                                                    destinationLabel,
                                                                ),
                                                        )
                                                    }
                                                }
                                            }
                                        },
                                    )
                                }

                                composable<ComposeDestination>(
                                    enterTransition = { modalTransitions.enter },
                                    exitTransition = { modalTransitions.exit },
                                    popEnterTransition = { modalTransitions.popEnter },
                                    popExitTransition = { modalTransitions.popExit },
                                ) { backStackEntry ->
                                    val vm: ComposeViewModel = hiltViewModel()
                                    val route = backStackEntry.toRoute<ComposeDestination>()
                                    val recipientsArg = route.recipients
                                    val bodyArg = route.body
                                    val attachmentUrisArg =
                                        ComposeDestination.decodeAttachmentUris(route.attachmentUris)
                                    val exitComposeWithConfirmation: (String) -> Unit = { confirmation ->
                                        deliverComposeExitConfirmation(
                                            navController = navController,
                                            confirmationMessage = confirmation,
                                        )
                                        navController.popBackStack()
                                    }
                                    ComposeRoute(
                                        viewModel = vm,
                                        initialRecipients = recipientsArg,
                                        initialBody = bodyArg,
                                        initialAttachmentUris = attachmentUrisArg,
                                        onBackClick = { navController.popBackStack() },
                                        onMessageSent = exitComposeWithConfirmation,
                                        onMessageScheduled = exitComposeWithConfirmation,
                                        onMessageSentWithConfirmation = exitComposeWithConfirmation,
                                        onMessageSentCompletion = { completion ->
                                            handleComposeSendCompletion(
                                                navController = navController,
                                                completion = completion,
                                            )
                                        },
                                        onOpenExistingConversation = { target ->
                                            openExistingConversationFromCompose(
                                                navController = navController,
                                                senderAddress = target.senderAddress,
                                                threadId = target.threadId,
                                            )
                                        },
                                    )
                                }

                                composable<AppRoutes.Conversation> { backStackEntry ->
                                    val route = backStackEntry.toRoute<AppRoutes.Conversation>()
                                    val senderAddress = route.senderAddress
                                    val threadId = route.threadId
                                    val highlightSmsId =
                                        route.highlightSmsId?.takeIf { it.isNotBlank() }
                                    val conversationViewModel: LiveConversationViewModel = hiltViewModel()
                                    val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()
                                    val effectiveChatFontScaleState =
                                        rememberEffectiveChatFontScaleState(
                                            privateSmsDatabase = privateSmsDatabase,
                                            liveFontScale = conversationState.chatFontScale,
                                        )

                                    val conversationSnackbarHostState = remember { SnackbarHostState() }

                                    ConsumeComposeExitConfirmationEffect(
                                        backStackEntry = backStackEntry,
                                        onConfirmation = conversationViewModel::showActionFeedback,
                                    )

                                    ConsumeConversationArchivedExitSnackbarEffect(
                                        backStackEntry = backStackEntry,
                                        snackbarHostState = conversationSnackbarHostState,
                                        onUndoArchive = { archivedThreadId, archivedSenderAddress ->
                                            unarchiveConversationThread(
                                                threadId = archivedThreadId,
                                                senderAddress = archivedSenderAddress,
                                                privateSmsDatabase = privateSmsDatabase.get(),
                                                backgroundInboxSorter = backgroundInboxSorter,
                                            )
                                        },
                                    )

                                    LaunchedEffect(roleRefreshGeneration) {
                                        if (roleRefreshGeneration > 0) {
                                            conversationViewModel.refreshThreadAfterMutation()
                                        }
                                    }

                                    val isDisguisedAliasForPin = activeLauncherIconPreset != LauncherIconPreset.DEFAULT
                                    val isDecoyVaultActiveForPin = vaultSessionMode == VaultSessionMode.UNLOCKED_DECOY
                                    val pinSuppressionPolicy =
                                        ShortcutSuppressionPolicy(
                                            isAuthStateHydrated = isAuthStateHydrated,
                                            isAppLockEnabled = isAppLockRequired,
                                            hasPinStorageReadError = securityState.hasPinStorageReadError,
                                            isDisguisedLauncherAliasActive = isDisguisedAliasForPin,
                                            isDecoyVaultActive = isDecoyVaultActiveForPin,
                                        )
                                    val isPinShortcutActionAvailable =
                                        remember(
                                            pinSuppressionPolicy,
                                            conversationState.isVaultOwnedThread,
                                            senderAddress,
                                        ) {
                                            isPinShortcutActionAvailable(
                                                policy = pinSuppressionPolicy,
                                                isVaultOwnedThread = conversationState.isVaultOwnedThread,
                                                senderAddress = senderAddress,
                                                canRequestPinShortcut =
                                                    ConversationShortcutManager.canRequestPinShortcut(this@MainActivity),
                                            )
                                        }
                                    val isMmsConversationForPin =
                                        conversationState.isGroupMmsThread || conversationState.mmsMetaByMessageId.isNotEmpty()
                                    val latestConversationMessageBodyForPin =
                                        conversationState.messages
                                            .lastOrNull()
                                            ?.sms
                                            ?.body
                                            .orEmpty()

                                    val conversationCallbacks =
                                        remember(
                                            senderAddress,
                                            threadId,
                                            otpClipboardAutoClearSeconds,
                                            navController,
                                            isPinShortcutActionAvailable,
                                            pinSuppressionPolicy,
                                            isMmsConversationForPin,
                                            latestConversationMessageBodyForPin,
                                            conversationState.headerDisplayTitle,
                                            conversationState.isVaultOwnedThread,
                                        ) {
                                            ConversationHostCallbacks(
                                                onClose = { navController.popBackStack() },
                                                onRefreshInbox = backgroundInboxSorter::refreshInboxIfAuthorized,
                                                onReconcilePassbook = { affectedSmsIds ->
                                                    runSuspendCatching {
                                                        smsBatchIngestor.get().reconcilePassbookForSmsIds(affectedSmsIds)
                                                    }
                                                },
                                                onCopyOtp = { otpCode ->
                                                    copyConversationOtpWithFeedback(
                                                        context = this@MainActivity,
                                                        otpCode = otpCode,
                                                        otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                                    )
                                                },
                                                onCopyMessage = { messageBody, isOtp ->
                                                    copyConversationMessageWithFeedback(
                                                        context = this@MainActivity,
                                                        messageBody = messageBody,
                                                        isOtp = isOtp,
                                                        otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                                    )
                                                },
                                                onMoveMessagesToTrashBatch = vaultTrashCoordinator::moveMessagesToTrashBatch,
                                                onRestoreTrashedMessages = vaultTrashCoordinator::restoreTrashedMessages,
                                                onTransitionSenderInVaultTrash = { moveToTrash ->
                                                    vaultTrashCoordinator.transitionSenderInVaultTrash(
                                                        senderAddress = senderAddress,
                                                        threadId = threadId,
                                                        moveToTrash = moveToTrash,
                                                    )
                                                },
                                                isVaultPinConfigured = { vaultAuthSessionManager.get().isPinConfigured.value },
                                                isPrivateVaultLocked = { !vaultAuthSessionManager.get().isUnlocked.value },
                                                onSetupVaultPinForConversation = {
                                                    preLockPinError = null
                                                    pendingVaultLockAction =
                                                        PendingVaultLockAction.Conversation(
                                                            senderAddress = senderAddress,
                                                            threadId = threadId,
                                                            onLocked = { navController.popBackStack() },
                                                        )
                                                },
                                                onForwardMessage = { body, attachmentUris ->
                                                    val route =
                                                        AppRoutes.composeRouteWithAttachments(
                                                            body = body,
                                                            attachmentUris = attachmentUris,
                                                        )
                                                    navController.navigate(route) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onForwardToRecipients = { recipients, body, attachmentUris ->
                                                    val route =
                                                        AppRoutes.composeRouteWithAttachments(
                                                            recipients = recipients,
                                                            body = body,
                                                            attachmentUris = attachmentUris,
                                                        )
                                                    navController.navigate(route) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onForwardToChats = { chats, body, attachmentUris ->
                                                    conversationViewModel.forwardPayloadToChats(
                                                        targets = chats,
                                                        body = body,
                                                        attachmentUris = attachmentUris,
                                                        isPrivateVaultLocked = !vaultAuthSessionManager.get().isUnlocked.value,
                                                        onCompleted = { backgroundInboxSorter.refreshInboxIfAuthorized() },
                                                    )
                                                },
                                                onAddToHomeScreen =
                                                    if (isPinShortcutActionAvailable) {
                                                        {
                                                            preLockScope.launch {
                                                                val feedback =
                                                                    requestPinConversationShortcutWithFeedback(
                                                                        context = this@MainActivity,
                                                                        threadId = threadId,
                                                                        senderAddress = senderAddress,
                                                                        displayTitle =
                                                                            conversationState.headerDisplayTitle.ifBlank {
                                                                                senderAddress
                                                                            },
                                                                        isAppLockEnabled = pinSuppressionPolicy.isAppLockEnabled,
                                                                        isAuthStateHydrated = pinSuppressionPolicy.isAuthStateHydrated,
                                                                        isVaultOwnedThread = conversationState.isVaultOwnedThread,
                                                                        vaultTrashDaoProvider = {
                                                                            privateSmsDatabase.get().vaultTrashDao()
                                                                        },
                                                                        blockRuleMatcherProvider = { blockRuleMatcher.get() },
                                                                        vaultMembershipResolverProvider = {
                                                                            VaultMembershipResolver(
                                                                                privateSmsDatabase.get().vaultTrashDao(),
                                                                                privateSmsDatabase.get().appMetadataDao(),
                                                                            )
                                                                        },
                                                                        hasPinStorageReadError =
                                                                            pinSuppressionPolicy.hasPinStorageReadError,
                                                                        isDisguisedLauncherAliasActive =
                                                                            pinSuppressionPolicy.isDisguisedLauncherAliasActive,
                                                                        isDecoyVaultActive = pinSuppressionPolicy.isDecoyVaultActive,
                                                                        isMmsThread = isMmsConversationForPin,
                                                                        messageBody = latestConversationMessageBodyForPin,
                                                                        contactsResolverProvider = { contactsResolver },
                                                                        threadParticipantsLoader = { targetThreadId ->
                                                                            telephonyThreadRepository
                                                                                .get()
                                                                                .loadThreadParticipants(targetThreadId)
                                                                        },
                                                                        selfNumbersProvider = {
                                                                            activeSimProvider.get().getActiveSims().mapNotNull { slot ->
                                                                                slot.phoneNumber?.trim()?.takeIf(String::isNotEmpty)
                                                                            }
                                                                        },
                                                                    )
                                                                conversationViewModel.showActionFeedback(feedback)
                                                            }
                                                        }
                                                    } else {
                                                        null
                                                    },
                                                onOpenBlocking = {
                                                    targetSender,
                                                    reportBody,
                                                    openReport,
                                                    incidentTimestampEpochMillis,
                                                    subscriptionId,
                                                    ->
                                                    navController.navigate(
                                                        AppRoutes.blockingRoute(
                                                            sender = targetSender,
                                                            reportBody = reportBody,
                                                            openReport = openReport,
                                                            incidentTimestampEpochMillis = incidentTimestampEpochMillis,
                                                            subscriptionId = subscriptionId,
                                                        ),
                                                    ) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onOpenScheduler = {
                                                    navController.navigate(SchedulerDestination()) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onMessageParticipant = { targetAddress ->
                                                    val existingThreadId =
                                                        withContext(Dispatchers.IO) {
                                                            findExistingOneToOneThreadId(
                                                                participantAddress = targetAddress,
                                                                excludeThreadId = threadId,
                                                                cachedThreads = backgroundInboxSorter.threads.value,
                                                                boundedMessageQueryDao =
                                                                    privateSmsDatabase.get().boundedMessageQueryDao(),
                                                            )
                                                        }
                                                    if (existingThreadId != null && existingThreadId > 0L) {
                                                        navController.navigate(
                                                            AppRoutes.conversationRoute(
                                                                senderAddress = targetAddress,
                                                                threadId = existingThreadId,
                                                            ),
                                                        ) {
                                                            launchSingleTop = true
                                                        }
                                                    } else {
                                                        navController.navigate(
                                                            ComposeDestination(recipients = targetAddress),
                                                        ) {
                                                            launchSingleTop = true
                                                        }
                                                    }
                                                },
                                                onAddPeopleToGroup = { recipientAddresses ->
                                                    val prefilledRecipients =
                                                        recipientAddresses
                                                            .map { it.trim() }
                                                            .filter { it.isNotEmpty() }
                                                            .distinct()
                                                            .joinToString(", ")
                                                    navController.navigate(
                                                        ComposeDestination(recipients = prefilledRecipients),
                                                    ) {
                                                        launchSingleTop = true
                                                    }
                                                },
                                                onOpenSystemNotificationSettings = {
                                                    openAppSystemNotificationSettings(this@MainActivity)
                                                },
                                                onThreadMarkedUnread = { markedThreadId, markedSenderAddress ->
                                                    deliverConversationMarkedUnreadExit(
                                                        navController = navController,
                                                        threadId = markedThreadId,
                                                        senderAddress = markedSenderAddress,
                                                    )
                                                    navController.popBackStack()
                                                },
                                                onThreadArchived = { archivedThreadId, archivedSenderAddress ->
                                                    deliverConversationArchivedExit(
                                                        navController = navController,
                                                        threadId = archivedThreadId,
                                                        senderAddress = archivedSenderAddress,
                                                    )
                                                    navController.popBackStack()
                                                },
                                            )
                                        }

                                    ConversationHostContent(
                                        senderAddress = senderAddress,
                                        threadId = threadId,
                                        isAppLocked = isAppLocked,
                                        callbacks = conversationCallbacks,
                                        trashUndoCoordinator = trashUndoCoordinator,
                                        smsRoleController = smsRoleController,
                                        backgroundInboxSorter = backgroundInboxSorter,
                                        onRequestDefaultSmsRole = ::requestDefaultSmsRoleInline,
                                        mutationScope = preLockScope,
                                        appName = bootstrapMetadata.appName,
                                        highlightedMessageId = highlightSmsId,
                                        hostIsSmsRoleHeld = isRoleHeld,
                                        roleRefreshTrigger = roleRefreshGeneration,
                                        onRoleStateRefreshed = { currentlyHeld -> isRoleHeld = currentlyHeld },
                                        snackbarHostState = conversationSnackbarHostState,
                                        chatFontScale = effectiveChatFontScaleState.fontScale,
                                        onChatFontScaleChanged = { scale ->
                                            effectiveChatFontScaleState.markLocalPinch()
                                            conversationViewModel.onChatFontScaleChanged(scale)
                                        },
                                        isPrivateVaultLocked = !isVaultUnlocked,
                                        conversationViewModel = conversationViewModel,
                                    )
                                }

                                composable<BlockingDestination> { backStackEntry ->
                                    val route = backStackEntry.toRoute<BlockingDestination>()
                                    val initialSender = route.sender.takeIf { it.isNotBlank() }
                                    val initialReportBody = route.reportBody.takeIf { it.isNotBlank() }
                                    val openReport = route.openReport
                                    BlockingRoute(
                                        initialSender = initialSender,
                                        initialReportBody = initialReportBody,
                                        openReportOnLaunch = openReport,
                                        initialIncidentTimestampEpochMillis =
                                            route.incidentTimestampEpochMillis.takeIf { it > 0L },
                                        initialSubscriptionId = route.subscriptionId,
                                        onBackClick = { navController.popBackStack() },
                                    )
                                }

                                composable<AppRoutes.Settings> {
                                    val vm: SettingsViewModel = hiltViewModel()
                                    CompositionLocalProvider(
                                        LocalSettingsQuickReplyReorderHandler provides vm::onReorderQuickReply,
                                    ) {
                                        SettingsRoute(
                                            viewModel = vm,
                                            onBackClick = { navController.popBackStack() },
                                            onOpenVaultAndRecycleBinClick =
                                                if (hideVaultEntryPoints) {
                                                    null
                                                } else {
                                                    {
                                                        navController.navigate(AppRoutes.VaultAndRecycleBin) {
                                                            launchSingleTop = true
                                                        }
                                                    }
                                                },
                                            onOpenBackupClick = {
                                                navController.navigate(AppRoutes.Backup) {
                                                    launchSingleTop = true
                                                }
                                            },
                                            onOpenAppLockClick = {
                                                navController.navigate(ApplockDestination) {
                                                    launchSingleTop = true
                                                }
                                            },
                                            onOpenAppIconDisguiseClick = {
                                                navController.navigate(AppRoutes.AppIconDisguise) {
                                                    launchSingleTop = true
                                                }
                                            },
                                            onOpenSpamAndBlockedClick = {
                                                navController.navigate(BlockingDestination()) {
                                                    launchSingleTop = true
                                                }
                                            },
                                            onWholeAppFlagSecureChanged = { enabled ->
                                                securityPreferencesStore.setWholeAppFlagSecureEnabled(enabled)
                                            },
                                            onIncognitoKeyboardChanged = { enabled ->
                                                securityPreferencesStore.setIncognitoKeyboardEnabled(enabled)
                                            },
                                            onOtpClipboardAutoClearSecondsChanged = { seconds ->
                                                securityPreferencesStore.setOtpClipboardAutoClearSeconds(seconds)
                                            },
                                            authSessionManager = authSessionManager,
                                            biometricAuthenticator = vaultBiometricAuthenticator,
                                        )
                                    }
                                }

                                composable<ApplockDestination>(
                                    enterTransition = { securityTransitions.enter },
                                    exitTransition = { securityTransitions.exit },
                                    popEnterTransition = { securityTransitions.popEnter },
                                    popExitTransition = { securityTransitions.popExit },
                                ) {
                                    val hasExistingProtectedVaultItems =
                                        rememberHasExistingProtectedVaultItems(privateSmsDatabase)
                                    val aliasManager = remember { launcherAliasManager.get() }
                                    val selectedLauncherIconPreset by
                                        aliasManager.selectedPreset.collectAsStateWithLifecycle()
                                    AppLockRoute(
                                        authSessionManager = authSessionManager,
                                        biometricAuthenticator = vaultBiometricAuthenticator,
                                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                                        onBackClick = { navController.popBackStack() },
                                        selectedLauncherIconPreset = selectedLauncherIconPreset,
                                        onOpenAppIconDisguiseClick = {
                                            navController.navigate(AppRoutes.AppIconDisguise) {
                                                launchSingleTop = true
                                            }
                                        },
                                        appName = BuildConfig.BRAND_APP_NAME,
                                    )
                                }

                                composable<AppRoutes.AppIconDisguise> {
                                    FlagSecureScreenEffect(enabled = true)
                                    val aliasManager = remember { launcherAliasManager.get() }
                                    val selectedLauncherIconPreset by
                                        aliasManager.selectedPreset.collectAsStateWithLifecycle()
                                    AppIconDisguiseRoute(
                                        selectedPreset = selectedLauncherIconPreset,
                                        onBackClick = { navController.popBackStack() },
                                        onSelectPreset = { preset ->
                                            switchLauncherIconPreset(
                                                aliasManager = aliasManager,
                                                target = preset,
                                            )
                                        },
                                        appName = BuildConfig.BRAND_APP_NAME,
                                    )
                                }

                                composable<SchedulerDestination> { backStackEntry ->
                                    val vm: SchedulerViewModel = hiltViewModel()
                                    val schedulerSnackbarHostState = remember { SnackbarHostState() }
                                    val schedulerScope = rememberCoroutineScope()
                                    val route = backStackEntry.toRoute<SchedulerDestination>()
                                    val selectedScheduleUuid =
                                        route.scheduleUuid?.takeIf { it.isNotBlank() }
                                    ConsumeComposeExitConfirmationEffect(
                                        backStackEntry = backStackEntry,
                                        onConfirmation = { confirmation ->
                                            schedulerScope.launch {
                                                schedulerSnackbarHostState.currentSnackbarData?.dismiss()
                                                schedulerSnackbarHostState.showSnackbar(
                                                    message = confirmation,
                                                    duration = SnackbarDuration.Short,
                                                )
                                            }
                                        },
                                    )
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        SchedulerRoute(
                                            viewModel = vm,
                                            onBackClick = { navController.popBackStack() },
                                            onScheduleSmsClick = {
                                                navController.navigate(
                                                    ComposeDestination(openSchedule = true),
                                                ) {
                                                    launchSingleTop = true
                                                }
                                            },
                                            onEditScheduledSmsClick = { scheduleUuid ->
                                                navController.navigate(
                                                    ComposeDestination(scheduleUuid = scheduleUuid),
                                                ) {
                                                    launchSingleTop = true
                                                }
                                            },
                                            initialSelectedScheduleUuid = selectedScheduleUuid,
                                            showBottomNavBar = false,
                                        )
                                        SnackbarHost(
                                            hostState = schedulerSnackbarHostState,
                                            modifier =
                                                Modifier
                                                    .align(Alignment.BottomCenter)
                                                    .navigationBarsPadding(),
                                        )
                                    }
                                }

                                composable<AppRoutes.VaultAndRecycleBin>(
                                    enterTransition = { securityTransitions.enter },
                                    exitTransition = { securityTransitions.exit },
                                    popEnterTransition = { securityTransitions.popEnter },
                                    popExitTransition = { securityTransitions.popExit },
                                ) {
                                    FlagSecureScreenEffect(enabled = true)
                                    val authSessionManager = remember { vaultAuthSessionManager.get() }
                                    VaultRouteLifecycleEffect(
                                        authSessionManager = authSessionManager,
                                        cleanupScope = preLockScope,
                                    )
                                    val aliasManager = remember { launcherAliasManager.get() }
                                    val selectedLauncherIconPreset by
                                        aliasManager.selectedPreset.collectAsStateWithLifecycle()
                                    val vaultExperiencePrefsFlow =
                                        remember {
                                            lazyIoFlow {
                                                settingsExperiencePreferencesStore.get().observePreferences()
                                            }
                                        }
                                    val vaultExperiencePrefs by
                                        vaultExperiencePrefsFlow.collectAsStateWithLifecycle(
                                            initialValue = SettingsExperiencePreferences(),
                                        )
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
                                                    defaultSmsRoleController
                                                        .get()
                                                        .createSwitchDefaultSmsAppSettingsIntent(),
                                                )
                                            }.isSuccess
                                        },
                                        onRequestEncryptedSafBackup = {
                                            navController.navigate(AppRoutes.Backup) {
                                                launchSingleTop = true
                                            }
                                        },
                                        selectedLauncherIconPreset = selectedLauncherIconPreset,
                                        onOpenAppIconDisguiseClick = {
                                            navController.navigate(AppRoutes.AppIconDisguise) {
                                                launchSingleTop = true
                                            }
                                        },
                                        appName = BuildConfig.BRAND_APP_NAME,
                                        outboundSmsCustodyHandler = outboundSmsCustodyHandler.get(),
                                        activeSimProvider = activeSimProvider.get(),
                                        enterKeySendsMessage = vaultExperiencePrefs.enterKeySendsMessage,
                                        attachmentUriLoader = mmsAttachmentUriLoader.get(),
                                        carrierConfigResolver = mmsCarrierConfigResolver.get(),
                                        attachmentPreparer = mmsAttachmentPreparer.get(),
                                    )
                                }

                                composable<AppRoutes.Backup> {
                                    val vm: BackupSettingsViewModel = hiltViewModel()
                                    val backupState by vm.uiState.collectAsStateWithLifecycle()
                                    val hasExistingProtectedVaultItems =
                                        rememberHasExistingProtectedVaultItems(privateSmsDatabase)
                                    LaunchedEffect(
                                        launchedBackupFromOnboarding,
                                        backupState.lastRestoreSummary,
                                        backupState.isImportingXml,
                                        backupState.xmlImportProgressLabel,
                                    ) {
                                        val xmlImportCompleted =
                                            !backupState.isImportingXml &&
                                                !backupState.xmlImportProgressLabel.isNullOrBlank()
                                        val restoreCompleted =
                                            backupState.lastRestoreSummary != null || xmlImportCompleted
                                        if (launchedBackupFromOnboarding && restoreCompleted) {
                                            completedBackupRestoreDuringOnboarding = true
                                        }
                                    }
                                    LaunchedEffect(backupState.lastRestoreSummary, securityPreferencesStore) {
                                        if (backupState.lastRestoreSummary != null) {
                                            reconcileSecurityPreferencesFromMetadata(securityPreferencesStore)
                                        }
                                    }
                                    BackupSettingsRoute(
                                        viewModel = vm,
                                        onNavigateBack = {
                                            if (launchedBackupFromOnboarding &&
                                                !completedBackupRestoreDuringOnboarding
                                            ) {
                                                launchedBackupFromOnboarding = false
                                            }
                                            navController.popBackStack()
                                        },
                                        authSessionManager = authSessionManager,
                                        biometricAuthenticator = vaultBiometricAuthenticator,
                                        hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                                        onRequestDefaultSmsRole = ::requestDefaultSmsRoleInline,
                                        otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                    )
                                }

                                composable<OffersDestination> { offersBackStackEntry ->
                                    val offersSnackbarHostState = remember { SnackbarHostState() }
                                    ConsumeConversationArchivedExitSnackbarEffect(
                                        backStackEntry = offersBackStackEntry,
                                        snackbarHostState = offersSnackbarHostState,
                                        onUndoArchive = { archivedThreadId, archivedSenderAddress ->
                                            unarchiveConversationThread(
                                                threadId = archivedThreadId,
                                                senderAddress = archivedSenderAddress,
                                                privateSmsDatabase = privateSmsDatabase.get(),
                                                backgroundInboxSorter = backgroundInboxSorter,
                                            )
                                        },
                                    )
                                    val offersIsSmsRoleHeld = smsRoleController.isSmsRoleHeld()
                                    val offersActiveSimLabel by
                                        produceState<String?>(initialValue = null, key1 = activeSimProvider) {
                                            value =
                                                withContext(Dispatchers.IO) {
                                                    runCatchingNonCancellation {
                                                        val sims = activeSimProvider.get().getActiveSims()
                                                        sims.firstOrNull { it.isDefaultSms }?.chipLabel
                                                            ?: sims.firstOrNull()?.chipLabel
                                                    }.getOrNull()
                                                }
                                        }
                                    OffersRoute(
                                        onBackClick = { navController.popBackStack() },
                                        snackbarHostState = offersSnackbarHostState,
                                        onOpenSourceSms = { smsId, senderAddress ->
                                            navController.navigate(
                                                AppRoutes.conversationRoute(
                                                    senderAddress = senderAddress,
                                                    highlightSmsId = smsId,
                                                ),
                                            ) {
                                                launchSingleTop = true
                                            }
                                        },
                                        onScheduleExpiryReminder = { request ->
                                            directBootScheduleCoordinator.scheduleReminder(
                                                reminderId = request.reminderId,
                                                scheduleId = request.scheduleId,
                                                reminderType = ReminderType.CUSTOM,
                                                title = request.title,
                                                providerName = request.providerName,
                                                eventEpochMillis = request.eventEpochMillis,
                                                triggerEpochMillis = request.triggerEpochMillis,
                                                referenceCode = request.referenceCode,
                                                sourceMessageId = request.sourceMessageId,
                                            )
                                        },
                                        onCancelExpiryReminder = { reminderId ->
                                            directBootScheduleCoordinator.dismissReminder(
                                                reminderId = reminderId,
                                            )
                                        },
                                        onScheduleExpiryRemindersBatch = { requests ->
                                            directBootScheduleCoordinator.scheduleRemindersBatch(
                                                requests =
                                                    requests.map { request ->
                                                        ReminderScheduleRequest(
                                                            reminderId = request.reminderId,
                                                            scheduleId = request.scheduleId,
                                                            reminderType = ReminderType.CUSTOM,
                                                            title = request.title,
                                                            providerName = request.providerName,
                                                            eventEpochMillis = request.eventEpochMillis,
                                                            triggerEpochMillis = request.triggerEpochMillis,
                                                            referenceCode = request.referenceCode,
                                                            sourceMessageId = request.sourceMessageId,
                                                        )
                                                    },
                                            )
                                        },
                                        onCancelExpiryRemindersBatch = { reminderIds ->
                                            directBootScheduleCoordinator.dismissRemindersBatch(
                                                reminderIds = reminderIds,
                                            )
                                        },
                                        isSmsRoleHeld = offersIsSmsRoleHeld,
                                        activeSimLabel = offersActiveSimLabel,
                                        resolveOfferStopSim = { sourceSmsId ->
                                            withContext(Dispatchers.IO) {
                                                val db = privateSmsDatabase.get()
                                                OfferStopSimResolver(
                                                    vaultTrashDao = db.vaultTrashDao(),
                                                    passbookDao = db.passbookDao(),
                                                    activeSimProvider = activeSimProvider.get(),
                                                ).resolve(sourceSmsId)
                                            }
                                        },
                                        onSendStopSms = { senderAddress, sourceSmsId, resolvedSubscriptionId ->
                                            if (!smsRoleController.isSmsRoleHeld()) {
                                                com.mysmsapp.privatesms.feature.offers.PromoStopSendResult.Failed(
                                                    reason =
                                                        com.mysmsapp.privatesms.feature.offers.PromoStopSendFailureReason
                                                            .DEFAULT_SMS_ROLE_REQUIRED,
                                                )
                                            } else {
                                                withContext(Dispatchers.IO) {
                                                    val db = privateSmsDatabase.get()
                                                    val subId =
                                                        OfferStopSimResolver(
                                                            vaultTrashDao = db.vaultTrashDao(),
                                                            passbookDao = db.passbookDao(),
                                                            activeSimProvider = activeSimProvider.get(),
                                                        ).resolveDispatchSubscriptionId(
                                                            resolvedSubscriptionId = resolvedSubscriptionId,
                                                            sourceSmsId = sourceSmsId,
                                                        )
                                                    val result =
                                                        outboundSmsCustodyHandler.get().sendAndPersistSmsSuspend(
                                                            recipients = listOf(senderAddress),
                                                            body = com.mysmsapp.privatesms.core.model.PromoOptOutClassifier.STOP_SMS_TEXT,
                                                            subId = subId,
                                                        )
                                                    mapOutboundSmsResultToPromoStopSendResult(result)
                                                }
                                            }
                                        },
                                    )
                                }
                            }

                            val activePendingLock = pendingVaultLockAction
                            if (activePendingLock != null) {
                                val preLockBiometricAvailability by rememberBiometricAvailability(
                                    biometricAuthenticator = vaultBiometricAuthenticator,
                                    allowDeviceCredentialFallback = true,
                                )
                                val isBiometricAvailableForPreLock =
                                    preLockBiometricAvailability == VaultBiometricAvailability.AVAILABLE
                                PreLockVaultPinGateOverlay(
                                    errorMessage = preLockPinError,
                                    isBusy = isConfiguringPreLockPin,
                                    isBiometricAvailable = isBiometricAvailableForPreLock,
                                    onDismiss = {
                                        vaultAuthSessionManager.get().revokePinConfigurationAuthorization()
                                        pendingVaultLockAction = null
                                        preLockPinError = null
                                    },
                                    onRequestBiometricUnlock = {
                                        vaultBiometricAuthenticator.authenticate(
                                            activity = this@MainActivity,
                                            request =
                                                VaultBiometricPromptRequest(
                                                    title = getString(R.string.vault_biometric_title),
                                                    subtitle = getString(R.string.vault_biometric_subtitle_set_pin),
                                                    negativeButtonText = getString(R.string.action_cancel),
                                                    allowDeviceCredentialFallback = true,
                                                ),
                                            onResult = { result ->
                                                when (result) {
                                                    VaultBiometricAuthResult.Succeeded -> {
                                                        vaultAuthSessionManager
                                                            .get()
                                                            .recordBiometricVerificationForAction(
                                                                allowPinConfiguration = true,
                                                            )
                                                        preLockPinError = null
                                                    }

                                                    VaultBiometricAuthResult.Unavailable -> {
                                                        preLockPinError = getString(R.string.vault_biometric_unavailable)
                                                    }

                                                    VaultBiometricAuthResult.Cancelled -> {
                                                        preLockPinError = getString(R.string.vault_biometric_cancelled)
                                                    }

                                                    is VaultBiometricAuthResult.Failed -> {
                                                        preLockPinError =
                                                            result.message.ifBlank {
                                                                getString(R.string.vault_biometric_failed)
                                                            }
                                                    }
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
                                                    val hasExistingProtectedVaultItems =
                                                        withContext(Dispatchers.IO) {
                                                            runSuspendCatching {
                                                                privateSmsDatabase
                                                                    .get()
                                                                    .vaultTrashDao()
                                                                    .hasExistingProtectedVaultItems()
                                                            }.getOrDefault(true)
                                                        }
                                                    val configured =
                                                        withContext(Dispatchers.Default) {
                                                            runSuspendCatching {
                                                                vaultAuthSessionManager.get().configureVaultPin(
                                                                    pin = pin,
                                                                    hasExistingProtectedVaultItems =
                                                                    hasExistingProtectedVaultItems,
                                                                )
                                                            }
                                                        }
                                                    if (configured.isSuccess) {
                                                        pendingVaultLockAction = null
                                                        preLockPinError = null
                                                        when (activePendingLock) {
                                                            is PendingVaultLockAction.Threads -> {
                                                                val movedResult =
                                                                    withContext(Dispatchers.IO) {
                                                                        runSuspendCatching {
                                                                            vaultTrashCoordinator.transitionThreadsInVaultTrash(
                                                                                threads = activePendingLock.threads,
                                                                                moveToTrash = false,
                                                                            )
                                                                        }
                                                                    }
                                                                movedResult
                                                                    .onSuccess { movedIds ->
                                                                        activePendingLock.onLocked(movedIds.size)
                                                                    }.onFailure {
                                                                        inboxSnackbarHostState.showSnackbar(
                                                                            getString(R.string.inbox_feedback_lock_vault_failed),
                                                                        )
                                                                    }
                                                            }

                                                            is PendingVaultLockAction.Conversation -> {
                                                                val lockResult =
                                                                    withContext(Dispatchers.IO) {
                                                                        runSuspendCatching {
                                                                            vaultTrashCoordinator.transitionSenderInVaultTrash(
                                                                                senderAddress = activePendingLock.senderAddress,
                                                                                threadId = activePendingLock.threadId,
                                                                                moveToTrash = false,
                                                                            )
                                                                        }
                                                                    }
                                                                lockResult
                                                                    .onSuccess {
                                                                        activePendingLock.onLocked()
                                                                    }.onFailure {
                                                                        inboxSnackbarHostState.showSnackbar(
                                                                            getString(R.string.inbox_feedback_lock_vault_failed),
                                                                        )
                                                                    }
                                                            }
                                                        }
                                                        runSuspendCatching { vaultAuthSessionManager.get().lockVaultSession() }
                                                    } else {
                                                        preLockPinError = getString(R.string.vault_pin_existing_items_error)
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
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        handleActivityUserInteraction(
            vaultAuthSessionManager =
                if (::vaultAuthSessionManager.isInitialized) vaultAuthSessionManager.get() else null,
            financeAuthSessionManager =
                if (::financeAuthSessionManager.isInitialized) financeAuthSessionManager.get() else null,
            isVaultRouteActive = isVaultRouteActive,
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

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        pendingNotificationDestination.value?.let { destination ->
            outState.putString(STATE_PENDING_NOTIFICATION_DESTINATION, destination)
        }
        pendingNotificationReminderId.value?.let { reminderId ->
            outState.putString(STATE_PENDING_NOTIFICATION_REMINDER_ID, reminderId)
        }
    }

    override fun onDestroy() {
        removeOnNewIntentListener(newIntentListener)
        super.onDestroy()
    }

    private suspend fun reconcileSecurityPreferencesFromMetadata(securityPreferencesStore: AppSecurityPreferencesStore) {
        withContext(Dispatchers.IO) {
            runCatchingNonCancellation {
                wholeAppFlagSecurePreferencesStore
                    .get()
                    .getExplicitWholeAppFlagSecureEnabled()
                    ?.let(securityPreferencesStore::setWholeAppFlagSecureEnabled)
            }
            runCatchingNonCancellation {
                wholeAppFlagSecurePreferencesStore
                    .get()
                    .getExplicitIncognitoKeyboardEnabled()
                    ?.let(securityPreferencesStore::setIncognitoKeyboardEnabled)
            }
            runCatchingNonCancellation {
                otpClipboardAutoClearPreferencesStore
                    .get()
                    .getExplicitDelaySeconds()
                    ?.let(securityPreferencesStore::setOtpClipboardAutoClearSeconds)
            }
        }
    }

    private suspend fun hydrateThreadDraftPreviews(
        threads: List<InboxThreadSummary>,
        draftsByThreadKey: Map<String, ThreadDraftSummary>,
    ): List<InboxThreadSummary> {
        if (threads.isEmpty()) return threads
        val needsFallbackLookup =
            threads.any { thread ->
                !thread.hasDraft &&
                    thread.draftPreview.isNullOrBlank() &&
                    draftsByThreadKey[thread.threadKey]?.draftBody.isNullOrBlank()
            }
        val fallbackDraftsByKey =
            if (needsFallbackLookup) {
                loadFallbackReplyDraftsByKey()
            } else {
                emptyMap()
            }
        return mergeThreadDraftPreviews(
            threads = threads,
            draftsByThreadKey = draftsByThreadKey,
            fallbackDraftsByKey = fallbackDraftsByKey,
        )
    }

    private suspend fun loadFallbackReplyDraftsByKey(): Map<String, String> =
        runSuspendCatching {
            val rows = privateSmsDatabase.get().appMetadataDao().getByKeyPrefix("reply_draft:")
            filterFallbackReplyDrafts(rows)
        }.getOrDefault(emptyMap())

    private suspend fun autoUnarchiveThreadsWithNewActivity(archivedThreads: List<InboxThreadSummary>) {
        if (archivedThreads.isEmpty()) return
        val db = runSuspendCatching { privateSmsDatabase.get() }.getOrNull() ?: return
        val keepArchivedChatsArchived =
            runSuspendCatching {
                parseKeepArchivedChatsArchived(
                    db.appMetadataDao().getByKey(KEY_KEEP_ARCHIVED_CHATS_ARCHIVED)?.metadataValue,
                )
            }.getOrDefault(false)
        if (
            autoUnarchiveThreadsWithNewActivityInDao(
                dao = db.threadTriageStateDao(),
                archivedThreads = archivedThreads,
                keepArchivedChatsArchived = keepArchivedChatsArchived,
            )
        ) {
            backgroundInboxSorter.refreshInboxIfAuthorized()
        }
    }

    private suspend fun updateThreadTriageFlags(
        threads: List<InboxThreadSummary>,
        transform: (ThreadTriageStateEntity, Long) -> ThreadTriageStateEntity,
    ): ThreadTriageRollbackSnapshot {
        if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
        val dao = privateSmsDatabase.get().threadTriageStateDao()
        val previous =
            updateThreadTriageFlagsInDao(
                dao = dao,
                threads = threads,
                transform = transform,
            )
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return ThreadTriageRollbackSnapshot(triageStates = previous)
    }

    private suspend fun restoreThreadTriageSnapshots(previous: ThreadTriageRollbackSnapshot) {
        if (previous.isEmpty()) return
        val db = privateSmsDatabase.get()
        db.withTransaction {
            restoreThreadTriageRollbackSnapshotInDaos(
                threadTriageStateDao = db.threadTriageStateDao(),
                appMetadataDao = db.appMetadataDao(),
                conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                snapshot = previous,
            )
        }
        backgroundInboxSorter.refreshInboxIfAuthorized()
    }

    private suspend fun snoozeThreads(
        threads: List<InboxThreadSummary>,
        preset: ChatSnoozePreset,
    ): ThreadTriageRollbackSnapshot {
        if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
        val db = privateSmsDatabase.get()
        val previous =
            db.withTransaction {
                snoozeThreadsInDaos(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threads = threads,
                    preset = preset,
                )
            }
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return previous
    }

    private suspend fun muteThreads(threads: List<InboxThreadSummary>): ThreadTriageRollbackSnapshot {
        if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
        val db = privateSmsDatabase.get()
        val previous =
            db.withTransaction {
                muteThreadsInDaos(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threads = threads,
                )
            }
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return previous
    }

    private suspend fun clearSnoozeThreads(threads: List<InboxThreadSummary>): ThreadTriageRollbackSnapshot {
        if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
        val db = privateSmsDatabase.get()
        val previous =
            db.withTransaction {
                clearThreadsSnoozeInDaos(
                    appMetadataDao = db.appMetadataDao(),
                    threadTriageStateDao = db.threadTriageStateDao(),
                    conversationNotificationPreferenceDao = db.conversationNotificationPreferenceDao(),
                    threads = threads,
                )
            }
        backgroundInboxSorter.refreshInboxIfAuthorized()
        return previous
    }

    private suspend fun toggleThreadsReadState(
        threads: List<InboxThreadSummary>,
        markRead: Boolean,
    ): Int {
        if (!smsRoleController.isSmsRoleHeld() || threads.isEmpty()) return 0
        val repo = telephonyThreadRepository.get()
        val targets =
            threads.map { thread ->
                ThreadReadTarget(
                    threadId = thread.threadId,
                    fallbackAddress = thread.senderAddress,
                )
            }
        return if (markRead) {
            repo.markThreadsAsRead(targets)
        } else {
            repo.markThreadsAsUnread(targets)
        }
    }

    private suspend fun applyInboxMoveRule(
        threads: List<InboxThreadSummary>,
        destination: SmsCategory,
        scope: RuleScope,
        customFolderName: String? = null,
    ) {
        if (threads.isEmpty()) return
        val repo = scopedInboxRepository.get()
        val now = System.currentTimeMillis()
        val anchorMessages =
            resolveInboxMoveAnchorMessages(
                threads = threads,
                scope = scope,
                contactsResolver = contactsResolver,
                scopedInboxRepository = repo,
            )
        if (anchorMessages.isEmpty()) return
        repo.applyMoveDecisions(
            anchorMessages = anchorMessages,
            targetCategory = destination,
            scope = scope,
            nowEpochMs = now,
            customFolderName = customFolderName,
        )
        backgroundInboxSorter.refreshInboxIfAuthorized()
    }

    private fun handleComposeIntentAsync(
        source: Intent?,
        clearExtrasAfterSnapshot: Boolean,
    ) {
        val snapshot = snapshotComposeIntentForValidation(source) ?: return
        if (clearExtrasAfterSnapshot) {
            clearComposeExtras(source)
        }
        val ownPkg = packageName
        val pm = composePackageManagerProvider()
        val resolver = applicationContext.contentResolver
        pendingComposeIntentJob?.cancel()
        pendingComposeIntentJob =
            lifecycleScope.launch {
                val draft =
                    withContext(composeGrantIoDispatcher) {
                        val validated =
                            validateComposeIntentSnapshot(
                                snapshot = snapshot,
                                ownPackageName = ownPkg,
                                packageManager = pm,
                            )
                        if (snapshot.shouldTakePersistableReadGrants && validated.attachmentUris.isNotEmpty()) {
                            takePersistableReadGrants(
                                contentResolver = resolver,
                                attachmentUris = validated.attachmentUris,
                            )
                        }
                        validated
                    }
                pendingComposeDraft.value = draft
            }
    }

    private fun clearComposeExtras(target: Intent?) {
        target?.removeExtra(ComposeDestination.EXTRA_OPEN_COMPOSE)
        target?.removeExtra(ComposeDestination.EXTRA_RECIPIENTS)
        target?.removeExtra(ComposeDestination.EXTRA_BODY)
        target?.removeExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS)
        target?.removeExtra(ComposeDestination.EXTRA_DIRECT_SHARE_SHORTCUT_ID)
        target?.removeExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
        target?.removeExtra(Intent.EXTRA_STREAM)
        target?.clipData = null
        ComposeAttachmentHandoff.clearToken(target)
    }

    private fun extractConversationDeepLinkFromActivityIntent(source: Intent?): ConversationDeepLinkPayload? {
        if (source == null) return null
        if (!source.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false)) {
            return null
        }
        val sender =
            source
                .getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER)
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

    private fun extractNotificationDestinationFromActivityIntent(source: Intent?): String? {
        if (source == null) return null
        return source
            .getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    private fun clearNotificationDestinationExtras(target: Intent?) {
        clearNotificationDestinationIntentExtras(target)
    }

    @Suppress("LongParameterList")
    private suspend fun syncLauncherShortcutsAndWidget(
        threads: List<InboxThreadSummary>,
        isAppLockEnabled: Boolean,
        isAuthStateHydrated: Boolean,
        hasPinStorageReadError: Boolean = false,
        isDisguisedLauncherAliasActive: Boolean = false,
        isDecoyVaultActive: Boolean = false,
    ) {
        syncLauncherShortcuts(
            context = this,
            threads = threads,
            isAppLockEnabled = isAppLockEnabled,
            isAuthStateHydrated = isAuthStateHydrated,
            vaultTrashDaoProvider = { privateSmsDatabase.get().vaultTrashDao() },
            blockRuleMatcherProvider = { blockRuleMatcher.get() },
            lastSyncedSignature = lastSyncedShortcutSignature,
            vaultMembershipResolverProvider = {
                val db = privateSmsDatabase.get()
                VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao())
            },
            hasPinStorageReadError = hasPinStorageReadError,
            isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
            isDecoyVaultActive = isDecoyVaultActive,
            contactsResolverProvider = { contactsResolver },
            threadParticipantsBatchLoader = { threadIds ->
                telephonyThreadRepository.get().loadThreadParticipantsBatch(threadIds)
            },
            selfNumbersProvider = {
                activeSimProvider.get().getActiveSims().mapNotNull { slot ->
                    slot.phoneNumber?.trim()?.takeIf(String::isNotEmpty)
                }
            },
        )
    }

    @Composable
    internal fun VaultRouteLifecycleEffect(
        authSessionManager: VaultAuthSessionManager,
        cleanupScope: CoroutineScope,
        cleanupDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) {
        DisposableEffect(authSessionManager) {
            isVaultRouteActive = true
            authSessionManager.lockVaultSession()
            onDispose {
                isVaultRouteActive = false
                authSessionManager.lockVaultSession()
                cleanupScope.launch(cleanupDispatcher) {
                    runCatchingNonCancellation {
                        cleanupOrphanedVaultedThreadRules(
                            vaultTrashDao = privateSmsDatabase.get().vaultTrashDao(),
                            preRegisteredContactsStore = vaultPreRegisteredContactsStore.get(),
                        )
                        backgroundInboxSorter.refreshInboxIfAuthorized()
                    }
                }
            }
        }
    }
}

internal data class ShortcutCandidateSignature(
    val shortcutId: String,
    val displayTitle: String,
    val isPinned: Boolean,
    val timestampEpochMs: Long,
)

internal data class LauncherShortcutSyncSignature(
    val isAppLockEnabled: Boolean,
    val isAuthStateHydrated: Boolean,
    val candidates: List<ShortcutCandidateSignature>,
    val revokedThreadIds: Set<Long>,
    val revokedSenderAddresses: Set<String>,
)

internal data class ShortcutFilterInputs(
    val matcher: BlockRuleMatcher,
    val blockSnapshot: com.mysmsapp.privatesms.core.database.CompiledBlockRuleSnapshot,
    val vaultedIds: Set<Long>,
    val vaultedAddresses: Set<String>,
    val trashedIds: Set<Long>,
    val trashedAddresses: Set<String>,
    val contactsResolver: ContactsResolver = EmptyContactsResolver,
) {
    fun resolveSavedContactsForBodyRules(addresses: Collection<String>): Map<String, Boolean> {
        if (!blockSnapshot.hasBodyRules) return emptyMap()
        val uniqueSenders =
            addresses
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .toList()
        if (uniqueSenders.isEmpty()) return emptyMap()
        return runCatchingNonCancellation { contactsResolver.resolveSavedContactStatus(uniqueSenders) }
            .getOrDefault(emptyMap())
    }

    fun createLazySavedContactLookup(): (String) -> Boolean {
        if (!blockSnapshot.hasBodyRules) return { false }
        val cache = HashMap<String, Boolean>()
        return { address ->
            val trimmed = address.trim()
            if (trimmed.isEmpty()) {
                false
            } else {
                cache.getOrPut(trimmed) {
                    runCatchingNonCancellation {
                        contactsResolver.resolveSavedContactStatus(listOf(trimmed))[trimmed] == true
                    }.getOrDefault(false)
                }
            }
        }
    }
}

internal suspend fun loadShortcutFilterInputs(
    vaultTrashDaoProvider: () -> VaultTrashDao,
    blockRuleMatcherProvider: () -> BlockRuleMatcher,
    vaultMembershipResolverProvider: (() -> VaultMembershipResolver)? = null,
    contactsResolverProvider: (() -> ContactsResolver)? = null,
): ShortcutFilterInputs? {
    val vaultTrashDao = runCatchingNonCancellation { vaultTrashDaoProvider() }.getOrNull() ?: return null
    val vaultSnapshot =
        runCatchingNonCancellation {
            val resolver =
                vaultMembershipResolverProvider?.invoke()
                    ?: VaultMembershipResolver(vaultTrashDao = vaultTrashDao, appMetadataDao = null)
            resolver.loadSnapshot()
        }.getOrNull() ?: return null
    val trashedMessages = runCatchingNonCancellation { vaultTrashDao.getDistinctTrashedThreadAddresses() }.getOrNull() ?: return null
    val matcher = runCatchingNonCancellation { blockRuleMatcherProvider() }.getOrNull() ?: return null
    val blockSnapshot = runCatchingNonCancellation { matcher.loadCompiledSnapshot() }.getOrNull() ?: return null
    val contactsResolver =
        contactsResolverProvider
            ?.let { provider -> runCatchingNonCancellation { provider() }.getOrNull() }
            ?: EmptyContactsResolver
    val trashedIds = trashedMessages.mapNotNullTo(HashSet()) { it.threadId.takeIf { id -> id > 0L } }
    val trashedAddresses =
        trashedMessages
            .mapNotNull { SenderAddressNormalizer.DEFAULT.normalize(it.address).ifEmpty { null } }
            .toHashSet()
    return ShortcutFilterInputs(
        matcher = matcher,
        blockSnapshot = blockSnapshot,
        vaultedIds = vaultSnapshot.vaultedThreadIds,
        vaultedAddresses = vaultSnapshot.vaultedNormalizedAddresses,
        trashedIds = trashedIds,
        trashedAddresses = trashedAddresses,
        contactsResolver = contactsResolver,
    )
}

private fun buildLauncherShortcutSyncSignature(
    candidates: List<ConversationShortcutCandidate>,
    revokedThreadIds: Set<Long>,
    revokedSenderAddresses: Set<String>,
): LauncherShortcutSyncSignature =
    LauncherShortcutSyncSignature(
        isAppLockEnabled = false,
        isAuthStateHydrated = true,
        candidates =
            candidates.map { candidate ->
                ShortcutCandidateSignature(
                    shortcutId = candidate.shortcutId,
                    displayTitle = candidate.displayTitle,
                    isPinned = candidate.isPinned,
                    timestampEpochMs = candidate.timestampEpochMs,
                )
            },
        revokedThreadIds = revokedThreadIds,
        revokedSenderAddresses = revokedSenderAddresses,
    )

internal fun isPinShortcutActionAvailable(
    policy: ShortcutSuppressionPolicy,
    isVaultOwnedThread: Boolean,
    senderAddress: String,
    canRequestPinShortcut: Boolean,
): Boolean =
    !ConversationShortcutManager.areShortcutsSuppressed(policy) &&
        !isVaultOwnedThread &&
        senderAddress.isNotBlank() &&
        canRequestPinShortcut

private data class ShortcutMmsParticipantFilterResult(
    val participantsByThreadId: Map<Long, List<String>>,
    val disqualifiedThreadIds: MutableSet<Long>,
)

private fun isCandidateMmsThreadForParticipantCheck(
    thread: InboxThreadSummary,
    inputs: ShortcutFilterInputs,
): Boolean {
    if (!thread.isMms || thread.threadId <= 0L) return false
    if (thread.isArchived || thread.senderAddress.isBlank()) return false
    if (thread.threadId in inputs.vaultedIds || thread.threadId in inputs.trashedIds) {
        return false
    }
    val normalized = SenderAddressNormalizer.DEFAULT.normalize(thread.senderAddress)
    return normalized.isEmpty() || (normalized !in inputs.vaultedAddresses && normalized !in inputs.trashedAddresses)
}

private fun isShortcutMmsParticipantDisqualified(
    participant: String,
    inputs: ShortcutFilterInputs,
): Boolean {
    if (participant.isEmpty()) return true
    val normalized = SenderAddressNormalizer.DEFAULT.normalize(participant)
    val isVaultedOrTrashed =
        normalized.isNotEmpty() &&
            (normalized in inputs.vaultedAddresses || normalized in inputs.trashedAddresses)
    return isVaultedOrTrashed || inputs.matcher.isBlocked(inputs.blockSnapshot, participant)
}

private suspend fun loadShortcutMmsParticipantFilterResult(
    threads: List<InboxThreadSummary>,
    inputs: ShortcutFilterInputs,
    threadParticipantsBatchLoader: (suspend (Collection<Long>) -> Map<Long, List<String>>)?,
    selfNumbersProvider: (() -> Collection<String>)?,
): ShortcutMmsParticipantFilterResult {
    val disqualifiedThreadIds = LinkedHashSet<Long>()
    val candidateIds =
        threads
            .asSequence()
            .filter { isCandidateMmsThreadForParticipantCheck(it, inputs) }
            .map { it.threadId }
            .distinct()
            .toList()
    if (candidateIds.isEmpty()) {
        return ShortcutMmsParticipantFilterResult(emptyMap(), disqualifiedThreadIds)
    }
    val rawParticipantsByThread =
        threadParticipantsBatchLoader?.let { loader ->
            runCatchingNonCancellation { loader(candidateIds) }.getOrNull()
        }
    if (rawParticipantsByThread == null) {
        disqualifiedThreadIds.addAll(candidateIds)
        return ShortcutMmsParticipantFilterResult(emptyMap(), disqualifiedThreadIds)
    }
    val selfNumbers =
        runCatchingNonCancellation {
            selfNumbersProvider?.invoke().orEmpty()
        }.getOrDefault(emptyList())
    val eligibleParticipantsByThread = HashMap<Long, List<String>>(candidateIds.size)
    for (threadId in candidateIds) {
        val rawParticipants = rawParticipantsByThread[threadId].orEmpty()
        val trimmedParticipants =
            ActiveSimProvider
                .filterOutSelfNumbers(rawParticipants, selfNumbers)
                .map { it.trim() }
        if (trimmedParticipants.isEmpty() || trimmedParticipants.any { isShortcutMmsParticipantDisqualified(it, inputs) }) {
            disqualifiedThreadIds.add(threadId)
        } else {
            eligibleParticipantsByThread[threadId] = trimmedParticipants
        }
    }
    return ShortcutMmsParticipantFilterResult(
        participantsByThreadId = eligibleParticipantsByThread,
        disqualifiedThreadIds = disqualifiedThreadIds,
    )
}

private fun isShortcutThreadBlocked(
    thread: InboxThreadSummary,
    inputs: ShortcutFilterInputs,
    mmsFilterResult: ShortcutMmsParticipantFilterResult,
    isSavedContact: (String) -> Boolean,
): Boolean {
    val senderBlocked =
        inputs.matcher.isBlocked(
            snapshot = inputs.blockSnapshot,
            senderAddress = thread.senderAddress,
            messageBody = thread.snippet,
            isSavedContact = isSavedContact(thread.senderAddress),
        )
    if (senderBlocked) {
        if (thread.isMms && thread.threadId > 0L) {
            mmsFilterResult.disqualifiedThreadIds.add(thread.threadId)
        }
        return true
    }
    if (!thread.isMms || thread.threadId <= 0L) return false
    val participants = mmsFilterResult.participantsByThreadId[thread.threadId]
    val memberBlocked =
        participants.isNullOrEmpty() ||
            participants.any { participant ->
                inputs.matcher.isBlocked(
                    snapshot = inputs.blockSnapshot,
                    senderAddress = participant,
                    messageBody = thread.snippet,
                    isSavedContact = isSavedContact(participant),
                )
            }
    if (memberBlocked) {
        mmsFilterResult.disqualifiedThreadIds.add(thread.threadId)
    }
    return memberBlocked
}

@Suppress("LongParameterList", "ReturnCount")
internal suspend fun syncLauncherShortcuts(
    context: Context,
    threads: List<InboxThreadSummary>,
    isAppLockEnabled: Boolean,
    isAuthStateHydrated: Boolean,
    vaultTrashDaoProvider: () -> VaultTrashDao,
    blockRuleMatcherProvider: () -> BlockRuleMatcher,
    lastSyncedSignature: AtomicReference<LauncherShortcutSyncSignature?>,
    onClearAllShortcuts: (Context) -> Unit = ConversationShortcutManager::clearAllShortcuts,
    onSyncDynamicShortcuts: (
        Context,
        List<ConversationShortcutCandidate>,
        Boolean,
        Boolean,
        Collection<Long>,
        Collection<String>,
    ) -> Boolean = { ctx, candidates, appLockEnabled, authHydrated, revokedIds, revokedSenders ->
        ConversationShortcutManager.syncDynamicShortcuts(
            context = ctx,
            candidates = candidates,
            isAppLockEnabled = appLockEnabled,
            isAuthStateHydrated = authHydrated,
            revokedThreadIds = revokedIds,
            revokedSenderAddresses = revokedSenders,
        )
    },
    vaultMembershipResolverProvider: (() -> VaultMembershipResolver)? = null,
    isDisguisedLauncherAliasActive: Boolean = false,
    isDecoyVaultActive: Boolean = false,
    contactsResolverProvider: (() -> ContactsResolver)? = null,
    hasPinStorageReadError: Boolean = false,
    threadParticipantsBatchLoader: (suspend (Collection<Long>) -> Map<Long, List<String>>)? = null,
    selfNumbersProvider: (() -> Collection<String>)? = null,
): Boolean {
    fun failClosed(): Boolean {
        lastSyncedSignature.set(null)
        onClearAllShortcuts(context)
        return false
    }
    val suppressionPolicy =
        ShortcutSuppressionPolicy(
            isAuthStateHydrated = isAuthStateHydrated,
            isAppLockEnabled = isAppLockEnabled,
            hasPinStorageReadError = hasPinStorageReadError,
            isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
            isDecoyVaultActive = isDecoyVaultActive,
        )
    if (ConversationShortcutManager.areShortcutsSuppressed(suppressionPolicy)) {
        return failClosed()
    }
    val inputs =
        loadShortcutFilterInputs(
            vaultTrashDaoProvider = vaultTrashDaoProvider,
            blockRuleMatcherProvider = blockRuleMatcherProvider,
            vaultMembershipResolverProvider = vaultMembershipResolverProvider,
            contactsResolverProvider = contactsResolverProvider,
        ) ?: return failClosed()
    val mmsFilterResult =
        loadShortcutMmsParticipantFilterResult(
            threads = threads,
            inputs = inputs,
            threadParticipantsBatchLoader = threadParticipantsBatchLoader,
            selfNumbersProvider = selfNumbersProvider,
        )
    val isSavedContact = inputs.createLazySavedContactLookup()
    val candidates =
        ConversationShortcutManager.selectCandidates(
            threads = threads,
            isAppLockEnabled = false,
            isAuthStateHydrated = true,
            vaultedThreadIds = inputs.vaultedIds + mmsFilterResult.disqualifiedThreadIds,
            vaultedNormalizedAddresses = inputs.vaultedAddresses,
            trashedThreadIds = inputs.trashedIds,
            trashedNormalizedAddresses = inputs.trashedAddresses,
            isBlocked = { thread -> isShortcutThreadBlocked(thread, inputs, mmsFilterResult, isSavedContact) },
        )
    val revokedThreadIds = inputs.vaultedIds + inputs.trashedIds + mmsFilterResult.disqualifiedThreadIds
    val revokedSenderAddresses = inputs.vaultedAddresses + inputs.trashedAddresses
    val nextSignature = buildLauncherShortcutSyncSignature(candidates, revokedThreadIds, revokedSenderAddresses)
    if (lastSyncedSignature.get() == nextSignature) return false
    val synced = onSyncDynamicShortcuts(context, candidates, false, true, revokedThreadIds, revokedSenderAddresses)
    if (candidates.isEmpty() || synced) {
        lastSyncedSignature.set(nextSignature)
    }
    return synced
}

private data class MmsPinParticipantCheckRequest(
    val threadId: Long,
    val messageBody: String,
    val threadParticipantsLoader: (suspend (Long) -> List<String>)?,
    val selfNumbersProvider: (() -> Collection<String>)?,
)

@Suppress("ReturnCount")
private suspend fun areMmsParticipantsEligibleForPin(
    request: MmsPinParticipantCheckRequest,
    inputs: ShortcutFilterInputs,
    isSavedContact: (String) -> Boolean,
): Boolean {
    val loader = request.threadParticipantsLoader ?: return false
    val rawParticipants =
        runCatchingNonCancellation {
            loader(request.threadId)
        }.getOrNull() ?: return false
    val selfNumbers =
        runCatchingNonCancellation {
            request.selfNumbersProvider?.invoke().orEmpty()
        }.getOrDefault(emptyList())
    val filteredParticipants = ActiveSimProvider.filterOutSelfNumbers(rawParticipants, selfNumbers)
    if (filteredParticipants.isEmpty()) return false
    return filteredParticipants.all { participant ->
        val trimmed = participant.trim()
        if (trimmed.isEmpty()) return@all false
        val normalized = SenderAddressNormalizer.DEFAULT.normalize(trimmed)
        if (
            normalized.isNotEmpty() &&
            (normalized in inputs.vaultedAddresses || normalized in inputs.trashedAddresses)
        ) {
            return@all false
        }
        !inputs.matcher.isBlocked(
            snapshot = inputs.blockSnapshot,
            senderAddress = trimmed,
            messageBody = request.messageBody,
            isSavedContact = isSavedContact(trimmed),
        )
    }
}

private suspend fun isPinConversationBlocked(
    senderAddress: String,
    isMmsThread: Boolean,
    mmsRequest: MmsPinParticipantCheckRequest,
    inputs: ShortcutFilterInputs,
): Boolean {
    val isSavedContact = inputs.createLazySavedContactLookup()
    val senderBlocked =
        inputs.matcher.isBlocked(
            snapshot = inputs.blockSnapshot,
            senderAddress = senderAddress,
            messageBody = mmsRequest.messageBody,
            isSavedContact = isSavedContact(senderAddress),
        )
    if (senderBlocked) return true
    if (!isMmsThread || mmsRequest.threadId <= 0L) return false
    return withContext(Dispatchers.IO) {
        !areMmsParticipantsEligibleForPin(
            request = mmsRequest,
            inputs = inputs,
            isSavedContact = isSavedContact,
        )
    }
}

private fun pinShortcutFeedbackMessage(
    context: Context,
    result: PinConversationShortcutResult,
): String =
    when (result) {
        PinConversationShortcutResult.PINNED -> context.getString(R.string.conversation_shortcut_pinned_feedback)
        PinConversationShortcutResult.UNSUPPORTED_LAUNCHER ->
            context.getString(R.string.conversation_shortcut_unsupported_feedback)
        PinConversationShortcutResult.SUPPRESSED,
        PinConversationShortcutResult.INELIGIBLE,
        -> context.getString(R.string.conversation_shortcut_ineligible_feedback)
    }

@Suppress("LongParameterList")
internal suspend fun requestPinConversationShortcutWithFeedback(
    context: Context,
    threadId: Long,
    senderAddress: String,
    displayTitle: String,
    isAppLockEnabled: Boolean,
    isAuthStateHydrated: Boolean,
    isVaultOwnedThread: Boolean,
    vaultTrashDaoProvider: () -> VaultTrashDao,
    blockRuleMatcherProvider: () -> BlockRuleMatcher,
    vaultMembershipResolverProvider: (() -> VaultMembershipResolver)? = null,
    hasPinStorageReadError: Boolean = false,
    isDisguisedLauncherAliasActive: Boolean = false,
    isDecoyVaultActive: Boolean = false,
    isMmsThread: Boolean = false,
    messageBody: String = "",
    contactsResolverProvider: (() -> ContactsResolver)? = null,
    threadParticipantsLoader: (suspend (Long) -> List<String>)? = null,
    selfNumbersProvider: (() -> Collection<String>)? = null,
): String {
    val suppressionPolicy =
        ShortcutSuppressionPolicy(
            isAuthStateHydrated = isAuthStateHydrated,
            isAppLockEnabled = isAppLockEnabled,
            hasPinStorageReadError = hasPinStorageReadError,
            isDisguisedLauncherAliasActive = isDisguisedLauncherAliasActive,
            isDecoyVaultActive = isDecoyVaultActive,
        )
    if (ConversationShortcutManager.areShortcutsSuppressed(suppressionPolicy)) {
        return pinShortcutFeedbackMessage(context, PinConversationShortcutResult.SUPPRESSED)
    }
    if (isVaultOwnedThread || senderAddress.isBlank()) {
        return pinShortcutFeedbackMessage(context, PinConversationShortcutResult.INELIGIBLE)
    }
    val inputs =
        withContext(Dispatchers.IO) {
            loadShortcutFilterInputs(
                vaultTrashDaoProvider = vaultTrashDaoProvider,
                blockRuleMatcherProvider = blockRuleMatcherProvider,
                vaultMembershipResolverProvider = vaultMembershipResolverProvider,
                contactsResolverProvider = contactsResolverProvider,
            )
        } ?: return pinShortcutFeedbackMessage(context, PinConversationShortcutResult.INELIGIBLE)
    val blocked =
        isPinConversationBlocked(
            senderAddress = senderAddress,
            isMmsThread = isMmsThread,
            mmsRequest =
                MmsPinParticipantCheckRequest(
                    threadId = threadId,
                    messageBody = messageBody,
                    threadParticipantsLoader = threadParticipantsLoader,
                    selfNumbersProvider = selfNumbersProvider,
                ),
            inputs = inputs,
        )
    val result =
        ConversationShortcutManager.requestPinConversationShortcut(
            context = context,
            threadId = threadId,
            senderAddress = senderAddress,
            displayTitle = displayTitle,
            isAppLockEnabled = suppressionPolicy.isAppLockEnabled,
            isAuthStateHydrated = suppressionPolicy.isAuthStateHydrated,
            hasPinStorageReadError = suppressionPolicy.hasPinStorageReadError,
            isVaultOwnedThread = false,
            vaultedThreadIds = inputs.vaultedIds,
            vaultedNormalizedAddresses = inputs.vaultedAddresses,
            trashedThreadIds = inputs.trashedIds,
            isBlocked = blocked,
            trashedNormalizedAddresses = inputs.trashedAddresses,
            isDisguisedLauncherAliasActive = suppressionPolicy.isDisguisedLauncherAliasActive,
            isDecoyVaultActive = suppressionPolicy.isDecoyVaultActive,
        )
    return pinShortcutFeedbackMessage(context, result)
}

internal data class RawComposeIntentSnapshot(
    val recipients: String,
    val body: String,
    val rawAttachmentUris: List<String>,
    val shouldTakePersistableReadGrants: Boolean,
    val directShareShortcutId: String = "",
)

internal fun snapshotComposeIntentForValidation(source: Intent?): RawComposeIntentSnapshot? {
    if (source == null) return null
    if (!source.getBooleanExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, false)) {
        return null
    }
    val extraAttachmentList =
        source
            .getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS)
            .orEmpty()
    val extraAttachmentEncoded =
        if (extraAttachmentList.isEmpty()) {
            ComposeDestination.decodeAttachmentUris(
                source.getStringExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
            )
        } else {
            emptyList()
        }
    val parsedIntentAttachments = ComposeSmsUriParser.parseComposeAttachmentUris(source)
    val candidateAttachmentUris =
        (extraAttachmentList + extraAttachmentEncoded + parsedIntentAttachments)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
    val hasAuthorizedAttachments =
        candidateAttachmentUris.isNotEmpty() &&
            ComposeAttachmentHandoff.consumeToken(source)
    val rawAttachmentUris =
        if (hasAuthorizedAttachments) {
            candidateAttachmentUris
        } else {
            emptyList()
        }
    val shouldPersistGrants =
        hasAuthorizedAttachments &&
            (source.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 &&
            (source.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
    val directShareShortcutId =
        source
            .getStringExtra(ComposeDestination.EXTRA_DIRECT_SHARE_SHORTCUT_ID)
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?: source
                .getStringExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID)
                ?.trim()
                .orEmpty()
    return RawComposeIntentSnapshot(
        recipients = source.getStringExtra(ComposeDestination.EXTRA_RECIPIENTS).orEmpty(),
        body = source.getStringExtra(ComposeDestination.EXTRA_BODY).orEmpty(),
        rawAttachmentUris = rawAttachmentUris,
        shouldTakePersistableReadGrants = shouldPersistGrants,
        directShareShortcutId = directShareShortcutId,
    )
}

internal fun validateComposeIntentSnapshot(
    snapshot: RawComposeIntentSnapshot,
    ownPackageName: String = AppBrandConfig.DEFAULT_APPLICATION_ID,
    packageManager: PackageManager? = null,
): MainActivity.PendingComposeLaunchDraft {
    val providerOwnershipCache = if (packageManager != null) mutableMapOf<String, Boolean>() else null
    val attachmentUris =
        snapshot.rawAttachmentUris
            .filter {
                IncomingComposeUriValidator.isValidContentAttachmentUri(
                    rawUri = it,
                    ownPackageName = ownPackageName,
                    packageManager = packageManager,
                    providerOwnershipCache = providerOwnershipCache,
                )
            }.distinct()
    return MainActivity.PendingComposeLaunchDraft(
        recipients = snapshot.recipients,
        body = snapshot.body,
        attachmentUris = attachmentUris,
        directShareShortcutId = snapshot.directShareShortcutId,
    )
}

private sealed interface PendingVaultLockAction {
    data class Threads(
        val threads: List<InboxThreadSummary>,
        val onLocked: (Int) -> Unit,
    ) : PendingVaultLockAction

    data class Conversation(
        val senderAddress: String,
        val threadId: Long = -1L,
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
    isBiometricAvailable: Boolean = true,
) {
    FlagSecureScreenEffect(enabled = true)
    MySmsModalBottomSheet(
        onDismissRequest = {
            if (!isBusy) {
                onDismiss()
            }
        },
        allowScrimDismiss = !isBusy,
        testTag = "pre_lock_vault_pin_gate_overlay",
        containerColor = Color.Transparent,
        dragHandle = null,
        securePolicy = SecureFlagPolicy.SecureOn,
        scrollable = false,
    ) {
        VaultPinSheet(
            isPinConfigured = false,
            remainingThrottleSeconds = 0L,
            errorMessage = errorMessage,
            isBusy = isBusy,
            isBiometricAvailable = isBiometricAvailable,
            onClose = {
                if (!isBusy) {
                    onDismiss()
                }
            },
            onRequestBiometricUnlock = onRequestBiometricUnlock,
            onRequestDeviceLockRecovery = onRequestBiometricUnlock,
            onSubmitPinForUnlock = { pin -> SecretMemory.zeroize(pin) },
            onConfigureNewPin = onConfirmNewPin,
            handleBackPress = false,
        )
    }
}

private fun emptyVaultTrashInventory(): VaultTrashInventory =
    VaultTrashInventory(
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
private fun rememberHasExistingProtectedVaultItems(database: Lazy<PrivateSmsDatabase>): Boolean {
    val hasProtectedItems by
        produceState(initialValue = true, key1 = database) {
            value =
                withContext(Dispatchers.IO) {
                    runCatching {
                        database.get().vaultTrashDao().hasExistingProtectedVaultItems()
                    }.getOrDefault(true)
                }
        }
    return hasProtectedItems
}

internal fun buildAllMessagesSubIdBySmsId(
    messages: List<PassbookSmsRecord>,
    availableSims: List<ActiveSimSlot>,
): Map<String, Int> {
    if (messages.isEmpty() || availableSims.isEmpty()) return emptyMap()
    val subIdBySlotNumber = HashMap<Int, Int>(availableSims.size)
    for (sim in availableSims) {
        subIdBySlotNumber.putIfAbsent(sim.slotNumber, sim.subscriptionId)
    }
    val result = HashMap<String, Int>(messages.size)
    for (record in messages) {
        if (record.simSlot > 0) {
            val subId = subIdBySlotNumber[record.simSlot]
            if (subId != null) {
                result[record.smsId] = subId
            }
        }
    }
    return result
}

@Suppress("LongParameterList")
internal suspend fun movePassbookRecordsToTrashBatch(
    records: List<PassbookSmsRecord>,
    moveMessagesToTrashBatch: suspend (List<String>) -> Map<String, List<Long>>,
    refreshInbox: suspend () -> Unit,
    onShowUndoSnackbar: suspend (List<Long>) -> Unit,
    onClearStatus: suspend () -> Unit,
    onShowErrorStatus: suspend (String) -> Unit,
    totalFailureMessage: String,
    partialFailureMessage: (Int) -> String,
): AllMessagesDeleteResult {
    val messageIds = records.map { it.smsId }.distinct()
    if (messageIds.isEmpty()) return AllMessagesDeleteResult()
    val requestedIdSet = messageIds.toSet()
    val batchResult =
        runCatchingNonCancellation {
            moveMessagesToTrashBatch(messageIds)
        }
    if (batchResult.isFailure) {
        onShowErrorStatus(totalFailureMessage)
        return AllMessagesDeleteResult(
            movedSmsIds = emptySet(),
            failedSmsIds = requestedIdSet,
            errorMessage = totalFailureMessage,
        )
    }
    val movedMap = batchResult.getOrDefault(emptyMap())
    val movedSmsIds = movedMap.filterValues { it.isNotEmpty() }.keys.intersect(requestedIdSet)
    val movedMetaIds =
        movedMap
            .filterKeys { it in movedSmsIds }
            .values
            .flatten()
            .distinct()
    val failedSmsIds = requestedIdSet - movedSmsIds
    if (movedSmsIds.isEmpty() || movedMetaIds.isEmpty()) {
        onShowErrorStatus(totalFailureMessage)
        return AllMessagesDeleteResult(
            movedSmsIds = emptySet(),
            failedSmsIds = requestedIdSet,
            errorMessage = totalFailureMessage,
        )
    }
    runCatchingNonCancellation { refreshInbox() }
    return if (failedSmsIds.isEmpty()) {
        onClearStatus()
        onShowUndoSnackbar(movedMetaIds)
        AllMessagesDeleteResult(
            movedSmsIds = movedSmsIds,
            failedSmsIds = emptySet(),
            errorMessage = null,
        )
    } else {
        val partialError = partialFailureMessage(failedSmsIds.size)
        onShowErrorStatus(partialError)
        onShowUndoSnackbar(movedMetaIds)
        AllMessagesDeleteResult(
            movedSmsIds = movedSmsIds,
            failedSmsIds = failedSmsIds,
            errorMessage = partialError,
        )
    }
}

@Suppress("CyclomaticComplexMethod")
@Composable
internal fun HighlightedAllMessagesSection(
    highlightedSmsId: String,
    onBackToInbox: () -> Unit,
    onOpenHighlightedMessage: (String, String) -> Unit = { _, _ -> },
    contactsResolver: ContactsResolver = EmptyContactsResolver,
    availableSims: List<ActiveSimSlot> = emptyList(),
    previewDensity: InboxPreviewDensity = InboxPreviewDensity.DEFAULT,
    onEmptySpam: (suspend (List<PassbookSmsRecord>) -> AllMessagesDeleteResult)? = null,
    onBulkDeleteMessages: (suspend (List<PassbookSmsRecord>) -> AllMessagesDeleteResult)? = null,
    passbookViewModel: PassbookViewModel = hiltViewModel(),
) {
    val passbookState by passbookViewModel.uiState.collectAsStateWithLifecycle()
    val messageSubIdBySmsId =
        remember(passbookState.messages, availableSims) {
            buildAllMessagesSubIdBySmsId(
                messages = passbookState.messages,
                availableSims = availableSims,
            )
        }
    val resolvedDisplayNamesByAddress by produceState<Map<String, String>>(
        initialValue = emptyMap(),
        key1 = passbookState.messages,
        key2 = contactsResolver,
    ) {
        val addresses =
            passbookState.messages
                .map { it.senderAddress }
                .filter { it.isNotBlank() }
                .distinct()
        value =
            if (addresses.isEmpty()) {
                emptyMap()
            } else {
                withContext(Dispatchers.IO) {
                    contactsResolver
                        .lookupBatchByPhoneNumbers(addresses)
                        .mapNotNull { (addr, summary) ->
                            summary?.displayName?.takeIf { it.isNotBlank() }?.let { name -> addr to name }
                        }.toMap()
                }
            }
    }
    LaunchedEffect(highlightedSmsId, passbookState.isFinanceLocked) {
        if (passbookState.isFinanceLocked) {
            passbookViewModel.highlightSourceSms(null)
        } else {
            passbookViewModel.highlightSourceSms(highlightedSmsId)
        }
    }
    DisposableEffect(passbookViewModel) {
        onDispose {
            passbookViewModel.highlightSourceSms(null)
        }
    }
    BackHandler(onBack = onBackToInbox)
    Column(modifier = Modifier.fillMaxSize()) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(8.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.highlighted_all_messages_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            PrivateSmsTonalButton(
                onClick = onBackToInbox,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(stringResource(R.string.highlighted_all_messages_back_to_inbox))
            }
        }
        if (passbookState.isFinanceLocked) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(24.dp)
                        .testTag("highlighted_all_messages_locked_state"),
                contentAlignment = Alignment.Center,
            ) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.highlighted_all_messages_locked_title),
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = stringResource(R.string.highlighted_all_messages_locked_subtitle),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    PrivateSmsTonalButton(
                        onClick = onBackToInbox,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.highlighted_all_messages_return_to_inbox))
                    }
                }
            }
        } else {
            AllMessagesScreen(
                messages = passbookState.messages,
                highlightedSmsId = highlightedSmsId,
                resolvedDisplayNamesByAddress = resolvedDisplayNamesByAddress,
                availableSims = availableSims,
                messageSubIdBySmsId = messageSubIdBySmsId,
                previewDensity = previewDensity,
                onEmptySpam = onEmptySpam,
                onBulkDeleteMessages = onBulkDeleteMessages,
                onMessageClick = { record ->
                    onOpenHighlightedMessage(record.senderAddress, record.smsId)
                },
            )
        }
    }
}

@Composable
internal fun MainWorkspaceShell(
    appName: String,
    isSmsRoleHeld: Boolean,
    sortingState: InboxSortingState,
    activeSection: PrimarySectionTab,
    onSelectSection: (PrimarySectionTab) -> Unit,
    highlightedSmsId: String? = null,
    onHighlightSms: (String?) -> Unit = {},
    focusedReminderId: String? = null,
    onFocusedReminderConsumed: () -> Unit = {},
    onOpenPassbookTransaction: (String) -> Unit = {},
    visibleInboxMessagesFlow: Flow<List<MessageMetaRecord>>? = null,
    financeContent: @Composable () -> Unit = {},
    remindersContent: (@Composable () -> Unit)? = null,
    highlightedAllMessagesContent: @Composable (String) -> Unit = {},
    onOpenSettingsClick: () -> Unit,
    onRequestDefaultSmsRole: () -> Unit = onOpenSettingsClick,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    hideVaultEntryPoints: Boolean = false,
    threads: List<InboxThreadSummary> = emptyList(),
    blockedSenderFilter: InboxBlockedSenderFilter = InboxBlockedSenderFilter.EMPTY,
    starredMessageIndex: StarredMessageThreadIndex = StarredMessageThreadIndex.Empty,
    starredMessages: List<InboxStarredMessageItem> = emptyList(),
    defaultInboxTab: InboxFilterTab = InboxFilterTab.ALL_MESSAGES,
    onStarredTabActiveChange: (Boolean) -> Unit = {},
    customFolders: List<String> = emptyList(),
    customFolderStyles: Map<String, CustomFolderStyle> = emptyMap(),
    previewDensity: InboxPreviewDensity = InboxPreviewDensity.DEFAULT,
    sortMode: InboxSortMode = InboxSortMode.DEFAULT,
    onSelectSortMode: (InboxSortMode) -> Unit = {},
    unansweredNudgesByThreadKey: Map<String, UnansweredNudgeResult> = emptyMap(),
    vaultTrashInventory: VaultTrashInventory = emptyVaultTrashInventory(),
    statusBannerMessage: String? = null,
    statusBannerIsError: Boolean = false,
    onDismissStatusBanner: () -> Unit = {},
    onUndoStatusBanner: (() -> Unit)? = null,
    statusBannerActionLabel: String? = null,
    onStatusBannerAction: (() -> Unit)? = null,
    leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onOpenComposeClick: () -> Unit = {},
    onOpenOffersClick: () -> Unit = {},
    onOpenSchedulerClick: () -> Unit = {},
    onOpenBlockingClick: () -> Unit = {},
    onOpenSchedulerForSchedule: (String) -> Unit = { onOpenSchedulerClick() },
    onOpenThreadClick: (InboxThreadSummary) -> Unit = {},
    onOpenStarredMessageClick: (InboxStarredMessageItem) -> Unit = {},
    onUnstarMessageClick: (InboxStarredMessageItem) -> Unit = {},
    onUnstarMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onCopyStarredMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onForwardStarredMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onCopyStarredMessagesWithResult: ((List<InboxStarredMessageItem>, () -> Unit) -> Unit)? = null,
    onForwardStarredMessagesWithResult: ((List<InboxStarredMessageItem>, () -> Unit) -> Unit)? = null,
    promoCleanupPreview: ScopedCleanupPreview? = null,
    expiredOtpCleanupPreview: ScopedCleanupPreview? = null,
    isCleanupRunning: Boolean = false,
    onConfirmScopedCleanup: ((OnDemandCleanupScope) -> Unit)? = null,
    onConfirmClearExpiredRecentOtps: ((List<RecentOtpItem>) -> Unit)? = null,
    pendingUnstarredMessageIds: Set<String>? = null,
    onOpenSearchConversation: (String, Long, String?) -> Unit = { _, _, _ -> },
    isVaultPinConfigured: () -> Boolean = { true },
    onLockThreadsToVault: (List<InboxThreadSummary>) -> Unit = {},
    onMoveThreadsToTrash: (List<InboxThreadSummary>) -> Unit = {},
    onBlockThreads: (List<InboxThreadSummary>) -> Unit = {},
    onTogglePinThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleStarThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleArchiveThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleMuteThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onSnoozeThreads: (List<InboxThreadSummary>, ChatSnoozePreset) -> Unit = { _, _ -> },
    onClearSnoozeThreads: (List<InboxThreadSummary>) -> Unit = {},
    onDiscardDraftThreads: (List<InboxThreadSummary>) -> Unit = {},
    onToggleReadThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onMarkAllRead: (List<InboxThreadSummary>) -> Unit = { targets -> onToggleReadThreads(targets, true) },
    onMoveThreadsToCategory: (List<InboxThreadSummary>, SmsCategory, RuleScope) -> Unit = { _, _, _ -> },
    onMoveThreadsToCustomFolder: (List<InboxThreadSummary>, SmsCategory, RuleScope, String?) -> Unit =
        { targets, destination, scope, _ -> onMoveThreadsToCategory(targets, destination, scope) },
    retryingMmsThreadKeys: Set<String> = emptySet(),
    onRetryMmsClick: (InboxThreadSummary) -> Unit = {},
    onCopyRecentOtp: (RecentOtpItem) -> Unit = {},
    onMarkRecentOtpRead: ((RecentOtpItem) -> Unit)? = null,
    onDeleteRecentOtp: ((RecentOtpItem) -> Unit)? = null,
    onOpenRecentOtpThread: ((RecentOtpItem) -> Unit)? = null,
    availableSims: List<ActiveSimSlot> = emptyList(),
    selectedSimSubscriptionId: Int? = null,
    onSelectSimFilter: ((Int?) -> Unit)? = null,
    otpClipboardAutoClearSeconds: Int = 0,
    otpExpiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
    onOtpExpiryMinutesChange: ((Int) -> Unit)? = null,
    showDeviceIntegrityWarning: Boolean = false,
    onDismissDeviceIntegrityWarning: () -> Unit = {},
    onUnlockFinanceClick: (() -> Unit)? = null,
    isAppLockEnabled: Boolean = false,
    onLockAppNow: (() -> Unit)? = null,
    filterResetToken: Int = 0,
) {
    var searchQuery by rememberSaveable { mutableStateOf("") }
    var lastAppliedSearchResetToken by rememberSaveable { mutableIntStateOf(filterResetToken) }
    LaunchedEffect(filterResetToken) {
        if (filterResetToken != lastAppliedSearchResetToken) {
            searchQuery = ""
            lastAppliedSearchResetToken = filterResetToken
        }
    }
    BackHandler(enabled = activeSection != PrimarySectionTab.MESSAGES) {
        onSelectSection(PrimarySectionTab.MESSAGES)
    }
    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            MySmsBottomNavBar(
                selectedTab = activeSection.toBottomNavTab(),
                onSelectTab = { onSelectSection(it.toPrimarySectionTab()) },
            )
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .consumeWindowInsets(innerPadding),
        ) {
            if (showDeviceIntegrityWarning) {
                DeviceIntegrityWarningBanner(
                    onDismiss = onDismissDeviceIntegrityWarning,
                )
            }
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                when (activeSection) {
                    PrimarySectionTab.MESSAGES -> {
                        if (highlightedSmsId != null) {
                            highlightedAllMessagesContent(highlightedSmsId)
                        } else {
                            InboxHomeScreen(
                                appName = appName,
                                isSmsRoleHeld = isSmsRoleHeld,
                                sortingState = sortingState,
                                threads = threads,
                                trustedSenders = blockedSenderFilter.trustedSenders,
                                starredMessageIndex = starredMessageIndex,
                                starredMessages = starredMessages,
                                pendingUnstarredMessageIds = pendingUnstarredMessageIds,
                                defaultInboxTab = defaultInboxTab,
                                onStarredTabActiveChange = onStarredTabActiveChange,
                                customFolders = customFolders,
                                customFolderStyles = customFolderStyles,
                                previewDensity = previewDensity,
                                sortMode = sortMode,
                                onSelectSortMode = onSelectSortMode,
                                unansweredNudgesByThreadKey = unansweredNudgesByThreadKey,
                                vaultTrashInventory = vaultTrashInventory,
                                statusBannerMessage = statusBannerMessage,
                                statusBannerIsError = statusBannerIsError,
                                onDismissStatusBanner = onDismissStatusBanner,
                                onUndoStatusBanner = onUndoStatusBanner,
                                statusBannerActionLabel = statusBannerActionLabel,
                                onStatusBannerAction = onStatusBannerAction,
                                leftSwipeAction = leftSwipeAction,
                                rightSwipeAction = rightSwipeAction,
                                onOpenSettingsClick = onOpenSettingsClick,
                                onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
                                hideVaultEntryPoints = hideVaultEntryPoints,
                                onOpenComposeClick = onOpenComposeClick,
                                onOpenOffersClick = onOpenOffersClick,
                                onOpenSchedulerClick = onOpenSchedulerClick,
                                onOpenBlockingClick = onOpenBlockingClick,
                                onOpenThreadClick = onOpenThreadClick,
                                onOpenStarredMessageClick = onOpenStarredMessageClick,
                                onUnstarMessageClick = onUnstarMessageClick,
                                onUnstarMessagesClick = onUnstarMessagesClick,
                                onCopyStarredMessagesClick = onCopyStarredMessagesClick,
                                onForwardStarredMessagesClick = onForwardStarredMessagesClick,
                                onCopyStarredMessagesWithResult = onCopyStarredMessagesWithResult,
                                onForwardStarredMessagesWithResult = onForwardStarredMessagesWithResult,
                                promoCleanupPreview = promoCleanupPreview,
                                expiredOtpCleanupPreview = expiredOtpCleanupPreview,
                                isCleanupRunning = isCleanupRunning,
                                onConfirmScopedCleanup = onConfirmScopedCleanup,
                                onConfirmClearExpiredRecentOtps = onConfirmClearExpiredRecentOtps,
                                isVaultPinConfigured = isVaultPinConfigured,
                                onLockThreadsToVault = onLockThreadsToVault,
                                onMoveThreadsToTrash = onMoveThreadsToTrash,
                                onBlockThreads = onBlockThreads,
                                onTogglePinThreads = onTogglePinThreads,
                                onToggleStarThreads = onToggleStarThreads,
                                onToggleArchiveThreads = onToggleArchiveThreads,
                                onToggleMuteThreads = onToggleMuteThreads,
                                onSnoozeThreads = onSnoozeThreads,
                                onClearSnoozeThreads = onClearSnoozeThreads,
                                onDiscardDraftThreads = onDiscardDraftThreads,
                                onToggleReadThreads = onToggleReadThreads,
                                onMarkAllRead = onMarkAllRead,
                                onMoveThreadsToCategory = onMoveThreadsToCategory,
                                onMoveThreadsToCustomFolder = onMoveThreadsToCustomFolder,
                                retryingMmsThreadKeys = retryingMmsThreadKeys,
                                onRetryMmsClick = onRetryMmsClick,
                                onCopyRecentOtp = onCopyRecentOtp,
                                onMarkRecentOtpRead = onMarkRecentOtpRead,
                                onDeleteRecentOtp = onDeleteRecentOtp,
                                onOpenRecentOtpThread = onOpenRecentOtpThread,
                                availableSims = availableSims,
                                selectedSimSubscriptionId = selectedSimSubscriptionId,
                                onSelectSimFilter = onSelectSimFilter,
                                otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                otpExpiryMinutes = otpExpiryMinutes,
                                onOtpExpiryMinutesChange = onOtpExpiryMinutesChange,
                                onOpenGuidedOffboarding = {
                                    onOpenVaultAndRecycleBinClick?.invoke()
                                },
                                onRequestDefaultSmsRole = onRequestDefaultSmsRole,
                                isAppLockEnabled = isAppLockEnabled,
                                onLockAppNow = onLockAppNow,
                                filterResetToken = filterResetToken,
                            )
                        }
                    }

                    PrimarySectionTab.FINANCE -> financeContent()

                    PrimarySectionTab.REMINDERS ->
                        if (remindersContent != null) {
                            remindersContent()
                        } else {
                            RemindersRoute(
                                viewModel = hiltViewModel(),
                                onOpenSchedulerClick = onOpenSchedulerClick,
                                onOpenSchedulerForSchedule = onOpenSchedulerForSchedule,
                                onOpenSourceSms = { smsId ->
                                    onHighlightSms(smsId)
                                    onSelectSection(PrimarySectionTab.MESSAGES)
                                },
                                onOpenPassbookTransaction = onOpenPassbookTransaction,
                                onUnlockFinanceClick = onUnlockFinanceClick,
                                focusedReminderId = focusedReminderId,
                                onFocusedReminderConsumed = onFocusedReminderConsumed,
                            )
                        }

                    PrimarySectionTab.SEARCH -> {
                        val inboxThreadsById =
                            remember(threads) {
                                threads.associateBy { it.threadId }
                            }
                        if (visibleInboxMessagesFlow != null) {
                            val visibleMessages by visibleInboxMessagesFlow.collectAsStateWithLifecycle(
                                initialValue = emptyList(),
                            )
                            val unblockedMessages =
                                remember(visibleMessages, blockedSenderFilter) {
                                    blockedSenderFilter.filterVisibleSearchMessages(visibleMessages)
                                }
                            val filtered =
                                remember(unblockedMessages, searchQuery) {
                                    val trimmed = searchQuery.trim()
                                    if (trimmed.isEmpty()) {
                                        unblockedMessages
                                    } else {
                                        unblockedMessages.filter {
                                            it.displayTitle.contains(trimmed, ignoreCase = true) ||
                                                it.previewSummary.contains(trimmed, ignoreCase = true) ||
                                                it.address.contains(trimmed, ignoreCase = true)
                                        }
                                    }
                                }
                            FeatureOfflineSearchTab(
                                results = filtered,
                                query = searchQuery,
                                onQueryChange = { searchQuery = it },
                                onOpenConversation = { sender -> onOpenSearchConversation(sender, -1L, null) },
                                onOpenConversationThread = { sender, threadId ->
                                    onOpenSearchConversation(sender, threadId, null)
                                },
                                onOpenConversationResult = onOpenSearchConversation,
                                isSmsRoleHeld = isSmsRoleHeld,
                                inboxThreadsById = inboxThreadsById,
                                onToggleArchiveThreads = onToggleArchiveThreads,
                                onToggleReadThreads = onToggleReadThreads,
                                onMoveThreadsToTrash = onMoveThreadsToTrash,
                                onToggleStarThreads = onToggleStarThreads,
                            )
                        } else {
                            val searchViewModel: OfflineSearchViewModel = hiltViewModel()
                            var lastAppliedOfflineVmResetToken by rememberSaveable {
                                mutableIntStateOf(filterResetToken)
                            }
                            LaunchedEffect(filterResetToken, searchViewModel) {
                                if (filterResetToken != lastAppliedOfflineVmResetToken) {
                                    searchViewModel.clearQuery()
                                    searchViewModel.clearFilters()
                                    lastAppliedOfflineVmResetToken = filterResetToken
                                }
                            }
                            OfflineSearchRoute(
                                onOpenConversation = onOpenSearchConversation,
                                viewModel = searchViewModel,
                                isSmsRoleHeld = isSmsRoleHeld,
                                inboxThreadsById = inboxThreadsById,
                                onToggleArchiveThreads = onToggleArchiveThreads,
                                onToggleReadThreads = onToggleReadThreads,
                                onMoveThreadsToTrash = onMoveThreadsToTrash,
                                onToggleStarThreads = onToggleStarThreads,
                            )
                        }
                    }
                }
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
    hideVaultEntryPoints: Boolean = false,
    onOpenSampleConversationClick: () -> Unit = {},
    onOpenOffersClick: () -> Unit = {},
    onOpenSchedulerClick: () -> Unit = {},
    onOpenBlockingClick: () -> Unit = {},
    threads: List<InboxThreadSummary> = emptyList(),
    trustedSenders: List<String> = emptyList(),
    blockedSenderFilter: InboxBlockedSenderFilter = InboxBlockedSenderFilter.EMPTY,
    starredMessageIndex: StarredMessageThreadIndex = StarredMessageThreadIndex.Empty,
    starredMessages: List<InboxStarredMessageItem> = emptyList(),
    defaultInboxTab: InboxFilterTab = InboxFilterTab.ALL_MESSAGES,
    customFolders: List<String> = emptyList(),
    customFolderStyles: Map<String, CustomFolderStyle> = emptyMap(),
    previewDensity: InboxPreviewDensity = InboxPreviewDensity.DEFAULT,
    sortMode: InboxSortMode = InboxSortMode.DEFAULT,
    onSelectSortMode: (InboxSortMode) -> Unit = {},
    unansweredNudgesByThreadKey: Map<String, UnansweredNudgeResult> = emptyMap(),
    onOpenComposeClick: () -> Unit = {},
    onOpenThreadClick: (InboxThreadSummary) -> Unit = { onOpenSampleConversationClick() },
    onOpenStarredMessageClick: (InboxStarredMessageItem) -> Unit = {},
    onUnstarMessageClick: (InboxStarredMessageItem) -> Unit = {},
    onUnstarMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onCopyStarredMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onForwardStarredMessagesClick: ((List<InboxStarredMessageItem>) -> Unit)? = null,
    onCopyStarredMessagesWithResult: ((List<InboxStarredMessageItem>, () -> Unit) -> Unit)? = null,
    onForwardStarredMessagesWithResult: ((List<InboxStarredMessageItem>, () -> Unit) -> Unit)? = null,
    promoCleanupPreview: ScopedCleanupPreview? = null,
    expiredOtpCleanupPreview: ScopedCleanupPreview? = null,
    isCleanupRunning: Boolean = false,
    onConfirmScopedCleanup: ((OnDemandCleanupScope) -> Unit)? = null,
    onConfirmClearExpiredRecentOtps: ((List<RecentOtpItem>) -> Unit)? = null,
    pendingUnstarredMessageIds: Set<String>? = null,
    vaultTrashInventory: VaultTrashInventory = emptyVaultTrashInventory(),
    statusBannerMessage: String? = null,
    statusBannerIsError: Boolean = false,
    onDismissStatusBanner: () -> Unit = {},
    onUndoStatusBanner: (() -> Unit)? = null,
    statusBannerActionLabel: String? = null,
    onStatusBannerAction: (() -> Unit)? = null,
    leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    isVaultPinConfigured: () -> Boolean = { true },
    onLockThreadsToVault: (List<InboxThreadSummary>) -> Unit = {},
    onMoveThreadsToTrash: (List<InboxThreadSummary>) -> Unit = {},
    onBlockThreads: (List<InboxThreadSummary>) -> Unit = {},
    onTogglePinThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleStarThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleArchiveThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onToggleMuteThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onSnoozeThreads: (List<InboxThreadSummary>, ChatSnoozePreset) -> Unit = { _, _ -> },
    onClearSnoozeThreads: (List<InboxThreadSummary>) -> Unit = {},
    onDiscardDraftThreads: (List<InboxThreadSummary>) -> Unit = {},
    onToggleReadThreads: (List<InboxThreadSummary>, Boolean) -> Unit = { _, _ -> },
    onMarkAllRead: (List<InboxThreadSummary>) -> Unit = { targets -> onToggleReadThreads(targets, true) },
    onMoveThreadsToCategory: (List<InboxThreadSummary>, SmsCategory, RuleScope) -> Unit = { _, _, _ -> },
    onMoveThreadsToCustomFolder: (List<InboxThreadSummary>, SmsCategory, RuleScope, String?) -> Unit =
        { targets, destination, scope, _ -> onMoveThreadsToCategory(targets, destination, scope) },
    retryingMmsThreadKeys: Set<String> = emptySet(),
    onRetryMmsClick: (InboxThreadSummary) -> Unit = {},
    onOpenGuidedOffboarding: () -> Unit = { onOpenVaultAndRecycleBinClick?.invoke() },
    onRequestDefaultSmsRole: () -> Unit = onOpenSettingsClick,
    onCopyRecentOtp: ((RecentOtpItem) -> Unit)? = null,
    onMarkRecentOtpRead: ((RecentOtpItem) -> Unit)? = null,
    onDeleteRecentOtp: ((RecentOtpItem) -> Unit)? = null,
    onOpenRecentOtpThread: ((RecentOtpItem) -> Unit)? = null,
    availableSims: List<ActiveSimSlot> = emptyList(),
    selectedSimSubscriptionId: Int? = null,
    onSelectSimFilter: ((Int?) -> Unit)? = null,
    otpClipboardAutoClearSeconds: Int = 0,
    otpExpiryMinutes: Int = DEFAULT_OTP_EXPIRY_MINUTES,
    onOtpExpiryMinutesChange: ((Int) -> Unit)? = null,
    onStarredTabActiveChange: (Boolean) -> Unit = {},
    nowEpochMsProvider: () -> Long = { System.currentTimeMillis() },
    isAppLockEnabled: Boolean = false,
    onLockAppNow: (() -> Unit)? = null,
    filterResetToken: Int = 0,
    modifier: Modifier = Modifier,
) {
    val inboxContext = LocalContext.current
    var inboxNowEpochMillis by remember { mutableLongStateOf(nowEpochMsProvider()) }
    val currentNowEpochMsProvider by rememberUpdatedState(nowEpochMsProvider)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        inboxNowEpochMillis = currentNowEpochMsProvider()
    }
    val nextSnoozeExpiryMillis =
        remember(threads, inboxNowEpochMillis) {
            threads
                .mapNotNull { it.snoozedUntilEpochMillis }
                .filter { it > inboxNowEpochMillis }
                .minOrNull()
        }
    LaunchedEffect(nextSnoozeExpiryMillis) {
        val nextExpiry = nextSnoozeExpiryMillis ?: return@LaunchedEffect
        val currentNow = maxOf(inboxNowEpochMillis, currentNowEpochMsProvider())
        inboxNowEpochMillis = currentNow
        val remainingMillis = computeRemainingSnoozeDelayMillis(nextExpiry, currentNow)
        if (remainingMillis > 0L) {
            delay(remainingMillis)
        }
        inboxNowEpochMillis = maxOf(currentNowEpochMsProvider(), nextExpiry)
    }
    onInboxHomeScreenComposedForTest?.let { observer ->
        SideEffect { observer() }
    }
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val subscriptionTints by
        produceState(initialValue = emptyMap<Int, Int>(), key1 = inboxContext, key2 = availableSims) {
            value =
                if (availableSims.size > 1) {
                    withContext(Dispatchers.IO) {
                        InboxSimColorResolver.readSubscriptionTintMap(inboxContext)
                    }
                } else {
                    emptyMap()
                }
        }
    val simTintPalette =
        remember(availableSims, subscriptionTints) {
            AppSimTintPalette(
                availableSims = availableSims,
                subscriptionTints = subscriptionTints,
            )
        }
    val latestThreads by rememberUpdatedState(threads)
    var localSelectedSimId by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(availableSims) {
        val currentSim = localSelectedSimId
        if (currentSim != null && availableSims.none { it.subscriptionId == currentSim }) {
            localSelectedSimId = null
        }
    }
    val activeSimFilterId = if (onSelectSimFilter != null) selectedSimSubscriptionId else localSelectedSimId
    val handleSelectSimFilter: (Int?) -> Unit =
        remember(onSelectSimFilter) {
            { simId ->
                if (onSelectSimFilter != null) {
                    onSelectSimFilter(simId)
                } else {
                    localSelectedSimId = simId
                }
            }
        }
    var selectedTab by rememberSaveable { mutableStateOf(defaultInboxTab) }
    var lastAppliedDefaultTab by rememberSaveable { mutableStateOf(defaultInboxTab) }
    var selectedCustomFolder by rememberSaveable { mutableStateOf<String?>(null) }
    var unreadOnly by rememberSaveable { mutableStateOf(false) }
    var draftsOnly by rememberSaveable { mutableStateOf(false) }
    var failedOnly by rememberSaveable { mutableStateOf(false) }
    var lastAppliedFilterResetToken by rememberSaveable { mutableIntStateOf(filterResetToken) }
    LaunchedEffect(filterResetToken) {
        if (filterResetToken != lastAppliedFilterResetToken) {
            unreadOnly = false
            draftsOnly = false
            failedOnly = false
            localSelectedSimId = null
            lastAppliedFilterResetToken = filterResetToken
        }
    }
    val selectedThreadKeysState =
        rememberSaveable(stateSaver = InboxHomeStringSetSaver) {
            mutableStateOf(emptySet())
        }
    val isSelectionModeState =
        remember {
            derivedStateOf { selectedThreadKeysState.value.isNotEmpty() }
        }
    var showSelectionMoreMenu by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(isSelectionModeState.value) {
        if (!isSelectionModeState.value && showSelectionMoreMenu) {
            showSelectionMoreMenu = false
        }
    }
    val selectedStarredMessageIdsState = remember { mutableStateOf(setOf<String>()) }
    val isStarredSelectionModeState =
        remember {
            derivedStateOf { selectedStarredMessageIdsState.value.isNotEmpty() }
        }
    val isAnySelectionModeState =
        remember {
            derivedStateOf { isSelectionModeState.value || isStarredSelectionModeState.value }
        }
    var moveToSheetThreadKeys by
        rememberSaveable(stateSaver = InboxHomeStringListSaver) {
            mutableStateOf(emptyList())
        }
    var snoozeSheetThreadKeys by
        rememberSaveable(stateSaver = InboxHomeStringListSaver) {
            mutableStateOf(emptyList())
        }
    var pendingVaultLockConfirmThreadKeys by
        rememberSaveable(stateSaver = InboxHomeStringListSaver) {
            mutableStateOf(emptyList())
        }
    var clearSelectionOnVaultLockConfirm by rememberSaveable { mutableStateOf(false) }
    var pendingDiscardDraftConfirmThreadKeys by
        rememberSaveable(stateSaver = InboxHomeStringListSaver) {
            mutableStateOf(emptyList())
        }
    var clearSelectionOnDiscardDraftConfirm by rememberSaveable { mutableStateOf(false) }
    var pendingBlockConfirmThreadKeys by
        rememberSaveable(stateSaver = InboxHomeStringListSaver) {
            mutableStateOf(emptyList())
        }
    var pendingScopedCleanupScope by rememberSaveable { mutableStateOf<OnDemandCleanupScope?>(null) }
    var pendingClearExpiredOtpItems by remember { mutableStateOf<List<RecentOtpItem>>(emptyList()) }
    var localOtpCopiedBanner by remember { mutableStateOf<String?>(null) }
    var localStatusBannerIsError by remember { mutableStateOf(false) }
    var localPendingUnstarredMessageIds by remember { mutableStateOf(emptySet<String>()) }
    val effectivePendingUnstarredMessageIds = pendingUnstarredMessageIds ?: localPendingUnstarredMessageIds

    LaunchedEffect(starredMessages, pendingUnstarredMessageIds) {
        if (pendingUnstarredMessageIds == null && localPendingUnstarredMessageIds.isNotEmpty()) {
            val activeIds = starredMessages.mapTo(HashSet()) { it.messageId }
            val stillPending = localPendingUnstarredMessageIds.filterTo(HashSet()) { it in activeIds }
            if (stillPending.size != localPendingUnstarredMessageIds.size) {
                localPendingUnstarredMessageIds = stillPending
            }
        }
    }

    LaunchedEffect(defaultInboxTab) {
        if (defaultInboxTab != lastAppliedDefaultTab) {
            selectedTab = defaultInboxTab
            selectedCustomFolder = null
            lastAppliedDefaultTab = defaultInboxTab
        }
    }

    val unblockedThreads =
        remember(threads, blockedSenderFilter) {
            blockedSenderFilter.filterVisibleThreads(threads)
        }
    val unblockedThreadsByKey =
        remember(unblockedThreads) {
            unblockedThreads.associateBy { it.threadKey }
        }
    var hasObservedNonEmptyThreads by remember { mutableStateOf(unblockedThreads.isNotEmpty()) }
    LaunchedEffect(unblockedThreadsByKey) {
        if (unblockedThreadsByKey.isNotEmpty()) {
            hasObservedNonEmptyThreads = true
        }
        if (unblockedThreadsByKey.isNotEmpty() || hasObservedNonEmptyThreads) {
            val currentSelected = selectedThreadKeysState.value
            if (currentSelected.isNotEmpty()) {
                val retainedSelected = currentSelected.filterTo(LinkedHashSet()) { it in unblockedThreadsByKey }
                if (retainedSelected.size != currentSelected.size) {
                    selectedThreadKeysState.value = retainedSelected
                }
            }
            if (moveToSheetThreadKeys.isNotEmpty()) {
                val retained = moveToSheetThreadKeys.filter { it in unblockedThreadsByKey }
                if (retained.size != moveToSheetThreadKeys.size) {
                    moveToSheetThreadKeys = retained
                }
            }
            if (snoozeSheetThreadKeys.isNotEmpty()) {
                val retained = snoozeSheetThreadKeys.filter { it in unblockedThreadsByKey }
                if (retained.size != snoozeSheetThreadKeys.size) {
                    snoozeSheetThreadKeys = retained
                }
            }
            if (pendingVaultLockConfirmThreadKeys.isNotEmpty()) {
                val retained = pendingVaultLockConfirmThreadKeys.filter { it in unblockedThreadsByKey }
                if (retained.size != pendingVaultLockConfirmThreadKeys.size) {
                    pendingVaultLockConfirmThreadKeys = retained
                    if (retained.isEmpty()) {
                        clearSelectionOnVaultLockConfirm = false
                    }
                }
            }
            if (pendingDiscardDraftConfirmThreadKeys.isNotEmpty()) {
                val retained = pendingDiscardDraftConfirmThreadKeys.filter { it in unblockedThreadsByKey }
                if (retained.size != pendingDiscardDraftConfirmThreadKeys.size) {
                    pendingDiscardDraftConfirmThreadKeys = retained
                    if (retained.isEmpty()) {
                        clearSelectionOnDiscardDraftConfirm = false
                    }
                }
            }
            if (pendingBlockConfirmThreadKeys.isNotEmpty()) {
                val retained = pendingBlockConfirmThreadKeys.filter { it in unblockedThreadsByKey }
                if (retained.size != pendingBlockConfirmThreadKeys.size) {
                    pendingBlockConfirmThreadKeys = retained
                }
            }
        }
    }
    val moveToSheetThreads =
        remember(moveToSheetThreadKeys, unblockedThreadsByKey) {
            moveToSheetThreadKeys.mapNotNull(unblockedThreadsByKey::get)
        }
    val snoozeSheetThreads =
        remember(snoozeSheetThreadKeys, unblockedThreadsByKey) {
            snoozeSheetThreadKeys.mapNotNull(unblockedThreadsByKey::get)
        }
    val pendingVaultLockConfirmThreads =
        remember(pendingVaultLockConfirmThreadKeys, unblockedThreadsByKey) {
            pendingVaultLockConfirmThreadKeys.mapNotNull(unblockedThreadsByKey::get)
        }
    val pendingDiscardDraftConfirmThreads =
        remember(pendingDiscardDraftConfirmThreadKeys, unblockedThreadsByKey) {
            pendingDiscardDraftConfirmThreadKeys.mapNotNull(unblockedThreadsByKey::get)
        }
    val pendingBlockConfirmThreads =
        remember(pendingBlockConfirmThreadKeys, unblockedThreadsByKey) {
            pendingBlockConfirmThreadKeys.mapNotNull(unblockedThreadsByKey::get)
        }
    val effectiveCustomFolders =
        remember(customFolders, unblockedThreads) {
            collectEffectiveCustomFolders(
                customFolders = customFolders,
                threads = unblockedThreads,
            )
        }

    LaunchedEffect(effectiveCustomFolders) {
        val currentFolder = selectedCustomFolder
        if (currentFolder != null && effectiveCustomFolders.none { it.equals(currentFolder, ignoreCase = true) }) {
            selectedCustomFolder = null
        }
    }

    val effectiveStatusBanner = statusBannerMessage ?: localOtpCopiedBanner

    val simFilteredThreads =
        remember(unblockedThreads, activeSimFilterId, availableSims) {
            filterThreadsBySim(
                threads = unblockedThreads,
                selectedSimSubscriptionId = activeSimFilterId,
                availableSims = availableSims,
            )
        }
    val tabUnreadCounts =
        remember(simFilteredThreads, starredMessageIndex) {
            computeInboxTabUnreadCounts(
                threads = simFilteredThreads,
                starredMessageIndex = starredMessageIndex,
            )
        }
    val tabMatchingUnreadCount =
        selectedCustomFolder?.let(tabUnreadCounts::countForCustomFolder)
            ?: tabUnreadCounts.countForTab(selectedTab)
    var activeSortMode by remember(sortMode) { mutableStateOf(sortMode) }
    val visibleThreadsAndDraftCount =
        remember(
            simFilteredThreads,
            selectedTab,
            selectedCustomFolder,
            unreadOnly,
            draftsOnly,
            failedOnly,
            starredMessageIndex,
            activeSortMode,
        ) {
            computeVisibleThreadsAndDraftCount(
                threads = simFilteredThreads,
                selectedTab = selectedTab,
                selectedCustomFolder = selectedCustomFolder,
                unreadOnly = unreadOnly,
                draftsOnly = draftsOnly,
                starredMessageIndex = starredMessageIndex,
                sortMode = activeSortMode,
                failedOnly = failedOnly,
            )
        }
    val visibleThreads = visibleThreadsAndDraftCount.visibleThreads
    val tabMatchingDraftCount = visibleThreadsAndDraftCount.tabMatchingDraftCount
    val tabMatchingFailedCount = visibleThreadsAndDraftCount.tabMatchingFailedCount
    val isStarredTabActive = selectedCustomFolder == null && selectedTab == InboxFilterTab.STARRED
    val latestOnStarredTabActiveChange by rememberUpdatedState(onStarredTabActiveChange)
    LaunchedEffect(isStarredTabActive) {
        latestOnStarredTabActiveChange(isStarredTabActive)
    }
    var starredNowEpochMs by remember(nowEpochMsProvider) { mutableLongStateOf(nowEpochMsProvider()) }
    LaunchedEffect(isStarredTabActive, nowEpochMsProvider) {
        if (!isStarredTabActive) return@LaunchedEffect
        starredNowEpochMs = nowEpochMsProvider()
        while (true) {
            delay(STARRED_TIMESTAMP_REFRESH_INTERVAL_MS)
            starredNowEpochMs = nowEpochMsProvider()
        }
    }
    val unblockedStarredMessages =
        remember(starredMessages, blockedSenderFilter) {
            blockedSenderFilter.filterVisibleStarredMessages(starredMessages)
        }
    val hasStarredMessages = unblockedStarredMessages.isNotEmpty()
    val starredThreadLookup =
        remember(isStarredTabActive, hasStarredMessages, unblockedThreads) {
            if (!isStarredTabActive || !hasStarredMessages) {
                StarredThreadLookup.EMPTY
            } else {
                buildStarredThreadLookup(unblockedThreads)
            }
        }
    val visibleStarredMessages =
        remember(
            isStarredTabActive,
            unblockedStarredMessages,
            starredThreadLookup,
            activeSimFilterId,
            availableSims,
            unreadOnly,
            draftsOnly,
            effectivePendingUnstarredMessageIds,
            blockedSenderFilter,
        ) {
            if (!isStarredTabActive) {
                emptyList()
            } else {
                filterVisibleStarredMessages(
                    starredMessages = unblockedStarredMessages,
                    threadLookup = starredThreadLookup,
                    criteria =
                        StarredMessageFilterCriteria(
                            selectedSimSubscriptionId = activeSimFilterId,
                            availableSims = availableSims,
                            unreadOnly = unreadOnly,
                            draftsOnly = draftsOnly,
                            pendingUnstarredMessageIds = effectivePendingUnstarredMessageIds,
                            blockedSenderFilter = blockedSenderFilter,
                        ),
                )
            }
        }
    val fallbackStarredThreads =
        remember(isStarredTabActive, visibleThreads, unblockedStarredMessages, visibleStarredMessages) {
            if (!isStarredTabActive) {
                emptyList()
            } else {
                selectFallbackStarredThreads(
                    visibleThreads = visibleThreads,
                    allStarredMessages = unblockedStarredMessages,
                    visibleStarredMessages = visibleStarredMessages,
                )
            }
        }
    val displayedThreads = if (isStarredTabActive) fallbackStarredThreads else visibleThreads
    val isEmptyList =
        if (isStarredTabActive) {
            visibleStarredMessages.isEmpty() && fallbackStarredThreads.isEmpty()
        } else {
            visibleThreads.isEmpty()
        }
    val clearSelection: () -> Unit =
        remember(selectedThreadKeysState, selectedStarredMessageIdsState) {
            {
                selectedThreadKeysState.value = emptySet()
                selectedStarredMessageIdsState.value = emptySet()
            }
        }
    LaunchedEffect(isStarredTabActive, unreadOnly, draftsOnly, failedOnly, activeSimFilterId, selectedCustomFolder) {
        if (selectedStarredMessageIdsState.value.isNotEmpty()) {
            selectedStarredMessageIdsState.value = emptySet()
        }
    }
    LaunchedEffect(visibleStarredMessages) {
        val currentSelected = selectedStarredMessageIdsState.value
        if (currentSelected.isNotEmpty()) {
            val visibleIds = visibleStarredMessages.mapTo(HashSet()) { it.messageId }
            val retained = currentSelected.filterTo(LinkedHashSet()) { it in visibleIds }
            if (retained.size != currentSelected.size) {
                selectedStarredMessageIdsState.value = retained
            }
        }
    }
    val requestLockThreadsToVault: (List<InboxThreadSummary>, Boolean) -> Unit =
        remember(isVaultPinConfigured, onLockThreadsToVault, selectedThreadKeysState) {
            { targets, clearSelectionOnConfirm ->
                if (targets.isNotEmpty()) {
                    if (isVaultPinConfigured()) {
                        pendingVaultLockConfirmThreadKeys = targets.map { it.threadKey }
                        clearSelectionOnVaultLockConfirm = clearSelectionOnConfirm
                    } else {
                        if (clearSelectionOnConfirm) {
                            selectedThreadKeysState.value = emptySet()
                        }
                        onLockThreadsToVault(targets)
                    }
                }
            }
        }
    val displayedThreadKeys =
        remember(displayedThreads) {
            displayedThreads.mapTo(LinkedHashSet()) { it.threadKey }
        }
    InboxSelectionBackHandler(
        isSelectionModeState = isAnySelectionModeState,
        onClearSelection = clearSelection,
    )

    val triggerThreadAction: (InboxThreadSummary, InboxSwipeAction) -> Unit =
        remember(
            isSmsRoleHeld,
            onTogglePinThreads,
            onToggleReadThreads,
            onToggleArchiveThreads,
            onToggleStarThreads,
            onToggleMuteThreads,
            onMoveThreadsToTrash,
            inboxNowEpochMillis,
        ) {
            { thread, action ->
                when (action) {
                    InboxSwipeAction.OFF -> Unit
                    InboxSwipeAction.PIN -> onTogglePinThreads(listOf(thread), !thread.isPinned)
                    InboxSwipeAction.MARK_READ_UNREAD -> {
                        if (isSmsRoleHeld) {
                            onToggleReadThreads(listOf(thread), thread.isUnread)
                        }
                    }
                    InboxSwipeAction.ARCHIVE -> onToggleArchiveThreads(listOf(thread), !thread.isArchived)
                    InboxSwipeAction.MOVE_TO -> moveToSheetThreadKeys = listOf(thread.threadKey)
                    InboxSwipeAction.STAR -> onToggleStarThreads(listOf(thread), !thread.isStarred)
                    InboxSwipeAction.MUTE -> onToggleMuteThreads(listOf(thread), !thread.isEffectivelyMutedAt(inboxNowEpochMillis))
                    InboxSwipeAction.SNOOZE -> snoozeSheetThreadKeys = listOf(thread.threadKey)
                    InboxSwipeAction.MOVE_TO_TRASH -> {
                        if (isSmsRoleHeld) {
                            onMoveThreadsToTrash(listOf(thread))
                        }
                    }
                }
            }
        }

    val threadsListState = rememberLazyListState()
    var hasCapturedInitialTopIndex by remember(threadsListState) { mutableStateOf(false) }
    var topAnchorIndex by remember(threadsListState) { mutableIntStateOf(0) }
    LaunchedEffect(threadsListState) {
        snapshotFlow {
            Triple(
                threadsListState.firstVisibleItemIndex,
                threadsListState.firstVisibleItemScrollOffset,
                threadsListState.layoutInfo.totalItemsCount,
            )
        }.collect { (index, offset, totalCount) ->
            if (totalCount > 0) {
                val hasVisibleItemAtIndex =
                    threadsListState.layoutInfo.visibleItemsInfo.any { it.index == index && it.size > 0 }
                if (!hasCapturedInitialTopIndex) {
                    topAnchorIndex = if (offset == 0) index else 0
                    hasCapturedInitialTopIndex = true
                } else if (index < topAnchorIndex && offset == 0 && hasVisibleItemAtIndex) {
                    topAnchorIndex = index
                }
            }
        }
    }
    val isFabExpanded by remember(threadsListState) {
        derivedStateOf {
            threadsListState.firstVisibleItemIndex <= topAnchorIndex &&
                threadsListState.firstVisibleItemScrollOffset == 0
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            if (isStarredSelectionModeState.value) {
                val isUncontrolledPendingUnstar = pendingUnstarredMessageIds == null
                val clipboardLabel = stringResource(R.string.inbox_feedback_message_clipboard_label)
                val copyFailedMessage = stringResource(R.string.inbox_feedback_copy_failed)
                val unavailableMessage = stringResource(R.string.inbox_feedback_starred_batch_unavailable)
                val loadFailedMessage = stringResource(R.string.inbox_feedback_starred_batch_load_failed)
                val resources = LocalResources.current
                InboxStarredSelectionTopBar(
                    visibleStarredMessages = visibleStarredMessages,
                    selectedStarredMessageIdsState = selectedStarredMessageIdsState,
                    onCloseSelection = clearSelection,
                    onCopyStarredMessages = { targets ->
                        when {
                            onCopyStarredMessagesWithResult != null -> {
                                onCopyStarredMessagesWithResult(targets) {
                                    selectedStarredMessageIdsState.value = emptySet()
                                }
                            }
                            onCopyStarredMessagesClick != null -> {
                                selectedStarredMessageIdsState.value = emptySet()
                                onCopyStarredMessagesClick(targets)
                            }
                            else -> {
                                when (val payload = buildStarredMessagesBatchPayload(targets)) {
                                    StarredMessagesBatchLoadResult.Unavailable -> {
                                        localStatusBannerIsError = true
                                        localOtpCopiedBanner = unavailableMessage
                                    }
                                    StarredMessagesBatchLoadResult.ReadError -> {
                                        localStatusBannerIsError = true
                                        localOtpCopiedBanner = loadFailedMessage
                                    }
                                    is StarredMessagesBatchLoadResult.Ready -> {
                                        val copied =
                                            copyConversationMessageToClipboard(
                                                context = inboxContext,
                                                label = clipboardLabel,
                                                messageBody = payload.text,
                                                isOtp = payload.containsOtp,
                                                otpClipboardAutoClearSeconds = otpClipboardAutoClearSeconds,
                                            )
                                        if (copied) {
                                            selectedStarredMessageIdsState.value = emptySet()
                                            localStatusBannerIsError = false
                                            localOtpCopiedBanner =
                                                resources.getQuantityString(
                                                    R.plurals.inbox_feedback_messages_copied,
                                                    payload.copiedCount,
                                                    payload.copiedCount,
                                                )
                                        } else {
                                            localStatusBannerIsError = true
                                            localOtpCopiedBanner = copyFailedMessage
                                        }
                                    }
                                }
                            }
                        }
                    },
                    onForwardStarredMessages = { targets ->
                        when {
                            onForwardStarredMessagesWithResult != null -> {
                                onForwardStarredMessagesWithResult(targets) {
                                    selectedStarredMessageIdsState.value = emptySet()
                                }
                            }
                            onForwardStarredMessagesClick != null -> {
                                when (buildStarredMessagesBatchPayload(targets)) {
                                    is StarredMessagesBatchLoadResult.Ready -> {
                                        selectedStarredMessageIdsState.value = emptySet()
                                        onForwardStarredMessagesClick(targets)
                                    }
                                    StarredMessagesBatchLoadResult.Unavailable -> {
                                        localStatusBannerIsError = true
                                        localOtpCopiedBanner = unavailableMessage
                                    }
                                    StarredMessagesBatchLoadResult.ReadError -> {
                                        localStatusBannerIsError = true
                                        localOtpCopiedBanner = loadFailedMessage
                                    }
                                }
                            }
                            else -> {
                                localStatusBannerIsError = true
                                localOtpCopiedBanner = unavailableMessage
                            }
                        }
                    },
                    onUnstarStarredMessages = { targets ->
                        if (isUncontrolledPendingUnstar) {
                            localPendingUnstarredMessageIds =
                                localPendingUnstarredMessageIds + targets.map { it.messageId }
                        }
                        if (onUnstarMessagesClick != null) {
                            onUnstarMessagesClick(targets)
                        } else {
                            targets.forEach(onUnstarMessageClick)
                        }
                    },
                )
            } else if (isSelectionModeState.value) {
                val selectedKeys = selectedThreadKeysState.value
                val selectedThreads =
                    remember(unblockedThreadsByKey, selectedKeys) {
                        selectedKeys.mapNotNull { unblockedThreadsByKey[it] }
                    }
                val draftSelectedThreads =
                    remember(selectedThreads) {
                        selectedThreads.filter { it.hasDraft }
                    }
                val selectionContentColor = LocalPrivateSmsExtendedColors.current.prominentContainer.content
                val allPinned = selectedThreads.isNotEmpty() && selectedThreads.all { it.isPinned }
                val allStarred = selectedThreads.isNotEmpty() && selectedThreads.all { it.isStarred }
                val allMuted = selectedThreads.isNotEmpty() && selectedThreads.all { it.isEffectivelyMutedAt(inboxNowEpochMillis) }
                val allArchived = selectedThreads.isNotEmpty() && selectedThreads.all { it.isArchived }
                val anyUnread = selectedThreads.any { it.isUnread }
                val blockableSelection =
                    remember(selectedThreads) {
                        InboxBulkBlockHelper.extractBlockableSenders(selectedThreads)
                    }
                val canBlockSelected = blockableSelection.uniqueSenderAddresses.isNotEmpty()
                val blockUnavailableDescription = stringResource(R.string.inbox_action_block_unavailable_cd)
                val allDisplayedSelected =
                    displayedThreadKeys.isNotEmpty() && displayedThreadKeys.all { it in selectedKeys }

                val selectionIconButtonColors =
                    IconButtonDefaults.iconButtonColors(
                        contentColor = selectionContentColor,
                        disabledContentColor = selectionContentColor.copy(alpha = 0.45f),
                    )

                PrivateSmsSelectionTopBar(
                    selectedCount = selectedKeys.size,
                    onCloseSelection = clearSelection,
                    modifier = Modifier.testTag(InboxTestTags.SELECTION_TOP_BAR),
                    closeButtonModifier = Modifier.testTag(InboxTestTags.SELECTION_CLOSE_BUTTON),
                    countTextModifier = Modifier.testTag(InboxTestTags.SELECTION_COUNT_TEXT),
                    onSelectAll =
                        if (displayedThreadKeys.isNotEmpty()) {
                            {
                                selectedThreadKeysState.value =
                                    if (allDisplayedSelected) {
                                        emptySet()
                                    } else {
                                        displayedThreadKeys
                                    }
                            }
                        } else {
                            null
                        },
                    allSelected = allDisplayedSelected,
                    selectAllButtonModifier = Modifier.testTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON),
                    actionCount = if (hideVaultEntryPoints) 4 else 5,
                ) {
                    IconButton(
                        onClick = {
                            val targets = selectedThreads
                            selectedThreadKeysState.value = emptySet()
                            onToggleArchiveThreads(targets, !allArchived)
                        },
                        colors = selectionIconButtonColors,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(InboxTestTags.SELECTION_ARCHIVE_BUTTON),
                    ) {
                        Icon(
                            imageVector = if (allArchived) Icons.Outlined.Unarchive else Icons.Outlined.Archive,
                            contentDescription =
                                stringResource(
                                    if (allArchived) {
                                        R.string.inbox_action_unarchive
                                    } else {
                                        R.string.inbox_action_archive
                                    },
                                ),
                        )
                    }

                    IconButton(
                        enabled = isSmsRoleHeld,
                        onClick = {
                            val targets = selectedThreads
                            selectedThreadKeysState.value = emptySet()
                            onToggleReadThreads(targets, anyUnread)
                        },
                        colors = selectionIconButtonColors,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(InboxTestTags.SELECTION_MARK_READ_BUTTON),
                    ) {
                        Icon(
                            imageVector = if (anyUnread) Icons.Outlined.MarkEmailRead else Icons.Outlined.MarkEmailUnread,
                            contentDescription =
                                stringResource(
                                    if (anyUnread) {
                                        R.string.inbox_action_mark_read
                                    } else {
                                        R.string.inbox_action_mark_unread
                                    },
                                ),
                        )
                    }

                    IconButton(
                        onClick = {
                            val targets = selectedThreads
                            selectedThreadKeysState.value = emptySet()
                            onMoveThreadsToTrash(targets)
                        },
                        colors = selectionIconButtonColors,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(InboxTestTags.SELECTION_MOVE_TO_TRASH_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Delete,
                            contentDescription = stringResource(R.string.inbox_action_move_to_trash),
                        )
                    }

                    if (!hideVaultEntryPoints) {
                        IconButton(
                            onClick = { requestLockThreadsToVault(selectedThreads, true) },
                            colors = selectionIconButtonColors,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_LOCK_TO_VAULT_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.Lock,
                                contentDescription = stringResource(R.string.inbox_action_lock_to_vault),
                            )
                        }
                    }

                    Box {
                        IconButton(
                            onClick = { showSelectionMoreMenu = true },
                            colors = selectionIconButtonColors,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(InboxTestTags.SELECTION_MORE_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Filled.MoreVert,
                                contentDescription = stringResource(R.string.inbox_selection_more_actions_cd),
                            )
                        }

                        DropdownMenu(
                            expanded = showSelectionMoreMenu,
                            onDismissRequest = { showSelectionMoreMenu = false },
                            modifier = Modifier.testTag(InboxTestTags.SELECTION_MORE_MENU),
                        ) {
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text =
                                            stringResource(
                                                if (allPinned) R.string.inbox_action_unpin else R.string.inbox_action_pin,
                                            ),
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Filled.PushPin,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showSelectionMoreMenu = false
                                    val targets = selectedThreads
                                    selectedThreadKeysState.value = emptySet()
                                    onTogglePinThreads(targets, !allPinned)
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.SELECTION_PIN_BUTTON),
                            )

                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text =
                                            stringResource(
                                                if (allStarred) R.string.inbox_action_unstar else R.string.inbox_action_star,
                                            ),
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = if (allStarred) Icons.Outlined.StarOutline else Icons.Filled.Star,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showSelectionMoreMenu = false
                                    val targets = selectedThreads
                                    selectedThreadKeysState.value = emptySet()
                                    onToggleStarThreads(targets, !allStarred)
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.SELECTION_STAR_BUTTON),
                            )

                            DropdownMenuItem(
                                text = {
                                    Text(text = stringResource(R.string.inbox_action_move_to))
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showSelectionMoreMenu = false
                                    val targetKeys = selectedThreads.map { it.threadKey }
                                    selectedThreadKeysState.value = emptySet()
                                    moveToSheetThreadKeys = targetKeys
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.SELECTION_MOVE_TO_BUTTON),
                            )

                            DropdownMenuItem(
                                text = {
                                    Text(
                                        text =
                                            stringResource(
                                                if (allMuted) R.string.inbox_action_unmute else R.string.inbox_action_mute,
                                            ),
                                    )
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector =
                                            if (allMuted) {
                                                Icons.Outlined.NotificationsActive
                                            } else {
                                                Icons.Outlined.NotificationsOff
                                            },
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showSelectionMoreMenu = false
                                    val targets = selectedThreads
                                    selectedThreadKeysState.value = emptySet()
                                    onToggleMuteThreads(targets, !allMuted)
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.SELECTION_MUTE_BUTTON),
                            )

                            DropdownMenuItem(
                                text = {
                                    Text(text = stringResource(R.string.inbox_action_snooze))
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Snooze,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showSelectionMoreMenu = false
                                    val targetKeys = selectedThreads.map { it.threadKey }
                                    selectedThreadKeysState.value = emptySet()
                                    snoozeSheetThreadKeys = targetKeys
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.SELECTION_SNOOZE_BUTTON),
                            )

                            if (draftSelectedThreads.isNotEmpty()) {
                                DropdownMenuItem(
                                    text = {
                                        Text(text = stringResource(R.string.inbox_action_discard_draft))
                                    },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Outlined.DeleteSweep,
                                            contentDescription = null,
                                        )
                                    },
                                    onClick = {
                                        showSelectionMoreMenu = false
                                        pendingDiscardDraftConfirmThreadKeys = draftSelectedThreads.map { it.threadKey }
                                        clearSelectionOnDiscardDraftConfirm = true
                                    },
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(InboxTestTags.SELECTION_DISCARD_DRAFT_BUTTON),
                                )
                            }

                            DropdownMenuItem(
                                enabled = canBlockSelected,
                                text = {
                                    Text(text = stringResource(R.string.inbox_action_block))
                                },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Outlined.Block,
                                        contentDescription = null,
                                    )
                                },
                                onClick = {
                                    showSelectionMoreMenu = false
                                    pendingBlockConfirmThreadKeys = selectedThreads.map { it.threadKey }
                                },
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .semantics {
                                            if (!canBlockSelected) {
                                                stateDescription = blockUnavailableDescription
                                            }
                                        }.testTag(InboxTestTags.SELECTION_BLOCK_BUTTON),
                            )
                        }
                    }
                }
            } else {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val stealthTitleModifier =
                        if (hideVaultEntryPoints && onOpenVaultAndRecycleBinClick != null) {
                            Modifier
                                .onPreviewKeyEvent { keyEvent ->
                                    if (!isStealthVaultTriggerKey(keyEvent)) {
                                        false
                                    } else {
                                        if (keyEvent.type == KeyEventType.KeyUp) {
                                            onOpenVaultAndRecycleBinClick()
                                        }
                                        keyEvent.type == KeyEventType.KeyDown || keyEvent.type == KeyEventType.KeyUp
                                    }
                                }.combinedClickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = {},
                                    onLongClick = onOpenVaultAndRecycleBinClick,
                                )
                        } else {
                            Modifier
                        }
                    Text(
                        text = appName,
                        modifier =
                            Modifier
                                .weight(1f)
                                .padding(end = 8.dp)
                                .then(stealthTitleModifier)
                                .testTag(InboxTestTags.TOP_BAR_TITLE)
                                .semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (tabMatchingUnreadCount > 0) {
                            IconButton(
                                enabled = isSmsRoleHeld,
                                onClick = {
                                    val unreadTargets =
                                        filterTabMatchingUnreadThreads(
                                            threads = simFilteredThreads,
                                            selectedTab = selectedTab,
                                            selectedCustomFolder = selectedCustomFolder,
                                            starredMessageIndex = starredMessageIndex,
                                        )
                                    if (unreadTargets.isNotEmpty()) {
                                        onMarkAllRead(unreadTargets)
                                    }
                                },
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag(InboxTestTags.MARK_ALL_READ_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DoneAll,
                                    contentDescription = stringResource(R.string.inbox_mark_all_read_cd),
                                    tint =
                                        if (isSmsRoleHeld) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        },
                                )
                            }
                        }
                        InboxTopBarSortButton(
                            selectedSortMode = activeSortMode,
                            onSelectSortMode = { nextMode ->
                                activeSortMode = nextMode
                                onSelectSortMode(nextMode)
                            },
                            modifier = Modifier.testTag(InboxTestTags.SORT_FILTER_CHIP),
                        )
                        if (isAppLockEnabled && onLockAppNow != null) {
                            IconButton(
                                onClick = onLockAppNow,
                                modifier =
                                    Modifier
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .testTag(InboxTestTags.LOCK_APP_NOW_BUTTON),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Lock,
                                    contentDescription = stringResource(R.string.inbox_lock_app_now_cd),
                                    tint = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                        }
                        InboxTopBarOverflowMenu(
                            onOpenSchedulerClick = onOpenSchedulerClick,
                            onOpenBlockingClick = onOpenBlockingClick,
                            onOpenSettingsClick = onOpenSettingsClick,
                            onOpenVaultAndRecycleBinClick = onOpenVaultAndRecycleBinClick,
                            hideVaultEntryPoints = hideVaultEntryPoints,
                            showOffersItem = selectedTab == InboxFilterTab.PROMOTIONS,
                            onOpenOffersClick = onOpenOffersClick,
                        )
                    }
                }
            }
        },
        floatingActionButton = {
            if (!isAnySelectionModeState.value) {
                val newMessageLabel = stringResource(R.string.inbox_new_message)
                PrivateSmsExtendedFloatingActionButton(
                    onClick = onOpenComposeClick,
                    expanded = isFabExpanded,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(InboxTestTags.NEW_MESSAGE_FAB),
                    shape = CircleShape,
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Edit,
                            contentDescription = newMessageLabel,
                        )
                    },
                    text = {
                        Text(
                            text = newMessageLabel,
                            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                    },
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    modifier = Modifier.selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    InboxFilterTab.entries.forEach { tab ->
                        val isSelected = selectedCustomFolder == null && selectedTab == tab
                        InboxCategoryChip(
                            label = tab.localizedLabel(),
                            isSelected = isSelected,
                            unreadCount = tabUnreadCounts.countForTab(tab),
                            onClick = {
                                selectedCustomFolder = null
                                selectedTab = tab
                            },
                            modifier = Modifier.testTag(InboxTestTags.filterChip(tab)),
                        )
                    }
                    effectiveCustomFolders.forEach { folderName ->
                        val isSelected = selectedCustomFolder.equals(folderName, ignoreCase = true)
                        val folderStyle =
                            CustomFolderPalette.normalizeKey(folderName)?.let { customFolderStyles[it] }
                        InboxCategoryChip(
                            label = folderName,
                            isSelected = isSelected,
                            unreadCount = tabUnreadCounts.countForCustomFolder(folderName),
                            iconKey = folderStyle?.iconKey,
                            accentColorKey = folderStyle?.accentColorKey,
                            onClick = { selectedCustomFolder = folderName },
                            modifier = Modifier.testTag(InboxTestTags.customFolderChip(folderName)),
                        )
                    }
                }
                InboxUnreadFilterChip(
                    unreadCount = tabMatchingUnreadCount,
                    isActive = unreadOnly,
                    onClick = { unreadOnly = !unreadOnly },
                    modifier = Modifier.testTag(InboxTestTags.UNREAD_FILTER_CHIP),
                )
                InboxDraftsFilterChip(
                    draftCount = tabMatchingDraftCount,
                    isActive = draftsOnly,
                    onClick = { draftsOnly = !draftsOnly },
                    modifier = Modifier.testTag(InboxTestTags.DRAFTS_FILTER_CHIP),
                )
                if (tabMatchingFailedCount > 0 || failedOnly) {
                    InboxFailedFilterChip(
                        failedCount = tabMatchingFailedCount,
                        isActive = failedOnly,
                        onClick = { failedOnly = !failedOnly },
                        modifier = Modifier.testTag(InboxTestTags.FAILED_FILTER_CHIP),
                    )
                }
            }

            if (!effectiveStatusBanner.isNullOrBlank()) {
                val isErrorBanner =
                    if (!statusBannerMessage.isNullOrBlank()) {
                        statusBannerIsError
                    } else {
                        localStatusBannerIsError
                    }
                val actionColor =
                    if (isErrorBanner) {
                        MaterialTheme.colorScheme.onErrorContainer
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                AccessibleStatusBanner(
                    message = effectiveStatusBanner,
                    severity =
                        if (isErrorBanner) {
                            AccessibleStatusBannerSeverity.Error
                        } else {
                            AccessibleStatusBannerSeverity.Info
                        },
                    modifier =
                        Modifier
                            .padding(horizontal = 16.dp, vertical = 4.dp)
                            .testTag(InboxTestTags.VAULT_STATUS_BANNER),
                    actionsContent = {
                        if (onUndoStatusBanner != null && !statusBannerMessage.isNullOrBlank()) {
                            TextButton(
                                onClick = onUndoStatusBanner,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag(InboxTestTags.STATUS_BANNER_UNDO_BUTTON),
                            ) {
                                Text(
                                    text = stringResource(R.string.action_undo),
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = actionColor,
                                )
                            }
                        } else if (
                            !statusBannerActionLabel.isNullOrBlank() &&
                            onStatusBannerAction != null &&
                            !statusBannerMessage.isNullOrBlank()
                        ) {
                            TextButton(
                                onClick = onStatusBannerAction,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("inbox_status_banner_action"),
                            ) {
                                Text(
                                    text = statusBannerActionLabel,
                                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                    color = actionColor,
                                )
                            }
                        }
                        TextButton(
                            onClick = {
                                localOtpCopiedBanner = null
                                localStatusBannerIsError = false
                                onDismissStatusBanner()
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.action_dismiss),
                                color = actionColor,
                            )
                        }
                    },
                )
            }

            LazyColumn(
                state = threadsListState,
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .testTag(InboxTestTags.THREADS_LIST),
                contentPadding = PaddingValues(bottom = 96.dp),
            ) {
                if (availableSims.size > 1) {
                    item(
                        key = "dual_sim_filter_row",
                        contentType = MainInboxContentType.SIM_FILTER_ROW,
                    ) {
                        InboxDualSimFilterRow(
                            simTintPalette = simTintPalette,
                            selectedSimSubscriptionId = activeSimFilterId,
                            isDarkTheme = isDarkTheme,
                            onSelectSim = handleSelectSimFilter,
                        )
                    }
                }
                val showHiddenRoleBanner = !hideVaultEntryPoints && vaultTrashInventory.hasHiddenItems
                val shouldShowOtpStrip =
                    selectedCustomFolder == null &&
                        (selectedTab == InboxFilterTab.ALL_MESSAGES || selectedTab == InboxFilterTab.TRANSACTIONS)
                val activeCleanupPreview =
                    when {
                        selectedCustomFolder != null -> null
                        selectedTab == InboxFilterTab.PROMOTIONS ->
                            promoCleanupPreview?.takeIf { it.eligibleCount > 0 && onConfirmScopedCleanup != null }
                        selectedTab == InboxFilterTab.TRANSACTIONS ->
                            expiredOtpCleanupPreview?.takeIf { it.eligibleCount > 0 && onConfirmScopedCleanup != null }
                        else -> null
                    }
                mainInboxFeedItems(
                    config =
                        MainInboxFeedConfig(
                            showLostDefaultSmsBanner = !isSmsRoleHeld && !showHiddenRoleBanner,
                            showHiddenRoleBanner = showHiddenRoleBanner,
                            shouldShowOtpStrip = shouldShowOtpStrip,
                            showCleanupBanner = activeCleanupPreview != null,
                            showSortingStatusCard = sortingState !is InboxSortingState.UpToDate,
                            isEmptyList = isEmptyList,
                            isStarredTabActive = isStarredTabActive,
                            visibleStarredMessages = visibleStarredMessages,
                            displayedThreads = displayedThreads,
                        ),
                    slots =
                        MainInboxFeedSlots(
                            lostDefaultSmsBanner = {
                                LostDefaultSmsBanner(
                                    appName = appName,
                                    onRestoreClick = onRequestDefaultSmsRole,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            },
                            defaultSmsRoleBanner = {
                                DefaultSmsRoleBanner(
                                    isDefaultSmsApp = isSmsRoleHeld,
                                    inventory = vaultTrashInventory,
                                    onOpenGuidedOffboarding = onOpenGuidedOffboarding,
                                    onRequestDefaultSmsRole = onRequestDefaultSmsRole,
                                    hideVaultEntryPoints = hideVaultEntryPoints,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            },
                            recentOtpsStrip = {
                                val otpCopiedMessage = stringResource(R.string.inbox_feedback_code_copied)
                                val handleCopyOtp =
                                    remember(
                                        onCopyRecentOtp,
                                        inboxContext,
                                        otpClipboardAutoClearSeconds,
                                        otpCopiedMessage,
                                        isSmsRoleHeld,
                                        onToggleReadThreads,
                                    ) {
                                        { otpItem: RecentOtpItem ->
                                            if (onCopyRecentOtp != null) {
                                                onCopyRecentOtp(otpItem)
                                            } else {
                                                SensitiveClipboardCopier.copyOtp(
                                                    context = inboxContext,
                                                    otpCode = otpItem.code,
                                                    autoClearDelaySeconds = otpClipboardAutoClearSeconds,
                                                )
                                                localStatusBannerIsError = false
                                                localOtpCopiedBanner = otpCopiedMessage
                                                if (otpItem.isUnread && isSmsRoleHeld) {
                                                    latestThreads.firstOrNull { it.threadKey == otpItem.threadKey }?.let { match ->
                                                        onToggleReadThreads(listOf(match), true)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                val handleMarkOtpRead: (RecentOtpItem) -> Unit =
                                    remember(onMarkRecentOtpRead, onToggleReadThreads) {
                                        { otpItem: RecentOtpItem ->
                                            if (onMarkRecentOtpRead != null) {
                                                onMarkRecentOtpRead(otpItem)
                                            } else {
                                                latestThreads.firstOrNull { it.threadKey == otpItem.threadKey }?.let { match ->
                                                    onToggleReadThreads(listOf(match), true)
                                                }
                                            }
                                            Unit
                                        }
                                    }
                                val handleOpenOtpThread: (RecentOtpItem) -> Unit =
                                    remember(onOpenRecentOtpThread, onOpenThreadClick) {
                                        { otpItem: RecentOtpItem ->
                                            if (onOpenRecentOtpThread != null) {
                                                onOpenRecentOtpThread(otpItem)
                                            } else {
                                                latestThreads.firstOrNull { it.threadKey == otpItem.threadKey }?.let(onOpenThreadClick)
                                            }
                                            Unit
                                        }
                                    }
                                RecentOtpsSection(
                                    threads = visibleThreads,
                                    expiryMinutes = otpExpiryMinutes,
                                    onSelectExpiryMinutes = onOtpExpiryMinutesChange,
                                    nowEpochMsProvider = nowEpochMsProvider,
                                    onCopyOtp = handleCopyOtp,
                                    onMarkOtpRead = handleMarkOtpRead,
                                    onDeleteOtp = onDeleteRecentOtp,
                                    onOpenOtpThread = handleOpenOtpThread,
                                    onClearExpiredOtps =
                                        if (onConfirmClearExpiredRecentOtps != null) {
                                            { expiredItems ->
                                                pendingClearExpiredOtpItems = expiredItems
                                            }
                                        } else {
                                            null
                                        },
                                    clearExpiredEnabled = isSmsRoleHeld && !isCleanupRunning,
                                    modifier = Modifier.padding(vertical = 4.dp),
                                )
                            },
                            cleanupBanner = {
                                val preview = activeCleanupPreview ?: return@MainInboxFeedSlots
                                InboxScopedCleanupBanner(
                                    preview = preview,
                                    isSmsRoleHeld = isSmsRoleHeld,
                                    isBusy = isCleanupRunning,
                                    onRequestCleanup = { pendingScopedCleanupScope = preview.scope },
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            },
                            sortingStatusCard = {
                                InboxSortingStatusCard(
                                    sortingState = sortingState,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
                                )
                            },
                            emptyThreadsCard = {
                                val activeSimFilterLabel =
                                    remember(activeSimFilterId, availableSims) {
                                        activeSimFilterId?.let { filterId ->
                                            availableSims.firstOrNull { it.subscriptionId == filterId }?.chipLabel
                                        }
                                    }
                                InboxEmptyThreadsCard(
                                    activeFilterLabel = selectedCustomFolder ?: selectedTab.localizedLabel(),
                                    isAllMessagesSelected = selectedCustomFolder == null && selectedTab == InboxFilterTab.ALL_MESSAGES,
                                    isStarredSelected = selectedCustomFolder == null && selectedTab == InboxFilterTab.STARRED,
                                    isArchivedSelected = selectedCustomFolder == null && selectedTab == InboxFilterTab.ARCHIVED,
                                    unreadOnly = unreadOnly,
                                    draftsOnly = draftsOnly,
                                    failedOnly = failedOnly,
                                    isSimFilterActive = activeSimFilterId != null,
                                    activeSimFilterLabel = activeSimFilterLabel,
                                    onShowAllClick = {
                                        selectedCustomFolder = null
                                        selectedTab = InboxFilterTab.ALL_MESSAGES
                                        unreadOnly = false
                                        draftsOnly = false
                                        failedOnly = false
                                        handleSelectSimFilter(null)
                                    },
                                    modifier =
                                        Modifier
                                            .padding(horizontal = 16.dp, vertical = 8.dp)
                                            .testTag(InboxTestTags.EMPTY_STATE),
                                )
                            },
                            starredMessagesHeader = {
                                InboxStarredSectionHeader(
                                    title = stringResource(R.string.inbox_starred_section_messages),
                                    modifier = Modifier.testTag(InboxTestTags.STARRED_MESSAGES_SECTION_HEADER),
                                )
                            },
                            starredMessageRow = { index, starredItem ->
                                val parentThread =
                                    remember(starredItem, starredThreadLookup) {
                                        findParentThreadForStarredMessage(
                                            item = starredItem,
                                            threadsById = starredThreadLookup.threadsById,
                                            threadsByAddress = starredThreadLookup.threadsByAddress,
                                        )
                                    }
                                val onStarredRowClick =
                                    remember(
                                        starredItem,
                                        onOpenStarredMessageClick,
                                        selectedStarredMessageIdsState,
                                        selectedThreadKeysState,
                                    ) {
                                        {
                                            val currentSelected = selectedStarredMessageIdsState.value
                                            if (currentSelected.isNotEmpty()) {
                                                selectedThreadKeysState.value = emptySet()
                                                selectedStarredMessageIdsState.value =
                                                    if (starredItem.messageId in currentSelected) {
                                                        currentSelected - starredItem.messageId
                                                    } else {
                                                        currentSelected + starredItem.messageId
                                                    }
                                            } else {
                                                onOpenStarredMessageClick(starredItem)
                                            }
                                        }
                                    }
                                val onStarredRowLongClick =
                                    remember(
                                        starredItem.messageId,
                                        selectedStarredMessageIdsState,
                                        selectedThreadKeysState,
                                    ) {
                                        {
                                            selectedThreadKeysState.value = emptySet()
                                            val currentSelected = selectedStarredMessageIdsState.value
                                            selectedStarredMessageIdsState.value =
                                                if (starredItem.messageId in currentSelected) {
                                                    currentSelected - starredItem.messageId
                                                } else {
                                                    currentSelected + starredItem.messageId
                                                }
                                        }
                                    }
                                val isUncontrolledPendingUnstar = pendingUnstarredMessageIds == null
                                val onStarredRowUnstarClick =
                                    remember(starredItem, onUnstarMessageClick, isUncontrolledPendingUnstar) {
                                        {
                                            if (isUncontrolledPendingUnstar) {
                                                if (starredItem.messageId !in localPendingUnstarredMessageIds) {
                                                    localPendingUnstarredMessageIds =
                                                        localPendingUnstarredMessageIds + starredItem.messageId
                                                }
                                            }
                                            onUnstarMessageClick(starredItem)
                                        }
                                    }
                                InboxStarredMessageSelectionSlot(
                                    item = starredItem,
                                    parentThread = parentThread,
                                    paletteIndex = index,
                                    selectedStarredMessageIdsState = selectedStarredMessageIdsState,
                                    isStarredSelectionModeState = isStarredSelectionModeState,
                                    simTintPalette = simTintPalette,
                                    previewMaxLines = previewDensity.maxLines,
                                    nowEpochMs = starredNowEpochMs,
                                    onClick = onStarredRowClick,
                                    onLongClick = onStarredRowLongClick,
                                    onUnstarClick = onStarredRowUnstarClick,
                                )
                                if (index < visibleStarredMessages.lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                    )
                                }
                            },
                            starredConversationsHeader = {
                                InboxStarredSectionHeader(
                                    title = stringResource(R.string.inbox_starred_section_conversations),
                                    modifier =
                                        Modifier
                                            .padding(top = 8.dp)
                                            .testTag(InboxTestTags.STARRED_CONVERSATIONS_SECTION_HEADER),
                                )
                            },
                            threadRow = { index, thread ->
                                val isThreadRetryingMms = thread.threadKey in retryingMmsThreadKeys
                                val hasStarredContent = threadHasStarredContent(thread, starredMessageIndex)
                                val rowMenuActions =
                                    remember(
                                        thread,
                                        onTogglePinThreads,
                                        onToggleStarThreads,
                                        onToggleReadThreads,
                                        onToggleArchiveThreads,
                                        onToggleMuteThreads,
                                        requestLockThreadsToVault,
                                        onMoveThreadsToTrash,
                                        inboxNowEpochMillis,
                                    ) {
                                        InboxThreadMenuActions(
                                            onTogglePin = { onTogglePinThreads(listOf(thread), !thread.isPinned) },
                                            onToggleStar = { onToggleStarThreads(listOf(thread), !thread.isStarred) },
                                            onToggleRead = { onToggleReadThreads(listOf(thread), thread.isUnread) },
                                            onToggleArchive = { onToggleArchiveThreads(listOf(thread), !thread.isArchived) },
                                            onToggleMute = {
                                                onToggleMuteThreads(
                                                    listOf(thread),
                                                    !thread.isEffectivelyMutedAt(inboxNowEpochMillis),
                                                )
                                            },
                                            onSnooze = { snoozeSheetThreadKeys = listOf(thread.threadKey) },
                                            onMoveTo = { moveToSheetThreadKeys = listOf(thread.threadKey) },
                                            onDiscardDraft = {
                                                pendingDiscardDraftConfirmThreadKeys = listOf(thread.threadKey)
                                                clearSelectionOnDiscardDraftConfirm = false
                                            },
                                            onLockToVault = { requestLockThreadsToVault(listOf(thread), false) },
                                            onMoveToTrash = { onMoveThreadsToTrash(listOf(thread)) },
                                        )
                                    }
                                val onRowSwipeAction =
                                    remember(thread, triggerThreadAction) {
                                        { action: InboxSwipeAction -> triggerThreadAction(thread, action) }
                                    }
                                val onRowClick =
                                    remember(
                                        thread,
                                        onOpenThreadClick,
                                        selectedThreadKeysState,
                                        selectedStarredMessageIdsState,
                                    ) {
                                        {
                                            val currentSelected = selectedThreadKeysState.value
                                            if (currentSelected.isNotEmpty()) {
                                                selectedStarredMessageIdsState.value = emptySet()
                                                selectedThreadKeysState.value =
                                                    if (thread.threadKey in currentSelected) {
                                                        currentSelected - thread.threadKey
                                                    } else {
                                                        currentSelected + thread.threadKey
                                                    }
                                            } else {
                                                selectedStarredMessageIdsState.value = emptySet()
                                                onOpenThreadClick(thread)
                                            }
                                        }
                                    }
                                val onRowLongClick =
                                    remember(
                                        thread.threadKey,
                                        selectedThreadKeysState,
                                        selectedStarredMessageIdsState,
                                    ) {
                                        {
                                            selectedStarredMessageIdsState.value = emptySet()
                                            val currentSelected = selectedThreadKeysState.value
                                            selectedThreadKeysState.value =
                                                if (thread.threadKey in currentSelected) {
                                                    currentSelected - thread.threadKey
                                                } else {
                                                    currentSelected + thread.threadKey
                                                }
                                        }
                                    }
                                val onRowRetryMmsClick =
                                    remember(thread, onRetryMmsClick) {
                                        { onRetryMmsClick(thread) }
                                    }
                                InboxThreadSelectionSlot(
                                    thread = thread,
                                    paletteIndex = index,
                                    selectedThreadKeysState = selectedThreadKeysState,
                                    isSelectionModeState = isSelectionModeState,
                                    hasStarredContent = hasStarredContent,
                                    isRetryingMms = isThreadRetryingMms,
                                    leftSwipeAction = leftSwipeAction,
                                    rightSwipeAction = rightSwipeAction,
                                    isSmsRoleHeld = isSmsRoleHeld,
                                    menuActions = rowMenuActions,
                                    simTintPalette = simTintPalette,
                                    previewMaxLines = previewDensity.maxLines,
                                    unansweredNudge = unansweredNudgesByThreadKey[thread.threadKey],
                                    onTriggerSwipeAction = triggerThreadAction,
                                    onRowSwipeAction = onRowSwipeAction,
                                    onClick = onRowClick,
                                    onLongClick = onRowLongClick,
                                    onRetryMmsClick = onRowRetryMmsClick,
                                    nowEpochMillis = inboxNowEpochMillis,
                                )
                                if (index < displayedThreads.lastIndex) {
                                    HorizontalDivider(
                                        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
                                    )
                                }
                            },
                        ),
                )
            }
        }
    }

    val effectiveCustomFolderOptions =
        remember(effectiveCustomFolders, customFolderStyles) {
            effectiveCustomFolders.map { folderName ->
                val style = CustomFolderPalette.normalizeKey(folderName)?.let { customFolderStyles[it] }
                CustomFolderPresentation(
                    displayName = folderName,
                    iconKey = style?.iconKey,
                    accentColorKey = style?.accentColorKey,
                )
            }
        }

    if (moveToSheetThreads.isNotEmpty()) {
        InboxMoveToBottomSheet(
            targetThreads = moveToSheetThreads,
            customFolders = effectiveCustomFolders,
            customFolderOptions = effectiveCustomFolderOptions,
            onDismiss = { moveToSheetThreadKeys = emptyList() },
            onConfirmMove = { destination, scope ->
                val targets = moveToSheetThreads
                moveToSheetThreadKeys = emptyList()
                onMoveThreadsToCustomFolder(targets, destination, scope, null)
            },
            onConfirmMoveToCustomFolder = { destination, scope, customFolderName ->
                val targets = moveToSheetThreads
                moveToSheetThreadKeys = emptyList()
                onMoveThreadsToCustomFolder(targets, destination, scope, customFolderName)
            },
        )
    }

    if (snoozeSheetThreads.isNotEmpty()) {
        ChatSnoozeBottomSheet(
            isCurrentlySnoozed = snoozeSheetThreads.any { it.isSnoozedAt(inboxNowEpochMillis) },
            onSelectPreset = { preset ->
                val targets = snoozeSheetThreads
                snoozeSheetThreadKeys = emptyList()
                onSnoozeThreads(targets, preset)
            },
            onClearSnooze = {
                val targets = snoozeSheetThreads
                snoozeSheetThreadKeys = emptyList()
                onClearSnoozeThreads(targets)
            },
            onDismiss = { snoozeSheetThreadKeys = emptyList() },
        )
    }

    if (pendingDiscardDraftConfirmThreads.isNotEmpty()) {
        val draftCount = pendingDiscardDraftConfirmThreads.size
        InboxConfirmationDialog(
            title = pluralStringResource(R.plurals.inbox_discard_draft_confirm_title, draftCount, draftCount),
            body = pluralStringResource(R.plurals.inbox_discard_draft_confirm_body, draftCount, draftCount),
            confirmLabel = stringResource(R.string.inbox_action_discard_draft),
            cancelLabel = stringResource(R.string.action_cancel),
            dialogTestTag = InboxTestTags.DISCARD_DRAFT_CONFIRM_DIALOG,
            cancelTestTag = InboxTestTags.DISCARD_DRAFT_CANCEL_BUTTON,
            confirmTestTag = InboxTestTags.DISCARD_DRAFT_CONFIRM_BUTTON,
            isDestructive = true,
            onConfirm = {
                val targets = pendingDiscardDraftConfirmThreads
                val shouldClearSelection = clearSelectionOnDiscardDraftConfirm
                pendingDiscardDraftConfirmThreadKeys = emptyList()
                clearSelectionOnDiscardDraftConfirm = false
                if (shouldClearSelection) {
                    selectedThreadKeysState.value = emptySet()
                }
                onDiscardDraftThreads(targets)
            },
            onDismiss = {
                pendingDiscardDraftConfirmThreadKeys = emptyList()
                clearSelectionOnDiscardDraftConfirm = false
            },
        )
    }

    if (pendingVaultLockConfirmThreads.isNotEmpty()) {
        val threadCount = pendingVaultLockConfirmThreads.size
        InboxConfirmationDialog(
            title = pluralStringResource(R.plurals.inbox_vault_lock_confirm_title, threadCount, threadCount),
            body = pluralStringResource(R.plurals.inbox_vault_lock_confirm_body, threadCount, threadCount),
            confirmLabel = stringResource(R.string.inbox_action_lock_to_vault),
            cancelLabel = stringResource(R.string.action_cancel),
            dialogTestTag = InboxTestTags.VAULT_LOCK_CONFIRM_DIALOG,
            cancelTestTag = InboxTestTags.VAULT_LOCK_CANCEL_BUTTON,
            confirmTestTag = InboxTestTags.VAULT_LOCK_CONFIRM_BUTTON,
            isDestructive = false,
            onConfirm = {
                val targets = pendingVaultLockConfirmThreads
                val shouldClearSelection = clearSelectionOnVaultLockConfirm
                pendingVaultLockConfirmThreadKeys = emptyList()
                clearSelectionOnVaultLockConfirm = false
                if (shouldClearSelection) {
                    selectedThreadKeysState.value = emptySet()
                }
                onLockThreadsToVault(targets)
            },
            onDismiss = {
                pendingVaultLockConfirmThreadKeys = emptyList()
                clearSelectionOnVaultLockConfirm = false
            },
        )
    }

    if (pendingBlockConfirmThreads.isNotEmpty()) {
        val blockSelection =
            remember(pendingBlockConfirmThreads) {
                InboxBulkBlockHelper.extractBlockableSenders(pendingBlockConfirmThreads)
            }
        val uniqueSenderCount = blockSelection.uniqueSenderAddresses.size
        if (uniqueSenderCount > 0) {
            val resources = LocalResources.current
            val effectiveTrustedSenders = trustedSenders.ifEmpty { blockedSenderFilter.trustedSenders }
            val trustedSenderCount =
                remember(blockSelection.uniqueSenderAddresses, effectiveTrustedSenders) {
                    InboxBulkBlockHelper.countTrustedSenders(
                        senderAddresses = blockSelection.uniqueSenderAddresses,
                        trustedSenders = effectiveTrustedSenders,
                    )
                }
            val confirmBody =
                remember(
                    resources,
                    uniqueSenderCount,
                    trustedSenderCount,
                    blockSelection.skippedNonBlockableCount,
                ) {
                    InboxBulkBlockHelper.formatBlockConfirmBody(
                        resources = resources,
                        uniqueSenderCount = uniqueSenderCount,
                        trustedSenderCount = trustedSenderCount,
                        skippedNonBlockableCount = blockSelection.skippedNonBlockableCount,
                    )
                }
            InboxConfirmationDialog(
                title = pluralStringResource(R.plurals.inbox_block_senders_confirm_title, uniqueSenderCount, uniqueSenderCount),
                body = confirmBody,
                confirmLabel = stringResource(R.string.inbox_action_block),
                cancelLabel = stringResource(R.string.action_cancel),
                dialogTestTag = InboxTestTags.BLOCK_SENDERS_CONFIRM_DIALOG,
                cancelTestTag = InboxTestTags.BLOCK_SENDERS_CANCEL_BUTTON,
                confirmTestTag = InboxTestTags.BLOCK_SENDERS_CONFIRM_BUTTON,
                isDestructive = false,
                onConfirm = {
                    val targets = pendingBlockConfirmThreads
                    pendingBlockConfirmThreadKeys = emptyList()
                    selectedThreadKeysState.value = emptySet()
                    onBlockThreads(targets)
                },
                onDismiss = {
                    pendingBlockConfirmThreadKeys = emptyList()
                },
            )
        } else {
            pendingBlockConfirmThreadKeys = emptyList()
        }
    }

    val confirmCleanupPreview =
        when (pendingScopedCleanupScope) {
            OnDemandCleanupScope.PROMOTIONS -> promoCleanupPreview
            OnDemandCleanupScope.EXPIRED_OTPS -> expiredOtpCleanupPreview
            null -> null
        }
    if (confirmCleanupPreview != null && confirmCleanupPreview.eligibleCount > 0 && onConfirmScopedCleanup != null) {
        val eligibleCount = confirmCleanupPreview.eligibleCount
        val sparedCount = confirmCleanupPreview.totalSparedCount
        val dialogTitle =
            when (confirmCleanupPreview.scope) {
                OnDemandCleanupScope.PROMOTIONS -> stringResource(R.string.inbox_promo_cleanup_dialog_title)
                OnDemandCleanupScope.EXPIRED_OTPS -> stringResource(R.string.inbox_expired_otp_cleanup_dialog_title)
            }
        val dialogBody =
            if (sparedCount > 0) {
                pluralStringResource(
                    R.plurals.inbox_cleanup_dialog_body_with_spared,
                    eligibleCount,
                    eligibleCount,
                    sparedCount,
                )
            } else {
                pluralStringResource(
                    R.plurals.inbox_cleanup_dialog_body_no_spared,
                    eligibleCount,
                    eligibleCount,
                )
            }
        InboxConfirmationDialog(
            title = dialogTitle,
            body = dialogBody,
            confirmLabel = stringResource(R.string.inbox_cleanup_confirm_action),
            cancelLabel = stringResource(R.string.action_cancel),
            dialogTestTag = InboxTestTags.CLEANUP_CONFIRM_DIALOG,
            cancelTestTag = InboxTestTags.CLEANUP_CANCEL_BUTTON,
            confirmTestTag = InboxTestTags.CLEANUP_CONFIRM_BUTTON,
            isDestructive = true,
            onConfirm = {
                val targetScope = confirmCleanupPreview.scope
                pendingScopedCleanupScope = null
                onConfirmScopedCleanup(targetScope)
            },
            onDismiss = { pendingScopedCleanupScope = null },
        )
    } else if (pendingScopedCleanupScope != null) {
        pendingScopedCleanupScope = null
    }

    if (pendingClearExpiredOtpItems.isNotEmpty() && onConfirmClearExpiredRecentOtps != null) {
        val expiredCount = pendingClearExpiredOtpItems.size
        InboxConfirmationDialog(
            title = stringResource(R.string.inbox_expired_otp_cleanup_dialog_title),
            body =
                pluralStringResource(
                    R.plurals.inbox_recent_otps_clear_expired_dialog_body,
                    expiredCount,
                    expiredCount,
                ),
            confirmLabel = stringResource(R.string.inbox_cleanup_confirm_action),
            cancelLabel = stringResource(R.string.action_cancel),
            dialogTestTag = InboxTestTags.CLEANUP_CONFIRM_DIALOG,
            cancelTestTag = InboxTestTags.CLEANUP_CANCEL_BUTTON,
            confirmTestTag = InboxTestTags.CLEANUP_CONFIRM_BUTTON,
            isDestructive = true,
            onConfirm = {
                val targets = pendingClearExpiredOtpItems
                pendingClearExpiredOtpItems = emptyList()
                onConfirmClearExpiredRecentOtps(targets)
            },
            onDismiss = { pendingClearExpiredOtpItems = emptyList() },
        )
    }
}

private val InboxHomeStringSetSaver: Saver<Set<String>, Any> =
    listSaver(
        save = { it.toList() },
        restore = { it.toSet() },
    )

private val InboxHomeStringListSaver: Saver<List<String>, Any> =
    listSaver(
        save = { it.toList() },
        restore = { it.toList() },
    )

@Composable
private fun InboxScopedCleanupBanner(
    preview: ScopedCleanupPreview,
    isSmsRoleHeld: Boolean,
    isBusy: Boolean,
    onRequestCleanup: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isPromo = preview.scope == OnDemandCleanupScope.PROMOTIONS
    val message =
        when {
            isPromo ->
                pluralStringResource(
                    R.plurals.inbox_promo_cleanup_banner_message,
                    preview.eligibleCount,
                    preview.eligibleCount,
                    preview.activeWindowDays,
                )
            preview.activeWindowDays <= 1 ->
                pluralStringResource(
                    R.plurals.inbox_expired_otp_cleanup_banner_message_24h,
                    preview.eligibleCount,
                    preview.eligibleCount,
                )
            else ->
                pluralStringResource(
                    R.plurals.inbox_expired_otp_cleanup_banner_message_days,
                    preview.eligibleCount,
                    preview.eligibleCount,
                    preview.activeWindowDays,
                )
        }
    val actionLabel =
        stringResource(
            if (isPromo) {
                R.string.inbox_promo_cleanup_banner_action
            } else {
                R.string.inbox_expired_otp_cleanup_banner_action
            },
        )
    val actionCd =
        pluralStringResource(
            if (isPromo) {
                R.plurals.inbox_promo_cleanup_banner_action_cd
            } else {
                R.plurals.inbox_expired_otp_cleanup_banner_action_cd
            },
            preview.eligibleCount,
            preview.eligibleCount,
        )
    val roleRequiredState = stringResource(R.string.inbox_cleanup_default_sms_required_state)
    val bannerTag =
        if (isPromo) InboxTestTags.PROMO_CLEANUP_BANNER else InboxTestTags.EXPIRED_OTP_CLEANUP_BANNER
    val buttonTag =
        if (isPromo) InboxTestTags.PROMO_CLEANUP_BUTTON else InboxTestTags.EXPIRED_OTP_CLEANUP_BUTTON

    AccessibleStatusBanner(
        message = message,
        severity = AccessibleStatusBannerSeverity.Warning,
        leadingIcon = Icons.Outlined.DeleteSweep,
        leadingIconContentDescription = null,
        actionsContent = {
            TextButton(
                onClick = onRequestCleanup,
                enabled = isSmsRoleHeld && !isBusy,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = actionCd
                            if (!isSmsRoleHeld) {
                                stateDescription = roleRequiredState
                            }
                        }.testTag(buttonTag),
            ) {
                Text(
                    text = actionLabel,
                    color =
                        if (isSmsRoleHeld && !isBusy) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                        },
                    fontWeight = FontWeight.SemiBold,
                )
            }
        },
        modifier =
            modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(bannerTag),
    )
}

internal var onInboxHomeScreenComposedForTest: (() -> Unit)? = null
internal var onInboxThreadRowComposedForTest: ((String) -> Unit)? = null

@Composable
private fun InboxSelectionBackHandler(
    isSelectionModeState: State<Boolean>,
    onClearSelection: () -> Unit,
) {
    BackHandler(enabled = isSelectionModeState.value, onBack = onClearSelection)
}

@Composable
private fun InboxStarredSelectionTopBar(
    visibleStarredMessages: List<InboxStarredMessageItem>,
    selectedStarredMessageIdsState: MutableState<Set<String>>,
    onCloseSelection: () -> Unit,
    onCopyStarredMessages: (List<InboxStarredMessageItem>) -> Unit,
    onForwardStarredMessages: (List<InboxStarredMessageItem>) -> Unit,
    onUnstarStarredMessages: (List<InboxStarredMessageItem>) -> Unit,
) {
    val selectedIds = selectedStarredMessageIdsState.value
    val visibleIds =
        remember(visibleStarredMessages) {
            visibleStarredMessages.mapTo(LinkedHashSet()) { it.messageId }
        }
    val selectedItems =
        remember(visibleStarredMessages, selectedIds) {
            visibleStarredMessages.filter { it.messageId in selectedIds }
        }
    val hasCopyableText =
        remember(selectedItems) {
            selectedItems.any { it.bodySnippet.isNotBlank() }
        }
    val allVisibleSelected =
        visibleIds.isNotEmpty() && visibleIds.all { it in selectedIds }
    val selectionContentColor = LocalPrivateSmsExtendedColors.current.prominentContainer.content
    val selectionIconButtonColors =
        IconButtonDefaults.iconButtonColors(
            contentColor = selectionContentColor,
            disabledContentColor = selectionContentColor.copy(alpha = 0.45f),
        )

    PrivateSmsSelectionTopBar(
        selectedCount = selectedIds.size,
        onCloseSelection = onCloseSelection,
        modifier = Modifier.testTag(InboxTestTags.STARRED_SELECTION_TOP_BAR),
        closeButtonModifier = Modifier.testTag(InboxTestTags.SELECTION_CLOSE_BUTTON),
        countTextModifier = Modifier.testTag(InboxTestTags.SELECTION_COUNT_TEXT),
        onSelectAll =
            if (visibleIds.isNotEmpty()) {
                {
                    selectedStarredMessageIdsState.value =
                        if (allVisibleSelected) {
                            emptySet()
                        } else {
                            visibleIds
                        }
                }
            } else {
                null
            },
        allSelected = allVisibleSelected,
        selectAllButtonModifier = Modifier.testTag(InboxTestTags.SELECTION_SELECT_ALL_BUTTON),
        actionCount = 3,
    ) {
        IconButton(
            enabled = hasCopyableText,
            onClick = {
                val targets = selectedItems
                if (targets.isNotEmpty()) {
                    onCopyStarredMessages(targets)
                }
            },
            colors = selectionIconButtonColors,
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(InboxTestTags.STARRED_SELECTION_COPY_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = stringResource(R.string.inbox_action_copy),
            )
        }

        IconButton(
            enabled = hasCopyableText,
            onClick = {
                val targets = selectedItems
                if (targets.isNotEmpty()) {
                    onForwardStarredMessages(targets)
                }
            },
            colors = selectionIconButtonColors,
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(InboxTestTags.STARRED_SELECTION_FORWARD_BUTTON),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.Forward,
                contentDescription = stringResource(R.string.inbox_action_forward),
            )
        }

        IconButton(
            enabled = selectedItems.isNotEmpty(),
            onClick = {
                val targets = selectedItems
                selectedStarredMessageIdsState.value = emptySet()
                if (targets.isNotEmpty()) {
                    onUnstarStarredMessages(targets)
                }
            },
            colors = selectionIconButtonColors,
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(InboxTestTags.STARRED_SELECTION_UNSTAR_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Filled.Star,
                contentDescription = stringResource(R.string.inbox_action_unstar),
            )
        }
    }
}

@Composable
private fun InboxStarredMessageSelectionSlot(
    item: InboxStarredMessageItem,
    parentThread: InboxThreadSummary?,
    paletteIndex: Int,
    selectedStarredMessageIdsState: State<Set<String>>,
    isStarredSelectionModeState: State<Boolean>,
    simTintPalette: AppSimTintPalette,
    previewMaxLines: Int,
    nowEpochMs: Long,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onUnstarClick: () -> Unit,
) {
    val messageId = item.messageId
    val isSelected by
        remember(messageId, selectedStarredMessageIdsState) {
            derivedStateOf { messageId in selectedStarredMessageIdsState.value }
        }
    val isSelectionMode = isStarredSelectionModeState.value
    InboxStarredMessageRow(
        item = item,
        parentThread = parentThread,
        paletteIndex = paletteIndex,
        simTintPalette = simTintPalette,
        previewMaxLines = previewMaxLines,
        nowEpochMs = nowEpochMs,
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onClick = onClick,
        onLongClick = onLongClick,
        onUnstarClick = onUnstarClick,
    )
}

@Composable
private fun InboxThreadSelectionSlot(
    thread: InboxThreadSummary,
    paletteIndex: Int,
    selectedThreadKeysState: State<Set<String>>,
    isSelectionModeState: State<Boolean>,
    hasStarredContent: Boolean,
    isRetryingMms: Boolean,
    leftSwipeAction: InboxSwipeAction,
    rightSwipeAction: InboxSwipeAction,
    isSmsRoleHeld: Boolean,
    menuActions: InboxThreadMenuActions,
    simTintPalette: AppSimTintPalette,
    previewMaxLines: Int,
    unansweredNudge: UnansweredNudgeResult?,
    onTriggerSwipeAction: (InboxThreadSummary, InboxSwipeAction) -> Unit,
    onRowSwipeAction: (InboxSwipeAction) -> Unit,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRetryMmsClick: () -> Unit,
    nowEpochMillis: Long = System.currentTimeMillis(),
) {
    val threadKey = thread.threadKey
    val isThreadSelected by
        remember(threadKey, selectedThreadKeysState) {
            derivedStateOf { threadKey in selectedThreadKeysState.value }
        }
    val isSelectionMode = isSelectionModeState.value
    InboxSwipeableThreadRow(
        thread = thread,
        isSelectionMode = isSelectionMode,
        isSmsRoleHeld = isSmsRoleHeld,
        leftSwipeAction = leftSwipeAction,
        rightSwipeAction = rightSwipeAction,
        onTriggerSwipeAction = onTriggerSwipeAction,
    ) {
        InboxThreadRow(
            thread = thread,
            paletteIndex = paletteIndex,
            isSelected = isThreadSelected,
            hasStarredContent = hasStarredContent,
            isRetryingMms = isRetryingMms,
            leftSwipeAction = leftSwipeAction,
            rightSwipeAction = rightSwipeAction,
            isSmsRoleHeld = isSmsRoleHeld,
            showOverflowMenu = !isSelectionMode,
            menuActions = menuActions,
            simTintPalette = simTintPalette,
            previewMaxLines = previewMaxLines,
            unansweredNudge = unansweredNudge,
            onTriggerSwipeAction = onRowSwipeAction,
            onClick = onClick,
            onLongClick = onLongClick,
            onRetryMmsClick = onRetryMmsClick,
            nowEpochMillis = nowEpochMillis,
        )
    }
}

@Composable
private fun InboxDualSimFilterRow(
    simTintPalette: AppSimTintPalette,
    selectedSimSubscriptionId: Int?,
    isDarkTheme: Boolean,
    onSelectSim: (Int?) -> Unit,
) {
    val availableSims = simTintPalette.availableSims
    val subscriptionTints = simTintPalette.subscriptionTints
    val rowDescription = stringResource(R.string.inbox_sim_filter_row_cd)
    val extended = LocalPrivateSmsExtendedColors.current
    val surfaceColor = MaterialTheme.colorScheme.surface
    val simColorsBySubscriptionId =
        remember(availableSims, subscriptionTints, isDarkTheme, surfaceColor) {
            InboxSimColorResolver.resolveColorsForSims(
                availableSims = availableSims,
                subscriptionTints = subscriptionTints,
                isDarkTheme = isDarkTheme,
                surfaceColor = surfaceColor,
            )
        }
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 2.dp)
                .selectableGroup()
                .semantics { contentDescription = rowDescription }
                .testTag(InboxTestTags.SIM_FILTER_ROW),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        InboxCategoryChip(
            label = stringResource(R.string.inbox_sim_filter_all),
            isSelected = selectedSimSubscriptionId == null,
            onClick = { onSelectSim(null) },
            role = Role.RadioButton,
            modifier = Modifier.testTag(InboxTestTags.SIM_FILTER_ALL),
        )
        availableSims.forEach { sim ->
            val isSelected = selectedSimSubscriptionId == sim.subscriptionId
            val simColors =
                simColorsBySubscriptionId[sim.subscriptionId]
                    ?: InboxSimColorResolver.resolveColorsForSim(
                        sim = sim,
                        subscriptionTints = subscriptionTints,
                        isDarkTheme = isDarkTheme,
                        surfaceColor = surfaceColor,
                    )
            Surface(
                shape = CircleShape,
                color = if (isSelected) simColors.containerColor else MaterialTheme.colorScheme.surfaceContainerLow,
                border =
                    BorderStroke(
                        width = if (isSelected) 1.5.dp else 1.dp,
                        color = if (isSelected) simColors.borderColor else extended.controlBorder,
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = {
                                onSelectSim(if (isSelected) null else sim.subscriptionId)
                            },
                        ).testTag(InboxTestTags.simFilterChip(sim.subscriptionId)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier =
                            Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .background(simColors.contentColor),
                    )
                    Text(
                        text = sim.chipLabel,
                        style =
                            MaterialTheme.typography.labelMedium.copy(
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            ),
                        color = if (isSelected) simColors.contentColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
private fun InboxTopBarOverflowMenu(
    onOpenSchedulerClick: () -> Unit,
    onOpenBlockingClick: () -> Unit,
    onOpenSettingsClick: () -> Unit,
    onOpenVaultAndRecycleBinClick: (() -> Unit)? = null,
    hideVaultEntryPoints: Boolean = false,
    showOffersItem: Boolean = false,
    onOpenOffersClick: () -> Unit = {},
) {
    var expanded by remember { mutableStateOf(false) }
    val scheduledCd = stringResource(R.string.inbox_shortcut_scheduled_cd)
    val blockedCd = stringResource(R.string.inbox_shortcut_blocked_cd)
    val offersCd = stringResource(R.string.inbox_open_offers_cd)
    val vaultCd = stringResource(R.string.inbox_open_vault_cd)
    val settingsCd = stringResource(R.string.inbox_open_settings_cd)
    Box {
        IconButton(
            onClick = { expanded = true },
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(InboxTestTags.MORE_MENU_BUTTON),
        ) {
            Icon(
                imageVector = Icons.Filled.MoreVert,
                contentDescription = stringResource(R.string.inbox_more_options_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
        ) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_shortcut_scheduled)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ScheduleSend,
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onOpenSchedulerClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = scheduledCd }
                        .testTag(InboxTestTags.MORE_MENU_SCHEDULED),
            )
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_shortcut_blocked)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Block,
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onOpenBlockingClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = blockedCd }
                        .testTag(InboxTestTags.MORE_MENU_BLOCKED),
            )
            if (showOffersItem) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.inbox_shortcut_offers)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.LocalOffer,
                            contentDescription = null,
                        )
                    },
                    onClick = {
                        expanded = false
                        onOpenOffersClick()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = offersCd }
                            .testTag(InboxTestTags.PROMOTIONS_OFFERS_BUTTON),
                )
            }
            if (onOpenVaultAndRecycleBinClick != null && !hideVaultEntryPoints) {
                DropdownMenuItem(
                    text = { Text(stringResource(R.string.inbox_shortcut_vault)) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Filled.Lock,
                            contentDescription = null,
                        )
                    },
                    onClick = {
                        expanded = false
                        onOpenVaultAndRecycleBinClick()
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .semantics { contentDescription = vaultCd }
                            .testTag(InboxTestTags.OPEN_VAULT_BUTTON),
                )
            }
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_shortcut_settings)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Filled.Settings,
                        contentDescription = null,
                    )
                },
                onClick = {
                    expanded = false
                    onOpenSettingsClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = settingsCd }
                        .testTag(InboxTestTags.OPEN_SETTINGS_BUTTON),
            )
        }
    }
}

private fun PrimarySectionTab.toBottomNavTab(): PrimaryBottomNavTab =
    when (this) {
        PrimarySectionTab.MESSAGES -> PrimaryBottomNavTab.MESSAGES
        PrimarySectionTab.REMINDERS -> PrimaryBottomNavTab.REMINDERS
        PrimarySectionTab.FINANCE -> PrimaryBottomNavTab.FINANCE
        PrimarySectionTab.SEARCH -> PrimaryBottomNavTab.SEARCH
    }

private fun PrimaryBottomNavTab.toPrimarySectionTab(): PrimarySectionTab =
    when (this) {
        PrimaryBottomNavTab.MESSAGES -> PrimarySectionTab.MESSAGES
        PrimaryBottomNavTab.REMINDERS -> PrimarySectionTab.REMINDERS
        PrimaryBottomNavTab.FINANCE -> PrimarySectionTab.FINANCE
        PrimaryBottomNavTab.SEARCH -> PrimarySectionTab.SEARCH
    }

private data class InboxCategoryChipVisuals(
    val containerColor: Color,
    val labelColor: Color,
    val iconTint: Color,
    val border: BorderStroke?,
)

@Composable
private fun resolveInboxCategoryChipVisuals(
    isSelected: Boolean,
    resolvedAccent: com.mysmsapp.privatesms.core.designsystem.theme.CustomFolderAccentOption?,
    isDarkTheme: Boolean,
): InboxCategoryChipVisuals {
    val extended = LocalPrivateSmsExtendedColors.current
    if (isSelected) {
        val container = resolvedAccent?.selectedContainer(isDarkTheme) ?: MaterialTheme.colorScheme.secondaryContainer
        val content = resolvedAccent?.selectedContent(isDarkTheme) ?: MaterialTheme.colorScheme.primary
        return InboxCategoryChipVisuals(
            containerColor = container,
            labelColor = content,
            iconTint = content,
            border = null,
        )
    }
    val accentIndicator = resolvedAccent?.indicator(isDarkTheme)
    return InboxCategoryChipVisuals(
        containerColor = MaterialTheme.colorScheme.surface,
        labelColor = extended.subtleText,
        iconTint = accentIndicator ?: extended.subtleText,
        border =
            if (accentIndicator != null) {
                BorderStroke(1.5.dp, accentIndicator)
            } else {
                BorderStroke(1.dp, extended.controlBorder)
            },
    )
}

@Composable
internal fun InboxCategoryChip(
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    unreadCount: Int = 0,
    role: Role = Role.Tab,
    iconKey: String? = null,
    accentColorKey: String? = null,
) {
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val resolvedIcon = CustomFolderPalette.resolveIcon(iconKey)
    val resolvedAccent = CustomFolderPalette.resolveAccentColor(accentColorKey)
    val visuals = resolveInboxCategoryChipVisuals(isSelected, resolvedAccent, isDarkTheme)
    val chipContentDescription =
        InboxUnreadBadgeCalculator.buildTabUnreadContentDescription(
            tabLabel = label,
            unreadCount = unreadCount,
        )
    AdaptiveReflowChip(
        label = label,
        containerColor = visuals.containerColor,
        contentColor = visuals.labelColor,
        border = visuals.border,
        labelStyle =
            MaterialTheme.typography.labelLarge.copy(
                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
            ),
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 8.dp),
        horizontalSpacing = 6.dp,
        modifier = modifier,
        interactionModifier =
            Modifier
                .semantics {
                    contentDescription = chipContentDescription
                }.selectable(
                    selected = isSelected,
                    role = role,
                    onClick = onClick,
                ),
        leadingContent =
            when {
                resolvedIcon != null -> {
                    {
                        Icon(
                            imageVector = resolvedIcon.imageVector,
                            contentDescription = null,
                            tint = visuals.iconTint,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
                resolvedAccent != null && !isSelected -> {
                    {
                        Box(
                            modifier =
                                Modifier
                                    .size(8.dp)
                                    .clip(CircleShape)
                                    .background(resolvedAccent.indicator(isDarkTheme)),
                        )
                    }
                }
                else -> null
            },
        trailingContent = {
            InboxUnreadCountBadge(
                count = unreadCount,
                isSelected = isSelected,
            )
        },
    )
}

internal const val SORTING_ANNOUNCEMENT_BATCH_SIZE = 50

@Composable
internal fun localizedInboxSortingStatusText(
    sortingState: InboxSortingState,
    batchSize: Int = SORTING_ANNOUNCEMENT_BATCH_SIZE,
): String =
    when (sortingState) {
        InboxSortingState.BlockedUntilOnboardingComplete ->
            stringResource(R.string.inbox_sorting_pending)
        InboxSortingState.PausedDefaultSmsRoleLost ->
            stringResource(R.string.inbox_sorting_paused)
        is InboxSortingState.SortingInBackground -> {
            val safeProcessed = sortingState.processedMessages.coerceAtLeast(0)
            val safeTotal = sortingState.totalMessages.coerceAtLeast(0)
            val safeBatch = batchSize.coerceAtLeast(1)
            when {
                safeTotal > 0 && safeProcessed >= safeTotal ->
                    stringResource(R.string.inbox_sorting_in_progress_complete, safeTotal)
                else -> {
                    val milestone = (safeProcessed / safeBatch) * safeBatch
                    if (milestone == 0) {
                        stringResource(R.string.inbox_sorting_in_progress)
                    } else {
                        stringResource(R.string.inbox_sorting_in_progress_milestone, milestone)
                    }
                }
            }
        }
        is InboxSortingState.UpToDate ->
            stringResource(R.string.inbox_sorting_up_to_date, sortingState.categorizedMessages)
    }

@Composable
private fun InboxSortingStatusCard(
    sortingState: InboxSortingState,
    modifier: Modifier = Modifier,
) {
    val statusText = localizedInboxSortingStatusText(sortingState)
    val progressDescription = stringResource(R.string.inbox_sorting_progress_cd)
    AccessibleStatusBanner(
        message = statusText,
        severity = AccessibleStatusBannerSeverity.Progress,
        leadingIcon = Icons.Filled.VerifiedUser,
        progressContent =
            if (sortingState is InboxSortingState.SortingInBackground) {
                {
                    AccessibleProgressIndicator(
                        contentDescription = progressDescription,
                        variant = AccessibleProgressIndicatorVariant.Linear,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            } else {
                null
            },
        modifier = modifier.testTag(InboxTestTags.SORTING_STATUS_CARD),
    )
}

@Composable
@Suppress("CyclomaticComplexMethod")
internal fun InboxThreadRow(
    thread: InboxThreadSummary,
    paletteIndex: Int,
    isSelected: Boolean,
    hasStarredContent: Boolean = thread.isStarred,
    isRetryingMms: Boolean = false,
    leftSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_LEFT,
    rightSwipeAction: InboxSwipeAction = InboxSwipeAction.DEFAULT_RIGHT,
    isSmsRoleHeld: Boolean = true,
    showOverflowMenu: Boolean = false,
    menuActions: InboxThreadMenuActions = InboxThreadMenuActions(),
    simTintPalette: AppSimTintPalette = AppSimTintPalette(),
    previewMaxLines: Int = InboxPreviewDensity.DEFAULT.maxLines,
    unansweredNudge: UnansweredNudgeResult? = null,
    onTriggerSwipeAction: (InboxSwipeAction) -> Unit = {},
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    onRetryMmsClick: () -> Unit = {},
    nowEpochMillis: Long = System.currentTimeMillis(),
) {
    val (avatarBg, avatarFg) = avatarPaletteFor(paletteIndex)
    onInboxThreadRowComposedForTest?.let { observer ->
        SideEffect { observer(thread.threadKey) }
    }
    val context = LocalContext.current
    val avatarTargetPx = with(LocalDensity.current) { 48.dp.roundToPx() }.coerceAtLeast(1)
    val uriString = thread.contactPhotoUri
    val cachedPhoto =
        remember(uriString, avatarTargetPx) {
            if (uriString.isNullOrBlank()) {
                null
            } else {
                InboxAvatarBitmapCache.get(uriString, avatarTargetPx)
            }
        }
    val contactPhotoBitmap by produceState<ImageBitmap?>(
        initialValue = cachedPhoto,
        key1 = uriString,
        key2 = avatarTargetPx,
    ) {
        if (uriString.isNullOrBlank()) {
            value = null
        } else if (value == null) {
            value =
                withContext(Dispatchers.IO) {
                    InboxAvatarBitmapCache.decodeAndCache(context, uriString, avatarTargetPx)
                }
        }
    }
    val rowBg =
        if (isSelected) {
            MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.70f)
        } else {
            MaterialTheme.colorScheme.surface
        }

    val leftSwipeLabel = localizedSwipeActionLabelForThread(leftSwipeAction, thread)
    val rightSwipeLabel = localizedSwipeActionLabelForThread(rightSwipeAction, thread)
    val selectActionLabel =
        if (isSelected) {
            stringResource(R.string.inbox_thread_deselect_action)
        } else {
            stringResource(R.string.inbox_thread_select_action)
        }
    val avatarToggleCd =
        if (isSelected) {
            stringResource(R.string.inbox_thread_deselect_cd, thread.displayTitle)
        } else {
            stringResource(R.string.inbox_thread_select_cd, thread.displayTitle)
        }
    val accessibilityActions =
        remember(
            thread,
            isSelected,
            leftSwipeAction,
            rightSwipeAction,
            isSmsRoleHeld,
            leftSwipeLabel,
            rightSwipeLabel,
            selectActionLabel,
            onLongClick,
        ) {
            buildList {
                add(
                    CustomAccessibilityAction(label = selectActionLabel) {
                        onLongClick()
                        true
                    },
                )
                if (leftSwipeAction != InboxSwipeAction.OFF && (!leftSwipeAction.requiresDefaultSmsRole || isSmsRoleHeld)) {
                    add(
                        CustomAccessibilityAction(label = leftSwipeLabel) {
                            onTriggerSwipeAction(leftSwipeAction)
                            true
                        },
                    )
                }
                val rightActionEnabled =
                    rightSwipeAction != InboxSwipeAction.OFF &&
                        (!rightSwipeAction.requiresDefaultSmsRole || isSmsRoleHeld)
                if (rightActionEnabled && rightSwipeAction != leftSwipeAction) {
                    add(
                        CustomAccessibilityAction(label = rightSwipeLabel) {
                            onTriggerSwipeAction(rightSwipeAction)
                            true
                        },
                    )
                }
            }
        }

    val selectedAvatarColors = LocalPrivateSmsExtendedColors.current.prominentContainer
    val accentForeground = LocalPrivateSmsExtendedColors.current.accentForeground
    val isMmsDownloading = isRetryingMms || thread.mmsDownloadState == MmsDownloadState.DOWNLOADING
    val showMmsBadge = isMmsDownloading || thread.mmsDownloadState == MmsDownloadState.RETRYABLE_FAILURE

    AccessibleActionRowLayout(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 76.dp)
                .background(rowBg)
                .padding(horizontal = 16.dp, vertical = 14.dp),
        horizontalSpacing = 14.dp,
        verticalAlignment = Alignment.Top,
        leading = {
            Box(
                modifier =
                    Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(
                            color = if (isSelected) selectedAvatarColors.container else avatarBg,
                            shape = CircleShape,
                        ).toggleable(
                            value = isSelected,
                            role = Role.Checkbox,
                            onValueChange = { onLongClick() },
                        ).semantics {
                            contentDescription = avatarToggleCd
                        }.testTag(InboxTestTags.threadSelectAvatar(thread.threadKey)),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Icon(
                        imageVector = Icons.Filled.Check,
                        contentDescription = null,
                        tint = selectedAvatarColors.content,
                        modifier = Modifier.size(22.dp),
                    )
                } else {
                    val photo = contactPhotoBitmap
                    if (photo != null) {
                        Image(
                            bitmap = photo,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier =
                                Modifier
                                    .fillMaxSize()
                                    .clip(CircleShape),
                        )
                    } else {
                        DecorativeInitialsCircle(
                            initials = thread.avatarInitials,
                            size = 48.dp,
                            containerColor = avatarBg,
                            contentColor = avatarFg,
                            textStyle = MaterialTheme.typography.titleMedium,
                        )
                    }
                }
            }
        },
        trailing =
            if (showOverflowMenu) {
                {
                    InboxThreadOverflowMenu(
                        thread = thread,
                        isSmsRoleHeld = isSmsRoleHeld,
                        actions = menuActions,
                    )
                }
            } else {
                null
            },
        footer =
            if (showMmsBadge) {
                {
                    Box(modifier = Modifier.padding(start = 62.dp, top = 4.dp)) {
                        Box(
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .clickable(
                                        enabled = !isMmsDownloading,
                                        role = Role.Button,
                                        onClickLabel = stringResource(R.string.inbox_retry_mms_cd, thread.displayTitle),
                                        onClick = onRetryMmsClick,
                                    ).testTag(InboxTestTags.retryMmsBadge(thread.threadKey)),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            InboxThreadBadge(
                                text =
                                    stringResource(
                                        if (isMmsDownloading) {
                                            R.string.inbox_badge_downloading
                                        } else {
                                            R.string.inbox_badge_retry_mms
                                        },
                                    ),
                                backgroundColor =
                                    if (isMmsDownloading) {
                                        MaterialTheme.colorScheme.secondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.errorContainer
                                    },
                                contentColor =
                                    if (isMmsDownloading) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    },
                                bold = true,
                            )
                        }
                    }
                }
            } else {
                null
            },
    ) { primaryModifier ->
        Column(
            modifier =
                primaryModifier
                    .heightIn(min = 48.dp)
                    .onKeyEvent { keyEvent ->
                        if (keyEvent.type == KeyEventType.KeyUp &&
                            (keyEvent.key == Key.Spacebar || keyEvent.key == Key.X)
                        ) {
                            onLongClick()
                            true
                        } else {
                            false
                        }
                    }.combinedClickable(
                        role = Role.Button,
                        onClickLabel =
                            if (isSelected) {
                                stringResource(R.string.inbox_thread_deselect_cd, thread.displayTitle)
                            } else {
                                stringResource(R.string.inbox_thread_open_cd, thread.displayTitle)
                            },
                        onLongClickLabel = stringResource(R.string.inbox_thread_select_cd, thread.displayTitle),
                        onClick = onClick,
                        onLongClick = onLongClick,
                    ).semantics {
                        selected = isSelected
                        if (accessibilityActions.isNotEmpty()) {
                            customActions = accessibilityActions
                        }
                    }.testTag(InboxTestTags.threadRow(thread.threadKey)),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            AdaptiveHeaderRow(
                horizontalSpacing = 8.dp,
                verticalSpacing = 4.dp,
                minWidthForInline = 200.dp,
                titleContent = { titleModifier ->
                    Row(
                        modifier = titleModifier,
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        Text(
                            text = thread.displayTitle,
                            modifier = Modifier.weight(1f, fill = false),
                            style =
                                MaterialTheme.typography.titleMedium.copy(
                                    fontWeight = if (thread.isUnread) FontWeight.Bold else FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = adaptiveMaxLines(),
                            overflow = adaptiveTextOverflow(),
                        )
                        if (thread.isPinned) {
                            PrivateSmsAccentIcon(
                                imageVector = Icons.Filled.PushPin,
                                contentDescription = stringResource(R.string.inbox_indicator_pinned),
                                modifier =
                                    Modifier
                                        .size(15.dp)
                                        .testTag(InboxTestTags.pinIndicator(thread.threadKey)),
                            )
                        }
                        if (hasStarredContent) {
                            Icon(
                                imageVector = Icons.Filled.Star,
                                contentDescription = stringResource(R.string.inbox_indicator_starred),
                                tint = LocalPrivateSmsExtendedColors.current.starAccent,
                                modifier =
                                    Modifier
                                        .size(15.dp)
                                        .testTag(InboxTestTags.starIndicator(thread.threadKey)),
                            )
                        }
                        if (thread.isSnoozedAt(nowEpochMillis)) {
                            Icon(
                                imageVector = Icons.Outlined.Snooze,
                                contentDescription = stringResource(R.string.inbox_indicator_snoozed),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .size(15.dp)
                                        .testTag(InboxTestTags.snoozeIndicator(thread.threadKey)),
                            )
                        } else if (thread.isEffectivelyMutedAt(nowEpochMillis)) {
                            Icon(
                                imageVector = Icons.Outlined.NotificationsOff,
                                contentDescription = stringResource(R.string.inbox_indicator_muted),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .size(15.dp)
                                        .testTag(InboxTestTags.muteIndicator(thread.threadKey)),
                            )
                        }
                    }
                },
                trailingContent = {
                    if (thread.formattedTimestamp.isNotEmpty()) {
                        Text(
                            text = thread.formattedTimestamp,
                            style =
                                MaterialTheme.typography.bodySmall.copy(
                                    fontWeight = if (thread.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            color =
                                if (thread.isUnread) {
                                    accentForeground
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                    }
                },
            )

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
                    if (thread.hasDraft) {
                        InboxThreadBadge(
                            text = stringResource(R.string.inbox_badge_draft),
                            backgroundColor = MaterialTheme.colorScheme.errorContainer,
                            contentColor = MaterialTheme.colorScheme.onErrorContainer,
                            bold = true,
                            modifier = Modifier.testTag(InboxTestTags.draftBadge(thread.threadKey)),
                        )
                        val draftText = thread.draftPreview?.takeIf { it.isNotBlank() } ?: thread.snippet
                        Text(
                            text = draftText,
                            modifier = Modifier.testTag(InboxTestTags.draftPreview(thread.threadKey)),
                            style =
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontStyle = FontStyle.Italic,
                                    fontWeight = FontWeight.Medium,
                                ),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = previewMaxLines.coerceIn(1, 3),
                            overflow = TextOverflow.Ellipsis,
                        )
                    } else {
                        if (thread.isMms) {
                            PrivateSmsAccentIcon(
                                imageVector = Icons.Filled.Image,
                                contentDescription = stringResource(R.string.inbox_indicator_mms),
                                modifier =
                                    Modifier
                                        .padding(top = 2.dp)
                                        .size(16.dp),
                            )
                        }
                        Text(
                            text = thread.snippet,
                            style =
                                MaterialTheme.typography.bodyMedium.copy(
                                    fontWeight = if (thread.isUnread) FontWeight.SemiBold else FontWeight.Normal,
                                ),
                            color =
                                if (thread.isUnread) {
                                    MaterialTheme.colorScheme.onSurface
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                            maxLines = previewMaxLines.coerceIn(1, 3),
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                if (thread.isUnread) {
                    InboxNumericUnreadBadge(
                        unreadCount = thread.unreadCount,
                        modifier = Modifier.testTag(InboxTestTags.unreadBadge(thread.threadKey)),
                    )
                }
            }

            val simBadgeLabel = thread.simBadgeLabel?.takeIf { it.isNotBlank() }
            val hasInfoBadges =
                thread.hasFailedMessage ||
                    thread.isOtp ||
                    thread.hasAutoPayNotice ||
                    thread.isArchived ||
                    simBadgeLabel != null ||
                    unansweredNudge != null
            if (hasInfoBadges) {
                FlowRow(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (thread.hasFailedMessage) {
                        InboxThreadFailedSendBadge(
                            threadKey = thread.threadKey,
                            failedMessageCount = thread.failedMessageCount,
                        )
                    }
                    if (unansweredNudge != null) {
                        UnansweredNudgeBadge(nudge = unansweredNudge)
                    }
                    if (thread.isArchived) {
                        InboxThreadBadge(
                            text = stringResource(R.string.inbox_badge_archived),
                            backgroundColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            bold = false,
                            modifier = Modifier.testTag(InboxTestTags.archivedBadge(thread.threadKey)),
                        )
                    }
                    if (thread.isOtp) {
                        InboxThreadBadge(
                            text = stringResource(R.string.inbox_badge_otp),
                            backgroundColor = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            bold = true,
                        )
                    }
                    if (thread.hasAutoPayNotice) {
                        val extended = LocalPrivateSmsExtendedColors.current
                        InboxThreadBadge(
                            text = stringResource(R.string.inbox_badge_autopay),
                            backgroundColor = extended.autoPayBadgeContainer,
                            contentColor = extended.onAutoPayBadgeContainer,
                            bold = true,
                        )
                    }
                    simBadgeLabel?.let { simLabel ->
                        val surfaceColor = MaterialTheme.colorScheme.surface
                        val simColors =
                            InboxSimColorResolver.resolveColorsForSimBadgeLabel(
                                simBadgeLabel = simLabel,
                                availableSims = simTintPalette.availableSims,
                                subscriptionTints = simTintPalette.subscriptionTints,
                                isDarkTheme = surfaceColor.luminance() < 0.5f,
                                surfaceColor = surfaceColor,
                            )
                        InboxThreadBadge(
                            text = simLabel,
                            backgroundColor = simColors?.containerColor ?: MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = simColors?.contentColor ?: MaterialTheme.colorScheme.onSurfaceVariant,
                            bold = simColors != null,
                            modifier = Modifier.testTag(InboxTestTags.simBadge(thread.threadKey)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun InboxThreadFailedSendBadge(
    threadKey: String,
    failedMessageCount: Int,
) {
    val count = failedMessageCount.coerceAtLeast(1)
    val failedCd =
        pluralStringResource(
            R.plurals.inbox_failed_send_cd,
            count,
            count,
        )
    InboxThreadBadge(
        text =
            pluralStringResource(
                R.plurals.inbox_badge_failed_send,
                count,
                count,
            ),
        backgroundColor = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        bold = true,
        modifier =
            Modifier
                .semantics {
                    contentDescription = failedCd
                }.testTag(InboxTestTags.failedSendBadge(threadKey)),
    )
}

@Composable
internal fun InboxThreadBadge(
    text: String,
    backgroundColor: Color,
    contentColor: Color,
    bold: Boolean,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = backgroundColor,
    ) {
        Text(
            text = text,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            style =
                MaterialTheme.typography.labelSmall.copy(
                    fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Medium,
                ),
            color = contentColor,
        )
    }
}

@Composable
private fun resolveInboxDraftsEmptyTitle(
    activeFilterLabel: String,
    unreadOnly: Boolean,
    isSimFilterActive: Boolean,
    resolvedSimLabel: String?,
): String =
    when {
        isSimFilterActive && unreadOnly && resolvedSimLabel != null ->
            stringResource(R.string.inbox_empty_unread_drafts_sim_title, activeFilterLabel, resolvedSimLabel)
        isSimFilterActive && unreadOnly ->
            stringResource(R.string.inbox_empty_unread_drafts_selected_sim_title, activeFilterLabel)
        isSimFilterActive && resolvedSimLabel != null ->
            stringResource(R.string.inbox_empty_drafts_sim_title, activeFilterLabel, resolvedSimLabel)
        isSimFilterActive ->
            stringResource(R.string.inbox_empty_drafts_selected_sim_title, activeFilterLabel)
        unreadOnly -> stringResource(R.string.inbox_empty_unread_drafts_title, activeFilterLabel)
        else -> stringResource(R.string.inbox_empty_drafts_title, activeFilterLabel)
    }

@Suppress("LongParameterList")
@Composable
private fun resolveInboxFailedEmptyTitle(
    activeFilterLabel: String,
    unreadOnly: Boolean,
    draftsOnly: Boolean,
    isSimFilterActive: Boolean,
    resolvedSimLabel: String?,
): String =
    when {
        isSimFilterActive && resolvedSimLabel != null ->
            stringResource(R.string.inbox_empty_failed_sim_title, activeFilterLabel, resolvedSimLabel)
        isSimFilterActive ->
            stringResource(R.string.inbox_empty_failed_selected_sim_title, activeFilterLabel)
        unreadOnly && draftsOnly ->
            stringResource(R.string.inbox_empty_unread_drafts_failed_title, activeFilterLabel)
        draftsOnly ->
            stringResource(R.string.inbox_empty_drafts_failed_title, activeFilterLabel)
        unreadOnly ->
            stringResource(R.string.inbox_empty_unread_failed_title, activeFilterLabel)
        else -> stringResource(R.string.inbox_empty_failed_title, activeFilterLabel)
    }

@Suppress("LongParameterList")
@Composable
private fun resolveInboxEmptyTitle(
    activeFilterLabel: String,
    unreadOnly: Boolean,
    draftsOnly: Boolean,
    failedOnly: Boolean,
    isSimFilterActive: Boolean,
    resolvedSimLabel: String?,
): String =
    when {
        failedOnly ->
            resolveInboxFailedEmptyTitle(
                activeFilterLabel = activeFilterLabel,
                unreadOnly = unreadOnly,
                draftsOnly = draftsOnly,
                isSimFilterActive = isSimFilterActive,
                resolvedSimLabel = resolvedSimLabel,
            )
        draftsOnly ->
            resolveInboxDraftsEmptyTitle(activeFilterLabel, unreadOnly, isSimFilterActive, resolvedSimLabel)
        else ->
            when {
                isSimFilterActive && unreadOnly && resolvedSimLabel != null ->
                    stringResource(R.string.inbox_empty_unread_sim_title, activeFilterLabel, resolvedSimLabel)
                isSimFilterActive && unreadOnly ->
                    stringResource(R.string.inbox_empty_unread_selected_sim_title, activeFilterLabel)
                isSimFilterActive && resolvedSimLabel != null ->
                    stringResource(R.string.inbox_empty_sim_title, activeFilterLabel, resolvedSimLabel)
                isSimFilterActive ->
                    stringResource(R.string.inbox_empty_selected_sim_title, activeFilterLabel)
                unreadOnly -> stringResource(R.string.inbox_empty_unread_title, activeFilterLabel)
                else -> stringResource(R.string.inbox_empty_title, activeFilterLabel)
            }
    }

@Suppress("LongParameterList")
@Composable
private fun resolveInboxEmptySubtitle(
    isStarredSelected: Boolean,
    isArchivedSelected: Boolean,
    unreadOnly: Boolean,
    draftsOnly: Boolean,
    failedOnly: Boolean,
    isSimFilterActive: Boolean,
    resolvedSimLabel: String?,
): String =
    when {
        isSimFilterActive && resolvedSimLabel != null ->
            stringResource(R.string.inbox_empty_sim_subtitle, resolvedSimLabel)
        isSimFilterActive -> stringResource(R.string.inbox_empty_selected_sim_subtitle)
        failedOnly -> stringResource(R.string.inbox_empty_failed_subtitle)
        draftsOnly -> stringResource(R.string.inbox_empty_drafts_subtitle)
        isStarredSelected && !unreadOnly -> stringResource(R.string.inbox_empty_starred_subtitle)
        isArchivedSelected && !unreadOnly -> stringResource(R.string.inbox_empty_archived_subtitle)
        else -> stringResource(R.string.inbox_empty_default_subtitle)
    }

private fun resolveInboxEmptyIcon(
    isStarredSelected: Boolean,
    isArchivedSelected: Boolean,
    unreadOnly: Boolean,
    draftsOnly: Boolean,
    failedOnly: Boolean,
) = when {
    failedOnly -> Icons.Outlined.ErrorOutline
    draftsOnly -> Icons.Outlined.Drafts
    isStarredSelected && !unreadOnly -> Icons.Outlined.StarOutline
    isArchivedSelected && !unreadOnly -> Icons.Outlined.Archive
    else -> Icons.Outlined.Sms
}

@Suppress("LongParameterList")
@Composable
internal fun InboxEmptyThreadsCard(
    activeFilterLabel: String,
    isAllMessagesSelected: Boolean,
    isStarredSelected: Boolean = false,
    isArchivedSelected: Boolean = false,
    unreadOnly: Boolean = false,
    draftsOnly: Boolean = false,
    failedOnly: Boolean = false,
    isSimFilterActive: Boolean = false,
    activeSimFilterLabel: String? = null,
    onShowAllClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val resolvedSimLabel = activeSimFilterLabel?.trim()?.takeIf { it.isNotEmpty() }
    val titleText =
        resolveInboxEmptyTitle(
            activeFilterLabel = activeFilterLabel,
            unreadOnly = unreadOnly,
            draftsOnly = draftsOnly,
            failedOnly = failedOnly,
            isSimFilterActive = isSimFilterActive,
            resolvedSimLabel = resolvedSimLabel,
        )
    val subtitleText =
        resolveInboxEmptySubtitle(
            isStarredSelected = isStarredSelected,
            isArchivedSelected = isArchivedSelected,
            unreadOnly = unreadOnly,
            draftsOnly = draftsOnly,
            failedOnly = failedOnly,
            isSimFilterActive = isSimFilterActive,
            resolvedSimLabel = resolvedSimLabel,
        )
    val showResetButton = !isAllMessagesSelected || unreadOnly || draftsOnly || failedOnly || isSimFilterActive
    val emptyIcon =
        if (isSimFilterActive) {
            Icons.Outlined.Sms
        } else {
            resolveInboxEmptyIcon(
                isStarredSelected = isStarredSelected,
                isArchivedSelected = isArchivedSelected,
                unreadOnly = unreadOnly,
                draftsOnly = draftsOnly,
                failedOnly = failedOnly,
            )
        }
    AccessibleStatusBanner(
        title = titleText,
        message = subtitleText,
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = emptyIcon,
        liveRegionMode = LiveRegionMode.Polite,
        statusTextTestTag = "inbox_empty_threads_status",
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        iconTint = MaterialTheme.colorScheme.primary,
        shape = MaterialTheme.shapes.medium,
        titleTextStyle = MaterialTheme.typography.titleMedium,
        actionsContent =
            if (showResetButton) {
                {
                    PrivateSmsTonalButton(
                        onClick = onShowAllClick,
                        modifier =
                            Modifier
                                .padding(top = 4.dp)
                                .heightIn(min = 48.dp)
                                .testTag("inbox_empty_view_all_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_empty_view_all),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            } else {
                null
            },
        modifier = modifier,
    )
}

@Composable
internal fun avatarPaletteFor(index: Int): Pair<Color, Color> {
    val scheme = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    return when (index % 4) {
        0 -> scheme.secondaryContainer to scheme.onSecondaryContainer
        1 -> extended.avatarTealContainer to extended.onAvatarTealContainer
        2 -> scheme.surfaceContainerHigh to scheme.onSurfaceVariant
        else -> extended.avatarCoralContainer to extended.onAvatarCoralContainer
    }
}

private fun isStealthVaultTriggerKey(keyEvent: KeyEvent): Boolean =
    keyEvent.key == Key.Menu ||
        (
            keyEvent.isShiftPressed &&
                (
                    keyEvent.key == Key.Enter ||
                        keyEvent.key == Key.NumPadEnter ||
                        keyEvent.key == Key.Spacebar
                )
        )

internal fun NavController.navigateToInboxHub() {
    navigate(AppRoutes.Inbox) {
        popUpTo<AppRoutes.Inbox> { inclusive = false }
        launchSingleTop = true
    }
}

internal const val CONVERSATION_MARKED_UNREAD_NONCE_KEY = "conversation_marked_unread_nonce"
internal const val CONVERSATION_MARKED_UNREAD_THREAD_ID_KEY = "conversation_marked_unread_thread_id"
internal const val CONVERSATION_MARKED_UNREAD_SENDER_KEY = "conversation_marked_unread_sender"
private val nextConversationMarkedUnreadNonce = AtomicLong(1L)

internal fun deliverConversationMarkedUnreadExit(
    navController: NavController,
    threadId: Long,
    senderAddress: String,
) {
    val normalizedSender = senderAddress.trim()
    if (threadId <= 0L && normalizedSender.isEmpty()) return
    val targetEntry =
        navController.previousBackStackEntry
            ?.takeIf { it.destination.hasRoute<AppRoutes.Inbox>() }
            ?: runCatching { navController.getBackStackEntry<AppRoutes.Inbox>() }.getOrNull()
            ?: return
    targetEntry.savedStateHandle[CONVERSATION_MARKED_UNREAD_THREAD_ID_KEY] = threadId
    targetEntry.savedStateHandle[CONVERSATION_MARKED_UNREAD_SENDER_KEY] = normalizedSender
    targetEntry.savedStateHandle[CONVERSATION_MARKED_UNREAD_NONCE_KEY] =
        nextConversationMarkedUnreadNonce.getAndIncrement()
}

@Composable
internal fun ConsumeConversationMarkedUnreadExitEffect(
    backStackEntry: NavBackStackEntry,
    onMarkedUnread: (threadId: Long, senderAddress: String) -> Unit,
) {
    val pendingNonce by
        backStackEntry.savedStateHandle
            .getStateFlow<Long?>(CONVERSATION_MARKED_UNREAD_NONCE_KEY, null)
            .collectAsStateWithLifecycle()

    LaunchedEffect(pendingNonce) {
        if (pendingNonce == null) return@LaunchedEffect
        val threadId = backStackEntry.savedStateHandle.get<Long>(CONVERSATION_MARKED_UNREAD_THREAD_ID_KEY) ?: -1L
        val senderAddress =
            backStackEntry.savedStateHandle
                .get<String>(CONVERSATION_MARKED_UNREAD_SENDER_KEY)
                .orEmpty()
        backStackEntry.savedStateHandle.remove<Long>(CONVERSATION_MARKED_UNREAD_NONCE_KEY)
        backStackEntry.savedStateHandle.remove<Long>(CONVERSATION_MARKED_UNREAD_THREAD_ID_KEY)
        backStackEntry.savedStateHandle.remove<String>(CONVERSATION_MARKED_UNREAD_SENDER_KEY)
        if (threadId > 0L || senderAddress.isNotBlank()) {
            onMarkedUnread(threadId, senderAddress)
        }
    }
}

internal const val CONVERSATION_ARCHIVED_NONCE_KEY = "conversation_archived_nonce"
internal const val CONVERSATION_ARCHIVED_THREAD_ID_KEY = "conversation_archived_thread_id"
internal const val CONVERSATION_ARCHIVED_SENDER_KEY = "conversation_archived_sender"
private val nextConversationArchivedNonce = AtomicLong(1L)

internal fun deliverConversationArchivedExit(
    navController: NavController,
    threadId: Long,
    senderAddress: String,
) {
    val normalizedSender = senderAddress.trim()
    if (threadId <= 0L && normalizedSender.isEmpty()) return
    val targetEntry =
        navController.previousBackStackEntry
            ?: runCatching { navController.getBackStackEntry<AppRoutes.Inbox>() }.getOrNull()
            ?: return
    targetEntry.savedStateHandle[CONVERSATION_ARCHIVED_THREAD_ID_KEY] = threadId
    targetEntry.savedStateHandle[CONVERSATION_ARCHIVED_SENDER_KEY] = normalizedSender
    targetEntry.savedStateHandle[CONVERSATION_ARCHIVED_NONCE_KEY] =
        nextConversationArchivedNonce.getAndIncrement()
}

internal suspend fun unarchiveConversationThread(
    threadId: Long,
    senderAddress: String,
    privateSmsDatabase: PrivateSmsDatabase,
    backgroundInboxSorter: BackgroundInboxSorter,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): Boolean {
    val candidateKeys =
        SenderAddressNormalizer.DEFAULT.buildCandidateThreadKeys(
            threadId = threadId,
            senderAddress = senderAddress,
            includeSenderKeysWithThreadId = true,
            includeLowercaseRawSender = true,
        )
    if (candidateKeys.isEmpty()) return true
    val undoResult =
        withContext(ioDispatcher) {
            runSuspendCatching {
                privateSmsDatabase
                    .threadTriageStateDao()
                    .clearArchivedForThreadKeys(
                        threadKeys = candidateKeys,
                        updatedAtMillis = System.currentTimeMillis(),
                    )
            }
        }
    if (undoResult.isFailure) return false
    backgroundInboxSorter.refreshInboxIfAuthorized()
    return true
}

internal suspend fun showConversationArchivedUndoSnackbar(
    snackbarHostState: SnackbarHostState,
    accessibilityManager: AccessibilityManager?,
    context: Context,
    onUndo: suspend () -> Boolean,
): Boolean {
    snackbarHostState.currentSnackbarData?.dismiss()
    val result =
        showAccessibleActionSnackbar(
            snackbarHostState = snackbarHostState,
            accessibilityManager = accessibilityManager,
            message =
                context.resources.getQuantityString(
                    R.plurals.inbox_feedback_archived_conversations,
                    1,
                    1,
                ),
            actionLabel = context.getString(R.string.action_undo),
        )
    if (result != SnackbarResult.ActionPerformed) {
        return false
    }
    val restored = onUndo()
    if (!restored) {
        showAccessibleActionSnackbar(
            snackbarHostState = snackbarHostState,
            accessibilityManager = accessibilityManager,
            message = context.getString(R.string.inbox_feedback_update_conversations_failed),
        )
    }
    return true
}

@Composable
internal fun ConsumeConversationArchivedExitSnackbarEffect(
    backStackEntry: NavBackStackEntry,
    snackbarHostState: SnackbarHostState,
    onUndoArchive: suspend (threadId: Long, senderAddress: String) -> Boolean,
) {
    val context = LocalContext.current
    val accessibilityManager = LocalAccessibilityManager.current
    val scope = rememberCoroutineScope()
    ConsumeConversationArchivedExitEffect(
        backStackEntry = backStackEntry,
        onArchived = { archivedThreadId, archivedSenderAddress ->
            scope.launch {
                showConversationArchivedUndoSnackbar(
                    snackbarHostState = snackbarHostState,
                    accessibilityManager = accessibilityManager,
                    context = context,
                    onUndo = { onUndoArchive(archivedThreadId, archivedSenderAddress) },
                )
            }
        },
    )
}

@Composable
internal fun ConsumeConversationArchivedExitEffect(
    backStackEntry: NavBackStackEntry,
    onArchived: (threadId: Long, senderAddress: String) -> Unit,
) {
    val pendingNonce by
        backStackEntry.savedStateHandle
            .getStateFlow<Long?>(CONVERSATION_ARCHIVED_NONCE_KEY, null)
            .collectAsStateWithLifecycle()

    LaunchedEffect(pendingNonce) {
        if (pendingNonce == null) return@LaunchedEffect
        val threadId = backStackEntry.savedStateHandle.get<Long>(CONVERSATION_ARCHIVED_THREAD_ID_KEY) ?: -1L
        val senderAddress =
            backStackEntry.savedStateHandle
                .get<String>(CONVERSATION_ARCHIVED_SENDER_KEY)
                .orEmpty()
        backStackEntry.savedStateHandle.remove<Long>(CONVERSATION_ARCHIVED_NONCE_KEY)
        backStackEntry.savedStateHandle.remove<Long>(CONVERSATION_ARCHIVED_THREAD_ID_KEY)
        backStackEntry.savedStateHandle.remove<String>(CONVERSATION_ARCHIVED_SENDER_KEY)
        if (threadId > 0L || senderAddress.isNotBlank()) {
            onArchived(threadId, senderAddress)
        }
    }
}

internal fun resolveInboxSnoozeMetadataKey(thread: InboxThreadSummary): String {
    val snoozeKey =
        if (thread.threadId > 0L) {
            "thread_${thread.threadId}"
        } else {
            SenderAddressNormalizer.DEFAULT.normalize(thread.senderAddress).ifEmpty { "thread_unknown" }
        }
    return "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}$snoozeKey"
}

@Suppress("LongParameterList")
internal suspend fun snoozeThreadsInDaos(
    appMetadataDao: AppMetadataDao,
    threadTriageStateDao: ThreadTriageStateDao,
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    threads: List<InboxThreadSummary>,
    preset: ChatSnoozePreset,
    nowMillis: Long = System.currentTimeMillis(),
): ThreadTriageRollbackSnapshot {
    if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
    val untilMillis = computeChatSnoozeUntilEpochMillis(preset = preset, nowMillis = nowMillis)
    val triageSnapshots =
        updateThreadTriageFlagsInDao(
            dao = threadTriageStateDao,
            threads = threads,
            now = nowMillis,
        ) { existing, now ->
            existing.copy(
                isMuted = true,
                updatedAtMillis = now,
            )
        }
    val metadataSnapshots =
        upsertSnoozeMetadataInDao(
            appMetadataDao = appMetadataDao,
            threads = threads,
            untilMillis = untilMillis,
            nowMillis = nowMillis,
        )
    val preferenceSnapshots =
        upsertSnoozePreferencesInDao(
            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
            threads = threads,
            untilMillis = untilMillis,
            nowMillis = nowMillis,
        )
    return ThreadTriageRollbackSnapshot(
        triageStates = triageSnapshots,
        appMetadata = metadataSnapshots,
        notificationPreferences = preferenceSnapshots,
    )
}

@Suppress("LongParameterList")
internal suspend fun muteThreadsInDaos(
    appMetadataDao: AppMetadataDao,
    threadTriageStateDao: ThreadTriageStateDao,
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    threads: List<InboxThreadSummary>,
    nowMillis: Long = System.currentTimeMillis(),
): ThreadTriageRollbackSnapshot {
    if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
    val triageSnapshots =
        updateThreadTriageFlagsInDao(
            dao = threadTriageStateDao,
            threads = threads,
            now = nowMillis,
        ) { existing, now ->
            existing.copy(
                isMuted = true,
                updatedAtMillis = now,
            )
        }
    val metadataSnapshots =
        clearSnoozeMetadataInDao(
            appMetadataDao = appMetadataDao,
            threads = threads,
        )
    val preferenceSnapshots =
        clearSnoozePreferencesInDao(
            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
            threads = threads,
            nowMillis = nowMillis,
            timedOnly = true,
        )
    return ThreadTriageRollbackSnapshot(
        triageStates = triageSnapshots,
        appMetadata = metadataSnapshots,
        notificationPreferences = preferenceSnapshots,
    )
}

@Suppress("LongParameterList")
internal suspend fun clearThreadsSnoozeInDaos(
    appMetadataDao: AppMetadataDao,
    threadTriageStateDao: ThreadTriageStateDao,
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    threads: List<InboxThreadSummary>,
    nowMillis: Long = System.currentTimeMillis(),
): ThreadTriageRollbackSnapshot {
    if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
    val triageSnapshots =
        updateThreadTriageFlagsInDao(
            dao = threadTriageStateDao,
            threads = threads,
            now = nowMillis,
        ) { existing, now ->
            existing.copy(
                isMuted = false,
                updatedAtMillis = now,
            )
        }
    val clearedStores =
        clearStaleSnoozeOnUnmuteInDaos(
            appMetadataDao = appMetadataDao,
            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
            threads = threads,
            nowMillis = nowMillis,
        )
    return clearedStores.copy(triageStates = triageSnapshots)
}

internal suspend fun clearStaleSnoozeOnUnmuteInDaos(
    appMetadataDao: AppMetadataDao,
    conversationNotificationPreferenceDao: ConversationNotificationPreferenceDao,
    threads: List<InboxThreadSummary>,
    nowMillis: Long = System.currentTimeMillis(),
): ThreadTriageRollbackSnapshot {
    if (threads.isEmpty()) return ThreadTriageRollbackSnapshot()
    val metadataSnapshots =
        clearSnoozeMetadataInDao(
            appMetadataDao = appMetadataDao,
            threads = threads,
        )
    val preferenceSnapshots =
        clearSnoozePreferencesInDao(
            conversationNotificationPreferenceDao = conversationNotificationPreferenceDao,
            threads = threads,
            nowMillis = nowMillis,
        )
    return ThreadTriageRollbackSnapshot(
        appMetadata = metadataSnapshots,
        notificationPreferences = preferenceSnapshots,
    )
}
