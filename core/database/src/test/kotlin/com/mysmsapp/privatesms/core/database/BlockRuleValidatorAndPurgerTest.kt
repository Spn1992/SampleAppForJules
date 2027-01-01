package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SavedContactMembershipChecker
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BlockRuleValidatorAndPurgerTest {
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
    fun validator_acceptsAndNormalizesAllEightRuleKinds() {
        val sender = BlockRuleValidator.validateAndNormalize("sender", " +1 (555) 123-4567 ")
        assertNotNull(sender)
        assertEquals("SENDER", sender?.ruleType)
        assertEquals("+1 (555) 123-4567", sender?.displayPattern)
        assertEquals("+15551234567", sender?.normalizedPattern)

        val header = BlockRuleValidator.validateAndNormalize("HEADER", " vm-promo ")
        assertNotNull(header)
        assertEquals("HEADER", header?.ruleType)
        assertEquals("VM-PROMO", header?.normalizedPattern)

        val prefix = BlockRuleValidator.validateAndNormalize("PREFIX", " (140) 888 ")
        assertNotNull(prefix)
        assertEquals("PREFIX", prefix?.ruleType)
        assertEquals("140888", prefix?.normalizedPattern)

        val keyword = BlockRuleValidator.validateAndNormalize("KEYWORD", " Lottery Win ")
        assertNotNull(keyword)
        assertEquals("KEYWORD", keyword?.ruleType)
        assertEquals("lottery win", keyword?.normalizedPattern)

        val wildcard = BlockRuleValidator.validateAndNormalize("WILDCARD", "+1800***")
        assertNotNull(wildcard)
        assertEquals("WILDCARD", wildcard?.ruleType)
        assertEquals("+1800*", wildcard?.normalizedPattern)

        val nonNumeric = BlockRuleValidator.validateAndNormalize("NON_NUMERIC", "")
        assertNotNull(nonNumeric)
        assertEquals("NON_NUMERIC", nonNumeric?.ruleType)
        assertEquals(BlockRuleMatcher.NON_NUMERIC_PATTERN, nonNumeric?.displayPattern)
        assertEquals(BlockRuleMatcher.NON_NUMERIC_PATTERN, nonNumeric?.normalizedPattern)

        val intlExact = BlockRuleValidator.validateAndNormalize("INTERNATIONAL_PREFIX", "0044")
        assertNotNull(intlExact)
        assertEquals("INTERNATIONAL_PREFIX", intlExact?.ruleType)
        assertEquals("+44", intlExact?.displayPattern)
        assertEquals("+44", intlExact?.normalizedPattern)

        val intlNonLocal = BlockRuleValidator.validateAndNormalize("INTERNATIONAL_PREFIX", "*")
        assertNotNull(intlNonLocal)
        assertEquals("*", intlNonLocal?.displayPattern)
        assertEquals("NON_LOCAL:+91", intlNonLocal?.normalizedPattern)

        val intlExcluded = BlockRuleValidator.validateAndNormalize("INTERNATIONAL_PREFIX", "!+1")
        assertNotNull(intlExcluded)
        assertEquals("!+1", intlExcluded?.displayPattern)
        assertEquals("NON_LOCAL:+1", intlExcluded?.normalizedPattern)

        val regex = BlockRuleValidator.validateAndNormalize("REGEX", "\\bwin\\s+prize\\b")
        assertNotNull(regex)
        assertEquals("REGEX", regex?.ruleType)
        assertEquals("\\bwin\\s+prize\\b", regex?.normalizedPattern)
    }

    @Test
    fun validator_rejectsUnknownKindsControlCharsOversizedShortKeywordsAndUnsafeRegex() {
        assertNull(BlockRuleValidator.validateAndNormalize("EXACT_SENDER", "+15551234567"))
        assertNull(BlockRuleValidator.validateAndNormalize("UNKNOWN", "spam"))
        assertNull(BlockRuleValidator.validateAndNormalize("SENDER", "+1555\u0000123"))
        assertNull(BlockRuleValidator.validateAndNormalize("KEYWORD", "a"))
        assertNull(BlockRuleValidator.validateAndNormalize("KEYWORD", "!!!"))
        assertNull(BlockRuleValidator.validateAndNormalize("KEYWORD", "a".repeat(BlockRuleValidator.MAX_PATTERN_LENGTH + 1)))
        assertNull(BlockRuleValidator.validateAndNormalize("WILDCARD", "*"))
        assertNull(BlockRuleValidator.validateAndNormalize("INTERNATIONAL_PREFIX", "+abc"))
        assertNull(BlockRuleValidator.validateAndNormalize("REGEX", "(a+)+$"))
        assertNull(BlockRuleValidator.validateAndNormalize("REGEX", "(?=lookahead)abc"))
        assertNull(BlockRuleValidator.validateAndNormalize("REGEX", "(abc)\\1"))
        assertNull(BlockRuleValidator.validateAndNormalize("REGEX", "[unclosed"))
    }

    @Test
    fun purger_removesMatchingOffersAndRemindersWhilePreservingUnmatchedAndTrusted() =
        runBlocking {
            val now = 1_765_000_000_000L
            database.blockRuleDao().upsertRulesInTransaction(
                listOf(
                    BlockRuleEntity(
                        ruleId = "blk_sender",
                        ruleType = "SENDER",
                        pattern = "AD-SPAM-P",
                        normalizedPattern = "AD-SPAM-P",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isEnabled = true,
                    ),
                ),
            )
            database.trustedSenderDao().upsert(
                TrustedSenderEntity(
                    trustedId = "trust_1",
                    displayAddress = "AD-TRUST-P",
                    normalizedAddress = "AD-TRUST-P",
                    note = null,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            seedSmsOfferAndReminder(smsRowId = 101L, sender = "AD-SPAM-P", body = "Use code SPAM50", now = now)
            seedSmsOfferAndReminder(smsRowId = 102L, sender = "AD-TRUST-P", body = "Use code TRUST10", now = now)

            val purgedMessageIds = mutableListOf<Long>()
            val purgedSenderKeys = mutableListOf<String>()
            BlockedDerivedArtifactPurger.purgeForActiveBlockRules(
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                extractedOfferDao = database.extractedOfferDao(),
                reminderScheduleDao = database.reminderScheduleDao(),
                passbookDao = database.passbookDao(),
                purgeRemindersForSourceMessageIds = { ids, _ ->
                    purgedMessageIds += ids
                    database.reminderScheduleDao().deleteRemindersBySourceMessageIds(ids.toList())
                },
                purgeRemindersForNormalizedSenderKeys = { keys, _ ->
                    purgedSenderKeys += keys
                    0
                },
                nowEpochMillis = now,
            )

            assertEquals(listOf(101L), purgedMessageIds)
            assertEquals(listOf("sms:102"), database.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })
            assertEquals(listOf(102L), database.reminderScheduleDao().getDistinctReminderSourceMessageIds())
        }

    @Test
    @Suppress("LongMethod")
    fun purger_exemptsSavedContactsFromBodyRules_enforcesExplicitSenderRules_andSkipsBatchLookupWithoutBodyRules() =
        runBlocking {
            val now = 1_765_000_000_000L
            val batchCalls = AtomicInteger(0)
            val savedSenders = setOf("+919876543210", "+919876543299")
            val checker =
                object : SavedContactMembershipChecker {
                    override fun isSavedContact(senderAddress: String): Boolean = senderAddress in savedSenders

                    override fun isSavedContactBatch(addresses: Collection<String>): Map<String, Boolean> {
                        batchCalls.incrementAndGet()
                        return addresses.distinct().associateWith { it in savedSenders }
                    }
                }

            // Phase 1: sender-only rule -> must skip batch contact lookup completely
            database.blockRuleDao().upsertRulesInTransaction(
                listOf(
                    BlockRuleEntity(
                        ruleId = "blk_sender_saved",
                        ruleType = "SENDER",
                        pattern = "+919876543299",
                        normalizedPattern = "+919876543299",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                        isEnabled = true,
                    ),
                ),
            )
            seedSmsOfferAndReminder(smsRowId = 201L, sender = "+919876543299", body = "Use code SAVE201", now = now)
            seedSmsOfferAndReminder(smsRowId = 202L, sender = "+919876543210", body = "Instant loan promo", now = now)

            val senderOnlyPurged = mutableListOf<Long>()
            BlockedDerivedArtifactPurger.purgeForActiveBlockRules(
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                extractedOfferDao = database.extractedOfferDao(),
                reminderScheduleDao = database.reminderScheduleDao(),
                passbookDao = database.passbookDao(),
                purgeRemindersForSourceMessageIds = { ids, _ ->
                    senderOnlyPurged += ids
                    database.reminderScheduleDao().deleteRemindersBySourceMessageIds(ids.toList())
                },
                purgeRemindersForNormalizedSenderKeys = { _, _ -> 0 },
                savedContactMembershipChecker = checker,
                nowEpochMillis = now,
            )

            assertEquals("Sender-only rules must not query ContactsResolver", 0, batchCalls.get())
            assertEquals(listOf(201L), senderOnlyPurged)
            assertEquals(listOf("sms:202"), database.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })

            // Phase 2: add KEYWORD rule -> saved contact (+919876543210) is preserved; unsaved sender (+919800000001) is purged
            database.blockRuleDao().upsertRule(
                BlockRuleEntity(
                    ruleId = "blk_kw_loan",
                    ruleType = "KEYWORD",
                    pattern = "instant loan",
                    normalizedPattern = "instant loan",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                    isEnabled = true,
                ),
            )
            seedSmsOfferAndReminder(smsRowId = 203L, sender = "+919800000001", body = "Instant loan promo", now = now)

            val bodyRulePurged = mutableListOf<Long>()
            BlockedDerivedArtifactPurger.purgeForActiveBlockRules(
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao()),
                extractedOfferDao = database.extractedOfferDao(),
                reminderScheduleDao = database.reminderScheduleDao(),
                passbookDao = database.passbookDao(),
                purgeRemindersForSourceMessageIds = { ids, _ ->
                    bodyRulePurged += ids
                    database.reminderScheduleDao().deleteRemindersBySourceMessageIds(ids.toList())
                },
                purgeRemindersForNormalizedSenderKeys = { _, _ -> 0 },
                savedContactMembershipChecker = checker,
                nowEpochMillis = now,
            )

            assertEquals(listOf(203L), bodyRulePurged)
            assertEquals(listOf("sms:202"), database.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })
            assertEquals(listOf(202L), database.reminderScheduleDao().getDistinctReminderSourceMessageIds())
            assertEquals(2, batchCalls.get())
        }

    private suspend fun seedSmsOfferAndReminder(
        smsRowId: Long,
        sender: String,
        body: String,
        now: Long,
    ) {
        val smsId = "sms:$smsRowId"
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = sender,
                    previewBody = body,
                    timestampEpochMillis = now,
                    simSlot = 0,
                    category = SmsCategory.PROMOTIONS.name,
                    createdAt = now,
                    updatedAt = now,
                ),
            ),
        )
        database.extractedOfferDao().upsertAll(
            listOf(
                ExtractedOfferEntity(
                    offerId = "offer:$smsRowId",
                    sourceSmsId = smsId,
                    senderAddress = sender,
                    merchantNormalized = sender.lowercase(),
                    merchantDisplayName = sender,
                    couponCode = "SAVE$smsRowId",
                    discountSummary = "50% off",
                    expiryEpochMillis = now + 86_400_000L,
                    confidence = 0.9f,
                    status = ExtractedOfferStatus.ACTIVE,
                    sourceBodyPreview = body,
                    receivedAtEpochMillis = now,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            ),
        )
        database.reminderScheduleDao().upsertReminderWithSchedule(
            reminder =
                ReminderEntity(
                    reminderId = "rem:$smsRowId",
                    sourceMessageId = smsRowId,
                    reminderType = ReminderType.BILL.name,
                    title = "Offer $smsRowId",
                    eventEpochMillis = now + 86_400_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            schedule =
                ReminderScheduleEntity(
                    scheduleId = "sched:$smsRowId",
                    reminderId = "rem:$smsRowId",
                    triggerEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
        )
    }
}
