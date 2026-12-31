package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.core.telephony.SystemBlocklistSyncCoordinator
import com.mysmsapp.privatesms.core.telephony.UnavailableSystemBlockedNumbersProvider
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1226BlockingRetroactivePurgeTest {
    private lateinit var database: PrivateSmsDatabase
    private val now = 1_765_000_000_000L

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
    fun addRule_blockQuarantinedSenders_setRuleEnabled_updateRule_andImportPurgeOffersAndReminders() =
        runBlocking {
            val purgedReminderSourceIds = mutableListOf<Long>()
            val repository =
                createRepository(
                    purgeRemindersForSourceMessageIds = { ids, _ ->
                        purgedReminderSourceIds += ids
                        database.reminderScheduleDao().deleteRemindersBySourceMessageIds(ids.toList())
                    },
                )
            seedAllFixtures()
            repository.addTrustedSender("AD-TRUSTED-P", nowEpochMillis = now)

            repository.addRule(BlockingRuleKind.SENDER, "AD-PROMOA-P", nowEpochMillis = now + 100L)
            assertPurged(purgedReminderSourceIds, expectedId = 101L)

            purgedReminderSourceIds.clear()
            repository.blockQuarantinedSenders(listOf("AD-PROMOB-P"), nowEpochMillis = now + 200L)
            assertPurged(purgedReminderSourceIds, expectedId = 102L)

            val ruleC = repository.addRule(BlockingRuleKind.SENDER, "AD-PROMOC-P", nowEpochMillis = now + 300L)
            repository.setRuleEnabled(ruleC.ruleId, enabled = false, nowEpochMillis = now + 350L)
            seedSmsOfferAndReminder(103L, "AD-PROMOC-P", "Paused deal SAVE30 on PromoC")
            purgedReminderSourceIds.clear()
            repository.setRuleEnabled(ruleC.ruleId, enabled = true, nowEpochMillis = now + 400L)
            assertPurged(purgedReminderSourceIds, expectedId = 103L)

            purgedReminderSourceIds.clear()
            repository.updateRule(ruleC.ruleId, BlockingRuleKind.SENDER, "AD-PROMOD-P", nowEpochMillis = now + 500L)
            assertPurged(purgedReminderSourceIds, expectedId = 104L)

            purgedReminderSourceIds.clear()
            repository.applyBlocklistImport(
                parsed = buildImportPayload(),
                mode = BlocklistImportMode.MERGE,
                nowEpochMillis = now + 600L,
            )
            assertPurged(purgedReminderSourceIds, expectedId = 105L)

            assertEquals(listOf("sms:106"), database.extractedOfferDao().getAllOffersSnapshot().map { it.sourceSmsId })
            assertEquals(listOf(106L), database.reminderScheduleDao().getDistinctReminderSourceMessageIds())
        }

    private suspend fun seedAllFixtures() {
        seedSmsOfferAndReminder(101L, "AD-PROMOA-P", "Flash deal SAVE10 on PromoA")
        seedSmsOfferAndReminder(102L, "AD-PROMOB-P", "Bulk deal SAVE20 on PromoB")
        seedSmsOfferAndReminder(103L, "AD-PROMOC-P", "Paused deal SAVE30 on PromoC")
        seedSmsOfferAndReminder(104L, "AD-PROMOD-P", "Edited deal SAVE40 on PromoD")
        seedSmsOfferAndReminder(105L, "AD-PROMOE-P", "Imported deal SAVE50 on PromoE")
        seedSmsOfferAndReminder(106L, "AD-TRUSTED-P", "Trusted VIP deal MEGADEAL on Trusted")
    }

    private suspend fun assertPurged(
        purgedReminderSourceIds: List<Long>,
        expectedId: Long,
    ) {
        assertEquals(listOf(expectedId), purgedReminderSourceIds)
        assertTrue(database.extractedOfferDao().getAllOffersSnapshot().none { it.sourceSmsId == "sms:$expectedId" })
    }

    private fun buildImportPayload(): ParsedBlocklistImport =
        ParsedBlocklistImport(
            format = BlocklistImportFormat.JSON,
            rules =
                listOf(
                    ImportedBlockRuleCandidate(
                        kind = BlockingRuleKind.SENDER,
                        displayPattern = "AD-PROMOE-P",
                        normalizedPattern = "ad-promoe-p",
                        isEnabled = true,
                    ),
                    ImportedBlockRuleCandidate(
                        kind = BlockingRuleKind.KEYWORD,
                        displayPattern = "MEGADEAL",
                        normalizedPattern = "megadeal",
                        isEnabled = true,
                    ),
                ),
            trustedSenders = emptyList(),
            inFileDuplicateCount = 0,
            skippedInvalidCount = 0,
        )

    private suspend fun seedSmsOfferAndReminder(
        numericId: Long,
        sender: String,
        body: String,
    ) {
        val smsId = "sms:$numericId"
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
                    offerId = "offer-$numericId",
                    sourceSmsId = smsId,
                    senderAddress = sender,
                    merchantNormalized = sender.lowercase(),
                    merchantDisplayName = sender,
                    couponCode = "CODE$numericId",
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
                    reminderId = "rem-$numericId",
                    sourceMessageId = numericId,
                    reminderType = ReminderType.BILL.name,
                    title = "Reminder $numericId",
                    eventEpochMillis = now + 86_400_000L,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
            schedule =
                ReminderScheduleEntity(
                    scheduleId = "sched-$numericId",
                    reminderId = "rem-$numericId",
                    triggerEpochMillis = now + 3_600_000L,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = now,
                    updatedAtEpochMillis = now,
                ),
        )
    }

    private fun createRepository(purgeRemindersForSourceMessageIds: suspend (Collection<Long>, Long) -> Int): BlockingRepository {
        val blockRuleDao = database.blockRuleDao()
        val trustedSenderDao = database.trustedSenderDao()
        return BlockingRepository(
            blockRuleDao = blockRuleDao,
            passbookDao = database.passbookDao(),
            singleMessageOverrideDao = database.singleMessageOverrideDao(),
            blockRuleMatcher = BlockRuleMatcher(blockRuleDao, trustedSenderDao),
            appMetadataDao = database.appMetadataDao(),
            vaultTrashDao = database.vaultTrashDao(),
            vaultTrashStateMachine = mockk<VaultTrashStateMachine>(relaxed = true),
            contactsResolver = EmptyContactsResolver,
            trustedSenderDao = trustedSenderDao,
            database = database,
            activeSimProvider = EmptyActiveSimProvider,
            systemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
            systemBlocklistSyncCoordinator =
                SystemBlocklistSyncCoordinator(
                    systemBlockedNumbersProvider = UnavailableSystemBlockedNumbersProvider,
                    appMetadataDao = database.appMetadataDao(),
                    blockRuleDao = blockRuleDao,
                ),
            extractedOfferDao = database.extractedOfferDao(),
            reminderScheduleDao = database.reminderScheduleDao(),
            purgeRemindersForSourceMessageIds = purgeRemindersForSourceMessageIds,
        )
    }
}
