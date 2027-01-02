@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.reminders

import android.content.Context
import android.content.res.Resources
import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.OpenInNew
import androidx.compose.material.icons.automirrored.outlined.ReceiptLong
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Alarm
import androidx.compose.material.icons.outlined.CalendarMonth
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ConfirmationNumber
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DirectionsCar
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.EventAvailable
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FilterListOff
import androidx.compose.material.icons.outlined.Flight
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LocalShipping
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Payments
import androidx.compose.material.icons.outlined.Repeat
import androidx.compose.material.icons.outlined.Replay
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.SearchOff
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Train
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.common.SmsDateFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveLayoutDefaults
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.NeedsAttentionMessageCardUiModel
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAccentTextButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsExtendedFloatingActionButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsTonalButton
import com.mysmsapp.privatesms.core.designsystem.component.RetryDismissErrorBanner
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.contextualActionSemantics
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.rememberNotificationPermissionGuard
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ReminderLifecycleState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmartReminderItem
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/**
 * Typed navigation destination descriptor and screen entrypoint for `:feature:reminders`.
 */
@Serializable
data object RemindersDestination

object RemindersTestTags {
    const val EMPTY_STATE = "reminders_empty_state"
    const val LOADING_STATE = "reminders_loading_state"
    const val FILTER_CHIPS_ROW = "reminders_filter_chips_row"
    const val FILTER_MORE_BUTTON = "reminders_filter_more_button"
    const val FILTER_SHEET = "reminders_filter_sheet"
    const val FILTER_SHEET_CLOSE_BUTTON = "reminders_filter_sheet_close_button"

    fun filterSheetOption(category: ReminderFilterCategory): String = "reminders_filter_sheet_${category.name}"

    const val SUGGESTED_SECTION_HEADER = "reminders_suggested_section_header"
    const val AUTOPAY_LOCKED_NOTICE = "reminders_autopay_locked_notice"
    const val AUTOPAY_UNLOCK_BUTTON = "reminders_autopay_unlock_button"
    const val AUTOPAY_RECOVERY_GUIDANCE = "reminders_autopay_recovery_guidance"
    const val COMPLETED_SECTION_HEADER = "reminders_completed_section_header"
    const val ERROR_BANNER = "reminders_error_banner"
    const val ERROR_STATE = "reminders_error_state"
    const val ERROR_RETRY_BUTTON = "reminders_error_retry_button"
    const val ERROR_DISMISS_BUTTON = "reminders_error_dismiss_button"
    const val DELETE_CONFIRM_DIALOG = "reminders_delete_confirm_dialog"
    const val DELETE_CONFIRM_BUTTON = "reminders_delete_confirm_button"
    const val DELETE_DISMISS_BUTTON = "reminders_delete_dismiss_button"
    const val SEARCH_INPUT = "reminders_search_input"
    const val SEARCH_CLEAR_BUTTON = "reminders_search_clear_button"
    const val SEARCH_EMPTY_STATE = "reminders_search_empty_state"
    const val SEARCH_EMPTY_CLEAR_BUTTON = "reminders_search_empty_clear_button"
    const val FILTER_EMPTY_STATE = "reminders_filter_empty_state"
    const val FILTER_EMPTY_RESET_BUTTON = "reminders_filter_empty_reset_button"
    const val CLEAR_COMPLETED_BUTTON = "reminders_clear_completed_button"
    const val CLEAR_COMPLETED_CONFIRM_DIALOG = "reminders_clear_completed_confirm_dialog"
    const val CLEAR_COMPLETED_CONFIRM_BUTTON = "reminders_clear_completed_confirm_button"
    const val CLEAR_COMPLETED_DISMISS_BUTTON = "reminders_clear_completed_dismiss_button"
    const val UNPAID_BILLS_SUMMARY_CARD = "reminders_unpaid_bills_summary_card"
    const val OVERDUE_SECTION_HEADER = "reminders_overdue_section_header"
    const val NOTIFICATION_PERMISSION_BANNER = "reminders_notification_permission_banner"
    const val NOTIFICATION_PERMISSION_OPEN_SETTINGS_BUTTON = "reminders_notification_permission_open_settings_button"
    const val SHEET_NOTIFICATION_PERMISSION_BANNER = "reminders_sheet_notification_permission_banner"
    const val SHEET_NOTIFICATION_PERMISSION_OPEN_SETTINGS_BUTTON =
        "reminders_sheet_notification_permission_open_settings_button"

    fun copyPnrButton(reminderId: String): String = "reminder_copy_pnr_$reminderId"

    fun copyCodeButton(reminderId: String): String = "reminder_copy_code_$reminderId"

    fun overdueBadge(reminderId: String): String = "reminder_overdue_badge_$reminderId"

    fun deliveryStatusBadge(reminderId: String): String = "reminder_delivery_status_badge_$reminderId"

    fun completedPassbookProvenanceBadge(reminderId: String): String = "completed_passbook_provenance_$reminderId"

    const val PAYMENT_LEDGER_DIALOG = "reminders_payment_ledger_dialog"
    const val PAYMENT_LEDGER_CLOSE_BUTTON = "reminders_payment_ledger_close_button"
    const val PAYMENT_AMOUNT_INPUT = "reminders_payment_amount_input"
    const val PAYMENT_NOTE_INPUT = "reminders_payment_note_input"
    const val PAYMENT_SAVE_BUTTON = "reminders_payment_save_button"
    const val PAYMENT_SAVE_PROGRESS = "reminders_payment_save_progress"
    const val PAYMENT_DELETE_CONFIRM_DIALOG = "reminders_payment_delete_confirm_dialog"
    const val PAYMENT_DELETE_CONFIRM_BUTTON = "reminders_payment_delete_confirm_button"
    const val PAYMENT_DELETE_DISMISS_BUTTON = "reminders_payment_delete_dismiss_button"
    const val PAYMENT_ERROR_MESSAGE = "reminders_payment_error_message"
    const val PAYMENT_CONFIRMATION_NOTICE = "reminders_payment_confirmation_notice"
    const val PAYMENT_SETTLEMENT_NOTICE = "reminders_payment_settlement_notice"

    fun billPaymentProgress(reminderId: String): String = "reminder_bill_payment_progress_$reminderId"

    fun logPaymentAction(reminderId: String): String = "reminder_log_payment_$reminderId"

    fun inlineLogPaymentAction(reminderId: String): String = "reminder_inline_log_payment_$reminderId"

    fun deletePaymentButton(paymentId: String): String = "reminder_delete_payment_$paymentId"

    fun openPaymentPassbookButton(paymentId: String): String = "reminder_open_payment_passbook_$paymentId"

    const val PAYMENT_LINK_PICKER_SECTION = "reminders_payment_link_picker_section"
    const val PAYMENT_LINK_TOGGLE_BUTTON = "reminders_payment_link_toggle_button"
    const val PAYMENT_LINK_LOCKED_NOTICE = "reminders_payment_link_locked_notice"
    const val PAYMENT_LINK_UNLOCK_BUTTON = "reminders_payment_link_unlock_button"
    const val PAYMENT_LINK_EMPTY_STATE = "reminders_payment_link_empty_state"
    const val PAYMENT_LINK_SELECTED_NOTICE = "reminders_payment_link_selected_notice"
    const val PAYMENT_LINK_CANDIDATES_GROUP = "reminders_payment_link_candidates_group"
    const val PAYMENT_LINK_CLEAR_BUTTON = "reminders_payment_link_clear_button"
    const val PAYMENT_LINK_SEARCH_INPUT = "reminders_payment_link_search_input"
    const val PAYMENT_LINK_SEARCH_EMPTY_STATE = "reminders_payment_link_search_empty_state"
    const val PAYMENT_LINK_SHOW_MORE_BUTTON = "reminders_payment_link_show_more_button"
    const val PAYMENT_HIDDEN_AMOUNT_HELPER = "reminders_payment_hidden_amount_helper"
    const val PAYMENT_PAST_CYCLES_SECTION = "reminders_payment_past_cycles_section"
    const val PAYMENT_PAST_CYCLES_TOGGLE_BUTTON = "reminders_payment_past_cycles_toggle_button"

    fun paymentLinkCandidateRow(transactionId: String): String = "reminder_payment_link_candidate_$transactionId"

    fun paymentPastCycleGroup(cycleEventEpochMillis: Long): String = "reminder_payment_past_cycle_$cycleEventEpochMillis"
}

enum class ReminderFilterCategory(
    @StringRes val labelRes: Int,
) {
    ALL(R.string.reminders_filter_all),
    BILLS(R.string.reminders_filter_bills),
    TRAVEL(R.string.reminders_filter_travel),
    DELIVERIES(R.string.reminders_filter_deliveries),
    EVENTS(R.string.reminders_filter_events),
    AUTOPAY(R.string.reminders_filter_autopay),
    CUSTOM(R.string.reminders_filter_custom),
    COMPLETED(R.string.reminders_filter_completed),
    ;

    fun matchesReminderType(type: ReminderType): Boolean =
        when (this) {
            ALL -> true
            BILLS -> type == ReminderType.BILL
            TRAVEL -> type == ReminderType.TRAVEL
            DELIVERIES -> type == ReminderType.DELIVERY
            EVENTS -> type == ReminderType.EVENT
            AUTOPAY -> false
            CUSTOM -> type == ReminderType.CUSTOM || type == ReminderType.APPOINTMENT
            COMPLETED -> false
        }

    fun matches(item: ReminderCardUiModel): Boolean =
        matchesReminderType(
            ReminderCategoryAssistSupport.resolveEffectiveReminderType(
                storedType = item.reminderType,
                title = item.title,
                providerName = item.providerName,
                referenceCode = item.referenceCode,
            ),
        )
}

sealed interface ReminderSubtitleDisplay {
    data class Suggested(
        val formattedEventDateTime: String,
    ) : ReminderSubtitleDisplay

    data object PrivateLocal : ReminderSubtitleDisplay
}

sealed interface ReminderScheduleDisplay {
    data class Active(
        val formattedTriggerDateTime: String,
        @StringRes val modeRes: Int,
    ) : ReminderScheduleDisplay

    data class Completed(
        @StringRes val completedLabelRes: Int,
        val formattedUpdatedDateTime: String,
    ) : ReminderScheduleDisplay
}

sealed interface DeliveryStatusDisplay {
    data object OutForDelivery : DeliveryStatusDisplay

    data object ArrivingToday : DeliveryStatusDisplay

    data object ArrivingTomorrow : DeliveryStatusDisplay

    data class ExpectedDate(
        val formattedDate: String,
    ) : DeliveryStatusDisplay

    data object Delivered : DeliveryStatusDisplay
}

data class ReminderPaymentUiModel(
    val paymentId: String,
    val amountPaise: Long,
    val paidAtEpochMillis: Long,
    val formattedPaidAt: String,
    val isAutoReconciled: Boolean,
    val note: String? = null,
    val linkedTransactionId: String? = null,
)

data class ReminderPaymentCycleGroupUiModel(
    val cycleEventEpochMillis: Long,
    val formattedCycleDueDate: String,
    val totalPaidAmountPaise: Long,
    val payments: List<ReminderPaymentUiModel>,
)

data class PassbookDebitCandidateUiModel(
    val transactionId: String,
    val merchantDisplayName: String,
    val amountPaise: Long,
    val formattedOccurredAt: String,
    val accountLabel: String,
    val occurredAtEpochMillis: Long,
    val currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
)

data class ReminderCardUiModel(
    val reminderId: String,
    val reminderType: ReminderType,
    val title: String,
    val subtitle: String,
    val scheduleSummary: String,
    val subtitleDisplay: ReminderSubtitleDisplay? = null,
    val scheduleDisplay: ReminderScheduleDisplay? = null,
    val deliveryStatusDisplay: DeliveryStatusDisplay? = null,
    val hydratedFromDirectBoot: Boolean = false,
    val providerName: String? = null,
    val amountPaise: Long? = null,
    val paidAmountPaise: Long = 0L,
    val remainingAmountPaise: Long? = amountPaise?.let { (it - paidAmountPaise).coerceAtLeast(0L) },
    val payments: List<ReminderPaymentUiModel> = emptyList(),
    val pastCycleGroups: List<ReminderPaymentCycleGroupUiModel> = emptyList(),
    val eventEpochMillis: Long = 0L,
    val triggerEpochMillis: Long = eventEpochMillis,
    val referenceCode: String? = null,
    val sourceMessageId: Long? = null,
    val matchedTransactionId: String? = null,
    val smartAssistActions: List<SmartAssistAction> = emptyList(),
    val isCompleted: Boolean = false,
    val isOverdue: Boolean = false,
    val recurrenceRule: String? = null,
    val repeatLabel: String? = ReminderRecurrencePreset.formatLabel(recurrenceRule),
    val alertOffsetsMillis: List<Long> = listOf(0L),
    @StringRes val repeatLabelRes: Int? = ReminderRecurrencePreset.formatLabelRes(recurrenceRule),
) {
    val isAutoCompletedViaPassbook: Boolean
        get() = isCompleted && !matchedTransactionId.isNullOrBlank()
}

data class RemindersUiState(
    val isLoading: Boolean = false,
    val canScheduleExactAlarms: Boolean = true,
    val isDirectBootReady: Boolean = true,
    val armedDirectBootCount: Int = 0,
    val isFinanceLocked: Boolean = false,
    val hidePassbookBalances: Boolean = false,
    val passbookDebitCandidates: List<PassbookDebitCandidateUiModel> = emptyList(),
    val searchQuery: String = "",
    val isClearingCompleted: Boolean = false,
    val autoPayNotices: List<SmartReminderItem> = emptyList(),
    val suggestedReminders: List<ReminderCardUiModel> = emptyList(),
    val activeReminders: List<ReminderCardUiModel> = emptyList(),
    val completedReminders: List<ReminderCardUiModel> = emptyList(),
    val unpaidBillsTotalPaise: Long = 0L,
    val unpaidBillsCount: Int = 0,
    val overdueBillsCount: Int = 0,
    val needsAttentionMessages: List<NeedsAttentionMessageCardUiModel> = emptyList(),
    val errorMessage: String? = null,
    @StringRes val errorMessageRes: Int? = null,
    val canRetryError: Boolean = false,
    val hasLoadError: Boolean = false,
    val savingBillPaymentReminderId: String? = null,
    val billPaymentSaveSuccessToken: Long = 0L,
    val billPaymentErrorReminderId: String? = null,
    @StringRes val billPaymentErrorMessageRes: Int? = null,
    val billPaymentConfirmationReminderId: String? = null,
    @StringRes val billPaymentConfirmationMessageRes: Int? = null,
    val billPaymentSettlementReminderId: String? = null,
    val billPaymentSettlementNextDueDate: String? = null,
) {
    val shouldMaskBillAmounts: Boolean
        get() = isFinanceLocked || hidePassbookBalances
}

