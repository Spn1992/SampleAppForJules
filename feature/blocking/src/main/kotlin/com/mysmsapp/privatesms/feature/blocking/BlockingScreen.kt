@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.blocking

import android.content.ActivityNotFoundException
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material.icons.outlined.Report
import androidx.compose.material.icons.outlined.RestoreFromTrash
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.ActivityLaunchResult
import com.mysmsapp.privatesms.core.common.SafeActivityLauncher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleListEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholder
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatePlaceholderKind
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.MultiNumberContactPickerDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalDialog
import com.mysmsapp.privatesms.core.designsystem.component.PickPhoneNumberContract
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFloatingActionButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSwitch
import com.mysmsapp.privatesms.core.designsystem.component.SearchFilterBackHandler
import com.mysmsapp.privatesms.core.designsystem.component.SelectableActionCard
import com.mysmsapp.privatesms.core.designsystem.component.SelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.UnsavedChangesDiscardDialog
import com.mysmsapp.privatesms.core.designsystem.component.rememberContactsPermissionState
import com.mysmsapp.privatesms.core.designsystem.component.rememberSelectionStateHolder
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

@Composable
fun BlockingRoute(
    initialSender: String? = null,
    initialReportBody: String? = null,
    openReportOnLaunch: Boolean = false,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
    viewModel: BlockingViewModel = hiltViewModel(),
    initialIncidentTimestampEpochMillis: Long? = null,
    initialSubscriptionId: Int = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val launchContactsPermissionOrSettings =
        rememberContactsPermissionState(
            isPermanentlyDenied = state.isContactsPermissionPermanentlyDenied,
            onPermissionResult = viewModel::onContactsPermissionResult,
            onResumeRefresh = viewModel::refreshContactsPermission,
        )
    val exportBlocklistLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.CreateDocument("application/json"),
        ) { targetUri: Uri? ->
            if (targetUri != null) {
                viewModel.exportBlocklist(
                    openOutputStream = { context.contentResolver.openOutputStream(targetUri) },
                )
            }
        }
    val importBlocklistLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.OpenDocument(),
        ) { selectedUri: Uri? ->
            if (selectedUri != null) {
                val appContentResolver = context.applicationContext.contentResolver
                viewModel.prepareBlocklistImport(
                    resolveFileNameHint = { resolveDocumentDisplayName(appContentResolver, selectedUri) },
                    openInputStream = { appContentResolver.openInputStream(selectedUri) },
                )
            }
        }
    var pendingContactPickTarget by rememberSaveable { mutableStateOf(BlockingContactPickTarget.SENDER_RULE) }
    val pickContactLauncher =
        rememberLauncherForActivityResult(
            contract = PickPhoneNumberContract(),
        ) { contactUri: Uri? ->
            viewModel.onPickedContactUri(contactUri, pendingContactPickTarget)
        }
    val launchContactPicker: (BlockingContactPickTarget) -> Unit = { target ->
        pendingContactPickTarget = target
        try {
            pickContactLauncher.launch(null)
        } catch (_: ActivityNotFoundException) {
            viewModel.onContactPickerUnavailable(target)
        }
    }

    LaunchedEffect(state.pendingContactsPermissionForContactPick) {
        if (state.pendingContactsPermissionForContactPick) {
            viewModel.onContactsPermissionForContactPickConsumed()
            launchContactsPermissionOrSettings()
        }
    }

    LifecycleResumeEffect(viewModel) {
        viewModel.onBlockingScreenLoaded()
        onPauseOrDispose { }
    }

    LaunchedEffect(
        initialSender,
        initialReportBody,
        openReportOnLaunch,
        initialIncidentTimestampEpochMillis,
        initialSubscriptionId,
    ) {
        viewModel.applyInitialContext(
            sender = initialSender,
            reportBody = initialReportBody,
            openReport = openReportOnLaunch,
            incidentTimestampEpochMillis = initialIncidentTimestampEpochMillis,
            subscriptionId = initialSubscriptionId,
        )
    }

    BlockingScreen(
        state = state,
        onBackClick = onBackClick,
        onSelectFilter = viewModel::selectFilter,
        onSelectRuleKindFilter = viewModel::selectRuleKindFilter,
        onOpenAddRule = { viewModel.openAddRuleOverlay(state.effectiveFilterKind ?: BlockingRuleKind.SENDER) },
        onDismissAddRule = viewModel::dismissAddRuleOverlay,
        onDraftRuleTypeSelected = viewModel::onDraftRuleTypeSelected,
        onDraftRuleKindSelected = viewModel::onDraftRuleKindSelected,
        onDraftPatternChanged = viewModel::onDraftPatternChanged,
        onRetryDraftPreview = viewModel::retryDraftRulePreview,
        onSaveDraftRule = viewModel::saveDraftRule,
        onToggleRuleEnabled = viewModel::toggleRuleEnabled,
        onEditRule = viewModel::openEditRuleDialog,
        onRequestRemoveRule = viewModel::requestDeleteRule,
        onDismissRemoveRule = viewModel::dismissDeleteRuleConfirmation,
        onRemoveRule = viewModel::removeRule,
        onRetryLoad = viewModel::retryLoad,
        onOpenReport1909 = { viewModel.openReport1909Dialog() },
        onOpenReport1909History = viewModel::openReport1909History,
        onDismissReport1909History = viewModel::dismissReport1909History,
        onRetryReport1909HistoryLoad = viewModel::retryReport1909HistoryLoad,
        onUpdateReport1909HistoryFilter = viewModel::updateReport1909HistoryFilter,
        onClearReport1909HistoryFilter = viewModel::clearReport1909HistoryFilter,
        onReReportOrRetryFromHistory = viewModel::reReportOrRetryFromHistory,
        onRequestDeleteReport1909HistoryEntry = viewModel::requestDeleteReport1909HistoryEntry,
        onDismissDeleteReport1909HistoryEntry = viewModel::dismissDeleteReport1909HistoryConfirmation,
        onDeleteReport1909HistoryEntry = viewModel::deleteReport1909HistoryEntry,
        onDismissReport1909HistoryStatusBanner = viewModel::dismissReport1909HistoryStatusBanner,
        onUpdateReport1909Sender = viewModel::updateReport1909Sender,
        onUpdateReport1909Excerpt = viewModel::updateReport1909Excerpt,
        onDismissReport1909 = viewModel::dismissReport1909Dialog,
        onConfirmSendReport1909 = viewModel::confirmSendReport1909,
        onDismissStatusBanner = viewModel::dismissStatusBanner,
        onUndoSenderBlock = viewModel::undoLastSenderBlock,
        onUndoBulkDeleteRules = viewModel::undoLastBulkDeleteRules,
        onUndoStarterPackApply = viewModel::undoLastStarterPackApply,
        onOpenStarterSpamPacks = viewModel::openStarterSpamPacks,
        onDismissStarterSpamPacks = viewModel::dismissStarterSpamPacks,
        onApplyStarterPack = viewModel::applyStarterSpamPack,
        onSelectTab = viewModel::selectTab,
        onReviewQuarantinedMessage = viewModel::openQuarantinedReview,
        onDismissQuarantinedReview = viewModel::dismissQuarantinedReview,
        onRestoreQuarantinedMessage = viewModel::restoreQuarantinedMessage,
        onRequestDeleteQuarantinedMessage = viewModel::requestDeleteQuarantinedMessage,
        onDismissDeleteQuarantinedMessage = viewModel::dismissDeleteQuarantinedConfirmation,
        onDeleteQuarantinedMessage = { item -> viewModel.deleteQuarantinedMessage(item) },
        onRequestPermanentDeleteQuarantinedMessage = viewModel::requestPermanentDeleteQuarantinedMessage,
        onConfirmPermanentDeleteQuarantinedMessage = { item ->
            viewModel.deleteQuarantinedMessage(item, QuarantineBatchDeleteMode.DELETE_PERMANENTLY)
        },
        onBlockQuarantinedSender = viewModel::blockQuarantinedSender,
        onReportQuarantinedMessage = viewModel::reportQuarantinedMessageTo1909,
        onRetryQuarantinedLoad = viewModel::retryQuarantinedLoad,
        onToggleQuarantineUnknownSenders = { enabled ->
            if (enabled && !state.isContactsPermissionGranted) {
                viewModel.requestEnableUnknownSenderQuarantineAfterPermission(UnknownSenderQuarantineMode.ALL)
                launchContactsPermissionOrSettings()
            } else {
                viewModel.setQuarantineUnknownSenders(enabled)
            }
        },
        onSelectUnknownSenderQuarantineMode = { mode ->
            if (mode.isEnabled && !state.isContactsPermissionGranted) {
                viewModel.requestEnableUnknownSenderQuarantineAfterPermission(mode)
                launchContactsPermissionOrSettings()
            } else {
                viewModel.setUnknownSenderQuarantineMode(mode)
            }
        },
        onRequestContactsPermission = launchContactsPermissionOrSettings,
        onTrustedSenderInputChanged = viewModel::updateTrustedSenderInput,
        onAddTrustedSender = viewModel::addTrustedSender,
        onRemoveTrustedSender = viewModel::removeTrustedSender,
        onQuarantineSearchQueryChange = viewModel::updateQuarantineSearchQuery,
        onSelectQuarantineReasonFilter = viewModel::selectQuarantineReasonFilter,
        onClearQuarantineFilters = viewModel::clearQuarantineFilters,
        onEnterQuarantineSelectionMode = viewModel::enterQuarantineSelectionMode,
        onToggleQuarantinedSelection = viewModel::toggleQuarantinedSelection,
        onSelectAllVisibleQuarantined = viewModel::selectAllVisibleQuarantined,
        onClearQuarantinedSelection = viewModel::clearQuarantinedSelection,
        onRestoreSelectedQuarantined = viewModel::restoreSelectedQuarantinedMessages,
        onBlockSelectedQuarantinedSenders = viewModel::blockSelectedQuarantinedSenders,
        onRequestDeleteSelectedQuarantined = viewModel::requestDeleteSelectedQuarantined,
        onRequestEmptyQuarantine = viewModel::requestEmptyQuarantine,
        onRequestPermanentBulkDeleteQuarantined = viewModel::requestPermanentBulkDeleteQuarantined,
        onDismissBulkDeleteQuarantined = viewModel::dismissBulkDeleteQuarantinedConfirmation,
        onConfirmBulkDeleteQuarantined = viewModel::confirmBulkDeleteQuarantined,
        onExportBlocklist = {
            launchBlocklistDocumentPicker(
                launch = { exportBlocklistLauncher.launch(BlocklistTransferCodec.DEFAULT_EXPORT_FILE_NAME) },
                onFailure = { viewModel.onBlocklistDocumentPickerUnavailable() },
            )
        },
        onImportBlocklist = {
            launchBlocklistDocumentPicker(
                launch = {
                    importBlocklistLauncher.launch(
                        arrayOf(
                            "application/json",
                            "text/plain",
                            "text/csv",
                            "text/comma-separated-values",
                        ),
                    )
                },
                onFailure = { viewModel.onBlocklistDocumentPickerUnavailable() },
            )
        },
        onSelectBlocklistImportMode = viewModel::selectBlocklistImportMode,
        onConfirmBlocklistImport = viewModel::confirmBlocklistImport,
        onDismissBlocklistImport = viewModel::dismissBlocklistImportPreview,
        onImportSystemBlocklist = viewModel::prepareSystemBlocklistImport,
        onToggleSystemBlocklistSync = viewModel::setSystemBlocklistSyncEnabled,
        onSyncSystemBlocklistNow = viewModel::syncSystemBlocklistNow,
        onPickSenderRuleContactClick = { launchContactPicker(BlockingContactPickTarget.SENDER_RULE) },
        onPickTrustedSenderContactClick = { launchContactPicker(BlockingContactPickTarget.TRUSTED_SENDER) },
        onSelectMultiNumberContact = viewModel::onSelectMultiNumberContact,
        onDismissMultiNumberContactDialog = viewModel::onDismissMultiNumberContactDialog,
        onRuleSearchQueryChange = viewModel::updateRuleSearchQuery,
        onClearRuleFilters = viewModel::clearRuleFilters,
        onEnterRuleSelectionMode = viewModel::enterRuleSelectionMode,
        onToggleRuleSelection = viewModel::toggleRuleSelection,
        onSelectAllVisibleRules = viewModel::selectAllVisibleRules,
        onClearRuleSelection = viewModel::clearRuleSelection,
        onPauseSelectedRules = viewModel::pauseSelectedRules,
        onResumeSelectedRules = viewModel::resumeSelectedRules,
        onRequestDeleteSelectedRules = viewModel::requestDeleteSelectedRules,
        onDismissBulkDeleteRules = viewModel::dismissBulkDeleteRulesConfirmation,
        onConfirmBulkDeleteRules = viewModel::confirmBulkDeleteRules,
        modifier = modifier,
    )
}

