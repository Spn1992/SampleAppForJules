package com.mysmsapp.privatesms

import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.AccessibilityManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mysmsapp.privatesms.core.designsystem.component.showAccessibleActionSnackbar
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.settings.LostDefaultSmsBanner
import dagger.Lazy
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicBoolean

internal object ConversationHostChromeTestTags {
    const val TRASH_UNDO_SNACKBAR_HOST = "conversation_trash_undo_snackbar_host"
}

internal data class TrashUndoMessages(
    val movedToRecycleBin: String,
    val undoAction: String,
    val restoreFailed: String,
    val retryAction: String,
)

internal fun Context.trashUndoMessages(): TrashUndoMessages =
    TrashUndoMessages(
        movedToRecycleBin = getString(R.string.inbox_feedback_moved_to_recycle_bin),
        undoAction = getString(R.string.action_undo),
        restoreFailed = getString(R.string.inbox_feedback_restore_failed),
        retryAction = getString(R.string.action_retry),
    )

internal enum class TrashUndoDismissMode {
    /**
     * Dismisses the conversation screen immediately before showing the undo snackbar (used by
     * [MainActivity], which pops back to the Inbox and displays the snackbar on the Inbox host).
     */
    DISMISS_IMMEDIATELY,

    /**
     * Keeps the conversation screen open while the undo snackbar is visible, and only invokes
     * `onDismissHost` when the snackbar dismisses without Undo (used by
     * [BubbleConversationActivity]).
     */
    DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO,
}

/**
 * Shared coordinator for displaying the `Moved to Recycle Bin` undo snackbar, restoring trashed
 * message IDs on `Undo` (with `Retry` fallback if restore fails), preventing duplicate Bubble trash
 * transitions while an undo snackbar is active, and parameterizing post-trash host dismissal.
 */
@Suppress("LongParameterList")
internal class TrashUndoCoordinator(
    private val snackbarHostState: SnackbarHostState,
    private val scope: CoroutineScope,
    private val messages: TrashUndoMessages,
    private val restoreTrashedMetaIds: suspend (List<Long>) -> Boolean,
    private val dismissMode: TrashUndoDismissMode = TrashUndoDismissMode.DISMISS_IMMEDIATELY,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val accessibilityManager: AccessibilityManager? = null,
) {
    private val isTrashFlowActive = AtomicBoolean(false)

    fun showTrashUndoSnackbar(
        movedIds: List<Long>,
        onRestored: () -> Unit = {},
    ) {
        scope.launch {
            showSnackbarAndHandleUndo(
                movedIds = movedIds,
                onRestored = onRestored,
            )
        }
    }

    /**
     * Runs [transitionToTrash] on [ioDispatcher], displays the Trash undo snackbar, and handles
     * host dismissal according to [dismissMode].
     *
     * Returns `false` if a Trash transition or undo snackbar is already active in
     * [TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO] mode.
     */
    fun moveConversationToTrash(
        transitionToTrash: suspend () -> List<Long>,
        onRestored: () -> Unit = {},
        onDismissHost: () -> Unit = {},
    ): Boolean {
        if (dismissMode == TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO &&
            !isTrashFlowActive.compareAndSet(false, true)
        ) {
            return false
        }
        scope.launch {
            try {
                val movedIds = withContext(ioDispatcher) { transitionToTrash() }
                if (dismissMode == TrashUndoDismissMode.DISMISS_IMMEDIATELY) {
                    onDismissHost()
                    showSnackbarAndHandleUndo(movedIds = movedIds, onRestored = onRestored)
                } else {
                    val undoPerformed = showSnackbarAndHandleUndo(movedIds = movedIds, onRestored = onRestored)
                    if (!undoPerformed) {
                        onDismissHost()
                    }
                }
            } finally {
                if (dismissMode == TrashUndoDismissMode.DISMISS_AFTER_SNACKBAR_WITHOUT_UNDO) {
                    isTrashFlowActive.set(false)
                }
            }
        }
        return true
    }

    private suspend fun showSnackbarAndHandleUndo(
        movedIds: List<Long>,
        onRestored: () -> Unit,
    ): Boolean {
        snackbarHostState.currentSnackbarData?.dismiss()
        val result =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = messages.movedToRecycleBin,
                actionLabel = if (movedIds.isNotEmpty()) messages.undoAction else null,
            )
        if (result != SnackbarResult.ActionPerformed || movedIds.isEmpty()) {
            return false
        }
        val restored = attemptRestore(movedIds)
        if (restored) {
            onRestored()
            return true
        }
        val retryResult =
            showAccessibleActionSnackbar(
                snackbarHostState = snackbarHostState,
                accessibilityManager = accessibilityManager,
                message = messages.restoreFailed,
                actionLabel = messages.retryAction,
            )
        if (retryResult == SnackbarResult.ActionPerformed) {
            val retryRestored = attemptRestore(movedIds)
            if (retryRestored) {
                onRestored()
            }
        }
        return true
    }

    private suspend fun attemptRestore(movedIds: List<Long>): Boolean =
        withContext(ioDispatcher) {
            runCatchingNonCancellation {
                restoreTrashedMetaIds(movedIds)
            }.getOrDefault(false)
        }
}

