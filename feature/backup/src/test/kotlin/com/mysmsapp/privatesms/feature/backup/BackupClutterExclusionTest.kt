package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.ClassificationAuditEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.BackupScheduleConfig
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.worker.BackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupDateRangePreset
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import com.mysmsapp.privatesms.feature.backup.worker.BackupPreEstimatorSqlPredicates
import com.mysmsapp.privatesms.feature.backup.worker.BackupScopeFilter
import com.mysmsapp.privatesms.feature.backup.worker.DeviceBackupPreEstimator
import com.mysmsapp.privatesms.feature.backup.worker.SharedPrefsBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.worker.StreamingDeviceBackupLightweightSupport
import com.mysmsapp.privatesms.feature.backup.worker.TelephonyWatermarkSummary
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import javax.inject.Provider
import com.mysmsapp.privatesms.feature.backup.BackupUnlockCredential as StreamingUnlockCredential

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupClutterExclusionTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `matchesMessage excludes only active clutter flags and always keeps protected categories and unclassified SMS`() {
        val ts = 1_760_000_000_000L
        val allOff = BackupScopeFilter()
        assertTrue(allOff.isUnfiltered)
        assertTrue(allOff.isDatasetScopeUnfiltered)
        assertFalse(allOff.hasDateOrThreadScope)
        assertTrue(allOff.matchesMessage(ts, 1L, SmsCategory.PROMOTIONS.name, listOf(MessageLabel.OTP.name)))
        assertTrue(allOff.matchesMessage(ts, 1L, SmsCategory.SPAM.name, emptyList()))

        val allOn = BackupScopeFilter(excludeOtp = true, excludePromotions = true, excludeSpam = true)
        assertFalse(allOn.isUnfiltered)
        assertTrue(allOn.isDatasetScopeUnfiltered)
        assertFalse(allOn.hasDateOrThreadScope)
        assertFalse(allOn.matchesMessage(ts, 1L, SmsCategory.TRANSACTIONS.name, listOf(MessageLabel.OTP.name)))
        assertFalse(allOn.matchesMessage(ts, 1L, SmsCategory.PROMOTIONS.name, emptyList()))
        assertFalse(allOn.matchesMessage(ts, 1L, SmsCategory.PROMOTIONS.displayName, emptyList()))
        assertFalse(allOn.matchesMessage(ts, 1L, SmsCategory.SPAM.name, emptyList()))
        assertFalse(allOn.matchesMessage(ts, 1L, SmsCategory.SPAM.displayName, emptyList()))

        assertTrue(allOn.matchesMessage(ts, 1L, null, emptyList()))
        assertTrue(allOn.matchesMessage(ts, 1L, SmsCategory.PERSONAL.name, emptyList()))
        assertTrue(allOn.matchesMessage(ts, 1L, SmsCategory.TRANSACTIONS.name, listOf(MessageLabel.DEBIT.name)))
        assertTrue(allOn.matchesMessage(ts, 1L, SmsCategory.CUSTOM_FOLDER.name, emptyList()))

        val otpOnly = BackupScopeFilter(excludeOtp = true)
        assertFalse(otpOnly.matchesMessage(ts, 1L, SmsCategory.PERSONAL.name, listOf("otp")))
        assertTrue(otpOnly.matchesMessage(ts, 1L, SmsCategory.PROMOTIONS.name, emptyList()))
        assertTrue(otpOnly.matchesMessage(ts, 1L, SmsCategory.SPAM.name, emptyList()))
    }

    @Test
    fun `legacy BackupContentSelection JSON defaults clutter exclusions to false and round-trips enabled flags`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val prefs = context.getSharedPreferences("test_clutter_selection_compat", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val legacyJson = """{"includeMmsAttachments":true,"dateRangePreset":"ALL_TIME"}"""
        prefs.edit().putString("backup_content_selection", legacyJson).commit()

        val repo = SharedPrefsBackupConfigRepository(context = context, prefs = prefs, registerErasureHook = false)
        val restored = repo.getContentSelection()
        assertFalse(restored.excludeOtp)
        assertFalse(restored.excludePromotions)
        assertFalse(restored.excludeSpam)
        assertFalse(restored.hasScopeFilters)

        val updated = restored.copy(excludeOtp = true, excludePromotions = true, excludeSpam = false)
        assertTrue(updated.hasScopeFilters)
        repo.updateContentSelection(updated)
        assertEquals(updated, repo.getContentSelection())
    }

    @Test
    fun `legacy PSMSBK01 header decodes BackupArchiveScopeSummary exclusions to false and round-trips new flags`() {
        val legacyHeaderJson =
            """{"type":"header","schemaVersion":2,"backupId":"bk-1","createdAtEpochMs":1760000000000,""" +
                """"scopeSummary":{"dateRangePreset":"ALL_TIME","includeMmsAttachments":true}}"""
        val decodedLegacy = mutableListOf<NdjsonArchiveRecord>()
        BackupArchiveNdjsonCodec.forEachRecord(
            ByteArrayInputStream(legacyHeaderJson.toByteArray(Charsets.UTF_8)),
        ) { decodedLegacy.add(it) }
        val legacyHeader = decodedLegacy.single() as NdjsonArchiveRecord.Header
        val legacySummary = checkNotNull(legacyHeader.scopeSummary)
        assertFalse(legacySummary.excludeOtp)
        assertFalse(legacySummary.excludePromotions)
        assertFalse(legacySummary.excludeSpam)

        val selection = BackupContentSelection(excludeOtp = true, excludeSpam = true)
        val newSummary = selection.toArchiveScopeSummary(selection.resolveScopeFilter(1_760_000_000_000L))
        assertTrue(newSummary.excludeOtp)
        assertFalse(newSummary.excludePromotions)
        assertTrue(newSummary.excludeSpam)
    }

    @Test
    fun `lightweight watermark changes whenever OTP, Promotions, or Spam exclusion toggles`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val emptySource =
                    object : StreamingBackupDataSource {
                        override val createdAtEpochMs: Long = 1_760_000_000_000L

                        override fun smsMessages(): Flow<SmsMessageRecord> = flowOf()

                        override fun mmsMessages(): Flow<MmsMessageBackupSource> = flowOf()
                    }
                val summary = TelephonyWatermarkSummary(count = 10, maxId = 10L, maxDate = 1_760_000_000_000L)
                val baseSelection = BackupContentSelection()
                val baseWatermark =
                    StreamingDeviceBackupLightweightSupport.computeLightweightWatermark(
                        contentResolver = context.contentResolver,
                        dataSource = emptySource,
                        generationDao = db.backupWatermarkGenerationDao(),
                        hasMmsGateway = false,
                        contentSelection = baseSelection,
                        capturedSmsSummary = summary,
                        capturedMmsSummary = summary,
                    )
                val otpWatermark =
                    StreamingDeviceBackupLightweightSupport.computeLightweightWatermark(
                        contentResolver = context.contentResolver,
                        dataSource = emptySource,
                        generationDao = db.backupWatermarkGenerationDao(),
                        hasMmsGateway = false,
                        contentSelection = baseSelection.copy(excludeOtp = true),
                        capturedSmsSummary = summary,
                        capturedMmsSummary = summary,
                    )
                val promoWatermark =
                    StreamingDeviceBackupLightweightSupport.computeLightweightWatermark(
                        contentResolver = context.contentResolver,
                        dataSource = emptySource,
                        generationDao = db.backupWatermarkGenerationDao(),
                        hasMmsGateway = false,
                        contentSelection = baseSelection.copy(excludePromotions = true),
                        capturedSmsSummary = summary,
                        capturedMmsSummary = summary,
                    )
                val spamWatermark =
                    StreamingDeviceBackupLightweightSupport.computeLightweightWatermark(
                        contentResolver = context.contentResolver,
                        dataSource = emptySource,
                        generationDao = db.backupWatermarkGenerationDao(),
                        hasMmsGateway = false,
                        contentSelection = baseSelection.copy(excludeSpam = true),
                        capturedSmsSummary = summary,
                        capturedMmsSummary = summary,
                    )
                assertNotEquals(baseWatermark, otpWatermark)
                assertNotEquals(baseWatermark, promoWatermark)
                assertNotEquals(baseWatermark, spamWatermark)
                assertNotEquals(otpWatermark, promoWatermark)
            } finally {
                db.close()
            }
        }

    @Test
    fun `BackupOrchestrator excludes active clutter SMS while preserving protected, unclassified, and Private Vault records`() =
        runTest {
            val safDir = tempFolder.newFolder("saf_clutter_export")
            val treeUri = "content://test/clutter"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val nowMs = 1_760_000_000_000L
            val smsList = sampleClutterSmsRecords(nowMs)
            val vaultSms =
                VaultTrashSmsRecord(
                    originalMessageMetaId = 900L,
                    threadId = 99L,
                    address = "+14155550999",
                    storageState = MessageStorageState.VAULT_OWNED.name,
                    timestampMillis = nowMs - 1_000L,
                    createdAtMillis = nowMs - 1_000L,
                    updatedAtMillis = nowMs - 1_000L,
                    body = "Secret vault text",
                )
            val configRepo =
                ClutterTestConfigRepo(
                    treeUri = treeUri,
                    initialSelection = BackupContentSelection(excludeOtp = true, excludePromotions = true, excludeSpam = true),
                    smsList = smsList,
                    vaultSms = vaultSms,
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger()),
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config =
                        Argon2idConfig(
                            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                            iterations = Argon2idConfig.MIN_ITERATIONS,
                            parallelism = 1,
                        ),
                )

            val report = orchestrator.runBackupNow(nowMs)
            val records = readDecryptedRecords(gateway, treeUri, report.safResult.writtenEntry.name, configRepo.getPassphraseChars())
            val header = records.filterIsInstance<NdjsonArchiveRecord.Header>().single()
            assertEquals(true, header.scopeSummary?.excludeOtp)
            assertEquals(true, header.scopeSummary?.excludePromotions)
            assertEquals(true, header.scopeSummary?.excludeSpam)

            val exportedBodies = records.filterIsInstance<NdjsonArchiveRecord.Sms>().map { it.record.body }.toSet()
            assertEquals(setOf("Personal text", "Bank debit", "Custom folder text", "Unclassified text"), exportedBodies)
            val exportedVault = records.filterIsInstance<NdjsonArchiveRecord.VaultTrashSms>().map { it.record.body }
            assertEquals(listOf("Secret vault text"), exportedVault)
        }

    @Test
    fun `DeviceBackupPreEstimator matches filtered SMS count and preserves unclassified and Private Vault SMS`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val nowMs = 1_760_000_000_000L
            ClutterEstimateSmsProvider.smsRows =
                listOf(
                    arrayOf<Any?>(1L, 10L, "+14155550101", nowMs - 1_000L, nowMs - 1_000L),
                    arrayOf<Any?>(2L, 10L, "+14155550102", nowMs - 2_000L, nowMs - 2_000L),
                    arrayOf<Any?>(3L, 10L, "+14155550103", nowMs - 3_000L, nowMs - 3_000L),
                    arrayOf<Any?>(4L, 10L, "+14155550104", nowMs - 4_000L, nowMs - 4_000L),
                    arrayOf<Any?>(5L, 10L, "+14155550105", nowMs - 5_000L, nowMs - 5_000L),
                )
            Robolectric.buildContentProvider(ClutterEstimateSmsProvider::class.java).create("sms")

            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                db.classificationAuditDao().upsertAll(
                    listOf(
                        auditEntity(CanonicalMessageIdCodec.smsMessageId(1L), SmsCategory.PERSONAL, emptyList()),
                        auditEntity(CanonicalMessageIdCodec.smsMessageId(2L), SmsCategory.TRANSACTIONS, listOf(MessageLabel.OTP)),
                        auditEntity(CanonicalMessageIdCodec.smsMessageId(3L), SmsCategory.PROMOTIONS, emptyList()),
                        auditEntity("4", SmsCategory.SPAM, emptyList()),
                    ),
                )
                insertVaultSmsRow(db, nowMs - 6_000L)

                val dispatcher = UnconfinedTestDispatcher(testScheduler)
                val estimator =
                    DeviceBackupPreEstimator(
                        context = context,
                        databaseProvider = Provider { db },
                        dispatcherProvider = immediateDispatcherProvider(dispatcher),
                        storageSpaceProvider = { 512L * 1024L * 1024L },
                        requireReadSmsPermissionCheck = false,
                    )

                val full = estimator.estimateBackup(BackupContentSelection(), nowMs)
                assertEquals(6, full.smsCount)
                assertFalse(full.isScopeFiltered)

                val filtered =
                    estimator.estimateBackup(
                        BackupContentSelection(excludeOtp = true, excludePromotions = true, excludeSpam = true),
                        nowMs,
                    )
                // Keeps Personal (#1), Unclassified (#5), and Private Vault SMS (1 row) = 3 SMS
                assertEquals(3, filtered.smsCount)
                assertFalse(filtered.isScopeFiltered)
                assertTrue(filtered.estimatedTotalArchiveBytes < full.estimatedTotalArchiveBytes)
                assertStructuralScopeFlags(estimator, nowMs)
            } finally {
                db.close()
            }
        }

    @Test
    fun `BackupPreEstimatorSqlPredicates returns unfiltered predicate when only clutter exclusions are active`() {
        val clutterOnly = BackupScopeFilter(excludeOtp = true, excludePromotions = true, excludeSpam = true)
        val smsPredicate = BackupPreEstimatorSqlPredicates.buildSmsPredicate(clutterOnly)
        val mmsPredicate = BackupPreEstimatorSqlPredicates.buildMmsPredicate(clutterOnly)
        assertNull(smsPredicate.selection)
        assertNull(smsPredicate.selectionArgs)
        assertNull(mmsPredicate.selection)
        assertNull(mmsPredicate.selectionArgs)

        val dateScoped = clutterOnly.copy(startEpochMs = 1_750_000_000_000L)
        assertTrue(BackupPreEstimatorSqlPredicates.buildSmsPredicate(dateScoped).selection != null)
        assertTrue(BackupPreEstimatorSqlPredicates.buildMmsPredicate(dateScoped).selection != null)
    }

    @Test
    fun `All-Time clutter-excluded backup preserves deleted-SMS Passbook, vaulted-SMS reminders, metadata, and purged tombstones`() =
        runTest {
            val safDir = tempFolder.newFolder("saf_clutter_orphaned")
            val treeUri = "content://test/clutter_orphaned"
            val gateway = DirectoryBackedSafTreeGateway(safDir).apply { grantPersistablePermission(treeUri) }
            val nowMs = ScopedBackupTestFixtures.NOW_MS
            val fixture = buildOrphanedClutterDataset()
            val configRepo =
                FixtureBackupConfigRepository(
                    fixture = fixture,
                    safConfig =
                        SafFolderConfig(
                            treeUri = treeUri,
                            displayPath = "Documents/ClutterOrphaned",
                            providerType = SafProviderType.LOCAL_STORAGE,
                            hasPersistedReadWritePermission = true,
                        ),
                    initialSelection = BackupContentSelection(excludeOtp = true, excludePromotions = true, excludeSpam = true),
                )
            val orchestrator =
                BackupOrchestrator(
                    configRepository = configRepo,
                    safStorage = SafBackupStorage(gateway = gateway, logger = PrivacySafeLogger()),
                    driveSyncClient = NoOpDriveSyncClient,
                    logger = PrivacySafeLogger(),
                    argon2Config =
                        Argon2idConfig(
                            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                            iterations = Argon2idConfig.MIN_ITERATIONS,
                            parallelism = 1,
                        ),
                )

            val report = orchestrator.runBackupNow(nowMs)
            val records = readDecryptedRecords(gateway, treeUri, report.safResult.writtenEntry.name, configRepo.getPassphraseChars())
            assertOrphanedClutterRecordsPreserved(records)
        }
}