@Suppress("LongMethod", "LongParameterList")
@Composable
fun BlockingScreen(
    state: BlockingUiState,
    onBackClick: () -> Unit = {},
    onSelectFilter: (BlockRuleType?) -> Unit = {},
    onOpenAddRule: () -> Unit = {},
    onDismissAddRule: () -> Unit = {},
    onDraftRuleTypeSelected: (BlockRuleType) -> Unit = {},
    onDraftPatternChanged: (String) -> Unit = {},
    onSaveDraftRule: () -> Unit = {},
    onRequestRemoveRule: (BlockRuleItem) -> Unit = {},
    onDismissRemoveRule: () -> Unit = {},
    onRemoveRule: (String) -> Unit = {},
    onRetryLoad: () -> Unit = {},
    onOpenReport1909: () -> Unit = {},
    onUpdateReport1909Sender: (String) -> Unit = {},
    onUpdateReport1909Excerpt: (String) -> Unit = {},
    onDismissReport1909: () -> Unit = {},
    onConfirmSendReport1909: () -> Unit = {},
    onDismissStatusBanner: () -> Unit = {},
    onSelectTab: (BlockingTab) -> Unit = {},
    onReviewQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onDismissQuarantinedReview: () -> Unit = {},
    onRestoreQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onRequestDeleteQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onDismissDeleteQuarantinedMessage: () -> Unit = {},
    onDeleteQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onReportQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onRetryQuarantinedLoad: () -> Unit = {},
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit = {},
    onTrustedSenderInputChanged: (String) -> Unit = {},
    onAddTrustedSender: () -> Unit = {},
    onRemoveTrustedSender: (String) -> Unit = {},
    modifier: Modifier = Modifier,
    onSelectRuleKindFilter: ((BlockingRuleKind?) -> Unit)? = null,
    onDraftRuleKindSelected: ((BlockingRuleKind) -> Unit)? = null,
    onRequestContactsPermission: () -> Unit = {},
    onRetryDraftPreview: () -> Unit = {},
    onQuarantineSearchQueryChange: (String) -> Unit = {},
    onSelectQuarantineReasonFilter: (QuarantineReasonFilter) -> Unit = {},
    onClearQuarantineFilters: () -> Unit = {},
    onEnterQuarantineSelectionMode: () -> Unit = {},
    onToggleQuarantinedSelection: (String) -> Unit = {},
    onSelectAllVisibleQuarantined: () -> Unit = {},
    onClearQuarantinedSelection: () -> Unit = {},
    onRestoreSelectedQuarantined: () -> Unit = {},
    onRequestDeleteSelectedQuarantined: () -> Unit = {},
    onRequestEmptyQuarantine: () -> Unit = {},
    onRequestPermanentBulkDeleteQuarantined: () -> Unit = {},
    onDismissBulkDeleteQuarantined: () -> Unit = {},
    onConfirmBulkDeleteQuarantined: (QuarantineBatchDeleteMode) -> Unit = {},
    onExportBlocklist: () -> Unit = {},
    onImportBlocklist: () -> Unit = {},
    onSelectBlocklistImportMode: (BlocklistImportMode) -> Unit = {},
    onConfirmBlocklistImport: () -> Unit = {},
    onDismissBlocklistImport: () -> Unit = {},
    onRequestPermanentDeleteQuarantinedMessage: () -> Unit = {},
    onConfirmPermanentDeleteQuarantinedMessage: (QuarantinedMessageItem) -> Unit = {},
    onSelectUnknownSenderQuarantineMode: ((UnknownSenderQuarantineMode) -> Unit)? = null,
    onToggleRuleEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onEditRule: (BlockRuleItem) -> Unit = {},
    onOpenReport1909History: () -> Unit = {},
    onDismissReport1909History: () -> Unit = {},
    onRetryReport1909HistoryLoad: () -> Unit = {},
    onUpdateReport1909HistoryFilter: (String) -> Unit = {},
    onClearReport1909HistoryFilter: () -> Unit = {},
    onReReportOrRetryFromHistory: (Trai1909ReportItem) -> Unit = {},
    onRequestDeleteReport1909HistoryEntry: (Trai1909ReportItem) -> Unit = {},
    onDismissDeleteReport1909HistoryEntry: () -> Unit = {},
    onDeleteReport1909HistoryEntry: (String) -> Unit = {},
    onDismissReport1909HistoryStatusBanner: () -> Unit = {},
    onBlockQuarantinedSender: (QuarantinedMessageItem) -> Unit = {},
    onBlockSelectedQuarantinedSenders: () -> Unit = {},
    onUndoSenderBlock: () -> Unit = {},
    onImportSystemBlocklist: () -> Unit = {},
    onToggleSystemBlocklistSync: (Boolean) -> Unit = {},
    onSyncSystemBlocklistNow: () -> Unit = {},
    onPickSenderRuleContactClick: () -> Unit = {},
    onPickTrustedSenderContactClick: () -> Unit = {},
    onSelectMultiNumberContact: (ContactSummary) -> Unit = {},
    onDismissMultiNumberContactDialog: () -> Unit = {},
    onRuleSearchQueryChange: (String) -> Unit = {},
    onClearRuleFilters: (() -> Unit)? = null,
    onEnterRuleSelectionMode: () -> Unit = {},
    onToggleRuleSelection: (String) -> Unit = {},
    onSelectAllVisibleRules: () -> Unit = {},
    onClearRuleSelection: () -> Unit = {},
    onPauseSelectedRules: () -> Unit = {},
    onResumeSelectedRules: () -> Unit = {},
    onRequestDeleteSelectedRules: () -> Unit = {},
    onDismissBulkDeleteRules: () -> Unit = {},
    onConfirmBulkDeleteRules: () -> Unit = {},
    onUndoBulkDeleteRules: () -> Unit = {},
    onOpenStarterSpamPacks: () -> Unit = {},
    onDismissStarterSpamPacks: () -> Unit = {},
    onApplyStarterPack: (StarterSpamPackId) -> Unit = {},
    onUndoStarterPackApply: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val quarantinedCount =
        state.totalQuarantinedCount
            ?: (state.quarantinedState as? QuarantinedContentState.Populated)?.messages?.size
            ?: 0
    val handleSelectRuleKindFilter: (BlockingRuleKind?) -> Unit = { kind ->
        if (onSelectRuleKindFilter != null) {
            onSelectRuleKindFilter(kind)
        } else {
            onSelectFilter(kind?.takeIf { !it.isExtended }?.legacyType)
        }
    }
    val handleClearRuleFilters: () -> Unit = {
        if (onClearRuleFilters != null) {
            onClearRuleFilters()
        } else {
            onRuleSearchQueryChange("")
            handleSelectRuleKindFilter(null)
        }
    }
    val handleDraftRuleKindSelected: (BlockingRuleKind) -> Unit = { kind ->
        if (onDraftRuleKindSelected != null) {
            onDraftRuleKindSelected(kind)
        } else {
            onDraftRuleTypeSelected(kind.legacyType)
        }
    }

    Box(modifier = modifier.fillMaxSize()) {
        Scaffold(
            containerColor = colors.surface,
            topBar = {
                Surface(
                    color = colors.surfaceContainerLow,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(modifier = Modifier.statusBarsPadding()) {
                        AdaptiveHeaderRow(
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 64.dp)
                                    .padding(horizontal = 4.dp),
                            horizontalSpacing = 4.dp,
                            verticalSpacing = 4.dp,
                            titleContent = { titleModifier ->
                                Row(
                                    modifier = titleModifier,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    IconButton(
                                        onClick = onBackClick,
                                        modifier =
                                            Modifier
                                                .size(48.dp)
                                                .testTag("blocking_back_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                            contentDescription = stringResource(R.string.blocking_back_cd),
                                            tint = colors.onSurface,
                                        )
                                    }
                                    Column(
                                        modifier =
                                            Modifier
                                                .weight(1f, fill = false)
                                                .padding(vertical = 4.dp),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.blocking_title),
                                            style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                                            color = colors.onSurface,
                                            modifier = Modifier.semantics { heading() },
                                        )
                                        Text(
                                            text = stringResource(R.string.blocking_subtitle),
                                            style = MaterialTheme.typography.labelMedium,
                                            color = colors.onSurfaceVariant,
                                        )
                                    }
                                }
                            },
                            trailingContent = {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = onOpenReport1909,
                                        modifier =
                                            Modifier
                                                .size(48.dp)
                                                .testTag("blocking_open_report_1909_button"),
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Report,
                                            contentDescription = stringResource(R.string.blocking_report_1909_cd),
                                            tint = colors.primary,
                                        )
                                    }
                                    BlocklistTransferOverflowMenu(
                                        transferInProgress = state.isBlocklistTransferInProgress,
                                        onOpenReport1909History = onOpenReport1909History,
                                        onExportBlocklist = onExportBlocklist,
                                        onImportBlocklist = onImportBlocklist,
                                        isSystemBlocklistAvailable = state.isSystemBlocklistAvailable,
                                        onImportSystemBlocklist = onImportSystemBlocklist,
                                        onOpenStarterSpamPacks = onOpenStarterSpamPacks,
                                    )
                                }
                            },
                        )
                        PrimaryTabRow(
                            selectedTabIndex =
                                when (state.selectedTab) {
                                    BlockingTab.QUARANTINED -> 0
                                    BlockingTab.BLOCK_RULES -> 1
                                },
                            containerColor = colors.surfaceContainerLow,
                            modifier = Modifier.testTag("blocking_tab_row"),
                        ) {
                            Tab(
                                selected = state.selectedTab == BlockingTab.QUARANTINED,
                                onClick = { onSelectTab(BlockingTab.QUARANTINED) },
                                modifier = Modifier.testTag("blocking_tab_quarantined"),
                                text = {
                                    Text(
                                        text =
                                            if (quarantinedCount > 0) {
                                                stringResource(
                                                    R.string.blocking_tab_quarantined_count_format,
                                                    quarantinedCount,
                                                )
                                            } else {
                                                stringResource(R.string.blocking_tab_quarantined)
                                            },
                                        maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                            Tab(
                                selected = state.selectedTab == BlockingTab.BLOCK_RULES,
                                onClick = { onSelectTab(BlockingTab.BLOCK_RULES) },
                                modifier = Modifier.testTag("blocking_tab_rules"),
                                text = {
                                    Text(
                                        text = stringResource(R.string.blocking_tab_rules),
                                        maxLines = 2,
                                        textAlign = TextAlign.Center,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                },
                            )
                        }
                        if (state.isBlocklistTransferInProgress) {
                            AccessibleProgressIndicator(
                                contentDescription = stringResource(R.string.blocking_transfer_in_progress_cd),
                                variant = AccessibleProgressIndicatorVariant.Linear,
                                modifier =
                                    Modifier
                                        .fillMaxWidth()
                                        .testTag("blocking_transfer_progress_indicator"),
                            )
                        }
                        HorizontalDivider(color = colors.outline)
                    }
                }
            },
            floatingActionButton = {
                if (state.selectedTab == BlockingTab.BLOCK_RULES) {
                    PrivateSmsFloatingActionButton(
                        onClick = onOpenAddRule,
                        modifier =
                            Modifier
                                .navigationBarsPadding()
                                .testTag("blocking_add_rule_fab"),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Add,
                            contentDescription = stringResource(R.string.blocking_add_rule_cd),
                        )
                    }
                }
            },
        ) { innerPadding ->
            Column(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(innerPadding),
            ) {
                BlockingStatusBannerHost(
                    state = state,
                    onUndoSenderBlock = onUndoSenderBlock,
                    onUndoBulkDeleteRules = onUndoBulkDeleteRules,
                    onUndoStarterPackApply = onUndoStarterPackApply,
                    onDismissStatusBanner = onDismissStatusBanner,
                )

                when (state.selectedTab) {
                    BlockingTab.QUARANTINED -> {
                        val selectedQuarantinedIdsState = rememberUpdatedState(state.selectedQuarantinedIds)
                        QuarantinedMessagesTabContent(
                            quarantinedState = state.quarantinedState,
                            searchQuery = state.quarantineSearchQuery,
                            selectedReasonFilter = state.selectedQuarantineReasonFilter,
                            selectedQuarantinedIdsState = selectedQuarantinedIdsState,
                            isQuarantineSelectionMode = state.isQuarantineSelectionMode,
                            hasActiveFilters = state.hasActiveQuarantineFilters,
                            onSearchQueryChange = onQuarantineSearchQueryChange,
                            onSelectReasonFilter = onSelectQuarantineReasonFilter,
                            onClearFilters = onClearQuarantineFilters,
                            onEnterSelectionMode = onEnterQuarantineSelectionMode,
                            onToggleSelection = onToggleQuarantinedSelection,
                            onSelectAllVisible = onSelectAllVisibleQuarantined,
                            onClearSelection = onClearQuarantinedSelection,
                            onRestoreSelected = onRestoreSelectedQuarantined,
                            onBlockSelectedSenders = onBlockSelectedQuarantinedSenders,
                            onDeleteSelected = onRequestDeleteSelectedQuarantined,
                            onEmptyQuarantine = onRequestEmptyQuarantine,
                            onReviewMessage = onReviewQuarantinedMessage,
                            onRestoreMessage = onRestoreQuarantinedMessage,
                            onDeleteMessage = onRequestDeleteQuarantinedMessage,
                            onRetryLoad = onRetryQuarantinedLoad,
                        )
                    }

                    BlockingTab.BLOCK_RULES -> {
                        val selectedRuleIdsState = rememberUpdatedState(state.selectedRuleIds)
                        BlockRulesTabContent(
                            state = state,
                            selectedRuleIdsState = selectedRuleIdsState,
                            onSelectRuleKindFilter = handleSelectRuleKindFilter,
                            onRuleSearchQueryChange = onRuleSearchQueryChange,
                            onClearRuleFilters = handleClearRuleFilters,
                            onEnterRuleSelectionMode = onEnterRuleSelectionMode,
                            onToggleRuleSelection = onToggleRuleSelection,
                            onSelectAllVisibleRules = onSelectAllVisibleRules,
                            onClearRuleSelection = onClearRuleSelection,
                            onPauseSelectedRules = onPauseSelectedRules,
                            onResumeSelectedRules = onResumeSelectedRules,
                            onDeleteSelectedRules = onRequestDeleteSelectedRules,
                            onOpenAddRule = onOpenAddRule,
                            onToggleRuleEnabled = onToggleRuleEnabled,
                            onEditRule = onEditRule,
                            onRemoveRule = onRequestRemoveRule,
                            onRetryLoad = onRetryLoad,
                            onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                            onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
                            onRequestContactsPermission = onRequestContactsPermission,
                            onTrustedSenderInputChanged = onTrustedSenderInputChanged,
                            onAddTrustedSender = onAddTrustedSender,
                            onRemoveTrustedSender = onRemoveTrustedSender,
                            onPickTrustedSenderContactClick = onPickTrustedSenderContactClick,
                            onToggleSystemBlocklistSync = onToggleSystemBlocklistSync,
                            onSyncSystemBlocklistNow = onSyncSystemBlocklistNow,
                            onApplyStarterPack = onApplyStarterPack,
                        )
                    }
                }
            }
        }

        BlockingOverlays(
            activeOverlay = state.activeOverlay,
            isQuarantinedSenderBlocked = state::isQuarantinedSenderBlocked,
            report1909HistoryState = state.report1909HistoryState,
            report1909HistoryFilterQuery = state.report1909HistoryFilterQuery,
            onDraftRuleKindSelected = handleDraftRuleKindSelected,
            onDraftPatternChanged = onDraftPatternChanged,
            onPickSenderRuleContactClick = onPickSenderRuleContactClick,
            onRetryDraftPreview = onRetryDraftPreview,
            onSaveDraftRule = onSaveDraftRule,
            onDismissAddRule = onDismissAddRule,
            onUpdateReport1909Sender = onUpdateReport1909Sender,
            onUpdateReport1909Excerpt = onUpdateReport1909Excerpt,
            onConfirmSendReport1909 = onConfirmSendReport1909,
            onDismissReport1909 = onDismissReport1909,
            onRestoreQuarantinedMessage = onRestoreQuarantinedMessage,
            onBlockQuarantinedSender = onBlockQuarantinedSender,
            onRequestDeleteQuarantined = onRequestDeleteQuarantinedMessage,
            onReportQuarantinedMessage = onReportQuarantinedMessage,
            onDismissQuarantinedReview = onDismissQuarantinedReview,
            onConfirmDeleteRule = { rule -> onRemoveRule(rule.ruleId) },
            onDismissDeleteRule = onDismissRemoveRule,
            onConfirmBulkDeleteRules = onConfirmBulkDeleteRules,
            onDismissBulkDeleteRules = onDismissBulkDeleteRules,
            onConfirmDeleteQuarantined = onDeleteQuarantinedMessage,
            onRequestPermanentDeleteQuarantined = onRequestPermanentDeleteQuarantinedMessage,
            onConfirmPermanentDeleteQuarantined = onConfirmPermanentDeleteQuarantinedMessage,
            onDismissDeleteQuarantined = onDismissDeleteQuarantinedMessage,
            onRequestPermanentBulkDeleteQuarantined = onRequestPermanentBulkDeleteQuarantined,
            onConfirmBulkDeleteQuarantined = onConfirmBulkDeleteQuarantined,
            onDismissBulkDeleteQuarantined = onDismissBulkDeleteQuarantined,
            onSelectBlocklistImportMode = onSelectBlocklistImportMode,
            onConfirmBlocklistImport = onConfirmBlocklistImport,
            onDismissBlocklistImport = onDismissBlocklistImport,
            onRetryReport1909HistoryLoad = onRetryReport1909HistoryLoad,
            onUpdateReport1909HistoryFilter = onUpdateReport1909HistoryFilter,
            onClearReport1909HistoryFilter = onClearReport1909HistoryFilter,
            onReReportOrRetryFromHistory = onReReportOrRetryFromHistory,
            onRequestDeleteReport1909HistoryEntry = onRequestDeleteReport1909HistoryEntry,
            onDismissDeleteReport1909HistoryEntry = onDismissDeleteReport1909HistoryEntry,
            onDeleteReport1909HistoryEntry = onDeleteReport1909HistoryEntry,
            onDismissReport1909HistoryStatusBanner = onDismissReport1909HistoryStatusBanner,
            onOpenNewReport1909FromHistory = onOpenReport1909,
            onDismissReport1909History = onDismissReport1909History,
        )

        StarterSpamPacksSheetHost(
            activeOverlay = state.activeOverlay,
            applyingPackId = state.applyingStarterPackId,
            onApplyStarterPack = onApplyStarterPack,
            onDismiss = onDismissStarterSpamPacks,
            starterPackStatuses = state.starterPackStatuses,
            sheetFeedbackMessage = state.starterPacksSheetFeedbackMessage,
            sheetFeedbackRes = state.starterPacksSheetFeedbackRes,
            showViewRulesAction = state.showStarterPacksViewRulesAction,
        )

        if (state.multiNumberContactChoices.isNotEmpty()) {
            MultiNumberContactPickerDialog(
                items = state.multiNumberContactChoices,
                contactDisplayName = state.multiNumberContactChoices.first().displayName,
                fallbackTitle = stringResource(R.string.blocking_choose_phone_number_title),
                cancelLabel = stringResource(R.string.blocking_cancel),
                primaryText = { it.phoneNumber },
                secondaryText = { it.phoneTypeLabel },
                onSelect = onSelectMultiNumberContact,
                onDismiss = onDismissMultiNumberContactDialog,
                dialogTestTag = "blocking_multi_number_picker_dialog",
                optionTestTagPrefix = "blocking_multi_number_option",
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BlockingOverlays(
    activeOverlay: BlockingOverlayState,
    isQuarantinedSenderBlocked: (QuarantinedMessageItem) -> Boolean,
    report1909HistoryState: Report1909HistoryContentState,
    report1909HistoryFilterQuery: String,
    onDraftRuleKindSelected: (BlockingRuleKind) -> Unit,
    onDraftPatternChanged: (String) -> Unit,
    onPickSenderRuleContactClick: () -> Unit,
    onRetryDraftPreview: () -> Unit,
    onSaveDraftRule: () -> Unit,
    onDismissAddRule: () -> Unit,
    onUpdateReport1909Sender: (String) -> Unit,
    onUpdateReport1909Excerpt: (String) -> Unit,
    onConfirmSendReport1909: () -> Unit,
    onDismissReport1909: () -> Unit,
    onRestoreQuarantinedMessage: (QuarantinedMessageItem) -> Unit,
    onBlockQuarantinedSender: (QuarantinedMessageItem) -> Unit,
    onRequestDeleteQuarantined: (QuarantinedMessageItem) -> Unit,
    onReportQuarantinedMessage: (QuarantinedMessageItem) -> Unit,
    onDismissQuarantinedReview: () -> Unit,
    onConfirmDeleteRule: (BlockRuleItem) -> Unit,
    onDismissDeleteRule: () -> Unit,
    onConfirmBulkDeleteRules: () -> Unit,
    onDismissBulkDeleteRules: () -> Unit,
    onConfirmDeleteQuarantined: (QuarantinedMessageItem) -> Unit,
    onRequestPermanentDeleteQuarantined: () -> Unit,
    onConfirmPermanentDeleteQuarantined: (QuarantinedMessageItem) -> Unit,
    onDismissDeleteQuarantined: () -> Unit,
    onRequestPermanentBulkDeleteQuarantined: () -> Unit,
    onConfirmBulkDeleteQuarantined: (QuarantineBatchDeleteMode) -> Unit,
    onDismissBulkDeleteQuarantined: () -> Unit,
    onSelectBlocklistImportMode: (BlocklistImportMode) -> Unit,
    onConfirmBlocklistImport: () -> Unit,
    onDismissBlocklistImport: () -> Unit,
    onRetryReport1909HistoryLoad: () -> Unit,
    onUpdateReport1909HistoryFilter: (String) -> Unit,
    onClearReport1909HistoryFilter: () -> Unit,
    onReReportOrRetryFromHistory: (Trai1909ReportItem) -> Unit,
    onRequestDeleteReport1909HistoryEntry: (Trai1909ReportItem) -> Unit,
    onDismissDeleteReport1909HistoryEntry: () -> Unit,
    onDeleteReport1909HistoryEntry: (String) -> Unit,
    onDismissReport1909HistoryStatusBanner: () -> Unit,
    onOpenNewReport1909FromHistory: () -> Unit,
    onDismissReport1909History: () -> Unit,
) {
    when (activeOverlay) {
        BlockingOverlayState.None,
        BlockingOverlayState.StarterSpamPacks,
        -> Unit

        is BlockingOverlayState.AddRule -> {
            AddBlockRuleOverlay(
                selectedKind = activeOverlay.draftRuleKind,
                pattern = activeOverlay.draftPattern,
                isEditing = activeOverlay.isEditing,
                hasUnsavedChanges = activeOverlay.hasUnsavedChanges,
                baselineKey = Triple(activeOverlay.editingRuleId, activeOverlay.initialKind, activeOverlay.initialPattern),
                errorText = activeOverlay.draftErrorRes?.resolve() ?: activeOverlay.draftError,
                previewState = activeOverlay.previewState,
                onSelectKind = onDraftRuleKindSelected,
                onPatternChanged = onDraftPatternChanged,
                onPickContactClick = onPickSenderRuleContactClick,
                onRetryPreview = onRetryDraftPreview,
                onSave = onSaveDraftRule,
                onDismiss = onDismissAddRule,
            )
        }

        is BlockingOverlayState.Report1909 -> {
            Report1909ConfirmationOverlay(
                draft = activeOverlay.draft,
                hasUnsavedChanges = activeOverlay.hasUnsavedChanges,
                baselineKey = activeOverlay.initialDraft,
                isSubmitting = activeOverlay.isSubmitting,
                errorMessage = activeOverlay.errorMessageRes?.resolve() ?: activeOverlay.errorMessage,
                senderTouched = activeOverlay.senderTouched,
                excerptTouched = activeOverlay.excerptTouched,
                submitAttempted = activeOverlay.submitAttempted,
                onSenderChanged = onUpdateReport1909Sender,
                onExcerptChanged = onUpdateReport1909Excerpt,
                onConfirmSend = onConfirmSendReport1909,
                onDismiss = onDismissReport1909,
            )
        }

        is BlockingOverlayState.ReviewingQuarantined -> {
            val item = activeOverlay.item
            QuarantinedMessageReviewModal(
                overlay = activeOverlay,
                isAlreadyBlockedBySenderRule = isQuarantinedSenderBlocked(item),
                onRestoreClick = { onRestoreQuarantinedMessage(item) },
                onBlockSenderClick = { onBlockQuarantinedSender(item) },
                onDeleteClick = { onRequestDeleteQuarantined(item) },
                onReport1909Click = { onReportQuarantinedMessage(item) },
                onDismiss = onDismissQuarantinedReview,
            )
        }

        is BlockingOverlayState.ConfirmDeleteRule,
        is BlockingOverlayState.ConfirmBulkDeleteRules,
        -> {
            BlockRuleDeleteConfirmationOverlay(
                activeOverlay = activeOverlay,
                onConfirmDeleteRule = onConfirmDeleteRule,
                onDismissDeleteRule = onDismissDeleteRule,
                onConfirmBulkDeleteRules = onConfirmBulkDeleteRules,
                onDismissBulkDeleteRules = onDismissBulkDeleteRules,
            )
        }

        is BlockingOverlayState.ConfirmDeleteQuarantined -> {
            val item = activeOverlay.item
            ConfirmDeleteQuarantinedDialog(
                item = item,
                onMoveToRecycleBin = { onConfirmDeleteQuarantined(item) },
                onRequestPermanentDelete = onRequestPermanentDeleteQuarantined,
                onDismiss = onDismissDeleteQuarantined,
            )
        }

        is BlockingOverlayState.ConfirmPermanentDeleteQuarantined -> {
            val item = activeOverlay.item
            ConfirmPermanentDeleteQuarantinedDialog(
                item = item,
                onConfirmPermanentDelete = { onConfirmPermanentDeleteQuarantined(item) },
                onDismiss = onDismissDeleteQuarantined,
            )
        }

        is BlockingOverlayState.ConfirmBulkDeleteQuarantined -> {
            ConfirmBulkDeleteQuarantinedDialog(
                itemCount = activeOverlay.smsIds.size,
                isEmptyQuarantine = activeOverlay.isEmptyQuarantine,
                isFilteredScope = activeOverlay.isFilteredScope,
                onMoveToRecycleBin = {
                    onConfirmBulkDeleteQuarantined(QuarantineBatchDeleteMode.MOVE_TO_RECYCLE_BIN)
                },
                onRequestPermanentDelete = onRequestPermanentBulkDeleteQuarantined,
                onDismiss = onDismissBulkDeleteQuarantined,
            )
        }

        is BlockingOverlayState.ConfirmPermanentBulkDeleteQuarantined -> {
            ConfirmPermanentBulkDeleteQuarantinedDialog(
                itemCount = activeOverlay.smsIds.size,
                onConfirmPermanentDelete = {
                    onConfirmBulkDeleteQuarantined(QuarantineBatchDeleteMode.DELETE_PERMANENTLY)
                },
                onDismiss = onDismissBulkDeleteQuarantined,
            )
        }

        is BlockingOverlayState.BlocklistImportPreview -> {
            BlocklistImportPreviewOverlay(
                preview = activeOverlay.preview,
                selectedMode = activeOverlay.selectedMode,
                isApplying = activeOverlay.isApplying,
                onSelectMode = onSelectBlocklistImportMode,
                onConfirm = onConfirmBlocklistImport,
                onDismiss = onDismissBlocklistImport,
            )
        }

        is BlockingOverlayState.Report1909History -> {
            val filteredReports =
                remember(report1909HistoryState, report1909HistoryFilterQuery) {
                    filterReport1909HistoryState(report1909HistoryState, report1909HistoryFilterQuery)
                }
            Report1909HistoryOverlay(
                overlay = activeOverlay,
                historyState = report1909HistoryState,
                filteredReports = filteredReports,
                filterQuery = report1909HistoryFilterQuery,
                onDismissStatusBanner = onDismissReport1909HistoryStatusBanner,
                onRetryLoad = onRetryReport1909HistoryLoad,
                onFilterQueryChanged = onUpdateReport1909HistoryFilter,
                onClearFilter = onClearReport1909HistoryFilter,
                onReReportOrRetry = onReReportOrRetryFromHistory,
                onRequestDeleteEntry = onRequestDeleteReport1909HistoryEntry,
                onConfirmDeleteEntry = onDeleteReport1909HistoryEntry,
                onDismissDeleteConfirmation = onDismissDeleteReport1909HistoryEntry,
                onNewReport = onOpenNewReport1909FromHistory,
                onDismiss = onDismissReport1909History,
            )
        }
    }
}

internal fun filterReport1909HistoryState(
    historyState: Report1909HistoryContentState,
    query: String,
): List<Trai1909ReportItem> {
    val reports = (historyState as? Report1909HistoryContentState.Populated)?.reports
    return if (reports.isNullOrEmpty()) {
        emptyList()
    } else {
        filterTrai1909Reports(reports, query)
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun QuarantinedMessagesTabContent(
    quarantinedState: QuarantinedContentState,
    searchQuery: String,
    selectedReasonFilter: QuarantineReasonFilter,
    selectedQuarantinedIdsState: State<Set<String>>,
    isQuarantineSelectionMode: Boolean,
    hasActiveFilters: Boolean,
    onSearchQueryChange: (String) -> Unit,
    onSelectReasonFilter: (QuarantineReasonFilter) -> Unit,
    onClearFilters: () -> Unit,
    onEnterSelectionMode: () -> Unit,
    onToggleSelection: (String) -> Unit,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRestoreSelected: () -> Unit,
    onBlockSelectedSenders: () -> Unit,
    onDeleteSelected: () -> Unit,
    onEmptyQuarantine: () -> Unit,
    onReviewMessage: (QuarantinedMessageItem) -> Unit,
    onRestoreMessage: (QuarantinedMessageItem) -> Unit,
    onDeleteMessage: (QuarantinedMessageItem) -> Unit,
    onRetryLoad: () -> Unit,
) {
    val selectionState = rememberSelectionStateHolder(selectedQuarantinedIdsState)
    val isSelectionMode by
        remember(isQuarantineSelectionMode, selectedQuarantinedIdsState) {
            derivedStateOf { isQuarantineSelectionMode || selectedQuarantinedIdsState.value.isNotEmpty() }
        }
    SearchFilterBackHandler(
        hasActiveQuery = searchQuery.isNotBlank(),
        hasActiveFilters = selectedReasonFilter != QuarantineReasonFilter.ALL,
        onClearQuery = { onSearchQueryChange("") },
        onClearFilters = { onSelectReasonFilter(QuarantineReasonFilter.ALL) },
    )
    BackHandler(
        enabled = isSelectionMode,
        onBack = onClearSelection,
    )

    when (quarantinedState) {
        QuarantinedContentState.Loading -> {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Loading,
                message = stringResource(R.string.blocking_loading_quarantined),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("blocking_quarantined_loading_state"),
            )
        }

        is QuarantinedContentState.Error -> {
            AccessibleStatePlaceholder(
                kind = AccessibleStatePlaceholderKind.Error,
                message = quarantinedState.messageRes?.resolve() ?: quarantinedState.message,
                icon = Icons.Outlined.ErrorOutline,
                actionLabel = stringResource(R.string.blocking_retry),
                onActionClick = onRetryLoad,
                actionTestTag = "blocking_quarantined_retry_button",
                modifier =
                    Modifier
                        .fillMaxSize()
                        .testTag("blocking_quarantined_error_state"),
            )
        }

        QuarantinedContentState.Empty -> {
            AccessibleListEmptyState(
                icon = Icons.Outlined.Shield,
                title = stringResource(R.string.blocking_empty_quarantined_title),
                message = stringResource(R.string.blocking_empty_quarantined_body),
                modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .testTag("blocking_quarantined_empty_state"),
            )
        }

        is QuarantinedContentState.FilteredEmpty -> {
            Column(modifier = Modifier.fillMaxSize()) {
                QuarantineSearchAndFilterBar(
                    searchQuery = searchQuery,
                    onSearchQueryChange = onSearchQueryChange,
                    selectedReasonFilter = selectedReasonFilter,
                    onSelectReasonFilter = onSelectReasonFilter,
                    showEmptyQuarantineAction = false,
                    isFilteredScope = hasActiveFilters,
                    onEmptyQuarantineClick = onEmptyQuarantine,
                )
                QuarantineFilteredEmptyContent(
                    onClearFilters = onClearFilters,
                    modifier = Modifier.weight(1f),
                )
            }
        }

        is QuarantinedContentState.Populated -> {
            Column(modifier = Modifier.fillMaxSize()) {
                if (isSelectionMode) {
                    QuarantineSelectionBarSlot(
                        selectedQuarantinedIdsState = selectedQuarantinedIdsState,
                        onSelectAllVisible = onSelectAllVisible,
                        onClearSelection = onClearSelection,
                        onRestoreSelected = onRestoreSelected,
                        onBlockSelectedSenders = onBlockSelectedSenders,
                        onDeleteSelected = onDeleteSelected,
                    )
                }
                LazyColumn(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("blocking_quarantined_list"),
                    contentPadding =
                        PaddingValues(
                            top = 4.dp,
                            bottom = 24.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    item(
                        key = "quarantine_search_and_filter_bar",
                        contentType = BlockingListContentType.QUARANTINE_SEARCH_BAR,
                    ) {
                        QuarantineSearchAndFilterBar(
                            searchQuery = searchQuery,
                            onSearchQueryChange = onSearchQueryChange,
                            selectedReasonFilter = selectedReasonFilter,
                            onSelectReasonFilter = onSelectReasonFilter,
                            showEmptyQuarantineAction = quarantinedState.messages.isNotEmpty(),
                            isFilteredScope = hasActiveFilters,
                            onEmptyQuarantineClick = onEmptyQuarantine,
                            isSelectionMode = isSelectionMode,
                            showSelectAction = quarantinedState.messages.isNotEmpty(),
                            onToggleSelectionMode = {
                                if (isSelectionMode) {
                                    onClearSelection()
                                } else {
                                    onEnterSelectionMode()
                                }
                            },
                        )
                    }
                    items(
                        items = quarantinedState.messages,
                        key = { it.smsId },
                        contentType = { BlockingListContentType.QUARANTINED_MESSAGE_CARD },
                    ) { item ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            QuarantinedMessageCardSelectionSlot(
                                item = item,
                                isSelectionMode = isSelectionMode,
                                selectionState = selectionState,
                                onToggleSelection = onToggleSelection,
                                onReviewMessage = onReviewMessage,
                                onRestoreMessage = onRestoreMessage,
                                onDeleteMessage = onDeleteMessage,
                            )
                        }
                    }
                }
            }
        }
    }
}

internal var onQuarantinedMessageCardComposedForTest: ((String) -> Unit)? = null

@Composable
private fun QuarantineSelectionBarSlot(
    selectedQuarantinedIdsState: State<Set<String>>,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onRestoreSelected: () -> Unit,
    onBlockSelectedSenders: () -> Unit,
    onDeleteSelected: () -> Unit,
) {
    QuarantineSelectionBar(
        selectedCount = selectedQuarantinedIdsState.value.size,
        onSelectAllVisible = onSelectAllVisible,
        onClearSelection = onClearSelection,
        onRestoreSelected = onRestoreSelected,
        onDeleteSelected = onDeleteSelected,
        onBlockSelectedSenders = onBlockSelectedSenders,
    )
}

@Composable
private fun QuarantinedMessageCardSelectionSlot(
    item: QuarantinedMessageItem,
    isSelectionMode: Boolean,
    selectionState: SelectionStateHolder<String>,
    onToggleSelection: (String) -> Unit,
    onReviewMessage: (QuarantinedMessageItem) -> Unit,
    onRestoreMessage: (QuarantinedMessageItem) -> Unit,
    onDeleteMessage: (QuarantinedMessageItem) -> Unit,
) {
    val isSelected = selectionState.isSelected(item.smsId)
    val onToggleSelect = remember(item.smsId, onToggleSelection) { { onToggleSelection(item.smsId) } }
    val onReviewClick = remember(item, onReviewMessage) { { onReviewMessage(item) } }
    val onRestoreClick = remember(item, onRestoreMessage) { { onRestoreMessage(item) } }
    val onDeleteClick = remember(item, onDeleteMessage) { { onDeleteMessage(item) } }
    onQuarantinedMessageCardComposedForTest?.invoke(item.smsId)
    QuarantinedMessageCard(
        item = item,
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onToggleSelect = onToggleSelect,
        onReviewClick = onReviewClick,
        onRestoreClick = onRestoreClick,
        onDeleteClick = onDeleteClick,
    )
}

@Composable
private fun QuarantinedMessageCard(
    item: QuarantinedMessageItem,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onReviewClick: () -> Unit,
    onRestoreClick: () -> Unit,
    onDeleteClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(item.timestampEpochMillis, locale) {
            formatQuarantineTimestamp(item.timestampEpochMillis, locale = locale)
        }
    val senderDisplay = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) }
    val selectCd = stringResource(R.string.blocking_quarantine_select_message_cd_format, senderDisplay)
    val deselectCd = stringResource(R.string.blocking_quarantine_deselect_message_action, senderDisplay)
    val reviewActionLabel = stringResource(R.string.blocking_quarantine_review_message_action, senderDisplay)
    val reasonLabel =
        when (val reason = item.reason) {
            QuarantineReason.Spam -> stringResource(R.string.blocking_reason_spam)
            QuarantineReason.UnknownSender -> stringResource(R.string.blocking_reason_unknown_sender)
            is QuarantineReason.BlockedRule ->
                stringResource(
                    R.string.blocking_reason_blocked_rule_format,
                    stringResource(reason.ruleKind.labelRes),
                    formatRulePatternDisplay(reason.ruleKind, reason.pattern),
                )
        }
    val reasonContainerColor =
        if (item.reason == QuarantineReason.UnknownSender) {
            colors.secondaryContainer
        } else {
            colors.errorContainer
        }
    val reasonContentColor =
        if (item.reason == QuarantineReason.UnknownSender) {
            colors.onSecondaryContainer
        } else {
            colors.onErrorContainer
        }

    SelectableActionCard(
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onToggleSelect = onToggleSelect,
        onPrimaryClick = onReviewClick,
        onLongClick = onToggleSelect,
        primaryClickLabel = reviewActionLabel,
        selectionClickLabel = if (isSelected) deselectCd else selectCd,
        showCheckbox = isSelectionMode,
        checkboxModifier = Modifier.testTag("quarantined_select_${item.smsId}"),
        containerColor = if (isSelected) colors.secondaryContainer else colors.surfaceContainerLow,
        border =
            if (isSelected) {
                BorderStroke(1.5.dp, colors.primary)
            } else {
                BorderStroke(1.dp, controlBorder)
            },
        contentPadding = PaddingValues(14.dp),
        sectionSpacing = 8.dp,
        contentVerticalSpacing = 8.dp,
        contentRowAlignment = Alignment.Top,
        modifier = Modifier.testTag("quarantined_message_${item.smsId}"),
        contentModifier = Modifier.testTag("quarantined_message_content_${item.smsId}"),
        actions = {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                PrivateSmsOutlinedButton(
                    onClick = onReviewClick,
                    modifier = Modifier.testTag("quarantined_review_${item.smsId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Visibility,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.blocking_review))
                }

                PrivateSmsOutlinedButton(
                    onClick = onRestoreClick,
                    modifier = Modifier.testTag("quarantined_restore_${item.smsId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.RestoreFromTrash,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(stringResource(R.string.blocking_restore))
                }

                IconButton(
                    onClick = onDeleteClick,
                    modifier =
                        Modifier
                            .size(48.dp)
                            .testTag("quarantined_delete_${item.smsId}"),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Delete,
                        contentDescription =
                            stringResource(R.string.blocking_delete_quarantined_cd_format, senderDisplay),
                        tint = colors.error,
                    )
                }
            }
        },
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = senderDisplay,
                style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
            )
            Text(
                text = formattedTime,
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }

        Surface(
            color = reasonContainerColor,
            shape = CircleShape,
        ) {
            Text(
                text = reasonLabel,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                color = reasonContentColor,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
            )
        }

        Text(
            text = item.body,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun BlockingStatusBannerHost(
    state: BlockingUiState,
    onUndoSenderBlock: () -> Unit,
    onUndoBulkDeleteRules: () -> Unit,
    onUndoStarterPackApply: () -> Unit,
    onDismissStatusBanner: () -> Unit,
) {
    val resolvedBannerMessage = resolveStatusBannerMessage(state) ?: return
    val hasSenderBlockUndo = state.activeSenderBlockUndo != null
    val hasBulkDeleteRulesUndo = state.activeBulkDeleteRulesUndo != null
    val hasStarterPackUndo = state.activeStarterPackUndo != null
    val hasUndoAction = hasSenderBlockUndo || hasBulkDeleteRulesUndo || hasStarterPackUndo
    val undoClick: () -> Unit =
        when {
            hasStarterPackUndo -> onUndoStarterPackApply
            hasBulkDeleteRulesUndo -> onUndoBulkDeleteRules
            else -> onUndoSenderBlock
        }
    val undoEnabled =
        when {
            hasStarterPackUndo -> !state.isUndoingStarterPack
            hasBulkDeleteRulesUndo -> !state.isUndoingBulkDeleteRules
            else -> !state.isUndoingSenderBlock
        }
    AccessibleStatusBanner(
        message = resolvedBannerMessage,
        severity =
            if (state.statusBannerIsError) {
                AccessibleStatusBannerSeverity.Error
            } else {
                AccessibleStatusBannerSeverity.Info
            },
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
                .testTag("blocking_status_banner"),
        actionsContent = {
            if (hasUndoAction) {
                TextButton(
                    onClick = undoClick,
                    enabled = undoEnabled,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("blocking_status_banner_undo"),
                ) {
                    Text(stringResource(R.string.blocking_undo))
                }
            }
            TextButton(
                onClick = onDismissStatusBanner,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag("blocking_status_banner_dismiss"),
            ) {
                Text(stringResource(R.string.blocking_dismiss))
            }
        },
    )
}

@Composable
private fun QuarantinedMessageReviewModal(
    overlay: BlockingOverlayState.ReviewingQuarantined,
    isAlreadyBlockedBySenderRule: Boolean,
    onRestoreClick: () -> Unit,
    onBlockSenderClick: () -> Unit,
    onDeleteClick: () -> Unit,
    onReport1909Click: () -> Unit,
    onDismiss: () -> Unit,
) {
    val item = overlay.item
    val errorMessage = overlay.errorMessageRes?.resolve() ?: overlay.errorMessage
    val isBlockingSender = overlay.isBlockingSender
    val colors = MaterialTheme.colorScheme
    val canBlockSender = item.senderAddress.isNotBlank() && !isAlreadyBlockedBySenderRule
    val windowHeight =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.height
                .toDp()
        }
    val maxDialogHeight = (windowHeight - 112.dp).coerceAtLeast(160.dp)
    val locale = LocalLocale.current.platformLocale
    val formattedTime =
        remember(item.timestampEpochMillis, locale) {
            formatQuarantineTimestamp(item.timestampEpochMillis, locale = locale)
        }
    val reasonDescription =
        when (val reason = item.reason) {
            QuarantineReason.Spam -> stringResource(R.string.blocking_reason_marked_spam)
            QuarantineReason.UnknownSender -> stringResource(R.string.blocking_reason_unknown_sender_detail)
            is QuarantineReason.BlockedRule ->
                stringResource(
                    R.string.blocking_reason_matched_rule_format,
                    stringResource(reason.ruleKind.labelRes).lowercase(locale),
                    formatRulePatternDisplay(reason.ruleKind, reason.pattern),
                )
        }

    MySmsModalDialog(
        onDismissRequest = onDismiss,
        allowDismiss = true,
        containerColor = colors.surfaceContainerLowest,
        testTag = "quarantined_review_dialog",
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(max = maxDialogHeight)
                    .verticalScroll(rememberScrollState())
                    .padding(20.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = item.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) },
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.blocking_review_meta_format, formattedTime, reasonDescription),
                style = MaterialTheme.typography.labelMedium,
                color = colors.onSurfaceVariant,
            )
            if (isAlreadyBlockedBySenderRule) {
                Surface(
                    color = colors.secondaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.testTag("quarantined_review_sender_blocked_badge"),
                ) {
                    Text(
                        text = stringResource(R.string.blocking_review_sender_already_blocked),
                        style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }
            errorMessage?.let { modalError ->
                AccessibleStatusBanner(
                    message = modalError,
                    severity = AccessibleStatusBannerSeverity.Error,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("quarantined_review_error_banner"),
                    actionsContent = {
                        TextButton(
                            onClick = onBlockSenderClick,
                            enabled = !isBlockingSender,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag("quarantined_review_error_retry_button"),
                        ) {
                            Text(stringResource(R.string.blocking_retry))
                        }
                    },
                )
            }
            Surface(
                color = colors.surfaceContainerLow,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = item.body,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface,
                    modifier = Modifier.padding(12.dp),
                )
            }
            Button(
                onClick = onRestoreClick,
                shape = CircleShape,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag("quarantined_review_restore_button"),
            ) {
                Text(stringResource(R.string.blocking_restore_to_inbox))
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (canBlockSender) {
                    PrivateSmsOutlinedButton(
                        onClick = onBlockSenderClick,
                        enabled = !isBlockingSender,
                        modifier = Modifier.testTag("quarantined_review_block_sender_button"),
                    ) {
                        Text(
                            if (isBlockingSender) {
                                stringResource(R.string.blocking_block_sender_in_progress)
                            } else {
                                stringResource(R.string.blocking_block_sender)
                            },
                        )
                    }
                }
                PrivateSmsOutlinedButton(
                    onClick = onReport1909Click,
                    modifier = Modifier.testTag("quarantined_review_report_button"),
                ) {
                    Text(stringResource(R.string.blocking_report_1909))
                }
                PrivateSmsOutlinedButton(
                    onClick = onDeleteClick,
                    isError = true,
                    modifier = Modifier.testTag("quarantined_review_delete_button"),
                ) {
                    Text(stringResource(R.string.blocking_delete))
                }
            }
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .align(Alignment.End)
                        .heightIn(min = 48.dp)
                        .testTag("quarantined_review_close_button"),
            ) {
                Text(stringResource(R.string.blocking_close))
            }
        }
    }
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun BlockRulesTabContent(
    state: BlockingUiState,
    selectedRuleIdsState: State<Set<String>>,
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onRuleSearchQueryChange: (String) -> Unit,
    onClearRuleFilters: () -> Unit,
    onEnterRuleSelectionMode: () -> Unit,
    onToggleRuleSelection: (String) -> Unit,
    onSelectAllVisibleRules: () -> Unit,
    onClearRuleSelection: () -> Unit,
    onPauseSelectedRules: () -> Unit,
    onResumeSelectedRules: () -> Unit,
    onDeleteSelectedRules: () -> Unit,
    onOpenAddRule: () -> Unit,
    onRemoveRule: (BlockRuleItem) -> Unit,
    onRetryLoad: () -> Unit,
    onToggleRuleEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onEditRule: (BlockRuleItem) -> Unit = {},
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit = {},
    onSelectUnknownSenderQuarantineMode: ((UnknownSenderQuarantineMode) -> Unit)? = null,
    onRequestContactsPermission: () -> Unit = {},
    onTrustedSenderInputChanged: (String) -> Unit = {},
    onAddTrustedSender: () -> Unit = {},
    onRemoveTrustedSender: (String) -> Unit = {},
    onPickTrustedSenderContactClick: () -> Unit = {},
    onToggleSystemBlocklistSync: (Boolean) -> Unit = {},
    onSyncSystemBlocklistNow: () -> Unit = {},
    onApplyStarterPack: (StarterSpamPackId) -> Unit = {},
) {
    val selectionState = rememberSelectionStateHolder(selectedRuleIdsState)
    val isSelectionMode by
        remember(state.isRuleSelectionMode, selectedRuleIdsState) {
            derivedStateOf { state.isRuleSelectionMode || selectedRuleIdsState.value.isNotEmpty() }
        }
    SearchFilterBackHandler(
        hasActiveQuery = state.ruleSearchQuery.isNotBlank(),
        hasActiveFilters = state.effectiveFilterKind != null,
        onClearQuery = { onRuleSearchQueryChange("") },
        onClearFilters = { onSelectRuleKindFilter(null) },
    )
    BackHandler(
        enabled = isSelectionMode,
        onBack = onClearRuleSelection,
    )
    val resolvedTrustedSenderError =
        state.trustedSenderInputErrorRes?.resolve() ?: state.trustedSenderInputError
    val effectiveSpamStats =
        remember(state.spamStats, state.contentState, state.quarantinedState) {
            state.effectiveSpamStats
        }

    when (val content = state.contentState) {
        BlockingContentState.Loading -> {
            BlockRulesScrollableStateContainer(
                state = state,
                effectiveSpamStats = effectiveSpamStats,
                onSelectRuleKindFilter = onSelectRuleKindFilter,
                onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                onRequestContactsPermission = onRequestContactsPermission,
                onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
                onSearchQueryChange = onRuleSearchQueryChange,
            ) {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Loading,
                    message = stringResource(R.string.blocking_loading_rules),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp)
                            .testTag("blocking_loading_state"),
                )
            }
        }

        is BlockingContentState.Error -> {
            BlockRulesScrollableStateContainer(
                state = state,
                effectiveSpamStats = effectiveSpamStats,
                onSelectRuleKindFilter = onSelectRuleKindFilter,
                onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                onRequestContactsPermission = onRequestContactsPermission,
                onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
                onSearchQueryChange = onRuleSearchQueryChange,
            ) {
                AccessibleStatePlaceholder(
                    kind = AccessibleStatePlaceholderKind.Error,
                    message = content.messageRes?.resolve() ?: content.message,
                    icon = Icons.Outlined.ErrorOutline,
                    actionLabel = stringResource(R.string.blocking_retry),
                    onActionClick = onRetryLoad,
                    actionTestTag = "blocking_retry_button",
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 32.dp)
                            .testTag("blocking_error_state"),
                )
            }
        }

        BlockingContentState.Empty -> {
            BlockRulesScrollableStateContainer(
                state = state,
                effectiveSpamStats = effectiveSpamStats,
                onSelectRuleKindFilter = onSelectRuleKindFilter,
                onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                onRequestContactsPermission = onRequestContactsPermission,
                onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
                onSearchQueryChange = onRuleSearchQueryChange,
                bottomPadding = 96.dp,
            ) {
                BlockRulesEmptyStateWithAllowlist(
                    state = state,
                    title = stringResource(R.string.blocking_empty_rules_title),
                    message = stringResource(R.string.blocking_empty_rules_body),
                    emptyStateTestTag = "blocking_empty_state",
                    resolvedTrustedSenderError = resolvedTrustedSenderError,
                    onTrustedSenderInputChanged = onTrustedSenderInputChanged,
                    onAddTrustedSender = onAddTrustedSender,
                    onRemoveTrustedSender = onRemoveTrustedSender,
                    onPickTrustedSenderContactClick = onPickTrustedSenderContactClick,
                    onToggleSystemBlocklistSync = onToggleSystemBlocklistSync,
                    onSyncSystemBlocklistNow = onSyncSystemBlocklistNow,
                    showStarterPacks = true,
                    onApplyStarterPack = onApplyStarterPack,
                ) {
                    PrivateSmsOutlinedButton(
                        onClick = onOpenAddRule,
                        modifier = Modifier.testTag("blocking_empty_add_button"),
                    ) {
                        Text(stringResource(R.string.blocking_add_rule_cta))
                    }
                }
            }
        }

        is BlockingContentState.FilteredEmpty -> {
            BlockRulesFilteredEmptyContent(
                state = state,
                content = content,
                effectiveSpamStats = effectiveSpamStats,
                resolvedTrustedSenderError = resolvedTrustedSenderError,
                onSelectRuleKindFilter = onSelectRuleKindFilter,
                onRuleSearchQueryChange = onRuleSearchQueryChange,
                onClearRuleFilters = onClearRuleFilters,
                onOpenAddRule = onOpenAddRule,
                onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
                onRequestContactsPermission = onRequestContactsPermission,
                onTrustedSenderInputChanged = onTrustedSenderInputChanged,
                onAddTrustedSender = onAddTrustedSender,
                onRemoveTrustedSender = onRemoveTrustedSender,
                onPickTrustedSenderContactClick = onPickTrustedSenderContactClick,
                onToggleSystemBlocklistSync = onToggleSystemBlocklistSync,
                onSyncSystemBlocklistNow = onSyncSystemBlocklistNow,
            )
        }

        is BlockingContentState.Populated -> {
            Column(modifier = Modifier.fillMaxSize()) {
                if (isSelectionMode) {
                    BlockRulesSelectionBarSlot(
                        selectedRuleIdsState = selectedRuleIdsState,
                        onSelectAllVisible = onSelectAllVisibleRules,
                        onClearSelection = onClearRuleSelection,
                        onPauseSelected = onPauseSelectedRules,
                        onResumeSelected = onResumeSelectedRules,
                        onDeleteSelected = onDeleteSelectedRules,
                    )
                }
                LazyColumn(
                    modifier =
                        Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .testTag("blocking_rules_list"),
                    contentPadding = PaddingValues(bottom = 96.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    item(
                        key = "block_rules_header",
                        contentType = BlockingListContentType.BLOCK_RULES_HEADER,
                    ) {
                        BlockRulesHeaderSection(
                            state = state,
                            effectiveSpamStats = effectiveSpamStats,
                            onSelectRuleKindFilter = onSelectRuleKindFilter,
                            onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
                            onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
                            onRequestContactsPermission = onRequestContactsPermission,
                            onSearchQueryChange = onRuleSearchQueryChange,
                            isSelectionMode = isSelectionMode,
                            showSelectAction = content.rules.isNotEmpty(),
                            onToggleSelectionMode = {
                                if (isSelectionMode) {
                                    onClearRuleSelection()
                                } else {
                                    onEnterRuleSelectionMode()
                                }
                            },
                        )
                    }
                    items(
                        items = content.rules,
                        key = { it.ruleId },
                        contentType = { BlockingListContentType.BLOCK_RULE_CARD },
                    ) { rule ->
                        Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                            BlockRuleCardSelectionSlot(
                                rule = rule,
                                hitCount = effectiveSpamStats.ruleHitCounts[rule.ruleId] ?: 0,
                                isSelectionMode = isSelectionMode,
                                selectionState = selectionState,
                                onToggleSelection = onToggleRuleSelection,
                                onToggleRuleEnabled = onToggleRuleEnabled,
                                onEditRule = onEditRule,
                                onRemoveRule = onRemoveRule,
                            )
                        }
                    }
                    item(
                        key = "trusted_senders_allowlist",
                        contentType = BlockingListContentType.TRUSTED_SENDERS_ALLOWLIST,
                    ) {
                        TrustedSendersAllowlistCard(
                            trustedSenders = state.trustedSenders,
                            inputValue = state.trustedSenderInput,
                            inputError = resolvedTrustedSenderError,
                            onInputChanged = onTrustedSenderInputChanged,
                            onAddClick = onAddTrustedSender,
                            onRemoveClick = onRemoveTrustedSender,
                            onPickContactClick = onPickTrustedSenderContactClick,
                        )
                    }
                    item(
                        key = "system_blocklist_sync",
                        contentType = BlockingListContentType.SYSTEM_BLOCKLIST_SYNC,
                    ) {
                        SystemBlocklistSyncCard(
                            isSyncEnabled = state.isSystemBlocklistSyncEnabled,
                            isAvailable = state.isSystemBlocklistAvailable,
                            unavailableReason = state.systemBlocklistUnavailableReason,
                            isSyncing = state.isSystemBlocklistSyncing,
                            onToggleSync = onToggleSystemBlocklistSync,
                            onSyncNow = onSyncSystemBlocklistNow,
                        )
                    }
                }
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun BlockRulesSelectionBarSlot(
    selectedRuleIdsState: State<Set<String>>,
    onSelectAllVisible: () -> Unit,
    onClearSelection: () -> Unit,
    onPauseSelected: () -> Unit,
    onResumeSelected: () -> Unit,
    onDeleteSelected: () -> Unit,
) {
    BlockRulesSelectionBar(
        selectedCount = selectedRuleIdsState.value.size,
        onSelectAllVisible = onSelectAllVisible,
        onClearSelection = onClearSelection,
        onPauseSelected = onPauseSelected,
        onResumeSelected = onResumeSelected,
        onDeleteSelected = onDeleteSelected,
    )
}

@Suppress("LongParameterList")
@Composable
private fun BlockRuleCardSelectionSlot(
    rule: BlockRuleItem,
    hitCount: Int,
    isSelectionMode: Boolean,
    selectionState: SelectionStateHolder<String>,
    onToggleSelection: (String) -> Unit,
    onToggleRuleEnabled: (String, Boolean) -> Unit,
    onEditRule: (BlockRuleItem) -> Unit,
    onRemoveRule: (BlockRuleItem) -> Unit,
) {
    val isSelected = selectionState.isSelected(rule.ruleId)
    val onToggleSelect = remember(rule.ruleId, onToggleSelection) { { onToggleSelection(rule.ruleId) } }
    val onToggleEnabled =
        remember(rule.ruleId, onToggleRuleEnabled) { { enabled: Boolean -> onToggleRuleEnabled(rule.ruleId, enabled) } }
    val onEditClick = remember(rule, onEditRule) { { onEditRule(rule) } }
    val onRemoveClick = remember(rule, onRemoveRule) { { onRemoveRule(rule) } }
    BlockRuleCard(
        rule = rule,
        hitCount = hitCount,
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onToggleSelect = onToggleSelect,
        onToggleEnabled = onToggleEnabled,
        onEditClick = onEditClick,
        onRemoveClick = onRemoveClick,
    )
}

internal enum class BlockingListContentType {
    QUARANTINE_SEARCH_BAR,
    QUARANTINED_MESSAGE_CARD,
    BLOCK_RULES_HEADER,
    BLOCK_RULE_CARD,
    TRUSTED_SENDERS_ALLOWLIST,
    SYSTEM_BLOCKLIST_SYNC,
}

@Suppress("LongParameterList")
@Composable
private fun BlockRuleCard(
    rule: BlockRuleItem,
    hitCount: Int,
    isSelected: Boolean,
    isSelectionMode: Boolean,
    onToggleSelect: () -> Unit,
    onToggleEnabled: (Boolean) -> Unit,
    onEditClick: () -> Unit,
    onRemoveClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val displayPattern = formatRulePatternDisplay(rule.kind, rule.pattern)
    val toggleContentDescription =
        if (rule.isEnabled) {
            stringResource(R.string.blocking_toggle_rule_pause_cd_format, displayPattern)
        } else {
            stringResource(R.string.blocking_toggle_rule_resume_cd_format, displayPattern)
        }
    val selectCd = stringResource(R.string.blocking_rules_select_rule_cd_format, displayPattern)
    val deselectCd = stringResource(R.string.blocking_rules_deselect_rule_cd_format, displayPattern)
    val editCd = stringResource(R.string.blocking_edit_rule_cd_format, displayPattern)

    SelectableActionCard(
        isSelected = isSelected,
        isSelectionMode = isSelectionMode,
        onToggleSelect = onToggleSelect,
        onPrimaryClick = onEditClick,
        onLongClick = onToggleSelect,
        primaryClickLabel = editCd,
        selectionClickLabel = if (isSelected) deselectCd else selectCd,
        showCheckbox = isSelectionMode,
        checkboxModifier = Modifier.testTag("block_rule_select_${rule.ruleId}"),
        containerColor = if (isSelected) colors.secondaryContainer else colors.surfaceContainerLow,
        border =
            if (isSelected) {
                BorderStroke(1.5.dp, colors.primary)
            } else {
                BorderStroke(1.dp, controlBorder)
            },
        contentPadding = PaddingValues(horizontal = 14.dp, vertical = 6.dp),
        sectionSpacing = 4.dp,
        contentVerticalSpacing = 4.dp,
        contentRowAlignment = Alignment.CenterVertically,
        modifier = Modifier.testTag("block_rule_item_${rule.ruleId}"),
        contentModifier = Modifier.testTag("block_rule_content_${rule.ruleId}"),
        trailingActions =
            if (isSelectionMode) {
                null
            } else {
                {
                    Column(
                        horizontalAlignment = Alignment.End,
                    ) {
                        PrivateSmsSwitch(
                            checked = rule.isEnabled,
                            onCheckedChange = onToggleEnabled,
                            contentDescription = toggleContentDescription,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag("toggle_block_rule_${rule.ruleId}"),
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(0.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = onEditClick,
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .testTag("edit_block_rule_${rule.ruleId}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Edit,
                                    contentDescription = editCd,
                                    tint = colors.onSurfaceVariant,
                                )
                            }
                            IconButton(
                                onClick = onRemoveClick,
                                modifier =
                                    Modifier
                                        .size(48.dp)
                                        .testTag("remove_block_rule_${rule.ruleId}"),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Delete,
                                    contentDescription =
                                        stringResource(R.string.blocking_remove_rule_cd_format, displayPattern),
                                    tint = colors.error,
                                )
                            }
                        }
                    }
                }
            },
        actions = null,
    ) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Surface(
                color = colors.secondaryContainer,
                shape = CircleShape,
            ) {
                Text(
                    text = stringResource(rule.kind.labelRes),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSecondaryContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            Surface(
                color =
                    if (hitCount > 0) {
                        colors.tertiaryContainer
                    } else {
                        colors.surfaceContainerHighest
                    },
                shape = CircleShape,
                modifier =
                    Modifier
                        .semantics(mergeDescendants = true) {}
                        .testTag("block_rule_hit_badge_${rule.ruleId}"),
            ) {
                Text(
                    text = pluralStringResource(R.plurals.blocking_rule_hits_format, hitCount, hitCount),
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                    color =
                        if (hitCount > 0) {
                            colors.onTertiaryContainer
                        } else {
                            colors.onSurfaceVariant
                        },
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                )
            }
            if (!rule.isEnabled) {
                Surface(
                    color = colors.surfaceContainerHighest,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("block_rule_paused_badge_${rule.ruleId}"),
                ) {
                    Text(
                        text = stringResource(R.string.blocking_rule_paused_badge),
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                    )
                }
            }
        }
        Text(
            text = displayPattern,
            style = MaterialTheme.typography.bodyLarge.copy(fontWeight = FontWeight.Medium),
            color = if (rule.isEnabled) colors.onSurface else colors.onSurfaceVariant,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun AddBlockRuleOverlay(
    selectedKind: BlockingRuleKind,
    pattern: String,
    isEditing: Boolean = false,
    hasUnsavedChanges: Boolean,
    baselineKey: Any,
    errorText: String?,
    previewState: DraftRulePreviewState,
    onSelectKind: (BlockingRuleKind) -> Unit,
    onPatternChanged: (String) -> Unit,
    onPickContactClick: () -> Unit = {},
    onRetryPreview: () -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var showDiscardConfirmDialog by remember(baselineKey) { mutableStateOf(false) }
    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirmDialog = true
        } else {
            onDismiss()
        }
    }
    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        confirmDismiss = {
            if (hasUnsavedChanges) {
                showDiscardConfirmDialog = true
                false
            } else {
                true
            }
        },
        containerColor = colors.surfaceContainerLowest,
        testTag = "add_block_rule_overlay",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding()
                    .testTag("add_block_rule_card"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (isEditing) R.string.blocking_edit_rule_title else R.string.blocking_add_rule_title,
                    ),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                verticalSpacing = 8.dp,
                groupModifier = Modifier.testTag("add_block_rule_kind_group"),
            ) {
                for (kind in BlockingRuleKind.entries) {
                    val isSelected = kind == selectedKind
                    RadioChip(
                        selected = isSelected,
                        onClick = { onSelectKind(kind) },
                        label = { Text(stringResource(kind.labelRes)) },
                        modifier = Modifier.testTag("draft_rule_type_${kind.name}"),
                    )
                }
            }
            if (selectedKind == BlockingRuleKind.NON_NUMERIC) {
                Surface(
                    color = colors.surfaceContainerLow,
                    shape = MaterialTheme.shapes.medium,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag("add_block_rule_non_numeric_hint"),
                ) {
                    Text(
                        text = stringResource(R.string.blocking_hint_non_numeric),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.padding(12.dp),
                    )
                }
                if (!errorText.isNullOrBlank()) {
                    AccessibleStatusBanner(
                        message = errorText,
                        severity = AccessibleStatusBannerSeverity.Error,
                        liveRegionMode = LiveRegionMode.Polite,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag("add_block_rule_error"),
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    PrivateSmsLabeledTextField(
                        value = pattern,
                        onValueChange = onPatternChanged,
                        label =
                            stringResource(
                                R.string.blocking_rule_value_label_format,
                                stringResource(selectedKind.labelRes),
                            ),
                        placeholder = selectedKind.placeholderRes?.let { stringResource(it) },
                        supportingText = selectedKind.helperHintRes?.let { stringResource(it) },
                        errorMessage = errorText,
                        errorTestTag = "add_block_rule_error",
                        singleLine = true,
                        modifier =
                            Modifier
                                .weight(1f)
                                .testTag("add_block_rule_input"),
                    )
                    if (selectedKind == BlockingRuleKind.SENDER) {
                        IconButton(
                            onClick = onPickContactClick,
                            modifier =
                                Modifier
                                    .size(48.dp)
                                    .testTag("add_block_rule_pick_contact_button"),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.PersonAdd,
                                contentDescription =
                                    stringResource(R.string.blocking_pick_contact_sender_rule_cd),
                                tint = colors.primary,
                            )
                        }
                    }
                }
                if (selectedKind == BlockingRuleKind.INTERNATIONAL_PREFIX) {
                    PrivateSmsFilterChip(
                        selected = pattern.trim() == ExtendedBlockRuleMatcher.NON_LOCAL_INTERNATIONAL_INPUT,
                        onClick = { onPatternChanged(ExtendedBlockRuleMatcher.NON_LOCAL_INTERNATIONAL_INPUT) },
                        label = { Text(stringResource(R.string.blocking_intl_non_local_quick_cta)) },
                        modifier = Modifier.testTag("add_block_rule_intl_non_local_chip"),
                    )
                }
            }
            DraftRulePreviewSection(
                previewState = previewState,
                onRetryPreview = onRetryPreview,
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                TextButton(
                    onClick = requestDismiss,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_block_rule_cancel"),
                ) {
                    Text(stringResource(R.string.blocking_cancel))
                }
                Button(
                    onClick = onSave,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("add_block_rule_save"),
                ) {
                    Text(
                        stringResource(
                            if (isEditing) R.string.blocking_save_changes else R.string.blocking_save_rule,
                        ),
                    )
                }
            }
        }
    }

    if (showDiscardConfirmDialog && hasUnsavedChanges) {
        UnsavedChangesDiscardDialog(
            dialogTestTag = "add_block_rule_discard_dialog",
            confirmTestTag = "add_block_rule_discard_confirm_button",
            dismissTestTag = "add_block_rule_discard_keep_button",
            onConfirmDiscard = {
                showDiscardConfirmDialog = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirmDialog = false },
        )
    }
}

