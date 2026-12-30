package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Savings
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineEmptyState
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsActionChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.contextualActionSemantics
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

object PassbookSavingsGoalsTestTags {
    const val SECTION_CARD = "passbook_savings_goals_section_card"
    const val SECTION_HEADING = "passbook_savings_goals_heading"
    const val ADD_GOAL_BUTTON = "passbook_savings_goals_add_button"
    const val EMPTY_STATE = "passbook_savings_goals_empty_state"
    const val ARCHIVED_ONLY_EMPTY_STATE = "passbook_savings_goals_archived_only_empty_state"
    const val ARCHIVED_TOGGLE = "passbook_savings_goals_archived_toggle"
    const val EDITOR_DIALOG = "passbook_savings_goal_editor_dialog"
    const val EDITOR_NAME_INPUT = "passbook_savings_goal_editor_name_input"
    const val EDITOR_TARGET_INPUT = "passbook_savings_goal_editor_target_input"
    const val EDITOR_TARGET_REVEAL_BUTTON = "passbook_savings_goal_editor_target_reveal_button"
    const val EDITOR_DATE_INPUT = "passbook_savings_goal_editor_date_input"
    const val EDITOR_DATE_PICKER_BUTTON = "passbook_savings_goal_editor_date_picker_button"
    const val EDITOR_DATE_CLEAR_BUTTON = "passbook_savings_goal_editor_date_clear_button"
    const val EDITOR_DATE_PICKER_CONFIRM = "passbook_savings_goal_editor_date_picker_confirm"
    const val EDITOR_DATE_PICKER_CANCEL = "passbook_savings_goal_editor_date_picker_cancel"
    const val EDITOR_DATE_PRESET_3M = "passbook_savings_goal_editor_date_preset_3m"
    const val EDITOR_DATE_PRESET_6M = "passbook_savings_goal_editor_date_preset_6m"
    const val EDITOR_DATE_PRESET_12M = "passbook_savings_goal_editor_date_preset_12m"
    const val EDITOR_NOTE_INPUT = "passbook_savings_goal_editor_note_input"
    const val EDITOR_ERROR = "passbook_savings_goal_editor_error"
    const val EDITOR_SAVE_BUTTON = "passbook_savings_goal_editor_save_button"
    const val EDITOR_CANCEL_BUTTON = "passbook_savings_goal_editor_cancel_button"
    const val EDITOR_DELETE_BUTTON = "passbook_savings_goal_editor_delete_button"
    const val CONTRIBUTION_SHEET = "passbook_savings_goal_contribution_sheet"
    const val CONTRIBUTION_MODE_ADD = "passbook_savings_goal_contribution_mode_add"
    const val CONTRIBUTION_MODE_WITHDRAW = "passbook_savings_goal_contribution_mode_withdraw"
    const val CONTRIBUTION_AMOUNT_INPUT = "passbook_savings_goal_contribution_amount_input"
    const val CONTRIBUTION_NOTE_INPUT = "passbook_savings_goal_contribution_note_input"
    const val CONTRIBUTION_ERROR = "passbook_savings_goal_contribution_error"
    const val CONTRIBUTION_SUBMIT_BUTTON = "passbook_savings_goal_contribution_submit_button"
    const val CONTRIBUTION_CANCEL_BUTTON = "passbook_savings_goal_contribution_cancel_button"
    const val CONTRIBUTION_HISTORY_HEADING = "passbook_savings_goal_contribution_history_heading"
    const val CONTRIBUTION_HISTORY_TOGGLE = "passbook_savings_goal_contribution_history_toggle"

    fun goalCard(goalId: String): String = "passbook_savings_goal_card_$goalId"

    fun contributeButton(goalId: String): String = "passbook_savings_goal_contribute_$goalId"

    fun editButton(goalId: String): String = "passbook_savings_goal_edit_$goalId"

    fun archiveButton(goalId: String): String = "passbook_savings_goal_archive_$goalId"

    fun deleteContributionButton(contributionId: String): String = "passbook_savings_goal_contrib_delete_$contributionId"
}

private val DISPLAY_DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("dd MMM yyyy")

