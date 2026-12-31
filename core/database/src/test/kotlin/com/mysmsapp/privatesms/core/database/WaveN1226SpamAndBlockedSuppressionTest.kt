package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1226SpamAndBlockedSuppressionTest {
    private lateinit var db: PrivateSmsDatabase
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val nowMs: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(10, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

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
    fun `REMINDER_NOT_SUPPRESSED_SQL and getSuppressedSourceMessageIds exclude SPAM audit rows`() =
        runTest {
            val reminderDao = db.reminderScheduleDao()
            val auditDao = db.classificationAuditDao()

            listOf(
                Triple("rem-normal", 101L, "sched-101"),
                Triple("rem-spam-prefixed", 102L, "sched-102"),
                Triple("rem-spam-bare", 103L, "sched-103"),
            ).forEach { (remId, smsId, schedId) ->
                reminderDao.upsertReminderWithSchedule(
                    reminder =
                        ReminderEntity(
                            reminderId = remId,
                            sourceMessageId = smsId,
                            reminderType = ReminderType.BILL.name,
                            title = "Bill $smsId",
                            eventEpochMillis = nowMs + 86_400_000L,
                            status = ReminderStatus.ACTIVE.name,
                            createdAtEpochMillis = nowMs,
                            updatedAtEpochMillis = nowMs,
                        ),
                    schedule =
                        ReminderScheduleEntity(
                            scheduleId = schedId,
                            reminderId = remId,
                            triggerEpochMillis = nowMs + 3_600_000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = nowMs,
                            updatedAtEpochMillis = nowMs,
                        ),
                )
            }

            auditDao.upsertAll(
                listOf(
                    auditEntity("sms:101", SmsCategory.TRANSACTIONS),
                    auditEntity("sms:102", SmsCategory.SPAM),
                    auditEntity("103", SmsCategory.SPAM),
                    auditEntity("sms:0101", SmsCategory.SPAM),
                    auditEntity("mms:101", SmsCategory.SPAM),
                ),
            )

            val suppressed = reminderDao.getSuppressedSourceMessageIds(listOf(101L, 102L, 103L)).toSet()
            assertEquals(setOf(102L, 103L), suppressed)

            assertEquals(
                listOf("rem-normal"),
                reminderDao.observeAllRemindersWithSchedules().first().map { it.reminder.reminderId },
            )
            assertEquals(
                listOf("rem-normal"),
                reminderDao.observeNonDismissedRemindersWithSchedules().first().map { it.reminder.reminderId },
            )
            assertNotNull(reminderDao.getReminderWithSchedules("rem-normal"))
            assertNull(reminderDao.getReminderWithSchedules("rem-spam-prefixed"))
            assertNull(reminderDao.getReminderWithSchedules("rem-spam-bare"))
            assertEquals(
                listOf("sched-101"),
                reminderDao.getPendingActiveSchedulesWithReminderType().map { it.schedule.scheduleId },
            )
        }

    @Test
    fun `extractAndPersistOffers skips blocked senders and respects trusted_senders allowlist`() =
        runTest {
            val repo =
                ScopedInboxRepository(
                    database = db,
                    zoneIdProvider = { istZone },
                )

            // Block all senders matching keyword "SALE50"
            db.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "rule-keyword-sale",
                    ruleType = BlockRuleType.KEYWORD.name,
                    pattern = "SALE50",
                    normalizedPattern = "sale50",
                    createdAtEpochMillis = nowMs,
                    updatedAtEpochMillis = nowMs,
                    isEnabled = true,
                ),
            )
            // Allowlist AD-MYNTRA-P despite the broad keyword rule
            db.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "trusted-myntra",
                    normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress("AD-MYNTRA-P"),
                    displayAddress = "AD-MYNTRA-P",
                    createdAtEpochMillis = nowMs,
                    updatedAtEpochMillis = nowMs,
                ),
            )

            val blockedPromo =
                IncomingSms(
                    messageId = "sms:201",
                    sender = "AD-SWIGGY-P",
                    body = "Swiggy Mega Offer! Use code SALE50 for flat 50% off valid till 31 Dec 2026.",
                    timestampEpochMs = nowMs,
                    formattedTime = "10:00 AM",
                )
            val trustedPromo =
                IncomingSms(
                    messageId = "sms:202",
                    sender = "AD-MYNTRA-P",
                    body = "Myntra Festive Deal! Use code SALE50 for flat 50% off valid till 31 Dec 2026.",
                    timestampEpochMs = nowMs + 1_000L,
                    formattedTime = "10:00 AM",
                )

            repo.evaluateAndPersistBatch(
                messages = listOf(blockedPromo, trustedPromo),
                nowEpochMs = nowMs,
            )

            val offers = db.extractedOfferDao().getAllOffersSnapshot()
            assertEquals(listOf("sms:202"), offers.map { it.sourceSmsId })
        }

    @Test
    fun `applyMoveDecision and applyMoveDecisions to SPAM purge reminders and remove offers`() =
        runTest {
            val purgedBatches = mutableListOf<List<Long>>()
            val repo =
                ScopedInboxRepository(
                    database = db,
                    zoneIdProvider = { istZone },
                    purgeRemindersForSourceMessageIds = { ids, _ ->
                        val sorted = ids.sorted()
                        purgedBatches += sorted
                        sorted.size
                    },
                )
            val promo1 = promoSms("sms:301", "AD-ZOMATO", "Zomato Deal! Use code TASTY40 for 40% off valid till 31 Dec 2026.", nowMs)
            val promo2 =
                promoSms(
                    "sms:302",
                    "AD-ZOMATO",
                    "Zomato Weekend! Use code FEAST30 for 30% off valid till 31 Dec 2026.",
                    nowMs + 60_000L,
                )
            val promo3 =
                promoSms(
                    "sms:303",
                    "AD-NYKAA",
                    "Nykaa Beauty! Use code GLOW25 for 25% off valid till 31 Dec 2026.",
                    nowMs + 120_000L,
                )

            repo.evaluateAndPersistBatch(messages = listOf(promo1, promo2, promo3), nowEpochMs = nowMs)
            assertEquals(setOf("sms:301", "sms:302", "sms:303"), currentOfferSmsIds())

            repo.applyMoveDecision(
                anchorSms = promo3,
                targetCategory = SmsCategory.SPAM,
                scope = RuleScope.JUST_THIS_MESSAGE,
                nowEpochMs = nowMs + 200_000L,
            )
            assertTrue(purgedBatches.flatten().contains(303L))
            assertEquals(setOf("sms:301", "sms:302"), currentOfferSmsIds())

            purgedBatches.clear()
            repo.applyMoveDecisions(
                anchorMessages = listOf(promo1),
                targetCategory = SmsCategory.SPAM,
                scope = RuleScope.ALL_NON_OTP,
                nowEpochMs = nowMs + 300_000L,
            )
            assertEquals(setOf(301L, 302L), purgedBatches.flatten().toSet())
            assertTrue(currentOfferSmsIds().isEmpty())
        }

    private fun promoSms(
        messageId: String,
        sender: String,
        body: String,
        timestampEpochMs: Long,
    ): IncomingSms =
        IncomingSms(
            messageId = messageId,
            sender = sender,
            body = body,
            timestampEpochMs = timestampEpochMs,
            formattedTime = "10:00 AM",
        )

    private suspend fun currentOfferSmsIds(): Set<String> =
        db
            .extractedOfferDao()
            .getAllOffersSnapshot()
            .map { it.sourceSmsId }
            .toSet()

    private fun auditEntity(
        messageId: String,
        category: SmsCategory,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = category.name,
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.0,
            promotionScore = 0.0,
            confidence = 0.95,
            traiSuffix = "S",
            traiPriorWeight = 0.0,
            winningRuleId = "test",
            rulePackVersion = "test",
            normalizedTemplateHash = "",
            phishingFlagged = false,
            passbookEligible = false,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = nowMs,
        )
}
