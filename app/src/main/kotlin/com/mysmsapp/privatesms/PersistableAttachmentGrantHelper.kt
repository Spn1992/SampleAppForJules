package com.mysmsapp.privatesms

import android.content.ContentResolver
import android.content.Intent
import androidx.core.net.toUri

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

internal fun stripForwardedUriGrantFlags(launch: Intent) {
    launch.clipData = null
    launch.flags =
        launch.flags and
        (Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION).inv()
}
