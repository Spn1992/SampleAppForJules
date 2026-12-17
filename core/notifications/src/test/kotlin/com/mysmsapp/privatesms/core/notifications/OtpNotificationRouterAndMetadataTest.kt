package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class OtpNotificationRouterAndMetadataTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `NotificationChannelRouter extracts alphanumeric OTPs and guards amounts cards dates and refs`() {
        val mixedSms =
            "OTP for txn of Rs. 2500.00 on card XX4829 dated 14/06/2026 ref REF90812 is A7B9C2. Do not share."
        assertTrue(NotificationChannelRouter.isOtpMessage(mixedSms))
        assertEquals("A7B9C2", NotificationChannelRouter.extractOtpCode(mixedSms))
        assertEquals(
            NotificationChannelRouter.CHANNEL_OTP,
            NotificationChannelRouter.selectIncomingChannelId("AD-HDFCBK-S", mixedSms, SmsCategory.TRANSACTIONS),
        )

        val falsePositiveSms =
            "Do not share OTP. Rs. 4500.00 debited from card ending 4829 on 14/06/2026 Ref: TXN98765."
        assertFalse(NotificationChannelRouter.isOtpMessage(falsePositiveSms))
        assertNull(NotificationChannelRouter.extractOtpCode(falsePositiveSms))
        assertEquals(
            NotificationChannelRouter.CHANNEL_TRANSACTIONS,
            NotificationChannelRouter.selectIncomingChannelId("AD-HDFCBK-S", falsePositiveSms, SmsCategory.TRANSACTIONS),
        )
    }

    @Test
    fun `OTP notification attaches default expiry metadata and opt-in clipboard auto-clear extras`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        val receivedAt = 1_765_000_000_000L
        val metadata =
            OtpNotificationMetadata(
                clipboardAutoClearSeconds = 60,
                otpExpiryDurationMillis = 5L * 60L * 1000L,
                receivedAtEpochMs = receivedAt,
            )

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/901"),
            sender = "AD-HDFCBK-S",
            body = "Your verification code is 9K4M2P for Rs. 1500.00 on card XX4829.",
            subId = 1,
            threadId = 901L,
            senderDisplayName = "HDFC Bank",
            category = SmsCategory.TRANSACTIONS,
            otpMetadata = metadata,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notificationId = dispatcher.threadNotificationId(901L, "AD-HDFCBK-S")
        val notif = manager.activeNotifications.first { it.id == notificationId }.notification

        assertEquals(NotificationChannelRouter.CHANNEL_OTP, notif.channelId)
        assertEquals(5L * 60L * 1000L, notif.timeoutAfter)
        assertEquals(
            60,
            notif.extras.getInt(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1),
        )
        assertEquals(
            receivedAt,
            notif.extras.getLong(NotificationActionContract.EXTRA_OTP_RECEIVED_AT_EPOCH_MS, -1L),
        )
        assertEquals(
            receivedAt + 5L * 60L * 1000L,
            notif.extras.getLong(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS, -1L),
        )

        // Lock-screen public version remains strictly redacted
        assertNotNull(notif.publicVersion)
        assertFalse(notif.publicVersion.extras.containsKey(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS))

        val copyAction = notif.actions.first { it.title?.toString() == "Copy OTP" }
        val copyIntent = shadowOf(copyAction.actionIntent).savedIntent
        assertEquals("9K4M2P", copyIntent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE))
        assertEquals(60, copyIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))
        assertEquals(receivedAt, copyIntent.getLongExtra(NotificationActionContract.EXTRA_OTP_RECEIVED_AT_EPOCH_MS, -1L))
        assertEquals(
            receivedAt + 5L * 60L * 1000L,
            copyIntent.getLongExtra(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS, -1L),
        )

        val copyAndDeleteAction = notif.actions.first { it.title?.toString() == "Copy & Delete" }
        val copyAndDeleteIntent = shadowOf(copyAndDeleteAction.actionIntent).savedIntent
        assertEquals("9K4M2P", copyAndDeleteIntent.getStringExtra(NotificationActionContract.EXTRA_OTP_CODE))
        assertEquals(
            60,
            copyAndDeleteIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1),
        )
        assertEquals(
            receivedAt + 5L * 60L * 1000L,
            copyAndDeleteIntent.getLongExtra(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS, -1L),
        )
    }

    @Test
    fun `default OTP notification disables clipboard auto-clear by default and applies 10-minute expiry`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/902"),
            sender = "AD-AIRTEL-S",
            body = "Your OTP is 849201.",
            subId = 1,
            threadId = 902L,
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notificationId = dispatcher.threadNotificationId(902L, "AD-AIRTEL-S")
        val notif = manager.activeNotifications.first { it.id == notificationId }.notification

        assertEquals(NotificationActionContract.DEFAULT_OTP_EXPIRY_MILLIS, notif.timeoutAfter)
        assertEquals(
            0,
            notif.extras.getInt(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1),
        )
        val receivedAt = notif.extras.getLong(NotificationActionContract.EXTRA_OTP_RECEIVED_AT_EPOCH_MS, -1L)
        val expiresAt = notif.extras.getLong(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS, -1L)
        assertTrue(receivedAt > 0L)
        assertEquals(receivedAt + NotificationActionContract.DEFAULT_OTP_EXPIRY_MILLIS, expiresAt)
    }

    @Test
    fun `zero expiry duration omits expiry timestamp and timeoutAfter`() {
        val dispatcher = AndroidSmsNotificationDispatcher(context, privacyFilter)
        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/903"),
            sender = "AD-AIRTEL-S",
            body = "Your OTP is 739104.",
            subId = 1,
            threadId = 903L,
            senderDisplayName = "Airtel",
            category = null,
            otpMetadata =
                OtpNotificationMetadata(
                    clipboardAutoClearSeconds = 30,
                    otpExpiryDurationMillis = 0L,
                    receivedAtEpochMs = 1_765_000_000_000L,
                ),
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notificationId = dispatcher.threadNotificationId(903L, "AD-AIRTEL-S")
        val notif = manager.activeNotifications.first { it.id == notificationId }.notification

        assertEquals(0L, notif.timeoutAfter)
        assertFalse(notif.extras.containsKey(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS))
        val copyAction = notif.actions.first { it.title?.toString() == "Copy OTP" }
        val copyIntent = shadowOf(copyAction.actionIntent).savedIntent
        assertEquals(30, copyIntent.getIntExtra(NotificationActionContract.EXTRA_CLIPBOARD_AUTO_CLEAR_SECONDS, -1))
        assertFalse(copyIntent.hasExtra(NotificationActionContract.EXTRA_OTP_EXPIRES_AT_EPOCH_MS))
    }
}
