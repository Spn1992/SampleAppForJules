package com.mysmsapp.privatesms.feature.backup

import javax.inject.Qualifier

/**
 * Hilt qualifier isolating the TLS-only OkHttpClient used exclusively for optional
 * encrypted Google Drive backup sync in the `standard` product flavor.
 */
@Qualifier
@Retention(AnnotationRetention.BINARY)
annotation class DriveBackupHttpClient
