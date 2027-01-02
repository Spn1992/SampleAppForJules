@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.offers

import android.app.Activity
import android.content.Context
import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridItemScope
import androidx.compose.foundation.lazy.grid.LazyGridScope
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.BookmarkBorder
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material.icons.outlined.NotificationsOff
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Sms
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ClipboardCopyResult
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleActionRowLayout
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.ContactAvatar
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionGuardState
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSearchField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PromoReenableConfirmationDialog
import com.mysmsapp.privatesms.core.designsystem.component.PromoUnsubscribeConfirmationDialog
import com.mysmsapp.privatesms.core.designsystem.component.RetryDismissErrorBanner
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.accessibleLabelWithContext
import com.mysmsapp.privatesms.core.designsystem.component.contextualActionSemantics
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.rememberNotificationPermissionGuard
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.PromoOptOutClassifier
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import java.util.Locale

object OffersTestTags {
    const val SCREEN = "offers_screen"
    const val TOP_BAR = "offers_top_bar"
    const val BACK_BUTTON = "offers_back_button"
    const val SEARCH_INPUT = "offers_search_input"
    const val FILTER_ALL_ACTIVE = "offers_filter_all_active"
    const val FILTER_EXPIRING_SOON = "offers_filter_expiring_soon"
    const val FILTER_SAVED = "offers_filter_saved"
    const val FILTER_USED = "offers_filter_used"
    const val FILTER_EXPIRED = "offers_filter_expired"
    const val FILTER_EXPIRED_BADGE = "offers_filter_expired_badge"
    const val CLEAR_EXPIRED_BUTTON = "offers_clear_expired_button"
    const val CLEAR_EXPIRED_CONFIRM_DIALOG = "offers_clear_expired_confirm_dialog"
    const val CLEAR_EXPIRED_CONFIRM_BUTTON = "offers_clear_expired_confirm_button"
    const val CLEAR_EXPIRED_DISMISS_BUTTON = "offers_clear_expired_dismiss_button"
    const val AUTO_REMIND_TOGGLE = "offers_auto_remind_toggle"
    const val SECONDARY_FILTERS_TOGGLE = "offers_secondary_filters_toggle"
    const val SECONDARY_FILTERS_BADGE = "offers_secondary_filters_badge"
    const val BRAND_FILTER_CHIP = "offers_brand_filter_chip"
    const val BRAND_FILTER_SHEET = "offers_brand_filter_sheet"
    const val SORT_CHIP = "offers_sort_chip"
    const val SORT_SHEET = "offers_sort_sheet"
    const val SORT_OPTIONS_GROUP = "offers_sort_options_group"
    const val CATEGORY_FILTERS_ROW = "offers_category_filters_row"
    const val VIEW_MODE_TOGGLE_GROUP = "offers_view_mode_toggle_group"
    const val VIEW_MODE_GRID = "offers_view_mode_grid"
    const val VIEW_MODE_BY_MERCHANT = "offers_view_mode_by_merchant"
    const val ERROR_BANNER = "offers_error_banner"
    const val ERROR_RETRY_BUTTON = "offers_error_retry_button"
    const val ERROR_DISMISS_BUTTON = "offers_error_dismiss_button"
    const val LOAD_ERROR_STATE = "offers_load_error_state"
    const val LOAD_ERROR_RETRY_BUTTON = "offers_load_error_retry_button"
    const val EXPIRING_BANNER = "offers_expiring_tonight_banner"
    const val COUPONS_GRID = "offers_coupons_grid"
    const val EMPTY_STATE = "offers_empty_state"
    const val DETAIL_SHEET = "offers_detail_sheet"
    const val SHEET_BOOKMARK_BUTTON = "offer_sheet_bookmark"
    const val SHEET_SHARE_BUTTON = "offer_sheet_share"
    const val SHEET_REMIND_BUTTON = "offer_sheet_remind"
    const val SHEET_REMIND_PROGRESS = "offer_sheet_remind_progress"
    const val SHEET_REMINDER_SUCCESS = "offer_sheet_reminder_success"
    const val SHEET_REMINDER_ERROR = "offer_sheet_reminder_error"
    const val SHEET_REMINDER_PERMISSION_BANNER = "offer_sheet_reminder_permission_banner"
    const val SHEET_REMINDER_OPEN_SETTINGS_BUTTON = "offer_sheet_reminder_open_settings_button"
    const val SHEET_OPEN_DEAL_BUTTON = "offer_sheet_open_deal"
    const val SHEET_ORIGINAL_SMS_BODY = "offer_sheet_original_sms_body"
    const val SHEET_DEAL_LINK_ERROR = "offer_sheet_deal_link_error"
    const val SHEET_EXPIRED_NOTICE = "offer_sheet_expired_notice"
    const val SHEET_UNSUBSCRIBE_BUTTON = "offer_sheet_unsubscribe"
    const val SHEET_OPTED_OUT_BANNER = "offer_sheet_opted_out_banner"
    const val SHEET_OPTED_OUT_BADGE = "offer_sheet_opted_out_badge"
    const val SHEET_OPT_OUT_UNDO_BUTTON = "offer_sheet_opt_out_undo"
    const val SHEET_UNSUBSCRIBE_ERROR = "offer_sheet_unsubscribe_error"
    const val SHEET_UNSUBSCRIBE_RETRY_BUTTON = "offer_sheet_unsubscribe_retry"
    const val SHEET_UNSUBSCRIBE_MUTE_LOCALLY_BUTTON = "offer_sheet_unsubscribe_mute_locally"
    const val SHEET_DESTRUCTIVE_DIVIDER = "offer_sheet_destructive_divider"
    const val DEAL_LINK_CONFIRM_DIALOG = "offer_deal_link_confirm_dialog"
    const val DEAL_LINK_CONFIRM_DESTINATION_HOST = "offer_deal_link_confirm_destination_host"
    const val DEAL_LINK_CONFIRM_URL = "offer_deal_link_confirm_url"
    const val DEAL_LINK_CONFIRM_RISK_SIGNALS = "offer_deal_link_confirm_risk_signals"
    const val DEAL_LINK_CONFIRM_OPEN = "offer_deal_link_confirm_open"
    const val DEAL_LINK_CONFIRM_OPEN_ONLY = "offer_deal_link_confirm_open_only"
    const val DEAL_LINK_CONFIRM_CANCEL = "offer_deal_link_confirm_cancel"

    fun dealLinkRiskChip(signal: OfferDealUrlRiskSignal): String = "offer_deal_link_risk_${signal.name.lowercase(Locale.ROOT)}"

    fun brandFilterChip(normalizedKey: String): String = "offers_brand_chip_$normalizedKey"

    fun brandFilterCountBadge(normalizedKey: String): String = "offers_brand_count_$normalizedKey"

    fun sortOptionRow(option: OfferSortOption): String = "offers_sort_option_${option.name.lowercase(Locale.ROOT)}"

    fun merchantHeader(merchantKey: String): String = "offers_merchant_header_$merchantKey"

    fun merchantCountBadge(merchantKey: String): String = "offers_merchant_count_$merchantKey"

    fun categoryFilterChip(category: OfferCategory): String = "offers_category_chip_${category.name.lowercase(Locale.ROOT)}"

    fun bookmarkButton(offerId: String): String = "offer_bookmark_$offerId"

    fun shareButton(offerId: String): String = "offer_share_$offerId"

    fun couponCard(offerId: String): String = "offer_card_$offerId"

    fun copyPill(offerId: String): String = "offer_copy_pill_$offerId"

    fun markUsedButton(offerId: String): String = "offer_mark_used_$offerId"

    fun viewSmsButton(offerId: String): String = "offer_view_sms_$offerId"

    fun moreActionsButton(offerId: String): String = "offer_more_$offerId"

    fun moreActionsMenu(offerId: String): String = "offer_more_menu_$offerId"
}

@Composable
@Suppress("LongParameterList")
fun OffersRoute(
    onBackClick: () -> Unit,
    onOpenSourceSms: (smsId: String, senderAddress: String) -> Unit,
    viewModel: OffersViewModel = hiltViewModel(),
    modifier: Modifier = Modifier,
    onScheduleExpiryReminder: (suspend (OfferExpiryReminderRequest) -> Unit)? = null,
    onCancelExpiryReminder: (suspend (reminderId: String) -> Unit)? = null,
    onScheduleExpiryRemindersBatch: (suspend (List<OfferExpiryReminderRequest>) -> Unit)? = null,
    onCancelExpiryRemindersBatch: (suspend (reminderIds: List<String>) -> Unit)? = null,
    isSmsRoleHeld: Boolean = true,
    activeSimLabel: String? = null,
    resolveOfferStopSim: (suspend (sourceSmsId: String) -> OfferStopSimTarget?)? = null,
    onSendStopSms: (suspend (senderAddress: String, sourceSmsId: String, subscriptionId: Int?) -> PromoStopSendResult)? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current

    SideEffect {
        viewModel.attachReminderBridge(
            onScheduleExpiryReminder = onScheduleExpiryReminder,
            onCancelExpiryReminder = onCancelExpiryReminder,
            onScheduleExpiryRemindersBatch = onScheduleExpiryRemindersBatch,
            onCancelExpiryRemindersBatch = onCancelExpiryRemindersBatch,
        )
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.onRefreshClock()
        onPauseOrDispose { }
    }

    OffersScreen(
        state = state,
        onBackClick = onBackClick,
        onQueryChange = viewModel::onQueryChange,
        onSelectFilter = viewModel::onSelectFilter,
        onSelectOffer = viewModel::onSelectOffer,
        onCopyCode = {},
        onCopyCodeWithResult = { code -> copyCouponCodeToClipboard(context, code) },
        onMarkAsUsed = viewModel::markAsUsed,
        onMarkAsActive = viewModel::markAsActive,
        onDismissOffer = viewModel::dismissOffer,
        onOpenSourceSms = onOpenSourceSms,
        modifier = modifier,
        events = viewModel.events,
        expiredClearEvents = viewModel.expiredClearEvents,
        onUndoStatusChange = viewModel::undoStatusChange,
        onUndoBookmarkRemoval = viewModel::undoBookmarkRemoval,
        onClearExpiredOffers = viewModel::clearExpiredOffers,
        onUndoClearExpiredOffers = viewModel::undoClearExpiredOffers,
        onToggleAutoRemindBookmarkedOffers = viewModel::setAutoRemindBookmarkedOffers,
        onDismissError = viewModel::clearError,
        onRetryError = viewModel::retryError,
        onSelectBrand = viewModel::onSelectBrand,
        onSelectCategory = viewModel::onSelectCategory,
        onSelectSort = viewModel::onSelectSort,
        onSelectViewMode = viewModel::onSelectViewMode,
        onToggleMerchantGroup = viewModel::onToggleMerchantGroup,
        onToggleBookmark = viewModel::toggleBookmark,
        onClearFilters = viewModel::onClearFilters,
        onScheduleExpiryReminder = onScheduleExpiryReminder,
        isSmsRoleHeld = isSmsRoleHeld,
        activeSimLabel = activeSimLabel,
        resolveOfferStopSim = resolveOfferStopSim,
        onSendStopSms = onSendStopSms,
        onRecordPromoOptOut = viewModel::recordPromoOptOut,
        onUndoPromoOptOut = viewModel::undoPromoOptOut,
        snackbarHostState = snackbarHostState,
    )
}