private suspend fun assertStructuralScopeFlags(
    estimator: DeviceBackupPreEstimator,
    nowMs: Long,
) {
    val dateAndClutterFiltered =
        estimator.estimateBackup(
            BackupContentSelection(
                dateRangePreset = BackupDateRangePreset.LAST_30_DAYS,
                excludeOtp = true,
            ),
            nowMs,
        )
    assertTrue(dateAndClutterFiltered.isScopeFiltered)

    val threadAndClutterFiltered =
        estimator.estimateBackup(
            BackupContentSelection(
                includedThreadIds = setOf(10L),
                excludePromotions = true,
            ),
            nowMs,
        )
    assertTrue(threadAndClutterFiltered.isScopeFiltered)
}

private fun buildOrphanedClutterDataset(): ScopedBackupDatasetFixture {
    val base = ScopedBackupTestFixtures.buildFullDataset()
    val deletedSmsId = 888L
    val purgedMetaId = 999L
    return base.copy(
        smsMessages = sampleClutterSmsRecords(ScopedBackupTestFixtures.NOW_MS),
        threadBySmsId = (1L..7L).associateWith { 10L },
        starredMessages =
            listOf(
                StarredMessageBackupRecord("sms:$deletedSmsId", starredAtEpochMillis = ScopedBackupTestFixtures.RECENT_MS),
            ),
        pinnedMessages =
            listOf(
                PinnedMessageBackupRecord(
                    10L,
                    "sms:$deletedSmsId",
                    "Deleted",
                    ScopedBackupTestFixtures.RECENT_MS,
                    ScopedBackupTestFixtures.RECENT_MS,
                ),
            ),
        singleMessageOverrides =
            listOf(
                SingleMessageOverrideBackupRecord("sms:$deletedSmsId", "Finance", updatedAtEpochMs = ScopedBackupTestFixtures.RECENT_MS),
            ),
        savedOfferBookmarks = base.savedOfferBookmarks.take(1).map { it.copy(sourceSmsId = "sms:$deletedSmsId") },
        reminders = base.reminders.take(1),
        reminderSourceMessageIds = mapOf(base.reminders.first().id to deletedSmsId),
        financeTransactions =
            base.financeTransactions.take(1).map {
                it.copy(id = "txn_$deletedSmsId", sourceMessageFingerprint = "sms:$deletedSmsId")
            },
        passbookCategoryOverrides = base.passbookCategoryOverrides.take(1).map { it.copy(transactionId = "txn_$deletedSmsId") },
        passbookRefundLinks =
            base.passbookRefundLinks.take(1).map {
                it.copy(refundTransactionId = "txn_$deletedSmsId", debitTransactionId = "txn_${deletedSmsId + 1}")
            },
        passbookMergedDuplicateLinks =
            listOf(
                PassbookMergedDuplicateLinkBackupRecord("txn_$deletedSmsId", "txn_${deletedSmsId + 1}", ScopedBackupTestFixtures.RECENT_MS),
            ),
        passbookDismissedDuplicatePairs =
            listOf(
                PassbookDismissedDuplicatePairBackupRecord("txn_$deletedSmsId", "txn_${deletedSmsId + 1}"),
            ),
        passbookSmartReminders =
            base.passbookSmartReminders.take(1).map {
                it.copy(sourceSmsId = "sms:$deletedSmsId", linkedTransactionId = "txn_$deletedSmsId")
            },
        vaultTrashSmsMessages = emptyList(),
        suppressionTombstones = base.suppressionTombstones.take(1).map { it.copy(originalMessageMetaId = purgedMetaId) },
    )
}

