package com.mysmsapp.privatesms.feature.backup.di

import android.content.Context
import androidx.core.net.toUri
import androidx.work.WorkManager
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupHealthProvider
import com.mysmsapp.privatesms.core.model.SavedContactMembershipChecker
import com.mysmsapp.privatesms.core.model.SettingsAndRulesTransferGateway
import com.mysmsapp.privatesms.core.security.BackupCredentialStore
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.feature.backup.AndroidBackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.BackupExternalPreferencesContributor
import com.mysmsapp.privatesms.feature.backup.BackupSimMetadataProvider
import com.mysmsapp.privatesms.feature.backup.DeviceSettingsAndRulesTransferGateway
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.SharedPreferencesOffersAutoRemindBackupContributor
import com.mysmsapp.privatesms.feature.backup.SharedPreferencesOtpExpiryBackupContributor
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClientFactory
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClientFactory
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.AndroidDocumentFileTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.saf.SafTreeGateway
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupConfigHealthProvider
import com.mysmsapp.privatesms.feature.backup.ui.BackupScheduleApplier
import com.mysmsapp.privatesms.feature.backup.ui.RestoreStagingDirectoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.BackupScheduler
import com.mysmsapp.privatesms.feature.backup.worker.BackupWorkerFactory
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPayloadProvider
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import dagger.multibindings.Multibinds
import java.io.File
import java.io.IOException
import javax.inject.Provider
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
interface BackupExternalPreferencesBindingsModule {
    @Multibinds
    fun bindExternalPreferencesContributors(): Set<BackupExternalPreferencesContributor>
}

@Module
@InstallIn(SingletonComponent::class)
object BackupModule {
    @Provides
    @IntoSet
    @Singleton
    fun provideOtpExpiryBackupContributor(
        @ApplicationContext context: Context,
    ): BackupExternalPreferencesContributor = SharedPreferencesOtpExpiryBackupContributor(context)

    @Provides
    @IntoSet
    @Singleton
    fun provideOffersAutoRemindBackupContributor(
        @ApplicationContext context: Context,
    ): BackupExternalPreferencesContributor = SharedPreferencesOffersAutoRemindBackupContributor(context)

    @Provides
    @Singleton
    fun provideBackupSimMetadataProvider(activeSimProvider: ActiveSimProvider): BackupSimMetadataProvider =
        AndroidBackupSimMetadataProvider(activeSimProvider)

    @Provides
    @Singleton
    @Suppress("LongParameterList")
    fun provideBackupPayloadProvider(
        @ApplicationContext context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        dispatcherProvider: DispatcherProvider,
        providerGateway: TelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        simMetadataProvider: BackupSimMetadataProvider,
        externalPreferencesContributors: Set<@JvmSuppressWildcards BackupExternalPreferencesContributor>,
    ): BackupPayloadProvider =
        DeviceBackupPayloadProvider(
            context = context,
            databaseProvider = databaseProvider,
            dispatcherProvider = dispatcherProvider,
            providerGateway = providerGateway,
            attachmentCrypto = attachmentCrypto,
            simMetadataProvider = simMetadataProvider,
            externalPreferencesContributors = externalPreferencesContributors,
        )

    @Provides
    @Singleton
    fun provideBackupConfigRepository(
        @ApplicationContext context: Context,
        credentialStore: BackupCredentialStore,
        payloadProvider: BackupPayloadProvider,
        directBootTriggerIndexStore: DirectBootTriggerIndexStore,
    ): BackupConfigRepository =
        SharedPrefsBackupConfigRepository(
            context = context,
            credentialStore = credentialStore,
            payloadProvider = payloadProvider,
            directBootTriggerIndexStore = directBootTriggerIndexStore,
        )

    @Provides
    @Singleton
    fun provideBackupHealthProvider(configRepository: BackupConfigRepository): BackupHealthProvider =
        BackupConfigHealthProvider(configRepository = configRepository)

    @Provides
    @Singleton
    @Suppress("LongParameterList")
    fun provideSettingsAndRulesTransferGateway(
        databaseProvider: Provider<PrivateSmsDatabase>,
        dispatcherProvider: DispatcherProvider,
        externalPreferencesContributors: Set<@JvmSuppressWildcards BackupExternalPreferencesContributor>,
        logger: PrivacySafeLogger,
        vaultAuthSessionManager: VaultAuthSessionManager,
        vaultMembershipResolverProvider: Provider<VaultMembershipResolver>,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
        savedContactMembershipChecker: SavedContactMembershipChecker,
    ): SettingsAndRulesTransferGateway =
        DeviceSettingsAndRulesTransferGateway(
            databaseProvider = databaseProvider,
            dispatcherProvider = dispatcherProvider,
            externalPreferencesContributors = externalPreferencesContributors,
            logger = logger,
            vaultAuthSessionManager = vaultAuthSessionManager,
            vaultMembershipResolverProvider = vaultMembershipResolverProvider,
            scheduleCoordinatorProvider = scheduleCoordinatorProvider,
            savedContactMembershipChecker = savedContactMembershipChecker,
        )

