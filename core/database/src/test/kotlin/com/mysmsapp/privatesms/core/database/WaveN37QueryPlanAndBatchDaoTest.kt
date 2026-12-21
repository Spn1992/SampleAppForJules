package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN37QueryPlanAndBatchDaoTest {
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `trash lead queries return null on empty table`() =
        runTest {
            val dao = database.vaultTrashDao()
            assertNull(dao.observeLatestTrashLead().first())
            assertNull(dao.observeLatestNonVaultTrashLead().first())
        }

    @Test
    @Suppress("LongMethod")
    fun `trash lead queries handle mixed trashed_at_millis null and non-null rows and vault filtering`() =
        runTest {
            val dao = database.vaultTrashDao()

            // Only vault-originated trash -> non-vault lead is null, unlocked lead returns it.
            dao.insertMessageMeta(
                meta(
                    threadId = 1L,
                    address = "+15550001",
                    displayTitle = "Vault Origin Newest",
                    protocol = MessageProtocol.MMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_000L,
                    trashedAtMillis = 9_000L,
                ),
            )
            assertNull(dao.observeLatestNonVaultTrashLead().first())
            assertEquals(
                TrashLeadItemProjection("Vault Origin Newest", MessageProtocol.MMS),
                dao.observeLatestTrashLead().first(),
            )

            // Non-vault trash with non-null trashed_at_millis = 5_000.
            dao.insertMessageMeta(
                meta(
                    threadId = 2L,
                    address = "+15550002",
                    displayTitle = "NonVault With TrashedAt",
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 2_000L,
                    trashedAtMillis = 5_000L,
                ),
            )
            assertEquals(
                TrashLeadItemProjection("NonVault With TrashedAt", MessageProtocol.SMS),
                dao.observeLatestNonVaultTrashLead().first(),
            )
            assertEquals(
                TrashLeadItemProjection("Vault Origin Newest", MessageProtocol.MMS),
                dao.observeLatestTrashLead().first(),
            )

            // Non-vault trash with NULL trashed_at_millis and timestamp_millis = 7_000 (> 5_000, < 9_000).
            dao.insertMessageMeta(
                meta(
                    threadId = 3L,
                    address = "+15550003",
                    displayTitle = "NonVault Null TrashedAt",
                    protocol = MessageProtocol.MMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = 7_000L,
                    trashedAtMillis = null,
                ),
            )
            assertEquals(
                TrashLeadItemProjection("NonVault Null TrashedAt", MessageProtocol.MMS),
                dao.observeLatestNonVaultTrashLead().first(),
            )
            assertEquals(
                TrashLeadItemProjection("Vault Origin Newest", MessageProtocol.MMS),
                dao.observeLatestTrashLead().first(),
            )

            // Non-vault trash with NULL trashed_at_millis and timestamp_millis = 12_000 (> 9_000).
            dao.insertMessageMeta(
                meta(
                    threadId = 4L,
                    address = "+15550004",
                    displayTitle = "Null TrashedAt Overall Winner",
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 12_000L,
                    trashedAtMillis = null,
                ),
            )
            assertEquals(
                TrashLeadItemProjection("Null TrashedAt Overall Winner", MessageProtocol.SMS),
                dao.observeLatestNonVaultTrashLead().first(),
            )
            assertEquals(
                TrashLeadItemProjection("Null TrashedAt Overall Winner", MessageProtocol.SMS),
                dao.observeLatestTrashLead().first(),
            )
        }

    @Test
    fun `observeAllHiddenMessages returns VAULT_OWNED and TRASH_OWNED ordered descending per state`() =
        runTest {
            val dao = database.vaultTrashDao()
            dao.insertMessageMeta(
                meta(
                    threadId = 1L,
                    address = "+15551001",
                    displayTitle = "Inbox Active",
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 9_999L,
                ),
            )
            dao.insertMessageMeta(
                meta(
                    threadId = 2L,
                    address = "+15551002",
                    displayTitle = "Vault Old",
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_000L,
                ),
            )
            dao.insertMessageMeta(
                meta(
                    threadId = 3L,
                    address = "+15551003",
                    displayTitle = "Vault New",
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 4_000L,
                ),
            )
            dao.insertMessageMeta(
                meta(
                    threadId = 4L,
                    address = "+15551004",
                    displayTitle = "Trash Old",
                    storageState = MessageStorageState.TRASH_OWNED,
                    timestampMillis = 2_000L,
                ),
            )
            dao.insertMessageMeta(
                meta(
                    threadId = 5L,
                    address = "+15551005",
                    displayTitle = "Trash New",
                    storageState = MessageStorageState.TRASH_OWNED,
                    timestampMillis = 5_000L,
                ),
            )

            val hidden = dao.observeAllHiddenMessages().first()
            assertEquals(4, hidden.size)
            assertTrue(hidden.none { it.storageState == MessageStorageState.PROVIDER_BACKED })

            val vaultRows = hidden.filter { it.storageState == MessageStorageState.VAULT_OWNED }
            val trashRows = hidden.filter { it.storageState == MessageStorageState.TRASH_OWNED }
            assertEquals(listOf("Vault New", "Vault Old"), vaultRows.map { it.displayTitle })
            assertEquals(listOf("Trash New", "Trash Old"), trashRows.map { it.displayTitle })
        }

    @Test
    fun `getPendingActiveSchedulesWithReminderType orders snoozed and unsnoozed ascending and filters suppressed messages`() =
        runTest {
            val reminderDao = database.reminderScheduleDao()
            val vaultDao = database.vaultTrashDao()

            // Suppressed via message_meta (non-PROVIDER_BACKED)
            vaultDao.insertMessageMeta(
                meta(
                    threadId = 10L,
                    address = "AD-SUPP-T",
                    displayTitle = "Suppressed Vault",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 701L,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_000L,
                ),
            )
            // Visible PROVIDER_BACKED row
            vaultDao.insertMessageMeta(
                meta(
                    threadId = 11L,
                    address = "AD-VISIBLE-T",
                    displayTitle = "Visible Inbox",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = 702L,
                    storageState = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = 1_000L,
                ),
            )

            val reminders =
                listOf(
                    reminder(id = "rem-1", sourceMessageId = null),
                    reminder(id = "rem-2", sourceMessageId = 702L),
                    reminder(id = "rem-3", sourceMessageId = null),
                    reminder(id = "rem-suppressed", sourceMessageId = 701L),
                )
            val schedules =
                listOf(
                    // Trigger 3000, snoozed to 5000 -> effective 5000
                    schedule(id = "sched-snoozed-late", reminderId = "rem-1", triggerMillis = 3_000L, snoozedUntilMillis = 5_000L),
                    // Trigger 4000, unsnoozed -> effective 4000
                    schedule(id = "sched-unsnoozed-mid", reminderId = "rem-2", triggerMillis = 4_000L, snoozedUntilMillis = null),
                    // Trigger 6000, snoozed earlier to 2000 -> effective 2000
                    schedule(id = "sched-snoozed-early", reminderId = "rem-3", triggerMillis = 6_000L, snoozedUntilMillis = 2_000L),
                    // Suppressed via message_meta -> excluded
                    schedule(id = "sched-suppressed", reminderId = "rem-suppressed", triggerMillis = 1_000L, snoozedUntilMillis = null),
                )
            reminderDao.upsertRemindersWithSchedulesBatch(reminders, schedules)

            val ordered = reminderDao.getPendingActiveSchedulesWithReminderType()
            assertEquals(
                listOf("sched-snoozed-early", "sched-unsnoozed-mid", "sched-snoozed-late"),
                ordered.map { it.schedule.scheduleId },
            )
        }

    @Test
    fun `PassbookDao getSmsByIds and BlockRuleDao deleteRulesByIds chunk beyond 500 parameters`() =
        runTest {
            val passbookDao = database.passbookDao()
            val blockRuleDao = database.blockRuleDao()

            val total = 1_100
            val smsEntities =
                (1..total).map { i ->
                    SmsMessageMetaEntity(
                        smsId = "sms:$i",
                        senderAddress = "SENDER-$i",
                        previewBody = "Body $i",
                        timestampEpochMillis = 1_700_000_000_000L + i,
                        simSlot = 0,
                        category = "SPAM",
                        createdAt = 1_000L,
                        updatedAt = 1_000L,
                    )
                }
            passbookDao.upsertSmsMessages(smsEntities)

            assertTrue(passbookDao.getSmsByIds(emptyList()).isEmpty())
            val requestedSmsIds = (1..total).map { "sms:$it" } + listOf("sms:1", "sms:500", "sms:99999")
            val loadedSms = passbookDao.getSmsByIds(requestedSmsIds)
            assertEquals(total, loadedSms.size)
            assertEquals((1..total).map { "sms:$it" }.toSet(), loadedSms.map { it.smsId }.toSet())

            val ruleEntities =
                (1..(total + 1)).map { i ->
                    BlockRuleEntity(
                        ruleId = "rule-$i",
                        ruleType = BlockRuleType.SENDER.name,
                        pattern = "+1555000$i",
                        normalizedPattern = "+1555000$i",
                        createdAtEpochMillis = 1_000L + i,
                        updatedAtEpochMillis = 1_000L + i,
                    )
                }
            blockRuleDao.upsertRules(ruleEntities)

            blockRuleDao.deleteRulesByIds(emptyList())
            assertEquals(total + 1, blockRuleDao.getAllRules().size)

            val ruleIdsToDelete = (1..total).map { "rule-$it" } + listOf("rule-1", "rule-500")
            blockRuleDao.deleteRulesByIds(ruleIdsToDelete)
            val remainingRules = blockRuleDao.getAllRules()
            assertEquals(listOf("rule-${total + 1}"), remainingRules.map { it.ruleId })
        }

    @Suppress("LongParameterList")
    private fun meta(
        threadId: Long,
        address: String,
        displayTitle: String,
        protocol: MessageProtocol = MessageProtocol.SMS,
        providerMessageId: Long? = null,
        storageState: MessageStorageState,
        originBeforeTrash: MessageStorageState? = null,
        timestampMillis: Long,
        trashedAtMillis: Long? = null,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = protocol,
            providerMessageId = providerMessageId,
            storageState = storageState,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = timestampMillis,
            isRead = true,
            displayTitle = displayTitle,
            previewSummary = "Preview",
            trashedAtMillis = trashedAtMillis,
            createdAtMillis = timestampMillis,
            updatedAtMillis = timestampMillis,
        )

    private fun reminder(
        id: String,
        sourceMessageId: Long?,
    ): ReminderEntity =
        ReminderEntity(
            reminderId = id,
            sourceMessageId = sourceMessageId,
            reminderType = "BILL",
            title = "Reminder $id",
            providerName = "Provider",
            eventEpochMillis = 10_000L,
            amountPaise = null,
            referenceCode = null,
            status = "ACTIVE",
            recurrenceRule = null,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        )

    private fun schedule(
        id: String,
        reminderId: String,
        triggerMillis: Long,
        snoozedUntilMillis: Long?,
    ): ReminderScheduleEntity =
        ReminderScheduleEntity(
            scheduleId = id,
            reminderId = reminderId,
            triggerEpochMillis = triggerMillis,
            exactAlarmGranted = true,
            firedAtEpochMillis = null,
            firedInDirectBoot = false,
            snoozedUntilMillis = snoozedUntilMillis,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        )
}
