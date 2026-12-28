package com.mysmsapp.privatesms.core.notifications

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PreRegisteredVaultNotificationIsolationTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var preRegisteredStore: VaultPreRegisteredContactsStore
    private lateinit var filter: MessageNotificationPrivacyFilter

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        preRegisteredStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
        filter =
            MessageNotificationPrivacyFilter(
                dao = database.vaultTrashDao(),
                threadTriageStateDao = database.threadTriageStateDao(),
                blockRuleMatcher = null,
                conversationNotificationPreferenceDao = null,
                appMetadataDao = database.appMetadataDao(),
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `pre-registered contact suppresses public, batch, and failed notifications while permitting discreet vault alerts`() =
        runTest {
            assertTrue(
                preRegisteredStore
                    .registerContact(
                        rawAddress = "+15550100001",
                        displayName = "Confidential Contact",
                        nowMillis = 1_000L,
                    ).isSuccess,
            )

            // No vaulted_thread_rule exists
            assertTrue(database.vaultTrashDao().getAllVaultedThreads().isEmpty())

            // Single incoming public notification must be suppressed
            assertFalse(
                filter.shouldPostIncomingNotification(
                    threadId = 500L,
                    senderAddress = "+1 555-010-0001",
                    providerMessageUri = "content://sms/1",
                ),
            )

            // Batch incoming notification evaluator must match point lookup
            val batchDecisions =
                filter.evaluateIncomingNotifications(
                    listOf(
                        IncomingNotificationCandidate(
                            threadId = 500L,
                            senderAddress = "+1 (555) 010-0001",
                            providerMessageUri = "content://sms/1",
                        ),
                        IncomingNotificationCandidate(
                            threadId = 501L,
                            senderAddress = "+15550109999",
                            providerMessageUri = "content://sms/2",
                        ),
                    ),
                )
            assertEquals(listOf(false, true), batchDecisions)

            // Discreet vault alert should be permitted when enabled
            assertTrue(
                filter.shouldPostDiscreetVaultNotification(
                    threadId = 500L,
                    senderAddress = "+15550100001",
                    providerMessageUri = "content://mms/1",
                ),
            )

            // Failed message notification must be suppressed for single and multi-recipient MMS
            assertFalse(
                filter.shouldPostFailedMessageNotification(
                    threadId = 500L,
                    recipientAddress = "+15550100001",
                ),
            )
            assertFalse(
                filter.shouldPostFailedMessageNotification(
                    threadId = 500L,
                    recipientAddress = "+15550109999, +1 (555) 010-0001",
                ),
            )

            // Non-vaulted recipient still posts failed notification
            assertTrue(
                filter.shouldPostFailedMessageNotification(
                    threadId = 501L,
                    recipientAddress = "+15550109999",
                ),
            )
        }

    @Test
    fun `removing pre-registered contact without vaulted thread immediately restores normal notification behavior`() =
        runTest {
            preRegisteredStore.registerContact(rawAddress = "+15550100001", nowMillis = 1_000L)
            assertFalse(filter.shouldPostIncomingNotification(threadId = 500L, senderAddress = "+15550100001", providerMessageUri = null))
            assertFalse(filter.shouldPostFailedMessageNotification(threadId = 500L, recipientAddress = "+15550100001"))

            preRegisteredStore.removeContact("+15550100001")

            assertTrue(filter.shouldPostIncomingNotification(threadId = 500L, senderAddress = "+15550100001", providerMessageUri = null))
            assertTrue(filter.shouldPostFailedMessageNotification(threadId = 500L, recipientAddress = "+15550100001"))
            val batchDecisions =
                filter.evaluateIncomingNotifications(
                    listOf(
                        IncomingNotificationCandidate(
                            threadId = 500L,
                            senderAddress = "+15550100001",
                            providerMessageUri = null,
                        ),
                    ),
                )
            assertEquals(listOf(true), batchDecisions)
        }

    @Test
    fun `corrupted pre-registered metadata fails closed across single, batch, and failed notification checks`() =
        runTest {
            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "not-valid-json",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )

            assertFalse(filter.shouldPostIncomingNotification(threadId = 600L, senderAddress = "+15550109999", providerMessageUri = null))
            assertFalse(filter.shouldPostFailedMessageNotification(threadId = 600L, recipientAddress = "+15550109999"))
            val batchDecisions =
                filter.evaluateIncomingNotifications(
                    listOf(
                        IncomingNotificationCandidate(
                            threadId = 600L,
                            senderAddress = "+15550109999",
                            providerMessageUri = null,
                        ),
                    ),
                )
            assertEquals(listOf(false), batchDecisions)
        }

    @Test
    @Suppress("LongMethod")
    fun `batched evaluation consolidates pre-registered, snooze, and mode metadata in one query and fails closed`() =
        runTest {
            val nowMillis = 2_000_000L
            assertTrue(
                preRegisteredStore
                    .registerContact(
                        rawAddress = "+15550100001",
                        displayName = "Confidential Contact",
                        nowMillis = nowMillis,
                    ).isSuccess,
            )
            database.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_SNOOZE_METADATA_PREFIX}thread_701",
                value = (nowMillis + 60_000L).toString(),
                nowMillis = nowMillis,
            )
            database.appMetadataDao().upsertValue(
                key = "${PerThreadNotificationChannelManager.CHAT_NOTIF_MODE_METADATA_PREFIX}thread:702",
                value = "MUTED",
                nowMillis = nowMillis,
            )
            database.appMetadataDao().upsertValue(
                key = "chat_theme_color:thread:703",
                value = "OCEAN",
                nowMillis = nowMillis,
            )

            val appMetadataQueryCount = AtomicInteger(0)
            val realMetaDao = database.appMetadataDao()
            val countingMetaDao =
                object : AppMetadataDao by realMetaDao {
                    override suspend fun getByKey(key: String): AppMetadataEntity? {
                        appMetadataQueryCount.incrementAndGet()
                        return realMetaDao.getByKey(key)
                    }

                    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> {
                        appMetadataQueryCount.incrementAndGet()
                        return realMetaDao.getByKeys(keys)
                    }

                    override suspend fun getByKeyPrefixRange(
                        prefixStart: String,
                        prefixEnd: String,
                    ): List<AppMetadataEntity> {
                        appMetadataQueryCount.incrementAndGet()
                        return realMetaDao.getByKeyPrefixRange(prefixStart, prefixEnd)
                    }

                    override suspend fun getByKeyAndTwoPrefixes(
                        exactKey: String,
                        prefix1: String,
                        prefix2: String,
                    ): List<AppMetadataEntity> {
                        appMetadataQueryCount.incrementAndGet()
                        return realMetaDao.getByKeyAndTwoPrefixes(
                            exactKey = exactKey,
                            prefix1 = prefix1,
                            prefix2 = prefix2,
                        )
                    }
                }
            val countingFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = null,
                    conversationNotificationPreferenceDao = null,
                    appMetadataDao = countingMetaDao,
                    clockMillis = { nowMillis },
                )

            val decisions =
                countingFilter.evaluateIncomingNotifications(
                    listOf(
                        IncomingNotificationCandidate(threadId = 700L, senderAddress = "+1 (555) 010-0001"),
                        IncomingNotificationCandidate(threadId = 701L, senderAddress = "+15550100701"),
                        IncomingNotificationCandidate(threadId = 702L, senderAddress = "+15550100702"),
                        IncomingNotificationCandidate(threadId = 703L, senderAddress = "+15550100703"),
                    ),
                )
            assertEquals(listOf(false, false, false, true), decisions)
            assertEquals(
                "Batched privacy evaluation must query app_metadata exactly once",
                1,
                appMetadataQueryCount.get(),
            )

            val failingMetaDao =
                object : AppMetadataDao by realMetaDao {
                    override suspend fun getByKeyAndTwoPrefixes(
                        exactKey: String,
                        prefix1: String,
                        prefix2: String,
                    ): List<AppMetadataEntity> = throw IllegalStateException("metadata read failed")
                }
            val failingFilter =
                MessageNotificationPrivacyFilter(
                    dao = database.vaultTrashDao(),
                    threadTriageStateDao = database.threadTriageStateDao(),
                    blockRuleMatcher = null,
                    conversationNotificationPreferenceDao = null,
                    appMetadataDao = failingMetaDao,
                    clockMillis = { nowMillis },
                )
            assertEquals(
                listOf(false),
                failingFilter.evaluateIncomingNotifications(
                    listOf(IncomingNotificationCandidate(threadId = 703L, senderAddress = "+15550100703")),
                ),
            )
        }
}
