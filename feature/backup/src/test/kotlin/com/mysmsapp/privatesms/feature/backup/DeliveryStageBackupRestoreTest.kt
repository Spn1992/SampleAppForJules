package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestorableReminderRecord
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DeliveryStageBackupRestoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) {
            database.close()
        }
    }

    @Test
    fun ndjsonCodec_roundTripsDeliveryStage_andDecodesLegacyArchivesWithNullStage() {
        val deliveryRecord =
            NdjsonArchiveRecord.Reminder(
                record =
                    ReminderRecord(
                        id = "rem-delivery-stage",
                        title = "Amazon Package Delivery",
                        dueEpochMs = 1_769_000_000_000L,
                        reminderType = ReminderType.DELIVERY.name,
                        status = ReminderStatus.ACTIVE.name,
                        providerName = "Amazon",
                        deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
                    ),
                sourceMessageId = 31L,
                createdAtEpochMillis = 1_766_000_000_000L,
                updatedAtEpochMillis = 1_766_500_000_000L,
            )

        val baos = ByteArrayOutputStream()
        val writer = BackupArchiveNdjsonCodec.openWriter(baos)
        writer.writeRecord(deliveryRecord)
        writer.flush()

        val decodedRecords = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(ByteArrayInputStream(baos.toByteArray())) { decodedRecords.add(it) }
        val decoded = decodedRecords.single() as NdjsonArchiveRecord.Reminder
        assertEquals(DeliveryStage.OUT_FOR_DELIVERY.name, decoded.record.deliveryStage)

        val legacyJson =
            """{"type":"reminder","record":{"id":"rem-legacy-delivery","title":"Amazon Package Delivery · Out for delivery",""" +
                """"dueEpochMs":1769000000000,"reminderType":"DELIVERY","status":"ACTIVE"}}""" +
                "\n"
        val legacyDecoded = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(
            ByteArrayInputStream(legacyJson.toByteArray(StandardCharsets.UTF_8)),
        ) { legacyDecoded.add(it) }
        val legacyReminder = legacyDecoded.single() as NdjsonArchiveRecord.Reminder
        assertEquals("rem-legacy-delivery", legacyReminder.record.id)
        assertNull(legacyReminder.record.deliveryStage)
    }

    @Suppress("LongMethod")
    @Test
    fun restoreReminders_preservesDeliveryStageAndAppliesSafeDefaultsForLegacyBackups() =
        runBlocking {
            val cryptoRoot = tempFolder.newFolder("crypto_delivery_stage")
            val logger = PrivacySafeLogger()
            val providerGateway = FakeTelephonyProviderGateway()
            val dispatcherProvider = RoundTripTestDispatcherProvider(UnconfinedTestDispatcher())
            val restoreStore =
                PersistentSmsRestoreStore(
                    context = application,
                    databaseProvider = Provider { database },
                    smsRoleController = AlwaysDefaultSmsRoleController,
                    logger = logger,
                    dispatcherProvider = dispatcherProvider,
                    providerGateway = providerGateway,
                    attachmentCrypto = TinkStreamingAttachmentCrypto(cryptoRoot, PassThroughMasterKeyWrapper()),
                )

            restoreStore.replaceRemindersWithSourceLinks(
                reminders =
                    listOf(
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-delivery-ofd",
                                    title = "Amazon Package Delivery",
                                    dueEpochMs = 1_769_000_000_000L,
                                    reminderType = ReminderType.DELIVERY.name,
                                    status = ReminderStatus.ACTIVE.name,
                                    deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-delivery-completed-legacy",
                                    title = "Flipkart Package Delivery · Out for delivery",
                                    dueEpochMs = 1_769_000_000_000L,
                                    reminderType = ReminderType.DELIVERY.name,
                                    status = ReminderStatus.COMPLETED.name,
                                    deliveryStage = null,
                                ),
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-delivery-active-legacy-unedited",
                                    title = "Blue Dart Package Delivery · Out for delivery",
                                    dueEpochMs = 1_769_000_000_000L,
                                    reminderType = ReminderType.DELIVERY.name,
                                    status = ReminderStatus.ACTIVE.name,
                                    deliveryStage = null,
                                ),
                            userModifiedAtEpochMillis = null,
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-delivery-active-legacy-edited",
                                    title = "Birthday gift · Out for delivery",
                                    dueEpochMs = 1_769_000_000_000L,
                                    reminderType = ReminderType.DELIVERY.name,
                                    status = ReminderStatus.ACTIVE.name,
                                    deliveryStage = null,
                                ),
                            userModifiedAtEpochMillis = 1_766_400_000_000L,
                        ),
                        RestorableReminderRecord(
                            record =
                                ReminderRecord(
                                    id = "rem-bill",
                                    title = "BESCOM Bill",
                                    dueEpochMs = 1_769_000_000_000L,
                                    reminderType = ReminderType.BILL.name,
                                    status = ReminderStatus.ACTIVE.name,
                                    deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
                                ),
                        ),
                    ),
            )

            val dao = database.reminderScheduleDao()
            assertEquals(
                DeliveryStage.OUT_FOR_DELIVERY.name,
                dao.getReminderWithSchedules("rem-delivery-ofd")?.reminder?.deliveryStage,
            )
            assertEquals(
                DeliveryStage.DELIVERED.name,
                dao.getReminderWithSchedules("rem-delivery-completed-legacy")?.reminder?.deliveryStage,
            )
            assertEquals(
                DeliveryStage.OUT_FOR_DELIVERY.name,
                dao.getReminderWithSchedules("rem-delivery-active-legacy-unedited")?.reminder?.deliveryStage,
            )
            assertEquals(
                DeliveryStage.SCHEDULED.name,
                dao.getReminderWithSchedules("rem-delivery-active-legacy-edited")?.reminder?.deliveryStage,
            )
            assertNull(
                dao.getReminderWithSchedules("rem-bill")?.reminder?.deliveryStage,
            )
        }
}
