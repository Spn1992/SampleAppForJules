package com.mysmsapp.privatesms.feature.backup

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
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
}
