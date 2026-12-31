package com.mysmsapp.privatesms.core.telephony.schedule

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1226SpamReminderSuppressionCoordinatorTest {
    @Test
    fun scheduleExtractedReminders_skipsSpamClassifiedSourceSmsAsDefenseInDepth() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            context
                .createDeviceProtectedStorageContext()
                .noBackupFilesDir
                .listFiles()
                ?.forEach { it.deleteRecursively() }
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            val now = 1_765_000_000_000L
            try {
                val (coordinator, indexStore) = createCoordinator(context, db)
                db.classificationAuditDao().upsertAll(
                    listOf(
                        auditEntity(messageId = "sms:501", category = SmsCategory.SPAM, now = now),
                        auditEntity(messageId = "sms:502", category = SmsCategory.TRANSACTIONS, now = now),
                    ),
                )

                val spamReminderId = UUID.randomUUID().toString()
                val validReminderId = UUID.randomUUID().toString()
                coordinator.scheduleExtractedReminders(
                    requests =
                        listOf(
                            billRequest(
                                spamReminderId,
                                sourceMessageId = 501L,
                                title = "Spam Bill",
                                triggerAt = now + 3_600_000L,
                                now = now,
                            ),
                            billRequest(
                                validReminderId,
                                sourceMessageId = 502L,
                                title = "Valid Bill",
                                triggerAt = now + 7_200_000L,
                                now = now,
                            ),
                        ),
                    nowEpochMillis = now,
                )

                assertNull(db.reminderScheduleDao().getReminderWithSchedules(spamReminderId))
                val stored = db.reminderScheduleDao().observeAllRemindersWithSchedules().first()
                assertEquals(listOf(validReminderId), stored.map { it.reminder.reminderId })
                assertEquals(1, indexStore.readEntries().size)
            } finally {
                db.close()
            }
        }

    private fun auditEntity(
        messageId: String,
        category: SmsCategory,
        now: Long,
    ): ClassificationAuditEntity =
        ClassificationAuditEntity(
            messageId = messageId,
            category = category.name,
            customFolderName = null,
            labelsCsv = "",
            transactionScore = 0.0,
            promotionScore = 0.0,
            confidence = 0.99,
            traiSuffix = if (category == SmsCategory.SPAM) "S" else "T",
            traiPriorWeight = 0.0,
            winningRuleId = "test.rule",
            rulePackVersion = "test",
            normalizedTemplateHash = "",
            phishingFlagged = false,
            passbookEligible = category == SmsCategory.TRANSACTIONS,
            visibleInAllMessages = true,
            evaluatedAtEpochMs = now,
        )

    private fun billRequest(
        reminderId: String,
        sourceMessageId: Long,
        title: String,
        triggerAt: Long,
        now: Long,
    ): ExtractedReminderRequest =
        ExtractedReminderRequest(
            reminderId = reminderId,
            sourceMessageId = sourceMessageId,
            reminderType = ReminderType.BILL,
            title = title,
            providerName = "Bank",
            eventEpochMillis = now + 86_400_000L,
            triggerEpochMillisList = listOf(triggerAt),
            amountPaise = 50_000L,
            referenceCode = "XX1234",
            status = ReminderStatus.ACTIVE,
        )

    private fun createCoordinator(
        context: Context,
        db: PrivateSmsDatabase,
    ): Pair<DirectBootScheduleCoordinator, DirectBootTriggerIndexStore> {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        val indexStore =
            DirectBootTriggerIndexStore(
                context = context,
                wrappingKeyProvider =
                    object : DirectBootWrappingKeyProvider {
                        override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                    },
            )
        val coordinator =
            DirectBootScheduleCoordinator(
                context = context,
                directBootIndexStore = indexStore,
                notificationHelper = ScheduleNotificationHelper(context),
                exactAlarmCapability =
                    object : ExactAlarmCapability {
                        override fun canScheduleExactAlarms(): Boolean = true

                        override fun createRequestExactAlarmIntent(): Intent = Intent()
                    },
                userUnlockedChecker =
                    object : UserUnlockedChecker {
                        override fun isUserUnlocked(): Boolean = true
                    },
                fallbackWorkScheduler =
                    object : FallbackWorkScheduler {
                        override fun scheduleInexactFallbackWork(
                            uniqueKey: String,
                            delayMillis: Long,
                        ) = Unit

                        override fun cancelInexactFallbackWork(uniqueKey: String) = Unit
                    },
                reminderDaoProvider = Provider { db.reminderScheduleDao() },
                ledgerDaoProvider = Provider { db.scheduledMessageLedgerDao() },
                radioDispatcherProvider = Provider { error("Not used") },
                ioDispatcher = Dispatchers.Unconfined,
                zoneIdProvider = { java.time.ZoneId.of("Asia/Kolkata") },
            )
        return coordinator to indexStore
    }
}
