package com.mysmsapp.privatesms.feature.finance

import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import com.mysmsapp.privatesms.core.common.InrCurrencyFormatter
import com.mysmsapp.privatesms.core.common.MaskedAmountDisplay

@Composable
internal fun passbookHiddenAmountLabel(): String = stringResource(R.string.passbook_amount_hidden_cd)

@Composable
internal fun passbookMaskedAmountDisplay(
    paise: Long,
    hideBalances: Boolean,
    showNegativeSign: Boolean = false,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
): MaskedAmountDisplay =
    InrCurrencyFormatter.formatMaskedAmountDisplay(
        paise = paise,
        hideBalances = hideBalances,
        hiddenAmountLabel = passbookHiddenAmountLabel(),
        showNegativeSign = showNegativeSign,
        currencyCode = currencyCode,
    )

internal fun resolvePassbookAmountFilterCurrencyCode(
    selectedCurrencyCode: String?,
    availableCurrencyCodes: List<String>,
): String {
    val explicit = selectedCurrencyCode?.trim()?.takeIf { it.isNotEmpty() }
    val soleAvailable =
        availableCurrencyCodes
            .singleOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    return InrCurrencyFormatter.normalizeCurrencyCode(explicit ?: soleAvailable)
}

internal data class PassbookAmountFilterChipLabels(
    val visualLabel: String,
    val spokenLabel: String,
)

@Composable
internal fun passbookAmountFilterChipLabels(
    minAmountPaise: Long?,
    maxAmountPaise: Long?,
    hideBalances: Boolean,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
): PassbookAmountFilterChipLabels {
    val normalizedCurrencyCode = InrCurrencyFormatter.normalizeCurrencyCode(currencyCode)
    val minDisplay =
        minAmountPaise?.let {
            passbookMaskedAmountDisplay(
                paise = it,
                hideBalances = hideBalances,
                currencyCode = normalizedCurrencyCode,
            )
        }
    val maxDisplay =
        maxAmountPaise?.let {
            passbookMaskedAmountDisplay(
                paise = it,
                hideBalances = hideBalances,
                currencyCode = normalizedCurrencyCode,
            )
        }
    return when {
        minDisplay != null && maxDisplay != null ->
            PassbookAmountFilterChipLabels(
                visualLabel =
                    stringResource(
                        R.string.passbook_amount_filter_chip_range,
                        minDisplay.visualText,
                        maxDisplay.visualText,
                    ),
                spokenLabel =
                    stringResource(
                        R.string.passbook_amount_filter_chip_range,
                        minDisplay.spokenText,
                        maxDisplay.spokenText,
                    ),
            )
        minDisplay != null ->
            PassbookAmountFilterChipLabels(
                visualLabel =
                    stringResource(
                        R.string.passbook_amount_filter_chip_min,
                        minDisplay.visualText,
                    ),
                spokenLabel =
                    stringResource(
                        R.string.passbook_amount_filter_chip_min,
                        minDisplay.spokenText,
                    ),
            )
        maxDisplay != null ->
            PassbookAmountFilterChipLabels(
                visualLabel =
                    stringResource(
                        R.string.passbook_amount_filter_chip_max,
                        maxDisplay.visualText,
                    ),
                spokenLabel =
                    stringResource(
                        R.string.passbook_amount_filter_chip_max,
                        maxDisplay.spokenText,
                    ),
            )
        else -> {
            val defaultLabel = stringResource(R.string.passbook_amount_filter_chip)
            PassbookAmountFilterChipLabels(
                visualLabel = defaultLabel,
                spokenLabel = defaultLabel,
            )
        }
    }
}

@Suppress("LongParameterList")
@Composable
internal fun PassbookMaskedAmountText(
    paise: Long,
    hideBalances: Boolean,
    modifier: Modifier = Modifier,
    showNegativeSign: Boolean = false,
    currencyCode: String = InrCurrencyFormatter.DEFAULT_CURRENCY_CODE,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
) {
    val display =
        passbookMaskedAmountDisplay(
            paise = paise,
            hideBalances = hideBalances,
            showNegativeSign = showNegativeSign,
            currencyCode = currencyCode,
        )
    PassbookMaskedText(
        visualText = display.visualText,
        spokenText = display.spokenText,
        isMasked = hideBalances,
        modifier = modifier,
        style = style,
        color = color,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = overflow,
    )
}

internal fun Modifier.passbookMaskedContainerSemantics(
    contentDescription: String,
    role: Role? = null,
    selected: Boolean? = null,
    liveRegion: LiveRegionMode? = null,
): Modifier =
    clearAndSetSemantics {
        this.contentDescription = contentDescription
        if (role != null) {
            this.role = role
        }
        if (selected != null) {
            this.selected = selected
        }
        if (liveRegion != null) {
            this.liveRegion = liveRegion
        }
    }

@Suppress("LongParameterList")
@Composable
internal fun PassbookMaskedText(
    visualText: String,
    spokenText: String,
    isMasked: Boolean,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = Color.Unspecified,
    fontWeight: FontWeight? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip,
    softWrap: Boolean = true,
) {
    Text(
        text = visualText,
        style = style,
        color = color,
        fontWeight = fontWeight,
        maxLines = maxLines,
        overflow = overflow,
        softWrap = softWrap,
        modifier =
            modifier.then(
                if (isMasked) {
                    Modifier.semantics { contentDescription = spokenText }
                } else {
                    Modifier
                },
            ),
    )
}
