package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Preview
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.QuarantineCandidateMessageProjection
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.SectionHeader
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.SmsCategory
import java.util.Locale

data class DraftRulePreviewMessage(
    val smsId: String,
    val senderAddress: String,
    val bodyPreview: String,
    val timestampEpochMillis: Long,
    val category: String,
) {
    val isLikelyLegitimate: Boolean
        get() = !category.equals(SmsCategory.SPAM.name, ignoreCase = true)
}

sealed interface DraftRulePreviewState {
    data object Idle : DraftRulePreviewState

    data object Loading : DraftRulePreviewState

    data class InvalidPattern(
        val message: String,
        val messageRes: BlockingTextResource? = null,
    ) : DraftRulePreviewState

    data class Matches(
        val totalMatchCount: Int,
        val sampleMessages: List<DraftRulePreviewMessage>,
        val legitimateMatchCount: Int = sampleMessages.count { it.isLikelyLegitimate },
    ) : DraftRulePreviewState {
        val hasLegitimateMatches: Boolean
            get() = legitimateMatchCount > 0
    }

    data class Error(
        val message: String = "",
        val messageRes: BlockingTextResource? = BlockingTextResource.Plain(R.string.blocking_preview_error),
    ) : DraftRulePreviewState
}

internal data class DraftRulePreviewSnapshot(
    val candidates: List<QuarantineCandidateMessageProjection>,
    val compiledTrustedSenders: CompiledTrustedSenders,
    val savedContactStatusBySender: Map<String, Boolean>? = null,
)

internal sealed interface DraftPreviewValidation {
    data object Idle : DraftPreviewValidation

    data class Invalid(
        val message: String,
        val messageRes: BlockingTextResource,
    ) : DraftPreviewValidation

    data class Ready(
        val entity: BlockRuleEntity,
    ) : DraftPreviewValidation
}

internal object DraftRulePreviewEvaluator {
    const val MAX_PREVIEW_SAMPLES = 3
    private const val DRAFT_RULE_ID = "draft-preview"

    fun validateDraft(
        kind: BlockingRuleKind,
        rawPattern: String,
    ): DraftPreviewValidation {
        if (kind == BlockingRuleKind.NON_NUMERIC) {
            return DraftPreviewValidation.Ready(
                BlockRuleEntity(
                    ruleId = DRAFT_RULE_ID,
                    ruleType = kind.storageType,
                    pattern = ExtendedBlockRuleMatcher.NON_NUMERIC_PATTERN,
                    normalizedPattern = ExtendedBlockRuleMatcher.NON_NUMERIC_PATTERN,
                    createdAtEpochMillis = 0L,
                    updatedAtEpochMillis = 0L,
                ),
            )
        }
        val trimmed = rawPattern.trim()
        if (trimmed.isEmpty()) return DraftPreviewValidation.Idle
        return if (kind.isExtended) {
            validateExtendedDraft(kind, trimmed)
        } else {
            validateLegacyDraft(kind, trimmed)
        }
    }

    private fun validateExtendedDraft(
        kind: BlockingRuleKind,
        trimmed: String,
    ): DraftPreviewValidation =
        when (val result = ExtendedBlockRuleMatcher.validateAndNormalize(kind, trimmed)) {
            is ExtendedRuleValidationResult.Valid ->
                DraftPreviewValidation.Ready(
                    BlockRuleEntity(
                        ruleId = DRAFT_RULE_ID,
                        ruleType = kind.storageType,
                        pattern = result.rule.displayPattern,
                        normalizedPattern = result.rule.normalizedPattern,
                        createdAtEpochMillis = 0L,
                        updatedAtEpochMillis = 0L,
                    ),
                )

            is ExtendedRuleValidationResult.Invalid ->
                DraftPreviewValidation.Invalid(
                    message = result.message,
                    messageRes = result.messageRes,
                )
        }