@Composable
fun RemindersRoute(
    viewModel: RemindersViewModel,
    onOpenSchedulerClick: () -> Unit = {},
    onOpenSchedulerForSchedule: (String) -> Unit = { onOpenSchedulerClick() },
    onOpenSourceSms: (String) -> Unit = {},
    onOpenPassbookTransaction: (String) -> Unit = {},
    onUnlockFinanceClick: (() -> Unit)? = null,
    focusedReminderId: String? = null,
    onFocusedReminderConsumed: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val resources = LocalResources.current
    val accessibilityManager = LocalAccessibilityManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val coroutineScope = rememberCoroutineScope()
    val exactAlarmError = stringResource(R.string.reminders_error_exact_alarm_settings)
    val noShareAppError = stringResource(R.string.reminders_error_no_share_app)
    val noCalendarAppError = stringResource(R.string.reminders_error_no_calendar_app)

    fun showLaunchFailure(message: String) {
        coroutineScope.launch {
            snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        }
    }

    LaunchedEffect(viewModel, snackbarHostState, resources, accessibilityManager) {
        viewModel.uiEvents.collect { event ->
            snackbarHostState.currentSnackbarData?.dismiss()
            launch {
                handleRemindersUiEvent(
                    event = event,
                    snackbarHostState = snackbarHostState,
                    accessibilityManager = accessibilityManager,
                    resources = resources,
                    onRestoreSuggestedReminder = viewModel::onRestoreSuggestedReminder,
                    onReopenReminder = { reminderId, title -> viewModel.onReopenReminder(reminderId, title) },
                    onRetryLastError = viewModel::onRetryLastError,
                )
            }
        }
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.onForegroundResume()
        onPauseOrDispose { }
    }

    DisposableEffect(viewModel) {
        onDispose {
            viewModel.flushStagedCompletions()
            viewModel.flushStagedSnoozes()
        }
    }

    RemindersScreen(
        state = state,
        onOpenSchedulerClick = onOpenSchedulerClick,
        onAllowExactTimingClick = {
            runCatching { context.startActivity(viewModel.createRequestExactAlarmIntent()) }
                .onFailure { showLaunchFailure(exactAlarmError) }
        },
        onMarkReminderCompletedClick = { reminderId ->
            val target = state.activeReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onMarkReminderCompleted(
                reminderId = reminderId,
                title = target?.title,
                reminderType = target?.reminderType,
            )
        },
        onStageReminderCompletionClick = viewModel::onStageReminderCompletion,
        onCancelStagedReminderCompletionClick = viewModel::onCancelStagedReminderCompletion,
        onCommitStagedReminderCompletionClick = viewModel::onCommitStagedReminderCompletion,
        onConfirmSuggestedReminderClick = viewModel::onConfirmSuggestedReminder,
        onDismissSuggestedReminderClick = { reminderId ->
            val target = state.suggestedReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onDismissReminder(reminderId = reminderId, title = target?.title)
        },
        onSnoozeReminderClick = { reminderId ->
            val target = state.activeReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onSnoozeReminder(reminderId = reminderId, title = target?.title)
        },
        onSnoozeReminderWithDuration = { reminderId, durationMillis ->
            val target = state.activeReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onSnoozeReminder(
                reminderId = reminderId,
                snoozeDurationMillis = durationMillis,
                title = target?.title,
            )
        },
        onSnoozeReminderWithLabel = { reminderId, durationMillis, summaryLabel ->
            val target = state.activeReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onSnoozeReminder(
                reminderId = reminderId,
                snoozeDurationMillis = durationMillis,
                title = target?.title,
                snoozeLabel = summaryLabel,
            )
        },
        onStageReminderSnoozeClick = { reminderId, durationMillis ->
            viewModel.onStageReminderSnooze(reminderId, durationMillis)
        },
        onCancelStagedReminderSnoozeClick = viewModel::onCancelStagedReminderSnooze,
        onCommitStagedReminderSnoozeClick = viewModel::onCommitStagedReminderSnooze,
        onEditReminderClick = { id, title, type, triggerMillis ->
            viewModel.onEditReminder(id, title, type, triggerMillis)
        },
        onEditReminderWithRecurrence = { id, title, type, triggerMillis, recurrenceRule ->
            viewModel.onEditReminder(id, title, type, triggerMillis, recurrenceRule)
        },
        onEditReminderWithAlerts = { id, title, type, triggerMillis, recurrenceRule, alertOffsetsMillis ->
            viewModel.onEditReminder(
                reminderId = id,
                title = title,
                reminderType = type,
                triggerEpochMillis = triggerMillis,
                recurrenceRule = recurrenceRule,
                alertOffsetsMillis = alertOffsetsMillis,
            )
        },
        onEditReminderWithBillDetails = {
            id,
            title,
            type,
            triggerMillis,
            recurrenceRule,
            alertOffsetsMillis,
            providerName,
            amountPaise,
            ->
            viewModel.onEditReminder(
                reminderId = id,
                title = title,
                reminderType = type,
                triggerEpochMillis = triggerMillis,
                recurrenceRule = recurrenceRule,
                alertOffsetsMillis = alertOffsetsMillis,
                providerName = providerName,
                amountPaise = amountPaise,
                updateBillMetadata = true,
            )
        },
        onSmartAssistActionClick = { action ->
            val resolvedActionLabel = action.labelRes?.let(resources::getString) ?: action.label
            val launched =
                runCatching {
                    context.startActivity(SmartAssistActionHelper.createViewUrlIntent(action.url))
                }.isSuccess
            if (!launched) {
                val fallbackLaunched =
                    if (action.url == SmartAssistActionHelper.URL_UPI_PAY) {
                        runCatching {
                            context.startActivity(
                                SmartAssistActionHelper.createViewUrlIntent(
                                    SmartAssistActionHelper.URL_BHARAT_BILLPAY,
                                ),
                            )
                        }.isSuccess
                    } else {
                        false
                    }
                if (!fallbackLaunched) {
                    val failureRes =
                        if (action.url == SmartAssistActionHelper.URL_UPI_PAY) {
                            R.string.reminders_error_no_payment_app
                        } else {
                            R.string.reminders_error_no_browser
                        }
                    showLaunchFailure(resources.getString(failureRes, resolvedActionLabel))
                }
            }
        },
        onShareBillClick = { reminder ->
            val shareIntent =
                SmartAssistActionHelper.createShareBillIntent(
                    resources = resources,
                    title = reminder.title,
                    providerName = reminder.providerName,
                    amountPaise = reminder.amountPaise,
                    dueEpochMillis = reminder.eventEpochMillis,
                    referenceCode = reminder.referenceCode,
                    hideAmount = state.shouldMaskBillAmounts,
                )
            runCatching { context.startActivity(shareIntent) }
                .onFailure { showLaunchFailure(noShareAppError) }
        },
        onAddToCalendarClick = { reminder ->
            val calIntent =
                SmartAssistActionHelper.createAddToCalendarIntent(
                    title = reminder.title,
                    description = resolveReminderSubtitle(resources, reminder),
                    startEpochMillis = reminder.eventEpochMillis.takeIf { it > 0L } ?: System.currentTimeMillis(),
                )
            runCatching { context.startActivity(calIntent) }
                .onFailure { showLaunchFailure(noCalendarAppError) }
        },
        onRetryFailedSmsPartsClick = viewModel::onRetryFailedSmsParts,
        onEditOrCancelSmsClick = onOpenSchedulerForSchedule,
        onOpenSourceSms = onOpenSourceSms,
        onOpenPassbookTransaction = onOpenPassbookTransaction,
        onCreateReminder = { title, type, triggerMillis, providerName ->
            viewModel.onCreateReminder(title, type, triggerMillis, providerName)
        },
        onCreateReminderWithRecurrence = { title, type, triggerMillis, providerName, recurrenceRule ->
            viewModel.onCreateReminder(title, type, triggerMillis, providerName, recurrenceRule)
        },
        onCreateReminderWithAlerts = { title, type, triggerMillis, providerName, recurrenceRule, alertOffsetsMillis ->
            viewModel.onCreateReminder(
                title = title,
                reminderType = type,
                triggerEpochMillis = triggerMillis,
                providerName = providerName,
                recurrenceRule = recurrenceRule,
                alertOffsetsMillis = alertOffsetsMillis,
            )
        },
        onCreateReminderWithBillDetails = {
            title,
            type,
            triggerMillis,
            providerName,
            recurrenceRule,
            alertOffsetsMillis,
            amountPaise,
            ->
            viewModel.onCreateReminder(
                title = title,
                reminderType = type,
                triggerEpochMillis = triggerMillis,
                providerName = providerName,
                recurrenceRule = recurrenceRule,
                alertOffsetsMillis = alertOffsetsMillis,
                amountPaise = amountPaise,
            )
        },
        onReopenReminderClick = { reminderId ->
            val target = state.completedReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onReopenReminder(reminderId = reminderId, title = target?.title)
        },
        onRestoreSuggestedReminderClick = viewModel::onRestoreSuggestedReminder,
        onDeleteReminderClick = { reminderId ->
            val target =
                state.activeReminders.firstOrNull { it.reminderId == reminderId }
                    ?: state.completedReminders.firstOrNull { it.reminderId == reminderId }
            viewModel.onDeleteReminder(reminderId = reminderId, title = target?.title)
        },
        onSearchQueryChange = viewModel::onSearchQueryChange,
        onClearCompletedRemindersClick = viewModel::onClearCompletedReminders,
        onLogPartialPaymentClick = { reminderId, amountPaise, note ->
            viewModel.onLogPartialPayment(reminderId = reminderId, amountPaise = amountPaise, note = note)
        },
        onLogPartialPaymentWithTransactionClick = viewModel::onLogPartialPayment,
        onDeleteBillPaymentClick = viewModel::onDeleteBillPayment,
        onClearBillPaymentFeedback = viewModel::onClearBillPaymentFeedback,
        onBillPaymentLedgerDialogOpened = viewModel::onBillPaymentLedgerDialogOpened,
        onBillPaymentLedgerDialogClosed = viewModel::onBillPaymentLedgerDialogClosed,
        onRetryErrorClick = {
            snackbarHostState.currentSnackbarData?.dismiss()
            viewModel.onRetryLastError()
        },
        onDismissErrorClick = {
            snackbarHostState.currentSnackbarData?.dismiss()
            viewModel.onDismissError()
        },
        onUnlockFinanceClick = onUnlockFinanceClick,
        focusedReminderId = focusedReminderId,
        onFocusedReminderConsumed = onFocusedReminderConsumed,
        snackbarHostState = snackbarHostState,
        showImmediateActionSnackbars = false,
        currentTimeMillisProvider = viewModel.currentTimeMillisProvider,
        zoneIdProvider = viewModel.zoneIdProvider,
        modifier = modifier,
    )
}

@Suppress("LongParameterList")
private suspend fun handleRemindersUiEvent(
    event: RemindersUiEvent,
    snackbarHostState: SnackbarHostState,
    accessibilityManager: AccessibilityManager?,
    resources: Resources,
    onRestoreSuggestedReminder: (String) -> Unit,
    onReopenReminder: (String, String) -> Unit,
    onRetryLastError: () -> Unit,
) {
    resolveShortEventMessage(event, resources)?.let { message ->
        snackbarHostState.showSnackbar(message = message, duration = SnackbarDuration.Short)
        return
    }
    when (event) {
        is RemindersUiEvent.ReminderDismissed ->
            showActionableReminderEventSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = resources.getString(R.string.reminders_dismissed_snackbar, event.title),
                actionLabel = resources.getString(R.string.reminders_undo_action),
                onActionPerformed = { onRestoreSuggestedReminder(event.reminderId) },
            )
        is RemindersUiEvent.ReminderCompleted -> {
            val snackbarRes =
                if (event.reminderType == ReminderType.BILL) {
                    R.string.reminders_marked_paid_snackbar
                } else {
                    R.string.reminders_marked_done_snackbar
                }
            showActionableReminderEventSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = resources.getString(snackbarRes, event.title),
                actionLabel = resources.getString(R.string.reminders_undo_action),
                onActionPerformed = { onReopenReminder(event.reminderId, event.title) },
            )
        }
        is RemindersUiEvent.ReminderMutationFailed ->
            showActionableReminderEventSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = resources.getString(event.messageRes),
                actionLabel =
                    if (event.canRetry) {
                        resources.getString(R.string.reminders_error_retry_action)
                    } else {
                        null
                    },
                onActionPerformed = if (event.canRetry) onRetryLastError else null,
            )
        else -> Unit
    }
}

private fun resolveShortEventMessage(
    event: RemindersUiEvent,
    resources: Resources,
): String? =
    when (event) {
        is RemindersUiEvent.CompletedRemindersCleared ->
            resources.getQuantityString(
                R.plurals.reminders_cleared_completed_snackbar,
                event.count,
                event.count,
            )
        is RemindersUiEvent.ClearCompletedFailed -> resources.getString(event.messageRes)
        is RemindersUiEvent.ReminderReopened ->
            resources.getString(R.string.reminders_reopened_snackbar, event.title)
        is RemindersUiEvent.ReminderDeleted ->
            resources.getString(R.string.reminders_deleted_snackbar, event.title)
        is RemindersUiEvent.ReminderSnoozed ->
            resources.getString(R.string.reminders_snoozed_snackbar, event.title, event.snoozeLabel)
        is RemindersUiEvent.RecurringBillCycleSettled ->
            resources.getString(
                R.string.reminder_bill_payment_cycle_settled_snackbar,
                event.title,
                event.formattedNextDueDate,
            )
        else -> null
    }

private suspend fun showActionableReminderEventSnackbar(
    snackbarHostState: SnackbarHostState,
    accessibilityManager: AccessibilityManager?,
    message: String,
    actionLabel: String?,
    onActionPerformed: (() -> Unit)?,
) {
    val result =
        showAccessibleActionSnackbar(
            snackbarHostState = snackbarHostState,
            accessibilityManager = accessibilityManager,
            message = message,
            actionLabel = actionLabel,
        )
    if (result == SnackbarResult.ActionPerformed) {
        onActionPerformed?.invoke()
    }
}

