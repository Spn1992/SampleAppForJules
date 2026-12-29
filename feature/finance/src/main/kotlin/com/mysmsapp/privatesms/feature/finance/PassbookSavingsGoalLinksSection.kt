package com.mysmsapp.privatesms.feature.finance

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveActionRow
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveKeyValueRow
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsFilterChip
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.model.AccountKind
import com.mysmsapp.privatesms.core.model.FinancialAccountRef
import java.util.Locale

object PassbookSavingsGoalLinksTestTags {
    const val LINKS_EDITOR_SECTION = "passbook_savings_goal_links_editor_section"
    const val CUSTOM_TAG_INPUT = "passbook_savings_goal_links_custom_tag_input"
    const val ADD_TAG_BUTTON = "passbook_savings_goal_links_add_tag_button"
    const val SOURCES_BREAKDOWN_SECTION = "passbook_savings_goal_sources_breakdown_section"
    const val OVER_ALLOCATED_WARNING = "passbook_savings_goal_over_allocated_warning"

    fun smsAccountChip(accountId: String): String = "passbook_savings_goal_link_sms_$accountId"

    fun manualAccountChip(accountId: String): String = "passbook_savings_goal_link_manual_$accountId"

    fun tagChip(tag: String): String = "passbook_savings_goal_link_tag_${tag.lowercase(Locale.ROOT)}"

    fun capInput(targetId: String): String = "passbook_savings_goal_link_cap_$targetId"

    fun capRevealButton(targetId: String): String = "passbook_savings_goal_link_cap_reveal_$targetId"

    fun percentInput(targetId: String): String = "passbook_savings_goal_link_percent_$targetId"

    fun sourceRow(linkId: String): String = "passbook_savings_goal_source_row_$linkId"
}

internal data class PassbookSavingsGoalLinkDraft(
    val linkType: PassbookSavingsGoalLinkType,
    val targetId: String,
    val capRupeesInput: String = "",
    val percentInput: String = "",
    val savedCapPaise: Long? = null,
    val hasEditedCap: Boolean = false,
)

internal fun PassbookSavingsGoalLink.toDraft(
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
): PassbookSavingsGoalLinkDraft {
    val positiveCapPaise = allocationCapPaise?.takeIf { it > 0L }
    val capText =
        positiveCapPaise
            ?.let { paise ->
                PassbookBudgetCalculator.formatPaiseForInput(
                    paise = paise,
                    currencyCode = currencyCode,
                )
            }.orEmpty()
    val percentText =
        allocationPercentBps
            ?.takeIf { it > 0 }
            ?.let { bps ->
                (bps / 100).takeIf { it > 0 }?.toString()
            }.orEmpty()
    return PassbookSavingsGoalLinkDraft(
        linkType = linkType,
        targetId = targetId,
        capRupeesInput = capText,
        percentInput = percentText,
        savedCapPaise = positiveCapPaise,
        hasEditedCap = false,
    )
}

internal data class PassbookSavingsGoalLinkValidationResult(
    val inputs: List<PassbookSavingsGoalLinkInput> = emptyList(),
    val capErrorTargetId: String? = null,
    val percentErrorTargetId: String? = null,
) {
    val isValid: Boolean get() = capErrorTargetId == null && percentErrorTargetId == null
}

