package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.ui.platform.AccessibilityManager

private const val ACCESSIBLE_ACTION_SNACKBAR_BASE_TIMEOUT_MS: Long = 10_000L

/**
 * Resolves the [SnackbarDuration] for an actionable snackbar based on the OS-recommended
 * accessibility timeout.
 *
 * Returns [SnackbarDuration.Indefinite] when [recommendedTimeoutMillis] exceeds the 10-second
 * base timeout so assistive-technology users can turn off or extend time limits per WCAG 2.2
 * SC 2.2.1 Timing Adjustable (Level A, Techniques G198 & G180), and [SnackbarDuration.Long]
 * otherwise.
 */
fun resolveAccessibleActionSnackbarDuration(recommendedTimeoutMillis: Long?): SnackbarDuration =
    if (recommendedTimeoutMillis != null && recommendedTimeoutMillis > ACCESSIBLE_ACTION_SNACKBAR_BASE_TIMEOUT_MS) {
        SnackbarDuration.Indefinite
    } else {
        SnackbarDuration.Long
    }

/**
 * Displays a snackbar with WCAG 2.2 SC 2.2.1 adjustable timing and an explicit manual dismiss
 * action (`withDismissAction = true`).
 *
 * Queries [AccessibilityManager.calculateRecommendedTimeoutMillis] using a 10-second base
 * timeout and switches to [SnackbarDuration.Indefinite] whenever the user's accessibility
 * timeout preference extends past 10 seconds.
 */
suspend fun showAccessibleActionSnackbar(
    snackbarHostState: SnackbarHostState,
    accessibilityManager: AccessibilityManager?,
    message: String,
    actionLabel: String? = null,
): SnackbarResult {
    val recommendedTimeoutMillis =
        accessibilityManager?.calculateRecommendedTimeoutMillis(
            originalTimeoutMillis = ACCESSIBLE_ACTION_SNACKBAR_BASE_TIMEOUT_MS,
            containsIcons = false,
            containsText = true,
            containsControls = actionLabel != null,
        )
    val duration = resolveAccessibleActionSnackbarDuration(recommendedTimeoutMillis)
    return snackbarHostState.showSnackbar(
        message = message,
        actionLabel = actionLabel,
        withDismissAction = true,
        duration = duration,
    )
}
