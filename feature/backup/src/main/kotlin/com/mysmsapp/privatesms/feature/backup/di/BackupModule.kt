package com.mysmsapp.privatesms.feature.backup.di

import android.content.Context
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.SmsAppDatabase
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.security.HybridBackupPublicKeyStore
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.TelephonyAndDatabaseBackupPayloadProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Functional callback interface for applying [BackupScheduleConfig] to WorkManager,
 * enabling clean Hilt injection and deterministic unit testing.
 */
fun interface BackupScheduleApplier {
    fun apply(config: BackupScheduleConfig)
}

@Module
@InstallIn(SingletonComponent::class)
object BackupModule {

    @Provides
    @Singleton
    fun providePrivacySafeLogger(): PrivacySafeLogger = RedactingPrivacySafeLogger()

    @Provides
    @Singleton
    fun provideSafTreeGateway(
        @ApplicationContext context: Context,
    ): SafTreeGateway = AndroidDocumentFileTreeGateway(context)

    @Provides
    @Singleton
    fun provideSafBackupStorage(
        gateway: SafTreeGateway,
        logger: PrivacySafeLogger,
    ): SafBackupStorage = SafBackupStorage(gateway = gateway, logger = logger)

    @Provides
    @Singleton
    fun provideBackupConfigRepository(
        @ApplicationContext context: Context,
        hybridKeyStore: HybridBackupPublicKeyStore,
        driveOAuthTokenStore: DriveOAuthTokenStore,
        telephonyAccessGuard: TelephonyAccessGuard,
        smsAppDatabaseProvider: Provider<SmsAppDatabase>,
    ): BackupConfigRepository {
        val payloadProvider = TelephonyAndDatabaseBackupPayloadProvider(
            context = context,
            telephonyAccessGuard = telephonyAccessGuard,
            smsAppDatabaseProvider = smsAppDatabaseProvider,
        )
        return SharedPrefsBackupConfigRepository(
            context = context,
            hybridKeyStore = hybridKeyStore,
            driveOAuthTokenStore = driveOAuthTokenStore,
            payloadProvider = payloadProvider,
        )
    }

    @Provides
    @Singleton
    fun provideBackupOrchestrator(
        configRepository: BackupConfigRepository,
        safStorage: SafBackupStorage,
        driveSyncClient: DriveSyncClient,
        logger: PrivacySafeLogger,
    ): BackupOrchestrator = BackupOrchestrator(
        configRepository = configRepository,
        safStorage = safStorage,
        driveSyncClient = driveSyncClient,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideBackupWorkerFactory(
        orchestratorProvider: Provider<BackupOrchestrator>,
    ): BackupWorkerFactory = BackupWorkerFactory(orchestratorProvider = orchestratorProvider)

    @Provides
    @Singleton
    fun provideSmsRestoreStore(
        @ApplicationContext context: Context,
        telephonyAccessGuard: TelephonyAccessGuard,
        smsAppDatabaseProvider: Provider<SmsAppDatabase>,
    ): SmsRestoreStore = PersistentSmsRestoreStore(
        context = context,
        telephonyAccessGuard = telephonyAccessGuard,
        smsAppDatabaseProvider = smsAppDatabaseProvider,
    )

    @Provides
    @Singleton
    fun provideBackupRestoreManager(
        store: SmsRestoreStore,
        logger: PrivacySafeLogger,
    ): BackupRestoreManager = BackupRestoreManager(store = store, logger = logger)

    @Provides
    @Singleton
    fun provideBackupScheduleApplier(
        @ApplicationContext context: Context,
    ): BackupScheduleApplier = BackupScheduleApplier { schedule ->
        BackupScheduler.applySchedule(WorkManager.getInstance(context), schedule)
    }
}
