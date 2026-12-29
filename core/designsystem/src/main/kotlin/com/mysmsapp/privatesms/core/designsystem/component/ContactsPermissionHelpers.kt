package com.mysmsapp.privatesms.core.designsystem.component

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect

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
    val latestActivity by rememberUpdatedState(LocalActivity.current)
    var hasRequestedContactsOnce by rememberSaveable { mutableStateOf(false) }
    val latestIsPermanentlyDenied by rememberUpdatedState(isPermanentlyDenied)
    val latestOnPermissionResult by rememberUpdatedState(onPermissionResult)
    val latestOnResumeRefresh by rememberUpdatedState(onResumeRefresh)

    val contactsPermissionLauncher =
        rememberLauncherForActivityResult(
            contract = ActivityResultContracts.RequestPermission(),
        ) { granted ->
            val permanentlyDenied =
                !granted &&
                    isContactsPermissionRationaleBlocked(
                        activity = latestActivity,
                        hasRequestedOnce = hasRequestedContactsOnce,
                    )
            latestOnPermissionResult(granted, permanentlyDenied)
        }

    LifecycleResumeEffect(Unit) {
        latestOnResumeRefresh()
        onPauseOrDispose { }
    }

    return remember(context, contactsPermissionLauncher) {
        {
            val shouldOpenSettings =
                latestIsPermanentlyDenied ||
                    isContactsPermissionRationaleBlocked(
                        activity = latestActivity,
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
