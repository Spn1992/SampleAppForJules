package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.provider.Telephony
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN671ArchivePreviewClassifierTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun classify_coversEveryNdjsonArchiveRecordSubtypeWithExpectedBucket() {
        val fixtures = allSubtypeFixturesWithExpectedBuckets()
        val testedClasses = fixtures.map { it.first::class.java }.toSet()
        val declaredRecordClasses =
            NdjsonArchiveRecord::class.java.declaredClasses
                .filter { NdjsonArchiveRecord::class.java.isAssignableFrom(it) }
                .toSet()

        assertEquals(
            "Every NdjsonArchiveRecord subtype must be covered by classifier tests",
            declaredRecordClasses,
            testedClasses,
        )

        for ((record, expectedBucket) in fixtures) {
            assertEquals(
                "Unexpected bucket for ${record::class.simpleName}",
                expectedBucket,
                NdjsonArchiveRecordClassifier.classify(record),
            )
        }
    }

    @Test
    fun countHeaderSettings_partitionsPassbookMetadataKeysIntoFinanceAndOtherAllowlistedIntoSettings() {
        val validCashBalanceJson =
            """{"openingBalancePaise":150000,"effectiveDateEpochMillis":1765000000000,"updatedAtEpochMillis":1765000000000}"""
        val settings =
            mapOf(
                BackupSettingsAllowlist.PASSBOOK_CUSTOM_CATEGORIES_KEY to "[\"Coffee\"]",
                BackupSettingsAllowlist.PASSBOOK_MERCHANT_CATEGORY_RULES_KEY to "{\"ZOMATO\":\"Dining\"}",
                BackupSettingsAllowlist.PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY to "5",
                BackupSettingsAllowlist.PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY to validCashBalanceJson,
                BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY to "true",
                "theme_preference" to "DARK",
                "dynamic_color" to "true",
                "sqlcipher_key" to "forbidden-secret",
                "unknown_setting_key" to "ignored",
            )

        val counts = NdjsonArchiveRecordClassifier.countHeaderSettings(settings)

        assertEquals(5, counts.financeCount)
        assertEquals(2, counts.settingsCount)

        val malformedCounts =
            NdjsonArchiveRecordClassifier.countHeaderSettings(
                mapOf(
                    BackupSettingsAllowlist.PASSBOOK_CASH_WALLET_OPENING_BALANCE_KEY to "not-json",
                    BackupSettingsAllowlist.PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY to "99",
                ),
            )
        assertEquals(0, malformedCounts.financeCount)
        assertEquals(0, malformedCounts.settingsCount)
    }

    @Test
    fun countHeaderSettings_gatesVaultMetadataKeysOnIncludeProtectedVault() {
        val vaultOnlySettings =
            mapOf(
                BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATIONS_ENABLED_KEY to "true",
                BackupSettingsAllowlist.VAULT_DISCREET_NOTIFICATION_LABEL_KEY to "Private alert",
                BackupSettingsAllowlist.VAULT_PRE_REGISTERED_CONTACTS_KEY to
                    """[{"normalizedAddress":"+15552220002","displayAddress":"+1 555-222-0002","displayName":"Vault Contact","createdAtMillis":5000}]""",
            )
        val mixedSettings =
            vaultOnlySettings +
                mapOf(
                    BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY to "true",
                    "theme_preference" to "DARK",
                    "dynamic_color" to "true",
                )

        assertEquals(
            HeaderSettingsBucketCounts(financeCount = 0, settingsCount = 0),
            NdjsonArchiveRecordClassifier.countHeaderSettings(
                settings = vaultOnlySettings,
                includeProtectedVault = false,
            ),
        )
        assertEquals(
            HeaderSettingsBucketCounts(financeCount = 0, settingsCount = 3),
            NdjsonArchiveRecordClassifier.countHeaderSettings(
                settings = vaultOnlySettings,
                includeProtectedVault = true,
            ),
        )
        assertEquals(
            HeaderSettingsBucketCounts(financeCount = 1, settingsCount = 2),
            NdjsonArchiveRecordClassifier.countHeaderSettings(
                settings = mixedSettings,
                includeProtectedVault = false,
            ),
        )
        assertEquals(
            HeaderSettingsBucketCounts(financeCount = 1, settingsCount = 5),
            NdjsonArchiveRecordClassifier.countHeaderSettings(
                settings = mixedSettings,
                includeProtectedVault = true,
            ),
        )
        assertEquals(
            HeaderSettingsBucketCounts(financeCount = 1, settingsCount = 5),
            NdjsonArchiveRecordClassifier.countHeaderSettings(mixedSettings),
        )
    }

    @Test
    fun restorePreview_enablesFinanceToggleForPassbookOnlyArchivesAndPassbookHeaderKeys() =
        runTest {
            val passbookHeaderSettings =
                mapOf(
                    BackupSettingsAllowlist.PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY to "10",
                    BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY to "true",
                )
            val cases =
                listOf(
                    "manual-recurring-template" to listOf(sampleHeader(), samplePassbookManualRecurringTemplate()),
                    "manual-recurring-occurrence" to listOf(sampleHeader(), samplePassbookManualRecurringOccurrence()),
                    "savings-goal" to listOf(sampleHeader(), samplePassbookSavingsGoal()),
                    "savings-goal-contribution" to listOf(sampleHeader(), samplePassbookSavingsGoalContribution()),
                    "iou-entry" to listOf(sampleHeader(), samplePassbookIouEntry()),
                    "iou-settlement-link" to listOf(sampleHeader(), samplePassbookIouSettlementLink()),
                    "manual-account" to listOf(sampleHeader(), samplePassbookManualAccount()),
                    "net-worth-snapshot" to listOf(sampleHeader(), samplePassbookNetWorthSnapshot()),
                    "csv-import-batch" to listOf(sampleHeader(), samplePassbookCsvImportBatch()),
                    "csv-imported-transaction" to listOf(sampleHeader(), samplePassbookCsvImportedTransaction()),
                    "passbook-header-metadata" to listOf(sampleHeader(settings = passbookHeaderSettings)),
                )

            for ((caseName, records) in cases) {
                assertPassbookOnlyPreviewEnablesFinance(caseName, records)
            }

            // Genuinely empty archive must keep Finance and Settings disabled
            val emptyPass = "pass-empty".toCharArray()
            val emptyBytes = buildStreamingArchiveBytes(listOf(sampleHeader()), emptyPass)
            val emptyOutcome = scanArchivePreview(emptyBytes, emptyPass, "staging-empty")
            try {
                assertEquals(0, emptyOutcome.preview.financeCount)
                assertEquals(0, emptyOutcome.preview.settingsCount)
                assertFalse(emptyOutcome.preview.defaultSelection().includeFinance)
                assertFalse(emptyOutcome.preview.defaultSelection().includeSettings)
            } finally {
                emptyOutcome.pendingSession?.close()
            }
        }

    @Test
    fun restoreManagerAndArchiveViewerIndexer_produceIdenticalCountsAcrossAllNdjsonSubtypes() =
        runTest {
            val headerSettings =
                mapOf(
                    BackupSettingsAllowlist.PASSBOOK_FINANCIAL_MONTH_START_DAY_KEY to "7",
                    BackupSettingsAllowlist.PASSBOOK_HIDE_BALANCES_DEFAULT_KEY to "true",
                    "theme_preference" to "DARK",
                    "dynamic_color" to "false",
                    "forbidden_key" to "drop-me",
                )
            val allRecords =
                allSubtypeFixturesWithExpectedBuckets(headerSettings = headerSettings).map { it.first }
            val passphrase = "parity-all-subtypes".toCharArray()
            val archiveBytes = buildStreamingArchiveBytes(allRecords, passphrase)

            val previewOutcome = scanArchivePreview(archiveBytes, passphrase, "staging-parity")
            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val indexedResult =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("viewer-cache-parity"),
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    stagingDirectory = tempFolder.newFolder("viewer-staging-parity"),
                )

            try {
                indexedResult.use { indexed ->
                    val restorePreview = previewOutcome.preview
                    val viewerPreview = indexed.preview

                    // 6 rule types: Rule, BlockRule, KeywordSortingRule, CustomFolder, TrustedSender, Trai1909Report
                    assertEquals(6, restorePreview.rulesCount)
                    // 1 reminder type: Reminder
                    assertEquals(1, restorePreview.remindersCount)
                    // 25 finance types (Finance + 23 Passbook* + CustomSmsParserRule) + 2 Passbook header keys
                    assertEquals(27, restorePreview.financeCount)
                    // 3 thread preference types + 2 allowlisted non-Passbook header keys
                    assertEquals(5, restorePreview.settingsCount)

                    assertEquals(restorePreview.rulesCount, viewerPreview.rulesCount)
                    assertEquals(restorePreview.remindersCount, viewerPreview.remindersCount)
                    assertEquals(restorePreview.financeCount, viewerPreview.financeCount)
                    assertEquals(restorePreview.settingsCount, viewerPreview.settingsCount)
                }
            } finally {
                previewOutcome.pendingSession?.close()
            }
        }

    @Test
    fun threadPreferences_incrementSettingsCountAndRestoreWhenSettingsOrMessagesSelected() =
        runTest {
            val records =
                listOf(
                    sampleHeader(),
                    sampleConversationNotificationPreference(),
                    sampleThreadAutoDeleteTimer(),
                    sampleThreadCustomization(),
                )
            val passphrase = "thread-prefs-gating".toCharArray()
            val archiveBytes = buildStreamingArchiveBytes(records, passphrase)

            val previewOutcome = scanArchivePreview(archiveBytes, passphrase, "staging-thread-prefs-preview")
            try {
                assertEquals(3, previewOutcome.preview.settingsCount)
                assertTrue(previewOutcome.preview.defaultSelection().includeSettings)
            } finally {
                previewOutcome.pendingSession?.close()
            }

            val settingsOnly =
                runThreadPreferenceRestore(
                    archiveBytes,
                    passphrase,
                    "staging-settings-only",
                    narrowSelection(includeSettings = true),
                )
            assertThreadPreferenceCounts(settingsOnly, expectedCount = 1)

            val smsOnly =
                runThreadPreferenceRestore(
                    archiveBytes,
                    passphrase,
                    "staging-sms-only",
                    narrowSelection(includeSms = true),
                )
            assertThreadPreferenceCounts(smsOnly, expectedCount = 1)

            val neither =
                runThreadPreferenceRestore(
                    archiveBytes,
                    passphrase,
                    "staging-neither",
                    narrowSelection(includeRules = true),
                )
            assertThreadPreferenceCounts(neither, expectedCount = 0)
        }

    private fun narrowSelection(
        includeSms: Boolean = false,
        includeRules: Boolean = false,
        includeSettings: Boolean = false,
    ): RestoreContentSelection =
        RestoreContentSelection(
            includeSms = includeSms,
            includeMmsAttachments = false,
            includeRules = includeRules,
            includeReminders = false,
            includeFinance = false,
            includeSettings = includeSettings,
        )

    private fun assertThreadPreferenceCounts(
        store: ThreadPreferenceCapturingStore,
        expectedCount: Int,
    ) {
        assertEquals(expectedCount, store.notificationPrefs.size)
        assertEquals(expectedCount, store.autoDeleteTimers.size)
        assertEquals(expectedCount, store.threadCustomizations.size)
    }

    private suspend fun assertPassbookOnlyPreviewEnablesFinance(
        caseName: String,
        records: List<NdjsonArchiveRecord>,
    ) {
        val passphrase = "pass-$caseName".toCharArray()
        val archiveBytes = buildStreamingArchiveBytes(records, passphrase)
        val ready = scanArchivePreview(archiveBytes, passphrase, "staging-$caseName")
        try {
            assertTrue("Expected financeCount > 0 for $caseName", ready.preview.financeCount > 0)
            assertEquals("Expected settingsCount == 0 for $caseName", 0, ready.preview.settingsCount)
            val defaultSelection = ready.preview.defaultSelection()
            assertTrue("Expected includeFinance enabled for $caseName", defaultSelection.includeFinance)
            assertFalse("Expected includeSettings disabled for $caseName", defaultSelection.includeSettings)
        } finally {
            ready.pendingSession?.close()
        }
    }

    private suspend fun scanArchivePreview(
        archiveBytes: ByteArray,
        passphrase: CharArray,
        stagingName: String,
    ): RestoreOutcome.PreviewReady {
        val manager = BackupRestoreManager(store = InMemorySmsRestoreStore(), logger = PrivacySafeLogger())
        val outcome =
            manager.restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                stagingDirectory = tempFolder.newFolder(stagingName),
                requirePreview = true,
            )
        assertTrue("Expected PreviewReady for $stagingName", outcome is RestoreOutcome.PreviewReady)
        return outcome as RestoreOutcome.PreviewReady
    }

    private suspend fun runThreadPreferenceRestore(
        archiveBytes: ByteArray,
        passphrase: CharArray,
        stagingName: String,
        selection: RestoreContentSelection,
    ): ThreadPreferenceCapturingStore {
        val store = ThreadPreferenceCapturingStore()
        val outcome =
            BackupRestoreManager(store = store, logger = PrivacySafeLogger())
                .restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    stagingDirectory = tempFolder.newFolder(stagingName),
                    requirePreview = false,
                    contentSelection = selection,
                )
        assertTrue("Expected Completed for $stagingName", outcome is RestoreOutcome.Completed)
        return store
    }
}