@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookSavingsGoalsCard(
    goalProgresses: List<PassbookSavingsGoalProgress>,
    hideBalances: Boolean,
    onAddGoalClick: () -> Unit,
    onContributeClick: (PassbookSavingsGoalProgress) -> Unit,
    onEditGoalClick: (PassbookSavingsGoal) -> Unit,
    onToggleArchiveGoal: (PassbookSavingsGoal) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeGoals = remember(goalProgresses) { goalProgresses.filterNot { it.goal.isArchived } }
    val archivedGoals = remember(goalProgresses) { goalProgresses.filter { it.goal.isArchived } }
    var showArchived by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth().testTag(PassbookSavingsGoalsTestTags.SECTION_CARD),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AdaptiveHeaderRow(
                titleContent = { titleModifier ->
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier = titleModifier,
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Savings,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Text(
                            text = stringResource(R.string.passbook_savings_goals_title),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier =
                                Modifier
                                    .semantics { heading() }
                                    .testTag(PassbookSavingsGoalsTestTags.SECTION_HEADING),
                        )
                    }
                },
                trailingContent = {
                    if (activeGoals.isNotEmpty() || archivedGoals.isNotEmpty()) {
                        TextButton(
                            onClick = onAddGoalClick,
                            modifier =
                                Modifier
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookSavingsGoalsTestTags.ADD_GOAL_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Add,
                                contentDescription = null,
                                modifier = Modifier.padding(end = 4.dp),
                            )
                            Text(
                                text = stringResource(R.string.passbook_savings_goals_add_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                },
            )

            if (activeGoals.isEmpty() && archivedGoals.isEmpty()) {
                AccessibleInlineEmptyState(
                    title = stringResource(R.string.passbook_savings_goals_empty_title),
                    message = stringResource(R.string.passbook_savings_goals_empty_body),
                    modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.EMPTY_STATE),
                    spacing = 8.dp,
                    actionContent = {
                        PrivateSmsOutlinedButton(
                            onClick = onAddGoalClick,
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .testTag(PassbookSavingsGoalsTestTags.ADD_GOAL_BUTTON),
                        ) {
                            Text(text = stringResource(R.string.passbook_savings_goals_add_cta))
                        }
                    },
                )
            } else {
                if (activeGoals.isEmpty()) {
                    AccessibleInlineEmptyState(
                        title = stringResource(R.string.passbook_savings_goals_archived_only_title),
                        message = stringResource(R.string.passbook_savings_goals_archived_only_body),
                        modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.ARCHIVED_ONLY_EMPTY_STATE),
                        spacing = 4.dp,
                    )
                } else {
                    activeGoals.forEach { progress ->
                        PassbookSavingsGoalItemCard(
                            progress = progress,
                            hideBalances = hideBalances,
                            onContributeClick = { onContributeClick(progress) },
                            onEditGoalClick = { onEditGoalClick(progress.goal) },
                            onToggleArchiveGoal = { onToggleArchiveGoal(progress.goal) },
                        )
                    }
                }

                if (archivedGoals.isNotEmpty()) {
                    TextButton(
                        onClick = { showArchived = !showArchived },
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .disclosureState(showArchived)
                                .testTag(PassbookSavingsGoalsTestTags.ARCHIVED_TOGGLE),
                    ) {
                        Text(
                            text = stringResource(R.string.passbook_savings_goals_archived_toggle, archivedGoals.size),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                    if (showArchived) {
                        archivedGoals.forEach { progress ->
                            PassbookSavingsGoalItemCard(
                                progress = progress,
                                hideBalances = hideBalances,
                                onContributeClick = { onContributeClick(progress) },
                                onEditGoalClick = { onEditGoalClick(progress.goal) },
                                onToggleArchiveGoal = { onToggleArchiveGoal(progress.goal) },
                            )
                        }
                    }
                }
            }
        }
    }
}

private data class SavingsGoalStatusPresentation(
    val label: String,
    val color: Color,
)

@Composable
private fun resolveSavingsGoalStatusPresentation(
    status: PassbookSavingsGoalStatus,
    hideBalances: Boolean,
): SavingsGoalStatusPresentation {
    val visibleLabel =
        stringResource(
            when (status) {
                PassbookSavingsGoalStatus.ON_TRACK -> R.string.passbook_savings_goal_status_on_track
                PassbookSavingsGoalStatus.BEHIND -> R.string.passbook_savings_goal_status_behind
                PassbookSavingsGoalStatus.COMPLETED -> R.string.passbook_savings_goal_status_completed
                PassbookSavingsGoalStatus.PAST_DUE -> R.string.passbook_savings_goal_status_past_due
            },
        )
    val visibleColor: Color =
        when (status) {
            PassbookSavingsGoalStatus.ON_TRACK, PassbookSavingsGoalStatus.COMPLETED -> MaterialTheme.colorScheme.primary
            PassbookSavingsGoalStatus.BEHIND -> MaterialTheme.colorScheme.tertiary
            PassbookSavingsGoalStatus.PAST_DUE -> MaterialTheme.colorScheme.error
        }
    return SavingsGoalStatusPresentation(
        label = if (hideBalances) stringResource(R.string.passbook_savings_goal_status_hidden) else visibleLabel,
        color = passbookPrivacyStatusColor(hideBalances = hideBalances, visibleColor = visibleColor),
    )
}