@Suppress("LongParameterList")
@Composable
private fun Report1909ConfirmationOverlay(
    draft: Report1909Draft,
    hasUnsavedChanges: Boolean,
    baselineKey: Any,
    isSubmitting: Boolean,
    errorMessage: String?,
    senderTouched: Boolean,
    excerptTouched: Boolean,
    submitAttempted: Boolean,
    onSenderChanged: (String) -> Unit,
    onExcerptChanged: (String) -> Unit,
    onConfirmSend: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    var localSenderTouched by remember { mutableStateOf(false) }
    var localExcerptTouched by remember { mutableStateOf(false) }
    var localSubmitAttempted by remember { mutableStateOf(false) }
    var showDiscardConfirmDialog by remember(baselineKey) { mutableStateOf(false) }
    val requestDismiss: () -> Unit = {
        when {
            isSubmitting -> Unit
            hasUnsavedChanges -> showDiscardConfirmDialog = true
            else -> onDismiss()
        }
    }
    val validation =
        draft.resolveValidationUiState(
            isSubmitting = isSubmitting,
            hasErrorMessage = errorMessage != null,
            senderTouched = senderTouched || localSenderTouched,
            excerptTouched = excerptTouched || localExcerptTouched,
            submitAttempted = submitAttempted || localSubmitAttempted,
        )

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        allowScrimDismiss = !isSubmitting,
        confirmDismiss = {
            when {
                isSubmitting -> false
                hasUnsavedChanges -> {
                    showDiscardConfirmDialog = true
                    false
                }
                else -> true
            }
        },
        containerColor = colors.surfaceContainerLowest,
        testTag = "report_1909_overlay",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp)
                    .navigationBarsPadding()
                    .testTag("report_1909_confirmation_card"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.blocking_report_1909_title),
                style = MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.SemiBold),
                color = colors.onSurface,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.blocking_report_1909_body),
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
            Report1909FormFields(
                draft = draft,
                validation = validation,
                errorMessage = errorMessage,
                onSenderChanged = { value ->
                    localSenderTouched = true
                    onSenderChanged(value)
                },
                onExcerptChanged = { value ->
                    localExcerptTouched = true
                    onExcerptChanged(value)
                },
            )
            Report1909ActionButtons(
                isSubmitting = isSubmitting,
                canAttemptSubmit = validation.canAttemptSubmit,
                onDismiss = requestDismiss,
                onConfirmSend = {
                    localSubmitAttempted = true
                    onConfirmSend()
                },
            )
        }
    }

    if (showDiscardConfirmDialog && hasUnsavedChanges && !isSubmitting) {
        UnsavedChangesDiscardDialog(
            dialogTestTag = "report_1909_discard_dialog",
            confirmTestTag = "report_1909_discard_confirm_button",
            dismissTestTag = "report_1909_discard_keep_button",
            onConfirmDiscard = {
                showDiscardConfirmDialog = false
                onDismiss()
            },
            onKeepEditing = { showDiscardConfirmDialog = false },
        )
    }
}

