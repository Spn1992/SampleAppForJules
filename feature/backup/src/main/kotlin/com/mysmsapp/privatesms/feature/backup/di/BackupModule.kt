package com.mysmsapp.privatesms.feature.backup.di

import android.content.Context
import android.net.Uri
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.database.PassbookDatabase
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.security.BackupCredentialStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthAuthenticator
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthAuthenticatorFactory
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveReader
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
import java.io.IOException
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object BackupModule {

    @Provides
    @Singleton
    fun provideBackupPayloadProvider(
        @ApplicationContext context: Context,
        privateSmsDatabaseProvider: Provider<PrivateSmsDatabase>,
        passbookDatabaseProvider: Provider<PassbookDatabase>,
    ): BackupPayloadProvider = DeviceBackupPayloadProvider(
        context = context,
        privateSmsDatabaseProvider = privateSmsDatabaseProvider,
        passbookDatabaseProvider = passbookDatabaseProvider,
    )

    @Provides
    @Singleton
    fun provideBackupConfigRepository(
        @ApplicationContext context: Context,
        credentialStore: BackupCredentialStore,
        payloadProvider: BackupPayloadProvider,
    ): BackupConfigRepository = SharedPrefsBackupConfigRepository(
        context = context,
        credentialStore = credentialStore,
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
    fun provideDriveOAuthAuthenticator(
        @ApplicationContext context: Context,
    ): DriveOAuthAuthenticator = DriveOAuthAuthenticatorFactory.create(context)

    @Provides
    @Singleton
    fun provideBackupArchiveReader(
        @ApplicationContext context: Context,
    ): BackupArchiveReader = BackupArchiveReader { uriString ->
        val uri = Uri.parse(uriString)
        context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: throw IOException("Unable to open selected backup archive")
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
    fun provideSmsRestoreStore(
        @ApplicationContext context: Context,
        privateSmsDatabaseProvider: Provider<PrivateSmsDatabase>,
        passbookDatabaseProvider: Provider<PassbookDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
    ): SmsRestoreStore = PersistentSmsRestoreStore(
        context = context,
        privateSmsDatabaseProvider = privateSmsDatabaseProvider,
        passbookDatabaseProvider = passbookDatabaseProvider,
        smsRoleController = smsRoleController,
        logger = logger,
        scheduleCoordinatorProvider = scheduleCoordinatorProvider,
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
    ): BackupWorkerFactory = BackupWorkerFactory(orchestrator = orchestrator)

    @Provides
    @Singleton
    fun provideBackupScheduleApplier(
        @ApplicationContext context: Context,
    ): BackupScheduleApplier = BackupScheduleApplier { schedule ->
        BackupScheduler.applySchedule(WorkManager.getInstance(context), schedule)
    }
}