@Suppress("LongMethod", "CyclomaticComplexMethod")
@Composable
fun RemindersScreen(
    state: RemindersUiState,
    onOpenSchedulerClick: () -> Unit = {},
    onAllowExactTimingClick: () -> Unit = {},
    onMarkReminderCompletedClick: (String) -> Unit = {},
    onConfirmSuggestedReminderClick: (String) -> Unit = {},
    onDismissSuggestedReminderClick: (String) -> Unit = {},
    onSnoozeReminderClick: (String) -> Unit = {},
    onEditReminderClick: (String, String, ReminderType, Long) -> Unit = { _, _, _, _ -> },
    onSmartAssistActionClick: (SmartAssistAction) -> Unit = {},
    onShareBillClick: (ReminderCardUiModel) -> Unit = {},
    onAddToCalendarClick: (ReminderCardUiModel) -> Unit = {},
    onRetryFailedSmsPartsClick: (String) -> Unit = {},
    onEditOrCancelSmsClick: (String) -> Unit = {},
    onOpenSourceSms: (String) -> Unit = {},
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
    onCreateReminder: (String, ReminderType, Long, String?) -> Unit = { _, _, _, _ -> },
    modifier: Modifier = Modifier,
    onSnoozeReminderWithDuration: ((String, Long) -> Unit)? = null,
    onSnoozeReminderWithLabel: ((String, Long, String) -> Unit)? = null,
    onStageReminderSnoozeClick: ((String, Long) -> Unit)? = null,
    onCancelStagedReminderSnoozeClick: ((String) -> Unit)? = null,
    onCommitStagedReminderSnoozeClick: ((String) -> Unit)? = null,
    onUnlockFinanceClick: (() -> Unit)? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onReopenReminderClick: (String) -> Unit = {},
    onRestoreSuggestedReminderClick: (String) -> Unit = {},
    onDeleteReminderClick: (String) -> Unit = {},
    onRetryErrorClick: () -> Unit = {},
    onDismissErrorClick: () -> Unit = {},
    onCreateReminderWithRecurrence: ((String, ReminderType, Long, String?, String?) -> Unit)? = null,
    onEditReminderWithRecurrence: ((String, String, ReminderType, Long, String?) -> Unit)? = null,
    onCreateReminderWithAlerts: ((String, ReminderType, Long, String?, String?, List<Long>) -> Unit)? = null,
    onEditReminderWithAlerts: ((String, String, ReminderType, Long, String?, List<Long>) -> Unit)? = null,
    onCreateReminderWithBillDetails: (
        (String, ReminderType, Long, String?, String?, List<Long>, Long?) -> Unit
    )? = null,
    onEditReminderWithBillDetails: (
        (String, String, ReminderType, Long, String?, List<Long>, String?, Long?) -> Unit
    )? = null,
    onStageReminderCompletionClick: ((String) -> Unit)? = null,
    onCancelStagedReminderCompletionClick: ((String) -> Unit)? = null,
    onCommitStagedReminderCompletionClick: ((String) -> Unit)? = null,
    onCopyPnrClick: ((String) -> Unit)? = null,
    onSearchQueryChange: (String) -> Unit = {},
    onClearCompletedRemindersClick: () -> Unit = {},
    onLogPartialPaymentClick: (String, Long, String?) -> Unit = { _, _, _ -> },
    onLogPartialPaymentWithTransactionClick: ((String, Long, String?, String?) -> Unit)? = null,
    onDeleteBillPaymentClick: (String) -> Unit = {},
    onClearBillPaymentFeedback: () -> Unit = {},
    onBillPaymentLedgerDialogOpened: (String) -> Unit = {},
    onBillPaymentLedgerDialogClosed: () -> Unit = {},
    focusedReminderId: String? = null,
    onFocusedReminderConsumed: () -> Unit = {},
    onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
    showImmediateActionSnackbars: Boolean = true,
    currentTimeMillisProvider: () -> Long = System::currentTimeMillis,
    zoneIdProvider: () -> ZoneId = ZoneId::systemDefault,
) {
    val notificationPermissionGuard =
        rememberNotificationPermissionGuard(
            onRequestPermission = onRequestNotificationPermission,
        )
    var showCreateSheet by rememberSaveable { mutableStateOf(false) }
    var editingReminderId by rememberSaveable { mutableStateOf<String?>(null) }
    var snoozingReminderId by rememberSaveable { mutableStateOf<String?>(null) }
    var deletingReminderId by rememberSaveable { mutableStateOf<String?>(null) }
    var paymentLedgerReminderId by rememberSaveable { mutableStateOf<String?>(null) }
    var showClearCompletedDialog by rememberSaveable { mutableStateOf(false) }
    var selectedFilterName by rememberSaveable { mutableStateOf(ReminderFilterCategory.ALL.name) }
    var selectedViewModeName by rememberSaveable { mutableStateOf(RemindersViewMode.LIST.name) }
    var displayedYearMonthIso by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedCalendarDateIso by rememberSaveable { mutableStateOf<String?>(null) }
    var showAutoPayRecoveryGuidance by rememberSaveable { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()
    val accessibilityManager = LocalAccessibilityManager.current

    val selectedFilter =
        runCatching { ReminderFilterCategory.valueOf(selectedFilterName) }
            .getOrDefault(ReminderFilterCategory.ALL)
    val selectedViewMode =
        runCatching { RemindersViewMode.valueOf(selectedViewModeName) }
            .getOrDefault(RemindersViewMode.LIST)
    val displayedYearMonth =
        remember(displayedYearMonthIso) {
            displayedYearMonthIso?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
        }
    val selectedCalendarDate =
        remember(selectedCalendarDateIso) {
            selectedCalendarDateIso?.let { runCatching { LocalDate.parse(it) }.getOrNull() }
        }
    val editingReminder =
        remember(editingReminderId, state.activeReminders) {
            editingReminderId?.let { id -> state.activeReminders.firstOrNull { it.reminderId == id } }
        }
    val snoozingReminder =
        remember(snoozingReminderId, state.activeReminders) {
            snoozingReminderId?.let { id -> state.activeReminders.firstOrNull { it.reminderId == id } }
        }
    val deletingReminder =
        remember(deletingReminderId, state.activeReminders, state.completedReminders) {
            deletingReminderId?.let { id ->
                state.activeReminders.firstOrNull { it.reminderId == id }
                    ?: state.completedReminders.firstOrNull { it.reminderId == id }
            }
        }
    val paymentLedgerReminder =
        remember(paymentLedgerReminderId, state.activeReminders, state.completedReminders) {
            paymentLedgerReminderId?.let { id ->
                state.activeReminders.firstOrNull { it.reminderId == id }
                    ?: state.completedReminders.firstOrNull { it.reminderId == id }
            }
        }

    val isCompletedFilter = selectedFilter == ReminderFilterCategory.COMPLETED
    val trimmedSearchQuery = state.searchQuery.trim()
    val hasActiveSearchQuery = trimmedSearchQuery.isNotEmpty()

    SearchFilterBackHandler(
        hasActiveQuery = state.searchQuery.isNotBlank(),
        hasActiveFilters = selectedFilter != ReminderFilterCategory.ALL,
        onClearQuery = { onSearchQueryChange("") },
        onClearFilters = { selectedFilterName = ReminderFilterCategory.ALL.name },
    )
    val filteredSuggested =
        remember(state.suggestedReminders, selectedFilter) {
            state.suggestedReminders.filter { selectedFilter.matches(it) }
        }
    val filteredActive =
        remember(state.activeReminders, selectedFilter) {
            state.activeReminders.filter { selectedFilter.matches(it) }
        }
    val calendarMonth =
        rememberRemindersCalendarMonth(
            selectedViewMode = selectedViewMode,
            filteredActive = filteredActive,
            filteredSuggested = filteredSuggested,
            completedReminders = state.completedReminders,
            isCompletedFilter = isCompletedFilter,
            displayedYearMonth = displayedYearMonth,
            selectedCalendarDate = selectedCalendarDate,
            currentTimeMillisProvider = currentTimeMillisProvider,
            zoneIdProvider = zoneIdProvider,
        )
    val suggestedIds =
        remember(filteredSuggested) {
            filteredSuggested.mapTo(HashSet(filteredSuggested.size)) { it.reminderId }
        }
    val isBillsFilter = selectedFilter == ReminderFilterCategory.BILLS
    val overdueActiveBills =
        remember(filteredActive, isBillsFilter) {
            if (isBillsFilter) filteredActive.filter { it.isOverdue } else emptyList()
        }
    val upcomingFilteredActive =
        remember(filteredActive, isBillsFilter) {
            if (isBillsFilter) filteredActive.filterNot { it.isOverdue } else filteredActive
        }
    val showUnpaidBillsSummary = isBillsFilter && state.unpaidBillsCount > 0
    val visibleNeedsAttention =
        if (selectedFilter == ReminderFilterCategory.ALL && !hasActiveSearchQuery) {
            state.needsAttentionMessages
        } else {
            emptyList()
        }
    val showAutoPay =
        selectedFilter == ReminderFilterCategory.ALL || selectedFilter == ReminderFilterCategory.AUTOPAY
    val showLockedAutoPayNotice = showAutoPay && state.isFinanceLocked
    val visibleAutoPay = if (showAutoPay && !state.isFinanceLocked) state.autoPayNotices else emptyList()
    val context = LocalContext.current
    val resources = LocalResources.current
    val recoveryGuidanceText =
        if (showAutoPayRecoveryGuidance) {
            stringResource(R.string.reminders_autopay_recovery_guidance)
        } else {
            null
        }
    val autoPayUnlockSnackbarMessage = stringResource(R.string.reminders_autopay_unlock_snackbar)
    val undoActionLabel = stringResource(R.string.reminders_undo_action)
    val needsAttentionHeader = stringResource(R.string.reminders_needs_attention_header, visibleNeedsAttention.size)
    val suggestedHeader = stringResource(R.string.reminders_suggested_header, filteredSuggested.size)
    val autoPayHeader =
        if (showLockedAutoPayNotice) {
            stringResource(R.string.reminders_autopay_section_header)
        } else {
            stringResource(R.string.reminders_autopay_section_header_count, visibleAutoPay.size)
        }
    val overdueBillsHeader = stringResource(R.string.reminders_overdue_bills_header, overdueActiveBills.size)
    val upcomingHeader = stringResource(R.string.reminders_upcoming_header, upcomingFilteredActive.size)
    val completedHeader = stringResource(R.string.reminders_completed_header, state.completedReminders.size)
    val loadingLabel = stringResource(R.string.reminders_loading)
    val selectedFilterLabel = stringResource(selectedFilter.labelRes)
    val emptyCompletedTitle = stringResource(R.string.reminders_empty_completed_title)
    val emptyCompletedBody = stringResource(R.string.reminders_empty_completed_body)
    val emptyUpcomingTitle = stringResource(R.string.reminders_empty_upcoming_title)
    val emptyUpcomingBody = stringResource(R.string.reminders_empty_upcoming_body)
    val filteredEmptyTitle = stringResource(R.string.reminders_empty_filtered_title, selectedFilterLabel)
    val filteredEmptyBody = stringResource(R.string.reminders_empty_filtered_body, selectedFilterLabel)
    val filteredEmptyResetActionLabel = stringResource(R.string.reminders_empty_filtered_reset_action)
    val searchEmptyTitle = stringResource(R.string.reminders_search_empty_title)
    val searchEmptyBody = stringResource(R.string.reminders_search_empty_body, trimmedSearchQuery)
    val searchClearActionLabel = stringResource(R.string.reminders_search_clear_action)
    val errorStateTitle = stringResource(R.string.reminders_error_state_title)
    val defaultLoadErrorMessage = stringResource(R.string.reminders_error_load)
    val errorRetryLabel = stringResource(R.string.reminders_error_retry_action)
    val hasErrorMessage = state.errorMessageRes != null || !state.errorMessage.isNullOrBlank()
    val resolvedErrorMessage =
        state.errorMessageRes?.let { stringResource(it) }
            ?: state.errorMessage?.takeIf { it.isNotBlank() }
            ?: defaultLoadErrorMessage
    val isVisibleContentEmpty =
        if (isCompletedFilter) {
            state.completedReminders.isEmpty()
        } else {
            !showLockedAutoPayNotice &&
                shouldShowEmptyRemindersState(
                    isLoading = state.isLoading,
                    filteredActive = filteredActive,
                    filteredSuggested = filteredSuggested,
                    needsAttention = visibleNeedsAttention,
                    visibleAutoPay = visibleAutoPay,
                )
        }
    val showFullErrorState = !state.isLoading && state.hasLoadError && isVisibleContentEmpty
    val focusListLayout =
        FocusedReminderListLayout(
            hasErrorBanner = hasErrorMessage && !showFullErrorState,
            canScheduleExactAlarms = state.canScheduleExactAlarms,
            isDirectBootReady = state.isDirectBootReady,
            needsAttentionCount = visibleNeedsAttention.size,
            filteredSuggested = filteredSuggested,
            showLockedAutoPayNotice = showLockedAutoPayNotice,
            visibleAutoPayCount = visibleAutoPay.size,
            showUnpaidBillsSummary = showUnpaidBillsSummary,
            overdueActiveBills = overdueActiveBills,
            upcomingFilteredActive = upcomingFilteredActive,
        )

    var pendingDeepLinkFocusId by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(
        focusedReminderId,
        state.isLoading,
        state.searchQuery,
        selectedFilter,
        selectedViewMode,
        focusListLayout,
    ) {
        val targetId = focusedReminderId?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        if (state.isLoading) return@LaunchedEffect
        if (selectedViewMode != RemindersViewMode.LIST) {
            selectedViewModeName = RemindersViewMode.LIST.name
            return@LaunchedEffect
        }
        if (state.searchQuery.isNotBlank()) {
            onSearchQueryChange("")
            return@LaunchedEffect
        }
        val matchingReminder =
            state.activeReminders.firstOrNull { it.reminderId == targetId }
                ?: state.suggestedReminders.firstOrNull { it.reminderId == targetId }
        if (matchingReminder == null) {
            onFocusedReminderConsumed()
            return@LaunchedEffect
        }
        val desiredFilter =
            if (matchingReminder.reminderType == ReminderType.BILL) {
                ReminderFilterCategory.BILLS
            } else {
                ReminderFilterCategory.ALL
            }
        if (selectedFilter != desiredFilter) {
            selectedFilterName = desiredFilter.name
            return@LaunchedEffect
        }
        val targetIndex = computeFocusedReminderListIndex(targetId, focusListLayout)
        if (targetIndex != null) {
            listState.animateScrollToItem(targetIndex)
            pendingDeepLinkFocusId = targetId
        }
        onFocusedReminderConsumed()
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = MaterialTheme.colorScheme.surface,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            floatingActionButton = {
                PrivateSmsExtendedFloatingActionButton(
                    onClick = { showCreateSheet = true },
                    icon = {
                        Icon(
                            imageVector = Icons.Filled.Add,
                            contentDescription = null,
                        )
                    },
                    text = { Text(stringResource(R.string.reminders_new_reminder_fab)) },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("reminders_new_reminder_fab"),
                )
            },
            topBar = {
                RemindersTopBar(
                    onOpenSchedulerClick = onOpenSchedulerClick,
                )
            },
        ) { innerPadding ->
            LazyColumn(
                state = listState,
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
                contentPadding = PaddingValues(start = 16.dp, top = 4.dp, end = 16.dp, bottom = 92.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val showSearchEmptyState =
                    !showFullErrorState &&
                        !hasErrorMessage &&
                        hasActiveSearchQuery &&
                        !state.isLoading &&
                        !showLockedAutoPayNotice &&
                        if (isCompletedFilter) {
                            state.completedReminders.isEmpty()
                        } else {
                            shouldShowEmptyRemindersState(
                                isLoading = state.isLoading,
                                filteredActive = filteredActive,
                                filteredSuggested = filteredSuggested,
                                needsAttention = visibleNeedsAttention,
                                visibleAutoPay = visibleAutoPay,
                            )
                        }
                val showCompletedEmptyState =
                    !showFullErrorState &&
                        !hasErrorMessage &&
                        !hasActiveSearchQuery &&
                        isCompletedFilter &&
                        !state.isLoading &&
                        state.completedReminders.isEmpty()
                val isUpcomingRemindersEmpty =
                    !showFullErrorState &&
                        !hasErrorMessage &&
                        !hasActiveSearchQuery &&
                        !isCompletedFilter &&
                        !showLockedAutoPayNotice &&
                        shouldShowEmptyRemindersState(
                            isLoading = state.isLoading,
                            filteredActive = filteredActive,
                            filteredSuggested = filteredSuggested,
                            needsAttention = visibleNeedsAttention,
                            visibleAutoPay = visibleAutoPay,
                        )
                val showFilteredEmptyState =
                    isUpcomingRemindersEmpty && selectedFilter != ReminderFilterCategory.ALL
                val showUpcomingEmptyState =
                    isUpcomingRemindersEmpty && selectedFilter == ReminderFilterCategory.ALL

                val renderActiveReminderCard: @Composable (ReminderCardUiModel) -> Unit = { reminder ->
                    val cardFocusRequester = remember(reminder.reminderId) { FocusRequester() }
                    val shouldRequestFocus = pendingDeepLinkFocusId == reminder.reminderId
                    LaunchedEffect(shouldRequestFocus) {
                        if (shouldRequestFocus) {
                            runCatching { cardFocusRequester.requestFocus() }
                            if (pendingDeepLinkFocusId == reminder.reminderId) {
                                pendingDeepLinkFocusId = null
                            }
                        }
                    }
                    ReminderDetailCard(
                        item = reminder,
                        hideBalances = state.shouldMaskBillAmounts,
                        onMarkDoneClick = {
                            val useStagedCompletion = onStageReminderCompletionClick != null
                            if (useStagedCompletion) {
                                onStageReminderCompletionClick(reminder.reminderId)
                            } else {
                                onMarkReminderCompletedClick(reminder.reminderId)
                            }
                            if (useStagedCompletion || showImmediateActionSnackbars) {
                                val snackbarRes =
                                    if (reminder.reminderType == ReminderType.BILL) {
                                        R.string.reminders_marked_paid_snackbar
                                    } else {
                                        R.string.reminders_marked_done_snackbar
                                    }
                                coroutineScope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    val result =
                                        showAccessibleActionSnackbar(
                                            snackbarHostState = snackbarHostState,
                                            accessibilityManager = accessibilityManager,
                                            message = resources.getString(snackbarRes, reminder.title),
                                            actionLabel = undoActionLabel,
                                        )
                                    if (useStagedCompletion) {
                                        when (result) {
                                            SnackbarResult.ActionPerformed -> {
                                                onCancelStagedReminderCompletionClick?.invoke(reminder.reminderId)
                                            }
                                            SnackbarResult.Dismissed -> {
                                                onCommitStagedReminderCompletionClick?.invoke(reminder.reminderId)
                                            }
                                        }
                                    } else if (result == SnackbarResult.ActionPerformed) {
                                        onReopenReminderClick(reminder.reminderId)
                                    }
                                }
                            }
                        },
                        onSnoozeClick = { snoozingReminderId = reminder.reminderId },
                        onEditClick = { editingReminderId = reminder.reminderId },
                        onDeleteClick = { deletingReminderId = reminder.reminderId },
                        onViewSmsClick =
                            reminder.sourceMessageId?.let { id ->
                                { onOpenSourceSms("sms:$id") }
                            },
                        onAddToCalendarClick = { onAddToCalendarClick(reminder) },
                        onShareBillClick = { onShareBillClick(reminder) },
                        onManagePaymentsClick = { paymentLedgerReminderId = reminder.reminderId },
                        onSmartAssistClick = onSmartAssistActionClick,
                        onCopyCodeClick = { copyableCode ->
                            val message =
                                if (onCopyPnrClick != null) {
                                    onCopyPnrClick(copyableCode.code)
                                    formatCopiedCodeSnackbar(resources, copyableCode)
                                } else {
                                    val copyResult = copyReferenceCodeToClipboard(context, copyableCode)
                                    if (copyResult.isSuccess) {
                                        formatCopiedCodeSnackbar(resources, copyableCode)
                                    } else {
                                        formatCopyCodeFailedSnackbar(resources, copyableCode.kind)
                                    }
                                }
                            coroutineScope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                snackbarHostState.showSnackbar(
                                    message = message,
                                    duration = SnackbarDuration.Short,
                                )
                            }
                        },
                        modifier =
                            Modifier
                                .focusRequester(cardFocusRequester)
                                .focusable(),
                    )
                }

                val feedConfig =
                    RemindersFeedConfig(
                        showInlineErrorBanner = hasErrorMessage && !showFullErrorState,
                        canScheduleExactAlarms = state.canScheduleExactAlarms,
                        isDirectBootReady = state.isDirectBootReady,
                        canPostNotifications = notificationPermissionGuard.canPostNotifications,
                        needsAttentionItems = visibleNeedsAttention,
                        needsAttentionHeader = needsAttentionHeader,
                        suggestedItems = filteredSuggested,
                        showLockedAutoPayNotice = showLockedAutoPayNotice,
                        visibleAutoPay = visibleAutoPay,
                        showUnpaidBillsSummary = showUnpaidBillsSummary,
                        overdueActiveBills = overdueActiveBills,
                        upcomingFilteredActive = upcomingFilteredActive,
                        upcomingHeader = upcomingHeader,
                        completedReminders = if (isCompletedFilter) state.completedReminders else emptyList(),
                        isLoading = state.isLoading,
                        showFullErrorState = showFullErrorState,
                        showSearchEmptyState = showSearchEmptyState,
                        showCompletedEmptyState = showCompletedEmptyState,
                        showFilteredEmptyState = showFilteredEmptyState,
                        showUpcomingEmptyState = showUpcomingEmptyState,
                        emptyCompletedTitle = emptyCompletedTitle,
                        emptyCompletedBody = emptyCompletedBody,
                        emptyUpcomingTitle = emptyUpcomingTitle,
                        emptyUpcomingBody = emptyUpcomingBody,
                    )
                val feedSlots =
                    RemindersFeedSlots(
                        searchAndFilters = {
                            Column(
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                RemindersSearchAndViewModeRow(
                                    selectedMode = selectedViewMode,
                                    onSelectMode = { mode -> selectedViewModeName = mode.name },
                                    searchBar = { barModifier ->
                                        RemindersSearchBar(
                                            query = state.searchQuery,
                                            onQueryChange = onSearchQueryChange,
                                            modifier = barModifier,
                                        )
                                    },
                                )
                                ReminderCategoryFilterRow(
                                    selectedFilter = selectedFilter,
                                    onSelectFilter = { selectedFilterName = it.name },
                                )
                            }
                        },
                        errorBanner = {
                            RetryDismissErrorBanner(
                                message = resolvedErrorMessage,
                                canRetry = state.canRetryError,
                                onRetry = onRetryErrorClick,
                                onDismiss = onDismissErrorClick,
                                retryLabel = stringResource(R.string.reminders_error_retry_action),
                                dismissLabel = stringResource(R.string.reminders_error_dismiss_action),
                                bannerTestTag = RemindersTestTags.ERROR_BANNER,
                                retryButtonTestTag = RemindersTestTags.ERROR_RETRY_BUTTON,
                                dismissButtonTestTag = RemindersTestTags.ERROR_DISMISS_BUTTON,
                            )
                        },
                        onAllowExactTimingClick = onAllowExactTimingClick,
                        notificationPermissionBanner = {
                            NotificationPermissionBlockedBanner(
                                message = stringResource(R.string.reminders_notification_permission_blocked),
                                onOpenSettings = notificationPermissionGuard::openSettings,
                                bannerTestTag = RemindersTestTags.NOTIFICATION_PERMISSION_BANNER,
                                settingsButtonTestTag = RemindersTestTags.NOTIFICATION_PERMISSION_OPEN_SETTINGS_BUTTON,
                            )
                        },
                        onRetryFailedSmsPartsClick = onRetryFailedSmsPartsClick,
                        onEditOrCancelSmsClick = onEditOrCancelSmsClick,
                        suggestedHeader = {
                            Text(
                                text = suggestedHeader,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .semantics { heading() }
                                        .testTag(RemindersTestTags.SUGGESTED_SECTION_HEADER),
                            )
                        },
                        suggestedReminderCard = { suggestion ->
                            val cardFocusRequester = remember(suggestion.reminderId) { FocusRequester() }
                            val shouldRequestFocus = pendingDeepLinkFocusId == suggestion.reminderId
                            LaunchedEffect(shouldRequestFocus) {
                                if (shouldRequestFocus) {
                                    runCatching { cardFocusRequester.requestFocus() }
                                    if (pendingDeepLinkFocusId == suggestion.reminderId) {
                                        pendingDeepLinkFocusId = null
                                    }
                                }
                            }
                            SuggestedReminderCard(
                                item = suggestion,
                                onConfirmClick = {
                                    notificationPermissionGuard.requestPermission { _ ->
                                        onConfirmSuggestedReminderClick(suggestion.reminderId)
                                    }
                                },
                                onDismissClick = {
                                    onDismissSuggestedReminderClick(suggestion.reminderId)
                                    if (showImmediateActionSnackbars) {
                                        coroutineScope.launch {
                                            snackbarHostState.currentSnackbarData?.dismiss()
                                            val result =
                                                showAccessibleActionSnackbar(
                                                    snackbarHostState = snackbarHostState,
                                                    accessibilityManager = accessibilityManager,
                                                    message =
                                                        resources.getString(
                                                            R.string.reminders_dismissed_snackbar,
                                                            suggestion.title,
                                                        ),
                                                    actionLabel = undoActionLabel,
                                                )
                                            if (result == SnackbarResult.ActionPerformed) {
                                                onRestoreSuggestedReminderClick(suggestion.reminderId)
                                            }
                                        }
                                    }
                                },
                                onViewSmsClick =
                                    suggestion.sourceMessageId?.let { id ->
                                        { onOpenSourceSms("sms:$id") }
                                    },
                                modifier =
                                    Modifier
                                        .focusRequester(cardFocusRequester)
                                        .focusable(),
                            )
                        },
                        onOpenSourceSms = onOpenSourceSms,
                        autoPayLockedConfig =
                            AutoPayLockedConfig(
                                headerTitle = autoPayHeader,
                                onUnlockFinanceClick = {
                                    if (onUnlockFinanceClick != null) {
                                        onUnlockFinanceClick()
                                    } else {
                                        showAutoPayRecoveryGuidance = true
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(
                                                message = autoPayUnlockSnackbarMessage,
                                                duration = SnackbarDuration.Short,
                                            )
                                        }
                                    }
                                },
                                recoveryGuidance = recoveryGuidanceText,
                            ),
                        autoPayNoticeCard = { notice, onOpen ->
                            AutoPayNoticeCard(
                                item = notice,
                                onOpenSourceSms = onOpen,
                                hideBalances = state.shouldMaskBillAmounts,
                            )
                        },
                        unpaidBillsSummaryCard = {
                            UnpaidBillsSummaryCard(
                                unpaidBillsTotalPaise = state.unpaidBillsTotalPaise,
                                unpaidBillsCount = state.unpaidBillsCount,
                                overdueBillsCount = state.overdueBillsCount,
                                hideBalances = state.shouldMaskBillAmounts,
                            )
                        },
                        overdueBillsHeader = {
                            Text(
                                text = overdueBillsHeader,
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .semantics { heading() }
                                        .testTag(RemindersTestTags.OVERDUE_SECTION_HEADER),
                            )
                        },
                        activeReminderCard = { reminder -> renderActiveReminderCard(reminder) },
                        completedHeader = {
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                                itemVerticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = completedHeader,
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier =
                                        Modifier
                                            .semantics { heading() }
                                            .testTag(RemindersTestTags.COMPLETED_SECTION_HEADER),
                                )
                                TextButton(
                                    onClick = { showClearCompletedDialog = true },
                                    enabled = !state.isClearingCompleted,
                                    modifier =
                                        Modifier
                                            .heightIn(min = 48.dp)
                                            .testTag(RemindersTestTags.CLEAR_COMPLETED_BUTTON),
                                ) {
                                    Text(text = stringResource(R.string.reminders_clear_completed_action))
                                }
                            }
                        },
                        completedReminderCard = { completed ->
                            CompletedReminderCard(
                                item = completed,
                                hideBalances = state.shouldMaskBillAmounts,
                                onReopenClick = {
                                    onReopenReminderClick(completed.reminderId)
                                    if (showImmediateActionSnackbars) {
                                        coroutineScope.launch {
                                            snackbarHostState.showSnackbar(
                                                message =
                                                    resources.getString(
                                                        R.string.reminders_reopened_snackbar,
                                                        completed.title,
                                                    ),
                                                duration = SnackbarDuration.Short,
                                            )
                                        }
                                    }
                                },
                                onDeleteClick = { deletingReminderId = completed.reminderId },
                                onViewSmsClick =
                                    completed.sourceMessageId?.let { id ->
                                        { onOpenSourceSms("sms:$id") }
                                    },
                                onManagePaymentsClick =
                                    if (completed.reminderType == ReminderType.BILL &&
                                        (completed.payments.isNotEmpty() || completed.pastCycleGroups.isNotEmpty())
                                    ) {
                                        { paymentLedgerReminderId = completed.reminderId }
                                    } else {
                                        null
                                    },
                                onOpenPassbookTransaction = onOpenPassbookTransaction,
                            )
                        },
                        loadingState = {
                            AccessibleStatePlaceholder(
                                kind = AccessibleStatePlaceholderKind.Loading,
                                message = loadingLabel,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 8.dp)
                                        .testTag(RemindersTestTags.LOADING_STATE),
                            )
                        },
                        fullErrorState = {
                            AccessibleStatePlaceholder(
                                kind = AccessibleStatePlaceholderKind.Error,
                                title = errorStateTitle,
                                message = resolvedErrorMessage,
                                icon = Icons.Outlined.ErrorOutline,
                                titleIsHeading = true,
                                actionLabel = if (state.canRetryError) errorRetryLabel else null,
                                onActionClick = if (state.canRetryError) onRetryErrorClick else null,
                                actionTestTag = RemindersTestTags.ERROR_RETRY_BUTTON,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp)
                                        .testTag(RemindersTestTags.ERROR_STATE),
                            )
                        },
                        searchEmptyState = {
                            AccessibleStatePlaceholder(
                                kind = AccessibleStatePlaceholderKind.Empty,
                                title = searchEmptyTitle,
                                message = searchEmptyBody,
                                icon = Icons.Outlined.SearchOff,
                                titleIsHeading = true,
                                actionLabel = searchClearActionLabel,
                                onActionClick = { onSearchQueryChange("") },
                                actionTestTag = RemindersTestTags.SEARCH_EMPTY_CLEAR_BUTTON,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp)
                                        .testTag(RemindersTestTags.SEARCH_EMPTY_STATE),
                            )
                        },
                        filteredEmptyState = {
                            AccessibleStatePlaceholder(
                                kind = AccessibleStatePlaceholderKind.Empty,
                                title = filteredEmptyTitle,
                                message = filteredEmptyBody,
                                icon = Icons.Outlined.FilterListOff,
                                titleIsHeading = true,
                                actionLabel = filteredEmptyResetActionLabel,
                                onActionClick = { selectedFilterName = ReminderFilterCategory.ALL.name },
                                actionTestTag = RemindersTestTags.FILTER_EMPTY_RESET_BUTTON,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 16.dp)
                                        .testTag(RemindersTestTags.FILTER_EMPTY_STATE),
                            )
                        },
                    )
                if (selectedViewMode == RemindersViewMode.CALENDAR && calendarMonth != null) {
                    remindersCalendarFeedItems(
                        config =
                            RemindersCalendarFeedConfig(
                                feedConfig = feedConfig,
                                calendarMonth = calendarMonth,
                                suggestedIds = suggestedIds,
                                isAutoPayFilter = selectedFilter == ReminderFilterCategory.AUTOPAY,
                            ),
                        slots =
                            RemindersCalendarFeedSlots(
                                feedSlots = feedSlots,
                                calendarCard = {
                                    RemindersCalendarCard(
                                        calendarMonth = calendarMonth,
                                        onSelectDate = { date ->
                                            selectedCalendarDateIso =
                                                if (selectedCalendarDate == date) null else date.toString()
                                        },
                                        onNavigateMonth = { monthDelta ->
                                            val nextMonth =
                                                calendarMonth.displayedYearMonth.plusMonths(monthDelta.toLong())
                                            displayedYearMonthIso = nextMonth.toString()
                                            selectedCalendarDateIso = null
                                        },
                                        onJumpToToday = {
                                            displayedYearMonthIso = YearMonth.from(calendarMonth.today).toString()
                                            selectedCalendarDateIso = null
                                        },
                                    )
                                },
                                agendaHeader = {
                                    RemindersCalendarAgendaHeader(
                                        calendarMonth = calendarMonth,
                                        onClearSelectedDate = { selectedCalendarDateIso = null },
                                    )
                                },
                                emptyAgendaCard = {
                                    RemindersCalendarEmptyAgendaCard(
                                        calendarMonth = calendarMonth,
                                        onClearSelectedDate = { selectedCalendarDateIso = null },
                                        onCreateReminder = { showCreateSheet = true },
                                    )
                                },
                            ),
                    )
                } else {
                    remindersFeedItems(
                        config = feedConfig,
                        slots = feedSlots,
                    )
                }
            }
        }

        if (showCreateSheet) {
            val createInitialEventEpochMillis =
                remember(selectedViewMode, calendarMonth?.selectedDate) {
                    if (selectedViewMode == RemindersViewMode.CALENDAR) {
                        RemindersCalendarCalculator.defaultCreateEventEpochMillis(
                            selectedDate = calendarMonth?.selectedDate,
                            nowMillis = currentTimeMillisProvider(),
                            zoneId = zoneIdProvider(),
                        )
                    } else {
                        null
                    }
                }
            ReminderEditorBottomSheet(
                sheetTitle = stringResource(R.string.reminders_create_sheet_title),
                initialTitle = "",
                initialType = ReminderType.CUSTOM,
                initialEventEpochMillis = createInitialEventEpochMillis,
                initialRecurrenceRule = null,
                initialAlertOffsetsMillis = listOf(0L),
                initialProviderName = null,
                initialAmountPaise = null,
                isFinanceLocked = state.isFinanceLocked,
                hidePassbookBalances = state.hidePassbookBalances,
                nowProvider = currentTimeMillisProvider,
                zoneId = zoneIdProvider(),
                notificationPermissionGuard = notificationPermissionGuard,
                onDismiss = { showCreateSheet = false },
                onSave = { title, type, triggerMillis, recurrenceRule, alertOffsetsMillis, providerName, amountPaise ->
                    when {
                        onCreateReminderWithBillDetails != null ->
                            onCreateReminderWithBillDetails(
                                title,
                                type,
                                triggerMillis,
                                providerName,
                                recurrenceRule,
                                alertOffsetsMillis,
                                amountPaise,
                            )
                        onCreateReminderWithAlerts != null ->
                            onCreateReminderWithAlerts(
                                title,
                                type,
                                triggerMillis,
                                providerName,
                                recurrenceRule,
                                alertOffsetsMillis,
                            )
                        onCreateReminderWithRecurrence != null ->
                            onCreateReminderWithRecurrence(title, type, triggerMillis, providerName, recurrenceRule)
                        else -> onCreateReminder(title, type, triggerMillis, providerName)
                    }
                    showCreateSheet = false
                },
            )
        }

        editingReminder?.let { target ->
            val initialEditTimestamp =
                when {
                    target.triggerEpochMillis > target.eventEpochMillis -> target.triggerEpochMillis
                    target.eventEpochMillis > 0L -> target.eventEpochMillis
                    else -> target.triggerEpochMillis
                }
            ReminderEditorBottomSheet(
                sheetTitle = stringResource(R.string.reminders_edit_sheet_title),
                initialTitle = target.title,
                initialType = target.reminderType,
                initialEventEpochMillis = initialEditTimestamp,
                initialRecurrenceRule = target.recurrenceRule,
                initialAlertOffsetsMillis = target.alertOffsetsMillis,
                initialProviderName = target.providerName,
                initialAmountPaise = target.amountPaise,
                isFinanceLocked = state.isFinanceLocked,
                hidePassbookBalances = state.hidePassbookBalances,
                notificationPermissionGuard = notificationPermissionGuard,
                onDismiss = { editingReminderId = null },
                onSave = { title, type, triggerMillis, recurrenceRule, alertOffsetsMillis, providerName, amountPaise ->
                    when {
                        onEditReminderWithBillDetails != null ->
                            onEditReminderWithBillDetails(
                                target.reminderId,
                                title,
                                type,
                                triggerMillis,
                                recurrenceRule,
                                alertOffsetsMillis,
                                providerName,
                                amountPaise,
                            )
                        onEditReminderWithAlerts != null ->
                            onEditReminderWithAlerts(
                                target.reminderId,
                                title,
                                type,
                                triggerMillis,
                                recurrenceRule,
                                alertOffsetsMillis,
                            )
                        onEditReminderWithRecurrence != null ->
                            onEditReminderWithRecurrence(target.reminderId, title, type, triggerMillis, recurrenceRule)
                        else -> onEditReminderClick(target.reminderId, title, type, triggerMillis)
                    }
                    editingReminderId = null
                },
            )
        }

        deletingReminder?.let { target ->
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.reminders_delete_confirm_title),
                impactSummary = stringResource(R.string.reminders_delete_confirm_body, target.title),
                confirmLabel = stringResource(R.string.reminders_delete_confirm_cta),
                cancelLabel = stringResource(R.string.reminders_delete_cancel_cta),
                dialogTestTag = RemindersTestTags.DELETE_CONFIRM_DIALOG,
                confirmTestTag = RemindersTestTags.DELETE_CONFIRM_BUTTON,
                dismissTestTag = RemindersTestTags.DELETE_DISMISS_BUTTON,
                onDismiss = { deletingReminderId = null },
                onConfirm = {
                    deletingReminderId = null
                    onDeleteReminderClick(target.reminderId)
                    if (showImmediateActionSnackbars) {
                        coroutineScope.launch {
                            snackbarHostState.showSnackbar(
                                message = resources.getString(R.string.reminders_deleted_snackbar, target.title),
                                duration = SnackbarDuration.Short,
                            )
                        }
                    }
                },
            )
        }

        if (showClearCompletedDialog && state.completedReminders.isNotEmpty()) {
            val completedCount = state.completedReminders.size
            DestructiveActionConfirmDialog(
                title = stringResource(R.string.reminders_clear_completed_confirm_title),
                impactSummary =
                    pluralStringResource(
                        R.plurals.reminders_clear_completed_confirm_body,
                        completedCount,
                        completedCount,
                    ),
                confirmLabel = stringResource(R.string.reminders_clear_completed_confirm_cta),
                cancelLabel = stringResource(R.string.reminders_clear_completed_cancel_cta),
                dialogTestTag = RemindersTestTags.CLEAR_COMPLETED_CONFIRM_DIALOG,
                confirmTestTag = RemindersTestTags.CLEAR_COMPLETED_CONFIRM_BUTTON,
                dismissTestTag = RemindersTestTags.CLEAR_COMPLETED_DISMISS_BUTTON,
                onDismiss = { showClearCompletedDialog = false },
                onConfirm = {
                    showClearCompletedDialog = false
                    onClearCompletedRemindersClick()
                },
            )
        }

        val activePaymentLedgerReminderId = paymentLedgerReminder?.reminderId
        DisposableEffect(activePaymentLedgerReminderId) {
            if (activePaymentLedgerReminderId != null) {
                onBillPaymentLedgerDialogOpened(activePaymentLedgerReminderId)
            }
            onDispose {
                if (activePaymentLedgerReminderId != null) {
                    onBillPaymentLedgerDialogClosed()
                }
            }
        }

        paymentLedgerReminder?.let { target ->
            val paymentErrorMessage =
                state.billPaymentErrorMessageRes
                    ?.takeIf { state.billPaymentErrorReminderId == target.reminderId }
                    ?.let { stringResource(it) }
            val confirmationNoticeMessage =
                state.billPaymentConfirmationMessageRes
                    ?.takeIf { state.billPaymentConfirmationReminderId == target.reminderId }
                    ?.let { stringResource(it) }
            val settlementNoticeMessage =
                state.billPaymentSettlementNextDueDate
                    ?.takeIf { state.billPaymentSettlementReminderId == target.reminderId }
                    ?.let { nextDue ->
                        stringResource(R.string.reminder_bill_payment_cycle_settled_format, nextDue)
                    }
            BillPaymentLedgerDialog(
                item = target,
                onLogPayment = { amountPaise, note ->
                    onLogPartialPaymentClick(target.reminderId, amountPaise, note)
                },
                onLogPaymentWithTransaction = { amountPaise, note, linkedTransactionId ->
                    if (onLogPartialPaymentWithTransactionClick != null) {
                        onLogPartialPaymentWithTransactionClick(
                            target.reminderId,
                            amountPaise,
                            note,
                            linkedTransactionId,
                        )
                    } else {
                        onLogPartialPaymentClick(target.reminderId, amountPaise, note)
                    }
                },
                onDeletePayment = onDeleteBillPaymentClick,
                onDismiss = {
                    onClearBillPaymentFeedback()
                    paymentLedgerReminderId = null
                },
                isSavingPayment = state.savingBillPaymentReminderId == target.reminderId,
                paymentSaveSuccessToken = state.billPaymentSaveSuccessToken,
                paymentErrorMessage = paymentErrorMessage,
                confirmationNoticeMessage = confirmationNoticeMessage,
                settlementNoticeMessage = settlementNoticeMessage,
                onClearPaymentFeedback = onClearBillPaymentFeedback,
                isFinanceLocked = state.isFinanceLocked,
                hidePassbookBalances = state.hidePassbookBalances,
                passbookDebitCandidates = state.passbookDebitCandidates,
                onUnlockFinanceClick = onUnlockFinanceClick,
                onOpenPassbookTransaction =
                    onOpenPassbookTransaction?.let { openPassbook ->
                        { transactionId ->
                            onClearBillPaymentFeedback()
                            paymentLedgerReminderId = null
                            openPassbook(transactionId)
                        }
                    },
            )
        }

        snoozingReminder?.let { target ->
            SnoozeDurationBottomSheet(
                reminderTitle = target.title,
                onDismiss = { snoozingReminderId = null },
                onSelectSnooze = { durationMillis, summaryLabel ->
                    val useStagedSnooze = onStageReminderSnoozeClick != null
                    if (useStagedSnooze) {
                        onStageReminderSnoozeClick(target.reminderId, durationMillis)
                    } else if (onSnoozeReminderWithLabel != null) {
                        onSnoozeReminderWithLabel(target.reminderId, durationMillis, summaryLabel)
                    } else if (onSnoozeReminderWithDuration != null) {
                        onSnoozeReminderWithDuration(target.reminderId, durationMillis)
                    } else {
                        onSnoozeReminderClick(target.reminderId)
                    }
                    snoozingReminderId = null
                    if (useStagedSnooze) {
                        coroutineScope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val message = resources.getString(R.string.reminders_snoozed_snackbar, target.title, summaryLabel)
                            val result =
                                showAccessibleActionSnackbar(
                                    snackbarHostState = snackbarHostState,
                                    accessibilityManager = accessibilityManager,
                                    message = message,
                                    actionLabel = undoActionLabel,
                                )
                            when (result) {
                                SnackbarResult.ActionPerformed -> {
                                    onCancelStagedReminderSnoozeClick?.invoke(target.reminderId)
                                }
                                SnackbarResult.Dismissed -> {
                                    onCommitStagedReminderSnoozeClick?.invoke(target.reminderId)
                                }
                            }
                        }
                    } else if (showImmediateActionSnackbars) {
                        coroutineScope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val message = resources.getString(R.string.reminders_snoozed_snackbar, target.title, summaryLabel)
                            snackbarHostState.showSnackbar(
                                message = message,
                                duration = SnackbarDuration.Short,
                            )
                        }
                    }
                },
            )
        }
    }
}