/**
 * Shared Compose host wrapping conversation content for both [MainActivity] and
 * [BubbleConversationActivity] (following the shared host pattern in `AppSecurityHosts.kt`).
 *
 * Observes `ON_RESUME` to refresh default SMS role status, synchronize [BackgroundInboxSorter],
 * and invoke [onRefreshConversationRoleState]; renders [LostDefaultSmsBanner] above [content]
 * whenever default SMS role is not held; and optionally overlays a [SnackbarHost] when
 * [snackbarHostState] is provided.
 */
@Composable
@Suppress("LongParameterList")
internal fun ConversationHostChrome(
    appName: String,
    isConversationSmsRoleHeld: Boolean,
    smsRoleController: SmsRoleController,
    backgroundInboxSorter: BackgroundInboxSorter,
    onRefreshConversationRoleState: () -> Unit,
    onRequestDefaultSmsRole: () -> Unit,
    modifier: Modifier = Modifier,
    hostIsSmsRoleHeld: Boolean? = null,
    roleRefreshTrigger: Int = 0,
    onRoleStateRefreshed: ((isRoleHeld: Boolean) -> Unit)? = null,
    snackbarHostState: SnackbarHostState? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    content: @Composable () -> Unit,
) {
    val ownsRoleRefresh = hostIsSmsRoleHeld == null
    var localIsRoleHeld by remember(smsRoleController) { mutableStateOf(true) }

    ConversationHostRoleRefreshEffects(
        ownsRoleRefresh = ownsRoleRefresh,
        hostIsSmsRoleHeld = hostIsSmsRoleHeld,
        roleRefreshTrigger = roleRefreshTrigger,
        smsRoleController = smsRoleController,
        backgroundInboxSorter = backgroundInboxSorter,
        ioDispatcher = ioDispatcher,
        onLocalRoleUpdated = { currentlyHeld -> localIsRoleHeld = currentlyHeld },
        onRoleStateRefreshed = onRoleStateRefreshed,
        onRefreshConversationRoleState = onRefreshConversationRoleState,
    )

    val effectiveRoleHeld = hostIsSmsRoleHeld ?: localIsRoleHeld
    val showLostRoleBanner = !effectiveRoleHeld || !isConversationSmsRoleHeld

    Box(modifier = modifier.fillMaxSize()) {
        Column(modifier = Modifier.fillMaxSize()) {
            if (showLostRoleBanner) {
                LostDefaultSmsBanner(
                    appName = appName,
                    onRestoreClick = onRequestDefaultSmsRole,
                    modifier =
                        Modifier
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                )
            }
            Box(
                modifier =
                    Modifier
                        .weight(1f)
                        .fillMaxWidth(),
            ) {
                content()
            }
        }
        if (snackbarHostState != null) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .imePadding()
                        .testTag(ConversationHostChromeTestTags.TRASH_UNDO_SNACKBAR_HOST),
            )
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun ConversationHostRoleRefreshEffects(
    ownsRoleRefresh: Boolean,
    hostIsSmsRoleHeld: Boolean?,
    roleRefreshTrigger: Int,
    smsRoleController: SmsRoleController,
    backgroundInboxSorter: BackgroundInboxSorter,
    ioDispatcher: CoroutineDispatcher,
    onLocalRoleUpdated: (Boolean) -> Unit,
    onRoleStateRefreshed: ((isRoleHeld: Boolean) -> Unit)?,
    onRefreshConversationRoleState: () -> Unit,
) {
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val roleRefreshCoordinator =
        remember(coroutineScope, ioDispatcher) {
            AsyncRoleRefreshCoordinator(
                scope = coroutineScope,
                ioDispatcher = ioDispatcher,
            )
        }
    val currentOnLocalRoleUpdated by rememberUpdatedState(onLocalRoleUpdated)
    val currentOnRefreshConversationRoleState by rememberUpdatedState(onRefreshConversationRoleState)
    val currentOnRoleStateRefreshed by rememberUpdatedState(onRoleStateRefreshed)

    fun triggerRefresh(syncSorter: Boolean) {
        if (!ownsRoleRefresh) {
            if (syncSorter) {
                currentOnRefreshConversationRoleState()
            }
            return
        }
        roleRefreshCoordinator.launchResumeRefresh(
            readRoleAndSync = {
                val currentlyHeld = smsRoleController.isSmsRoleHeld()
                if (syncSorter) {
                    backgroundInboxSorter.syncAuthorizationState()
                }
                currentlyHeld
            },
            onResultOnMain = { currentlyHeld ->
                currentOnLocalRoleUpdated(currentlyHeld)
                currentOnRoleStateRefreshed?.invoke(currentlyHeld)
                if (syncSorter) {
                    currentOnRefreshConversationRoleState()
                }
            },
        )
    }

    LaunchedEffect(ownsRoleRefresh, smsRoleController, lifecycleOwner, roleRefreshCoordinator) {
        if (ownsRoleRefresh && !lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            triggerRefresh(syncSorter = false)
        }
    }

    var previousHostRoleHeld by remember { mutableStateOf(hostIsSmsRoleHeld) }
    LaunchedEffect(hostIsSmsRoleHeld) {
        if (hostIsSmsRoleHeld != null && previousHostRoleHeld != hostIsSmsRoleHeld) {
            currentOnRefreshConversationRoleState()
        }
        previousHostRoleHeld = hostIsSmsRoleHeld
    }

    DisposableEffect(lifecycleOwner, smsRoleController, backgroundInboxSorter, ownsRoleRefresh, roleRefreshCoordinator) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    triggerRefresh(syncSorter = true)
                } else if (event == Lifecycle.Event.ON_PAUSE && ownsRoleRefresh) {
                    roleRefreshCoordinator.cancelResumeRefresh()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            roleRefreshCoordinator.cancelResumeRefresh()
        }
    }

    LaunchedEffect(roleRefreshTrigger, ownsRoleRefresh) {
        if (roleRefreshTrigger > 0) {
            triggerRefresh(syncSorter = true)
        }
    }
}

