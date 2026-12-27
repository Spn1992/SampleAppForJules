package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telephony.SubscriptionManager
import androidx.core.app.NotificationCompat
import androidx.core.app.RemoteInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.notifications.AndroidSmsNotificationDispatcher
import com.mysmsapp.privatesms.core.notifications.MessageNotificationPrivacyFilter
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.NotificationChannelRouter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.custody.TelephonySmsProviderStore
import com.mysmsapp.privatesms.core.telephony.notifications.NotificationActionReceiver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.TestCoroutineScheduler
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationReplySignatureAndErrorTest {
    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var privacyFilter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        val app = context as Application
        shadowOf(app).grantPermissions(
            Manifest.permission.RECEIVE_SMS,
            Manifest.permission.READ_SMS,
            Manifest.permission.SEND_SMS,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        Robolectric.setupContentProvider(NotificationActionTestSmsProvider::class.java, "sms")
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
    fun `inline reply appends global signature when enabled and updates MessagingStyle with signed text`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Sent from MySMSApp", 1_000L, 1_000L),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness = createReplyHarness(testScheduler, recordedSends)
            val notifId = postIncomingNotification(harness.notifications, threadId = 101L, subId = 2)

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 101L,
                subId = 2,
                replyText = "On my way!",
            )

            val expectedBody = "On my way!\n-- Sent from MySMSApp"
            assertEquals(1, recordedSends.size)
            assertEquals(Triple(2, TEST_SENDER, expectedBody), recordedSends.single())

            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            val updatedNotif = notifManager.activeNotifications.first { it.id == notifId }.notification
            val style = NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(updatedNotif)
            assertEquals(
                expectedBody,
                style!!
                    .messages
                    .last()
                    .text
                    .toString(),
            )
        }

    @Test
    fun `inline reply prefers per-SIM signature over global signature for reply subId`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.simSignatureKey(2), "-- Work SIM", 1_000L, 1_000L),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness = createReplyHarness(testScheduler, recordedSends)
            val notifId = postIncomingNotification(harness.notifications, threadId = 102L, subId = 2)

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 102L,
                subId = 2,
                replyText = "Joining shortly",
            )

            assertEquals(1, recordedSends.size)
            assertEquals("Joining shortly\n-- Work SIM", recordedSends.single().third)
        }

    @Test
    fun `inline reply falls back to default SMS SIM signature when intent subId is invalid`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.simSignatureKey(7), "-- Default SIM 7", 1_000L, 1_000L),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val fakeSimProvider =
                object : ActiveSimProvider {
                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 7,
                                simSlotIndex = 0,
                                displayName = "SIM 1",
                                carrierName = "Carrier",
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 7

                    override fun hasReadPhoneStatePermission(): Boolean = true
                }
            val harness =
                createReplyHarness(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    activeSimProvider = fakeSimProvider,
                )
            val notifId =
                postIncomingNotification(
                    harness.notifications,
                    threadId = 103L,
                    subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                )

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 103L,
                subId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                replyText = "Got it",
            )

            assertEquals(1, recordedSends.size)
            assertEquals("Got it\n-- Default SIM 7", recordedSends.single().third)
        }

    @Test
    fun `inline reply enforces per-conversation Custom signature override over per-SIM and disabled global`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "false", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.simSignatureKey(2), "-- Work SIM", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    SmsSignatureResolver.threadSignatureKey("thread:104"),
                    SmsSignatureResolver.serializeConversationOverride(
                        ConversationSignatureOverride.Custom("-- VIP Thread"),
                    )!!,
                    1_000L,
                    1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness = createReplyHarness(testScheduler, recordedSends)
            val notifId = postIncomingNotification(harness.notifications, threadId = 104L, subId = 2)

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 104L,
                subId = 2,
                replyText = "Confirmed",
            )

            assertEquals(1, recordedSends.size)
            assertEquals("Confirmed\n-- VIP Thread", recordedSends.single().third)
        }

    @Test
    fun `inline reply omits signature when per-conversation override is Disabled or global toggle is off`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Global Sig", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(
                    SmsSignatureResolver.threadSignatureKey("thread:105"),
                    SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)!!,
                    1_000L,
                    1_000L,
                ),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness = createReplyHarness(testScheduler, recordedSends)
            val notifIdDisabledThread = postIncomingNotification(harness.notifications, threadId = 105L, subId = 1)

            harness.dispatchReply(
                notificationId = notifIdDisabledThread,
                threadId = 105L,
                subId = 1,
                replyText = "No signature here",
            )

            assertEquals("No signature here", recordedSends.last().third)

            // Now disable signatures globally and reply to a thread without a per-conversation override
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "false", 2_000L, 2_000L),
            )
            val notifIdGlobalOff = postIncomingNotification(harness.notifications, threadId = 106L, subId = 1)
            harness.dispatchReply(
                notificationId = notifIdGlobalOff,
                threadId = 106L,
                subId = 1,
                replyText = "Global off",
            )

            assertEquals("Global off", recordedSends.last().third)
        }

    @Test
    fun `inline reply guards against duplicate trailing signature`() =
        runTest {
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_SIGNATURE_ENABLED, "true", 1_000L, 1_000L),
            )
            db.appMetadataDao().upsert(
                AppMetadataEntity(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE, "-- Sig", 1_000L, 1_000L),
            )

            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness = createReplyHarness(testScheduler, recordedSends)
            val notifId = postIncomingNotification(harness.notifications, threadId = 107L, subId = 1)

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 107L,
                subId = 1,
                replyText = "Already signed\n-- Sig",
            )

            assertEquals("Already signed\n-- Sig", recordedSends.single().third)
        }

    @Test
    fun `missing default SMS role surfaces failed reply error notification instead of silently cancelling`() =
        runTest {
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness =
                createReplyHarness(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    smsRoleHeld = false,
                )
            val notifId = postIncomingNotification(harness.notifications, threadId = 201L, subId = 2)

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 201L,
                subId = 2,
                replyText = "Did this go through?",
            )

            assertTrue("SMS must not be dispatched when default SMS role is missing", recordedSends.isEmpty())

            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            assertEquals(
                "Expected exactly one active error notification (group summary cleared, reply error shown)",
                1,
                notifManager.activeNotifications.size,
            )
            val errorNotif = notifManager.activeNotifications.single()
            assertEquals(notifId, errorNotif.id)
            assertEquals(NotificationChannelRouter.CHANNEL_FAILED, errorNotif.notification.channelId)
            assertEquals(NotificationCompat.CATEGORY_ERROR, errorNotif.notification.category)
            assertNull(NotificationCompat.MessagingStyle.extractMessagingStyleFromNotification(errorNotif.notification))

            val title =
                errorNotif.notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                errorNotif.notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Message not sent", title)
            assertTrue("Expected default SMS role guidance in error body, got: $body", body.contains("default SMS app"))
            assertTrue("Expected recipient in error body, got: $body", body.contains(TEST_SENDER))
        }

    @Test
    fun `transport send failure surfaces single failed reply notification without silently cancelling`() =
        runTest {
            val recordedSends = mutableListOf<Triple<Int, String, String>>()
            val harness =
                createReplyHarness(
                    scheduler = testScheduler,
                    recordedSends = recordedSends,
                    throwOnSend = SecurityException("Radio send failure"),
                )
            val notifId = postIncomingNotification(harness.notifications, threadId = 202L, subId = 2)

            harness.dispatchReply(
                notificationId = notifId,
                threadId = 202L,
                subId = 2,
                replyText = "Retry me",
            )

            val notifManager = context.getSystemService(NotificationManager::class.java)!!
            assertEquals(
                "Expected single deduplicated error notification on transport failure",
                1,
                notifManager.activeNotifications.size,
            )
            val errorNotif = notifManager.activeNotifications.single()
            assertEquals(notifId, errorNotif.id)
            assertEquals(NotificationChannelRouter.CHANNEL_FAILED, errorNotif.notification.channelId)
            val title =
                errorNotif.notification.extras
                    .getCharSequence(Notification.EXTRA_TITLE)
                    ?.toString()
                    .orEmpty()
            val body =
                errorNotif.notification.extras
                    .getCharSequence(Notification.EXTRA_TEXT)
                    ?.toString()
                    .orEmpty()
            assertEquals("Message not sent", title)
            assertTrue("Expected failed reply recipient text, got: $body", body.contains(TEST_SENDER))
        }

    private fun postIncomingNotification(
        notifications: AndroidSmsNotificationDispatcher,
        threadId: Long,
        subId: Int,
    ): Int {
        notifications.notifyIncomingSms(
            messageUri = Uri.parse("content://sms/inbox/$threadId"),
            sender = TEST_SENDER,
            body = "Incoming message",
            subId = subId,
            threadId = threadId,
        )
        val notifManager = context.getSystemService(NotificationManager::class.java)!!
        return notifManager.activeNotifications
            .first { it.id != NotificationActionContract.GROUP_SUMMARY_NOTIFICATION_ID }
            .id
    }

    private class ReplyHarness(
        val notifications: AndroidSmsNotificationDispatcher,
        private val onDispatchReply: suspend (notificationId: Int, threadId: Long, subId: Int, replyText: String) -> Unit,
    ) {
        suspend fun dispatchReply(
            notificationId: Int,
            threadId: Long,
            subId: Int,
            replyText: String,
        ) = onDispatchReply(notificationId, threadId, subId, replyText)
    }

    private fun createReplyHarness(
        scheduler: TestCoroutineScheduler,
        recordedSends: MutableList<Triple<Int, String, String>>,
        smsRoleHeld: Boolean = true,
        throwOnSend: Throwable? = null,
        activeSimProvider: ActiveSimProvider = EmptyActiveSimProvider,
    ): ReplyHarness {
        val dispatcher = UnconfinedTestDispatcher(scheduler)
        val notifications = AndroidSmsNotificationDispatcher(context, privacyFilter)
        val store = CompletedOnboardingStore()
        val roleController = RoleStub(roleHeld = smsRoleHeld)
        val guard = TelephonyAccessGuard(store, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = store,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter = ContentResolverTelephonyInboxCounter(context, guard),
                ioDispatcher = dispatcher,
            )
        val outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = createFakeGateway(recordedSends, throwOnSend),
                notificationDispatcher = notifications,
                providerStore = TelephonySmsProviderStore(context, sorter),
                smsRoleController = roleController,
                activeSimProvider = activeSimProvider,
            )
        val threadRepo =
            AndroidTelephonyThreadRepository(
                context = context,
                accessGuard = guard,
                backgroundInboxSorter = sorter,
                ioDispatcher = dispatcher,
            )
        val receiver =
            NotificationActionReceiver(
                outboundSmsHandlerOverride = outboundHandler,
                threadRepositoryOverride = threadRepo,
                notificationDispatcherOverride = notifications,
                contactsResolverOverride = EmptyContactsResolver,
                activeSimProviderOverride = activeSimProvider,
                appMetadataDaoOverride = db.appMetadataDao(),
                asyncDispatcher = dispatcher,
            )
        return ReplyHarness(
            notifications = notifications,
            onDispatchReply = { notificationId, threadId, subId, replyText ->
                receiver.onReceive(context, buildReplyIntent(notificationId, threadId, subId, replyText))
                receiver.lastAsyncJob?.join()
            },
        )
    }

    private fun createFakeGateway(
        recordedSends: MutableList<Triple<Int, String, String>>,
        throwOnSend: Throwable?,
    ): SmsTransportGateway =
        object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) {
                throwOnSend?.let { throw it }
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntentFactory: (partIndex: Int, totalParts: Int) -> PendingIntent?,
            ) {
                throwOnSend?.let { throw it }
                recordedSends += Triple(subId, destinationAddress, body)
            }

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }

    private fun buildReplyIntent(
        notificationId: Int,
        threadId: Long,
        subId: Int,
        replyText: String,
    ): Intent {
        val replyIntent =
            Intent(NotificationActionContract.ACTION_REPLY).apply {
                putExtra(NotificationActionContract.EXTRA_SENDER, TEST_SENDER)
                putExtra(NotificationActionContract.EXTRA_THREAD_ID, threadId)
                putExtra(NotificationActionContract.EXTRA_SUB_ID, subId)
                putExtra(NotificationActionContract.EXTRA_NOTIFICATION_ID, notificationId)
            }
        val remoteInputBundle =
            Bundle().apply {
                putCharSequence(NotificationActionContract.KEY_TEXT_REPLY, replyText)
            }
        RemoteInput.addResultsToIntent(
            arrayOf(RemoteInput.Builder(NotificationActionContract.KEY_TEXT_REPLY).build()),
            replyIntent,
            remoteInputBundle,
        )
        return replyIntent
    }

    private class CompletedOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)

        override val completionState: StateFlow<OnboardingCompletionState> = state

        override suspend fun markOnboardingCompleted() = Unit

        override suspend fun resetOnboarding() = Unit
    }

    private class RoleStub(
        private val roleHeld: Boolean,
    ) : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = roleHeld

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    companion object {
        private const val TEST_SENDER = "+919876543210"
    }
}
