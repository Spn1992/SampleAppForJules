package com.mysmsapp.privatesms.feature.offers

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
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog

private data class OfferDealLinkDialogCopy(
    val titleRes: Int,
    val bodyRes: Int,
    val confirmLabelRes: Int,
    val openOnlyLabelRes: Int,
)

private fun resolveOfferDealLinkDialogCopy(
    riskLevel: OfferDealUrlRiskLevel,
    hasCouponCode: Boolean,
): OfferDealLinkDialogCopy {
    val isHighRisk = riskLevel == OfferDealUrlRiskLevel.HIGH
    val titleRes =
        when (riskLevel) {
            OfferDealUrlRiskLevel.HIGH -> R.string.offers_deal_link_confirm_title_high_risk
            OfferDealUrlRiskLevel.MEDIUM -> R.string.offers_deal_link_confirm_title_caution
            OfferDealUrlRiskLevel.CLEAN -> R.string.offers_deal_link_confirm_title
        }
    val bodyRes =
        when (riskLevel) {
            OfferDealUrlRiskLevel.HIGH -> R.string.offers_deal_link_confirm_body_high_risk
            OfferDealUrlRiskLevel.MEDIUM -> R.string.offers_deal_link_confirm_body_caution
            OfferDealUrlRiskLevel.CLEAN -> R.string.offers_deal_link_confirm_body
        }
    val confirmLabelRes =
        when {
            isHighRisk && hasCouponCode -> R.string.offers_deal_link_confirm_copy_and_open_anyway
            isHighRisk -> R.string.offers_deal_link_confirm_open_anyway
            hasCouponCode -> R.string.offers_deal_link_confirm_copy_and_open
            else -> R.string.offers_deal_link_confirm_open
        }
    val openOnlyLabelRes =
        if (isHighRisk) {
            R.string.offers_deal_link_confirm_open_anyway
        } else {
            R.string.offers_deal_link_confirm_open_only
        }
    return OfferDealLinkDialogCopy(
        titleRes = titleRes,
        bodyRes = bodyRes,
        confirmLabelRes = confirmLabelRes,
        openOnlyLabelRes = openOnlyLabelRes,
    )
}

@Composable
internal fun OfferDealLinkConfirmationDialog(
    assessment: OfferDealUrlAssessment,
    couponCode: String?,
    onOpenLink: () -> Unit,
    onCopyCodeAndOpen: () -> Unit,
    onDismiss: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val hasCouponCode = !couponCode.isNullOrBlank()
    val isHighRisk = assessment.isHighRisk
    val copy = resolveOfferDealLinkDialogCopy(assessment.riskLevel, hasCouponCode)
    val actionTextColor = if (isHighRisk) colors.error else Color.Unspecified

    PrivateSmsAlertDialog(
        onDismissRequest = onDismiss,
        title = stringResource(copy.titleRes),
        modifier = Modifier.testTag(OffersTestTags.DEAL_LINK_CONFIRM_DIALOG),
        confirmButton = {
            TextButton(
                onClick = if (hasCouponCode) onCopyCodeAndOpen else onOpenLink,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN),
            ) {
                Text(
                    text = stringResource(copy.confirmLabelRes),
                    color = actionTextColor,
                )
            }
        },
        neutralButton =
            if (hasCouponCode) {
                {
                    TextButton(
                        onClick = onOpenLink,
                        modifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .testTag(OffersTestTags.DEAL_LINK_CONFIRM_OPEN_ONLY),
                    ) {
                        Text(
                            text = stringResource(copy.openOnlyLabelRes),
                            color = actionTextColor,
                        )
                    }
                }
            } else {
                null
            },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .heightIn(min = 48.dp)
                        .testTag(OffersTestTags.DEAL_LINK_CONFIRM_CANCEL),
            ) {
                Text(text = stringResource(R.string.offers_deal_link_confirm_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = stringResource(copy.bodyRes),
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (assessment.destinationHost.isNotBlank()) {
                OfferDealLinkDestinationHostCard(
                    destinationHost = assessment.destinationHost,
                    isHighRisk = isHighRisk,
                )
            }
            Surface(
                color = colors.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = assessment.displayUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurface,
                    modifier =
                        Modifier
                            .padding(10.dp)
                            .testTag(OffersTestTags.DEAL_LINK_CONFIRM_URL),
                )
            }
            if (assessment.riskSignals.isNotEmpty()) {
                OfferDealLinkRiskSignalsRow(riskSignals = assessment.riskSignals)
            }
        }
    }
}

@Composable
private fun OfferDealLinkDestinationHostCard(
    destinationHost: String,
    isHighRisk: Boolean,
) {
    val colors = MaterialTheme.colorScheme
    val hostContainerColor = if (isHighRisk) colors.errorContainer else colors.secondaryContainer
    val hostContentColor = if (isHighRisk) colors.onErrorContainer else colors.onSecondaryContainer
    Surface(
        color = hostContainerColor,
        shape = MaterialTheme.shapes.small,
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(OffersTestTags.DEAL_LINK_CONFIRM_DESTINATION_HOST),
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.offers_deal_link_destination_host_label),
                style = MaterialTheme.typography.labelSmall,
                color = hostContentColor,
            )
            Text(
                text = destinationHost,
                style =
                    MaterialTheme.typography.titleSmall.copy(
                        fontFamily = FontFamily.Monospace,
                        fontWeight = FontWeight.Bold,
                    ),
                color = hostContentColor,
            )
        }
    }
}

@Composable
private fun OfferDealLinkRiskSignalsRow(riskSignals: List<OfferDealUrlRiskSignal>) {
    val colors = MaterialTheme.colorScheme
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.testTag(OffersTestTags.DEAL_LINK_CONFIRM_RISK_SIGNALS),
    ) {
        for (signal in riskSignals) {
            Surface(
                color = colors.errorContainer,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.testTag(OffersTestTags.dealLinkRiskChip(signal)),
            ) {
                Text(
                    text = stringResource(signal.labelResId),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onErrorContainer,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}
