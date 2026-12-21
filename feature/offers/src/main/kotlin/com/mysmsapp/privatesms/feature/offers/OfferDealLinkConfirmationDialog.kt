package com.mysmsapp.privatesms.feature.offers

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.UrlSafetyConfirmationDialog
import com.mysmsapp.privatesms.core.designsystem.component.UrlSafetyDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.component.UrlSafetyWarningChip
import com.mysmsapp.privatesms.core.designsystem.R as DesignSystemR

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

    UrlSafetyConfirmationDialog(
        title = stringResource(copy.titleRes),
        body = stringResource(copy.bodyRes),
        displayUrl = assessment.displayUrl,
        destinationHost = assessment.destinationHost,
        destinationHostLabel = stringResource(DesignSystemR.string.url_safety_destination_host_label),
        highlightHostAsError = isHighRisk,
        warningChips =
            assessment.riskSignals.map { signal ->
                UrlSafetyWarningChip(
                    label = stringResource(signal.labelResId),
                    testTag = OffersTestTags.dealLinkRiskChip(signal),
                )
            },
        testTags =
            UrlSafetyDialogTestTags(
                dialog = OffersTestTags.DEAL_LINK_CONFIRM_DIALOG,
                destinationHost = OffersTestTags.DEAL_LINK_CONFIRM_DESTINATION_HOST,
                fullUrl = OffersTestTags.DEAL_LINK_CONFIRM_URL,
                warningChipsRow = OffersTestTags.DEAL_LINK_CONFIRM_RISK_SIGNALS,
            ),
        onDismissRequest = onDismiss,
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
    )
}
