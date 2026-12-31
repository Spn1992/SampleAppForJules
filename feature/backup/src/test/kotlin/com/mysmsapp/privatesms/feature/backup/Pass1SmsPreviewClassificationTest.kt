package com.mysmsapp.privatesms.feature.backup

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performScrollTo
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.export.BackupPreviewScanBuilder
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsPreviewMatchStatus
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class Pass1SmsPreviewClassificationTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private fun smsRecord(
        address: String,
        body: String,
        timestampEpochMs: Long,
        isIncoming: Boolean = true,
    ): SmsMessageRecord =
        SmsMessageRecord(
            address = address,
            body = body,
            timestampEpochMs = timestampEpochMs,
            isIncoming = isIncoming,
            simSlot = 1,
        )

    private fun buildEncryptedArchiveBytes(
        messages: List<SmsMessageRecord>,
        passphrase: String = "Pass1Classify!2026",
    ): ByteArray {
        val archiveOut = ByteArrayOutputStream()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveOut

                override fun openInputStream(): InputStream = ByteArrayInputStream(archiveOut.toByteArray())
            }
        val backupId = UUID.randomUUID()
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    backupId = backupId.toString(),
                    createdAtEpochMs = 1_765_000_000_000L,
                ),
            )
            messages.forEach { sms ->
                writer.writeRecord(NdjsonArchiveRecord.Sms(sms))
            }
            writer.flush()
        }
        return archiveOut.toByteArray()
    }

    @Test
    fun pass1Preview_emptyInbox_classifiesAllSmsAsNew() =
        runBlocking {
            val sms1 = smsRecord("+15550001111", "Hello 1", 1_700_000_000_000L, isIncoming = true)
            val sms2 = smsRecord("+15550001111", "Hello 2", 1_700_000_005_000L, isIncoming = false)
            val archive = buildEncryptedArchiveBytes(listOf(sms1, sms2))
            val store = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archive) },
                    credential = BackupUnlockCredential.Passphrase("Pass1Classify!2026".toCharArray()),
                    requirePreview = true,
                )
            assertTrue("Expected PreviewReady, got $outcome", outcome is RestoreOutcome.PreviewReady)
            val ready = outcome as RestoreOutcome.PreviewReady

            assertEquals(2, ready.preview.smsCount)
            assertEquals(2, ready.preview.newMessageCount)
            assertEquals(0, ready.preview.duplicateMessageCount)
            assertEquals(0, ready.preview.conflictingMessageCount)
            assertTrue(ready.preview.hasDuplicateClassification)
        }

    @Test
    fun pass1Preview_mixedNewDuplicateAndConflict_matchesPass2RestoreCounts() =
        runBlocking {
            val existingExact = smsRecord("+15550001111", "Exact duplicate", 1_700_000_000_000L, isIncoming = true)
            val existingSlot = smsRecord("+15550001111", "Local slot version", 1_700_000_010_000L, isIncoming = true)

            val backupExact = existingExact.copy()
            val backupConflict = existingSlot.copy(body = "Backup conflicting version")
            val backupNew1 = smsRecord("+15550002222", "Brand new 1", 1_700_000_020_000L, isIncoming = true)
            val backupNew2 = smsRecord("+15550002222", "Brand new 2", 1_700_000_030_000L, isIncoming = false)

            val archive = buildEncryptedArchiveBytes(listOf(backupExact, backupConflict, backupNew1, backupNew2))
            val store = InMemorySmsRestoreStore(initialMessages = listOf(existingExact, existingSlot))
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val previewOutcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archive) },
                    credential = BackupUnlockCredential.Passphrase("Pass1Classify!2026".toCharArray()),
                    requirePreview = true,
                )
            assertTrue("Expected PreviewReady, got $previewOutcome", previewOutcome is RestoreOutcome.PreviewReady)
            val ready = previewOutcome as RestoreOutcome.PreviewReady

            assertEquals(4, ready.preview.smsCount)
            assertEquals(2, ready.preview.newMessageCount)
            assertEquals(1, ready.preview.duplicateMessageCount)
            assertEquals(1, ready.preview.conflictingMessageCount)

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archive) },
                    credential = BackupUnlockCredential.Passphrase("Pass1Classify!2026".toCharArray()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    expectedPlaintextSha256Hex = ready.verifiedPayloadSha256,
                    requirePreview = false,
                )
            assertTrue("Expected Completed, got $outcome", outcome is RestoreOutcome.Completed)
            val summary = (outcome as RestoreOutcome.Completed).summary
            assertEquals(ready.preview.newMessageCount, summary.messagesInserted)
            assertEquals(ready.preview.duplicateMessageCount, summary.duplicatesSkipped)
            assertEquals(ready.preview.conflictingMessageCount, summary.conflictsPreserved)
        }

    @Test
    fun pass1Preview_identicalReRestore_reportsZeroNewAndAllDuplicates() =
        runBlocking {
            val sms1 = smsRecord("+15550003333", "Already here 1", 1_700_000_100_000L, isIncoming = true)
            val sms2 = smsRecord("+15550003333", "Already here 2", 1_700_000_200_000L, isIncoming = false)
            val archive = buildEncryptedArchiveBytes(listOf(sms1, sms2))
            val store = InMemorySmsRestoreStore(initialMessages = listOf(sms1, sms2))
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(archive) },
                    credential = BackupUnlockCredential.Passphrase("Pass1Classify!2026".toCharArray()),
                    requirePreview = true,
                )
            assertTrue("Expected PreviewReady, got $outcome", outcome is RestoreOutcome.PreviewReady)
            val ready = outcome as RestoreOutcome.PreviewReady

            assertEquals(2, ready.preview.smsCount)
            assertEquals(0, ready.preview.newMessageCount)
            assertEquals(2, ready.preview.duplicateMessageCount)
            assertEquals(0, ready.preview.conflictingMessageCount)
        }

    @Test
    fun withProtectedVaultGating_failClosedExcludesProtectedCountsFromNewAndDuplicate() {
        val raw =
            RestoreArchivePreview(
                smsCount = 10,
                newMessageCount = 7,
                duplicateMessageCount = 3,
                protectedVaultCount = 4,
                conversations =
                    listOf(
                        RestoreConversationSummary(
                            conversationKey = "public",
                            displayLabel = "Alice",
                            messageCount = 6,
                            earliestTimestampEpochMs = 1000L,
                            latestTimestampEpochMs = 2000L,
                            newMessageCount = 4,
                            duplicateMessageCount = 2,
                        ),
                        RestoreConversationSummary(
                            conversationKey = "vaulted",
                            displayLabel = "Secret",
                            messageCount = 4,
                            earliestTimestampEpochMs = 1000L,
                            latestTimestampEpochMs = 2000L,
                            newMessageCount = 3,
                            duplicateMessageCount = 1,
                            isProtected = true,
                        ),
                    ),
            )

        val gated = raw.withProtectedVaultGating(includeProtected = false)
        assertEquals(6, gated.smsCount)
        assertEquals(4, gated.newMessageCount)
        assertEquals(2, gated.duplicateMessageCount)
        assertEquals(1, gated.conversations.size)
    }

    @Test
    fun backupPreviewScanBuilder_talliesMatchStatusCounts() {
        val builder = BackupPreviewScanBuilder()
        builder.recordSms(
            conversationKey = "+15551112222",
            displayLabel = "+15551112222",
            timestampEpochMs = 1000L,
            rawSnippet = "new",
            matchStatus = SmsPreviewMatchStatus.NEW,
        )
        builder.recordSms(
            conversationKey = "+15551112222",
            displayLabel = "+15551112222",
            timestampEpochMs = 2000L,
            rawSnippet = "dup",
            matchStatus = SmsPreviewMatchStatus.EXACT_DUPLICATE,
        )
        builder.recordSms(
            conversationKey = "+15551112222",
            displayLabel = "+15551112222",
            timestampEpochMs = 3000L,
            rawSnippet = "conflict",
            matchStatus = SmsPreviewMatchStatus.SLOT_CONFLICT,
        )

        val preview = builder.build()
        assertEquals(3, preview.smsCount)
        assertEquals(1, preview.newMessageCount)
        assertEquals(1, preview.duplicateMessageCount)
        assertEquals(1, preview.conflictingMessageCount)
    }

    private fun buildFilteredPendingRestorePreview(): PendingRestorePreview {
        val convA =
            RestoreConversationSummary(
                conversationKey = "conv_a",
                displayLabel = "Alice",
                messageCount = 5,
                earliestTimestampEpochMs = 1000L,
                latestTimestampEpochMs = 2000L,
                newMessageCount = 3,
                duplicateMessageCount = 2,
            )
        val convB =
            RestoreConversationSummary(
                conversationKey = "conv_b",
                displayLabel = "Bob",
                messageCount = 4,
                earliestTimestampEpochMs = 1000L,
                latestTimestampEpochMs = 2000L,
                newMessageCount = 1,
                duplicateMessageCount = 3,
            )
        val preview =
            RestoreArchivePreview(
                smsCount = 9,
                newMessageCount = 4,
                duplicateMessageCount = 5,
                conversations = listOf(convA, convB),
            )
        return PendingRestorePreview(
            archiveSource = RestoreArchiveSource.DocumentUri("content://test/test.psmsbak"),
            displayName = "test.psmsbak",
            verifiedPayloadSha256 = "sha256-test",
            credential = BackupUnlockCredential.Passphrase("secret".toCharArray()),
            preview = preview,
            selection = RestoreContentSelection(selectedConversationKeys = setOf("conv_a")),
            overwriteExistingConflicts = false,
        )
    }

    @Test
    fun restorePreviewBottomSheet_displaysNetNewAndDuplicateBreakdownAndUpdatesWithFilter() {
        val pending = buildFilteredPendingRestorePreview()
        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending = pending,
                    isRestoring = false,
                    onSelectionChange = {},
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("restore_preview_toggle_sms")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("3 new", substring = true)
            .assertTextContains("2 already on device", substring = true)
        composeRule
            .onNodeWithTag("restore_preview_filtered_duplicate_breakdown")
            .performScrollTo()
            .assertTextContains("3 new", substring = true)
    }
}
