package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.os.Build
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.ThreadTriageStateEntity
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.custody.evaluateInboundSmsSafetySuspend
import com.mysmsapp.privatesms.core.telephony.custody.isThreadOrSenderMuted
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.KeywordMatchMode
import com.mysmsapp.privatesms.intelligence.scam.DeterministicScamDetector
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
class WaveAw5TelephonyKeywordRulesTest {
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `rulesTokenNewerThan handles both 4-part legacy and 6-part keyword revision tokens`() {
        // Legacy 4-part token: ruleCount:maxRuleUpdated:overrideCount:maxOverrideUpdated
        assertTrue(rulesTokenNewerThan("1:2000:0:0", maxSummaryUpdatedAtMs = 1500L))
        assertTrue(rulesTokenNewerThan("0:0:1:2500", maxSummaryUpdatedAtMs = 2000L))
        assertFalse(rulesTokenNewerThan("1:1000:1:1500", maxSummaryUpdatedAtMs = 1500L))

        // Full 6-part token from ScopedInboxRepository.getRulesRevisionToken():
        // ruleCount:maxRuleUpdated:overrideCount:maxOverrideUpdated:keywordRuleCount:maxKeywordRuleUpdated
        assertTrue(rulesTokenNewerThan("0:0:0:0:1:5000", maxSummaryUpdatedAtMs = 4000L))
        assertFalse(rulesTokenNewerThan("1:1000:1:2000:2:3000", maxSummaryUpdatedAtMs = 3000L))
        assertTrue(rulesTokenNewerThan("1:1000:1:2000:2:3001", maxSummaryUpdatedAtMs = 3000L))

        // Blank or malformed tokens fail safe to false
        assertFalse(rulesTokenNewerThan(null, maxSummaryUpdatedAtMs = 0L))
        assertFalse(rulesTokenNewerThan("", maxSummaryUpdatedAtMs = 0L))
        assertFalse(rulesTokenNewerThan("1:2000:3", maxSummaryUpdatedAtMs = 0L))
    }

    @Test
    fun `evaluateInboundSmsSafetySuspend applies keyword rule, scoped rule, and single-message override when unlocked`() =
        runTest {
            val now = 1_700_000_000_000L
            seedUnlockedRules(now)

            val keywordEval =
                evaluateWithDatabase(
                    messageId = "sms:kw-1",
                    sender = "+15550001111",
                    body = "Monthly invoice ready for review",
                    timestampEpochMs = now,
                )
            assertEquals(SmsCategory.TRANSACTIONS, keywordEval.category)
            assertEquals(SmsCategory.TRANSACTIONS, keywordEval.categoryOverride)

            val overrideEval =
                evaluateWithDatabase(
                    messageId = "sms:override-1",
                    sender = "AD-ACMECO",
                    body = "Monthly invoice ready for review",
                    timestampEpochMs = now,
                )
            assertEquals(SmsCategory.PERSONAL, overrideEval.category)
            assertEquals(SmsCategory.PERSONAL, overrideEval.categoryOverride)
        }

    @Test
    fun `evaluateInboundSmsSafetySuspend and isThreadOrSenderMuted skip DAO access during Direct Boot locked state`() =
        runTest {
            val now = 1_700_000_000_000L
            seedLockedRulesAndMutedThread(now)

            val daoTouchCount = AtomicInteger(0)
            val lockedEval =
                evaluateInboundSmsSafetySuspend(
                    scorer = JointSmsScorer(),
                    scamDetector = DeterministicScamDetector(),
                    sms =
                        IncomingSms(
                            messageId = "sms:locked-1",
                            sender = "+15550001111",
                            body = "Monthly invoice ready for review",
                            timestampEpochMs = now,
                        ),
                    scopedMoveRuleDaoProvider = {
                        daoTouchCount.incrementAndGet()
                        database.scopedMoveRuleDao()
                    },
                    keywordSortingRuleDaoProvider = {
                        daoTouchCount.incrementAndGet()
                        database.keywordSortingRuleDao()
                    },
                    singleMessageOverrideDaoProvider = {
                        daoTouchCount.incrementAndGet()
                        database.singleMessageOverrideDao()
                    },
                    isUserUnlocked = { false },
                )

            assertEquals(0, daoTouchCount.get())
            assertNull(lockedEval.categoryOverride)

            val mutedWhileLocked =
                isThreadOrSenderMuted(
                    threadTriageStateDaoProvider = {
                        daoTouchCount.incrementAndGet()
                        database.threadTriageStateDao()
                    },
                    threadId = 42L,
                    senderAddress = "+15550001111",
                    isUserUnlocked = { false },
                )
            assertFalse(mutedWhileLocked)
            assertEquals(0, daoTouchCount.get())
        }

    private suspend fun seedUnlockedRules(now: Long) {
        database.keywordSortingRuleDao().upsert(
            KeywordSortingRuleEntity(
                ruleId = "kw-invoice",
                keyword = "invoice",
                targetCategory = SmsCategory.TRANSACTIONS.name,
                customFolderName = null,
                matchMode = KeywordMatchMode.CONTAINS.name,
                isEnabled = true,
                priority = 10,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            ),
        )
        database.scopedMoveRuleDao().upsertRule(
            ScopedMoveRuleEntity(
                ruleId = "scoped-acme",
                normalizedSender = "ACMECO",
                displaySender = "AD-ACMECO",
                targetCategory = SmsCategory.PROMOTIONS.name,
                scope = RuleScope.ALL_NON_OTP.name,
                customFolderName = null,
                normalizedTemplateHash = "",
                scopedCompositeKey = "ALL_NON_OTP:ACMECO",
                intentLabelsCsv = "",
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            ),
        )
        database.singleMessageOverrideDao().upsertOverride(
            SingleMessageOverrideEntity(
                messageId = "sms:override-1",
                targetCategory = SmsCategory.PERSONAL.name,
                customFolderName = null,
                updatedAtEpochMs = now,
            ),
        )
    }

    private suspend fun seedLockedRulesAndMutedThread(now: Long) {
        database.keywordSortingRuleDao().upsert(
            KeywordSortingRuleEntity(
                ruleId = "kw-locked",
                keyword = "invoice",
                targetCategory = SmsCategory.TRANSACTIONS.name,
                customFolderName = null,
                matchMode = KeywordMatchMode.CONTAINS.name,
                isEnabled = true,
                priority = 10,
                createdAtEpochMs = now,
                updatedAtEpochMs = now,
            ),
        )
        database.threadTriageStateDao().upsert(
            ThreadTriageStateEntity(
                threadKey = "thread:42",
                isPinned = false,
                pinnedAtMillis = 0L,
                isStarred = false,
                isArchived = false,
                isMuted = true,
                updatedAtMillis = now,
            ),
        )
    }

    private suspend fun evaluateWithDatabase(
        messageId: String,
        sender: String,
        body: String,
        timestampEpochMs: Long,
    ) = evaluateInboundSmsSafetySuspend(
        scorer = JointSmsScorer(),
        scamDetector = DeterministicScamDetector(),
        sms =
            IncomingSms(
                messageId = messageId,
                sender = sender,
                body = body,
                timestampEpochMs = timestampEpochMs,
            ),
        scopedMoveRuleDaoProvider = { database.scopedMoveRuleDao() },
        keywordSortingRuleDaoProvider = { database.keywordSortingRuleDao() },
        singleMessageOverrideDaoProvider = { database.singleMessageOverrideDao() },
        isUserUnlocked = { true },
    )
}
