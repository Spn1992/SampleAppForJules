package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideDao
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class FailedNotificationSuspendTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db =
            Room
                .inMemoryDatabaseBuilder(app, PrivateSmsDatabase::class.java)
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
    fun `notifyFailedMessageSuspend resolves preview privacy mode without runBlocking and matches parity`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val suspendingStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS)
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = suspendingStore,
                )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/401"),
                recipient = "+15551234567",
                threadId = 42L,
                recipientDisplayName = "Aarav",
            )

            val notifications = shadowOf(notificationManager).allNotifications
            assertEquals(1, notifications.size)
            val text =
                notifications
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertTrue("Expected recipient display name in full-preview failed notification, got: $text", text.contains("Aarav"))
            assertEquals(1, suspendingStore.getModeCalls)
        }

    @Test
    fun `notifyFailedMessageSuspend redacts recipient when HIDE_SENDER_AND_CONTENT is enabled`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val notificationManager = context.getSystemService(NotificationManager::class.java)!!
            val suspendingStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = suspendingStore,
                )

            dispatcher.notifyFailedMessageSuspend(
                messageUri = Uri.parse("content://sms/402"),
                recipient = "+15559876543",
                threadId = 43L,
                recipientDisplayName = "Priya",
            )

            val notifications = shadowOf(notificationManager).allNotifications
            assertEquals(1, notifications.size)
            val text =
                notifications
                    .single()
                    .extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse("Recipient display name must be redacted, got: $text", text.contains("Priya"))
            assertFalse("Recipient phone number must be redacted, got: $text", text.contains("5559876543"))
        }

    @Test
    fun `notifyFailedMessageSuspend propagates CancellationException from preview preferences store`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val cancellingStore =
                object : NotificationPreviewPreferencesStore {
                    override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flowOf(NotificationPreviewPrivacyMode.DEFAULT)

                    override suspend fun getMode(): NotificationPreviewPrivacyMode {
                        yield()
                        throw CancellationException("caller cancelled")
                    }

                    override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
                        // no-op
                    }
                }
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    previewPreferencesStore = cancellingStore,
                )

            try {
                dispatcher.notifyFailedMessageSuspend(
                    messageUri = Uri.parse("content://sms/403"),
                    recipient = "+15550001111",
                    threadId = 44L,
                )
                fail("Expected CancellationException to propagate out of notifyFailedMessageSuspend")
            } catch (expected: CancellationException) {
                assertEquals("caller cancelled", expected.message)
            }
        }

    @Test
    fun `OtpClipboardAutoClearDelayResolver propagates CancellationException from AppMetadataDao`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val realDao = db.appMetadataDao()
            val cancellingDao =
                object : AppMetadataDao by realDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        yield()
                        throw CancellationException("otp delay lookup cancelled")
                    }
                }
            val stores = NotificationRoutingStores(appMetadataDao = cancellingDao)

            try {
                OtpClipboardAutoClearDelayResolver.resolveConfiguredDelaySecondsSuspend(
                    context = context,
                    stores = stores,
                )
                fail("Expected CancellationException to propagate out of OtpClipboardAutoClearDelayResolver")
            } catch (expected: CancellationException) {
                assertEquals("otp delay lookup cancelled", expected.message)
            }
        }

    @Test
    fun `NotificationSafetyAndRoutingResolver propagates CancellationException from override DAO`() =
        runTest {
            val realOverrideDao = db.singleMessageOverrideDao()
            val cancellingOverrideDao =
                object : SingleMessageOverrideDao by realOverrideDao {
                    override suspend fun getByMessageIds(messageIds: List<String>): List<SingleMessageOverrideEntity> {
                        yield()
                        throw CancellationException("routing override lookup cancelled")
                    }
                }
            val stores = NotificationRoutingStores(singleMessageOverrideDao = cancellingOverrideDao)

            try {
                NotificationSafetyAndRoutingResolver.resolveSuspend(
                    messageUri = Uri.parse("content://sms/404"),
                    sender = "+15550002222",
                    body = "Hello",
                    category = null,
                    categoryOverride = null,
                    isScamFlagged = false,
                    phishingBanner = null,
                    stores = stores,
                )
                fail("Expected CancellationException to propagate out of NotificationSafetyAndRoutingResolver")
            } catch (expected: CancellationException) {
                assertEquals("routing override lookup cancelled", expected.message)
            }
        }

    @Test
    fun `synchronous notifyFailedMessage compatibility wrapper delegates to suspending privacy mode read`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val notificationManager = context.getSystemService(NotificationManager::class.java)!!
        val suspendingStore = SuspendingPreviewPreferencesStore(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT)
        val dispatcher =
            AndroidSmsNotificationDispatcher(
                context = context,
                privacyFilter = privacyFilter,
                previewPreferencesStore = suspendingStore,
            )

        dispatcher.notifyFailedMessage(
            messageUri = Uri.parse("content://sms/405"),
            recipient = "+15551112222",
            threadId = 45L,
            recipientDisplayName = "Kiran",
        )

        val notifications = shadowOf(notificationManager).allNotifications
        assertEquals(1, notifications.size)
        val text =
            notifications
                .single()
                .extras
                .getCharSequence(Notification.EXTRA_TEXT)
                ?.toString()
                .orEmpty()
        assertFalse("Recipient display name must be redacted via sync wrapper, got: $text", text.contains("Kiran"))
        assertEquals(1, suspendingStore.getModeCalls)
    }

    private class SuspendingPreviewPreferencesStore(
        private val mode: NotificationPreviewPrivacyMode,
    ) : NotificationPreviewPreferencesStore {
        var getModeCalls: Int = 0

        override fun observeMode(): Flow<NotificationPreviewPrivacyMode> = flowOf(mode)

        override suspend fun getMode(): NotificationPreviewPrivacyMode {
            yield()
            getModeCalls += 1
            return mode
        }

        override suspend fun setMode(mode: NotificationPreviewPrivacyMode) {
            // no-op
        }
    }
}
