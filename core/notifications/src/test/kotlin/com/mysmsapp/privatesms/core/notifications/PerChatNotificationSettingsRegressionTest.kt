package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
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
class PerChatNotificationSettingsRegressionTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase
    private lateinit var notificationManager: NotificationManager

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        shadowOf(context as Application).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
        notificationManager = context.getSystemService(NotificationManager::class.java)
    }

    @After
    fun tearDown() {
        PerThreadNotificationChannelManager.deleteAllPerThreadChannels(context)
        database.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `active snooze suppresses SMS and MMS and automatic expiry clears leaked mute without reopening chat`() =
        runTest {
            var fakeNowMillis = 1_771_000_000_000L
            val snoozeUntilMillis = fakeNowMillis + 60_000L
            val appMetadataDao = database.appMetadataDao()
            val triageDao = database.threadTriageStateDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            // Simulate feature/inbox snoozeChat persistence: chat_snooze:thread_<id> + leaked isMuted = true
            appMetadataDao.upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_42",
                value = snoozeUntilMillis.toString(),
                nowMillis = fakeNowMillis,
            )
            triageDao.upsert(
                ThreadTriageStateEntity(
                    threadKey = "thread:42",
                    isMuted = true,
                    updatedAtMillis = fakeNowMillis,
                ),
            )

            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = triageDao,
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = prefDao,
                    appMetadataDao = appMetadataDao,
                    clockMillis = { fakeNowMillis },
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = appMetadataDao,
                            conversationNotificationPreferenceDao = prefDao,
                            threadTriageStateDao = triageDao,
                        ),
                    clockMillis = { fakeNowMillis },
                )

            // 1. While snooze is active, incoming SMS and MMS are suppressed
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/4201"),
                sender = "+919820144120",
                body = "Active snooze SMS",
                threadId = 42L,
                category = SmsCategory.PERSONAL,
            )
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/4202"),
                sender = "+919820144120",
                subject = "Active snooze MMS",
                retryableDownloadPending = false,
                threadId = 42L,
                category = SmsCategory.PERSONAL,
            )
            val shadowNm = shadowOf(notificationManager)
            assertTrue("Notifications must be suppressed while snooze is active", shadowNm.allNotifications.isEmpty())
            assertFalse(
                privacyFilter.shouldPostIncomingNotification(
                    threadId = 42L,
                    senderAddress = "+919820144120",
                    providerMessageUri = "content://sms/4203",
                    messageBody = "Still snoozed",
                ),
            )

            // 2. Advance clock past snooze expiry — notification fires without reopening the chat
            fakeNowMillis = snoozeUntilMillis + 1_000L
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/4204"),
                sender = "+919820144120",
                body = "After snooze expired",
                threadId = 42L,
                category = SmsCategory.PERSONAL,
            )

            val postedSms =
                shadowNm.allNotifications.firstOrNull {
                    it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES &&
                        (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull("SMS notification must fire once snooze expires", postedSms)
            assertNull(
                "Expired snooze metadata key must be deleted",
                appMetadataDao.getByKey("${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_42"),
            )
            assertFalse(
                "Leaked ThreadTriageStateEntity.isMuted must be cleared on snooze expiry",
                triageDao.getByThreadKey("thread:42")?.isMuted == true,
            )

            // 3. Subsequent MMS also alerts normally
            notificationManager.cancelAll()
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/4205"),
                sender = "+919820144120",
                subject = "Post-expiry MMS",
                retryableDownloadPending = false,
                threadId = 42L,
                category = SmsCategory.PERSONAL,
            )
            val postedMms =
                shadowNm.allNotifications.firstOrNull {
                    it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES &&
                        (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull("MMS notification must fire normally after snooze expiry", postedMms)
        }

    @Test
    @Suppress("LongMethod")
    fun `explicit mute without snooze metadata remains muted while expired snooze unmutes in privacy filter batch`() =
        runTest {
            var fakeNowMillis = 1_771_100_000_000L
            val vaultDao = database.vaultTrashDao()
            val triageDao = database.threadTriageStateDao()
            val appMetadataDao = database.appMetadataDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            val expiredMetaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 51L,
                        address = "+919800000051",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 51L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = fakeNowMillis,
                        isRead = false,
                        displayTitle = "Snoozed Expired",
                        previewSummary = "Wake up",
                        createdAtMillis = fakeNowMillis,
                        updatedAtMillis = fakeNowMillis,
                    ),
                )
            val explicitlyMutedMetaId =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 52L,
                        address = "+919800000052",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 52L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = fakeNowMillis,
                        isRead = false,
                        displayTitle = "Explicit Mute",
                        previewSummary = "Stay silent",
                        createdAtMillis = fakeNowMillis,
                        updatedAtMillis = fakeNowMillis,
                    ),
                )

            // Thread 51: snooze expired + leaked isMuted = true
            appMetadataDao.upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_51",
                value = (fakeNowMillis - 5_000L).toString(),
                nowMillis = fakeNowMillis - 10_000L,
            )
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:51", isMuted = true, updatedAtMillis = fakeNowMillis - 10_000L))

            // Thread 52: explicitly muted with no snooze key
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:52", isMuted = true, updatedAtMillis = fakeNowMillis - 10_000L))

            val filter =
                MessageNotificationPrivacyFilter(
                    dao = vaultDao,
                    threadTriageStateDao = triageDao,
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = prefDao,
                    appMetadataDao = appMetadataDao,
                    clockMillis = { fakeNowMillis },
                )

            val eligible =
                filter.filterEligibleNotifications(
                    listOf(
                        NotificationPayloadCandidate(
                            expiredMetaId,
                            51L,
                            "+919800000051",
                            "Wake up",
                            MessageStorageState.PROVIDER_BACKED,
                        ),
                        NotificationPayloadCandidate(
                            explicitlyMutedMetaId,
                            52L,
                            "+919800000052",
                            "Stay silent",
                            MessageStorageState.PROVIDER_BACKED,
                        ),
                    ),
                )

            assertEquals(1, eligible.size)
            assertEquals(expiredMetaId, eligible.single().messageMetaId)
            assertFalse(triageDao.getByThreadKey("thread:51")?.isMuted == true)
            assertTrue(triageDao.getByThreadKey("thread:52")?.isMuted == true)
        }

    @Test
    @Suppress("LongMethod")
    fun `priority and silent modes from chat_notif_mode metadata trigger isolated channels on incoming SMS and MMS`() =
        runTest {
            val nowMillis = 1_771_200_000_000L
            val appMetadataDao = database.appMetadataDao()
            val triageDao = database.threadTriageStateDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            // feature/inbox persists "PRIORITY" and "SILENT" in app_metadata under chat_notif_mode:
            appMetadataDao.upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_NOTIF_MODE_METADATA_PREFIX}thread:70",
                value = "PRIORITY",
                nowMillis = nowMillis,
            )
            appMetadataDao.upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_NOTIF_MODE_METADATA_PREFIX}thread:71",
                value = "SILENT",
                nowMillis = nowMillis,
            )

            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = triageDao,
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = prefDao,
                    appMetadataDao = appMetadataDao,
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = appMetadataDao,
                            conversationNotificationPreferenceDao = prefDao,
                            threadTriageStateDao = triageDao,
                        ),
                )
            val shadowNm = shadowOf(notificationManager)

            // 1. PRIORITY SMS
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/7001"),
                sender = "+919820100070",
                body = "Urgent check-in",
                threadId = 70L,
                category = SmsCategory.PERSONAL,
            )
            val expectedPriorityChannelId = PerThreadNotificationChannelManager.channelIdForThreadKey("thread:70")
            val prioritySmsNotif =
                shadowNm.allNotifications.firstOrNull {
                    it.channelId == expectedPriorityChannelId && (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull("PRIORITY SMS must route to isolated per-thread channel", prioritySmsNotif)
            @Suppress("DEPRECATION")
            assertEquals(NotificationCompat.PRIORITY_HIGH, prioritySmsNotif?.priority)
            val priorityChannel = notificationManager.getNotificationChannel(expectedPriorityChannelId)
            assertNotNull(priorityChannel)
            assertEquals(NotificationManager.IMPORTANCE_HIGH, priorityChannel.importance)
            assertEquals(Notification.VISIBILITY_PRIVATE, priorityChannel.lockscreenVisibility)

            // 2. PRIORITY MMS
            notificationManager.cancelAll()
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/7002"),
                sender = "+919820100070",
                subject = "Urgent photo",
                retryableDownloadPending = false,
                threadId = 70L,
                category = SmsCategory.PERSONAL,
            )
            val priorityMmsNotif =
                shadowNm.allNotifications.firstOrNull {
                    it.channelId == expectedPriorityChannelId && (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull("PRIORITY MMS must route to isolated per-thread channel", priorityMmsNotif)
            @Suppress("DEPRECATION")
            assertEquals(NotificationCompat.PRIORITY_HIGH, priorityMmsNotif?.priority)

            // 3. SILENT SMS
            notificationManager.cancelAll()
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/7101"),
                sender = "+919820100071",
                body = "Low-priority update",
                threadId = 71L,
                category = SmsCategory.PERSONAL,
            )
            val expectedSilentChannelId = PerThreadNotificationChannelManager.channelIdForThreadKey("thread:71")
            val silentSmsNotif =
                shadowNm.allNotifications.firstOrNull {
                    it.channelId == expectedSilentChannelId && (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull("SILENT SMS must route to isolated per-thread channel", silentSmsNotif)
            @Suppress("DEPRECATION")
            assertEquals(NotificationCompat.PRIORITY_LOW, silentSmsNotif?.priority)
            val silentChannel = notificationManager.getNotificationChannel(expectedSilentChannelId)
            assertNotNull(silentChannel)
            assertEquals(NotificationManager.IMPORTANCE_LOW, silentChannel.importance)
            assertNull(silentChannel.sound)
            assertFalse(silentChannel.shouldVibrate())

            // 4. SILENT MMS
            notificationManager.cancelAll()
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/7102"),
                sender = "+919820100071",
                subject = "Silent attachment",
                retryableDownloadPending = false,
                threadId = 71L,
                category = SmsCategory.PERSONAL,
            )
            val silentMmsNotif =
                shadowNm.allNotifications.firstOrNull {
                    it.channelId == expectedSilentChannelId && (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull("SILENT MMS must route to isolated per-thread channel", silentMmsNotif)
            @Suppress("DEPRECATION")
            assertEquals(NotificationCompat.PRIORITY_LOW, silentMmsNotif?.priority)
        }

    @Test
    @Suppress("LongMethod")
    fun `priority and silent modes from ConversationNotificationPreferenceDao apply to incoming SMS and MMS`() =
        runTest {
            val prefDao = database.conversationNotificationPreferenceDao()
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:80",
                    alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                    isMuted = false,
                    vibrationEnabled = true,
                    updatedAtEpochMillis = 1_771_300_000_000L,
                ),
            )
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:81",
                    alertLevel = ConversationAlertLevel.SILENT.name,
                    isMuted = false,
                    updatedAtEpochMillis = 1_771_300_000_000L,
                ),
            )

            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = prefDao,
                    appMetadataDao = database.appMetadataDao(),
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = database.appMetadataDao(),
                            conversationNotificationPreferenceDao = prefDao,
                            threadTriageStateDao = database.threadTriageStateDao(),
                        ),
                )
            val shadowNm = shadowOf(notificationManager)

            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/8001"),
                sender = "+919820100080",
                subject = "Priority DAO MMS",
                retryableDownloadPending = false,
                threadId = 80L,
                category = SmsCategory.PERSONAL,
            )
            val priorityChannelId = PerThreadNotificationChannelManager.channelIdForThreadKey("thread:80")
            val priorityMms =
                shadowNm.allNotifications.firstOrNull {
                    it.channelId == priorityChannelId && (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull(priorityMms)
            @Suppress("DEPRECATION")
            assertEquals(NotificationCompat.PRIORITY_HIGH, priorityMms?.priority)

            notificationManager.cancelAll()
            dispatcher.notifyIncomingMmsSuspend(
                mmsUri = Uri.parse("content://mms/8101"),
                sender = "+919820100081",
                subject = "Silent DAO MMS",
                retryableDownloadPending = false,
                threadId = 81L,
                category = SmsCategory.PERSONAL,
            )
            val silentChannelId = PerThreadNotificationChannelManager.channelIdForThreadKey("thread:81")
            val silentMms =
                shadowNm.allNotifications.firstOrNull {
                    it.channelId == silentChannelId && (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertNotNull(silentMms)
            @Suppress("DEPRECATION")
            assertEquals(NotificationCompat.PRIORITY_LOW, silentMms?.priority)
        }

    @Test
    @Suppress("LongMethod")
    fun `isolated per-chat channel creation and settings intent are PII-free and do not alter other personal chats`() =
        runTest {
            val chatASender = "+919820199901"
            val chatBSender = "+919820199902"

            val settingsIntentA =
                PerThreadNotificationChannelManager.buildChannelSettingsIntent(
                    context = context,
                    threadId = 901L,
                    sender = chatASender,
                    alertLevel = ConversationAlertLevel.DEFAULT,
                )
            assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, settingsIntentA.action)
            assertEquals(context.packageName, settingsIntentA.getStringExtra(Settings.EXTRA_APP_PACKAGE))
            val channelIdA = settingsIntentA.getStringExtra(Settings.EXTRA_CHANNEL_ID)
            assertNotNull(channelIdA)
            assertTrue(
                "Channel ID must use isolated thread_custom_<16 hex> format",
                channelIdA!!.matches(Regex("^thread_custom_[0-9a-f]{16}$")),
            )
            assertNotEquals(NotificationChannelRouter.CHANNEL_PERSONAL, channelIdA)
            assertFalse("Channel ID must not leak phone number", channelIdA.contains("9820199901"))

            val channelA = notificationManager.getNotificationChannel(channelIdA)
            assertNotNull(channelA)
            assertEquals(Notification.VISIBILITY_PRIVATE, channelA.lockscreenVisibility)
            assertFalse("Channel name must be PII-free", channelA.name.toString().contains("9820199901"))
            assertFalse("Channel description must be PII-free", channelA.description.orEmpty().contains("9820199901"))

            // Distinct chat gets a distinct isolated channel ID
            val channelIdC =
                PerThreadNotificationChannelManager.ensureChannelForConversation(
                    context = context,
                    threadId = 903L,
                    sender = "+919820199903",
                    alertLevel = ConversationAlertLevel.SILENT,
                )
            assertTrue(channelIdC.matches(Regex("^thread_custom_[0-9a-f]{16}$")))
            assertNotEquals(channelIdA, channelIdC)

            // Routing check: chat A (which has an existing per-thread channel) routes to channelIdA,
            // while chat B (untouched personal conversation) stays on shared messages_personal
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
                    appMetadataDao = database.appMetadataDao(),
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            appMetadataDao = database.appMetadataDao(),
                            conversationNotificationPreferenceDao = database.conversationNotificationPreferenceDao(),
                            threadTriageStateDao = database.threadTriageStateDao(),
                        ),
                )
            val shadowNm = shadowOf(notificationManager)

            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/9011"),
                sender = chatASender,
                body = "Message for customized chat A",
                threadId = 901L,
                senderDisplayName = "Alice Private",
                category = SmsCategory.PERSONAL,
            )
            dispatcher.notifyIncomingSmsSuspend(
                messageUri = Uri.parse("content://sms/9021"),
                sender = chatBSender,
                body = "Message for normal personal chat B",
                threadId = 902L,
                senderDisplayName = "Bob Personal",
                category = SmsCategory.PERSONAL,
            )

            val childNotifications =
                shadowNm.allNotifications.filter {
                    it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES &&
                        (it.flags and Notification.FLAG_GROUP_SUMMARY) == 0
                }
            assertEquals(2, childNotifications.size)
            assertTrue(
                "Chat A must route to its isolated per-thread channel",
                childNotifications.any { it.channelId == channelIdA },
            )
            assertTrue(
                "Chat B must remain unaffected on messages_personal",
                childNotifications.any { it.channelId == NotificationChannelRouter.CHANNEL_PERSONAL },
            )
        }
}
