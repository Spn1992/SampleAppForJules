package com.mysmsapp.privatesms

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import com.mysmsapp.privatesms.feature.compose.ComposeSendCompletion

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
 * Propagates a non-blank send confirmation message onto the currently active destination's
 * [androidx.lifecycle.SavedStateHandle] (for example, a newly opened [AppRoutes.Conversation]
 * entry) so [ConsumeComposeExitConfirmationEffect] displays it inside the thread.
 */
internal fun deliverComposeExitConfirmationToCurrentEntry(
    navController: NavController,
    confirmationMessage: String,
) {
    val trimmed = confirmationMessage.trim()
    if (trimmed.isEmpty()) return
    val targetEntry =
        navController.currentBackStackEntry
            ?: runCatching { navController.getBackStackEntry<AppRoutes.Conversation>() }.getOrNull()
    targetEntry?.savedStateHandle?.set(COMPOSE_EXIT_CONFIRMATION_KEY, trimmed)
}

/**
 * Routes a completed immediate Compose send:
 * - Single-recipient non-vaulted sends with a resolved thread ID replace [ComposeDestination]
 *   with [AppRoutes.Conversation] (`popUpTo<ComposeDestination> { inclusive = true }`) and
 *   deliver the confirmation message to the opened conversation's [androidx.lifecycle.SavedStateHandle].
 * - Multi-recipient sends, vaulted targets, and unresolved threads preserve the existing
 *   [deliverComposeExitConfirmation] + [NavController.popBackStack] flow.
 */
internal fun handleComposeSendCompletion(
    navController: NavController,
    completion: ComposeSendCompletion,
) {
    val senderAddress = completion.singleRecipientAddress
    val threadId = completion.threadId
    if (completion.canOpenConversationThread && senderAddress != null && threadId != null) {
        navController.navigate(
            AppRoutes.conversationRoute(
                senderAddress = senderAddress,
                threadId = threadId,
            ),
        ) {
            popUpTo<ComposeDestination> { inclusive = true }
        }
        deliverComposeExitConfirmationToCurrentEntry(
            navController = navController,
            confirmationMessage = completion.confirmationMessage,
        )
    } else {
        deliverComposeExitConfirmation(
            navController = navController,
            confirmationMessage = completion.confirmationMessage,
        )
        navController.popBackStack()
    }
}

/**
 * Opens an existing non-vaulted conversation directly from Compose (without sending or
 * delivering any send confirmation), popping [ComposeDestination] inclusively so Back
 * returns cleanly to the previous destination.
 */
internal fun openExistingConversationFromCompose(
    navController: NavController,
    senderAddress: String,
    threadId: Long,
) {
    val trimmedAddress = senderAddress.trim()
    if (trimmedAddress.isEmpty() || threadId <= 0L) return
    navController.navigate(
        AppRoutes.conversationRoute(
            senderAddress = trimmedAddress,
            threadId = threadId,
        ),
    ) {
        popUpTo<ComposeDestination> { inclusive = true }
    }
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