@Composable
internal fun rememberRemindersCalendarMonth(
    selectedViewMode: RemindersViewMode,
    filteredActive: List<ReminderCardUiModel>,
    filteredSuggested: List<ReminderCardUiModel>,
    completedReminders: List<ReminderCardUiModel>,
    isCompletedFilter: Boolean,
    displayedYearMonth: YearMonth?,
    selectedCalendarDate: LocalDate?,
    currentTimeMillisProvider: () -> Long,
    zoneIdProvider: () -> ZoneId,
    locale: Locale = LocalLocale.current.platformLocale,
    buildCalendarMonth: (
        reminders: List<ReminderCardUiModel>,
        displayedYearMonth: YearMonth?,
        selectedDate: LocalDate?,
        referenceTimeMillis: Long,
        zoneId: ZoneId,
        locale: Locale,
    ) -> RemindersCalendarMonth = RemindersCalendarCalculator::buildCalendarMonth,
): RemindersCalendarMonth? {
    if (selectedViewMode != RemindersViewMode.CALENDAR) {
        return null
    }
    val calendarZoneId = zoneIdProvider()
    val calendarReferenceTimeMillis = currentTimeMillisProvider()
    val calendarToday =
        RemindersCalendarCalculator.localDateOf(
            epochMillis = calendarReferenceTimeMillis,
            zoneId = calendarZoneId,
        )
    val calendarReminders =
        remember(filteredActive, filteredSuggested, completedReminders, isCompletedFilter) {
            RemindersCalendarCalculator.collectCalendarReminders(
                activeReminders = filteredActive,
                suggestedReminders = filteredSuggested,
                completedReminders = completedReminders,
                isCompletedFilter = isCompletedFilter,
            )
        }
    return remember(
        calendarReminders,
        displayedYearMonth,
        selectedCalendarDate,
        calendarToday,
        calendarZoneId,
        locale,
    ) {
        buildCalendarMonth(
            calendarReminders,
            displayedYearMonth,
            selectedCalendarDate,
            calendarReferenceTimeMillis,
            calendarZoneId,
            locale,
        )
    }
}

@Composable
private fun RemindersSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    PrivateSmsSearchField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.reminders_search_label),
        placeholder = stringResource(R.string.reminders_search_placeholder),
        clearButtonContentDescription = stringResource(R.string.reminders_search_clear_cd),
        clearButtonTestTag = RemindersTestTags.SEARCH_CLEAR_BUTTON,
        onClear = { onQueryChange("") },
        shape = CircleShape,
        singleLineLabelAndPlaceholder = true,
        colors =
            OutlinedTextFieldDefaults.colors(
                focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                unfocusedBorderColor = extendedColors.controlBorder,
                focusedBorderColor = MaterialTheme.colorScheme.primary,
            ),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 52.dp)
                .testTag(RemindersTestTags.SEARCH_INPUT),
    )
}

@Composable
private fun RemindersTopBar(onOpenSchedulerClick: () -> Unit) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val stackHeader = fontScale >= 1.5f || maxWidth < 340.dp
        val openSchedulerCd = stringResource(R.string.reminders_open_scheduler_cd)
        if (stackHeader) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.reminders_title),
                    style =
                        MaterialTheme.typography.titleLarge.copy(
                            fontSize = 20.sp,
                            lineHeight = 26.sp,
                            fontWeight = FontWeight.Bold,
                        ),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .padding(start = 4.dp)
                            .semantics { heading() },
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    PrivateSmsAccentTextButton(
                        onClick = onOpenSchedulerClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier =
                            Modifier
                                .testTag("reminders_open_scheduler_button")
                                .semantics {
                                    contentDescription = openSchedulerCd
                                },
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_scheduled_sms_button),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    OfflinePrivateBadge()
                }
            }
        } else {
            val labelMaxLines = adaptiveMaxLines(standardMaxLines = 1, availableWidth = maxWidth)
            val labelOverflow = adaptiveTextOverflow(availableWidth = maxWidth)
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f, fill = false),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = stringResource(R.string.reminders_title),
                        style =
                            MaterialTheme.typography.titleLarge.copy(
                                fontSize = 20.sp,
                                lineHeight = 26.sp,
                                fontWeight = FontWeight.Bold,
                            ),
                        maxLines = labelMaxLines,
                        overflow = labelOverflow,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier =
                            Modifier
                                .padding(start = 4.dp)
                                .semantics { heading() },
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PrivateSmsAccentTextButton(
                        onClick = onOpenSchedulerClick,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier =
                            Modifier
                                .testTag("reminders_open_scheduler_button")
                                .semantics {
                                    contentDescription = openSchedulerCd
                                },
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_scheduled_sms_button),
                            maxLines = labelMaxLines,
                            overflow = labelOverflow,
                            style = MaterialTheme.typography.labelMedium,
                        )
                    }
                    OfflinePrivateBadge()
                }
            }
        }
    }
}