internal fun validateSavingsGoalLinkDrafts(
    drafts: List<PassbookSavingsGoalLinkDraft>,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
): PassbookSavingsGoalLinkValidationResult {
    val inputs = ArrayList<PassbookSavingsGoalLinkInput>(drafts.size)
    for (draft in drafts) {
        if (draft.linkType == PassbookSavingsGoalLinkType.TAG_RULE) {
            inputs +=
                PassbookSavingsGoalLinkInput(
                    linkType = PassbookSavingsGoalLinkType.TAG_RULE,
                    targetId = draft.targetId,
                )
            continue
        }
        val trimmedCap = draft.capRupeesInput.trim()
        val parsedCapPaise =
            when {
                !draft.hasEditedCap && draft.savedCapPaise != null -> draft.savedCapPaise
                trimmedCap.isEmpty() -> null
                else ->
                    PassbookBudgetCalculator
                        .parseRupeeInputToPaise(rawInput = trimmedCap, currencyCode = currencyCode)
                        ?.takeIf { it > 0L }
                        ?: return PassbookSavingsGoalLinkValidationResult(capErrorTargetId = draft.targetId)
            }
        val trimmedPercent = draft.percentInput.trim()
        val parsedPercentBps =
            if (trimmedPercent.isEmpty()) {
                null
            } else {
                val wholePercent = trimmedPercent.toIntOrNull()
                if (wholePercent == null || wholePercent !in 1..100) {
                    return PassbookSavingsGoalLinkValidationResult(percentErrorTargetId = draft.targetId)
                }
                wholePercent * 100
            }
        inputs +=
            PassbookSavingsGoalLinkInput(
                linkType = draft.linkType,
                targetId = draft.targetId,
                allocationCapPaise = parsedCapPaise,
                allocationPercentBps = parsedPercentBps,
            )
    }
    return PassbookSavingsGoalLinkValidationResult(inputs = inputs)
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookSavingsGoalLinksEditorSection(
    drafts: List<PassbookSavingsGoalLinkDraft>,
    currencyCode: String,
    hideBalances: Boolean,
    smsAccounts: List<FinancialAccountRef>,
    manualAccounts: List<PassbookManualAccount>,
    availableTags: List<String>,
    accountNicknames: Map<String, String>,
    capErrorTargetId: String?,
    percentErrorTargetId: String?,
    onDraftsChange: (List<PassbookSavingsGoalLinkDraft>) -> Unit,
) {
    val currencyLabel = InrCurrencyFormatter.currencySymbolOrPrefix(currencyCode).trim()
    val eligibleSmsAccounts =
        remember(smsAccounts) {
            smsAccounts.filter {
                it.accountId != MANUAL_CASH_ACCOUNT_ID &&
                    it.accountKind != AccountKind.CREDIT_CARD &&
                    it.accountKind != AccountKind.RUPAY_CREDIT_CARD
            }
        }
    val eligibleManualAssets =
        remember(manualAccounts, currencyCode) {
            manualAccounts.filter {
                !it.isHidden &&
                    it.side == PassbookManualAccountSide.ASSET &&
                    PassbookSavingsGoalCalculator.normalizeCurrencyCode(it.currencyCode) == currencyCode
            }
        }
    val selectedTagRules =
        remember(drafts) {
            drafts
                .filter { it.linkType == PassbookSavingsGoalLinkType.TAG_RULE }
                .map { it.targetId }
        }
    val allSelectableTags =
        remember(availableTags, selectedTagRules) {
            (availableTags + selectedTagRules)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .sortedBy { it.lowercase(Locale.ROOT) }
        }

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookSavingsGoalLinksTestTags.LINKS_EDITOR_SECTION),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_savings_goal_links_section_title),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = stringResource(R.string.passbook_savings_goal_links_section_subtitle),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (eligibleSmsAccounts.isNotEmpty()) {
                SmsAccountLinksChipGroup(
                    smsAccounts = eligibleSmsAccounts,
                    accountNicknames = accountNicknames,
                    drafts = drafts,
                    onDraftsChange = onDraftsChange,
                )
            }

            if (eligibleManualAssets.isNotEmpty()) {
                ManualAssetLinksChipGroup(
                    manualAssets = eligibleManualAssets,
                    drafts = drafts,
                    onDraftsChange = onDraftsChange,
                )
            }

            TagRuleLinksPicker(
                allSelectableTags = allSelectableTags,
                drafts = drafts,
                onDraftsChange = onDraftsChange,
            )

            val accountDrafts =
                remember(drafts) {
                    drafts.filter { it.linkType != PassbookSavingsGoalLinkType.TAG_RULE }
                }
            accountDrafts.forEach { draft ->
                val label =
                    resolveDraftDisplayLabel(
                        draft = draft,
                        smsAccounts = eligibleSmsAccounts,
                        manualAssets = eligibleManualAssets,
                        accountNicknames = accountNicknames,
                    )
                AccountAllocationLimitsCard(
                    draft = draft,
                    displayLabel = label,
                    currencyCode = currencyCode,
                    currencyLabel = currencyLabel,
                    hideBalances = hideBalances,
                    capHasError = capErrorTargetId == draft.targetId,
                    percentHasError = percentErrorTargetId == draft.targetId,
                    onDraftUpdate = { updated ->
                        onDraftsChange(
                            drafts.map { item ->
                                if (item.linkType == draft.linkType && item.targetId == draft.targetId) {
                                    updated
                                } else {
                                    item
                                }
                            },
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun SmsAccountLinksChipGroup(
    smsAccounts: List<FinancialAccountRef>,
    accountNicknames: Map<String, String>,
    drafts: List<PassbookSavingsGoalLinkDraft>,
    onDraftsChange: (List<PassbookSavingsGoalLinkDraft>) -> Unit,
) {
    Text(
        text = stringResource(R.string.passbook_savings_goal_links_sms_accounts_label),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        smsAccounts.forEach { account ->
            val selected =
                drafts.any {
                    it.linkType == PassbookSavingsGoalLinkType.SMS_ACCOUNT &&
                        it.targetId == account.accountId
                }
            val label = accountNicknames[account.accountId]?.trim()?.takeIf { it.isNotEmpty() } ?: account.displayName
            PrivateSmsFilterChip(
                selected = selected,
                onClick = {
                    val next =
                        if (selected) {
                            drafts.filterNot {
                                it.linkType == PassbookSavingsGoalLinkType.SMS_ACCOUNT &&
                                    it.targetId == account.accountId
                            }
                        } else {
                            drafts +
                                PassbookSavingsGoalLinkDraft(
                                    linkType = PassbookSavingsGoalLinkType.SMS_ACCOUNT,
                                    targetId = account.accountId,
                                )
                        }
                    onDraftsChange(next)
                },
                label = { Text(text = label) },
                modifier = Modifier.testTag(PassbookSavingsGoalLinksTestTags.smsAccountChip(account.accountId)),
            )
        }
    }
}

@Composable
private fun ManualAssetLinksChipGroup(
    manualAssets: List<PassbookManualAccount>,
    drafts: List<PassbookSavingsGoalLinkDraft>,
    onDraftsChange: (List<PassbookSavingsGoalLinkDraft>) -> Unit,
) {
    Text(
        text = stringResource(R.string.passbook_savings_goal_links_manual_assets_label),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        manualAssets.forEach { account ->
            val selected =
                drafts.any {
                    it.linkType == PassbookSavingsGoalLinkType.MANUAL_ACCOUNT &&
                        it.targetId == account.accountId
                }
            PrivateSmsFilterChip(
                selected = selected,
                onClick = {
                    val next =
                        if (selected) {
                            drafts.filterNot {
                                it.linkType == PassbookSavingsGoalLinkType.MANUAL_ACCOUNT &&
                                    it.targetId == account.accountId
                            }
                        } else {
                            drafts +
                                PassbookSavingsGoalLinkDraft(
                                    linkType = PassbookSavingsGoalLinkType.MANUAL_ACCOUNT,
                                    targetId = account.accountId,
                                )
                        }
                    onDraftsChange(next)
                },
                label = { Text(text = account.name) },
                modifier = Modifier.testTag(PassbookSavingsGoalLinksTestTags.manualAccountChip(account.accountId)),
            )
        }
    }
}

@Composable
private fun TagRuleLinksPicker(
    allSelectableTags: List<String>,
    drafts: List<PassbookSavingsGoalLinkDraft>,
    onDraftsChange: (List<PassbookSavingsGoalLinkDraft>) -> Unit,
) {
    var customTagText by remember { mutableStateOf("") }
    Text(
        text = stringResource(R.string.passbook_savings_goal_links_tags_label),
        style = MaterialTheme.typography.labelMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    if (allSelectableTags.isNotEmpty()) {
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            allSelectableTags.forEach { tag ->
                val selected =
                    drafts.any {
                        it.linkType == PassbookSavingsGoalLinkType.TAG_RULE &&
                            it.targetId.equals(tag, ignoreCase = true)
                    }
                PrivateSmsFilterChip(
                    selected = selected,
                    onClick = {
                        val next =
                            if (selected) {
                                drafts.filterNot {
                                    it.linkType == PassbookSavingsGoalLinkType.TAG_RULE &&
                                        it.targetId.equals(tag, ignoreCase = true)
                                }
                            } else {
                                drafts +
                                    PassbookSavingsGoalLinkDraft(
                                        linkType = PassbookSavingsGoalLinkType.TAG_RULE,
                                        targetId = tag,
                                    )
                            }
                        onDraftsChange(next)
                    },
                    label = { Text(text = "#$tag") },
                    modifier = Modifier.testTag(PassbookSavingsGoalLinksTestTags.tagChip(tag)),
                )
            }
        }
    }
    AdaptiveActionRow(
        modifier = Modifier.fillMaxWidth(),
        primaryAction = { primaryModifier ->
            PrivateSmsLabeledTextField(
                value = customTagText,
                onValueChange = { customTagText = it },
                label = stringResource(R.string.passbook_savings_goal_links_custom_tag_label),
                placeholder = stringResource(R.string.passbook_savings_goal_links_custom_tag_placeholder),
                singleLine = true,
                modifier =
                    primaryModifier
                        .testTag(PassbookSavingsGoalLinksTestTags.CUSTOM_TAG_INPUT),
            )
        },
        secondaryAction = { secondaryModifier ->
            TextButton(
                onClick = {
                    val cleaned =
                        PassbookSavingsGoalCalculator.sanitizeLinkTargetId(
                            PassbookSavingsGoalLinkType.TAG_RULE,
                            customTagText.removePrefix("#"),
                        )
                    if (cleaned.isNotEmpty()) {
                        val exists =
                            drafts.any {
                                it.linkType == PassbookSavingsGoalLinkType.TAG_RULE &&
                                    it.targetId.equals(cleaned, ignoreCase = true)
                            }
                        if (!exists) {
                            onDraftsChange(
                                drafts +
                                    PassbookSavingsGoalLinkDraft(
                                        linkType = PassbookSavingsGoalLinkType.TAG_RULE,
                                        targetId = cleaned,
                                    ),
                            )
                        }
                        customTagText = ""
                    }
                },
                modifier =
                    secondaryModifier
                        .heightIn(min = 48.dp)
                        .testTag(PassbookSavingsGoalLinksTestTags.ADD_TAG_BUTTON),
            ) {
                Text(text = stringResource(R.string.passbook_savings_goal_links_add_tag_cta))
            }
        },
    )
}

@Suppress("LongParameterList")
@Composable
private fun AccountAllocationLimitsCard(
    draft: PassbookSavingsGoalLinkDraft,
    displayLabel: String,
    currencyCode: String,
    currencyLabel: String,
    hideBalances: Boolean,
    capHasError: Boolean,
    percentHasError: Boolean,
    onDraftUpdate: (PassbookSavingsGoalLinkDraft) -> Unit,
) {
    val capAmountState =
        rememberPassbookPrivacyAmountState(
            savedPaise = draft.savedCapPaise,
            hideBalances = hideBalances,
            draft.linkType,
            draft.targetId,
            allowZero = false,
            currencyCode = currencyCode,
        )
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = displayLabel,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )
            PassbookPrivacyAmountField(
                state = capAmountState,
                label =
                    stringResource(
                        R.string.passbook_savings_goal_links_cap_label,
                        displayLabel,
                        currencyLabel,
                    ),
                placeholder = stringResource(R.string.passbook_savings_goal_links_cap_placeholder),
                privacyHint = stringResource(R.string.passbook_savings_goal_links_cap_privacy_hint),
                revealContentDescription =
                    stringResource(R.string.passbook_savings_goal_links_cap_reveal_cd, displayLabel),
                hideContentDescription =
                    stringResource(R.string.passbook_savings_goal_links_cap_hide_cd, displayLabel),
                errorMessage =
                    if (capHasError) {
                        stringResource(R.string.passbook_savings_goal_links_cap_error)
                    } else {
                        null
                    },
                onUserValueChange = {
                    onDraftUpdate(
                        draft.copy(
                            capRupeesInput = capAmountState.text,
                            hasEditedCap = true,
                        ),
                    )
                },
                inputTestTag = PassbookSavingsGoalLinksTestTags.capInput(draft.targetId),
                revealButtonTestTag = PassbookSavingsGoalLinksTestTags.capRevealButton(draft.targetId),
                modifier = Modifier.fillMaxWidth(),
            )
            PrivateSmsLabeledTextField(
                value = draft.percentInput,
                onValueChange = { onDraftUpdate(draft.copy(percentInput = it)) },
                label = stringResource(R.string.passbook_savings_goal_links_percent_label, displayLabel),
                placeholder = stringResource(R.string.passbook_savings_goal_links_percent_placeholder),
                errorMessage =
                    if (percentHasError) {
                        stringResource(R.string.passbook_savings_goal_links_percent_error)
                    } else {
                        null
                    },
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(PassbookSavingsGoalLinksTestTags.percentInput(draft.targetId)),
            )
        }
    }
}

private fun resolveDraftDisplayLabel(
    draft: PassbookSavingsGoalLinkDraft,
    smsAccounts: List<FinancialAccountRef>,
    manualAssets: List<PassbookManualAccount>,
    accountNicknames: Map<String, String>,
): String =
    when (draft.linkType) {
        PassbookSavingsGoalLinkType.SMS_ACCOUNT ->
            accountNicknames[draft.targetId]?.trim()?.takeIf { it.isNotEmpty() }
                ?: smsAccounts.firstOrNull { it.accountId == draft.targetId }?.displayName
                ?: draft.targetId
        PassbookSavingsGoalLinkType.MANUAL_ACCOUNT ->
            manualAssets.firstOrNull { it.accountId == draft.targetId }?.name
                ?: draft.targetId
        PassbookSavingsGoalLinkType.TAG_RULE -> "#${draft.targetId}"
    }

@Composable
internal fun PassbookSavingsGoalSourcesBreakdownSection(
    progress: PassbookSavingsGoalProgress,
    hideBalances: Boolean,
) {
    if (progress.sourceBreakdowns.isEmpty()) return
    val currencyCode = progress.goal.currencyCode

    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(PassbookSavingsGoalLinksTestTags.SOURCES_BREAKDOWN_SECTION),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.passbook_savings_goal_sources_heading, progress.sourceBreakdowns.size),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.semantics { heading() },
            )

            if (progress.isOverAllocated) {
                Surface(
                    shape = MaterialTheme.shapes.small,
                    color = MaterialTheme.colorScheme.errorContainer,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PassbookSavingsGoalLinksTestTags.OVER_ALLOCATED_WARNING),
                ) {
                    AccessibleInlineStatusText(
                        text = stringResource(R.string.passbook_savings_goal_over_allocated_warning),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        tone = AccessibleInlineStatusTone.Error,
                        liveRegionMode = LiveRegionMode.Polite,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }

            progress.sourceBreakdowns.forEach { breakdown ->
                SavingsGoalSourceBreakdownRow(
                    breakdown = breakdown,
                    currencyCode = currencyCode,
                    hideBalances = hideBalances,
                )
            }

            if (progress.manualSavedPaise != 0L) {
                AdaptiveKeyValueRow(
                    labelContent = { labelModifier ->
                        Text(
                            text = stringResource(R.string.passbook_savings_goal_sources_manual_row),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = labelModifier,
                        )
                    },
                    valueContent = {
                        PassbookMaskedAmountText(
                            paise = kotlin.math.abs(progress.manualSavedPaise),
                            hideBalances = hideBalances,
                            showNegativeSign = progress.manualSavedPaise < 0L,
                            currencyCode = currencyCode,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                    },
                )
            }
        }
    }
}

