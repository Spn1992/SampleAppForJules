package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.security.BackupKeyDerivation
import com.mysmsapp.privatesms.core.security.DualSlotEnvelopeManager
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Qualifier

@Qualifier
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
annotation class DriveBackupHttpClient

@Qualifier
@MustBeDocumented
@Retention(AnnotationRetention.BINARY)
annotation class AllowCloudBackup

interface BackupTransportPolicy {
    val supportsLocalSafBackup: Boolean
    val supportsGoogleDriveAppDataBackup: Boolean
    val requiresNetworkPermission: Boolean
    val encryptionCipher: String
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BackupHiltEntryPoint {
    fun backupKeyDerivation(): BackupKeyDerivation
    fun dualSlotEnvelopeManager(): DualSlotEnvelopeManager
    fun streamingBackupEngine(): StreamingBackupEngine
    fun restoreFingerprinter(): RestoreFingerprinter
    fun restoreDeduplicator(): RestoreDeduplicator
}
