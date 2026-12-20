package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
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
    fun `conversation notification preference DAO supports CRUD, chunked lookup, and clearAll`() =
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

            dao.deleteByThreadKey("thread:5")
            assertNull(dao.getByThreadKey("thread:5"))

            dao.clearAll()
            assertTrue(dao.getByThreadKeys(listOf("thread:1", "thread:10")).isEmpty())
        }

    @Test
    fun `thread triage DAO muted queries handle filtering`() =
        runTest {
            val dao = database.threadTriageStateDao()
            val rows =
                (1..120).map { index ->
                    ThreadTriageStateEntity(
                        threadKey = if (index % 2 == 0) "sender:+91980000$index" else "thread:$index",
                        isMuted = index % 4 == 0,
                        updatedAtMillis = 1_770_000_000_000L + index,
                    )
                }
            dao.upsertAll(rows)

            val muted = dao.getMutedStates()
            assertEquals(30, muted.size)
            assertTrue(muted.all { it.isMuted })
        }

    @Test
    fun `bounded message query DAO and scoped move rule DAO support chunked and bounded queries`() =
        runTest {
            val boundedDao = database.boundedMessageQueryDao()
            val summaryDao = database.inboxThreadSummaryDao()
            val ruleDao = database.scopedMoveRuleDao()

            val summaries =
                (1..25).map { i ->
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

            val summariesPage = boundedDao.getInboxThreadSummariesPage(limit = 10)
            assertEquals(10, summariesPage.size)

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

    @Test
    fun `scoped move rule DAO getRulesForSenders uses index, handles duplicates and empty input, and sorts across chunks`() =
        runTest {
            val ruleDao = database.scopedMoveRuleDao()
            assertTrue(ruleDao.getRulesForSenders(emptyList()).isEmpty())
            seedIndexedScopedMoveRules(ruleDao)

            // 2-sender lookup with duplicate keys
            val twoSenders =
                ruleDao.getRulesForSenders(
                    listOf("IDX_SENDER_2", "IDX_SENDER_515", "IDX_SENDER_2", "IDX_SENDER_515"),
                )
            assertEquals(listOf("indexed-rule-515", "indexed-rule-2"), twoSenders.map { it.ruleId })

            // Cross-chunk (>500 senders) preserves global updatedAtEpochMs DESC ordering
            val allCrossChunk = ruleDao.getRulesForSenders((1..520).map { "IDX_SENDER_$it" })
            assertEquals(520, allCrossChunk.size)
            assertEquals(
                listOf("indexed-rule-515", "indexed-rule-2", "indexed-rule-505"),
                allCrossChunk.take(3).map { it.ruleId },
            )
            assertTrue(allCrossChunk.zipWithNext().all { (a, b) -> a.updatedAtEpochMs >= b.updatedAtEpochMs })

            // getRuleById lookup
            assertEquals("IDX_SENDER_515", ruleDao.getRuleById("indexed-rule-515")?.normalizedSender)
            assertNull(ruleDao.getRuleById("non-existent-rule"))

            // Verify SQLite query planner uses index_scoped_move_rules_normalizedSender
            val planDetails =
                queryExplainPlanDetails(
                    "EXPLAIN QUERY PLAN SELECT * FROM scoped_move_rules " +
                        "WHERE normalizedSender IN ('IDX_SENDER_1', 'IDX_SENDER_2') ORDER BY updatedAtEpochMs DESC",
                )
            assertTrue(
                "Expected EXPLAIN QUERY PLAN to use index_scoped_move_rules_normalizedSender, got: $planDetails",
                planDetails.any { it.contains("index_scoped_move_rules_normalizedSender") },
            )
        }

    private suspend fun seedIndexedScopedMoveRules(ruleDao: ScopedMoveRuleDao) {
        val rules =
            (1..520).map { idx ->
                val updatedAt =
                    when (idx) {
                        515 -> 2_000_000_000_000L
                        2 -> 1_900_000_000_000L
                        505 -> 1_850_000_000_000L
                        else -> 1_770_000_000_000L + idx
                    }
                ScopedMoveRuleEntity(
                    ruleId = "indexed-rule-$idx",
                    normalizedSender = "IDX_SENDER_$idx",
                    displaySender = "AD-IDX$idx",
                    scope = RuleScope.ALL_NON_OTP.name,
                    targetCategory = SmsCategory.PROMOTIONS.name,
                    customFolderName = null,
                    normalizedTemplateHash = "",
                    scopedCompositeKey = "IDX_SENDER_$idx:ALL:",
                    intentLabelsCsv = "",
                    createdAtEpochMs = 1_770_000_000_000L + idx,
                    updatedAtEpochMs = updatedAt,
                )
            }
        ruleDao.upsertRules(rules)
    }

    private fun queryExplainPlanDetails(sql: String): List<String> {
        val planDetails = mutableListOf<String>()
        database.openHelper.readableDatabase.query(sql).use { cursor ->
            val detailIdx = cursor.getColumnIndex("detail")
            while (cursor.moveToNext()) {
                if (detailIdx >= 0) {
                    planDetails += cursor.getString(detailIdx)
                }
            }
        }
        return planDetails
    }
}
