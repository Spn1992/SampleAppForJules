package com.mysmsapp.privatesms

import android.content.ContentResolver
import android.content.Intent
import androidx.core.net.toUri
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal fun shouldTakePersistableReadGrants(
    source: Intent?,
    attachmentUris: List<String>,
): Boolean {
    if (source == null || attachmentUris.isEmpty()) return false
    return (source.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0 &&
        (source.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
}

internal fun takePersistableReadGrants(
    contentResolver: ContentResolver,
    attachmentUris: List<String>,
) {
    for (rawUri in attachmentUris) {
        runCatching {
            contentResolver.takePersistableUriPermission(
                rawUri.toUri(),
                Intent.FLAG_GRANT_READ_URI_PERMISSION,
            )
        }
    }
}

internal fun launchPersistableReadGrants(
    scope: CoroutineScope,
    dispatcher: CoroutineDispatcher,
    contentResolver: ContentResolver,
    source: Intent?,
    attachmentUris: List<String>,
): Job? {
    if (!shouldTakePersistableReadGrants(source, attachmentUris)) return null
    val urisToPersist = attachmentUris.toList()
    return scope.launch(dispatcher) {
        takePersistableReadGrants(
            contentResolver = contentResolver,
            attachmentUris = urisToPersist,
        )
    }
}

internal fun stripForwardedUriGrantFlags(launch: Intent) {
    launch.clipData = null
    launch.flags =
        launch.flags and
        (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION).inv()
}
