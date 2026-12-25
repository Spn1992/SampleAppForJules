package com.mysmsapp.privatesms.core.designsystem.component

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mysmsapp.privatesms.core.designsystem.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

object NotificationPermissionGuardTestTags {
    const val BLOCKED_BANNER = "notification_permission_blocked_banner"
    const val OPEN_SETTINGS_BUTTON = "notification_permission_open_settings_button"
}

object NotificationPermissionGuard {
    fun canPostNotifications(context: Context): Boolean {
        val hasRuntimePermission =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS,
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        return hasRuntimePermission && areNotificationsEnabled(context)
    }

    fun areNotificationsEnabled(context: Context): Boolean =
        runCatching {
            NotificationManagerCompat.from(context).areNotificationsEnabled()
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            true
        }

    fun openNotificationSettings(context: Context): Boolean {
        val notificationIntent =
            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        val launched =
            runCatching {
                context.startActivity(notificationIntent)
                true
            }.getOrElse { throwable ->
                if (throwable is CancellationException) throw throwable
                false
            }
        if (launched) return true

        val appDetailsIntent =
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                if (context !is Activity) {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
        return runCatching {
            context.startActivity(appDetailsIntent)
            true
        }.getOrElse { throwable ->
            if (throwable is CancellationException) throw throwable
            false
        }
    }
}

@Stable
class NotificationPermissionGuardState internal constructor(
    initialCanPostNotifications: Boolean,
    private val coroutineScope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher,
    private val evaluateCanPost: () -> Boolean,
    private val launchPermissionRequest: ((Boolean) -> Unit) -> Unit,
    private val launchSettings: () -> Unit,
) {
    var canPostNotifications: Boolean by mutableStateOf(initialCanPostNotifications)
        private set

    private var pendingChecksCount: Int by mutableIntStateOf(0)
    internal val hasPendingChecks: Boolean
        get() = pendingChecksCount > 0

    private var refreshJob: Job? = null
    private var requestJob: Job? = null
    private var permissionResultJob: Job? = null

    private suspend fun evaluateOnIo(): Boolean = runIoCheck(evaluateCanPost)

    internal suspend fun runIoCheck(check: () -> Boolean): Boolean {
        pendingChecksCount++
        return try {
            withContext(ioDispatcher) { check() }
        } finally {
            pendingChecksCount--
        }
    }

    fun refresh(onRefreshed: ((Boolean) -> Unit)? = null) {
        refreshJob?.cancel()
        refreshJob =
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val allowed = evaluateOnIo()
                canPostNotifications = allowed
                onRefreshed?.invoke(allowed)
            }
    }

    internal fun cancelInFlightRefresh() {
        refreshJob?.cancel()
        refreshJob = null
    }

    fun requestPermission(onResult: (granted: Boolean) -> Unit) {
        requestJob?.cancel()
        requestJob =
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val allowed = evaluateOnIo()
                canPostNotifications = allowed
                if (allowed) {
                    onResult(true)
                    return@launch
                }
                launchPermissionRequest { granted ->
                    permissionResultJob?.cancel()
                    permissionResultJob =
                        coroutineScope.launch(Dispatchers.Main.immediate) {
                            val effectiveGranted =
                                if (granted) {
                                    true
                                } else {
                                    evaluateOnIo()
                                }
                            canPostNotifications = effectiveGranted
                            onResult(effectiveGranted)
                        }
                }
            }
    }

    fun openSettings() {
        launchSettings()
    }
}

