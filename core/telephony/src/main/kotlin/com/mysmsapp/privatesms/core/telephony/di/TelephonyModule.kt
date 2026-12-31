package com.mysmsapp.privatesms.core.telephony.di

import android.content.Context
import androidx.room.withTransaction
import com.mysmsapp.privatesms.core.database.ExtractedOfferDao
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PinnedMessageDao
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.RetentionPreferencesStore
import com.mysmsapp.privatesms.core.database.StarredMessageDao
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.AndroidContactsResolver
import com.mysmsapp.privatesms.core.telephony.AndroidInstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.AndroidSmsRoleController
import com.mysmsapp.privatesms.core.telephony.AndroidSystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.AndroidTelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.ContentResolverTelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.DataStoreOnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.DefaultSystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.MessageDeletionCleanupCoordinator
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.ProviderRestoreSyncHook
import com.mysmsapp.privatesms.core.telephony.ScheduledMessageCleanupHook
import com.mysmsapp.privatesms.core.telephony.SharedPreferencesReconcilerWatermarkStore
import com.mysmsapp.privatesms.core.telephony.SharedPreferencesTelephonySyncWatermarkStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.SystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.SystemCapabilitySnapshotCoordinator
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxThreadLoader
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.TelephonySyncWatermarkStore
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import com.mysmsapp.privatesms.core.telephony.autoreply.AndroidAwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeExpirationScheduler
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeStatusNotifier
import com.mysmsapp.privatesms.core.telephony.autoreply.WorkManagerAwayModeExpirationScheduler
import com.mysmsapp.privatesms.core.telephony.custody.AndroidSmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.CellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.MobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SharedPreferencesOutboundSmsTrackerStore
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.SystemCellularRoamingChecker
import com.mysmsapp.privatesms.core.telephony.custody.SystemMobileDataAvailabilityChecker
import com.mysmsapp.privatesms.core.telephony.mms.AndroidMmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.MmsAttachmentUriLoader
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.persistence.AndroidMmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.persistence.MmsProviderPersistenceAdapter
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.staging.WorkManagerMmsStagedFilePruneScheduler
import com.mysmsapp.privatesms.core.telephony.mms.transport.AndroidMmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.DefaultMmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferLifecycleHooks
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransportCoordinator
import com.mysmsapp.privatesms.core.telephony.mms.transport.SharedPreferencesMmsTransferJournal
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import dagger.Binds
import dagger.Lazy
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.Dispatchers
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
abstract class TelephonyModule {
    @Binds
    @Singleton
    abstract fun bindInstallSourceDetector(impl: AndroidInstallSourceDetector): InstallSourceDetector

    @Binds
    @Singleton
    abstract fun bindSmsRoleController(impl: AndroidSmsRoleController): SmsRoleController

    @Binds
    @Singleton
    abstract fun bindSystemBlockedNumbersProvider(impl: AndroidSystemBlockedNumbersProvider): SystemBlockedNumbersProvider

    @Binds
    @Singleton
    abstract fun bindOnboardingStateStore(impl: DataStoreOnboardingStateStore): OnboardingStateStore

    @Binds
    @Singleton
    abstract fun bindTelephonyInboxCounter(impl: ContentResolverTelephonyInboxCounter): TelephonyInboxCounter

    @Binds
    @Singleton
    abstract fun bindTelephonySyncWatermarkStore(impl: SharedPreferencesTelephonySyncWatermarkStore): TelephonySyncWatermarkStore

    @Binds
    @Singleton
    abstract fun bindTelephonyInboxThreadLoader(impl: ContentResolverTelephonyInboxThreadLoader): TelephonyInboxThreadLoader

    @Binds
    @Singleton
    abstract fun bindBackgroundInboxSorter(impl: DefaultBackgroundInboxSorter): BackgroundInboxSorter

    @Binds
    @Singleton
    abstract fun bindMmsSmsManagerGateway(impl: AndroidMmsSmsManagerGateway): MmsSmsManagerGateway

    @Binds
    @Singleton
    abstract fun bindMmsCarrierConfigResolver(impl: AndroidMmsCarrierConfigResolver): MmsCarrierConfigResolver

    @Binds
    @Singleton
    abstract fun bindMmsStagedFilePruneScheduler(impl: WorkManagerMmsStagedFilePruneScheduler): MmsStagedFilePruneScheduler

    @Binds
    @Singleton
    abstract fun bindMmsProviderPersistenceAdapter(impl: AndroidMmsProviderPersistenceAdapter): MmsProviderPersistenceAdapter

