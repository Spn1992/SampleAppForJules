package com.mysmsapp.privatesms.core.notifications

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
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
import java.util.concurrent.atomic.AtomicInteger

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

        PerThreadNotificationChannelManager.deleteChannelById(context, createdId)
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
    fun `incoming privacy filter excludes vaulted, muted triage, muted per-chat preference, and hidden messages`() =
        runTest {
            val vaultDao = database.vaultTrashDao()
            val triageDao = database.threadTriageStateDao()
            val prefDao = database.conversationNotificationPreferenceDao()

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

            assertTrue(
                filter.shouldPostIncomingNotification(
                    threadId = 10L,
                    senderAddress = "+919800000010",
                    providerMessageUri = "content://sms/10",
                    messageBody = "Hello",
                ),
            )
            assertFalse(
                filter.shouldPostIncomingNotification(
                    threadId = 11L,
                    senderAddress = "+919800000011",
                    providerMessageUri = "content://sms/11",
                    messageBody = "Muted triage",
                ),
            )
            assertFalse(
                filter.shouldPostIncomingNotification(
                    threadId = 12L,
                    senderAddress = "+919800000012",
                    providerMessageUri = "content://sms/12",
                    messageBody = "Muted pref",
                ),
            )
            assertFalse(
                filter.shouldPostIncomingNotification(
                    threadId = 13L,
                    senderAddress = "+919800000013",
                    providerMessageUri = "content://sms/13",
                    messageBody = "Secret",
                ),
            )
        }

    @Test
    @Suppress("LongMethod")
    fun `reconcileChatSnoozeState batches candidate keys into one getByKeys call for active and expired snoozes`() =
        runTest {
            val now = 1_800_000_000_000L
            val threadId = 501L
            val sender = "+919820150101"
            val snoozeKeys = PerThreadNotificationChannelManager.candidateSnoozeMetadataKeys(threadId, sender)
            val realMetadataDao = database.appMetadataDao()
            val triageDao = database.threadTriageStateDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            // Case 1: Active snooze alongside an expired legacy key -> single getByKeys, returns ACTIVE, no deletion
            realMetadataDao.upsertValue(snoozeKeys[0], (now - 60_000L).toString(), now - 120_000L)
            realMetadataDao.upsertValue(snoozeKeys[1], (now + 600_000L).toString(), now)

            val activeGetByKeyCount = AtomicInteger(0)
            val activeGetByKeysCount = AtomicInteger(0)
            val activeCountingDao =
                object : AppMetadataDao by realMetadataDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        activeGetByKeyCount.incrementAndGet()
                        return realMetadataDao.getByKey(key)
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        activeGetByKeysCount.incrementAndGet()
                        return realMetadataDao.getByKeys(keys)
                    }
                }

            val activeStatus =
                PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                    appMetadataDao = activeCountingDao,
                    threadTriageStateDao = triageDao,
                    conversationNotificationPreferenceDao = prefDao,
                    threadId = threadId,
                    sender = sender,
                    nowMillis = now,
                )
            assertEquals(ChatSnoozeStatus.ACTIVE, activeStatus)
            assertEquals(0, activeGetByKeyCount.get())
            assertEquals(1, activeGetByKeysCount.get())
            assertNotNull(realMetadataDao.getByKey(snoozeKeys[0]))
            assertNotNull(realMetadataDao.getByKey(snoozeKeys[1]))

            // Case 2: All snooze keys expired -> batched deleteByKeys, triage query/upsertAll, and pref upsertAll
            realMetadataDao.upsertValue(snoozeKeys[1], (now - 1_000L).toString(), now)
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:$threadId", isMuted = true, updatedAtMillis = now - 5_000L))
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "sender:$sender", isMuted = true, updatedAtMillis = now - 5_000L))
            triageDao.upsert(ThreadTriageStateEntity(threadKey = "thread:999", isMuted = true, updatedAtMillis = now - 5_000L))
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:$threadId",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = now - 5_000L,
                ),
            )
            prefDao.upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "sender:$sender",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    updatedAtEpochMillis = now - 5_000L,
                ),
            )

            val expiredGetByKeyCount = AtomicInteger(0)
            val expiredGetByKeysCount = AtomicInteger(0)
            val expiredDeleteByKeyCount = AtomicInteger(0)
            val expiredDeleteByKeysCount = AtomicInteger(0)
            val expiredCountingDao =
                object : AppMetadataDao by realMetadataDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        expiredGetByKeyCount.incrementAndGet()
                        return realMetadataDao.getByKey(key)
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        expiredGetByKeysCount.incrementAndGet()
                        return realMetadataDao.getByKeys(keys)
                    }

                    override suspend fun deleteByKey(key: String) {
                        expiredDeleteByKeyCount.incrementAndGet()
                        realMetadataDao.deleteByKey(key)
                    }

                    override suspend fun deleteByKeys(keys: List<String>) {
                        expiredDeleteByKeysCount.incrementAndGet()
                        realMetadataDao.deleteByKeys(keys)
                    }
                }

            val triageGetByKeyCount = AtomicInteger(0)
            val triageGetMutedStatesCount = AtomicInteger(0)
            val triageGetMutedOrNonThreadCount = AtomicInteger(0)
            val triageUpsertCount = AtomicInteger(0)
            val triageUpsertAllCount = AtomicInteger(0)
            val countingTriageDao =
                object : ThreadTriageStateDao by triageDao {
                    override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
                        triageGetByKeyCount.incrementAndGet()
                        return triageDao.getByThreadKey(threadKey)
                    }

                    override suspend fun getMutedStates(): List<ThreadTriageStateEntity> {
                        triageGetMutedStatesCount.incrementAndGet()
                        return triageDao.getMutedStates()
                    }

                    override suspend fun getMutedByThreadKeysOrNonThreadRows(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                        triageGetMutedOrNonThreadCount.incrementAndGet()
                        return triageDao.getMutedByThreadKeysOrNonThreadRows(threadKeys)
                    }

                    override suspend fun upsert(entity: ThreadTriageStateEntity) {
                        triageUpsertCount.incrementAndGet()
                        triageDao.upsert(entity)
                    }

                    override suspend fun upsertAll(entities: List<ThreadTriageStateEntity>) {
                        triageUpsertAllCount.incrementAndGet()
                        triageDao.upsertAll(entities)
                    }
                }

            val prefUpsertCount = AtomicInteger(0)
            val prefUpsertAllCount = AtomicInteger(0)
            val countingPrefDao =
                object : ConversationNotificationPreferenceDao by prefDao {
                    override suspend fun upsert(entity: ConversationNotificationPreferenceEntity) {
                        prefUpsertCount.incrementAndGet()
                        prefDao.upsert(entity)
                    }

                    override suspend fun upsertAll(entities: List<ConversationNotificationPreferenceEntity>) {
                        prefUpsertAllCount.incrementAndGet()
                        prefDao.upsertAll(entities)
                    }
                }

            val expiredStatus =
                PerThreadNotificationChannelManager.reconcileChatSnoozeState(
                    appMetadataDao = expiredCountingDao,
                    threadTriageStateDao = countingTriageDao,
                    conversationNotificationPreferenceDao = countingPrefDao,
                    threadId = threadId,
                    sender = sender,
                    nowMillis = now,
                )
            assertEquals(ChatSnoozeStatus.EXPIRED_AND_CLEARED, expiredStatus)
            assertEquals(0, expiredGetByKeyCount.get())
            assertEquals(1, expiredGetByKeysCount.get())
            assertEquals(0, expiredDeleteByKeyCount.get())
            assertEquals(1, expiredDeleteByKeysCount.get())
            assertEquals(0, triageGetByKeyCount.get())
            assertEquals(0, triageGetMutedStatesCount.get())
            assertEquals(1, triageGetMutedOrNonThreadCount.get())
            assertEquals(0, triageUpsertCount.get())
            assertEquals(1, triageUpsertAllCount.get())
            assertEquals(0, prefUpsertCount.get())
            assertEquals(1, prefUpsertAllCount.get())
            assertNull(realMetadataDao.getByKey(snoozeKeys[0]))
            assertNull(realMetadataDao.getByKey(snoozeKeys[1]))
            assertFalse(triageDao.getByThreadKey("thread:$threadId")?.isMuted ?: false)
            assertFalse(triageDao.getByThreadKey("sender:$sender")?.isMuted ?: false)
            assertTrue(triageDao.getByThreadKey("thread:999")?.isMuted ?: false)
            assertFalse(prefDao.getByThreadKey("thread:$threadId")?.isMuted ?: false)
            assertFalse(prefDao.getByThreadKey("sender:$sender")?.isMuted ?: false)
        }

    @Test
    fun `resolveEffectivePreferenceForConversation batches metadata lookup into one getByKeys call and preserves key precedence`() =
        runTest {
            val now = 1_800_000_000_000L
            val threadId = 502L
            val sender = "+919820150202"
            val realMetadataDao = database.appMetadataDao()
            val prefDao = database.conversationNotificationPreferenceDao()

            // Seed both lower-priority sender key (SILENT) and higher-priority thread key (PRIORITY)
            val candidates =
                PerThreadNotificationChannelManager.candidateNotificationModeMetadataKeys(
                    threadId = threadId,
                    sender = sender,
                )
            val highPriorityKey = candidates.first().first
            val lowPriorityKey = candidates.last().first
            realMetadataDao.upsertValue(lowPriorityKey, "SILENT", now + 10_000L)
            realMetadataDao.upsertValue(highPriorityKey, "PRIORITY", now)

            val getByKeyCount = AtomicInteger(0)
            val getByKeysCount = AtomicInteger(0)
            val countingDao =
                object : AppMetadataDao by realMetadataDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        getByKeyCount.incrementAndGet()
                        return realMetadataDao.getByKey(key)
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        getByKeysCount.incrementAndGet()
                        return realMetadataDao.getByKeys(keys)
                    }
                }

            val resolved =
                PerThreadNotificationChannelManager.resolveEffectivePreferenceForConversation(
                    preferenceDao = prefDao,
                    appMetadataDao = countingDao,
                    threadId = threadId,
                    sender = sender,
                )
            assertNotNull(resolved)
            assertEquals(ConversationAlertLevel.HIGH_PRIORITY.name, resolved!!.alertLevel)
            assertEquals("thread:$threadId", resolved.threadKey)
            assertEquals(0, getByKeyCount.get())
            assertEquals(1, getByKeysCount.get())
        }
}