@Composable
fun rememberNotificationPermissionGuard(
    onRequestPermission: (((Boolean) -> Unit) -> Unit)? = null,
    onOpenSettings: (() -> Unit)? = null,
    onPermissionRefreshed: ((Boolean) -> Unit)? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): NotificationPermissionGuardState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val coroutineScope = rememberCoroutineScope()
    val latestOnRequestPermission by rememberUpdatedState(onRequestPermission)
    val latestOnOpenSettings by rememberUpdatedState(onOpenSettings)
    val latestOnPermissionRefreshed by rememberUpdatedState(onPermissionRefreshed)
    val latestIoDispatcher by rememberUpdatedState(ioDispatcher)
    val pendingCallback = remember { mutableStateOf<((Boolean) -> Unit)?>(null) }
    val guardStateRef = remember { AtomicReference<NotificationPermissionGuardState?>(null) }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val callback = pendingCallback.value
            pendingCallback.value = null
            if (callback == null) return@rememberLauncherForActivityResult
            coroutineScope.launch(Dispatchers.Main.immediate) {
                val effectiveGranted =
                    if (granted) {
                        val activeGuard = guardStateRef.get()
                        if (activeGuard != null) {
                            activeGuard.runIoCheck {
                                NotificationPermissionGuard.areNotificationsEnabled(context)
                            }
                        } else {
                            withContext(latestIoDispatcher) {
                                NotificationPermissionGuard.areNotificationsEnabled(context)
                            }
                        }
                    } else {
                        false
                    }
                callback(effectiveGranted)
            }
        }

    val guardState =
        remember(context, permissionLauncher, coroutineScope, ioDispatcher) {
            NotificationPermissionGuardState(
                initialCanPostNotifications = true,
                coroutineScope = coroutineScope,
                ioDispatcher = ioDispatcher,
                evaluateCanPost = { NotificationPermissionGuard.canPostNotifications(context) },
                launchPermissionRequest = { callback ->
                    val override = latestOnRequestPermission
                    when {
                        override != null -> override(callback)
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> {
                            pendingCallback.value = callback
                            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        }
                        else -> callback(false)
                    }
                },
                launchSettings = {
                    val override = latestOnOpenSettings
                    if (override != null) {
                        override()
                    } else {
                        NotificationPermissionGuard.openNotificationSettings(context)
                    }
                },
            )
        }
    guardStateRef.set(guardState)

    LaunchedEffect(guardState) {
        snapshotFlow { guardState.hasPendingChecks }
            .collectLatest { hasPending ->
                if (hasPending) {
                    while (guardState.hasPendingChecks) {
                        withFrameNanos { }
                    }
                }
            }
    }

    NotificationPermissionLifecycleRefreshEffect(
        lifecycleOwner = lifecycleOwner,
        guardState = guardState,
        onPermissionRefreshed = { allowed -> latestOnPermissionRefreshed?.invoke(allowed) },
    )

    return guardState
}

@Composable
private fun NotificationPermissionLifecycleRefreshEffect(
    lifecycleOwner: LifecycleOwner,
    guardState: NotificationPermissionGuardState,
    onPermissionRefreshed: (Boolean) -> Unit,
) {
    val latestOnPermissionRefreshed by rememberUpdatedState(onPermissionRefreshed)
    DisposableEffect(lifecycleOwner, guardState) {
        var hasTriggeredInitialRefresh = false
        var hasPausedSinceLastRefresh = false
        val observer =
            LifecycleEventObserver { _, event ->
                when (event) {
                    Lifecycle.Event.ON_PAUSE -> {
                        hasPausedSinceLastRefresh = true
                    }
                    Lifecycle.Event.ON_RESUME -> {
                        if (!hasTriggeredInitialRefresh || hasPausedSinceLastRefresh) {
                            hasTriggeredInitialRefresh = true
                            hasPausedSinceLastRefresh = false
                            guardState.refresh { allowed ->
                                latestOnPermissionRefreshed(allowed)
                            }
                        }
                    }
                    else -> Unit
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        if (!hasTriggeredInitialRefresh) {
            hasTriggeredInitialRefresh = true
            guardState.refresh { allowed ->
                latestOnPermissionRefreshed(allowed)
            }
        }
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            guardState.cancelInFlightRefresh()
        }
    }
}

@Composable
fun NotificationPermissionBlockedBanner(
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    message: String = stringResource(R.string.notification_permission_blocked_default),
    actionLabel: String = stringResource(R.string.notification_permission_open_settings),
    bannerTestTag: String = NotificationPermissionGuardTestTags.BLOCKED_BANNER,
    settingsButtonTestTag: String = NotificationPermissionGuardTestTags.OPEN_SETTINGS_BUTTON,
) {
    val containerColor = MaterialTheme.colorScheme.tertiaryContainer
    val contentColor = MaterialTheme.colorScheme.onTertiaryContainer

    Surface(
        shape = MaterialTheme.shapes.medium,
        color = containerColor,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics { liveRegion = LiveRegionMode.Polite }
                .testTag(bannerTestTag),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 16.dp, end = 12.dp, top = 14.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = contentColor,
                    modifier =
                        Modifier
                            .padding(top = 1.dp)
                            .size(22.dp),
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = contentColor,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                TextButton(
                    onClick = onOpenSettings,
                    colors = ButtonDefaults.textButtonColors(contentColor = contentColor),
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(settingsButtonTestTag),
                ) {
                    Text(
                        text = actionLabel,
                        style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    )
                }
            }
        }
    }
}
