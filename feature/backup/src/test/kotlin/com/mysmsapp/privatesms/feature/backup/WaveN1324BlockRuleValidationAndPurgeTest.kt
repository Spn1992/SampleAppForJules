package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ReminderEntity
import com.mysmsapp.privatesms.core.database.ReminderScheduleEntity
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.ReminderStatus
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.schedule.DirectBootScheduleCoordinator
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PersistentSmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import javax.inject.Provider

private const val N1324_PURGE_BASE_TS = 1_772_500_000_000L
private const val N1324_SPAM_SENDER = "+15550300999"
private const val N1324_TRUSTED_SENDER = "+15550300777"

private val N1324_PURGE_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1324BlockRuleValidationAndPurgeTest {
    private lateinit var application: Application
    private lateinit var database: PrivateSmsDatabase

    private val immediateDispatchers =
        object : DispatcherProvider {
            override val io: CoroutineDispatcher = Dispatchers.Unconfined
            override val default: CoroutineDispatcher = Dispatchers.Unconfined
            override val main: CoroutineDispatcher = Dispatchers.Unconfined
        }

    @Before
    fun setUp() {
        application = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(application, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor { it.run() }
                .setTransactionExecutor { it.run() }
                .build()
    }

    @After
    fun tearDown() {
        if (database.isOpen) database.close()
    }

    @Test
    fun restoreBlockRulesBatch_skipsInvalidRulesAndRecomputesCanonicalNormalization() =
        runBlocking {
            val store = buildPersistentStore(application, database, immediateDispatchers, coordinator = null)
            val restoredCount =
                store.restoreBlockRulesBatch(
                    listOf(
                        BlockRuleBackupRecord(
                            "   ",
                            "SENDER",
                            N1324_SPAM_SENDER,
                            N1324_SPAM_SENDER,
                            N1324_PURGE_BASE_TS,
                            N1324_PURGE_BASE_TS,
                            true,
                        ),
                        BlockRuleBackupRecord("r-unknown", "UNKNOWN_TYPE", "spam", "spam", N1324_PURGE_BASE_TS, N1324_PURGE_BASE_TS, true),
                        BlockRuleBackupRecord("r-short-kw", "KEYWORD", "a", "a", N1324_PURGE_BASE_TS, N1324_PURGE_BASE_TS, true),
                        BlockRuleBackupRecord(
                            "r-ctrl",
                            "KEYWORD",
                            "bad\u0000word",
                            "badword",
                            N1324_PURGE_BASE_TS,
                            N1324_PURGE_BASE_TS,
                            true,
                        ),
                        BlockRuleBackupRecord("r-redos", "REGEX", "(a+)+$", "(a+)+$", N1324_PURGE_BASE_TS, N1324_PURGE_BASE_TS, true),
                        BlockRuleBackupRecord(
                            ruleId = "  r-valid-sender  ",
                            ruleType = "sender",
                            pattern = " +1 (555) 030-0999 ",
                            normalizedPattern = "TAMPERED_MATCH_ALL",
                            createdAtEpochMillis = N1324_PURGE_BASE_TS,
                            updatedAtEpochMillis = N1324_PURGE_BASE_TS,
                            isEnabled = true,
                        ),
                        BlockRuleBackupRecord(
                            ruleId = "r-valid-kw",
                            ruleType = "KEYWORD",
                            pattern = "  FREE   PRIZE  ",
                            normalizedPattern = "x",
                            createdAtEpochMillis = N1324_PURGE_BASE_TS,
                            updatedAtEpochMillis = N1324_PURGE_BASE_TS,
                            isEnabled = true,
                        ),
                    ),
                )

            assertEquals(2, restoredCount)
            val saved = database.blockRuleDao().getAllRules().associateBy { it.ruleId }
            assertEquals(setOf("r-valid-sender", "r-valid-kw"), saved.keys)
            val senderRule = saved.getValue("r-valid-sender")
            assertEquals("SENDER", senderRule.ruleType)
            assertEquals("+1 (555) 030-0999", senderRule.pattern)
            assertEquals("+15550300999", senderRule.normalizedPattern)
            val kwRule = saved.getValue("r-valid-kw")
            assertEquals("KEYWORD", kwRule.ruleType)
            assertEquals("FREE   PRIZE", kwRule.pattern)
            assertEquals("free   prize", kwRule.normalizedPattern)
        }

    @Test
    fun restoreWithActiveBlockRules_purgesBlockedOffersAndReminders_whilePreservingTrustedSender() =
        runBlocking {
            seedOffersAndReminders(database)
            val coordinator = mockk<DirectBootScheduleCoordinator>(relaxed = true)
            coEvery { coordinator.purgeRemindersForSourceMessageIds(any(), any()) } returns 1
            coEvery { coordinator.purgeRemindersForNormalizedSenderKeys(any(), any()) } returns 0

            val store = buildPersistentStore(application, database, immediateDispatchers, coordinator)
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildBlockRuleAndTrustedArchive(recoveryKey)

            val outcome =
                BackupRestoreManager(store = store, logger = PrivacySafeLogger()).restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                ) as RestoreOutcome.Completed

            assertEquals(2, outcome.organizationCounts.blockRulesRestored)
            val remainingOfferSmsIds =
                database.extractedOfferDao().getOfferMatchCandidates(N1324_PURGE_BASE_TS).map { it.sourceSmsId }
            assertTrue(
                "Offer from blocked sender must be purged after restore",
                "sms:701" !in remainingOfferSmsIds,
            )
            assertTrue(
                "Offer from trusted sender must be preserved after restore",
                "sms:702" in remainingOfferSmsIds,
            )
            coVerify(exactly = 1) {
                coordinator.purgeRemindersForSourceMessageIds(
                    match { ids -> 701L in ids && 702L !in ids },
                    N1324_PURGE_BASE_TS,
                )
            }
        }

    @Test
    fun postRestorePurgeError_isNonFatalWhileCancellationPropagates() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveBytes = buildBlockRuleAndTrustedArchive(recoveryKey)

            val failingPurgeStore =
                object : SmsRestoreStore by InMemorySmsRestoreStore() {
                    override suspend fun restoreBlockRulesBatch(rules: List<BlockRuleBackupRecord>): Int = rules.size

                    override suspend fun purgeDerivedArtifactsForActiveBlockRules(): Unit =
                        throw IllegalStateException("Simulated purge failure")
                }
            val outcome =
                BackupRestoreManager(store = failingPurgeStore, logger = PrivacySafeLogger()).restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                )
            assertTrue("Non-fatal purge failure must not fail restore", outcome is RestoreOutcome.Completed)

            val cancellingPurgeStore =
                object : SmsRestoreStore by InMemorySmsRestoreStore() {
                    override suspend fun restoreBlockRulesBatch(rules: List<BlockRuleBackupRecord>): Int = rules.size

                    override suspend fun purgeDerivedArtifactsForActiveBlockRules(): Unit =
                        throw CancellationException("Cancelled during purge")
                }
            val cancelled =
                try {
                    BackupRestoreManager(store = cancellingPurgeStore, logger = PrivacySafeLogger()).restoreFromArchiveStream(
                        openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                        credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                        conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    )
                    false
                } catch (_: CancellationException) {
                    true
                }
            assertTrue("CancellationException from purge must propagate", cancelled)
        }
}