private fun assertOrphanedClutterRecordsPreserved(records: List<NdjsonArchiveRecord>) {
    val exportedBodies = records.filterIsInstance<NdjsonArchiveRecord.Sms>().map { it.record.body }.toSet()
    assertEquals(setOf("Personal text", "Bank debit", "Custom folder text", "Unclassified text"), exportedBodies)
    assertEquals(listOf("txn_888"), records.filterIsInstance<NdjsonArchiveRecord.Finance>().map { it.record.id })
    assertEquals(
        listOf("txn_888"),
        records.filterIsInstance<NdjsonArchiveRecord.PassbookCategoryOverride>().map { it.record.transactionId },
    )
    assertEquals(
        listOf("txn_888"),
        records.filterIsInstance<NdjsonArchiveRecord.PassbookRefundLink>().map { it.record.refundTransactionId },
    )
    assertEquals(
        listOf("txn_888"),
        records.filterIsInstance<NdjsonArchiveRecord.PassbookMergedDuplicateLink>().map {
            it.record.keptTransactionId
        },
    )
    assertEquals(
        listOf("txn_888"),
        records.filterIsInstance<NdjsonArchiveRecord.PassbookDismissedDuplicatePair>().map {
            it.record.firstTransactionId
        },
    )
    assertEquals(listOf("smart-recent"), records.filterIsInstance<NdjsonArchiveRecord.PassbookSmartReminder>().map { it.record.reminderId })
    assertEquals(listOf("rem-msg-recent"), records.filterIsInstance<NdjsonArchiveRecord.Reminder>().map { it.record.id })
    assertEquals(listOf("sms:888"), records.filterIsInstance<NdjsonArchiveRecord.StarredMessage>().map { it.record.messageId })
    assertEquals(listOf("sms:888"), records.filterIsInstance<NdjsonArchiveRecord.PinnedMessage>().map { it.record.messageId })
    assertEquals(listOf("sms:888"), records.filterIsInstance<NdjsonArchiveRecord.SingleMessageOverride>().map { it.record.messageId })
    assertEquals(listOf("offer-recent"), records.filterIsInstance<NdjsonArchiveRecord.SavedOfferBookmark>().map { it.record.offerId })
    assertEquals(listOf(999L), records.filterIsInstance<NdjsonArchiveRecord.SuppressionTombstone>().map { it.record.originalMessageMetaId })
}

