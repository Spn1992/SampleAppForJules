package com.mysmsapp.privatesms.feature.backup

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.FinanceTransactionRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.ReminderRecord
import com.mysmsapp.privatesms.core.model.SenderRuleRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.PendingStreamingRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreSession
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreConfirmation
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestoreStepResult
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.executePendingStreamingRestore
import com.mysmsapp.privatesms.feature.backup.ui.toPendingRestoreConfirmation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class RestorePreviewAndSelectiveRestoreTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private fun buildRichStreamingArchive(
        passphrase: CharArray,
        backupId: UUID = UUID.randomUUID(),
    ): Pair<ByteArray, Map<String, ByteArray>> {
        val (blobRef, encryptedBlobBytes) = createEncryptedTestBlob(backupId)
        val archiveOut = ByteArrayOutputStream()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveOut

                override fun openInputStream(): InputStream = ByteArrayInputStream(archiveOut.toByteArray())
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writeRichStreamingMessageRecords(writer::writeRecord, backupId, blobRef)
            writeRichStreamingAuxiliaryRecords(writer::writeRecord)
            writer.flush()
        }
        return archiveOut.toByteArray() to mapOf(blobRef.sha256Hex.lowercase() to encryptedBlobBytes)
    }

    private fun createEncryptedTestBlob(backupId: UUID): Pair<SidecarBlobReference, ByteArray> {
        val blobBytes = "fake-jpeg-bytes".encodeToByteArray()
        val blobSha256 = PartPayloadHasher.sha256Hex(blobBytes)
        val encryptedBlobOut = ByteArrayOutputStream()
        val encryptedBlobMeta =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(blobBytes),
                ciphertextOutput = encryptedBlobOut,
                expectedSha256Hex = blobSha256,
                backupId = backupId,
            )
        val blobRef =
            SidecarBlobReference(
                sha256Hex = encryptedBlobMeta.sha256Hex,
                keyBase64 = encryptedBlobMeta.keyBase64,
                plaintextSizeBytes = encryptedBlobMeta.plaintextSizeBytes,
                originBackupId = backupId.toString(),
            )
        return blobRef to encryptedBlobOut.toByteArray()
    }

    private fun writeRichStreamingMessageRecords(
        writeRecord: (NdjsonArchiveRecord) -> Unit,
        backupId: UUID,
        blobRef: SidecarBlobReference,
    ) {
        writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                backupId = backupId.toString(),
                createdAtEpochMs = 1_765_000_000_000L,
                settings = mapOf("default_inbox_tab" to "PERSONAL"),
            ),
        )
        writeRecord(NdjsonArchiveRecord.BlobRef(blobRef))
        writeRecord(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15550001111",
                    body = "Archive SMS 1",
                    timestampEpochMs = 1_765_000_001_000L,
                    isIncoming = true,
                    simSlot = 1,
                ),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15550002222",
                    body = "Archive SMS 2",
                    timestampEpochMs = 1_765_000_002_000L,
                    isIncoming = false,
                    simSlot = 1,
                ),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    messageId = "mms-1",
                    timestampEpochMs = 1_765_000_003_000L,
                    messageBox = 1,
                    subject = "Photo",
                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15550003333")),
                    parts =
                        listOf(
                            MmsPartRecord(contentType = "text/plain", inlineText = "Check this photo", byteSize = 16L),
                            MmsPartRecord(
                                contentType = "image/jpeg",
                                fileName = "photo.jpg",
                                blobSha256 = blobRef.sha256Hex,
                                byteSize = blobRef.plaintextSizeBytes,
                            ),
                        ),
                ),
            ),
        )
    }

    private fun writeRichStreamingAuxiliaryRecords(writeRecord: (NdjsonArchiveRecord) -> Unit) {
        writeRecord(
            NdjsonArchiveRecord.Rule(
                SenderRuleRecord(
                    senderPattern = "BANK",
                    targetCategory = "Finance",
                    updatedAtEpochMs = 1_765_000_000_000L,
                ),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.Reminder(
                ReminderRecord(id = "rem-1", title = "Pay rent", dueEpochMs = 1_765_100_000_000L),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.Finance(
                FinanceTransactionRecord(
                    id = "fin-1",
                    institution = "Coffee Shop",
                    amountMinorUnits = 550L,
                    isCredit = false,
                    maskedAccountLast4 = "1234",
                    timestampEpochMs = 1_765_000_004_000L,
                    sourceMessageFingerprint = "fp-fin-1",
                ),
            ),
        )
    }

    @Test
    fun pass1PreviewCountsAllDatasetsAndSelectivePass2SkipsUncheckedDatasets() =
        runBlocking {
            val passphrase = "preview-test-passphrase".toCharArray()
            val (archiveBytes, blobs) = buildRichStreamingArchive(passphrase)
            val blobOpenCalls = AtomicInteger(0)
            val blobSource = createCountingBlobSource(blobs, blobOpenCalls)
            val existingConflictSms =
                SmsMessageRecord(
                    address = "+15550001111",
                    body = "Existing different body",
                    timestampEpochMs = 1_765_000_001_000L,
                    isIncoming = true,
                    simSlot = 1,
                )
            val store = InMemorySmsRestoreStore(initialMessages = listOf(existingConflictSms))
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val previewOutcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    blobSource = blobSource,
                    stagingDirectory = tempFolder.newFolder("staging-preview"),
                    requirePreview = true,
                )

            val ready = assertRichStreamingPreviewReady(previewOutcome, store)
            val completed =
                manager.resumePendingRestore(
                    session = ready.pendingSession!!,
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = true,
                            includeMmsAttachments = false,
                            includeRules = false,
                            includeReminders = false,
                            includeFinance = true,
                            includeSettings = false,
                        ),
                )
            assertSelectiveStreamingRestoreResult(completed, store, blobOpenCalls.get())
        }

    private fun createCountingBlobSource(
        blobs: Map<String, ByteArray>,
        blobOpenCalls: AtomicInteger,
    ): SidecarBlobSource =
        object : SidecarBlobSource {
            override fun blobExists(sha256Hex: String): Boolean = blobs.containsKey(sha256Hex.lowercase())

            override fun openBlobInputStream(sha256Hex: String): InputStream {
                blobOpenCalls.incrementAndGet()
                return ByteArrayInputStream(blobs.getValue(sha256Hex.lowercase()))
            }
        }

    private suspend fun assertRichStreamingPreviewReady(
        outcome: RestoreOutcome,
        store: InMemorySmsRestoreStore,
    ): RestoreOutcome.PreviewReady {
        assertTrue("Expected PreviewReady outcome, got $outcome", outcome is RestoreOutcome.PreviewReady)
        val ready = outcome as RestoreOutcome.PreviewReady
        assertNotNull("Streaming archive must hand off PendingStreamingRestoreSession", ready.pendingSession)
        assertEquals(2, ready.preview.smsCount)
        assertEquals(1, ready.preview.mmsCount)
        assertEquals(1, ready.preview.attachmentCount)
        assertEquals(1, ready.preview.rulesCount)
        assertEquals(1, ready.preview.remindersCount)
        assertEquals(1, ready.preview.financeCount)
        assertEquals(1, ready.preview.settingsCount)
        assertEquals(1, ready.preview.conflictingMessageCount)
        assertEquals(1, store.currentMessages().size)
        assertTrue(store.currentSenderRules().isEmpty())
        assertTrue(store.currentReminders().isEmpty())
        assertTrue(store.currentFinanceTransactions().isEmpty())
        assertTrue(store.restoredSettings().isEmpty())
        return ready
    }

    private suspend fun assertSelectiveStreamingRestoreResult(
        completed: RestoreOutcome,
        store: InMemorySmsRestoreStore,
        blobOpenCount: Int,
    ) {
        assertTrue(completed is RestoreOutcome.Completed)
        val result = completed as RestoreOutcome.Completed
        assertEquals(1, result.summary.messagesInserted)
        assertEquals(1, result.summary.conflictsPreserved)
        assertEquals(1, result.summary.mmsMessagesInserted)
        assertEquals(0, result.summary.attachmentsRestored)
        assertEquals(0, blobOpenCount)
        assertEquals(0, result.summary.rulesMerged)
        assertEquals(0, result.summary.remindersMerged)
        assertEquals(1, result.summary.financeRecordsMerged)
        assertTrue(store.currentSenderRules().isEmpty())
        assertTrue(store.currentReminders().isEmpty())
        assertEquals(1, store.currentFinanceTransactions().size)
        assertTrue(store.restoredSettings().isEmpty())
    }

    @Test
    fun legacyPsmsbak1SupportsRequirePreviewAndSelectiveRestore() =
        runBlocking {
            val passphrase = "legacy-preview-passphrase".toCharArray()
            val legacyBytes = buildLegacyPsmsbak1ArchiveBytes(buildLegacyPreviewPayload(), passphrase.copyOf())
            val store = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val previewOutcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(legacyBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    requirePreview = true,
                )
            assertTrue(previewOutcome is RestoreOutcome.PreviewReady)
            val ready = previewOutcome as RestoreOutcome.PreviewReady
            assertNull(ready.pendingSession)
            assertEquals(1, ready.preview.smsCount)
            assertEquals(1, ready.preview.rulesCount)
            assertEquals(1, ready.preview.remindersCount)
            assertEquals(1, ready.preview.financeCount)
            assertTrue(store.currentMessages().isEmpty())

            val completed =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(legacyBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    expectedPlaintextSha256Hex = ready.verifiedPayloadSha256,
                    requirePreview = false,
                    contentSelection =
                        RestoreContentSelection(
                            includeSms = false,
                            includeMmsAttachments = false,
                            includeRules = true,
                            includeReminders = false,
                            includeFinance = false,
                            includeSettings = false,
                        ),
                )
            assertTrue(completed is RestoreOutcome.Completed)
            assertTrue(store.currentMessages().isEmpty())
            assertEquals(1, store.currentSenderRules().size)
            assertTrue(store.currentReminders().isEmpty())
            assertTrue(store.currentFinanceTransactions().isEmpty())
        }

    private fun buildLegacyPreviewPayload(): BackupPayload =
        BackupPayload(
            messages =
                listOf(
                    SmsMessageRecord(
                        address = "+15559990000",
                        body = "Legacy SMS",
                        timestampEpochMs = 1_765_000_010_000L,
                        isIncoming = true,
                        simSlot = 1,
                    ),
                ),
            senderRules =
                listOf(
                    SenderRuleRecord(
                        senderPattern = "PROMO",
                        targetCategory = "Promotions",
                        updatedAtEpochMs = 1_765_000_010_000L,
                    ),
                ),
            reminders =
                listOf(
                    ReminderRecord(id = "legacy-rem-1", title = "Call bank", dueEpochMs = 1_765_200_000_000L),
                ),
            financeTransactions =
                listOf(
                    FinanceTransactionRecord(
                        id = "legacy-fin-1",
                        institution = "Store",
                        amountMinorUnits = 1200L,
                        isCredit = false,
                        maskedAccountLast4 = "5678",
                        timestampEpochMs = 1_765_000_011_000L,
                        sourceMessageFingerprint = "fp-legacy-fin-1",
                    ),
                ),
            createdAtEpochMs = 1_765_000_012_000L,
        )

    @Test
    fun restorePreviewBottomSheetRendersCountsDisablesEmptyTogglesAndSubmitsSelection() {
        var currentSelection by mutableStateOf(RestoreContentSelection(includeReminders = false, includeSettings = false))
        var overwriteConflicts by mutableStateOf(false)
        var confirmed = false
        val preview =
            RestoreArchivePreview(
                smsCount = 42,
                mmsCount = 3,
                attachmentCount = 5,
                rulesCount = 4,
                remindersCount = 0,
                financeCount = 12,
                settingsCount = 0,
                conflictingMessageCount = 2,
            )
        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending =
                        PendingRestorePreview(
                            archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                            displayName = "backup-2026.psmsbak",
                            verifiedPayloadSha256 = "abc",
                            preview = preview,
                            selection = currentSelection,
                            overwriteExistingConflicts = overwriteConflicts,
                            credential = BackupUnlockCredential.Passphrase(CharArray(0)),
                        ),
                    isRestoring = false,
                    onSelectionChange = { currentSelection = it },
                    onConflictPolicyChange = { overwriteConflicts = it },
                    onConfirmRestore = { confirmed = true },
                    onDismiss = {},
                )
            }
        }
        composeRule.onNodeWithText("Review backup contents").assertIsDisplayed()
        composeRule.onNodeWithText("45 in backup").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_preview_toggle_sms").assertIsEnabled().assertIsOn()
        composeRule.onNodeWithTag("restore_preview_toggle_mms_attachments").assertIsEnabled().assertIsOn()
        composeRule.onNodeWithTag("restore_preview_toggle_rules").assertIsEnabled().assertIsOn()
        composeRule
            .onNodeWithTag("restore_preview_toggle_reminders")
            .performScrollTo()
            .assertIsNotEnabled()
            .assertIsOff()
        composeRule
            .onNodeWithTag("restore_preview_toggle_settings")
            .performScrollTo()
            .assertIsNotEnabled()
            .assertIsOff()
        composeRule.onNodeWithTag("restore_preview_conflicts_banner").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("restore_preview_toggle_rules").performScrollTo().performClick()
        assertFalse(currentSelection.includeRules)
        composeRule.onNodeWithTag("restore_preview_conflict_overwrite").performScrollTo().performClick()
        assertTrue(overwriteConflicts)

        composeRule.onNodeWithTag("restore_preview_confirm_btn").performScrollTo().performClick()
        assertTrue(confirmed)
    }

    @Test
    fun executePendingStreamingRestore_resumesPreviewWithSelectiveContentClosesSessionAndZeroizesPassphrase() =
        runBlocking {
            val passphrase = "preview-shared-exec-pass!".toCharArray()
            val (archiveBytes, _) = buildRichStreamingArchive(passphrase.copyOf())
            val store = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val ready =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady
            val activeSession = requireNotNull(ready.pendingSession)
            val heldPassphrase = passphrase.copyOf()
            val selection =
                RestoreContentSelection(
                    includeSms = true,
                    includeMmsAttachments = false,
                    includeRules = false,
                    includeReminders = false,
                    includeFinance = true,
                    includeSettings = false,
                )
            val pendingPreview =
                PendingRestorePreview(
                    archiveSource = RestoreArchiveSource.InMemoryBytes(archiveBytes),
                    displayName = "preview.psmsbak",
                    verifiedPayloadSha256 = ready.verifiedPayloadSha256,
                    preview = ready.preview,
                    selection = selection,
                    credential = BackupUnlockCredential.Passphrase(heldPassphrase),
                    restoreSession = activeSession,
                    blobTreeUri = "content://saf/preview-tree",
                )
            val converted = assertPreviewConversion(pendingPreview, ready)

            val result =
                executePendingStreamingRestore(
                    pending = converted,
                    activeSession = activeSession,
                    policy = ConflictResolutionPolicy.KEEP_EXISTING,
                    restoreManager = manager,
                    ioDispatcher = Dispatchers.Unconfined,
                    contentSelection = pendingPreview.selection,
                )

            assertTrue("Expected Outcome result, got $result", result is PendingRestoreStepResult.Outcome)
            val outcome = (result as PendingRestoreStepResult.Outcome).outcome
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)
            assertEquals(2, store.currentMessages().size)
            assertEquals(1, store.currentFinanceTransactions().size)
            assertTrue(store.currentSenderRules().isEmpty())
            assertTrue(store.currentReminders().isEmpty())
            assertTrue(heldPassphrase.all { it == '\u0000' })
            assertSessionClosed(activeSession)
        }

    private fun assertPreviewConversion(
        pendingPreview: PendingRestorePreview,
        ready: RestoreOutcome.PreviewReady,
    ): PendingRestoreConfirmation {
        val converted = pendingPreview.toPendingRestoreConfirmation()
        assertNull(converted.restoreSession)
        assertEquals(ready.preview.conflictingMessageCount, converted.conflictingMessageCount)
        assertEquals(ready.preview.smsCount, converted.totalArchiveMessages)
        assertEquals("content://saf/preview-tree", converted.blobTreeUri)

        val nullCredentialFallback =
            pendingPreview.copy(credential = null).toPendingRestoreConfirmation().credential
        assertTrue(nullCredentialFallback is BackupUnlockCredential.RecoveryKey)
        assertEquals("", (nullCredentialFallback as BackupUnlockCredential.RecoveryKey).formattedKey)
        return converted
    }

    @Test
    fun executePendingStreamingRestore_resumesConfirmationClosesSessionAndZeroizesPassphrase() =
        runBlocking {
            val passphrase = "confirm-shared-exec-pass!".toCharArray()
            val (archiveBytes, _) = buildRichStreamingArchive(passphrase.copyOf())
            val store =
                InMemorySmsRestoreStore(
                    initialMessages =
                        listOf(
                            SmsMessageRecord(
                                address = "+15550001111",
                                body = "Existing local body",
                                timestampEpochMs = 1_765_000_001_000L,
                                isIncoming = true,
                                simSlot = 1,
                            ),
                        ),
                )
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val confirmationOutcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    requirePreview = false,
                ) as RestoreOutcome.ConfirmationRequired
            val activeSession = requireNotNull(confirmationOutcome.pendingSession)
            val heldPassphrase = passphrase.copyOf()
            val pending =
                PendingRestoreConfirmation(
                    archiveSource = RestoreArchiveSource.InMemoryBytes(archiveBytes),
                    verifiedPayloadSha256 = confirmationOutcome.verifiedPayloadSha256,
                    conflictingMessageCount = confirmationOutcome.conflictingMessageCount,
                    totalArchiveMessages = confirmationOutcome.totalArchiveMessages,
                    credential = BackupUnlockCredential.Passphrase(heldPassphrase),
                    restoreSession = activeSession,
                )

            val result =
                executePendingStreamingRestore(
                    pending = pending,
                    activeSession = activeSession,
                    policy = ConflictResolutionPolicy.OVERWRITE_CONFIRMED,
                    restoreManager = manager,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertTrue("Expected Outcome result, got $result", result is PendingRestoreStepResult.Outcome)
            val outcome = (result as PendingRestoreStepResult.Outcome).outcome
            assertTrue("Expected Completed outcome, got $outcome", outcome is RestoreOutcome.Completed)
            assertEquals(
                "Archive SMS 1",
                store.currentMessages().first { it.address == "+15550001111" }.body,
            )
            assertTrue(heldPassphrase.all { it == '\u0000' })
            assertSessionClosed(activeSession)
        }

    @Test
    fun executePendingStreamingRestore_sanitizesErrorsAndCleansUpWhenPendingSessionIsNull() =
        runBlocking {
            val passphrase = "error-shared-exec-pass!".toCharArray()
            val (archiveBytes, _) = buildRichStreamingArchive(passphrase.copyOf())
            val previewManager = BackupRestoreManager(store = InMemorySmsRestoreStore(), logger = PrivacySafeLogger())
            val ready =
                previewManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady
            val activeSession = requireNotNull(ready.pendingSession)
            val heldPassphrase = passphrase.copyOf()
            val pending =
                PendingRestorePreview(
                    archiveSource = RestoreArchiveSource.DocumentUri("content://saf/tree/archive.psmsbak"),
                    displayName = "archive.psmsbak",
                    verifiedPayloadSha256 = ready.verifiedPayloadSha256,
                    preview = ready.preview,
                    credential = BackupUnlockCredential.Passphrase(heldPassphrase),
                    restoreSession = activeSession,
                    blobTreeUri = "content://saf/tree",
                ).toPendingRestoreConfirmation()
            val failingStore =
                object : SmsRestoreStore by InMemorySmsRestoreStore() {
                    override fun openSmsRestoreSession(): SmsRestoreSession =
                        throw IllegalStateException("SQLiteException: /data/user/0/com.mysmsapp.privatesms/databases/sms.db")
                }
            val failingManager = BackupRestoreManager(store = failingStore, logger = PrivacySafeLogger())

            val result =
                executePendingStreamingRestore(
                    pending = pending,
                    activeSession = activeSession,
                    policy = ConflictResolutionPolicy.KEEP_EXISTING,
                    restoreManager = failingManager,
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertTrue("Expected Failure result, got $result", result is PendingRestoreStepResult.Failure)
            val failure = result as PendingRestoreStepResult.Failure
            assertEquals("Backup restore could not be completed. Please try again.", failure.message)
            assertFalse(failure.message.contains("SQLiteException"))
            assertEquals(BackupRetryOperation.SafRestore("content://saf/tree"), failure.failedOperation)
            assertTrue(heldPassphrase.all { it == '\u0000' })
            assertSessionClosed(activeSession)
        }

    @Test
    fun executePendingStreamingRestore_rethrowsCancellationAndClosesActiveSessionWhenPendingSessionIsNull() =
        runBlocking {
            val passphrase = "cancel-shared-exec-pass!".toCharArray()
            val (archiveBytes, _) = buildRichStreamingArchive(passphrase.copyOf())
            val manager = BackupRestoreManager(store = InMemorySmsRestoreStore(), logger = PrivacySafeLogger())
            val ready =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady
            val activeSession = requireNotNull(ready.pendingSession)
            val heldPassphrase = passphrase.copyOf()
            val pending =
                PendingRestorePreview(
                    archiveSource = RestoreArchiveSource.InMemoryBytes(archiveBytes),
                    displayName = "cancel.psmsbak",
                    verifiedPayloadSha256 = ready.verifiedPayloadSha256,
                    preview = ready.preview,
                    credential = BackupUnlockCredential.Passphrase(heldPassphrase),
                    restoreSession = activeSession,
                ).toPendingRestoreConfirmation()
            assertNull(pending.restoreSession)

            val cancellingDispatcher =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        context[Job]?.cancel(CancellationException("Cancelled before resume"))
                        block.run()
                    }
                }

            var caughtCancellation = false
            try {
                executePendingStreamingRestore(
                    pending = pending,
                    activeSession = activeSession,
                    policy = ConflictResolutionPolicy.KEEP_EXISTING,
                    restoreManager = manager,
                    ioDispatcher = cancellingDispatcher,
                )
            } catch (_: CancellationException) {
                caughtCancellation = true
            }

            assertTrue("Expected CancellationException to be rethrown", caughtCancellation)
            assertTrue(heldPassphrase.all { it == '\u0000' })
            assertSessionClosed(activeSession)
        }

    private suspend fun assertSessionClosed(session: PendingStreamingRestoreSession) {
        var threwClosedError = false
        try {
            session.preparedRestore.executePass2Suspend { _, _ -> Unit }
        } catch (e: IllegalStateException) {
            threwClosedError = e.message?.contains("already been closed") == true
        }
        assertTrue("Expected PendingStreamingRestoreSession to be closed", threwClosedError)
    }
}