@Suppress("LongMethod", "LongParameterList")
@Composable
private fun PassbookSavingsGoalItemCard(
    progress: PassbookSavingsGoalProgress,
    hideBalances: Boolean,
    onContributeClick: () -> Unit,
    onEditGoalClick: () -> Unit,
    onToggleArchiveGoal: () -> Unit,
) {
    val goal = progress.goal
    val statusPresentation =
        resolveSavingsGoalStatusPresentation(
            status = progress.status,
            hideBalances = hideBalances,
        )
    val statusLabel = statusPresentation.label
    val statusColor = statusPresentation.color

    val savedDisplay =
        passbookMaskedAmountDisplay(
            paise = progress.savedPaise.coerceAtLeast(0L),
            hideBalances = hideBalances,
            currencyCode = goal.currencyCode,
        )
    val targetDisplay =
        passbookMaskedAmountDisplay(
            paise = progress.targetPaise,
            hideBalances = hideBalances,
            currencyCode = goal.currencyCode,
        )
    val remainingDisplay =
        passbookMaskedAmountDisplay(
            paise = progress.remainingPaise,
            hideBalances = hideBalances,
            currencyCode = goal.currencyCode,
        )
    val paceDisplay =
        progress.requiredMonthlyPacePaise?.takeIf { it > 0L }?.let { pace ->
            passbookMaskedAmountDisplay(
                paise = pace,
                hideBalances = hideBalances,
                currencyCode = goal.currencyCode,
            )
        }
    val progressAccessibility =
        if (hideBalances) {
            stringResource(
                R.string.passbook_savings_goal_progress_masked_cd,
                goal.name,
            )
        } else {
            stringResource(
                R.string.passbook_savings_goal_progress_cd,
                goal.name,
                progress.progressPercent,
                statusLabel,
            )
        }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookSavingsGoalsTestTags.goalCard(goal.goalId)),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            AdaptiveKeyValueRow(
                labelContent = { labelModifier ->
                    Text(
                        text = goal.name,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        modifier = labelModifier,
                    )
                },
                valueContent = {
                    Surface(
                        shape = MaterialTheme.shapes.small,
                        color = statusColor.copy(alpha = 0.14f),
                    ) {
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                        )
                    }
                },
            )

            AdaptiveKeyValueRow(
                labelContent = { labelModifier ->
                    PassbookMaskedText(
                        visualText =
                            stringResource(
                                R.string.passbook_savings_goal_progress_saved_of_target,
                                savedDisplay.visualText,
                                targetDisplay.visualText,
                            ),
                        spokenText =
                            stringResource(
                                R.string.passbook_savings_goal_progress_saved_of_target,
                                savedDisplay.spokenText,
                                targetDisplay.spokenText,
                            ),
                        isMasked = hideBalances,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        modifier = labelModifier,
                    )
                },
                valueContent = {
                    Text(
                        text =
                            passbookMaskedPercentLabel(
                                percent = progress.progressPercent,
                                hideBalances = hideBalances,
                                maskedLabel = stringResource(R.string.passbook_savings_goal_progress_hidden),
                            ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = statusColor,
                    )
                },
            )

            PassbookPrivacyGatedProgressBar(
                hideBalances = hideBalances,
                contentDescription = progressAccessibility,
                progress = { progress.progressRatio },
                color = statusColor,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .height(8.dp),
            )

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PassbookMaskedText(
                    visualText = stringResource(R.string.passbook_savings_goal_remaining_label, remainingDisplay.visualText),
                    spokenText = stringResource(R.string.passbook_savings_goal_remaining_label, remainingDisplay.spokenText),
                    isMasked = hideBalances,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (paceDisplay != null) {
                    PassbookMaskedText(
                        visualText = stringResource(R.string.passbook_savings_goal_monthly_pace_label, paceDisplay.visualText),
                        spokenText = stringResource(R.string.passbook_savings_goal_monthly_pace_label, paceDisplay.spokenText),
                        isMasked = hideBalances,
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                goal.targetDateEpochMillis?.let { targetMillis ->
                    val formattedDate =
                        Instant
                            .ofEpochMilli(targetMillis)
                            .atZone(ZoneId.systemDefault())
                            .toLocalDate()
                            .format(DISPLAY_DATE_FORMATTER)
                    Text(
                        text = stringResource(R.string.passbook_savings_goal_target_date_label, formattedDate),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (progress.links.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.passbook_savings_goal_linked_summary, progress.links.size),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.Medium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                if (progress.isOverAllocated) {
                    Text(
                        text = stringResource(R.string.passbook_savings_goal_over_allocated_badge),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            goal.note?.let { note ->
                Text(
                    text = note,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            val archiveLabel =
                stringResource(
                    if (goal.isArchived) {
                        R.string.passbook_savings_goal_unarchive_cta
                    } else {
                        R.string.passbook_savings_goal_archive_cta
                    },
                )
            val contributeLabel = stringResource(R.string.passbook_savings_goal_contribute_cta)

            AdaptiveActionRow(
                horizontalSpacing = 4.dp,
                verticalSpacing = 4.dp,
            ) {
                TextButton(
                    onClick = onToggleArchiveGoal,
                    modifier =
                        Modifier
                            .contextualActionSemantics(
                                visibleLabel = archiveLabel,
                                context = goal.name,
                            ).testTag(PassbookSavingsGoalsTestTags.archiveButton(goal.goalId)),
                ) {
                    Text(text = archiveLabel)
                }
                IconButton(
                    onClick = onEditGoalClick,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(PassbookSavingsGoalsTestTags.editButton(goal.goalId)),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Edit,
                        contentDescription = stringResource(R.string.passbook_savings_goal_edit_cd, goal.name),
                    )
                }
                if (!goal.isArchived) {
                    Button(
                        onClick = onContributeClick,
                        modifier =
                            Modifier
                                .contextualActionSemantics(
                                    visibleLabel = contributeLabel,
                                    context = goal.name,
                                ).testTag(PassbookSavingsGoalsTestTags.contributeButton(goal.goalId)),
                    ) {
                        Text(text = contributeLabel)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList", "CyclomaticComplexMethod")
@Composable
internal fun PassbookSavingsGoalEditorDialog(
    existingGoal: PassbookSavingsGoal?,
    hideBalances: Boolean,
    referenceTimeMillis: Long,
    onDismiss: () -> Unit,
    onSave: (name: String, targetAmountPaise: Long, targetDateEpochMillis: Long?, note: String?) -> Unit,
    onDelete: ((String) -> Unit)? = null,
    existingLinks: List<PassbookSavingsGoalLink> = emptyList(),
    smsAccounts: List<FinancialAccountRef> = emptyList(),
    manualAccounts: List<PassbookManualAccount> = emptyList(),
    availableTags: List<String> = emptyList(),
    accountNicknames: Map<String, String> = emptyMap(),
    onSaveWithLinks: (
        (
            name: String,
            targetAmountPaise: Long,
            targetDateEpochMillis: Long?,
            note: String?,
            links: List<PassbookSavingsGoalLinkInput>,
        ) -> Unit
    )? = null,
) {
    val systemZone = ZoneId.systemDefault()
    val effectiveCurrencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(existingGoal?.currencyCode)
    val targetCurrencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(effectiveCurrencyCode).trim()
    val initialName = existingGoal?.name.orEmpty()
    var name by remember(existingGoal?.goalId) { mutableStateOf(initialName) }
    val targetAmountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = existingGoal?.targetAmountPaise,
            hideBalances = hideBalances,
            existingGoal?.goalId,
            currencyCode = effectiveCurrencyCode,
        )
    val initialTargetDateMillis = existingGoal?.targetDateEpochMillis
    var selectedTargetDateMillis by remember(existingGoal?.goalId) {
        mutableStateOf(initialTargetDateMillis)
    }
    val initialNote = existingGoal?.note.orEmpty()
    var note by remember(existingGoal?.goalId) { mutableStateOf(initialNote) }
    val initialLinkDrafts =
        remember(existingGoal?.goalId, existingLinks, effectiveCurrencyCode) {
            existingLinks.map { it.toDraft(currencyCode = effectiveCurrencyCode) }
        }
    var linkDrafts by remember(existingGoal?.goalId, existingLinks, effectiveCurrencyCode) {
        mutableStateOf(initialLinkDrafts)
    }
    var linkCapErrorTargetId by remember(existingGoal?.goalId) { mutableStateOf<String?>(null) }
    var linkPercentErrorTargetId by remember(existingGoal?.goalId) { mutableStateOf<String?>(null) }
    var nameError by remember(existingGoal?.goalId) { mutableStateOf<String?>(null) }
    var targetError by remember(existingGoal?.goalId) { mutableStateOf<String?>(null) }
    var showDatePicker by remember(existingGoal?.goalId) { mutableStateOf(false) }
    var showDeleteConfirm by remember(existingGoal?.goalId) { mutableStateOf(false) }
    var showDiscardConfirm by remember(existingGoal?.goalId) { mutableStateOf(false) }

    val hasUnsavedChanges =
        name.trim() != initialName.trim() ||
            targetAmountState.isDirty ||
            selectedTargetDateMillis != initialTargetDateMillis ||
            note.trim() != initialNote.trim() ||
            linkDrafts != initialLinkDrafts

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    val nameRequiredError = stringResource(R.string.passbook_savings_goal_error_name_required)
    val targetInvalidError = stringResource(R.string.passbook_savings_goal_error_target_invalid)
    val baseDate =
        remember(referenceTimeMillis, systemZone) {
            Instant.ofEpochMilli(referenceTimeMillis).atZone(systemZone).toLocalDate()
        }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookSavingsGoalsTestTags.EDITOR_DIALOG,
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text =
                    stringResource(
                        if (existingGoal == null) {
                            R.string.passbook_savings_goal_editor_create_title
                        } else {
                            R.string.passbook_savings_goal_editor_edit_title
                        },
                    ),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.semantics { heading() },
            )

            PrivateSmsLabeledTextField(
                value = name,
                onValueChange = {
                    name = it
                    nameError = null
                },
                label = stringResource(R.string.passbook_savings_goal_name_label),
                placeholder = stringResource(R.string.passbook_savings_goal_name_placeholder),
                errorMessage = nameError,
                errorTestTag = PassbookSavingsGoalsTestTags.EDITOR_ERROR,
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(PassbookSavingsGoalsTestTags.EDITOR_NAME_INPUT),
            )

            PassbookPrivacyAmountField(
                state = targetAmountState,
                label = stringResource(R.string.passbook_savings_goal_target_label, targetCurrencyLabel),
                placeholder = stringResource(R.string.passbook_savings_goal_target_placeholder),
                privacyHint = stringResource(R.string.passbook_savings_goal_target_privacy_hint),
                revealContentDescription = stringResource(R.string.passbook_savings_goal_target_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_savings_goal_target_hide_cd),
                errorMessage = targetError,
                errorTestTag = PassbookSavingsGoalsTestTags.EDITOR_ERROR,
                onUserValueChange = { targetError = null },
                inputTestTag = PassbookSavingsGoalsTestTags.EDITOR_TARGET_INPUT,
                revealButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_TARGET_REVEAL_BUTTON,
                modifier = Modifier.fillMaxWidth(),
            )

            PassbookDateSelectorField(
                label = stringResource(R.string.passbook_savings_goal_date_label),
                selectedEpochMillis = selectedTargetDateMillis,
                unsetPlaceholder = stringResource(R.string.passbook_savings_goal_date_unset),
                onOpenDatePicker = { showDatePicker = true },
                pickerButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_DATE_PICKER_BUTTON,
                valueTextTestTag = PassbookSavingsGoalsTestTags.EDITOR_DATE_INPUT,
                zoneId = systemZone,
                clearSupplementalContext = stringResource(R.string.passbook_savings_goal_date_clear_cd),
                clearButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_DATE_CLEAR_BUTTON,
                onClearDate = {
                    selectedTargetDateMillis = null
                },
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val threeMonthsDate = baseDate.plusMonths(3)
                val sixMonthsDate = baseDate.plusMonths(6)
                val twelveMonthsDate = baseDate.plusMonths(12)
                PrivateSmsActionChip(
                    onClick = {
                        selectedTargetDateMillis = localDateToEndOfDayMillis(threeMonthsDate, systemZone)
                    },
                    label = { Text(stringResource(R.string.passbook_savings_goal_date_preset_3m)) },
                    modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_3M),
                )
                PrivateSmsActionChip(
                    onClick = {
                        selectedTargetDateMillis = localDateToEndOfDayMillis(sixMonthsDate, systemZone)
                    },
                    label = { Text(stringResource(R.string.passbook_savings_goal_date_preset_6m)) },
                    modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_6M),
                )
                PrivateSmsActionChip(
                    onClick = {
                        selectedTargetDateMillis = localDateToEndOfDayMillis(twelveMonthsDate, systemZone)
                    },
                    label = { Text(stringResource(R.string.passbook_savings_goal_date_preset_12m)) },
                    modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.EDITOR_DATE_PRESET_12M),
                )
            }

            PrivateSmsLabeledTextField(
                value = note,
                onValueChange = { note = it },
                label = stringResource(R.string.passbook_savings_goal_note_label),
                placeholder = stringResource(R.string.passbook_savings_goal_note_placeholder),
                singleLine = false,
                modifier = Modifier.fillMaxWidth().testTag(PassbookSavingsGoalsTestTags.EDITOR_NOTE_INPUT),
            )

            val hasAvailableLinkTargets =
                smsAccounts.isNotEmpty() || manualAccounts.isNotEmpty() || availableTags.isNotEmpty()
            val showLinksEditor = onSaveWithLinks != null || hasAvailableLinkTargets || existingLinks.isNotEmpty()
            if (showLinksEditor) {
                PassbookSavingsGoalLinksEditorSection(
                    drafts = linkDrafts,
                    currencyCode = effectiveCurrencyCode,
                    hideBalances = hideBalances,
                    smsAccounts = smsAccounts,
                    manualAccounts = manualAccounts,
                    availableTags = availableTags,
                    accountNicknames = accountNicknames,
                    capErrorTargetId = linkCapErrorTargetId,
                    percentErrorTargetId = linkPercentErrorTargetId,
                    onDraftsChange = { updated ->
                        linkDrafts = updated
                        linkCapErrorTargetId = null
                        linkPercentErrorTargetId = null
                    },
                )
            }

            if (existingGoal != null && onDelete != null) {
                PrivateSmsOutlinedButton(
                    onClick = { showDeleteConfirm = true },
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(PassbookSavingsGoalsTestTags.EDITOR_DELETE_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.passbook_savings_goal_delete_cta),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }

            PassbookSheetActionFooter(
                primaryLabel = stringResource(R.string.passbook_savings_goal_save_cta),
                onDismiss = requestDismiss,
                onPrimaryClick = {
                    val sanitizedName = PassbookSavingsGoalCalculator.sanitizeName(name)
                    if (sanitizedName.isEmpty()) {
                        nameError = nameRequiredError
                        targetError = null
                        return@PassbookSheetActionFooter
                    }
                    val targetPaise = targetAmountState.resolveRequiredPaise()
                    if (targetPaise == null || targetPaise <= 0L) {
                        nameError = null
                        targetError = targetInvalidError
                        return@PassbookSheetActionFooter
                    }
                    val linkValidation =
                        validateSavingsGoalLinkDrafts(
                            drafts = linkDrafts,
                            currencyCode = effectiveCurrencyCode,
                        )
                    if (!linkValidation.isValid) {
                        nameError = null
                        targetError = null
                        linkCapErrorTargetId = linkValidation.capErrorTargetId
                        linkPercentErrorTargetId = linkValidation.percentErrorTargetId
                        return@PassbookSheetActionFooter
                    }
                    nameError = null
                    targetError = null
                    linkCapErrorTargetId = null
                    linkPercentErrorTargetId = null
                    val cleanedNote = note.trim().ifEmpty { null }
                    if (onSaveWithLinks != null) {
                        onSaveWithLinks(
                            sanitizedName,
                            targetPaise,
                            selectedTargetDateMillis,
                            cleanedNote,
                            linkValidation.inputs,
                        )
                    } else {
                        onSave(sanitizedName, targetPaise, selectedTargetDateMillis, cleanedNote)
                    }
                    onDismiss()
                },
                cancelButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_CANCEL_BUTTON,
                primaryButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_SAVE_BUTTON,
                cancelLabel = stringResource(R.string.passbook_savings_goal_cancel_cta),
            )
        }
    }

    if (showDatePicker) {
        PassbookDatePickerModal(
            initialEpochMillis = selectedTargetDateMillis ?: referenceTimeMillis,
            confirmButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_DATE_PICKER_CONFIRM,
            cancelButtonTestTag = PassbookSavingsGoalsTestTags.EDITOR_DATE_PICKER_CANCEL,
            mapSelectedUtcMillis = { utcMillis ->
                fromUtcDatePickerEndOfDayMillis(utcMillis = utcMillis, zoneId = systemZone)
            },
            onDismiss = { showDatePicker = false },
            onConfirmEpochMillis = { pickedMillis ->
                selectedTargetDateMillis = pickedMillis
                showDatePicker = false
            },
            zoneId = systemZone,
        )
    }

    if (showDeleteConfirm && existingGoal != null && onDelete != null) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_savings_goal_delete_confirm_title),
            impactSummary = stringResource(R.string.passbook_savings_goal_delete_confirm_message, existingGoal.name),
            confirmLabel = stringResource(R.string.passbook_savings_goal_delete_cta),
            cancelLabel = stringResource(R.string.passbook_savings_goal_cancel_cta),
            onConfirm = {
                showDeleteConfirm = false
                onDelete(existingGoal.goalId)
                onDismiss()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Suppress("LongMethod", "LongParameterList")
@Composable
internal fun PassbookSavingsGoalContributionSheet(
    progress: PassbookSavingsGoalProgress,
    hideBalances: Boolean,
    onDismiss: () -> Unit,
    onLogContribution: (goalId: String, amountPaise: Long, note: String?) -> Unit,
    onDeleteContribution: (contributionId: String) -> Unit,
) {
    val effectiveCurrencyCode = PassbookSavingsGoalCalculator.normalizeCurrencyCode(progress.goal.currencyCode)
    var isWithdrawal by remember(progress.goal.goalId) { mutableStateOf(false) }
    val amountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = null,
            hideBalances = hideBalances,
            progress.goal.goalId,
            currencyCode = effectiveCurrencyCode,
        )
    var note by remember(progress.goal.goalId) { mutableStateOf("") }
    var amountError by remember(progress.goal.goalId) { mutableStateOf<String?>(null) }
    var showDiscardConfirm by remember(progress.goal.goalId) { mutableStateOf(false) }

    val hasUnsavedChanges =
        isWithdrawal ||
            amountState.isDirty ||
            note.trim().isNotEmpty()

    val requestDismiss: () -> Unit = {
        if (hasUnsavedChanges) {
            showDiscardConfirm = true
        } else {
            onDismiss()
        }
    }

    val invalidAmountError = stringResource(R.string.passbook_savings_goal_contribution_amount_invalid)
    val contributionCurrencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(progress.goal.currencyCode).trim()
    val availableSavedPaise = progress.savedPaise.coerceAtLeast(0L)
    val availableSavedDisplay =
        passbookMaskedAmountDisplay(
            paise = availableSavedPaise,
            hideBalances = hideBalances,
            currencyCode = progress.goal.currencyCode,
        )
    val withdrawExceedsError =
        if (hideBalances) {
            stringResource(R.string.passbook_savings_goal_contribution_withdraw_exceeds_balance_masked)
        } else {
            stringResource(
                R.string.passbook_savings_goal_contribution_withdraw_exceeds_balance,
                availableSavedDisplay.visualText,
            )
        }

    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        testTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_SHEET,
        containerColor = MaterialTheme.colorScheme.surface,
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .navigationBarsPadding()
                    .imePadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_savings_goal_contribution_sheet_title, progress.goal.name),
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )

            PassbookSavingsGoalSourcesBreakdownSection(
                progress = progress,
                hideBalances = hideBalances,
            )

            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                verticalSpacing = 4.dp,
            ) {
                RadioChip(
                    selected = !isWithdrawal,
                    onClick = {
                        isWithdrawal = false
                        amountError = null
                    },
                    label = { Text(stringResource(R.string.passbook_savings_goal_contribution_mode_add)) },
                    modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_ADD),
                )
                RadioChip(
                    selected = isWithdrawal,
                    onClick = {
                        isWithdrawal = true
                        amountError = null
                    },
                    label = { Text(stringResource(R.string.passbook_savings_goal_contribution_mode_withdraw)) },
                    modifier = Modifier.testTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_MODE_WITHDRAW),
                )
            }

            PassbookPrivacyAmountField(
                state = amountState,
                label = stringResource(R.string.passbook_savings_goal_contribution_amount_label, contributionCurrencyLabel),
                placeholder = stringResource(R.string.passbook_savings_goal_contribution_amount_placeholder),
                privacyHint = stringResource(R.string.passbook_savings_goal_contribution_privacy_hint),
                revealContentDescription = stringResource(R.string.passbook_savings_goal_target_reveal_cd),
                hideContentDescription = stringResource(R.string.passbook_savings_goal_target_hide_cd),
                errorMessage = amountError,
                errorTestTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_ERROR,
                onUserValueChange = { amountError = null },
                inputTestTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_AMOUNT_INPUT,
                modifier = Modifier.fillMaxWidth(),
            )

            PrivateSmsLabeledTextField(
                value = note,
                onValueChange = { note = it },
                label = stringResource(R.string.passbook_savings_goal_contribution_note_label),
                placeholder = stringResource(R.string.passbook_savings_goal_contribution_note_placeholder),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().testTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_NOTE_INPUT),
            )

            PassbookSheetActionFooter(
                primaryLabel = stringResource(R.string.passbook_savings_goal_contribution_log_cta),
                onDismiss = requestDismiss,
                onPrimaryClick = {
                    val amountPaise = amountState.resolveRequiredPaise()
                    if (amountPaise == null || amountPaise <= 0L) {
                        amountError = invalidAmountError
                        return@PassbookSheetActionFooter
                    }
                    if (isWithdrawal && amountPaise > availableSavedPaise) {
                        amountError = withdrawExceedsError
                        return@PassbookSheetActionFooter
                    }
                    amountError = null
                    val signedAmount = if (isWithdrawal) -amountPaise else amountPaise
                    onLogContribution(progress.goal.goalId, signedAmount, note.trim().ifEmpty { null })
                    onDismiss()
                },
                cancelButtonTestTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_CANCEL_BUTTON,
                primaryButtonTestTag = PassbookSavingsGoalsTestTags.CONTRIBUTION_SUBMIT_BUTTON,
                cancelLabel = stringResource(R.string.passbook_savings_goal_cancel_cta),
            )

            HorizontalDivider()

            PassbookSavingsGoalContributionHistorySection(
                goalId = progress.goal.goalId,
                currencyCode = progress.goal.currencyCode,
                contributions = progress.contributions,
                hideBalances = hideBalances,
                onDeleteContribution = onDeleteContribution,
            )
        }
    }

    if (showDiscardConfirm) {
        PassbookDiscardChangesDialog(
            onKeepEditing = { showDiscardConfirm = false },
            onDiscard = {
                showDiscardConfirm = false
                onDismiss()
            },
        )
    }
}