private val COMPACT_PRIMARY_FILTER_CATEGORIES =
    listOf(
        ReminderFilterCategory.ALL,
        ReminderFilterCategory.BILLS,
        ReminderFilterCategory.DELIVERIES,
    )

internal fun compactReminderFilterCategories(selectedFilter: ReminderFilterCategory): List<ReminderFilterCategory> =
    if (selectedFilter in COMPACT_PRIMARY_FILTER_CATEGORIES) {
        COMPACT_PRIMARY_FILTER_CATEGORIES
    } else {
        listOf(
            ReminderFilterCategory.ALL,
            ReminderFilterCategory.BILLS,
            selectedFilter,
        )
    }

@Composable
private fun ReminderCategoryFilterRow(
    selectedFilter: ReminderFilterCategory,
    onSelectFilter: (ReminderFilterCategory) -> Unit,
) {
    var showAllFiltersSheet by rememberSaveable { mutableStateOf(false) }
    val visibleCategories = remember(selectedFilter) { compactReminderFilterCategories(selectedFilter) }
    val moreFiltersLabel = stringResource(R.string.reminders_filter_more)
    val moreFiltersCd = stringResource(R.string.reminders_filter_more_cd)
    val chipColors =
        FilterChipDefaults.filterChipColors(
            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
            selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
            selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
            containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
            labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
        )

    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.FILTER_CHIPS_ROW),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            modifier = Modifier.selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            visibleCategories.forEach { category ->
                val isSelected = selectedFilter == category
                PrivateSmsFilterChip(
                    selected = isSelected,
                    onClick = { onSelectFilter(category) },
                    label = {
                        Text(
                            text = stringResource(category.labelRes),
                            style = MaterialTheme.typography.labelMedium,
                        )
                    },
                    role = Role.RadioButton,
                    shape = CircleShape,
                    colors = chipColors,
                    modifier = Modifier.testTag("reminders_filter_${category.name}"),
                )
            }
        }
        PrivateSmsActionChip(
            onClick = { showAllFiltersSheet = true },
            label = {
                Text(
                    text = moreFiltersLabel,
                    style = MaterialTheme.typography.labelMedium,
                )
            },
            shape = CircleShape,
            colors =
                AssistChipDefaults.assistChipColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                    labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            modifier =
                Modifier
                    .testTag(RemindersTestTags.FILTER_MORE_BUTTON)
                    .semantics {
                        contentDescription = moreFiltersCd
                    },
        )
    }

    if (showAllFiltersSheet) {
        ReminderCategoryFilterBottomSheet(
            selectedFilter = selectedFilter,
            onSelectFilter = { category ->
                onSelectFilter(category)
                showAllFiltersSheet = false
            },
            onDismiss = { showAllFiltersSheet = false },
        )
    }
}

@Composable
private fun ReminderCategoryFilterBottomSheet(
    selectedFilter: ReminderFilterCategory,
    onSelectFilter: (ReminderFilterCategory) -> Unit,
    onDismiss: () -> Unit,
) {
    val sheetTitle = stringResource(R.string.reminders_filter_sheet_title)
    val closeCd = stringResource(R.string.reminder_sheet_close_cd_format, sheetTitle)
    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = RemindersTestTags.FILTER_SHEET,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = {
                    Text(
                        text = sheetTitle,
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                },
                trailingContent = {
                    IconButton(
                        onClick = onDismiss,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(RemindersTestTags.FILTER_SHEET_CLOSE_BUTTON)
                                .semantics {
                                    contentDescription = closeCd
                                },
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Close,
                            contentDescription = null,
                        )
                    }
                },
            )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
            ) {
                ReminderFilterCategory.entries.forEach { category ->
                    val isSelected = selectedFilter == category
                    RadioChip(
                        selected = isSelected,
                        onClick = { onSelectFilter(category) },
                        label = {
                            Text(
                                text = stringResource(category.labelRes),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        },
                        shape = CircleShape,
                        colors =
                            FilterChipDefaults.filterChipColors(
                                selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                selectedLabelColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ),
                        modifier = Modifier.testTag(RemindersTestTags.filterSheetOption(category)),
                    )
                }
            }
        }
    }
}

