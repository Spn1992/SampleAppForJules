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
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mysmsapp.privatesms.core.designsystem.R
import kotlinx.coroutines.CancellationException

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
    private val evaluateCanPost: () -> Boolean,
    private val launchPermissionRequest: ((Boolean) -> Unit) -> Unit,
    private val launchSettings: () -> Unit,
) {
    var canPostNotifications: Boolean by mutableStateOf(initialCanPostNotifications)
        private set

    fun refresh(): Boolean {
        val allowed = evaluateCanPost()
        canPostNotifications = allowed
        return allowed
    }

    fun requestPermission(onResult: (granted: Boolean) -> Unit) {
        if (refresh()) {
            onResult(true)
            return
        }
        launchPermissionRequest { granted ->
            val effectiveGranted = granted || evaluateCanPost()
            canPostNotifications = effectiveGranted
            onResult(effectiveGranted)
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
): NotificationPermissionGuardState {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val latestOnRequestPermission by rememberUpdatedState(onRequestPermission)
    val latestOnOpenSettings by rememberUpdatedState(onOpenSettings)
    val latestOnPermissionRefreshed by rememberUpdatedState(onPermissionRefreshed)
    val pendingCallback = remember { mutableStateOf<((Boolean) -> Unit)?>(null) }

    val permissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val effectiveGranted = granted && NotificationPermissionGuard.areNotificationsEnabled(context)
            val callback = pendingCallback.value
            pendingCallback.value = null
            callback?.invoke(effectiveGranted)
        }

    val guardState =
        remember(context, permissionLauncher) {
            NotificationPermissionGuardState(
                initialCanPostNotifications = NotificationPermissionGuard.canPostNotifications(context),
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

    DisposableEffect(lifecycleOwner, guardState) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    val allowed = guardState.refresh()
                    latestOnPermissionRefreshed?.invoke(allowed)
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    return guardState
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