/**
 * Registers an inline default SMS role picker launcher for conversation hosts such as
 * [BubbleConversationActivity], delegating to [launchInlineDefaultSmsRolePicker] and refreshing
 * role and inbox state when the system picker returns.
 */
@Composable
@Suppress("LongParameterList")
internal fun rememberInlineDefaultSmsRoleRestoreAction(
    smsRoleController: SmsRoleController,
    defaultSmsRoleController: Lazy<DefaultSmsRoleController>,
    backgroundInboxSorter: BackgroundInboxSorter,
    onRefreshInbox: () -> Unit,
    onRolePickerReturned: (isRoleHeld: Boolean) -> Unit,
    onFallbackOpenSettings: () -> Unit,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): () -> Unit {
    val currentOnRefreshInbox by rememberUpdatedState(onRefreshInbox)
    val currentOnRolePickerReturned by rememberUpdatedState(onRolePickerReturned)
    val currentOnFallbackOpenSettings by rememberUpdatedState(onFallbackOpenSettings)
    val coroutineScope = rememberCoroutineScope()

    val roleLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.StartActivityForResult(),
        ) {
            coroutineScope.launch(ioDispatcher) {
                val currentlyHeld = smsRoleController.isSmsRoleHeld()
                backgroundInboxSorter.syncAuthorizationState()
                if (currentlyHeld) {
                    currentOnRefreshInbox()
                }
                withContext(Dispatchers.Main.immediate) {
                    currentOnRolePickerReturned(currentlyHeld)
                }
            }
        }

    return remember(smsRoleController, defaultSmsRoleController, roleLauncher) {
        {
            launchInlineDefaultSmsRolePicker(
                smsRoleController = smsRoleController,
                roleLauncher = roleLauncher,
                createFallbackPickerIntent = {
                    defaultSmsRoleController.get().createSwitchDefaultSmsAppSettingsIntent()
                },
                onFallbackOpenSettings = { currentOnFallbackOpenSettings() },
            )
        }
    }
}
