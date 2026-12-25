package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.security.DriveOAuthTokenSnapshot
import com.mysmsapp.privatesms.core.security.KeystoreBackupCredentialStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRequest
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthToken
import com.mysmsapp.privatesms.feature.backup.ui.DRIVE_TOKEN_REFRESH_SKEW_MS
import com.mysmsapp.privatesms.feature.backup.ui.DriveTokenResolution
import com.mysmsapp.privatesms.feature.backup.ui.hasUsableDriveToken
import com.mysmsapp.privatesms.feature.backup.ui.resolveValidDriveAccessToken
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupCredentialConcurrencyAndBatchReadTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createRepo(
        prefs: SharedPreferences,
        folderName: String,
    ): SharedPrefsBackupConfigRepository {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val key = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val credentialStore =
            KeystoreBackupCredentialStore(
                noBackupDir = tempFolder.newFolder(folderName),
                wrappingKeyProvider = { key },
            )
        return SharedPrefsBackupConfigRepository(
            context = app,
            prefs = prefs,
            credentialStore = credentialStore,
            registerErasureHook = false,
        )
    }

    @Test
    fun steadyStateReads_runLegacyMigrationCheckAtMostOnceAndNeverCommitPrefs() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val basePrefs = app.getSharedPreferences("steady_state_migration_test", Context.MODE_PRIVATE)
        basePrefs.edit().clear().commit()
        val countingPrefs = CountingSharedPreferences(basePrefs)
        val repo = createRepo(countingPrefs, "steady_state_creds")

        repo.updateDriveOAuthTokens(
            accessToken = "ya29.access",
            refreshToken = "1//refresh",
            expiresAtEpochMs = 2_000_000L,
        )
        repeat(20) {
            val tokens = repo.getDriveOAuthTokens()
            assertEquals("ya29.access", tokens.accessToken)
            assertEquals("1//refresh", tokens.refreshToken)
            assertEquals(2_000_000L, tokens.expiresAtEpochMs)
        }

        assertEquals(
            "Legacy migration check must run once when no legacy keys remain",
            1,
            countingPrefs.legacyPassphraseContainsCalls.get(),
        )
        assertEquals(
            "Steady-state reads must never call SharedPreferences.edit()",
            0,
            countingPrefs.editCalls.get(),
        )
    }

    @Test
    fun concurrentPassphraseAndRecoveryKeyGeneration_producesSingleConsistentSecret() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val basePrefs = app.getSharedPreferences("concurrent_secret_gen_test", Context.MODE_PRIVATE)
        basePrefs.edit().clear().commit()
        val repo = createRepo(basePrefs, "concurrent_gen_creds")

        val startGate = CountDownLatch(1)
        val executor = Executors.newFixedThreadPool(8)
        try {
            val passphraseFutures =
                List(8) {
                    executor.submit<String> {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        String(repo.getPassphraseChars())
                    }
                }
            val recoveryFutures =
                List(8) {
                    executor.submit<String> {
                        assertTrue(startGate.await(5, TimeUnit.SECONDS))
                        repo.getPrintableRecoveryKey()
                    }
                }
            startGate.countDown()
            val passphrases = passphraseFutures.map { it.get(5, TimeUnit.SECONDS) }.toSet()
            val recoveryKeys = recoveryFutures.map { it.get(5, TimeUnit.SECONDS) }.toSet()
            assertEquals("All threads must observe one generated passphrase", 1, passphrases.size)
            assertEquals("All threads must observe one generated recovery key", 1, recoveryKeys.size)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun clearAll_purgesCachedCredentialSnapshotImmediately() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val basePrefs = app.getSharedPreferences("clear_all_cache_test", Context.MODE_PRIVATE)
        basePrefs.edit().clear().commit()
        val repo = createRepo(basePrefs, "clear_all_creds")

        repo.updateDriveOAuthTokens("ya29.cached", "1//cached", 9_999_999L)
        assertEquals("ya29.cached", repo.getDriveOAuthTokens().accessToken)

        repo.clearAll()

        val cleared = repo.getDriveOAuthTokens()
        assertNull(cleared.accessToken)
        assertNull(cleared.refreshToken)
        assertNull(cleared.expiresAtEpochMs)
    }

    @Test
    fun hasUsableDriveToken_readsTokensInSingleBatchedCallAndPreservesExpirySkew() {
        val now = 1_000_000L
        val skew = 60_000L
        val spyRepo =
            SpyDriveTokenRepository(
                snapshot =
                    DriveOAuthTokenSnapshot(
                        accessToken = "ya29.valid",
                        refreshToken = null,
                        expiresAtEpochMs = now + skew + 1_000L,
                    ),
            )

        assertTrue(hasUsableDriveToken(spyRepo, nowEpochMs = now, expirySkewMs = skew))
        assertEquals(1, spyRepo.batchReadCalls.get())
        assertEquals(0, spyRepo.individualReadCalls.get())

        // Expired within skew without refresh token -> false, still 1 batched read
        spyRepo.snapshot =
            DriveOAuthTokenSnapshot(
                accessToken = "ya29.expiring",
                refreshToken = null,
                expiresAtEpochMs = now + skew,
            )
        assertFalse(hasUsableDriveToken(spyRepo, nowEpochMs = now, expirySkewMs = skew))
        assertEquals(2, spyRepo.batchReadCalls.get())
        assertEquals(0, spyRepo.individualReadCalls.get())

        // Expired access token with refresh token -> true
        spyRepo.snapshot =
            DriveOAuthTokenSnapshot(
                accessToken = "ya29.expired",
                refreshToken = "1//refresh",
                expiresAtEpochMs = now - 1_000L,
            )
        assertTrue(hasUsableDriveToken(spyRepo, nowEpochMs = now, expirySkewMs = skew))
        assertEquals(3, spyRepo.batchReadCalls.get())
        assertEquals(0, spyRepo.individualReadCalls.get())
    }

    @Test
    fun resolveValidDriveAccessToken_readsTokensInSingleBatchedCallAndPreservesScopeAndSkew() =
        runTest {
            val now = 2_000_000L
            val oauthClient = StubRefreshDriveOAuthClient()
            val matchingStatus =
                DriveSyncStatus(
                    enabled = true,
                    scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                    grantedScopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                )
            val spyRepo =
                SpyDriveTokenRepository(
                    snapshot =
                        DriveOAuthTokenSnapshot(
                            accessToken = "ya29.fresh",
                            refreshToken = "1//refresh",
                            expiresAtEpochMs = now + DRIVE_TOKEN_REFRESH_SKEW_MS + 5_000L,
                        ),
                )

            val valid = resolveValidDriveAccessToken(spyRepo, oauthClient, matchingStatus, now)
            assertTrue(valid is DriveTokenResolution.Valid)
            assertEquals("ya29.fresh", (valid as DriveTokenResolution.Valid).accessToken)
            assertEquals(1, spyRepo.batchReadCalls.get())
            assertEquals(0, spyRepo.individualReadCalls.get())

            // Expired within skew -> refreshes using token from the same single batched read
            spyRepo.snapshot =
                DriveOAuthTokenSnapshot(
                    accessToken = "ya29.stale",
                    refreshToken = "1//refresh",
                    expiresAtEpochMs = now + DRIVE_TOKEN_REFRESH_SKEW_MS,
                )
            val refreshed = resolveValidDriveAccessToken(spyRepo, oauthClient, matchingStatus, now)
            assertTrue(refreshed is DriveTokenResolution.Valid)
            assertEquals("ya29.refreshed", (refreshed as DriveTokenResolution.Valid).accessToken)
            assertEquals(2, spyRepo.batchReadCalls.get())
            assertEquals(0, spyRepo.individualReadCalls.get())

            // Scope mismatch fails fast before any token read
            val mismatchedStatus = matchingStatus.copy(scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val mismatch = resolveValidDriveAccessToken(spyRepo, oauthClient, mismatchedStatus, now)
            assertEquals(DriveTokenResolution.Failure(DriveOAuthErrorType.INSUFFICIENT_SCOPE), mismatch)
            assertEquals(2, spyRepo.batchReadCalls.get())
        }

    private class CountingSharedPreferences(
        private val delegate: SharedPreferences,
    ) : SharedPreferences by delegate {
        val legacyPassphraseContainsCalls = AtomicInteger(0)
        val editCalls = AtomicInteger(0)

        override fun contains(key: String?): Boolean {
            if (key == SharedPrefsBackupConfigRepository.KEY_DEFAULT_PASSPHRASE) {
                legacyPassphraseContainsCalls.incrementAndGet()
            }
            return delegate.contains(key)
        }

        override fun edit(): SharedPreferences.Editor {
            editCalls.incrementAndGet()
            return delegate.edit()
        }
    }

    private class SpyDriveTokenRepository(
        var snapshot: DriveOAuthTokenSnapshot,
    ) : BackupConfigRepository {
        val batchReadCalls = AtomicInteger(0)
        val individualReadCalls = AtomicInteger(0)
        private var status = DriveSyncStatus()

        override fun getDriveOAuthTokens(): DriveOAuthTokenSnapshot {
            batchReadCalls.incrementAndGet()
            return snapshot
        }

        override fun getDriveAccessToken(): String? {
            individualReadCalls.incrementAndGet()
            return snapshot.accessToken
        }

        override fun getDriveRefreshToken(): String? {
            individualReadCalls.incrementAndGet()
            return snapshot.refreshToken
        }

        override fun getDriveAccessTokenExpiresAtEpochMs(): Long? {
            individualReadCalls.incrementAndGet()
            return snapshot.expiresAtEpochMs
        }

        override fun updateDriveOAuthTokens(
            accessToken: String?,
            refreshToken: String?,
            expiresAtEpochMs: Long?,
        ) {
            snapshot = DriveOAuthTokenSnapshot(accessToken, refreshToken, expiresAtEpochMs)
        }

        override fun getSafFolderConfig(): SafFolderConfig? = null

        override fun updateSafFolderConfig(config: SafFolderConfig?) {
            // No-op in spy
        }

        override fun getDriveSyncStatus(): DriveSyncStatus = status

        override fun updateDriveSyncStatus(status: DriveSyncStatus) {
            this.status = status
        }

        override fun getScheduleConfig(): BackupScheduleConfig = BackupScheduleConfig()

        override fun updateScheduleConfig(config: BackupScheduleConfig) {
            // No-op in spy
        }

        override fun getPassphraseChars(): CharArray = "test".toCharArray()

        override fun getPrintableRecoveryKey(): String = "TEST-KEY"

        override fun updateDriveAccessToken(token: String?) {
            snapshot = snapshot.copy(accessToken = token)
        }

        override fun isUnmeteredWifiConnected(): Boolean = true

        override fun isNetworkAvailable(): Boolean = true

        override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
            BackupPayload(createdAtEpochMs = nowEpochMs, messages = emptyList())
    }

    private class StubRefreshDriveOAuthClient : DriveOAuthClient {
        override val isSupportedInFlavor: Boolean = true

        override fun createAuthorizationRequest(scopeMode: DriveSyncScopeMode): DriveOAuthRequest = throw UnsupportedOperationException()

        override fun parseRedirectUri(
            redirectUriString: String,
            expectedState: String,
            resources: android.content.res.Resources?,
        ): DriveOAuthRedirectResult = throw UnsupportedOperationException()

        override suspend fun exchangeAuthorizationCode(
            code: String,
            codeVerifier: String,
            redirectUri: String,
            nowEpochMs: Long,
        ): DriveOAuthResult = throw UnsupportedOperationException()

        override suspend fun refreshAccessToken(
            refreshToken: String,
            nowEpochMs: Long,
        ): DriveOAuthResult =
            DriveOAuthResult.Authorized(
                DriveOAuthToken(
                    accessToken = "ya29.refreshed",
                    refreshToken = refreshToken,
                    expiresAtEpochMs = nowEpochMs + 3_600_000L,
                ),
            )
    }
}