    @Binds
    @Singleton
    abstract fun bindMmsTransportCoordinator(impl: DefaultMmsTransportCoordinator): MmsTransportCoordinator

    @Binds
    @Singleton
    abstract fun bindMmsTransferJournal(impl: SharedPreferencesMmsTransferJournal): MmsTransferJournal

    @Binds
    @Singleton
    abstract fun bindMmsTransferLifecycleHooks(impl: DefaultMmsTransferLifecycleHooks): MmsTransferLifecycleHooks

    @Binds
    @Singleton
    abstract fun bindMmsAttachmentUriLoader(impl: AndroidMmsAttachmentUriLoader): MmsAttachmentUriLoader

    @Binds
    @Singleton
    abstract fun bindSmsTransportGateway(impl: AndroidSmsTransportGateway): SmsTransportGateway

    @Binds
    @Singleton
    abstract fun bindMobileDataAvailabilityChecker(impl: SystemMobileDataAvailabilityChecker): MobileDataAvailabilityChecker

    @Binds
    @Singleton
    abstract fun bindCellularRoamingChecker(impl: SystemCellularRoamingChecker): CellularRoamingChecker

    @Binds
    @Singleton
    abstract fun bindActiveSimProvider(impl: AndroidActiveSimProvider): ActiveSimProvider

    @Binds
    @Singleton
    abstract fun bindContactsResolver(impl: AndroidContactsResolver): ContactsResolver

    @Binds
    @Singleton
    abstract fun bindTelephonyThreadRepository(impl: AndroidTelephonyThreadRepository): TelephonyThreadRepository

    @Binds
    @Singleton
    abstract fun bindAwayModeStatusNotifier(impl: AndroidAwayModeStatusNotifier): AwayModeStatusNotifier

    @Binds
    @Singleton
    abstract fun bindAwayModeExpirationScheduler(impl: WorkManagerAwayModeExpirationScheduler): AwayModeExpirationScheduler

    @Binds
    @Singleton
    abstract fun bindSystemCapabilitySnapshotCoordinator(
        impl: DefaultSystemCapabilitySnapshotCoordinator,
    ): SystemCapabilitySnapshotCoordinator

