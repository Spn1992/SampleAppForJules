package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.ui.sanitizeBackupErrorMessage
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveC3BackupErrorCopyTest {
    @Test
    fun sanitizeBackupErrorMessage_replacesTechnicalJargonWithFallback() {
        val fallback = "Backup could not be completed. Please try again."

        assertEquals(fallback, sanitizeBackupErrorMessage(null, fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("   ", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("javax.crypto.AEADBadTagException: bad tag", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("java.io.IOException: EACCES", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("Google Drive authorization failed (HTTP 500).", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("OAuth invalid_grant during PKCE exchange", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("SQLiteDiskIOException", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("Missing persisted read/write SAF permission for selected folder", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("Unable to resolve SAF tree root", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("DocumentsProvider refused to create sms-backup.psmsbak", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("Failed to open output stream for archive", fallback))
        assertEquals(fallback, sanitizeBackupErrorMessage("Sidecar blob not found in blobs/ directory", fallback))
    }

    @Test
    fun sanitizeBackupErrorMessage_preservesPlainHumanReadableMessage() {
        val fallback = "Backup could not be completed. Please try again."
        val plain = "Selected folder is read-only. Please choose another folder."
        val plainWithSafeWord = "Cloud attachments were kept safely in your backup folder."

        assertEquals(plain, sanitizeBackupErrorMessage(plain, fallback))
        assertEquals(plainWithSafeWord, sanitizeBackupErrorMessage(plainWithSafeWord, fallback))
    }

    @Test
    fun driveOAuthClient_usesPlainLanguageForInvalidRedirectAndOfflineFlavor() =
        runTest {
            val invalidUri =
                NoOpDriveOAuthClient.parseRedirectUri(
                    redirectUriString = ":::not a uri:::",
                    expectedState = "expected",
                ) as DriveOAuthRedirectResult.Failed
            assertFalse(invalidUri.message.contains("OAuth", ignoreCase = true))
            assertFalse(invalidUri.message.contains("URI", ignoreCase = false))

            val stateMismatch =
                NoOpDriveOAuthClient.parseRedirectUri(
                    redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?state=wrong&code=abc",
                    expectedState = "expected",
                ) as DriveOAuthRedirectResult.Failed
            assertFalse(stateMismatch.message.contains("OAuth", ignoreCase = true))

            val unknownError =
                NoOpDriveOAuthClient.parseRedirectUri(
                    redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?state=expected&error=server_error",
                    expectedState = "expected",
                ) as DriveOAuthRedirectResult.Failed
            assertFalse(unknownError.message.contains("server_error", ignoreCase = true))

            val offlineExchange =
                NoOpDriveOAuthClient.exchangeAuthorizationCode(
                    code = "code",
                    codeVerifier = "verifier",
                    redirectUri = "com.mysmsapp.privatesms:/oauth2redirect",
                ) as DriveOAuthResult.Failed
            assertFalse(offlineExchange.message.contains("flavor", ignoreCase = true))
            assertFalse(offlineExchange.message.contains("OAuth", ignoreCase = true))
            assertTrue(offlineExchange.message.contains("offline", ignoreCase = true))

            val unsupported =
                runCatching {
                    NoOpDriveOAuthClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
                }.exceptionOrNull()
            assertTrue(unsupported?.message.orEmpty().contains("offline", ignoreCase = true))
        }
}
