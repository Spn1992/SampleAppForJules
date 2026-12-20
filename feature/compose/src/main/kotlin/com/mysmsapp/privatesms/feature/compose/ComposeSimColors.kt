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
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import kotlinx.coroutines.CancellationException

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

    @SuppressLint("MissingPermission")
    fun readSystemSimHighlightColors(context: Context): Map<Int, Int> {
        val granted =
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.READ_PHONE_STATE,
            ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return emptyMap()
        return runCatching {
            val subscriptionManager =
                context.getSystemService(SubscriptionManager::class.java)
                    ?: return emptyMap()
            subscriptionManager.activeSubscriptionInfoList
                .orEmpty()
                .mapNotNull { info ->
                    val subId = info.subscriptionId
                    val tint = info.iconTint
                    if (subId >= 0 && tint != 0) subId to tint else null
                }.toMap()
        }.onFailure { error ->
            if (error is CancellationException) throw error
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