@Composable
private fun SuggestedReminderCard(
    item: ReminderCardUiModel,
    onConfirmClick: () -> Unit,
    onDismissClick: () -> Unit,
    onViewSmsClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("suggested_reminder_card_${item.reminderId}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = reminderIconFor(item),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = resolveReminderSubtitle(item),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    item.deliveryStatusDisplay?.let { statusDisplay ->
                        DeliveryStatusPill(
                            display = statusDisplay,
                            modifier = Modifier.testTag(RemindersTestTags.deliveryStatusBadge(item.reminderId)),
                        )
                    }
                }
            }

            HorizontalDivider(color = LocalPrivateSmsExtendedColors.current.controlBorder)

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    if (onViewSmsClick != null) Arrangement.SpaceBetween else Arrangement.End,
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (onViewSmsClick != null) {
                    TextButton(
                        onClick = onViewSmsClick,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("suggested_view_sms_${item.reminderId}"),
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_view_sms_action),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedButton(
                        onClick = onDismissClick,
                        shape = CircleShape,
                        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("suggested_dismiss_${item.reminderId}"),
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_dismiss_action),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    PrivateSmsTonalButton(
                        onClick = onConfirmClick,
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 6.dp),
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag("suggested_confirm_${item.reminderId}"),
                    ) {
                        Text(
                            text = stringResource(R.string.reminders_confirm_action),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}

private val AUTO_PAY_CARD_MIN_INLINE_WIDTH = AdaptiveLayoutDefaults.REFLOW_MIN_WIDTH - 64.dp

@Composable
private fun AutoPayNoticeCard(
    item: SmartReminderItem,
    onOpenSourceSms: () -> Unit,
    modifier: Modifier = Modifier,
    hideBalances: Boolean = false,
) {
    val (badgeBg, badgeFg, badgeLabel) =
        when (item.state) {
            ReminderLifecycleState.ACTIVE ->
                Triple(
                    MaterialTheme.colorScheme.tertiaryContainer,
                    MaterialTheme.colorScheme.onTertiaryContainer,
                    stringResource(R.string.reminders_autopay_status_upcoming),
                )
            ReminderLifecycleState.COMPLETED ->
                Triple(
                    MaterialTheme.colorScheme.secondaryContainer,
                    MaterialTheme.colorScheme.onSecondaryContainer,
                    stringResource(R.string.reminders_autopay_status_settled),
                )
            ReminderLifecycleState.EXPIRED ->
                Triple(
                    MaterialTheme.colorScheme.surfaceContainer,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    stringResource(R.string.reminders_autopay_status_expired),
                )
            ReminderLifecycleState.DISMISSED ->
                Triple(
                    MaterialTheme.colorScheme.surfaceContainer,
                    MaterialTheme.colorScheme.onSurfaceVariant,
                    stringResource(R.string.reminders_autopay_status_dismissed),
                )
        }

    val openSourceSmsLabel = stringResource(R.string.reminders_open_source_sms_action)
    val formattedDueDate =
        remember(item.dueAtEpochMillis) {
            SmsDateFormatter.formatDayMonth(item.dueAtEpochMillis)
        }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(
                    role = Role.Button,
                    onClickLabel = openSourceSmsLabel,
                    onClick = onOpenSourceSms,
                ).testTag("autopay_notice_${item.reminderId}"),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
        ) {
            val reflow =
                shouldReflowAdaptiveLayout(
                    maxWidth = maxWidth,
                    fontScale = LocalDensity.current.fontScale,
                    minWidthForInline = AUTO_PAY_CARD_MIN_INLINE_WIDTH,
                )
            val metadataContent: @Composable (Modifier) -> Unit = { columnModifier ->
                Column(
                    modifier = columnModifier,
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.title,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text =
                            stringResource(
                                R.string.reminders_autopay_provider_schedule,
                                item.provider,
                                formattedDueDate,
                            ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    item.umnOrMandateRef?.let { umn ->
                        Text(
                            text = stringResource(R.string.reminders_autopay_mandate_source, umn),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = badgeBg,
                    ) {
                        Text(
                            text = badgeLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = badgeFg,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
            }
            val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
            val amountDisplay =
                InrCurrencyFormatter.formatMaskedAmountDisplay(
                    paise = item.amountPaise,
                    hideBalances = hideBalances,
                    hiddenAmountLabel = hiddenAmountLabel,
                )
            val amountContent: @Composable () -> Unit = {
                Text(
                    text = amountDisplay.visualText,
                    style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        if (hideBalances) {
                            Modifier.semantics { contentDescription = amountDisplay.spokenText }
                        } else {
                            Modifier
                        },
                )
            }
            if (reflow) {
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.Top,
                ) {
                    metadataContent(Modifier)
                    amountContent()
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top,
                ) {
                    metadataContent(Modifier.weight(1f))
                    amountContent()
                }
            }
        }
    }
}

@Composable
private fun CompletedReminderCard(
    item: ReminderCardUiModel,
    onReopenClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onViewSmsClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
    hideBalances: Boolean = false,
    onManagePaymentsClick: (() -> Unit)? = null,
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
) {
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("completed_reminder_card_${item.reminderId}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.padding(top = 2.dp).size(22.dp),
                )
                ReminderCardHeader(
                    item = item,
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(
                        text = resolveReminderScheduleSummary(item),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    if (item.isAutoCompletedViaPassbook) {
                        val matchedTxnId = item.matchedTransactionId?.takeIf { it.isNotBlank() }
                        val openPassbookCd =
                            stringResource(R.string.reminders_open_passbook_transaction_cd, item.title)
                        val badgeTag = RemindersTestTags.completedPassbookProvenanceBadge(item.reminderId)
                        if (matchedTxnId != null && onOpenPassbookTransaction != null) {
                            PrivateSmsInteractiveTonalSurface(
                                onClick = { onOpenPassbookTransaction(matchedTxnId) },
                                shape = MaterialTheme.shapes.small,
                                modifier =
                                    Modifier
                                        .padding(top = 2.dp)
                                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                        .semantics(mergeDescendants = true) {
                                            contentDescription = openPassbookCd
                                        }.testTag(badgeTag),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(
                                        text = stringResource(R.string.reminders_passbook_provenance_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    )
                                    Icon(
                                        imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                        } else {
                            Surface(
                                shape = MaterialTheme.shapes.small,
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                modifier =
                                    Modifier
                                        .padding(top = 2.dp)
                                        .semantics { liveRegion = LiveRegionMode.Polite }
                                        .testTag(badgeTag),
                            ) {
                                Text(
                                    text = stringResource(R.string.reminders_passbook_provenance_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSecondaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                )
                            }
                        }
                    }
                }
                CompletedReminderOverflowMenu(
                    item = item,
                    onViewSmsClick = onViewSmsClick,
                    onManagePaymentsClick = onManagePaymentsClick,
                    onDeleteClick = onDeleteClick,
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(
                    onClick = onReopenClick,
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("completed_reopen_${item.reminderId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Replay,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = stringResource(R.string.reminders_reopen_action),
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun CompletedReminderOverflowMenu(
    item: ReminderCardUiModel,
    onViewSmsClick: (() -> Unit)?,
    onManagePaymentsClick: (() -> Unit)?,
    onDeleteClick: () -> Unit,
) {
    ReminderOverflowMenuScaffold(
        item = item,
        triggerTestTag = "completed_more_${item.reminderId}",
        menuTestTag = "completed_more_menu_${item.reminderId}",
    ) { dismiss ->
        if (onManagePaymentsClick != null) {
            val totalRecordedPayments = item.payments.size + item.pastCycleGroups.sumOf { it.payments.size }
            ReminderOverflowMenuItem(
                label = stringResource(R.string.reminder_bill_payment_history_count_action, totalRecordedPayments),
                icon = Icons.Outlined.Payments,
                testTag = RemindersTestTags.logPaymentAction(item.reminderId),
                onDismiss = dismiss,
                onClick = onManagePaymentsClick,
            )
            HorizontalDivider()
        }
        if (onViewSmsClick != null) {
            ReminderOverflowMenuItem(
                label = stringResource(R.string.reminders_view_sms_action),
                icon = Icons.Outlined.Forum,
                testTag = "completed_view_sms_${item.reminderId}",
                onDismiss = dismiss,
                onClick = onViewSmsClick,
            )
            HorizontalDivider()
        }
        ReminderOverflowMenuItem(
            label = stringResource(R.string.reminders_delete_action),
            icon = Icons.Outlined.DeleteOutline,
            testTag = "completed_delete_${item.reminderId}",
            isDestructive = true,
            onDismiss = dismiss,
            onClick = onDeleteClick,
        )
    }
}

@Composable
private fun ReminderCardHeader(
    item: ReminderCardUiModel,
    modifier: Modifier = Modifier,
    hideBalances: Boolean = false,
    scheduleContent: @Composable ColumnScope.() -> Unit,
) {
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top,
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.weight(1f),
            )
            item.amountPaise?.let { totalPaise ->
                val displayedPaise =
                    if (!item.isCompleted && item.reminderType == ReminderType.BILL && item.paidAmountPaise > 0L) {
                        item.remainingAmountPaise ?: totalPaise
                    } else {
                        totalPaise
                    }
                val amountDisplay =
                    InrCurrencyFormatter.formatMaskedAmountDisplay(
                        paise = displayedPaise,
                        hideBalances = hideBalances,
                        hiddenAmountLabel = hiddenAmountLabel,
                    )
                Text(
                    text = amountDisplay.visualText,
                    style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .padding(start = 8.dp)
                            .let { base ->
                                if (hideBalances) {
                                    base.semantics { contentDescription = amountDisplay.spokenText }
                                } else {
                                    base
                                }
                            },
                )
            }
        }
        Text(
            text = resolveReminderSubtitle(item),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (!item.isCompleted && item.reminderType == ReminderType.BILL && item.paidAmountPaise > 0L) {
            ReminderCardPaymentProgress(
                item = item,
                hideBalances = hideBalances,
                hiddenAmountLabel = hiddenAmountLabel,
            )
        }
        scheduleContent()
    }
}

@Composable
private fun ReminderCardPaymentProgress(
    item: ReminderCardUiModel,
    hideBalances: Boolean,
    hiddenAmountLabel: String,
) {
    val totalPaise = item.amountPaise
    val paidDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = item.paidAmountPaise,
            hideBalances = hideBalances,
            hiddenAmountLabel = hiddenAmountLabel,
        )
    val (progressVisual, progressSpoken) =
        if (totalPaise != null && totalPaise > 0L) {
            val totalDisplay =
                InrCurrencyFormatter.formatMaskedAmountDisplay(
                    paise = totalPaise,
                    hideBalances = hideBalances,
                    hiddenAmountLabel = hiddenAmountLabel,
                )
            stringResource(
                R.string.reminder_bill_payment_progress_with_total,
                paidDisplay.visualText,
                totalDisplay.visualText,
            ) to
                stringResource(
                    R.string.reminder_bill_payment_progress_with_total,
                    paidDisplay.spokenText,
                    totalDisplay.spokenText,
                )
        } else {
            stringResource(
                R.string.reminder_bill_payment_summary_paid_only,
                paidDisplay.visualText,
            ) to
                stringResource(
                    R.string.reminder_bill_payment_summary_paid_only,
                    paidDisplay.spokenText,
                )
        }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.billPaymentProgress(item.reminderId)),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Text(
            text = progressVisual,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.primary,
            modifier =
                if (progressSpoken != progressVisual) {
                    Modifier.semantics { contentDescription = progressSpoken }
                } else {
                    Modifier
                },
        )
        if (totalPaise != null && totalPaise > 0L) {
            val fraction = (item.paidAmountPaise.toFloat() / totalPaise.toFloat()).coerceIn(0f, 1f)
            val progressPercent = (fraction * 100f).roundToInt().coerceIn(0, 100)
            AccessibleProgressIndicator(
                contentDescription =
                    stringResource(
                        R.string.reminder_bill_payment_progress_cd_format,
                        progressPercent,
                    ),
                progress = { fraction },
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

@Composable
internal fun UnpaidBillsSummaryCard(
    unpaidBillsTotalPaise: Long,
    unpaidBillsCount: Int,
    overdueBillsCount: Int,
    modifier: Modifier = Modifier,
    hideBalances: Boolean = false,
) {
    val unpaidBillsCountLabel =
        pluralStringResource(
            id = R.plurals.reminders_unpaid_bills_count,
            count = unpaidBillsCount,
            unpaidBillsCount,
        )
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.UNPAID_BILLS_SUMMARY_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.controlBorder,
            ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ReceiptLong,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.reminders_unpaid_bills_summary_title),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (unpaidBillsTotalPaise > 0L) {
                        val totalDisplay =
                            InrCurrencyFormatter.formatMaskedAmountDisplay(
                                paise = unpaidBillsTotalPaise,
                                hideBalances = hideBalances,
                                hiddenAmountLabel = hiddenAmountLabel,
                            )
                        Text(
                            text = totalDisplay.visualText,
                            style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier =
                                if (hideBalances) {
                                    Modifier.semantics { contentDescription = totalDisplay.spokenText }
                                } else {
                                    Modifier
                                },
                        )
                    } else {
                        Text(
                            text = unpaidBillsCountLabel,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text =
                        if (unpaidBillsTotalPaise > 0L) {
                            unpaidBillsCountLabel
                        } else {
                            stringResource(R.string.reminders_unpaid_bills_no_amount)
                        },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (overdueBillsCount > 0) {
                    OverdueStatusPill(
                        text =
                            pluralStringResource(
                                id = R.plurals.reminders_overdue_bills_count,
                                count = overdueBillsCount,
                                overdueBillsCount,
                            ),
                    )
                }
            }
        }
    }
}

@Composable
private fun DeliveryStatusPill(
    display: DeliveryStatusDisplay,
    modifier: Modifier = Modifier,
) {
    val label =
        when (display) {
            DeliveryStatusDisplay.OutForDelivery ->
                stringResource(R.string.reminders_delivery_status_out_for_delivery)
            DeliveryStatusDisplay.ArrivingToday ->
                stringResource(R.string.reminders_delivery_status_arriving_today)
            DeliveryStatusDisplay.ArrivingTomorrow ->
                stringResource(R.string.reminders_delivery_status_arriving_tomorrow)
            is DeliveryStatusDisplay.ExpectedDate ->
                stringResource(R.string.reminders_delivery_status_expected_date, display.formattedDate)
            DeliveryStatusDisplay.Delivered ->
                stringResource(R.string.reminders_completed_delivered)
        }
    val (containerColor, contentColor) =
        when (display) {
            DeliveryStatusDisplay.OutForDelivery ->
                MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
            DeliveryStatusDisplay.ArrivingToday,
            DeliveryStatusDisplay.ArrivingTomorrow,
            is DeliveryStatusDisplay.ExpectedDate,
            DeliveryStatusDisplay.Delivered,
            ->
                MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurfaceVariant
        }
    Surface(
        shape = CircleShape,
        color = containerColor,
        modifier = modifier,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun OverdueStatusPill(
    text: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        shape = CircleShape,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onErrorContainer,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = text,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun ReminderDetailCard(
    item: ReminderCardUiModel,
    onMarkDoneClick: () -> Unit,
    onSnoozeClick: () -> Unit,
    onEditClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onViewSmsClick: (() -> Unit)?,
    onAddToCalendarClick: () -> Unit,
    onShareBillClick: () -> Unit,
    onManagePaymentsClick: () -> Unit,
    onSmartAssistClick: (SmartAssistAction) -> Unit,
    onCopyCodeClick: (CopyableReferenceCode) -> Unit,
    modifier: Modifier = Modifier,
    hideBalances: Boolean = false,
) {
    val copyableCode =
        remember(item.reminderType, item.title, item.providerName, item.referenceCode) {
            ReminderCategoryAssistSupport.extractCopyableCode(
                reminderType = item.reminderType,
                title = item.title,
                providerName = item.providerName,
                referenceCode = item.referenceCode,
            )
        }
    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("reminder_card_${item.reminderId}"),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border =
            BorderStroke(
                width = 1.dp,
                color = LocalPrivateSmsExtendedColors.current.controlBorder,
            ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = reminderIconFor(item),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                }
                ReminderCardHeader(
                    item = item,
                    hideBalances = hideBalances,
                    modifier = Modifier.weight(1f),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Alarm,
                            contentDescription = null,
                            tint = LocalPrivateSmsExtendedColors.current.accentForeground,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = resolveReminderScheduleSummary(item),
                            style = MaterialTheme.typography.labelMedium,
                            color = LocalPrivateSmsExtendedColors.current.accentForeground,
                        )
                    }
                }
                ReminderOverflowMenu(
                    item = item,
                    onEditClick = onEditClick,
                    onViewSmsClick = onViewSmsClick,
                    onAddToCalendarClick = onAddToCalendarClick,
                    onShareBillClick = onShareBillClick,
                    onManagePaymentsClick = onManagePaymentsClick,
                    onSmartAssistClick = onSmartAssistClick,
                    onDeleteClick = onDeleteClick,
                )
            }

            val repeatBadgeText = item.repeatLabelRes?.let { stringResource(it) } ?: item.repeatLabel
            if (item.isOverdue || item.deliveryStatusDisplay != null || !repeatBadgeText.isNullOrBlank()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    if (item.isOverdue) {
                        OverdueStatusPill(
                            text = stringResource(R.string.reminders_overdue_badge),
                            modifier = Modifier.testTag(RemindersTestTags.overdueBadge(item.reminderId)),
                        )
                    }
                    item.deliveryStatusDisplay?.let { statusDisplay ->
                        DeliveryStatusPill(
                            display = statusDisplay,
                            modifier = Modifier.testTag(RemindersTestTags.deliveryStatusBadge(item.reminderId)),
                        )
                    }
                    if (!repeatBadgeText.isNullOrBlank()) {
                        Surface(
                            shape = CircleShape,
                            color = MaterialTheme.colorScheme.tertiaryContainer,
                            modifier = Modifier.testTag("reminder_repeat_badge_${item.reminderId}"),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Repeat,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onTertiaryContainer,
                                    modifier = Modifier.size(14.dp),
                                )
                                Text(
                                    text = repeatBadgeText,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                                )
                            }
                        }
                    }
                }
            }

            if (copyableCode != null) {
                val (copyLabelRes, copyCdRes) = copyCodeStringResources(copyableCode.kind)
                val copyLabel = stringResource(copyLabelRes, copyableCode.code)
                val copyCd = stringResource(copyCdRes, copyableCode.code)
                val copyTag =
                    if (copyableCode.kind == CopyableCodeKind.PNR) {
                        RemindersTestTags.copyPnrButton(item.reminderId)
                    } else {
                        RemindersTestTags.copyCodeButton(item.reminderId)
                    }
                OutlinedButton(
                    onClick = { onCopyCodeClick(copyableCode) },
                    shape = CircleShape,
                    border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(copyTag)
                            .semantics {
                                contentDescription = copyCd
                            },
                ) {
                    Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = copyLabel,
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }

            if (item.hydratedFromDirectBoot) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = stringResource(R.string.reminders_direct_boot_badge),
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            ReminderContextualActionsRow(
                item = item,
                onSmartAssistClick = onSmartAssistClick,
                onManagePaymentsClick = onManagePaymentsClick,
            )

            HorizontalDivider(color = LocalPrivateSmsExtendedColors.current.controlBorder)

            ReminderActionFooter(
                item = item,
                onMarkDoneClick = onMarkDoneClick,
                onSnoozeClick = onSnoozeClick,
            )
        }
    }
}

@Composable
private fun ReminderContextualActionsRow(
    item: ReminderCardUiModel,
    onSmartAssistClick: (SmartAssistAction) -> Unit,
    onManagePaymentsClick: () -> Unit,
) {
    val primarySmartAssist = item.smartAssistActions.firstOrNull()
    val showInlineBillPayment = item.reminderType == ReminderType.BILL
    if (primarySmartAssist == null && !showInlineBillPayment) return
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        if (primarySmartAssist != null) {
            val smartAssistLabel =
                primarySmartAssist.labelRes?.let { stringResource(it) } ?: primarySmartAssist.label
            OutlinedButton(
                onClick = { onSmartAssistClick(primarySmartAssist) },
                shape = CircleShape,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("smart_assist_${primarySmartAssist.id}_${item.reminderId}")
                        .accessibleLabelWithContext(
                            visibleLabel = smartAssistLabel,
                            supplementalContext = item.title,
                        ),
            ) {
                Text(
                    text = smartAssistLabel,
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
        if (showInlineBillPayment) {
            val paymentActionLabel = resolveActiveBillPaymentActionLabel(item)
            OutlinedButton(
                onClick = onManagePaymentsClick,
                shape = CircleShape,
                border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(RemindersTestTags.inlineLogPaymentAction(item.reminderId))
                        .accessibleLabelWithContext(
                            visibleLabel = paymentActionLabel,
                            supplementalContext = item.title,
                        ),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Payments,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = paymentActionLabel,
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

@Composable
private fun ReminderActionFooter(
    item: ReminderCardUiModel,
    onMarkDoneClick: () -> Unit,
    onSnoozeClick: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val wrapActions = fontScale >= 1.5f || maxWidth < 340.dp
        if (wrapActions) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                ReminderActionFooterButtons(
                    item = item,
                    singleLine = false,
                    buttonModifier = { this },
                    onMarkDoneClick = onMarkDoneClick,
                    onSnoozeClick = onSnoozeClick,
                )
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                ReminderActionFooterButtons(
                    item = item,
                    singleLine = true,
                    buttonModifier = { weight(1f) },
                    onMarkDoneClick = onMarkDoneClick,
                    onSnoozeClick = onSnoozeClick,
                )
            }
        }
    }
}

@Composable
private fun ReminderActionFooterButtons(
    item: ReminderCardUiModel,
    singleLine: Boolean,
    buttonModifier: Modifier.() -> Modifier,
    onMarkDoneClick: () -> Unit,
    onSnoozeClick: () -> Unit,
) {
    val buttonPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp)
    val buttonTextStyle = MaterialTheme.typography.labelLarge
    val completionLabel =
        if (item.reminderType == ReminderType.BILL) {
            stringResource(R.string.reminders_mark_paid_action)
        } else {
            stringResource(R.string.reminders_mark_done_action)
        }
    val completionCd =
        if (item.reminderType == ReminderType.BILL) {
            stringResource(R.string.reminders_mark_paid_cd, item.title)
        } else {
            stringResource(R.string.reminders_mark_done_cd, item.title)
        }
    val maxLines = if (singleLine) 1 else Int.MAX_VALUE
    val overflow = if (singleLine) TextOverflow.Ellipsis else TextOverflow.Clip

    val snoozeLabel = stringResource(R.string.reminders_snooze_action)
    OutlinedButton(
        onClick = onSnoozeClick,
        shape = CircleShape,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        contentPadding = buttonPadding,
        modifier =
            Modifier
                .buttonModifier()
                .heightIn(min = 48.dp)
                .testTag("reminder_snooze_${item.reminderId}")
                .accessibleLabelWithContext(
                    visibleLabel = snoozeLabel,
                    supplementalContext = item.title,
                ),
    ) {
        Text(
            text = snoozeLabel,
            style = buttonTextStyle,
            maxLines = maxLines,
            overflow = overflow,
        )
    }
    PrivateSmsTonalButton(
        onClick = onMarkDoneClick,
        shape = CircleShape,
        contentPadding = buttonPadding,
        modifier =
            Modifier
                .buttonModifier()
                .heightIn(min = 48.dp)
                .testTag("reminder_mark_done_${item.reminderId}")
                .semantics {
                    contentDescription = completionCd
                },
    ) {
        Text(
            text = completionLabel,
            style = buttonTextStyle,
            maxLines = maxLines,
            overflow = overflow,
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun ReminderOverflowMenu(
    item: ReminderCardUiModel,
    onEditClick: () -> Unit,
    onViewSmsClick: (() -> Unit)?,
    onAddToCalendarClick: () -> Unit,
    onShareBillClick: () -> Unit,
    onManagePaymentsClick: () -> Unit,
    onSmartAssistClick: (SmartAssistAction) -> Unit,
    onDeleteClick: () -> Unit,
) {
    val overflowSmartAssist = item.smartAssistActions.drop(1)

    ReminderOverflowMenuScaffold(
        item = item,
        triggerTestTag = "reminder_more_${item.reminderId}",
        menuTestTag = "reminder_more_menu_${item.reminderId}",
    ) { dismiss ->
        ReminderOverflowMenuItem(
            label = stringResource(R.string.reminders_edit_action),
            icon = Icons.Outlined.Edit,
            testTag = "reminder_edit_${item.reminderId}",
            onDismiss = dismiss,
            onClick = onEditClick,
        )
        if (onViewSmsClick != null) {
            ReminderOverflowMenuItem(
                label = stringResource(R.string.reminders_view_sms_action),
                icon = Icons.Outlined.Forum,
                testTag = "reminder_view_sms_${item.reminderId}",
                onDismiss = dismiss,
                onClick = onViewSmsClick,
            )
        }
        ReminderOverflowMenuItem(
            label = stringResource(R.string.reminders_add_to_calendar_action),
            icon = Icons.Outlined.CalendarMonth,
            testTag = "reminder_add_calendar_${item.reminderId}",
            onDismiss = dismiss,
            onClick = onAddToCalendarClick,
        )
        if (item.reminderType == ReminderType.BILL) {
            val paymentMenuLabel = resolveActiveBillPaymentActionLabel(item)
            ReminderOverflowMenuItem(
                label = paymentMenuLabel,
                icon = Icons.Outlined.Payments,
                testTag = RemindersTestTags.logPaymentAction(item.reminderId),
                onDismiss = dismiss,
                onClick = onManagePaymentsClick,
            )
            ReminderOverflowMenuItem(
                label = stringResource(R.string.reminders_share_bill_action),
                icon = Icons.Outlined.Share,
                testTag = "reminder_share_bill_${item.reminderId}",
                onDismiss = dismiss,
                onClick = onShareBillClick,
            )
        }
        overflowSmartAssist.forEach { action ->
            ReminderOverflowMenuItem(
                label = action.labelRes?.let { stringResource(it) } ?: action.label,
                icon = smartAssistIconFor(action),
                testTag = "smart_assist_${action.id}_${item.reminderId}",
                onDismiss = dismiss,
                onClick = { onSmartAssistClick(action) },
            )
        }
        HorizontalDivider()
        ReminderOverflowMenuItem(
            label = stringResource(R.string.reminders_delete_action),
            icon = Icons.Outlined.DeleteOutline,
            testTag = "reminder_delete_${item.reminderId}",
            isDestructive = true,
            onDismiss = dismiss,
            onClick = onDeleteClick,
        )
    }
}

@Composable
private fun ReminderOverflowMenuScaffold(
    item: ReminderCardUiModel,
    triggerTestTag: String,
    menuTestTag: String,
    content: @Composable ColumnScope.(dismiss: () -> Unit) -> Unit,
) {
    var menuExpanded by rememberSaveable(item.reminderId) { mutableStateOf(false) }
    val moreActionsCd = stringResource(R.string.reminders_more_actions_cd, item.title)

    Box {
        IconButton(
            onClick = { menuExpanded = true },
            modifier =
                Modifier
                    .size(48.dp)
                    .testTag(triggerTestTag)
                    .semantics {
                        contentDescription = moreActionsCd
                    },
        ) {
            Icon(
                imageVector = Icons.Outlined.MoreVert,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        DropdownMenu(
            expanded = menuExpanded,
            onDismissRequest = { menuExpanded = false },
            modifier = Modifier.testTag(menuTestTag),
        ) {
            content { menuExpanded = false }
        }
    }
}

@Composable
private fun ReminderOverflowMenuItem(
    label: String,
    icon: ImageVector,
    testTag: String,
    onDismiss: () -> Unit,
    onClick: () -> Unit,
    isDestructive: Boolean = false,
) {
    val contentColor = if (isDestructive) MaterialTheme.colorScheme.error else Color.Unspecified
    val iconTint = if (isDestructive) MaterialTheme.colorScheme.error else LocalContentColor.current
    DropdownMenuItem(
        text = {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                color = contentColor,
            )
        },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(18.dp),
            )
        },
        onClick = {
            onDismiss()
            onClick()
        },
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(testTag),
    )
}

private fun smartAssistIconFor(action: SmartAssistAction): ImageVector =
    when (action.id) {
        "book_cab" -> Icons.Outlined.DirectionsCar
        "web_checkin" -> Icons.Outlined.Language
        "pay_bill" -> Icons.Outlined.Payments
        "track_package" -> Icons.Outlined.LocalShipping
        "view_tickets" -> Icons.Outlined.ConfirmationNumber
        else -> Icons.AutoMirrored.Outlined.OpenInNew
    }

private fun copyCodeStringResources(kind: CopyableCodeKind): Pair<Int, Int> =
    when (kind) {
        CopyableCodeKind.PNR -> R.string.reminders_copy_pnr_action to R.string.reminders_copy_pnr_cd
        CopyableCodeKind.TRACKING -> R.string.reminders_copy_tracking_action to R.string.reminders_copy_tracking_cd
        CopyableCodeKind.BOOKING -> R.string.reminders_copy_booking_action to R.string.reminders_copy_booking_cd
    }

private fun formatCopiedCodeSnackbar(
    resources: Resources,
    copyableCode: CopyableReferenceCode,
): String =
    when (copyableCode.kind) {
        CopyableCodeKind.PNR -> resources.getString(R.string.reminders_pnr_copied_snackbar, copyableCode.code)
        CopyableCodeKind.TRACKING -> resources.getString(R.string.reminders_tracking_copied_snackbar, copyableCode.code)
        CopyableCodeKind.BOOKING -> resources.getString(R.string.reminders_booking_copied_snackbar, copyableCode.code)
    }

private fun formatCopyCodeFailedSnackbar(
    resources: Resources,
    kind: CopyableCodeKind,
): String =
    when (kind) {
        CopyableCodeKind.PNR -> resources.getString(R.string.reminders_pnr_copy_failed_snackbar)
        CopyableCodeKind.TRACKING -> resources.getString(R.string.reminders_tracking_copy_failed_snackbar)
        CopyableCodeKind.BOOKING -> resources.getString(R.string.reminders_booking_copy_failed_snackbar)
    }

internal fun copyReferenceCodeToClipboard(
    context: Context,
    copyableCode: CopyableReferenceCode,
): ClipboardCopyResult {
    val labelRes =
        when (copyableCode.kind) {
            CopyableCodeKind.PNR -> R.string.reminders_copy_pnr_clipboard_label
            CopyableCodeKind.TRACKING -> R.string.reminders_copy_tracking_clipboard_label
            CopyableCodeKind.BOOKING -> R.string.reminders_copy_booking_clipboard_label
        }
    return SensitiveClipboardCopier.copyTextWithResult(
        context = context,
        label = context.getString(labelRes),
        text = copyableCode.code,
        isSensitive = false,
    )
}

@Composable
private fun resolveReminderSubtitle(item: ReminderCardUiModel): String =
    when (val display = item.subtitleDisplay) {
        is ReminderSubtitleDisplay.Suggested ->
            stringResource(R.string.reminders_subtitle_suggested_format, display.formattedEventDateTime)
        ReminderSubtitleDisplay.PrivateLocal ->
            stringResource(R.string.reminders_subtitle_private_local)
        null -> item.subtitle
    }

private fun resolveReminderSubtitle(
    resources: Resources,
    item: ReminderCardUiModel,
): String =
    when (val display = item.subtitleDisplay) {
        is ReminderSubtitleDisplay.Suggested ->
            resources.getString(R.string.reminders_subtitle_suggested_format, display.formattedEventDateTime)
        ReminderSubtitleDisplay.PrivateLocal ->
            resources.getString(R.string.reminders_subtitle_private_local)
        null -> item.subtitle
    }

@Composable
private fun resolveReminderScheduleSummary(item: ReminderCardUiModel): String =
    when (val display = item.scheduleDisplay) {
        is ReminderScheduleDisplay.Active ->
            stringResource(
                R.string.reminders_schedule_summary_format,
                display.formattedTriggerDateTime,
                stringResource(display.modeRes),
            )
        is ReminderScheduleDisplay.Completed ->
            stringResource(
                R.string.reminders_schedule_summary_format,
                stringResource(display.completedLabelRes),
                display.formattedUpdatedDateTime,
            )
        null -> item.scheduleSummary
    }

private fun shouldShowEmptyRemindersState(
    isLoading: Boolean,
    filteredActive: List<ReminderCardUiModel>,
    filteredSuggested: List<ReminderCardUiModel>,
    needsAttention: List<*>,
    visibleAutoPay: List<SmartReminderItem>,
): Boolean =
    !isLoading &&
        filteredActive.isEmpty() &&
        filteredSuggested.isEmpty() &&
        needsAttention.isEmpty() &&
        visibleAutoPay.isEmpty()

private data class FocusedReminderListLayout(
    val hasErrorBanner: Boolean,
    val canScheduleExactAlarms: Boolean,
    val isDirectBootReady: Boolean,
    val needsAttentionCount: Int,
    val filteredSuggested: List<ReminderCardUiModel>,
    val showLockedAutoPayNotice: Boolean,
    val visibleAutoPayCount: Int,
    val showUnpaidBillsSummary: Boolean,
    val overdueActiveBills: List<ReminderCardUiModel>,
    val upcomingFilteredActive: List<ReminderCardUiModel>,
)

private fun computeFocusedReminderListIndex(
    targetReminderId: String,
    layout: FocusedReminderListLayout,
): Int? {
    var index = 1 // reminders_search_and_filters
    if (layout.hasErrorBanner) index += 1
    if (!layout.canScheduleExactAlarms) index += 1
    if (layout.isDirectBootReady) index += 1
    if (layout.needsAttentionCount > 0) index += 1 + layout.needsAttentionCount
    if (layout.filteredSuggested.isNotEmpty()) {
        index += 1
        val suggestedIdx = layout.filteredSuggested.indexOfFirst { it.reminderId == targetReminderId }
        if (suggestedIdx >= 0) return index + suggestedIdx
        index += layout.filteredSuggested.size
    }
    if (layout.showLockedAutoPayNotice) {
        index += 2
    } else if (layout.visibleAutoPayCount > 0) {
        index += 1 + layout.visibleAutoPayCount
    }
    if (layout.showUnpaidBillsSummary) index += 1
    if (layout.overdueActiveBills.isNotEmpty()) {
        index += 1
        val overdueIdx = layout.overdueActiveBills.indexOfFirst { it.reminderId == targetReminderId }
        if (overdueIdx >= 0) return index + overdueIdx
        index += layout.overdueActiveBills.size
    }
    if (layout.upcomingFilteredActive.isNotEmpty()) {
        index += 1
        val upcomingIdx = layout.upcomingFilteredActive.indexOfFirst { it.reminderId == targetReminderId }
        if (upcomingIdx >= 0) return index + upcomingIdx
    }
    return null
}

internal fun reminderIconFor(item: ReminderCardUiModel): ImageVector {
    val effectiveType =
        ReminderCategoryAssistSupport.resolveEffectiveReminderType(
            storedType = item.reminderType,
            title = item.title,
            providerName = item.providerName,
            referenceCode = item.referenceCode,
        )
    if (effectiveType == ReminderType.TRAVEL) {
        return if (SmartAssistActionHelper.isFlightReminder(item.title, item.providerName, item.referenceCode)) {
            Icons.Outlined.Flight
        } else {
            Icons.Outlined.Train
        }
    }
    return when (effectiveType) {
        ReminderType.BILL -> Icons.AutoMirrored.Outlined.ReceiptLong
        ReminderType.DELIVERY -> Icons.Outlined.LocalShipping
        ReminderType.EVENT -> Icons.Outlined.ConfirmationNumber
        ReminderType.APPOINTMENT -> Icons.Outlined.EventAvailable
        ReminderType.CUSTOM -> Icons.Outlined.Schedule
        ReminderType.TRAVEL -> Icons.Outlined.Train
    }
}

@Suppress("CyclomaticComplexMethod", "LongMethod", "LongParameterList")
@Composable
internal fun BillPaymentLedgerDialog(
    item: ReminderCardUiModel,
    onLogPayment: (Long, String?) -> Unit,
    onDeletePayment: (String) -> Unit,
    onDismiss: () -> Unit,
    isSavingPayment: Boolean = false,
    paymentSaveSuccessToken: Long = 0L,
    paymentErrorMessage: String? = null,
    confirmationNoticeMessage: String? = null,
    settlementNoticeMessage: String? = null,
    onClearPaymentFeedback: () -> Unit = {},
    isFinanceLocked: Boolean = false,
    hidePassbookBalances: Boolean = false,
    passbookDebitCandidates: List<PassbookDebitCandidateUiModel> = emptyList(),
    onUnlockFinanceClick: (() -> Unit)? = null,
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
    onLogPaymentWithTransaction: ((Long, String?, String?) -> Unit)? = null,
) {
    var amountInput by rememberSaveable(item.reminderId) { mutableStateOf("") }
    var isAmountAutoFilled by rememberSaveable(item.reminderId) { mutableStateOf(false) }
    var noteInput by rememberSaveable(item.reminderId) { mutableStateOf("") }
    var selectedTransactionId by rememberSaveable(item.reminderId) { mutableStateOf<String?>(null) }
    var lastHandledSuccessToken by rememberSaveable(item.reminderId) { mutableStateOf(paymentSaveSuccessToken) }
    var pendingDeletePaymentId by rememberSaveable(item.reminderId) { mutableStateOf<String?>(null) }

    val availableCandidates =
        remember(passbookDebitCandidates, item.payments, item.pastCycleGroups, isFinanceLocked) {
            if (isFinanceLocked) {
                emptyList()
            } else {
                val alreadyLinkedIds =
                    (
                        item.payments.asSequence() +
                            item.pastCycleGroups.asSequence().flatMap { it.payments.asSequence() }
                    ).mapNotNull { it.linkedTransactionId }
                        .toSet()
                passbookDebitCandidates.filterNot { it.transactionId in alreadyLinkedIds }
            }
        }
    val selectedCandidate =
        remember(selectedTransactionId, availableCandidates) {
            selectedTransactionId?.let { targetId ->
                availableCandidates.firstOrNull { it.transactionId == targetId }
            }
        }
    val shouldSecureDialog =
        (!item.isCompleted && !isFinanceLocked && availableCandidates.isNotEmpty()) ||
            item.payments.isNotEmpty() ||
            item.pastCycleGroups.isNotEmpty()
    FlagSecureScreenEffect(enabled = shouldSecureDialog)

    LaunchedEffect(isFinanceLocked) {
        if (isFinanceLocked) {
            selectedTransactionId = null
            if (isAmountAutoFilled) {
                amountInput = ""
                isAmountAutoFilled = false
            }
        }
    }

    LaunchedEffect(paymentSaveSuccessToken) {
        if (paymentSaveSuccessToken > lastHandledSuccessToken) {
            lastHandledSuccessToken = paymentSaveSuccessToken
            amountInput = ""
            isAmountAutoFilled = false
            noteInput = ""
            selectedTransactionId = null
        }
    }

    val pendingDeleteTarget =
        remember(pendingDeletePaymentId, item.payments, item.pastCycleGroups) {
            pendingDeletePaymentId?.let { id ->
                item.payments.firstOrNull { it.paymentId == id }?.let { it to false }
                    ?: item.pastCycleGroups
                        .asSequence()
                        .flatMap { it.payments.asSequence() }
                        .firstOrNull { it.paymentId == id }
                        ?.let { it to true }
            }
        }
    val activeCurrencyCode = selectedCandidate?.currencyCode ?: InrCurrencyFormatter.DEFAULT_CURRENCY_CODE
    val parsedPaise =
        remember(amountInput, activeCurrencyCode) {
            parsePositivePaymentAmountMinorUnits(amountInput, activeCurrencyCode)
        }
    val effectiveAmountPaise = parsedPaise ?: selectedCandidate?.amountPaise
    val showAmountError = amountInput.isNotBlank() && parsedPaise == null
    val amountErrorMessage =
        if (showAmountError) stringResource(R.string.reminder_bill_payment_amount_error) else null
    val shouldMaskAmounts = isFinanceLocked || hidePassbookBalances
    val showHiddenAmountHelper =
        selectedCandidate != null && hidePassbookBalances && amountInput.isBlank()
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    val summaryDisplay =
        formatBillPaymentSummaryDisplay(
            item = item,
            hideBalances = shouldMaskAmounts,
            hiddenAmountLabel = hiddenAmountLabel,
            summaryWithTotalFormat = stringResource(R.string.reminder_bill_payment_summary_with_total),
            summaryPaidOnlyFormat = stringResource(R.string.reminder_bill_payment_summary_paid_only),
        )
    val clearFeedbackIfPresent = {
        if (
            paymentErrorMessage != null ||
            settlementNoticeMessage != null ||
            confirmationNoticeMessage != null
        ) {
            onClearPaymentFeedback()
        }
    }

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        includeImeInsets = true,
        scrollable = true,
        testTag = RemindersTestTags.PAYMENT_LEDGER_DIALOG,
        securePolicy =
            if (shouldSecureDialog) {
                SecureFlagPolicy.SecureOn
            } else {
                SecureFlagPolicy.Inherit
            },
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.reminder_bill_payment_dialog_title, item.title),
                    style = MaterialTheme.typography.titleLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier =
                        Modifier
                            .weight(1f)
                            .semantics { heading() },
                )
                TextButton(
                    onClick = onDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(RemindersTestTags.PAYMENT_LEDGER_CLOSE_BUTTON),
                ) {
                    Text(stringResource(R.string.reminder_bill_payment_close_cta))
                }
            }

            AccessibleInlineStatusText(
                text = summaryDisplay.visualText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier =
                    if (shouldMaskAmounts) {
                        Modifier.semantics { contentDescription = summaryDisplay.spokenText }
                    } else {
                        Modifier
                    },
            )

            BillPaymentFeedbackBanners(
                confirmationNoticeMessage = confirmationNoticeMessage,
                settlementNoticeMessage = settlementNoticeMessage,
                paymentErrorMessage = paymentErrorMessage,
            )

            if (!item.isCompleted) {
                BillPaymentEntryForm(
                    amountInput = amountInput,
                    noteInput = noteInput,
                    currencyCode = activeCurrencyCode,
                    showAmountError = showAmountError,
                    amountErrorMessage = amountErrorMessage,
                    showHiddenAmountHelper = showHiddenAmountHelper,
                    isSavingPayment = isSavingPayment,
                    canSubmit = effectiveAmountPaise != null && !showAmountError && !isSavingPayment,
                    onAmountChange = {
                        amountInput = it
                        isAmountAutoFilled = false
                        clearFeedbackIfPresent()
                    },
                    onNoteChange = {
                        noteInput = it
                        clearFeedbackIfPresent()
                    },
                    onSubmit = {
                        val paise = effectiveAmountPaise ?: return@BillPaymentEntryForm
                        val trimmedNote = noteInput.trim().ifBlank { null }
                        val linkedTxnId = selectedCandidate?.transactionId
                        if (onLogPaymentWithTransaction != null) {
                            onLogPaymentWithTransaction(paise, trimmedNote, linkedTxnId)
                        } else {
                            onLogPayment(paise, trimmedNote)
                        }
                    },
                )

                BillPaymentPassbookLinkSection(
                    reminderId = item.reminderId,
                    isFinanceLocked = isFinanceLocked,
                    hidePassbookBalances = hidePassbookBalances,
                    candidates = availableCandidates,
                    selectedTransactionId = selectedCandidate?.transactionId,
                    isSavingPayment = isSavingPayment,
                    onSelectCandidate = { candidate ->
                        clearFeedbackIfPresent()
                        if (selectedTransactionId == candidate.transactionId) {
                            selectedTransactionId = null
                            if (isAmountAutoFilled) {
                                amountInput = ""
                                isAmountAutoFilled = false
                            }
                        } else {
                            selectedTransactionId = candidate.transactionId
                            if (!hidePassbookBalances) {
                                amountInput =
                                    formatMinorUnitsForDecimalInput(
                                        amountMinorUnits = candidate.amountPaise,
                                        currencyCode = candidate.currencyCode,
                                    )
                                isAmountAutoFilled = true
                            } else {
                                amountInput = ""
                                isAmountAutoFilled = false
                            }
                        }
                    },
                    onClearSelection = {
                        selectedTransactionId = null
                        if (isAmountAutoFilled) {
                            amountInput = ""
                            isAmountAutoFilled = false
                        }
                        clearFeedbackIfPresent()
                    },
                    onUnlockFinanceClick = onUnlockFinanceClick,
                )
            }

            BillPaymentHistorySection(
                payments = item.payments,
                hideBalances = shouldMaskAmounts,
                onRequestDelete = { paymentId -> pendingDeletePaymentId = paymentId },
                onOpenPassbookTransaction = onOpenPassbookTransaction,
            )

            BillPaymentPastCyclesSection(
                item = item,
                hideBalances = shouldMaskAmounts,
                onRequestDelete = { paymentId -> pendingDeletePaymentId = paymentId },
                onOpenPassbookTransaction = onOpenPassbookTransaction,
            )
        }
    }

    pendingDeleteTarget?.let { (target, isPastCycle) ->
        BillPaymentDeleteConfirmDialog(
            payment = target,
            hideBalances = shouldMaskAmounts,
            isPastCycle = isPastCycle,
            onDismiss = { pendingDeletePaymentId = null },
            onConfirm = {
                pendingDeletePaymentId = null
                onDeletePayment(target.paymentId)
            },
        )
    }
}

internal fun formatMinorUnitsForDecimalInput(
    amountMinorUnits: Long,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
): String {
    if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
        return amountMinorUnits.toString()
    }
    val whole = amountMinorUnits / 100L
    val frac = amountMinorUnits % 100L
    return if (frac == 0L) {
        whole.toString()
    } else {
        String.format(Locale.US, "%d.%02d", whole, frac)
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun BillPaymentPassbookLinkSection(
    reminderId: String = "",
    isFinanceLocked: Boolean,
    hidePassbookBalances: Boolean,
    candidates: List<PassbookDebitCandidateUiModel>,
    selectedTransactionId: String?,
    isSavingPayment: Boolean,
    onSelectCandidate: (PassbookDebitCandidateUiModel) -> Unit,
    onClearSelection: () -> Unit,
    onUnlockFinanceClick: (() -> Unit)?,
) {
    var searchQuery by rememberSaveable(reminderId) { mutableStateOf("") }
    var showAllCandidates by rememberSaveable(reminderId) { mutableStateOf(false) }
    var isPickerExpanded by rememberSaveable(reminderId) { mutableStateOf(false) }
    val effectiveExpanded = isPickerExpanded || selectedTransactionId != null

    val filteredCandidates =
        remember(candidates, searchQuery) {
            val trimmed = searchQuery.trim()
            if (trimmed.isEmpty()) {
                candidates
            } else {
                candidates.filter { candidate ->
                    candidate.merchantDisplayName.contains(trimmed, ignoreCase = true) ||
                        candidate.accountLabel.contains(trimmed, ignoreCase = true) ||
                        candidate.formattedOccurredAt.contains(trimmed, ignoreCase = true)
                }
            }
        }
    val visibleCandidates =
        if (showAllCandidates) {
            filteredCandidates
        } else {
            filteredCandidates.take(MAX_VISIBLE_PASSBOOK_CANDIDATES)
        }
    val remainingCount = (filteredCandidates.size - visibleCandidates.size).coerceAtLeast(0)
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)

    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.PAYMENT_LINK_PICKER_SECTION),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (isFinanceLocked) {
            SectionHeader(
                title = stringResource(R.string.reminder_bill_payment_link_section_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            BillPaymentLockedLinkCard(onUnlockFinanceClick = onUnlockFinanceClick)
        } else if (candidates.isEmpty()) {
            SectionHeader(
                title = stringResource(R.string.reminder_bill_payment_link_section_title),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = stringResource(R.string.reminder_bill_payment_link_empty),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.testTag(RemindersTestTags.PAYMENT_LINK_EMPTY_STATE),
            )
        } else {
            val selectedCandidate = candidates.firstOrNull { it.transactionId == selectedTransactionId }
            BillPaymentPassbookLinkToggleHeader(
                candidateCount = candidates.size,
                expanded = effectiveExpanded,
                enabled = !isSavingPayment,
                onClick = { isPickerExpanded = !effectiveExpanded },
            )
            if (effectiveExpanded) {
                BillPaymentPassbookLinkExpandedContent(
                    selectedCandidate = selectedCandidate,
                    totalCandidateCount = candidates.size,
                    searchQuery = searchQuery,
                    onSearchQueryChange = { searchQuery = it },
                    visibleCandidates = visibleCandidates,
                    filteredCandidateCount = filteredCandidates.size,
                    remainingCount = remainingCount,
                    showAllCandidates = showAllCandidates,
                    onToggleShowAll = { showAllCandidates = !showAllCandidates },
                    selectedTransactionId = selectedTransactionId,
                    hidePassbookBalances = hidePassbookBalances,
                    hiddenAmountLabel = hiddenAmountLabel,
                    isSavingPayment = isSavingPayment,
                    onSelectCandidate = onSelectCandidate,
                    onClearSelection = onClearSelection,
                )
            }
        }
    }
}

@Composable
private fun BillPaymentPassbookLinkToggleHeader(
    candidateCount: Int,
    expanded: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { role = Role.Button }
                .disclosureState(expanded = expanded)
                .testTag(RemindersTestTags.PAYMENT_LINK_TOGGLE_BUTTON),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.reminder_bill_payment_link_section_title),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        stringResource(
                            R.string.reminder_bill_payment_link_expand_summary_format,
                            candidateCount,
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun BillPaymentPassbookLinkExpandedContent(
    selectedCandidate: PassbookDebitCandidateUiModel?,
    totalCandidateCount: Int,
    searchQuery: String,
    onSearchQueryChange: (String) -> Unit,
    visibleCandidates: List<PassbookDebitCandidateUiModel>,
    filteredCandidateCount: Int,
    remainingCount: Int,
    showAllCandidates: Boolean,
    onToggleShowAll: () -> Unit,
    selectedTransactionId: String?,
    hidePassbookBalances: Boolean,
    hiddenAmountLabel: String,
    isSavingPayment: Boolean,
    onSelectCandidate: (PassbookDebitCandidateUiModel) -> Unit,
    onClearSelection: () -> Unit,
) {
    if (selectedCandidate != null) {
        BillPaymentSelectedLinkNotice(
            selectedCandidate = selectedCandidate,
            hidePassbookBalances = hidePassbookBalances,
            hiddenAmountLabel = hiddenAmountLabel,
            isSavingPayment = isSavingPayment,
            onClearSelection = onClearSelection,
        )
    }
    if (totalCandidateCount > MAX_VISIBLE_PASSBOOK_CANDIDATES || searchQuery.isNotBlank()) {
        PrivateSmsLabeledTextField(
            value = searchQuery,
            onValueChange = onSearchQueryChange,
            label = stringResource(R.string.reminder_bill_payment_link_search_label),
            enabled = !isSavingPayment,
            singleLine = true,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag(RemindersTestTags.PAYMENT_LINK_SEARCH_INPUT),
        )
    }
    if (visibleCandidates.isEmpty()) {
        AccessibleInlineStatusText(
            text = stringResource(R.string.reminder_bill_payment_link_search_empty),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag(RemindersTestTags.PAYMENT_LINK_SEARCH_EMPTY_STATE),
        )
    } else {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .selectableGroup()
                    .testTag(RemindersTestTags.PAYMENT_LINK_CANDIDATES_GROUP),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            visibleCandidates.forEach { candidate ->
                BillPaymentPassbookCandidateRow(
                    candidate = candidate,
                    isSelected = candidate.transactionId == selectedTransactionId,
                    hideBalances = hidePassbookBalances,
                    enabled = !isSavingPayment,
                    onClick = { onSelectCandidate(candidate) },
                )
            }
        }
        if (filteredCandidateCount > MAX_VISIBLE_PASSBOOK_CANDIDATES) {
            TextButton(
                onClick = onToggleShowAll,
                enabled = !isSavingPayment,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(RemindersTestTags.PAYMENT_LINK_SHOW_MORE_BUTTON),
            ) {
                Text(
                    text =
                        if (showAllCandidates) {
                            stringResource(R.string.reminder_bill_payment_link_show_fewer)
                        } else {
                            stringResource(R.string.reminder_bill_payment_link_show_more, remainingCount)
                        },
                )
            }
        }
    }
}

@Composable
private fun BillPaymentLockedLinkCard(onUnlockFinanceClick: (() -> Unit)?) {
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.PAYMENT_LINK_LOCKED_NOTICE),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Outlined.Lock,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.reminder_bill_payment_link_locked_notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (onUnlockFinanceClick != null) {
                OutlinedButton(
                    onClick = onUnlockFinanceClick,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(RemindersTestTags.PAYMENT_LINK_UNLOCK_BUTTON),
                ) {
                    Text(stringResource(R.string.reminder_bill_payment_link_unlock_cta))
                }
            }
        }
    }
}

@Composable
private fun BillPaymentSelectedLinkNotice(
    selectedCandidate: PassbookDebitCandidateUiModel,
    hidePassbookBalances: Boolean,
    hiddenAmountLabel: String,
    isSavingPayment: Boolean,
    onClearSelection: () -> Unit,
) {
    val fontScale = LocalDensity.current.fontScale
    val selectedAmountDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = selectedCandidate.amountPaise,
            hideBalances = hidePassbookBalances,
            hiddenAmountLabel = hiddenAmountLabel,
            currencyCode = selectedCandidate.currencyCode,
        )
    val noticeVisual =
        stringResource(
            R.string.reminder_bill_payment_link_selected_notice,
            selectedCandidate.merchantDisplayName,
            selectedAmountDisplay.visualText,
        )
    val noticeSpoken =
        stringResource(
            R.string.reminder_bill_payment_link_selected_notice,
            selectedCandidate.merchantDisplayName,
            selectedAmountDisplay.spokenText,
        )
    val noticeSemanticsModifier =
        if (noticeSpoken != noticeVisual) {
            Modifier.semantics { contentDescription = noticeSpoken }
        } else {
            Modifier
        }
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val reflow =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = DIALOG_INLINE_REFLOW_MIN_WIDTH,
            )
        if (reflow) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = noticeVisual,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        noticeSemanticsModifier
                            .testTag(RemindersTestTags.PAYMENT_LINK_SELECTED_NOTICE),
                )
                TextButton(
                    onClick = onClearSelection,
                    enabled = !isSavingPayment,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(RemindersTestTags.PAYMENT_LINK_CLEAR_BUTTON),
                ) {
                    Text(stringResource(R.string.reminder_bill_payment_link_clear_cta))
                }
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = noticeVisual,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier =
                        Modifier
                            .weight(1f)
                            .then(noticeSemanticsModifier)
                            .testTag(RemindersTestTags.PAYMENT_LINK_SELECTED_NOTICE),
                )
                TextButton(
                    onClick = onClearSelection,
                    enabled = !isSavingPayment,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(RemindersTestTags.PAYMENT_LINK_CLEAR_BUTTON),
                ) {
                    Text(stringResource(R.string.reminder_bill_payment_link_clear_cta))
                }
            }
        }
    }
}