private fun buildPersistentStore(
    application: Application,
    database: PrivateSmsDatabase,
    dispatchers: DispatcherProvider,
    coordinator: DirectBootScheduleCoordinator?,
): PersistentSmsRestoreStore {
    val roleController = mockk<SmsRoleController>(relaxed = true)
    every { roleController.isSmsRoleHeld() } returns true
    return PersistentSmsRestoreStore(
        context = application,
        databaseProvider = Provider { database },
        smsRoleController = roleController,
        logger = PrivacySafeLogger(),
        scheduleCoordinatorProvider = coordinator?.let { c -> Provider { c } },
        dispatcherProvider = dispatchers,
        providerGateway = null,
        attachmentCrypto = null,
        externalPreferencesContributors = emptySet(),
        clockMillis = { N1324_PURGE_BASE_TS },
    )
}

private suspend fun seedOffersAndReminders(database: PrivateSmsDatabase) {
    seedSmsAndOffers(database)
    seedBillReminders(database)
}

private suspend fun seedSmsAndOffers(database: PrivateSmsDatabase) {
    database.passbookDao().upsertSmsMessages(
        listOf(
            SmsMessageMetaEntity(
                "sms:701",
                N1324_SPAM_SENDER,
                "50% off spam deal",
                N1324_PURGE_BASE_TS - 10_000L,
                0,
                "PROMOTIONS",
                N1324_PURGE_BASE_TS - 10_000L,
                N1324_PURGE_BASE_TS - 10_000L,
            ),
            SmsMessageMetaEntity(
                "sms:702",
                N1324_TRUSTED_SENDER,
                "50% off trusted deal",
                N1324_PURGE_BASE_TS - 10_000L,
                0,
                "PROMOTIONS",
                N1324_PURGE_BASE_TS - 10_000L,
                N1324_PURGE_BASE_TS - 10_000L,
            ),
        ),
    )
    database.extractedOfferDao().upsertAll(
        listOf(
            buildTestOffer("offer-spam", "sms:701", N1324_SPAM_SENDER, "spamco", "SpamCo", "SPAM50", "50% off spam deal"),
            buildTestOffer("offer-trusted", "sms:702", N1324_TRUSTED_SENDER, "trustedco", "TrustedCo", "TRUST50", "50% off trusted deal"),
        ),
    )
}

