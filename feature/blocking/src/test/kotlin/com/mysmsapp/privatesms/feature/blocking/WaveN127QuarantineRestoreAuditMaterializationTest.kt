package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.SmsCategory
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN127QuarantineRestoreAuditMaterializationTest {
    private lateinit var database: PrivateSmsDatabase
    private lateinit var repository: BlockingRepository

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        repository =
            BlockingRepository(
                blockRuleDao = database.blockRuleDao(),
                passbookDao = database.passbookDao(),
                singleMessageOverrideDao = database.singleMessageOverrideDao(),
                blockRuleMatcher = BlockRuleMatcher(database.blockRuleDao()),
                database = database,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `restoreQuarantinedMessage updates existing SPAM audit row to PERSONAL`() =
        runTest {
            val now = 1_766_600_000_000L
            database.passbookDao().upsertSmsMessages(
                listOf(
                    SmsMessageMetaEntity(
                        smsId = "sms:701",
                        senderAddress = "+15550001111",
                        previewBody = "Sensitive message body that must never enter audit",
                        timestampEpochMillis = now - 2_000L,
                        simSlot = 1,
                        category = SmsCategory.SPAM.name,
                        createdAt = now - 2_000L,
                        updatedAt = now - 2_000L,
                    ),
                ),
            )
            database.classificationAuditDao().upsertAll(
                listOf(
                    ClassificationAuditEntity(
                        messageId = "sms:701",
                        category = SmsCategory.SPAM.name,
                        customFolderName = "OldFolder",
                        labelsCsv = "SPAM",
                        transactionScore = 0.0,
                        promotionScore = 0.2,
                        confidence = 0.9,
                        traiSuffix = "UNKNOWN",
                        traiPriorWeight = 0.0,
                        winningRuleId = "spam.rule",
                        rulePackVersion = "v1",
                        normalizedTemplateHash = "hash-701",
                        phishingFlagged = true,
                        passbookEligible = false,
                        visibleInAllMessages = true,
                        evaluatedAtEpochMs = now - 2_000L,
                    ),
                ),
            )

            repository.restoreQuarantinedMessage(
                item =
                    QuarantinedMessageItem(
                        smsId = "sms:701",
                        senderAddress = "+15550001111",
                        body = "Sensitive message body that must never enter audit",
                        timestampEpochMillis = now - 2_000L,
                        reason = QuarantineReason.Spam,
                    ),
                nowEpochMillis = now,
            )

            val updatedAudit = database.classificationAuditDao().getByMessageId("sms:701")
            assertNotNull(updatedAudit)
            assertEquals(SmsCategory.PERSONAL.name, updatedAudit?.category)
            assertNull(updatedAudit?.customFolderName)
            assertFalse(updatedAudit?.phishingFlagged ?: true)
            assertFalse(updatedAudit.toString().contains("Sensitive message body"))
        }

    @Test
    fun `restoreQuarantinedMessage creates privacy-safe PERSONAL audit row when absent`() =
        runTest {
            val now = 1_766_600_000_000L
            repository.restoreQuarantinedMessage(
                item =
                    QuarantinedMessageItem(
                        smsId = "sms:702",
                        senderAddress = "+15550002222",
                        body = "Second private text",
                        timestampEpochMillis = now - 1_000L,
                        reason = QuarantineReason.UnknownSender,
                    ),
                nowEpochMillis = now + 1_000L,
            )
            val createdAudit = database.classificationAuditDao().getByMessageId("sms:702")
            assertNotNull(createdAudit)
            assertEquals(SmsCategory.PERSONAL.name, createdAudit?.category)
            assertFalse(createdAudit.toString().contains("Second private text"))
        }

    @Test
    fun `restoreQuarantinedMessages atomically updates classification_audit_records for all restored items`() =
        runTest {
            val now = 1_766_700_000_000L
            val items =
                listOf(
                    QuarantinedMessageItem(
                        smsId = "sms:801",
                        senderAddress = "+15550003333",
                        body = "Batch restore one",
                        timestampEpochMillis = now - 2_000L,
                        reason = QuarantineReason.Spam,
                    ),
                    QuarantinedMessageItem(
                        smsId = "sms:802",
                        senderAddress = "+15550004444",
                        body = "Batch restore two",
                        timestampEpochMillis = now - 1_000L,
                        reason = QuarantineReason.UnknownSender,
                    ),
                )

            val result = repository.restoreQuarantinedMessages(items, nowEpochMillis = now)
            assertEquals(2, result.restoredCount)
            assertEquals(
                SmsCategory.PERSONAL.name,
                database.classificationAuditDao().getByMessageId("sms:801")?.category,
            )
            assertEquals(
                SmsCategory.PERSONAL.name,
                database.classificationAuditDao().getByMessageId("sms:802")?.category,
            )
        }
}
