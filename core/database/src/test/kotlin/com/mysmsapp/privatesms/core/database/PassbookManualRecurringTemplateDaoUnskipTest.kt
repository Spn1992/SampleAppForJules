package com.mysmsapp.privatesms.core.database

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PassbookManualRecurringTemplateDaoUnskipTest {
    @Test
    fun `unskipOccurrenceAtomically deletes SKIPPED occurrence and updates template atomically`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookManualRecurringTemplateDao()
                val skippedTemplate =
                    sampleTemplate(
                        id = "mrt_rent",
                        remainingCount = 2,
                        lastProcessedDueDateIso = "2026-03-01",
                    )
                val skippedOccurrence =
                    PassbookManualRecurringOccurrenceEntity(
                        occurrenceKey = "mrt_rent:2026-03-01",
                        templateId = "mrt_rent",
                        dueLocalDateIso = "2026-03-01",
                        status = "SKIPPED",
                        postedExpenseId = null,
                        processedAtEpochMillis = 1_772_366_400_000L,
                    )
                dao.upsertTemplate(skippedTemplate)
                dao.upsertOccurrences(listOf(skippedOccurrence))

                val restoredTemplate =
                    skippedTemplate.copy(
                        remainingCount = 3,
                        lastProcessedDueDateIso = null,
                        updatedAtEpochMillis = 1_772_366_500_000L,
                    )
                val unskipped =
                    dao.unskipOccurrenceAtomically(
                        occurrenceKey = "mrt_rent:2026-03-01",
                        updatedTemplate = restoredTemplate,
                    )

                assertTrue(unskipped)
                assertTrue(dao.getAllOccurrencesSnapshot().isEmpty())
                val persisted = dao.getAllTemplatesSnapshot().single()
                assertEquals(3, persisted.remainingCount)
                assertNull(persisted.lastProcessedDueDateIso)
            } finally {
                db.close()
            }
        }

    @Test
    fun `unskipOccurrenceAtomically ignores POSTED and missing occurrences without mutating template`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val dao = db.passbookManualRecurringTemplateDao()
                val template =
                    sampleTemplate(
                        id = "mrt_gym",
                        remainingCount = 4,
                        lastProcessedDueDateIso = "2026-03-05",
                    )
                val postedOccurrence =
                    PassbookManualRecurringOccurrenceEntity(
                        occurrenceKey = "mrt_gym:2026-03-05",
                        templateId = "mrt_gym",
                        dueLocalDateIso = "2026-03-05",
                        status = "POSTED",
                        postedExpenseId = "cash_rec_mrt_gym_2026-03-05",
                        processedAtEpochMillis = 1_772_712_000_000L,
                    )
                dao.upsertTemplate(template)
                dao.upsertOccurrences(listOf(postedOccurrence))

                val tamperedTemplate = template.copy(remainingCount = 99, lastProcessedDueDateIso = null)
                assertFalse(
                    dao.unskipOccurrenceAtomically(
                        occurrenceKey = "mrt_gym:2026-03-05",
                        updatedTemplate = tamperedTemplate,
                    ),
                )
                assertFalse(
                    dao.unskipOccurrenceAtomically(
                        occurrenceKey = "mrt_gym:2026-04-05",
                        updatedTemplate = tamperedTemplate,
                    ),
                )

                assertEquals(1, dao.getAllOccurrencesSnapshot().size)
                val persisted = dao.getAllTemplatesSnapshot().single()
                assertEquals(4, persisted.remainingCount)
                assertEquals("2026-03-05", persisted.lastProcessedDueDateIso)
            } finally {
                db.close()
            }
        }

    private fun sampleTemplate(
        id: String,
        remainingCount: Int?,
        lastProcessedDueDateIso: String?,
    ): PassbookManualRecurringTemplateEntity =
        PassbookManualRecurringTemplateEntity(
            id = id,
            direction = "DEBIT",
            merchantName = "House Rent",
            amountPaise = 1_500_000L,
            categoryKey = "BILLS_AND_UTILITIES",
            cadence = "MONTHLY",
            startDateIso = "2026-03-01",
            endDateIso = "2026-12-01",
            remainingCount = remainingCount,
            postingMode = "CONFIRM_ON_DUE",
            lifecycleState = "ACTIVE",
            note = "",
            tagsJson = "[]",
            lastProcessedDueDateIso = lastProcessedDueDateIso,
            createdAtEpochMillis = 1_772_366_000_000L,
            updatedAtEpochMillis = 1_772_366_400_000L,
        )
}
