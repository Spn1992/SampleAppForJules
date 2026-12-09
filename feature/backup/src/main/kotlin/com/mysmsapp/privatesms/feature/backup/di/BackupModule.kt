package com.mysmsapp.privatesms.feature.backup.di

import android.content.Context
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.SmsAppDatabase
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.BackupPassphraseSession
import com.mysmsapp.privatesms.core.security.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.RedactingPrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenStore
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleApplier
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object BackupModule {

    @Provides
    @Singleton
    fun providePrivacySafeLogger(): PrivacySafeLogger = RedactingPrivacySafeLogger()

    @Provides
    @Singleton
    fun provideBackupPayloadProvider(
        @ApplicationContext context: Context,
        databaseProvider: Provider<SmsAppDatabase>,
    ): BackupPayloadProvider = DeviceBackupPayloadProvider(
        context = context,
        databaseProvider = databaseProvider,
    )

    @Provides
    @Singleton
    fun provideBackupConfigRepository(
        @ApplicationContext context: Context,
        passphraseSession: BackupPassphraseSession,
        driveOAuthTokenStore: DriveOAuthTokenStore,
        payloadProvider: BackupPayloadProvider,
    ): BackupConfigRepository = SharedPrefsBackupConfigRepository(
        context = context,
        passphraseSession = passphraseSession,
        driveOAuthTokenStore = driveOAuthTokenStore,
        payloadProvider = payloadProvider,
    )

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
    ): SafBackupStorage = SafBackupStorage(
        gateway = gateway,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideDriveSyncClient(
        logger: PrivacySafeLogger,
    ): DriveSyncClient = DriveSyncClientFactory.create(logger)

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
    fun provideSmsRestoreStore(
        @ApplicationContext context: Context,
        databaseProvider: Provider<SmsAppDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
    ): SmsRestoreStore = PersistentSmsRestoreStore(
        context = context,
        databaseProvider = databaseProvider,
        smsRoleController = smsRoleController,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideBackupRestoreManager(
        store: SmsRestoreStore,
        logger: PrivacySafeLogger,
    ): BackupRestoreManager = BackupRestoreManager(
        store = store,
        logger = logger,
    )

    @Provides
    @Singleton
    fun provideBackupWorkerFactory(
        orchestrator: BackupOrchestrator,
        notificationDispatcher: SmsNotificationDispatcher,
    ): BackupWorkerFactory = BackupWorkerFactory(
        orchestrator = orchestrator,
        onUnlockRequired = { notificationDispatcher.notifyBackupUnlockRequired() },
    )

    @Provides
    @Singleton
    fun provideBackupScheduleApplier(
        @ApplicationContext context: Context,
    ): BackupScheduleApplier = BackupScheduleApplier { schedule ->
        BackupScheduler.applySchedule(WorkManager.getInstance(context), schedule)
    }
}
