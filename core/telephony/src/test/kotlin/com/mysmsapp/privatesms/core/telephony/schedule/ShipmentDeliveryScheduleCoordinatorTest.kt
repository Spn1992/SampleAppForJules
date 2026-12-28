package com.mysmsapp.privatesms.core.telephony.schedule

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleDao
import com.mysmsapp.privatesms.core.database.ScheduledMessageLedgerDao
import com.mysmsapp.privatesms.core.model.DeliveryStage
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.io.File
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ShipmentDeliveryScheduleCoordinatorTest {
    private lateinit var context: Context
    private lateinit var dbFile: File
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var notificationHelper: ScheduleNotificationHelper

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(
            Manifest.permission.POST_NOTIFICATIONS,
            Manifest.permission.SEND_SMS,
        )
        context = app
        context
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }

        dbFile = File(context.cacheDir, "shipment_delivery_coordinator_test.db").apply { delete() }
        database =
            Room
                .databaseBuilder(context, PrivateSmsDatabase::class.java, dbFile.absolutePath)
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .allowMainThreadQueries()
                .build()

        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        directBootIndexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        notificationHelper = ScheduleNotificationHelper(context)
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
    }

    @After
    fun tearDown() {
        database.close()
        dbFile.delete()
    }

    @Suppress("LongMethod")
    @Test
    fun `newer shipment-keyed delivery update refreshes title, time, sourceMessageId, and replaces stale alarm`() =
        runTest {
            val coordinator = createCoordinator(testScheduler)
            val shipmentId = shipmentUuid("amazon:AWB12345")
            val t1 = 1_766_000_000_000L
            val tomorrowTrigger = t1 + 24L * 60L * 60L * 1000L
            val todayTrigger = t1 + 6L * 60L * 60L * 1000L

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        deliveryRequest(
                            shipmentId,
                            101L,
                            "Amazon",
                            DeliveryStage.SCHEDULED,
                            tomorrowTrigger,
                            "AWB12345",
                            t1,
                        ),
                    ),
                nowEpochMillis = t1,
            )
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(tomorrowTrigger, directBootIndexStore.readEntries().single().triggerEpochMillis)
            assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)

            val t2 = t1 + 3_600_000L
            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        deliveryRequest(
                            shipmentId,
                            102L,
                            "Amazon",
                            DeliveryStage.OUT_FOR_DELIVERY,
                            todayTrigger,
                            "AWB12345",
                            t2,
                        ),
                    ),
                nowEpochMillis = t2,
            )

            val refreshed = database.reminderScheduleDao().getReminderWithSchedules(shipmentId)!!
            assertEquals("Amazon Package Delivery", refreshed.reminder.title)
            assertEquals(DeliveryStage.OUT_FOR_DELIVERY.name, refreshed.reminder.deliveryStage)
            assertEquals(todayTrigger, refreshed.reminder.eventEpochMillis)
            assertEquals(102L, refreshed.reminder.sourceMessageId)
            assertEquals(t1, refreshed.reminder.createdAtEpochMillis)
            assertEquals(todayTrigger, refreshed.schedules.single().triggerEpochMillis)
            assertEquals(todayTrigger, directBootIndexStore.readEntries().single().triggerEpochMillis)
            assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)

            // Stale older update (sourceMessageId 100 < 102) must NOT regress the card
            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        deliveryRequest(
                            shipmentId,
                            100L,
                            "Amazon",
                            DeliveryStage.SCHEDULED,
                            tomorrowTrigger,
                            "AWB12345",
                            t1 - 60_000L,
                        ),
                    ),
                nowEpochMillis = t2 + 60_000L,
            )
            val afterStale = database.reminderScheduleDao().getReminderWithSchedules(shipmentId)!!
            assertEquals("Amazon Package Delivery", afterStale.reminder.title)
            assertEquals(DeliveryStage.OUT_FOR_DELIVERY.name, afterStale.reminder.deliveryStage)
            assertEquals(102L, afterStale.reminder.sourceMessageId)
        }

    @Suppress("LongMethod")
    @Test
    fun `intra-batch reverse-ordered delivery updates pick newest message and preserve dismissed or completed state`() =
        runTest {
            val coordinator = createCoordinator(testScheduler)
            val now = 1_766_100_000_000L
            val activeId = shipmentUuid("bluedart:AWB55555")
            val dismissedId = shipmentUuid("amazon:AWB66666")
            val completedId = shipmentUuid("flipkart:AWB77777")

            database.reminderScheduleDao().upsertReminders(
                listOf(
                    seedDeliveryEntity(dismissedId, 200L, "Amazon", "Dismissed", ReminderStatus.DISMISSED, now),
                    seedDeliveryEntity(completedId, 201L, "Flipkart", "Completed", ReminderStatus.COMPLETED, now),
                ),
            )

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        deliveryRequest(
                            activeId,
                            302L,
                            "Blue Dart",
                            DeliveryStage.OUT_FOR_DELIVERY,
                            now + 2 * 3_600_000L,
                            "AWB55555",
                            now,
                        ),
                        deliveryRequest(
                            activeId,
                            301L,
                            "Blue Dart",
                            DeliveryStage.SCHEDULED,
                            now + 24 * 3_600_000L,
                            "AWB55555",
                            now - 12 * 3_600_000L,
                        ),
                        deliveryRequest(
                            dismissedId,
                            303L,
                            "Amazon",
                            DeliveryStage.OUT_FOR_DELIVERY,
                            now + 3_600_000L,
                            "AWB66666",
                            now,
                        ),
                        deliveryRequest(
                            completedId,
                            304L,
                            "Flipkart",
                            DeliveryStage.OUT_FOR_DELIVERY,
                            now + 3_600_000L,
                            "AWB77777",
                            now,
                        ),
                    ),
                nowEpochMillis = now,
            )

            val dao = database.reminderScheduleDao()
            val active = dao.getReminderWithSchedules(activeId)!!.reminder
            assertEquals("Blue Dart Package Delivery", active.title)
            assertEquals(DeliveryStage.OUT_FOR_DELIVERY.name, active.deliveryStage)
            assertEquals(302L, active.sourceMessageId)

            val dismissed = dao.getReminderWithSchedules(dismissedId)!!.reminder
            assertEquals(ReminderStatus.DISMISSED.name, dismissed.status)
            assertEquals("Amazon Package Delivery · Dismissed", dismissed.title)

            val completed = dao.getReminderWithSchedules(completedId)!!.reminder
            assertEquals(ReminderStatus.COMPLETED.name, completed.status)
            assertEquals("Flipkart Package Delivery · Completed", completed.title)
        }

    private fun shipmentUuid(key: String): String = UUID.nameUUIDFromBytes("privatesms:smart-card:shipment:$key".toByteArray()).toString()

    @Suppress("LongParameterList")
    private fun deliveryRequest(
        reminderId: String,
        sourceMessageId: Long,
        provider: String,
        stage: DeliveryStage,
        eventMillis: Long,
        tracking: String,
        smsTimestampMillis: Long,
    ): ExtractedReminderRequest =
        ExtractedReminderRequest(
            reminderId = reminderId,
            sourceMessageId = sourceMessageId,
            reminderType = ReminderType.DELIVERY,
            title = "$provider Package Delivery",
            providerName = provider,
            eventEpochMillis = eventMillis,
            triggerEpochMillisList = listOf(eventMillis),
            referenceCode = "Track $tracking",
            status = ReminderStatus.ACTIVE,
            sourceMessageTimestampEpochMillis = smsTimestampMillis,
            deliveryStage = stage,
        )

    @Suppress("LongParameterList")
    private fun seedDeliveryEntity(
        reminderId: String,
        sourceMessageId: Long,
        provider: String,
        stage: String,
        status: ReminderStatus,
        now: Long,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = reminderId,
            sourceMessageId = sourceMessageId,
            reminderType = ReminderType.DELIVERY.name,
            title = "$provider Package Delivery · $stage",
            providerName = provider,
            eventEpochMillis = now + 3_600_000L,
            status = status.name,
            createdAtEpochMillis = now - 60_000L,
            updatedAtEpochMillis = now - 30_000L,
        )

    @Test
    fun `completeAutoReconciledDeliveries marks open delivery COMPLETED and cancels alarms and Direct Boot entries`() =
        runTest {
            val coordinator = createCoordinator(testScheduler)
            val now = 1_766_200_000_000L
            val deliveryId = UUID.nameUUIDFromBytes("privatesms:smart-card:shipment:amazon:AWB99999".toByteArray()).toString()
            val billId = UUID.nameUUIDFromBytes("privatesms:smart-card:sms:900:UTILITY_BILL".toByteArray()).toString()

            coordinator.scheduleExtractedReminders(
                requests =
                    listOf(
                        ExtractedReminderRequest(
                            reminderId = deliveryId,
                            sourceMessageId = 500L,
                            reminderType = ReminderType.DELIVERY,
                            title = "Amazon Package Delivery",
                            providerName = "Amazon",
                            eventEpochMillis = now + 3_600_000L,
                            triggerEpochMillisList = listOf(now + 3_600_000L),
                            referenceCode = "Track AWB99999",
                            status = ReminderStatus.ACTIVE,
                            sourceMessageTimestampEpochMillis = now,
                            deliveryStage = DeliveryStage.OUT_FOR_DELIVERY,
                        ),
                        ExtractedReminderRequest(
                            reminderId = billId,
                            sourceMessageId = 501L,
                            reminderType = ReminderType.BILL,
                            title = "BESCOM Bill",
                            providerName = "BESCOM",
                            eventEpochMillis = now + 6 * 3_600_000L,
                            triggerEpochMillisList = listOf(now + 6 * 3_600_000L),
                            amountPaise = 184_000L,
                            status = ReminderStatus.ACTIVE,
                        ),
                    ),
                nowEpochMillis = now,
            )

            val openDeliveries = coordinator.getOpenDeliveryRemindersForReconciliation()
            assertEquals(listOf(deliveryId), openDeliveries.map { it.reminderId })
            assertEquals(2, directBootIndexStore.readEntries().size)

            val completedCount =
                coordinator.completeAutoReconciledDeliveries(
                    reminderIds = listOf(deliveryId, billId),
                    nowEpochMillis = now + 60_000L,
                )
            assertEquals(1, completedCount)

            val dao = database.reminderScheduleDao()
            val completedDelivery = dao.getReminderWithSchedules(deliveryId)!!.reminder
            assertEquals(ReminderStatus.COMPLETED.name, completedDelivery.status)
            assertEquals(DeliveryStage.DELIVERED.name, completedDelivery.deliveryStage)
            assertEquals(ReminderStatus.ACTIVE.name, dao.getReminderWithSchedules(billId)!!.reminder.status)
            assertTrue(coordinator.getOpenDeliveryRemindersForReconciliation().isEmpty())

            // Only the bill trigger remains armed in Direct Boot & AlarmManager.
            assertEquals(1, directBootIndexStore.readEntries().size)
            val alarmManager = context.getSystemService(AlarmManager::class.java)
            assertEquals(1, shadowOf(alarmManager).scheduledAlarms.size)
        }

    @Test
    fun `manual completion and reopen update deliveryStage and normalize unedited legacy delivery titles`() =
        runTest {
            val coordinator = createCoordinator(testScheduler)
            val now = 1_766_300_000_000L
            val legacyUneditedId = "rem-legacy-unedited-delivery"
            val userEditedId = "rem-user-edited-delivery"

            database.reminderScheduleDao().upsertReminders(
                listOf(
                    ReminderEntity(
                        reminderId = legacyUneditedId,
                        sourceMessageId = 700L,
                        reminderType = ReminderType.DELIVERY.name,
                        title = "Amazon Package Delivery · Out for delivery",
                        providerName = "Amazon",
                        eventEpochMillis = now + 3_600_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now - 60_000L,
                        updatedAtEpochMillis = now - 30_000L,
                        userModifiedAtEpochMillis = null,
                        deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
                    ),
                    ReminderEntity(
                        reminderId = userEditedId,
                        sourceMessageId = 701L,
                        reminderType = ReminderType.DELIVERY.name,
                        title = "Gift box · Out for delivery",
                        providerName = "Amazon",
                        eventEpochMillis = now + 3_600_000L,
                        status = ReminderStatus.ACTIVE.name,
                        createdAtEpochMillis = now - 60_000L,
                        updatedAtEpochMillis = now - 30_000L,
                        userModifiedAtEpochMillis = now - 10_000L,
                        deliveryStage = DeliveryStage.OUT_FOR_DELIVERY.name,
                    ),
                ),
            )

            coordinator.markReminderCompleted(legacyUneditedId, nowEpochMillis = now)
            coordinator.markReminderCompleted(userEditedId, nowEpochMillis = now)

            val dao = database.reminderScheduleDao()
            val completedLegacy = dao.getReminderWithSchedules(legacyUneditedId)!!.reminder
            assertEquals(ReminderStatus.COMPLETED.name, completedLegacy.status)
            assertEquals(DeliveryStage.DELIVERED.name, completedLegacy.deliveryStage)
            val completedEdited = dao.getReminderWithSchedules(userEditedId)!!.reminder
            assertEquals(ReminderStatus.COMPLETED.name, completedEdited.status)
            assertEquals(DeliveryStage.DELIVERED.name, completedEdited.deliveryStage)

            coordinator.reopenReminder(legacyUneditedId, nowEpochMillis = now + 10_000L)
            coordinator.reopenReminder(userEditedId, nowEpochMillis = now + 10_000L)

            val reopenedLegacy = dao.getReminderWithSchedules(legacyUneditedId)!!.reminder
            assertEquals(ReminderStatus.ACTIVE.name, reopenedLegacy.status)
            assertEquals(DeliveryStage.SCHEDULED.name, reopenedLegacy.deliveryStage)
            assertEquals("Amazon Package Delivery", reopenedLegacy.title)

            val reopenedEdited = dao.getReminderWithSchedules(userEditedId)!!.reminder
            assertEquals(ReminderStatus.ACTIVE.name, reopenedEdited.status)
            assertEquals(DeliveryStage.SCHEDULED.name, reopenedEdited.deliveryStage)
            assertEquals("Gift box · Out for delivery", reopenedEdited.title)
        }

    private fun createCoordinator(testScheduler: TestCoroutineScheduler): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = context,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = notificationHelper,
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
            reminderDaoProvider = Provider<ReminderScheduleDao> { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider<ScheduledMessageLedgerDao> { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Not used in delivery reminder tests") },
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
}