    companion object {
        @Provides
        @Singleton
        fun provideTelephonyProviderGateway(
            @ApplicationContext context: Context,
            activeSimProvider: ActiveSimProvider,
        ): TelephonyProviderGateway =
            AndroidTelephonyProviderGateway(
                context = context,
                activeSimProvider = activeSimProvider,
            )

        @Provides
        @Singleton
        @Suppress("LongParameterList")
        fun provideMessageDeletionCleanupCoordinator(
            @ApplicationContext context: Context,
            scheduleCoordinator: Lazy<DirectBootScheduleCoordinator>,
            pinnedMessageDao: PinnedMessageDao,
            starredMessageDao: StarredMessageDao,
            offlinePassbookRepository: OfflinePassbookRepository,
            extractedOfferDao: ExtractedOfferDao,
        ): MessageDeletionCleanupCoordinator =
            MessageDeletionCleanupCoordinator(
                pinnedMessageDao = pinnedMessageDao,
                starredMessageDao = starredMessageDao,
                reminderPurger = { smsRowIds ->
                    scheduleCoordinator.get().purgeRemindersForSourceMessageIds(smsRowIds)
                },
                passbookPurger = { passbookSmsIds ->
                    offlinePassbookRepository.deleteMessagesByIds(passbookSmsIds)
                },
                offerPurger = { sourceSmsIds ->
                    extractedOfferDao.deleteBySourceSmsIdsChunked(sourceSmsIds)
                },
                isUserUnlocked = {
                    val userManager = context.getSystemService(android.os.UserManager::class.java)
                    userManager?.isUserUnlocked != false
                },
                threadReminderPurger = { threadIds ->
                    scheduleCoordinator.get().purgeRemindersForSourceThreadIds(threadIds)
                },
            )

        @Provides
        @Singleton
        @Suppress("LongParameterList")
        fun provideVaultTrashStateMachine(
            dao: VaultTrashDao,
            providerGateway: TelephonyProviderGateway,
            attachmentCrypto: TinkStreamingAttachmentCrypto,
            deletionCleanupCoordinator: MessageDeletionCleanupCoordinator,
            radioDispatcher: Lazy<ScheduledSmsRadioDispatcher>,
            scheduleCoordinator: Lazy<DirectBootScheduleCoordinator>,
            retentionPreferencesStore: RetentionPreferencesStore,
            syncReconciler: Lazy<TelephonySyncReconciler>,
            preRegisteredContactsStore: VaultPreRegisteredContactsStore,
        ): VaultTrashStateMachine =
            VaultTrashStateMachine(
                dao = dao,
                providerGateway = providerGateway,
                attachmentCrypto = attachmentCrypto,
                ioDispatcher = Dispatchers.IO,
                scheduledMessageCleanupHook =
                    ScheduledMessageCleanupHook { threadIds, normalizedAddresses ->
                        radioDispatcher.get().cancelScheduledMessagesForVaultedConversations(
                            threadIds = threadIds,
                            normalizedAddresses = normalizedAddresses,
                        )
                        scheduleCoordinator.get().purgeRemindersForSourceThreadIds(threadIds)
                        scheduleCoordinator.get().purgeRemindersForNormalizedSenderKeys(normalizedAddresses)
                    },
                deletionCleanupCoordinator = deletionCleanupCoordinator,
                recycleBinRetentionMillisProvider = {
                    retentionPreferencesStore.getPreferences().recycleBin.retentionMillis
                },
                providerRestoreSyncHook =
                    ProviderRestoreSyncHook { restoredRecords ->
                        syncReconciler.get().registerRestoredProviderMessages(restoredRecords)
                    },
                preRegisteredContactsStore = preRegisteredContactsStore,
            )

        @Provides
        @Singleton
        @Suppress("LongParameterList")
        fun provideTelephonySyncReconciler(
            @ApplicationContext context: Context,
            database: PrivateSmsDatabase,
            dao: VaultTrashDao,
            providerGateway: TelephonyProviderGateway,
            stateMachine: VaultTrashStateMachine,
            activeSimProvider: ActiveSimProvider,
            contactsResolver: ContactsResolver,
            deletionCleanupCoordinator: MessageDeletionCleanupCoordinator,
            preRegisteredVaultContactsStore: VaultPreRegisteredContactsStore,
            vaultMembershipResolver: VaultMembershipResolver,
        ): TelephonySyncReconciler =
            TelephonySyncReconciler(
                dao = dao,
                providerGateway = providerGateway,
                stateMachine = stateMachine,
                ioDispatcher = Dispatchers.IO,
                activeSimProvider = activeSimProvider,
                contactsResolver = contactsResolver,
                isUserUnlocked = {
                    val userManager = context.getSystemService(android.os.UserManager::class.java)
                    userManager?.isUserUnlocked != false
                },
                runInTransaction = { block -> database.withTransaction { block() } },
                collectionWatermarkStore = SharedPreferencesReconcilerWatermarkStore(context),
                deletionCleanupCoordinator = deletionCleanupCoordinator,
                preRegisteredVaultContactsStore = preRegisteredVaultContactsStore,
                vaultMembershipResolver = vaultMembershipResolver,
            )

        @Provides
        @Singleton
        fun provideDefaultSmsRoleController(
            @ApplicationContext context: Context,
        ): DefaultSmsRoleController = DefaultSmsRoleController(context)

        @Provides
        @Singleton
        fun provideSourceMessageReminderPurger(
            scheduleCoordinator: Lazy<DirectBootScheduleCoordinator>,
        ): com.mysmsapp.privatesms.core.database.SourceMessageReminderPurger =
            com.mysmsapp.privatesms.core.database.SourceMessageReminderPurger { sourceMessageIds, nowEpochMillis ->
                scheduleCoordinator.get().purgeRemindersForSourceMessageIds(
                    sourceMessageIds = sourceMessageIds,
                    nowEpochMillis = nowEpochMillis,
                )
            }

        @Provides
        @Singleton
        fun provideOutboundSmsTrackerStore(
            @ApplicationContext context: Context,
        ): OutboundSmsTrackerStore = SharedPreferencesOutboundSmsTrackerStore(context)

        @Provides
        @Singleton
        fun provideSavedContactMembershipChecker(
            contactsResolver: ContactsResolver,
        ): com.mysmsapp.privatesms.core.notifications.SavedContactMembershipChecker =
            object : com.mysmsapp.privatesms.core.notifications.SavedContactMembershipChecker {
                override fun isSavedContact(senderAddress: String): Boolean = contactsResolver.isSavedContact(senderAddress)

                override fun isSavedContactBatch(addresses: Collection<String>): Map<String, Boolean> =
                    contactsResolver.resolveSavedContactStatus(addresses)
            }
    }
}