@Suppress("LongParameterList")
private fun buildTestOffer(
    offerId: String,
    sourceSmsId: String,
    senderAddress: String,
    merchantNormalized: String,
    merchantDisplayName: String,
    couponCode: String,
    preview: String,
): ExtractedOfferEntity =
    ExtractedOfferEntity(
        offerId = offerId,
        sourceSmsId = sourceSmsId,
        senderAddress = senderAddress,
        merchantNormalized = merchantNormalized,
        merchantDisplayName = merchantDisplayName,
        couponCode = couponCode,
        discountSummary = "50% off",
        expiryEpochMillis = N1324_PURGE_BASE_TS + 86_400_000L,
        confidence = 0.9f,
        status = "ACTIVE",
        sourceBodyPreview = preview,
        receivedAtEpochMillis = N1324_PURGE_BASE_TS - 10_000L,
        createdAtEpochMillis = N1324_PURGE_BASE_TS - 5_000L,
        updatedAtEpochMillis = N1324_PURGE_BASE_TS - 5_000L,
    )

private suspend fun seedBillReminders(database: PrivateSmsDatabase) {
    val dueAt = N1324_PURGE_BASE_TS + 3_600_000L
    val createdAt = N1324_PURGE_BASE_TS - 5_000L
    listOf(
        Triple("rem-spam", "sched-spam", 701L to "Spam bill"),
        Triple("rem-trusted", "sched-trusted", 702L to "Trusted bill"),
    ).forEach { (remId, schedId, msgPair) ->
        database.reminderScheduleDao().upsertReminderWithSchedule(
            reminder =
                ReminderEntity(
                    reminderId = remId,
                    sourceMessageId = msgPair.first,
                    reminderType = ReminderType.BILL.name,
                    title = msgPair.second,
                    eventEpochMillis = dueAt,
                    status = ReminderStatus.ACTIVE.name,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = createdAt,
                ),
            schedule =
                ReminderScheduleEntity(
                    scheduleId = schedId,
                    reminderId = remId,
                    triggerEpochMillis = dueAt,
                    exactAlarmGranted = true,
                    createdAtEpochMillis = createdAt,
                    updatedAtEpochMillis = createdAt,
                ),
        )
    }
}

private fun buildBlockRuleAndTrustedArchive(recoveryKey: RecoveryKey): ByteArray {
    val baos = ByteArrayOutputStream()
    val sink =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = baos

            override fun openInputStream(): InputStream = ByteArrayInputStream(baos.toByteArray())
        }
    StreamingBackupEngine().createAndVerifyBackup(
        destinationStore = sink,
        passphrase = "wave-n1324-purge-pass".toCharArray(),
        recoveryKey = recoveryKey,
        argon2Config = N1324_PURGE_ARGON2,
        backupId = UUID.randomUUID(),
        createdAtEpochMillis = N1324_PURGE_BASE_TS,
    ) { output ->
        val writer = BackupArchiveNdjsonCodec.openWriter(output)
        writePurgeArchiveRecords(writer::writeRecord)
        writer.flush()
    }
    return baos.toByteArray()
}

private fun writePurgeArchiveRecords(write: (NdjsonArchiveRecord) -> Unit) {
    write(
        NdjsonArchiveRecord.Header(
            schemaVersion = com.mysmsapp.privatesms.core.model.BackupPayload.CURRENT_SCHEMA_VERSION,
            backupId = UUID.randomUUID().toString(),
            createdAtEpochMs = N1324_PURGE_BASE_TS,
        ),
    )
    write(
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord(
                "br-spam",
                "SENDER",
                N1324_SPAM_SENDER,
                N1324_SPAM_SENDER,
                N1324_PURGE_BASE_TS,
                N1324_PURGE_BASE_TS,
                true,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord(
                "br-trusted",
                "SENDER",
                N1324_TRUSTED_SENDER,
                N1324_TRUSTED_SENDER,
                N1324_PURGE_BASE_TS,
                N1324_PURGE_BASE_TS,
                true,
            ),
        ),
    )
    write(
        NdjsonArchiveRecord.TrustedSender(
            TrustedSenderBackupRecord(
                "ts-trusted",
                N1324_TRUSTED_SENDER,
                N1324_TRUSTED_SENDER,
                null,
                N1324_PURGE_BASE_TS,
                N1324_PURGE_BASE_TS,
            ),
        ),
    )
}