@Composable
private fun Report1909FormFields(
    draft: Report1909Draft,
    validation: Report1909ValidationUiState,
    errorMessage: String?,
    onSenderChanged: (String) -> Unit,
    onExcerptChanged: (String) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    if (errorMessage != null) {
        AccessibleStatusBanner(
            message = errorMessage,
            severity = AccessibleStatusBannerSeverity.Error,
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("report_1909_error_banner"),
        )
    }
    PrivateSmsLabeledTextField(
        value = draft.senderAddress,
        onValueChange = onSenderChanged,
        label = stringResource(R.string.blocking_report_1909_sender_label),
        errorMessage =
            if (validation.showSenderError) {
                stringResource(R.string.blocking_report_1909_sender_required)
            } else {
                null
            },
        errorTestTag = "report_1909_sender_error",
        singleLine = true,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("report_1909_sender_input"),
    )
    PrivateSmsLabeledTextField(
        value = draft.messageExcerpt,
        onValueChange = onExcerptChanged,
        label = stringResource(R.string.blocking_report_1909_excerpt_label),
        errorMessage =
            if (validation.showExcerptError) {
                stringResource(R.string.blocking_report_1909_excerpt_required)
            } else {
                null
            },
        errorTestTag = "report_1909_excerpt_error",
        maxLines = 3,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("report_1909_excerpt_input"),
    )
    if (validation.showValidationHint) {
        Text(
            text = stringResource(R.string.blocking_report_1909_validation_hint),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag("report_1909_validation_hint"),
        )
    }
}