    private fun validateLegacyDraft(
        kind: BlockingRuleKind,
        trimmed: String,
    ): DraftPreviewValidation {
        if (kind == BlockingRuleKind.KEYWORD && trimmed.length < BlockingRepository.MIN_KEYWORD_RULE_LENGTH) {
            return DraftPreviewValidation.Invalid(
                message = "Keyword must be at least 2 characters.",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_keyword_min_length),
            )
        }
        val normalized = BlockRuleMatcher.normalizePattern(kind.legacyType, trimmed)
        if (normalized.isEmpty()) {
            return DraftPreviewValidation.Invalid(
                message = "Enter a value to block.",
                messageRes = BlockingTextResource.Plain(R.string.blocking_error_rule_value_empty),
            )
        }
        return DraftPreviewValidation.Ready(
            BlockRuleEntity(
                ruleId = DRAFT_RULE_ID,
                ruleType = kind.storageType,
                pattern = trimmed,
                normalizedPattern = normalized,
                createdAtEpochMillis = 0L,
                updatedAtEpochMillis = 0L,
            ),
        )
    }

    @Suppress("LongParameterList")
    fun evaluate(
        kind: BlockingRuleKind,
        rawPattern: String,
        messages: List<QuarantineCandidateMessageProjection>,
        matcher: BlockRuleMatcher,
        trustedSenders: List<String> = emptyList(),
        savedContactStatusBySender: Map<String, Boolean> = emptyMap(),
    ): DraftRulePreviewState =
        evaluate(
            kind = kind,
            rawPattern = rawPattern,
            messages = messages,
            matcher = matcher,
            compiledTrustedSenders = TrustedSenderMatcher.compile(trustedSenders),
            savedContactStatusBySender = savedContactStatusBySender,
        )

    @Suppress("LongParameterList")
    fun evaluate(
        kind: BlockingRuleKind,
        rawPattern: String,
        messages: List<QuarantineCandidateMessageProjection>,
        matcher: BlockRuleMatcher,
        compiledTrustedSenders: CompiledTrustedSenders,
        savedContactStatusBySender: Map<String, Boolean> = emptyMap(),
    ): DraftRulePreviewState {
        val draftEntity =
            when (val validation = validateDraft(kind, rawPattern)) {
                DraftPreviewValidation.Idle -> return DraftRulePreviewState.Idle
                is DraftPreviewValidation.Invalid ->
                    return DraftRulePreviewState.InvalidPattern(
                        message = validation.message,
                        messageRes = validation.messageRes,
                    )

                is DraftPreviewValidation.Ready -> validation.entity
            }

        val compiledDraft = BlockRuleMatcher.compileRules(listOf(draftEntity))

        val matched = ArrayList<DraftRulePreviewMessage>()
        for (message in messages) {
            if (compiledTrustedSenders.isTrusted(message.senderAddress)) continue
            val isMatch =
                matcher.findMatchingRule(
                    compiledRules = compiledDraft,
                    senderAddress = message.senderAddress,
                    messageBody = message.previewBody,
                    isSavedContact = savedContactStatusBySender[message.senderAddress] == true,
                ) != null
            if (isMatch) {
                matched.add(
                    DraftRulePreviewMessage(
                        smsId = message.smsId,
                        senderAddress = message.senderAddress,
                        bodyPreview = message.previewBody,
                        timestampEpochMillis = message.timestampEpochMillis,
                        category = message.category,
                    ),
                )
            }
        }
        matched.sortByDescending { it.timestampEpochMillis }
        val legitimateMatchCount = matched.count { it.isLikelyLegitimate }

        return DraftRulePreviewState.Matches(
            totalMatchCount = matched.size,
            sampleMessages = matched.take(MAX_PREVIEW_SAMPLES),
            legitimateMatchCount = legitimateMatchCount,
        )
    }
}

@Composable
internal fun DraftRulePreviewSection(
    previewState: DraftRulePreviewState,
    onRetryPreview: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder

    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("add_block_rule_preview_section"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Preview,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(16.dp),
                )
                SectionHeader(
                    title = stringResource(R.string.blocking_preview_title),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
            }

            when (previewState) {
                DraftRulePreviewState.Idle -> {
                    Text(
                        text = stringResource(R.string.blocking_preview_idle_hint),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier = Modifier.testTag("add_block_rule_preview_summary"),
                    )
                }

                DraftRulePreviewState.Loading -> {
                    val loadingText = stringResource(R.string.blocking_preview_loading)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        modifier =
                            Modifier
                                .semantics(mergeDescendants = true) {
                                    liveRegion = LiveRegionMode.Polite
                                }.testTag("add_block_rule_preview_loading"),
                    ) {
                        AccessibleProgressIndicator(
                            contentDescription = loadingText,
                            variant = AccessibleProgressIndicatorVariant.Circular,
                            modifier =
                                Modifier
                                    .size(16.dp)
                                    .clearAndSetSemantics {},
                            strokeWidth = 2.dp,
                        )
                        Text(
                            text = loadingText,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                }

                is DraftRulePreviewState.InvalidPattern -> {
                    Text(
                        text = previewState.messageRes?.resolve() ?: previewState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("add_block_rule_preview_invalid"),
                    )
                }

                is DraftRulePreviewState.Matches -> {
                    DraftRulePreviewMatchesContent(previewState)
                }

                is DraftRulePreviewState.Error -> {
                    DraftRulePreviewErrorContent(
                        error = previewState,
                        onRetryPreview = onRetryPreview,
                    )
                }
            }
        }
    }
}

