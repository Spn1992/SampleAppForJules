package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.OfflineDriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.OfflineGoogleDriveSyncClient
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class OfflineBackupTransportPolicy @Inject constructor() : BackupTransportPolicy {
    override val supportsLocalSafBackup: Boolean = true
    override val supportsGoogleDriveAppDataBackup: Boolean = false
    override val requiresNetworkPermission: Boolean = false
    override val encryptionCipher: String = "AES-256-GCM"
}

@Module
@InstallIn(SingletonComponent::class)
abstract class OfflineBackupTransportModule {
    @Binds
    @Singleton
    abstract fun bindBackupTransportPolicy(impl: OfflineBackupTransportPolicy): BackupTransportPolicy

    @Binds
    @Singleton
    abstract fun bindDriveOAuthTokenStore(impl: OfflineDriveOAuthTokenStore): DriveOAuthTokenStore

    companion object {
        @Provides
        @Singleton
        fun provideDriveSyncClient(): DriveSyncClient = OfflineGoogleDriveSyncClient()
    }
}
