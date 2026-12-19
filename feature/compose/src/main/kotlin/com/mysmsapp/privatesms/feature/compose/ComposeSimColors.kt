package com.mysmsapp.privatesms.feature.compose

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.telephony.SubscriptionManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlin.math.max
import kotlin.math.min

internal data class ComposeSimChipColors(
    val borderColor: Color,
    val contentColor: Color,
)

@Composable
internal fun rememberComposeSimChipColors(uiState: ComposeUiState): ComposeSimChipColors {
    val context = LocalContext.current
    val systemSimHighlightColors =
        remember(context, uiState.hasReadPhoneStatePermission, uiState.availableSims) {
            if (uiState.hasReadPhoneStatePermission && uiState.availableSims.isNotEmpty()) {
                ComposeSimHighlightColors.readSystemSimHighlightColors(context)
            } else {
                emptyMap()
            }
        }
    val selectedSimTintArgb =
        uiState.selectedSim?.subscriptionId?.let { subId ->
            uiState.simHighlightColors[subId]?.takeIf { it != 0 }
                ?: systemSimHighlightColors[subId]?.takeIf { it != 0 }
        }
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
 * state overrides or Android [SubscriptionManager] `iconTint` metadata, adjusting
 * foreground/border luminance when needed to maintain WCAG AA contrast and falling
 * back gracefully to default theme styling when no tint is set.
 */
internal object ComposeSimHighlightColors {
    private const val OPAQUE_ALPHA_MASK = 0xFF000000.toInt()
    private const val MIN_TEXT_CONTRAST_RATIO = 4.5f
    private const val MIN_BORDER_CONTRAST_RATIO = 3.0f
    private val CONTRAST_ADJUSTMENT_STEPS = floatArrayOf(0.2f, 0.4f, 0.6f, 0.8f, 0.92f)

    @SuppressLint("MissingPermission")
    fun readSystemSimHighlightColors(context: Context): Map<Int, Int> {
        val granted =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return emptyMap()
        val subscriptionManager =
            context.getSystemService(SubscriptionManager::class.java)
                ?: return emptyMap()
        return runCatching {
            subscriptionManager.activeSubscriptionInfoList
                .orEmpty()
                .mapNotNull { info ->
                    val tint = info.iconTint
                    if (tint != 0) info.subscriptionId to tint else null
                }.toMap()
        }.getOrDefault(emptyMap())
    }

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
            ensureContrast(
                foreground = rawTint,
                background = containerColor,
                minContrastRatio = MIN_TEXT_CONTRAST_RATIO,
                fallback = defaultContentColor,
            )
        val borderColor =
            ensureContrast(
                foreground = rawTint,
                background = surfaceColor,
                minContrastRatio = MIN_BORDER_CONTRAST_RATIO,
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
    ): Float {
        val firstLum = first.luminance()
        val secondLum = second.luminance()
        val lighter = max(firstLum, secondLum)
        val darker = min(firstLum, secondLum)
        return (lighter + 0.05f) / (darker + 0.05f)
    }

    private fun ensureContrast(
        foreground: Color,
        background: Color,
        minContrastRatio: Float,
        fallback: Color,
    ): Color {
        if (contrastRatio(foreground, background) >= minContrastRatio) {
            return foreground
        }
        val target = if (background.luminance() > 0.5f) Color.Black else Color.White
        for (fraction in CONTRAST_ADJUSTMENT_STEPS) {
            val candidate = lerp(foreground, target, fraction)
            if (contrastRatio(candidate, background) >= minContrastRatio) {
                return candidate
            }
        }
        return fallback
    }
}