@Composable
private fun PassbookSavingsGoalContributionHistorySection(
    goalId: String,
    currencyCode: String,
    contributions: List<PassbookSavingsGoalContribution>,
    hideBalances: Boolean,
    onDeleteContribution: (contributionId: String) -> Unit,
) {
    var showAllContributions by remember(goalId) { mutableStateOf(false) }
    var pendingDeleteContribution by remember(goalId) { mutableStateOf<PassbookSavingsGoalContribution?>(null) }

    Text(
        text = stringResource(R.string.passbook_savings_goal_contribution_history_title, contributions.size),
        style = MaterialTheme.typography.titleSmall,
        fontWeight = FontWeight.SemiBold,
        modifier =
            Modifier
                .semantics { heading() }
                .testTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_HEADING),
    )

    if (contributions.isEmpty()) {
        Text(
            text = stringResource(R.string.passbook_savings_goal_contribution_history_empty),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    } else {
        val visibleContributions =
            if (showAllContributions) {
                contributions
            } else {
                contributions.take(MAX_RECENT_CONTRIBUTIONS_DISPLAYED)
            }
        visibleContributions.forEach { entry ->
            val entryDate =
                Instant
                    .ofEpochMilli(entry.occurredAtEpochMillis)
                    .atZone(ZoneId.systemDefault())
                    .toLocalDate()
                    .format(DISPLAY_DATE_FORMATTER)
            val entryDisplay =
                passbookMaskedAmountDisplay(
                    paise = kotlin.math.abs(entry.amountPaise),
                    hideBalances = hideBalances,
                    showNegativeSign = entry.amountPaise < 0L,
                    currencyCode = currencyCode,
                )
            AdaptiveKeyValueRow(
                labelContent = { labelModifier ->
                    Column(modifier = labelModifier) {
                        PassbookMaskedAmountText(
                            paise = kotlin.math.abs(entry.amountPaise),
                            hideBalances = hideBalances,
                            showNegativeSign = entry.amountPaise < 0L,
                            currencyCode = currencyCode,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            color =
                                if (entry.amountPaise < 0L) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.primary
                                },
                        )
                        Text(
                            text = listOfNotNull(entryDate, entry.note).joinToString(" • "),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                valueContent = {
                    IconButton(
                        onClick = { pendingDeleteContribution = entry },
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(PassbookSavingsGoalsTestTags.deleteContributionButton(entry.contributionId)),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.DeleteOutline,
                            contentDescription =
                                stringResource(
                                    R.string.passbook_savings_goal_contribution_delete_cd,
                                    entryDisplay.spokenText,
                                    entryDate,
                                ),
                        )
                    }
                },
            )
        }
        if (contributions.size > MAX_RECENT_CONTRIBUTIONS_DISPLAYED) {
            TextButton(
                onClick = { showAllContributions = !showAllContributions },
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .disclosureState(showAllContributions)
                        .testTag(PassbookSavingsGoalsTestTags.CONTRIBUTION_HISTORY_TOGGLE),
            ) {
                Text(
                    text =
                        if (showAllContributions) {
                            stringResource(R.string.passbook_savings_goal_contribution_history_show_less)
                        } else {
                            stringResource(
                                R.string.passbook_savings_goal_contribution_history_show_all,
                                contributions.size,
                            )
                        },
                    style = MaterialTheme.typography.labelLarge,
                )
            }
        }
    }

    pendingDeleteContribution?.let { entry ->
        val entryDate =
            Instant
                .ofEpochMilli(entry.occurredAtEpochMillis)
                .atZone(ZoneId.systemDefault())
                .toLocalDate()
                .format(DISPLAY_DATE_FORMATTER)
        val amountDisplay =
            passbookMaskedAmountDisplay(
                paise = kotlin.math.abs(entry.amountPaise),
                hideBalances = hideBalances,
                showNegativeSign = entry.amountPaise < 0L,
                currencyCode = currencyCode,
            )
        val visualBody =
            stringResource(
                R.string.passbook_savings_goal_contribution_delete_confirm_message,
                amountDisplay.visualText,
                entryDate,
            )
        val spokenBody =
            stringResource(
                R.string.passbook_savings_goal_contribution_delete_confirm_message,
                amountDisplay.spokenText,
                entryDate,
            )
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.passbook_savings_goal_contribution_delete_confirm_title),
            impactSummary = visualBody,
            impactSummaryContentDescription = if (hideBalances) spokenBody else null,
            confirmLabel = stringResource(R.string.passbook_savings_goal_delete_cta),
            cancelLabel = stringResource(R.string.passbook_savings_goal_cancel_cta),
            onConfirm = {
                val idToDelete = entry.contributionId
                pendingDeleteContribution = null
                onDeleteContribution(idToDelete)
            },
            onDismiss = { pendingDeleteContribution = null },
        )
    }
}

private const val MAX_RECENT_CONTRIBUTIONS_DISPLAYED = 15