    @Provides
    @Singleton
    fun provideSafTreeGateway(
        @ApplicationContext context: Context,
    ): SafTreeGateway = AndroidDocumentFileTreeGateway(context)

    @Provides
    @Singleton
    fun provideSafBackupStorage(
        @ApplicationContext context: Context,
        gateway: SafTreeGateway,
        logger: PrivacySafeLogger,
    ): SafBackupStorage =
        SafBackupStorage(
            gateway = gateway,
            logger = logger,
            resources = context.resources,
        )

    @Provides
    @Singleton
    fun provideDriveSyncClient(logger: PrivacySafeLogger): DriveSyncClient = DriveSyncClientFactory.create(logger)

    @Provides
    @Singleton
    fun provideDriveOAuthClient(
        @ApplicationContext context: Context,
        logger: PrivacySafeLogger,
    ): DriveOAuthClient =
        DriveOAuthClientFactory.create(
            logger = logger,
            redirectUri = "${context.packageName}:/oauth2redirect",
            resources = context.resources,
        )

    @Provides
    @Singleton
    fun provideBackupArchiveStreamOpener(
        @ApplicationContext context: Context,
    ): BackupArchiveStreamOpener =
        BackupArchiveStreamOpener { uriString ->
            val uri = uriString.toUri()
            context.contentResolver.openInputStream(uri)
                ?: throw IOException(context.getString(R.string.backup_restore_unable_to_open_archive))
        }

    @Provides
    @Singleton
    fun provideRestoreStagingDirectoryProvider(
        @ApplicationContext context: Context,
    ): RestoreStagingDirectoryProvider =
        RestoreStagingDirectoryProvider {
            File(context.cacheDir, "restore_staging").apply { mkdirs() }
        }

    @Provides
    @Singleton
    @Suppress("LongParameterList")
    fun provideBackupOrchestrator(
        configRepository: BackupConfigRepository,
        safStorage: SafBackupStorage,
        driveSyncClient: DriveSyncClient,
        driveOAuthClient: DriveOAuthClient,
        logger: PrivacySafeLogger,
        dispatcherProvider: DispatcherProvider,
    ): BackupOrchestrator =
        BackupOrchestrator(
            configRepository = configRepository,
            safStorage = safStorage,
            driveSyncClient = driveSyncClient,
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            driveOAuthClient = driveOAuthClient,
        )

    @Provides
    @Singleton
    @Suppress("LongParameterList")
    fun provideSmsRestoreStore(
        @ApplicationContext context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        smsRoleController: SmsRoleController,
        logger: PrivacySafeLogger,
        scheduleCoordinatorProvider: Provider<DirectBootScheduleCoordinator>,
        dispatcherProvider: DispatcherProvider,
        providerGateway: TelephonyProviderGateway,
        attachmentCrypto: TinkStreamingAttachmentCrypto,
        externalPreferencesContributors: Set<@JvmSuppressWildcards BackupExternalPreferencesContributor>,
        scopedInboxRepositoryProvider: Provider<ScopedInboxRepository>,
        savedContactMembershipChecker: SavedContactMembershipChecker,
    ): SmsRestoreStore =
        PersistentSmsRestoreStore(
            context = context,
            databaseProvider = databaseProvider,
            smsRoleController = smsRoleController,
            logger = logger,
            scheduleCoordinatorProvider = scheduleCoordinatorProvider,
            dispatcherProvider = dispatcherProvider,
            providerGateway = providerGateway,
            attachmentCrypto = attachmentCrypto,
            externalPreferencesContributors = externalPreferencesContributors,
            scopedInboxRepositoryProvider = scopedInboxRepositoryProvider,
            savedContactMembershipChecker = savedContactMembershipChecker,
        )

    @Provides
    @Singleton
    fun provideBackupRestoreManager(
        store: SmsRestoreStore,
        logger: PrivacySafeLogger,
        dispatcherProvider: DispatcherProvider,
        simMetadataProvider: BackupSimMetadataProvider,
    ): BackupRestoreManager =
        BackupRestoreManager(
            store = store,
            logger = logger,
            dispatcherProvider = dispatcherProvider,
            simMetadataProvider = simMetadataProvider,
        )

    @Provides
    @Singleton
    fun provideBackupWorkerFactory(orchestrator: Lazy<BackupOrchestrator>): BackupWorkerFactory =
        BackupWorkerFactory(orchestrator = orchestrator)

    @Provides
    @Singleton
    fun provideBackupPreEstimator(
        @ApplicationContext context: Context,
        databaseProvider: Provider<PrivateSmsDatabase>,
        dispatcherProvider: DispatcherProvider,
        vaultAuthSessionManager: VaultAuthSessionManager,
    ): BackupPreEstimator =
        DeviceBackupPreEstimator(
            context = context,
            databaseProvider = databaseProvider,
            dispatcherProvider = dispatcherProvider,
            vaultAuthSessionManager = vaultAuthSessionManager,
        )

    @Provides
    @Singleton
    fun provideBackupScheduleApplier(
        @ApplicationContext context: Context,
    ): BackupScheduleApplier =
        BackupScheduleApplier { schedule ->
            BackupScheduler.applySchedule(WorkManager.getInstance(context), schedule)
        }
}