@Composable
@Suppress("LongParameterList")
fun OffersScreen(
    state: OffersUiState,
    onBackClick: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectFilter: (OfferFilterTab) -> Unit,
    onSelectOffer: (String?) -> Unit,
    onCopyCode: (String) -> Unit,
    onMarkAsUsed: (String) -> Unit,
    onMarkAsActive: (String) -> Unit,
    onDismissOffer: (String) -> Unit,
    onOpenSourceSms: (smsId: String, senderAddress: String) -> Unit,
    modifier: Modifier = Modifier,
    events: Flow<OffersUiEvent> = emptyFlow(),
    expiredClearEvents: Flow<ExpiredOffersClearedEvent> = emptyFlow(),
    onUndoStatusChange: (offerId: String, previousStatus: String) -> Unit = { _, _ -> },
    onUndoBookmarkRemoval: (offerId: String) -> Unit = {},
    onClearExpiredOffers: () -> Unit = {},
    onUndoClearExpiredOffers: (offerIds: List<String>) -> Unit = {},
    onToggleAutoRemindBookmarkedOffers: (Boolean) -> Unit = {},
    onDismissError: () -> Unit = {},
    onRetryError: () -> Unit = {},
    onSelectBrand: (String?) -> Unit = {},
    onSelectCategory: (OfferCategory?) -> Unit = {},
    onSelectSort: (OfferSortOption) -> Unit = {},
    onSelectViewMode: (OffersViewMode) -> Unit = {},
    onToggleMerchantGroup: (String) -> Unit = {},
    onToggleBookmark: (String) -> Unit = {},
    onClearFilters: () -> Unit = { onQueryChange("") },
    onShareOffer: ((OfferCardItem) -> Unit)? = null,
    onScheduleExpiryReminder: (suspend (OfferExpiryReminderRequest) -> Unit)? = null,
    nowEpochMillisProvider: () -> Long = { System.currentTimeMillis() },
    onRequestNotificationPermission: (((Boolean) -> Unit) -> Unit)? = null,
    onCopyCodeWithResult: ((String) -> ClipboardCopyResult)? = null,
    isSmsRoleHeld: Boolean = true,
    activeSimLabel: String? = null,
    resolveOfferStopSim: (suspend (sourceSmsId: String) -> OfferStopSimTarget?)? = null,
    onSendStopSms: (suspend (senderAddress: String, sourceSmsId: String, subscriptionId: Int?) -> PromoStopSendResult)? = null,
    onRecordPromoOptOut: (suspend (senderAddress: String, mode: PromoOptOutMode) -> Boolean)? = null,
    onUndoPromoOptOut: (suspend (senderAddress: String) -> Boolean)? = null,
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var activeSnackbarJob by remember { mutableStateOf<Job?>(null) }
    var showBrandPickerSheet by rememberSaveable { mutableStateOf(false) }
    var showSortPickerSheet by rememberSaveable { mutableStateOf(false) }
    var showClearExpiredConfirmDialog by rememberSaveable { mutableStateOf(false) }
    val hasActiveSecondaryFilters = state.selectedBrand != null || state.selectedCategory != null
    var secondaryFiltersExpanded by rememberSaveable { mutableStateOf(hasActiveSecondaryFilters) }

    LaunchedEffect(hasActiveSecondaryFilters) {
        if (hasActiveSecondaryFilters) {
            secondaryFiltersExpanded = true
        }
    }

    val showTransientSnackbar: (String) -> Unit = { message ->
        activeSnackbarJob?.cancel()
        snackbarHostState.currentSnackbarData?.dismiss()
        activeSnackbarJob =
            scope.launch {
                snackbarHostState.showSnackbar(message = message)
            }
    }

    val notificationPermissionGuard =
        rememberNotificationPermissionGuard(
            onRequestPermission = onRequestNotificationPermission,
        )

    val handleAutoRemindToggle =
        rememberAutoRemindToggleHandler(
            resources = resources,
            snackbarHostState = snackbarHostState,
            scope = scope,
            onReplaceSnackbarJob = { newJob ->
                activeSnackbarJob?.cancel()
                activeSnackbarJob = newJob
            },
            onToggleAutoRemindBookmarkedOffers = onToggleAutoRemindBookmarkedOffers,
            notificationPermissionGuard = notificationPermissionGuard,
        )

    val triggerCopyWithConfirmation: (String) -> Unit = { code ->
        val message =
            resolveCouponCopySnackbarMessage(
                resources = resources,
                code = code,
                onCopyCode = onCopyCode,
                onCopyCodeWithResult = onCopyCodeWithResult,
            )
        showTransientSnackbar(message)
    }

    val locale = LocalLocale.current.platformLocale
    val triggerShareOffer: (OfferCardItem) -> Unit = { offer ->
        if (onShareOffer != null) {
            onShareOffer(offer)
        } else {
            val resolvedExpiry = resolveOfferExpiryLabelForShare(resources, offer, locale)
            val chooserTitle = resources.getString(R.string.offers_share_chooser_title)
            val launched = launchShareOfferChooser(context, offer, resolvedExpiry, chooserTitle, resources)
            if (!launched) {
                showTransientSnackbar(resources.getString(R.string.offers_share_unavailable_snackbar))
            }
        }
    }

    OffersEventEffect(
        events = events,
        snackbarHostState = snackbarHostState,
        scope = scope,
        onReplaceSnackbarJob = { newJob ->
            activeSnackbarJob?.cancel()
            activeSnackbarJob = newJob
        },
        onUndoStatusChange = onUndoStatusChange,
        onUndoBookmarkRemoval = onUndoBookmarkRemoval,
    )

    OffersExpiredClearEventEffect(
        expiredClearEvents = expiredClearEvents,
        resources = resources,
        snackbarHostState = snackbarHostState,
        scope = scope,
        onReplaceSnackbarJob = { newJob ->
            activeSnackbarJob?.cancel()
            activeSnackbarJob = newJob
        },
        onUndoClearExpiredOffers = onUndoClearExpiredOffers,
    )

    SearchFilterBackHandler(
        hasActiveQuery = state.query.isNotBlank(),
        hasActiveFilters = state.hasActiveBackFilters(),
        onClearQuery = { onQueryChange("") },
        onClearFilters = {
            clearOffersBackFilters(
                state = state,
                onClearFilters = onClearFilters,
                onSelectBrand = onSelectBrand,
                onSelectCategory = onSelectCategory,
                onSelectFilter = onSelectFilter,
            )
        },
    )

    Scaffold(
        modifier =
            modifier
                .fillMaxSize()
                .testTag(OffersTestTags.SCREEN),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        topBar = {
            OffersTopBar(
                onBackClick = onBackClick,
                autoRemindBookmarkedOffers = state.autoRemindBookmarkedOffers,
                onToggleAutoRemindBookmarkedOffers = handleAutoRemindToggle,
            )
        },
    ) { innerPadding ->
        val bodyModifier =
            Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .imePadding()
        if (state.isLoading) {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                message = stringResource(R.string.offers_loading),
                modifier = bodyModifier,
            )
        } else {
            OffersBodyContent(
                state = state,
                secondaryFiltersExpanded = secondaryFiltersExpanded,
                onToggleSecondaryFilters = { secondaryFiltersExpanded = !secondaryFiltersExpanded },
                onQueryChange = onQueryChange,
                onSelectFilter = onSelectFilter,
                onOpenBrandPicker = { showBrandPickerSheet = true },
                onSelectCategory = onSelectCategory,
                onOpenSortPicker = { showSortPickerSheet = true },
                onDismissError = onDismissError,
                onClearFilters = onClearFilters,
                onClearExpiredOffers = { showClearExpiredConfirmDialog = true },
                onRetryError = onRetryError,
                onSelectOffer = onSelectOffer,
                onCopyCode = triggerCopyWithConfirmation,
                onMarkAsUsed = onMarkAsUsed,
                onMarkAsActive = onMarkAsActive,
                onToggleBookmark = onToggleBookmark,
                onShareOffer = triggerShareOffer,
                onOpenSourceSms = onOpenSourceSms,
                onSelectViewMode = onSelectViewMode,
                onToggleMerchantGroup = onToggleMerchantGroup,
                modifier = bodyModifier,
            )
        }
    }

    val selectedOffer = state.selectedOffer
    if (selectedOffer != null) {
        OfferDetailSheetHost(
            selectedOffer = selectedOffer,
            onSelectOffer = onSelectOffer,
            onCopyCode = triggerCopyWithConfirmation,
            onOpenSourceSms = onOpenSourceSms,
            onMarkAsActive = onMarkAsActive,
            onMarkAsUsed = onMarkAsUsed,
            onDismissOffer = onDismissOffer,
            onToggleBookmark = onToggleBookmark,
            onShareOffer = triggerShareOffer,
            onScheduleExpiryReminder = onScheduleExpiryReminder,
            nowEpochMillisProvider = nowEpochMillisProvider,
            notificationPermissionGuard = notificationPermissionGuard,
            optedOutSendersByKey = state.optedOutSendersByKey,
            isSmsRoleHeld = isSmsRoleHeld,
            activeSimLabel = activeSimLabel,
            resolveOfferStopSim = resolveOfferStopSim,
            onSendStopSms = onSendStopSms,
            onRecordPromoOptOut = onRecordPromoOptOut,
            onUndoPromoOptOut = onUndoPromoOptOut,
            onShowSnackbar = showTransientSnackbar,
        )
    }

    if (showBrandPickerSheet) {
        OffersBrandFilterSheet(
            brands = state.availableBrands,
            selectedBrand = state.selectedBrand,
            onSelectBrand = { normalizedKey ->
                onSelectBrand(normalizedKey)
                showBrandPickerSheet = false
            },
            onDismiss = { showBrandPickerSheet = false },
        )
    }

    if (showSortPickerSheet) {
        OffersSortSheet(
            selectedSort = state.selectedSort,
            onSelectSort = { option ->
                onSelectSort(option)
                showSortPickerSheet = false
            },
            onDismiss = { showSortPickerSheet = false },
        )
    }

    val visibleExpiredCount = computeVisibleExpiredCount(state)
    if (showClearExpiredConfirmDialog && visibleExpiredCount > 0) {
        OffersClearExpiredConfirmDialog(
            visibleExpiredCount = visibleExpiredCount,
            hasActiveFilters = state.hasActiveFilters,
            onConfirm = {
                showClearExpiredConfirmDialog = false
                onClearExpiredOffers()
            },
            onDismiss = { showClearExpiredConfirmDialog = false },
        )
    }
}

private fun computeVisibleExpiredCount(state: OffersUiState): Int =
    if (state.selectedFilter == OfferFilterTab.EXPIRED) {
        state.visibleOffers.size + if (state.expiringTonightFeatured != null) 1 else 0
    } else {
        0
    }

