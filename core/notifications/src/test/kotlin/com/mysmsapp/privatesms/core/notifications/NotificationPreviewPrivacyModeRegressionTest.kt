package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.ResolveInfo
import android.net.Uri
import androidx.core.app.NotificationCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import kotlinx.coroutines.runBlocking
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
@Config(sdk = [34])
class NotificationPreviewPrivacyModeRegressionTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var allowAllPrivacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        allowAllPrivacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `throwing previewPreferencesStoreProvider fails closed to HIDE_SENDER_AND_CONTENT`() {
        val context = prepareContext()
        val unlockedSessionManager =
            VaultAuthSessionManager().apply {
                setAppLockEnabled(false)
            }
        val dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = Lazy { allowAllPrivacyFilter },
                vaultAuthSessionManager = Lazy { unlockedSessionManager },
                routingStores = Lazy { NotificationRoutingStores() },
                previewPreferencesStore =
                    Lazy {
                        error("Simulated encrypted preferences store failure")
                    },
            )

        dispatcher.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/601"),
            sender = "+919876543210",
            body = "Use OTP 847291 to sign in",
            subId = 1,
            threadId = 61L,
            senderDisplayName = "Aarav Sharma",
        )

        val manager = context.getSystemService(NotificationManager::class.java)!!
        val notif =
            shadowOf(manager)
                .allNotifications
                .first { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

        val title =
            notif.extras
                .getCharSequence(Notification.EXTRA_TITLE)
                ?.toString()
                .orEmpty()
        val text =
            notif.extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse("Sender must be redacted on provider failure: $title", title.contains("Aarav"))
        assertEquals("New message", text)
        assertFalse("OTP must not leak on provider failure: $text", text.contains("847291"))
        assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif))
        assertTrue(notif.actions.isNullOrEmpty())
    }

    @Test
    fun `switching from SHOW_FULL_PREVIEWS to HIDE_OTP_CODES masks previously cached MessagingStyle OTP entries`() =
        runBlocking {
            val context = prepareContext()
            val store = AppMetadataNotificationPreviewPreferencesStore(db.appMetadataDao())
            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = 1_000L,
            )

            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = allowAllPrivacyFilter,
                    previewPreferencesStore = store,
                )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/602"),
                sender = "AD-HDFCBK-S",
                body = "Use OTP 739104 to verify your login.",
                subId = 1,
                threadId = 62L,
            )

            db.appMetadataDao().upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.HIDE_OTP_CODES.name,
                nowMillis = 2_000L,
            )

            dispatcher.notifyIncomingSms(
                messageUri = Uri.parse("content://sms/inbox/603"),
                sender = "AD-HDFCBK-S",
                body = "Second update without a code.",
                subId = 1,
                threadId = 62L,
            )

            val manager = context.getSystemService(NotificationManager::class.java)!!
            val notif =
                shadowOf(manager)
                    .allNotifications
                    .last { (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0 }

            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(notif)
            assertNotNull(style)
            val messages = style!!.messages.map { it.text.toString() }
            assertEquals(2, messages.size)
            assertFalse("Cached OTP must be masked after switching to HIDE_OTP_CODES", messages[0].contains("739104"))
            assertTrue("Cached OTP entry should contain mask placeholder", messages[0].contains("••••••"))
            assertEquals("Second update without a code.", messages[1])
        }

    @Test
    fun `maskOtpCodeInText anchors alphanumeric boundaries so unrelated longer numbers are not partially masked`() {
        val masked =
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText(
                text = "Order 9123456 confirmed. Use OTP 1234 to complete login.",
                otpCode = "1234",
            )
        assertEquals("Order 9123456 confirmed. Use OTP •••••• to complete login.", masked)

        val flexibleMasked =
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText(
                text = "Account 912-3456 code is 12-34.",
                otpCode = "1234",
            )
        assertEquals("Account 912-3456 code is ••••••.", flexibleMasked)

        val fallbackMasked =
            NotificationPreviewPrivacyModeResolver.maskOtpCodeInText(
                text = "Code:OTP1234",
                otpCode = "1234",
            )
        assertEquals("Code:OTP••••••", fallbackMasked)
    }

    private fun prepareContext(): Context {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val app = context as Application
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val launchIntent =
            Intent(Intent.ACTION_MAIN).apply {
                addCategory(Intent.CATEGORY_LAUNCHER)
                `package` = context.packageName
            }
        val resolveInfo =
            ResolveInfo().apply {
                activityInfo =
                    ActivityInfo().apply {
                        packageName = context.packageName
                        name = "${context.packageName}.MainActivity"
                    }
            }
        shadowOf(context.packageManager).addResolveInfoForIntent(launchIntent, resolveInfo)
        return context
    }
}
