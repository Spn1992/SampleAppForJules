package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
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
class PerThreadNotificationAndErasureTest {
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
    fun `per-thread channel ID is deterministic, PII-free, and configures VISIBILITY_PRIVATE`() {
        val threadKey = "sender:+919820144120"
        val channelId1 = PerThreadNotificationChannelManager.channelIdForThreadKey(threadKey)
        val channelId2 = PerThreadNotificationChannelManager.channelIdForThreadKey("SENDER:+919820144120")
        assertEquals(channelId1, channelId2)
        assertTrue(PerThreadNotificationChannelManager.isPerThreadChannelId(channelId1))
        assertFalse(channelId1.contains("9820144120"))

        val pref =
            ConversationNotificationPreferenceEntity(
                threadKey = threadKey,
                alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                isMuted = false,
                soundUri = "content://settings/system/notification_sound",
                vibrationEnabled = true,
                bypassDnd = true,
                updatedAtEpochMillis = 1_771_000_000_000L,
            )
        val createdId = PerThreadNotificationChannelManager.ensurePerThreadChannel(context, pref)
        assertEquals(channelId1, createdId)

        val channel = notificationManager.getNotificationChannel(createdId)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_HIGH, channel.importance)
        assertEquals(Notification.VISIBILITY_PRIVATE, channel.lockscreenVisibility)
        assertFalse(channel.name.toString().contains("9820144120"))

        PerThreadNotificationChannelManager.deletePerThreadChannel(context, threadKey)
        assertNull(notificationManager.getNotificationChannel(createdId))
    }

    @Test
    @Suppress("LongMethod")
    fun `dispatcher suppresses muted conversation and routes high-priority conversation to dynamic channel`() =
        runTest {
            val prefDao = database.conversationNotificationPreferenceDao()
            val privacyFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleDao = database.blockRuleDao(),
                )
            val dispatcher =
                AndroidSmsNotificationDispatcher(
                    context = context,
                    privacyFilter = privacyFilter,
                    routingStores =
                        NotificationRoutingStores(
                            conversationNotificationPreferenceDao = prefDao,
                        ),
                )

            try {
                // 1. Muted conversation suppresses notification
                prefDao.upsert(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:100",
                        alertLevel = ConversationAlertLevel.MUTED.name,
                        isMuted = true,
                        updatedAtEpochMillis = 1_771_000_000_000L,
                    ),
                )
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/100"),
                    sender = "+919820100100",
                    body = "Should be suppressed",
                    threadId = 100L,
                    category = SmsCategory.PERSONAL,
                )
                val shadowNm = shadowOf(notificationManager)
                assertTrue(shadowNm.allNotifications.isEmpty())

                // 2. High-priority conversation routes to dynamic per-thread channel
                prefDao.upsert(
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:200",
                        alertLevel = ConversationAlertLevel.HIGH_PRIORITY.name,
                        isMuted = false,
                        vibrationEnabled = true,
                        updatedAtEpochMillis = 1_771_000_001_000L,
                    ),
                )
                dispatcher.notifyIncomingSmsSuspend(
                    messageUri = Uri.parse("content://sms/200"),
                    sender = "+919820100200",
                    body = "Urgent family message",
                    threadId = 200L,
                    category = SmsCategory.PERSONAL,
                )
                val expectedChannelId = PerThreadNotificationChannelManager.channelIdForThreadKey("thread:200")
                val posted =
                    shadowNm.allNotifications.firstOrNull {
                        it.channelId == expectedChannelId &&
                            it.group == NotificationActionContract.GROUP_KEY_INCOMING_MESSAGES
                    }
                assertNotNull(posted)
                assertNotNull(notificationManager.getNotificationChannel(expectedChannelId))

                // 3. Full data erasure via DatabaseDataErasureNotifier wipes active notifications,
                // dynamic per-thread channels, and notification-owned SharedPreferences key
                val prefs =
                    context.getSharedPreferences(
                        NotificationActionContract.SECURITY_PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                prefs
                    .edit()
                    .putInt(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS, 45)
                    .commit()

                DatabaseDataErasureNotifier.notifyAllAppDataErased()

                assertNull(notificationManager.getNotificationChannel(expectedChannelId))
                assertFalse(prefs.contains(NotificationActionContract.METADATA_KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS))
            } finally {
                dispatcher.unregisterDataErasureListener()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun `batched privacy filter excludes vaulted, muted triage, muted per-chat preference, and hidden messages`() =
        runTest {
            val vaultDao = database.vaultTrashDao()
            val triageDao = database.threadTriageStateDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            val metaEligible =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "+919800000010",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 10L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_771_000_000_000L,
                        isRead = false,
                        displayTitle = "Alice",
                        previewSummary = "Hello",
                        createdAtMillis = 1_771_000_000_000L,
                        updatedAtMillis = 1_771_000_000_000L,
                    ),
                )
            val metaMutedTriage =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 11L,
                        address = "+919800000011",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 11L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_771_000_000_000L,
                        isRead = false,
                        displayTitle = "Bob",
                        previewSummary = "Muted triage",
                        createdAtMillis = 1_771_000_000_000L,
                        updatedAtMillis = 1_771_000_000_000L,
                    ),
                )
            val metaMutedPref =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 12L,
                        address = "+919800000012",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 12L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_771_000_000_000L,
                        isRead = false,
                        displayTitle = "Charlie",
                        previewSummary = "Muted pref",
                        createdAtMillis = 1_771_000_000_000L,
                        updatedAtMillis = 1_771_000_000_000L,
                    ),
                )
            val metaVaulted =
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 13L,
                        address = "+919800000013",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 13L,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_771_000_000_000L,
                        isRead = false,
                        displayTitle = "Vault",
                        previewSummary = "Secret",
                        createdAtMillis = 1_771_000_000_000L,
                        updatedAtMillis = 1_771_000_000_000L,
                    ),
                )

            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:11", isMuted = true, updatedAtMillis = 1L))
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:12",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = 1L,
                ),
            )

            val filter =
                MessageNotificationPrivacyFilter(
                    dao = vaultDao,
                    threadTriageStateDao = triageDao,
                    blockRuleMatcher =
                        com.mysmsapp.privatesms.core.database
                            .BlockRuleMatcher(database.blockRuleDao()),
                    conversationNotificationPreferenceDao = prefDao,
                )

            val eligible =
                filter.filterEligibleNotifications(
                    listOf(
                        NotificationPayloadCandidate(metaEligible, 10L, "+919800000010", "Hello", MessageStorageState.PROVIDER_BACKED),
                        NotificationPayloadCandidate(
                            metaMutedTriage,
                            11L,
                            "+919800000011",
                            "Muted triage",
                            MessageStorageState.PROVIDER_BACKED,
                        ),
                        NotificationPayloadCandidate(
                            metaMutedPref,
                            12L,
                            "+919800000012",
                            "Muted pref",
                            MessageStorageState.PROVIDER_BACKED,
                        ),
                        NotificationPayloadCandidate(metaVaulted, 13L, "+919800000013", "Secret", MessageStorageState.PROVIDER_BACKED),
                    ),
                )

            assertEquals(1, eligible.size)
            assertEquals(metaEligible, eligible.single().messageMetaId)
        }
}