@Composable
private fun Report1909ActionButtons(
    isSubmitting: Boolean,
    canAttemptSubmit: Boolean,
    onDismiss: () -> Unit,
    onConfirmSend: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        TextButton(
            onClick = onDismiss,
            enabled = !isSubmitting,
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("report_1909_cancel_button"),
        ) {
            Text(stringResource(R.string.blocking_cancel))
        }
        Button(
            onClick = onConfirmSend,
            enabled = canAttemptSubmit,
            shape = CircleShape,
            colors =
                ButtonDefaults.buttonColors(
                    containerColor = colors.error,
                    contentColor = colors.onError,
                ),
            modifier =
                Modifier
                    .heightIn(min = 48.dp)
                    .testTag("report_1909_confirm_send_button"),
        ) {
            Text(
                if (isSubmitting) {
                    stringResource(R.string.blocking_report_1909_queuing)
                } else {
                    stringResource(R.string.blocking_report_1909_send_cta)
                },
            )
        }
    }
}

@Composable
private fun BlockRuleDeleteConfirmationOverlay(
    activeOverlay: BlockingOverlayState,
    onConfirmDeleteRule: (BlockRuleItem) -> Unit,
    onDismissDeleteRule: () -> Unit,
    onConfirmBulkDeleteRules: () -> Unit,
    onDismissBulkDeleteRules: () -> Unit,
) {
    when (activeOverlay) {
        is BlockingOverlayState.ConfirmDeleteRule -> {
            val rule = activeOverlay.rule
            ConfirmDeleteRuleDialog(
                rule = rule,
                onConfirm = { onConfirmDeleteRule(rule) },
                onDismiss = onDismissDeleteRule,
            )
        }

        is BlockingOverlayState.ConfirmBulkDeleteRules -> {
            ConfirmBulkDeleteRulesDialog(
                ruleCount = activeOverlay.ruleIds.size,
                onConfirm = onConfirmBulkDeleteRules,
                onDismiss = onDismissBulkDeleteRules,
            )
        }

        else -> Unit
    }
}