private fun sampleClutterSmsRecords(nowMs: Long): List<SmsMessageRecord> =
    listOf(
        SmsMessageRecord("+1", nowMs - 1_000L, "Personal text", category = SmsCategory.PERSONAL.name, providerMessageId = 1L),
        SmsMessageRecord(
            "+2",
            nowMs - 2_000L,
            "Your OTP is 123456",
            category = SmsCategory.TRANSACTIONS.name,
            labels = listOf(MessageLabel.OTP.name),
            providerMessageId = 2L,
        ),
        SmsMessageRecord("+3", nowMs - 3_000L, "50% off sale", category = SmsCategory.PROMOTIONS.name, providerMessageId = 3L),
        SmsMessageRecord("+4", nowMs - 4_000L, "Win a prize", category = SmsCategory.SPAM.name, providerMessageId = 4L),
        SmsMessageRecord("+5", nowMs - 5_000L, "Bank debit", category = SmsCategory.TRANSACTIONS.name, providerMessageId = 5L),
        SmsMessageRecord("+6", nowMs - 6_000L, "Custom folder text", category = SmsCategory.CUSTOM_FOLDER.name, providerMessageId = 6L),
        SmsMessageRecord("+7", nowMs - 7_000L, "Unclassified text", category = "", labels = emptyList(), providerMessageId = 7L),
    )

