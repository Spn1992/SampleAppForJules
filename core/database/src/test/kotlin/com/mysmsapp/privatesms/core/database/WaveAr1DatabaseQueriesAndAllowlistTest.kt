package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.ScheduledMessagePartState
import com.mysmsapp.privatesms.core.model.ScheduledMessageState
import kotlinx.coroutines.flow.first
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
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAr1DatabaseQueriesAndAllowlistTest {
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
    fun `ReminderScheduleDao observeNonDismissedRemindersWithSchedules excludes DISMISSED and joins schedules`() =
        runTest {
            val scheduleDao = db.reminderScheduleDao()
            val now = 1_765_000_000_000L

            scheduleDao.upsertReminder(
                ReminderEntity(
                    reminderId = "rem-active",
                    sourceMessageId = 1L,
                    reminderType = "BILL",
                    title = "BESCOM Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = now + 10_000L,
                    amountPaise = 120_000L,
                    referenceCode = "B1",
                    status = "ACTIVE",
                    recurrenceRule = null,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            scheduleDao.upsertReminder(
                ReminderEntity(
                    reminderId = "rem-dismissed",
                    sourceMessageId = 2L,
                    reminderType = "BILL",
                    title = "Old Bill",
                    providerName = "BESCOM",
                    eventEpochMillis = now + 5_000L,
                    amountPaise = 50_000L,
                    referenceCode = "B2",
                    status = "DISMISSED",
                    recurrenceRule = null,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            scheduleDao.upsertSchedule(
                ReminderScheduleEntity(
                    scheduleId = "sched-1",
                    reminderId = "rem-active",
                    triggerEpochMillis = now + 8_000L,
                    exactAlarmGranted = true,
                    firedAtEpochMillis = null,
                    firedInDirectBoot = false,
                    snoozedUntilMillis = null,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            val activeWithSchedules = scheduleDao.observeNonDismissedRemindersWithSchedules().first()
            assertEquals(1, activeWithSchedules.size)
            assertEquals("rem-active", activeWithSchedules.single().reminder.reminderId)
            assertEquals(listOf("sched-1"), activeWithSchedules.single().schedules.map { it.scheduleId })
        }

    @Test
    fun `ScheduledMessageLedgerDao observeWithPartsByStates filters by state and joins parts`() =
        runTest {
            val ledgerDao = db.scheduledMessageLedgerDao()
            val now = 1_765_000_000_000L

            ledgerDao.upsertMessage(
                sampleScheduledMessage("sched-queued", ScheduledMessageState.SCHEDULED, now + 60_000L, now),
            )
            ledgerDao.upsertMessage(
                sampleScheduledMessage("sched-sent", ScheduledMessageState.SENT, now - 60_000L, now),
            )
            ledgerDao.upsertParts(
                listOf(
                    ScheduledMessagePartEntity(
                        scheduleUuid = "sched-queued",
                        partIndex = 0,
                        totalParts = 1,
                        charStartOffset = 0,
                        charEndOffset = 15,
                        state = ScheduledMessagePartState.QUEUED.name,
                        requestCode = 1001,
                        attemptCount = 0,
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                ),
            )

            val scheduled = ledgerDao.observeWithPartsByStates(listOf(ScheduledMessageState.SCHEDULED.name)).first()
            assertEquals(1, scheduled.size)
            assertEquals("sched-queued", scheduled.single().message.scheduleUuid)
            assertEquals(listOf(0), scheduled.single().parts.map { it.partIndex })
        }

    private fun sampleScheduledMessage(
        uuid: String,
        state: ScheduledMessageState,
        scheduledForMillis: Long,
        nowMillis: Long,
    ): ScheduledMessageEntity =
        ScheduledMessageEntity(
            scheduleUuid = uuid,
            conversationId = 42L,
            recipientAddress = "+919820144120",
            recipientDisplayName = "Aarav",
            bodyText = "Happy Birthday!",
            subId = 1,
            simLabel = "SIM 1",
            scheduledForEpochMillis = scheduledForMillis,
            exactAlarmGranted = true,
            state = state.name,
            attemptCount = 0,
            providerMessageUri = null,
            createdAtEpochMillis = nowMillis,
            updatedAtEpochMillis = nowMillis,
        )

    @Test
    fun `AppMetadataDao upsertValue preserves createdAtEpochMillis while updating value and updatedAtEpochMillis`() =
        runTest {
            val dao = db.appMetadataDao()
            dao.upsertValue(key = "pref.swipe.left", value = "ARCHIVE", nowMillis = 1_000L)
            val initial = dao.getByKey("pref.swipe.left")!!
            assertEquals("ARCHIVE", initial.metadataValue)
            assertEquals(1_000L, initial.createdAtEpochMillis)
            assertEquals(1_000L, initial.updatedAtEpochMillis)

            dao.upsertValue(key = "pref.swipe.left", value = "DELETE", nowMillis = 5_000L)
            val updated = dao.getByKey("pref.swipe.left")!!
            assertEquals("DELETE", updated.metadataValue)
            assertEquals(1_000L, updated.createdAtEpochMillis)
            assertEquals(5_000L, updated.updatedAtEpochMillis)
        }

    @Test
    @Suppress("LongMethod")
    fun `TrustedSenderDao and BlockRuleMatcher allowlist bypass all deny rule types with normalization`() =
        runTest {
            val blockRuleDao = db.blockRuleDao()
            val trustedSenderDao = db.trustedSenderDao()
            val matcher = BlockRuleMatcher(blockRuleDao = blockRuleDao, trustedSenderDao = trustedSenderDao)
            val now = 1_765_000_000_000L

            // Seed all 4 deny rule types
            blockRuleDao.upsertRule(
                BlockRuleEntity("r-sender", BlockRuleType.SENDER.name, "+91 98201 44120", "+919820144120", now, now),
            )
            blockRuleDao.upsertRule(
                BlockRuleEntity("r-header", BlockRuleType.HEADER.name, "AD-HDFCBK-S", "AD-HDFCBK-S", now, now),
            )
            blockRuleDao.upsertRule(
                BlockRuleEntity("r-prefix", BlockRuleType.PREFIX.name, "+919820", "+919820", now, now),
            )
            blockRuleDao.upsertRule(
                BlockRuleEntity("r-keyword", BlockRuleType.KEYWORD.name, "instant loan", "instant loan", now, now),
            )

            // Before allowlisting, sender + keyword match deny rules
            assertNotNull(matcher.findMatchingRule("+91 98201 44120", "Get instant loan now", isSavedContact = false))
            assertNotNull(matcher.findMatchingRule("AD-HDFCBK-S", "Get instant loan now", isSavedContact = false))
            assertFalse(matcher.isTrustedSender("+91 98201 44120"))

            // Trust both phone number (via 10-digit/E.164 normalization) and DLT header
            val normalizedPhone = BlockRuleMatcher.normalizePattern(BlockRuleType.SENDER, "+91 98201 44120")
            val normalizedHeader = BlockRuleMatcher.normalizePattern(BlockRuleType.HEADER, "AD-HDFCBK-S")
            trustedSenderDao.upsert(
                TrustedSenderEntity(
                    trustedId = "ts-phone",
                    displayAddress = "+91 98201 44120",
                    normalizedAddress = normalizedPhone,
                    note = "Trusted contact",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )
            trustedSenderDao.upsert(
                TrustedSenderEntity(
                    trustedId = "ts-header",
                    displayAddress = "AD-HDFCBK-S",
                    normalizedAddress = normalizedHeader,
                    note = "Bank",
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            )

            // Allowlist precedence bypasses SENDER, HEADER, PREFIX, and KEYWORD rules
            assertTrue(matcher.isTrustedSender("9820144120"))
            assertTrue(matcher.isTrustedSender("+91 98201 44120"))
            assertTrue(matcher.isTrustedSender("AD-HDFCBK-S"))
            assertNull(matcher.findMatchingRule("9820144120", "Get instant loan now", isSavedContact = false))
            assertNull(matcher.findMatchingRule("+91 98201 44120", "Get instant loan now", isSavedContact = false))
            assertNull(matcher.findMatchingRule("AD-HDFCBK-S", "Get instant loan now", isSavedContact = false))

            // Removing from trusted_senders restores deny rule matching
            trustedSenderDao.deleteById("ts-phone")
            assertFalse(matcher.isTrustedSender("+91 98201 44120"))
            assertNotNull(matcher.findMatchingRule("+91 98201 44120", "Hello", isSavedContact = false))
        }

    @Test
    fun `ThreadTriageStateDao clearArchivedForThreadKeys preserves other flags and chunks over 500 keys`() =
        runTest {
            val triageDao = db.threadTriageStateDao()
            assertEquals(0, triageDao.clearArchivedForThreadKeys(emptyList(), updatedAtMillis = 2_000L))

            val keys = (1..520).map { "thread-$it" }
            keys.forEachIndexed { idx, key ->
                triageDao.upsert(
                    ThreadTriageStateEntity(
                        threadKey = key,
                        isPinned = idx % 2 == 0,
                        pinnedAtMillis = if (idx % 2 == 0) 1_000L else 0L,
                        isStarred = idx % 3 == 0,
                        isArchived = true,
                        isMuted = idx % 5 == 0,
                        updatedAtMillis = 1_000L,
                    ),
                )
            }

            val cleared = triageDao.clearArchivedForThreadKeys(keys, updatedAtMillis = 9_999L)
            assertEquals(520, cleared)
            assertTrue(triageDao.getAll().none { it.isArchived })

            val sample0 = triageDao.getByThreadKey("thread-1")!!
            assertFalse(sample0.isArchived)
            assertTrue(sample0.isPinned)
            assertTrue(sample0.isStarred)
            assertTrue(sample0.isMuted)
            assertEquals(9_999L, sample0.updatedAtMillis)
        }

    @Test
    fun `TrustedSenderDao deleteByIds chunks over 500 ids and replaceAll swaps rows atomically`() =
        runTest {
            val trustedSenderDao = db.trustedSenderDao()
            val now = 1_765_000_000_000L

            assertEquals(0, trustedSenderDao.deleteByIds(emptyList()))

            val initial =
                (1..520).map { index ->
                    TrustedSenderEntity(
                        trustedId = "ts-$index",
                        displayAddress = "SENDER$index",
                        normalizedAddress = "SENDER$index",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    )
                }
            trustedSenderDao.upsertAll(initial)
            assertEquals(520, trustedSenderDao.getAll().size)

            val deleted = trustedSenderDao.deleteByIds(initial.map { it.trustedId })
            assertEquals(520, deleted)
            assertTrue(trustedSenderDao.getAll().isEmpty())

            val replacement =
                listOf(
                    TrustedSenderEntity(
                        trustedId = "rep-1",
                        displayAddress = "HDFCBK",
                        normalizedAddress = "HDFCBK",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                    TrustedSenderEntity(
                        trustedId = "rep-2",
                        displayAddress = "ICICIB",
                        normalizedAddress = "ICICIB",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
            trustedSenderDao.replaceAll(replacement)
            assertEquals(setOf("HDFCBK", "ICICIB"), trustedSenderDao.getAll().map { it.displayAddress }.toSet())

            trustedSenderDao.replaceAll(emptyList())
            assertTrue(trustedSenderDao.getAll().isEmpty())
        }
}
