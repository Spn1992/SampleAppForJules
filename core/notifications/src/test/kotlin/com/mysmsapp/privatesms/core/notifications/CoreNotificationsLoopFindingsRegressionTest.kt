package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
class CoreNotificationsLoopFindingsRegressionTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Shadows.shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        db =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `Finding 6 - hide sensitive previews toggle enforces HIDE_SENDER_AND_CONTENT`() =
        runTest {
            val metadataDao = db.appMetadataDao()
            val store = AppMetadataNotificationPreviewPreferencesStore(metadataDao)

            // Default is HIDE_OTP_CODES when hide toggle is not enabled
            assertEquals(NotificationPreviewPrivacyMode.HIDE_OTP_CODES, store.getMode())
            assertEquals(NotificationPreviewPrivacyMode.HIDE_OTP_CODES, store.observeMode().first())

            // Enable SHOW_FULL_PREVIEWS first, then toggle notification_hide_sensitive_previews = true
            metadataDao.upsertValue(
                key = NotificationActionContract.METADATA_KEY_NOTIFICATION_PREVIEW_PRIVACY_MODE,
                value = NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS.name,
                nowMillis = 1_000L,
            )
            assertEquals(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS, store.getMode())

            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS,
                    metadataValue = "true",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            assertEquals(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT, store.getMode())
            assertEquals(NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT, store.observeMode().first())
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                NotificationPreviewPrivacyModeResolver.resolveSuspend(store, null),
            )

            // Verify dispatcher redacts both sender and body when hide toggle is active
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = MessageNotificationPrivacyFilter(db.vaultTrashDao()),
                    previewPreferencesStore = store,
                )
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/42"),
                sender = "+919876543210",
                body = "Your secret OTP is 998877",
                subId = 1,
                threadId = 7L,
                senderDisplayName = "Private Contact",
                category = SmsCategory.PERSONAL,
            )

            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val posted = Shadows.shadowOf(manager).allNotifications.lastOrNull()
            assertNotNull("Expected notification to be posted", posted)
            val title =
                posted!!
                    .extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val text =
                posted.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertFalse("Sender must be redacted when hide toggle is enabled (title=$title)", title.contains("Private Contact"))
            assertFalse("Phone number must be redacted (title=$title)", title.contains("9876543210"))
            assertFalse("Body must be redacted (text=$text)", text.contains("998877"))

            // Toggling notification_hide_sensitive_previews back to false restores SHOW_FULL_PREVIEWS
            metadataDao.upsert(
                AppMetadataEntity(
                    metadataKey = NotificationActionContract.METADATA_KEY_HIDE_NOTIFICATION_PREVIEWS,
                    metadataValue = "false",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 2_000L,
                ),
            )
            assertEquals(NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS, store.getMode())
            assertEquals(
                NotificationPreviewPrivacyMode.SHOW_FULL_PREVIEWS,
                NotificationPreviewPrivacyModeResolver.resolveSuspend(store, null),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `Finding 7 - privacy filter uses getMutedStates instead of getAll and dispatcher skips duplicate filter when pre-verified`() =
        runTest {
            val realTriageDao = db.threadTriageStateDao()
            realTriageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:+919800001234",
                    isMuted = true,
                ),
            )
            realTriageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "sender:+91 98000-05555",
                    isMuted = true,
                ),
            )
            val getAllCalls = AtomicInteger(0)
            val getByKeyCalls = AtomicInteger(0)
            val batchedTriageCalls = AtomicInteger(0)
            val spyTriageDao =
                object : ThreadTriageStateDao by realTriageDao {
                    override suspend fun getAll(): List<ThreadTriageStateEntity> {
                        getAllCalls.incrementAndGet()
                        error("MessageNotificationPrivacyFilter must not call triageDao.getAll()")
                    }

                    override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
                        getByKeyCalls.incrementAndGet()
                        return realTriageDao.getByThreadKey(threadKey)
                    }

                    override suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                        batchedTriageCalls.incrementAndGet()
                        return realTriageDao.getByThreadKeys(threadKeys)
                    }

                    override suspend fun getMutedByThreadKeysOrNonThreadRows(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                        batchedTriageCalls.incrementAndGet()
                        return realTriageDao.getMutedByThreadKeysOrNonThreadRows(threadKeys)
                    }
                }

            val filter =
                MessageNotificationPrivacyFilter(
                    dao = db.vaultTrashDao(),
                    threadTriageStateDao = spyTriageDao,
                    blockRuleDao = null,
                )

            // 1) Canonical muted sender is blocked via single batched lookup without calling getAll() or getByThreadKey()
            val canonicalMutedPermitted =
                filter.shouldPostIncomingNotification(
                    threadId = 55L,
                    senderAddress = "+91 98000 01234",
                    providerMessageUri = "content://sms/55",
                    messageBody = "Hello",
                )
            assertFalse(canonicalMutedPermitted)
            assertEquals(0, getAllCalls.get())
            assertEquals(0, getByKeyCalls.get())
            assertEquals(1, batchedTriageCalls.get())

            // 2) Non-canonical muted sender is also matched in a single batched lookup (not getAll())
            val fallbackMutedPermitted =
                filter.shouldPostIncomingNotification(
                    threadId = 57L,
                    senderAddress = "+919800005555",
                    providerMessageUri = "content://sms/57",
                    messageBody = "Hello again",
                )
            assertFalse(fallbackMutedPermitted)
            assertEquals(0, getAllCalls.get())
            assertEquals(0, getByKeyCalls.get())
            assertEquals(2, batchedTriageCalls.get())

            // 3) When privacyFilterPreVerified = true, dispatcher must NOT re-run the filter
            val getByKeyBeforeDispatch = getByKeyCalls.get()
            val batchedBeforeDispatch = batchedTriageCalls.get()
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = filter,
                )
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/56"),
                sender = "+919800009999",
                body = "Allowed message",
                subId = 1,
                threadId = 56L,
                routingOptions = IncomingNotificationRoutingOptions(privacyFilterPreVerified = true),
            )
            assertEquals(getByKeyBeforeDispatch, getByKeyCalls.get())
            assertEquals(batchedBeforeDispatch, batchedTriageCalls.get())
            assertEquals(0, getAllCalls.get())
        }

    @Test
    fun `Finding 1 - ScheduleNotificationHelper cancelReminderNotifications cancels posted schedule notifications`() =
        runTest {
            val helper = ScheduleNotificationHelper(context)
            val scheduleId = UUID.randomUUID().toString()
            val reminderId = UUID.randomUUID().toString()
            helper.postHydratedReminderAlert(
                scheduleId = scheduleId,
                reminderType = ReminderType.BILL,
                title = "Electricity bill",
                subtitle = "Due tomorrow",
                reminderId = reminderId,
            )
            val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            assertTrue(Shadows.shadowOf(manager).allNotifications.isNotEmpty())

            helper.cancelReminderNotifications(listOf(scheduleId))
            assertTrue(Shadows.shadowOf(manager).allNotifications.isEmpty())
        }
}
