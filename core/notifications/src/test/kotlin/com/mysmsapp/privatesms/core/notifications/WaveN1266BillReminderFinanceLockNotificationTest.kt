package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1266BillReminderFinanceLockNotificationTest {
    private lateinit var context: Application
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        notificationManager = context.getSystemService(NotificationManager::class.java)
        shadowOf(notificationManager).setNotificationsEnabled(true)
    }

    @Test
    fun `bill reminder is redacted and omits actions when Finance Lock is enabled and locked`() =
        runTest {
            val financeAuth = createLockedFinanceAuth()
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    financeAuthSessionManager = financeAuth,
                )

            val posted =
                helper.postHydratedReminderAlert(
                    scheduleId = "11111111-1111-4111-8111-111111111111",
                    reminderType = ReminderType.BILL,
                    title = "HDFC Credit Card Bill ₹14,250",
                    subtitle = "HDFC Bank · Ref INV-99421",
                    reminderId = "bill-rem-1",
                )

            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(ScheduleNotificationHelper.CHANNEL_BILLS, notification.channelId)
            val title =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals(context.getString(R.string.notification_redacted_bill_reminder_title), title)
            assertEquals(context.getString(R.string.notification_redacted_reminder_body), text)
            assertFalse(title.contains("HDFC", ignoreCase = true))
            assertFalse(text.contains("INV-99421", ignoreCase = true))
            assertTrue(
                "Interactive actions must be omitted while Finance Lock is locked",
                notification.actions.isNullOrEmpty(),
            )
        }

    @Test
    fun `bill reminder fails closed when Finance Lock pin storage read fails`() =
        runTest {
            val failingFinanceAuth =
                FinanceAuthSessionManager(
                    pinStore =
                        object : FinancePinStore {
                            override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                            override fun read(): FinancePinRecord = error("simulated keystore failure")

                            override fun write(record: FinancePinRecord) = Unit

                            override fun clear() = Unit
                        },
                    pbkdf2Iterations = 10_000,
                )
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    financeAuthSessionManager = failingFinanceAuth,
                )

            val posted =
                helper.postHydratedReminderAlert(
                    scheduleId = "22222222-2222-4222-8222-222222222222",
                    reminderType = ReminderType.BILL,
                    title = "Electricity Bill ₹3,120",
                    subtitle = "BESCOM · Ref CA-88210",
                    reminderId = "bill-rem-2",
                )

            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(
                context.getString(R.string.notification_redacted_bill_reminder_title),
                notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString(),
            )
            assertTrue(notification.actions.isNullOrEmpty())
        }

    @Test
    fun `bill reminder shows full details and actions when Finance Lock is unlocked or disabled`() =
        runTest {
            val financeAuth = createLockedFinanceAuth()
            financeAuth.unlockWithBiometricSuccess()
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    financeAuthSessionManager = financeAuth,
                )

            val posted =
                helper.postHydratedReminderAlert(
                    scheduleId = "33333333-3333-4333-8333-333333333333",
                    reminderType = ReminderType.BILL,
                    title = "Broadband Bill ₹999",
                    subtitle = "Airtel · Ref BB-5510",
                    reminderId = "bill-rem-3",
                )

            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            assertEquals("Broadband Bill ₹999", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertEquals("Airtel · Ref BB-5510", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            val actionTitles = notification.actions.orEmpty().map { it.title.toString() }
            assertEquals(
                listOf(
                    context.getString(
                        R.string.notification_action_snooze_duration_format,
                        context.getString(R.string.notification_snooze_short_1h),
                    ),
                    context.getString(R.string.notification_action_mark_paid),
                    context.getString(R.string.notification_action_pay_bill),
                ),
                actionTitles,
            )
        }

    @Test
    fun `non-bill reminders remain unredacted with actions when Finance Lock is locked`() =
        runTest {
            val financeAuth = createLockedFinanceAuth()
            val helper =
                ScheduleNotificationHelper(
                    context = context,
                    financeAuthSessionManager = financeAuth,
                )

            val posted =
                helper.postHydratedReminderAlert(
                    scheduleId = "44444444-4444-4444-8444-444444444444",
                    reminderType = ReminderType.TRAVEL,
                    title = "Flight 6E-204 to BLR",
                    subtitle = "IndiGo · Ref PNR99X",
                    reminderId = "travel-rem-1",
                )

            assertTrue(posted)
            val notification = shadowOf(notificationManager).allNotifications.single()
            assertEquals(ScheduleNotificationHelper.CHANNEL_REMINDERS, notification.channelId)
            assertEquals("Flight 6E-204 to BLR", notification.extras.getCharSequence(Notification.EXTRA_TITLE)?.toString())
            assertEquals("IndiGo · Ref PNR99X", notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString())
            val actionTitles = notification.actions.orEmpty().map { it.title.toString() }
            assertEquals(
                listOf(
                    context.getString(
                        R.string.notification_action_snooze_duration_format,
                        context.getString(R.string.notification_snooze_short_1h),
                    ),
                    context.getString(R.string.notification_action_mark_done),
                ),
                actionTitles,
            )
        }

    @Test
    fun `cancelActiveBillReminderNotifications cancels bills channel alerts while preserving non-bill reminders`() =
        runTest {
            val helper = ScheduleNotificationHelper(context = context)
            val dispatcher = AndroidSmsNotificationDispatcher(context = context)

            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "55555555-5555-4555-8555-555555555555",
                    reminderType = ReminderType.BILL,
                    title = "Credit Card Due",
                    subtitle = "ICICI · Ref CC-1234",
                    reminderId = "bill-rem-cancel",
                ),
            )
            assertTrue(
                helper.postHydratedReminderAlert(
                    scheduleId = "66666666-6666-4666-8666-666666666666",
                    reminderType = ReminderType.CUSTOM,
                    title = "Dentist appointment",
                    subtitle = "Clinic · 4:00 PM",
                    reminderId = "custom-rem-keep",
                ),
            )
            assertEquals(2, shadowOf(notificationManager).allNotifications.size)

            dispatcher.cancelActiveBillReminderNotifications()

            val remaining = shadowOf(notificationManager).allNotifications
            assertEquals(1, remaining.size)
            assertEquals(ScheduleNotificationHelper.CHANNEL_REMINDERS, remaining.single().channelId)
            assertEquals(
                "Dentist appointment",
                remaining
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString(),
            )
        }

    private fun createLockedFinanceAuth(): FinanceAuthSessionManager =
        FinanceAuthSessionManager(
            pinStore = InMemoryFinancePinStore(),
            pbkdf2Iterations = 10_000,
        ).apply {
            unlockWithBiometricSuccess()
            configureFinancePin("5678".toCharArray())
            setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
        }
}