@Composable
@Suppress("LongParameterList")
internal fun OffersExpiredClearEventEffect(
    expiredClearEvents: Flow<ExpiredOffersClearedEvent>,
    resources: android.content.res.Resources,
    snackbarHostState: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
    onReplaceSnackbarJob: (Job) -> Unit,
    onUndoClearExpiredOffers: (offerIds: List<String>) -> Unit,
) {
    val latestUndoClearExpired by rememberUpdatedState(onUndoClearExpiredOffers)
    val latestReplaceJob by rememberUpdatedState(onReplaceSnackbarJob)
    val undoLabel = stringResource(R.string.offers_dismissed_undo)
    val accessibilityManager = LocalAccessibilityManager.current
    LaunchedEffect(expiredClearEvents) {
        expiredClearEvents.collect { event ->
            val count = event.clearedOfferIds.size
            if (count <= 0) return@collect
            val message = resources.getQuantityString(R.plurals.offers_cleared_expired_snackbar, count, count)
            snackbarHostState.currentSnackbarData?.dismiss()
            val job =
                scope.launch {
                    val result =
                        showAccessibleActionSnackbar(
                            snackbarHostState = snackbarHostState,
                            accessibilityManager = accessibilityManager,
                            message = message,
                            actionLabel = undoLabel,
                        )
                    if (result == SnackbarResult.ActionPerformed) {
                        latestUndoClearExpired(event.clearedOfferIds)
                    }
                }
            latestReplaceJob(job)
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun rememberAutoRemindToggleHandler(
    resources: android.content.res.Resources,
    snackbarHostState: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
    onReplaceSnackbarJob: (Job) -> Unit,
    onToggleAutoRemindBookmarkedOffers: (Boolean) -> Unit,
    notificationPermissionGuard: NotificationPermissionGuardState,
): (Boolean) -> Unit {
    val accessibilityManager = LocalAccessibilityManager.current
    val showSnackbar: (String) -> Unit = { message ->
        snackbarHostState.currentSnackbarData?.dismiss()
        onReplaceSnackbarJob(scope.launch { snackbarHostState.showSnackbar(message = message) })
    }
    val showPermissionDeniedNotice: () -> Unit = {
        snackbarHostState.currentSnackbarData?.dismiss()
        onReplaceSnackbarJob(
            scope.launch {
                val result =
                    showAccessibleActionSnackbar(
                        snackbarHostState = snackbarHostState,
                        accessibilityManager = accessibilityManager,
                        message = resources.getString(R.string.offers_auto_remind_permission_denied_snackbar),
                        actionLabel = resources.getString(R.string.offers_auto_remind_open_settings),
                    )
                if (result == SnackbarResult.ActionPerformed) {
                    notificationPermissionGuard.openSettings()
                }
            },
        )
    }
    return { enabled ->
        if (!enabled) {
            onToggleAutoRemindBookmarkedOffers(false)
            showSnackbar(resources.getString(R.string.offers_auto_remind_disabled_snackbar))
        } else {
            notificationPermissionGuard.requestPermission { granted ->
                if (granted) {
                    onToggleAutoRemindBookmarkedOffers(true)
                    showSnackbar(resources.getString(R.string.offers_auto_remind_enabled_snackbar))
                } else {
                    showPermissionDeniedNotice()
                }
            }
        }
    }
}

@Composable
private fun OffersClearExpiredConfirmDialog(
    visibleExpiredCount: Int,
    hasActiveFilters: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    val impactSummary =
        if (hasActiveFilters) {
            pluralStringResource(
                R.plurals.offers_clear_expired_confirm_filtered_body,
                visibleExpiredCount,
                visibleExpiredCount,
            )
        } else {
            pluralStringResource(
                R.plurals.offers_clear_expired_confirm_all_body,
                visibleExpiredCount,
                visibleExpiredCount,
            )
        }
    DestructiveActionConfirmDialog(
        title = stringResource(R.string.offers_clear_expired_confirm_title),
        impactSummary = impactSummary,
        confirmLabel = stringResource(R.string.offers_clear_expired_action),
        onConfirm = onConfirm,
        onDismiss = onDismiss,
        dialogTestTag = OffersTestTags.CLEAR_EXPIRED_CONFIRM_DIALOG,
        confirmTestTag = OffersTestTags.CLEAR_EXPIRED_CONFIRM_BUTTON,
        dismissTestTag = OffersTestTags.CLEAR_EXPIRED_DISMISS_BUTTON,
    )
}

@Composable
@Suppress("LongParameterList")
private fun OffersBodyContent(
    state: OffersUiState,
    secondaryFiltersExpanded: Boolean,
    onToggleSecondaryFilters: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectFilter: (OfferFilterTab) -> Unit,
    onOpenBrandPicker: () -> Unit,
    onSelectCategory: (OfferCategory?) -> Unit,
    onOpenSortPicker: () -> Unit,
    onDismissError: () -> Unit,
    onClearFilters: () -> Unit,
    onClearExpiredOffers: () -> Unit,
    onRetryError: () -> Unit,
    onSelectOffer: (String?) -> Unit,
    onCopyCode: (String) -> Unit,
    onMarkAsUsed: (String) -> Unit,
    onMarkAsActive: (String) -> Unit,
    onToggleBookmark: (String) -> Unit,
    onShareOffer: (OfferCardItem) -> Unit,
    onOpenSourceSms: (smsId: String, senderAddress: String) -> Unit,
    onSelectViewMode: (OffersViewMode) -> Unit,
    onToggleMerchantGroup: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val showFullErrorState = state.hasLoadError
    val resolvedErrorMessage =
        state.errorMessageRes?.let { stringResource(it) } ?: state.errorMessage
    val inlineErrorMessage =
        if (!resolvedErrorMessage.isNullOrBlank() && !showFullErrorState) {
            resolvedErrorMessage
        } else {
            null
        }

    when {
        state.hasLoadError -> {
            OffersScrollableHeaderBody(
                state = state,
                secondaryFiltersExpanded = secondaryFiltersExpanded,
                onToggleSecondaryFilters = onToggleSecondaryFilters,
                onQueryChange = onQueryChange,
                onSelectFilter = onSelectFilter,
                onOpenBrandPicker = onOpenBrandPicker,
                onSelectCategory = onSelectCategory,
                onOpenSortPicker = onOpenSortPicker,
                inlineErrorMessage = inlineErrorMessage,
                onRetryError = onRetryError,
                onDismissError = onDismissError,
                modifier = modifier,
            ) {
                OffersLoadErrorState(
                    onRetry = onRetryError,
                    modifier = Modifier.fillMaxWidth().padding(vertical = 16.dp),
                )
            }
        }

        state.expiringTonightFeatured == null && state.visibleOffers.isEmpty() -> {
            OffersScrollableHeaderBody(
                state = state,
                secondaryFiltersExpanded = secondaryFiltersExpanded,
                onToggleSecondaryFilters = onToggleSecondaryFilters,
                onQueryChange = onQueryChange,
                onSelectFilter = onSelectFilter,
                onOpenBrandPicker = onOpenBrandPicker,
                onSelectCategory = onSelectCategory,
                onOpenSortPicker = onOpenSortPicker,
                inlineErrorMessage = inlineErrorMessage,
                onRetryError = onRetryError,
                onDismissError = onDismissError,
                modifier = modifier,
            ) {
                if (state.selectedFilter == OfferFilterTab.EXPIRED && !state.hasActiveFilters) {
                    AccessibleStatePlaceholder(
                        kind = AccessibleStatePlaceholderKind.Empty,
                        title = stringResource(R.string.offers_empty_expired_title),
                        message = stringResource(R.string.offers_empty_expired_body),
                        icon = Icons.Outlined.History,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 24.dp)
                                .testTag(OffersTestTags.EMPTY_STATE),
                    )
                } else {
                    OffersEmptyState(
                        selectedFilter = state.selectedFilter,
                        hasSearchQuery = state.query.isNotBlank(),
                        onClearSearch = { onQueryChange("") },
                        hasActiveFilters = state.hasActiveFilters,
                        onClearFilters = onClearFilters,
                        scrollable = false,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 8.dp, vertical = 24.dp),
                    )
                }
            }
        }

        else -> {
            OffersContentGrid(
                state = state,
                secondaryFiltersExpanded = secondaryFiltersExpanded,
                onToggleSecondaryFilters = onToggleSecondaryFilters,
                onQueryChange = onQueryChange,
                onSelectFilter = onSelectFilter,
                onOpenBrandPicker = onOpenBrandPicker,
                onSelectCategory = onSelectCategory,
                onOpenSortPicker = onOpenSortPicker,
                inlineErrorMessage = inlineErrorMessage,
                onRetryError = onRetryError,
                onDismissError = onDismissError,
                onSelectOffer = onSelectOffer,
                onCopyCode = onCopyCode,
                onMarkAsUsed = onMarkAsUsed,
                onMarkAsActive = onMarkAsActive,
                onToggleBookmark = onToggleBookmark,
                onShareOffer = onShareOffer,
                onOpenSourceSms = onOpenSourceSms,
                onClearExpiredOffers = onClearExpiredOffers,
                onSelectViewMode = onSelectViewMode,
                onToggleMerchantGroup = onToggleMerchantGroup,
                modifier = modifier,
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun OffersScrollableHeaderBody(
    state: OffersUiState,
    secondaryFiltersExpanded: Boolean,
    onToggleSecondaryFilters: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectFilter: (OfferFilterTab) -> Unit,
    onOpenBrandPicker: () -> Unit,
    onSelectCategory: (OfferCategory?) -> Unit,
    onOpenSortPicker: () -> Unit,
    inlineErrorMessage: String?,
    onRetryError: () -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
    bodyContent: @Composable () -> Unit,
) {
    Column(
        modifier =
            modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        OffersSearchBar(
            query = state.query,
            onQueryChange = onQueryChange,
        )
        OffersFilterRow(
            selectedFilter = state.selectedFilter,
            expiredCount = state.expiredCount,
            onSelectFilter = onSelectFilter,
        )
        if (state.showSecondaryFilters) {
            OffersSecondaryFiltersSection(
                expanded = secondaryFiltersExpanded,
                onToggleExpanded = onToggleSecondaryFilters,
                brands = state.availableBrands,
                selectedBrand = state.selectedBrand,
                onOpenBrandPicker = onOpenBrandPicker,
                categories = state.availableCategories,
                selectedCategory = state.selectedCategory,
                onSelectCategory = onSelectCategory,
                selectedSort = state.selectedSort,
                onOpenSortPicker = onOpenSortPicker,
            )
        }
        if (inlineErrorMessage != null) {
            RetryDismissErrorBanner(
                message = inlineErrorMessage,
                canRetry = state.canRetryError,
                onRetry = onRetryError,
                onDismiss = onDismissError,
                retryLabel = stringResource(R.string.offers_error_retry),
                dismissLabel = stringResource(R.string.offers_error_dismiss),
                bannerTestTag = OffersTestTags.ERROR_BANNER,
                retryButtonTestTag = OffersTestTags.ERROR_RETRY_BUTTON,
                dismissButtonTestTag = OffersTestTags.ERROR_DISMISS_BUTTON,
            )
        }
        bodyContent()
    }
}

private enum class OfferUnsubscribeRetryAction {
    SEND_STOP_SMS,
    PERSIST_STOP_SENT,
    PERSIST_LOCAL_MUTE,
    CLEAR_OPT_OUT,
}

private val OfferDealUrlAssessmentSaver: Saver<OfferDealUrlAssessment?, Any> =
    Saver(
        save = { assessment ->
            assessment?.let { value ->
                ArrayList<String>(4 + value.riskSignals.size).apply {
                    add(value.normalizedUrl)
                    add(value.displayUrl)
                    add(value.destinationHost)
                    add(value.riskLevel.name)
                    value.riskSignals.forEach { signal -> add(signal.name) }
                }
            }
        },
        restore = { raw ->
            val values = raw as? List<*> ?: return@Saver null
            val normalizedUrl = values.getOrNull(0) as? String ?: return@Saver null
            val displayUrl = values.getOrNull(1) as? String ?: return@Saver null
            val destinationHost = values.getOrNull(2) as? String ?: return@Saver null
            val riskLevelName = values.getOrNull(3) as? String ?: return@Saver null
            val riskLevel =
                OfferDealUrlRiskLevel.entries.firstOrNull { it.name == riskLevelName } ?: return@Saver null
            val riskSignals =
                values.drop(4).mapNotNull { entry ->
                    val name = entry as? String ?: return@mapNotNull null
                    OfferDealUrlRiskSignal.entries.firstOrNull { it.name == name }
                }
            OfferDealUrlAssessment(
                normalizedUrl = normalizedUrl,
                displayUrl = displayUrl,
                destinationHost = destinationHost,
                riskSignals = riskSignals,
                riskLevel = riskLevel,
            )
        },
    )

@Composable
@Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
private fun OfferDetailSheetHost(
    selectedOffer: OfferCardItem,
    onSelectOffer: (String?) -> Unit,
    onCopyCode: (String) -> Unit,
    onOpenSourceSms: (smsId: String, senderAddress: String) -> Unit,
    onMarkAsActive: (String) -> Unit,
    onMarkAsUsed: (String) -> Unit,
    onDismissOffer: (String) -> Unit,
    onToggleBookmark: (String) -> Unit,
    onShareOffer: (OfferCardItem) -> Unit,
    onScheduleExpiryReminder: (suspend (OfferExpiryReminderRequest) -> Unit)?,
    nowEpochMillisProvider: () -> Long,
    notificationPermissionGuard: NotificationPermissionGuardState,
    optedOutSendersByKey: Map<String, PromoOptOutRecord>,
    isSmsRoleHeld: Boolean,
    activeSimLabel: String?,
    resolveOfferStopSim: (suspend (sourceSmsId: String) -> OfferStopSimTarget?)?,
    onSendStopSms: (suspend (senderAddress: String, sourceSmsId: String, subscriptionId: Int?) -> PromoStopSendResult)?,
    onRecordPromoOptOut: (suspend (senderAddress: String, mode: PromoOptOutMode) -> Boolean)?,
    onUndoPromoOptOut: (suspend (senderAddress: String) -> Boolean)?,
    onShowSnackbar: (String) -> Unit,
) {
    val context = LocalContext.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var isSchedulingReminder by remember(selectedOffer.offerId) { mutableStateOf(false) }
    var reminderSuccessMessage by rememberSaveable(selectedOffer.offerId) { mutableStateOf<String?>(null) }
    var reminderErrorMessage by rememberSaveable(selectedOffer.offerId) { mutableStateOf<String?>(null) }
    var reminderPermissionDenied by rememberSaveable(selectedOffer.offerId) { mutableStateOf(false) }
    var pendingDealUrlAssessment by
        rememberSaveable(selectedOffer.offerId, stateSaver = OfferDealUrlAssessmentSaver) {
            mutableStateOf<OfferDealUrlAssessment?>(null)
        }
    var dealLinkErrorMessage by rememberSaveable(selectedOffer.offerId) { mutableStateOf<String?>(null) }
    var showUnsubscribeConfirmDialog by rememberSaveable(selectedOffer.offerId) { mutableStateOf(false) }
    var pendingReenableOptOutModeName by rememberSaveable(selectedOffer.offerId) { mutableStateOf<String?>(null) }
    var isUnsubscribing by remember(selectedOffer.offerId) { mutableStateOf(false) }
    var unsubscribeErrorMessage by rememberSaveable(selectedOffer.offerId) { mutableStateOf<String?>(null) }
    var unsubscribeRetryActionName by rememberSaveable(selectedOffer.offerId) { mutableStateOf<String?>(null) }
    val unsubscribeRetryAction =
        unsubscribeRetryActionName?.let { name ->
            OfferUnsubscribeRetryAction.entries.firstOrNull { it.name == name }
        }
    val pendingReenableOptOutMode =
        pendingReenableOptOutModeName?.let { name ->
            PromoOptOutMode.entries.firstOrNull { it.name == name }
        }
    var localOptOutOverrides by remember { mutableStateOf<Map<String, PromoOptOutRecord?>>(emptyMap()) }
    val currentResolveOfferStopSim by rememberUpdatedState(resolveOfferStopSim)
    var resolvedStopSimTarget by
        remember(selectedOffer.sourceSmsId) {
            mutableStateOf<OfferStopSimTarget?>(null)
        }

    LaunchedEffect(selectedOffer.sourceSmsId, resolveOfferStopSim != null) {
        val resolver = currentResolveOfferStopSim ?: return@LaunchedEffect
        resolvedStopSimTarget =
            runCatching { resolver(selectedOffer.sourceSmsId) }
                .getOrElse { throwable ->
                    if (throwable is CancellationException) throw throwable
                    null
                }
    }
    val senderKey = PromoOptOutClassifier.normalizeSenderKey(selectedOffer.senderAddress)
    val effectiveOptOutRecord =
        if (onRecordPromoOptOut != null) {
            optedOutSendersByKey[senderKey]
        } else if (senderKey in localOptOutOverrides) {
            localOptOutOverrides[senderKey]
        } else {
            optedOutSendersByKey[senderKey]
        }
    LaunchedEffect(notificationPermissionGuard.canPostNotifications) {
        if (notificationPermissionGuard.canPostNotifications) {
            reminderPermissionDenied = false
        }
    }
    val showReminderPermissionBlocked =
        reminderPermissionDenied && !notificationPermissionGuard.canPostNotifications

    val openVerifiedDealUrl: (String) -> Unit = { url ->
        pendingDealUrlAssessment = null
        val launched = OfferDealLinkHelper.launchDealUrlIntent(context, url)
        dealLinkErrorMessage =
            if (launched) {
                null
            } else {
                resources.getString(R.string.offers_deal_link_unavailable_error)
            }
    }

    val canScheduleReminder =
        onScheduleExpiryReminder != null &&
            OfferShareAndReminderHelper.canScheduleExpiryReminder(
                offer = selectedOffer,
                nowEpochMillis = nowEpochMillisProvider(),
            )
    val recordOptOutLocallyOrPersist: suspend (String, PromoOptOutMode) -> Boolean = { sender, mode ->
        if (onRecordPromoOptOut != null) {
            runCatching { onRecordPromoOptOut(sender, mode) }
                .getOrElse { throwable ->
                    if (throwable is CancellationException) throw throwable
                    false
                }
        } else {
            localOptOutOverrides =
                localOptOutOverrides +
                (
                    senderKey to
                        PromoOptOutRecord(
                            normalizedSenderKey = senderKey,
                            rawSender = sender.trim(),
                            mode = mode,
                            optedOutAtEpochMillis = nowEpochMillisProvider(),
                        )
                )
            true
        }
    }

    val clearOptOutLocallyOrPersist: suspend (String) -> Boolean = { sender ->
        if (onUndoPromoOptOut != null) {
            runCatching { onUndoPromoOptOut(sender) }
                .getOrElse { throwable ->
                    if (throwable is CancellationException) throw throwable
                    false
                }
        } else {
            localOptOutOverrides = localOptOutOverrides + (senderKey to null)
            true
        }
    }

    val performPersistStopSentOptOut: () -> Unit = {
        if (!isUnsubscribing) {
            unsubscribeErrorMessage = null
            unsubscribeRetryActionName = null
            val sender = selectedOffer.senderAddress
            isUnsubscribing = true
            scope.launch {
                try {
                    val persisted = recordOptOutLocallyOrPersist(sender, PromoOptOutMode.STOP_SMS_SENT)
                    if (persisted) {
                        onShowSnackbar(resources.getString(R.string.offers_unsubscribe_stop_sent_snackbar))
                    } else {
                        unsubscribeErrorMessage =
                            resources.getString(R.string.offers_unsubscribe_stop_sent_storage_error)
                        unsubscribeRetryActionName = OfferUnsubscribeRetryAction.PERSIST_STOP_SENT.name
                    }
                } finally {
                    isUnsubscribing = false
                }
            }
        }
    }

    val performSendStopSms: () -> Unit = {
        if (!isUnsubscribing) {
            showUnsubscribeConfirmDialog = false
            unsubscribeErrorMessage = null
            unsubscribeRetryActionName = null
            val sender = selectedOffer.senderAddress
            val sourceSmsId = selectedOffer.sourceSmsId
            val resolvedSubscriptionId = resolvedStopSimTarget?.subscriptionId
            isUnsubscribing = true
            scope.launch {
                try {
                    val result =
                        if (onSendStopSms != null) {
                            runCatching { onSendStopSms(sender, sourceSmsId, resolvedSubscriptionId) }
                                .getOrElse { throwable ->
                                    if (throwable is CancellationException) throw throwable
                                    PromoStopSendResult.Failed(PromoStopSendFailureReason.UNKNOWN)
                                }
                        } else {
                            PromoStopSendResult.Sent
                        }
                    when (result) {
                        PromoStopSendResult.Sent -> {
                            val persisted = recordOptOutLocallyOrPersist(sender, PromoOptOutMode.STOP_SMS_SENT)
                            if (persisted) {
                                onShowSnackbar(resources.getString(R.string.offers_unsubscribe_stop_sent_snackbar))
                            } else {
                                unsubscribeErrorMessage =
                                    resources.getString(R.string.offers_unsubscribe_stop_sent_storage_error)
                                unsubscribeRetryActionName = OfferUnsubscribeRetryAction.PERSIST_STOP_SENT.name
                            }
                        }
                        is PromoStopSendResult.Failed -> {
                            unsubscribeErrorMessage = result.resolveUserMessage(resources)
                            unsubscribeRetryActionName = OfferUnsubscribeRetryAction.SEND_STOP_SMS.name
                        }
                    }
                } finally {
                    isUnsubscribing = false
                }
            }
        }
    }

    val performLocalPromoMute: () -> Unit = {
        if (!isUnsubscribing) {
            showUnsubscribeConfirmDialog = false
            unsubscribeErrorMessage = null
            unsubscribeRetryActionName = null
            val sender = selectedOffer.senderAddress
            isUnsubscribing = true
            scope.launch {
                try {
                    val persisted = recordOptOutLocallyOrPersist(sender, PromoOptOutMode.LOCAL_PROMO_MUTE)
                    if (persisted) {
                        onShowSnackbar(resources.getString(R.string.offers_unsubscribe_local_mute_snackbar))
                    } else {
                        unsubscribeErrorMessage =
                            resources.getString(R.string.offers_unsubscribe_local_mute_storage_error)
                        unsubscribeRetryActionName = OfferUnsubscribeRetryAction.PERSIST_LOCAL_MUTE.name
                    }
                } finally {
                    isUnsubscribing = false
                }
            }
        }
    }

    val performReenableAlerts: () -> Unit = {
        if (!isUnsubscribing) {
            pendingReenableOptOutModeName = null
            unsubscribeErrorMessage = null
            unsubscribeRetryActionName = null
            val sender = selectedOffer.senderAddress
            isUnsubscribing = true
            scope.launch {
                try {
                    val cleared = clearOptOutLocallyOrPersist(sender)
                    if (cleared) {
                        onShowSnackbar(resources.getString(R.string.offers_unsubscribe_undo_snackbar))
                    } else {
                        unsubscribeErrorMessage =
                            resources.getString(R.string.offers_unsubscribe_undo_storage_error)
                        unsubscribeRetryActionName = OfferUnsubscribeRetryAction.CLEAR_OPT_OUT.name
                    }
                } finally {
                    isUnsubscribing = false
                }
            }
        }
    }

    OfferDetailSheet(
        offer = selectedOffer,
        onDismissSheet = { onSelectOffer(null) },
        onCopyCode = onCopyCode,
        onOpenSourceSms = {
            onSelectOffer(null)
            onOpenSourceSms(selectedOffer.sourceSmsId, selectedOffer.senderAddress)
        },
        onToggleUsed = {
            if (selectedOffer.isUsed) {
                if (selectedOffer.canRestoreToActive) {
                    onMarkAsActive(selectedOffer.offerId)
                }
            } else {
                onMarkAsUsed(selectedOffer.offerId)
            }
            onSelectOffer(null)
        },
        onDismissOffer = {
            val dismissedOfferId = selectedOffer.offerId
            onSelectOffer(null)
            onDismissOffer(dismissedOfferId)
        },
        onToggleBookmark = { onToggleBookmark(selectedOffer.offerId) },
        onShareOffer = { onShareOffer(selectedOffer) },
        canScheduleReminder = canScheduleReminder,
        isSchedulingReminder = isSchedulingReminder,
        reminderSuccessMessage = reminderSuccessMessage,
        reminderErrorMessage = reminderErrorMessage,
        showReminderPermissionBlocked = showReminderPermissionBlocked,
        onOpenNotificationSettings = notificationPermissionGuard::openSettings,
        onRemindBeforeExpiry = {
            val scheduler = onScheduleExpiryReminder ?: return@OfferDetailSheet
            val request =
                OfferShareAndReminderHelper.buildExpiryReminderRequest(
                    offer = selectedOffer,
                    nowEpochMillis = nowEpochMillisProvider(),
                )
            if (request == null) {
                reminderSuccessMessage = null
                reminderErrorMessage = resources.getString(R.string.offers_reminder_schedule_error)
                return@OfferDetailSheet
            }
            notificationPermissionGuard.requestPermission { granted ->
                if (!granted) {
                    reminderSuccessMessage = null
                    reminderErrorMessage = null
                    reminderPermissionDenied = true
                    return@requestPermission
                }
                reminderPermissionDenied = false
                reminderSuccessMessage = null
                reminderErrorMessage = null
                isSchedulingReminder = true
                scope.launch {
                    val result = runCatching { scheduler(request) }
                    isSchedulingReminder = false
                    result
                        .onSuccess {
                            reminderSuccessMessage =
                                resources.getString(
                                    R.string.offers_reminder_scheduled_snackbar,
                                    selectedOffer.merchantDisplayName,
                                )
                        }.onFailure { throwable ->
                            if (throwable is CancellationException) throw throwable
                            reminderSuccessMessage = null
                            reminderErrorMessage = resources.getString(R.string.offers_reminder_schedule_error)
                        }
                }
            }
        },
        dealLinkErrorMessage = dealLinkErrorMessage,
        onRequestOpenDealUrl = { candidateUrl ->
            val assessment = OfferDealLinkHelper.assessDealUrl(candidateUrl)
            if (assessment != null) {
                dealLinkErrorMessage = null
                pendingDealUrlAssessment = assessment
            }
        },
        optOutRecord = effectiveOptOutRecord,
        unsubscribeErrorMessage = unsubscribeErrorMessage,
        isUnsubscribing = isUnsubscribing,
        onRequestUnsubscribe = {
            unsubscribeErrorMessage = null
            unsubscribeRetryActionName = null
            showUnsubscribeConfirmDialog = true
        },
        onUndoUnsubscribe = {
            unsubscribeErrorMessage = null
            unsubscribeRetryActionName = null
            effectiveOptOutRecord?.let { record ->
                pendingReenableOptOutModeName = record.mode.name
            }
        },
        onRetryUnsubscribe = {
            when (unsubscribeRetryAction) {
                OfferUnsubscribeRetryAction.PERSIST_STOP_SENT -> performPersistStopSentOptOut()
                OfferUnsubscribeRetryAction.PERSIST_LOCAL_MUTE -> performLocalPromoMute()
                OfferUnsubscribeRetryAction.CLEAR_OPT_OUT -> performReenableAlerts()
                OfferUnsubscribeRetryAction.SEND_STOP_SMS, null -> performSendStopSms()
            }
        },
        onMuteLocallyInstead = performLocalPromoMute,
        showMuteLocallyFallback =
            unsubscribeRetryAction == null ||
                unsubscribeRetryAction == OfferUnsubscribeRetryAction.SEND_STOP_SMS,
    )

    if (showUnsubscribeConfirmDialog) {
        val effectiveStopSimLabel =
            resolvedStopSimTarget?.simLabel?.takeIf { it.isNotBlank() } ?: activeSimLabel
        PromoUnsubscribeConfirmationDialog(
            senderAddress = selectedOffer.senderAddress,
            isSmsRoleHeld = isSmsRoleHeld,
            simSlotLabel = effectiveStopSimLabel,
            isBusy = isUnsubscribing,
            onConfirmSendStop = performSendStopSms,
            onConfirmLocalMute = performLocalPromoMute,
            onDismiss = { showUnsubscribeConfirmDialog = false },
        )
    }

    if (pendingReenableOptOutMode != null && effectiveOptOutRecord != null) {
        PromoReenableConfirmationDialog(
            senderAddress = selectedOffer.senderAddress,
            mode = pendingReenableOptOutMode,
            isBusy = isUnsubscribing,
            onConfirm = performReenableAlerts,
            onDismiss = { pendingReenableOptOutModeName = null },
        )
    }

    val assessmentToConfirm = pendingDealUrlAssessment
    if (assessmentToConfirm != null) {
        OfferDealLinkConfirmationDialog(
            assessment = assessmentToConfirm,
            couponCode = selectedOffer.couponCode,
            onOpenLink = { openVerifiedDealUrl(assessmentToConfirm.normalizedUrl) },
            onCopyCodeAndOpen = {
                selectedOffer.couponCode?.takeIf { it.isNotBlank() }?.let(onCopyCode)
                openVerifiedDealUrl(assessmentToConfirm.normalizedUrl)
            },
            onDismiss = { pendingDealUrlAssessment = null },
        )
    }
}

@Composable
internal fun OffersTopBar(
    onBackClick: () -> Unit,
    title: String = stringResource(R.string.offers_title),
    subtitle: String = stringResource(R.string.offers_subtitle),
    autoRemindBookmarkedOffers: Boolean = true,
    onToggleAutoRemindBookmarkedOffers: ((Boolean) -> Unit)? = null,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val isLargeFont = LocalDensity.current.fontScale >= 1.4f
    Row(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(
                    start = if (isLargeFont) 4.dp else 8.dp,
                    end = 8.dp,
                    top = if (isLargeFont) 4.dp else 12.dp,
                    bottom = if (isLargeFont) 2.dp else 6.dp,
                ).testTag(OffersTestTags.TOP_BAR),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBackClick,
            modifier =
                Modifier
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                    .testTag(OffersTestTags.BACK_BUTTON),
        ) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = stringResource(R.string.offers_back_cd),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Spacer(modifier = Modifier.width(if (isLargeFont) 2.dp else 4.dp))
        Column(modifier = Modifier.weight(1f)) {
            SectionHeader(
                title = title,
                style = MaterialTheme.typography.headlineSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = extendedColors.subtleText,
            )
        }
        if (onToggleAutoRemindBookmarkedOffers != null) {
            Spacer(modifier = Modifier.width(4.dp))
            OffersAutoRemindToggle(
                enabled = autoRemindBookmarkedOffers,
                onToggle = onToggleAutoRemindBookmarkedOffers,
            )
        }
    }
}

@Composable
private fun OffersAutoRemindToggle(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val isLargeFont = LocalDensity.current.fontScale >= 1.4f
    val toggleShape = if (isLargeFont) MaterialTheme.shapes.medium else CircleShape
    val toggleCd =
        if (enabled) {
            stringResource(R.string.offers_auto_remind_enabled_cd)
        } else {
            stringResource(R.string.offers_auto_remind_disabled_cd)
        }
    val containerColor =
        if (enabled) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLowest
        }
    val contentColor =
        if (enabled) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    val borderColor =
        if (enabled) {
            MaterialTheme.colorScheme.primary
        } else {
            extendedColors.controlBorder
        }
    Surface(
        shape = toggleShape,
        color = containerColor,
        border = BorderStroke(1.dp, borderColor),
        modifier =
            modifier
                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                .clip(toggleShape)
                .toggleable(
                    value = enabled,
                    role = Role.Switch,
                    onValueChange = onToggle,
                ).semantics {
                    contentDescription = toggleCd
                    toggleableState = ToggleableState(enabled)
                    role = Role.Switch
                }.testTag(OffersTestTags.AUTO_REMIND_TOGGLE),
    ) {
        if (isLargeFont) {
            Column(
                modifier = Modifier.padding(horizontal = 6.dp, vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector =
                        if (enabled) {
                            Icons.Outlined.NotificationsActive
                        } else {
                            Icons.Outlined.NotificationsOff
                        },
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(16.dp),
                )
                Text(
                    text = stringResource(R.string.offers_auto_remind_toggle_label),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = contentColor,
                )
            }
        } else {
            Row(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector =
                        if (enabled) {
                            Icons.Outlined.NotificationsActive
                        } else {
                            Icons.Outlined.NotificationsOff
                        },
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = stringResource(R.string.offers_auto_remind_toggle_label),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = contentColor,
                )
            }
        }
    }
}

@Composable
private fun OffersSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    PrivateSmsSearchField(
        value = query,
        onValueChange = onQueryChange,
        label = stringResource(R.string.offers_search_label),
        placeholder = stringResource(R.string.offers_search_placeholder),
        clearButtonContentDescription = stringResource(R.string.offers_search_clear_cd),
        onClear = { onQueryChange("") },
        shape = CircleShape,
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
                .testTag(OffersTestTags.SEARCH_INPUT),
    )
}

@Composable
private fun OffersFilterRow(
    selectedFilter: OfferFilterTab,
    expiredCount: Int,
    onSelectFilter: (OfferFilterTab) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    PrivateSmsSingleSelectChipGroup(
        layout = SingleSelectChipLayout.FlowWrap,
        modifier = modifier,
    ) {
        OfferFilterTab.entries.forEach { tab ->
            val isSelected = selectedFilter == tab
            val tabLabel = stringResource(tab.labelRes)
            val filterCd =
                if (tab == OfferFilterTab.EXPIRED && expiredCount > 0) {
                    stringResource(R.string.offers_filter_expired_cd, expiredCount)
                } else {
                    stringResource(R.string.offers_filter_cd, tabLabel)
                }
            val tag = offerFilterTabTestTag(tab)
            RadioChip(
                selected = isSelected,
                onClick = { onSelectFilter(tab) },
                shape = CircleShape,
                leadingIcon = offerFilterLeadingIcon(tab = tab, isSelected = isSelected),
                label = {
                    OfferFilterChipLabel(
                        tab = tab,
                        tabLabel = tabLabel,
                        expiredCount = expiredCount,
                        isSelected = isSelected,
                    )
                },
                colors =
                    FilterChipDefaults.filterChipColors(
                        selectedContainerColor = extendedColors.primaryAction.container,
                        selectedLabelColor = extendedColors.primaryAction.content,
                        selectedLeadingIconColor = extendedColors.primaryAction.content,
                        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
                        labelColor = MaterialTheme.colorScheme.onSurface,
                    ),
                border =
                    FilterChipDefaults.filterChipBorder(
                        enabled = true,
                        selected = isSelected,
                        borderColor = extendedColors.controlBorder,
                        selectedBorderColor = extendedColors.primaryAction.container,
                    ),
                modifier =
                    Modifier
                        .semantics {
                            selected = isSelected
                            contentDescription = filterCd
                        }.testTag(tag),
            )
        }
    }
}

private fun offerFilterTabTestTag(tab: OfferFilterTab): String =
    when (tab) {
        OfferFilterTab.ALL_ACTIVE -> OffersTestTags.FILTER_ALL_ACTIVE
        OfferFilterTab.EXPIRING_SOON -> OffersTestTags.FILTER_EXPIRING_SOON
        OfferFilterTab.SAVED -> OffersTestTags.FILTER_SAVED
        OfferFilterTab.USED -> OffersTestTags.FILTER_USED
        OfferFilterTab.EXPIRED -> OffersTestTags.FILTER_EXPIRED
    }

@Composable
private fun offerFilterLeadingIcon(
    tab: OfferFilterTab,
    isSelected: Boolean,
): (@Composable () -> Unit)? {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val iconVector =
        when (tab) {
            OfferFilterTab.EXPIRING_SOON -> Icons.Outlined.Schedule
            OfferFilterTab.SAVED -> Icons.Outlined.BookmarkBorder
            else -> return null
        }
    return {
        Icon(
            imageVector = iconVector,
            contentDescription = null,
            tint =
                resolveOfferFilterChipLeadingIconTint(
                    tab = tab,
                    isSelected = isSelected,
                    selectedContentColor = LocalContentColor.current,
                    expiringSoonUnselectedColor = extendedColors.onAutoPayBadgeContainer,
                    savedUnselectedColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            modifier = Modifier.size(16.dp),
        )
    }
}

@Composable
private fun OfferFilterChipLabel(
    tab: OfferFilterTab,
    tabLabel: String,
    expiredCount: Int,
    isSelected: Boolean,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = tabLabel,
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
        )
        if (tab == OfferFilterTab.EXPIRED && expiredCount > 0) {
            Surface(
                shape = CircleShape,
                color =
                    if (isSelected) {
                        extendedColors.primaryAction.content.copy(alpha = 0.2f)
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
            ) {
                Text(
                    text = expiredCount.toString(),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                    color =
                        if (isSelected) {
                            extendedColors.primaryAction.content
                        } else {
                            MaterialTheme.colorScheme.onSecondaryContainer
                        },
                    modifier =
                        Modifier
                            .padding(horizontal = 6.dp, vertical = 1.dp)
                            .testTag(OffersTestTags.FILTER_EXPIRED_BADGE),
                )
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun OffersContentGrid(
    state: OffersUiState,
    secondaryFiltersExpanded: Boolean,
    onToggleSecondaryFilters: () -> Unit,
    onQueryChange: (String) -> Unit,
    onSelectFilter: (OfferFilterTab) -> Unit,
    onOpenBrandPicker: () -> Unit,
    onSelectCategory: (OfferCategory?) -> Unit,
    onOpenSortPicker: () -> Unit,
    inlineErrorMessage: String?,
    onRetryError: () -> Unit,
    onDismissError: () -> Unit,
    onSelectOffer: (String?) -> Unit,
    onCopyCode: (String) -> Unit,
    onMarkAsUsed: (String) -> Unit,
    onMarkAsActive: (String) -> Unit,
    onToggleBookmark: (String) -> Unit,
    onShareOffer: (OfferCardItem) -> Unit,
    onOpenSourceSms: (smsId: String, senderAddress: String) -> Unit,
    onClearExpiredOffers: () -> Unit,
    onSelectViewMode: (OffersViewMode) -> Unit,
    onToggleMerchantGroup: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val totalCountForHeader =
        state.visibleOffers.size + if (state.expiringTonightFeatured != null) 1 else 0
    val sectionTitle =
        when (state.selectedFilter) {
            OfferFilterTab.ALL_ACTIVE -> stringResource(R.string.offers_section_active, totalCountForHeader)
            OfferFilterTab.EXPIRING_SOON -> stringResource(R.string.offers_section_expiring_soon, totalCountForHeader)
            OfferFilterTab.SAVED -> stringResource(R.string.offers_section_saved, totalCountForHeader)
            OfferFilterTab.USED -> stringResource(R.string.offers_section_used, totalCountForHeader)
            OfferFilterTab.EXPIRED -> stringResource(R.string.offers_section_expired, totalCountForHeader)
        }
    val showClearExpiredAction =
        state.selectedFilter == OfferFilterTab.EXPIRED && totalCountForHeader > 0
    val clearExpiredLabel = stringResource(R.string.offers_clear_expired_action)
    val clearExpiredContext =
        pluralStringResource(R.plurals.offers_clear_expired_cd, totalCountForHeader, totalCountForHeader)
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val locale = LocalLocale.current.platformLocale
    val effectiveMerchantGroups =
        remember(
            state.merchantGroups,
            state.expiringTonightFeatured,
            state.visibleOffers,
            state.collapsedMerchantKeys,
            state.viewMode,
            locale,
        ) {
            resolveEffectiveMerchantGroups(state = state, locale = locale)
        }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = 168.dp),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(OffersTestTags.COUPONS_GRID),
    ) {
        offersGridItems(
            featuredOffer = state.expiringTonightFeatured,
            visibleOffers = state.visibleOffers,
            viewMode = state.viewMode,
            merchantGroups = effectiveMerchantGroups,
            searchHeaderContent = {
                OffersSearchBar(
                    query = state.query,
                    onQueryChange = onQueryChange,
                )
            },
            primaryFiltersContent = {
                OffersFilterRow(
                    selectedFilter = state.selectedFilter,
                    expiredCount = state.expiredCount,
                    onSelectFilter = onSelectFilter,
                )
            },
            secondaryFiltersContent =
                if (state.showSecondaryFilters) {
                    {
                        OffersSecondaryFiltersSection(
                            expanded = secondaryFiltersExpanded,
                            onToggleExpanded = onToggleSecondaryFilters,
                            brands = state.availableBrands,
                            selectedBrand = state.selectedBrand,
                            onOpenBrandPicker = onOpenBrandPicker,
                            categories = state.availableCategories,
                            selectedCategory = state.selectedCategory,
                            onSelectCategory = onSelectCategory,
                            selectedSort = state.selectedSort,
                            onOpenSortPicker = onOpenSortPicker,
                        )
                    }
                } else {
                    null
                },
            errorBannerContent =
                if (inlineErrorMessage != null) {
                    {
                        RetryDismissErrorBanner(
                            message = inlineErrorMessage,
                            canRetry = state.canRetryError,
                            onRetry = onRetryError,
                            onDismiss = onDismissError,
                            retryLabel = stringResource(R.string.offers_error_retry),
                            dismissLabel = stringResource(R.string.offers_error_dismiss),
                            bannerTestTag = OffersTestTags.ERROR_BANNER,
                            retryButtonTestTag = OffersTestTags.ERROR_RETRY_BUTTON,
                            dismissButtonTestTag = OffersTestTags.ERROR_DISMISS_BUTTON,
                        )
                    }
                } else {
                    null
                },
            featuredBannerContent = { featured ->
                ExpiringTonightBanner(
                    offer = featured,
                    onCardClick = { onSelectOffer(featured.offerId) },
                    onCopyCode = onCopyCode,
                )
            },
            sectionHeaderContent = {
                FlowRow(
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 2.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    SectionHeader(
                        title = sectionTitle,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    OffersViewModeToggle(
                        selectedViewMode = state.viewMode,
                        onSelectViewMode = onSelectViewMode,
                    )
                    if (showClearExpiredAction) {
                        OutlinedButton(
                            onClick = onClearExpiredOffers,
                            border = BorderStroke(1.dp, extendedColors.controlBorder),
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .accessibleLabelWithContext(
                                        visibleLabel = clearExpiredLabel,
                                        supplementalContext = clearExpiredContext,
                                    ).testTag(OffersTestTags.CLEAR_EXPIRED_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(
                                text = clearExpiredLabel,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                            )
                        }
                    }
                }
            },
            merchantHeaderContent = { groupIndex, group ->
                MerchantGroupHeader(
                    group = group,
                    paletteIndex = groupIndex,
                    onToggleExpand = { onToggleMerchantGroup(group.merchantKey) },
                )
            },
            couponCardContent = { index, offer ->
                CouponGridCard(
                    offer = offer,
                    paletteIndex = index,
                    onCardClick = { onSelectOffer(offer.offerId) },
                    onCopyCode = onCopyCode,
                    onToggleUsed = {
                        if (offer.isUsed) {
                            if (offer.canRestoreToActive) {
                                onMarkAsActive(offer.offerId)
                            }
                        } else {
                            onMarkAsUsed(offer.offerId)
                        }
                    },
                    onToggleBookmark = { onToggleBookmark(offer.offerId) },
                    onShareOffer = { onShareOffer(offer) },
                    onOpenSourceSms = { onOpenSourceSms(offer.sourceSmsId, offer.senderAddress) },
                )
            },
        )
    }
}

private fun resolveEffectiveMerchantGroups(
    state: OffersUiState,
    locale: Locale,
): List<OfferMerchantGroup> {
    if (state.merchantGroups.isNotEmpty()) return state.merchantGroups
    if (state.viewMode != OffersViewMode.BY_MERCHANT) return emptyList()
    val allOffers =
        buildList {
            state.expiringTonightFeatured?.let { add(it) }
            addAll(state.visibleOffers)
        }.distinctBy { it.offerId }
    if (allOffers.isEmpty()) return emptyList()
    return OffersUiStateMapper.groupOffersByMerchant(
        offers = allOffers,
        collapsedMerchantKeys = state.collapsedMerchantKeys,
        locale = locale,
    )
}

@Composable
private fun OffersViewModeToggle(
    selectedViewMode: OffersViewMode,
    onSelectViewMode: (OffersViewMode) -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    FlowRow(
        modifier =
            modifier
                .selectableGroup()
                .testTag(OffersTestTags.VIEW_MODE_TOGGLE_GROUP),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        OffersViewMode.entries.forEach { mode ->
            val isSelected = selectedViewMode == mode
            val label = stringResource(mode.labelRes)
            val modeCd = stringResource(R.string.offers_view_mode_toggle_cd, label)
            val tag =
                when (mode) {
                    OffersViewMode.GRID -> OffersTestTags.VIEW_MODE_GRID
                    OffersViewMode.BY_MERCHANT -> OffersTestTags.VIEW_MODE_BY_MERCHANT
                }
            Surface(
                shape = CircleShape,
                color =
                    if (isSelected) {
                        extendedColors.primaryAction.container
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLowest
                    },
                border =
                    BorderStroke(
                        width = 1.dp,
                        color =
                            if (isSelected) {
                                extendedColors.primaryAction.container
                            } else {
                                extendedColors.controlBorder
                            },
                    ),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelectViewMode(mode) },
                        ).semantics {
                            contentDescription = modeCd
                        }.testTag(tag),
            ) {
                Box(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        color =
                            if (isSelected) {
                                extendedColors.primaryAction.content
                            } else {
                                MaterialTheme.colorScheme.onSurface
                            },
                    )
                }
            }
        }
    }
}

@Composable
private fun MerchantGroupHeader(
    group: OfferMerchantGroup,
    paletteIndex: Int,
    onToggleExpand: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val (avatarBg, avatarFg) =
        when (paletteIndex % 3) {
            0 -> extendedColors.avatarTealContainer to extendedColors.onAvatarTealContainer
            1 -> extendedColors.avatarCoralContainer to extendedColors.onAvatarCoralContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
        }
    val offerCountLabel =
        pluralStringResource(R.plurals.offers_merchant_group_offer_count, group.offerCount, group.offerCount)
    val stateLabel =
        if (group.isExpanded) {
            stringResource(R.string.offers_merchant_group_expanded_state)
        } else {
            stringResource(R.string.offers_merchant_group_collapsed_state)
        }
    val toggleActionLabel =
        if (group.isExpanded) {
            stringResource(R.string.offers_merchant_group_collapse_action, group.displayName)
        } else {
            stringResource(R.string.offers_merchant_group_expand_action, group.displayName)
        }

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, extendedColors.controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.medium)
                .clickable(
                    role = Role.Button,
                    onClickLabel = toggleActionLabel,
                    onClick = onToggleExpand,
                ).semantics {
                    heading()
                    stateDescription = stateLabel
                }.testTag(OffersTestTags.merchantHeader(group.merchantKey)),
    ) {
        AdaptiveHeaderRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            horizontalSpacing = 10.dp,
            verticalSpacing = 8.dp,
            titleContent = { titleModifier ->
                Row(
                    modifier = titleModifier,
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    ContactAvatar(
                        initials = group.merchantInitial,
                        photoUri = null,
                        baseSize = 34.dp,
                        maxFontScale = 2f,
                        maxDimensionPx = 68,
                        initialsTextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        containerColor = avatarBg,
                        contentColor = avatarFg,
                    )
                    Text(
                        text = group.displayName,
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            },
            trailingContent = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Surface(
                        shape = CircleShape,
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        modifier = Modifier.testTag(OffersTestTags.merchantCountBadge(group.merchantKey)),
                    ) {
                        Text(
                            text = offerCountLabel,
                            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Icon(
                        imageVector = if (group.isExpanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            },
        )
    }
}

internal enum class OffersGridContentType {
    SEARCH_BAR,
    PRIMARY_FILTERS,
    SECONDARY_FILTERS,
    ERROR_BANNER,
    FEATURED_EXPIRING_BANNER,
    SECTION_HEADER,
    MERCHANT_HEADER,
    COUPON_CARD,
}

@Suppress("LongParameterList")
internal fun LazyGridScope.offersGridItems(
    featuredOffer: OfferCardItem?,
    visibleOffers: List<OfferCardItem>,
    featuredBannerContent: @Composable LazyGridItemScope.(OfferCardItem) -> Unit,
    sectionHeaderContent: @Composable LazyGridItemScope.() -> Unit,
    couponCardContent: @Composable LazyGridItemScope.(Int, OfferCardItem) -> Unit,
    viewMode: OffersViewMode = OffersViewMode.GRID,
    merchantGroups: List<OfferMerchantGroup> = emptyList(),
    merchantHeaderContent: @Composable LazyGridItemScope.(Int, OfferMerchantGroup) -> Unit = { _, _ -> },
    searchHeaderContent: (@Composable LazyGridItemScope.() -> Unit)? = null,
    primaryFiltersContent: (@Composable LazyGridItemScope.() -> Unit)? = null,
    secondaryFiltersContent: (@Composable LazyGridItemScope.() -> Unit)? = null,
    errorBannerContent: (@Composable LazyGridItemScope.() -> Unit)? = null,
) {
    offersGridHeaderItems(
        searchHeaderContent = searchHeaderContent,
        primaryFiltersContent = primaryFiltersContent,
        secondaryFiltersContent = secondaryFiltersContent,
        errorBannerContent = errorBannerContent,
    )

    if (featuredOffer != null && viewMode != OffersViewMode.BY_MERCHANT) {
        item(
            key = "featured_${featuredOffer.offerId}",
            span = { GridItemSpan(maxLineSpan) },
            contentType = OffersGridContentType.FEATURED_EXPIRING_BANNER,
        ) {
            featuredBannerContent(featuredOffer)
        }
    }

    item(
        key = "section_header",
        span = { GridItemSpan(maxLineSpan) },
        contentType = OffersGridContentType.SECTION_HEADER,
    ) {
        sectionHeaderContent()
    }

    if (viewMode == OffersViewMode.BY_MERCHANT) {
        var runningCardIndex = 0
        merchantGroups.forEachIndexed { groupIndex, group ->
            item(
                key = "merchant_header_${group.merchantKey}",
                span = { GridItemSpan(maxLineSpan) },
                contentType = OffersGridContentType.MERCHANT_HEADER,
            ) {
                merchantHeaderContent(groupIndex, group)
            }
            if (group.isExpanded) {
                val baseIndex = runningCardIndex
                itemsIndexed(
                    items = group.offers,
                    key = { _, offer -> offer.offerId },
                    contentType = { _, _ -> OffersGridContentType.COUPON_CARD },
                ) { localIndex, offer ->
                    couponCardContent(baseIndex + localIndex, offer)
                }
                runningCardIndex += group.offers.size
            }
        }
    } else {
        itemsIndexed(
            items = visibleOffers,
            key = { _, offer -> offer.offerId },
            contentType = { _, _ -> OffersGridContentType.COUPON_CARD },
        ) { index, offer ->
            couponCardContent(index, offer)
        }
    }
}

private fun LazyGridScope.offersGridHeaderItems(
    searchHeaderContent: (@Composable LazyGridItemScope.() -> Unit)?,
    primaryFiltersContent: (@Composable LazyGridItemScope.() -> Unit)?,
    secondaryFiltersContent: (@Composable LazyGridItemScope.() -> Unit)?,
    errorBannerContent: (@Composable LazyGridItemScope.() -> Unit)?,
) {
    if (searchHeaderContent != null) {
        item(
            key = "search_bar",
            span = { GridItemSpan(maxLineSpan) },
            contentType = OffersGridContentType.SEARCH_BAR,
        ) {
            searchHeaderContent()
        }
    }

    if (primaryFiltersContent != null) {
        item(
            key = "primary_filters",
            span = { GridItemSpan(maxLineSpan) },
            contentType = OffersGridContentType.PRIMARY_FILTERS,
        ) {
            primaryFiltersContent()
        }
    }

    if (secondaryFiltersContent != null) {
        item(
            key = "secondary_filters",
            span = { GridItemSpan(maxLineSpan) },
            contentType = OffersGridContentType.SECONDARY_FILTERS,
        ) {
            secondaryFiltersContent()
        }
    }

    if (errorBannerContent != null) {
        item(
            key = "error_banner",
            span = { GridItemSpan(maxLineSpan) },
            contentType = OffersGridContentType.ERROR_BANNER,
        ) {
            errorBannerContent()
        }
    }
}

@Composable
internal fun resolveOfferExpiryLabel(offer: OfferCardItem): String {
    val locale = LocalLocale.current.platformLocale
    return when (val display = offer.expiryDisplay) {
        null -> offer.expiryLabel
        OfferExpiryDisplay.NoExpiry -> stringResource(R.string.offers_expiry_none)
        OfferExpiryDisplay.Expired -> stringResource(R.string.offers_expiry_expired)
        OfferExpiryDisplay.ExpiresTonight -> stringResource(R.string.offers_expiry_tonight)
        is OfferExpiryDisplay.DaysLeft ->
            pluralStringResource(R.plurals.offers_expiry_days_left, display.days, display.days)
        is OfferExpiryDisplay.OnDate -> {
            val formattedDate =
                display.expiryDate?.let { OffersUiStateMapper.formatExpiryDate(it, locale) }
                    ?: display.formattedDate
            stringResource(R.string.offers_expiry_on_date, formattedDate)
        }
    }
}

@Composable
private fun ExpiringTonightBanner(
    offer: OfferCardItem,
    onCardClick: () -> Unit,
    onCopyCode: (String) -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val inspectLabel = stringResource(R.string.offers_inspect_offer_action, offer.merchantDisplayName)
    val expiryText = resolveOfferExpiryLabel(offer)
    val stackVertically = LocalDensity.current.fontScale >= 1.4f
    val bannerInfo: @Composable (Modifier) -> Unit = { infoModifier ->
        Column(
            modifier =
                infoModifier
                    .clip(MaterialTheme.shapes.small)
                    .clickable(
                        role = Role.Button,
                        onClickLabel = inspectLabel,
                        onClick = onCardClick,
                    ).testTag(OffersTestTags.EXPIRING_BANNER),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = offer.merchantDisplayName,
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                    color = MaterialTheme.colorScheme.onTertiaryContainer,
                )
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.tertiary,
                ) {
                    Text(
                        text = expiryText,
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.onTertiary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Text(
                text = offer.discountSummary,
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onTertiaryContainer,
            )
        }
    }
    val copyAction: @Composable () -> Unit = {
        val code = offer.couponCode
        if (code != null) {
            val copyCd = stringResource(R.string.offers_copy_code_cd, code, offer.merchantDisplayName)
            Button(
                onClick = { onCopyCode(code) },
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = extendedColors.primaryAction.container,
                        contentColor = extendedColors.primaryAction.content,
                    ),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .semantics {
                            contentDescription = copyCd
                        }.testTag(OffersTestTags.copyPill(offer.offerId)),
            ) {
                Text(
                    text = code,
                    style =
                        MaterialTheme.typography.labelLarge.copy(
                            fontFamily = FontFamily.Monospace,
                            fontWeight = FontWeight.Bold,
                        ),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                )
            }
        }
    }
    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.tertiaryContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.tertiary),
        modifier = Modifier.fillMaxWidth(),
    ) {
        if (stackVertically) {
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                bannerInfo(Modifier.fillMaxWidth())
                copyAction()
            }
        } else {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                bannerInfo(Modifier.weight(1f))
                copyAction()
            }
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun CouponGridCard(
    offer: OfferCardItem,
    paletteIndex: Int,
    onCardClick: () -> Unit,
    onCopyCode: (String) -> Unit,
    onToggleUsed: () -> Unit,
    onToggleBookmark: () -> Unit,
    onShareOffer: () -> Unit,
    onOpenSourceSms: () -> Unit,
) {
    val extendedColors = LocalPrivateSmsExtendedColors.current
    val viewDetailsLabel = stringResource(R.string.offers_view_details_action, offer.merchantDisplayName)
    val stackHeaderVertically = LocalDensity.current.fontScale >= 1.4f
    val (avatarBg, avatarFg) =
        when (paletteIndex % 3) {
            0 -> extendedColors.avatarTealContainer to extendedColors.onAvatarTealContainer
            1 -> extendedColors.avatarCoralContainer to extendedColors.onAvatarCoralContainer
            else -> MaterialTheme.colorScheme.surfaceContainerHigh to MaterialTheme.colorScheme.onSurface
        }
    val merchantAvatar: @Composable () -> Unit = {
        Box(
            modifier =
                Modifier
                    .size(if (stackHeaderVertically) 44.dp else 34.dp)
                    .clip(CircleShape)
                    .background(avatarBg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = offer.merchantInitial,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = avatarFg,
            )
        }
    }
    val merchantHeaderText: @Composable (Modifier) -> Unit = { headerModifier ->
        Column(modifier = headerModifier) {
            Text(
                text = offer.merchantDisplayName,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.Bold),
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = resolveOfferExpiryLabel(offer),
                style = MaterialTheme.typography.labelSmall,
                color =
                    if (offer.isExpiringTonight) {
                        extendedColors.onAutoPayBadgeContainer
                    } else {
                        extendedColors.subtleText
                    },
            )
        }
    }
    val bookmarkAction: @Composable () -> Unit = {
        OfferBookmarkIconButton(
            isBookmarked = offer.isBookmarked,
            merchantDisplayName = offer.merchantDisplayName,
            onToggleBookmark = onToggleBookmark,
            modifier = Modifier.testTag(OffersTestTags.bookmarkButton(offer.offerId)),
            iconSize = 20.dp,
        )
    }

    Surface(
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, extendedColors.controlBorder),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (stackHeaderVertically) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    merchantAvatar()
                    bookmarkAction()
                }
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .clip(MaterialTheme.shapes.small)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = viewDetailsLabel,
                                onClick = onCardClick,
                            ).testTag(OffersTestTags.couponCard(offer.offerId)),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    merchantHeaderText(Modifier.fillMaxWidth())
                    Text(
                        text = offer.discountSummary,
                        style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
            } else {
                AccessibleActionRowLayout(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalSpacing = 8.dp,
                    verticalAlignment = Alignment.Top,
                    trailing = bookmarkAction,
                ) { primaryModifier ->
                    Column(
                        modifier =
                            primaryModifier
                                .heightIn(min = 48.dp)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = viewDetailsLabel,
                                    onClick = onCardClick,
                                ).testTag(OffersTestTags.couponCard(offer.offerId)),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            merchantAvatar()
                            merchantHeaderText(Modifier.weight(1f))
                        }
                        Text(
                            text = offer.discountSummary,
                            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
            }

            val code = offer.couponCode
            if (code != null) {
                DashedCouponCodePill(
                    code = code,
                    merchantName = offer.merchantDisplayName,
                    onClick = { onCopyCode(code) },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(OffersTestTags.copyPill(offer.offerId)),
                )
            }

            HorizontalDivider(
                color = extendedColors.controlBorder,
            )

            val toggleUsedLabel =
                if (offer.isUsed) {
                    stringResource(R.string.offers_restore)
                } else {
                    stringResource(R.string.offers_mark_used)
                }
            val viewSmsLabel = stringResource(R.string.offers_view_sms)
            val shareLabel = stringResource(R.string.offers_detail_share)
            val moreActionsCd =
                if (offer.merchantDisplayName.isBlank()) {
                    stringResource(R.string.offers_more_actions)
                } else {
                    stringResource(R.string.offers_more_actions_cd, offer.merchantDisplayName)
                }
            val showToggleUsed = !offer.isUsed || offer.canRestoreToActive
            var moreMenuExpanded by remember(offer.offerId) { mutableStateOf(false) }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement =
                    if (showToggleUsed) {
                        Arrangement.SpaceBetween
                    } else {
                        Arrangement.End
                    },
                verticalArrangement = Arrangement.Center,
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (showToggleUsed) {
                    TextButton(
                        onClick = onToggleUsed,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                        modifier =
                            Modifier
                                .contextualActionSemantics(
                                    visibleLabel = toggleUsedLabel,
                                    context = offer.merchantDisplayName,
                                ).testTag(OffersTestTags.markUsedButton(offer.offerId)),
                    ) {
                        Text(
                            text = toggleUsedLabel,
                            style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                            color = extendedColors.subtleText,
                        )
                    }
                }
                Box {
                    IconButton(
                        onClick = { moreMenuExpanded = true },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .disclosureState(expanded = moreMenuExpanded)
                                .testTag(OffersTestTags.moreActionsButton(offer.offerId)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.MoreVert,
                            contentDescription = moreActionsCd,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                    DropdownMenu(
                        expanded = moreMenuExpanded,
                        onDismissRequest = { moreMenuExpanded = false },
                        modifier = Modifier.testTag(OffersTestTags.moreActionsMenu(offer.offerId)),
                    ) {
                        DropdownMenuItem(
                            text = { Text(text = viewSmsLabel) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Sms,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                moreMenuExpanded = false
                                onOpenSourceSms()
                            },
                            modifier =
                                Modifier
                                    .contextualActionSemantics(
                                        visibleLabel = viewSmsLabel,
                                        context = offer.merchantDisplayName,
                                    ).testTag(OffersTestTags.viewSmsButton(offer.offerId)),
                        )
                        DropdownMenuItem(
                            text = { Text(text = shareLabel) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Outlined.Share,
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                            },
                            onClick = {
                                moreMenuExpanded = false
                                onShareOffer()
                            },
                            modifier =
                                Modifier
                                    .contextualActionSemantics(
                                        visibleLabel = shareLabel,
                                        context = offer.merchantDisplayName,
                                    ).testTag(OffersTestTags.shareButton(offer.offerId)),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun DashedCouponCodePill(
    code: String,
    merchantName: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillBg = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
    val borderColor = MaterialTheme.colorScheme.primary
    val contentColor = MaterialTheme.colorScheme.primary
    val copyActionLabel = stringResource(R.string.offers_copy_code_action, code)
    val copyCd = stringResource(R.string.offers_copy_code_cd, code, merchantName)

    Box(
        modifier =
            modifier
                .heightIn(min = 48.dp)
                .clip(MaterialTheme.shapes.small)
                .background(pillBg)
                .clickable(
                    role = Role.Button,
                    onClickLabel = copyActionLabel,
                    onClick = onClick,
                ).semantics {
                    contentDescription = copyCd
                },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.matchParentSize()) {
            drawRoundRect(
                color = borderColor,
                cornerRadius = CornerRadius(10.dp.toPx(), 10.dp.toPx()),
                style =
                    Stroke(
                        width = 1.2.dp.toPx(),
                        pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f),
                    ),
            )
        }
        Row(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = code,
                style =
                    MaterialTheme.typography.labelMedium.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                color = contentColor,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = Icons.Outlined.ContentCopy,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(16.dp),
            )
        }
    }
}

internal fun resolveOfferFilterChipLeadingIconTint(
    tab: OfferFilterTab,
    isSelected: Boolean,
    selectedContentColor: Color,
    expiringSoonUnselectedColor: Color,
    savedUnselectedColor: Color,
): Color =
    if (isSelected) {
        selectedContentColor
    } else {
        when (tab) {
            OfferFilterTab.EXPIRING_SOON -> expiringSoonUnselectedColor
            OfferFilterTab.SAVED -> savedUnselectedColor
            else -> selectedContentColor
        }
    }

private fun resolveCouponCopySnackbarMessage(
    resources: android.content.res.Resources,
    code: String,
    onCopyCode: (String) -> Unit,
    onCopyCodeWithResult: ((String) -> ClipboardCopyResult)?,
): String {
    val copyResult =
        if (onCopyCodeWithResult != null) {
            onCopyCodeWithResult(code)
        } else {
            onCopyCode(code)
            ClipboardCopyResult.Copied
        }
    return if (copyResult.isSuccess) {
        resources.getString(R.string.offers_copied_snackbar, code)
    } else {
        resources.getString(R.string.offers_copy_failed_snackbar)
    }
}

internal fun copyCouponCodeToClipboard(
    context: Context,
    code: String,
): ClipboardCopyResult =
    SensitiveClipboardCopier.copyTextWithResult(
        context = context,
        label = context.getString(R.string.offers_clipboard_label),
        text = code,
        isSensitive = false,
    )

private fun resolveOfferExpiryLabelForShare(
    resources: android.content.res.Resources,
    offer: OfferCardItem,
    locale: Locale,
): String =
    offer.expiryDisplay?.let { display ->
        OffersUiStateMapper.resolveExpiryLabel(display, resources, locale)
    } ?: offer.expiryLabel

private fun launchShareOfferChooser(
    context: Context,
    offer: OfferCardItem,
    resolvedExpiryLabel: String,
    chooserTitle: String,
    resources: android.content.res.Resources,
): Boolean {
    val chooserIntent =
        OfferShareAndReminderHelper.createShareOfferIntent(
            offer = offer,
            resolvedExpiryLabel = resolvedExpiryLabel,
            chooserTitle = chooserTitle,
            resources = resources,
        )
    if (context !is Activity) {
        chooserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return runCatching {
        context.startActivity(chooserIntent)
        true
    }.getOrElse { throwable ->
        if (throwable is CancellationException) throw throwable
        false
    }
}

private fun OffersUiState.hasActiveBackFilters(): Boolean =
    selectedBrand != null ||
        selectedCategory != null ||
        selectedFilter != OfferFilterTab.ALL_ACTIVE

private fun clearOffersBackFilters(
    state: OffersUiState,
    onClearFilters: () -> Unit,
    onSelectBrand: (String?) -> Unit,
    onSelectCategory: (OfferCategory?) -> Unit,
    onSelectFilter: (OfferFilterTab) -> Unit,
) {
    if (state.selectedBrand != null || state.selectedCategory != null) {
        onClearFilters()
        if (state.selectedBrand != null) {
            onSelectBrand(null)
        }
        if (state.selectedCategory != null) {
            onSelectCategory(null)
        }
    }
    if (state.selectedFilter != OfferFilterTab.ALL_ACTIVE) {
        onSelectFilter(OfferFilterTab.ALL_ACTIVE)
    }
}
