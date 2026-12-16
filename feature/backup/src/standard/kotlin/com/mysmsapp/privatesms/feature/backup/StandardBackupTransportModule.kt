package com.mysmsapp.privatesms.feature.backup

import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class StandardBackupTransportPolicy
    @Inject
    constructor() : BackupTransportPolicy {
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

    companion object {
        private const val CONNECT_TIMEOUT_SECONDS = 30L
        private const val READ_WRITE_TIMEOUT_SECONDS = 60L

        @Provides
        @Singleton
        @DriveBackupHttpClient
        fun provideDriveBackupHttpClient(): OkHttpClient =
            OkHttpClient
                .Builder()
                // HTTPS TLS only; cleartext traffic and cross-scheme SSL redirects strictly forbidden (SPEC Section 5.3)
                .connectionSpecs(listOf(ConnectionSpec.MODERN_TLS))
                .followSslRedirects(false)
                .connectTimeout(CONNECT_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .readTimeout(READ_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .writeTimeout(READ_WRITE_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
    }
}