@Composable
private fun DraftRulePreviewErrorContent(
    error: DraftRulePreviewState.Error,
    onRetryPreview: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val resolvedError =
        error.messageRes?.resolve()
            ?: error.message.ifBlank { stringResource(R.string.blocking_preview_error) }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            modifier =
                Modifier
                    .semantics(mergeDescendants = true) {
                        liveRegion = LiveRegionMode.Polite
                    }.testTag("add_block_rule_preview_error"),
        ) {
            Icon(
                imageVector = Icons.Outlined.ErrorOutline,
                contentDescription = null,
                tint = colors.error,
                modifier = Modifier.size(16.dp),
            )
            Text(
                text = resolvedError,
                style = MaterialTheme.typography.bodySmall,
                color = colors.error,
            )
        }
        PrivateSmsOutlinedButton(
            onClick = onRetryPreview,
            modifier = Modifier.testTag("add_block_rule_preview_retry"),
        ) {
            Text(stringResource(R.string.blocking_retry))
        }
    }
}

@Composable
private fun DraftRulePreviewMatchesContent(matches: DraftRulePreviewState.Matches) {
    val colors = MaterialTheme.colorScheme
    Text(
        text =
            pluralStringResource(
                R.plurals.blocking_preview_match_count_format,
                matches.totalMatchCount,
                matches.totalMatchCount,
            ),
        style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
        color = if (matches.totalMatchCount > 0) colors.onSurface else colors.onSurfaceVariant,
        modifier =
            Modifier
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag("add_block_rule_preview_summary"),
    )

    if (matches.hasLegitimateMatches) {
        AccessibleStatusBanner(
            message = stringResource(R.string.blocking_preview_legitimate_warning),
            severity = AccessibleStatusBannerSeverity.Warning,
            leadingIcon = Icons.Outlined.WarningAmber,
            modifier = Modifier.testTag("add_block_rule_preview_warning"),
        )
    }

    matches.sampleMessages.forEach { message ->
        DraftRulePreviewMessageRow(message = message)
    }

    val remaining = matches.totalMatchCount - matches.sampleMessages.size
    if (remaining > 0) {
        Text(
            text =
                pluralStringResource(
                    R.plurals.blocking_preview_more_count_format,
                    remaining,
                    remaining,
                ),
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            modifier = Modifier.testTag("add_block_rule_preview_more"),
        )
    }
}

@Composable
private fun DraftRulePreviewMessageRow(message: DraftRulePreviewMessage) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = colors.surface,
        shape = MaterialTheme.shapes.small,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag("add_block_rule_preview_item_${message.smsId}"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = message.senderAddress.ifBlank { stringResource(R.string.blocking_unknown_sender) },
                    style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
                Surface(
                    color =
                        if (message.isLikelyLegitimate) {
                            colors.secondaryContainer
                        } else {
                            colors.errorContainer
                        },
                    shape = CircleShape,
                ) {
                    Text(
                        text = formatPreviewCategoryLabel(message.category),
                        style = MaterialTheme.typography.labelSmall,
                        color =
                            if (message.isLikelyLegitimate) {
                                colors.onSecondaryContainer
                            } else {
                                colors.onErrorContainer
                            },
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                    )
                }
            }
            Text(
                text = message.bodyPreview,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun formatPreviewCategoryLabel(rawCategory: String): String =
    when (rawCategory.uppercase(Locale.ROOT)) {
        SmsCategory.SPAM.name -> stringResource(R.string.blocking_reason_spam)
        SmsCategory.PERSONAL.name -> stringResource(R.string.blocking_preview_category_personal)
        SmsCategory.TRANSACTIONS.name -> stringResource(R.string.blocking_preview_category_transactions)
        SmsCategory.PROMOTIONS.name -> stringResource(R.string.blocking_preview_category_promotions)
        else ->
            rawCategory
                .lowercase(Locale.ROOT)
                .replaceFirstChar { it.uppercase(Locale.ROOT) }
    }
