package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ConversationAlertLevel
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceDao
import com.mysmsapp.privatesms.core.database.ConversationNotificationPreferenceEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ThreadTriageStateDao
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN188PrivacyFilterQueryCountTest {
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    @Suppress("LongMethod")
    fun `unmuted message queries vault, preferences, metadata, and triage at most once each with zero full vault scans`() =
        runTest {
            val nowMillis = 1_765_000_000_000L
            // Seed 100 vaulted threads and 100 triage rows to verify O(1) constant query count.
            db.vaultTrashDao().upsertVaultedThreads(
                (1L..100L).map { id ->
                    VaultedThreadEntity(
                        threadId = id,
                        normalizedAddressKey = "+9197000${id.toString().padStart(5, '0')}",
                        lockedAtMillis = nowMillis,
                    )
                },
            )
            db.threadTriageStateDao().upsertAll(
                (1L..100L).map { id ->
                    ThreadTriageStateEntity(
                        threadKey = "thread:$id",
                        isMuted = id <= 10L,
                        updatedAtMillis = nowMillis,
                    )
                },
            )

            val counts = QueryCounts()
            val filter = newCountingFilter(counts, nowMillis)

            val allowed =
                filter.shouldPostIncomingNotification(
                    threadId = 500L,
                    senderAddress = "+91 98123-45678",
                    providerMessageUri = null,
                    messageBody = "Hello from unmuted contact",
                )
            assertTrue("Unmuted non-vaulted message must be allowed", allowed)
            assertEquals("Must never call getAllVaultedThreads()", 0, counts.vaultGetAllCalls.get())
            assertEquals("Vault lookup must run once via indexed query", 1, counts.vaultIndexedCalls.get())
            assertEquals("app_metadata must be queried at most once via getByKeys", 1, counts.metadataGetByKeysCalls.get())
            assertEquals("app_metadata must never loop getByKey", 0, counts.metadataGetByKeyCalls.get())
            assertEquals(
                "conversation_notification_preferences must be queried at most once",
                1,
                counts.prefGetByThreadKeysCalls.get(),
            )
            assertEquals("conversation_notification_preferences must not loop getByThreadKey", 0, counts.prefGetByThreadKeyCalls.get())
            assertEquals("thread_triage_state must be queried at most once", 1, counts.triageBatchedCalls.get())
            assertEquals("thread_triage_state must not loop getByThreadKey", 0, counts.triageGetByKeyCalls.get())
            assertEquals("thread_triage_state must not call getMutedStates separately", 0, counts.triageGetMutedCalls.get())
            assertEquals("thread_triage_state must never call getAll", 0, counts.triageGetAllCalls.get())

            // Discreet vault notification check on a vaulted thread must also avoid getAllVaultedThreads()
            counts.reset()
            val discreetAllowed =
                filter.shouldPostDiscreetVaultNotification(
                    threadId = 999L,
                    senderAddress = "+919700000042",
                    providerMessageUri = null,
                    messageBody = "Vaulted message",
                )
            assertTrue("Vaulted unmuted message must allow discreet vault alert", discreetAllowed)
            assertEquals("shouldPostDiscreetVaultNotification must never call getAllVaultedThreads()", 0, counts.vaultGetAllCalls.get())
            assertEquals("Vault lookup must run once via indexed query", 1, counts.vaultIndexedCalls.get())
            assertEquals(1, counts.metadataGetByKeysCalls.get())
            assertEquals(0, counts.metadataGetByKeyCalls.get())
            assertEquals(1, counts.prefGetByThreadKeysCalls.get())
            assertEquals(1, counts.triageBatchedCalls.get())
            assertEquals(0, counts.triageGetByKeyCalls.get())
        }

    @Test
    fun `expired snooze cleanup and chat_notif_mode MUTED preserve exact behavior with deduplicated queries`() =
        runTest {
            val nowMillis = 1_765_000_000_000L
            // Thread 601: expired snooze with leaked triage + preference mute
            db.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_601",
                value = (nowMillis - 60_000L).toString(),
                nowMillis = nowMillis - 120_000L,
            )
            db.threadTriageStateDao().upsert(
                ThreadTriageStateEntity(threadKey = "thread:601", isMuted = true, updatedAtMillis = nowMillis - 120_000L),
            )
            db.conversationNotificationPreferenceDao().upsert(
                ConversationNotificationPreferenceEntity(
                    threadKey = "thread:601",
                    alertLevel = ConversationAlertLevel.MUTED.name,
                    isMuted = true,
                    mutedUntilEpochMillis = nowMillis - 60_000L,
                    updatedAtEpochMillis = nowMillis - 120_000L,
                ),
            )

            // Thread 602: muted via chat_notif_mode metadata
            db.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_NOTIF_MODE_METADATA_PREFIX}thread:602",
                value = "MUTED",
                nowMillis = nowMillis,
            )

            val counts = QueryCounts()
            val filter = newCountingFilter(counts, nowMillis)

            assertTrue(
                "Expired snooze must be cleaned up and message allowed",
                filter.shouldPostIncomingNotification(threadId = 601L, senderAddress = "+919800000601"),
            )
            assertNull(db.appMetadataDao().getByKey("chat_snooze:thread_601"))
            assertFalse(db.threadTriageStateDao().getByThreadKey("thread:601")?.isMuted == true)
            assertFalse(db.conversationNotificationPreferenceDao().getByThreadKey("thread:601")?.isEffectivelyMuted() == true)
            assertEquals(0, counts.metadataGetByKeyCalls.get())
            assertEquals(1, counts.prefGetByThreadKeysCalls.get())

            counts.reset()
            assertFalse(
                "chat_notif_mode MUTED must suppress notification",
                filter.shouldPostIncomingNotification(threadId = 602L, senderAddress = "+919800000602"),
            )
            assertEquals(1, counts.metadataGetByKeysCalls.get())
            assertEquals(0, counts.metadataGetByKeyCalls.get())
            assertEquals(0, counts.triageBatchedCalls.get())
        }

    private fun newCountingFilter(
        counts: QueryCounts,
        nowMillis: Long,
    ): MessageNotificationPrivacyFilter {
        val realVaultDao = db.vaultTrashDao()
        val realPrefDao = db.conversationNotificationPreferenceDao()
        val realMetaDao = db.appMetadataDao()
        val realTriageDao = db.threadTriageStateDao()

        val countingVaultDao =
            object : VaultTrashDao by realVaultDao {
                override suspend fun getAllVaultedThreads(): List<VaultedThreadEntity> {
                    counts.vaultGetAllCalls.incrementAndGet()
                    return realVaultDao.getAllVaultedThreads()
                }

                override suspend fun isThreadOrNormalizedAddressVaulted(
                    threadId: Long?,
                    normalizedAddressKey: String?,
                ): Boolean {
                    counts.vaultIndexedCalls.incrementAndGet()
                    return realVaultDao.isThreadOrNormalizedAddressVaulted(threadId, normalizedAddressKey)
                }

                override suspend fun isThreadOrNormalizedAddressesVaulted(
                    threadId: Long?,
                    normalizedAddressKeys: Collection<String>,
                ): Boolean {
                    counts.vaultIndexedCalls.incrementAndGet()
                    return realVaultDao.isThreadOrNormalizedAddressesVaulted(threadId, normalizedAddressKeys)
                }
            }

        val countingPrefDao =
            object : ConversationNotificationPreferenceDao by realPrefDao {
                override suspend fun getByThreadKey(threadKey: String): ConversationNotificationPreferenceEntity? {
                    counts.prefGetByThreadKeyCalls.incrementAndGet()
                    return realPrefDao.getByThreadKey(threadKey)
                }

                override suspend fun getByThreadKeys(threadKeys: List<String>): List<ConversationNotificationPreferenceEntity> {
                    counts.prefGetByThreadKeysCalls.incrementAndGet()
                    return realPrefDao.getByThreadKeys(threadKeys)
                }
            }

        val countingMetaDao =
            object : AppMetadataDao by realMetaDao {
                override suspend fun getByKey(key: String): AppMetadataEntity? {
                    counts.metadataGetByKeyCalls.incrementAndGet()
                    return realMetaDao.getByKey(key)
                }

                override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                    counts.metadataGetByKeysCalls.incrementAndGet()
                    return realMetaDao.getByKeys(keys)
                }
            }

        val countingTriageDao =
            object : ThreadTriageStateDao by realTriageDao {
                override suspend fun getAll(): List<ThreadTriageStateEntity> {
                    counts.triageGetAllCalls.incrementAndGet()
                    return realTriageDao.getAll()
                }

                override suspend fun getByThreadKey(threadKey: String): ThreadTriageStateEntity? {
                    counts.triageGetByKeyCalls.incrementAndGet()
                    return realTriageDao.getByThreadKey(threadKey)
                }

                override suspend fun getMutedStates(): List<ThreadTriageStateEntity> {
                    counts.triageGetMutedCalls.incrementAndGet()
                    return realTriageDao.getMutedStates()
                }

                override suspend fun getByThreadKeys(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                    counts.triageBatchedCalls.incrementAndGet()
                    return realTriageDao.getByThreadKeys(threadKeys)
                }

                override suspend fun getMutedByThreadKeysOrNonThreadRows(threadKeys: List<String>): List<ThreadTriageStateEntity> {
                    counts.triageBatchedCalls.incrementAndGet()
                    return realTriageDao.getMutedByThreadKeysOrNonThreadRows(threadKeys)
                }
            }

        return MessageNotificationPrivacyFilter(
            dao = countingVaultDao,
            threadTriageStateDao = countingTriageDao,
            blockRuleMatcher = null,
            conversationNotificationPreferenceDao = countingPrefDao,
            appMetadataDao = countingMetaDao,
            clockMillis = { nowMillis },
        )
    }

    private class QueryCounts {
        val vaultGetAllCalls = AtomicInteger(0)
        val vaultIndexedCalls = AtomicInteger(0)
        val prefGetByThreadKeysCalls = AtomicInteger(0)
        val prefGetByThreadKeyCalls = AtomicInteger(0)
        val metadataGetByKeysCalls = AtomicInteger(0)
        val metadataGetByKeyCalls = AtomicInteger(0)
        val triageBatchedCalls = AtomicInteger(0)
        val triageGetByKeyCalls = AtomicInteger(0)
        val triageGetMutedCalls = AtomicInteger(0)
        val triageGetAllCalls = AtomicInteger(0)

        fun reset() {
            vaultGetAllCalls.set(0)
            vaultIndexedCalls.set(0)
            prefGetByThreadKeysCalls.set(0)
            prefGetByThreadKeyCalls.set(0)
            metadataGetByKeysCalls.set(0)
            metadataGetByKeyCalls.set(0)
            triageBatchedCalls.set(0)
            triageGetByKeyCalls.set(0)
            triageGetMutedCalls.set(0)
            triageGetAllCalls.set(0)
        }
    }
}