private fun auditEntity(
    messageId: String,
    category: SmsCategory,
    labels: List<MessageLabel>,
): ClassificationAuditEntity =
    ClassificationAuditEntity(
        messageId = messageId,
        category = category.name,
        customFolderName = null,
        labelsCsv = labels.joinToString(",") { it.name },
        transactionScore = 0.0,
        promotionScore = 0.0,
        confidence = 0.9,
        traiSuffix = "NONE",
        traiPriorWeight = 0.0,
        winningRuleId = "test-rule",
        rulePackVersion = "1",
        normalizedTemplateHash = "hash",
        phishingFlagged = false,
        passbookEligible = false,
        visibleInAllMessages = true,
        evaluatedAtEpochMs = 1_760_000_000_000L,
    )

private suspend fun insertVaultSmsRow(
    db: PrivateSmsDatabase,
    timestampMs: Long,
) {
    val metaId =
        db.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = 99L,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                address = "+14155550999",
                timestampMillis = timestampMs,
                isRead = true,
                displayTitle = "Vault",
                previewSummary = "Secret vault text",
                createdAtMillis = timestampMs,
                updatedAtMillis = timestampMs,
            ),
        )
    db.vaultTrashDao().upsertArchivedSms(
        ArchivedSmsEnvelopeEntity.fromDomain(
            messageMetaId = metaId,
            envelope =
                SmsEnvelope(
                    originalProviderId = 9001L,
                    originalThreadId = 99L,
                    address = "+14155550999",
                    body = "Secret vault text",
                    dateMillis = timestampMs,
                    dateSentMillis = timestampMs,
                    smsType = 1,
                    read = true,
                    seen = true,
                    status = -1,
                ),
        ),
    )
}

