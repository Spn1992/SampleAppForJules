package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.KeystoreTinkDriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient

@Singleton
class StandardBackupTransportPolicy @Inject constructor() : BackupTransportPolicy {
    override val supportsLocalSafBackup: Boolean = true
    override val supportsGoogleDriveAppDataBackup: Boolean = true
    override val requiresNetworkPermission: Boolean = true
    override val encryptionCipher: String = "AES-256-GCM"
}

@Module
@InstallIn(SingletonComponent::class)
abstract class StandardBackupTransportModule {
    @Binds
    @Singleton
    abstract fun bindBackupTransportPolicy(impl: StandardBackupTransportPolicy): BackupTransportPolicy

    @Binds
    @Singleton
    abstract fun bindDriveOAuthTokenStore(impl: KeystoreTinkDriveOAuthTokenStore): DriveOAuthTokenStore

    companion object {
        @Provides
        @Singleton
        @DriveBackupHttpClient
        fun provideDriveBackupHttpClient(): OkHttpClient =
            OkHttpClient.Builder()
                // HTTPS TLS only; cleartext traffic strictly forbidden (SPEC Section 5.3)
                .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
                .connectTimeout(30, TimeUnit.SECONDS)
                .readTimeout(60, TimeUnit.SECONDS)
                .writeTimeout(60, TimeUnit.SECONDS)
                .build()

        @Provides
        @Singleton
        fun provideDriveSyncClient(
            logger: PrivacySafeLogger,
            @DriveBackupHttpClient httpClient: OkHttpClient,
        ): DriveSyncClient = OkHttpGoogleDriveSyncClient(
            logger = logger,
            httpClient = httpClient,
        )
    }
}
