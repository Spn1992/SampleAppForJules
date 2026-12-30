package com.mysmsapp.privatesms.core.telephony.schedule

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.SuppressionTombstoneEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.AospSimulatingTelephonyProvider
import com.mysmsapp.privatesms.core.telephony.ReminderCleanupHook
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReminderSourceMessageIdLeakRegressionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun scheduleReminder_singleAndMultiTriggerOverloads_purgeCompletelyWhenSourceSmsIsVaulted() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val now = 1_765_000_000_000L
            try {
                val (coordinator, indexStore) = createCoordinator(context, db)
                val (stateMachine, smsId, metaId) = seedProviderSmsAndStateMachine(db, coordinator, now)
                val singleReminderId = UUID.randomUUID().toString()
                val multiReminderId = UUID.randomUUID().toString()
                val standaloneReminderId = UUID.randomUUID().toString()

                scheduleLinkedAndStandaloneReminders(
                    coordinator = coordinator,
                    smsId = smsId,
                    singleReminderId = singleReminderId,
                    multiReminderId = multiReminderId,
                    standaloneReminderId = standaloneReminderId,
                    now = now,
                )

                assertEquals(
                    smsId,
                    db
                        .reminderScheduleDao()
                        .getReminderWithSchedules(singleReminderId)
                        ?.reminder
                        ?.sourceMessageId,
                )
                assertEquals(
                    smsId,
                    db
                        .reminderScheduleDao()
                        .getReminderWithSchedules(multiReminderId)
                        ?.reminder
                        ?.sourceMessageId,
                )
                assertNull(
                    db
                        .reminderScheduleDao()
                        .getReminderWithSchedules(standaloneReminderId)
                        ?.reminder
                        ?.sourceMessageId,
                )
                assertEquals(4, indexStore.readEntries().size)

                stateMachine.lockToVault(listOf(metaId))

                assertNull(db.reminderScheduleDao().getReminderWithSchedules(singleReminderId))
                assertNull(db.reminderScheduleDao().getReminderWithSchedules(multiReminderId))
                val surviving = db.reminderScheduleDao().observeNonDismissedRemindersWithSchedules().first()
                assertEquals(listOf(standaloneReminderId), surviving.map { it.reminder.reminderId })
                assertEquals(1, indexStore.readEntries().size)
            } finally {
                db.close()
            }
        }

    private suspend fun seedProviderSmsAndStateMachine(
        db: PrivateSmsDatabase,
        coordinator: DirectBootScheduleCoordinator,
        now: Long,
    ): Triple<VaultTrashStateMachine, Long, Long> {
        val provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider"))
        val crypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("crypto"),
                EphemeralAesGcmKeyWrapper(),
            )
        val stateMachine =
            VaultTrashStateMachine(
                dao = db.vaultTrashDao(),
                providerGateway = provider,
                attachmentCrypto = crypto,
                clockMillis = { now },
                reminderCleanupHook =
                    ReminderCleanupHook { smsRowIds ->
                        coordinator.purgeRemindersForSourceMessageIds(smsRowIds, now + 1_000L)
                    },
            )
        val reconciler =
            TelephonySyncReconciler(
                dao = db.vaultTrashDao(),
                providerGateway = provider,
                stateMachine = stateMachine,
                clockMillis = { now },
            )
        val smsId = provider.seedSms(address = "+919800001234", body = "Secret promo code SAVE50")
        reconciler.reconcileWithProvider()
        val metaId =
            db
                .vaultTrashDao()
                .getMessagesByState(MessageStorageState.PROVIDER_BACKED)
                .single()
                .messageMetaId
        return Triple(stateMachine, smsId, metaId)
    }

    @Suppress("LongParameterList")
    private suspend fun scheduleLinkedAndStandaloneReminders(
        coordinator: DirectBootScheduleCoordinator,
        smsId: Long,
        singleReminderId: String,
        multiReminderId: String,
        standaloneReminderId: String,
        now: Long,
    ) {
        coordinator.scheduleReminder(
            reminderId = singleReminderId,
            scheduleId = UUID.randomUUID().toString(),
            reminderType = ReminderType.CUSTOM,
            title = "Offer expiry for SMS",
            providerName = "Merchant",
            eventEpochMillis = now + 7_200_000L,
            triggerEpochMillis = now + 3_600_000L,
            referenceCode = "SAVE50",
            nowEpochMillis = now,
            sourceMessageId = smsId,
        )
        coordinator.scheduleReminder(
            reminderId = multiReminderId,
            reminderType = ReminderType.CUSTOM,
            title = "Multi-alert follow up",
            providerName = "Merchant",
            eventEpochMillis = now + 14_400_000L,
            triggerEpochMillisList = listOf(now + 3_600_000L, now + 7_200_000L),
            nowEpochMillis = now,
            sourceMessageId = smsId,
        )
        coordinator.scheduleReminder(
            reminderId = standaloneReminderId,
            scheduleId = UUID.randomUUID().toString(),
            reminderType = ReminderType.CUSTOM,
            title = "Standalone manual reminder",
            eventEpochMillis = now + 10_800_000L,
            triggerEpochMillis = now + 5_400_000L,
            nowEpochMillis = now,
        )
    }

    @Test
    fun scheduleReminder_rejectsAlreadyVaultedOrTrashedSourceMessageIdBeforeInsertingOrArming() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val now = 1_765_000_000_000L
            try {
                val (coordinator, indexStore) = createCoordinator(context, db)
                markSmsVaultOwned(db, smsRowId = 42L, now = now)

                coordinator.scheduleReminder(
                    reminderId = UUID.randomUUID().toString(),
                    scheduleId = UUID.randomUUID().toString(),
                    reminderType = ReminderType.CUSTOM,
                    title = "Leaked vaulted offer",
                    eventEpochMillis = now + 7_200_000L,
                    triggerEpochMillis = now + 3_600_000L,
                    nowEpochMillis = now,
                    sourceMessageId = 42L,
                )
                coordinator.scheduleReminder(
                    reminderId = UUID.randomUUID().toString(),
                    reminderType = ReminderType.CUSTOM,
                    title = "Leaked vaulted multi-alert",
                    eventEpochMillis = now + 14_400_000L,
                    triggerEpochMillisList = listOf(now + 3_600_000L, now + 7_200_000L),
                    nowEpochMillis = now,
                    sourceMessageId = 42L,
                )

                assertTrue(
                    db
                        .reminderScheduleDao()
                        .observeNonDismissedRemindersWithSchedules()
                        .first()
                        .isEmpty(),
                )
                assertTrue(db.reminderScheduleDao().getRemindersWithSchedulesBySourceMessageIds(listOf(42L)).isEmpty())
                assertTrue(indexStore.readEntries().isEmpty())
            } finally {
                db.close()
            }
        }

    @Test
    fun purgeRemindersForSourceMessageIds_batchesDirectBootIndexRemovalsIntoSingleWrite() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val now = 1_765_000_000_000L
            try {
                val (coordinator, indexStore) = createCoordinator(context, db)
                val survivingScheduleId = UUID.randomUUID().toString()
                val (firstReminderId, secondReminderId, survivingReminderId) =
                    scheduleBatchPurgeFixtures(coordinator, survivingScheduleId, now)
                assertEquals(6, indexStore.readEntries().size)
                assertEquals(6, coordinator.armedDirectBootCount.value)

                indexStore.resetIndexWriteCountForTesting()

                val deletedCount =
                    coordinator.purgeRemindersForSourceMessageIds(
                        sourceMessageIds = listOf(101L, 102L),
                        nowEpochMillis = now + 1_000L,
                    )

                assertEquals(2, deletedCount)
                assertEquals(1L, indexStore.indexWriteCountForTesting())
                val remainingEntries = indexStore.readEntries()
                assertEquals(listOf(survivingScheduleId.lowercase()), remainingEntries.map { it.scheduleUuid })
                assertEquals(remainingEntries.size, coordinator.armedDirectBootCount.value)
                assertNull(db.reminderScheduleDao().getReminderWithSchedules(firstReminderId))
                assertNull(db.reminderScheduleDao().getReminderWithSchedules(secondReminderId))
                assertEquals(
                    survivingReminderId,
                    db
                        .reminderScheduleDao()
                        .getReminderWithSchedules(survivingReminderId)
                        ?.reminder
                        ?.reminderId,
                )
            } finally {
                db.close()
            }
        }

    private suspend fun scheduleBatchPurgeFixtures(
        coordinator: DirectBootScheduleCoordinator,
        survivingScheduleId: String,
        now: Long,
    ): Triple<String, String, String> {
        val firstReminderId = UUID.randomUUID().toString()
        val secondReminderId = UUID.randomUUID().toString()
        val survivingReminderId = UUID.randomUUID().toString()
        coordinator.scheduleReminder(
            reminderId = firstReminderId,
            reminderType = ReminderType.CUSTOM,
            title = "Bill due soon",
            eventEpochMillis = now + 14_400_000L,
            triggerEpochMillisList = listOf(now + 3_600_000L, now + 7_200_000L),
            nowEpochMillis = now,
            sourceMessageId = 101L,
        )
        coordinator.scheduleReminder(
            reminderId = secondReminderId,
            reminderType = ReminderType.BILL,
            title = "Card autopay alert",
            eventEpochMillis = now + 21_600_000L,
            triggerEpochMillisList = listOf(now + 5_400_000L, now + 10_800_000L, now + 18_000_000L),
            nowEpochMillis = now,
            sourceMessageId = 102L,
        )
        coordinator.scheduleReminder(
            reminderId = survivingReminderId,
            scheduleId = survivingScheduleId,
            reminderType = ReminderType.CUSTOM,
            title = "Surviving reminder",
            eventEpochMillis = now + 28_800_000L,
            triggerEpochMillis = now + 9_000_000L,
            nowEpochMillis = now,
            sourceMessageId = 203L,
        )
        return Triple(firstReminderId, secondReminderId, survivingReminderId)
    }

    private suspend fun markSmsVaultOwned(
        db: PrivateSmsDatabase,
        smsRowId: Long,
        now: Long,
    ) {
        val metaId =
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10L,
                    address = "+919800001234",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = smsRowId,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = "Vaulted",
                    previewSummary = "",
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        db.vaultTrashDao().upsertSuppressionTombstone(
            SuppressionTombstoneEntity(
                messageMetaId = metaId,
                protocol = MessageProtocol.SMS,
                suppressedProviderId = smsRowId,
                suppressedProviderUri = "content://sms/$smsRowId",
                envelopeFingerprint = "fp-$smsRowId",
                ownershipState = MessageStorageState.VAULT_OWNED,
                createdAtMillis = now,
            ),
        )
    }

    private fun createCoordinator(
        context: Context,
        db: PrivateSmsDatabase,
    ): Pair<DirectBootScheduleCoordinator, DirectBootTriggerIndexStore> {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability =
                    object : ExactAlarmCapability {
                        override fun canScheduleExactAlarms(): Boolean = true

                        override fun createRequestExactAlarmIntent(): Intent = Intent()
                    },
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider<ReminderScheduleDao> { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider<ScheduledSmsRadioDispatcher> { error("Not used in reminder tests") },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return coordinator to indexStore
    }
}