private fun readDecryptedRecords(
    gateway: DirectoryBackedSafTreeGateway,
    treeUri: String,
    archiveName: String,
    passphrase: CharArray,
): List<NdjsonArchiveRecord> {
    val records = mutableListOf<NdjsonArchiveRecord>()
    gateway.openArchiveInputStream(treeUri, archiveName).use { encryptedIn ->
        StreamingBackupEngine().readAuthenticatedStream(
            encryptedInputStream = encryptedIn,
            credential = StreamingUnlockCredential.Passphrase(passphrase),
        ) { decryptingStream, _ ->
            BackupArchiveNdjsonCodec.forEachRecord(decryptingStream) { records.add(it) }
        }
    }
    return records
}

private fun immediateDispatcherProvider(dispatcher: CoroutineDispatcher): DispatcherProvider =
    object : DispatcherProvider {
        override val main: CoroutineDispatcher = dispatcher
        override val io: CoroutineDispatcher = dispatcher
        override val default: CoroutineDispatcher = dispatcher
    }

private class ClutterTestConfigRepo(
    private val treeUri: String,
    initialSelection: BackupContentSelection,
    private val smsList: List<SmsMessageRecord>,
    private val vaultSms: VaultTrashSmsRecord,
) : BackupConfigRepository {
    private var selection: BackupContentSelection = initialSelection
    private var schedule: BackupScheduleConfig = BackupScheduleConfig(keepLastN = 5)
    private var driveStatus: DriveSyncStatus = DriveSyncStatus()
    private val passphrase = "test-passphrase-123".toCharArray()
    private val recoveryKey = RecoveryKey.generate().printableCode

    override fun getSafFolderConfig(): SafFolderConfig =
        SafFolderConfig(
            treeUri = treeUri,
            displayPath = "Documents/ClutterTest",
            providerType = SafProviderType.LOCAL_STORAGE,
            hasPersistedReadWritePermission = true,
        )

    override fun updateSafFolderConfig(config: SafFolderConfig?) = Unit

    override fun getScheduleConfig(): BackupScheduleConfig = schedule

    override fun updateScheduleConfig(config: BackupScheduleConfig) {
        schedule = config
    }

    override fun getPassphraseChars(): CharArray = passphrase.copyOf()

    override fun getPrintableRecoveryKey(): String = recoveryKey

    override fun getDriveSyncStatus(): DriveSyncStatus = driveStatus

    override fun updateDriveSyncStatus(status: DriveSyncStatus) {
        driveStatus = status
    }

    override fun getDriveAccessToken(): String? = null

    override fun updateDriveAccessToken(token: String?) = Unit

    override fun isUnmeteredWifiConnected(): Boolean = false

    override fun isNetworkAvailable(): Boolean = false

    override fun getContentSelection(): BackupContentSelection = selection

    override fun updateContentSelection(selection: BackupContentSelection) {
        this.selection = selection
    }

    override suspend fun collectCurrentPayload(nowEpochMs: Long): BackupPayload =
        BackupPayload(createdAtEpochMs = nowEpochMs, messages = smsList)

    override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource =
        object : StreamingBackupDataSource {
            override val createdAtEpochMs: Long = nowEpochMs

            override fun smsMessages(): Flow<SmsMessageRecord> = smsList.asFlow()

            override fun smsThreadId(providerMessageId: Long): Long = 10L

            override fun mmsMessages(): Flow<MmsMessageBackupSource> = flowOf()

            override fun vaultTrashSmsMessages(): Flow<VaultTrashSmsRecord> = flowOf(vaultSms)
        }
}

internal class ClutterEstimateSmsProvider : ContentProvider() {
    override fun onCreate(): Boolean = true

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cols =
            arrayOf(
                Telephony.Sms._ID,
                Telephony.Sms.THREAD_ID,
                Telephony.Sms.ADDRESS,
                Telephony.Sms.DATE,
                Telephony.Sms.DATE_SENT,
            )
        val cursor = MatrixCursor(cols)
        for (row in smsRows) {
            cursor.addRow(row)
        }
        return cursor
    }

    override fun getType(uri: Uri): String? = null

    override fun insert(
        uri: Uri,
        values: ContentValues?,
    ): Uri? = null

    override fun delete(
        uri: Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    companion object {
        var smsRows: List<Array<Any?>> = emptyList()
    }
}
