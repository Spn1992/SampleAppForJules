package com.mysmsapp.privatesms.core.telephony

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.ExtractedOfferCategory
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PinnedMessageEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.StarredMessageEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.model.DirectBootItemType
import com.mysmsapp.privatesms.core.model.DirectBootTriggerEntry
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsAddressEntry
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.ScheduledSmsRadioDispatcher
import com.mysmsapp.privatesms.core.telephony.schedule.SmsRadioTransport
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN292MessageDeletionCleanupCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var vaultDao: VaultTrashDao
    private lateinit var provider: AospSimulatingTelephonyProvider
    private lateinit var crypto: TinkStreamingAttachmentCrypto
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var cancelledFallbackKeys: MutableList<String>
    private lateinit var userUnlockedFlag: AtomicBoolean
    private lateinit var scheduleCoordinator: DirectBootScheduleCoordinator
    private var currentClockMillis: Long = 1_765_000_000_000L

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        vaultDao = database.vaultTrashDao()
        provider = AospSimulatingTelephonyProvider(tempFolder.newFolder("provider_mms_parts"))
        crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_files"), EphemeralAesGcmKeyWrapper())
        userUnlockedFlag = AtomicBoolean(true)
        cancelledFallbackKeys = mutableListOf()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        scheduleCoordinator = buildDirectBootScheduleCoordinator()
    }

    @After
    fun tearDown() {
        TrashPurgeWorker.testCoordinatorOverride = null
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `external SMS deletion via single-row and collection sync clears reminders, pins, stars outside Room transaction`() =
        runTest {
            val inTransaction = AtomicBoolean(false)
            val sawCleanupInsideTransaction = AtomicBoolean(false)
            val cleanupCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { smsRowIds ->
                        if (inTransaction.get()) sawCleanupInsideTransaction.set(true)
                        scheduleCoordinator.purgeRemindersForSourceMessageIds(smsRowIds, currentClockMillis)
                    },
                    isUserUnlocked = { userUnlockedFlag.get() },
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                    runInTransaction = { block ->
                        inTransaction.set(true)
                        try {
                            block()
                        } finally {
                            inTransaction.set(false)
                        }
                    },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )

            val singleSmsId = provider.seedSms(address = "AX-HDFCBK-S", body = "Credit card bill due tomorrow")
            val bulkSmsId = provider.seedSms(address = "AX-ICICIB-S", body = "Electricity bill due Friday")
            val survivingSmsId = provider.seedSms(address = "+919800001111", body = "Keep me")
            reconciler.reconcileWithProvider()

            seedReminderAndSchedule(singleSmsId)
            seedReminderAndSchedule(bulkSmsId)
            seedReminderAndSchedule(survivingSmsId)
            seedPinAndStar(threadId = 101L, canonicalId = "sms:$singleSmsId")
            seedPinAndStar(threadId = 102L, canonicalId = "sms:$bulkSmsId")
            seedPinAndStar(threadId = 103L, canonicalId = "sms:$survivingSmsId")

            // 1) Single-row external SMS deletion
            assertTrue(provider.deleteSms(singleSmsId))
            val singleReport = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$singleSmsId")
            assertEquals(1, singleReport.prunedExternallyDeletedProviderMessages)
            assertFalse(sawCleanupInsideTransaction.get())
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(singleSmsId))
                    .isEmpty(),
            )
            assertNull(database.pinnedMessageDao().getPinnedMessage(101L))
            assertFalse(database.starredMessageDao().isStarred("sms:$singleSmsId"))

            // 2) Collection sync external SMS deletion
            assertTrue(provider.deleteSms(bulkSmsId))
            val collectionReport = reconciler.reconcileWithProvider()
            assertEquals(1, collectionReport.prunedExternallyDeletedProviderMessages)
            assertFalse(sawCleanupInsideTransaction.get())
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(bulkSmsId))
                    .isEmpty(),
            )
            assertNull(database.pinnedMessageDao().getPinnedMessage(102L))
            assertFalse(database.starredMessageDao().isStarred("sms:$bulkSmsId"))

            // 3) Surviving SMS remains intact and Direct Boot index only holds its schedule
            assertEquals(
                1,
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(survivingSmsId))
                    .size,
            )
            assertNotNull(database.pinnedMessageDao().getPinnedMessage(103L))
            assertTrue(database.starredMessageDao().isStarred("sms:$survivingSmsId"))
            assertEquals(1, directBootIndexStore.readEntries().size)
            assertTrue(cancelledFallbackKeys.size >= 2)
        }

    @Test
    @Suppress("LongMethod")
    fun `external MMS deletion clears pins and stars without failing numeric SMS reminder parsing`() =
        runTest {
            val reminderPurgerCalls = AtomicInteger(0)
            val cleanupCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { _ -> reminderPurgerCalls.incrementAndGet() },
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )

            val mmsSingleId =
                provider.seedGroupMms(
                    subject = "Photo 1",
                    addresses =
                        listOf(
                            MmsAddressEntry(seqOrder = 0, address = "+919800002222", addrType = 137),
                            MmsAddressEntry(seqOrder = 1, address = "+919800002223", addrType = 151),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Photo 1",
                            ),
                        ),
                )
            val mmsBulkId =
                provider.seedGroupMms(
                    subject = "Photo 2",
                    addresses =
                        listOf(
                            MmsAddressEntry(seqOrder = 0, address = "+919800002224", addrType = 137),
                            MmsAddressEntry(seqOrder = 1, address = "+919800002225", addrType = 151),
                        ),
                    parts =
                        listOf(
                            AospSimulatingTelephonyProvider.SeedPartSpec(
                                seq = 0,
                                contentType = "text/plain",
                                textContent = "Photo 2",
                            ),
                        ),
                )
            reconciler.reconcileWithProvider()

            seedPinAndStar(threadId = 201L, canonicalId = "mms:$mmsSingleId")
            seedPinAndStar(threadId = 202L, canonicalId = "mms:$mmsBulkId")

            // Single-row MMS external deletion
            assertTrue(provider.deleteMms(mmsSingleId))
            val singleReport = reconciler.reconcileWithProvider(triggeredUri = "content://mms/$mmsSingleId")
            assertEquals(1, singleReport.prunedExternallyDeletedProviderMessages)
            assertNull(database.pinnedMessageDao().getPinnedMessage(201L))
            assertFalse(database.starredMessageDao().isStarred("mms:$mmsSingleId"))

            // Collection sync MMS external deletion
            assertTrue(provider.deleteMms(mmsBulkId))
            val bulkReport = reconciler.reconcileWithProvider()
            assertEquals(1, bulkReport.prunedExternallyDeletedProviderMessages)
            assertNull(database.pinnedMessageDao().getPinnedMessage(202L))
            assertFalse(database.starredMessageDao().isStarred("mms:$mmsBulkId"))

            // MMS-only deletions must never call SMS numeric reminder purger
            assertEquals(0, reminderPurgerCalls.get())
        }

    @Test
    fun `external sync preserves VAULT_OWNED, TRASH_OWNED, and suppressed tombstones`() =
        runTest {
            val cleanedIds = mutableListOf<String>()
            val cleanupCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { ids -> ids.forEach { cleanedIds += "sms:$it" } },
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )

            val vaultSmsId = provider.seedSms(address = "+919800003331", body = "Vault secret")
            val trashSmsId = provider.seedSms(address = "+919800003332", body = "Trash item")
            reconciler.reconcileWithProvider()

            val vaultMeta = vaultDao.findByProviderMessage(MessageProtocol.SMS, vaultSmsId)!!
            val trashMeta = vaultDao.findByProviderMessage(MessageProtocol.SMS, trashSmsId)!!
            stateMachine.lockToVault(listOf(vaultMeta.messageMetaId))
            stateMachine.moveToTrash(listOf(trashMeta.messageMetaId))
            cleanedIds.clear()

            // Re-run external sync; VAULT_OWNED and TRASH_OWNED must never be pruned
            val singleVaultReport = reconciler.reconcileWithProvider(triggeredUri = "content://sms/$vaultSmsId")
            val collectionReport = reconciler.reconcileWithProvider()
            assertEquals(0, singleVaultReport.prunedExternallyDeletedProviderMessages)
            assertEquals(1, singleVaultReport.suppressedTombstoneMatches)
            assertEquals(0, collectionReport.prunedExternallyDeletedProviderMessages)
            assertEquals(1, collectionReport.preservedVaultMessages)
            assertEquals(1, collectionReport.preservedTrashMessages)
            assertTrue(cleanedIds.isEmpty())
            assertNotNull(vaultDao.getMessageMetaById(vaultMeta.messageMetaId))
            assertNotNull(vaultDao.getMessageMetaById(trashMeta.messageMetaId))
        }

    @Test
    @Suppress("LongMethod")
    fun `lockToVault, moveToTrash, and TrashPurgeWorker clear pins, stars, reminders, passbook, and offers with retry safety`() =
        runTest {
            val cleanupCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { ids ->
                        scheduleCoordinator.purgeRemindersForSourceMessageIds(ids, currentClockMillis)
                    },
                    passbookPurger = { ids -> database.passbookDao().deleteMessagesAndDerivedByIds(ids) },
                    offerPurger = { ids -> database.extractedOfferDao().deleteBySourceSmsIdsChunked(ids) },
                    isUserUnlocked = { userUnlockedFlag.get() },
                )
            val stateMachine =
                VaultTrashStateMachine(
                    dao = vaultDao,
                    providerGateway = provider,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )
            val reconciler =
                TelephonySyncReconciler(
                    dao = vaultDao,
                    providerGateway = provider,
                    stateMachine = stateMachine,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = cleanupCoordinator,
                )

            val pVault = provider.seedSms(address = "VM-VAULT-S", body = "Vault bill due")
            val pTrash = provider.seedSms(address = "VM-TRASH-S", body = "Trash bill due")
            reconciler.reconcileWithProvider()
            val mVault = vaultDao.findByProviderMessage(MessageProtocol.SMS, pVault)!!
            val mTrash = vaultDao.findByProviderMessage(MessageProtocol.SMS, pTrash)!!

            seedPinAndStar(threadId = 301L, canonicalId = "sms:$pVault")
            seedPinAndStar(threadId = 302L, canonicalId = "sms:$pTrash")
            seedReminderAndSchedule(pVault)
            seedReminderAndSchedule(pTrash)
            seedPassbookAndOffer("sms:$pVault")
            seedPassbookAndOffer("sms:$pTrash")

            // Lock to Vault clears pin, star, reminder, passbook, offer
            stateMachine.lockToVault(listOf(mVault.messageMetaId))
            assertNull(database.pinnedMessageDao().getPinnedMessage(301L))
            assertFalse(database.starredMessageDao().isStarred("sms:$pVault"))
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(pVault))
                    .isEmpty(),
            )
            assertEquals(1, database.extractedOfferDao().countAll())

            // Move to Trash clears pin, star, reminder, passbook, offer
            stateMachine.moveToTrash(listOf(mTrash.messageMetaId))
            assertNull(database.pinnedMessageDao().getPinnedMessage(302L))
            assertFalse(database.starredMessageDao().isStarred("sms:$pTrash"))
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(pTrash))
                    .isEmpty(),
            )
            assertEquals(0, database.extractedOfferDao().countAll())

            // Re-seed pin, star, and reminder on expired TRASH_OWNED row and test TrashPurgeWorker retry + success
            val expiredTrash = vaultDao.getMessageMetaById(mTrash.messageMetaId)!!
            vaultDao.updateMessageMeta(expiredTrash.copy(purgeEligibleAtMillis = currentClockMillis - 1_000L))
            seedPinAndStar(threadId = 302L, canonicalId = "sms:$pTrash")
            seedReminderAndSchedule(pTrash)
            seedPassbookAndOffer("sms:$pTrash")

            val failFirstPassbook = AtomicInteger(1)
            val faultInjectedCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { ids ->
                        scheduleCoordinator.purgeRemindersForSourceMessageIds(ids, currentClockMillis)
                    },
                    passbookPurger = { ids ->
                        if (failFirstPassbook.getAndDecrement() > 0) {
                            throw IllegalStateException("Transient passbook failure")
                        }
                        database.passbookDao().deleteMessagesAndDerivedByIds(ids)
                    },
                    offerPurger = { ids -> database.extractedOfferDao().deleteBySourceSmsIdsChunked(ids) },
                    isUserUnlocked = { userUnlockedFlag.get() },
                )
            val factory =
                TrashPurgeWorkerFactory(
                    database = database,
                    attachmentCrypto = crypto,
                    clockMillis = { currentClockMillis },
                    deletionCleanupCoordinator = faultInjectedCoordinator,
                )
            val worker1 =
                TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                    .setWorkerFactory(factory)
                    .build()

            // First run fails in passbook -> returns retry(), message_meta retained, but pins/stars/offers/reminders STILL ran!
            assertEquals(ListenableWorker.Result.retry(), worker1.doWork())
            assertNotNull(vaultDao.getMessageMetaById(mTrash.messageMetaId))
            assertNull(database.pinnedMessageDao().getPinnedMessage(302L))
            assertFalse(database.starredMessageDao().isStarred("sms:$pTrash"))
            assertEquals(0, database.extractedOfferDao().countAll())
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(pTrash))
                    .isEmpty(),
            )

            // Retry succeeds and deletes message_meta with zero TelephonyProvider I/O
            val worker2 =
                TestListenableWorkerBuilder<TrashPurgeWorker>(context)
                    .setWorkerFactory(factory)
                    .build()
            assertEquals(ListenableWorker.Result.success(), worker2.doWork())
            assertNull(vaultDao.getMessageMetaById(mTrash.messageMetaId))
        }

    @Test
    @Suppress("LongMethod")
    fun `coordinator handles batches above 500 mixed SMS and MMS IDs, partial store failures, and locked Direct Boot state`() =
        runTest {
            val totalMixed = 650
            val mixedIds = ArrayList<String>(totalMixed)
            for (i in 1..totalMixed) {
                val canonicalId = if (i % 2 == 0) "mms:$i" else "sms:$i"
                mixedIds += canonicalId
                seedPinAndStar(threadId = 10_000L + i, canonicalId = canonicalId)
            }
            seedReminderAndSchedule(1L)
            seedReminderAndSchedule(501L)
            seedReminderAndSchedule(649L)

            // 1) Locked Direct Boot state skips reminder purger while still cleaning pins/stars; retry after unlock purges reminders
            userUnlockedFlag.set(false)
            val reminderPurgerCalls = AtomicInteger(0)
            val lockedCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    reminderPurger = { ids ->
                        reminderPurgerCalls.incrementAndGet()
                        scheduleCoordinator.purgeRemindersForSourceMessageIds(ids, currentClockMillis)
                    },
                    isUserUnlocked = { userUnlockedFlag.get() },
                )

            lockedCoordinator.cleanupDeletedMessages(mixedIds)
            assertEquals(0, reminderPurgerCalls.get())
            assertEquals(
                3,
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(1L, 501L, 649L))
                    .size,
            )
            assertTrue(database.starredMessageDao().getStarredMessageIds().isEmpty())
            assertNull(database.pinnedMessageDao().getPinnedMessage(10_001L))
            assertNull(database.pinnedMessageDao().getPinnedMessage(10_650L))

            // Retry after unlock is idempotent and purges all 3 reminders across chunks
            userUnlockedFlag.set(true)
            lockedCoordinator.cleanupDeletedMessages(mixedIds)
            assertEquals(1, reminderPurgerCalls.get())
            assertTrue(
                database
                    .reminderScheduleDao()
                    .getRemindersWithSchedulesBySourceMessageIds(listOf(1L, 501L, 649L))
                    .isEmpty(),
            )

            // 2) Partial store failure isolates remaining stores and attaches suppressed exceptions
            seedPinAndStar(threadId = 20_001L, canonicalId = "sms:777")
            seedPinAndStar(threadId = 20_002L, canonicalId = "mms:778")
            val failingCoordinator =
                MessageDeletionCleanupCoordinator(
                    pinnedMessageDao = database.pinnedMessageDao(),
                    starredMessageDao = database.starredMessageDao(),
                    passbookPurger = { throw IllegalStateException("passbook down") },
                    offerPurger = { throw IllegalArgumentException("offer down") },
                    reminderPurger = { throw UnsupportedOperationException("reminder down") },
                )
            val error =
                runCatching {
                    failingCoordinator.cleanupDeletedMessages(
                        canonicalMessageIds = listOf("sms:777", "mms:778", "sms:invalid"),
                        includePassbook = true,
                        includeOffers = true,
                    )
                }.exceptionOrNull()
            assertNotNull(error)
            assertEquals("passbook down", error?.message)
            assertEquals(2, error?.suppressedExceptions?.size)
            assertNull(database.pinnedMessageDao().getPinnedMessage(20_001L))
            assertNull(database.pinnedMessageDao().getPinnedMessage(20_002L))
            assertFalse(database.starredMessageDao().isStarred("sms:777"))
            assertFalse(database.starredMessageDao().isStarred("mms:778"))
        }

    private suspend fun seedPinAndStar(
        threadId: Long,
        canonicalId: String,
    ) {
        database.pinnedMessageDao().pinMessage(
            PinnedMessageEntity(
                threadId = threadId,
                messageId = canonicalId,
                previewText = "Preview for $canonicalId",
                messageTimestampEpochMillis = currentClockMillis - 10_000L,
                pinnedAtEpochMillis = currentClockMillis,
            ),
        )
        database.starredMessageDao().star(
            StarredMessageEntity(
                messageId = canonicalId,
                starredAtEpochMillis = currentClockMillis,
            ),
        )
    }

    private suspend fun seedReminderAndSchedule(sourceMessageId: Long) {
        val reminderId = UUID.randomUUID().toString()
        val scheduleId = UUID.randomUUID().toString()
        database.reminderScheduleDao().upsertReminder(
            ReminderEntity(
                reminderId = reminderId,
                sourceMessageId = sourceMessageId,
                reminderType = ReminderType.BILL.name,
                title = "Bill #$sourceMessageId",
                eventEpochMillis = currentClockMillis + 3_600_000L,
                status = ReminderStatus.ACTIVE.name,
                createdAtEpochMillis = currentClockMillis,
                updatedAtEpochMillis = currentClockMillis,
            ),
        )
        database.reminderScheduleDao().upsertSchedule(
            ReminderScheduleEntity(
                scheduleId = scheduleId,
                reminderId = reminderId,
                triggerEpochMillis = currentClockMillis + 3_600_000L,
                exactAlarmGranted = true,
                createdAtEpochMillis = currentClockMillis,
                updatedAtEpochMillis = currentClockMillis,
            ),
        )
        val existing = directBootIndexStore.readEntries()
        directBootIndexStore.replaceEntries(
            existing +
                DirectBootTriggerEntry(
                    scheduleUuid = scheduleId,
                    triggerEpochMillis = currentClockMillis + 3_600_000L,
                    itemType = DirectBootItemType.BILL_REMINDER,
                ),
            currentClockMillis,
        )
    }

    private suspend fun seedPassbookAndOffer(canonicalId: String) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = canonicalId,
                    senderAddress = "VM-TEST-S",
                    previewBody = "Offer $canonicalId",
                    timestampEpochMillis = currentClockMillis - 5_000L,
                    simSlot = 0,
                    category = "Promotions",
                    createdAt = currentClockMillis,
                    updatedAt = currentClockMillis,
                ),
            ),
        )
        database.extractedOfferDao().upsertAll(
            listOf(
                ExtractedOfferEntity(
                    offerId = "offer-$canonicalId",
                    sourceSmsId = canonicalId,
                    senderAddress = "VM-TEST-S",
                    merchantNormalized = "swiggy",
                    merchantDisplayName = "Swiggy",
                    couponCode = "SAVE50",
                    discountSummary = "Rs.50 off",
                    expiryEpochMillis = currentClockMillis + 86_400_000L,
                    confidence = 0.9f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = "Offer $canonicalId",
                    receivedAtEpochMillis = currentClockMillis,
                    createdAtEpochMillis = currentClockMillis,
                    updatedAtEpochMillis = currentClockMillis,
                    category = ExtractedOfferCategory.FOOD,
                ),
            ),
        )
    }

    private fun buildDirectBootScheduleCoordinator(): DirectBootScheduleCoordinator {
        val notificationHelper = ScheduleNotificationHelper(context)
        val exactAlarmCapability =
            object : ExactAlarmCapability {
                override fun canScheduleExactAlarms(): Boolean = true

                override fun createRequestExactAlarmIntent(): Intent = Intent()
            }
        val userUnlockedChecker =
            object : UserUnlockedChecker {
                override fun isUserUnlocked(): Boolean = userUnlockedFlag.get()
            }
        val fallbackWorkScheduler =
            object : FallbackWorkScheduler {
                override fun scheduleInexactFallbackWork(
                    uniqueKey: String,
                    delayMillis: Long,
                ) = Unit

                override fun cancelInexactFallbackWork(uniqueKey: String) {
                    cancelledFallbackKeys += uniqueKey
                }
            }
        lateinit var coordinatorRef: DirectBootScheduleCoordinator
        val radioDispatcher =
            ScheduledSmsRadioDispatcher(
                context = context,
                ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                smsRadioTransport =
                    object : SmsRadioTransport {
                        override fun sendSinglePart(
                            subId: Int?,
                            recipientAddress: String,
                            text: String,
                            sentIntent: PendingIntent,
                        ) = Unit

                        override fun sendMultipart(
                            subId: Int?,
                            recipientAddress: String,
                            parts: List<String>,
                            sentIntents: List<PendingIntent>,
                        ) = Unit
                    },
                providerStore =
                    TelephonySmsProviderStore(
                        context = context,
                        backgroundInboxSorter =
                            object : BackgroundInboxSorter {
                                override val sortingState: StateFlow<InboxSortingState> =
                                    MutableStateFlow(InboxSortingState.UpToDate(0))

                                override fun syncAuthorizationState() = Unit

                                override fun startInitialSortIfAuthorized() = Unit
                            },
                    ),
                smsRoleController =
                    object : SmsRoleController {
                        override val packageName: String = context.packageName
                        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

                        override fun isSmsRoleAvailable(): Boolean = true

                        override fun isSmsRoleHeld(): Boolean = true

                        override fun isNotificationsPermissionGranted(): Boolean = true

                        override fun createRequestSmsRoleIntent(): Intent = Intent()

                        override fun createAppInfoSettingsIntent(): Intent = Intent()
                    },
                coordinatorProvider = Provider { coordinatorRef },
                ioDispatcher = Dispatchers.Unconfined,
            )
        coordinatorRef =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = directBootIndexStore,
                notificationHelper = notificationHelper,
                exactAlarmCapability = exactAlarmCapability,
                userUnlockedChecker = userUnlockedChecker,
                fallbackWorkScheduler = fallbackWorkScheduler,
                reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
                ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { radioDispatcher },
                ioDispatcher = Dispatchers.Unconfined,
            )
        return coordinatorRef
    }
}
