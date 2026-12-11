package com.mysmsapp.privatesms.feature.backup

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.EntryPoint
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

@EntryPoint
@InstallIn(SingletonComponent::class)
interface StandardBackupHiltEntryPoint {
    @DriveBackupHttpClient
    fun driveBackupHttpClient(): OkHttpClient
}

@Module
@InstallIn(SingletonComponent::class)
abstract class StandardBackupTransportModule {
    @Binds
    @Singleton
    abstract fun bindBackupTransportPolicy(impl: StandardBackupTransportPolicy): BackupTransportPolicy

    companion object {
        @Provides
        @AllowCloudBackup
        fun provideAllowCloudBackup(policy: BackupTransportPolicy): Boolean =
            policy.supportsGoogleDriveAppDataBackup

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
    }
}
