package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentEntity
import com.mysmsapp.privatesms.core.database.ReminderPaymentSource
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ReminderPaymentRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestorableReminderRecord
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupDataSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1046ReminderPaymentBackupRestoreTest {
    private lateinit var application: Application
    private lateinit var sourceDb: PrivateSmsDatabase
    private lateinit var targetDb: PrivateSmsDatabase
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        sourceDb = buildInMemoryDb()
        targetDb = buildInMemoryDb()
    }

    @After
    fun tearDown() {
        if (sourceDb.isOpen) sourceDb.close()
        if (targetDb.isOpen) targetDb.close()
    }

    @Test
    @Suppress("LongMethod")
    fun streamingExportAndRestore_roundTripsManualAndAutoReconciledPaymentsWithExactBalances() =
        runBlocking {
            val dueEpoch = 1_766_000_000_000L
            val reminder =
                ReminderEntity(
                    reminderId = "bill-hdfc-card",
                    sourceMessageId = null,
                    reminderType = ReminderType.BILL.name,
                    title = "HDFC Credit Card",
                    providerName = "HDFC Bank",
                    eventEpochMillis = dueEpoch,
                    amountPaise = 500_000L,
                    referenceCode = "ref-hdfc-1",
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = "FREQ=MONTHLY",
                    createdAtEpochMillis = dueEpoch - 500_000L,
                    updatedAtEpochMillis = dueEpoch - 100_000L,
                )
            val schedule =
                ReminderScheduleEntity(
                    scheduleId = "sched-hdfc-1",
                    reminderId = reminder.reminderId,
                    triggerEpochMillis = dueEpoch,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = dueEpoch - 500_000L,
                    updatedAtEpochMillis = dueEpoch - 100_000L,
                )
            val manualPayment =
                ReminderPaymentEntity(
                    paymentId = "pay-manual-1",
                    reminderId = reminder.reminderId,
                    amountPaise = 150_000L,
                    paidAtEpochMillis = dueEpoch - 200_000L,
                    sourceType = ReminderPaymentSource.MANUAL,
                    note = "UPI partial",
                    linkedTransactionId = null,
                    cycleEventEpochMillis = dueEpoch,
                    createdAtEpochMillis = dueEpoch - 199_000L,
                )
            val autoPayment =
                ReminderPaymentEntity(
                    paymentId = "pay-auto-1",
                    reminderId = reminder.reminderId,
                    amountPaise = 200_000L,
                    paidAtEpochMillis = dueEpoch - 150_000L,
                    sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                    note = null,
                    linkedTransactionId = "txn-hdfc-99",
                    cycleEventEpochMillis = dueEpoch,
                    createdAtEpochMillis = dueEpoch - 149_000L,
                )
            sourceDb.reminderScheduleDao().upsertRemindersWithSchedulesAndPaymentsBatch(
                reminders = listOf(reminder),
                schedules = listOf(schedule),
                payments = listOf(manualPayment, autoPayment),
            )

            val dataSource =
                StreamingDeviceBackupDataSource(
                    context = application,
                    database = sourceDb,
                    providerGateway = null,
                    attachmentCrypto = null,
                    createdAtEpochMs = dueEpoch,
                )
            val exportedRecords = dataSource.reminders().toList()
            assertEquals(1, exportedRecords.size)
            val serializedJson = json.encodeToString(exportedRecords.single())
            val decodedRecord = json.decodeFromString<ReminderRecord>(serializedJson)
            assertEquals(2, decodedRecord.payments.size)

            val store = buildRestoreStore(targetDb)
            store.replaceRemindersWithSourceLinks(
                reminders = listOf(RestorableReminderRecord(decodedRecord)),
                resolveSmsProviderId = { null },
            )

            val restoredBundle = targetDb.reminderScheduleDao().getReminderWithSchedules(reminder.reminderId)!!
            assertEquals(2, restoredBundle.payments.size)
            assertEquals(350_000L, restoredBundle.paidAmountPaise)
            assertEquals(150_000L, restoredBundle.remainingAmountPaise)
            val restoredById = restoredBundle.payments.associateBy { it.paymentId }
            assertEquals("UPI partial", restoredById["pay-manual-1"]?.note)
            assertEquals(ReminderPaymentSource.MANUAL, restoredById["pay-manual-1"]?.sourceType)
            assertEquals(null, restoredById["pay-manual-1"]?.linkedTransactionId)
            assertEquals(ReminderPaymentSource.AUTO_RECONCILED, restoredById["pay-auto-1"]?.sourceType)
            assertEquals("txn-hdfc-99", restoredById["pay-auto-1"]?.linkedTransactionId)
        }

    @Test
    fun legacyBackupWithoutPaymentsField_deserializesAndRestoresCleanly() =
        runBlocking {
            val legacyJson =
                """
                {
                  "id": "bill-legacy-1",
                  "title": "BESCOM Bill",
                  "dueEpochMs": 1766000000000,
                  "amountMinorUnits": 250000,
                  "reminderType": "BILL",
                  "status": "ACTIVE",
                  "schedules": []
                }
                """.trimIndent()
            val decoded = json.decodeFromString<ReminderRecord>(legacyJson)
            assertTrue(decoded.payments.isEmpty())

            val store = buildRestoreStore(targetDb)
            store.replaceRemindersWithSourceLinks(
                reminders = listOf(RestorableReminderRecord(decoded)),
                resolveSmsProviderId = { null },
            )

            val restored = targetDb.reminderScheduleDao().getReminderWithSchedules("bill-legacy-1")!!
            assertEquals("BESCOM Bill", restored.reminder.title)
            assertTrue(restored.payments.isEmpty())
            assertEquals(0L, restored.paidAmountPaise)
            assertEquals(250_000L, restored.remainingAmountPaise)
        }

    @Test
    @Suppress("LongMethod")
    fun repeatedRestore_deduplicatesByPaymentIdAndReminderLinkedTransactionId() =
        runBlocking {
            val dueEpoch = 1_766_000_000_000L
            val record =
                ReminderRecord(
                    id = "bill-dedup-1",
                    title = "Airtel Fiber",
                    dueEpochMs = dueEpoch,
                    amountMinorUnits = 400_000L,
                    payments =
                        listOf(
                            ReminderPaymentRecord(
                                paymentId = "pay-1",
                                amountPaise = 100_000L,
                                paidAtEpochMillis = dueEpoch - 20_000L,
                                sourceType = ReminderPaymentSource.MANUAL,
                                note = "First",
                                linkedTransactionId = null,
                                cycleEventEpochMillis = dueEpoch,
                                createdAtEpochMillis = dueEpoch - 19_000L,
                            ),
                            ReminderPaymentRecord(
                                paymentId = "pay-2",
                                amountPaise = 150_000L,
                                paidAtEpochMillis = dueEpoch - 10_000L,
                                sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                                note = null,
                                linkedTransactionId = "txn-airtel-1",
                                cycleEventEpochMillis = dueEpoch,
                                createdAtEpochMillis = dueEpoch - 9_000L,
                            ),
                        ),
                )

            val store = buildRestoreStore(targetDb)
            store.replaceRemindersWithSourceLinks(
                reminders = listOf(RestorableReminderRecord(record)),
                resolveSmsProviderId = { null },
            )
            // Repeat restore with same paymentId and a different paymentId colliding on (reminder_id, linked_transaction_id)
            val conflictingRetryRecord =
                record.copy(
                    payments =
                        record.payments +
                            ReminderPaymentRecord(
                                paymentId = "pay-2-duplicate-txn",
                                amountPaise = 150_000L,
                                paidAtEpochMillis = dueEpoch - 10_000L,
                                sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                                note = null,
                                linkedTransactionId = "txn-airtel-1",
                                cycleEventEpochMillis = dueEpoch,
                                createdAtEpochMillis = dueEpoch - 8_000L,
                            ),
                )
            store.replaceRemindersWithSourceLinks(
                reminders = listOf(RestorableReminderRecord(conflictingRetryRecord)),
                resolveSmsProviderId = { null },
            )

            val restored = targetDb.reminderScheduleDao().getReminderWithSchedules("bill-dedup-1")!!
            assertEquals(2, restored.payments.size)
            assertEquals(250_000L, restored.paidAmountPaise)
            assertEquals(150_000L, restored.remainingAmountPaise)
        }

    @Test
    fun restore_respectsShouldKeepExistingReminderUserEdit_andDoesNotReinsertDeletedPayments() =
        runBlocking {
            val dueEpoch = 1_766_000_000_000L
            // Local reminder has a newer userModifiedAtEpochMillis (e.g., user deleted auto-reconciled payment)
            val localReminder =
                ReminderEntity(
                    reminderId = "bill-user-edited",
                    sourceMessageId = null,
                    reminderType = ReminderType.BILL.name,
                    title = "Local Edited Bill",
                    providerName = "Axis",
                    eventEpochMillis = dueEpoch,
                    amountPaise = 300_000L,
                    referenceCode = null,
                    status = ReminderStatus.ACTIVE.name,
                    recurrenceRule = null,
                    createdAtEpochMillis = dueEpoch - 500_000L,
                    updatedAtEpochMillis = dueEpoch - 10_000L,
                    userModifiedAtEpochMillis = dueEpoch - 10_000L,
                )
            targetDb.reminderScheduleDao().upsertReminder(localReminder)

            val olderBackupRecord =
                ReminderRecord(
                    id = "bill-user-edited",
                    title = "Older Backup Title",
                    dueEpochMs = dueEpoch,
                    amountMinorUnits = 300_000L,
                    payments =
                        listOf(
                            ReminderPaymentRecord(
                                paymentId = "pay-old-auto",
                                amountPaise = 100_000L,
                                paidAtEpochMillis = dueEpoch - 200_000L,
                                sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                                linkedTransactionId = "txn-old-1",
                                cycleEventEpochMillis = dueEpoch,
                                createdAtEpochMillis = dueEpoch - 200_000L,
                            ),
                        ),
                )

            val store = buildRestoreStore(targetDb)
            store.replaceRemindersWithSourceLinks(
                reminders =
                    listOf(
                        RestorableReminderRecord(
                            record = olderBackupRecord,
                            userModifiedAtEpochMillis = dueEpoch - 100_000L,
                        ),
                    ),
                resolveSmsProviderId = { null },
            )

            val restored = targetDb.reminderScheduleDao().getReminderWithSchedules("bill-user-edited")!!
            assertEquals("Local Edited Bill", restored.reminder.title)
            assertTrue(
                "Local user edit must prevent re-inserting payments from older backup",
                restored.payments.isEmpty(),
            )
        }

    @Test
    fun restore_equalUserModifiedAt_preservesLocalReminderFieldsAndRestoresNewBackupPayments() =
        runBlocking {
            val dueEpoch = 1_766_000_000_000L
            val sharedEditAt = dueEpoch - 50_000L
            val localReminder = sampleLocalBillReminder("bill-equal-edit", "Local Edited Title", dueEpoch, 400_000L, sharedEditAt)
            val existingPayment =
                ReminderPaymentEntity(
                    paymentId = "pay-existing-1",
                    reminderId = localReminder.reminderId,
                    amountPaise = 100_000L,
                    paidAtEpochMillis = dueEpoch - 40_000L,
                    sourceType = ReminderPaymentSource.MANUAL,
                    note = "Existing",
                    linkedTransactionId = null,
                    cycleEventEpochMillis = dueEpoch,
                    createdAtEpochMillis = dueEpoch - 40_000L,
                )
            targetDb.reminderScheduleDao().upsertRemindersWithSchedulesAndPaymentsBatch(
                reminders = listOf(localReminder),
                schedules = emptyList(),
                payments = listOf(existingPayment),
            )

            val incomingBackup =
                ReminderRecord(
                    id = localReminder.reminderId,
                    title = "Backup Title Should Not Overwrite",
                    dueEpochMs = dueEpoch,
                    amountMinorUnits = 999_000L,
                    payments =
                        listOf(
                            samplePaymentRecord("pay-existing-1", 100_000L, dueEpoch - 40_000L, dueEpoch),
                            samplePaymentRecord("pay-new-from-backup", 150_000L, dueEpoch - 30_000L, dueEpoch, "txn-new-1"),
                        ),
                )

            buildRestoreStore(targetDb).replaceRemindersWithSourceLinks(
                reminders = listOf(RestorableReminderRecord(incomingBackup, userModifiedAtEpochMillis = sharedEditAt)),
                resolveSmsProviderId = { null },
            )

            val restored = targetDb.reminderScheduleDao().getReminderWithSchedules(localReminder.reminderId)!!
            assertEquals("Local Edited Title", restored.reminder.title)
            assertEquals(400_000L, restored.reminder.amountPaise)
            assertEquals(setOf("pay-existing-1", "pay-new-from-backup"), restored.payments.map { it.paymentId }.toSet())
            assertEquals(250_000L, restored.paidAmountPaise)
        }

    @Test
    fun restore_newerLocalEdit_skipsPreEditPaymentsButRestoresPostEditPaymentsAndDeduplicates() =
        runBlocking {
            val dueEpoch = 1_766_000_000_000L
            val localEditAt = dueEpoch - 20_000L
            val localReminder =
                sampleLocalBillReminder("bill-post-edit-payments", "Locally Renamed Bill", dueEpoch, 500_000L, localEditAt)
            val existingPostEditPayment =
                ReminderPaymentEntity(
                    paymentId = "pay-already-present",
                    reminderId = localReminder.reminderId,
                    amountPaise = 50_000L,
                    paidAtEpochMillis = localEditAt + 5_000L,
                    sourceType = ReminderPaymentSource.AUTO_RECONCILED,
                    note = null,
                    linkedTransactionId = "txn-already-present",
                    cycleEventEpochMillis = dueEpoch,
                    createdAtEpochMillis = localEditAt + 5_000L,
                )
            targetDb.reminderScheduleDao().upsertRemindersWithSchedulesAndPaymentsBatch(
                reminders = listOf(localReminder),
                schedules = emptyList(),
                payments = listOf(existingPostEditPayment),
            )

            val backupRecord =
                ReminderRecord(
                    id = localReminder.reminderId,
                    title = "Older Backup Title",
                    dueEpochMs = dueEpoch,
                    amountMinorUnits = 500_000L,
                    payments =
                        listOf(
                            // Pre-edit payment (createdAt <= localEditAt) must be skipped
                            samplePaymentRecord("pay-deleted-before-edit", 100_000L, localEditAt, dueEpoch, "txn-deleted-old"),
                            // Duplicate by linkedTransactionId must be deduplicated
                            samplePaymentRecord("pay-dup-txn-id", 50_000L, localEditAt + 6_000L, dueEpoch, "txn-already-present"),
                            // Post-edit payment (createdAt > localEditAt) must be restored
                            samplePaymentRecord("pay-after-local-edit", 125_000L, localEditAt + 10_000L, dueEpoch),
                        ),
                )

            buildRestoreStore(targetDb).replaceRemindersWithSourceLinks(
                reminders = listOf(RestorableReminderRecord(backupRecord, userModifiedAtEpochMillis = null)),
                resolveSmsProviderId = { null },
            )

            val restored = targetDb.reminderScheduleDao().getReminderWithSchedules(localReminder.reminderId)!!
            assertEquals("Locally Renamed Bill", restored.reminder.title)
            assertEquals(setOf("pay-already-present", "pay-after-local-edit"), restored.payments.map { it.paymentId }.toSet())
            assertEquals(175_000L, restored.paidAmountPaise)
        }

    private fun samplePaymentRecord(
        paymentId: String,
        amountPaise: Long,
        createdAt: Long,
        dueEpoch: Long,
        linkedTxnId: String? = null,
    ): ReminderPaymentRecord =
        ReminderPaymentRecord(
            paymentId = paymentId,
            amountPaise = amountPaise,
            paidAtEpochMillis = createdAt,
            sourceType = if (linkedTxnId != null) ReminderPaymentSource.AUTO_RECONCILED else ReminderPaymentSource.MANUAL,
            note = null,
            linkedTransactionId = linkedTxnId,
            cycleEventEpochMillis = dueEpoch,
            createdAtEpochMillis = createdAt,
        )

    private fun sampleLocalBillReminder(
        id: String,
        title: String,
        dueEpoch: Long,
        amountPaise: Long,
        userModifiedAt: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = null,
            reminderType = ReminderType.BILL.name,
            title = title,
            providerName = "HDFC",
            eventEpochMillis = dueEpoch,
            amountPaise = amountPaise,
            referenceCode = null,
            status = ReminderStatus.ACTIVE.name,
            recurrenceRule = null,
            createdAtEpochMillis = dueEpoch - 500_000L,
            updatedAtEpochMillis = userModifiedAt,
            userModifiedAtEpochMillis = userModifiedAt,
        )

    private fun buildInMemoryDb(): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()

    private fun buildRestoreStore(db: PrivateSmsDatabase): PersistentSmsRestoreStore =
        PersistentSmsRestoreStore(
            context = application,
            databaseProvider = Provider { db },
            smsRoleController = AlwaysDefaultSmsRoleController,
            logger = PrivacySafeLogger(),
            scheduleCoordinatorProvider = null,
            dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher()),
            providerGateway = null,
            attachmentCrypto = null,
            externalPreferencesContributors = emptySet(),
        )
}
