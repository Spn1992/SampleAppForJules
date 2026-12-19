package com.mysmsapp.privatesms.core.designsystem.component

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner

tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> {
            val base = baseContext
            if (base == null || base === this) {
                null
            } else {
                base.findActivity()
            }
        }
        else -> null
    }

fun Context.openAppDetailsSettings() {
    runCatching {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }
}

@Composable
fun rememberContactsPermissionState(
    isPermanentlyDenied: Boolean,
    onPermissionResult: (granted: Boolean, permanentlyDenied: Boolean) -> Unit,
    onResumeRefresh: () -> Unit,
): () -> Unit {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasRequestedContactsOnce by rememberSaveable { mutableStateOf(false) }
    val latestIsPermanentlyDenied by rememberUpdatedState(isPermanentlyDenied)
    val latestOnPermissionResult by rememberUpdatedState(onPermissionResult)
    val latestOnResumeRefresh by rememberUpdatedState(onResumeRefresh)

    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val activity = context.findActivity()
            val permanentlyDenied =
                !granted &&
                    isContactsPermissionRationaleBlocked(
                        activity = activity,
                        hasRequestedOnce = hasRequestedContactsOnce,
                    )
            latestOnPermissionResult(granted, permanentlyDenied)
        }

    DisposableEffect(lifecycleOwner) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    latestOnResumeRefresh()
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    return remember(context, contactsPermissionLauncher) {
        {
            val activity = context.findActivity()
            val shouldOpenSettings =
                latestIsPermanentlyDenied ||
                    isContactsPermissionRationaleBlocked(
                        activity = activity,
                        hasRequestedOnce = hasRequestedContactsOnce,
                    )
            if (shouldOpenSettings) {
                context.openAppDetailsSettings()
            } else {
                hasRequestedContactsOnce = true
                contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS)
            }
        }
    }
}

private fun isContactsPermissionRationaleBlocked(
    activity: Activity?,
    hasRequestedOnce: Boolean,
): Boolean =
    hasRequestedOnce &&
        activity != null &&
        !ActivityCompat.shouldShowRequestPermissionRationale(
            activity,
            Manifest.permission.READ_CONTACTS,
        )