@Suppress("LongParameterList")
@Composable
private fun BlockRulesFilteredEmptyContent(
    state: BlockingUiState,
    content: BlockingContentState.FilteredEmpty,
    effectiveSpamStats: SpamProtectionStats,
    resolvedTrustedSenderError: String?,
    onSelectRuleKindFilter: (BlockingRuleKind?) -> Unit,
    onRuleSearchQueryChange: (String) -> Unit,
    onClearRuleFilters: () -> Unit,
    onOpenAddRule: () -> Unit,
    onToggleQuarantineUnknownSenders: (Boolean) -> Unit,
    onSelectUnknownSenderQuarantineMode: ((UnknownSenderQuarantineMode) -> Unit)?,
    onRequestContactsPermission: () -> Unit,
    onTrustedSenderInputChanged: (String) -> Unit,
    onAddTrustedSender: () -> Unit,
    onRemoveTrustedSender: (String) -> Unit,
    onPickTrustedSenderContactClick: () -> Unit,
    onToggleSystemBlocklistSync: (Boolean) -> Unit,
    onSyncSystemBlocklistNow: () -> Unit,
) {
    val locale = LocalLocale.current.platformLocale
    val activeFilter = content.activeFilter
    val hasSearchQuery = content.searchQuery.isNotBlank()
    val useGenericCopy = hasSearchQuery || activeFilter == null
    val filterLabel = activeFilter?.let { stringResource(it.labelRes).lowercase(locale) }.orEmpty()
    val emptyTitle =
        if (useGenericCopy) {
            stringResource(R.string.blocking_rules_filtered_empty_title)
        } else {
            stringResource(R.string.blocking_filtered_empty_rules_title, filterLabel)
        }
    val emptyBody =
        if (useGenericCopy) {
            stringResource(R.string.blocking_rules_filtered_empty_body)
        } else {
            stringResource(R.string.blocking_filtered_empty_rules_body, filterLabel)
        }
    val clearCta =
        stringResource(
            if (hasSearchQuery) R.string.blocking_rules_clear_filters_cta else R.string.blocking_clear_filter_cta,
        )
    BlockRulesScrollableStateContainer(
        state = state,
        effectiveSpamStats = effectiveSpamStats,
        onSelectRuleKindFilter = onSelectRuleKindFilter,
        onToggleQuarantineUnknownSenders = onToggleQuarantineUnknownSenders,
        onRequestContactsPermission = onRequestContactsPermission,
        onSelectUnknownSenderQuarantineMode = onSelectUnknownSenderQuarantineMode,
        onSearchQueryChange = onRuleSearchQueryChange,
        bottomPadding = 96.dp,
    ) {
        BlockRulesEmptyStateWithAllowlist(
            state = state,
            title = emptyTitle,
            message = emptyBody,
            emptyStateTestTag = "blocking_filtered_empty_state",
            resolvedTrustedSenderError = resolvedTrustedSenderError,
            onTrustedSenderInputChanged = onTrustedSenderInputChanged,
            onAddTrustedSender = onAddTrustedSender,
            onRemoveTrustedSender = onRemoveTrustedSender,
            onPickTrustedSenderContactClick = onPickTrustedSenderContactClick,
            onToggleSystemBlocklistSync = onToggleSystemBlocklistSync,
            onSyncSystemBlocklistNow = onSyncSystemBlocklistNow,
        ) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Button(
                    onClick = onClearRuleFilters,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag("blocking_clear_filter_button"),
                ) {
                    Text(clearCta)
                }
                PrivateSmsOutlinedButton(
                    onClick = onOpenAddRule,
                    modifier = Modifier.testTag("blocking_filtered_empty_add_button"),
                ) {
                    Text(stringResource(R.string.blocking_add_rule_cta))
                }
            }
        }
    }
}

internal inline fun launchBlocklistDocumentPicker(
    launch: () -> Unit,
    onFailure: (ActivityLaunchResult) -> Unit,
): ActivityLaunchResult {
    val result = SafeActivityLauncher.launchActivityResult(launch)
    if (!result.isSuccess) {
        onFailure(result)
    }
    return result
}