@Composable
private fun BillPaymentPassbookCandidateRow(
    candidate: PassbookDebitCandidateUiModel,
    isSelected: Boolean,
    hideBalances: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    val amountDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = candidate.amountPaise,
            hideBalances = hideBalances,
            hiddenAmountLabel = hiddenAmountLabel,
            currencyCode = candidate.currencyCode,
        )
    val rowDescription =
        "${candidate.merchantDisplayName}, ${amountDisplay.spokenText}, ${candidate.formattedOccurredAt}, ${candidate.accountLabel}"
    val fontScale = LocalDensity.current.fontScale
    Surface(
        shape = MaterialTheme.shapes.medium,
        color =
            if (isSelected) {
                MaterialTheme.colorScheme.secondaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceContainerLow
            },
        border =
            BorderStroke(
                width = 1.dp,
                color =
                    if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        LocalPrivateSmsExtendedColors.current.controlBorder
                    },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .selectable(
                    selected = isSelected,
                    enabled = enabled,
                    role = Role.RadioButton,
                    onClick = onClick,
                ).semantics(mergeDescendants = true) {
                    contentDescription = rowDescription
                }.testTag(RemindersTestTags.paymentLinkCandidateRow(candidate.transactionId)),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 8.dp),
        ) {
            val reflow =
                shouldReflowAdaptiveLayout(
                    maxWidth = maxWidth,
                    fontScale = fontScale,
                    minWidthForInline = DIALOG_INLINE_REFLOW_MIN_WIDTH,
                )
            val labelMaxLines =
                adaptiveMaxLines(
                    fontScale = fontScale,
                    availableWidth = maxWidth,
                    standardMaxLines = 1,
                )
            val labelOverflow =
                adaptiveTextOverflow(
                    fontScale = fontScale,
                    availableWidth = maxWidth,
                )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = if (reflow) Alignment.Top else Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = isSelected,
                    onClick = null,
                    enabled = enabled,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = candidate.merchantDisplayName,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = labelMaxLines,
                        overflow = labelOverflow,
                    )
                    Text(
                        text = "${candidate.formattedOccurredAt} · ${candidate.accountLabel}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = labelMaxLines,
                        overflow = labelOverflow,
                    )
                    if (reflow) {
                        Text(
                            text = amountDisplay.visualText,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (!reflow) {
                    Text(
                        text = amountDisplay.visualText,
                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            }
        }
    }
}

