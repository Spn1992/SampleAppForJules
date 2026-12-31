package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SenderAddressNormalizer
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1281BlockingPurgesSnoozedRemindersTest {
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
    fun `adding an enabled sender block rule purges matching snoozed reminders by normalized sender key`() =
        runTest {
            val now = 1_800_000_000_000L
            val targetSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000700")
            val otherSenderKey = SenderAddressNormalizer.DEFAULT.normalize("+15550000701")

            val reminderDao = db.reminderScheduleDao()
            listOf(
                Triple("snooze-target", targetSenderKey, "+15550000700"),
                Triple("snooze-other", otherSenderKey, "+15550000701"),
                Triple("manual-custom", null, null),
            ).forEach { (id, senderKey, rawSender) ->
                reminderDao.upsertReminderWithSchedule(
                    reminder =
                        ReminderEntity(
                            reminderId = id,
                            sourceMessageId = null,
                            reminderType = ReminderType.CUSTOM.name,
                            title = "Reminder $id",
                            eventEpochMillis = now + 3_600_000L,
                            status = ReminderStatus.ACTIVE.name,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                            sourceThreadId = if (senderKey != null) 700L else null,
                            normalizedSenderKey = senderKey,
                            conversationSender = rawSender,
                        ),
                    schedule =
                        ReminderScheduleEntity(
                            scheduleId = "sched-$id",
                            reminderId = id,
                            triggerEpochMillis = now + 3_600_000L,
                            exactAlarmGranted = true,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                )
            }

            val purgedSenderKeys = mutableListOf<String>()
            val repository =
                BlockingRepository(
                    blockRuleDao = db.blockRuleDao(),
                    passbookDao = db.passbookDao(),
                    singleMessageOverrideDao = db.singleMessageOverrideDao(),
                    blockRuleMatcher = BlockRuleMatcher(db.blockRuleDao()),
                    appMetadataDao = db.appMetadataDao(),
                    database = db,
                    reminderScheduleDao = reminderDao,
                    purgeRemindersForNormalizedSenderKeys = { keys, _ ->
                        purgedSenderKeys += keys
                        reminderDao.deleteRemindersByNormalizedSenderKeys(keys.toList())
                    },
                )

            repository.addRule(
                kind = BlockingRuleKind.SENDER,
                rawPattern = "+15550000700",
                nowEpochMillis = now,
            )

            assertEquals(listOf(targetSenderKey), purgedSenderKeys)
            assertEquals(listOf(otherSenderKey), reminderDao.getDistinctReminderNormalizedSenderKeys())
        }
}
