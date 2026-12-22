package com.mysmsapp.privatesms.feature.compose

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver

internal data class ComposeSimChipColors(
    val borderColor: Color,
    val contentColor: Color,
)

@Composable
internal fun rememberComposeSimChipColors(uiState: ComposeUiState): ComposeSimChipColors {
    val selectedSim = uiState.selectedSim
    val selectedSimTintArgb =
        selectedSim?.subscriptionId?.let { subId ->
            uiState.simHighlightColors[subId]?.takeIf { it != 0 }
        } ?: selectedSim?.iconTintArgb?.takeIf { it != 0 }
    return ComposeSimHighlightColors.resolveChipColors(
        simTintArgb = selectedSimTintArgb,
        containerColor = MaterialTheme.colorScheme.secondaryContainer,
        surfaceColor = MaterialTheme.colorScheme.surface,
        defaultBorderColor = MaterialTheme.colorScheme.outline,
        defaultContentColor = MaterialTheme.colorScheme.primary,
    )
}

/**
 * Resolves per-SIM highlight colors for the Compose SIM selector chip from explicit
 * state overrides or SIM `iconTint` metadata, adjusting foreground/border luminance
 * when needed to maintain WCAG AA contrast and falling back gracefully to default
 * theme styling when no tint is set.
 */
internal object ComposeSimHighlightColors {
    private const val OPAQUE_ALPHA_MASK = 0xFF000000.toInt()

    fun resolveChipColors(
        simTintArgb: Int?,
        containerColor: Color,
        surfaceColor: Color,
        defaultBorderColor: Color,
        defaultContentColor: Color,
    ): ComposeSimChipColors {
        if (simTintArgb == null || simTintArgb == 0) {
            return ComposeSimChipColors(
                borderColor = defaultBorderColor,
                contentColor = defaultContentColor,
            )
        }
        val rawTint = Color(simTintArgb or OPAQUE_ALPHA_MASK)
        val contentColor =
            SimColorResolver.ensureContrast(
                foreground = rawTint,
                background = containerColor,
                minContrastRatio = SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
                fallback = defaultContentColor,
            )
        val borderColor =
            SimColorResolver.ensureContrast(
                foreground = rawTint,
                background = surfaceColor,
                minContrastRatio = SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
                fallback = defaultBorderColor,
            )
        return ComposeSimChipColors(
            borderColor = borderColor,
            contentColor = contentColor,
        )
    }

    internal fun contrastRatio(
        first: Color,
        second: Color,
    ): Float = SimColorResolver.contrastRatio(first, second)
}
