package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.provider.Settings
import android.telephony.SubscriptionManager
import android.view.accessibility.AccessibilityManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.automirrored.outlined.DriveFileMove
import androidx.compose.material.icons.automirrored.outlined.Forward
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.outlined.Reply
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.AudioFile
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Call
import androidx.compose.material.icons.outlined.ChatBubbleOutline
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContactPage
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MoreHoriz
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.OpenInFull
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material.icons.outlined.Timer
import androidx.compose.material.icons.outlined.Videocam
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.mapSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.common.QuickReplyDefaults
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.ConversationVibrationPattern
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderOptionRow
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.component.DecorativeInitialsCircle
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.DualSimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.JumpToLatestButton
import com.mysmsapp.privatesms.core.designsystem.component.MultiNumberContactPickerDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsDatePickerModal
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsChipFlowRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsPrimaryButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTextFieldDefaults
import com.mysmsapp.privatesms.core.designsystem.component.QuickReplyManagerBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.SampledLocalImageThumbnail
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SensitiveSelectionContainer
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimPermissionRationaleDialog
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.enterToSendKeyEvent
import com.mysmsapp.privatesms.core.designsystem.component.getCachedSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.mergedSemanticGroup
import com.mysmsapp.privatesms.core.designsystem.component.rememberNotificationPermissionGuard
import com.mysmsapp.privatesms.core.designsystem.component.resolveCustomFolderPresentations
import com.mysmsapp.privatesms.core.designsystem.component.shouldShowDualSimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.designsystem.theme.topOnly
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MmsDownloadState
import com.mysmsapp.privatesms.core.model.PhishingBanner
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.RecycleBinRetentionWindow
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.ThreadAutoDeleteWindow
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.computeRemainingSnoozeDelayMillis
import com.mysmsapp.privatesms.core.model.isSnoozeActiveAt
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.DualSimSelectionState
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.custody.SmsSendFailureDetails
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsDecision
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsUiErrorState
import com.mysmsapp.privatesms.core.telephony.mms.carrier.OutgoingSendModeSnapshot
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduStagingStore
import com.mysmsapp.privatesms.core.telephony.mms.takeBestEffortPersistableReadGrants
import com.mysmsapp.privatesms.feature.compose.MMS_SUBJECT_MAX_LENGTH
import com.mysmsapp.privatesms.feature.compose.QuickReplyPersistenceError
import com.mysmsapp.privatesms.feature.compose.SmsSegmentWarningLevel
import com.mysmsapp.privatesms.feature.compose.StagedAttachmentPreviewSection
import com.mysmsapp.privatesms.feature.compose.normalizeMmsSubjectForSend
import com.mysmsapp.privatesms.feature.compose.quickReplyPersistenceErrorRes
import com.mysmsapp.privatesms.feature.compose.resolveSmsSegmentWarningLevel
import com.mysmsapp.privatesms.feature.compose.sanitizeMmsSubjectInput
import com.mysmsapp.privatesms.feature.compose.stripDuplicatedMmsSubjectFromBody
import com.mysmsapp.privatesms.intelligence.extractors.DeterministicOtpExtractor
import com.mysmsapp.privatesms.intelligence.extractors.ReferenceCodeKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.roundToInt
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

enum class ActiveSheetMode {
    NONE,
    MESSAGE_ACTION_BAR,
    MESSAGE_ACTIONS,
    MESSAGE_DETAILS,
    MESSAGE_REACTIONS,
    SELECT_TEXT,
    MOVE_AND_SET_RULE,
    WHY_IS_THIS_HERE,
    GROUP_PARTICIPANTS,
}

data class GroupParticipantUiModel(
    val address: String,
    val displayName: String? = null,
    val photoThumbnailUri: String? = null,
    val isSelf: Boolean = false,
    val subtitle: String? = null,
    val contactLookupKey: String? = null,
) {
    val primaryLabel: String
        get() = if (isSelf) "You" else displayName?.takeIf { it.isNotBlank() } ?: address

    val secondaryLabel: String
        get() = subtitle?.takeIf { it.isNotBlank() } ?: address

    val shortFirstName: String
        get() {
            if (isSelf) return "You"
            val name = displayName?.trim().orEmpty()
            return if (name.isNotEmpty()) {
                name.substringBefore(' ').ifBlank { name }
            } else {
                address
            }
        }

    val initials: String
        get() =
            if (isSelf) {
                "You"
            } else {
                ContactSummary.computeContactInitials(displayName?.takeIf { it.isNotBlank() } ?: address)
            }
}

/**
 * Outbound bubble states rendered in [ConversationMoveRuleScreen].
 * Carrier delivery reports are not requested, so `DELIVERED` is never rendered.
 */
enum class OutboundMessageStatus {
    SENDING,
    SENT,
    FAILED,
}

@Immutable
data class OutboundMessageMeta(
    val providerUri: String,
    val status: OutboundMessageStatus,
    val simLabel: String? = null,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val deliveryReportStatus: SmsDeliveryReportStatus = SmsDeliveryReportStatus.NONE,
    val simIconTint: Int? = null,
    val simSlotIndex: Int? = null,
    val smsFailureDetails: SmsSendFailureDetails? = null,
)

/**
 * MMS media parts and inbound download state metadata associated with a conversation bubble.
 */
@Immutable
data class MmsMessageMeta(
    val mmsId: Long,
    val parts: List<ThreadMmsPart> = emptyList(),
    val downloadState: MmsDownloadState = MmsDownloadState.DOWNLOADED,
    val contentLocation: String? = null,
    val transactionId: String? = null,
    val messageSizeBytes: Long = 0L,
    val subscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val errorState: MmsUiErrorState? = null,
    val simLabel: String? = null,
    val subject: String? = null,
)

internal const val CHAT_FONT_SCALE_MIN = 0.85f
internal const val CHAT_FONT_SCALE_MAX = 1.6f
internal const val CHAT_FONT_SCALE_DEFAULT = 1.0f
internal const val KEY_CHAT_FONT_SCALE = "chat_font_scale"

internal fun sanitizeChatFontScale(scale: Float): Float =
    if (scale.isFinite()) {
        scale.coerceIn(CHAT_FONT_SCALE_MIN, CHAT_FONT_SCALE_MAX)
    } else {
        CHAT_FONT_SCALE_DEFAULT
    }

@Suppress("LongParameterList")
class ConversationActionBridge(
    val onToggleMuteChat: (Boolean) -> Unit,
    val onSelectTimedMuteDuration: ((TimedMuteDurationOption, Long?) -> Unit)? = null,
    val onSelectNotificationMode: (ChatNotificationMode) -> Unit,
    val onSelectVibrationPattern: ((ConversationVibrationPattern) -> Unit)? = null,
    val onSnoozeChat: (ChatSnoozePreset) -> Unit,
    val onClearChatSnooze: () -> Unit,
    val onScheduleRemindMe: (EvaluatedSmsMessage?, RemindMeScheduleRequest) -> Unit,
    val onReportNotSpam: () -> Unit,
    val onEmptySpam: () -> Unit,
    val onSetCustomScheduleEpochMillis: (Long) -> Unit,
    val onEditScheduledMessage: (String, String, Long) -> Unit,
    val onSendScheduledMessageNow: (String) -> Unit,
    val onCancelScheduledMessage: (String) -> Unit,
    val onSelectChatThemeColor: (ChatThemeColor) -> Unit,
    val onSelectChatWallpaper: ((ChatWallpaperConfig) -> Unit)? = null,
    val onSelectChatWallpaperPhoto: ((Uri) -> Unit)? = null,
    val onResetChatWallpaper: (() -> Unit)? = null,
    val onSelectThreadAutoDeleteWindow: ((ThreadAutoDeleteWindow) -> Unit)? = null,
    val onOpenSystemNotificationSettings: (() -> Unit)? = null,
    val onSendQuickReaction: ((EvaluatedSmsMessage, String) -> Unit)? = null,
    val onDismissUnansweredNudge: (() -> Unit)? = null,
    val onSnoozeUnansweredNudge: (() -> Unit)? = null,
    val onRenameGroup: ((String?) -> Unit)? = null,
    val onLoadFullExportMessages: (suspend () -> List<ExportableChatMessage>)? = null,
    val onToggleSubjectField: (() -> Unit)? = null,
    val onSubjectChanged: ((String) -> Unit)? = null,
    val onUndoRemoveSubject: ((String) -> Unit)? = null,
    val onConsumeSubjectRemovalUndoEvent: ((Long) -> Unit)? = null,
    val onForceSmsForLongDraft: (() -> Unit)? = null,
    val onRetryFailedMessageWithSim: ((String, Int) -> Unit)? = null,
    val onStartEditFailedMessage: ((EditingFailedMessageTarget) -> Unit)? = null,
    val onCancelEditFailedMessage: (() -> Unit)? = null,
    val onCancelDelayedSend: (() -> Unit)? = null,
    val onSendDelayedNow: (() -> Unit)? = null,
    val onFlushDelayedSendOnExit: (() -> Unit)? = null,
    val onDeleteGalleryParts: (suspend (List<ThreadMmsPart>) -> GalleryPartDeleteResult)? = null,
    val onContinueThreadSearch: (() -> Unit)? = null,
    val onToggleThreadSearchListView: (() -> Unit)? = null,
    val onSelectThreadSearchResult: ((String) -> Unit)? = null,
    val onSelectThreadSearchSenderFilter: ((ThreadSearchSenderFilter) -> Unit)? = null,
    val onSelectThreadSearchDateRangePreset: ((ThreadSearchDateRangePreset) -> Unit)? = null,
    val onApplyThreadSearchCustomDateRange: ((Long?, Long?) -> Unit)? = null,
    val onClearThreadSearchFilters: (() -> Unit)? = null,
    val onSetQuotedReply: ((QuotedReplyTarget) -> Unit)? = null,
    val onClearQuotedReply: (() -> Unit)? = null,
    val onSelectScheduleRecurrenceRule: ((String?) -> Unit)? = null,
    val onSelectScheduleRecurrenceEndEpochMillis: ((Long?) -> Unit)? = null,
    val onSelectScheduleRecurrenceMaxOccurrences: ((Int?) -> Unit)? = null,
    val onToggleScheduleAskBeforeSending: ((Boolean) -> Unit)? = null,
    val onEditScheduledMessageWithRecurrence: ((String, String, Long, String?, Boolean) -> Unit)? = null,
    val onEditScheduledMessageWithRecurrenceEndRules: (
        (String, String, Long, String?, Boolean, Long?, Int?, Boolean) -> Unit
    )? = null,
    val onEditScheduledMessageWithConfirmation: (
        (String, String, Long, String?, Boolean, Long?, Int?, Boolean, Boolean, Boolean) -> Unit
    )? = null,
    val onTogglePinMessage: ((EvaluatedSmsMessage) -> Unit)? = null,
    val onUnpinMessage: (() -> Unit)? = null,
    val onUnpinPinnedMessageById: ((String) -> Unit)? = null,
    val onUnpinAllPinnedMessages: (() -> Unit)? = null,
    val onUndoUnpinAllPinnedMessages: ((BulkUnpinUndoEvent) -> Unit)? = null,
    val onConsumeBulkUnpinUndoEvent: ((Long) -> Unit)? = null,
    val onJumpToPinnedMessage: (() -> Unit)? = null,
    val onJumpToPinnedMessageById: ((String) -> Unit)? = null,
    val onJumpToDateEpochDay: ((Long) -> Unit)? = null,
    val onDismissDateJumpStatus: (() -> Unit)? = null,
    val onAddQuickReplyTemplate: ((String) -> Unit)? = null,
    val onEditQuickReplyTemplate: ((Int, String) -> Unit)? = null,
    val onDeleteQuickReplyTemplate: ((Int) -> Unit)? = null,
    val onReorderQuickReplyTemplate: ((Int, Int) -> Unit)? = null,
    val onResetQuickReplyTemplates: (() -> Unit)? = null,
    val onRetryQuickReplyMutation: (() -> Unit)? = null,
    val onDismissQuickReplyError: (() -> Unit)? = null,
    val onSelectConversationSignatureOverride: ((ConversationSignatureOverride) -> Unit)? = null,
    val onMarkThreadAsUnread: (suspend () -> MarkThreadUnreadResult)? = null,
    val onToggleThreadArchive: (suspend () -> ToggleThreadArchiveResult)? = null,
    val onViewFailedMessage: (() -> Unit)? = null,
    val onRetryAllFailedMessages: (() -> Unit)? = null,
    val onConfirmSendPromoStop: (() -> Unit)? = null,
    val onConfirmLocalPromoMute: (() -> Unit)? = null,
    val onUndoPromoOptOut: (() -> Unit)? = null,
    val onRetryPromoOptOutPersistence: (() -> Unit)? = null,
    val onDismissPromoOptOutError: (() -> Unit)? = null,
    val onRefreshExpiredSnoozeState: (() -> Unit)? = null,
    val onConversationMovedToVaultOrTrash: (() -> Unit)? = null,
    val onEditStagedPhotoAttachment: (suspend (String, StagedPhotoTransform) -> Boolean)? = null,
)

sealed interface MarkThreadUnreadResult {
    data class MarkedUnread(
        val threadId: Long,
        val senderAddress: String,
        val updatedCount: Int,
    ) : MarkThreadUnreadResult

    data object NoInboundMessages : MarkThreadUnreadResult

    data object MissingSmsRole : MarkThreadUnreadResult

    data object Failed : MarkThreadUnreadResult
}

sealed interface ToggleThreadArchiveResult {
    data class Archived(
        val threadId: Long,
        val senderAddress: String,
    ) : ToggleThreadArchiveResult

    data class Unarchived(
        val threadId: Long,
        val senderAddress: String,
    ) : ToggleThreadArchiveResult

    data object Failed : ToggleThreadArchiveResult
}

@Immutable
data class EditingFailedMessageTarget(
    val messageId: String,
    val providerUri: String,
    val originalBody: String,
)

data class SubjectRemovalUndoEvent(
    val id: Long,
    val removedSubject: String,
)

data class ConversationMoveUiState(
    val threadHeader: TraiHeaderInfo,
    val contactDisplayName: String? = null,
    val contactPhotoUri: String? = null,
    val contactLookupKey: String? = null,
    val hasReadContactsPermission: Boolean = true,
    val dateLabel: String = "Today",
    val messages: List<EvaluatedSmsMessage>,
    val selectedMessageId: String?,
    val activeSheetMode: ActiveSheetMode = ActiveSheetMode.MOVE_AND_SET_RULE,
    val selectedDestination: SmsCategory = SmsCategory.PROMOTIONS,
    val selectedScope: RuleScope = RuleScope.SIMILAR_MESSAGES,
    val customFolders: List<String> = emptyList(),
    val customFolderOptions: List<CustomFolderPresentation> = emptyList(),
    val selectedCustomFolderName: String? = null,
    val showCustomFolderDialog: Boolean = false,
    val highlightedMessageId: String? = null,
    val actionFeedbackMessage: String? = null,
    val outboundMetaByMessageId: Map<String, OutboundMessageMeta> = emptyMap(),
    val mmsMetaByMessageId: Map<String, MmsMessageMeta> = emptyMap(),
    val messageSimLabelByMessageId: Map<String, String> = emptyMap(),
    val messageSubIdByMessageId: Map<String, Int> = emptyMap(),
    val isThreadGalleryOpen: Boolean = false,
    val isThreadGalleryLoading: Boolean = false,
    val isThreadGalleryEnrichingSizes: Boolean = false,
    val threadGalleryContent: ThreadGalleryContent = ThreadGalleryContent(),
    val starredMessageIds: Set<String> = emptySet(),
    val replyDraft: String = "",
    val replySubject: String = "",
    val activeQuotedReply: QuotedReplyTarget? = null,
    val editingFailedMessage: EditingFailedMessageTarget? = null,
    val isSubjectFieldVisible: Boolean = false,
    val subjectRemovalUndoEvent: SubjectRemovalUndoEvent? = null,
    val bulkUnpinUndoEvent: BulkUnpinUndoEvent? = null,
    val outgoingSendMode: OutgoingSendModeSnapshot = OutgoingSendModeSnapshot(),
    val forceSmsForLongDraft: Boolean = false,
    val isDraftSaved: Boolean = false,
    val pendingAttachments: List<DraftMmsAttachment> = emptyList(),
    val mmsBudget: MmsDraftBudgetState? = null,
    val mmsStatusMessage: String? = null,
    val canRetryReplySend: Boolean = false,
    val availableSims: List<ActiveSimSlot> = emptyList(),
    val selectedSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val hasReadPhoneStatePermission: Boolean = false,
    val showSimPermissionRationale: Boolean = false,
    val askSimEveryTimeEnabled: Boolean = false,
    val isSendingReply: Boolean = false,
    val smsSendDelaySeconds: Int = 0,
    val enterKeySendsMessage: Boolean = false,
    val doubleTapMessageAction: ConversationDoubleTapAction = ConversationDoubleTapAction.DEFAULT,
    val pendingDelayedSend: PendingDelayedSmsSend? = null,
    val isSmsRoleHeld: Boolean = true,
    val showScheduleSheet: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val selectedSchedulePreset: ScheduleSendPreset = ScheduleSendPreset.TOMORROW_MORNING,
    val selectedScheduleRecurrenceRule: String? = null,
    val selectedScheduleRecurrenceEndEpochMillis: Long? = null,
    val selectedScheduleRecurrenceMaxOccurrences: Int? = null,
    val scheduleAskBeforeSending: Boolean = false,
    val customScheduledEpochMillis: Long? = null,
    val scheduleValidationError: String? = null,
    val scheduleConfirmationMessage: String? = null,
    val hasMoreOlderMessages: Boolean = false,
    val hasInboundMessagesInHistory: Boolean? = null,
    val isLoadingOlderMessages: Boolean = false,
    val isInitialLoading: Boolean = false,
    val isGroupMmsThread: Boolean = false,
    val groupParticipants: List<GroupParticipantUiModel> = emptyList(),
    val senderDisplayNamesByAddress: Map<String, String> = emptyMap(),
    val isGroupMmsSupportedByCarrier: Boolean = true,
    val isThreadSearchOpen: Boolean = false,
    val threadSearchQuery: String = "",
    val threadSearchMatchIds: List<String> = emptyList(),
    val threadSearchResults: List<ThreadSearchResultItem> = emptyList(),
    val activeThreadSearchMatchIndex: Int = -1,
    val isSearchingThreadHistory: Boolean = false,
    val isThreadSearchTruncated: Boolean = false,
    val isThreadSearchJumpCapped: Boolean = false,
    val isThreadSearchListView: Boolean = false,
    val threadSearchFilter: ThreadSearchFilterState = ThreadSearchFilterState(),
    val selectedMessageIds: Set<String> = emptySet(),
    val pendingUndoAction: ConversationUndoAction? = null,
    val globalSignature: String = "",
    val perSimSignatures: Map<Int, String> = emptyMap(),
    val isSignatureEnabled: Boolean = true,
    val isSignatureHiddenForSession: Boolean = false,
    val conversationSignatureOverride: ConversationSignatureOverride = ConversationSignatureOverride.Inherit,
    val quickReplyTemplates: List<String> = QuickReplyDefaults.DEFAULT_TEMPLATES,
    val quickReplyErrorEvent: QuickReplyPersistenceError? = null,
    val simpleCharactersEnabled: Boolean = false,
    val chatFontScale: Float = 1.0f,
    val isMarkedNotSpam: Boolean = false,
    val snoozedUntilEpochMillis: Long? = null,
    val isSpamThread: Boolean = false,
    val pendingScheduledMessages: List<InlineScheduledMessageUiModel> = emptyList(),
    val isChatMuted: Boolean = false,
    val chatNotificationMode: ChatNotificationMode = ChatNotificationMode.DEFAULT,
    val chatVibrationPattern: ConversationVibrationPattern = ConversationVibrationPattern.DEFAULT,
    val firstUnreadMessageId: String? = null,
    val unreadMessageCount: Int = 0,
    val threadId: Long = -1L,
    val chatThemeColor: ChatThemeColor = ChatThemeColor.DEFAULT,
    val chatWallpaper: ChatWallpaperConfig = ChatWallpaperConfig.DEFAULT,
    val isImportingWallpaperPhoto: Boolean = false,
    val threadAutoDeleteWindow: ThreadAutoDeleteWindow = ThreadAutoDeleteWindow.OFF,
    val recycleBinRetentionWindow: RecycleBinRetentionWindow = RecycleBinRetentionWindow.DAYS_30,
    val showIphoneReactionsAsEmoji: Boolean = true,
    val recentReactionEmojis: List<String> = emptyList(),
    val activeUnansweredNudge: UnansweredNudgeResult? = null,
    val customGroupName: String? = null,
    val isVaultOwnedThread: Boolean = false,
    val isChatArchived: Boolean = false,
    val pinnedMessages: List<PinnedConversationMessageUiModel> = emptyList(),
    val activePinnedMessageIndex: Int = 0,
    val dateJumpStatusMessage: String? = null,
    val isDateJumpLoadCapped: Boolean = false,
    val highlightJumpNonce: Int = 0,
    val failedSendSummary: FailedSendSummaryUiState = FailedSendSummaryUiState(),
    val promoOptOutRecord: PromoOptOutRecord? = null,
    val promoOptOutErrorMessage: String? = null,
    val actionBridge: ConversationActionBridge? = null,
) {
    val activeSignature: String?
        get() =
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = isSignatureEnabled,
                globalSignature = globalSignature,
                perSimSignatures = perSimSignatures,
                selectedSubscriptionId = selectedSubscriptionId,
                conversationOverride = conversationSignatureOverride,
                isSignatureHiddenForSession = isSignatureHiddenForSession,
            )

    val selectedCount: Int
        get() = selectedMessageIds.size

    val pinnedMessage: PinnedConversationMessageUiModel?
        get() = pinnedMessages.getOrNull(activePinnedMessageIndex) ?: pinnedMessages.firstOrNull()

    fun canMarkThreadAsUnread(): Boolean {
        if (!isSmsRoleHeld || isVaultOwnedThread || messages.isEmpty()) return false
        val hasLoadedInboundMessage = messages.any { it.sms.messageId !in outboundMetaByMessageId }
        return hasLoadedInboundMessage || (hasMoreOlderMessages && hasInboundMessagesInHistory != false)
    }

    val groupTotalPeopleCount: Int
        get() = if (isGroupMmsThread) groupParticipants.size + 1 else 0

    val headerDisplayTitle: String
        get() =
            if (isGroupMmsThread) {
                customGroupName?.trim()?.takeIf { it.isNotEmpty() }
                    ?: if (groupParticipants.isNotEmpty()) {
                        formatGroupParticipantTitle(groupParticipants, groupTotalPeopleCount)
                    } else {
                        contactDisplayName?.takeIf { it.isNotBlank() } ?: threadHeader.rawSender
                    }
            } else {
                contactDisplayName?.takeIf { it.isNotBlank() } ?: threadHeader.rawSender
            }

    val headerDisplaySubtitle: String
        get() {
            if (isGroupMmsThread) {
                return "$groupTotalPeopleCount people · Group MMS · Tap for details"
            }
            val resolvedName = contactDisplayName?.trim().orEmpty()
            return if (resolvedName.isNotEmpty() && !resolvedName.equals(threadHeader.rawSender, ignoreCase = true)) {
                threadHeader.rawSender
            } else {
                threadHeader.displaySubtitle
            }
        }

    val selectedItem: EvaluatedSmsMessage? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        val targetId = selectedMessageId
        val last = messages.lastOrNull()
        if (targetId == null || last?.sms?.messageId == targetId) {
            last
        } else {
            messages.firstOrNull { it.sms.messageId == targetId } ?: last
        }
    }

    private val dualSimSelectionState: DualSimSelectionState by lazy(LazyThreadSafetyMode.PUBLICATION) {
        DualSimSelectionState(
            availableSims = availableSims,
            selectedSubscriptionId = selectedSubscriptionId,
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
            showSimPermissionRationale = showSimPermissionRationale,
        )
    }

    fun toDualSimSelectionState(): DualSimSelectionState = dualSimSelectionState

    val selectedSim: ActiveSimSlot? by lazy(LazyThreadSafetyMode.PUBLICATION) {
        dualSimSelectionState.selectedSim
    }

    val selectedSimChipLabel: String by lazy(LazyThreadSafetyMode.PUBLICATION) {
        dualSimSelectionState.selectedSimChipLabel
    }
}

private fun formatGroupParticipantTitle(
    participants: List<GroupParticipantUiModel>,
    totalPeopleCount: Int,
): String {
    val first = participants[0].shortFirstName
    if (participants.size == 1) return first
    val second = participants[1].shortFirstName
    val remainingCount = (totalPeopleCount - 2).coerceAtLeast(0)
    return if (participants.size >= 3 && remainingCount > 0) {
        "$first, $second +$remainingCount"
    } else {
        "$first, $second"
    }
}

@Composable
@Suppress("CyclomaticComplexMethod")
fun ConversationMoveRuleScreen(
    state: ConversationMoveUiState,
    onBackClick: () -> Unit = {},
    onSelectMessage: (String) -> Unit = {},
    onSelectDestination: (SmsCategory) -> Unit = {},
    onSelectScope: (RuleScope) -> Unit = {},
    onApplyScopedMove: () -> Unit = {},
    onJustThisMessageClick: () -> Unit = {},
    onOpenWhyIsThisHere: () -> Unit = {},
    onEditRuleFromWhySheet: () -> Unit = {},
    onDeleteActiveRule: (String) -> Unit = {},
    onDismissSheet: () -> Unit = {},
    onReplyDraftChanged: (String) -> Unit = {},
    onSendReply: () -> Unit = {},
    onOpenScheduleSheet: () -> Unit = {},
    onDismissScheduleSheet: () -> Unit = {},
    onSelectSchedulePreset: (ScheduleSendPreset) -> Unit = {},
    onAdjustCustomSchedule: (Long, Long) -> Unit = { _, _ -> },
    onConfirmScheduleReply: () -> Unit = {},
    onDismissScheduleConfirmation: () -> Unit = {},
    onOpenSchedulerClick: () -> Unit = {},
    onRetryFailedMessage: (String) -> Unit = {},
    onRetryMmsDownload: (Long) -> Unit = {},
    onAttachClick: () -> Unit = {},
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachContactClick: (() -> Unit)? = null,
    onInsertContactTextClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onAddAttachments: ((List<Uri>) -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit = {},
    openAttachmentInputStream: ((String) -> InputStream?)? = null,
    onDismissMmsStatus: () -> Unit = {},
    onReportMmsStatus: (String) -> Unit = {},
    onLaunchMmsMedia: ((ThreadMmsPart, MmsMediaAction) -> Unit)? = null,
    onSelectSim: (Int) -> Unit = {},
    onRequestSimPermissionRationale: () -> Unit = {},
    onConfirmSimPermissionRequest: () -> Unit = {},
    onDismissSimPermissionRationale: () -> Unit = {},
    onLockConversationToVault: () -> Unit = {},
    onMoveConversationToTrash: () -> Unit = {},
    onLongPressMessage: (String) -> Unit = {},
    onCopyOtp: (String) -> Unit = {},
    onCopyMessage: (String) -> Unit = {},
    onForwardMessage: (EvaluatedSmsMessage) -> Unit = {},
    onToggleStarMessage: (String) -> Unit = {},
    onDeleteMessage: (EvaluatedSmsMessage) -> Unit = {},
    onMoveSelectedMessage: () -> Unit = {},
    onOpenMoveAndSetRuleFromActions: () -> Unit = {},
    onBlockSender: () -> Unit = {},
    onReportSpam1909: () -> Unit = {},
    onSelectCustomFolder: (String) -> Unit = {},
    onDismissCustomFolderDialog: () -> Unit = {},
    onDismissActionFeedback: () -> Unit = {},
    onLoadOlderMessages: () -> Unit = {},
    onOpenGroupParticipants: (() -> Unit)? = null,
    onMessageParticipant: ((GroupParticipantUiModel) -> Unit)? = null,
    onAddPeopleToGroup: ((List<String>) -> Unit)? = null,
    replyDraftStateFlow: StateFlow<ConversationReplyDraftState>? = null,
    onCallSender: ((String) -> Unit)? = null,
    onOpenOrAddContact: ((String, String?) -> Unit)? = null,
    onOpenUrl: ((String) -> Unit)? = null,
    onDialPhone: ((String) -> Unit)? = null,
    onSendEmail: ((String) -> Unit)? = null,
    onShowActionFeedback: ((String) -> Unit)? = null,
    onOpenThreadSearch: (() -> Unit)? = null,
    onCloseThreadSearch: (() -> Unit)? = null,
    onThreadSearchQueryChange: ((String) -> Unit)? = null,
    onNavigateToPreviousThreadMatch: (() -> Unit)? = null,
    onNavigateToNextThreadMatch: (() -> Unit)? = null,
    onUndoDeleteMessage: ((EvaluatedSmsMessage) -> Unit)? = null,
    onBlockSenderAddress: ((String) -> Unit)? = null,
    onReportSpam1909Address: ((String) -> Unit)? = null,
    onToggleMessageSelection: ((String) -> Unit)? = null,
    onSelectAllMessages: (() -> Unit)? = null,
    onClearMessageSelection: (() -> Unit)? = null,
    onBatchToggleStarSelected: (() -> Unit)? = null,
    onBatchDeleteSelected: (() -> Unit)? = null,
    onUndoLastAction: (() -> Unit)? = null,
    onDismissPendingUndo: (() -> Unit)? = null,
    onInsertQuickReplyTemplate: ((String) -> Unit)? = null,
    onVoiceTypingClick: (() -> Unit)? = null,
    onVoiceTypingResult: ((String) -> Unit)? = null,
    onToggleSignatureEnabled: ((Boolean) -> Unit)? = null,
    onForwardMessageWithAttachments: ((EvaluatedSmsMessage, List<String>) -> Unit)? = null,
    onLockConversationToVaultResult: (suspend () -> Result<Unit>)? = null,
    onEnterSelectionMode: (() -> Unit)? = null,
    smartRepliesEnabled: Boolean = true,
    smartReplyProvider: ((List<EvaluatedSmsMessage>) -> List<String>)? = null,
    onOpenMessageDetails: (() -> Unit)? = null,
    onOpenThreadGallery: (() -> Unit)? = null,
    onCloseThreadGallery: (() -> Unit)? = null,
    onJumpToMessageFromGallery: ((String) -> Unit)? = null,
    onToggleSimpleCharacters: ((Boolean) -> Unit)? = null,
    chatFontScale: Float = state.chatFontScale,
    pinchToZoomEnabled: Boolean = true,
    onChatFontScaleChanged: ((Float) -> Unit)? = null,
    onReportNotSpam: (() -> Unit)? = null,
    onSnoozeChat: ((ChatSnoozePreset) -> Unit)? = null,
    onClearChatSnooze: (() -> Unit)? = null,
    onScheduleRemindMe: ((EvaluatedSmsMessage?, RemindMeScheduleRequest) -> Unit)? = null,
    onEmptySpam: (() -> Unit)? = null,
    onSetCustomScheduleEpochMillis: ((Long) -> Unit)? = null,
    onSelectScheduleRecurrenceRule: ((String?) -> Unit)? = null,
    onEditScheduledMessage: ((String, String, Long) -> Unit)? = null,
    onEditScheduledMessageWithRecurrence: ((String, String, Long, String?, Boolean) -> Unit)? = null,
    onSendScheduledMessageNow: ((String) -> Unit)? = null,
    onCancelScheduledMessage: ((String) -> Unit)? = null,
    onToggleMuteChat: ((Boolean) -> Unit)? = null,
    onSelectTimedMuteDuration: ((TimedMuteDurationOption, Long?) -> Unit)? = null,
    onSelectNotificationMode: ((ChatNotificationMode) -> Unit)? = null,
    onSelectVibrationPattern: ((ConversationVibrationPattern) -> Unit)? = null,
    onOpenSystemNotificationSettings: (() -> Unit)? = null,
    onExportChat: (() -> Unit)? = null,
    onSelectChatThemeColor: ((ChatThemeColor) -> Unit)? = null,
    onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
    onThreadMarkedUnread: ((MarkThreadUnreadResult.MarkedUnread) -> Unit)? = null,
    onThreadArchived: ((ToggleThreadArchiveResult.Archived) -> Unit)? = null,
    onAddToHomeScreen: (() -> Unit)? = null,
    remindMeNowProvider: () -> Long = System::currentTimeMillis,
    scheduleNowProvider: () -> Long = System::currentTimeMillis,
    snoozeNowProvider: () -> Long = System::currentTimeMillis,
    isSessionLocked: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val subjectUndoAccessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(state.subjectRemovalUndoEvent?.id) {
        val undoEvent = state.subjectRemovalUndoEvent ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = subjectUndoAccessibilityManager,
                message = resources.getString(R.string.inbox_subject_removed_snackbar),
                actionLabel = resources.getString(R.string.inbox_action_undo),
            )
        if (result == SnackbarResult.ActionPerformed) {
            state.actionBridge?.onUndoRemoveSubject?.invoke(undoEvent.removedSubject)
        } else {
            state.actionBridge?.onConsumeSubjectRemovalUndoEvent?.invoke(undoEvent.id)
        }
    }
    LaunchedEffect(state.quickReplyErrorEvent?.id) {
        val errorEvent = state.quickReplyErrorEvent ?: return@LaunchedEffect
        val retryAction = state.actionBridge?.onRetryQuickReplyMutation
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = subjectUndoAccessibilityManager,
                message = resources.getString(quickReplyPersistenceErrorRes(errorEvent.operation)),
                actionLabel =
                    if (retryAction != null) {
                        resources.getString(DesignSystemR.string.quick_reply_manager_retry_cta)
                    } else {
                        null
                    },
            )
        if (result == SnackbarResult.ActionPerformed) {
            retryAction?.invoke()
        }
    }
    val selectedItem = remember(state.messages, state.selectedMessageId) { state.selectedItem }
    val threadKey = state.threadHeader.rawSender
    val transientState = rememberConversationTransientUiState(state)
    var viewerPhotoSession by remember { mutableStateOf<Pair<List<ThreadMmsPart>, Int>?>(null) }
    var pendingDeleteMessageId by transientState.pendingDeleteMessageIdState
    val pendingDeleteMessage =
        remember(pendingDeleteMessageId, state.messages) {
            pendingDeleteMessageId?.let { id -> state.messages.firstOrNull { it.sms.messageId == id } }
        }
    var showBatchDeleteDialog by transientState.showBatchDeleteDialogState
    var showLockToVaultDialog by transientState.showLockToVaultDialogState
    var localSelectedMessageIds by transientState.localSelectedMessageIdsState
    var localPendingUndoAction by remember(threadKey) { mutableStateOf<ConversationUndoAction?>(null) }
    var pendingLegacySavePart by remember { mutableStateOf<ThreadMmsPart?>(null) }
    var pendingLegacyBatchExportUriDeferred by remember { mutableStateOf<CompletableDeferred<Uri?>?>(null) }
    var localMediaError by remember(state.mmsStatusMessage) { mutableStateOf<String?>(null) }
    var localActionFeedback by remember(state.actionFeedbackMessage) { mutableStateOf<String?>(null) }
    var isMarkingThreadUnread by remember(threadKey) { mutableStateOf(false) }
    var isTogglingThreadArchive by remember(threadKey) { mutableStateOf(false) }
    var pendingUrlSafetyAssessment by remember { mutableStateOf<UrlSafetyAssessment?>(null) }
    var pendingUrlSafetyConfirmAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showLocalGroupParticipantsSheet by transientState.showLocalGroupParticipantsSheetState
    var showLocalMessageDetailsSheet by transientState.showLocalMessageDetailsSheetState
    var showLocalSelectTextSheet by transientState.showLocalSelectTextSheetState
    var showLocalThreadGallery by transientState.showLocalThreadGalleryState
    var showTextSizeControlBar by transientState.showTextSizeControlBarState
    var showChatSnoozeSheet by transientState.showChatSnoozeSheetState
    var localSnoozedUntilEpochMillis by transientState.localSnoozedUntilEpochMillisState
    var showNotificationSettingsSheet by transientState.showNotificationSettingsSheetState
    var showChatThemePickerSheet by transientState.showChatThemePickerSheetState
    var localChatThemeColor by transientState.localChatThemeColorState
    var showAutoDeleteTimerSheet by transientState.showAutoDeleteTimerSheetState
    var localAutoDeleteWindow by transientState.localAutoDeleteWindowState
    var localChatMuted by transientState.localChatMutedState
    var localChatNotificationMode by transientState.localChatNotificationModeState
    var localChatVibrationPattern by transientState.localChatVibrationPatternState
    var editingScheduledMessageUuid by transientState.editingScheduledMessageUuidState
    val editingScheduledMessage =
        remember(editingScheduledMessageUuid, state.pendingScheduledMessages) {
            editingScheduledMessageUuid?.let { uuid ->
                state.pendingScheduledMessages.firstOrNull { it.scheduleUuid == uuid }
            }
        }
    var pendingInlineScheduledActionUuid by transientState.pendingInlineScheduledActionUuidState
    var pendingInlineScheduledActionType by transientState.pendingInlineScheduledActionTypeState
    LaunchedEffect(isSessionLocked) {
        if (isSessionLocked) {
            pendingInlineScheduledActionUuid = null
            pendingInlineScheduledActionType = null
        }
    }
    var showRemindMeSheet by transientState.showRemindMeSheetState
    var remindMeTargetMessageId by transientState.remindMeTargetMessageIdState
    val remindMeTargetMessage =
        remember(remindMeTargetMessageId, state.messages) {
            remindMeTargetMessageId?.let { id -> state.messages.firstOrNull { it.sms.messageId == id } }
        }
    var remindMeBlockedFormattedTime by transientState.remindMeBlockedFormattedTimeState
    var remindMeValidationNowMillis by transientState.remindMeValidationNowMillisState
    var localDismissedPhishingBanner by transientState.localDismissedPhishingBannerState
    var localDismissedUnknownSenderBanner by transientState.localDismissedUnknownSenderBannerState
    var showEmptySpamDialog by transientState.showEmptySpamDialogState
    var localReactionDetailMessageId by transientState.localReactionDetailMessageIdState
    var localDismissedNudgeMessageId by transientState.localDismissedNudgeMessageIdState
    var showGroupRenameDialog by transientState.showGroupRenameDialogState
    var localCustomGroupName by transientState.localCustomGroupNameState
    var hasLocalCustomGroupNameOverride by transientState.hasLocalCustomGroupNameOverrideState
    val accessibilityManager = LocalAccessibilityManager.current
    var localGalleryHighlightedMessageId by transientState.localGalleryHighlightedMessageIdState
    var localDateHighlightedMessageId by transientState.localDateHighlightedMessageIdState
    var localDateJumpStatusMessage by remember(threadKey) { mutableStateOf<String?>(null) }
    var showJumpToDatePicker by transientState.showJumpToDatePickerState
    var highlightJumpNonce by remember(threadKey) { mutableIntStateOf(0) }
    var localQuotedReplyMessageId by transientState.localQuotedReplyMessageIdState
    var expandedMetadataMessageId by transientState.expandedMetadataMessageIdState

    val effectiveMmsStatusMessage = state.mmsStatusMessage ?: localMediaError
    val effectiveActionFeedback = state.actionFeedbackMessage ?: localActionFeedback
    val reportActionFeedback: (String) -> Unit = { message ->
        if (onShowActionFeedback != null) {
            onShowActionFeedback(message)
        } else {
            localActionFeedback = message
        }
    }
    val dateJumpNoMessagesText = stringResource(R.string.inbox_date_jump_no_messages)
    val pinnedController =
        rememberConversationPinnedMessagesController(
            state = state,
            onDismissSheet = onDismissSheet,
            reportActionFeedback = reportActionFeedback,
            onLocalJumpToMessage = { targetId ->
                localGalleryHighlightedMessageId = null
                localDateHighlightedMessageId = targetId
                highlightJumpNonce += 1
            },
            snackbarHostState = snackbarHostState,
        )
    val effectivePinnedMessages = pinnedController.effectivePinnedMessages
    val effectivePinnedMessage = pinnedController.effectivePinnedMessage
    val effectiveDateJumpStatusMessage = state.dateJumpStatusMessage ?: localDateJumpStatusMessage
    val effectiveHighlightJumpNonce = highlightJumpNonce + state.highlightJumpNonce

    val searchController =
        rememberThreadSearchScreenController(
            state = state,
            onOpenThreadSearch = onOpenThreadSearch,
            onCloseThreadSearch = onCloseThreadSearch,
            onThreadSearchQueryChange = onThreadSearchQueryChange,
            onNavigateToPreviousThreadMatch = onNavigateToPreviousThreadMatch,
            onNavigateToNextThreadMatch = onNavigateToNextThreadMatch,
            onIncrementHighlightJumpNonce = { highlightJumpNonce += 1 },
        )
    val effectiveHighlightedMessageId =
        when {
            localDateHighlightedMessageId != null -> localDateHighlightedMessageId
            searchController.isOpen && searchController.query.isNotBlank() ->
                if (searchController.useExternal) {
                    state.highlightedMessageId
                } else {
                    searchController.matchIds.getOrNull(searchController.activeMatchIndex)
                }
            localGalleryHighlightedMessageId != null -> localGalleryHighlightedMessageId
            else -> state.highlightedMessageId
        }

    val handleTogglePinMessage: (EvaluatedSmsMessage) -> Unit = pinnedController::togglePinMessage
    val handleJumpToDateEpochDay: (Long) -> Unit = { epochDay ->
        val bridgeDateJump = state.actionBridge?.onJumpToDateEpochDay
        if (bridgeDateJump != null) {
            bridgeDateJump(epochDay)
        } else {
            val matchedId = resolveMessageIdForDateJump(state.messages, epochDay)
            if (matchedId != null) {
                localGalleryHighlightedMessageId = null
                localDateHighlightedMessageId = matchedId
                localDateJumpStatusMessage = null
                highlightJumpNonce += 1
            } else {
                localDateJumpStatusMessage = dateJumpNoMessagesText
            }
        }
    }
    val handleDismissDateJumpStatus: () -> Unit = {
        val bridgeDismiss = state.actionBridge?.onDismissDateJumpStatus
        if (bridgeDismiss != null) {
            bridgeDismiss()
        } else {
            localDateJumpStatusMessage = null
        }
    }

    val isSavedContact = !state.contactDisplayName.isNullOrBlank() || !state.contactLookupKey.isNullOrBlank()
    val canDirectPhoneAction =
        !state.isGroupMmsThread && AndroidContactsResolver.isPhoneLookupCandidate(state.threadHeader.rawSender)
    val activePhishingBanner =
        remember(state.messages) {
            state.messages.firstNotNullOfOrNull { it.decision.phishingBanner }
        }
    val performCallSender: (String) -> Unit = { number ->
        if (onCallSender != null) {
            onCallSender(number)
        } else {
            launchDialerIntent(context, number)?.let(reportActionFeedback)
        }
    }
    val handleCallSender: () -> Unit = {
        val number = state.threadHeader.rawSender
        if (activePhishingBanner != null || state.isSpamThread) {
            val assessment =
                ConversationLinkDetector.assessLinkSafety(
                    target = number,
                    kind = DetectedLinkKind.PHONE,
                    isSavedContact = isSavedContact,
                    isOtpMessage = false,
                    hasPhishingBanner = activePhishingBanner != null,
                    isSpamThread = state.isSpamThread,
                )
            pendingUrlSafetyAssessment = assessment
            pendingUrlSafetyConfirmAction = { performCallSender(assessment.normalizedUrl) }
        } else {
            performCallSender(number)
        }
    }
    val handleOpenOrAddContact: () -> Unit = {
        val number = state.threadHeader.rawSender
        val lookupKey = state.contactLookupKey
        if (onOpenOrAddContact != null) {
            onOpenOrAddContact(number, lookupKey)
        } else {
            launchOpenOrAddContactIntent(context, number, lookupKey)?.let(reportActionFeedback)
        }
    }
    val handleOpenUrl: (String) -> Unit = { url ->
        if (onOpenUrl != null) {
            onOpenUrl(url)
        } else {
            launchOpenUrlIntent(context, url)?.let(reportActionFeedback)
        }
    }
    val handleDialPhone: (String) -> Unit = { phone ->
        if (onDialPhone != null) {
            onDialPhone(phone)
        } else {
            launchDialerIntent(context, phone)?.let(reportActionFeedback)
        }
    }
    val handleSendEmail: (String) -> Unit = { email ->
        if (onSendEmail != null) {
            onSendEmail(email)
        } else {
            launchSendEmailIntent(context, email)?.let(reportActionFeedback)
        }
    }
    val handleAddToCalendar: (ExtractedCalendarEvent) -> Unit = { event ->
        launchAddToCalendarIntent(context, event)?.let(reportActionFeedback)
    }
    val handleOpenInMaps: (String) -> Unit = { addressQuery ->
        launchOpenInMapsIntent(context, addressQuery)?.let(reportActionFeedback)
    }
    val handleBubbleUrlClick: (String, Boolean) -> Unit = { url, isOtpMessage ->
        val assessment =
            ConversationLinkDetector.assessLinkSafety(
                target = url,
                kind = DetectedLinkKind.URL,
                isSavedContact = isSavedContact,
                isOtpMessage = isOtpMessage,
                hasPhishingBanner = activePhishingBanner != null,
                isSpamThread = state.isSpamThread,
            )
        if (assessment.requiresConfirmation) {
            pendingUrlSafetyAssessment = assessment
            pendingUrlSafetyConfirmAction = { handleOpenUrl(assessment.normalizedUrl) }
        } else {
            handleOpenUrl(assessment.normalizedUrl)
        }
    }
    val handleBubblePhoneClick: (String, Boolean) -> Unit = { phone, isOtpMessage ->
        val assessment =
            ConversationLinkDetector.assessLinkSafety(
                target = phone,
                kind = DetectedLinkKind.PHONE,
                isSavedContact = isSavedContact,
                isOtpMessage = isOtpMessage,
                hasPhishingBanner = activePhishingBanner != null,
                isSpamThread = state.isSpamThread,
            )
        if (assessment.requiresConfirmation) {
            pendingUrlSafetyAssessment = assessment
            pendingUrlSafetyConfirmAction = { handleDialPhone(assessment.normalizedUrl) }
        } else {
            handleDialPhone(assessment.normalizedUrl)
        }
    }
    val handleBubbleEmailClick: (String, Boolean) -> Unit = { email, isOtpMessage ->
        val assessment =
            ConversationLinkDetector.assessLinkSafety(
                target = email,
                kind = DetectedLinkKind.EMAIL,
                isSavedContact = isSavedContact,
                isOtpMessage = isOtpMessage,
                hasPhishingBanner = activePhishingBanner != null,
                isSpamThread = state.isSpamThread,
            )
        if (assessment.requiresConfirmation) {
            pendingUrlSafetyAssessment = assessment
            pendingUrlSafetyConfirmAction = { handleSendEmail(assessment.normalizedUrl) }
        } else {
            handleSendEmail(assessment.normalizedUrl)
        }
    }

    val handleOpenGroupParticipants: () -> Unit = {
        if (onOpenGroupParticipants != null) {
            onOpenGroupParticipants()
        } else {
            showLocalGroupParticipantsSheet = true
        }
    }
    val handleOpenMessageDetails: () -> Unit = {
        if (onOpenMessageDetails != null) {
            onOpenMessageDetails()
        } else {
            showLocalMessageDetailsSheet = true
        }
    }
    val handleOpenSelectText: () -> Unit = {
        showLocalSelectTextSheet = true
    }
    val trashMovedSnackbarText = stringResource(R.string.inbox_trash_message_moved_snackbar)
    val markedNotSpamFeedbackText = stringResource(R.string.inbox_feedback_marked_not_spam)
    val unsnoozedFeedbackText = stringResource(R.string.inbox_feedback_unsnoozed)
    val spamClearedFeedbackText = stringResource(R.string.inbox_feedback_spam_cleared)
    val chatMutedFeedbackText = stringResource(R.string.inbox_feedback_chat_muted)
    val chatUnmutedFeedbackText = stringResource(R.string.inbox_feedback_chat_unmuted)
    val notifModeUpdatedFeedbackText = stringResource(R.string.inbox_feedback_notif_mode_updated)
    val vibrationUpdatedFeedbackText = stringResource(R.string.inbox_feedback_vibration_updated)
    val chatThemeUpdatedFeedbackText = stringResource(R.string.inbox_feedback_chat_theme_updated)
    val linkCopiedFeedbackText = stringResource(R.string.inbox_feedback_link_copied)
    val attachmentFallbackLabel = stringResource(R.string.inbox_feedback_attachment_fallback)
    val bridge = state.actionBridge
    val resolvedOnToggleMuteChat = onToggleMuteChat ?: bridge?.onToggleMuteChat
    val resolvedOnSelectTimedMuteDuration = onSelectTimedMuteDuration ?: bridge?.onSelectTimedMuteDuration
    val resolvedOnSelectNotificationMode = onSelectNotificationMode ?: bridge?.onSelectNotificationMode
    val resolvedOnSelectVibrationPattern = onSelectVibrationPattern ?: bridge?.onSelectVibrationPattern
    val resolvedOnReportNotSpam = onReportNotSpam ?: bridge?.onReportNotSpam
    val resolvedOnSnoozeChat = onSnoozeChat ?: bridge?.onSnoozeChat
    val resolvedOnClearChatSnooze = onClearChatSnooze ?: bridge?.onClearChatSnooze
    val resolvedOnScheduleRemindMe = onScheduleRemindMe ?: bridge?.onScheduleRemindMe
    val resolvedOnEmptySpam = onEmptySpam ?: bridge?.onEmptySpam
    val resolvedOnSetCustomScheduleEpochMillis =
        onSetCustomScheduleEpochMillis ?: bridge?.onSetCustomScheduleEpochMillis
    val resolvedOnSelectScheduleRecurrenceRule =
        onSelectScheduleRecurrenceRule ?: bridge?.onSelectScheduleRecurrenceRule
    val resolvedOnSelectScheduleRecurrenceEndEpochMillis =
        bridge?.onSelectScheduleRecurrenceEndEpochMillis
    val resolvedOnSelectScheduleRecurrenceMaxOccurrences =
        bridge?.onSelectScheduleRecurrenceMaxOccurrences
    val resolvedOnToggleScheduleAskBeforeSending =
        bridge?.onToggleScheduleAskBeforeSending
    val resolvedOnEditScheduledMessage = onEditScheduledMessage ?: bridge?.onEditScheduledMessage
    val resolvedOnEditScheduledMessageWithRecurrence =
        onEditScheduledMessageWithRecurrence ?: bridge?.onEditScheduledMessageWithRecurrence
    val resolvedOnEditScheduledMessageWithRecurrenceEndRules =
        bridge?.onEditScheduledMessageWithRecurrenceEndRules
    val resolvedOnEditScheduledMessageWithConfirmation =
        bridge?.onEditScheduledMessageWithConfirmation
    val resolvedOnSendScheduledMessageNow = onSendScheduledMessageNow ?: bridge?.onSendScheduledMessageNow
    val resolvedOnCancelScheduledMessage = onCancelScheduledMessage ?: bridge?.onCancelScheduledMessage
    val resolvedOnOpenSystemNotificationSettings =
        onOpenSystemNotificationSettings ?: bridge?.onOpenSystemNotificationSettings
    val resolvedOnSelectChatThemeColor = onSelectChatThemeColor ?: bridge?.onSelectChatThemeColor
    val notificationPermissionGuard =
        rememberNotificationPermissionGuard(
            onRequestPermission = onRequestNotificationPermission,
            onOpenSettings = resolvedOnOpenSystemNotificationSettings,
        )
    val remindMeBlockedMessage =
        remindMeBlockedFormattedTime?.let { formatted ->
            stringResource(R.string.inbox_feedback_reminder_saved_notifications_blocked_format, formatted)
        }
    LaunchedEffect(notificationPermissionGuard.canPostNotifications) {
        if (notificationPermissionGuard.canPostNotifications) {
            if (remindMeBlockedMessage != null) {
                if (localActionFeedback == remindMeBlockedMessage) {
                    localActionFeedback = null
                }
                if (state.actionFeedbackMessage == remindMeBlockedMessage) {
                    onDismissActionFeedback()
                }
            }
            remindMeBlockedFormattedTime = null
        }
    }

    val effectiveSnoozedUntil = state.snoozedUntilEpochMillis ?: localSnoozedUntilEpochMillis
    var nowEpochMillis by remember { mutableLongStateOf(snoozeNowProvider()) }
    val currentSnoozeNowProvider by rememberUpdatedState(snoozeNowProvider)
    val currentOnRefreshExpiredSnoozeState by rememberUpdatedState(state.actionBridge?.onRefreshExpiredSnoozeState)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val refreshedNow = currentSnoozeNowProvider()
        nowEpochMillis = refreshedNow
        if (localSnoozedUntilEpochMillis != null && !isSnoozeActiveAt(localSnoozedUntilEpochMillis, refreshedNow)) {
            localSnoozedUntilEpochMillis = null
        }
        if (effectiveSnoozedUntil != null && !isSnoozeActiveAt(effectiveSnoozedUntil, refreshedNow)) {
            currentOnRefreshExpiredSnoozeState?.invoke()
        }
    }
    LaunchedEffect(effectiveSnoozedUntil) {
        val until = effectiveSnoozedUntil ?: return@LaunchedEffect
        val currentNow = maxOf(nowEpochMillis, currentSnoozeNowProvider())
        nowEpochMillis = currentNow
        val remainingMillis = computeRemainingSnoozeDelayMillis(until, currentNow)
        if (remainingMillis > 0L) {
            delay(remainingMillis)
        }
        val expiredNow = maxOf(currentSnoozeNowProvider(), until)
        nowEpochMillis = expiredNow
        if (localSnoozedUntilEpochMillis != null && !isSnoozeActiveAt(localSnoozedUntilEpochMillis, expiredNow)) {
            localSnoozedUntilEpochMillis = null
        }
        currentOnRefreshExpiredSnoozeState?.invoke()
    }
    val isCurrentlySnoozed = isSnoozeActiveAt(effectiveSnoozedUntil, nowEpochMillis)
    val activeSnoozedUntil = effectiveSnoozedUntil.takeIf { isCurrentlySnoozed }
    val effectiveChatMuted =
        if (resolvedOnToggleMuteChat != null) {
            state.isChatMuted
        } else {
            localChatMuted ?: state.isChatMuted
        }
    val effectiveChatMutedForSheet =
        if (effectiveSnoozedUntil != null && !isCurrentlySnoozed) {
            false
        } else {
            effectiveChatMuted
        }
    val effectiveChatNotificationMode =
        if (resolvedOnSelectNotificationMode != null) {
            state.chatNotificationMode
        } else {
            localChatNotificationMode ?: state.chatNotificationMode
        }
    val effectiveChatVibrationPattern =
        if (resolvedOnSelectVibrationPattern != null) {
            state.chatVibrationPattern
        } else {
            localChatVibrationPattern ?: state.chatVibrationPattern
        }
    val effectiveChatThemeColor =
        if (resolvedOnSelectChatThemeColor != null) {
            state.chatThemeColor
        } else {
            localChatThemeColor ?: state.chatThemeColor
        }
    val wallpaperController =
        rememberConversationWallpaperController(
            threadKey = state.threadHeader.rawSender,
            stateWallpaper = state.chatWallpaper,
            bridge = bridge,
            reportActionFeedback = reportActionFeedback,
            stateIsImportingWallpaperPhoto = state.isImportingWallpaperPhoto,
        )
    val resolvedOnSelectThreadAutoDeleteWindow = state.actionBridge?.onSelectThreadAutoDeleteWindow
    val effectiveAutoDeleteWindow =
        if (resolvedOnSelectThreadAutoDeleteWindow != null) {
            state.threadAutoDeleteWindow
        } else {
            localAutoDeleteWindow ?: state.threadAutoDeleteWindow
        }
    val signatureOverrideController =
        rememberConversationSignatureOverrideController(
            state = state,
            reportActionFeedback = reportActionFeedback,
        )
    val chatBubblePalette = resolveChatBubblePalette(effectiveChatThemeColor)
    val handleToggleMuteChat: (Boolean) -> Unit = { muted ->
        if (!muted) {
            localSnoozedUntilEpochMillis = null
        }
        if (resolvedOnToggleMuteChat != null) {
            resolvedOnToggleMuteChat(muted)
        } else {
            localChatMuted = muted
            reportActionFeedback(if (muted) chatMutedFeedbackText else chatUnmutedFeedbackText)
        }
    }
    val handleSelectTimedMuteDuration: (TimedMuteDurationOption, Long?) -> Unit = { option, customUntil ->
        if (resolvedOnSelectTimedMuteDuration != null) {
            resolvedOnSelectTimedMuteDuration(option, customUntil)
        } else {
            val until = computeTimedMuteUntilEpochMillis(option = option, customUntilEpochMillis = customUntil)
            localChatMuted = true
            localSnoozedUntilEpochMillis = until
            val feedback =
                if (until != null) {
                    val formatted = formatScheduleTargetTime(until)
                    resources.getString(R.string.inbox_feedback_snoozed_format, formatted)
                } else {
                    chatMutedFeedbackText
                }
            reportActionFeedback(feedback)
        }
    }
    val handleSelectNotificationMode: (ChatNotificationMode) -> Unit = { mode ->
        if (resolvedOnSelectNotificationMode != null) {
            resolvedOnSelectNotificationMode(mode)
        } else {
            localChatNotificationMode = mode
            reportActionFeedback(notifModeUpdatedFeedbackText)
        }
    }
    val handleSelectVibrationPattern: (ConversationVibrationPattern) -> Unit = { pattern ->
        if (resolvedOnSelectVibrationPattern != null) {
            resolvedOnSelectVibrationPattern(pattern)
        } else {
            localChatVibrationPattern = pattern
            reportActionFeedback(vibrationUpdatedFeedbackText)
        }
    }
    val handleSelectChatThemeColor: (ChatThemeColor) -> Unit = { themeColor ->
        if (resolvedOnSelectChatThemeColor != null) {
            resolvedOnSelectChatThemeColor(themeColor)
        } else {
            localChatThemeColor = themeColor
            reportActionFeedback(chatThemeUpdatedFeedbackText)
        }
    }
    val handleSelectAutoDeleteWindow: (ThreadAutoDeleteWindow) -> Unit = { window ->
        if (resolvedOnSelectThreadAutoDeleteWindow != null) {
            resolvedOnSelectThreadAutoDeleteWindow(window)
        } else {
            localAutoDeleteWindow = window
            val feedback =
                when (window) {
                    ThreadAutoDeleteWindow.OFF -> resources.getString(R.string.inbox_feedback_auto_delete_off)
                    ThreadAutoDeleteWindow.DAYS_1 ->
                        resources.getString(
                            R.string.inbox_feedback_auto_delete_set_format,
                            resources.getString(R.string.inbox_auto_delete_option_1_day),
                        )
                    ThreadAutoDeleteWindow.DAYS_7 ->
                        resources.getString(
                            R.string.inbox_feedback_auto_delete_set_format,
                            resources.getString(R.string.inbox_auto_delete_option_7_days),
                        )
                    ThreadAutoDeleteWindow.DAYS_30 ->
                        resources.getString(
                            R.string.inbox_feedback_auto_delete_set_format,
                            resources.getString(R.string.inbox_auto_delete_option_30_days),
                        )
                    ThreadAutoDeleteWindow.DAYS_90 ->
                        resources.getString(
                            R.string.inbox_feedback_auto_delete_set_format,
                            resources.getString(R.string.inbox_auto_delete_option_90_days),
                        )
                }
            reportActionFeedback(feedback)
        }
    }
    val handleReportNotSpam: () -> Unit = {
        localDismissedPhishingBanner = true
        if (resolvedOnReportNotSpam != null) {
            resolvedOnReportNotSpam()
        } else {
            reportActionFeedback(markedNotSpamFeedbackText)
        }
    }
    val handleSnoozeChat: (ChatSnoozePreset) -> Unit = { preset ->
        showChatSnoozeSheet = false
        if (resolvedOnSnoozeChat != null) {
            resolvedOnSnoozeChat(preset)
        } else {
            val until = computeChatSnoozeUntilEpochMillis(preset)
            localSnoozedUntilEpochMillis = until
            val formatted = formatScheduleTargetTime(until)
            reportActionFeedback(resources.getString(R.string.inbox_feedback_snoozed_format, formatted))
        }
    }
    val handleClearChatSnooze: () -> Unit = {
        showChatSnoozeSheet = false
        localSnoozedUntilEpochMillis = null
        if (resolvedOnClearChatSnooze != null) {
            resolvedOnClearChatSnooze()
        } else {
            reportActionFeedback(unsnoozedFeedbackText)
        }
    }
    val handleScheduleRemindMe: (RemindMeScheduleRequest) -> Unit = { request ->
        val target = remindMeTargetMessage
        notificationPermissionGuard.requestPermission { granted ->
            val nowMillis = remindMeNowProvider()
            val targetTime = resolveRemindMeTargetEpochMillis(request = request, nowMillis = nowMillis)
            if (targetTime == null || targetTime <= nowMillis) {
                remindMeValidationNowMillis = nowMillis
                if (resolvedOnScheduleRemindMe != null) {
                    resolvedOnScheduleRemindMe(target, request)
                } else {
                    reportActionFeedback(resources.getString(R.string.inbox_remind_me_past_time_error))
                }
                return@requestPermission
            }
            remindMeValidationNowMillis = 0L
            showRemindMeSheet = false
            remindMeTargetMessageId = null
            val formatted = formatScheduleTargetTime(targetTime)
            if (resolvedOnScheduleRemindMe != null) {
                resolvedOnScheduleRemindMe(target, request)
            } else {
                val feedback =
                    if (granted) {
                        resources.getString(R.string.inbox_feedback_reminder_set_format, formatted)
                    } else {
                        resources.getString(
                            R.string.inbox_feedback_reminder_saved_notifications_blocked_format,
                            formatted,
                        )
                    }
                reportActionFeedback(feedback)
            }
            remindMeBlockedFormattedTime = if (granted) null else formatted
        }
    }
    val handleConfirmEmptySpam: () -> Unit = {
        showEmptySpamDialog = false
        if (resolvedOnEmptySpam != null) {
            resolvedOnEmptySpam()
        } else {
            val spamMessages =
                state.messages.filter {
                    it.decision.phishingBanner != null || state.isSpamThread
                }
            spamMessages.forEach(onDeleteMessage)
            reportActionFeedback(spamClearedFeedbackText)
        }
    }
    val handleOpenThreadGallery: () -> Unit = {
        if (onOpenThreadGallery != null) {
            onOpenThreadGallery()
        } else {
            showLocalThreadGallery = true
        }
    }
    val handleCloseThreadGallery: () -> Unit = {
        showLocalThreadGallery = false
        onCloseThreadGallery?.invoke()
    }
    val handleJumpToMessageFromGallery: (String) -> Unit = { messageId ->
        showLocalThreadGallery = false
        highlightJumpNonce += 1
        if (onJumpToMessageFromGallery != null) {
            onJumpToMessageFromGallery(messageId)
        } else {
            localGalleryHighlightedMessageId = messageId
        }
    }
    val quoteSenderYouLabel = stringResource(R.string.inbox_quote_sender_you)
    val quoteAttachmentFallbackLabel = stringResource(R.string.inbox_quote_attachment_fallback)
    val quoteMessageFallbackLabel = stringResource(R.string.inbox_quote_message_fallback)
    val buildQuoteTargetForMessage: (EvaluatedSmsMessage) -> QuotedReplyTarget = { targetItem ->
        val messageId = targetItem.sms.messageId
        val isOutbound = state.outboundMetaByMessageId.containsKey(messageId)
        val hasAttachment = !state.mmsMetaByMessageId[messageId]?.parts.isNullOrEmpty()
        val rawSender = targetItem.sms.sender.trim()
        val normalizedKey = ActiveSimProvider.normalizePhoneKey(rawSender)
        val senderLabel =
            when {
                isOutbound -> quoteSenderYouLabel
                state.isGroupMmsThread ->
                    state.senderDisplayNamesByAddress[rawSender]
                        ?: state.senderDisplayNamesByAddress[normalizedKey]
                        ?: rawSender.ifBlank { state.headerDisplayTitle }
                else -> state.contactDisplayName?.takeIf { it.isNotBlank() } ?: state.headerDisplayTitle
            }
        SmsInlineQuoteSupport.buildQuotedReplyTarget(
            item = targetItem,
            senderLabel = senderLabel,
            hasAttachment = hasAttachment,
            attachmentFallbackLabel = quoteAttachmentFallbackLabel,
            emptyMessageFallbackLabel = quoteMessageFallbackLabel,
        )
    }
    val localQuotedReply =
        remember(
            localQuotedReplyMessageId,
            state.messages,
            state.outboundMetaByMessageId,
            state.mmsMetaByMessageId,
            state.senderDisplayNamesByAddress,
            state.contactDisplayName,
            state.headerDisplayTitle,
            quoteSenderYouLabel,
            quoteAttachmentFallbackLabel,
            quoteMessageFallbackLabel,
        ) {
            localQuotedReplyMessageId
                ?.let { id -> state.messages.firstOrNull { it.sms.messageId == id } }
                ?.let(buildQuoteTargetForMessage)
        }
    val effectiveQuotedReply =
        if (state.actionBridge?.onSetQuotedReply != null) {
            state.activeQuotedReply
        } else {
            state.activeQuotedReply ?: localQuotedReply
        }
    val handleStartQuotedReply: (String) -> Unit = { messageId ->
        val targetItem = state.messages.firstOrNull { it.sms.messageId == messageId }
        if (targetItem != null) {
            val quoteTarget = buildQuoteTargetForMessage(targetItem)
            val bridgeSetter = state.actionBridge?.onSetQuotedReply
            if (bridgeSetter != null) {
                bridgeSetter(quoteTarget)
            } else {
                localQuotedReplyMessageId = messageId
            }
        }
    }
    val handleDismissQuotedReply: () -> Unit = {
        val bridgeClear = state.actionBridge?.onClearQuotedReply
        if (bridgeClear != null) {
            bridgeClear()
        } else {
            localQuotedReplyMessageId = null
        }
    }
    val handleDismissSheet: () -> Unit = {
        showLocalGroupParticipantsSheet = false
        showLocalMessageDetailsSheet = false
        showLocalSelectTextSheet = false
        localReactionDetailMessageId = null
        onDismissSheet()
    }

    val effectiveCustomGroupName =
        if (hasLocalCustomGroupNameOverride) localCustomGroupName else state.customGroupName
    val effectiveHeaderDisplayTitle =
        if (state.isGroupMmsThread && !effectiveCustomGroupName.isNullOrBlank()) {
            effectiveCustomGroupName.trim()
        } else {
            state.headerDisplayTitle
        }
    val effectiveUnansweredNudge =
        state.activeUnansweredNudge?.takeUnless { it.latestMessageId == localDismissedNudgeMessageId }
    val currentLocale = LocalLocale.current.platformLocale
    val todayLabel = stringResource(R.string.inbox_date_today)
    val yesterdayLabel = stringResource(R.string.inbox_date_yesterday)
    val messageListState =
        rememberConversationMessageListState(
            state = state,
            locale = currentLocale,
            todayLabel = todayLabel,
            yesterdayLabel = yesterdayLabel,
        )
    val chatExportHandle =
        rememberConversationChatExportHandle(
            state = state,
            effectiveHeaderDisplayTitle = effectiveHeaderDisplayTitle,
            snackbarHostState = snackbarHostState,
            reportActionFeedback = reportActionFeedback,
        )

    val contactVcardErrorText = stringResource(R.string.inbox_attach_contact_vcard_error)
    val contactPermissionDeniedText = stringResource(R.string.inbox_attach_contact_permission_denied)
    val contactNoPhoneErrorText = stringResource(R.string.inbox_contact_no_phone_number)
    val contactTextPermissionDeniedText = stringResource(R.string.inbox_insert_contact_permission_denied)
    var pendingInboxContactAction by remember { mutableStateOf(PendingInboxContactAction.NONE) }
    var multiNumberContactTextChoices by remember { mutableStateOf<List<ContactSummary>>(emptyList()) }
    val latestReplyDraft by rememberUpdatedState(replyDraftStateFlow?.value?.draft ?: state.replyDraft)
    val latestOnReplyDraftChanged by rememberUpdatedState(onReplyDraftChanged)
    val latestOnInsertQuickReplyTemplate by rememberUpdatedState(onInsertQuickReplyTemplate)
    val appendContactAsPlainText: (ContactSummary) -> Unit = { contact ->
        val formatted = contact.formatAsPlainText()
        if (formatted.isEmpty()) {
            reportActionFeedback(contactNoPhoneErrorText)
        } else {
            val templateHandler = latestOnInsertQuickReplyTemplate
            if (templateHandler != null) {
                templateHandler(formatted)
            } else {
                val next = QuickReplyDefaults.insertTemplate(latestReplyDraft, formatted)
                latestOnReplyDraftChanged(next)
            }
        }
    }
    val localMultiMediaPickerLauncher =
        rememberLauncherForActivityResult(
            ActivityResultContracts.PickMultipleVisualMedia(maxItems = MAX_CONVERSATION_MULTI_PHOTO_ITEMS),
        ) { uris ->
            if (uris.isNotEmpty()) {
                takeBestEffortPersistableReadGrants(context.contentResolver, uris)
                onAddAttachments?.invoke(uris)
            }
        }
    val localContactVCardLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickContact()) { contactUri ->
            if (contactUri != null) {
                coroutineScope.launch {
                    val vcardUri = resolveInboxContactVCardUri(context, contactUri)
                    if (vcardUri != null) {
                        onAddAttachments?.invoke(listOf(vcardUri))
                    } else {
                        reportActionFeedback(contactVcardErrorText)
                    }
                }
            }
        }
    val localContactTextLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickContact()) { contactUri ->
            if (contactUri != null) {
                coroutineScope.launch {
                    val matches = resolveInboxContactPhoneNumbers(context, contactUri)
                    when {
                        matches.isEmpty() -> reportActionFeedback(contactNoPhoneErrorText)
                        matches.size == 1 -> appendContactAsPlainText(matches.first())
                        else -> multiNumberContactTextChoices = matches
                    }
                }
            }
        }
    val localContactsPermissionLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            val action = pendingInboxContactAction
            pendingInboxContactAction = PendingInboxContactAction.NONE
            if (granted) {
                when (action) {
                    PendingInboxContactAction.INSERT_TEXT -> localContactTextLauncher.launch(null)
                    PendingInboxContactAction.ATTACH_VCARD,
                    PendingInboxContactAction.NONE,
                    -> localContactVCardLauncher.launch(null)
                }
            } else {
                val deniedText =
                    if (action == PendingInboxContactAction.INSERT_TEXT) {
                        contactTextPermissionDeniedText
                    } else {
                        contactPermissionDeniedText
                    }
                reportActionFeedback(deniedText)
            }
        }
    val effectiveAttachVisualMediaClick: (() -> Unit)? =
        onAddAttachments?.let {
            {
                localMultiMediaPickerLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo),
                )
            }
        } ?: onAttachVisualMediaClick
    val effectiveAttachContactClick: (() -> Unit)? =
        onAttachContactClick
            ?: onAddAttachments?.let {
                {
                    val hasContactsPermission =
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.READ_CONTACTS,
                        ) == PackageManager.PERMISSION_GRANTED
                    if (hasContactsPermission) {
                        localContactVCardLauncher.launch(null)
                    } else {
                        pendingInboxContactAction = PendingInboxContactAction.ATTACH_VCARD
                        localContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                }
            }
    val effectiveInsertContactTextClick: (() -> Unit)? =
        onInsertContactTextClick
            ?: onAddAttachments?.let {
                {
                    val hasContactsPermission =
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.READ_CONTACTS,
                        ) == PackageManager.PERMISSION_GRANTED
                    if (hasContactsPermission) {
                        localContactTextLauncher.launch(null)
                    } else {
                        pendingInboxContactAction = PendingInboxContactAction.INSERT_TEXT
                        localContactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
                    }
                }
            }

    val contextualSmartReplies =
        remember(state.messages, state.outboundMetaByMessageId, smartRepliesEnabled, smartReplyProvider) {
            ContextualSmartReplyEngine.resolveContextualSmartReplies(
                messages = state.messages,
                outboundMetaByMessageId = state.outboundMetaByMessageId,
                smartRepliesEnabled = smartRepliesEnabled,
                smartReplyProvider = smartReplyProvider,
            )
        }
    val allThreadImageParts =
        remember(state.messages, state.mmsMetaByMessageId) {
            state.messages.flatMap { item ->
                state.mmsMetaByMessageId[item.sms.messageId]
                    ?.parts
                    .orEmpty()
                    .filter { MmsPduStagingStore.normalizeBaseMimeType(it.contentType).startsWith("image/") }
            }
        }
    val threadImageIndexByUri =
        remember(allThreadImageParts) {
            buildMap(allThreadImageParts.size) {
                allThreadImageParts.forEachIndexed { index, part ->
                    putIfAbsent(part.partUri, index)
                }
            }
        }

    val createDocumentLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destinationUri ->
            val targetPart = pendingLegacySavePart
            pendingLegacySavePart = null
            if (destinationUri != null && targetPart != null) {
                coroutineScope.launch {
                    val error = copyMmsPartToUri(context, targetPart.partUri, destinationUri)
                    withContext(Dispatchers.Main.immediate) {
                        if (error == null) {
                            reportActionFeedback(
                                resources.getString(
                                    R.string.inbox_feedback_saved_attachment_format,
                                    targetPart.filename ?: attachmentFallbackLabel,
                                ),
                            )
                        } else {
                            localMediaError = error
                            onReportMmsStatus(error)
                        }
                    }
                }
            }
        }

    val handleMediaLaunch: (ThreadMmsPart, MmsMediaAction) -> Unit = { part, action ->
        if (onLaunchMmsMedia != null) {
            onLaunchMmsMedia(part, action)
        } else if (action == MmsMediaAction.SAVE) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                coroutineScope.launch {
                    val result = saveMmsMediaToDevice(context, part)
                    withContext(Dispatchers.Main.immediate) {
                        when (result) {
                            is MmsMediaSaveResult.Success ->
                                reportActionFeedback(
                                    resources.getString(
                                        R.string.inbox_feedback_saved_to_destination_format,
                                        result.displayName,
                                        result.destinationLabel,
                                    ),
                                )
                            is MmsMediaSaveResult.Error -> {
                                localMediaError = result.message
                                onReportMmsStatus(result.message)
                            }
                        }
                    }
                }
            } else {
                launchLegacySingleMmsSave(
                    part = part,
                    setPendingPart = { pendingLegacySavePart = it },
                    launchDocumentPicker = { suggestedName -> createDocumentLauncher.launch(suggestedName) },
                    pickerUnavailableMessage = resources.getString(R.string.inbox_media_save_error_no_document_picker),
                    onLaunchFailed = { errorMessage ->
                        localMediaError = errorMessage
                        onReportMmsStatus(errorMessage)
                    },
                )
            }
        } else {
            coroutineScope.launch {
                val error = launchMmsMediaWithFileProvider(context, part, action)
                if (error != null) {
                    localMediaError = error
                    onReportMmsStatus(error)
                }
            }
        }
    }

    val legacyBatchZipExportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { destinationUri ->
            val deferred = pendingLegacyBatchExportUriDeferred
            pendingLegacyBatchExportUriDeferred = null
            deferred?.complete(destinationUri)
        }
    val legacyBatchSingleExportLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { destinationUri ->
            val deferred = pendingLegacyBatchExportUriDeferred
            pendingLegacyBatchExportUriDeferred = null
            deferred?.complete(destinationUri)
        }

    val handleBatchExportGalleryParts: suspend (List<ThreadMmsPart>) -> MmsMediaBatchSaveResult = { parts ->
        if (parts.isEmpty()) {
            MmsMediaBatchSaveResult(savedCount = 0, failedCount = 0)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            saveMmsMediaBatchToDevice(context, parts)
        } else {
            launchLegacyBatchMmsExport(
                parts = parts,
                getPendingDeferred = { pendingLegacyBatchExportUriDeferred },
                setPendingDeferred = { pendingLegacyBatchExportUriDeferred = it },
                launchSinglePicker = { suggestedName -> legacyBatchSingleExportLauncher.launch(suggestedName) },
                launchZipPicker = { suggestedName -> legacyBatchZipExportLauncher.launch(suggestedName) },
                pickerUnavailableMessage = resources.getString(R.string.inbox_media_save_error_no_document_picker),
                exportSingle = { singlePart, destinationUri ->
                    exportSingleMmsPartToUri(context, singlePart, destinationUri)
                },
                exportZip = { batchParts, destinationUri ->
                    exportMmsPartsToZipUri(context, batchParts, destinationUri)
                },
            )
        }
    }

    val effectiveThreadGalleryOpen = state.isThreadGalleryOpen || showLocalThreadGallery
    if (effectiveThreadGalleryOpen) {
        val localGalleryContent by
            produceState<ThreadGalleryContent?>(
                initialValue = null,
                keys =
                    arrayOf(
                        state.isThreadGalleryOpen,
                        state.messages,
                        state.mmsMetaByMessageId,
                        state.contactDisplayName,
                        state.contactLookupKey,
                        state.starredMessageIds,
                    ),
            ) {
                value =
                    if (state.isThreadGalleryOpen) {
                        null
                    } else {
                        withContext(Dispatchers.Default) {
                            ThreadGalleryExtractor.extractFromUiState(state)
                        }
                    }
            }
        val galleryContent =
            if (state.isThreadGalleryOpen) {
                state.threadGalleryContent
            } else {
                localGalleryContent ?: ThreadGalleryContent()
            }
        val isGalleryLoading =
            if (state.isThreadGalleryOpen) {
                state.isThreadGalleryLoading
            } else {
                localGalleryContent == null
            }
        val hasTextCaptionByMessageId =
            remember(galleryContent.hasTextCaptionByMessageId, state.messages) {
                galleryContent.hasTextCaptionByMessageId +
                    state.messages.associate { it.sms.messageId to it.sms.body.isNotBlank() }
            }
        ConversationThreadGalleryDialog(
            threadTitle = state.headerDisplayTitle,
            content = galleryContent,
            isLoading = isGalleryLoading,
            isEnrichingSizes = state.isThreadGalleryOpen && state.isThreadGalleryEnrichingSizes,
            onDismiss = handleCloseThreadGallery,
            onOpenPhoto = { parts, initialIndex ->
                viewerPhotoSession = parts to initialIndex
            },
            onOpenMediaFile = { part -> handleMediaLaunch(part, MmsMediaAction.VIEW) },
            onOpenLink = { linkItem -> handleBubbleUrlClick(linkItem.normalizedUrl, linkItem.isOtpMessage) },
            onShowInChat = handleJumpToMessageFromGallery,
            onUnstarMessage = onToggleStarMessage,
            isSmsRoleHeld = state.isSmsRoleHeld,
            hasTextCaptionByMessageId = hasTextCaptionByMessageId,
            onDeleteSelectedParts = state.actionBridge?.onDeleteGalleryParts,
            onBatchExportParts = handleBatchExportGalleryParts,
            bulkActionScope = coroutineScope,
            isVaultOwnedThread = state.isVaultOwnedThread,
        )
    }

    viewerPhotoSession?.let { (photoParts, initialIndex) ->
        MmsPhotoViewerDialog(
            parts = photoParts,
            initialIndex = initialIndex,
            onDismiss = { viewerPhotoSession = null },
            onShareClick = { activePhoto -> handleMediaLaunch(activePhoto, MmsMediaAction.SHARE) },
            onSaveClick = { activePhoto -> handleMediaLaunch(activePhoto, MmsMediaAction.SAVE) },
        )
    }

    pendingDeleteMessage?.let { messageToDelete ->
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.inbox_delete_messages_title),
            impactSummary = stringResource(R.string.inbox_delete_messages_body),
            confirmLabel = stringResource(R.string.inbox_delete_messages_confirm),
            cancelLabel = stringResource(R.string.inbox_vault_lock_cancel_cta),
            onConfirm = {
                pendingDeleteMessageId = null
                onDeleteMessage(messageToDelete)
                coroutineScope.launch {
                    snackbarHostState.currentSnackbarData?.dismiss()
                    if (onUndoDeleteMessage != null) {
                        val result =
                            showAccessibleActionSnackbar(
                                snackbarHostState = snackbarHostState,
                                accessibilityManager = accessibilityManager,
                                message = trashMovedSnackbarText,
                                actionLabel = resources.getString(R.string.inbox_action_undo),
                            )
                        if (result == SnackbarResult.ActionPerformed) {
                            onUndoDeleteMessage.invoke(messageToDelete)
                        }
                    } else {
                        snackbarHostState.showSnackbar(
                            message = trashMovedSnackbarText,
                            duration = SnackbarDuration.Short,
                        )
                    }
                }
            },
            onDismiss = { pendingDeleteMessageId = null },
            dialogTestTag = "delete_message_confirmation_dialog",
            confirmTestTag = "delete_message_confirm_button",
            dismissTestTag = "delete_message_cancel_button",
        )
    }

    val clipboardLabelLink = stringResource(R.string.inbox_clipboard_label_link)
    val clipboardLabelSms = stringResource(R.string.inbox_clipboard_label_sms)
    val clipboardLabelPhone = stringResource(R.string.inbox_clipboard_label_phone)
    val clipboardLabelEmail = stringResource(R.string.inbox_clipboard_label_email)
    val phoneCopiedFeedbackText = stringResource(R.string.inbox_feedback_phone_copied)
    val emailCopiedFeedbackText = stringResource(R.string.inbox_feedback_email_copied)

    pendingUrlSafetyAssessment?.let { assessment ->
        UrlSafetyConfirmationDialog(
            assessment = assessment,
            onOpenInBrowser = {
                val confirmAction = pendingUrlSafetyConfirmAction
                pendingUrlSafetyAssessment = null
                pendingUrlSafetyConfirmAction = null
                if (confirmAction != null) {
                    confirmAction()
                } else {
                    when (assessment.kind) {
                        DetectedLinkKind.URL -> handleOpenUrl(assessment.normalizedUrl)
                        DetectedLinkKind.PHONE -> handleDialPhone(assessment.normalizedUrl)
                        DetectedLinkKind.EMAIL -> handleSendEmail(assessment.normalizedUrl)
                    }
                }
            },
            onCopyLink = {
                pendingUrlSafetyAssessment = null
                pendingUrlSafetyConfirmAction = null
                val (clipLabel, copiedFeedback) =
                    when (assessment.kind) {
                        DetectedLinkKind.URL -> clipboardLabelLink to linkCopiedFeedbackText
                        DetectedLinkKind.PHONE -> clipboardLabelPhone to phoneCopiedFeedbackText
                        DetectedLinkKind.EMAIL -> clipboardLabelEmail to emailCopiedFeedbackText
                    }
                copyTextToClipboard(
                    context = context,
                    label = clipLabel,
                    text = assessment.normalizedUrl,
                    isSensitive = false,
                )
                reportActionFeedback(copiedFeedback)
            },
            onDismiss = {
                pendingUrlSafetyAssessment = null
                pendingUrlSafetyConfirmAction = null
            },
        )
    }

    val vaultLockErrorFallback = stringResource(R.string.inbox_vault_lock_error_fallback)
    val effectiveSelectedIds =
        if (onToggleMessageSelection != null || state.selectedMessageIds.isNotEmpty()) {
            state.selectedMessageIds
        } else {
            localSelectedMessageIds
        }
    val effectiveMultiSelectActive = effectiveSelectedIds.isNotEmpty()
    val effectivePendingUndo = state.pendingUndoAction ?: localPendingUndoAction
    val handleToggleSelection: (String) -> Unit = { messageId ->
        if (onToggleMessageSelection != null) {
            onToggleMessageSelection(messageId)
        } else {
            localSelectedMessageIds =
                if (messageId in localSelectedMessageIds) {
                    localSelectedMessageIds - messageId
                } else {
                    localSelectedMessageIds + messageId
                }
        }
    }
    val handleEnterSelectionMode: () -> Unit = {
        when {
            onEnterSelectionMode != null -> onEnterSelectionMode()
            state.messages.isNotEmpty() ->
                handleToggleSelection(
                    state.messages
                        .last()
                        .sms.messageId,
                )
        }
    }
    val handleSelectAll: () -> Unit = {
        if (onSelectAllMessages != null) {
            onSelectAllMessages()
        } else {
            val allIds = state.messages.map { it.sms.messageId }.toSet()
            localSelectedMessageIds = if (allIds.isNotEmpty() && localSelectedMessageIds == allIds) emptySet() else allIds
        }
    }
    val handleClearSelection: () -> Unit = {
        if (onClearMessageSelection != null) {
            onClearMessageSelection()
        } else {
            localSelectedMessageIds = emptySet()
        }
    }
    val handleBatchToggleStar: () -> Unit = {
        if (onBatchToggleStarSelected != null) {
            onBatchToggleStarSelected()
        } else {
            localSelectedMessageIds.forEach(onToggleStarMessage)
            localSelectedMessageIds = emptySet()
        }
    }
    val handleBatchCopy: () -> Unit = {
        val selectedMessages = state.messages.filter { it.sms.messageId in effectiveSelectedIds }
        if (selectedMessages.isNotEmpty()) {
            val combinedText = formatMessagesForBatchCopyOrForward(selectedMessages)
            val containsOtp = selectedMessages.any { MessageLabel.OTP in it.decision.labels }
            copyTextToClipboard(
                context = context,
                label =
                    if (containsOtp) {
                        SensitiveClipboardCopier.OTP_CLIP_LABEL
                    } else {
                        clipboardLabelSms
                    },
                text = combinedText,
                isSensitive = containsOtp,
            )
            onCopyMessage(combinedText)
            handleClearSelection()
        }
    }
    val handleBatchForward: () -> Unit = {
        val selectedMessages = state.messages.filter { it.sms.messageId in effectiveSelectedIds }
        if (selectedMessages.isNotEmpty()) {
            val combinedText = formatMessagesForBatchCopyOrForward(selectedMessages)
            val attachmentUris =
                selectedMessages.flatMap { msg ->
                    state.mmsMetaByMessageId[msg.sms.messageId]
                        ?.parts
                        ?.mapNotNull { it.partUri.toString().takeIf(String::isNotBlank) }
                        .orEmpty()
                }
            val forwardedItem =
                if (selectedMessages.size == 1) {
                    selectedMessages.first()
                } else {
                    val anchor = selectedMessages.first()
                    anchor.copy(sms = anchor.sms.copy(body = combinedText))
                }
            if (onForwardMessageWithAttachments != null) {
                onForwardMessageWithAttachments(forwardedItem, attachmentUris)
            } else {
                onForwardMessage(forwardedItem)
            }
            handleClearSelection()
        }
    }
    val handleBatchDeleteConfirm: () -> Unit = {
        showBatchDeleteDialog = false
        if (onBatchDeleteSelected != null) {
            onBatchDeleteSelected()
        } else {
            val toDelete = state.messages.filter { it.sms.messageId in localSelectedMessageIds }
            localSelectedMessageIds = emptySet()
            toDelete.forEach(onDeleteMessage)
            if (toDelete.isNotEmpty()) {
                val count = toDelete.size
                val summary = resources.getQuantityString(R.plurals.inbox_batch_deleted_summary, count, count)
                localPendingUndoAction = ConversationUndoAction.BatchDelete(toDelete, summary)
            }
        }
    }
    val handleUndoAction: () -> Unit = {
        if (state.pendingUndoAction != null && onUndoLastAction != null) {
            onUndoLastAction()
        } else {
            val pending = localPendingUndoAction
            localPendingUndoAction = null
            if (pending is ConversationUndoAction.BatchDelete) {
                pending.deletedMessages.forEach { msg -> onUndoDeleteMessage?.invoke(msg) }
            }
        }
    }

    val currentEffectiveSelectedIdsState = rememberUpdatedState(effectiveSelectedIds)
    val currentEffectiveMultiSelectActive by rememberUpdatedState(effectiveMultiSelectActive)
    val currentExpandedMetadataMessageIdState = rememberUpdatedState(expandedMetadataMessageId)
    LaunchedEffect(effectiveMultiSelectActive) {
        if (effectiveMultiSelectActive) {
            expandedMetadataMessageId = null
        }
    }
    val currentHandleToggleSelection by rememberUpdatedState(handleToggleSelection)
    val currentOnSelectMessage by rememberUpdatedState(onSelectMessage)
    val currentOnLongPressMessage by rememberUpdatedState(onLongPressMessage)
    val currentOnCopyOtp by rememberUpdatedState(onCopyOtp)
    val currentOnRetryFailedMessage by rememberUpdatedState(onRetryFailedMessage)
    val currentOnRetryFailedMessageWithSim by rememberUpdatedState(state.actionBridge?.onRetryFailedMessageWithSim)
    val currentOnStartEditFailedMessage by rememberUpdatedState(state.actionBridge?.onStartEditFailedMessage)
    val currentOnRetryMmsDownload by rememberUpdatedState(onRetryMmsDownload)
    val currentAllThreadImageParts by rememberUpdatedState(allThreadImageParts)
    val currentThreadImageIndexByUri by rememberUpdatedState(threadImageIndexByUri)
    val currentHandleMediaLaunch by rememberUpdatedState(handleMediaLaunch)
    val currentHandleBubbleUrlClick by rememberUpdatedState(handleBubbleUrlClick)
    val currentHandleBubblePhoneClick by rememberUpdatedState(handleBubblePhoneClick)
    val currentHandleBubbleEmailClick by rememberUpdatedState(handleBubbleEmailClick)
    val currentHandleAddToCalendar by rememberUpdatedState(handleAddToCalendar)
    val currentHandleOpenInMaps by rememberUpdatedState(handleOpenInMaps)
    val currentHandleStartQuotedReply by rememberUpdatedState(handleStartQuotedReply)
    val currentHandleJumpToMessage by rememberUpdatedState(handleJumpToMessageFromGallery)
    val currentReportActionFeedback by rememberUpdatedState(reportActionFeedback)
    val onDoubleTapMessage =
        rememberBubbleDoubleTapCallback(
            state = state,
            context = context,
            clipboardLabelSms = clipboardLabelSms,
            onToggleStarMessage = onToggleStarMessage,
            onCopyMessage = onCopyMessage,
            onReplyMessage = currentHandleStartQuotedReply,
            onShowFeedback = currentReportActionFeedback,
        )
    val quotedOriginalMessageIdByMessageId =
        remember(state.messages, state.mmsMetaByMessageId, quoteAttachmentFallbackLabel) {
            SmsInlineQuoteSupport.resolveQuotedOriginalMessageIds(
                messages = state.messages,
                mmsMetaByMessageId = state.mmsMetaByMessageId,
                attachmentFallbackLabels = setOf(quoteAttachmentFallbackLabel),
            )
        }
    val hasEditFailedMessageHandler = state.actionBridge?.onStartEditFailedMessage != null
    val rowCallbacks =
        remember(
            context,
            resources,
            quotedOriginalMessageIdByMessageId,
            onDoubleTapMessage,
            state.doubleTapMessageAction,
            hasEditFailedMessageHandler,
        ) {
            ConversationRowCallbacks(
                onSelectMessage = { id ->
                    if (currentEffectiveMultiSelectActive) {
                        currentHandleToggleSelection(id)
                    } else {
                        expandedMetadataMessageId =
                            if (currentExpandedMetadataMessageIdState.value == id) null else id
                    }
                },
                onOpenMessageActions = { id ->
                    expandedMetadataMessageId = null
                    currentOnSelectMessage(id)
                },
                onLongPressMessage = { id -> currentOnLongPressMessage(id) },
                onDoubleTapMessage = onDoubleTapMessage,
                doubleTapMessageAction = state.doubleTapMessageAction,
                onToggleSelectionAction = { id -> currentHandleToggleSelection(id) },
                onReplyMessage = { id -> currentHandleStartQuotedReply(id) },
                onJumpToQuotedMessage = { id -> currentHandleJumpToMessage(id) },
                resolveQuotedOriginalMessageId = { currentId, _ ->
                    quotedOriginalMessageIdByMessageId[currentId]
                },
                onCopyOtp = { otpCode ->
                    copyTextToClipboard(
                        context = context,
                        label = SensitiveClipboardCopier.OTP_CLIP_LABEL,
                        text = otpCode,
                        isSensitive = true,
                    )
                    currentOnCopyOtp(otpCode)
                },
                onRetryFailedMessage = { uri -> currentOnRetryFailedMessage(uri) },
                onRetryFailedMessageWithSim = { uri, subId ->
                    currentOnRetryFailedMessageWithSim?.invoke(uri, subId)
                },
                hasAlternateSimRetryHandler = state.actionBridge?.onRetryFailedMessageWithSim != null,
                onEditFailedMessage = { item, meta ->
                    currentOnStartEditFailedMessage?.invoke(
                        EditingFailedMessageTarget(
                            messageId = item.sms.messageId,
                            providerUri = meta.providerUri,
                            originalBody = item.sms.body,
                        ),
                    )
                },
                hasEditFailedMessageHandler = hasEditFailedMessageHandler,
                onDeleteFailedMessage = { item -> pendingDeleteMessageId = item.sms.messageId },
                onRetryMmsDownload = { mmsId -> currentOnRetryMmsDownload(mmsId) },
                onOpenMmsImage = { part ->
                    val parts = currentAllThreadImageParts
                    val idx = currentThreadImageIndexByUri[part.partUri] ?: -1
                    viewerPhotoSession =
                        if (idx >= 0 && parts.isNotEmpty()) {
                            parts to idx
                        } else {
                            listOf(part) to 0
                        }
                },
                onOpenMmsAttachment = { part -> currentHandleMediaLaunch(part, MmsMediaAction.VIEW) },
                onSaveMmsAttachment = { part -> currentHandleMediaLaunch(part, MmsMediaAction.SAVE) },
                onUrlClick = { url, isOtp -> currentHandleBubbleUrlClick(url, isOtp) },
                onPhoneClick = { phone, isOtp -> currentHandleBubblePhoneClick(phone, isOtp) },
                onEmailClick = { email, isOtp -> currentHandleBubbleEmailClick(email, isOtp) },
                onAddToCalendar = { event -> currentHandleAddToCalendar(event) },
                onOpenInMaps = { addressQuery -> currentHandleOpenInMaps(addressQuery) },
                onCopyReferenceCode = { referenceCode ->
                    val clipLabel =
                        when (referenceCode.kind) {
                            ReferenceCodeKind.PNR -> resources.getString(R.string.inbox_clip_label_pnr)
                            ReferenceCodeKind.TRACKING -> resources.getString(R.string.inbox_clip_label_tracking)
                            ReferenceCodeKind.UPI_RRN -> resources.getString(R.string.inbox_clip_label_upi_ref)
                        }
                    val copied =
                        copyTextToClipboard(
                            context = context,
                            label = clipLabel,
                            text = referenceCode.code,
                            isSensitive = referenceCode.isSensitive,
                        )
                    if (!copied) {
                        currentReportActionFeedback(
                            resources.getString(R.string.inbox_reference_code_copy_failed),
                        )
                    } else if (referenceCode.isSensitive) {
                        currentReportActionFeedback(
                            resources.getString(
                                R.string.inbox_reference_code_copied_sensitive_auto_clear,
                                DEFAULT_SENSITIVE_CLIPBOARD_AUTO_CLEAR_SECONDS,
                            ),
                        )
                    }
                    copied
                },
                onReactionClick = { id -> localReactionDetailMessageId = id },
            )
        }

    if (showBatchDeleteDialog && effectiveMultiSelectActive) {
        ConversationBatchDeleteDialog(
            selectedCount = effectiveSelectedIds.size,
            onConfirmDelete = handleBatchDeleteConfirm,
            onDismiss = { showBatchDeleteDialog = false },
        )
    }

    if (showLockToVaultDialog) {
        ConversationVaultLockConfirmDialog(
            onConfirmLock = {
                showLockToVaultDialog = false
                if (onLockConversationToVaultResult != null) {
                    coroutineScope.launch {
                        val result =
                            runSuspendCatching { onLockConversationToVaultResult() }
                                .getOrElse { Result.failure(it) }
                        if (result.isFailure) {
                            reportActionFeedback(vaultLockErrorFallback)
                        } else {
                            state.actionBridge?.onConversationMovedToVaultOrTrash?.invoke()
                        }
                    }
                } else {
                    runCatching { onLockConversationToVault() }
                        .onSuccess {
                            state.actionBridge?.onConversationMovedToVaultOrTrash?.invoke()
                        }.onFailure { err ->
                            if (err is CancellationException) throw err
                            reportActionFeedback(vaultLockErrorFallback)
                        }
                }
            },
            onDismiss = { showLockToVaultDialog = false },
        )
    }

    if (state.showSimPermissionRationale) {
        SimPermissionRationaleDialog(
            onConfirm = onConfirmSimPermissionRequest,
            onDismiss = onDismissSimPermissionRationale,
            dialogTestTag = "conversation_sim_permission_dialog",
        )
    }

    if (showChatSnoozeSheet) {
        ChatSnoozeBottomSheet(
            isCurrentlySnoozed = isCurrentlySnoozed,
            onSelectPreset = handleSnoozeChat,
            onClearSnooze = handleClearChatSnooze,
            onDismiss = { showChatSnoozeSheet = false },
        )
    }

    if (showNotificationSettingsSheet) {
        ChatNotificationSettingsSheet(
            isMuted = effectiveChatMutedForSheet,
            isSnoozed = isCurrentlySnoozed,
            mutedUntilEpochMillis = activeSnoozedUntil,
            notificationMode = effectiveChatNotificationMode,
            vibrationPattern = effectiveChatVibrationPattern,
            onToggleMute = handleToggleMuteChat,
            onSelectTimedMuteDuration = handleSelectTimedMuteDuration,
            onSelectNotificationMode = handleSelectNotificationMode,
            onSelectVibrationPattern = handleSelectVibrationPattern,
            onOpenSnoozeSheet = {
                showNotificationSettingsSheet = false
                showChatSnoozeSheet = true
            },
            onOpenSystemNotificationSettings = resolvedOnOpenSystemNotificationSettings,
            onDismiss = { showNotificationSettingsSheet = false },
            threadId = state.threadId.takeIf { it > 0L },
            senderAddress = state.threadHeader.rawSender,
            onShowActionFeedback = reportActionFeedback,
        )
    }

    if (showChatThemePickerSheet) {
        ChatThemeColorPickerSheet(
            selectedThemeColor = effectiveChatThemeColor,
            onSelectThemeColor = handleSelectChatThemeColor,
            onDismiss = { showChatThemePickerSheet = false },
            selectedWallpaper = wallpaperController.effectiveWallpaper,
            onSelectWallpaper = wallpaperController.onSelectWallpaper,
            onChooseWallpaperPhoto = wallpaperController.onChoosePhoto,
            onResetWallpaper = wallpaperController.onResetWallpaper,
            isImportingWallpaperPhoto = wallpaperController.isImportingWallpaperPhoto,
        )
    }

    if (showAutoDeleteTimerSheet) {
        val autoDeleteSheetOpenedAtMillis = remember { System.currentTimeMillis() }
        ConversationAutoDeleteTimerSheet(
            selectedWindow = effectiveAutoDeleteWindow,
            onSelectWindow = handleSelectAutoDeleteWindow,
            onDismiss = { showAutoDeleteTimerSheet = false },
            recycleBinRetentionWindow = state.recycleBinRetentionWindow,
            impactPreview =
                AutoDeleteRetroactiveImpactPreview(
                    messages = state.messages,
                    starredMessageIds = state.starredMessageIds,
                    pinnedMessageId = effectivePinnedMessage?.messageId,
                    pinnedMessageIds = effectivePinnedMessages.mapTo(HashSet()) { it.messageId },
                    hasMoreOlderMessages = state.hasMoreOlderMessages,
                    nowMillis = autoDeleteSheetOpenedAtMillis,
                ),
        )
    }

    ConversationPinnedMessagesSheetHost(controller = pinnedController)

    ConversationSignatureOverrideSheetHost(controller = signatureOverrideController)

    editingScheduledMessage?.let { targetScheduled ->
        ConversationEditScheduledMessageOverlay(
            scheduled = targetScheduled,
            onEditScheduledMessage = resolvedOnEditScheduledMessage,
            onEditScheduledMessageWithRecurrence = resolvedOnEditScheduledMessageWithRecurrence,
            onEditScheduledMessageWithRecurrenceEndRules = resolvedOnEditScheduledMessageWithRecurrenceEndRules,
            onEditScheduledMessageWithConfirmation = resolvedOnEditScheduledMessageWithConfirmation,
            onDismiss = { editingScheduledMessageUuid = null },
            isVaultOwnedThread = state.isVaultOwnedThread,
        )
    }

    val pendingInlineScheduledUuid = pendingInlineScheduledActionUuid
    val pendingInlineScheduledType = pendingInlineScheduledActionType
    if (!isSessionLocked && pendingInlineScheduledUuid != null && pendingInlineScheduledType != null) {
        ConversationInlineScheduledActionConfirmDialog(
            actionType = pendingInlineScheduledType,
            onConfirm = {
                pendingInlineScheduledActionUuid = null
                pendingInlineScheduledActionType = null
                when (pendingInlineScheduledType) {
                    InlineScheduledActionConfirmType.SEND_NOW ->
                        resolvedOnSendScheduledMessageNow?.invoke(pendingInlineScheduledUuid)
                    InlineScheduledActionConfirmType.CANCEL ->
                        resolvedOnCancelScheduledMessage?.invoke(pendingInlineScheduledUuid)
                }
            },
            onDismiss = {
                pendingInlineScheduledActionUuid = null
                pendingInlineScheduledActionType = null
            },
        )
    }

    if (showRemindMeSheet) {
        ConversationRemindMeSheetHost(
            rawSender = state.threadHeader.rawSender,
            targetMessage = remindMeTargetMessage,
            canPostNotifications = notificationPermissionGuard.canPostNotifications,
            onOpenNotificationSettings = notificationPermissionGuard::openSettings,
            onSchedule = handleScheduleRemindMe,
            onDismiss = {
                remindMeValidationNowMillis = 0L
                showRemindMeSheet = false
                remindMeTargetMessageId = null
            },
            nowProvider = remindMeNowProvider,
            externalValidationNowMillis = remindMeValidationNowMillis,
        )
    }

    val hasPhishingBanner = activePhishingBanner != null && !state.isMarkedNotSpam && !localDismissedPhishingBanner
    val hasInboundMessage =
        remember(state.messages, state.outboundMetaByMessageId, state.hasInboundMessagesInHistory) {
            state.messages.any { it.sms.messageId !in state.outboundMetaByMessageId } ||
                state.hasInboundMessagesInHistory == true
        }
    val showUnknownSenderSafetyBanner =
        shouldShowUnknownSenderSafetyBanner(
            hasReadContactsPermission = state.hasReadContactsPermission,
            canDirectPhoneAction = canDirectPhoneAction,
            isSavedContact = isSavedContact,
            hasPhishingBanner = hasPhishingBanner,
            isSpamThread = state.isSpamThread,
            isVaultOwnedThread = state.isVaultOwnedThread,
            isMarkedNotSpam = state.isMarkedNotSpam,
            isDismissed = localDismissedUnknownSenderBanner,
            hasInboundMessage = hasInboundMessage,
        )
    val canEmptySpam = hasPhishingBanner || state.isSpamThread
    val promoOptOutController =
        rememberConversationPromoOptOutController(
            state = state,
            hasPhishingBanner = hasPhishingBanner,
            reportActionFeedback = reportActionFeedback,
        )
    if (showEmptySpamDialog) {
        val spamMessageCount =
            state.messages
                .count { it.decision.phishingBanner != null || state.isSpamThread }
                .coerceAtLeast(1)
        EmptySpamConfirmationDialog(
            spamCount = spamMessageCount,
            onConfirm = handleConfirmEmptySpam,
            onDismiss = { showEmptySpamDialog = false },
        )
    }

    var localChatFontScale by remember {
        mutableFloatStateOf(sanitizeChatFontScale(chatFontScale))
    }
    var isPinchingChatFontScale by remember { mutableStateOf(false) }
    LaunchedEffect(chatFontScale) {
        if (!isPinchingChatFontScale) {
            localChatFontScale = sanitizeChatFontScale(chatFontScale)
        }
    }
    val currentOnChatFontScaleChanged by rememberUpdatedState(onChatFontScaleChanged)
    val isInlineMessageActionBarVisible =
        state.activeSheetMode == ActiveSheetMode.MESSAGE_ACTION_BAR && selectedItem != null

    BackHandler(
        enabled =
            isInlineMessageActionBarVisible ||
                effectiveMultiSelectActive ||
                searchController.isOpen ||
                showTextSizeControlBar,
    ) {
        when {
            isInlineMessageActionBarVisible -> handleDismissSheet()
            effectiveMultiSelectActive -> handleClearSelection()
            searchController.isOpen -> searchController.onClose()
            showTextSizeControlBar -> showTextSizeControlBar = false
        }
    }

    Box(
        modifier =
            modifier
                .fillMaxSize()
                .background(colors.surface),
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            when {
                effectiveMultiSelectActive -> {
                    val allSelectedStarred =
                        effectiveSelectedIds.isNotEmpty() &&
                            effectiveSelectedIds.all { it in state.starredMessageIds }
                    ConversationMultiSelectTopBar(
                        selectedCount = effectiveSelectedIds.size,
                        totalCount = state.messages.size,
                        allSelectedStarred = allSelectedStarred,
                        callbacks =
                            MultiSelectBarCallbacks(
                                onClearSelection = handleClearSelection,
                                onSelectAll = handleSelectAll,
                                onBatchToggleStar = handleBatchToggleStar,
                                onBatchDeleteRequest = { showBatchDeleteDialog = true },
                                onBatchCopy = handleBatchCopy,
                                onBatchForward = handleBatchForward,
                                onBlockSender =
                                    if (!state.isGroupMmsThread) {
                                        {
                                            handleClearSelection()
                                            onBlockSender()
                                        }
                                    } else {
                                        null
                                    },
                                onReportNotSpam = {
                                    handleReportNotSpam()
                                    handleClearSelection()
                                },
                            ),
                    )
                }
                isInlineMessageActionBarVisible && selectedItem != null -> {
                    val isSelectedStarred = selectedItem.sms.messageId in state.starredMessageIds
                    val isSelectedPinned = effectivePinnedMessages.any { it.messageId == selectedItem.sms.messageId }
                    MessageActionBar(
                        isStarred = isSelectedStarred,
                        isPinned = isSelectedPinned,
                        onCloseClick = handleDismissSheet,
                        onReplyClick = {
                            handleStartQuotedReply(selectedItem.sms.messageId)
                            onDismissSheet()
                        },
                        onCopyClick = {
                            val isOtp = MessageLabel.OTP in selectedItem.decision.labels
                            copyTextToClipboard(
                                context = context,
                                label =
                                    if (isOtp) {
                                        SensitiveClipboardCopier.OTP_CLIP_LABEL
                                    } else {
                                        clipboardLabelSms
                                    },
                                text = selectedItem.sms.body,
                                isSensitive = isOtp,
                            )
                            onCopyMessage(selectedItem.sms.body)
                        },
                        onForwardClick = {
                            val attachmentUris =
                                state.mmsMetaByMessageId[selectedItem.sms.messageId]
                                    ?.parts
                                    ?.mapNotNull { it.partUri.toString().takeIf(String::isNotBlank) }
                                    .orEmpty()
                            if (onForwardMessageWithAttachments != null) {
                                onForwardMessageWithAttachments(selectedItem, attachmentUris)
                            } else {
                                onForwardMessage(selectedItem)
                            }
                        },
                        onStarClick = { onToggleStarMessage(selectedItem.sms.messageId) },
                        onPinClick = { handleTogglePinMessage(selectedItem) },
                        onDeleteClick = { pendingDeleteMessageId = selectedItem.sms.messageId },
                        onMoveToClick = onMoveSelectedMessage,
                        onSelectTextClick =
                            if (selectedItem.sms.body.isNotBlank()) {
                                handleOpenSelectText
                            } else {
                                null
                            },
                        onInfoClick = handleOpenMessageDetails,
                    )
                }
                searchController.isOpen -> {
                    ConversationThreadSearchTopBar(
                        query = searchController.query,
                        matchCount = searchController.matchIds.size,
                        activeMatchIndex = searchController.activeMatchIndex,
                        hasMoreOlderMessages = state.hasMoreOlderMessages,
                        isLoadingOlderMessages = state.isLoadingOlderMessages,
                        onQueryChange = searchController.onQueryChange,
                        onCloseClick = searchController.onClose,
                        onPreviousMatchClick = searchController.onPreviousMatch,
                        onNextMatchClick = searchController.onNextMatch,
                        onLoadOlderClick = onLoadOlderMessages,
                        isSearchingFullHistory = state.isSearchingThreadHistory,
                        isFullHistorySearchSupported = onThreadSearchQueryChange != null && !state.isVaultOwnedThread,
                        isSearchTruncated = state.isThreadSearchTruncated,
                        isJumpLoadCapped = state.isThreadSearchJumpCapped,
                        onContinueSearchClick = state.actionBridge?.onContinueThreadSearch,
                        onJumpToDateClick = { showJumpToDatePicker = true },
                        isListView = searchController.isListView,
                        onToggleListView = searchController.onToggleListView,
                        filterState = searchController.filter,
                        isGroupMmsThread = state.isGroupMmsThread,
                        contactDisplayName = state.contactDisplayName,
                        groupParticipants = state.groupParticipants,
                        onSelectSenderFilter = searchController.onSelectSenderFilter,
                        onSelectDateRangePreset = searchController.onSelectDateRangePreset,
                        onOpenCustomDateRangePicker = searchController.onOpenCustomDateRangePicker,
                    )
                }
                else -> {
                    val effectiveHeaderDisplaySubtitle =
                        if (state.isGroupMmsThread) {
                            pluralStringResource(
                                R.plurals.inbox_group_mms_header_subtitle,
                                state.groupTotalPeopleCount,
                                state.groupTotalPeopleCount,
                            )
                        } else {
                            state.headerDisplaySubtitle
                        }
                    ConversationTopBar(
                        header = state.threadHeader,
                        displayTitle = effectiveHeaderDisplayTitle,
                        displaySubtitle = effectiveHeaderDisplaySubtitle,
                        contactPhotoUri = state.contactPhotoUri,
                        isGroupMmsThread = state.isGroupMmsThread,
                        groupParticipants = state.groupParticipants,
                        canCallSender = canDirectPhoneAction,
                        canOpenOrAddContact = canDirectPhoneAction,
                        isSavedContact = isSavedContact,
                        onCallSender = handleCallSender,
                        onOpenOrAddContact = handleOpenOrAddContact,
                        onOpenThreadSearch = searchController.onOpen,
                        onOpenThreadGallery = handleOpenThreadGallery,
                        onOpenGroupParticipants = handleOpenGroupParticipants,
                        onRenameGroup = { showGroupRenameDialog = true },
                        onAddPeopleToGroup = onAddPeopleToGroup,
                        onBackClick = {
                            state.actionBridge?.onFlushDelayedSendOnExit?.invoke()
                            onBackClick()
                        },
                        canSelectMessages = state.messages.isNotEmpty(),
                        onSelectMessages = handleEnterSelectionMode,
                        onLockConversationToVault = { showLockToVaultDialog = true },
                        onBlockSender = onBlockSender,
                        onReportSpam1909 = onReportSpam1909,
                        onMoveConversationToTrash = {
                            state.actionBridge?.onConversationMovedToVaultOrTrash?.invoke()
                            onMoveConversationToTrash()
                        },
                        triageActions =
                            ConversationTopBarTriageActions(
                                isMuted = effectiveChatMuted,
                                showEmptySpam = canEmptySpam,
                                showPromoUnsubscribe = promoOptOutController.showControls,
                                isPromoOptedOut = promoOptOutController.effectiveOptOutRecord != null,
                                isPromoOptOutBusy = state.isSendingReply,
                                onRequestPromoUnsubscribe = promoOptOutController.requestUnsubscribe,
                                onUndoPromoOptOut = promoOptOutController.undoOptOut,
                                onOpenTextSizeControls = { showTextSizeControlBar = !showTextSizeControlBar },
                                onOpenChatThemePicker = { showChatThemePickerSheet = true },
                                onOpenNotificationSettings = { showNotificationSettingsSheet = true },
                                onOpenRemindMeSheet = {
                                    remindMeTargetMessageId = (selectedItem ?: state.messages.lastOrNull())?.sms?.messageId
                                    showRemindMeSheet = true
                                },
                                onRequestEmptySpam = { showEmptySpamDialog = true },
                                onExportChat =
                                    onExportChat ?: if (state.messages.isNotEmpty()) {
                                        chatExportHandle.openExportDialog
                                    } else {
                                        null
                                    },
                                isSubjectFieldVisible =
                                    state.isSubjectFieldVisible || state.replySubject.isNotBlank(),
                                onToggleSubjectField = state.actionBridge?.onToggleSubjectField,
                                onOpenJumpToDate = { showJumpToDatePicker = true },
                                onAddToHomeScreen =
                                    if (!state.isVaultOwnedThread) {
                                        onAddToHomeScreen
                                    } else {
                                        null
                                    },
                                autoDeleteWindow = effectiveAutoDeleteWindow,
                                onOpenAutoDeleteTimerSheet =
                                    if (!state.isVaultOwnedThread) {
                                        { showAutoDeleteTimerSheet = true }
                                    } else {
                                        null
                                    },
                                conversationSignatureOverride = signatureOverrideController.effectiveOverride,
                                onOpenSignatureOverrideSheet = signatureOverrideController.openSheet,
                                onMarkAsUnread =
                                    if (state.canMarkThreadAsUnread()) {
                                        {
                                            if (!isMarkingThreadUnread) {
                                                isMarkingThreadUnread = true
                                                coroutineScope.launch {
                                                    try {
                                                        val result = state.actionBridge?.onMarkThreadAsUnread?.invoke()
                                                        if (result is MarkThreadUnreadResult.MarkedUnread) {
                                                            state.actionBridge.onFlushDelayedSendOnExit?.invoke()
                                                            val callback = onThreadMarkedUnread
                                                            if (callback != null) {
                                                                callback(result)
                                                            } else {
                                                                onBackClick()
                                                            }
                                                        }
                                                    } finally {
                                                        isMarkingThreadUnread = false
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                                isArchived = state.isChatArchived,
                                onToggleArchive =
                                    if (!state.isVaultOwnedThread && state.actionBridge?.onToggleThreadArchive != null) {
                                        {
                                            if (!isTogglingThreadArchive) {
                                                isTogglingThreadArchive = true
                                                coroutineScope.launch {
                                                    try {
                                                        val result = state.actionBridge.onToggleThreadArchive.invoke()
                                                        if (result is ToggleThreadArchiveResult.Archived) {
                                                            state.actionBridge.onFlushDelayedSendOnExit?.invoke()
                                                            val callback = onThreadArchived
                                                            if (callback != null) {
                                                                callback(result)
                                                            } else {
                                                                onBackClick()
                                                            }
                                                        }
                                                    } finally {
                                                        isTogglingThreadArchive = false
                                                    }
                                                }
                                            }
                                        }
                                    } else {
                                        null
                                    },
                            ),
                    )
                }
            }

            ConversationFailedSendBannerHost(
                state = state,
                onRetryFailedMessage = onRetryFailedMessage,
                onHighlightLocalFailedMessage = { targetId ->
                    localGalleryHighlightedMessageId = null
                    localDateHighlightedMessageId = targetId
                    highlightJumpNonce += 1
                },
            )

            if (effectivePinnedMessages.isNotEmpty()) {
                ConversationPinnedMessageBanner(
                    pinnedMessages = effectivePinnedMessages,
                    activeIndex = pinnedController.effectiveActivePinnedIndex,
                    onJumpClick = pinnedController::jumpToActivePinnedMessage,
                    onUnpinClick = pinnedController::unpinActiveMessage,
                    onOpenListClick = pinnedController::openSheet,
                )
            }

            effectiveDateJumpStatusMessage?.let { statusMessage ->
                ConversationDateJumpStatusBanner(
                    message = statusMessage,
                    showLoadOlderAction = state.isDateJumpLoadCapped && state.hasMoreOlderMessages,
                    isLoadingOlderMessages = state.isLoadingOlderMessages,
                    onLoadOlderClick = onLoadOlderMessages,
                    onDismiss = handleDismissDateJumpStatus,
                )
            }

            if (showTextSizeControlBar) {
                ConversationTextSizeControlBar(
                    chatFontScale = localChatFontScale,
                    onScaleChange = { nextScale ->
                        val sanitized = sanitizeChatFontScale(nextScale)
                        localChatFontScale = sanitized
                        currentOnChatFontScaleChanged?.invoke(sanitized)
                    },
                    onClose = { showTextSizeControlBar = false },
                )
            }

            if (activeSnoozedUntil != null) {
                ConversationSnoozeBanner(
                    snoozedUntilEpochMillis = activeSnoozedUntil,
                    onUnsnooze = handleClearChatSnooze,
                )
            }

            if (effectiveUnansweredNudge != null) {
                val nudgeDismissedText = stringResource(R.string.inbox_feedback_nudge_dismissed)
                val nudgeSnoozedText = stringResource(R.string.inbox_feedback_nudge_snoozed)
                UnansweredNudgeBanner(
                    nudge = effectiveUnansweredNudge,
                    onDismiss = {
                        val callback = state.actionBridge?.onDismissUnansweredNudge
                        if (callback != null) {
                            callback()
                        } else {
                            localDismissedNudgeMessageId = effectiveUnansweredNudge.latestMessageId
                            reportActionFeedback(nudgeDismissedText)
                        }
                    },
                    onSnooze = {
                        val callback = state.actionBridge?.onSnoozeUnansweredNudge
                        if (callback != null) {
                            callback()
                        } else {
                            localDismissedNudgeMessageId = effectiveUnansweredNudge.latestMessageId
                            reportActionFeedback(nudgeSnoozedText)
                        }
                    },
                )
            }

            if (promoOptOutController.showControls) {
                PromotionalOptOutBanner(
                    optOutRecord = promoOptOutController.effectiveOptOutRecord,
                    onRequestUnsubscribe = promoOptOutController.requestUnsubscribe,
                    onUndoOptOut = promoOptOutController.undoOptOut,
                    isBusy = state.isSendingReply,
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                )
            }

            if (showUnknownSenderSafetyBanner) {
                UnknownSenderSafetyBanner(
                    onAddToContacts = handleOpenOrAddContact,
                    onBlockSender = onBlockSender,
                    onDismiss = { localDismissedUnknownSenderBanner = true },
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }

            if (searchController.isOpen && searchController.isListView) {
                ConversationThreadSearchResultsList(
                    query = searchController.query,
                    results = searchController.results,
                    senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                    fallbackContactName = effectiveHeaderDisplayTitle,
                    hasActiveFilters = searchController.filter.hasActiveFilters,
                    isSearchingFullHistory = state.isSearchingThreadHistory,
                    onSelectResult = searchController.onSelectResult,
                    onClearFilters = searchController.onClearFilters,
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                )
            } else {
                ConversationMessageTimelineViewport(
                    state = state,
                    messageListState = messageListState,
                    effectiveHighlightedMessageId = effectiveHighlightedMessageId,
                    effectiveHighlightJumpNonce = effectiveHighlightJumpNonce,
                    selectedItem = selectedItem,
                    currentEffectiveSelectedIdsState = currentEffectiveSelectedIdsState,
                    currentExpandedMetadataMessageIdState = currentExpandedMetadataMessageIdState,
                    effectiveMultiSelectActive = effectiveMultiSelectActive,
                    effectiveSearchOpen = searchController.isOpen,
                    effectiveSearchQuery = searchController.query,
                    chatBubblePalette = chatBubblePalette,
                    chatWallpaper = wallpaperController.effectiveWallpaper,
                    hasPhishingBanner = hasPhishingBanner,
                    activePhishingBanner = activePhishingBanner,
                    pinchToZoomEnabled = pinchToZoomEnabled,
                    localChatFontScale = localChatFontScale,
                    onPinchingChatFontScaleChange = { isPinchingChatFontScale = it },
                    onLocalChatFontScaleChange = { localChatFontScale = it },
                    onCommitChatFontScale = { scale -> currentOnChatFontScaleChanged?.invoke(scale) },
                    onLoadOlderMessages = onLoadOlderMessages,
                    onEditScheduledMessage = { editingScheduledMessageUuid = it.scheduleUuid },
                    onSendScheduledMessageNow = { scheduleUuid ->
                        if (!isSessionLocked) {
                            pendingInlineScheduledActionUuid = scheduleUuid
                            pendingInlineScheduledActionType = InlineScheduledActionConfirmType.SEND_NOW
                        }
                    },
                    onCancelScheduledMessage = { scheduleUuid ->
                        if (!isSessionLocked) {
                            pendingInlineScheduledActionUuid = scheduleUuid
                            pendingInlineScheduledActionType = InlineScheduledActionConfirmType.CANCEL
                        }
                    },
                    onBlockSender = onBlockSender,
                    onReportNotSpam = handleReportNotSpam,
                    onRequestEmptySpam = { showEmptySpamDialog = true },
                    rowCallbacks = rowCallbacks,
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth(),
                )
            }

            ConversationStatusBanners(
                pendingUndo = effectivePendingUndo,
                onUndo = handleUndoAction,
                onDismissUndo = {
                    localPendingUndoAction = null
                    onDismissPendingUndo?.invoke()
                },
                exportProgressMessage = chatExportHandle.exportProgressMessage,
                remindMeBlockedMessage = remindMeBlockedMessage,
                canPostNotifications = notificationPermissionGuard.canPostNotifications,
                onOpenNotificationSettings = notificationPermissionGuard::openSettings,
                actionFeedback = effectiveActionFeedback,
                onDismissActionFeedback = {
                    localActionFeedback = null
                    onDismissActionFeedback()
                },
                mmsStatusMessage = effectiveMmsStatusMessage,
                canRetryReplySend = state.canRetryReplySend && localMediaError == null,
                onRetryReplySend = onSendReply,
                onDismissMmsStatus = {
                    localMediaError = null
                    onDismissMmsStatus()
                },
                promoOptOutErrorMessage = state.promoOptOutErrorMessage,
                onRetryPromoOptOutPersistence = state.actionBridge?.onRetryPromoOptOutPersistence,
                onDismissPromoOptOutError = state.actionBridge?.onDismissPromoOptOutError,
                scheduleConfirmationMessage = state.scheduleConfirmationMessage,
                onOpenSchedulerClick = onOpenSchedulerClick,
                onDismissScheduleConfirmation = onDismissScheduleConfirmation,
                snackbarHostState = snackbarHostState,
                pendingDelayedSend = state.pendingDelayedSend,
                onCancelDelayedSend = { state.actionBridge?.onCancelDelayedSend?.invoke() },
                onSendDelayedNow = state.actionBridge?.onSendDelayedNow,
            )

            ConversationReplyBar(
                threadKey = state.threadHeader.rawSender,
                replyDraftStateFlow = replyDraftStateFlow,
                fallbackDraft = state.replyDraft,
                fallbackIsDraftSaved = state.isDraftSaved,
                pendingAttachments = state.pendingAttachments,
                mmsBudget = state.mmsBudget,
                selectedSimLabel = state.selectedSimChipLabel,
                availableSims = state.availableSims,
                hasReadPhoneStatePermission = state.hasReadPhoneStatePermission,
                isSmsRoleHeld = state.isSmsRoleHeld,
                isSendingReply = state.isSendingReply || state.pendingDelayedSend != null,
                enterKeySendsMessage = state.enterKeySendsMessage,
                isGroupMmsThread = state.isGroupMmsThread,
                groupTotalPeopleCount = state.groupTotalPeopleCount,
                activeSignature = signatureOverrideController.effectiveActiveSignature,
                quickReplyTemplates = state.quickReplyTemplates,
                contextualSmartReplies = contextualSmartReplies,
                onDraftChanged = onReplyDraftChanged,
                onSendClick = onSendReply,
                onScheduleClick = onOpenScheduleSheet,
                onAttachClick = onAttachClick,
                onAttachVisualMediaClick = effectiveAttachVisualMediaClick,
                onAttachContactClick = effectiveAttachContactClick,
                onInsertContactTextClick = effectiveInsertContactTextClick,
                onAttachDocumentClick = onAttachDocumentClick,
                onRemoveAttachment = onRemoveAttachment,
                onEditStagedPhoto = state.actionBridge?.onEditStagedPhotoAttachment,
                openAttachmentInputStream = openAttachmentInputStream,
                onSelectSim = onSelectSim,
                onRequestSimPermissionRationale = onRequestSimPermissionRationale,
                onInsertQuickReplyTemplate = onInsertQuickReplyTemplate,
                onVoiceTypingClick = onVoiceTypingClick,
                onVoiceTypingResult = onVoiceTypingResult,
                onVoiceTypingUnavailable = reportActionFeedback,
                onDisableSignatureClick = onToggleSignatureEnabled?.let { toggle -> { toggle(false) } },
                simpleCharactersEnabled = state.simpleCharactersEnabled,
                onToggleSimpleCharacters = onToggleSimpleCharacters,
                fallbackSubject = state.replySubject,
                isSubjectFieldVisible = state.isSubjectFieldVisible,
                onSubjectChanged = state.actionBridge?.onSubjectChanged,
                onToggleSubjectField = state.actionBridge?.onToggleSubjectField,
                outgoingSendMode = state.outgoingSendMode,
                forceSmsForLongDraft = state.forceSmsForLongDraft,
                onForceSmsForLongDraft = state.actionBridge?.onForceSmsForLongDraft,
                quotedReplyTarget = effectiveQuotedReply,
                onDismissQuotedReply = handleDismissQuotedReply,
                editingFailedMessage = state.editingFailedMessage,
                onCancelEditFailedMessage = state.actionBridge?.onCancelEditFailedMessage,
                onAddQuickReplyTemplate = state.actionBridge?.onAddQuickReplyTemplate,
                onEditQuickReplyTemplate = state.actionBridge?.onEditQuickReplyTemplate,
                onDeleteQuickReplyTemplate = state.actionBridge?.onDeleteQuickReplyTemplate,
                onReorderQuickReplyTemplate = state.actionBridge?.onReorderQuickReplyTemplate,
                onResetQuickReplyTemplates = state.actionBridge?.onResetQuickReplyTemplates,
                quickReplyErrorMessage =
                    state.quickReplyErrorEvent?.let { stringResource(quickReplyPersistenceErrorRes(it.operation)) },
                onRetryQuickReplyMutation = state.actionBridge?.onRetryQuickReplyMutation,
                onDismissQuickReplyError = state.actionBridge?.onDismissQuickReplyError,
            )
        }

        ConversationPickerDialogs(
            multiNumberContactTextChoices = multiNumberContactTextChoices,
            onDismissMultiNumberPicker = { multiNumberContactTextChoices = emptyList() },
            onSelectContactNumber = { selected ->
                multiNumberContactTextChoices = emptyList()
                appendContactAsPlainText(selected)
            },
            showJumpToDatePicker = showJumpToDatePicker,
            onDismissJumpToDatePicker = { showJumpToDatePicker = false },
            onSelectJumpToDateEpochDay = { selectedEpochDay ->
                showJumpToDatePicker = false
                handleJumpToDateEpochDay(selectedEpochDay)
            },
            showSearchCustomDateRangePicker = searchController.showCustomDateRangePicker,
            searchCustomStartEpochMs = searchController.filter.customStartEpochMillis,
            searchCustomEndEpochMs = searchController.filter.customEndEpochMillis,
            onDismissSearchCustomDateRangePicker = searchController.onDismissCustomDateRangePicker,
            onApplySearchCustomDateRange = searchController.onApplyCustomDateRange,
        )

        if (state.showScheduleSheet) {
            ConversationScheduleSheetOverlay(
                state = state,
                replyDraftStateFlow = replyDraftStateFlow,
                effectiveQuotedReply = effectiveQuotedReply,
                onSelectSchedulePreset = onSelectSchedulePreset,
                onAdjustCustomSchedule = onAdjustCustomSchedule,
                onSetCustomScheduleEpochMillis = resolvedOnSetCustomScheduleEpochMillis,
                onConfirmScheduleReply = onConfirmScheduleReply,
                onDismissScheduleSheet = onDismissScheduleSheet,
                onSelectScheduleRecurrenceRule = resolvedOnSelectScheduleRecurrenceRule,
                onSelectScheduleRecurrenceEndEpochMillis = resolvedOnSelectScheduleRecurrenceEndEpochMillis,
                onSelectScheduleRecurrenceMaxOccurrences = resolvedOnSelectScheduleRecurrenceMaxOccurrences,
                onToggleScheduleAskBeforeSending = resolvedOnToggleScheduleAskBeforeSending,
                nowEpochMillis = scheduleNowProvider(),
            )
        } else {
            ConversationModalSheetOverlay(
                state = state,
                selectedItem = selectedItem,
                showLocalGroupParticipantsSheet = showLocalGroupParticipantsSheet,
                showLocalMessageDetailsSheet = showLocalMessageDetailsSheet,
                showLocalSelectTextSheet = showLocalSelectTextSheet,
                reactionRecordsByMessageId = messageListState.reactionRecordsByMessageId,
                localReactionDetailMessageId = localReactionDetailMessageId,
                effectiveCustomGroupName = effectiveCustomGroupName,
                onOpenRenameGroup = {
                    handleDismissSheet()
                    showGroupRenameDialog = true
                },
                onAddPeopleToGroup = onAddPeopleToGroup,
                onDismissSheet = handleDismissSheet,
                onOpenMessageDetails = handleOpenMessageDetails,
                onOpenSelectText = handleOpenSelectText,
                onOpenWhyIsThisHere = onOpenWhyIsThisHere,
                onSelectDestination = onSelectDestination,
                onSelectScope = onSelectScope,
                onApplyScopedMove = onApplyScopedMove,
                onJustThisMessageClick = onJustThisMessageClick,
                onEditRuleFromWhySheet = onEditRuleFromWhySheet,
                onDeleteActiveRule = onDeleteActiveRule,
                onCopyOtp = onCopyOtp,
                onCopyMessage = onCopyMessage,
                onOpenMoveAndSetRuleFromActions = onOpenMoveAndSetRuleFromActions,
                onBlockSender = onBlockSender,
                onReportSpam1909 = onReportSpam1909,
                onBlockSenderAddress = onBlockSenderAddress,
                onReportSpam1909Address = onReportSpam1909Address,
                onMoveConversationToTrash = {
                    state.actionBridge?.onConversationMovedToVaultOrTrash?.invoke()
                    onMoveConversationToTrash()
                },
                onRemindMeForMessage = { targetItem ->
                    handleDismissSheet()
                    remindMeTargetMessageId = targetItem.sms.messageId
                    showRemindMeSheet = true
                },
                onMessageParticipant = { participant ->
                    val trimmedAddress = participant.address.trim()
                    when {
                        trimmedAddress.isEmpty() ->
                            reportActionFeedback(
                                resources.getString(
                                    R.string.inbox_feedback_no_phone_number_format,
                                    participant.displayName.orEmpty(),
                                ),
                            )
                        onMessageParticipant != null ->
                            onMessageParticipant(participant)
                        else -> {
                            copyTextToClipboard(
                                context = context,
                                label = clipboardLabelPhone,
                                text = trimmedAddress,
                                isSensitive = false,
                            )
                            reportActionFeedback(
                                resources.getString(
                                    R.string.inbox_feedback_copied_address_format,
                                    trimmedAddress,
                                ),
                            )
                        }
                    }
                    handleDismissSheet()
                },
                onCallParticipant = { participant ->
                    val number = participant.address.trim()
                    handleDismissSheet()
                    if (number.isNotEmpty() && AndroidContactsResolver.isPhoneLookupCandidate(number)) {
                        if (activePhishingBanner != null || state.isSpamThread) {
                            val assessment =
                                ConversationLinkDetector.assessLinkSafety(
                                    target = number,
                                    kind = DetectedLinkKind.PHONE,
                                    isSavedContact =
                                        !participant.displayName.isNullOrBlank() ||
                                            !participant.contactLookupKey.isNullOrBlank(),
                                    isOtpMessage = false,
                                    hasPhishingBanner = activePhishingBanner != null,
                                    isSpamThread = state.isSpamThread,
                                )
                            pendingUrlSafetyAssessment = assessment
                            pendingUrlSafetyConfirmAction = { performCallSender(assessment.normalizedUrl) }
                        } else {
                            performCallSender(number)
                        }
                    }
                },
                onOpenOrAddParticipantContact = { participant ->
                    val number = participant.address.trim()
                    val lookupKey = participant.contactLookupKey
                    handleDismissSheet()
                    if (number.isNotEmpty() && AndroidContactsResolver.isPhoneLookupCandidate(number)) {
                        if (onOpenOrAddContact != null) {
                            onOpenOrAddContact(number, lookupKey)
                        } else {
                            launchOpenOrAddContactIntent(context, number, lookupKey)?.let(reportActionFeedback)
                        }
                    }
                },
                onCopyParticipantNumber = { participant ->
                    val number = participant.address.trim()
                    handleDismissSheet()
                    if (number.isNotEmpty()) {
                        copyTextToClipboard(
                            context = context,
                            label = clipboardLabelPhone,
                            text = number,
                            isSensitive = false,
                        )
                        reportActionFeedback(phoneCopiedFeedbackText)
                    }
                },
            )
        }

        if (state.showCustomFolderDialog) {
            CustomFolderPickerOverlay(
                existingFolders = state.customFolders,
                existingFolderOptions = state.customFolderOptions,
                selectedFolderName = state.selectedCustomFolderName,
                onSelectFolder = onSelectCustomFolder,
                onDismiss = onDismissCustomFolderDialog,
                isVaultOwnedThread = state.isVaultOwnedThread,
            )
        }

        if (showGroupRenameDialog && state.isGroupMmsThread) {
            ConversationGroupRenameDialogHost(
                state = state,
                effectiveCustomGroupName = effectiveCustomGroupName,
                onRenameGroup = { normalizedName ->
                    showGroupRenameDialog = false
                    val callback = state.actionBridge?.onRenameGroup
                    if (callback != null) {
                        hasLocalCustomGroupNameOverride = false
                        callback(normalizedName)
                    } else {
                        hasLocalCustomGroupNameOverride = true
                        localCustomGroupName = normalizedName
                        val feedback =
                            if (normalizedName != null) {
                                resources.getString(R.string.inbox_feedback_group_renamed, normalizedName)
                            } else {
                                resources.getString(R.string.inbox_feedback_group_name_cleared)
                            }
                        reportActionFeedback(feedback)
                    }
                },
                onDismiss = { showGroupRenameDialog = false },
            )
        }
    }
}

private data class ConversationChatExportHandle(
    val exportProgressMessage: String?,
    val openExportDialog: () -> Unit,
)

private data class ChatExportFeedbackStrings(
    val empty: String,
    val dateRangeEmpty: String,
    val failed: String,
    val shareFailed: String,
    val retryCta: String,
    val loadingFullHistory: String,
    val interrupted: String,
) {
    fun emptyFor(filter: ExportDateRangeFilter): String = if (filter.isUnfiltered) empty else dateRangeEmpty
}

private data class ChatExportSaveContext(
    val context: Context,
    val resources: android.content.res.Resources,
    val state: ConversationMoveUiState,
    val conversationTitle: String,
    val feedbackStrings: ChatExportFeedbackStrings,
)

private fun resolveSavedExportFeedback(
    saveContext: ChatExportSaveContext,
    exportResult: ChatExportResult,
    scope: ChatExportScope,
    dateRangeFilter: ExportDateRangeFilter,
): String {
    if (exportResult.abortedNoMatches || exportResult.exportedMessageCount == 0) {
        return saveContext.feedbackStrings.emptyFor(dateRangeFilter)
    }
    val feedbackPluralsRes =
        if (saveContext.state.hasMoreOlderMessages && scope == ChatExportScope.LOADED_ONLY) {
            R.plurals.inbox_export_success_loaded_feedback
        } else {
            R.plurals.inbox_export_success_feedback
        }
    return saveContext.resources.getQuantityString(
        feedbackPluralsRes,
        exportResult.exportedMessageCount,
        exportResult.exportedMessageCount,
        exportResult.format.displayName,
    )
}

private fun resolveShareExportResult(
    resources: android.content.res.Resources,
    shareResult: ChatShareResult,
    format: ChatExportFormat,
    emptyRangeFeedback: String,
): Pair<String?, Boolean> =
    when (shareResult) {
        is ChatShareResult.Launched ->
            resources.getQuantityString(
                R.plurals.inbox_export_share_success_feedback,
                shareResult.exportResult.exportedMessageCount,
                shareResult.exportResult.exportedMessageCount,
                shareResult.exportResult.format.displayName,
            ) to false

        ChatShareResult.NoMatches -> emptyRangeFeedback to false
        ChatShareResult.NoTargetApp ->
            resources.getString(R.string.inbox_export_share_no_app_feedback, format.displayName) to false

        ChatShareResult.Failed -> null to true
    }

private suspend fun loadExportMessagesForFlow(
    state: ConversationMoveUiState,
    useFullHistory: Boolean,
    cachedSnapshot: List<ExportableChatMessage>?,
): List<ExportableChatMessage> {
    val loadFullHistory = state.actionBridge?.onLoadFullExportMessages
    return if (useFullHistory && loadFullHistory != null) {
        cachedSnapshot ?: loadFullHistory()
    } else {
        buildExportableChatMessages(
            messages = state.messages,
            outboundMetaByMessageId = state.outboundMetaByMessageId,
            senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
        )
    }
}

private suspend fun executeShareExportFlow(
    saveContext: ChatExportSaveContext,
    request: PendingChatExportRequest,
    snapshotToUse: List<ExportableChatMessage>?,
    onShareLaunched: () -> Unit,
): Pair<String?, Boolean> {
    val useFullHistory =
        request.scope == ChatExportScope.FULL_CONVERSATION && saveContext.state.hasMoreOlderMessages
    val emptyRangeFeedback = saveContext.feedbackStrings.emptyFor(request.dateRangeFilter)
    val exportMessages =
        runSuspendCatching {
            loadExportMessagesForFlow(saveContext.state, useFullHistory, snapshotToUse)
        }.getOrNull()
    val filteredMessages =
        exportMessages?.let {
            ChatExportScope.FULL_CONVERSATION.filterMessages(it, request.dateRangeFilter)
        }
    return when {
        exportMessages == null || filteredMessages == null -> null to true
        exportMessages.isEmpty() -> saveContext.feedbackStrings.empty to false
        filteredMessages.isEmpty() -> emptyRangeFeedback to false
        else -> {
            val shareResult =
                PerChatExporter.shareTranscript(
                    context = saveContext.context,
                    conversationTitle = saveContext.conversationTitle,
                    messages = filteredMessages,
                    format = request.format,
                    dateRangeFilter = request.dateRangeFilter,
                )
            if (shareResult is ChatShareResult.Launched) {
                onShareLaunched()
            }
            resolveShareExportResult(
                resources = saveContext.resources,
                shareResult = shareResult,
                format = request.format,
                emptyRangeFeedback = emptyRangeFeedback,
            )
        }
    }
}

private suspend fun resolveFullHistoryPreviewCount(
    state: ConversationMoveUiState,
    selectedScope: ChatExportScope,
    selectedDateRange: ExportDateRangeFilter,
    existingSnapshot: List<ExportableChatMessage>?,
    onSnapshotLoaded: (List<ExportableChatMessage>) -> Unit,
): Int? {
    val loadFullHistory = state.actionBridge?.onLoadFullExportMessages
    val useFullHistory =
        selectedScope == ChatExportScope.FULL_CONVERSATION &&
            state.hasMoreOlderMessages &&
            loadFullHistory != null
    return when {
        !useFullHistory -> state.messages.count { item -> selectedDateRange.matches(item.sms.timestampEpochMs) }
        selectedDateRange.isUnfiltered && state.messages.isNotEmpty() -> null
        existingSnapshot != null ->
            ChatExportScope.FULL_CONVERSATION.filterMessages(existingSnapshot, selectedDateRange).size

        else -> {
            val loadedMessages = runSuspendCatching { loadFullHistory() }.getOrNull()
            if (loadedMessages != null) {
                onSnapshotLoaded(loadedMessages)
            }
            loadedMessages?.let { messages ->
                ChatExportScope.FULL_CONVERSATION.filterMessages(messages, selectedDateRange).size
            }
        }
    }
}

private suspend fun executeDocumentUriExport(
    saveContext: ChatExportSaveContext,
    targetUri: Uri,
    request: PendingChatExportRequest,
    snapshotToUse: List<ExportableChatMessage>?,
): Result<ChatExportResult> {
    val useFullHistory =
        request.scope == ChatExportScope.FULL_CONVERSATION && saveContext.state.hasMoreOlderMessages
    val exportMessages =
        runSuspendCatching {
            loadExportMessagesForFlow(saveContext.state, useFullHistory, snapshotToUse)
        }.getOrElse { error ->
            withContext(Dispatchers.IO) {
                runSuspendCatching { DocumentsContract.deleteDocument(saveContext.context.contentResolver, targetUri) }
            }
            return Result.failure(error)
        }
    return runSuspendCatching {
        PerChatExporter.exportToUri(
            context = saveContext.context,
            uri = targetUri,
            conversationTitle = saveContext.conversationTitle,
            messages = exportMessages,
            format = request.format,
            dateRangeFilter = request.dateRangeFilter,
        )
    }
}

private fun validateSaveToDeviceExport(
    state: ConversationMoveUiState,
    request: PendingChatExportRequest,
    cachedSnapshot: List<ExportableChatMessage>?,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    callbacks: SaveToDeviceValidationCallbacks,
) {
    val loadFullHistory = state.actionBridge?.onLoadFullExportMessages
    val useFullHistory =
        request.scope == ChatExportScope.FULL_CONVERSATION &&
            state.hasMoreOlderMessages &&
            loadFullHistory != null
    when {
        !useFullHistory -> {
            val hasMatches = state.messages.any { item -> request.dateRangeFilter.matches(item.sms.timestampEpochMs) }
            if (hasMatches) callbacks.onLaunchPicker() else callbacks.onEmptyRange()
        }

        request.dateRangeFilter.isUnfiltered && state.messages.isNotEmpty() -> callbacks.onLaunchPicker()
        cachedSnapshot != null -> {
            val hasMatches =
                ChatExportScope.FULL_CONVERSATION.filterMessages(cachedSnapshot, request.dateRangeFilter).isNotEmpty()
            if (hasMatches) callbacks.onLaunchPicker() else callbacks.onEmptyRangeClearingCache()
        }

        else -> {
            callbacks.onLoadingChanged(true)
            coroutineScope.launch {
                val exportMessages =
                    try {
                        runSuspendCatching { loadFullHistory() }.getOrNull()
                    } finally {
                        callbacks.onLoadingChanged(false)
                    }
                when {
                    exportMessages == null -> callbacks.onLoadFailed()
                    ChatExportScope.FULL_CONVERSATION
                        .filterMessages(exportMessages, request.dateRangeFilter)
                        .isEmpty() -> callbacks.onEmptyRangeClearingCache()

                    else -> callbacks.onLoadedAndLaunchPicker(exportMessages)
                }
            }
        }
    }
}

private class SaveToDeviceValidationCallbacks(
    val onLoadingChanged: (Boolean) -> Unit,
    val onLaunchPicker: () -> Unit,
    val onLoadedAndLaunchPicker: (List<ExportableChatMessage>) -> Unit,
    val onEmptyRange: () -> Unit,
    val onEmptyRangeClearingCache: () -> Unit,
    val onLoadFailed: () -> Unit,
)

private fun shouldLoadFullHistoryForPreview(
    state: ConversationMoveUiState,
    selectedScope: ChatExportScope,
    selectedDateRange: ExportDateRangeFilter,
    cachedSnapshot: List<ExportableChatMessage>?,
): Boolean =
    selectedScope == ChatExportScope.FULL_CONVERSATION &&
        state.hasMoreOlderMessages &&
        state.actionBridge?.onLoadFullExportMessages != null &&
        !(selectedDateRange.isUnfiltered && state.messages.isNotEmpty()) &&
        cachedSnapshot == null

internal data class PendingLocalChatExportState(
    val format: ChatExportFormat? = null,
    val scope: ChatExportScope = ChatExportScope.FULL_CONVERSATION,
    val dateRange: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
)

private const val PENDING_CHAT_EXPORT_FORMAT_INDEX = 0
private const val PENDING_CHAT_EXPORT_SCOPE_INDEX = 1
private const val PENDING_CHAT_EXPORT_PRESET_INDEX = 2
private const val PENDING_CHAT_EXPORT_START_INDEX = 3
private const val PENDING_CHAT_EXPORT_END_INDEX = 4

internal val PendingLocalChatExportStateSaver: Saver<PendingLocalChatExportState, Any> =
    listSaver(
        save = { state ->
            listOf(
                state.format?.name,
                state.scope.name,
                state.dateRange.preset.name,
                state.dateRange.startEpochMs,
                state.dateRange.endEpochMs,
            )
        },
        restore = { restored ->
            val formatName = restored.getOrNull(PENDING_CHAT_EXPORT_FORMAT_INDEX) as? String
            val format = formatName?.let { name -> ChatExportFormat.entries.firstOrNull { it.name == name } }
            val scopeName = restored.getOrNull(PENDING_CHAT_EXPORT_SCOPE_INDEX) as? String
            val scope =
                scopeName?.let { name -> ChatExportScope.entries.firstOrNull { it.name == name } }
                    ?: ChatExportScope.FULL_CONVERSATION
            val presetName = restored.getOrNull(PENDING_CHAT_EXPORT_PRESET_INDEX) as? String
            val preset =
                presetName?.let { name -> ExportDateRangePreset.entries.firstOrNull { it.name == name } }
                    ?: ExportDateRangePreset.ALL_MESSAGES
            val startEpochMs = restored.getOrNull(PENDING_CHAT_EXPORT_START_INDEX) as? Long
            val endEpochMs = restored.getOrNull(PENDING_CHAT_EXPORT_END_INDEX) as? Long
            PendingLocalChatExportState(
                format = format,
                scope = scope,
                dateRange =
                    ExportDateRangeFilter(
                        preset = preset,
                        startEpochMs = startEpochMs,
                        endEpochMs = endEpochMs,
                    ),
            )
        },
    )

internal val InboxStringSetSaver: Saver<Set<String>, Any> =
    listSaver(
        save = { values -> values.toList() },
        restore = { restored -> restored.toSet() },
    )

internal fun vaultRedactedStringSaver(
    isVaultOwnedThread: Boolean,
    fallback: String = "",
): Saver<String, Any> =
    Saver(
        save = { value -> if (isVaultOwnedThread) null else value },
        restore = { saved -> if (isVaultOwnedThread) fallback else (saved as? String) ?: fallback },
    )

internal fun vaultRedactedNullableStringSaver(isVaultOwnedThread: Boolean): Saver<String?, Any> =
    Saver(
        save = { value -> if (isVaultOwnedThread) null else value },
        restore = { saved -> if (isVaultOwnedThread) null else saved as? String },
    )

internal fun vaultRedactedStringSetSaver(isVaultOwnedThread: Boolean): Saver<Set<String>, Any> =
    Saver(
        save = { values -> if (isVaultOwnedThread) null else ArrayList(values) },
        restore = { saved ->
            if (isVaultOwnedThread) {
                emptySet()
            } else {
                (saved as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()
            }
        },
    )

internal fun <T : Enum<T>> enumNameSaver(
    entries: List<T>,
    fallback: T,
): Saver<T, Any> =
    Saver(
        save = { it.name },
        restore = { saved ->
            val name = saved as? String
            entries.firstOrNull { it.name == name } ?: fallback
        },
    )

internal fun <T : Enum<T>> nullableEnumNameSaver(entries: List<T>): Saver<T?, Any> =
    Saver(
        save = { it?.name },
        restore = { saved ->
            val name = saved as? String
            entries.firstOrNull { it.name == name }
        },
    )

private const val JUMP_TO_LATEST_ITEM_THRESHOLD = 2
private const val JUMP_TO_LATEST_ENTER_DURATION_MS = 150
private const val JUMP_TO_LATEST_EXIT_DURATION_MS = 120
private const val COMPOSER_METADATA_ANIM_DURATION_MS = 150

private class ConversationTransientUiState {
    val pendingDeleteMessageIdState = mutableStateOf<String?>(null)
    val showBatchDeleteDialogState = mutableStateOf(false)
    val showLockToVaultDialogState = mutableStateOf(false)
    val localSelectedMessageIdsState = mutableStateOf<Set<String>>(emptySet())
    val showLocalGroupParticipantsSheetState = mutableStateOf(false)
    val showLocalMessageDetailsSheetState = mutableStateOf(false)
    val showLocalSelectTextSheetState = mutableStateOf(false)
    val showLocalThreadGalleryState = mutableStateOf(false)
    val showTextSizeControlBarState = mutableStateOf(false)
    val showChatSnoozeSheetState = mutableStateOf(false)
    val localSnoozedUntilEpochMillisState = mutableStateOf<Long?>(null)
    val showNotificationSettingsSheetState = mutableStateOf(false)
    val showChatThemePickerSheetState = mutableStateOf(false)
    val localChatThemeColorState = mutableStateOf<ChatThemeColor?>(null)
    val showAutoDeleteTimerSheetState = mutableStateOf(false)
    val localAutoDeleteWindowState = mutableStateOf<ThreadAutoDeleteWindow?>(null)
    val localChatMutedState = mutableStateOf<Boolean?>(null)
    val localChatNotificationModeState = mutableStateOf<ChatNotificationMode?>(null)
    val localChatVibrationPatternState = mutableStateOf<ConversationVibrationPattern?>(null)
    val editingScheduledMessageUuidState = mutableStateOf<String?>(null)
    val pendingInlineScheduledActionUuidState = mutableStateOf<String?>(null)
    val pendingInlineScheduledActionTypeState = mutableStateOf<InlineScheduledActionConfirmType?>(null)
    val showRemindMeSheetState = mutableStateOf(false)
    val remindMeTargetMessageIdState = mutableStateOf<String?>(null)
    val remindMeBlockedFormattedTimeState = mutableStateOf<String?>(null)
    val remindMeValidationNowMillisState = mutableLongStateOf(0L)
    val localDismissedPhishingBannerState = mutableStateOf(false)
    val localDismissedUnknownSenderBannerState = mutableStateOf(false)
    val showEmptySpamDialogState = mutableStateOf(false)
    val localReactionDetailMessageIdState = mutableStateOf<String?>(null)
    val localDismissedNudgeMessageIdState = mutableStateOf<String?>(null)
    val showGroupRenameDialogState = mutableStateOf(false)
    val localCustomGroupNameState = mutableStateOf<String?>(null)
    val hasLocalCustomGroupNameOverrideState = mutableStateOf(false)
    val localGalleryHighlightedMessageIdState = mutableStateOf<String?>(null)
    val localDateHighlightedMessageIdState = mutableStateOf<String?>(null)
    val showJumpToDatePickerState = mutableStateOf(false)
    val localQuotedReplyMessageIdState = mutableStateOf<String?>(null)
    val expandedMetadataMessageIdState = mutableStateOf<String?>(null)
}

private fun Map<String, Any?>.booleanOrFalse(key: String): Boolean = this[key] as? Boolean ?: false

private fun Map<String, Any?>.longOrZero(key: String): Long = this[key] as? Long ?: 0L

private fun Map<String, Any?>.stringSetOrEmpty(key: String): Set<String> =
    (this[key] as? List<*>)?.mapNotNull { it as? String }?.toSet().orEmpty()

private inline fun <reified T : Enum<T>> Map<String, Any?>.enumOrNull(key: String): T? =
    (this[key] as? String)?.let { name -> enumValues<T>().firstOrNull { it.name == name } }

@Suppress("LongMethod")
private fun conversationTransientUiStateSaver(isVaultOwnedThread: Boolean): Saver<ConversationTransientUiState, Any> =
    mapSaver(
        save = { state ->
            buildMap {
                put("pendingDeleteMessageId", state.pendingDeleteMessageIdState.value)
                put("showBatchDeleteDialog", state.showBatchDeleteDialogState.value)
                put("showLockToVaultDialog", state.showLockToVaultDialogState.value)
                put("localSelectedMessageIds", ArrayList(state.localSelectedMessageIdsState.value))
                put("showLocalGroupParticipantsSheet", state.showLocalGroupParticipantsSheetState.value)
                put("showLocalMessageDetailsSheet", state.showLocalMessageDetailsSheetState.value)
                put("showLocalSelectTextSheet", state.showLocalSelectTextSheetState.value)
                put("showLocalThreadGallery", state.showLocalThreadGalleryState.value)
                put("showTextSizeControlBar", state.showTextSizeControlBarState.value)
                put("showChatSnoozeSheet", state.showChatSnoozeSheetState.value)
                put("localSnoozedUntilEpochMillis", state.localSnoozedUntilEpochMillisState.value)
                put("showNotificationSettingsSheet", state.showNotificationSettingsSheetState.value)
                put("showChatThemePickerSheet", state.showChatThemePickerSheetState.value)
                put("localChatThemeColor", state.localChatThemeColorState.value?.name)
                put("showAutoDeleteTimerSheet", state.showAutoDeleteTimerSheetState.value)
                put("localAutoDeleteWindow", state.localAutoDeleteWindowState.value?.name)
                put("localChatMuted", state.localChatMutedState.value)
                put("localChatNotificationMode", state.localChatNotificationModeState.value?.name)
                put("localChatVibrationPattern", state.localChatVibrationPatternState.value?.name)
                put("editingScheduledMessageUuid", state.editingScheduledMessageUuidState.value)
                if (!isVaultOwnedThread) {
                    put("pendingInlineScheduledActionUuid", state.pendingInlineScheduledActionUuidState.value)
                    put("pendingInlineScheduledActionType", state.pendingInlineScheduledActionTypeState.value?.name)
                }
                put("showRemindMeSheet", state.showRemindMeSheetState.value)
                put("remindMeTargetMessageId", state.remindMeTargetMessageIdState.value)
                put("remindMeBlockedFormattedTime", state.remindMeBlockedFormattedTimeState.value)
                put("remindMeValidationNowMillis", state.remindMeValidationNowMillisState.longValue)
                put("localDismissedPhishingBanner", state.localDismissedPhishingBannerState.value)
                put("localDismissedUnknownSenderBanner", state.localDismissedUnknownSenderBannerState.value)
                put("showEmptySpamDialog", state.showEmptySpamDialogState.value)
                put("localReactionDetailMessageId", state.localReactionDetailMessageIdState.value)
                put("localDismissedNudgeMessageId", state.localDismissedNudgeMessageIdState.value)
                put("showGroupRenameDialog", state.showGroupRenameDialogState.value)
                if (!isVaultOwnedThread) {
                    put("localCustomGroupName", state.localCustomGroupNameState.value)
                }
                put("hasLocalCustomGroupNameOverride", state.hasLocalCustomGroupNameOverrideState.value)
                put("localGalleryHighlightedMessageId", state.localGalleryHighlightedMessageIdState.value)
                put("localDateHighlightedMessageId", state.localDateHighlightedMessageIdState.value)
                put("showJumpToDatePicker", state.showJumpToDatePickerState.value)
                put("localQuotedReplyMessageId", state.localQuotedReplyMessageIdState.value)
                put("expandedMetadataMessageId", state.expandedMetadataMessageIdState.value)
            }
        },
        restore = { saved ->
            ConversationTransientUiState().apply {
                pendingDeleteMessageIdState.value = saved["pendingDeleteMessageId"] as? String
                showBatchDeleteDialogState.value = saved.booleanOrFalse("showBatchDeleteDialog")
                showLockToVaultDialogState.value = saved.booleanOrFalse("showLockToVaultDialog")
                localSelectedMessageIdsState.value = saved.stringSetOrEmpty("localSelectedMessageIds")
                showLocalGroupParticipantsSheetState.value = saved.booleanOrFalse("showLocalGroupParticipantsSheet")
                showLocalMessageDetailsSheetState.value = saved.booleanOrFalse("showLocalMessageDetailsSheet")
                showLocalSelectTextSheetState.value = saved.booleanOrFalse("showLocalSelectTextSheet")
                showLocalThreadGalleryState.value = saved.booleanOrFalse("showLocalThreadGallery")
                showTextSizeControlBarState.value = saved.booleanOrFalse("showTextSizeControlBar")
                showChatSnoozeSheetState.value = saved.booleanOrFalse("showChatSnoozeSheet")
                localSnoozedUntilEpochMillisState.value = saved["localSnoozedUntilEpochMillis"] as? Long
                showNotificationSettingsSheetState.value = saved.booleanOrFalse("showNotificationSettingsSheet")
                showChatThemePickerSheetState.value = saved.booleanOrFalse("showChatThemePickerSheet")
                localChatThemeColorState.value = saved.enumOrNull<ChatThemeColor>("localChatThemeColor")
                showAutoDeleteTimerSheetState.value = saved.booleanOrFalse("showAutoDeleteTimerSheet")
                localAutoDeleteWindowState.value = saved.enumOrNull<ThreadAutoDeleteWindow>("localAutoDeleteWindow")
                localChatMutedState.value = saved["localChatMuted"] as? Boolean
                localChatNotificationModeState.value =
                    saved.enumOrNull<ChatNotificationMode>("localChatNotificationMode")
                localChatVibrationPatternState.value =
                    saved.enumOrNull<ConversationVibrationPattern>("localChatVibrationPattern")
                editingScheduledMessageUuidState.value = saved["editingScheduledMessageUuid"] as? String
                pendingInlineScheduledActionUuidState.value =
                    if (isVaultOwnedThread) null else saved["pendingInlineScheduledActionUuid"] as? String
                pendingInlineScheduledActionTypeState.value =
                    if (isVaultOwnedThread) {
                        null
                    } else {
                        saved.enumOrNull<InlineScheduledActionConfirmType>("pendingInlineScheduledActionType")
                    }
                showRemindMeSheetState.value = saved.booleanOrFalse("showRemindMeSheet")
                remindMeTargetMessageIdState.value = saved["remindMeTargetMessageId"] as? String
                remindMeBlockedFormattedTimeState.value = saved["remindMeBlockedFormattedTime"] as? String
                remindMeValidationNowMillisState.longValue = saved.longOrZero("remindMeValidationNowMillis")
                localDismissedPhishingBannerState.value = saved.booleanOrFalse("localDismissedPhishingBanner")
                localDismissedUnknownSenderBannerState.value =
                    saved.booleanOrFalse("localDismissedUnknownSenderBanner")
                showEmptySpamDialogState.value = saved.booleanOrFalse("showEmptySpamDialog")
                localReactionDetailMessageIdState.value = saved["localReactionDetailMessageId"] as? String
                localDismissedNudgeMessageIdState.value = saved["localDismissedNudgeMessageId"] as? String
                showGroupRenameDialogState.value = saved.booleanOrFalse("showGroupRenameDialog")
                localCustomGroupNameState.value =
                    if (isVaultOwnedThread) null else saved["localCustomGroupName"] as? String
                hasLocalCustomGroupNameOverrideState.value = saved.booleanOrFalse("hasLocalCustomGroupNameOverride")
                localGalleryHighlightedMessageIdState.value = saved["localGalleryHighlightedMessageId"] as? String
                localDateHighlightedMessageIdState.value = saved["localDateHighlightedMessageId"] as? String
                showJumpToDatePickerState.value = saved.booleanOrFalse("showJumpToDatePicker")
                localQuotedReplyMessageIdState.value = saved["localQuotedReplyMessageId"] as? String
                expandedMetadataMessageIdState.value = saved["expandedMetadataMessageId"] as? String
            }
        },
    )

@Composable
private fun rememberConversationTransientUiState(state: ConversationMoveUiState): ConversationTransientUiState {
    val threadKey = state.threadHeader.rawSender
    val transientState =
        rememberSaveable(
            threadKey,
            state.isVaultOwnedThread,
            saver = conversationTransientUiStateSaver(state.isVaultOwnedThread),
        ) {
            ConversationTransientUiState()
        }
    LaunchedEffect(
        state.isInitialLoading,
        state.isGroupMmsThread,
        state.messages,
        state.pendingScheduledMessages,
    ) {
        if (!state.isGroupMmsThread && transientState.showLocalGroupParticipantsSheetState.value) {
            transientState.showLocalGroupParticipantsSheetState.value = false
        }
        if (state.isInitialLoading) return@LaunchedEffect
        val messageIds = state.messages.mapTo(HashSet()) { it.sms.messageId }
        val pendingDeleteId = transientState.pendingDeleteMessageIdState.value
        if (pendingDeleteId != null && pendingDeleteId !in messageIds) {
            transientState.pendingDeleteMessageIdState.value = null
        }
        val remindMeId = transientState.remindMeTargetMessageIdState.value
        if (remindMeId != null && remindMeId !in messageIds) {
            transientState.remindMeTargetMessageIdState.value = null
        }
        val quotedId = transientState.localQuotedReplyMessageIdState.value
        if (quotedId != null && quotedId !in messageIds) {
            transientState.localQuotedReplyMessageIdState.value = null
        }
        val editingUuid = transientState.editingScheduledMessageUuidState.value
        if (editingUuid != null &&
            state.pendingScheduledMessages.none { it.scheduleUuid == editingUuid }
        ) {
            transientState.editingScheduledMessageUuidState.value = null
        }
        val pendingScheduledUuid = transientState.pendingInlineScheduledActionUuidState.value
        if (pendingScheduledUuid != null &&
            state.pendingScheduledMessages.none { it.scheduleUuid == pendingScheduledUuid }
        ) {
            transientState.pendingInlineScheduledActionUuidState.value = null
            transientState.pendingInlineScheduledActionTypeState.value = null
        }
    }
    return transientState
}

private class ConversationChatExportState(
    initialScope: ChatExportScope,
    private val pendingLocalExportState: MutableState<PendingLocalChatExportState>,
) {
    var showExportFormatDialog by mutableStateOf(false)
    var selectedExportFormat by mutableStateOf(ChatExportFormat.TXT)
    var pendingExportFormat: ChatExportFormat?
        get() = pendingLocalExportState.value.format
        set(value) {
            pendingLocalExportState.value = pendingLocalExportState.value.copy(format = value)
        }
    var pendingExportScope: ChatExportScope
        get() = pendingLocalExportState.value.scope
        set(value) {
            pendingLocalExportState.value = pendingLocalExportState.value.copy(scope = value)
        }
    var selectedExportScope by mutableStateOf(initialScope)
    var selectedExportDelivery by mutableStateOf(ChatExportDelivery.SAVE_TO_DEVICE)
    var selectedExportDateRange by mutableStateOf(ExportDateRangeFilter.allMessages())
    var pendingExportDateRange: ExportDateRangeFilter
        get() = pendingLocalExportState.value.dateRange
        set(value) {
            pendingLocalExportState.value = pendingLocalExportState.value.copy(dateRange = value)
        }
    var isExportInProgress by mutableStateOf(false)
    var exportProgressMessage by mutableStateOf<String?>(null)
    var exportPreviewMatchedCount by mutableStateOf<Int?>(null)
    var isCountingExportMatches by mutableStateOf(false)
    var cachedFullExportMessages by mutableStateOf<List<ExportableChatMessage>?>(null)
    var lastFailedExportRequest by mutableStateOf<PendingChatExportRequest?>(null)

    fun clearPendingExport() {
        pendingLocalExportState.value = PendingLocalChatExportState()
    }

    fun clearCacheIfIdle() {
        if (pendingExportFormat == null && !isExportInProgress) {
            cachedFullExportMessages = null
        }
    }
}

@Composable
private fun ExportPreviewCountEffect(
    state: ConversationMoveUiState,
    exportState: ConversationChatExportState,
) {
    LaunchedEffect(
        exportState.showExportFormatDialog,
        exportState.selectedExportScope,
        exportState.selectedExportDateRange,
        state.messages,
        state.hasMoreOlderMessages,
    ) {
        if (!exportState.showExportFormatDialog) {
            exportState.isCountingExportMatches = false
            exportState.exportPreviewMatchedCount = null
            exportState.clearCacheIfIdle()
            return@LaunchedEffect
        }
        val needsRemoteLoad =
            shouldLoadFullHistoryForPreview(
                state = state,
                selectedScope = exportState.selectedExportScope,
                selectedDateRange = exportState.selectedExportDateRange,
                cachedSnapshot = exportState.cachedFullExportMessages,
            )
        exportState.isCountingExportMatches = needsRemoteLoad
        if (needsRemoteLoad) {
            exportState.exportPreviewMatchedCount = null
        }
        exportState.exportPreviewMatchedCount =
            resolveFullHistoryPreviewCount(
                state = state,
                selectedScope = exportState.selectedExportScope,
                selectedDateRange = exportState.selectedExportDateRange,
                existingSnapshot = exportState.cachedFullExportMessages,
                onSnapshotLoaded = { exportState.cachedFullExportMessages = it },
            )
        exportState.isCountingExportMatches = false
    }
}

private fun deleteOrphanedLocalExportDocument(
    context: Context,
    targetUri: Uri,
    coroutineScope: CoroutineScope,
) {
    val contentResolver = context.contentResolver
    coroutineScope.launch(Dispatchers.IO) {
        runSuspendCatching { DocumentsContract.deleteDocument(contentResolver, targetUri) }
    }
}

@Composable
private fun rememberLocalExportDocumentLauncher(
    saveContext: ChatExportSaveContext,
    exportState: ConversationChatExportState,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    reportActionFeedback: (String) -> Unit,
    showExportFailureSnackbar: (String, PendingChatExportRequest) -> Unit,
) = rememberLauncherForActivityResult(CreateChatExportDocumentContract()) { targetUri ->
    val format = exportState.pendingExportFormat
    val scope = exportState.pendingExportScope
    val dateRangeFilter = exportState.pendingExportDateRange
    exportState.clearPendingExport()
    if (targetUri == null) {
        if (!exportState.isExportInProgress) exportState.cachedFullExportMessages = null
        return@rememberLauncherForActivityResult
    }
    if (format == null || exportState.isExportInProgress) {
        if (!exportState.isExportInProgress) exportState.cachedFullExportMessages = null
        deleteOrphanedLocalExportDocument(saveContext.context, targetUri, coroutineScope)
        reportActionFeedback(saveContext.feedbackStrings.interrupted)
        return@rememberLauncherForActivityResult
    }
    val request =
        PendingChatExportRequest(
            format = format,
            scope = scope,
            delivery = ChatExportDelivery.SAVE_TO_DEVICE,
            dateRangeFilter = dateRangeFilter,
        )
    val snapshotToUse = exportState.cachedFullExportMessages
    exportState.isExportInProgress = true
    exportState.exportProgressMessage =
        saveContext.resources.getString(R.string.inbox_export_saving_feedback, format.displayName)
    coroutineScope.launch {
        val result =
            try {
                executeDocumentUriExport(saveContext, targetUri, request, snapshotToUse)
            } finally {
                exportState.cachedFullExportMessages = null
                exportState.isExportInProgress = false
                exportState.exportProgressMessage = null
            }
        result
            .onSuccess { exportResult ->
                exportState.lastFailedExportRequest = null
                reportActionFeedback(resolveSavedExportFeedback(saveContext, exportResult, scope, dateRangeFilter))
            }.onFailure {
                showExportFailureSnackbar(saveContext.feedbackStrings.failed, request)
            }
    }
}

private class ChatExportLaunchCallbacks(
    val onLaunchDocumentPicker: (PendingChatExportRequest) -> Unit,
    val reportActionFeedback: (String) -> Unit,
    val showExportFailureSnackbar: (String, PendingChatExportRequest) -> Unit,
)

private fun launchShareChatExport(
    normalizedRequest: PendingChatExportRequest,
    saveContext: ChatExportSaveContext,
    exportState: ConversationChatExportState,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    callbacks: ChatExportLaunchCallbacks,
) {
    val snapshotToUse = exportState.cachedFullExportMessages
    exportState.isExportInProgress = true
    exportState.exportProgressMessage =
        saveContext.resources.getString(
            R.string.inbox_export_share_preparing_feedback,
            normalizedRequest.format.displayName,
        )
    coroutineScope.launch {
        val (shareOutcomeFeedback, shareFailed) =
            try {
                executeShareExportFlow(saveContext, normalizedRequest, snapshotToUse) {
                    exportState.lastFailedExportRequest = null
                }
            } finally {
                exportState.cachedFullExportMessages = null
                exportState.isExportInProgress = false
                exportState.exportProgressMessage = null
            }
        if (shareFailed) {
            callbacks.showExportFailureSnackbar(saveContext.feedbackStrings.shareFailed, normalizedRequest)
        } else {
            shareOutcomeFeedback?.let(callbacks.reportActionFeedback)
        }
    }
}

private fun launchChatExportRequest(
    request: PendingChatExportRequest,
    saveContext: ChatExportSaveContext,
    exportState: ConversationChatExportState,
    coroutineScope: kotlinx.coroutines.CoroutineScope,
    callbacks: ChatExportLaunchCallbacks,
) {
    if (exportState.isExportInProgress) return
    val allowShare = !saveContext.state.isVaultOwnedThread
    val effectiveDelivery = if (allowShare) request.delivery else ChatExportDelivery.SAVE_TO_DEVICE
    val normalizedRequest = request.copy(delivery = effectiveDelivery)
    when {
        saveContext.state.messages.isEmpty() && !saveContext.state.hasMoreOlderMessages ->
            callbacks.reportActionFeedback(saveContext.feedbackStrings.empty)

        effectiveDelivery == ChatExportDelivery.SHARE && allowShare ->
            launchShareChatExport(normalizedRequest, saveContext, exportState, coroutineScope, callbacks)

        else -> {
            val emptyRangeFeedback = saveContext.feedbackStrings.emptyFor(normalizedRequest.dateRangeFilter)
            validateSaveToDeviceExport(
                state = saveContext.state,
                request = normalizedRequest,
                cachedSnapshot = exportState.cachedFullExportMessages,
                coroutineScope = coroutineScope,
                callbacks =
                    SaveToDeviceValidationCallbacks(
                        onLoadingChanged = { isLoading ->
                            exportState.isExportInProgress = isLoading
                            exportState.exportProgressMessage =
                                if (isLoading) saveContext.feedbackStrings.loadingFullHistory else null
                        },
                        onLaunchPicker = { callbacks.onLaunchDocumentPicker(normalizedRequest) },
                        onLoadedAndLaunchPicker = {
                            exportState.cachedFullExportMessages = it
                            callbacks.onLaunchDocumentPicker(normalizedRequest)
                        },
                        onEmptyRange = { callbacks.reportActionFeedback(emptyRangeFeedback) },
                        onEmptyRangeClearingCache = {
                            exportState.cachedFullExportMessages = null
                            callbacks.reportActionFeedback(emptyRangeFeedback)
                        },
                        onLoadFailed = {
                            exportState.cachedFullExportMessages = null
                            callbacks.showExportFailureSnackbar(saveContext.feedbackStrings.failed, normalizedRequest)
                        },
                    ),
            )
        }
    }
}

@Composable
private fun rememberConversationChatExportHandle(
    state: ConversationMoveUiState,
    effectiveHeaderDisplayTitle: String,
    snackbarHostState: SnackbarHostState,
    reportActionFeedback: (String) -> Unit,
): ConversationChatExportHandle {
    val context = LocalContext.current
    val resources = LocalResources.current
    val coroutineScope = rememberCoroutineScope()
    val accessibilityManager = LocalAccessibilityManager.current
    val initialScope = if (state.hasMoreOlderMessages) ChatExportScope.FULL_CONVERSATION else ChatExportScope.LOADED_ONLY
    val pendingLocalExportState =
        rememberSaveable(state.threadHeader.rawSender, stateSaver = PendingLocalChatExportStateSaver) {
            mutableStateOf(PendingLocalChatExportState())
        }
    val exportState =
        remember(state.threadHeader.rawSender, pendingLocalExportState) {
            ConversationChatExportState(initialScope, pendingLocalExportState)
        }
    LaunchedEffect(state.threadHeader.rawSender, state.hasMoreOlderMessages) {
        exportState.selectedExportScope = initialScope
    }
    LaunchedEffect(state.threadHeader.rawSender, state.isVaultOwnedThread) {
        exportState.selectedExportDelivery = ChatExportDelivery.SAVE_TO_DEVICE
    }
    LaunchedEffect(state.threadHeader.rawSender, state.messages) {
        exportState.cachedFullExportMessages = null
    }
    val feedbackStrings =
        ChatExportFeedbackStrings(
            empty = stringResource(R.string.inbox_export_empty_feedback),
            dateRangeEmpty = stringResource(R.string.inbox_export_date_range_empty_feedback),
            failed = stringResource(R.string.inbox_export_failed_feedback),
            shareFailed = stringResource(R.string.inbox_export_share_failed_feedback),
            retryCta = stringResource(R.string.inbox_retry_cta),
            loadingFullHistory = stringResource(R.string.inbox_export_loading_full_history_feedback),
            interrupted = stringResource(R.string.inbox_export_interrupted_feedback),
        )
    val saveContext =
        ChatExportSaveContext(
            context = context,
            resources = resources,
            state = state,
            conversationTitle = effectiveHeaderDisplayTitle,
            feedbackStrings = feedbackStrings,
        )
    ExportPreviewCountEffect(state = state, exportState = exportState)

    lateinit var launchChatExport: (PendingChatExportRequest) -> Unit
    val showExportFailureSnackbar: (String, PendingChatExportRequest) -> Unit = { errorMessage, failedRequest ->
        exportState.lastFailedExportRequest = failedRequest
        coroutineScope.launch {
            snackbarHostState.currentSnackbarData?.dismiss()
            val result =
                showAccessibleActionSnackbar(
                    snackbarHostState = snackbarHostState,
                    accessibilityManager = accessibilityManager,
                    message = errorMessage,
                    actionLabel = feedbackStrings.retryCta,
                )
            if (result == SnackbarResult.ActionPerformed) {
                launchChatExport(exportState.lastFailedExportRequest ?: failedRequest)
            }
        }
    }
    val localExportDocumentLauncher =
        rememberLocalExportDocumentLauncher(
            saveContext = saveContext,
            exportState = exportState,
            coroutineScope = coroutineScope,
            reportActionFeedback = reportActionFeedback,
            showExportFailureSnackbar = showExportFailureSnackbar,
        )
    launchChatExport = { request ->
        launchChatExportRequest(
            request = request,
            saveContext = saveContext,
            exportState = exportState,
            coroutineScope = coroutineScope,
            callbacks =
                ChatExportLaunchCallbacks(
                    onLaunchDocumentPicker = { normalizedRequest ->
                        exportState.pendingExportFormat = normalizedRequest.format
                        exportState.pendingExportScope = normalizedRequest.scope
                        exportState.pendingExportDateRange = normalizedRequest.dateRangeFilter
                        val suggestedName =
                            buildSanitizedExportFilename(effectiveHeaderDisplayTitle, normalizedRequest.format)
                        runCatching {
                            localExportDocumentLauncher.launch(
                                CreateExportDocumentRequest(normalizedRequest.format, suggestedName),
                            )
                        }.onFailure {
                            exportState.clearPendingExport()
                            exportState.cachedFullExportMessages = null
                            showExportFailureSnackbar(feedbackStrings.failed, normalizedRequest)
                        }
                    },
                    reportActionFeedback = reportActionFeedback,
                    showExportFailureSnackbar = showExportFailureSnackbar,
                ),
        )
    }

    if (exportState.showExportFormatDialog) {
        ConversationChatExportDialogHost(
            conversationTitle = effectiveHeaderDisplayTitle,
            messageCount = state.messages.size,
            hasMoreOlderMessages = state.hasMoreOlderMessages,
            allowShare = !state.isVaultOwnedThread,
            selectedFormat = exportState.selectedExportFormat,
            selectedScope = exportState.selectedExportScope,
            selectedDelivery = exportState.selectedExportDelivery,
            onSelectScope = { exportState.selectedExportScope = it },
            onSelectDelivery = { exportState.selectedExportDelivery = it },
            onSelectFormat = { exportState.selectedExportFormat = it },
            selectedDateRange = exportState.selectedExportDateRange,
            onSelectDateRange = { exportState.selectedExportDateRange = it },
            matchedMessageCount = exportState.exportPreviewMatchedCount,
            isCountingMatches = exportState.isCountingExportMatches,
            onConfirmExport = { request ->
                exportState.showExportFormatDialog = false
                launchChatExport(request)
            },
            onDismiss = {
                exportState.showExportFormatDialog = false
                exportState.clearCacheIfIdle()
            },
        )
    }

    return ConversationChatExportHandle(
        exportProgressMessage = exportState.exportProgressMessage,
        openExportDialog = {
            if (!exportState.isExportInProgress) {
                exportState.showExportFormatDialog = true
            }
        },
    )
}

@Composable
private fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) {
        runCatching {
            Settings.Global.getFloat(
                context.contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ) == 0f
        }.getOrDefault(false)
    }
}

internal fun computeUnreadDividerAnchorOffsetPx(
    viewportHeightPx: Int,
    beforeContentPaddingPx: Int,
    afterContentPaddingPx: Int,
    dividerReservedHeightPx: Int,
): Int {
    val availableHeightPx =
        (viewportHeightPx - beforeContentPaddingPx - afterContentPaddingPx - dividerReservedHeightPx)
            .coerceAtLeast(0)
    return -availableHeightPx
}

private const val UNREAD_DIVIDER_VERTICAL_CHROME_DP = 36
private const val UNREAD_DIVIDER_LABEL_RESERVE_SP = 24

@Composable
@Suppress("CyclomaticComplexMethod")
private fun ConversationMessageTimelineViewport(
    state: ConversationMoveUiState,
    messageListState: ConversationMessageListState,
    effectiveHighlightedMessageId: String?,
    effectiveHighlightJumpNonce: Int,
    selectedItem: EvaluatedSmsMessage?,
    currentEffectiveSelectedIdsState: State<Set<String>>,
    currentExpandedMetadataMessageIdState: State<String?>,
    effectiveMultiSelectActive: Boolean,
    effectiveSearchOpen: Boolean,
    effectiveSearchQuery: String,
    chatBubblePalette: ResolvedChatBubblePalette?,
    chatWallpaper: ChatWallpaperConfig = ChatWallpaperConfig.DEFAULT,
    hasPhishingBanner: Boolean,
    activePhishingBanner: PhishingBanner?,
    pinchToZoomEnabled: Boolean,
    localChatFontScale: Float,
    onPinchingChatFontScaleChange: (Boolean) -> Unit,
    onLocalChatFontScaleChange: (Float) -> Unit,
    onCommitChatFontScale: (Float) -> Unit,
    onLoadOlderMessages: () -> Unit,
    onEditScheduledMessage: (InlineScheduledMessageUiModel) -> Unit,
    onSendScheduledMessageNow: ((String) -> Unit)?,
    onCancelScheduledMessage: ((String) -> Unit)?,
    onBlockSender: () -> Unit,
    onReportNotSpam: () -> Unit,
    onRequestEmptySpam: () -> Unit,
    rowCallbacks: ConversationRowCallbacks,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val coroutineScope = rememberCoroutineScope()
    val currentLocalChatFontScale by rememberUpdatedState(localChatFontScale)
    val currentOnCommitChatFontScale by rememberUpdatedState(onCommitChatFontScale)
    val hasDatePill =
        messageListState.timelineItems.isNotEmpty() && !messageListState.usePerDaySeparators && state.dateLabel.isNotBlank()
    val reversedTimelineItems =
        remember(messageListState.timelineItems) {
            messageListState.timelineItems.asReversed()
        }
    val reversedPendingScheduledMessages =
        remember(state.pendingScheduledMessages) {
            state.pendingScheduledMessages.asReversed()
        }
    val scheduledCount = reversedPendingScheduledMessages.size
    val listState = rememberLazyListState()
    var previousNewestMessageKey by remember(state.threadHeader.rawSender) { mutableStateOf<String?>(null) }
    var hasInitializedScroll by remember(state.threadHeader.rawSender) { mutableStateOf(false) }
    var hasAnchoredInitialUnread by remember(state.threadHeader.rawSender) { mutableStateOf(false) }
    var hasSeededInitialUnread by remember(state.threadHeader.rawSender) { mutableStateOf(false) }
    var trackedUnseenInboundIds by remember(state.threadHeader.rawSender) { mutableStateOf(emptySet<String>()) }
    var lastScrolledHighlightKey by remember(state.threadHeader.rawSender) {
        mutableStateOf<Pair<String, Int>?>(null)
    }

    val currentTimelineItems by rememberUpdatedState(reversedTimelineItems)
    val currentOnLoadOlderMessages by rememberUpdatedState(onLoadOlderMessages)
    val isAwaitingInitialUnreadAnchor =
        !hasAnchoredInitialUnread &&
            effectiveHighlightedMessageId.isNullOrBlank() &&
            !state.firstUnreadMessageId.isNullOrBlank() &&
            reversedTimelineItems.any { it is ConversationTimelineItem.UnreadDivider }

    LaunchedEffect(
        state.threadHeader.rawSender,
        state.firstUnreadMessageId,
        state.unreadMessageCount,
        reversedTimelineItems,
    ) {
        if (hasSeededInitialUnread || state.unreadMessageCount <= 0 || reversedTimelineItems.isEmpty()) {
            return@LaunchedEffect
        }
        val seededIds =
            seedInitialUnreadInboundIds(
                reversedTimelineItems = reversedTimelineItems,
                firstUnreadMessageId = state.firstUnreadMessageId,
                unreadMessageCount = state.unreadMessageCount,
            )
        if (seededIds.isNotEmpty()) {
            trackedUnseenInboundIds = trackedUnseenInboundIds + seededIds
            hasSeededInitialUnread = true
        }
    }

    LaunchedEffect(
        effectiveHighlightedMessageId,
        effectiveHighlightJumpNonce,
        reversedTimelineItems,
        scheduledCount,
        state.hasMoreOlderMessages,
        state.isLoadingOlderMessages,
    ) {
        val targetId = effectiveHighlightedMessageId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        val targetKey = targetId to effectiveHighlightJumpNonce
        if (targetKey == lastScrolledHighlightKey) return@LaunchedEffect
        val targetReversedIndex =
            reversedTimelineItems.indexOfFirst { item ->
                item is ConversationTimelineItem.MessageItem &&
                    item.entry.item.sms.messageId == targetId
            }
        val canPaginateOlder = state.hasMoreOlderMessages && !state.isLoadingOlderMessages
        val isSearchSettled = !state.isThreadSearchJumpCapped && !state.isSearchingThreadHistory
        if (targetReversedIndex >= 0) {
            listState.scrollToItem(index = (scheduledCount + targetReversedIndex).coerceAtLeast(0))
            lastScrolledHighlightKey = targetKey
        } else if (canPaginateOlder && isSearchSettled) {
            currentOnLoadOlderMessages()
        }
    }

    val density = LocalDensity.current
    val reducedMotionEnabled = rememberReducedMotionEnabled()

    LaunchedEffect(
        state.firstUnreadMessageId,
        effectiveHighlightedMessageId,
        reversedTimelineItems,
        scheduledCount,
    ) {
        if (hasAnchoredInitialUnread || !effectiveHighlightedMessageId.isNullOrBlank()) {
            return@LaunchedEffect
        }
        if (state.firstUnreadMessageId.isNullOrBlank() || reversedTimelineItems.isEmpty()) {
            return@LaunchedEffect
        }
        val unreadDividerIndex =
            reversedTimelineItems.indexOfFirst { it is ConversationTimelineItem.UnreadDivider }
        if (unreadDividerIndex >= 0) {
            val layoutInfo =
                snapshotFlow { listState.layoutInfo }
                    .first { it.viewportSize.height > 0 }
            val dividerReservedHeightPx =
                with(density) {
                    (UNREAD_DIVIDER_VERTICAL_CHROME_DP.dp.toPx() + UNREAD_DIVIDER_LABEL_RESERVE_SP.sp.toPx())
                        .roundToInt()
                }
            val anchorOffsetPx =
                computeUnreadDividerAnchorOffsetPx(
                    viewportHeightPx = layoutInfo.viewportSize.height,
                    beforeContentPaddingPx = layoutInfo.beforeContentPadding,
                    afterContentPaddingPx = layoutInfo.afterContentPadding,
                    dividerReservedHeightPx = dividerReservedHeightPx,
                )
            listState.scrollToItem(
                index = (scheduledCount + unreadDividerIndex).coerceAtLeast(0),
                scrollOffset = anchorOffsetPx,
            )
            hasAnchoredInitialUnread = true
        }
    }

    LaunchedEffect(reversedTimelineItems, scheduledCount, state.isInitialLoading) {
        val currentNewestMessage =
            reversedTimelineItems
                .firstOrNull { it is ConversationTimelineItem.MessageItem } as? ConversationTimelineItem.MessageItem
        val currentNewestKey = currentNewestMessage?.key
        val prevNewestKey = previousNewestMessageKey
        val newestChanged = prevNewestKey != null && currentNewestKey != null && prevNewestKey != currentNewestKey
        if (newestChanged) {
            val isNearBottom =
                listState.firstVisibleItemIndex <= scheduledCount + 1 &&
                    !listState.isScrollInProgress
            val isNewestOutbound = currentNewestMessage.entry.outboundMeta != null
            if (isNearBottom || isNewestOutbound) {
                listState.scrollToItem(0)
                trackedUnseenInboundIds = emptySet()
            } else {
                val newlyArrivedInboundIds =
                    collectNewlyArrivedInboundIds(
                        reversedTimelineItems = reversedTimelineItems,
                        previousNewestKey = prevNewestKey,
                    )
                if (newlyArrivedInboundIds.isNotEmpty()) {
                    trackedUnseenInboundIds = trackedUnseenInboundIds + newlyArrivedInboundIds
                }
            }
        }
        previousNewestMessageKey = currentNewestKey
        if (reversedTimelineItems.isNotEmpty() && !state.isInitialLoading) {
            hasInitializedScroll = true
        }
    }

    LaunchedEffect(listState, isAwaitingInitialUnreadAnchor, state.threadHeader.rawSender) {
        if (isAwaitingInitialUnreadAnchor) return@LaunchedEffect
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            Triple(
                layoutInfo.totalItemsCount,
                listState.canScrollBackward,
                layoutInfo.visibleItemsInfo.mapNotNull { it.key as? String }.toSet(),
            )
        }.collect { (totalItemsCount, canScrollBackward, visibleKeys) ->
            if (totalItemsCount <= 0 || trackedUnseenInboundIds.isEmpty()) return@collect
            if (!canScrollBackward) {
                trackedUnseenInboundIds = emptySet()
            } else if (visibleKeys.isNotEmpty()) {
                val remaining = trackedUnseenInboundIds - visibleKeys
                if (remaining.size != trackedUnseenInboundIds.size) {
                    trackedUnseenInboundIds = remaining
                }
            }
        }
    }

    LaunchedEffect(
        listState,
        state.hasMoreOlderMessages,
        state.isLoadingOlderMessages,
        state.isInitialLoading,
        hasInitializedScroll,
    ) {
        val isReadyForPagination = hasInitializedScroll && !state.isInitialLoading
        val canLoadOlder = state.hasMoreOlderMessages && !state.isLoadingOlderMessages
        if (!isReadyForPagination || !canLoadOlder) {
            return@LaunchedEffect
        }
        snapshotFlow {
            val layoutInfo = listState.layoutInfo
            Triple(
                listState.isScrollInProgress,
                layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1,
                layoutInfo.totalItemsCount,
            )
        }.collect { (isScrolling, lastVisibleItemIndex, totalItemsCount) ->
            val isNearTop =
                isScrolling &&
                    totalItemsCount > 0 &&
                    lastVisibleItemIndex >= (totalItemsCount - 4).coerceAtLeast(0) &&
                    currentTimelineItems.isNotEmpty()
            if (isNearTop) {
                currentOnLoadOlderMessages()
            }
        }
    }

    val unreadBelowViewportCount by remember(listState, reversedTimelineItems, scheduledCount) {
        derivedStateOf {
            countTrackedUnseenInboundBelowViewport(
                reversedTimelineItems = reversedTimelineItems,
                scheduledCount = scheduledCount,
                firstVisibleItemIndex = listState.firstVisibleItemIndex,
                trackedUnseenIds = trackedUnseenInboundIds,
            )
        }
    }
    val showJumpToLatest by remember(listState, scheduledCount) {
        derivedStateOf {
            listState.layoutInfo.totalItemsCount > 0 &&
                listState.canScrollBackward &&
                (
                    listState.firstVisibleItemIndex >= scheduledCount + JUMP_TO_LATEST_ITEM_THRESHOLD ||
                        unreadBelowViewportCount > 0
                )
        }
    }
    val availableSimsHolder =
        remember(state.availableSims) {
            AvailableSimsHolder(state.availableSims)
        }
    val isDarkBubbleTheme = colors.surface.luminance() < 0.5f
    val incomingBubbleSurface = chatBubblePalette?.incomingContainer ?: colors.surfaceContainerHigh
    val resolvedBubbleSimColorsBySubId =
        remember(state.availableSims, incomingBubbleSurface, isDarkBubbleTheme) {
            InboxSimColorResolver.resolveColorsForSims(
                availableSims = state.availableSims,
                surfaceColor = incomingBubbleSurface,
                isDarkTheme = isDarkBubbleTheme,
            )
        }
    val currentStarredIdsState = rememberUpdatedState(state.starredMessageIds)
    val currentHighlightedMessageIdState = rememberUpdatedState(effectiveHighlightedMessageId)
    val sheetHighlightedMessageId =
        if (state.activeSheetMode != ActiveSheetMode.NONE) {
            selectedItem?.sms?.messageId
        } else {
            null
        }
    val currentSheetHighlightedMessageIdState = rememberUpdatedState(sheetHighlightedMessageId)
    val activeSearchQuery = if (effectiveSearchOpen) effectiveSearchQuery else ""
    val suppressEntityActionChips = state.isSpamThread || hasPhishingBanner
    val swipeToReplyEnabled = !effectiveMultiSelectActive
    val isGroupMmsThread = state.isGroupMmsThread
    val dateLabel = state.dateLabel

    val hasActiveWallpaper = !chatWallpaper.isDefault

    Box(modifier = modifier) {
        ConversationWallpaperLayer(
            wallpaper = chatWallpaper,
            modifier = Modifier.fillMaxSize(),
        )
        when {
            state.isInitialLoading && state.messages.isEmpty() -> {
                ConversationLoadingSkeleton(
                    modifier = Modifier.fillMaxSize(),
                )
            }

            !state.isInitialLoading &&
                state.messages.isEmpty() &&
                reversedPendingScheduledMessages.isEmpty() -> {
                ConversationEmptyState(
                    hasWallpaper = hasActiveWallpaper,
                    modifier = Modifier.fillMaxSize(),
                )
            }

            else -> {
                LazyColumn(
                    state = listState,
                    reverseLayout = true,
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .testTag("conversation_message_list")
                            .pointerInput(pinchToZoomEnabled) {
                                if (!pinchToZoomEnabled) return@pointerInput
                                awaitEachGesture {
                                    awaitFirstDown(requireUnconsumed = false)
                                    var gestureDidZoom = false
                                    var activeScale = currentLocalChatFontScale
                                    try {
                                        do {
                                            val event = awaitPointerEvent()
                                            if (event.changes.count { it.pressed } >= 2) {
                                                onPinchingChatFontScaleChange(true)
                                                val zoomChange = event.calculateZoom()
                                                if (zoomChange.isFinite() && zoomChange != 1f) {
                                                    val nextScale = sanitizeChatFontScale(activeScale * zoomChange)
                                                    if (nextScale != activeScale) {
                                                        activeScale = nextScale
                                                        onLocalChatFontScaleChange(nextScale)
                                                        gestureDidZoom = true
                                                    }
                                                    event.changes.forEach { change ->
                                                        if (change.pressed) {
                                                            change.consume()
                                                        }
                                                    }
                                                }
                                            }
                                        } while (event.changes.any { it.pressed })
                                    } finally {
                                        onPinchingChatFontScaleChange(false)
                                        if (gestureDidZoom) {
                                            currentOnCommitChatFontScale(activeScale)
                                        }
                                    }
                                }
                            },
                    contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
                ) {
                    conversationTimelineListItems(
                        reversedPendingScheduledMessages = reversedPendingScheduledMessages,
                        reversedTimelineItems = reversedTimelineItems,
                        hasPhishingBanner = hasPhishingBanner,
                        hasDatePill = hasDatePill,
                        slots =
                            ConversationTimelineListSlots(
                                scheduledMessageContent = { scheduled ->
                                    InlineScheduledMessageCard(
                                        scheduled = scheduled,
                                        onEditClick = { onEditScheduledMessage(scheduled) },
                                        onSendNowClick = {
                                            onSendScheduledMessageNow?.invoke(scheduled.scheduleUuid)
                                        },
                                        onCancelClick = {
                                            onCancelScheduledMessage?.invoke(scheduled.scheduleUuid)
                                        },
                                        modifier = Modifier.padding(top = 8.dp),
                                    )
                                },
                                timelineItemContent = { timelineItem ->
                                    when (timelineItem) {
                                        is ConversationTimelineItem.DayHeader -> {
                                            ConversationDateSeparator(
                                                label = timelineItem.label,
                                                hasWallpaper = hasActiveWallpaper,
                                                modifier =
                                                    Modifier.padding(
                                                        top = if (timelineItem.isFirst) 2.dp else 16.dp,
                                                        bottom = 10.dp,
                                                    ),
                                            )
                                        }

                                        is ConversationTimelineItem.UnreadDivider -> {
                                            ConversationUnreadDivider(
                                                unreadCount = timelineItem.unreadCount,
                                                modifier = Modifier.padding(vertical = 10.dp),
                                            )
                                        }

                                        is ConversationTimelineItem.MessageItem -> {
                                            val entry = timelineItem.entry
                                            val itemResolvedSimColors =
                                                if (entry.messageSubId >= 0) {
                                                    resolvedBubbleSimColorsBySubId[entry.messageSubId]
                                                } else {
                                                    null
                                                }
                                            ConversationMessageSelectionSlot(
                                                entry = entry,
                                                selectedIdsState = currentEffectiveSelectedIdsState,
                                                starredIdsState = currentStarredIdsState,
                                                highlightedMessageIdState = currentHighlightedMessageIdState,
                                                sheetHighlightedMessageIdState = currentSheetHighlightedMessageIdState,
                                                expandedMetadataMessageIdState = currentExpandedMetadataMessageIdState,
                                                resolvedSimColors = itemResolvedSimColors,
                                                availableSims = availableSimsHolder,
                                                searchQuery = activeSearchQuery,
                                                chatFontScale = localChatFontScale,
                                                chatBubblePalette = chatBubblePalette,
                                                suppressEntityActionChips = suppressEntityActionChips,
                                                swipeToReplyEnabled = swipeToReplyEnabled,
                                                callbacks = rowCallbacks,
                                            )
                                        }
                                    }
                                },
                                // Requirement 2: Phishing banner when OTP or banking text arrives on -P
                                phishingBannerContent = {
                                    PromotionalPhishingWarningBanner(
                                        banner = checkNotNull(activePhishingBanner),
                                        onBlockSender = if (!isGroupMmsThread) onBlockSender else null,
                                        onReportNotSpam = onReportNotSpam,
                                        onEmptySpam = onRequestEmptySpam,
                                        modifier = Modifier.padding(bottom = 12.dp),
                                    )
                                },
                                datePillContent = {
                                    ConversationDateSeparator(
                                        label = dateLabel,
                                        modifier = Modifier.padding(top = 2.dp, bottom = 12.dp),
                                    )
                                },
                            ),
                    )
                }

                AnimatedVisibility(
                    visible = showJumpToLatest,
                    enter =
                        if (reducedMotionEnabled) {
                            EnterTransition.None
                        } else {
                            fadeIn(animationSpec = tween(durationMillis = JUMP_TO_LATEST_ENTER_DURATION_MS)) +
                                slideInVertically(
                                    animationSpec = tween(durationMillis = JUMP_TO_LATEST_ENTER_DURATION_MS),
                                ) { fullHeight -> fullHeight / 3 }
                        },
                    exit =
                        if (reducedMotionEnabled) {
                            ExitTransition.None
                        } else {
                            fadeOut(animationSpec = tween(durationMillis = JUMP_TO_LATEST_EXIT_DURATION_MS)) +
                                slideOutVertically(
                                    animationSpec = tween(durationMillis = JUMP_TO_LATEST_EXIT_DURATION_MS),
                                ) { fullHeight -> fullHeight / 3 }
                        },
                    modifier =
                        Modifier
                            .align(Alignment.BottomEnd)
                            .padding(16.dp),
                ) {
                    ConversationJumpToLatestButton(
                        unreadCount = unreadBelowViewportCount,
                        onClick = {
                            trackedUnseenInboundIds = emptySet()
                            coroutineScope.launch {
                                listState.animateScrollToItem(0)
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConversationRemindMeSheetHost(
    rawSender: String,
    targetMessage: EvaluatedSmsMessage?,
    canPostNotifications: Boolean,
    onOpenNotificationSettings: () -> Unit,
    onSchedule: (RemindMeScheduleRequest) -> Unit,
    onDismiss: () -> Unit,
    nowProvider: () -> Long = System::currentTimeMillis,
    externalValidationNowMillis: Long = 0L,
) {
    val defaultSender = rawSender.trim()
    val defaultSnippet =
        targetMessage
            ?.sms
            ?.body
            ?.trim()
            ?.take(80)
            .orEmpty()
    val defaultNotePlaceholder =
        if (defaultSnippet.isNotEmpty()) {
            stringResource(
                R.string.inbox_reminder_follow_up_with_snippet_format,
                defaultSender,
                defaultSnippet,
            )
        } else if (defaultSender.isNotEmpty()) {
            stringResource(R.string.inbox_reminder_follow_up_format, defaultSender)
        } else {
            stringResource(R.string.inbox_remind_me_note_placeholder_fallback)
        }
    RemindMeBottomSheet(
        previewText = targetMessage?.sms?.body,
        defaultNotePlaceholder = defaultNotePlaceholder,
        onSchedule = onSchedule,
        onDismiss = onDismiss,
        showNotificationPermissionBlockedBanner = !canPostNotifications,
        onOpenNotificationSettings = onOpenNotificationSettings,
        nowProvider = nowProvider,
        externalValidationNowMillis = externalValidationNowMillis,
    )
}

@Composable
private fun ConversationStatusBanners(
    pendingUndo: ConversationUndoAction?,
    onUndo: () -> Unit,
    onDismissUndo: () -> Unit,
    exportProgressMessage: String?,
    remindMeBlockedMessage: String?,
    canPostNotifications: Boolean,
    onOpenNotificationSettings: () -> Unit,
    actionFeedback: String?,
    onDismissActionFeedback: () -> Unit,
    mmsStatusMessage: String?,
    canRetryReplySend: Boolean,
    onRetryReplySend: () -> Unit,
    onDismissMmsStatus: () -> Unit,
    promoOptOutErrorMessage: String? = null,
    onRetryPromoOptOutPersistence: (() -> Unit)? = null,
    onDismissPromoOptOutError: (() -> Unit)? = null,
    scheduleConfirmationMessage: String?,
    onOpenSchedulerClick: () -> Unit,
    onDismissScheduleConfirmation: () -> Unit,
    snackbarHostState: SnackbarHostState,
    pendingDelayedSend: PendingDelayedSmsSend?,
    onCancelDelayedSend: () -> Unit,
    onSendDelayedNow: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    pendingUndo?.let { undoAction ->
        ConversationUndoBanner(
            action = undoAction,
            onUndo = onUndo,
            onDismiss = onDismissUndo,
        )
    }

    exportProgressMessage?.let { progressText ->
        AccessibleStatusBanner(
            message = progressText,
            severity = AccessibleStatusBannerSeverity.Progress,
            modifier = Modifier.testTag("conversation_export_progress_banner"),
            progressContent = {
                AccessibleProgressIndicator(
                    contentDescription = progressText,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
        )
    }

    val activeRemindMeBlockedMessage =
        remindMeBlockedMessage.takeUnless { canPostNotifications }
    activeRemindMeBlockedMessage?.let { blockedMessage ->
        NotificationPermissionBlockedBanner(
            message = blockedMessage,
            onOpenSettings = onOpenNotificationSettings,
            bannerTestTag = "conversation_remind_me_permission_blocked_banner",
            settingsButtonTestTag = "conversation_remind_me_open_settings_button",
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }

    actionFeedback
        ?.takeUnless { activeRemindMeBlockedMessage != null && it == activeRemindMeBlockedMessage }
        ?.let { feedback ->
            AccessibleStatusBanner(
                message = feedback,
                severity = AccessibleStatusBannerSeverity.Info,
                modifier = Modifier.testTag("conversation_action_feedback_banner"),
                hasInteractiveTrailingContent = true,
                trailingContent = {
                    TextButton(
                        onClick = onDismissActionFeedback,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(stringResource(R.string.inbox_action_ok), color = colors.primary)
                    }
                },
            )
        }

    mmsStatusMessage?.let { statusText ->
        AccessibleStatusBanner(
            message = statusText,
            severity = AccessibleStatusBannerSeverity.Error,
            modifier = Modifier.testTag("conversation_mms_status_banner"),
            hasInteractiveTrailingContent = true,
            trailingContent = {
                if (canRetryReplySend) {
                    TextButton(
                        onClick = onRetryReplySend,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("conversation_mms_status_retry_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_mms_status_retry),
                            color = colors.primary,
                        )
                    }
                }
                TextButton(
                    onClick = onDismissMmsStatus,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_mms_status_dismiss),
                        color = colors.error,
                    )
                }
            },
        )
    }

    promoOptOutErrorMessage?.let { errorText ->
        AccessibleStatusBanner(
            message = errorText,
            severity = AccessibleStatusBannerSeverity.Error,
            modifier = Modifier.testTag("conversation_promo_opt_out_error_banner"),
            hasInteractiveTrailingContent = true,
            trailingContent = {
                onRetryPromoOptOutPersistence?.let { onRetry ->
                    TextButton(
                        onClick = onRetry,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("conversation_promo_opt_out_retry_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_mms_status_retry),
                            color = colors.primary,
                        )
                    }
                }
                onDismissPromoOptOutError?.let { onDismiss ->
                    TextButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("conversation_promo_opt_out_dismiss_button"),
                    ) {
                        Text(
                            text = stringResource(R.string.inbox_mms_status_dismiss),
                            color = colors.error,
                        )
                    }
                }
            },
        )
    }

    scheduleConfirmationMessage?.let { confirmationText ->
        AccessibleStatusBanner(
            message = confirmationText,
            severity = AccessibleStatusBannerSeverity.Info,
            modifier = Modifier.testTag("conversation_schedule_confirmation_banner"),
            hasInteractiveTrailingContent = true,
            trailingContent = {
                TextButton(
                    onClick = onOpenSchedulerClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("conversation_open_scheduler_button"),
                ) {
                    Text(stringResource(R.string.inbox_schedule_view_queue), color = colors.primary)
                }
                TextButton(
                    onClick = onDismissScheduleConfirmation,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        stringResource(R.string.inbox_schedule_dismiss),
                        color = colors.onSecondaryContainer,
                    )
                }
            },
        )
    }

    SnackbarHost(
        hostState = snackbarHostState,
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp)
                .testTag("conversation_snackbar_host"),
    )

    pendingDelayedSend?.let { delayedSend ->
        ConversationDelayedSendBanner(
            pendingSend = delayedSend,
            onCancelClick = onCancelDelayedSend,
            onSendNowClick = onSendDelayedNow,
        )
    }
}

@Composable
private fun ConversationGroupRenameDialogHost(
    state: ConversationMoveUiState,
    effectiveCustomGroupName: String?,
    onRenameGroup: (String?) -> Unit,
    onDismiss: () -> Unit,
) {
    val fallbackTitle =
        if (state.groupParticipants.isNotEmpty()) {
            formatGroupParticipantTitle(state.groupParticipants, state.groupTotalPeopleCount)
        } else {
            state.threadHeader.rawSender
        }
    GroupRenameDialog(
        currentName = effectiveCustomGroupName,
        fallbackTitle = fallbackTitle,
        onSave = onRenameGroup,
        onDismiss = onDismiss,
    )
}

@Composable
private fun ConversationChatExportDialogHost(
    conversationTitle: String,
    messageCount: Int,
    hasMoreOlderMessages: Boolean,
    allowShare: Boolean,
    selectedFormat: ChatExportFormat,
    selectedScope: ChatExportScope,
    selectedDelivery: ChatExportDelivery,
    onSelectScope: (ChatExportScope) -> Unit,
    onSelectDelivery: (ChatExportDelivery) -> Unit,
    onSelectFormat: (ChatExportFormat) -> Unit,
    selectedDateRange: ExportDateRangeFilter,
    onSelectDateRange: (ExportDateRangeFilter) -> Unit,
    matchedMessageCount: Int? = null,
    isCountingMatches: Boolean = false,
    onConfirmExport: (PendingChatExportRequest) -> Unit,
    onDismiss: () -> Unit,
) {
    val effectiveDelivery =
        if (allowShare) selectedDelivery else ChatExportDelivery.SAVE_TO_DEVICE
    ChatExportFormatDialog(
        conversationTitle = conversationTitle,
        messageCount = messageCount,
        selectedFormat = selectedFormat,
        hasMoreOlderMessages = hasMoreOlderMessages,
        selectedScope = selectedScope,
        onSelectScope = onSelectScope,
        allowShare = allowShare,
        selectedDelivery = effectiveDelivery,
        onSelectDelivery = { delivery ->
            onSelectDelivery(if (allowShare) delivery else ChatExportDelivery.SAVE_TO_DEVICE)
        },
        onSelectFormat = onSelectFormat,
        selectedDateRange = selectedDateRange,
        onSelectDateRange = onSelectDateRange,
        matchedMessageCount = matchedMessageCount,
        isCountingMatches = isCountingMatches,
        onConfirmExport = {
            onConfirmExport(
                PendingChatExportRequest(
                    format = selectedFormat,
                    scope = selectedScope,
                    delivery = effectiveDelivery,
                    dateRangeFilter = selectedDateRange,
                ),
            )
        },
        onDismiss = onDismiss,
    )
}

private data class PendingChatExportRequest(
    val format: ChatExportFormat,
    val scope: ChatExportScope,
    val delivery: ChatExportDelivery,
    val dateRangeFilter: ExportDateRangeFilter = ExportDateRangeFilter.allMessages(),
)

@Composable
private fun ConversationEditScheduledMessageOverlay(
    scheduled: InlineScheduledMessageUiModel,
    onEditScheduledMessage: ((String, String, Long) -> Unit)?,
    onEditScheduledMessageWithRecurrence: ((String, String, Long, String?, Boolean) -> Unit)?,
    onEditScheduledMessageWithRecurrenceEndRules: (
        (String, String, Long, String?, Boolean, Long?, Int?, Boolean) -> Unit
    )?,
    onEditScheduledMessageWithConfirmation: (
        (String, String, Long, String?, Boolean, Long?, Int?, Boolean, Boolean, Boolean) -> Unit
    )? = null,
    onDismiss: () -> Unit,
    isVaultOwnedThread: Boolean = false,
) {
    EditScheduledMessageDialog(
        scheduled = scheduled,
        isVaultOwnedThread = isVaultOwnedThread,
        onConfirmEdit = { updatedBody, updatedEpochMillis ->
            onDismiss()
            onEditScheduledMessage?.invoke(
                scheduled.scheduleUuid,
                updatedBody,
                updatedEpochMillis,
            )
        },
        onConfirmEditWithRecurrence =
            onEditScheduledMessageWithRecurrence?.let { editWithRecurrence ->
                { updatedBody, updatedEpochMillis, recurrenceRule, updateRecurrenceRule ->
                    onDismiss()
                    editWithRecurrence(
                        scheduled.scheduleUuid,
                        updatedBody,
                        updatedEpochMillis,
                        recurrenceRule,
                        updateRecurrenceRule,
                    )
                }
            },
        onConfirmEditWithRecurrenceEndRules =
            onEditScheduledMessageWithRecurrenceEndRules?.let { editWithEndRules ->
                {
                    updatedBody,
                    updatedEpochMillis,
                    recurrenceRule,
                    updateRecurrenceRule,
                    recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences,
                    updateRecurrenceEndRules,
                    ->
                    onDismiss()
                    editWithEndRules(
                        scheduled.scheduleUuid,
                        updatedBody,
                        updatedEpochMillis,
                        recurrenceRule,
                        updateRecurrenceRule,
                        recurrenceEndEpochMillis,
                        recurrenceMaxOccurrences,
                        updateRecurrenceEndRules,
                    )
                }
            },
        onConfirmEditWithConfirmation =
            onEditScheduledMessageWithConfirmation?.let { editWithConfirmation ->
                {
                    updatedBody,
                    updatedEpochMillis,
                    recurrenceRule,
                    updateRecurrenceRule,
                    recurrenceEndEpochMillis,
                    recurrenceMaxOccurrences,
                    updateRecurrenceEndRules,
                    askBeforeSending,
                    updateAskBeforeSending,
                    ->
                    onDismiss()
                    editWithConfirmation(
                        scheduled.scheduleUuid,
                        updatedBody,
                        updatedEpochMillis,
                        recurrenceRule,
                        updateRecurrenceRule,
                        recurrenceEndEpochMillis,
                        recurrenceMaxOccurrences,
                        updateRecurrenceEndRules,
                        askBeforeSending,
                        updateAskBeforeSending,
                    )
                }
            },
        onDismiss = onDismiss,
    )
}

@Composable
private fun ConversationScheduleSheetOverlay(
    state: ConversationMoveUiState,
    replyDraftStateFlow: StateFlow<ConversationReplyDraftState>?,
    effectiveQuotedReply: QuotedReplyTarget?,
    onSelectSchedulePreset: (ScheduleSendPreset) -> Unit,
    onAdjustCustomSchedule: (Long, Long) -> Unit,
    onSetCustomScheduleEpochMillis: ((Long) -> Unit)?,
    onConfirmScheduleReply: () -> Unit,
    onDismissScheduleSheet: () -> Unit,
    onSelectScheduleRecurrenceRule: ((String?) -> Unit)?,
    onSelectScheduleRecurrenceEndEpochMillis: ((Long?) -> Unit)?,
    onSelectScheduleRecurrenceMaxOccurrences: ((Int?) -> Unit)?,
    onToggleScheduleAskBeforeSending: ((Boolean) -> Unit)? = null,
    nowEpochMillis: Long = System.currentTimeMillis(),
) {
    val activeScheduleDraft =
        replyDraftStateFlow
            ?.collectAsStateWithLifecycle()
            ?.value
            ?.draft
            ?.ifEmpty { state.replyDraft }
            ?: state.replyDraft
    val isMmsSchedule =
        state.isGroupMmsThread ||
            state.pendingAttachments.isNotEmpty() ||
            state.replySubject.trim().isNotEmpty()
    val effectiveScheduleDraft =
        remember(
            activeScheduleDraft,
            effectiveQuotedReply,
            state.activeSignature,
            state.simpleCharactersEnabled,
            isMmsSchedule,
        ) {
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = activeScheduleDraft,
                quotedReplyTarget = effectiveQuotedReply,
                activeSignature = state.activeSignature,
                simpleCharactersEnabled = state.simpleCharactersEnabled,
                isMms = isMmsSchedule,
            )
        }
    val segmentMetrics =
        remember(effectiveScheduleDraft) {
            SmsSegmentCounter.calculate(effectiveScheduleDraft)
        }
    InboxScheduleSendModalSheet(
        selectedPreset = state.selectedSchedulePreset,
        customScheduledEpochMillis = state.customScheduledEpochMillis,
        simAndPartSummary =
            "${state.selectedSimChipLabel} · ${segmentMetrics.formatUserSummary(includeRemaining = true)}",
        canScheduleExactAlarms = state.canScheduleExactAlarms,
        validationError = state.scheduleValidationError,
        onSelectPreset = onSelectSchedulePreset,
        onAdjustCustomSchedule = onAdjustCustomSchedule,
        onSetCustomScheduleEpochMillis = { epochMillis ->
            if (onSetCustomScheduleEpochMillis != null) {
                onSetCustomScheduleEpochMillis(epochMillis)
            } else {
                val baseline =
                    state.customScheduledEpochMillis
                        ?: ScheduleSendTimeCalculator.computePresetEpochMillis(
                            ScheduleSendPreset.CUSTOM,
                            nowEpochMillis = nowEpochMillis,
                        )
                val minuteDelta = ((epochMillis - baseline) / 60_000L)
                onAdjustCustomSchedule(0L, minuteDelta)
            }
        },
        onConfirmClick = onConfirmScheduleReply,
        onCancelClick = onDismissScheduleSheet,
        modalTestTag = "conversation_schedule_scrim",
        selectedRecurrenceRule = state.selectedScheduleRecurrenceRule,
        onSelectRecurrenceRule = onSelectScheduleRecurrenceRule ?: {},
        selectedRecurrenceEndEpochMillis = state.selectedScheduleRecurrenceEndEpochMillis,
        onSelectRecurrenceEndEpochMillis = onSelectScheduleRecurrenceEndEpochMillis ?: {},
        selectedRecurrenceMaxOccurrences = state.selectedScheduleRecurrenceMaxOccurrences,
        onSelectRecurrenceMaxOccurrences = onSelectScheduleRecurrenceMaxOccurrences ?: {},
        askBeforeSending = state.scheduleAskBeforeSending,
        onAskBeforeSendingChange = onToggleScheduleAskBeforeSending ?: {},
        nowEpochMillis = nowEpochMillis,
    )
}

@Composable
private fun ConversationModalSheetOverlay(
    state: ConversationMoveUiState,
    selectedItem: EvaluatedSmsMessage?,
    showLocalGroupParticipantsSheet: Boolean = false,
    showLocalMessageDetailsSheet: Boolean = false,
    showLocalSelectTextSheet: Boolean = false,
    reactionRecordsByMessageId: Map<String, List<SmsReactionRecord>> = emptyMap(),
    localReactionDetailMessageId: String? = null,
    effectiveCustomGroupName: String? = null,
    onOpenRenameGroup: (() -> Unit)? = null,
    onAddPeopleToGroup: ((List<String>) -> Unit)? = null,
    onDismissSheet: () -> Unit,
    onOpenMessageDetails: () -> Unit = {},
    onOpenSelectText: () -> Unit = {},
    onOpenWhyIsThisHere: () -> Unit,
    onSelectDestination: (SmsCategory) -> Unit,
    onSelectScope: (RuleScope) -> Unit,
    onApplyScopedMove: () -> Unit,
    onJustThisMessageClick: () -> Unit,
    onEditRuleFromWhySheet: () -> Unit,
    onDeleteActiveRule: (String) -> Unit,
    onCopyOtp: (String) -> Unit,
    onCopyMessage: (String) -> Unit,
    onOpenMoveAndSetRuleFromActions: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
    onBlockSenderAddress: ((String) -> Unit)? = null,
    onReportSpam1909Address: ((String) -> Unit)? = null,
    onMoveConversationToTrash: () -> Unit,
    onRemindMeForMessage: ((EvaluatedSmsMessage) -> Unit)? = null,
    onMessageParticipant: (GroupParticipantUiModel) -> Unit = {},
    onCallParticipant: (GroupParticipantUiModel) -> Unit = {},
    onOpenOrAddParticipantContact: (GroupParticipantUiModel) -> Unit = {},
    onCopyParticipantNumber: (GroupParticipantUiModel) -> Unit = {},
) {
    var customEmojiPickerTargetMessage by remember(state.threadHeader.rawSender) { mutableStateOf<EvaluatedSmsMessage?>(null) }
    val onSendQuickReaction = resolveQuickReactionDispatcher(state = state, onDismissSheet = onDismissSheet)
    val pickerTarget = customEmojiPickerTargetMessage
    if (pickerTarget != null) {
        val pickerSelectedSelfEmojis =
            remember(reactionRecordsByMessageId, pickerTarget.sms.messageId) {
                resolveSelfReactionEmojis(reactionRecordsByMessageId, pickerTarget.sms.messageId)
            }
        ConversationCustomEmojiPickerSheet(
            recentEmojis = state.recentReactionEmojis,
            selectedSelfEmojis = pickerSelectedSelfEmojis,
            onSelectEmoji = { chosenEmoji ->
                customEmojiPickerTargetMessage = null
                onSendQuickReaction?.invoke(pickerTarget, chosenEmoji)
            },
            onDismiss = { customEmojiPickerTargetMessage = null },
        )
        return
    }
    val effectiveSheetMode =
        resolveEffectiveModalSheetMode(
            activeSheetMode = state.activeSheetMode,
            showLocalGroupParticipantsSheet = showLocalGroupParticipantsSheet,
            showLocalMessageDetailsSheet = showLocalMessageDetailsSheet,
            showLocalSelectTextSheet = showLocalSelectTextSheet,
            showLocalReactionsSheet = localReactionDetailMessageId != null,
            hasSelectedItem = selectedItem != null,
        ) ?: return
    val colors = MaterialTheme.colorScheme
    val activeSheetTag = resolveModalSheetTestTag(effectiveSheetMode)
    MySmsModalBottomSheet(
        onDismissRequest = onDismissSheet,
        allowScrimDismiss = true,
        testTag = activeSheetTag,
        containerColor = colors.surfaceContainerLowest,
        scrollable = false,
    ) {
        when (effectiveSheetMode) {
            ActiveSheetMode.GROUP_PARTICIPANTS -> {
                GroupParticipantsBottomSheetContent(
                    participants = state.groupParticipants,
                    totalPeopleCount = state.groupTotalPeopleCount,
                    selectedSimLabel = state.selectedSimChipLabel,
                    customGroupName = effectiveCustomGroupName,
                    onRenameGroupClick = onOpenRenameGroup,
                    onAddPeopleClick =
                        onAddPeopleToGroup?.let { addPeople ->
                            {
                                val recipientAddresses = extractAddPeopleRecipientAddresses(state.groupParticipants)
                                onDismissSheet()
                                addPeople(recipientAddresses)
                            }
                        },
                    onMessageParticipant = onMessageParticipant,
                    onCallParticipant = onCallParticipant,
                    onOpenOrAddParticipantContact = onOpenOrAddParticipantContact,
                    onCopyParticipantNumber = onCopyParticipantNumber,
                )
            }

            ActiveSheetMode.MESSAGE_REACTIONS -> {
                ConversationMessageReactionsSheetHost(
                    state = state,
                    selectedItem = selectedItem,
                    localReactionDetailMessageId = localReactionDetailMessageId,
                    reactionRecordsByMessageId = reactionRecordsByMessageId,
                    onSendQuickReaction = onSendQuickReaction,
                )
            }

            ActiveSheetMode.MESSAGE_ACTIONS -> {
                ConversationMessageActionsSheetHost(
                    state = state,
                    item = checkNotNull(selectedItem),
                    reactionRecordsByMessageId = reactionRecordsByMessageId,
                    onSendQuickReaction = onSendQuickReaction,
                    onOpenCustomEmojiPicker =
                        onSendQuickReaction?.let {
                            { targetMsg ->
                                onDismissSheet()
                                customEmojiPickerTargetMessage = targetMsg
                            }
                        },
                    onDismissSheet = onDismissSheet,
                    onOpenSelectText = onOpenSelectText,
                    onOpenMessageDetails = onOpenMessageDetails,
                    onCopyOtp = onCopyOtp,
                    onCopyMessage = onCopyMessage,
                    onRemindMeForMessage = onRemindMeForMessage,
                    onOpenMoveAndSetRuleFromActions = onOpenMoveAndSetRuleFromActions,
                    onBlockSender = onBlockSender,
                    onReportSpam1909 = onReportSpam1909,
                    onBlockSenderAddress = onBlockSenderAddress,
                    onReportSpam1909Address = onReportSpam1909Address,
                    onMoveConversationToTrash = onMoveConversationToTrash,
                )
            }

            ActiveSheetMode.MESSAGE_DETAILS -> {
                ConversationMessageDetailsSheetHost(
                    state = state,
                    item = checkNotNull(selectedItem),
                )
            }

            ActiveSheetMode.SELECT_TEXT -> {
                SelectMessageTextSheetHost(
                    item = checkNotNull(selectedItem),
                    onCopyMessage = onCopyMessage,
                    onDismissSheet = onDismissSheet,
                )
            }

            ActiveSheetMode.MOVE_AND_SET_RULE -> {
                val item = checkNotNull(selectedItem)
                MoveMessageBottomSheetContent(
                    senderDisplay = state.threadHeader.rawSender,
                    decision = item.decision,
                    selectedDestination = state.selectedDestination,
                    selectedScope = state.selectedScope,
                    selectedCustomFolderName = state.selectedCustomFolderName,
                    onWhyCardClick = onOpenWhyIsThisHere,
                    onSelectDestination = onSelectDestination,
                    onSelectScope = onSelectScope,
                    onPrimaryMoveClick = onApplyScopedMove,
                    onJustThisMessageClick = onJustThisMessageClick,
                )
            }

            ActiveSheetMode.WHY_IS_THIS_HERE -> {
                val item = checkNotNull(selectedItem)
                WhyIsThisHereSheetContent(
                    senderDisplay = state.threadHeader.rawSender,
                    decision = item.decision,
                    onEditRuleClick = onEditRuleFromWhySheet,
                    onRemoveRuleClick = { ruleId -> onDeleteActiveRule(ruleId) },
                    onCloseClick = onDismissSheet,
                )
            }

            ActiveSheetMode.MESSAGE_ACTION_BAR,
            ActiveSheetMode.NONE,
            -> Unit
        }
    }
}

private fun resolveQuickReactionDispatcher(
    state: ConversationMoveUiState,
    onDismissSheet: () -> Unit,
): ((EvaluatedSmsMessage, String) -> Unit)? {
    if (!state.isSmsRoleHeld || (state.isGroupMmsThread && !state.isGroupMmsSupportedByCarrier)) {
        return null
    }
    val callback = state.actionBridge?.onSendQuickReaction ?: return null
    return { targetMsg, emoji ->
        onDismissSheet()
        callback(targetMsg, emoji)
    }
}

private fun resolveSelfReactionEmojis(
    reactionRecordsByMessageId: Map<String, List<SmsReactionRecord>>,
    messageId: String,
): Set<String> =
    reactionRecordsByMessageId[messageId]
        .orEmpty()
        .filter { it.isFromSelf }
        .mapTo(HashSet()) { it.emoji }

@Composable
private fun ConversationMessageReactionsSheetHost(
    state: ConversationMoveUiState,
    selectedItem: EvaluatedSmsMessage?,
    localReactionDetailMessageId: String?,
    reactionRecordsByMessageId: Map<String, List<SmsReactionRecord>>,
    onSendQuickReaction: ((EvaluatedSmsMessage, String) -> Unit)?,
) {
    val targetMessageId = localReactionDetailMessageId ?: selectedItem?.sms?.messageId
    val reactionDetailRecords = targetMessageId?.let { reactionRecordsByMessageId[it] }.orEmpty()
    val targetMessage =
        localReactionDetailMessageId?.let { id -> state.messages.firstOrNull { it.sms.messageId == id } }
            ?: selectedItem
    val removeCallback =
        if (onSendQuickReaction != null && targetMessage != null) {
            { record: SmsReactionRecord ->
                if (record.isFromSelf) {
                    onSendQuickReaction(targetMessage, record.emoji)
                }
            }
        } else {
            null
        }
    MessageReactionsDetailBottomSheetContent(
        reactions = reactionDetailRecords,
        onRemoveSelfReaction = removeCallback,
    )
}

@Composable
private fun ConversationMessageActionsSheetHost(
    state: ConversationMoveUiState,
    item: EvaluatedSmsMessage,
    reactionRecordsByMessageId: Map<String, List<SmsReactionRecord>>,
    onSendQuickReaction: ((EvaluatedSmsMessage, String) -> Unit)?,
    onOpenCustomEmojiPicker: ((EvaluatedSmsMessage) -> Unit)?,
    onDismissSheet: () -> Unit,
    onOpenSelectText: () -> Unit,
    onOpenMessageDetails: () -> Unit,
    onCopyOtp: (String) -> Unit,
    onCopyMessage: (String) -> Unit,
    onRemindMeForMessage: ((EvaluatedSmsMessage) -> Unit)?,
    onOpenMoveAndSetRuleFromActions: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
    onBlockSenderAddress: ((String) -> Unit)?,
    onReportSpam1909Address: ((String) -> Unit)?,
    onMoveConversationToTrash: () -> Unit,
) {
    val detectedOtp =
        remember(item.sms.body) {
            OtpCodeExtractor.extractOtpCode(item.sms.body)
        }
    val selectedSelfEmojis =
        remember(reactionRecordsByMessageId, item.sms.messageId) {
            resolveSelfReactionEmojis(reactionRecordsByMessageId, item.sms.messageId)
        }
    val groupSenderAddress = resolveSingleSenderActionAddress(state, item)
    MessageActionsBottomSheetContent(
        detectedOtp = detectedOtp,
        selectedCustomFolderName = state.selectedCustomFolderName,
        showBlockAndReportActions = !state.isGroupMmsThread || groupSenderAddress != null,
        onQuickReactionClick = onSendQuickReaction?.let { callback -> { emoji -> callback(item, emoji) } },
        selectedSelfEmojis = selectedSelfEmojis,
        onOpenCustomEmojiPicker = onOpenCustomEmojiPicker?.let { callback -> { callback(item) } },
        onCopyOtp = { detectedOtp?.let(onCopyOtp) },
        onCopyMessage = { onCopyMessage(item.sms.body) },
        onSelectTextClick = if (item.sms.body.isNotBlank()) onOpenSelectText else null,
        onMessageDetailsClick = onOpenMessageDetails,
        onRemindMeClick = onRemindMeForMessage?.let { callback -> { callback(item) } },
        onMoveAndSetRuleClick = onOpenMoveAndSetRuleFromActions,
        onBlockSenderClick = {
            onDismissSheet()
            invokeScopedSenderAction(state.isGroupMmsThread, groupSenderAddress, onBlockSenderAddress, onBlockSender)
        },
        onReportSpam1909Click = {
            onDismissSheet()
            invokeScopedSenderAction(state.isGroupMmsThread, groupSenderAddress, onReportSpam1909Address, onReportSpam1909)
        },
        onMoveToTrashClick = {
            onDismissSheet()
            onMoveConversationToTrash()
        },
    )
}

@Composable
private fun ConversationMessageDetailsSheetHost(
    state: ConversationMoveUiState,
    item: EvaluatedSmsMessage,
) {
    val detailsContext = LocalContext.current
    val detailsLocale = LocalLocale.current.platformLocale
    val details =
        remember(
            item,
            state.outboundMetaByMessageId,
            state.mmsMetaByMessageId,
            state.messageSimLabelByMessageId,
            state.threadHeader.rawSender,
            detailsContext,
            detailsLocale,
        ) {
            MessageDetailsFormatter.build(
                item = item,
                metadata =
                    MessageDetailsMetadata(
                        outboundMeta = state.outboundMetaByMessageId[item.sms.messageId],
                        mmsMeta = state.mmsMetaByMessageId[item.sms.messageId],
                        resolvedSimLabel = state.messageSimLabelByMessageId[item.sms.messageId],
                        fallbackAddress = state.threadHeader.rawSender,
                    ),
                formatConfig = MessageDetailsFormatConfig(locale = detailsLocale),
                context = detailsContext,
            )
        }
    MessageDetailsBottomSheetContent(details = details)
}

@Composable
private fun SelectMessageTextSheetHost(
    item: EvaluatedSmsMessage,
    onCopyMessage: (String) -> Unit,
    onDismissSheet: () -> Unit,
) {
    val context = LocalContext.current
    val clipboardLabelSms = stringResource(R.string.inbox_clipboard_label_sms)
    val isSensitive =
        remember(item.sms.body, item.decision.labels) {
            MessageLabel.OTP in item.decision.labels ||
                OtpCodeExtractor.extractOtpCode(item.sms.body) != null
        }
    SelectMessageTextBottomSheetContent(
        messageBody = item.sms.body,
        isSensitive = isSensitive,
        onCopyAllClick = {
            copyTextToClipboard(
                context = context,
                label =
                    if (isSensitive) {
                        SensitiveClipboardCopier.OTP_CLIP_LABEL
                    } else {
                        clipboardLabelSms
                    },
                text = item.sms.body,
                isSensitive = isSensitive,
            )
            onCopyMessage(item.sms.body)
            onDismissSheet()
        },
    )
}

@Composable
internal fun SelectMessageTextBottomSheetContent(
    messageBody: String,
    onCopyAllClick: () -> Unit,
    modifier: Modifier = Modifier,
    isSensitive: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp)
                .testTag("select_text_sheet_content"),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = stringResource(R.string.inbox_select_text_sheet_title),
            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
            color = colors.onSurface,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("select_text_sheet_title"),
        )
        Text(
            text = stringResource(R.string.inbox_select_text_sheet_subtitle),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.cardBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            SensitiveSelectionContainer(
                isSensitive = isSensitive,
                autoClearDelaySeconds = DEFAULT_SENSITIVE_CLIPBOARD_AUTO_CLEAR_SECONDS,
                modifier = Modifier.testTag("select_text_selection_container"),
            ) {
                Text(
                    text = messageBody,
                    style = MaterialTheme.typography.bodyLarge,
                    color = colors.onSurface,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(14.dp)
                            .testTag("select_text_body"),
                )
            }
        }
        PrivateSmsPrimaryButton(
            onClick = onCopyAllClick,
            shape = CircleShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("select_text_copy_all_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = stringResource(R.string.inbox_select_text_copy_all),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }
    }
}

internal fun extractAddPeopleRecipientAddresses(participants: List<GroupParticipantUiModel>): List<String> =
    participants
        .asSequence()
        .filterNot { it.isSelf }
        .map { it.address.trim() }
        .filter { it.isNotEmpty() }
        .distinct()
        .toList()

@Suppress("LongParameterList")
@Composable
private fun GroupParticipantsBottomSheetContent(
    participants: List<GroupParticipantUiModel>,
    totalPeopleCount: Int,
    selectedSimLabel: String,
    customGroupName: String? = null,
    onRenameGroupClick: (() -> Unit)? = null,
    onAddPeopleClick: (() -> Unit)? = null,
    onMessageParticipant: (GroupParticipantUiModel) -> Unit,
    onCallParticipant: (GroupParticipantUiModel) -> Unit = {},
    onOpenOrAddParticipantContact: (GroupParticipantUiModel) -> Unit = {},
    onCopyParticipantNumber: (GroupParticipantUiModel) -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val count = totalPeopleCount.coerceAtLeast(participants.size + 1)
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(horizontal = 20.dp)
                .padding(bottom = 24.dp),
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text =
                    customGroupName?.trim()?.takeIf { it.isNotEmpty() }
                        ?: stringResource(R.string.inbox_group_participants_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Medium),
                color = colors.onSurface,
                modifier =
                    Modifier
                        .semantics { heading() }
                        .testTag("group_participants_sheet_title"),
            )
            if (onRenameGroupClick != null) {
                TextButton(
                    onClick = onRenameGroupClick,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("group_participants_rename_button"),
                ) {
                    Text(stringResource(R.string.inbox_menu_rename_group))
                }
            }
        }
        Text(
            text = stringResource(R.string.inbox_group_participants_subtitle, count),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier =
                Modifier
                    .padding(top = 2.dp, bottom = 12.dp)
                    .testTag("group_participants_sheet_subtitle"),
        )
        if (onAddPeopleClick != null) {
            val addPeopleContentDescription = stringResource(R.string.inbox_group_add_people_cd)
            OutlinedButton(
                onClick = onAddPeopleClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(bottom = 12.dp)
                        .heightIn(min = 48.dp)
                        .semantics { contentDescription = addPeopleContentDescription }
                        .testTag("group_participants_add_people_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.PersonAdd,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(text = stringResource(R.string.inbox_group_add_people))
            }
        }

        val dividerColor = LocalPrivateSmsExtendedColors.current.cardBorder
        participants.forEachIndexed { index, participant ->
            if (index > 0) {
                HorizontalDivider(
                    thickness = 1.dp,
                    color = dividerColor,
                )
            }
            GroupParticipantRow(
                participant = participant,
                index = index,
                onMessageClick = { onMessageParticipant(participant) },
                onCallClick = { onCallParticipant(participant) },
                onOpenOrAddContactClick = { onOpenOrAddParticipantContact(participant) },
                onCopyNumberClick = { onCopyParticipantNumber(participant) },
            )
        }

        if (participants.isNotEmpty()) {
            HorizontalDivider(
                thickness = 1.dp,
                color = dividerColor,
            )
        }
        GroupParticipantRow(
            participant =
                GroupParticipantUiModel(
                    address = "",
                    displayName = stringResource(R.string.inbox_group_participants_you),
                    isSelf = true,
                    subtitle = stringResource(R.string.inbox_group_participants_this_device_sim, selectedSimLabel),
                ),
            index = participants.size,
            onMessageClick = null,
        )

        HorizontalDivider(
            thickness = 1.dp,
            color = dividerColor,
            modifier = Modifier.padding(top = 8.dp, bottom = 12.dp),
        )
        Text(
            text = stringResource(R.string.inbox_group_participants_footer),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun GroupParticipantRow(
    participant: GroupParticipantUiModel,
    index: Int,
    onMessageClick: (() -> Unit)?,
    onCallClick: (() -> Unit)? = null,
    onOpenOrAddContactClick: (() -> Unit)? = null,
    onCopyNumberClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var menuExpanded by remember(participant.address, index) { mutableStateOf(false) }
    val hasActionMenu =
        !participant.isSelf &&
            (onMessageClick != null || onCallClick != null || onOpenOrAddContactClick != null || onCopyNumberClick != null)

    Box(modifier = Modifier.fillMaxWidth()) {
        AccessibleActionRowLayout(
            modifier = Modifier.fillMaxWidth(),
            horizontalSpacing = 12.dp,
            verticalAlignment = Alignment.CenterVertically,
            trailing =
                if (onMessageClick != null && !participant.isSelf) {
                    {
                        IconButton(
                            onClick = onMessageClick,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("group_participant_message_$index"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ChatBubbleOutline,
                                contentDescription =
                                    stringResource(R.string.inbox_group_message_participant_cd, participant.primaryLabel),
                                tint = colors.onSurfaceVariant,
                                modifier = Modifier.size(20.dp),
                            )
                        }
                    }
                } else {
                    null
                },
        ) { primaryModifier ->
            GroupParticipantPrimaryContent(
                participant = participant,
                index = index,
                hasActionMenu = hasActionMenu,
                menuExpanded = menuExpanded,
                onOpenMenu = { menuExpanded = true },
                modifier = primaryModifier,
            )
        }
        if (hasActionMenu) {
            GroupParticipantActionMenu(
                participant = participant,
                index = index,
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                onMessageClick = onMessageClick,
                onCallClick = onCallClick,
                onOpenOrAddContactClick = onOpenOrAddContactClick,
                onCopyNumberClick = onCopyNumberClick,
            )
        }
    }
}

@Composable
private fun GroupParticipantPrimaryContent(
    participant: GroupParticipantUiModel,
    index: Int,
    hasActionMenu: Boolean,
    menuExpanded: Boolean,
    onOpenMenu: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val rowClickLabel =
        if (hasActionMenu) {
            stringResource(R.string.inbox_group_participant_actions_cd, participant.primaryLabel)
        } else {
            null
        }
    val interactionSource = remember { MutableInteractionSource() }
    val isFocused by interactionSource.collectIsFocusedAsState()
    val focusShape = MaterialTheme.shapes.small
    val focusBorderModifier =
        if (hasActionMenu && isFocused) {
            Modifier.border(
                width = 2.dp,
                color = colors.primary,
                shape = focusShape,
            )
        } else {
            Modifier
        }
    val interactiveModifier =
        if (hasActionMenu) {
            Modifier
                .clip(focusShape)
                .then(focusBorderModifier)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClickLabel = rowClickLabel,
                    onClick = onOpenMenu,
                ).disclosureState(menuExpanded)
        } else {
            Modifier
        }
    val primaryRowModifier =
        modifier
            .heightIn(min = 56.dp)
            .then(interactiveModifier)
            .padding(vertical = 8.dp)
            .testTag("group_participant_row_$index")

    Row(
        modifier = primaryRowModifier,
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        DecorativeInitialsCircle(
            initials = participant.initials,
            size = 40.dp,
            containerColor = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer,
            textStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
        )
        Column(
            modifier =
                Modifier
                    .weight(1f)
                    .let { base -> if (hasActionMenu) base else base.mergedSemanticGroup() },
        ) {
            Text(
                text = participant.primaryLabel,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = participant.secondaryLabel,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun GroupParticipantActionMenu(
    participant: GroupParticipantUiModel,
    index: Int,
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    onMessageClick: (() -> Unit)?,
    onCallClick: (() -> Unit)?,
    onOpenOrAddContactClick: (() -> Unit)?,
    onCopyNumberClick: (() -> Unit)?,
) {
    val trimmedAddress = participant.address.trim()
    val canPhoneAction =
        trimmedAddress.isNotEmpty() && AndroidContactsResolver.isPhoneLookupCandidate(trimmedAddress)
    val hasSavedContact = !participant.contactLookupKey.isNullOrBlank()
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        modifier =
            Modifier
                .onPreviewKeyEvent { event ->
                    if (event.type == KeyEventType.KeyDown && (event.key == Key.Escape || event.key == Key.Back)) {
                        onDismissRequest()
                        true
                    } else {
                        false
                    }
                }.testTag("group_participant_action_menu_$index"),
    ) {
        if (onMessageClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_group_participant_action_message)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.ChatBubbleOutline,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onMessageClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("group_participant_menu_message_$index"),
            )
        }
        if (canPhoneAction && onCallClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_group_participant_action_call)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Call,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onCallClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("group_participant_menu_call_$index"),
            )
        }
        if (canPhoneAction && onOpenOrAddContactClick != null) {
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (hasSavedContact) {
                                R.string.inbox_top_bar_view_contact
                            } else {
                                R.string.inbox_top_bar_add_to_contacts
                            },
                        ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector =
                            if (hasSavedContact) {
                                Icons.Outlined.Person
                            } else {
                                Icons.Outlined.PersonAdd
                            },
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onOpenOrAddContactClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("group_participant_menu_contact_$index"),
            )
        }
        if (trimmedAddress.isNotEmpty() && onCopyNumberClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_phone_safety_copy)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onCopyNumberClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("group_participant_menu_copy_$index"),
            )
        }
    }
}

@Immutable
private data class ConversationRowCallbacks(
    val onSelectMessage: (String) -> Unit,
    val onOpenMessageActions: (String) -> Unit = onSelectMessage,
    val onLongPressMessage: (String) -> Unit,
    val onDoubleTapMessage: ((String) -> Unit)? = null,
    val doubleTapMessageAction: ConversationDoubleTapAction = ConversationDoubleTapAction.OFF,
    val onToggleSelectionAction: (String) -> Unit,
    val onReplyMessage: (String) -> Unit = {},
    val onJumpToQuotedMessage: (String) -> Unit = {},
    val resolveQuotedOriginalMessageId: (String, String) -> String? = { _, _ -> null },
    val onCopyOtp: (String) -> Unit,
    val onRetryFailedMessage: (String) -> Unit,
    val onRetryFailedMessageWithSim: (String, Int) -> Unit = { _, _ -> },
    val hasAlternateSimRetryHandler: Boolean = false,
    val onEditFailedMessage: (EvaluatedSmsMessage, OutboundMessageMeta) -> Unit = { _, _ -> },
    val hasEditFailedMessageHandler: Boolean = false,
    val onDeleteFailedMessage: (EvaluatedSmsMessage) -> Unit = {},
    val onRetryMmsDownload: (Long) -> Unit,
    val onOpenMmsImage: (ThreadMmsPart) -> Unit,
    val onOpenMmsAttachment: (ThreadMmsPart) -> Unit,
    val onSaveMmsAttachment: (ThreadMmsPart) -> Unit,
    val onUrlClick: (String, Boolean) -> Unit,
    val onPhoneClick: (String, Boolean) -> Unit,
    val onEmailClick: (String, Boolean) -> Unit,
    val onAddToCalendar: (ExtractedCalendarEvent) -> Unit = {},
    val onOpenInMaps: (String) -> Unit = {},
    val onCopyReferenceCode: (ExtractedReferenceCode) -> Boolean = { false },
    val onReactionClick: (String) -> Unit,
)

@Immutable
internal data class AvailableSimsHolder(
    val sims: List<ActiveSimSlot> = emptyList(),
)

internal var onConversationMessageRowComposedForTest: ((String) -> Unit)? = null

@Immutable
internal data class ConversationMessageEntry(
    val item: EvaluatedSmsMessage,
    val outboundMeta: OutboundMessageMeta?,
    val mmsMeta: MmsMessageMeta? = null,
    val messageSubId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
    val incomingSimLabel: String? = null,
    val senderAttributionLabel: String? = null,
    val topGapDp: Int,
    val isFirstInGroup: Boolean,
    val reactions: List<MessageReactionGroup> = emptyList(),
)

@Immutable
internal sealed interface ConversationTimelineItem {
    val key: String

    @Immutable
    data class DayHeader(
        val dateKey: String,
        val label: String,
        val isFirst: Boolean,
    ) : ConversationTimelineItem {
        override val key: String = "day_header_$dateKey"
    }

    @Immutable
    data class UnreadDivider(
        val unreadCount: Int,
    ) : ConversationTimelineItem {
        override val key: String = "unread_messages_divider"
    }

    @Immutable
    data class MessageItem(
        val entry: ConversationMessageEntry,
    ) : ConversationTimelineItem {
        override val key: String = entry.item.sms.messageId
    }
}

@Immutable
internal data class ConversationMessageListState(
    val usePerDaySeparators: Boolean,
    val timelineItems: List<ConversationTimelineItem>,
    val reactionRecordsByMessageId: Map<String, List<SmsReactionRecord>> = emptyMap(),
)

private val NON_MODAL_SHEET_MODES =
    setOf(ActiveSheetMode.NONE, ActiveSheetMode.MESSAGE_ACTION_BAR)

private val SHEET_MODES_WITHOUT_SELECTED_ITEM =
    setOf(ActiveSheetMode.GROUP_PARTICIPANTS, ActiveSheetMode.MESSAGE_REACTIONS)

@Suppress("LongParameterList")
private fun resolveEffectiveModalSheetMode(
    activeSheetMode: ActiveSheetMode,
    showLocalGroupParticipantsSheet: Boolean,
    showLocalMessageDetailsSheet: Boolean = false,
    showLocalSelectTextSheet: Boolean = false,
    showLocalReactionsSheet: Boolean = false,
    hasSelectedItem: Boolean,
): ActiveSheetMode? {
    val candidate =
        when {
            showLocalReactionsSheet && activeSheetMode != ActiveSheetMode.MESSAGE_REACTIONS ->
                ActiveSheetMode.MESSAGE_REACTIONS
            showLocalSelectTextSheet && activeSheetMode != ActiveSheetMode.SELECT_TEXT ->
                ActiveSheetMode.SELECT_TEXT
            showLocalMessageDetailsSheet && activeSheetMode != ActiveSheetMode.MESSAGE_DETAILS ->
                ActiveSheetMode.MESSAGE_DETAILS
            showLocalGroupParticipantsSheet && activeSheetMode == ActiveSheetMode.NONE ->
                ActiveSheetMode.GROUP_PARTICIPANTS
            else -> activeSheetMode
        }
    return when {
        candidate in NON_MODAL_SHEET_MODES -> null
        candidate !in SHEET_MODES_WITHOUT_SELECTED_ITEM && !hasSelectedItem -> null
        else -> candidate
    }
}

private fun resolveModalSheetTestTag(sheetMode: ActiveSheetMode): String? =
    when (sheetMode) {
        ActiveSheetMode.MESSAGE_ACTIONS -> "message_actions_bottom_sheet"
        ActiveSheetMode.MESSAGE_DETAILS -> "message_details_bottom_sheet"
        ActiveSheetMode.MESSAGE_REACTIONS -> "message_reactions_bottom_sheet"
        ActiveSheetMode.SELECT_TEXT -> "select_text_bottom_sheet"
        ActiveSheetMode.MOVE_AND_SET_RULE -> "move_message_bottom_sheet"
        ActiveSheetMode.WHY_IS_THIS_HERE -> "why_is_this_here_sheet"
        ActiveSheetMode.GROUP_PARTICIPANTS -> "group_participants_bottom_sheet"
        ActiveSheetMode.MESSAGE_ACTION_BAR,
        ActiveSheetMode.NONE,
        -> null
    }

internal fun formatMessagesForBatchCopyOrForward(selectedMessages: List<EvaluatedSmsMessage>): String {
    if (selectedMessages.size == 1) {
        return selectedMessages.first().sms.body
    }
    return selectedMessages
        .mapNotNull { it.sms.body.takeIf(String::isNotBlank) }
        .joinToString(separator = "\n\n")
}

private fun shouldInsertUnreadDividerForMessage(
    alreadyInserted: Boolean,
    firstUnreadMessageId: String?,
    messageId: String,
): Boolean = !alreadyInserted && !firstUnreadMessageId.isNullOrBlank() && messageId == firstUnreadMessageId

internal const val SYNC_TIMELINE_BUILD_MESSAGE_THRESHOLD = 64

private class FoldedTapbackCache {
    private var messages: List<EvaluatedSmsMessage>? = null
    private var outboundMetaByMessageId: Map<String, OutboundMessageMeta>? = null
    private var mmsMetaByMessageId: Map<String, MmsMessageMeta>? = null
    private var senderDisplayNamesByAddress: Map<String, String>? = null
    private var showIphoneReactionsAsEmoji: Boolean = false
    private var folded: FoldedTapbackTimeline? = null

    fun getIfValid(
        messages: List<EvaluatedSmsMessage>,
        outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
        mmsMetaByMessageId: Map<String, MmsMessageMeta>,
        senderDisplayNamesByAddress: Map<String, String>,
        showIphoneReactionsAsEmoji: Boolean,
    ): FoldedTapbackTimeline? {
        val cached = folded ?: return null
        val matches =
            this.messages === messages &&
                this.outboundMetaByMessageId === outboundMetaByMessageId &&
                this.mmsMetaByMessageId === mmsMetaByMessageId &&
                this.senderDisplayNamesByAddress === senderDisplayNamesByAddress &&
                this.showIphoneReactionsAsEmoji == showIphoneReactionsAsEmoji
        return if (matches) cached else null
    }

    @Suppress("LongParameterList")
    fun update(
        messages: List<EvaluatedSmsMessage>,
        outboundMetaByMessageId: Map<String, OutboundMessageMeta>,
        mmsMetaByMessageId: Map<String, MmsMessageMeta>,
        senderDisplayNamesByAddress: Map<String, String>,
        showIphoneReactionsAsEmoji: Boolean,
        folded: FoldedTapbackTimeline,
    ) {
        this.messages = messages
        this.outboundMetaByMessageId = outboundMetaByMessageId
        this.mmsMetaByMessageId = mmsMetaByMessageId
        this.senderDisplayNamesByAddress = senderDisplayNamesByAddress
        this.showIphoneReactionsAsEmoji = showIphoneReactionsAsEmoji
        this.folded = folded
    }
}

@Composable
private fun rememberConversationMessageListState(
    state: ConversationMoveUiState,
    locale: Locale,
    todayLabel: String,
    yesterdayLabel: String,
): ConversationMessageListState =
    key(state.threadHeader.rawSender) {
        val isSmallThread = state.messages.size <= SYNC_TIMELINE_BUILD_MESSAGE_THRESHOLD
        val tapbackCache = remember { FoldedTapbackCache() }
        val syncFolded =
            remember(
                isSmallThread,
                state.messages,
                state.outboundMetaByMessageId,
                state.mmsMetaByMessageId,
                state.senderDisplayNamesByAddress,
                state.showIphoneReactionsAsEmoji,
            ) {
                if (isSmallThread) {
                    foldSmsTapbackReactions(
                        messages = state.messages,
                        outboundMetaByMessageId = state.outboundMetaByMessageId,
                        mmsMetaByMessageId = state.mmsMetaByMessageId,
                        senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                        enabled = state.showIphoneReactionsAsEmoji,
                    ).also { computed ->
                        tapbackCache.update(
                            messages = state.messages,
                            outboundMetaByMessageId = state.outboundMetaByMessageId,
                            mmsMetaByMessageId = state.mmsMetaByMessageId,
                            senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                            showIphoneReactionsAsEmoji = state.showIphoneReactionsAsEmoji,
                            folded = computed,
                        )
                    }
                } else {
                    null
                }
            }
        val isDualSimThread = state.availableSims.size > 1
        val syncListState =
            remember(
                isSmallThread,
                syncFolded,
                state.outboundMetaByMessageId,
                state.mmsMetaByMessageId,
                state.messageSubIdByMessageId,
                state.messageSimLabelByMessageId,
                state.senderDisplayNamesByAddress,
                state.isGroupMmsThread,
                isDualSimThread,
                state.firstUnreadMessageId,
                state.unreadMessageCount,
                locale,
                todayLabel,
                yesterdayLabel,
            ) {
                if (isSmallThread && syncFolded != null) {
                    buildConversationMessageEntries(
                        state = state,
                        locale = locale,
                        todayLabel = todayLabel,
                        yesterdayLabel = yesterdayLabel,
                        precomputedFolded = syncFolded,
                    )
                } else {
                    null
                }
            }

        val asyncListState by produceState(
            initialValue =
                syncListState
                    ?: ConversationMessageListState(
                        usePerDaySeparators = false,
                        timelineItems = emptyList(),
                    ),
            keys =
                arrayOf(
                    isSmallThread,
                    state.messages,
                    state.outboundMetaByMessageId,
                    state.mmsMetaByMessageId,
                    state.messageSubIdByMessageId,
                    state.messageSimLabelByMessageId,
                    state.senderDisplayNamesByAddress,
                    state.showIphoneReactionsAsEmoji,
                    state.isGroupMmsThread,
                    isDualSimThread,
                    state.firstUnreadMessageId,
                    state.unreadMessageCount,
                    locale,
                    todayLabel,
                    yesterdayLabel,
                ),
        ) {
            if (isSmallThread) {
                if (syncListState != null) {
                    value = syncListState
                }
                return@produceState
            }
            value =
                withContext(Dispatchers.Default) {
                    val resolvedFolded =
                        tapbackCache.getIfValid(
                            messages = state.messages,
                            outboundMetaByMessageId = state.outboundMetaByMessageId,
                            mmsMetaByMessageId = state.mmsMetaByMessageId,
                            senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                            showIphoneReactionsAsEmoji = state.showIphoneReactionsAsEmoji,
                        )
                            ?: foldSmsTapbackReactions(
                                messages = state.messages,
                                outboundMetaByMessageId = state.outboundMetaByMessageId,
                                mmsMetaByMessageId = state.mmsMetaByMessageId,
                                senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                                enabled = state.showIphoneReactionsAsEmoji,
                            ).also { computed ->
                                tapbackCache.update(
                                    messages = state.messages,
                                    outboundMetaByMessageId = state.outboundMetaByMessageId,
                                    mmsMetaByMessageId = state.mmsMetaByMessageId,
                                    senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                                    showIphoneReactionsAsEmoji = state.showIphoneReactionsAsEmoji,
                                    folded = computed,
                                )
                            }
                    buildConversationMessageEntries(
                        state = state,
                        locale = locale,
                        todayLabel = todayLabel,
                        yesterdayLabel = yesterdayLabel,
                        precomputedFolded = resolvedFolded,
                    )
                }
        }

        if (isSmallThread && syncListState != null) syncListState else asyncListState
    }

internal fun buildConversationMessageEntries(
    state: ConversationMoveUiState,
    locale: Locale = Locale.getDefault(),
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
    precomputedFolded: FoldedTapbackTimeline? = null,
): ConversationMessageListState {
    val folded =
        precomputedFolded
            ?: foldSmsTapbackReactions(
                messages = state.messages,
                outboundMetaByMessageId = state.outboundMetaByMessageId,
                mmsMetaByMessageId = state.mmsMetaByMessageId,
                senderDisplayNamesByAddress = state.senderDisplayNamesByAddress,
                enabled = state.showIphoneReactionsAsEmoji,
            )
    val displayMessages = folded.visibleMessages
    val zoneId = ZoneId.systemDefault()
    val today = LocalDate.now(zoneId)
    val messageDates = arrayOfNulls<LocalDate>(displayMessages.size)
    var firstDate: LocalDate? = null
    var hasMultipleDates = false
    var previousDate: LocalDate? = null
    var dayTransitionCount = 0
    for (index in displayMessages.indices) {
        val timestamp = displayMessages[index].sms.timestampEpochMs
        val date = if (timestamp > 0L) timestamp.toLocalDateOrNull(zoneId) else null
        messageDates[index] = date
        if (date != null) {
            if (firstDate == null) {
                firstDate = date
            } else if (!hasMultipleDates && date != firstDate) {
                hasMultipleDates = true
            }
            if (date != previousDate) {
                dayTransitionCount++
                previousDate = date
            }
        }
    }
    val usePerDaySeparators = hasMultipleDates
    val initialCapacity = displayMessages.size + (if (usePerDaySeparators) dayTransitionCount else 0) + 1
    val timelineItems =
        buildConversationTimelineItems(
            state = state,
            displayMessages = displayMessages,
            messageDates = messageDates,
            today = today,
            foldedReactions = folded.reactionsByMessageId,
            usePerDaySeparators = usePerDaySeparators,
            initialCapacity = initialCapacity,
            locale = locale,
            todayLabel = todayLabel,
            yesterdayLabel = yesterdayLabel,
        )
    return ConversationMessageListState(
        usePerDaySeparators = usePerDaySeparators,
        timelineItems = timelineItems,
        reactionRecordsByMessageId = folded.reactionRecordsByMessageId,
    )
}

@Suppress("LongParameterList")
private fun buildConversationTimelineItems(
    state: ConversationMoveUiState,
    displayMessages: List<EvaluatedSmsMessage>,
    messageDates: Array<LocalDate?>,
    today: LocalDate,
    foldedReactions: Map<String, List<MessageReactionGroup>>,
    usePerDaySeparators: Boolean,
    initialCapacity: Int,
    locale: Locale,
    todayLabel: String,
    yesterdayLabel: String,
): List<ConversationTimelineItem> {
    var previousDate: LocalDate? = null
    var previousWasOutbound: Boolean? = null
    var previousIncomingSenderKey: String? = null
    var insertedUnreadDivider = false
    val isDualSimThread = state.availableSims.size > 1
    val timelineItems = ArrayList<ConversationTimelineItem>(initialCapacity)
    displayMessages.forEachIndexed { index, item ->
        val messageId = item.sms.messageId
        val outboundMeta = state.outboundMetaByMessageId[messageId]
        val isOutbound = outboundMeta != null
        val rawSender = item.sms.sender.trim()
        val currentSenderKey =
            if (!isOutbound && state.isGroupMmsThread) ActiveSimProvider.normalizePhoneKey(rawSender) else null
        val incomingSenderChanged =
            isIncomingSenderChanged(state.isGroupMmsThread, isOutbound, previousWasOutbound, currentSenderKey, previousIncomingSenderKey)
        val currentDate = messageDates[index]
        val isNewDay = usePerDaySeparators && currentDate != null && currentDate != previousDate
        val dateSeparatorLabel =
            if (isNewDay) formatThreadDateSeparator(checkNotNull(currentDate), today, locale, todayLabel, yesterdayLabel) else null
        if (dateSeparatorLabel != null && currentDate != null) {
            timelineItems += ConversationTimelineItem.DayHeader(currentDate.toString(), dateSeparatorLabel, isFirst = index == 0)
        }
        val shouldInsertUnreadDivider =
            shouldInsertUnreadDividerForMessage(insertedUnreadDivider, state.firstUnreadMessageId, messageId)
        if (shouldInsertUnreadDivider) {
            insertedUnreadDivider = true
            timelineItems += ConversationTimelineItem.UnreadDivider(unreadCount = state.unreadMessageCount)
        }
        val topGapDp = resolveMessageTopGapDp(index, isNewDay, previousWasOutbound, isOutbound, incomingSenderChanged)
        val isFirstInGroup =
            isNewDay || shouldInsertUnreadDivider || previousWasOutbound != isOutbound || incomingSenderChanged
        if (currentDate != null) previousDate = currentDate
        previousWasOutbound = isOutbound
        previousIncomingSenderKey = if (isOutbound) null else currentSenderKey
        timelineItems +=
            ConversationTimelineItem.MessageItem(
                buildConversationMessageEntry(
                    state = state,
                    item = item,
                    outboundMeta = outboundMeta,
                    isDualSimThread = isDualSimThread,
                    rawSender = rawSender,
                    currentSenderKey = currentSenderKey,
                    topGapDp = topGapDp,
                    isFirstInGroup = isFirstInGroup,
                    reactions = foldedReactions[messageId].orEmpty(),
                ),
            )
    }
    return timelineItems
}

@Suppress("LongParameterList")
private fun buildConversationMessageEntry(
    state: ConversationMoveUiState,
    item: EvaluatedSmsMessage,
    outboundMeta: OutboundMessageMeta?,
    isDualSimThread: Boolean,
    rawSender: String?,
    currentSenderKey: String?,
    topGapDp: Int,
    isFirstInGroup: Boolean,
    reactions: List<MessageReactionGroup>,
): ConversationMessageEntry {
    val messageId = item.sms.messageId
    val isOutbound = outboundMeta != null
    val mmsMeta = state.mmsMetaByMessageId[messageId]
    val messageSubId =
        outboundMeta
            ?.subscriptionId
            ?.takeIf { it >= 0 }
            ?: state.messageSubIdByMessageId[messageId]
            ?: mmsMeta?.subscriptionId?.takeIf { it >= 0 }
            ?: SubscriptionManager.INVALID_SUBSCRIPTION_ID
    val incomingSimLabel =
        if (isDualSimThread && !isOutbound) {
            state.messageSimLabelByMessageId[messageId]
                ?.takeIf { it.isNotBlank() }
                ?: mmsMeta?.simLabel?.takeIf { it.isNotBlank() }
        } else {
            null
        }
    val senderAttributionLabel =
        if (!isOutbound && state.isGroupMmsThread && isFirstInGroup) {
            val trimmedSender = checkNotNull(rawSender)
            val normalizedKey = checkNotNull(currentSenderKey)
            state.senderDisplayNamesByAddress[trimmedSender]
                ?: state.senderDisplayNamesByAddress[normalizedKey]
                ?: trimmedSender.takeIf { it.isNotEmpty() }
        } else {
            null
        }
    return ConversationMessageEntry(
        item = item,
        outboundMeta = outboundMeta,
        mmsMeta = mmsMeta,
        messageSubId = messageSubId,
        incomingSimLabel = incomingSimLabel,
        senderAttributionLabel = senderAttributionLabel,
        topGapDp = topGapDp,
        isFirstInGroup = isFirstInGroup,
        reactions = reactions,
    )
}

@Composable
private fun ConversationUnreadDivider(
    unreadCount: Int,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val label =
        if (unreadCount > 0) {
            pluralStringResource(R.plurals.inbox_unread_divider_count, unreadCount, unreadCount)
        } else {
            stringResource(R.string.inbox_unread_divider_fallback)
        }
    Row(
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {}
                .testTag("conversation_unread_divider"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.dp,
            color = extended.controlBorder,
        )
        Surface(
            shape = CircleShape,
            color = colors.secondaryContainer,
            border = BorderStroke(1.dp, extended.controlBorder),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSecondaryContainer,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
        HorizontalDivider(
            modifier = Modifier.weight(1f),
            thickness = 1.dp,
            color = extended.controlBorder,
        )
    }
}

@Composable
private fun ConversationLoadingSkeleton(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val loadingCd = stringResource(R.string.inbox_conversation_loading_cd)
    val bubbleSpecs =
        listOf(
            Triple(false, 220.dp, 52.dp),
            Triple(true, 172.dp, 44.dp),
            Triple(false, 248.dp, 64.dp),
            Triple(true, 196.dp, 48.dp),
        )
    Column(
        modifier =
            modifier
                .padding(horizontal = 16.dp, vertical = 20.dp)
                .semantics(mergeDescendants = true) {
                    contentDescription = loadingCd
                    liveRegion = LiveRegionMode.Polite
                }.testTag("conversation_loading_skeleton"),
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.Bottom),
    ) {
        bubbleSpecs.forEach { (isOutbound, widthDp, heightDp) ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = if (isOutbound) Arrangement.End else Arrangement.Start,
            ) {
                Surface(
                    color = if (isOutbound) colors.surfaceContainerHighest else colors.surfaceContainerHigh,
                    shape = MaterialTheme.shapes.large,
                    modifier =
                        Modifier
                            .width(widthDp)
                            .height(heightDp),
                ) {}
            }
        }
    }
}

@Composable
private fun ConversationEmptyState(
    hasWallpaper: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    if (!hasWallpaper) {
        AccessibleStatePlaceholder(
            kind = AccessibleStatePlaceholderKind.Empty,
            title = stringResource(R.string.inbox_conversation_empty_title),
            message = stringResource(R.string.inbox_conversation_empty_body),
            icon = Icons.Outlined.ChatBubbleOutline,
            iconTint = colors.onSurfaceVariant,
            titleIsHeading = true,
            modifier = modifier.testTag("conversation_empty_state"),
        )
        return
    }
    val extended = LocalPrivateSmsExtendedColors.current
    Box(
        modifier = modifier.padding(horizontal = 24.dp, vertical = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            shape = MaterialTheme.shapes.large,
            color = colors.surfaceContainerHigh,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, extended.controlBorder),
            shadowElevation = 1.dp,
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Empty,
                title = stringResource(R.string.inbox_conversation_empty_title),
                message = stringResource(R.string.inbox_conversation_empty_body),
                icon = Icons.Outlined.ChatBubbleOutline,
                iconTint = colors.onSurfaceVariant,
                titleIsHeading = true,
                modifier = Modifier.testTag("conversation_empty_state"),
            )
        }
    }
}

@Composable
private fun ConversationJumpToLatestButton(
    unreadCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val contentDescription =
        if (unreadCount > 0) {
            pluralStringResource(
                id = R.plurals.inbox_jump_to_latest_unread_cd,
                count = unreadCount,
                unreadCount,
            )
        } else {
            stringResource(R.string.inbox_jump_to_latest_cd)
        }
    JumpToLatestButton(
        unreadCount = unreadCount,
        contentDescription = contentDescription,
        onClick = onClick,
        modifier = modifier,
        buttonTestTag = "conversation_jump_to_latest_button",
        badgeTestTag = "conversation_jump_to_latest_badge",
    )
}

private fun seedInitialUnreadInboundIds(
    reversedTimelineItems: List<ConversationTimelineItem>,
    firstUnreadMessageId: String?,
    unreadMessageCount: Int,
): Set<String> {
    if (unreadMessageCount <= 0 || reversedTimelineItems.isEmpty()) return emptySet()
    val firstUnreadIndex =
        firstUnreadMessageId
            ?.takeIf { it.isNotBlank() }
            ?.let { targetId ->
                reversedTimelineItems.indexOfFirst { item ->
                    item is ConversationTimelineItem.MessageItem &&
                        item.entry.item.sms.messageId == targetId
                }
            }
            ?: -1
    if (firstUnreadIndex >= 0) {
        return reversedTimelineItems
            .subList(0, firstUnreadIndex + 1)
            .mapNotNull { item ->
                val messageItem = item as? ConversationTimelineItem.MessageItem ?: return@mapNotNull null
                if (messageItem.entry.outboundMeta == null) messageItem.entry.item.sms.messageId else null
            }.toSet()
    }
    if (firstUnreadMessageId.isNullOrBlank()) {
        return reversedTimelineItems
            .asSequence()
            .filterIsInstance<ConversationTimelineItem.MessageItem>()
            .filter { it.entry.outboundMeta == null }
            .take(unreadMessageCount)
            .map { it.entry.item.sms.messageId }
            .toSet()
    }
    return emptySet()
}

private fun collectNewlyArrivedInboundIds(
    reversedTimelineItems: List<ConversationTimelineItem>,
    previousNewestKey: String,
): List<String> =
    reversedTimelineItems
        .takeWhile { it.key != previousNewestKey }
        .mapNotNull { item ->
            val messageItem = item as? ConversationTimelineItem.MessageItem ?: return@mapNotNull null
            if (messageItem.entry.outboundMeta == null) messageItem.entry.item.sms.messageId else null
        }

private fun countTrackedUnseenInboundBelowViewport(
    reversedTimelineItems: List<ConversationTimelineItem>,
    scheduledCount: Int,
    firstVisibleItemIndex: Int,
    trackedUnseenIds: Set<String>,
): Int {
    if (trackedUnseenIds.isEmpty()) return 0
    var count = 0
    for (index in reversedTimelineItems.indices) {
        val listIndex = scheduledCount + index
        if (listIndex >= firstVisibleItemIndex) break
        val item = reversedTimelineItems[index]
        if (item is ConversationTimelineItem.MessageItem &&
            item.entry.outboundMeta == null &&
            item.entry.item.sms.messageId in trackedUnseenIds
        ) {
            count += 1
        }
    }
    return count
}

private fun isIncomingSenderChanged(
    isGroupMmsThread: Boolean,
    isOutbound: Boolean,
    previousWasOutbound: Boolean?,
    currentSenderKey: String?,
    previousIncomingSenderKey: String?,
): Boolean =
    isGroupMmsThread &&
        !isOutbound &&
        previousWasOutbound == false &&
        currentSenderKey != previousIncomingSenderKey

private fun resolveMessageTopGapDp(
    index: Int,
    isNewDay: Boolean,
    previousWasOutbound: Boolean?,
    isOutbound: Boolean,
    incomingSenderChanged: Boolean,
): Int =
    when {
        isNewDay || index == 0 -> 0
        previousWasOutbound == isOutbound && !incomingSenderChanged -> 6
        else -> 14
    }

@Composable
private fun ConversationDateSeparator(
    label: String,
    hasWallpaper: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val displayLabel =
        when (label) {
            "Today" -> stringResource(R.string.inbox_date_today)
            "Yesterday" -> stringResource(R.string.inbox_date_yesterday)
            else -> label
        }
    Box(
        modifier = modifier.fillMaxWidth(),
        contentAlignment = Alignment.Center,
    ) {
        Surface(
            color = colors.surfaceContainerHigh,
            shape = CircleShape,
            border = BorderStroke(1.dp, controlBorder),
            shadowElevation = if (hasWallpaper) 1.dp else 0.dp,
            modifier = Modifier.testTag("conversation_date_separator"),
        ) {
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = if (hasWallpaper) colors.onSurface else colors.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun ConversationTopBarContactAvatar(
    displayTitle: String,
    contactBitmap: ImageBitmap?,
    avatarInitials: String?,
    canOpenOrAddContact: Boolean,
    contactActionLabel: String,
    onOpenOrAddContact: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val avatarContentDescription = displayTitle.trim().takeIf { it.isNotEmpty() } ?: contactActionLabel
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier
                .padding(end = 6.dp)
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(CircleShape)
                .testTag("conversation_top_bar_avatar")
                .then(
                    if (canOpenOrAddContact) {
                        Modifier
                            .clickable(
                                role = Role.Button,
                                onClickLabel = contactActionLabel,
                                onClick = onOpenOrAddContact,
                            ).semantics {
                                contentDescription = avatarContentDescription
                            }
                    } else {
                        Modifier.decorativeSemantics()
                    },
                ),
    ) {
        if (contactBitmap != null) {
            Surface(
                color = colors.secondaryContainer,
                shape = CircleShape,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Image(
                        bitmap = contactBitmap,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .clip(CircleShape)
                                .decorativeSemantics(),
                    )
                }
            }
        } else if (avatarInitials != null) {
            DecorativeInitialsCircle(
                initials = avatarInitials,
                size = 40.dp,
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                textStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
            )
        } else {
            Surface(
                color = colors.secondaryContainer,
                shape = CircleShape,
                modifier = Modifier.size(40.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Person,
                        contentDescription = null,
                        tint = colors.onSecondaryContainer,
                        modifier =
                            Modifier
                                .size(20.dp)
                                .decorativeSemantics(),
                    )
                }
            }
        }
    }
}

private fun resolveTopBarTitleClick(
    isGroupMmsThread: Boolean,
    canOpenOrAddContact: Boolean,
    actionLabel: String,
    onOpenGroupParticipants: () -> Unit,
    onOpenOrAddContact: () -> Unit,
): Pair<(() -> Unit)?, String?> =
    when {
        isGroupMmsThread -> onOpenGroupParticipants to actionLabel
        canOpenOrAddContact -> onOpenOrAddContact to actionLabel
        else -> null to null
    }

internal data class ConversationTopBarTriageActions(
    val isMuted: Boolean = false,
    val showEmptySpam: Boolean = false,
    val showPromoUnsubscribe: Boolean = false,
    val isPromoOptedOut: Boolean = false,
    val isPromoOptOutBusy: Boolean = false,
    val onRequestPromoUnsubscribe: () -> Unit = {},
    val onUndoPromoOptOut: () -> Unit = {},
    val onOpenTextSizeControls: () -> Unit = {},
    val onOpenChatThemePicker: () -> Unit = {},
    val onOpenNotificationSettings: () -> Unit = {},
    val onOpenRemindMeSheet: () -> Unit = {},
    val onRequestEmptySpam: () -> Unit = {},
    val onExportChat: (() -> Unit)? = null,
    val isSubjectFieldVisible: Boolean = false,
    val onToggleSubjectField: (() -> Unit)? = null,
    val onOpenJumpToDate: (() -> Unit)? = null,
    val onAddToHomeScreen: (() -> Unit)? = null,
    val autoDeleteWindow: ThreadAutoDeleteWindow = ThreadAutoDeleteWindow.OFF,
    val onOpenAutoDeleteTimerSheet: (() -> Unit)? = null,
    val conversationSignatureOverride: ConversationSignatureOverride = ConversationSignatureOverride.Inherit,
    val onOpenSignatureOverrideSheet: (() -> Unit)? = null,
    val onMarkAsUnread: (() -> Unit)? = null,
    val isArchived: Boolean = false,
    val onToggleArchive: (() -> Unit)? = null,
)

@Composable
private fun ConversationTopBar(
    header: TraiHeaderInfo,
    displayTitle: String = header.rawSender,
    displaySubtitle: String = header.displaySubtitle,
    contactPhotoUri: String? = null,
    isGroupMmsThread: Boolean = false,
    groupParticipants: List<GroupParticipantUiModel> = emptyList(),
    canCallSender: Boolean = false,
    canOpenOrAddContact: Boolean = false,
    isSavedContact: Boolean = false,
    onCallSender: () -> Unit = {},
    onOpenOrAddContact: () -> Unit = {},
    onOpenThreadSearch: () -> Unit = {},
    onOpenThreadGallery: () -> Unit = {},
    onOpenGroupParticipants: () -> Unit = {},
    onRenameGroup: () -> Unit = {},
    onAddPeopleToGroup: ((List<String>) -> Unit)? = null,
    onBackClick: () -> Unit,
    canSelectMessages: Boolean = false,
    onSelectMessages: () -> Unit = {},
    onLockConversationToVault: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
    onMoveConversationToTrash: () -> Unit,
    triageActions: ConversationTopBarTriageActions = ConversationTopBarTriageActions(),
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val currentLocale = LocalLocale.current.platformLocale
    var showOptionsSheet by rememberSaveable(displayTitle) { mutableStateOf(false) }
    var showDetailsAndPrivacySheet by rememberSaveable(displayTitle) { mutableStateOf(false) }
    val avatarInitials = remember(displayTitle, currentLocale) { extractSenderInitials(displayTitle, currentLocale) }
    val groupParticipantsActionLabel = stringResource(R.string.inbox_view_group_participants_action)
    val contactActionLabel =
        if (isSavedContact) {
            stringResource(R.string.inbox_top_bar_view_contact)
        } else {
            stringResource(R.string.inbox_top_bar_add_to_contacts)
        }
    val cachedContactBitmap =
        remember(contactPhotoUri, isGroupMmsThread) {
            if (contactPhotoUri.isNullOrBlank() || isGroupMmsThread) {
                null
            } else {
                getCachedSampledLocalImage(
                    uriString = contactPhotoUri,
                    maxDimensionPx = CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX,
                )
            }
        }
    val contactBitmap by produceState<ImageBitmap?>(
        initialValue = cachedContactBitmap,
        key1 = contactPhotoUri,
        key2 = isGroupMmsThread,
    ) {
        if (cachedContactBitmap != null) {
            value = cachedContactBitmap
            return@produceState
        }
        value =
            if (contactPhotoUri.isNullOrBlank() || isGroupMmsThread) {
                null
            } else {
                ThreadGalleryImageCacheErasureHook.ensureRegistered()
                withContext(Dispatchers.IO) {
                    decodeSampledLocalImage(
                        context = context,
                        uriString = contactPhotoUri,
                        maxDimensionPx = CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX,
                    )
                }
            }
    }

    val (titleClickAction, titleClickLabel) =
        resolveTopBarTitleClick(
            isGroupMmsThread = isGroupMmsThread,
            canOpenOrAddContact = canOpenOrAddContact,
            actionLabel = if (isGroupMmsThread) groupParticipantsActionLabel else contactActionLabel,
            onOpenGroupParticipants = onOpenGroupParticipants,
            onOpenOrAddContact = onOpenOrAddContact,
        )

    val activeAutoDeleteBadge = formatThreadAutoDeleteShortBadge(triageActions.autoDeleteWindow)
    val activeAutoDeleteLabel =
        if (triageActions.autoDeleteWindow.isEnabled) {
            formatThreadAutoDeleteWindowLabel(triageActions.autoDeleteWindow)
        } else {
            null
        }
    Surface(
        color = colors.surfaceContainerLow,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            ScreenTopBar(
                title = displayTitle,
                titleStyle = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                titleColor = colors.onSurface,
                titleMaxLines = 1,
                titleOverflow = TextOverflow.Ellipsis,
                titleTestTag = "conversation_top_bar_title",
                onTitleClick = titleClickAction,
                titleClickLabel = titleClickLabel,
                subtitle = if (isGroupMmsThread || activeAutoDeleteBadge != null) null else displaySubtitle,
                subtitleContent =
                    buildConversationTopBarSubtitleContent(
                        displaySubtitle = displaySubtitle,
                        isGroupMmsThread = isGroupMmsThread,
                        activeAutoDeleteBadge = activeAutoDeleteBadge,
                        activeAutoDeleteLabel = activeAutoDeleteLabel,
                        onOpenGroupParticipants = onOpenGroupParticipants,
                    ),
                subtitleStyle = MaterialTheme.typography.labelMedium,
                subtitleColor = colors.onSurfaceVariant,
                subtitleMaxLines = 1,
                subtitleOverflow = TextOverflow.Ellipsis,
                subtitleTestTag = "conversation_top_bar_subtitle",
                titleSubtitleSpacing = 1.dp,
                leadingContent = {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.size(48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.inbox_action_back_cd),
                            tint = colors.onSurface,
                        )
                    }

                    if (isGroupMmsThread) {
                        GroupOverlappingAvatarBadge(
                            participants = groupParticipants,
                            onClick = onOpenGroupParticipants,
                            modifier = Modifier.padding(end = 10.dp),
                        )
                    } else {
                        ConversationTopBarContactAvatar(
                            displayTitle = displayTitle,
                            contactBitmap = contactBitmap,
                            avatarInitials = avatarInitials,
                            canOpenOrAddContact = canOpenOrAddContact,
                            contactActionLabel = contactActionLabel,
                            onOpenOrAddContact = onOpenOrAddContact,
                        )
                    }
                },
                leadingSpacing = 0.dp,
                trailingActions = {
                    IconButton(
                        onClick = onOpenThreadSearch,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("conversation_search_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Search,
                            contentDescription = stringResource(R.string.inbox_search_in_conversation_cd),
                            tint = colors.onSurface,
                        )
                    }
                    if (canCallSender) {
                        IconButton(
                            onClick = onCallSender,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("conversation_call_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Call,
                                contentDescription = stringResource(R.string.inbox_call_contact_cd, displayTitle),
                                tint = colors.onSurface,
                            )
                        }
                    }
                    IconButton(
                        onClick = { showOptionsSheet = true },
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("conversation_overflow_menu_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.inbox_more_options_cd),
                            tint = colors.onSurface,
                        )
                    }
                    ConversationTopBarOptionsSheets(
                        showOptionsSheet = showOptionsSheet,
                        showDetailsAndPrivacySheet = showDetailsAndPrivacySheet,
                        isGroupMmsThread = isGroupMmsThread,
                        groupParticipants = groupParticipants,
                        canSelectMessages = canSelectMessages,
                        triageActions = triageActions,
                        onDismissOptions = { showOptionsSheet = false },
                        onDismissDetailsAndPrivacy = { showDetailsAndPrivacySheet = false },
                        onOpenDetailsAndPrivacy = { showDetailsAndPrivacySheet = true },
                        onOpenThreadGallery = onOpenThreadGallery,
                        onRenameGroup = onRenameGroup,
                        onAddPeopleToGroup = onAddPeopleToGroup,
                        onSelectMessages = onSelectMessages,
                        onLockConversationToVault = onLockConversationToVault,
                        onBlockSender = onBlockSender,
                        onReportSpam1909 = onReportSpam1909,
                        onMoveConversationToTrash = onMoveConversationToTrash,
                    )
                },
                modifier =
                    Modifier
                        .heightIn(min = 64.dp)
                        .padding(horizontal = 4.dp),
            )
            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ConversationTopBarOptionsSheets(
    showOptionsSheet: Boolean,
    showDetailsAndPrivacySheet: Boolean,
    isGroupMmsThread: Boolean,
    groupParticipants: List<GroupParticipantUiModel> = emptyList(),
    canSelectMessages: Boolean,
    triageActions: ConversationTopBarTriageActions,
    onDismissOptions: () -> Unit,
    onDismissDetailsAndPrivacy: () -> Unit,
    onOpenDetailsAndPrivacy: () -> Unit,
    onOpenThreadGallery: () -> Unit,
    onRenameGroup: () -> Unit,
    onAddPeopleToGroup: ((List<String>) -> Unit)? = null,
    onSelectMessages: () -> Unit,
    onLockConversationToVault: () -> Unit,
    onBlockSender: () -> Unit,
    onReportSpam1909: () -> Unit,
    onMoveConversationToTrash: () -> Unit,
) {
    if (showOptionsSheet) {
        ConversationOptionsSheet(
            isGroupMmsThread = isGroupMmsThread,
            canSelectMessages = canSelectMessages,
            triageActions = triageActions,
            onDismiss = onDismissOptions,
            onOpenThreadGallery = onOpenThreadGallery,
            onRenameGroup = onRenameGroup,
            onAddPeople =
                onAddPeopleToGroup?.let { addPeople ->
                    {
                        addPeople(extractAddPeopleRecipientAddresses(groupParticipants))
                    }
                },
            onSelectMessages = onSelectMessages,
            onOpenDetailsAndPrivacy = onOpenDetailsAndPrivacy,
            onMoveConversationToTrash = onMoveConversationToTrash,
        )
    }
    if (showDetailsAndPrivacySheet) {
        ConversationDetailsAndPrivacySheet(
            isGroupMmsThread = isGroupMmsThread,
            triageActions = triageActions,
            onDismiss = onDismissDetailsAndPrivacy,
            onLockConversationToVault = onLockConversationToVault,
            onBlockSender = onBlockSender,
            onReportSpam1909 = onReportSpam1909,
        )
    }
}

private fun buildConversationTopBarSubtitleContent(
    displaySubtitle: String,
    isGroupMmsThread: Boolean,
    activeAutoDeleteBadge: String?,
    activeAutoDeleteLabel: String?,
    onOpenGroupParticipants: () -> Unit,
): (@Composable () -> Unit)? =
    when {
        activeAutoDeleteBadge != null && activeAutoDeleteLabel != null -> {
            {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (isGroupMmsThread) {
                        ConversationTopBarGroupSubtitleText(
                            displaySubtitle = displaySubtitle,
                            onOpenGroupParticipants = onOpenGroupParticipants,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                    } else if (displaySubtitle.isNotBlank()) {
                        Text(
                            text = displaySubtitle,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false).testTag("conversation_top_bar_subtitle"),
                        )
                    }
                    ConversationHeaderAutoDeleteBadge(
                        shortLabel = activeAutoDeleteBadge,
                        fullDurationLabel = activeAutoDeleteLabel,
                    )
                }
            }
        }
        isGroupMmsThread -> {
            {
                ConversationTopBarGroupSubtitleText(
                    displaySubtitle = displaySubtitle,
                    onOpenGroupParticipants = onOpenGroupParticipants,
                )
            }
        }
        else -> null
    }

@Composable
private fun ConversationTopBarGroupSubtitleText(
    displaySubtitle: String,
    onOpenGroupParticipants: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Text(
        text = displaySubtitle,
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier =
            modifier
                .minimumInteractiveComponentSize()
                .clip(MaterialTheme.shapes.extraSmall)
                .clickable(
                    role = Role.Button,
                    onClickLabel = stringResource(R.string.inbox_view_group_participants_action),
                    onClick = onOpenGroupParticipants,
                ).testTag("conversation_top_bar_subtitle"),
    )
}

@Composable
private fun ConversationHeaderAutoDeleteBadge(
    shortLabel: String,
    fullDurationLabel: String,
) {
    val containerColor = PrivateSmsInteractiveSurfaceDefaults.tonalContainerColor()
    val contentColor = PrivateSmsInteractiveSurfaceDefaults.tonalContentColor()
    val accessibilityDescription = stringResource(R.string.inbox_header_auto_delete_active_cd, fullDurationLabel)
    Surface(
        color = containerColor,
        contentColor = contentColor,
        shape = MaterialTheme.shapes.extraSmall,
        modifier =
            Modifier
                .testTag("conversation_header_auto_delete_indicator")
                .clearAndSetSemantics {
                    contentDescription = accessibilityDescription
                },
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 1.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Timer,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(12.dp),
            )
            Text(
                text = shortLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                color = contentColor,
                maxLines = 1,
            )
        }
    }
}

@Composable
fun PromotionalPhishingWarningBanner(
    banner: PhishingBanner,
    modifier: Modifier = Modifier,
    onBlockSender: (() -> Unit)? = null,
    onReportNotSpam: (() -> Unit)? = null,
    onEmptySpam: (() -> Unit)? = null,
) {
    val hasActions = onBlockSender != null || onReportNotSpam != null || onEmptySpam != null
    val colors = MaterialTheme.colorScheme
    AccessibleStatusBanner(
        title = banner.title,
        message = banner.description,
        severity = AccessibleStatusBannerSeverity.SecurityAlert,
        leadingIcon = Icons.Outlined.WarningAmber,
        leadingIconContentDescription = stringResource(R.string.inbox_phishing_warning_cd),
        actionsContent =
            if (hasActions) {
                {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        if (onBlockSender != null) {
                            TextButton(
                                onClick = onBlockSender,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("phishing_banner_block_sender_btn"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Block,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = colors.error,
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.inbox_banner_block_sender),
                                    color = colors.error,
                                )
                            }
                        }
                        if (onReportNotSpam != null) {
                            TextButton(
                                onClick = onReportNotSpam,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("phishing_banner_not_spam_btn"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.CheckCircle,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(text = stringResource(R.string.inbox_banner_not_spam))
                            }
                        }
                        if (onEmptySpam != null) {
                            TextButton(
                                onClick = onEmptySpam,
                                modifier =
                                    Modifier
                                        .heightIn(min = 48.dp)
                                        .testTag("phishing_banner_empty_spam_btn"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.DeleteSweep,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                    tint = colors.error,
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = stringResource(R.string.inbox_banner_empty_spam),
                                    color = colors.error,
                                )
                            }
                        }
                    }
                }
            } else {
                null
            },
        modifier = modifier.testTag("phishing_warning_banner"),
    )
}

@Composable
private fun GroupOverlappingAvatarBadge(
    participants: List<GroupParticipantUiModel>,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val avatarSize = (28f * fontScale).dp
    val badgeWidth = (44f * fontScale).dp
    val firstInitials = participants.getOrNull(0)?.initials ?: "G"
    val secondInitials = participants.getOrNull(1)?.initials ?: "+"
    val actionLabel = stringResource(R.string.inbox_view_group_participants_action)
    val badgeBorder = BorderStroke(1.5.dp, colors.surfaceContainerLow)
    val initialsStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold)
    Box(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .widthIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable(
                    role = Role.Button,
                    onClickLabel = actionLabel,
                    onClick = onClick,
                ).semantics {
                    contentDescription = actionLabel
                }.testTag("conversation_group_avatar_badge"),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier =
                Modifier
                    .width(badgeWidth)
                    .height(avatarSize),
        ) {
            DecorativeInitialsCircle(
                initials = secondInitials,
                size = avatarSize,
                containerColor = colors.tertiaryContainer,
                contentColor = colors.onTertiaryContainer,
                textStyle = initialsStyle,
                border = badgeBorder,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
            DecorativeInitialsCircle(
                initials = firstInitials,
                size = avatarSize,
                containerColor = colors.secondaryContainer,
                contentColor = colors.onSecondaryContainer,
                textStyle = initialsStyle,
                border = badgeBorder,
                modifier = Modifier.align(Alignment.CenterStart),
            )
        }
    }
}

@Composable
private fun IncomingSenderAttributionLabel(
    label: String?,
    messageId: String,
) {
    if (label.isNullOrBlank()) return
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    Surface(
        color = colors.surfaceContainerHigh,
        shape = CircleShape,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .padding(start = 4.dp, bottom = 4.dp)
                .testTag("incoming_sender_label_$messageId"),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = colors.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 2.dp),
        )
    }
}

private fun MmsMessageMeta?.isPendingOrFailedDownload(): Boolean =
    this != null &&
        (
            downloadState == MmsDownloadState.RETRYABLE_FAILURE ||
                downloadState == MmsDownloadState.DOWNLOADING
        )

@Composable
private fun Modifier.messageSelectionSemantics(
    isSelectionMode: Boolean,
    isSelected: Boolean,
    isMetadataExpanded: Boolean = false,
    onToggleSelectionAction: (() -> Unit)?,
    onReplyAction: (() -> Unit)? = null,
    doubleTapActionLabel: String? = null,
    onDoubleTapAction: (() -> Unit)? = null,
): Modifier {
    val selectActionLabel =
        stringResource(if (isSelected) R.string.inbox_a11y_deselect_message else R.string.inbox_a11y_select_message)
    val replyActionLabel = stringResource(R.string.inbox_a11y_reply_message)
    val resolvedStateDescription =
        if (isSelectionMode) {
            stringResource(
                if (isSelected) {
                    R.string.inbox_gallery_item_selected_state
                } else {
                    R.string.inbox_gallery_item_not_selected_state
                },
            )
        } else {
            stringResource(
                if (isMetadataExpanded) {
                    R.string.inbox_bubble_details_expanded_state
                } else {
                    R.string.inbox_bubble_details_collapsed_state
                },
            )
        }
    return semantics {
        if (isSelectionMode) {
            toggleableState = ToggleableState(isSelected)
        }
        if (resolvedStateDescription.isNotBlank()) {
            stateDescription = resolvedStateDescription
        }
        val actions =
            buildList {
                onToggleSelectionAction?.let { toggle ->
                    add(
                        CustomAccessibilityAction(label = selectActionLabel) {
                            toggle()
                            true
                        },
                    )
                }
                if (onReplyAction != null) {
                    add(
                        CustomAccessibilityAction(label = replyActionLabel) {
                            onReplyAction()
                            true
                        },
                    )
                }
                buildDoubleTapCustomAccessibilityAction(
                    isSelectionMode = isSelectionMode,
                    doubleTapActionLabel = doubleTapActionLabel,
                    replyActionLabel = if (onReplyAction != null) replyActionLabel else null,
                    onDoubleTapAction = onDoubleTapAction,
                )?.let(::add)
            }
        if (actions.isNotEmpty()) {
            customActions = actions
        }
    }
}

private fun buildDoubleTapCustomAccessibilityAction(
    isSelectionMode: Boolean,
    doubleTapActionLabel: String?,
    replyActionLabel: String?,
    onDoubleTapAction: (() -> Unit)?,
): CustomAccessibilityAction? {
    if (isSelectionMode || onDoubleTapAction == null) return null
    val trimmedLabel = doubleTapActionLabel?.trim().orEmpty()
    if (trimmedLabel.isEmpty() || trimmedLabel == replyActionLabel) return null
    return CustomAccessibilityAction(label = trimmedLabel) {
        onDoubleTapAction()
        true
    }
}

@Composable
private fun resolveDoubleTapAccessibilityLabel(
    action: ConversationDoubleTapAction,
    isSelectionMode: Boolean,
    hasDoubleClickHandler: Boolean,
): String? {
    if (isSelectionMode || !hasDoubleClickHandler) return null
    return when (action) {
        ConversationDoubleTapAction.OFF -> null
        ConversationDoubleTapAction.STAR -> stringResource(R.string.inbox_a11y_double_tap_star)
        ConversationDoubleTapAction.COPY -> stringResource(R.string.inbox_a11y_double_tap_copy)
        ConversationDoubleTapAction.QUICK_REACT -> stringResource(R.string.inbox_a11y_double_tap_quick_react)
        ConversationDoubleTapAction.REPLY -> stringResource(R.string.inbox_a11y_reply_message)
    }
}

private data class SmsBubbleVisualStyle(
    val containerColor: Color,
    val contentColor: Color,
    val linkColor: Color,
    val shape: Shape,
    val border: BorderStroke?,
    val maxWidth: Dp,
    val innerColumnWidthModifier: Modifier,
    val bubbleAlignment: Alignment,
    val isOutbound: Boolean,
    val testTag: String,
)

private fun MmsMessageMeta?.trimmedSubjectOrNull(): String? = this?.subject?.trim()?.takeIf { it.isNotEmpty() }

private fun resolveBubbleDoubleClick(
    messageId: String,
    isSelectionMode: Boolean,
    doubleTapCallback: ((String) -> Unit)?,
): (() -> Unit)? =
    if (isSelectionMode || doubleTapCallback == null) {
        null
    } else {
        { doubleTapCallback(messageId) }
    }

@Composable
private fun resolveBubbleClickLabel(
    isSelectionMode: Boolean,
    isSelected: Boolean,
    isMetadataExpanded: Boolean,
): String {
    val labelRes =
        when {
            isSelectionMode && isSelected -> R.string.inbox_a11y_deselect_message
            isSelectionMode -> R.string.inbox_a11y_select_message
            isMetadataExpanded -> R.string.inbox_bubble_hide_details_action
            else -> R.string.inbox_bubble_show_details_action
        }
    return stringResource(labelRes)
}

@Composable
private fun SmsBubbleContainer(
    entry: ConversationMessageEntry,
    mmsMeta: MmsMessageMeta?,
    style: SmsBubbleVisualStyle,
    searchQuery: String,
    chatFontScale: Float,
    isSelectionMode: Boolean = false,
    isSelected: Boolean,
    isMetadataExpanded: Boolean = false,
    suppressEntityActionChips: Boolean,
    swipeToReplyEnabled: Boolean,
    callbacks: ConversationRowCallbacks,
    header: (@Composable () -> Unit)? = null,
    footer: @Composable () -> Unit,
) {
    val item = entry.item
    val reactions = entry.reactions
    val messageId = item.sms.messageId
    val isOtpMessage = MessageLabel.OTP in item.decision.labels
    val onClick = remember(messageId, callbacks) { { callbacks.onSelectMessage(messageId) } }
    val onOpenMessageActions = remember(messageId, callbacks) { { callbacks.onOpenMessageActions(messageId) } }
    val onLongClick = remember(messageId, callbacks) { { callbacks.onLongPressMessage(messageId) } }
    val doubleTapAction = callbacks.doubleTapMessageAction
    val doubleTapCallback = callbacks.onDoubleTapMessage
    val onDoubleClick =
        remember(messageId, isSelectionMode, doubleTapCallback) {
            resolveBubbleDoubleClick(messageId, isSelectionMode, doubleTapCallback)
        }
    val doubleTapActionLabel =
        resolveDoubleTapAccessibilityLabel(
            action = doubleTapAction,
            isSelectionMode = isSelectionMode,
            hasDoubleClickHandler = onDoubleClick != null,
        )
    val onToggleSelectionAction = remember(messageId, callbacks) { { callbacks.onToggleSelectionAction(messageId) } }
    val onReplyAction = remember(messageId, callbacks) { { callbacks.onReplyMessage(messageId) } }
    val onUrlClick = remember(isOtpMessage, callbacks) { { url: String -> callbacks.onUrlClick(url, isOtpMessage) } }
    val onPhoneClick = remember(isOtpMessage, callbacks) { { phone: String -> callbacks.onPhoneClick(phone, isOtpMessage) } }
    val onEmailClick = remember(isOtpMessage, callbacks) { { email: String -> callbacks.onEmailClick(email, isOtpMessage) } }
    val onReactionClick = remember(messageId, callbacks) { { callbacks.onReactionClick(messageId) } }
    val colors = MaterialTheme.colorScheme
    val clickActionLabel = resolveBubbleClickLabel(isSelectionMode, isSelected, isMetadataExpanded)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = if (style.isOutbound) Alignment.End else Alignment.Start,
    ) {
        header?.invoke()
        SwipeToReplyBubbleContainer(
            messageId = messageId,
            isOutbound = style.isOutbound,
            enabled = swipeToReplyEnabled,
            onSwipeReply = onReplyAction,
        ) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = style.bubbleAlignment) {
                Surface(
                    color = style.containerColor,
                    shape = style.shape,
                    border = style.border,
                    modifier =
                        Modifier
                            .widthIn(max = style.maxWidth)
                            .messageSelectionSemantics(
                                isSelectionMode = isSelectionMode,
                                isSelected = isSelected,
                                isMetadataExpanded = isMetadataExpanded,
                                onToggleSelectionAction = onToggleSelectionAction,
                                onReplyAction = onReplyAction,
                                doubleTapActionLabel = doubleTapActionLabel,
                                onDoubleTapAction = onDoubleClick,
                            ).combinedClickable(
                                role = if (isSelectionMode) Role.Checkbox else Role.Button,
                                onClickLabel = clickActionLabel,
                                onClick = onClick,
                                onLongClick = onLongClick,
                                onDoubleClick = onDoubleClick,
                            ).testTag(style.testTag),
                ) {
                    Column(
                        modifier = style.innerColumnWidthModifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (mmsMeta != null && mmsMeta.parts.isNotEmpty()) {
                            MmsPartsBlock(mmsMeta = mmsMeta, isOutbound = style.isOutbound, callbacks = callbacks)
                        }

                        val mmsSubject = mmsMeta.trimmedSubjectOrNull()
                        val displayBody =
                            remember(item.sms.body, mmsSubject) {
                                stripDuplicatedMmsSubjectFromBody(item.sms.body, mmsSubject)
                            }
                        val parsedQuote = remember(displayBody) { SmsInlineQuoteSupport.parseInlineQuotedMessage(displayBody) }
                        val bodyTextToRender = parsedQuote?.replyBody ?: displayBody
                        if (parsedQuote != null) {
                            val originalMessageId =
                                remember(messageId, parsedQuote.quotedText, callbacks) {
                                    callbacks.resolveQuotedOriginalMessageId(messageId, parsedQuote.quotedText)
                                }
                            QuotedMessageCard(
                                messageId = messageId,
                                quotedText = parsedQuote.quotedText,
                                isOutbound = style.isOutbound,
                                contentColor = style.contentColor,
                                chatFontScale = chatFontScale,
                                onJumpToOriginal = originalMessageId?.let { targetId -> { callbacks.onJumpToQuotedMessage(targetId) } },
                            )
                        }
                        if (mmsSubject != null) {
                            val baseSubjectStyle = MaterialTheme.typography.titleSmall
                            Text(
                                text = mmsSubject,
                                style =
                                    baseSubjectStyle.copy(
                                        fontWeight = FontWeight.Bold,
                                        fontSize = baseSubjectStyle.fontSize * chatFontScale,
                                        lineHeight = 20.sp * chatFontScale,
                                    ),
                                color = style.contentColor,
                                modifier = Modifier.testTag("mms_bubble_subject_$messageId"),
                            )
                        }

                        if (bodyTextToRender.isNotBlank()) {
                            val detectedLinks = rememberDetectedLinks(body = bodyTextToRender)
                            val annotatedBody =
                                remember(
                                    bodyTextToRender,
                                    detectedLinks,
                                    searchQuery,
                                    style.linkColor,
                                    colors.tertiaryContainer,
                                    colors.onTertiaryContainer,
                                    onUrlClick,
                                    callbacks,
                                ) {
                                    buildMessageBodyAnnotatedString(
                                        body = bodyTextToRender,
                                        searchQuery = searchQuery,
                                        highlightColors =
                                            MessageBodyHighlightColors(
                                                linkColor = style.linkColor,
                                                searchHighlightBackground = colors.tertiaryContainer,
                                                searchHighlightContent = colors.onTertiaryContainer,
                                            ),
                                        callbacks = MessageLinkCallbacks(onUrlClick, onPhoneClick, onEmailClick),
                                        links = detectedLinks,
                                    )
                                }
                            val baseBodyStyle = MaterialTheme.typography.bodyLarge
                            Text(
                                text = annotatedBody,
                                style =
                                    baseBodyStyle.copy(
                                        fontSize = baseBodyStyle.fontSize * chatFontScale,
                                        lineHeight = 23.sp * chatFontScale,
                                    ),
                                color = style.contentColor,
                            )
                        }

                        footer()

                        val defaultCalendarEventTitle = stringResource(R.string.inbox_calendar_event_default_title)
                        val entityActionChips =
                            rememberEntityActionChipCandidates(
                                body = displayBody,
                                messageTimestampEpochMs = item.sms.timestampEpochMs,
                                isOtpMessage = isOtpMessage,
                                suppressEntityActionChips = suppressEntityActionChips,
                                defaultEventTitle = defaultCalendarEventTitle,
                            )
                        if (!entityActionChips.isEmpty) {
                            MessageEntityActionChipsRow(
                                messageId = messageId,
                                candidates = entityActionChips,
                                isOutbound = style.isOutbound,
                                onAddToCalendarClick = callbacks.onAddToCalendar,
                                onOpenInMapsClick = callbacks.onOpenInMaps,
                                onCopyReferenceCodeClick = callbacks.onCopyReferenceCode,
                            )
                        }
                    }
                }
            }
        }
        BubbleInlineMetadataRow(
            visible = isMetadataExpanded && !isSelectionMode,
            entry = entry,
            isOutbound = style.isOutbound,
            onMoreClick = onOpenMessageActions,
        )
        BubbleReactionsSection(
            messageId = messageId,
            reactions = reactions,
            alignEnd = style.isOutbound,
            onReactionClick = onReactionClick,
        )
    }
}

@Composable
private fun BubbleInlineMetadataRow(
    visible: Boolean,
    entry: ConversationMessageEntry,
    isOutbound: Boolean,
    onMoreClick: () -> Unit,
) {
    val reducedMotionEnabled = rememberReducedMotionEnabled()
    val locale = LocalLocale.current.platformLocale
    val messageId = entry.item.sms.messageId
    val fullTimestamp =
        remember(entry.item.sms.timestampEpochMs, entry.item.sms.formattedTime, locale) {
            MessageDetailsFormatter.formatFullTimestamp(
                timestampEpochMs = entry.item.sms.timestampEpochMs,
                locale = locale,
            ) ?: entry.item.sms.formattedTime
                .takeIf { it.isNotBlank() }
        }
    val deliveryStatusRes = MessageDetailsFormatter.resolveDeliveryStatusRes(entry.outboundMeta)
    val deliveryStatusLabel = deliveryStatusRes?.let { stringResource(it) }
    val simLabel =
        entry.outboundMeta?.simLabel?.takeIf { it.isNotBlank() }
            ?: entry.mmsMeta?.simLabel?.takeIf { it.isNotBlank() }
            ?: entry.incomingSimLabel?.takeIf { it.isNotBlank() }
    val categoryLabel =
        if (!isOutbound) {
            entry.item.decision.category.displayName
                .takeIf { it.isNotBlank() }
        } else {
            null
        }
    val metadataSegments =
        buildList {
            categoryLabel?.let(::add)
            fullTimestamp?.let(::add)
            deliveryStatusLabel?.let(::add)
            simLabel?.let(::add)
        }
    val moreCd = stringResource(R.string.inbox_bubble_more_actions_cd)
    val colors = MaterialTheme.colorScheme

    AnimatedVisibility(
        visible = visible,
        enter =
            if (reducedMotionEnabled) {
                EnterTransition.None
            } else {
                fadeIn(animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS)) +
                    expandVertically(
                        animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS),
                    )
            },
        exit =
            if (reducedMotionEnabled) {
                ExitTransition.None
            } else {
                fadeOut(animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS)) +
                    shrinkVertically(
                        animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS),
                    )
            },
    ) {
        FlowRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp, start = 4.dp, end = 4.dp)
                    .testTag("bubble_inline_metadata_$messageId"),
            horizontalArrangement =
                if (isOutbound) {
                    Arrangement.spacedBy(8.dp, Alignment.End)
                } else {
                    Arrangement.spacedBy(8.dp, Alignment.Start)
                },
            verticalArrangement = Arrangement.spacedBy(4.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            metadataSegments.forEachIndexed { index, segment ->
                Text(
                    text = if (index < metadataSegments.lastIndex) "$segment ·" else segment,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                )
            }
            IconButton(
                onClick = onMoreClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag("bubble_metadata_more_$messageId"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.MoreHoriz,
                    contentDescription = moreCd,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun IncomingSmsBubble(
    entry: ConversationMessageEntry,
    resolvedSimColors: SimChipColors? = null,
    searchQuery: String = "",
    chatFontScale: Float = 1.0f,
    chatBubblePalette: ResolvedChatBubblePalette? = null,
    isHighlighted: Boolean,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    isMetadataExpanded: Boolean = false,
    isStarred: Boolean = false,
    suppressEntityActionChips: Boolean = false,
    swipeToReplyEnabled: Boolean = true,
    callbacks: ConversationRowCallbacks,
) {
    val item = entry.item
    val mmsMeta = entry.mmsMeta
    val senderAttributionLabel = entry.senderAttributionLabel
    val incomingSimLabel = entry.incomingSimLabel
    val isOtpMessage = MessageLabel.OTP in item.decision.labels
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val baseBubbleShape = MaterialTheme.shapes.large
    val shape =
        if (entry.isFirstInGroup) {
            baseBubbleShape.copy(topStart = MaterialTheme.shapes.extraSmall.topStart)
        } else {
            baseBubbleShape
        }

    if (mmsMeta != null && mmsMeta.isPendingOrFailedDownload()) {
        val onRetryMmsDownload = remember(mmsMeta.mmsId, callbacks) { { callbacks.onRetryMmsDownload(mmsMeta.mmsId) } }
        Column(modifier = Modifier.fillMaxWidth()) {
            IncomingSenderAttributionLabel(label = senderAttributionLabel, messageId = item.sms.messageId)
            IncomingMmsDownloadStatusCard(mmsMeta = mmsMeta, shape = shape, onRetryMmsDownload = onRetryMmsDownload)
        }
        return
    }

    val bgColor =
        if (isHighlighted) colors.secondaryContainer else chatBubblePalette?.incomingContainer ?: colors.surfaceContainerHigh
    val textColor = if (isHighlighted) colors.onSecondaryContainer else colors.onSurface
    val metaColor = extended.subtleText
    val borderStroke =
        if (isHighlighted) BorderStroke(2.dp, colors.primary) else BorderStroke(1.dp, extended.controlBorder)
    val hasMmsParts = !mmsMeta?.parts.isNullOrEmpty()
    val extractedOtpCode =
        remember(item.sms.body, isOtpMessage) { if (isOtpMessage) extractOtpCodeForBubble(item.sms.body) else null }
    var otpCopied by remember(item.sms.messageId, extractedOtpCode) { mutableStateOf(false) }

    SmsBubbleContainer(
        entry = entry,
        mmsMeta = mmsMeta,
        style =
            SmsBubbleVisualStyle(
                containerColor = bgColor,
                contentColor = textColor,
                linkColor = colors.primary,
                shape = shape,
                border = borderStroke,
                maxWidth = 288.dp,
                innerColumnWidthModifier = if (hasMmsParts) Modifier.fillMaxWidth() else Modifier.width(IntrinsicSize.Max),
                bubbleAlignment = Alignment.CenterStart,
                isOutbound = false,
                testTag = "sms_bubble_${item.sms.messageId}",
            ),
        searchQuery = searchQuery,
        chatFontScale = chatFontScale,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        isMetadataExpanded = isMetadataExpanded,
        suppressEntityActionChips = suppressEntityActionChips,
        swipeToReplyEnabled = swipeToReplyEnabled,
        callbacks = callbacks,
        header = { IncomingSenderAttributionLabel(label = senderAttributionLabel, messageId = item.sms.messageId) },
        footer = {
            IncomingBubbleFooter(
                item = item,
                isStarred = isStarred,
                isOtpMessage = isOtpMessage,
                extractedOtpCode = extractedOtpCode,
                otpCopied = otpCopied,
                metaColor = metaColor,
                onCopyOtpClick = { code ->
                    otpCopied = true
                    callbacks.onCopyOtp(code)
                },
                simLabel = incomingSimLabel,
                bubbleContainerColor = bgColor,
                resolvedSimColors = resolvedSimColors,
            )
        },
    )
}

@Composable
private fun OutboundSmsBubble(
    entry: ConversationMessageEntry,
    meta: OutboundMessageMeta,
    resolvedSimColors: SimChipColors? = null,
    availableSims: AvailableSimsHolder = AvailableSimsHolder(),
    searchQuery: String = "",
    chatFontScale: Float = 1.0f,
    chatBubblePalette: ResolvedChatBubblePalette? = null,
    isHighlighted: Boolean = false,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    isMetadataExpanded: Boolean = false,
    isStarred: Boolean = false,
    suppressEntityActionChips: Boolean = false,
    swipeToReplyEnabled: Boolean = true,
    callbacks: ConversationRowCallbacks,
) {
    val item = entry.item
    val mmsMeta = entry.mmsMeta
    val onRetryClick = remember(meta.providerUri, callbacks) { { callbacks.onRetryFailedMessage(meta.providerUri) } }
    val colors = MaterialTheme.colorScheme
    val outboundColors = LocalPrivateSmsExtendedColors.current.prominentContainer
    val isFailed = meta.status == OutboundMessageStatus.FAILED
    val baseBubbleShape = MaterialTheme.shapes.large
    val shape =
        if (entry.isFirstInGroup) {
            baseBubbleShape.copy(topEnd = MaterialTheme.shapes.extraSmall.topEnd)
        } else {
            baseBubbleShape
        }
    val resolvedOutboundContainer = chatBubblePalette?.outboundContainer ?: outboundColors.container
    val resolvedOutboundContent = chatBubblePalette?.outboundContent ?: outboundColors.content
    val bgColor = if (isFailed) colors.errorContainer else resolvedOutboundContainer
    val bodyColor = if (isFailed) colors.onErrorContainer else resolvedOutboundContent
    val metaColor = resolvedOutboundContent.copy(alpha = 0.85f)
    val hasMmsParts = mmsMeta != null && mmsMeta.parts.isNotEmpty()

    SmsBubbleContainer(
        entry = entry,
        mmsMeta = mmsMeta,
        style =
            SmsBubbleVisualStyle(
                containerColor = bgColor,
                contentColor = bodyColor,
                linkColor = bodyColor,
                shape = shape,
                border = outboundBubbleBorder(isHighlighted, isFailed, colors),
                maxWidth = if (isFailed) 296.dp else 288.dp,
                innerColumnWidthModifier = outboundBubbleWidthModifier(isFailed, hasMmsParts = hasMmsParts),
                bubbleAlignment = Alignment.CenterEnd,
                isOutbound = true,
                testTag = "outbound_sms_bubble_${item.sms.messageId}",
            ),
        searchQuery = searchQuery,
        chatFontScale = chatFontScale,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        isMetadataExpanded = isMetadataExpanded,
        suppressEntityActionChips = suppressEntityActionChips,
        swipeToReplyEnabled = swipeToReplyEnabled,
        callbacks = callbacks,
        footer = {
            OutboundBubbleStatusFooter(
                isFailed = isFailed,
                item = item,
                meta = meta,
                mmsMeta = mmsMeta,
                isStarred = isStarred,
                metaColor = metaColor,
                bgColor = bgColor,
                resolvedSimColors = resolvedSimColors,
                availableSims = availableSims,
                callbacks = callbacks,
                onRetryClick = onRetryClick,
            )
        },
    )
}

internal const val SYNC_LINK_DETECTION_MAX_LENGTH = 512

@Composable
internal fun rememberDetectedLinks(body: String): List<DetectedLinkSpan> {
    val immediate =
        remember(body) {
            ConversationLinkDetector.lookupCachedLinks(body)
                ?: if (body.length <= SYNC_LINK_DETECTION_MAX_LENGTH) {
                    ConversationLinkDetector.detectLinks(body)
                } else {
                    null
                }
        }
    if (immediate != null) {
        return immediate
    }
    val resolved by produceState(
        initialValue = body to emptyList<DetectedLinkSpan>(),
        key1 = body,
    ) {
        value = body to emptyList()
        val detected =
            withContext(Dispatchers.Default) {
                ConversationLinkDetector.detectLinks(body)
            }
        value = body to detected
    }
    return if (resolved.first == body) resolved.second else emptyList()
}

@Composable
private fun rememberEntityActionChipCandidates(
    body: String,
    messageTimestampEpochMs: Long,
    isOtpMessage: Boolean,
    suppressEntityActionChips: Boolean,
    defaultEventTitle: String,
): MessageActionChipCandidates {
    val zoneId = ZoneId.systemDefault()
    val cachedOrBypassed =
        remember(
            body,
            messageTimestampEpochMs,
            isOtpMessage,
            suppressEntityActionChips,
            defaultEventTitle,
            zoneId,
        ) {
            ConversationDateAddressExtractor.lookupCached(
                body = body,
                messageTimestampEpochMs = messageTimestampEpochMs,
                isOtpMessage = isOtpMessage,
                isSpamThread = suppressEntityActionChips,
                hasPhishingBanner = suppressEntityActionChips,
                defaultEventTitle = defaultEventTitle,
                zoneId = zoneId,
            )
        }
    val candidates by produceState(
        initialValue = cachedOrBypassed ?: MessageActionChipCandidates(),
        keys =
            arrayOf(
                body,
                messageTimestampEpochMs,
                isOtpMessage,
                suppressEntityActionChips,
                defaultEventTitle,
                zoneId,
            ),
    ) {
        if (cachedOrBypassed != null) {
            value = cachedOrBypassed
            return@produceState
        }
        value = MessageActionChipCandidates()
        value =
            withContext(Dispatchers.Default) {
                ConversationDateAddressExtractor.extract(
                    body = body,
                    messageTimestampEpochMs = messageTimestampEpochMs,
                    isOtpMessage = isOtpMessage,
                    isSpamThread = suppressEntityActionChips,
                    hasPhishingBanner = suppressEntityActionChips,
                    defaultEventTitle = defaultEventTitle,
                    zoneId = zoneId,
                )
            }
    }
    return candidates
}

@Composable
@Suppress("LongParameterList")
private fun OutboundBubbleStatusFooter(
    isFailed: Boolean,
    item: EvaluatedSmsMessage,
    meta: OutboundMessageMeta,
    mmsMeta: MmsMessageMeta?,
    isStarred: Boolean,
    metaColor: Color,
    bgColor: Color,
    resolvedSimColors: SimChipColors?,
    availableSims: AvailableSimsHolder,
    callbacks: ConversationRowCallbacks,
    onRetryClick: () -> Unit,
) {
    if (isFailed) {
        val onRetryWithSimClick: ((Int) -> Unit)? =
            if (callbacks.hasAlternateSimRetryHandler) {
                remember(meta.providerUri, callbacks) {
                    { subId: Int -> callbacks.onRetryFailedMessageWithSim(meta.providerUri, subId) }
                }
            } else {
                null
            }
        val onEditFailedClick: (() -> Unit)? =
            if (mmsMeta == null && callbacks.hasEditFailedMessageHandler) {
                remember(item, meta.providerUri, callbacks) {
                    { callbacks.onEditFailedMessage(item, meta) }
                }
            } else {
                null
            }
        val onDeleteFailedClick =
            remember(item, callbacks) {
                { callbacks.onDeleteFailedMessage(item) }
            }
        OutboundFailedFooter(
            messageId = item.sms.messageId,
            meta = meta,
            mmsMeta = mmsMeta,
            onRetryClick = onRetryClick,
            bubbleContainerColor = bgColor,
            resolvedSimColors = resolvedSimColors,
            availableSims = availableSims.sims,
            onRetryWithSimClick = onRetryWithSimClick,
            onEditClick = onEditFailedClick,
            onDeleteClick = onDeleteFailedClick,
        )
    } else {
        OutboundSentFooter(
            item = item,
            meta = meta,
            isStarred = isStarred,
            metaColor = metaColor,
            bubbleContainerColor = bgColor,
            resolvedSimColors = resolvedSimColors,
        )
    }
}

@Composable
private fun MmsPartsBlock(
    mmsMeta: MmsMessageMeta,
    isOutbound: Boolean,
    callbacks: ConversationRowCallbacks,
) {
    val parts = mmsMeta.parts
    val onOpenMmsImage = callbacks.onOpenMmsImage
    val onOpenMmsAttachment = callbacks.onOpenMmsAttachment
    val onSaveMmsAttachment = callbacks.onSaveMmsAttachment
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (part in parts) {
            when {
                part.isImage ->
                    Box(
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .height(172.dp)
                                .clip(MaterialTheme.shapes.medium)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = stringResource(R.string.inbox_media_view_photo_action),
                                    onClick = { onOpenMmsImage(part) },
                                ).testTag("mms_image_part_${part.partId}"),
                    ) {
                        SampledLocalImageThumbnail(
                            uriString = part.partUri.toString(),
                            contentDescription = part.filename ?: stringResource(R.string.inbox_photo_viewer_default_cd),
                            maxDimensionPx = 640,
                            placeholderIconSize = 28.dp,
                            modifier = Modifier.fillMaxSize(),
                        )
                        Surface(
                            color = colors.inverseSurface.copy(alpha = 0.78f),
                            shape = CircleShape,
                            modifier =
                                Modifier
                                    .align(Alignment.BottomEnd)
                                    .padding(8.dp)
                                    .size(28.dp),
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    imageVector = Icons.Outlined.OpenInFull,
                                    contentDescription = null,
                                    tint = colors.inverseOnSurface,
                                    modifier = Modifier.size(16.dp),
                                )
                            }
                        }
                    }
                part.isVideo ->
                    MmsVideoPosterTile(
                        part = part,
                        isOutbound = isOutbound,
                        onClick = { onOpenMmsAttachment(part) },
                        onSaveClick = { onSaveMmsAttachment(part) },
                    )
                part.isAudio ->
                    MmsAudioPlayerPill(
                        part = part,
                        isOutbound = isOutbound,
                        onSaveClick = { onSaveMmsAttachment(part) },
                    )
                part.isVCard -> {
                    val contactDisplayName = rememberCachedVCardName(part.partUri)
                    val subtitle =
                        part.filename
                            ?.takeIf { contactDisplayName != null && it != contactDisplayName }
                            ?.let { stringResource(R.string.inbox_media_contact_card_named_subtitle, it) }
                            ?: stringResource(R.string.inbox_media_contact_card_default_subtitle)
                    MmsAttachmentRowCard(
                        partId = part.partId,
                        isOutbound = isOutbound,
                        icon = Icons.Outlined.ContactPage,
                        badgeShape = CircleShape,
                        title = contactDisplayName ?: part.filename ?: stringResource(R.string.inbox_media_contact_card_cd),
                        subtitle = subtitle,
                        saveContentDescription =
                            resolveOptionalNamedMediaCd(
                                filename = part.filename,
                                namedResId = R.string.inbox_media_save_contact_card_named_cd,
                                fallbackResId = R.string.inbox_media_save_contact_card_cd,
                            ),
                        onClick = { onOpenMmsAttachment(part) },
                        onSaveClick = { onSaveMmsAttachment(part) },
                    )
                }
                else -> {
                    val (icon, typeLabel) = attachmentFileIconAndLabel(part)
                    MmsAttachmentRowCard(
                        partId = part.partId,
                        isOutbound = isOutbound,
                        icon = icon,
                        badgeShape = MaterialTheme.shapes.small,
                        title = part.filename ?: typeLabel,
                        subtitle = typeLabel,
                        saveContentDescription =
                            stringResource(
                                R.string.inbox_media_save_generic_format,
                                friendlyMediaTypeLabel(MmsPduStagingStore.normalizeBaseMimeType(part.contentType)),
                            ),
                        onClick = { onOpenMmsAttachment(part) },
                        onSaveClick = { onSaveMmsAttachment(part) },
                    )
                }
            }
        }
    }
}

@Composable
private fun MmsVideoPosterTile(
    part: ThreadMmsPart,
    isOutbound: Boolean,
    onClick: () -> Unit = {},
    onSaveClick: () -> Unit = {},
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val density = LocalDensity.current
    val outboundAttachment = LocalPrivateSmsExtendedColors.current.outboundAttachment
    val partUriKey = part.partUri.toString()
    val maxDimensionPx =
        remember(density) {
            with(density) { 160.dp.roundToPx() }.coerceIn(1, VIDEO_POSTER_MAX_DIMENSION_PX)
        }
    val cachedVideoMeta =
        remember(partUriKey) {
            ConversationMediaPreviewCache.getVideoPoster(partUriKey)
        }
    val videoMeta by produceState(
        initialValue = cachedVideoMeta ?: VideoPosterMeta(),
        key1 = partUriKey,
    ) {
        if (cachedVideoMeta != null) {
            value = cachedVideoMeta
            return@produceState
        }
        value =
            withContext(Dispatchers.IO) {
                extractVideoPosterMeta(context, part.partUri, maxDimensionPx)
            }
    }

    Box(
        modifier =
            Modifier
                .fillMaxWidth()
                .height(160.dp)
                .clip(MaterialTheme.shapes.medium)
                .background(if (isOutbound) outboundAttachment.container else colors.surfaceContainerLow)
                .border(
                    width = 1.dp,
                    color =
                        if (isOutbound) {
                            LocalPrivateSmsExtendedColors.current.outboundAttachmentBorder
                        } else {
                            LocalPrivateSmsExtendedColors.current.controlBorder
                        },
                    shape = MaterialTheme.shapes.medium,
                ),
    ) {
        Box(
            modifier =
                Modifier
                    .fillMaxSize()
                    .clickable(
                        role = Role.Button,
                        onClickLabel = stringResource(R.string.inbox_media_play_video_action),
                        onClick = onClick,
                    ).testTag("mms_video_part_${part.partId}"),
        ) {
            val poster = videoMeta.thumbnail
            val videoAttachmentCd = part.filename ?: stringResource(R.string.inbox_gallery_video_attachment_cd)
            if (poster != null) {
                Image(
                    bitmap = poster,
                    contentDescription = videoAttachmentCd,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Videocam,
                    contentDescription = videoAttachmentCd,
                    tint = if (isOutbound) outboundAttachment.content else colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .align(Alignment.Center)
                            .size(36.dp),
                )
            }

            // Centered Play badge overlay
            Surface(
                color = colors.inverseSurface.copy(alpha = 0.78f),
                shape = CircleShape,
                modifier =
                    Modifier
                        .align(Alignment.Center)
                        .size(48.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = colors.inverseOnSurface,
                        modifier = Modifier.size(28.dp),
                    )
                }
            }

            // Bottom-end duration badge pill
            Surface(
                color = colors.inverseSurface.copy(alpha = 0.80f),
                shape = CircleShape,
                modifier =
                    Modifier
                        .align(Alignment.BottomEnd)
                        .padding(8.dp),
            ) {
                Text(
                    text = videoMeta.durationLabel ?: stringResource(R.string.inbox_media_video_label),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.inverseOnSurface,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }

        // Top-end Save action button (48dp touch target, sibling of clickable video body)
        IconButton(
            onClick = onSaveClick,
            modifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .size(48.dp)
                    .testTag("mms_save_part_${part.partId}"),
        ) {
            Surface(
                color = colors.inverseSurface.copy(alpha = 0.78f),
                shape = CircleShape,
                modifier = Modifier.size(34.dp),
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Outlined.Download,
                        contentDescription =
                            part.filename
                                ?.takeIf { it.isNotBlank() }
                                ?.let { stringResource(R.string.inbox_media_save_video_named_cd, it) }
                                ?: stringResource(R.string.inbox_media_save_video_cd),
                        tint = colors.inverseOnSurface,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

internal interface MmsAudioMediaPlayer {
    fun setDataSource(
        context: Context,
        uri: Uri,
    )

    fun setOnCompletionListener(listener: () -> Unit)

    fun setOnErrorListener(listener: () -> Unit)

    fun prepare()

    fun start()

    fun pause()

    fun stop()

    fun release()
}

private class AndroidMmsAudioMediaPlayer(
    private val delegate: MediaPlayer = MediaPlayer(),
) : MmsAudioMediaPlayer {
    override fun setDataSource(
        context: Context,
        uri: Uri,
    ) {
        delegate.setDataSource(context, uri)
    }

    override fun setOnCompletionListener(listener: () -> Unit) {
        delegate.setOnCompletionListener { listener() }
    }

    override fun setOnErrorListener(listener: () -> Unit) {
        delegate.setOnErrorListener { _, _, _ ->
            listener()
            true
        }
    }

    override fun prepare() {
        delegate.prepare()
    }

    override fun start() {
        delegate.start()
    }

    override fun pause() {
        delegate.pause()
    }

    override fun stop() {
        delegate.stop()
    }

    override fun release() {
        delegate.release()
    }
}

private val DEFAULT_MMS_AUDIO_PLAYER_FACTORY: () -> MmsAudioMediaPlayer = {
    AndroidMmsAudioMediaPlayer()
}

private class MmsAudioPlayerController(
    private val context: Context,
    private val partUri: Uri,
    private val uiScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val playerFactory: () -> MmsAudioMediaPlayer,
) {
    var isPlaying by mutableStateOf(false)
        private set

    private var activePlayer: MmsAudioMediaPlayer? = null
    private var prepareJob: Job? = null
    private val isDisposed = AtomicBoolean(false)

    fun togglePlayback() {
        if (isDisposed.get()) return
        if (isPlaying) {
            runCatching { activePlayer?.pause() }
            isPlaying = false
            return
        }
        val existingPlayer = activePlayer
        if (existingPlayer != null) {
            isPlaying =
                runCatching {
                    existingPlayer.start()
                    true
                }.getOrDefault(false)
            return
        }
        if (prepareJob?.isActive == true) {
            return
        }
        startAsyncPreparation()
    }

    fun dispose() {
        isDisposed.set(true)
        prepareJob?.cancel()
        prepareJob = null
        val playerToRelease = activePlayer
        activePlayer = null
        isPlaying = false
        if (playerToRelease != null) {
            releaseOffMain(playerToRelease, stopBeforeRelease = true)
        }
    }

    private fun startAsyncPreparation() {
        val createdPlayerRef = AtomicReference<MmsAudioMediaPlayer?>(null)
        prepareJob =
            uiScope.launch {
                var handedOff = false
                try {
                    val preparedPlayer = prepareOnIo(createdPlayerRef)
                    if (preparedPlayer == null || isDisposed.get() || !currentCoroutineContext().isActive) {
                        isPlaying = false
                        return@launch
                    }
                    attachListeners(preparedPlayer)
                    val started =
                        runCatching {
                            preparedPlayer.start()
                            true
                        }.getOrDefault(false)
                    if (started) {
                        activePlayer = preparedPlayer
                        createdPlayerRef.set(null)
                        handedOff = true
                        isPlaying = true
                    } else {
                        isPlaying = false
                    }
                } finally {
                    if (prepareJob === coroutineContext[Job]) {
                        prepareJob = null
                    }
                    if (!handedOff) {
                        createdPlayerRef.getAndSet(null)?.let { unadopted ->
                            releaseOffMain(unadopted, stopBeforeRelease = false)
                        }
                    }
                }
            }
    }

    private suspend fun prepareOnIo(createdPlayerRef: AtomicReference<MmsAudioMediaPlayer?>): MmsAudioMediaPlayer? =
        withContext(ioDispatcher) {
            val candidate =
                runCatching { playerFactory() }
                    .onFailure { failure ->
                        if (failure is CancellationException) {
                            throw failure
                        }
                    }.getOrNull() ?: return@withContext null
            createdPlayerRef.set(candidate)
            val prepareResult =
                runCatching {
                    candidate.setDataSource(context, partUri)
                    candidate.prepare()
                }
            if (prepareResult.isFailure || !currentCoroutineContext().isActive || isDisposed.get()) {
                if (createdPlayerRef.compareAndSet(candidate, null)) {
                    runCatching { candidate.release() }
                }
                val failure = prepareResult.exceptionOrNull()
                if (failure is CancellationException) {
                    throw failure
                }
                null
            } else {
                candidate
            }
        }

    private fun attachListeners(player: MmsAudioMediaPlayer) {
        player.setOnCompletionListener {
            uiScope.launch {
                if (!isDisposed.get() && activePlayer === player) {
                    isPlaying = false
                }
            }
        }
        player.setOnErrorListener {
            uiScope.launch {
                val wasActive = activePlayer === player
                if (wasActive) {
                    activePlayer = null
                }
                if (!isDisposed.get()) {
                    isPlaying = false
                }
                if (wasActive) {
                    releaseOffMain(player, stopBeforeRelease = false)
                }
            }
        }
    }

    private fun releaseOffMain(
        player: MmsAudioMediaPlayer,
        stopBeforeRelease: Boolean,
    ) {
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            if (stopBeforeRelease) {
                runCatching { player.stop() }
            }
            runCatching { player.release() }
        }
    }
}

@Composable
internal fun MmsAudioPlayerPill(
    part: ThreadMmsPart,
    isOutbound: Boolean,
    onSaveClick: () -> Unit = {},
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    playerFactory: () -> MmsAudioMediaPlayer = DEFAULT_MMS_AUDIO_PLAYER_FACTORY,
) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val durationLabel = rememberCachedAudioDuration(part.partUri)
    val coroutineScope = rememberCoroutineScope()
    val playerController =
        remember(part.partUri, ioDispatcher) {
            MmsAudioPlayerController(
                context = context,
                partUri = part.partUri,
                uiScope = coroutineScope,
                ioDispatcher = ioDispatcher,
                playerFactory = playerFactory,
            )
        }
    val isPlaying = playerController.isPlaying

    DisposableEffect(playerController) {
        onDispose {
            playerController.dispose()
        }
    }

    val extended = LocalPrivateSmsExtendedColors.current
    val outboundAttachment = extended.outboundAttachment
    val pillBg = if (isOutbound) outboundAttachment.container else colors.surfaceContainerLow
    val pillFg = if (isOutbound) outboundAttachment.content else colors.onSurface
    val subFg = if (isOutbound) outboundAttachment.content else colors.onSurfaceVariant
    val textMaxLines = adaptiveMaxLines()
    val textOverflow = adaptiveTextOverflow()
    val pillShape = if (textMaxLines > 1) MaterialTheme.shapes.medium else CircleShape

    Surface(
        color = pillBg,
        shape = pillShape,
        border = BorderStroke(1.dp, if (isOutbound) extended.outboundAttachmentBorder else extended.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("mms_audio_part_${part.partId}"),
    ) {
        Row(
            modifier = Modifier.padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = playerController::togglePlayback,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("mms_audio_toggle_${part.partId}"),
            ) {
                Surface(
                    color = if (isOutbound) outboundAttachment.content else colors.primaryContainer,
                    shape = CircleShape,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = if (isPlaying) Icons.Filled.Pause else Icons.Filled.PlayArrow,
                            contentDescription =
                                if (isPlaying) {
                                    stringResource(R.string.inbox_media_pause_audio_cd)
                                } else {
                                    stringResource(R.string.inbox_media_play_audio_cd)
                                },
                            tint = if (isOutbound) outboundAttachment.container else colors.onPrimaryContainer,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = part.filename ?: stringResource(R.string.inbox_media_voice_note_fallback),
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Medium),
                    color = pillFg,
                    maxLines = textMaxLines,
                    overflow = textOverflow,
                )
                Text(
                    text = durationLabel ?: stringResource(R.string.inbox_media_audio_clip_fallback),
                    style = MaterialTheme.typography.labelSmall,
                    color = subFg,
                    maxLines = textMaxLines,
                    overflow = textOverflow,
                )
            }

            IconButton(
                onClick = onSaveClick,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("mms_save_part_${part.partId}"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription =
                        resolveOptionalNamedMediaCd(
                            filename = part.filename,
                            namedResId = R.string.inbox_media_save_audio_named_cd,
                            fallbackResId = R.string.inbox_media_save_audio_cd,
                        ),
                    tint = subFg,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun resolveOptionalNamedMediaCd(
    filename: String?,
    namedResId: Int,
    fallbackResId: Int,
): String {
    val cleanName = filename?.takeIf { it.isNotBlank() }
    return if (cleanName != null) {
        stringResource(namedResId, cleanName)
    } else {
        stringResource(fallbackResId)
    }
}

@Composable
private fun MmsAttachmentRowCard(
    partId: Long,
    isOutbound: Boolean,
    icon: ImageVector,
    badgeShape: Shape,
    title: String,
    subtitle: String,
    saveContentDescription: String,
    onClick: () -> Unit = {},
    onSaveClick: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    val outboundAttachment = extended.outboundAttachment
    val cardBg = if (isOutbound) outboundAttachment.container else colors.surfaceContainerLow
    val cardFg = if (isOutbound) outboundAttachment.content else colors.onSurface
    val subFg = if (isOutbound) outboundAttachment.content else colors.onSurfaceVariant

    Surface(
        color = cardBg,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, if (isOutbound) extended.outboundAttachmentBorder else extended.controlBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .clickable(
                            role = Role.Button,
                            onClick = onClick,
                        ).testTag("mms_attachment_chip_$partId"),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    color = if (isOutbound) outboundAttachment.content.copy(alpha = 0.16f) else colors.secondaryContainer,
                    shape = badgeShape,
                    modifier = Modifier.size(36.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = icon,
                            contentDescription = null,
                            tint = if (isOutbound) outboundAttachment.content else colors.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                val textMaxLines = adaptiveMaxLines()
                val textOverflow = adaptiveTextOverflow()
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                        color = cardFg,
                        maxLines = textMaxLines,
                        overflow = textOverflow,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.labelSmall,
                        color = subFg,
                        maxLines = textMaxLines,
                        overflow = textOverflow,
                    )
                }
            }
            IconButton(
                onClick = onSaveClick,
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("mms_save_part_$partId"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Download,
                    contentDescription = saveContentDescription,
                    tint = subFg,
                    modifier = Modifier.size(20.dp),
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = subFg,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

internal fun extractVideoPosterMeta(
    context: Context,
    uri: Uri,
    maxDimensionPx: Int = VIDEO_POSTER_MAX_DIMENSION_PX,
    sdkInt: Int = Build.VERSION.SDK_INT,
    retrieverFactory: () -> MediaMetadataRetriever = ::MediaMetadataRetriever,
): VideoPosterMeta {
    ConversationMediaPreviewCache.registerMemoryTrimCallbackIfNeeded(context)
    val uriKey = uri.toString()
    ConversationMediaPreviewCache.getVideoPoster(uriKey)?.let { return it }

    val retriever = retrieverFactory()
    val extracted =
        try {
            retriever.setDataSource(context, uri)
            val durationMs =
                retriever
                    .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                    ?.toLongOrNull()
            val frame = decodeBoundedVideoFrame(retriever, maxDimensionPx, sdkInt)?.asImageBitmap()
            VideoPosterMeta(
                thumbnail = frame,
                durationLabel = durationMs?.let(::formatMediaDuration),
            )
        } catch (_: Throwable) {
            VideoPosterMeta()
        } finally {
            runCatching { retriever.release() }
        }
    ConversationMediaPreviewCache.putVideoPoster(uriKey, extracted)
    return extracted
}

internal fun extractMediaDurationLabel(
    context: Context,
    uri: Uri,
    retrieverFactory: () -> MediaMetadataRetriever = ::MediaMetadataRetriever,
): String? {
    ConversationMediaPreviewCache.registerMemoryTrimCallbackIfNeeded(context)
    val uriKey = uri.toString()
    ConversationMediaPreviewCache.getAudioDuration(uriKey)?.let { return it.value }

    val retriever = retrieverFactory()
    val extracted =
        try {
            retriever.setDataSource(context, uri)
            retriever
                .extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()
                ?.let(::formatMediaDuration)
        } catch (_: Throwable) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    ConversationMediaPreviewCache.putAudioDuration(uriKey, extracted)
    return extracted
}

internal fun extractVCardFormattedName(
    context: Context,
    uri: Uri,
): String? {
    ConversationMediaPreviewCache.registerMemoryTrimCallbackIfNeeded(context)
    val uriKey = uri.toString()
    ConversationMediaPreviewCache.getVCardName(uriKey)?.let { return it.value }

    val extracted =
        runCatching {
            context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { reader ->
                repeat(40) {
                    val line = reader.readLine() ?: return@use null
                    if (line.startsWith("FN", ignoreCase = true) && line.contains(':')) {
                        val value = line.substringAfter(':').trim()
                        if (value.isNotEmpty()) return@use value
                    }
                }
                null
            }
        }.getOrNull()
    ConversationMediaPreviewCache.putVCardName(uriKey, extracted)
    return extracted
}

private fun formatMediaDuration(durationMs: Long): String {
    if (durationMs <= 0L) return "0:00"
    val totalSeconds = (durationMs / 1000L).coerceAtLeast(1L)
    val minutes = totalSeconds / 60L
    val seconds = totalSeconds % 60L
    return String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
}

@Composable
private fun attachmentFileIconAndLabel(part: ThreadMmsPart): Pair<ImageVector, String> =
    when {
        part.isAudio -> Icons.Outlined.AudioFile to stringResource(R.string.inbox_media_audio_attachment_label)
        part.isVideo -> Icons.Outlined.Videocam to stringResource(R.string.inbox_gallery_video_attachment_cd)
        part.isVCard -> Icons.Outlined.ContactPage to stringResource(R.string.inbox_media_contact_card_cd)
        part.contentType.equals("application/pdf", ignoreCase = true) ->
            Icons.Outlined.Description to stringResource(R.string.inbox_media_pdf_document_label)
        else -> Icons.Outlined.Description to part.contentType
    }

internal fun formatAttachmentSizeText(sizeBytes: Long): String? =
    when {
        sizeBytes >= 1024L -> "${sizeBytes / 1024L} KB"
        sizeBytes > 0L -> "$sizeBytes B"
        else -> null
    }

@Composable
private fun ConversationMessageSelectionSlot(
    entry: ConversationMessageEntry,
    selectedIdsState: State<Set<String>>,
    starredIdsState: State<Set<String>>,
    highlightedMessageIdState: State<String?>,
    sheetHighlightedMessageIdState: State<String?>,
    expandedMetadataMessageIdState: State<String?>,
    resolvedSimColors: SimChipColors?,
    availableSims: AvailableSimsHolder = AvailableSimsHolder(),
    searchQuery: String,
    chatFontScale: Float,
    chatBubblePalette: ResolvedChatBubblePalette?,
    suppressEntityActionChips: Boolean = false,
    swipeToReplyEnabled: Boolean = true,
    callbacks: ConversationRowCallbacks,
) {
    val messageId = entry.item.sms.messageId
    val isSelectionMode by remember(selectedIdsState) {
        derivedStateOf { selectedIdsState.value.isNotEmpty() }
    }
    val isSelected by remember(messageId, selectedIdsState) {
        derivedStateOf { messageId in selectedIdsState.value }
    }
    val isMetadataExpanded by remember(messageId, expandedMetadataMessageIdState) {
        derivedStateOf { messageId == expandedMetadataMessageIdState.value }
    }
    val isStarred by remember(messageId, starredIdsState) {
        derivedStateOf { messageId in starredIdsState.value }
    }
    val isNonSelectionHighlighted by remember(
        messageId,
        highlightedMessageIdState,
        sheetHighlightedMessageIdState,
    ) {
        derivedStateOf {
            messageId == highlightedMessageIdState.value ||
                messageId == sheetHighlightedMessageIdState.value
        }
    }
    ConversationMessageListItem(
        entry = entry,
        isHighlighted = isSelected || isNonSelectionHighlighted,
        isSelectionMode = isSelectionMode,
        isSelected = isSelected,
        isMetadataExpanded = isMetadataExpanded,
        isStarred = isStarred,
        resolvedSimColors = resolvedSimColors,
        availableSims = availableSims,
        searchQuery = searchQuery,
        chatFontScale = chatFontScale,
        chatBubblePalette = chatBubblePalette,
        suppressEntityActionChips = suppressEntityActionChips,
        swipeToReplyEnabled = swipeToReplyEnabled,
        callbacks = callbacks,
    )
}

@Composable
private fun ConversationMessageListItem(
    entry: ConversationMessageEntry,
    isHighlighted: Boolean,
    isSelectionMode: Boolean = false,
    isSelected: Boolean = false,
    isMetadataExpanded: Boolean = false,
    isStarred: Boolean,
    resolvedSimColors: SimChipColors? = null,
    availableSims: AvailableSimsHolder = AvailableSimsHolder(),
    searchQuery: String,
    chatFontScale: Float = 1.0f,
    chatBubblePalette: ResolvedChatBubblePalette? = null,
    suppressEntityActionChips: Boolean = false,
    swipeToReplyEnabled: Boolean = true,
    callbacks: ConversationRowCallbacks,
) {
    onConversationMessageRowComposedForTest?.invoke(entry.item.sms.messageId)
    Column(modifier = Modifier.fillMaxWidth()) {
        if (entry.topGapDp > 0) {
            Spacer(modifier = Modifier.height(entry.topGapDp.dp))
        }

        val outboundMeta = entry.outboundMeta
        if (outboundMeta != null) {
            OutboundSmsBubble(
                entry = entry,
                meta = outboundMeta,
                resolvedSimColors = resolvedSimColors,
                availableSims = availableSims,
                searchQuery = searchQuery,
                chatFontScale = chatFontScale,
                chatBubblePalette = chatBubblePalette,
                isHighlighted = isHighlighted,
                isSelectionMode = isSelectionMode,
                isSelected = isSelected,
                isMetadataExpanded = isMetadataExpanded,
                isStarred = isStarred,
                suppressEntityActionChips = suppressEntityActionChips,
                swipeToReplyEnabled = swipeToReplyEnabled,
                callbacks = callbacks,
            )
        } else {
            IncomingSmsBubble(
                entry = entry,
                resolvedSimColors = resolvedSimColors,
                searchQuery = searchQuery,
                chatFontScale = chatFontScale,
                chatBubblePalette = chatBubblePalette,
                isHighlighted = isHighlighted,
                isSelectionMode = isSelectionMode,
                isSelected = isSelected,
                isMetadataExpanded = isMetadataExpanded,
                isStarred = isStarred,
                suppressEntityActionChips = suppressEntityActionChips,
                swipeToReplyEnabled = swipeToReplyEnabled,
                callbacks = callbacks,
            )
        }
    }
}

@Composable
private fun ConversationReplyAttachButton(
    onAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)?,
    onAttachContactClick: (() -> Unit)? = null,
    onInsertContactTextClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)?,
    isSubjectFieldVisible: Boolean = false,
    hasSubjectText: Boolean = false,
    onToggleSubjectField: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    var attachMenuExpanded by remember { mutableStateOf(false) }
    val hasSplitPickers =
        onAttachVisualMediaClick != null ||
            onAttachContactClick != null ||
            onInsertContactTextClick != null ||
            onAttachDocumentClick != null ||
            onToggleSubjectField != null
    Box {
        Surface(
            color = colors.surfaceContainerLow,
            shape = CircleShape,
            modifier = Modifier.size(48.dp),
        ) {
            IconButton(
                onClick = {
                    if (hasSplitPickers) {
                        attachMenuExpanded = true
                    } else {
                        onAttachClick()
                    }
                },
                modifier =
                    Modifier
                        .size(48.dp)
                        .testTag("conversation_attach_button"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.AttachFile,
                    contentDescription = stringResource(R.string.inbox_media_attach_file_cd),
                    tint = colors.onSurfaceVariant,
                )
            }
        }

        if (hasSplitPickers) {
            ConversationAttachPickerMenu(
                expanded = attachMenuExpanded,
                onDismissRequest = { attachMenuExpanded = false },
                onFallbackAttachClick = onAttachClick,
                onAttachVisualMediaClick = onAttachVisualMediaClick,
                onAttachContactClick = onAttachContactClick,
                onAttachDocumentClick = onAttachDocumentClick,
                onInsertContactTextClick = onInsertContactTextClick,
                isSubjectFieldVisible = isSubjectFieldVisible,
                hasSubjectText = hasSubjectText,
                onToggleSubjectField = onToggleSubjectField,
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun MessageActionBar(
    isStarred: Boolean,
    isPinned: Boolean = false,
    onCloseClick: () -> Unit,
    onReplyClick: (() -> Unit)? = null,
    onCopyClick: () -> Unit,
    onForwardClick: () -> Unit,
    onStarClick: () -> Unit,
    onPinClick: (() -> Unit)? = null,
    onDeleteClick: () -> Unit,
    onMoveToClick: () -> Unit,
    onSelectTextClick: (() -> Unit)? = null,
    onInfoClick: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    var overflowExpanded by remember { mutableStateOf(false) }

    Surface(
        color = colors.surfaceContainerLow,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("message_action_bar"),
    ) {
        Column(modifier = Modifier.statusBarsPadding()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconButton(
                    onClick = onCloseClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("message_action_close"),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.inbox_action_close_cd),
                        tint = colors.onSurface,
                    )
                }

                Spacer(modifier = Modifier.weight(1f))

                if (onReplyClick != null) {
                    IconButton(
                        onClick = onReplyClick,
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("message_action_reply"),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.Reply,
                            contentDescription = stringResource(R.string.inbox_action_bar_reply),
                            tint = colors.onSurface,
                        )
                    }
                }
                IconButton(
                    onClick = onCopyClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("message_action_copy"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = stringResource(R.string.inbox_action_bar_copy),
                        tint = colors.onSurface,
                    )
                }
                IconButton(
                    onClick = onForwardClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("message_action_forward"),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.Forward,
                        contentDescription = stringResource(R.string.inbox_action_bar_forward),
                        tint = colors.onSurface,
                    )
                }
                IconButton(
                    onClick = onDeleteClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("message_action_delete"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription = stringResource(R.string.inbox_action_bar_delete),
                        tint = colors.error,
                    )
                }
                Box {
                    IconButton(
                        onClick = { overflowExpanded = true },
                        modifier =
                            Modifier
                                .size(48.dp)
                                .testTag("message_action_overflow"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = stringResource(R.string.inbox_more_options_cd),
                            tint = colors.onSurface,
                        )
                    }
                    MessageActionOverflowMenu(
                        expanded = overflowExpanded,
                        onDismissRequest = { overflowExpanded = false },
                        isStarred = isStarred,
                        isPinned = isPinned,
                        onSelectTextClick = onSelectTextClick,
                        onStarClick = onStarClick,
                        onPinClick = onPinClick,
                        onMoveToClick = onMoveToClick,
                        onInfoClick = onInfoClick,
                    )
                }
            }

            HorizontalDivider(
                thickness = 1.dp,
                color = extended.cardBorder,
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun MessageActionOverflowMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    isStarred: Boolean,
    isPinned: Boolean,
    onSelectTextClick: (() -> Unit)?,
    onStarClick: () -> Unit,
    onPinClick: (() -> Unit)?,
    onMoveToClick: () -> Unit,
    onInfoClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalPrivateSmsExtendedColors.current
    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
    ) {
        if (onSelectTextClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_action_bar_select_text)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.SelectAll,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onSelectTextClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("message_action_select_text"),
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.inbox_action_bar_star)) },
            leadingIcon = {
                Icon(
                    imageVector = if (isStarred) Icons.Filled.Star else Icons.Outlined.StarOutline,
                    contentDescription = null,
                    tint = if (isStarred) extended.starAccent else colors.onSurfaceVariant,
                )
            },
            onClick = {
                onDismissRequest()
                onStarClick()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("message_action_star"),
        )
        if (onPinClick != null) {
            DropdownMenuItem(
                text = {
                    Text(
                        stringResource(
                            if (isPinned) {
                                R.string.inbox_action_bar_unpin
                            } else {
                                R.string.inbox_action_bar_pin
                            },
                        ),
                    )
                },
                leadingIcon = {
                    Icon(
                        imageVector = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin,
                        contentDescription = null,
                        tint = if (isPinned) colors.primary else colors.onSurfaceVariant,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onPinClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("message_action_pin"),
            )
        }
        DropdownMenuItem(
            text = { Text(stringResource(R.string.inbox_action_bar_move_to)) },
            leadingIcon = {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.DriveFileMove,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                )
            },
            onClick = {
                onDismissRequest()
                onMoveToClick()
            },
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("message_action_move_to"),
        )
        if (onInfoClick != null) {
            DropdownMenuItem(
                text = { Text(stringResource(R.string.inbox_action_bar_info)) },
                leadingIcon = {
                    Icon(
                        imageVector = Icons.Outlined.Info,
                        contentDescription = null,
                        tint = colors.onSurfaceVariant,
                    )
                },
                onClick = {
                    onDismissRequest()
                    onInfoClick()
                },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("message_action_info"),
            )
        }
    }
}

private data class ReplyBarStatusDisplay(
    val text: String,
    val color: Color,
    val fontWeight: FontWeight,
)

@Suppress("CyclomaticComplexMethod")
@Composable
private fun rememberReplyBarStatus(
    draft: String,
    isDraftSaved: Boolean,
    pendingAttachments: List<DraftMmsAttachment>,
    mmsBudget: MmsDraftBudgetState?,
    isGroupMmsThread: Boolean = false,
    groupTotalPeopleCount: Int = 0,
    activeSignature: String? = null,
    simpleCharactersEnabled: Boolean = false,
    hasSubject: Boolean = false,
    isLongSmsAutoMms: Boolean = false,
    quotedReplyTarget: QuotedReplyTarget? = null,
): ReplyBarStatusDisplay {
    val isMmsMode = isGroupMmsThread || pendingAttachments.isNotEmpty() || hasSubject || isLongSmsAutoMms
    val effectiveDraft =
        remember(draft, quotedReplyTarget, activeSignature, simpleCharactersEnabled, isMmsMode) {
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = draft,
                quotedReplyTarget = quotedReplyTarget,
                activeSignature = activeSignature,
                simpleCharactersEnabled = simpleCharactersEnabled,
                isMms = isMmsMode,
            )
        }
    val segmentMetrics = remember(effectiveDraft) { SmsSegmentCounter.calculate(effectiveDraft) }
    val segmentWarningLevel = remember(segmentMetrics) { resolveSmsSegmentWarningLevel(segmentMetrics) }
    val isNearSegmentBoundary =
        segmentMetrics.charCount > 0 && segmentMetrics.remainingInCurrentSegment <= SMS_SEGMENT_LOW_REMAINING_THRESHOLD
    val effectiveMmsBudget =
        if (pendingAttachments.isNotEmpty()) {
            mmsBudget?.withTextBody(effectiveDraft) ?: remember(pendingAttachments, effectiveDraft) {
                MmsDraftBudgetState.fromFallbackSizes(
                    attachments = pendingAttachments,
                    textBody = effectiveDraft,
                )
            }
        } else {
            null
        }
    val isIdleEmptyDraft =
        draft.isBlank() &&
            quotedReplyTarget == null &&
            pendingAttachments.isEmpty() &&
            !isGroupMmsThread &&
            !hasSubject &&
            !isLongSmsAutoMms
    val baseStatusText =
        when {
            isGroupMmsThread && effectiveMmsBudget != null ->
                stringResource(
                    R.string.inbox_reply_group_mms_status_with_budget,
                    groupTotalPeopleCount,
                    effectiveMmsBudget.formatBudgetLabel(),
                )
            isGroupMmsThread ->
                stringResource(R.string.inbox_reply_group_mms_status, groupTotalPeopleCount)
            effectiveMmsBudget != null ->
                effectiveMmsBudget.formatBudgetLabel()
            hasSubject || isLongSmsAutoMms ->
                stringResource(R.string.inbox_reply_mms_status)
            isIdleEmptyDraft -> ""
            else ->
                segmentMetrics.formatUserSummary(includeRemaining = true)
        }
    val (statusColor, statusFontWeight) =
        resolveReplyBarStatusStyle(
            isOverMmsBudget = effectiveMmsBudget?.isOverBudget == true,
            isMmsStatus = isMmsMode,
            segmentWarningLevel = segmentWarningLevel,
            isNearSegmentBoundary = isNearSegmentBoundary,
        )
    val statusText =
        if (isDraftSaved && (draft.isNotBlank() || hasSubject)) {
            stringResource(R.string.inbox_reply_draft_saved_status_format, baseStatusText)
        } else {
            baseStatusText
        }
    return ReplyBarStatusDisplay(
        text = statusText,
        color = statusColor,
        fontWeight = statusFontWeight,
    )
}

private const val SMS_SEGMENT_LOW_REMAINING_THRESHOLD = 20

@Composable
private fun resolveReplyBarStatusStyle(
    isOverMmsBudget: Boolean,
    isMmsStatus: Boolean,
    segmentWarningLevel: SmsSegmentWarningLevel,
    isNearSegmentBoundary: Boolean = false,
): Pair<Color, FontWeight> {
    val colors = MaterialTheme.colorScheme
    val color =
        when {
            isOverMmsBudget -> colors.error
            isMmsStatus -> colors.onSurfaceVariant
            segmentWarningLevel == SmsSegmentWarningLevel.UCS2 -> colors.error
            segmentWarningLevel == SmsSegmentWarningLevel.MULTIPART || isNearSegmentBoundary -> colors.tertiary
            else -> colors.onSurfaceVariant
        }
    val weight =
        when {
            isOverMmsBudget || (!isMmsStatus && segmentWarningLevel != SmsSegmentWarningLevel.NONE) -> FontWeight.SemiBold
            !isMmsStatus && isNearSegmentBoundary -> FontWeight.Medium
            else -> FontWeight.Normal
        }
    return color to weight
}

@Composable
private fun rememberIsolatedReplyDraft(
    threadKey: String,
    replyDraftStateFlow: StateFlow<ConversationReplyDraftState>?,
    fallbackDraft: String,
    fallbackIsDraftSaved: Boolean,
    isSendingReply: Boolean,
): Triple<String, Boolean, (String) -> Unit> {
    val collectedDraftState = replyDraftStateFlow?.collectAsStateWithLifecycle()?.value
    var localDraft by remember(threadKey, fallbackDraft) { mutableStateOf(fallbackDraft) }
    var wasSending by remember(threadKey) { mutableStateOf(false) }
    val shouldClearLocalFallback = wasSending && !isSendingReply && replyDraftStateFlow == null
    LaunchedEffect(isSendingReply) {
        if (shouldClearLocalFallback && fallbackDraft.isEmpty()) {
            localDraft = ""
        }
        wasSending = isSendingReply
    }
    val draft = collectedDraftState?.draft ?: localDraft
    val isDraftSaved = collectedDraftState?.isDraftSaved ?: fallbackIsDraftSaved
    val updateLocal: (String) -> Unit = { next ->
        if (replyDraftStateFlow == null) {
            localDraft = next
        }
    }
    return Triple(draft, isDraftSaved, updateLocal)
}

@Composable
private fun ConversationReplySendButton(
    canSend: Boolean,
    isMms: Boolean,
    isGroupMmsThread: Boolean,
    onSendClick: () -> Unit,
    canSchedule: Boolean = false,
    onScheduleClick: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val sendColors = LocalPrivateSmsExtendedColors.current.prominentContainer
    val contentTint = if (canSend) sendColors.content else colors.onSurfaceVariant
    val sendMmsCd = stringResource(R.string.inbox_send_mms_cd)
    val sendSmsCd = stringResource(R.string.inbox_send_sms_cd)
    val scheduleSmsCd = stringResource(R.string.inbox_schedule_sms_cd)
    Surface(
        color = if (canSend) sendColors.container else colors.surfaceContainerHigh,
        shape = CircleShape,
        border = if (canSend) PrivateSmsInteractiveSurfaceDefaults.prominentBorder() else null,
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("conversation_send_button")
                .semantics {
                    if (isGroupMmsThread) {
                        contentDescription = sendMmsCd
                    }
                    if (canSchedule) {
                        customActions =
                            listOf(
                                CustomAccessibilityAction(scheduleSmsCd) {
                                    onScheduleClick()
                                    true
                                },
                            )
                    }
                }.combinedClickable(
                    enabled = canSend,
                    role = Role.Button,
                    onClick = onSendClick,
                    onLongClick = if (canSchedule) onScheduleClick else null,
                    onLongClickLabel = if (canSchedule) scheduleSmsCd else null,
                ),
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier =
                if (isGroupMmsThread) {
                    Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                } else {
                    Modifier
                },
        ) {
            if (isGroupMmsThread) {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.Send,
                        contentDescription = null,
                        tint = contentTint,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = stringResource(R.string.inbox_send_mms_badge),
                        style =
                            MaterialTheme.typography.labelSmall.copy(
                                fontSize = 9.sp,
                                lineHeight = 10.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        color = contentTint,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier.testTag("conversation_send_mms_badge"),
                    )
                }
            } else {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.Send,
                    contentDescription = if (isMms) sendMmsCd else sendSmsCd,
                    tint = contentTint,
                    modifier = Modifier.size(22.dp),
                )
            }
        }
    }
}

@Composable
private fun ConversationSimpleCharactersChip(
    draft: String,
    activeSignature: String?,
    isMms: Boolean,
    simpleCharactersEnabled: Boolean,
    onToggleSimpleCharacters: ((Boolean) -> Unit)?,
    quotedReplyTarget: QuotedReplyTarget? = null,
) {
    if (isMms || onToggleSimpleCharacters == null) return
    if (!simpleCharactersEnabled) {
        val hasConvertibleChars =
            remember(draft, quotedReplyTarget, activeSignature) {
                val combined =
                    SmsInlineQuoteSupport.composeOutboundReplyBody(
                        draft = draft,
                        quotedReplyTarget = quotedReplyTarget,
                        activeSignature = activeSignature,
                        simpleCharactersEnabled = false,
                        isMms = false,
                    )
                SmsSimpleCharacterTransliterator.hasConvertibleCharacters(combined)
            }
        if (!hasConvertibleChars) return
    }
    PrivateSmsFilterChip(
        selected = simpleCharactersEnabled,
        onClick = { onToggleSimpleCharacters(!simpleCharactersEnabled) },
        label = { Text(stringResource(R.string.inbox_simple_characters_label)) },
        modifier = Modifier.testTag("conversation_simple_characters_chip"),
    )
}

@Composable
internal fun ConversationLongSmsAutoMmsRow(
    decision: LongSmsToMmsDecision? = null,
    onSendAsSmsClick: (() -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val sendAsSmsCd = stringResource(R.string.inbox_send_as_sms_override_cd)
    val noteText =
        if (decision != null) {
            resolveConversationLongSmsAutoMmsNote(decision)
        } else {
            stringResource(R.string.inbox_long_sms_auto_mms_note)
        }
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("conversation_long_sms_auto_mms_row"),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = noteText,
            style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("conversation_long_sms_auto_mms_note"),
        )
        if (onSendAsSmsClick != null) {
            OutlinedButton(
                onClick = onSendAsSmsClick,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                modifier =
                    Modifier
                        .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                        .semantics { contentDescription = sendAsSmsCd }
                        .testTag("conversation_force_sms_chip"),
            ) {
                Text(
                    text = stringResource(R.string.inbox_send_as_sms_override_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }
}

@Composable
private fun resolveConversationLongSmsAutoMmsNote(decision: LongSmsToMmsDecision): String {
    val segmentLimit = decision.effectiveSegmentThreshold
    val lengthLimit = decision.effectiveTextLengthThreshold
    return when {
        decision.reason == LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD && segmentLimit != null ->
            pluralStringResource(R.plurals.inbox_long_sms_auto_mms_custom_segment_note, segmentLimit, segmentLimit)
        decision.reason == LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD && segmentLimit != null ->
            pluralStringResource(R.plurals.inbox_long_sms_auto_mms_carrier_segment_note, segmentLimit, segmentLimit)
        decision.reason == LongSmsToMmsConversionReason.CARRIER_TEXT_LENGTH_THRESHOLD && lengthLimit != null ->
            pluralStringResource(R.plurals.inbox_long_sms_auto_mms_carrier_length_note, lengthLimit, lengthLimit)
        else -> stringResource(R.string.inbox_long_sms_auto_mms_note)
    }
}

@Composable
private fun ConversationReplySubjectField(
    subject: String,
    onSubjectChanged: ((String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    val clearCd = stringResource(R.string.inbox_reply_subject_clear_cd)
    PrivateSmsLabeledTextField(
        value = subject,
        onValueChange = { next ->
            onSubjectChanged?.invoke(sanitizeMmsSubjectInput(next))
        },
        label = stringResource(R.string.inbox_reply_subject_label),
        placeholder = stringResource(R.string.inbox_reply_subject_placeholder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag("conversation_subject_input"),
        singleLine = true,
        textStyle = MaterialTheme.typography.bodyMedium,
        supportingText =
            stringResource(
                R.string.inbox_reply_subject_counter_format,
                subject.length,
                MMS_SUBJECT_MAX_LENGTH,
            ),
        supportingTextModifier = Modifier.testTag("conversation_subject_counter"),
        supportingTextStyle = MaterialTheme.typography.labelSmall.copy(color = colors.onSurfaceVariant),
        trailingIcon =
            if (subject.isNotEmpty() && onSubjectChanged != null) {
                {
                    IconButton(
                        onClick = { onSubjectChanged("") },
                        modifier =
                            Modifier
                                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag("conversation_subject_clear_button"),
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = clearCd,
                            tint = colors.onSurfaceVariant,
                        )
                    }
                }
            } else {
                null
            },
        shape = MaterialTheme.shapes.large,
    )
}

@Suppress("CyclomaticComplexMethod")
@Composable
private fun ConversationReplyBar(
    threadKey: String,
    replyDraftStateFlow: StateFlow<ConversationReplyDraftState>?,
    fallbackDraft: String,
    fallbackIsDraftSaved: Boolean = false,
    pendingAttachments: List<DraftMmsAttachment>,
    mmsBudget: MmsDraftBudgetState?,
    selectedSimLabel: String,
    availableSims: List<ActiveSimSlot>,
    hasReadPhoneStatePermission: Boolean,
    isSmsRoleHeld: Boolean,
    isSendingReply: Boolean,
    enterKeySendsMessage: Boolean = false,
    isGroupMmsThread: Boolean = false,
    groupTotalPeopleCount: Int = 0,
    activeSignature: String? = null,
    quickReplyTemplates: List<String> = QuickReplyDefaults.DEFAULT_TEMPLATES,
    contextualSmartReplies: List<String> = emptyList(),
    onDraftChanged: (String) -> Unit,
    onSendClick: () -> Unit,
    onScheduleClick: () -> Unit,
    onAttachClick: () -> Unit,
    onAttachVisualMediaClick: (() -> Unit)? = null,
    onAttachContactClick: (() -> Unit)? = null,
    onInsertContactTextClick: (() -> Unit)? = null,
    onAttachDocumentClick: (() -> Unit)? = null,
    onRemoveAttachment: (String) -> Unit,
    onEditStagedPhoto: (suspend (String, StagedPhotoTransform) -> Boolean)? = null,
    openAttachmentInputStream: ((String) -> InputStream?)? = null,
    onSelectSim: (Int) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
    onInsertQuickReplyTemplate: ((String) -> Unit)? = null,
    onVoiceTypingClick: (() -> Unit)? = null,
    onVoiceTypingResult: ((String) -> Unit)? = null,
    onVoiceTypingUnavailable: (String) -> Unit = {},
    onDisableSignatureClick: (() -> Unit)? = null,
    simpleCharactersEnabled: Boolean = false,
    onToggleSimpleCharacters: ((Boolean) -> Unit)? = null,
    fallbackSubject: String = "",
    isSubjectFieldVisible: Boolean = false,
    onSubjectChanged: ((String) -> Unit)? = null,
    onToggleSubjectField: (() -> Unit)? = null,
    outgoingSendMode: OutgoingSendModeSnapshot = OutgoingSendModeSnapshot(),
    forceSmsForLongDraft: Boolean = false,
    onForceSmsForLongDraft: (() -> Unit)? = null,
    quotedReplyTarget: QuotedReplyTarget? = null,
    onDismissQuotedReply: (() -> Unit)? = null,
    editingFailedMessage: EditingFailedMessageTarget? = null,
    onCancelEditFailedMessage: (() -> Unit)? = null,
    onAddQuickReplyTemplate: ((String) -> Unit)? = null,
    onEditQuickReplyTemplate: ((Int, String) -> Unit)? = null,
    onDeleteQuickReplyTemplate: ((Int) -> Unit)? = null,
    onReorderQuickReplyTemplate: ((Int, Int) -> Unit)? = null,
    onResetQuickReplyTemplates: (() -> Unit)? = null,
    quickReplyErrorMessage: String? = null,
    onRetryQuickReplyMutation: (() -> Unit)? = null,
    onDismissQuickReplyError: (() -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val keyboardController = LocalSoftwareKeyboardController.current
    val replyInputFocusRequester = remember { FocusRequester() }
    val reducedMotionEnabled = rememberReducedMotionEnabled()
    var showQuickReplyStrip by rememberSaveable(threadKey) { mutableStateOf(false) }
    var showQuickReplyManagerSheet by rememberSaveable(threadKey) { mutableStateOf(false) }
    var isReplyBarFocused by remember(threadKey) { mutableStateOf(false) }
    val isScreenReaderActive = rememberConversationScreenReaderActive()
    var previousQuotedReplyMessageId by remember(threadKey) { mutableStateOf(quotedReplyTarget?.messageId) }
    var previousEditingFailedMessageId by remember(threadKey) { mutableStateOf(editingFailedMessage?.messageId) }
    LaunchedEffect(quotedReplyTarget?.messageId, editingFailedMessage?.messageId) {
        val currentQuotedId = quotedReplyTarget?.messageId
        val currentEditingId = editingFailedMessage?.messageId
        val enteredQuotedReply = currentQuotedId != null && currentQuotedId != previousQuotedReplyMessageId
        val enteredFailedEdit = currentEditingId != null && currentEditingId != previousEditingFailedMessageId
        previousQuotedReplyMessageId = currentQuotedId
        previousEditingFailedMessageId = currentEditingId
        if (enteredQuotedReply || enteredFailedEdit) {
            runCatching { replyInputFocusRequester.requestFocus() }
            if (!isConversationScreenReaderActive(context)) {
                keyboardController?.show()
            }
        }
    }
    val canManageQuickReplies =
        onAddQuickReplyTemplate != null &&
            onEditQuickReplyTemplate != null &&
            onDeleteQuickReplyTemplate != null &&
            onReorderQuickReplyTemplate != null &&
            onResetQuickReplyTemplates != null
    val (draft, isDraftSaved, updateLocalDraft) =
        rememberIsolatedReplyDraft(
            threadKey = threadKey,
            replyDraftStateFlow = replyDraftStateFlow,
            fallbackDraft = fallbackDraft,
            fallbackIsDraftSaved = fallbackIsDraftSaved,
            isSendingReply = isSendingReply,
        )
    val collectedDraftState = replyDraftStateFlow?.collectAsStateWithLifecycle()?.value
    val subject = collectedDraftState?.subject ?: fallbackSubject
    val hasSubject = normalizeMmsSubjectForSend(subject) != null
    val smsCandidateForThreshold =
        remember(draft, quotedReplyTarget, activeSignature, simpleCharactersEnabled) {
            SmsInlineQuoteSupport.composeOutboundReplyBody(
                draft = draft,
                quotedReplyTarget = quotedReplyTarget,
                activeSignature = activeSignature,
                simpleCharactersEnabled = simpleCharactersEnabled,
                isMms = false,
            )
        }
    val longSmsDecision =
        remember(smsCandidateForThreshold, outgoingSendMode) {
            outgoingSendMode.evaluateLongSms(smsCandidateForThreshold)
        }
    val isLongSmsAutoMms =
        editingFailedMessage == null &&
            !isGroupMmsThread &&
            pendingAttachments.isEmpty() &&
            !hasSubject &&
            !forceSmsForLongDraft &&
            longSmsDecision.shouldConvertToMms
    val handleVoiceTypingClick =
        rememberReplyBarVoiceTypingClick(
            draft = draft,
            updateLocalDraft = updateLocalDraft,
            onDraftChanged = onDraftChanged,
            onVoiceTypingClick = onVoiceTypingClick,
            onVoiceTypingResult = onVoiceTypingResult,
            onVoiceTypingUnavailable = onVoiceTypingUnavailable,
        )
    val isMms =
        editingFailedMessage == null &&
            (pendingAttachments.isNotEmpty() || isGroupMmsThread || hasSubject || isLongSmsAutoMms)
    val canSend =
        isSmsRoleHeld &&
            !isSendingReply &&
            if (editingFailedMessage != null) {
                draft.isNotBlank()
            } else {
                draft.isNotBlank() || pendingAttachments.isNotEmpty() || hasSubject
            }
    val canSchedule =
        editingFailedMessage == null &&
            isSmsRoleHeld &&
            !isSendingReply &&
            draft.isNotBlank() &&
            pendingAttachments.isEmpty() &&
            !isGroupMmsThread &&
            !hasSubject
    val isEditingFailedMessage = editingFailedMessage != null
    val replyBarStatus =
        rememberReplyBarStatus(
            draft = draft,
            isDraftSaved = isDraftSaved,
            pendingAttachments = if (isEditingFailedMessage) emptyList() else pendingAttachments,
            mmsBudget = if (isEditingFailedMessage) null else mmsBudget,
            isGroupMmsThread = if (isEditingFailedMessage) false else isGroupMmsThread,
            groupTotalPeopleCount = groupTotalPeopleCount,
            activeSignature = if (isEditingFailedMessage) null else activeSignature,
            simpleCharactersEnabled = if (isEditingFailedMessage) false else simpleCharactersEnabled,
            hasSubject = if (isEditingFailedMessage) false else hasSubject,
            isLongSmsAutoMms = if (isEditingFailedMessage) false else isLongSmsAutoMms,
            quotedReplyTarget = if (isEditingFailedMessage) null else quotedReplyTarget,
        )
    val hasActionableSimChip =
        shouldShowDualSimSelectorChip(
            availableSimCount = availableSims.size,
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
        )
    val hasQuickReplyAction = quickReplyTemplates.isNotEmpty() || canManageQuickReplies
    val hasStatusCounter = replyBarStatus.text.isNotEmpty()
    val isComposerActive =
        isReplyBarFocused ||
            isScreenReaderActive ||
            draft.isNotBlank() ||
            quotedReplyTarget != null ||
            pendingAttachments.isNotEmpty() ||
            subject.isNotBlank() ||
            isEditingFailedMessage ||
            isGroupMmsThread ||
            showQuickReplyStrip
    val showMetadataRow =
        hasActionableSimChip ||
            (isComposerActive && (hasQuickReplyAction || canSchedule || hasStatusCounter))

    Surface(
        color = colors.surfaceContainerLowest,
        shape = MaterialTheme.shapes.extraLarge.topOnly(),
        shadowElevation = 6.dp,
        modifier =
            Modifier
                .fillMaxWidth()
                .onFocusChanged { focusState ->
                    isReplyBarFocused = focusState.hasFocus
                }.testTag("conversation_reply_bar"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding(),
        ) {
            HorizontalDivider(
                thickness = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.cardBorder,
            )
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                // Metadata Row: Dual-SIM chip + quick-reply toggle + live GSM-7/UCS-2 segment counter or MMS byte budget
                AnimatedVisibility(
                    visible = showMetadataRow,
                    enter =
                        if (reducedMotionEnabled) {
                            EnterTransition.None
                        } else {
                            fadeIn(animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS)) +
                                expandVertically(
                                    animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS),
                                )
                        },
                    exit =
                        if (reducedMotionEnabled) {
                            ExitTransition.None
                        } else {
                            fadeOut(animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS)) +
                                shrinkVertically(
                                    animationSpec = tween(durationMillis = COMPOSER_METADATA_ANIM_DURATION_MS),
                                )
                        },
                ) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                            itemVerticalAlignment = Alignment.CenterVertically,
                        ) {
                            ConversationReplySimChip(
                                selectedSimLabel = selectedSimLabel,
                                availableSims = availableSims,
                                hasReadPhoneStatePermission = hasReadPhoneStatePermission,
                                onSelectSim = onSelectSim,
                                onRequestSimPermissionRationale = onRequestSimPermissionRationale,
                            )
                            ConversationQuickReplyToggleButton(
                                visible = hasQuickReplyAction,
                                expanded = showQuickReplyStrip,
                                onClick = { showQuickReplyStrip = !showQuickReplyStrip },
                            )
                            if (canSchedule) {
                                ConversationScheduleMetadataChip(onClick = onScheduleClick)
                            }
                        }

                        if (hasStatusCounter) {
                            Text(
                                text = replyBarStatus.text,
                                style = MaterialTheme.typography.labelMedium.copy(fontWeight = replyBarStatus.fontWeight),
                                color = replyBarStatus.color,
                                modifier = Modifier.testTag("conversation_segment_counter"),
                            )
                        }
                    }
                }

                if (!isEditingFailedMessage) {
                    ConversationSimpleCharactersChip(
                        draft = draft,
                        activeSignature = activeSignature,
                        isMms = isMms,
                        simpleCharactersEnabled = simpleCharactersEnabled,
                        onToggleSimpleCharacters = onToggleSimpleCharacters,
                        quotedReplyTarget = quotedReplyTarget,
                    )
                }

                if (isLongSmsAutoMms) {
                    ConversationLongSmsAutoMmsRow(
                        decision = longSmsDecision,
                        onSendAsSmsClick = onForceSmsForLongDraft,
                    )
                }

                val visibleSmartReplies =
                    if (draft.isBlank()) contextualSmartReplies else emptyList()
                val applySuggestedText: (String) -> Unit = { suggestion ->
                    if (onInsertQuickReplyTemplate != null) {
                        onInsertQuickReplyTemplate(suggestion)
                    } else {
                        val next = QuickReplyDefaults.insertTemplate(draft, suggestion)
                        updateLocalDraft(next)
                        onDraftChanged(next)
                    }
                }
                ConversationReplyExtrasSection(
                    activeSignature = activeSignature,
                    onDisableSignatureClick = onDisableSignatureClick,
                    showQuickReplyStrip = showQuickReplyStrip,
                    quickReplyTemplates = quickReplyTemplates,
                    onSelectTemplate = applySuggestedText,
                    onManageTemplates =
                        if (canManageQuickReplies && !isSendingReply) {
                            { showQuickReplyManagerSheet = true }
                        } else {
                            null
                        },
                    contextualSmartReplies = visibleSmartReplies,
                    onSelectSmartReply = applySuggestedText,
                    quotedReplyTarget = quotedReplyTarget,
                    onDismissQuotedReply = onDismissQuotedReply,
                    editingFailedMessage = editingFailedMessage,
                    onCancelEditFailedMessage = onCancelEditFailedMessage,
                )

                // Middle Strip: Removable draft attachment thumbnails / file chips
                if (!isEditingFailedMessage) {
                    StagedAttachmentPreviewSection(
                        pendingAttachments = pendingAttachments,
                        canPreviewAndEditAttachments = !isSendingReply,
                        onRemoveAttachment = onRemoveAttachment,
                        onEditStagedPhoto = onEditStagedPhoto,
                        openAttachmentInputStream = openAttachmentInputStream,
                        stripTestTag = "conversation_attachment_strip",
                        removeButtonTestTag = { index -> "remove_attachment_$index" },
                        editorTestTagPrefix = "conversation_staged_photo_editor",
                        stripModifier =
                            Modifier
                                .heightIn(max = 144.dp)
                                .verticalScroll(rememberScrollState()),
                    )
                }

                if (!isEditingFailedMessage && (isSubjectFieldVisible || subject.isNotBlank())) {
                    ConversationReplySubjectField(
                        subject = subject,
                        onSubjectChanged = onSubjectChanged,
                    )
                }

                // Input Row: Attach icon button + multi-line SMS/MMS input + circular Send button
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (!isEditingFailedMessage) {
                        ConversationReplyAttachButton(
                            onAttachClick = onAttachClick,
                            onAttachVisualMediaClick = onAttachVisualMediaClick,
                            onAttachContactClick = onAttachContactClick,
                            onInsertContactTextClick = onInsertContactTextClick,
                            onAttachDocumentClick = onAttachDocumentClick,
                            isSubjectFieldVisible = isSubjectFieldVisible || subject.isNotBlank(),
                            hasSubjectText = subject.isNotBlank(),
                            onToggleSubjectField = onToggleSubjectField,
                        )
                    }

                    PrivateSmsLabeledTextField(
                        value = draft,
                        onValueChange = { next ->
                            updateLocalDraft(next)
                            onDraftChanged(next)
                        },
                        label = stringResource(R.string.inbox_reply_label),
                        placeholder = stringResource(R.string.inbox_reply_placeholder),
                        modifier =
                            Modifier
                                .weight(1f)
                                .heightIn(min = 48.dp)
                                .focusRequester(replyInputFocusRequester)
                                .enterToSendKeyEvent(
                                    enabled = enterKeySendsMessage,
                                    canSend = canSend,
                                    onSendClick = onSendClick,
                                ).testTag("conversation_reply_input"),
                        textStyle = MaterialTheme.typography.bodyLarge,
                        maxLines = 4,
                        keyboardOptions =
                            if (enterKeySendsMessage) {
                                KeyboardOptions(imeAction = ImeAction.Send)
                            } else {
                                KeyboardOptions.Default
                            },
                        keyboardActions =
                            if (enterKeySendsMessage) {
                                KeyboardActions(
                                    onSend = {
                                        if (canSend) {
                                            onSendClick()
                                        }
                                    },
                                )
                            } else {
                                KeyboardActions.Default
                            },
                        shape = MaterialTheme.shapes.extraLarge,
                        trailingIcon =
                            if (draft.isBlank()) {
                                {
                                    IconButton(
                                        onClick = handleVoiceTypingClick,
                                        modifier =
                                            Modifier
                                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                                .testTag("conversation_voice_typing_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Mic,
                                            contentDescription = stringResource(R.string.inbox_voice_typing_cd),
                                            tint = colors.primary,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                        colors =
                            OutlinedTextFieldDefaults.colors(
                                focusedTextColor = colors.onSurface,
                                unfocusedTextColor = colors.onSurface,
                                focusedPlaceholderColor = colors.onSurfaceVariant,
                                unfocusedPlaceholderColor = colors.onSurfaceVariant,
                                focusedBorderColor = colors.primary,
                                unfocusedBorderColor = colors.outline,
                                focusedContainerColor = colors.surfaceContainerLow,
                                unfocusedContainerColor = colors.surfaceContainerLow,
                            ),
                    )

                    ConversationReplySendButton(
                        canSend = canSend,
                        isMms = isMms,
                        isGroupMmsThread = isGroupMmsThread,
                        onSendClick = onSendClick,
                        canSchedule = canSchedule,
                        onScheduleClick = onScheduleClick,
                    )
                }
            }
        }
    }

    if (showQuickReplyManagerSheet && canManageQuickReplies) {
        QuickReplyManagerBottomSheet(
            templates = quickReplyTemplates,
            onDismissRequest = { showQuickReplyManagerSheet = false },
            onAddTemplate = onAddQuickReplyTemplate!!,
            onEditTemplate = onEditQuickReplyTemplate!!,
            onDeleteTemplate = onDeleteQuickReplyTemplate!!,
            onReorderTemplate = onReorderQuickReplyTemplate!!,
            onResetToDefaults = onResetQuickReplyTemplates!!,
            errorMessage = quickReplyErrorMessage,
            onRetryError = onRetryQuickReplyMutation,
            onDismissError = onDismissQuickReplyError,
        )
    }
}

@Composable
private fun ConversationReplySimChip(
    selectedSimLabel: String,
    availableSims: List<ActiveSimSlot>,
    hasReadPhoneStatePermission: Boolean,
    onSelectSim: (Int) -> Unit,
    onRequestSimPermissionRationale: () -> Unit,
) {
    if (!shouldShowDualSimSelectorChip(
            availableSimCount = availableSims.size,
            hasReadPhoneStatePermission = hasReadPhoneStatePermission,
        )
    ) {
        return
    }
    val selectedSimSlot =
        remember(availableSims, selectedSimLabel) {
            availableSims.firstOrNull { it.chipLabel == selectedSimLabel }
        }
    val options =
        remember(availableSims) {
            InboxSimColorResolver.toSelectorOptions(availableSims)
        }
    DualSimSelectorChip(
        selectedSimLabel = selectedSimLabel,
        availableSims = options,
        hasReadPhoneStatePermission = hasReadPhoneStatePermission,
        onSelectSim = onSelectSim,
        onRequestSimPermissionRationale = onRequestSimPermissionRationale,
        chipTestTag = "conversation_sim_chip",
        labelStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
        selectedSimSubscriptionId = selectedSimSlot?.subscriptionId,
        hideWhenSingleSim = true,
        modifier = Modifier.heightIn(min = 48.dp),
    )
}

private fun invokeScopedSenderAction(
    isGroupMmsThread: Boolean,
    groupSenderAddress: String?,
    onAddressAction: ((String) -> Unit)?,
    onFallbackAction: () -> Unit,
) {
    if (isGroupMmsThread && groupSenderAddress != null && onAddressAction != null) {
        onAddressAction(groupSenderAddress)
    } else {
        onFallbackAction()
    }
}

internal fun resolveSingleSenderActionAddress(
    state: ConversationMoveUiState,
    selectedItem: EvaluatedSmsMessage,
): String? {
    if (!state.isGroupMmsThread) {
        return state.threadHeader.rawSender
            .trim()
            .ifBlank { null }
    }
    if (selectedItem.sms.messageId in state.outboundMetaByMessageId) {
        return null
    }
    val sender = selectedItem.sms.sender.trim()
    if (sender.isEmpty() || sender.equals("You", ignoreCase = true) || sender.equals("Unknown", ignoreCase = true)) {
        return null
    }
    return sender
}

@Composable
fun MessageActionsBottomSheetContent(
    detectedOtp: String?,
    selectedCustomFolderName: String?,
    onCopyOtp: () -> Unit,
    onCopyMessage: () -> Unit,
    onMoveAndSetRuleClick: () -> Unit,
    onBlockSenderClick: () -> Unit,
    onReportSpam1909Click: () -> Unit,
    onMoveToTrashClick: () -> Unit,
    showBlockAndReportActions: Boolean = true,
    onSelectTextClick: (() -> Unit)? = null,
    onMessageDetailsClick: (() -> Unit)? = null,
    onRemindMeClick: (() -> Unit)? = null,
    onQuickReactionClick: ((String) -> Unit)? = null,
    selectedSelfEmojis: Set<String> = emptySet(),
    onOpenCustomEmojiPicker: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(bottom = 18.dp),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.inbox_message_actions_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            if (detectedOtp != null) {
                Surface(
                    color = colors.primaryContainer,
                    shape = CircleShape,
                    modifier = Modifier.testTag("message_actions_otp_badge"),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_message_actions_otp_label, detectedOtp),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(16.dp))

        if (onQuickReactionClick != null) {
            QuickReactionBar(
                onSelectEmoji = onQuickReactionClick,
                selectedSelfEmojis = selectedSelfEmojis,
                onOpenCustomEmojiPicker = onOpenCustomEmojiPicker,
                modifier = Modifier.padding(bottom = 12.dp),
            )
        }

        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (detectedOtp != null) {
                PrivateSmsPrimaryButton(
                    onClick = onCopyOtp,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .weight(1f)
                            .testTag("message_action_copy_otp"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Key,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.inbox_message_actions_copy_otp),
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
            PrivateSmsOutlinedButton(
                onClick = onCopyMessage,
                shape = CircleShape,
                modifier =
                    Modifier
                        .weight(1f)
                        .testTag("message_action_copy_message"),
            ) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.inbox_message_actions_copy_message),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                )
            }
        }

        val sheetDivider = LocalPrivateSmsExtendedColors.current.cardBorder
        Spacer(modifier = Modifier.height(12.dp))
        HorizontalDivider(
            thickness = 1.dp,
            color = sheetDivider,
        )
        Spacer(modifier = Modifier.height(4.dp))

        if (onSelectTextClick != null) {
            MessageActionRow(
                icon = Icons.Outlined.SelectAll,
                title = stringResource(R.string.inbox_message_actions_select_text),
                subtitle = stringResource(R.string.inbox_message_actions_select_text_subtitle),
                tint = colors.onSurface,
                testTag = "message_action_select_text",
                onClick = onSelectTextClick,
            )
        }
        if (onMessageDetailsClick != null) {
            MessageActionRow(
                icon = Icons.Outlined.Info,
                title = stringResource(R.string.inbox_message_details_title),
                subtitle = stringResource(R.string.inbox_message_actions_details_subtitle),
                tint = colors.onSurface,
                testTag = "message_action_details",
                onClick = onMessageDetailsClick,
            )
        }
        if (onRemindMeClick != null) {
            MessageActionRow(
                icon = Icons.Outlined.NotificationsActive,
                title = stringResource(R.string.inbox_menu_remind_me),
                subtitle = stringResource(R.string.inbox_message_actions_remind_me_subtitle),
                tint = colors.onSurface,
                testTag = "message_action_remind_me",
                onClick = onRemindMeClick,
            )
        }
        MessageActionRow(
            icon = Icons.AutoMirrored.Outlined.DriveFileMove,
            title = stringResource(R.string.inbox_message_actions_move_and_rule),
            subtitle =
                selectedCustomFolderName?.let {
                    stringResource(R.string.inbox_message_actions_custom_folder_format, it)
                } ?: stringResource(R.string.inbox_message_actions_move_subtitle),
            tint = colors.onSurface,
            testTag = "message_action_move_and_set_rule",
            onClick = onMoveAndSetRuleClick,
        )
        if (showBlockAndReportActions) {
            MessageActionRow(
                icon = Icons.Outlined.Block,
                title = stringResource(R.string.inbox_menu_block_sender),
                subtitle = stringResource(R.string.inbox_message_actions_block_subtitle),
                tint = colors.onSurface,
                testTag = "message_action_block_sender",
                onClick = onBlockSenderClick,
            )
            MessageActionRow(
                icon = Icons.Outlined.Report,
                title = stringResource(R.string.inbox_message_actions_report_1909_title),
                subtitle = stringResource(R.string.inbox_message_actions_report_1909_subtitle),
                tint = colors.onSurface,
                testTag = "message_action_report_1909",
                onClick = onReportSpam1909Click,
            )
        }

        HorizontalDivider(
            thickness = 1.dp,
            color = sheetDivider,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
        )

        MessageActionRow(
            icon = Icons.Outlined.Delete,
            title = stringResource(R.string.inbox_message_actions_move_to_trash),
            subtitle = null,
            tint = colors.error,
            testTag = "message_action_move_to_trash",
            onClick = onMoveToTrashClick,
        )
    }
}

@Composable
private fun MessageActionRow(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    title: String,
    subtitle: String?,
    tint: Color,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .clickable(role = Role.Button, onClick = onClick)
                .padding(horizontal = 20.dp, vertical = 10.dp)
                .testTag(testTag),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(22.dp),
        )
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
                color = tint,
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ConversationScheduleMetadataChip(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val scheduleSmsCd = stringResource(R.string.inbox_schedule_sms_cd)
    PrivateSmsInteractiveTonalSurface(
        shape = CircleShape,
        modifier =
            Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .testTag("conversation_schedule_button")
                .semantics(mergeDescendants = true) {
                    contentDescription = scheduleSmsCd
                }.clickable(
                    role = Role.Button,
                    onClickLabel = scheduleSmsCd,
                    onClick = onClick,
                ),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Outlined.Schedule,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = stringResource(R.string.inbox_schedule_chip_label),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSecondaryContainer,
            )
        }
    }
}

@Composable
private fun resolveCustomFolderErrorText(
    validationError: CustomFolderValidationError?,
    hasAttemptedSave: Boolean,
): String? =
    when (validationError) {
        null -> null
        CustomFolderValidationError.BLANK ->
            if (hasAttemptedSave) stringResource(R.string.inbox_custom_folder_error_blank) else null
        CustomFolderValidationError.TOO_LONG -> stringResource(R.string.inbox_custom_folder_error_too_long)
        CustomFolderValidationError.RESERVED_NAME -> stringResource(R.string.inbox_custom_folder_error_reserved)
    }

@Composable
private fun CustomFolderExistingOptionsList(
    existingFolders: List<CustomFolderPresentation>,
    selectedFolderName: String?,
    onSelectFolder: (String) -> Unit,
) {
    Column(
        modifier = Modifier.selectableGroup(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        for (folder in existingFolders) {
            val isSelected = folder.displayName.equals(selectedFolderName, ignoreCase = true)
            CustomFolderOptionRow(
                folder = folder,
                selected = isSelected,
                onClick = { onSelectFolder(folder.displayName) },
                modifier = Modifier.testTag("custom_folder_option_${folder.displayName}"),
            )
        }
    }
}

@Composable
internal fun CustomFolderPickerOverlay(
    existingFolders: List<String>,
    selectedFolderName: String?,
    onSelectFolder: (String) -> Unit,
    onDismiss: () -> Unit,
    existingFolderOptions: List<CustomFolderPresentation> = emptyList(),
    isVaultOwnedThread: Boolean = false,
) {
    val colors = MaterialTheme.colorScheme
    val resolvedFolders =
        remember(existingFolderOptions, existingFolders) {
            resolveCustomFolderPresentations(
                styledFolders = existingFolderOptions,
                fallbackNames = existingFolders,
            )
        }
    var newFolderName by rememberSaveable(
        selectedFolderName,
        isVaultOwnedThread,
        stateSaver = vaultRedactedStringSaver(isVaultOwnedThread = isVaultOwnedThread, fallback = ""),
    ) {
        mutableStateOf("")
    }
    var hasAttemptedSave by rememberSaveable(selectedFolderName) { mutableStateOf(false) }
    val errorText = resolveCustomFolderErrorText(validateCustomFolderName(newFolderName), hasAttemptedSave)
    val helperText = stringResource(R.string.inbox_custom_folder_name_helper)

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        fullScreen = false,
        usePlatformDefaultWidth = false,
        shape = MaterialTheme.shapes.extraLarge,
        containerColor = colors.surfaceContainerLowest,
        contentColor = colors.onSurface,
        testTag = "custom_folder_picker_overlay",
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .imePadding()
                .navigationBarsPadding(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp)
                    .testTag("custom_folder_picker_card"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SectionHeader(
                title = stringResource(R.string.inbox_custom_folder_dialog_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = stringResource(R.string.inbox_custom_folder_dialog_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )

            if (resolvedFolders.isNotEmpty()) {
                CustomFolderExistingOptionsList(
                    existingFolders = resolvedFolders,
                    selectedFolderName = selectedFolderName,
                    onSelectFolder = onSelectFolder,
                )
            }

            PrivateSmsLabeledTextField(
                value = newFolderName,
                onValueChange = { updated ->
                    newFolderName = updated
                    if (hasAttemptedSave && updated.trim().isNotEmpty()) {
                        hasAttemptedSave = false
                    }
                },
                label = stringResource(R.string.inbox_custom_folder_name_label),
                placeholder = stringResource(R.string.inbox_custom_folder_name_placeholder),
                supportingText = helperText,
                errorMessage = errorText,
                errorTestTag = "custom_folder_name_error",
                singleLine = true,
                shape = MaterialTheme.shapes.medium,
                colors = PrivateSmsTextFieldDefaults.outlinedColors(),
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("custom_folder_name_input"),
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("custom_folder_cancel_button"),
                ) {
                    Text(stringResource(R.string.inbox_vault_lock_cancel_cta))
                }
                PrivateSmsPrimaryButton(
                    onClick = {
                        hasAttemptedSave = true
                        if (validateCustomFolderName(newFolderName) == null) {
                            onSelectFolder(newFolderName.trim())
                        }
                    },
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .testTag("custom_folder_save_button"),
                ) {
                    Text(stringResource(R.string.inbox_custom_folder_use_cta))
                }
            }
        }
    }
}

@Composable
fun MoveMessageBottomSheetContent(
    senderDisplay: String,
    decision: ClassificationDecision,
    selectedDestination: SmsCategory,
    selectedScope: RuleScope,
    selectedCustomFolderName: String? = null,
    onWhyCardClick: () -> Unit,
    onSelectDestination: (SmsCategory) -> Unit,
    onSelectScope: (RuleScope) -> Unit,
    onPrimaryMoveClick: () -> Unit,
    onJustThisMessageClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val destinations =
        listOf(
            SmsCategory.TRANSACTIONS,
            SmsCategory.PROMOTIONS,
            SmsCategory.PERSONAL,
            SmsCategory.CUSTOM_FOLDER,
        )

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp)
                .padding(bottom = 18.dp),
    ) {
        SectionHeader(
            title = stringResource(R.string.inbox_move_sheet_title),
            style = MaterialTheme.typography.titleLarge,
            color = colors.onSurface,
        )

        Spacer(modifier = Modifier.height(12.dp))

        // Compact Soft-Slate "Why is this here?" Info Card
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clickable(role = Role.Button, onClick = onWhyCardClick)
                    .testTag("why_is_this_here_card"),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Info,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier =
                        Modifier
                            .size(20.dp)
                            .padding(top = 1.dp),
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.inbox_why_is_this_here_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    Text(
                        text = decision.whyIsThisHere.compactCardSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        // Destination Chips
        PrivateSmsChipFlowRow(
            selectableGroup = true,
        ) {
            for (dest in destinations) {
                val isSelected = dest == selectedDestination
                val chipLabel =
                    if (dest == SmsCategory.CUSTOM_FOLDER && !selectedCustomFolderName.isNullOrBlank()) {
                        selectedCustomFolderName
                    } else {
                        dest.displayName
                    }
                DestinationChip(
                    category = dest,
                    label = chipLabel,
                    isSelected = isSelected,
                    onClick = { onSelectDestination(dest) },
                )
            }
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Section Label
        Text(
            text = stringResource(R.string.inbox_move_sheet_apply_future, senderDisplay),
            style = MaterialTheme.typography.titleSmall,
            color = colors.onSurfaceVariant,
        )

        Spacer(modifier = Modifier.height(10.dp))

        // Stacked Selectable Radio Cards (Scoped rules only — no whole-sender override)
        val similarSubtitle = buildSimilarSubtitle(decision.labels)
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            ScopedRuleRadioCard(
                title = stringResource(R.string.inbox_move_rule_scope_similar_title, senderDisplay),
                subtitle = similarSubtitle,
                isSelected = selectedScope == RuleScope.SIMILAR_MESSAGES,
                testTag = "radio_card_similar",
                onClick = { onSelectScope(RuleScope.SIMILAR_MESSAGES) },
            )

            ScopedRuleRadioCard(
                title = stringResource(R.string.inbox_move_rule_scope_all_non_otp_title, senderDisplay),
                subtitle = stringResource(R.string.inbox_move_rule_scope_all_non_otp_subtitle),
                isSelected = selectedScope == RuleScope.ALL_NON_OTP,
                testTag = "radio_card_all_non_otp",
                onClick = { onSelectScope(RuleScope.ALL_NON_OTP) },
            )
        }

        Spacer(modifier = Modifier.height(18.dp))

        // Primary Action CTA
        PrivateSmsPrimaryButton(
            onClick = onPrimaryMoveClick,
            shape = CircleShape,
            contentPadding = PaddingValues(vertical = 12.dp, horizontal = 20.dp),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("primary_move_cta"),
        ) {
            val targetLabel =
                if (selectedDestination == SmsCategory.CUSTOM_FOLDER &&
                    !selectedCustomFolderName.isNullOrBlank()
                ) {
                    selectedCustomFolderName
                } else {
                    selectedDestination.displayName
                }
            Text(
                text = stringResource(R.string.inbox_move_sheet_move_to, targetLabel),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            )
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Secondary Action CTA
        TextButton(
            onClick = onJustThisMessageClick,
            shape = CircleShape,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .testTag("just_this_message_cta"),
        ) {
            Text(
                text = stringResource(R.string.inbox_move_sheet_just_this_message),
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.primary,
            )
        }
    }
}

@Composable
private fun DestinationChip(
    category: SmsCategory,
    label: String,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    PrivateSmsFilterChip(
        selected = isSelected,
        onClick = onClick,
        label = {
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
            )
        },
        role = Role.RadioButton,
        shape = CircleShape,
        colors =
            FilterChipDefaults.filterChipColors(
                containerColor = colors.surfaceContainerLow,
                labelColor = colors.onSurfaceVariant,
                iconColor = colors.onSurfaceVariant,
                selectedContainerColor = colors.secondaryContainer,
                selectedLabelColor = colors.onSecondaryContainer,
                selectedLeadingIconColor = colors.onSecondaryContainer,
            ),
        modifier =
            Modifier
                .semantics { selected = isSelected }
                .testTag("dest_chip_${category.name}"),
    )
}

@Composable
private fun ScopedRuleRadioCard(
    title: String,
    subtitle: String,
    isSelected: Boolean,
    testTag: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val bgColor =
        if (isSelected) {
            colors.secondaryContainer.copy(alpha = 0.25f)
        } else {
            colors.surfaceContainerLowest
        }
    val border =
        if (isSelected) {
            BorderStroke(2.dp, colors.primary)
        } else {
            BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder)
        }
    val ringColor = if (isSelected) colors.primary else colors.onSurfaceVariant

    Surface(
        color = bgColor,
        shape = MaterialTheme.shapes.large,
        border = border,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = isSelected,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).testTag(testTag),
    ) {
        Row(
            modifier = Modifier.padding(14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier =
                    Modifier
                        .padding(top = 2.dp)
                        .size(20.dp)
                        .border(width = 2.dp, color = ringColor, shape = CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isSelected) {
                    Box(
                        modifier =
                            Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(colors.primary),
                    )
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleSmall,
                    color = colors.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Requirement 11 & Acceptance Criterion 5:
 * Dedicated `Why is this here?` sheet displaying both the parsed TRAI suffix prior signal
 * and the winning content anchor or scoped user rule, with an interactive Edit rule action.
 */
@Composable
fun WhyIsThisHereSheetContent(
    senderDisplay: String,
    decision: ClassificationDecision,
    onEditRuleClick: () -> Unit,
    onRemoveRuleClick: (String) -> Unit,
    onCloseClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val why = decision.whyIsThisHere

    val horizontalPadding = 16.dp
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = horizontalPadding)
                .padding(bottom = 20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        AdaptiveHeaderRow(
            titleContent = { titleModifier ->
                SectionHeader(
                    title = stringResource(R.string.inbox_why_is_this_here_title),
                    style = MaterialTheme.typography.titleLarge,
                    color = colors.onSurface,
                    modifier = titleModifier,
                )
            },
            trailingContent = {
                IconButton(
                    onClick = onCloseClick,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = stringResource(R.string.inbox_action_close_cd),
                        tint = colors.onSurfaceVariant,
                    )
                }
            },
            minWidthForInline = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH - (horizontalPadding * 2),
        )

        // 1. Parsed TRAI Suffix Prior Signal
        WhySignalDetailRow(
            label = stringResource(R.string.inbox_why_trai_header_label),
            primaryValue = "$senderDisplay • ${why.traiSignalSummary}",
            secondaryValue = stringResource(R.string.inbox_why_trai_parsed_suffix, decision.traiHeader.displaySubtitle),
            testTag = "why_trai_signal_row",
        )

        // 2. Winning Content Anchor or Scoped User Rule
        val ruleHeading =
            if (why.appliedScopedRule != null) {
                stringResource(R.string.inbox_why_winning_scoped_rule)
            } else {
                stringResource(R.string.inbox_why_winning_content_intent)
            }
        WhySignalDetailRow(
            label = ruleHeading,
            primaryValue = why.winningSignalSummary,
            secondaryValue =
                stringResource(
                    R.string.inbox_why_rule_id_version,
                    decision.winningRuleId,
                    decision.rulePackVersion,
                ),
            testTag = "why_winning_rule_row",
        )

        // 3. Passbook Ledger Gate Status
        Surface(
            color = colors.surfaceContainerLow,
            shape = MaterialTheme.shapes.medium,
            border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Shield,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(20.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.inbox_why_passbook_gate_title),
                        style = MaterialTheme.typography.titleSmall,
                        color = colors.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.inbox_why_passbook_gate_body,
                                decision.category.displayName,
                                why.passbookNote,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        // Edit Rule Action (Acceptance Criterion 5)
        PrivateSmsOutlinedButton(
            onClick = onEditRuleClick,
            shape = CircleShape,
            border = BorderStroke(1.5.dp, colors.primary),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("why_edit_rule_button"),
        ) {
            Icon(
                imageVector = Icons.Outlined.Edit,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text =
                    if (why.appliedScopedRule != null) {
                        stringResource(R.string.inbox_why_edit_rule_cta)
                    } else {
                        stringResource(R.string.inbox_why_set_or_edit_rule_cta)
                    },
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.primary,
            )
        }

        if (why.appliedScopedRule != null) {
            TextButton(
                onClick = { onRemoveRuleClick(why.appliedScopedRule!!.ruleId) },
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("why_remove_rule_button"),
            ) {
                Text(
                    text = stringResource(R.string.inbox_why_remove_scoped_rule_cta),
                    style = MaterialTheme.typography.labelLarge,
                    color = colors.error,
                )
            }
        }
    }
}

@Composable
private fun WhySignalDetailRow(
    label: String,
    primaryValue: String,
    secondaryValue: String,
    testTag: String,
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(testTag),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = colors.primary,
            )
            Text(
                text = primaryValue,
                style = MaterialTheme.typography.titleSmall,
                color = colors.onSurface,
            )
            Text(
                text = secondaryValue,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun buildSimilarSubtitle(labels: Set<MessageLabel>): String =
    if (labels.contains(MessageLabel.LOAN) && labels.contains(MessageLabel.OFFER)) {
        stringResource(R.string.inbox_move_rule_similar_loan_offer_subtitle)
    } else if (labels.isNotEmpty()) {
        val labelSummary = labels.take(2).joinToString(" & ") { it.displayName }
        stringResource(R.string.inbox_move_rule_similar_labeled_subtitle, labelSummary)
    } else {
        stringResource(R.string.inbox_move_rule_similar_generic_subtitle)
    }

internal fun extractOtpCodeForBubble(body: String): String? = DeterministicOtpExtractor.extractOtpCode(body)

internal const val DEFAULT_SENSITIVE_CLIPBOARD_AUTO_CLEAR_SECONDS = 60

private data class BubbleDoubleTapHandlers(
    val onToggleStarMessage: (String) -> Unit,
    val onCopyMessage: (String) -> Unit,
    val onSendQuickReaction: ((EvaluatedSmsMessage, String) -> Unit)?,
    val onReplyMessage: (String) -> Unit,
    val onShowFeedback: (String) -> Unit = {},
    val isDefaultSmsApp: Boolean = true,
    val isSending: Boolean = false,
)

@Composable
private fun ConversationPickerDialogs(
    multiNumberContactTextChoices: List<ContactSummary>,
    onDismissMultiNumberPicker: () -> Unit,
    onSelectContactNumber: (ContactSummary) -> Unit,
    showJumpToDatePicker: Boolean,
    onDismissJumpToDatePicker: () -> Unit,
    onSelectJumpToDateEpochDay: (Long) -> Unit,
    showSearchCustomDateRangePicker: Boolean = false,
    searchCustomStartEpochMs: Long? = null,
    searchCustomEndEpochMs: Long? = null,
    onDismissSearchCustomDateRangePicker: () -> Unit = {},
    onApplySearchCustomDateRange: (Long?, Long?) -> Unit = { _, _ -> },
) {
    if (multiNumberContactTextChoices.isNotEmpty()) {
        MultiNumberContactPickerDialog(
            items = multiNumberContactTextChoices,
            contactDisplayName = multiNumberContactTextChoices.first().displayName,
            fallbackTitle = stringResource(R.string.inbox_choose_phone_number_title),
            cancelLabel = stringResource(R.string.inbox_cancel_action),
            primaryText = { it.phoneNumber },
            secondaryText = { it.phoneTypeLabel },
            onSelect = onSelectContactNumber,
            onDismiss = onDismissMultiNumberPicker,
            dialogTestTag = "conversation_multi_number_picker_dialog",
            optionTestTagPrefix = "conversation_multi_number_option",
        )
    }

    if (showJumpToDatePicker) {
        val todayEpochDay = remember { LocalDate.now(ZoneId.systemDefault()).toEpochDay() }
        MySmsDatePickerModal(
            initialEpochDay = todayEpochDay,
            onDismiss = onDismissJumpToDatePicker,
            onConfirmEpochDay = onSelectJumpToDateEpochDay,
            confirmLabel = stringResource(R.string.inbox_date_jump_confirm_cta),
            dialogTestTag = "conversation_jump_to_date_dialog",
            confirmTestTag = "conversation_jump_to_date_confirm",
            dismissTestTag = "conversation_jump_to_date_dismiss",
        )
    }

    if (showSearchCustomDateRangePicker) {
        ThreadSearchCustomDateRangeDialog(
            initialStartEpochMs = searchCustomStartEpochMs,
            initialEndEpochMs = searchCustomEndEpochMs,
            onDismiss = onDismissSearchCustomDateRangePicker,
            onApply = onApplySearchCustomDateRange,
            onSelectAnyTime = { onApplySearchCustomDateRange(null, null) },
        )
    }
}

@Composable
private fun rememberBubbleDoubleTapCallback(
    state: ConversationMoveUiState,
    context: Context,
    clipboardLabelSms: String,
    onToggleStarMessage: (String) -> Unit,
    onCopyMessage: (String) -> Unit,
    onReplyMessage: (String) -> Unit,
    onShowFeedback: (String) -> Unit,
): ((String) -> Unit)? {
    val currentAction by rememberUpdatedState(state.doubleTapMessageAction)
    val currentMessages by rememberUpdatedState(state.messages)
    val currentOnToggleStar by rememberUpdatedState(onToggleStarMessage)
    val currentOnCopy by rememberUpdatedState(onCopyMessage)
    val currentOnSendQuickReaction by rememberUpdatedState(state.actionBridge?.onSendQuickReaction)
    val currentOnReply by rememberUpdatedState(onReplyMessage)
    val currentOnShowFeedback by rememberUpdatedState(onShowFeedback)
    val currentIsDefaultSmsApp by rememberUpdatedState(state.isSmsRoleHeld)
    val currentIsSending by rememberUpdatedState(state.isSendingReply || state.pendingDelayedSend != null)
    val enabled = state.doubleTapMessageAction != ConversationDoubleTapAction.OFF
    return remember(context, clipboardLabelSms, enabled) {
        if (!enabled) {
            null
        } else {
            { id ->
                dispatchBubbleDoubleTapAction(
                    action = currentAction,
                    message = currentMessages.firstOrNull { it.sms.messageId == id },
                    context = context,
                    clipboardLabelSms = clipboardLabelSms,
                    handlers =
                        BubbleDoubleTapHandlers(
                            onToggleStarMessage = currentOnToggleStar,
                            onCopyMessage = currentOnCopy,
                            onSendQuickReaction = currentOnSendQuickReaction,
                            onReplyMessage = currentOnReply,
                            onShowFeedback = currentOnShowFeedback,
                            isDefaultSmsApp = currentIsDefaultSmsApp,
                            isSending = currentIsSending,
                        ),
                )
            }
        }
    }
}

private fun dispatchBubbleDoubleTapAction(
    action: ConversationDoubleTapAction,
    message: EvaluatedSmsMessage?,
    context: Context,
    clipboardLabelSms: String,
    handlers: BubbleDoubleTapHandlers,
) {
    val item = message ?: return
    val messageId = item.sms.messageId
    when (action) {
        ConversationDoubleTapAction.OFF -> Unit
        ConversationDoubleTapAction.STAR -> handlers.onToggleStarMessage(messageId)
        ConversationDoubleTapAction.COPY -> {
            if (item.sms.body.isBlank()) {
                handlers.onShowFeedback(context.getString(R.string.inbox_feedback_nothing_to_copy))
                return
            }
            val isOtp = MessageLabel.OTP in item.decision.labels
            copyTextToClipboard(
                context = context,
                label = if (isOtp) SensitiveClipboardCopier.OTP_CLIP_LABEL else clipboardLabelSms,
                text = item.sms.body,
                isSensitive = isOtp,
            )
            handlers.onCopyMessage(item.sms.body)
        }
        ConversationDoubleTapAction.QUICK_REACT -> dispatchBubbleQuickReactAction(item, context, handlers)
        ConversationDoubleTapAction.REPLY -> handlers.onReplyMessage(messageId)
    }
}

private fun dispatchBubbleQuickReactAction(
    item: EvaluatedSmsMessage,
    context: Context,
    handlers: BubbleDoubleTapHandlers,
) {
    when {
        !handlers.isDefaultSmsApp ->
            handlers.onShowFeedback(context.getString(R.string.inbox_feedback_quick_react_default_sms_required))
        handlers.isSending ->
            handlers.onShowFeedback(context.getString(R.string.inbox_feedback_quick_react_send_in_progress))
        handlers.onSendQuickReaction == null ->
            handlers.onShowFeedback(context.getString(R.string.inbox_feedback_quick_react_unavailable))
        else -> {
            val heartEmoji = DEFAULT_QUICK_REACTION_EMOJIS.getOrElse(1) { "❤️" }
            handlers.onSendQuickReaction.invoke(item, heartEmoji)
        }
    }
}

internal fun copyTextToClipboard(
    context: Context,
    label: String,
    text: String,
    isSensitive: Boolean,
    autoClearDelaySeconds: Int = if (isSensitive) DEFAULT_SENSITIVE_CLIPBOARD_AUTO_CLEAR_SECONDS else 0,
): Boolean =
    SensitiveClipboardCopier.copyText(
        context = context,
        label = label,
        text = text,
        isSensitive = isSensitive,
        autoClearDelaySeconds = autoClearDelaySeconds.coerceAtLeast(0),
    )

private fun Long.toLocalDateOrNull(zoneId: ZoneId = ZoneId.systemDefault()): LocalDate? =
    runCatching {
        Instant.ofEpochMilli(this).atZone(zoneId).toLocalDate()
    }.getOrNull()

private fun formatThreadDateSeparator(
    date: LocalDate,
    today: LocalDate = LocalDate.now(ZoneId.systemDefault()),
    locale: Locale = Locale.getDefault(),
    todayLabel: String = "Today",
    yesterdayLabel: String = "Yesterday",
): String =
    when {
        date == today -> todayLabel
        date == today.minusDays(1) -> yesterdayLabel
        date.year == today.year -> date.format(InboxFormattingCache.dateTimeFormatter("d MMM", locale))
        else -> date.format(InboxFormattingCache.dateTimeFormatter("d MMM yyyy", locale))
    }

internal fun extractSenderInitials(
    rawSender: String,
    locale: Locale = Locale.getDefault(),
): String? {
    val trimmed = rawSender.trim()
    if (trimmed.isEmpty()) return null
    val lettersOnly = trimmed.filter { it.isLetter() }
    if (lettersOnly.isEmpty()) return null

    // Handle TRAI-style hyphenated headers like "AX-HDFCBK-S" -> "HD"
    if (trimmed.contains('-')) {
        val coreSegment =
            trimmed
                .split('-')
                .filter { segment -> segment.length >= 3 && segment.any { it.isLetter() } }
                .maxByOrNull { it.length }
        if (!coreSegment.isNullOrBlank()) {
            return coreSegment.filter { it.isLetterOrDigit() }.take(2).uppercase(locale)
        }
    }

    val words = trimmed.split(InboxFormattingCache.WHITESPACE_REGEX).filter { word -> word.any { it.isLetter() } }
    return when {
        words.size >= 2 -> {
            val first = words[0].firstOrNull { it.isLetter() }
            val second = words[1].firstOrNull { it.isLetter() }
            listOfNotNull(first, second).joinToString("").uppercase(locale).ifEmpty { null }
        }
        else -> lettersOnly.take(2).uppercase(locale)
    }
}

private const val MAX_CONVERSATION_MULTI_PHOTO_ITEMS = 10

private fun isConversationScreenReaderActive(context: Context): Boolean {
    val manager = context.getSystemService(AccessibilityManager::class.java)
    return manager?.isEnabled == true && manager.isTouchExplorationEnabled
}

@Composable
private fun rememberConversationScreenReaderActive(): Boolean {
    val context = LocalContext.current
    val accessibilityManager =
        remember(context) {
            context.getSystemService(AccessibilityManager::class.java)
        }
    var isScreenReaderActive by
        remember(accessibilityManager) {
            mutableStateOf(
                accessibilityManager?.isEnabled == true &&
                    accessibilityManager.isTouchExplorationEnabled,
            )
        }
    DisposableEffect(accessibilityManager) {
        if (accessibilityManager == null) {
            onDispose {}
        } else {
            fun refreshState() {
                isScreenReaderActive =
                    accessibilityManager.isEnabled &&
                    accessibilityManager.isTouchExplorationEnabled
            }
            val accessibilityListener =
                AccessibilityManager.AccessibilityStateChangeListener {
                    refreshState()
                }
            val touchExplorationListener =
                AccessibilityManager.TouchExplorationStateChangeListener {
                    refreshState()
                }
            accessibilityManager.addAccessibilityStateChangeListener(accessibilityListener)
            accessibilityManager.addTouchExplorationStateChangeListener(touchExplorationListener)
            refreshState()
            onDispose {
                accessibilityManager.removeAccessibilityStateChangeListener(accessibilityListener)
                accessibilityManager.removeTouchExplorationStateChangeListener(touchExplorationListener)
            }
        }
    }
    return isScreenReaderActive
}
