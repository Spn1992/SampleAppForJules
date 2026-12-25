package com.mysmsapp.privatesms

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController

internal const val COMPOSE_EXIT_CONFIRMATION_KEY = "compose_exit_confirmation"

/**
 * Propagates a non-blank send or schedule confirmation message from Compose back to the
 * immediate returning destination's [androidx.lifecycle.SavedStateHandle] before popping the
 * back stack, falling back to Inbox only when no previous entry is available.
 */
internal fun deliverComposeExitConfirmation(
    navController: NavController,
    confirmationMessage: String,
) {
    val trimmed = confirmationMessage.trim()
    if (trimmed.isEmpty()) return
    val targetEntry =
        navController.previousBackStackEntry
            ?: runCatching { navController.getBackStackEntry<AppRoutes.Inbox>() }.getOrNull()
    targetEntry?.savedStateHandle?.set(COMPOSE_EXIT_CONFIRMATION_KEY, trimmed)
}

/**
 * Consumes a pending Compose exit confirmation stored on [backStackEntry] and forwards it
 * once to [onConfirmation], clearing the saved-state entry so it is not replayed.
 */
@Composable
internal fun ConsumeComposeExitConfirmationEffect(
    backStackEntry: NavBackStackEntry,
    onConfirmation: (String) -> Unit,
) {
    val pendingConfirmation by
        backStackEntry.savedStateHandle
            .getStateFlow<String?>(COMPOSE_EXIT_CONFIRMATION_KEY, null)
            .collectAsStateWithLifecycle()

    LaunchedEffect(pendingConfirmation) {
        val message = pendingConfirmation?.takeIf { it.isNotBlank() } ?: return@LaunchedEffect
        onConfirmation(message)
        backStackEntry.savedStateHandle.remove<String>(COMPOSE_EXIT_CONFIRMATION_KEY)
    }
}