private val TEST_FAST_ARGON2 =
    Argon2idConfig(
        memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
        iterations = Argon2idConfig.MIN_ITERATIONS,
        parallelism = 1,
    )

private fun buildStreamingArchiveBytes(
    records: List<NdjsonArchiveRecord>,
    passphrase: CharArray,
): ByteArray {
    val output = ByteArrayOutputStream()
    val store =
        object : BackupArtifactStore {
            override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

            override fun openOutputStream(): OutputStream = output

            override fun openInputStream(): InputStream = ByteArrayInputStream(output.toByteArray())
        }
    StreamingBackupEngine().createAndVerifyBackup(
        destinationStore = store,
        passphrase = passphrase.copyOf(),
        recoveryKey = RecoveryKey.generate(),
        argon2Config = TEST_FAST_ARGON2,
        backupId = UUID.randomUUID(),
        createdAtEpochMillis = 1_765_000_000_000L,
    ) { sink ->
        val writer = BackupArchiveNdjsonCodec.openWriter(sink)
        records.forEach(writer::writeRecord)
        writer.flush()
    }
    return output.toByteArray()
}

@Suppress("LongMethod")
private fun allSubtypeFixturesWithExpectedBuckets(
    headerSettings: Map<String, String> = emptyMap(),
): List<Pair<NdjsonArchiveRecord, RestoreDatasetBucket>> =
    listOf(
        // Non-counted metadata (Header + 8 auxiliary metadata records)
        sampleHeader(settings = headerSettings) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.BlobRef(
            SidecarBlobReference(
                sha256Hex = "a".repeat(64),
                keyBase64 = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
                originBackupId = "backup-1",
                plaintextSizeBytes = 128L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.SuppressionTombstone(
            SuppressionTombstoneRecord(
                originalMessageMetaId = 1L,
                protocol = "SMS",
                suppressedProviderId = 10L,
                suppressedProviderUri = "content://sms/10",
                envelopeFingerprint = "fp-1",
                ownershipState = "VAULT_OWNED",
                createdAtMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.StarredMessage(
            StarredMessageBackupRecord(messageId = "sms:1", starredAtEpochMillis = 1_000L),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.PinnedMessage(
            PinnedMessageBackupRecord(
                threadId = 1L,
                messageId = "sms:1",
                previewText = "Hi",
                messageTimestampEpochMillis = 1_000L,
                pinnedAtEpochMillis = 1_100L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.SingleMessageOverride(
            SingleMessageOverrideBackupRecord(
                messageId = "sms:1",
                targetCategory = "Personal",
                updatedAtEpochMs = 1_000L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.ThreadTriageState(
            ThreadTriageStateBackupRecord(
                threadKey = "thread:1",
                isPinned = true,
                updatedAtMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.SavedOfferBookmark(
            SavedOfferBookmarkBackupRecord(
                offerId = "offer-1",
                sourceSmsId = "sms:1",
                senderAddress = "SHOP",
                merchantNormalized = "shop",
                merchantDisplayName = "Shop",
                discountSummary = "10% off",
                confidence = 0.9f,
                status = "ACTIVE",
                sourceBodyPreview = "10% off",
                receivedAtEpochMillis = 1_000L,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        NdjsonArchiveRecord.PendingScheduledSms(
            PendingScheduledSmsBackupRecord(
                scheduleUuid = "sched-1",
                conversationId = 1L,
                recipientAddress = "+15551110001",
                recipientDisplayName = "Alice",
                bodyText = "Later",
                scheduledForEpochMillis = 2_000L,
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.NON_COUNTED_METADATA,
        // Messages (5 types)
        NdjsonArchiveRecord.Sms(
            SmsMessageRecord(address = "+15551110001", timestampEpochMs = 1_000L, body = "Hello"),
        ) to RestoreDatasetBucket.MESSAGES,
        NdjsonArchiveRecord.Mms(
            MmsMessageRecord(
                timestampEpochMs = 1_500L,
                messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                addresses = listOf(MmsAddressRecord(type = 137, address = "+15551110001")),
                parts = listOf(MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = "MMS")),
            ),
        ) to RestoreDatasetBucket.MESSAGES,
        NdjsonArchiveRecord.VaultTrashSms(
            VaultTrashSmsRecord(
                originalMessageMetaId = 2L,
                threadId = 2L,
                address = "+15551110002",
                storageState = "TRASH_OWNED",
                timestampMillis = 2_000L,
                body = "Trash sms",
                createdAtMillis = 2_000L,
                updatedAtMillis = 2_000L,
            ),
        ) to RestoreDatasetBucket.MESSAGES,
        NdjsonArchiveRecord.VaultTrashMms(
            VaultTrashMmsRecord(
                originalMessageMetaId = 3L,
                threadId = 3L,
                address = "+15551110003",
                storageState = "TRASH_OWNED",
                timestampMillis = 2_500L,
                createdAtMillis = 2_500L,
                updatedAtMillis = 2_500L,
                pdu = ArchivedMmsPduRecord(),
            ),
        ) to RestoreDatasetBucket.MESSAGES,
        NdjsonArchiveRecord.VaultedThread(
            VaultedThreadRecord(
                threadId = 4L,
                normalizedAddressKey = "+15551110004",
                lockedAtMillis = 3_000L,
            ),
        ) to RestoreDatasetBucket.MESSAGES,
        // Rules (5 types)
        NdjsonArchiveRecord.Rule(
            SenderRuleRecord(senderPattern = "BANK", targetCategory = "Finance", updatedAtEpochMs = 1_000L),
        ) to RestoreDatasetBucket.RULES,
        NdjsonArchiveRecord.BlockRule(
            BlockRuleBackupRecord(
                ruleId = "block-1",
                ruleType = "EXACT_SENDER",
                pattern = "+15559990000",
                normalizedPattern = "+15559990000",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.RULES,
        NdjsonArchiveRecord.KeywordSortingRule(
            KeywordSortingRuleBackupRecord(
                ruleId = "kw-1",
                keyword = "invoice",
                targetCategory = "Finance",
                matchMode = "CONTAINS",
                createdAtEpochMs = 1_000L,
                updatedAtEpochMs = 1_000L,
            ),
        ) to RestoreDatasetBucket.RULES,
        NdjsonArchiveRecord.CustomFolder(
            CustomFolderBackupRecord(
                folderId = "folder-1",
                displayName = "Receipts",
                normalizedName = "receipts",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.RULES,
        NdjsonArchiveRecord.TrustedSender(
            TrustedSenderBackupRecord(
                trustedId = "trusted-1",
                displayAddress = "+15551110001",
                normalizedAddress = "+15551110001",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.RULES,
        // Reminders (1 type)
        NdjsonArchiveRecord.Reminder(
            ReminderRecord(id = "rem-1", title = "Pay bill", dueEpochMs = 5_000L),
        ) to RestoreDatasetBucket.REMINDERS,
        // Finance (Finance + all 14 Passbook* types)
        NdjsonArchiveRecord.Finance(
            FinanceTransactionRecord(
                id = "txn-1",
                institution = "HDFC",
                isCredit = false,
                amountMinorUnits = 50_000L,
                maskedAccountLast4 = "1234",
                timestampEpochMs = 1_000L,
                sourceMessageFingerprint = "fp-txn-1",
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookTransactionOverride(
            PassbookTransactionOverrideBackupRecord(transactionId = "txn-1", updatedAtEpochMillis = 1_000L),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookCategoryOverride(
            PassbookCategoryOverrideBackupRecord(
                transactionId = "txn-1",
                categoryName = "Dining",
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookMonthlyBudget(
            PassbookMonthlyBudgetBackupRecord(
                scopeKey = "OVERALL",
                yearMonth = "2026-12",
                limitPaise = 500_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookManualCashExpense(
            PassbookManualCashExpenseBackupRecord(
                id = "cash-1",
                merchantName = "Cafe",
                amountPaise = 25_000L,
                occurredAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookTransactionAnnotation(
            PassbookTransactionAnnotationBackupRecord(transactionId = "txn-1", note = "Lunch"),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookHiddenAccount(
            PassbookHiddenAccountBackupRecord(accountId = "acct-1"),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookAccountNickname(
            PassbookAccountNicknameBackupRecord(accountId = "acct-1", nickname = "Salary"),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookRefundLink(
            PassbookRefundLinkBackupRecord(
                refundTransactionId = "txn-ref",
                debitTransactionId = "txn-1",
                appliedAmountPaise = 10_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookMergedDuplicateLink(
            PassbookMergedDuplicateLinkBackupRecord(
                keptTransactionId = "txn-1",
                droppedTransactionId = "txn-2",
                mergedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookDismissedDuplicatePair(
            PassbookDismissedDuplicatePairBackupRecord(
                firstTransactionId = "txn-1",
                secondTransactionId = "txn-3",
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookRecurringCommitment(
            PassbookRecurringCommitmentBackupRecord(
                merchantKey = "netflix",
                lifecycleState = "ACTIVE",
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        samplePassbookManualRecurringTemplate() to RestoreDatasetBucket.FINANCE,
        samplePassbookManualRecurringOccurrence() to RestoreDatasetBucket.FINANCE,
        samplePassbookSavingsGoal() to RestoreDatasetBucket.FINANCE,
        samplePassbookSavingsGoalContribution() to RestoreDatasetBucket.FINANCE,
        samplePassbookIouEntry() to RestoreDatasetBucket.FINANCE,
        samplePassbookIouSettlementLink() to RestoreDatasetBucket.FINANCE,
        samplePassbookManualAccount() to RestoreDatasetBucket.FINANCE,
        samplePassbookNetWorthSnapshot() to RestoreDatasetBucket.FINANCE,
        samplePassbookCsvImportBatch() to RestoreDatasetBucket.FINANCE,
        samplePassbookCsvImportedTransaction() to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookReceiptAttachment(
            PassbookReceiptAttachmentBackupRecord(
                attachmentId = "rcpt-1",
                transactionId = "txn_sms:1",
                displayName = "bill.png",
                mimeType = "image/png",
                plaintextByteSize = 4L,
                sha256Hex = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855",
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
                payloadBase64 = "AQIDBA==",
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.CustomSmsParserRule(
            CustomSmsParserRuleBackupRecord(
                ruleId = "custom-rule-1",
                senderPattern = "COOPBK",
                senderMatchMode = "PRINCIPAL_CODE",
                debitKeywords = listOf("withdrawn"),
                creditKeywords = listOf("deposited"),
                createdAtEpochMillis = 1_000L,
                updatedAtEpochMillis = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        NdjsonArchiveRecord.PassbookSmartReminder(
            PassbookSmartReminderBackupRecord(
                reminderId = "smart-1",
                sourceSmsId = "sms:1",
                linkedTransactionId = "txn-1",
                title = "AutoPay",
                provider = "Netflix",
                amountPaise = 64_900L,
                dueAtEpochMillis = 5_000L,
                accountLast4 = "1234",
                state = "OPEN",
                createdAt = 1_000L,
                updatedAt = 1_000L,
            ),
        ) to RestoreDatasetBucket.FINANCE,
        // Settings (3 thread preference types)
        sampleThreadCustomization() to RestoreDatasetBucket.SETTINGS,
        sampleConversationNotificationPreference() to RestoreDatasetBucket.SETTINGS,
        sampleThreadAutoDeleteTimer() to RestoreDatasetBucket.SETTINGS,
        sampleTrai1909Report() to RestoreDatasetBucket.RULES,
    )

private fun sampleHeader(settings: Map<String, String> = emptyMap()): NdjsonArchiveRecord.Header =
    NdjsonArchiveRecord.Header(
        backupId = "backup-n671",
        createdAtEpochMs = 1_765_000_000_000L,
        settings = settings,
    )

private fun samplePassbookManualRecurringTemplate(): NdjsonArchiveRecord.PassbookManualRecurringTemplate =
    NdjsonArchiveRecord.PassbookManualRecurringTemplate(
        PassbookManualRecurringTemplateBackupRecord(
            id = "mrt_rent_1",
            merchantName = "House Rent",
            amountPaise = 2_500_000L,
            startDateIso = "2026-01-01",
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookManualRecurringOccurrence(): NdjsonArchiveRecord.PassbookManualRecurringOccurrence =
    NdjsonArchiveRecord.PassbookManualRecurringOccurrence(
        PassbookManualRecurringOccurrenceBackupRecord(
            occurrenceKey = "mrt_rent_1:2026-01-01",
            templateId = "mrt_rent_1",
            dueLocalDateIso = "2026-01-01",
            status = "POSTED",
            postedExpenseId = "manual_cash_rec_mrt_rent_1_2026-01-01",
            processedAtEpochMillis = 1_500L,
        ),
    )

private fun samplePassbookSavingsGoal(): NdjsonArchiveRecord.PassbookSavingsGoal =
    NdjsonArchiveRecord.PassbookSavingsGoal(
        PassbookSavingsGoalBackupRecord(
            goalId = "goal-1",
            name = "Emergency Fund",
            targetAmountPaise = 1_000_000L,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookSavingsGoalContribution(): NdjsonArchiveRecord.PassbookSavingsGoalContribution =
    NdjsonArchiveRecord.PassbookSavingsGoalContribution(
        PassbookSavingsGoalContributionBackupRecord(
            contributionId = "contrib-1",
            goalId = "goal-1",
            amountPaise = 100_000L,
            occurredAtEpochMillis = 1_000L,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookIouEntry(): NdjsonArchiveRecord.PassbookIouEntry =
    NdjsonArchiveRecord.PassbookIouEntry(
        PassbookIouEntryBackupRecord(
            iouId = "iou-1",
            counterpartyName = "Alice",
            normalizedCounterpartyKey = "alice",
            direction = "LENT",
            principalAmountPaise = 200_000L,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookIouSettlementLink(): NdjsonArchiveRecord.PassbookIouSettlementLink =
    NdjsonArchiveRecord.PassbookIouSettlementLink(
        PassbookIouSettlementLinkBackupRecord(
            settlementId = "settle-1",
            iouId = "iou-1",
            amountPaise = 50_000L,
            settledAtEpochMillis = 1_500L,
            createdAtEpochMillis = 1_500L,
            updatedAtEpochMillis = 1_500L,
        ),
    )

private fun samplePassbookManualAccount(): NdjsonArchiveRecord.PassbookManualAccount =
    NdjsonArchiveRecord.PassbookManualAccount(
        PassbookManualAccountBackupRecord(
            accountId = "manual-1",
            name = "Fixed Deposit",
            side = "ASSET",
            category = "FIXED_DEPOSIT",
            currentBalancePaise = 500_000L,
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookNetWorthSnapshot(): NdjsonArchiveRecord.PassbookNetWorthSnapshot =
    NdjsonArchiveRecord.PassbookNetWorthSnapshot(
        PassbookNetWorthSnapshotBackupRecord(
            snapshotId = "nw_snapshot_2026-03",
            monthKey = "2026-03",
            liquidAssetsPaise = 200_000L,
            manualAssetsPaise = 500_000L,
            cardDuesPaise = 50_000L,
            manualLiabilitiesPaise = 100_000L,
            netWorthPaise = 550_000L,
            capturedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookCsvImportBatch(): NdjsonArchiveRecord.PassbookCsvImportBatch =
    NdjsonArchiveRecord.PassbookCsvImportBatch(
        PassbookCsvImportBatchBackupRecord(
            batchId = "batch-1",
            fileName = "hdfc_march.csv",
            sourcePreset = "HDFC_BANK",
            totalRows = 10,
            importedCount = 10,
            duplicateSkippedCount = 0,
            errorCount = 0,
            importedAtEpochMillis = 1_000L,
        ),
    )

private fun samplePassbookCsvImportedTransaction(): NdjsonArchiveRecord.PassbookCsvImportedTransaction =
    NdjsonArchiveRecord.PassbookCsvImportedTransaction(
        PassbookCsvImportedTransactionBackupRecord(
            id = "csv_import:batch-1:1",
            batchId = "batch-1",
            rowNumber = 1,
            accountId = "acct-hdfc-1234",
            institution = "HDFC Bank",
            accountKind = "BANK",
            last4 = "1234",
            state = "POSTED_EXPENSE",
            merchantRaw = "SWIGGY",
            merchantNormalized = "swiggy",
            merchantDisplayName = "Swiggy",
            amountPaise = 45_000L,
            occurredAtEpochMillis = 1_000L,
            paymentRail = "UPI",
            direction = "DEBIT",
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private fun sampleConversationNotificationPreference(): NdjsonArchiveRecord.ConversationNotificationPreference =
    NdjsonArchiveRecord.ConversationNotificationPreference(
        ConversationNotificationPreferenceBackupRecord(
            threadKey = "addr:+15551110001",
            isMuted = true,
            updatedAtEpochMillis = 1_000L,
            normalizedAddressKey = "+15551110001",
        ),
    )

private fun sampleThreadAutoDeleteTimer(): NdjsonArchiveRecord.ThreadAutoDeleteTimer =
    NdjsonArchiveRecord.ThreadAutoDeleteTimer(
        ThreadAutoDeleteTimerBackupRecord(
            threadKey = "addr:+15551110001",
            retentionDays = 30,
            updatedAtEpochMillis = 1_000L,
            normalizedAddressKey = "+15551110001",
        ),
    )

private fun sampleThreadCustomization(): NdjsonArchiveRecord.ThreadCustomization =
    NdjsonArchiveRecord.ThreadCustomization(
        ThreadCustomizationBackupRecord(
            threadKey = "addr:+15551110001",
            chatThemeColor = "OCEAN",
            updatedAtEpochMillis = 1_000L,
            normalizedAddressKey = "+15551110001",
        ),
    )

private fun sampleTrai1909Report(): NdjsonArchiveRecord.Trai1909Report =
    NdjsonArchiveRecord.Trai1909Report(
        Trai1909ReportBackupRecord(
            reportId = "report-1",
            senderAddress = "AD-SPAMMR",
            normalizedSender = "ADSPAMMR",
            complaintExcerpt = "Win cash now",
            dispatchedPayload = "Win cash now, AD-SPAMMR, 12/04/26",
            status = "QUEUED",
            createdAtEpochMillis = 1_000L,
            updatedAtEpochMillis = 1_000L,
        ),
    )

private class ThreadPreferenceCapturingStore(
    private val delegate: InMemorySmsRestoreStore = InMemorySmsRestoreStore(),
) : SmsRestoreStore by delegate {
    val notificationPrefs = mutableListOf<ConversationNotificationPreferenceBackupRecord>()
    val autoDeleteTimers = mutableListOf<ThreadAutoDeleteTimerBackupRecord>()
    val threadCustomizations = mutableListOf<ThreadCustomizationBackupRecord>()

    override suspend fun restoreConversationNotificationPreferencesBatch(
        preferences: List<ConversationNotificationPreferenceBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        notificationPrefs.addAll(preferences)
        return preferences.size
    }

    override suspend fun restoreThreadAutoDeleteTimersBatch(
        timers: List<ThreadAutoDeleteTimerBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        autoDeleteTimers.addAll(timers)
        return timers.size
    }

    override suspend fun restoreThreadCustomizationsBatch(
        customizations: List<ThreadCustomizationBackupRecord>,
        resolveThreadIdByNormalizedAddress: (String) -> Long?,
    ): Int {
        threadCustomizations.addAll(customizations)
        return customizations.size
    }
}
