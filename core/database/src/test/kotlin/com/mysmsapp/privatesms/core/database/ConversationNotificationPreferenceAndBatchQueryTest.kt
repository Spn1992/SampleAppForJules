package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class ConversationNotificationPreferenceAndBatchQueryTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `conversation notification preference DAO supports CRUD, chunked lookup, muted queries, and clearAll`() =
        runTest {
            val dao = database.conversationNotificationPreferenceDao()
            val entities =
                (1..520).map { index ->
                    ConversationNotificationPreferenceEntity(
                        threadKey = "thread:$index",
                        alertLevel =
                            when {
                                index % 10 == 0 -> ConversationAlertLevel.MUTED.name
                                index % 5 == 0 -> ConversationAlertLevel.HIGH_PRIORITY.name
                                index % 3 == 0 -> ConversationAlertLevel.SILENT.name
                                else -> ConversationAlertLevel.DEFAULT.name
                            },
                        isMuted = index % 10 == 0,
                        soundUri = if (index % 5 == 0) "content://sound/$index" else null,
                        vibrationEnabled = if (index % 5 == 0) true else null,
                        bypassDnd = index == 5,
                        customChannelId = if (index % 5 == 0) "thread_custom_$index" else null,
                        updatedAtEpochMillis = 1_770_000_000_000L + index,
                    )
                }
            dao.upsertAll(entities)

            // Chunked lookup across >500 keys does not hit SQLite bind limit
            val queried = dao.getByThreadKeys((1..520).map { "thread:$it" })
            assertEquals(520, queried.size)

            val mutedBounded = dao.getMutedPreferences(limit = 20)
            assertEquals(20, mutedBounded.size)
            assertTrue(mutedBounded.all { it.isEffectivelyMuted() })

            val customChannels = dao.getCustomChannelPreferences(limit = 10)
            assertEquals(10, customChannels.size)
            assertTrue(customChannels.all { it.customChannelId != null })

            dao.deleteByThreadKey("thread:5")
            assertNull(dao.getByThreadKey("thread:5"))

            dao.clearAll()
            assertTrue(dao.getMutedPreferences(limit = 100).isEmpty())
            assertTrue(dao.getByThreadKeys(listOf("thread:1", "thread:10")).isEmpty())
        }

    @Test
    fun `thread triage DAO batch and paged queries handle large key lists and limits`() =
        runTest {
            val dao = database.threadTriageStateDao()
            val rows =
                (1..515).map { index ->
                    ThreadTriageStateEntity(
                        threadKey = if (index % 2 == 0) "sender:+91980000$index" else "thread:$index",
                        isMuted = index % 4 == 0,
                        updatedAtMillis = 1_770_000_000_000L + index,
                    )
                }
            rows.forEach { dao.upsert(it) }

            val allKeys = rows.map { it.threadKey }
            val byKeys = dao.getByThreadKeys(allKeys)
            assertEquals(515, byKeys.size)

            val byKeysMap = dao.getByThreadKeysMap(allKeys)
            assertEquals(515, byKeysMap.size)

            val mutedBounded = dao.getMutedStatesBounded(limit = 15)
            assertEquals(15, mutedBounded.size)
            assertTrue(mutedBounded.all { it.isMuted })

            val mutedSendersBounded = dao.getMutedSenderStatesBounded(limit = 10)
            assertEquals(10, mutedSendersBounded.size)
            assertTrue(mutedSendersBounded.all { it.threadKey.startsWith("sender:") && it.isMuted })

            val page1 = dao.getPage(limit = 50, offset = 0)
            val page2 = dao.getPage(limit = 50, offset = 50)
            assertEquals(50, page1.size)
            assertEquals(50, page2.size)
            assertTrue(page1.map { it.threadKey }.intersect(page2.map { it.threadKey }.toSet()).isEmpty())
        }

    @Test
    @Suppress("LongMethod")
    fun `bounded message query DAO and scoped move rule DAO support chunked and bounded queries`() =
        runTest {
            val vaultDao = database.vaultTrashDao()
            val boundedDao = database.boundedMessageQueryDao()
            val summaryDao = database.inboxThreadSummaryDao()
            val ruleDao = database.scopedMoveRuleDao()

            val summaries = mutableListOf<InboxThreadSummaryEntity>()
            for (i in 1..25) {
                vaultDao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = i.toLong(),
                        address = "+9198200000$i",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = i.toLong(),
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_770_000_000_000L + i * 1_000L,
                        isRead = false,
                        displayTitle = "Contact $i",
                        previewSummary = "Message $i",
                        createdAtMillis = 1_770_000_000_000L,
                        updatedAtMillis = 1_770_000_000_000L,
                    ),
                )
                summaries +=
                    InboxThreadSummaryEntity(
                        threadKey = "thread:$i",
                        threadId = i.toLong(),
                        latestMessageRowId = i.toLong(),
                        latestMessageIsMms = false,
                        senderAddress = "+9198200000$i",
                        snippet = "Message $i",
                        timestampEpochMs = 1_770_000_000_000L + i * 1_000L,
                        latestMessageIsRead = false,
                        subId = 1,
                        mmsDownloadState = "NONE",
                        unreadCount = 1,
                        isOtp = false,
                        hasAutoPayNotice = false,
                        category = "Personal",
                        updatedAtEpochMs = 1_770_000_000_000L + i * 1_000L,
                        customFolderName = null,
                    )
            }
            summaryDao.upsertAll(summaries)

            val boundedByThreads = boundedDao.getProviderBackedByThreadIdsChunked((1L..25L).toList())
            assertEquals(25, boundedByThreads.size)

            val boundedByAddress = boundedDao.getProviderBackedByAddressBounded("+91982000005", limit = 5)
            assertEquals(1, boundedByAddress.size)
            assertEquals(5L, boundedByAddress.single().threadId)

            val summariesPage = boundedDao.getInboxThreadSummariesPage(limit = 10)
            assertEquals(10, summariesPage.size)

            val summariesByIds = boundedDao.getInboxThreadSummariesByThreadIds(listOf(1L, 2L, 3L))
            assertEquals(3, summariesByIds.size)

            val rules =
                (1..510).map { idx ->
                    ScopedMoveRuleEntity(
                        ruleId = "rule-$idx",
                        normalizedSender = "SENDER$idx",
                        displaySender = "AD-SENDER$idx",
                        scope = RuleScope.ALL_NON_OTP.name,
                        targetCategory = SmsCategory.PROMOTIONS.name,
                        customFolderName = null,
                        normalizedTemplateHash = "",
                        scopedCompositeKey = "SENDER$idx:ALL:",
                        intentLabelsCsv = "",
                        createdAtEpochMs = 1_770_000_000_000L + idx,
                        updatedAtEpochMs = 1_770_000_000_000L + idx,
                    )
                }
            ruleDao.upsertRules(rules)

            val batchedRules = ruleDao.getRulesForSenders((1..510).map { "SENDER$it" })
            assertEquals(510, batchedRules.size)
            assertFalse(batchedRules.isEmpty())
            assertEquals("rule-510", batchedRules.first().ruleId)
        }
}