@Composable
private fun SavingsGoalSourceBreakdownRow(
    breakdown: PassbookSavingsGoalSourceBreakdown,
    currencyCode: String,
    hideBalances: Boolean,
) {
    val capDisplay =
        breakdown.link.allocationCapPaise?.takeIf { it > 0L }?.let { cap ->
            passbookMaskedAmountDisplay(cap, hideBalances, currencyCode = currencyCode)
        }
    val capVisualText =
        capDisplay?.let { display ->
            stringResource(R.string.passbook_savings_goal_sources_cap_note, display.visualText)
        }
    val capSpokenText =
        capDisplay?.let { display ->
            stringResource(R.string.passbook_savings_goal_sources_cap_note, display.spokenText)
        }
    val percentText =
        breakdown.link.allocationPercentBps?.takeIf { it > 0 }?.let { bps ->
            stringResource(R.string.passbook_savings_goal_sources_percent_note, bps / 100)
        }
    val tagCountText =
        if (breakdown.link.linkType == PassbookSavingsGoalLinkType.TAG_RULE) {
            stringResource(R.string.passbook_savings_goal_sources_tag_matches, breakdown.matchedTransactionCount)
        } else {
            null
        }
    val visualSubtext = listOfNotNull(tagCountText, percentText, capVisualText).joinToString(" · ")
    val spokenSubtext = listOfNotNull(tagCountText, percentText, capSpokenText).joinToString(" · ")

    AdaptiveKeyValueRow(
        modifier = Modifier.testTag(PassbookSavingsGoalLinksTestTags.sourceRow(breakdown.link.linkId)),
        labelContent = { labelModifier ->
            Column(modifier = labelModifier) {
                Text(
                    text = breakdown.displayLabel,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                )
                if (visualSubtext.isNotEmpty()) {
                    PassbookMaskedText(
                        visualText = visualSubtext,
                        spokenText = spokenSubtext,
                        isMasked = hideBalances && capDisplay != null,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
        valueContent = {
            PassbookMaskedAmountText(
                paise = breakdown.contributedPaise.coerceAtLeast(0L),
                hideBalances = hideBalances,
                currencyCode = currencyCode,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                color =
                    if (hideBalances) {
                        MaterialTheme.colorScheme.onSurface
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
            )
        },
    )
}
