package com.mysmsapp.privatesms

import android.Manifest
import android.app.AlarmManager
import android.app.Application
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.database.SingleMessageOverrideEntity
import com.mysmsapp.privatesms.core.database.TrustedSenderEntity
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.ScheduleNotificationHelper
import com.mysmsapp.privatesms.core.security.DirectBootTriggerIndexStore
import com.mysmsapp.privatesms.core.security.DirectBootWrappingKeyProvider
import com.mysmsapp.privatesms.core.telephony.IngestedTelephonyMessage
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.core.telephony.schedule.ExactAlarmCapability
import com.mysmsapp.privatesms.core.telephony.schedule.FallbackWorkScheduler
import com.mysmsapp.privatesms.core.telephony.schedule.UserUnlockedChecker
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager
import java.time.LocalDate
import java.time.ZoneId
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.inject.Provider

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1226IngestionSpamAndBlockGatingTest {
    private lateinit var app: Application
    private lateinit var database: PrivateSmsDatabase
    private lateinit var directBootIndexStore: DirectBootTriggerIndexStore
    private lateinit var coordinator: DirectBootScheduleCoordinator
    private lateinit var passbookRepo: OfflinePassbookRepository
    private lateinit var scopedInboxRepo: ScopedInboxRepository
    private lateinit var ingestor: SqlCipherTelephonySmsBatchIngestor
    private val istZone = ZoneId.of("Asia/Kolkata")
    private val nowMs: Long =
        LocalDate
            .of(2026, 12, 10)
            .atTime(9, 0)
            .atZone(istZone)
            .toInstant()
            .toEpochMilli()

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        app
            .createDeviceProtectedStorageContext()
            .noBackupFilesDir
            .listFiles()
            ?.forEach { it.deleteRecursively() }
        database = PrivateSmsDatabase.buildInMemoryForTest(app)
        directBootIndexStore = createDirectBootIndexStore()
        ShadowAlarmManager.setCanScheduleExactAlarms(true)
        coordinator = createScheduleCoordinator()
        passbookRepo = OfflinePassbookRepository(database.passbookDao())
        val ledgerEngine = PassbookLedgerEngine()
        val matcher = BlockRuleMatcher(database.blockRuleDao(), database.trustedSenderDao())
        scopedInboxRepo =
            ScopedInboxRepository(
                database = database,
                passbookLedgerEngine = ledgerEngine,
                passbookRepository = passbookRepo,
                zoneIdProvider = { istZone },
                blockRuleMatcher = matcher,
                purgeRemindersForSourceMessageIds = { ids, ts ->
                    coordinator.purgeRemindersForSourceMessageIds(ids, ts)
                },
            )
        ingestor =
            SqlCipherTelephonySmsBatchIngestor(
                scopedInboxRepository = scopedInboxRepo,
                offlinePassbookRepository = passbookRepo,
                ledgerEngine = ledgerEngine,
                scheduleCoordinator = coordinator,
                clockMillis = { nowMs },
                zoneIdProvider = { istZone },
                blockRuleMatcher = matcher,
            )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `blocked and spam SMS create zero reminders, alarms, Direct Boot entries, or offers while trusted senders pass`() =
        runTest {
            val shadowAlarmManager = shadowOf(app.getSystemService(AlarmManager::class.java))
            seedSpamOverride("sms:2001")
            database.blockRuleDao().upsertRules(
                listOf(
                    blockRule("rule-blocked-bank", BlockRuleType.SENDER, "VM-BLKBNK-S"),
                    blockRule("rule-blocked-promo", BlockRuleType.SENDER, "AD-BLKPROMO-P"),
                    blockRule("rule-keyword-arriving", BlockRuleType.KEYWORD, "ARRIVING"),
                ),
            )
            seedTrustedSender("trusted-vm-s", "VM-TRUSTED-S")

            ingestor.ingestBatch(
                listOf(
                    sms("sms:2001", "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB99111."),
                    sms("sms:2002", "VM-BLKBNK-S", "Your electricity bill of Rs 1,450 is due on 15 Dec 2026. Pay before due date."),
                    sms("sms:2003", "AD-BLKPROMO-P", "Big Sale! Use code SAVE40 for flat 40% off valid till 31 Dec 2026."),
                ),
            )

            assertTrue(
                database
                    .reminderScheduleDao()
                    .observeAllRemindersWithSchedules()
                    .first()
                    .isEmpty(),
            )
            assertTrue(directBootIndexStore.readEntries().isEmpty())
            assertTrue(shadowAlarmManager.scheduledAlarms.isEmpty())
            assertTrue(database.extractedOfferDao().getAllOffersSnapshot().isEmpty())

            ingestor.ingestBatch(
                listOf(sms("sms:2004", "VM-TRUSTED-S", "Amazon: Your package is arriving tomorrow. Tracking AWB77777.")),
            )
            val reminders = database.reminderScheduleDao().observeAllRemindersWithSchedules().first()
            assertEquals(listOf(2004L), reminders.map { it.reminder.sourceMessageId })
            assertTrue(directBootIndexStore.readEntries().isNotEmpty())
        }

    @Test
    fun `blocked or spam delivery confirmation SMS does not auto-complete open delivery reminder`() =
        runTest {
            ingestor.ingestBatch(
                listOf(sms("sms:3001", "VM-AMAZON-S", "Amazon: Your package is arriving tomorrow. Tracking AWB55555.")),
            )
            assertEquals(ReminderStatus.ACTIVE.name, singleReminderStatus())

            seedSpamOverride("sms:3002", updatedAtEpochMs = nowMs + 1_000L)
            database.blockRuleDao().upsertRule(blockRule("rule-blk-delivery", BlockRuleType.SENDER, "VM-BLKDLV-S", nowMs + 1_000L))

            ingestor.ingestBatch(
                listOf(
                    sms("sms:3002", "VM-AMAZON-S", "Amazon: Your package with tracking AWB55555 has been delivered.", nowMs + 60_000L),
                    sms("sms:3003", "VM-BLKDLV-S", "Amazon: Your package with tracking AWB55555 has been delivered.", nowMs + 120_000L),
                ),
            )

            assertEquals(ReminderStatus.ACTIVE.name, singleReminderStatus())
        }

    private fun createDirectBootIndexStore(): DirectBootTriggerIndexStore {
        val wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        return DirectBootTriggerIndexStore(
            context = app,
            wrappingKeyProvider =
                object : DirectBootWrappingKeyProvider {
                    override fun getOrCreateWrappingKey(): SecretKey = wrappingKey
                },
        )
    }

    private fun createScheduleCoordinator(): DirectBootScheduleCoordinator =
        DirectBootScheduleCoordinator(
            context = app,
            directBootIndexStore = directBootIndexStore,
            notificationHelper = ScheduleNotificationHelper(app),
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
            reminderDaoProvider = Provider { database.reminderScheduleDao() },
            ledgerDaoProvider = Provider { database.scheduledMessageLedgerDao() },
            radioDispatcherProvider = Provider { error("Not used") },
            ioDispatcher = UnconfinedTestDispatcher(),
            zoneIdProvider = { istZone },
        )

    private suspend fun seedSpamOverride(
        messageId: String,
        updatedAtEpochMs: Long = nowMs,
    ) {
        database.singleMessageOverrideDao().upsertOverride(
            SingleMessageOverrideEntity(
                messageId = messageId,
                targetCategory = SmsCategory.SPAM.name,
                customFolderName = null,
                updatedAtEpochMs = updatedAtEpochMs,
            ),
        )
    }

    private fun blockRule(
        ruleId: String,
        ruleType: BlockRuleType,
        pattern: String,
        createdAtEpochMillis: Long = nowMs,
    ): BlockRuleEntity =
        BlockRuleEntity(
            ruleId = ruleId,
            ruleType = ruleType.name,
            pattern = pattern,
            normalizedPattern = BlockRuleMatcher.normalizePattern(ruleType, pattern),
            createdAtEpochMillis = createdAtEpochMillis,
            updatedAtEpochMillis = createdAtEpochMillis,
            isEnabled = true,
        )

    private suspend fun seedTrustedSender(
        trustedId: String,
        displayAddress: String,
    ) {
        database.trustedSenderDao().upsert(
            TrustedSenderEntity(
                trustedId = trustedId,
                normalizedAddress = BlockRuleMatcher.normalizeTrustedSenderAddress(displayAddress),
                displayAddress = displayAddress,
                createdAtEpochMillis = nowMs,
                updatedAtEpochMillis = nowMs,
            ),
        )
    }

    private suspend fun singleReminderStatus(): String =
        database
            .reminderScheduleDao()
            .observeAllRemindersWithSchedules()
            .first()
            .single()
            .reminder
            .status

    private fun sms(
        smsId: String,
        sender: String,
        body: String,
        timestampEpochMs: Long = nowMs,
    ): IngestedTelephonyMessage =
        IngestedTelephonyMessage(
            smsId = smsId,
            threadId = 42L,
            senderAddress = sender,
            body = body,
            timestampEpochMs = timestampEpochMs,
            formattedTime = "9:00 AM",
            simSlot = 0,
            isMms = false,
        )
}