private val DIALOG_INLINE_REFLOW_MIN_WIDTH = 220.dp
private const val MAX_VISIBLE_PASSBOOK_CANDIDATES = 5

internal fun parsePositivePaymentAmountMinorUnits(
    amountInput: String,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
): Long? {
    val cleaned = amountInput.trim().replace(",", "")
    if (cleaned.isEmpty()) return null
    return if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
        cleaned.toLongOrNull()?.takeIf { it > 0L }
    } else {
        cleaned
            .toDoubleOrNull()
            ?.takeIf { it.isFinite() && it > 0.0 }
            ?.let { (it * 100.0).roundToLong() }
            ?.takeIf { it > 0L }
    }
}

private fun formatBillPaymentSummaryDisplay(
    item: ReminderCardUiModel,
    hideBalances: Boolean,
    hiddenAmountLabel: String,
    summaryWithTotalFormat: String,
    summaryPaidOnlyFormat: String,
): com.mysmsapp.privatesms.core.common.MaskedAmountDisplay {
    val totalPaise = item.amountPaise
    val remainingPaise = item.remainingAmountPaise
    val paidDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = item.paidAmountPaise,
            hideBalances = hideBalances,
            hiddenAmountLabel = hiddenAmountLabel,
        )
    return if (totalPaise != null && remainingPaise != null) {
        val totalDisplay =
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = totalPaise,
                hideBalances = hideBalances,
                hiddenAmountLabel = hiddenAmountLabel,
            )
        val remainingDisplay =
            InrCurrencyFormatter.formatMaskedAmountDisplay(
                paise = remainingPaise,
                hideBalances = hideBalances,
                hiddenAmountLabel = hiddenAmountLabel,
            )
        com.mysmsapp.privatesms.core.common.MaskedAmountDisplay(
            visualText =
                String.format(
                    summaryWithTotalFormat,
                    paidDisplay.visualText,
                    totalDisplay.visualText,
                    remainingDisplay.visualText,
                ),
            spokenText =
                String.format(
                    summaryWithTotalFormat,
                    paidDisplay.spokenText,
                    totalDisplay.spokenText,
                    remainingDisplay.spokenText,
                ),
        )
    } else {
        com.mysmsapp.privatesms.core.common.MaskedAmountDisplay(
            visualText = String.format(summaryPaidOnlyFormat, paidDisplay.visualText),
            spokenText = String.format(summaryPaidOnlyFormat, paidDisplay.spokenText),
        )
    }
}

@Composable
private fun BillPaymentFeedbackBanners(
    confirmationNoticeMessage: String?,
    settlementNoticeMessage: String?,
    paymentErrorMessage: String?,
) {
    confirmationNoticeMessage?.let { notice ->
        AccessibleInlineStatusText(
            text = notice,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(RemindersTestTags.PAYMENT_CONFIRMATION_NOTICE),
        )
    }

    settlementNoticeMessage?.let { notice ->
        AccessibleInlineStatusText(
            text = notice,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.testTag(RemindersTestTags.PAYMENT_SETTLEMENT_NOTICE),
        )
    }

    paymentErrorMessage?.let { errorText ->
        AccessibleInlineStatusText(
            text = errorText,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.error,
            modifier = Modifier.testTag(RemindersTestTags.PAYMENT_ERROR_MESSAGE),
        )
    }
}

@Composable
private fun resolveActiveBillPaymentActionLabel(item: ReminderCardUiModel): String =
    when {
        item.payments.isNotEmpty() ->
            stringResource(
                R.string.reminder_bill_payment_log_with_count_action,
                item.payments.size,
            )
        item.pastCycleGroups.isNotEmpty() ->
            pluralStringResource(
                R.plurals.reminder_bill_payment_log_with_history_action,
                item.pastCycleGroups.size,
                item.pastCycleGroups.size,
            )
        else -> stringResource(R.string.reminder_bill_payment_log_partial_action)
    }

@Composable
private fun BillPaymentHistorySection(
    payments: List<ReminderPaymentUiModel>,
    hideBalances: Boolean,
    onRequestDelete: (String) -> Unit,
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
) {
    if (payments.isEmpty()) return
    HorizontalDivider()
    SectionHeader(
        title = stringResource(R.string.reminder_bill_payment_history_title),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    payments.forEach { payment ->
        BillPaymentHistoryRow(
            payment = payment,
            hideBalances = hideBalances,
            onRequestDelete = { onRequestDelete(payment.paymentId) },
            onOpenPassbookTransaction = onOpenPassbookTransaction,
        )
    }
}

@Composable
private fun BillPaymentPastCyclesSection(
    item: ReminderCardUiModel,
    hideBalances: Boolean,
    onRequestDelete: (String) -> Unit,
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
) {
    val pastCycleGroups = item.pastCycleGroups
    if (pastCycleGroups.isEmpty()) return
    var isExpanded by rememberSaveable(item.reminderId) {
        mutableStateOf(item.isCompleted && item.payments.isEmpty())
    }
    Column(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.PAYMENT_PAST_CYCLES_SECTION),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        HorizontalDivider()
        SectionHeader(
            title = stringResource(R.string.reminder_bill_payment_past_cycles_title),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        BillPaymentPastCyclesToggleHeader(
            cycleCount = pastCycleGroups.size,
            expanded = isExpanded,
            onClick = { isExpanded = !isExpanded },
        )
        if (isExpanded) {
            pastCycleGroups.forEach { group ->
                BillPaymentPastCycleGroupCard(
                    group = group,
                    hideBalances = hideBalances,
                    onRequestDelete = onRequestDelete,
                    onOpenPassbookTransaction = onOpenPassbookTransaction,
                )
            }
        }
    }
}

@Composable
private fun BillPaymentPastCyclesToggleHeader(
    cycleCount: Int,
    expanded: Boolean,
    onClick: () -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    Surface(
        onClick = onClick,
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .semantics { role = Role.Button }
                .disclosureState(expanded = expanded)
                .testTag(RemindersTestTags.PAYMENT_PAST_CYCLES_TOGGLE_BUTTON),
    ) {
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text =
                        pluralStringResource(
                            R.plurals.reminder_bill_payment_past_cycles_count,
                            cycleCount,
                            cycleCount,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text =
                        stringResource(
                            if (expanded) {
                                R.string.reminder_bill_payment_past_cycles_hide_hint
                            } else {
                                R.string.reminder_bill_payment_past_cycles_show_hint
                            },
                        ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Icon(
                imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun BillPaymentPastCycleGroupCard(
    group: ReminderPaymentCycleGroupUiModel,
    hideBalances: Boolean,
    onRequestDelete: (String) -> Unit,
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    val totalDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = group.totalPaidAmountPaise,
            hideBalances = hideBalances,
            hiddenAmountLabel = hiddenAmountLabel,
        )
    val totalVisualText =
        stringResource(R.string.reminder_bill_payment_past_cycle_total_label, totalDisplay.visualText)
    val totalSpokenText =
        stringResource(R.string.reminder_bill_payment_past_cycle_total_label, totalDisplay.spokenText)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extended.controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.paymentPastCycleGroup(group.cycleEventEpochMillis)),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text =
                        stringResource(
                            R.string.reminder_bill_payment_past_cycle_due_label,
                            group.formattedCycleDueDate,
                        ),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.semantics { heading() },
                )
                Text(
                    text = totalVisualText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                        if (hideBalances) {
                            Modifier.semantics { contentDescription = totalSpokenText }
                        } else {
                            Modifier
                        },
                )
            }
            group.payments.forEach { payment ->
                BillPaymentHistoryRow(
                    payment = payment,
                    hideBalances = hideBalances,
                    onRequestDelete = { onRequestDelete(payment.paymentId) },
                    onOpenPassbookTransaction = onOpenPassbookTransaction,
                )
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BillPaymentEntryForm(
    amountInput: String,
    noteInput: String,
    currencyCode: String,
    showAmountError: Boolean,
    amountErrorMessage: String?,
    showHiddenAmountHelper: Boolean,
    isSavingPayment: Boolean,
    canSubmit: Boolean,
    onAmountChange: (String) -> Unit,
    onNoteChange: (String) -> Unit,
    onSubmit: () -> Unit,
) {
    val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode).trim()
    PrivateSmsLabeledTextField(
        value = amountInput,
        onValueChange = onAmountChange,
        label = stringResource(R.string.reminder_bill_payment_amount_label, currencyLabel),
        isError = showAmountError,
        errorMessage = amountErrorMessage,
        enabled = !isSavingPayment,
        singleLine = true,
        keyboardOptions =
            KeyboardOptions(
                keyboardType =
                    if (InrCurrencyFormatter.isZeroDecimalCurrency(currencyCode)) {
                        KeyboardType.Number
                    } else {
                        KeyboardType.Decimal
                    },
            ),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.PAYMENT_AMOUNT_INPUT),
    )
    if (showHiddenAmountHelper) {
        Text(
            text = stringResource(R.string.reminder_bill_payment_hidden_amount_helper),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.testTag(RemindersTestTags.PAYMENT_HIDDEN_AMOUNT_HELPER),
        )
    }
    PrivateSmsLabeledTextField(
        value = noteInput,
        onValueChange = onNoteChange,
        label = stringResource(R.string.reminder_bill_payment_note_label),
        enabled = !isSavingPayment,
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(RemindersTestTags.PAYMENT_NOTE_INPUT),
    )
    val savingLabel = stringResource(R.string.reminder_bill_payment_saving_cta)
    Button(
        onClick = onSubmit,
        enabled = canSubmit,
        modifier =
            Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .testTag(RemindersTestTags.PAYMENT_SAVE_BUTTON),
    ) {
        if (isSavingPayment) {
            AccessibleProgressIndicator(
                contentDescription = savingLabel,
                variant = AccessibleProgressIndicatorVariant.Circular,
                modifier =
                    Modifier
                        .size(18.dp)
                        .clearAndSetSemantics {
                            testTag = RemindersTestTags.PAYMENT_SAVE_PROGRESS
                        },
                strokeWidth = 2.dp,
                color = LocalContentColor.current,
            )
            Spacer(modifier = Modifier.width(8.dp))
            Text(savingLabel)
        } else {
            Text(stringResource(R.string.reminder_bill_payment_log_cta))
        }
    }
}

@Composable
private fun BillPaymentHistoryRow(
    payment: ReminderPaymentUiModel,
    hideBalances: Boolean,
    onRequestDelete: () -> Unit,
    onOpenPassbookTransaction: ((String) -> Unit)? = null,
) {
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    val amountDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = payment.amountPaise,
            hideBalances = hideBalances,
            hiddenAmountLabel = hiddenAmountLabel,
        )
    val linkedTxnId = payment.linkedTransactionId?.takeIf { it.isNotBlank() }
    val sourceLabel =
        when {
            payment.isAutoReconciled -> stringResource(R.string.reminder_bill_payment_source_auto_reconciled)
            linkedTxnId != null -> stringResource(R.string.reminder_bill_payment_source_manual_linked)
            else -> stringResource(R.string.reminder_bill_payment_source_manual)
        }
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = amountDisplay.visualText,
                style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurface,
                modifier =
                    if (hideBalances) {
                        Modifier.semantics { contentDescription = amountDisplay.spokenText }
                    } else {
                        Modifier
                    },
            )
            Text(
                text = "$sourceLabel · ${payment.formattedPaidAt}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            payment.note?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (linkedTxnId != null && onOpenPassbookTransaction != null) {
            IconButton(
                onClick = { onOpenPassbookTransaction(linkedTxnId) },
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .contextualActionSemantics(
                            visibleLabel = stringResource(R.string.reminder_bill_payment_open_passbook_action),
                            context = "${amountDisplay.spokenText}, $sourceLabel, ${payment.formattedPaidAt}",
                        ).testTag(RemindersTestTags.openPaymentPassbookButton(payment.paymentId)),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Outlined.OpenInNew,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }
        IconButton(
            onClick = onRequestDelete,
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .contextualActionSemantics(
                        visibleLabel = stringResource(R.string.reminder_bill_payment_delete_action),
                        context = "${amountDisplay.spokenText}, $sourceLabel, ${payment.formattedPaidAt}",
                    ).testTag(RemindersTestTags.deletePaymentButton(payment.paymentId)),
        ) {
            Icon(
                imageVector = Icons.Outlined.DeleteOutline,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun BillPaymentDeleteConfirmDialog(
    payment: ReminderPaymentUiModel,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
    isPastCycle: Boolean = false,
) {
    val hiddenAmountLabel = stringResource(R.string.reminder_bill_payment_amount_hidden_cd)
    val amountDisplay =
        InrCurrencyFormatter.formatMaskedAmountDisplay(
            paise = payment.amountPaise,
            hideBalances = hideBalances,
            hiddenAmountLabel = hiddenAmountLabel,
        )
    val bodyRes =
        when {
            isPastCycle && payment.isAutoReconciled -> R.string.reminder_bill_payment_delete_past_auto_confirm_body
            isPastCycle -> R.string.reminder_bill_payment_delete_past_manual_confirm_body
            payment.isAutoReconciled -> R.string.reminder_bill_payment_delete_auto_confirm_body
            else -> R.string.reminder_bill_payment_delete_manual_confirm_body
        }
    val impactSummary = stringResource(bodyRes, amountDisplay.visualText)
    val spokenImpactSummary = stringResource(bodyRes, amountDisplay.spokenText)
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.reminder_bill_payment_delete_confirm_title),
        impactSummary = impactSummary,
        impactSummaryContentDescription = if (hideBalances) spokenImpactSummary else null,
        confirmLabel = stringResource(R.string.reminders_delete_confirm_cta),
        cancelLabel = stringResource(R.string.reminders_delete_cancel_cta),
        dialogTestTag = RemindersTestTags.PAYMENT_DELETE_CONFIRM_DIALOG,
        confirmTestTag = RemindersTestTags.PAYMENT_DELETE_CONFIRM_BUTTON,
        dismissTestTag = RemindersTestTags.PAYMENT_DELETE_DISMISS_BUTTON,
        onDismiss = onDismiss,
        onConfirm = onConfirm,
    )
}
