package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.work.testing.TestListenableWorkerBuilder
import com.mysmsapp.privatesms.core.database.IndexingCheckpointEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.AppLogger
import com.mysmsapp.privatesms.core.logging.LogAttributeValue
import com.mysmsapp.privatesms.core.logging.LogEvent
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.IntelligencePluginKind
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.ProviderMessagePageItem
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyPageReader
import com.mysmsapp.privatesms.intelligence.classifier.JointRuleMessageClassifierPlugin
import com.mysmsapp.privatesms.intelligence.classifier.MessageClassifierPlugin
import com.mysmsapp.privatesms.intelligence.extractors.OtpRulePackExtractorPlugin
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerExtractorPlugin
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractionOutput
import com.mysmsapp.privatesms.intelligence.extractors.SmartCardExtractorPlugin
import com.mysmsapp.privatesms.intelligence.extractors.SmartReminderRulePackExtractorPlugin
import com.mysmsapp.privatesms.intelligence.rules.JointSmsScorer
import com.mysmsapp.privatesms.intelligence.rules.RulePackLoader
import com.mysmsapp.privatesms.intelligence.rules.SmsTemplateNormalizer
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import com.mysmsapp.privatesms.intelligence.scam.RulePackScamShieldPlugin
import com.mysmsapp.privatesms.intelligence.scam.ScamSignalPlugin
import com.mysmsapp.privatesms.pipeline.InboxIndexingWorker
import com.mysmsapp.privatesms.pipeline.MessageIntelligencePipeline
import com.mysmsapp.privatesms.core.model.FinancialTransactionState
import com.mysmsapp.privatesms.core.model.UserTransactionOverride
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MessageIntelligencePipelineTest {

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var logger: RecordingAppLogger

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        logger = RecordingAppLogger()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun checkpointResumesAfterProcessDeathWithZeroDuplicates() = runBlocking {
        val guard = createAccessGuard(onboardingCompleted = true, roleHeld = true)
        val reader = FakeTelephonyPageReader(sampleCorpus())
        val basePlugins = createDefaultPlugins()

        // First process runs only 1 page of 2 messages and stops (simulating process death)
        val pipeline1 = MessageIntelligencePipeline(
            classifierPlugins = setOf(basePlugins.classifier),
            extractorPlugins = setOf(basePlugins.otp, basePlugins.reminder, basePlugins.passbook),
            scamPlugins = setOf(basePlugins.scam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )
        val firstPass = pipeline1.runCheckpointedIndexPass(pageSize = 2, maxPages = 1)
        assertEquals(IndexingCheckpointEntity.STATUS_RUNNING, firstPass.status)
        assertEquals(2, firstPass.newlyIndexedMessages)
        assertEquals(2, db.indexedMessageDao().countAllMessagesSync())

        val midCheckpoint = db.indexedMessageDao().getCheckpointSync()
        assertNotNull(midCheckpoint)
        assertEquals(2L, midCheckpoint!!.lastProcessedSmsId)

        // New pipeline instance resumes from SQLCipher checkpoint
        val pipeline2 = MessageIntelligencePipeline(
            classifierPlugins = setOf(basePlugins.classifier),
            extractorPlugins = setOf(basePlugins.otp, basePlugins.reminder, basePlugins.passbook),
            scamPlugins = setOf(basePlugins.scam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )
        val secondPass = pipeline2.runCheckpointedIndexPass(pageSize = 2, maxPages = 10)
        assertEquals(IndexingCheckpointEntity.STATUS_COMPLETED, secondPass.status)
        assertTrue(secondPass.reachedEndOfInbox)
        assertEquals(5, db.indexedMessageDao().countAllMessagesSync())

        // Zero duplicate OTPs or reminders even after re-running completed pass
        val otpsBefore = db.indexedMessageDao().getAllOtpsSync()
        val remindersBefore = db.indexedMessageDao().getAllRemindersSync()
        assertEquals(1, otpsBefore.size)
        assertEquals("482910", otpsBefore.first().code)
        assertTrue(remindersBefore.isNotEmpty())

        pipeline2.runCheckpointedIndexPass(pageSize = 2, maxPages = 10)
        assertEquals(5, db.indexedMessageDao().countAllMessagesSync())
        assertEquals(otpsBefore.size, db.indexedMessageDao().getAllOtpsSync().size)
        assertEquals(remindersBefore.size, db.indexedMessageDao().getAllRemindersSync().size)
    }

    @Test
    fun rulePackUpgradeReindexesOnlyAffectedPluginAndPreservesUserRulesAndOverrides() = runBlocking {
        val guard = createAccessGuard(onboardingCompleted = true, roleHeld = true)
        val reader = FakeTelephonyPageReader(sampleCorpus())
        val basePlugins = createDefaultPlugins()

        val initialPipeline = MessageIntelligencePipeline(
            classifierPlugins = setOf(basePlugins.classifier),
            extractorPlugins = setOf(basePlugins.otp, basePlugins.reminder, basePlugins.passbook),
            scamPlugins = setOf(basePlugins.scam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )
        initialPipeline.runCheckpointedIndexPass(pageSize = 10)

        // Save user Move rule and Passbook override
        val moveRule = ScopedMoveRule(
            ruleId = "user-rule-1",
            normalizedSender = TraiHeaderParser.parse("AX-HDFCBK-S").normalizedSender,
            displaySender = "AX-HDFCBK-S",
            scope = RuleScope.SIMILAR_MESSAGES,
            targetCategory = SmsCategory.PROMOTIONS,
            normalizedTemplateHash = SmsTemplateNormalizer.computeTemplateHash("Pre-approved loan"),
            intentLabels = setOf(MessageLabel.entries.first()),
            createdAtEpochMs = 1_764_920_000_000L,
            updatedAtEpochMs = 1_764_920_000_000L,
        )
        initialPipeline.saveScopedMoveRuleAndReclassify(moveRule, "thread:1")
        initialPipeline.savePassbookOverride(
            UserTransactionOverride(
                transactionId = "txn-hdfc-1",
                overriddenState = FinancialTransactionState.entries.first(),
                overriddenMerchantName = "Self Transfer",
                updatedAtEpochMillis = 1_764_920_000_000L,
            ),
        )

        // Now bump ONLY the OTP extractor plugin version to 2.5.0 and wrap all plugins with call counters
        val classifierCalls = AtomicInteger(0)
        val otpCalls = AtomicInteger(0)
        val reminderCalls = AtomicInteger(0)
        val scamCalls = AtomicInteger(0)

        val countingClassifier = object : MessageClassifierPlugin by basePlugins.classifier {
            override fun classify(
                sms: IncomingSms,
                userRules: List<ScopedMoveRule>,
                singleOverride: com.mysmsapp.privatesms.core.model.SingleMessageOverride?,
            ): ClassificationDecision {
                classifierCalls.incrementAndGet()
                return basePlugins.classifier.classify(sms, userRules, singleOverride)
            }
        }
        val upgradedOtp = object : SmartCardExtractorPlugin by basePlugins.otp {
            override val rulePackVersion: String = "2.5.0"
            override fun extract(sms: IncomingSms, decision: ClassificationDecision): SmartCardExtractionOutput {
                otpCalls.incrementAndGet()
                return basePlugins.otp.extract(sms, decision)
            }
        }
        val countingReminder = object : SmartCardExtractorPlugin by basePlugins.reminder {
            override fun extract(sms: IncomingSms, decision: ClassificationDecision): SmartCardExtractionOutput {
                reminderCalls.incrementAndGet()
                return basePlugins.reminder.extract(sms, decision)
            }
        }
        val countingScam = object : ScamSignalPlugin by basePlugins.scam {
            override fun evaluate(sms: IncomingSms, decision: ClassificationDecision) =
                basePlugins.scam.evaluate(sms, decision).also { scamCalls.incrementAndGet() }
        }

        val upgradedPipeline = MessageIntelligencePipeline(
            classifierPlugins = setOf(countingClassifier),
            extractorPlugins = setOf(upgradedOtp, countingReminder, basePlugins.passbook),
            scamPlugins = setOf(countingScam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )

        val reindexResult = upgradedPipeline.runCheckpointedIndexPass(pageSize = 10)
        assertEquals(5, reindexResult.reindexedMessages)
        assertEquals(5, otpCalls.get())
        assertEquals(0, classifierCalls.get())
        assertEquals(0, reminderCalls.get())
        assertEquals(0, scamCalls.get())

        // Verify stamps updated to 2.5.0 for OTP plugin and user rules/overrides survived intact
        val stamps = db.indexedMessageDao().getStampsForMessageSync("sms:1")
        assertEquals("2.5.0", stamps.first { it.pluginId == OtpRulePackExtractorPlugin.PLUGIN_ID }.rulePackVersion)
        assertEquals(1, db.indexedMessageDao().getAllMoveRulesSync().size)
        assertEquals(1, db.indexedMessageDao().getAllPassbookOverridesSync().size)
        assertEquals("Self Transfer", db.indexedMessageDao().getAllPassbookOverridesSync().first().overriddenMerchantName)
    }

    @Test
    fun throwingPluginNeverDropsMessageFromAllMessagesAndNeverLogsSensitiveOtp() = runBlocking {
        val guard = createAccessGuard(onboardingCompleted = true, roleHeld = true)
        val reader = FakeTelephonyPageReader(sampleCorpus())
        val basePlugins = createDefaultPlugins()

        val crashingPlugin = object : SmartCardExtractorPlugin {
            override val pluginId: String = "extractor.crashing_test"
            override val rulePackVersion: String = "1.0.0"
            override val kind: IntelligencePluginKind = IntelligencePluginKind.REMINDER_EXTRACTOR
            override fun extract(sms: IncomingSms, decision: ClassificationDecision): SmartCardExtractionOutput {
                throw IllegalStateException("Simulated extractor crash")
            }
        }

        val pipeline = MessageIntelligencePipeline(
            classifierPlugins = setOf(basePlugins.classifier),
            extractorPlugins = setOf(basePlugins.otp, crashingPlugin),
            scamPlugins = setOf(basePlugins.scam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )

        val result = pipeline.runCheckpointedIndexPass(pageSize = 10)
        assertEquals(5, result.pluginErrors)
        assertEquals(5, db.indexedMessageDao().countAllMessagesSync())

        val stamps = db.indexedMessageDao().getStampsForMessageSync("sms:1")
        assertEquals("ERROR", stamps.first { it.pluginId == "extractor.crashing_test" }.status)
        assertTrue(logger.events.isNotEmpty())
        assertTrue(logger.events.none { it.contains("482910") || it.contains("18,450") })
    }

    @Test
    fun roleLossImmediatelyHaltsTelephonyReadsAndWorkManagerWorker() = runBlocking {
        val guard = createAccessGuard(onboardingCompleted = true, roleHeld = false)
        val reader = FakeTelephonyPageReader(sampleCorpus())
        val basePlugins = createDefaultPlugins()

        val pipeline = MessageIntelligencePipeline(
            classifierPlugins = setOf(basePlugins.classifier),
            extractorPlugins = setOf(basePlugins.otp, basePlugins.reminder, basePlugins.passbook),
            scamPlugins = setOf(basePlugins.scam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )

        val worker = TestListenableWorkerBuilder<InboxIndexingWorker>(context)
            .setWorkerFactory(
                object : androidx.work.WorkerFactory() {
                    override fun createWorker(
                        appContext: Context,
                        workerClassName: String,
                        workerParameters: androidx.work.WorkerParameters,
                    ) = InboxIndexingWorker(appContext, workerParameters, pipeline, guard)
                },
            )
            .build()

        val workResult = worker.doWork()
        assertTrue(workResult is androidx.work.ListenableWorker.Result.Success)
        assertEquals(0, reader.readCalls.get())
        assertEquals(0, db.indexedMessageDao().countAllMessagesSync())
    }

    @Test
    fun steadyStatePipelineLatencyIsUnder20msPerMessage() = runBlocking {
        val guard = createAccessGuard(onboardingCompleted = true, roleHeld = true)
        val baseCorpus = sampleCorpus()
        val largeCorpus = (0 until 20).flatMap { batchIndex ->
            baseCorpus.mapIndexed { idx, item ->
                val rowId = (batchIndex * baseCorpus.size + idx + 1).toLong()
                item.copy(
                    providerRowId = rowId,
                    messageId = "sms:$rowId",
                    timestampEpochMs = item.timestampEpochMs + batchIndex * 60_000L,
                )
            }
        }
        val reader = FakeTelephonyPageReader(largeCorpus)
        val basePlugins = createDefaultPlugins()

        val pipeline = MessageIntelligencePipeline(
            classifierPlugins = setOf(basePlugins.classifier),
            extractorPlugins = setOf(basePlugins.otp, basePlugins.reminder, basePlugins.passbook),
            scamPlugins = setOf(basePlugins.scam),
            indexedMessageDao = db.indexedMessageDao(),
            telephonyPageReader = reader,
            telephonyAccessGuard = guard,
            appLogger = logger,
        )

        // Warm up JVM regexes & Room
        pipeline.runCheckpointedIndexPass(pageSize = 5, maxPages = 1)

        val startNs = System.nanoTime()
        val result = pipeline.runCheckpointedIndexPass(pageSize = 50)
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0
        val avgMsPerMsg = elapsedMs / result.newlyIndexedMessages.coerceAtLeast(1)
        assertEquals(95, result.newlyIndexedMessages)
        assertTrue("Expected < 20ms/msg, got ${avgMsPerMsg}ms/msg", avgMsPerMsg < 20.0)
    }

    private data class DefaultPluginBundle(
        val classifier: MessageClassifierPlugin,
        val otp: SmartCardExtractorPlugin,
        val reminder: SmartCardExtractorPlugin,
        val passbook: SmartCardExtractorPlugin,
        val scam: ScamSignalPlugin,
    )

    private fun createDefaultPlugins(): DefaultPluginBundle = DefaultPluginBundle(
        classifier = JointRuleMessageClassifierPlugin(JointSmsScorer(RulePackLoader.loadDefault(context))),
        otp = OtpRulePackExtractorPlugin(context),
        reminder = SmartReminderRulePackExtractorPlugin(context),
        passbook = PassbookLedgerExtractorPlugin(),
        scam = RulePackScamShieldPlugin(context),
    )

    private fun createAccessGuard(
        onboardingCompleted: Boolean,
        roleHeld: Boolean,
    ): TelephonyAccessGuard {
        val state = if (onboardingCompleted) {
            OnboardingCompletionState.Completed
        } else {
            OnboardingCompletionState.Incomplete
        }
        val store = object : OnboardingStateStore {
            private val flow = MutableStateFlow(state)
            override val completionState: StateFlow<OnboardingCompletionState> = flow
            override fun completionStateSync(): OnboardingCompletionState = flow.value
            override suspend fun markOnboardingCompleted() {
                flow.value = OnboardingCompletionState.Completed
            }
            override suspend fun resetOnboarding() {
                flow.value = OnboardingCompletionState.Incomplete
            }
        }
        val controller = object : SmsRoleController {
            override fun isSmsRoleAvailable(): Boolean = true
            override fun isSmsRoleHeld(): Boolean = roleHeld
            override fun isNotificationsPermissionGranted(): Boolean = true
            override fun createRequestSmsRoleIntent(): Intent = Intent()
            override fun createAppInfoSettingsIntent(): Intent = Intent()
            override val packageName: String = "com.mysmsapp.privatesms"
            override val sdkInt: Int = 34
        }
        return TelephonyAccessGuard(store, controller)
    }

    private fun sampleCorpus(): List<ProviderMessagePageItem> = listOf(
        ProviderMessagePageItem(
            messageId = "sms:1",
            providerRowId = 1L,
            isMms = false,
            threadId = 1L,
            threadKey = "thread:1",
            senderAddress = "AD-HDFCBK-S",
            body = "482910 is your OTP for HDFC Bank NetBanking login. Valid for 10 mins. Do not share.",
            timestampEpochMs = 1_764_920_000_000L,
            isRead = false,
            subId = 1,
        ),
        ProviderMessagePageItem(
            messageId = "sms:2",
            providerRowId = 2L,
            isMms = false,
            threadId = 1L,
            threadKey = "thread:1",
            senderAddress = "AX-HDFCBK-S",
            body = "HDFC Bank Credit Card XX4821 used for INR 18,450.00 at AMAZON. Avl Bal INR 1,42,300.00",
            timestampEpochMs = 1_764_920_060_000L,
            isRead = false,
            subId = 1,
        ),
        ProviderMessagePageItem(
            messageId = "sms:3",
            providerRowId = 3L,
            isMms = false,
            threadId = 2L,
            threadKey = "thread:2",
            senderAddress = "VM-IRCTCR-S",
            body = "IRCTC PNR: 2456789012 Train 12952 Rajdhani Express DOJ 14-Dec-2026 Coach B4 Berth 32 Confirmed.",
            timestampEpochMs = 1_764_920_120_000L,
            isRead = true,
            subId = 1,
        ),
        ProviderMessagePageItem(
            messageId = "sms:4",
            providerRowId = 4L,
            isMms = false,
            threadId = 3L,
            threadKey = "thread:3",
            senderAddress = "+919876543210",
            body = "URGENT: Your SBI KYC is suspended! Click http://bit.ly/sbi-kyc-update immediately to avoid block.",
            timestampEpochMs = 1_764_920_180_000L,
            isRead = false,
            subId = 2,
        ),
        ProviderMessagePageItem(
            messageId = "sms:5",
            providerRowId = 5L,
            isMms = false,
            threadId = 4L,
            threadKey = "thread:4",
            senderAddress = "JD-BESCOM-S",
            body = "BESCOM Electricity Bill of Rs. 2,340.00 is due on 18-Dec-2026. Pay before due date.",
            timestampEpochMs = 1_764_920_240_000L,
            isRead = true,
            subId = 1,
        ),
    )

    private class FakeTelephonyPageReader(
        private val items: List<ProviderMessagePageItem>,
    ) : TelephonyPageReader {
        val readCalls = AtomicInteger(0)

        override suspend fun countTotalMessages(): Int = items.size

        override suspend fun readSmsPage(afterRowId: Long, limit: Int): List<ProviderMessagePageItem> {
            readCalls.incrementAndGet()
            return items.filter { !it.isMms && it.providerRowId > afterRowId }.take(limit)
        }

        override suspend fun readMmsPage(afterRowId: Long, limit: Int): List<ProviderMessagePageItem> {
            return items.filter { it.isMms && it.providerRowId > afterRowId }.take(limit)
        }
    }

    private class RecordingAppLogger : AppLogger {
        val events = mutableListOf<String>()
        override fun info(tag: String, event: String) {
            events += "$tag:$event"
        }

        override fun warn(tag: String, event: String) {
            events += "$tag:$event"
        }

        override fun error(tag: String, event: String, throwableClass: String?) {
            events += "$tag:$event:$throwableClass"
        }

        override fun info(tag: String, event: LogEvent, attributes: Map<String, LogAttributeValue>) {
            events += "$tag:${event.code}:$attributes"
        }

        override fun warn(tag: String, event: LogEvent, attributes: Map<String, LogAttributeValue>) {
            events += "$tag:${event.code}:$attributes"
        }

        override fun error(
            tag: String,
            event: LogEvent,
            throwable: Throwable?,
            attributes: Map<String, LogAttributeValue>,
        ) {
            events += "$tag:${event.code}:${throwable?.javaClass?.simpleName}:$attributes"
        }
    }
}
