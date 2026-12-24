package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.buildSingleConversationRestorePreview
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.viewer.BackupArchiveViewerIndexer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN423RestorePreviewVaultGatingTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Test
    fun restorePreview_lockedDefault_hidesVaultOwnedSmsAndAllowsWhenUnlocked() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550001111", "Public hello message", 1_765_000_001_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                id = 10L,
                                address = "+15550009999",
                                displayTitle = "VaultMarkerContact",
                                body = "VAULT_SECRET_MARKER_123",
                                storageState = "VAULT_OWNED",
                                timestampMillis = 1_765_000_002_000L,
                            ),
                        ),
                    )
                }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            val leaked =
                lockedPreview.conversations.any {
                    it.displayLabel == "VaultMarkerContact" || it.latestSnippet.contains("VAULT_SECRET_MARKER_123")
                }
            assertFalse("Locked restore preview must not leak Vault contact or snippet", leaked)
            assertEquals(1, lockedPreview.totalMessageCount)
            assertEquals(0, lockedPreview.vaultAndTrashCount)
            assertEquals(1, lockedPreview.protectedVaultCount)
            assertFalse(lockedPreview.includesProtectedVault)

            val unlockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = true)
            assertEquals(2, unlockedPreview.totalMessageCount)
            assertEquals(1, unlockedPreview.vaultAndTrashCount)
            assertEquals(1, unlockedPreview.protectedVaultCount)
            assertTrue(unlockedPreview.includesProtectedVault)
            val vaultSummary = unlockedPreview.conversations.first { it.displayLabel == "VaultMarkerContact" }
            assertTrue(vaultSummary.isProtected)
            assertTrue(vaultSummary.latestSnippet.contains("VAULT_SECRET_MARKER_123"))
        }

    @Test
    fun restorePreview_lockedDefault_hidesTrashedFromVaultButPreservesRegularTrash() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                20L,
                                "+15550002222",
                                "RegularTrashContact",
                                "Regular trashed SMS",
                                "TRASH_OWNED",
                                1_765_000_003_000L,
                                "PROVIDER_BACKED",
                            ),
                        ),
                    )
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                21L,
                                "+15550003333",
                                "TrashedVaultSmsContact",
                                "TRASHED_VAULT_SMS_SECRET",
                                "TRASH_OWNED",
                                1_765_000_004_000L,
                                "VAULT_OWNED",
                            ),
                        ),
                    )
                    writeRecord(NdjsonArchiveRecord.VaultTrashMms(trashedVaultMmsRecord()))
                }

            val preview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(1, preview.totalMessageCount)
            assertEquals(1, preview.vaultAndTrashCount)
            assertEquals(2, preview.protectedVaultCount)
            assertEquals(listOf("RegularTrashContact"), preview.conversations.map { it.displayLabel })
            assertFalse(preview.conversations.any { it.latestSnippet.contains("TRASHED_VAULT_") })
        }

    @Test
    fun restorePreview_mixedConversation_summarizesOnlyPublicMessagesWhenLocked() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val sharedAddress = "+15551112222"
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms(sharedAddress, "Public inbox message", 1_765_000_010_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                30L,
                                sharedAddress,
                                "SecretAliasForMixedThread",
                                "MIXED_THREAD_VAULT_SECRET",
                                "VAULT_OWNED",
                                1_765_000_020_000L,
                            ),
                        ),
                    )
                }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(1, lockedPreview.totalMessageCount)
            assertEquals(1, lockedPreview.protectedVaultCount)
            assertEquals(1, lockedPreview.conversations.size)
            val summary = lockedPreview.conversations.single()
            assertEquals(1, summary.messageCount)
            assertEquals("Public inbox message", summary.latestSnippet)
            assertFalse(summary.displayLabel.contains("SecretAliasForMixedThread"))
            assertEquals(1_765_000_010_000L, lockedPreview.latestTimestampEpochMs)
        }

    @Test
    fun restorePreview_vaultedThreadWrittenAfterMessages_isExcludedWhenLocked() =
        runBlocking {
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550005555", "Visible thread message", 1_765_000_030_000L)))
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550006666", "VAULTED_THREAD_SECRET_TEXT", 1_765_000_090_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultedThread(
                            VaultedThreadRecord(
                                threadId = 99L,
                                normalizedAddressKey = "+15550006666",
                                lockedAtMillis = 1_765_000_095_000L,
                            ),
                        ),
                    )
                }

            val lockedPreview = previewArchive(archiveFile, recoveryKey, includeProtected = false)
            assertEquals(1, lockedPreview.totalMessageCount)
            assertEquals(1, lockedPreview.protectedVaultCount)
            assertEquals(1, lockedPreview.conversations.size)
            assertEquals("Visible thread message", lockedPreview.conversations.single().latestSnippet)
            assertEquals(1_765_000_030_000L, lockedPreview.latestTimestampEpochMs)
        }

    @Test
    fun archiveViewerIndexer_gatesProtectedVaultConversationsWhenLocked() =
        runBlocking {
            val context: Context = ApplicationProvider.getApplicationContext()
            val recoveryKey = RecoveryKey.generate()
            val archiveFile =
                buildEncryptedPsmsbk01Archive(recoveryKey) { writeRecord ->
                    writeRecord(NdjsonArchiveRecord.Sms(publicSms("+15550007777", "Public viewer message", 1_765_000_040_000L)))
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            vaultSmsRecord(
                                40L,
                                "+15550008888",
                                "ViewerVaultContact",
                                "VIEWER_VAULT_SECRET_999",
                                "VAULT_OWNED",
                                1_765_000_050_000L,
                            ),
                        ),
                    )
                }

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val lockedIndexed =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = tempFolder.newFolder("viewer_cache_locked"),
                    openArchiveStream = { FileInputStream(archiveFile) },
                    credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                    includeProtectedVaultInPreview = false,
                )
            lockedIndexed.use { result ->
                assertEquals(1, result.preview.totalMessageCount)
                assertEquals(1, result.preview.protectedVaultCount)
                assertFalse(result.preview.conversations.any { it.displayLabel == "ViewerVaultContact" })
                assertEquals(1, result.store.getStats(includeProtected = false).totalMessages)
                assertEquals(2, result.store.getStats(includeProtected = true).totalMessages)
            }
        }

    @Test
    fun singleConversationHandoffPreview_sanitizesProtectedVaultWhenLocked() {
        val unlockedTemplate =
            PendingRestorePreview(
                archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                displayName = "archive.psmsbak",
                verifiedPayloadSha256 = "abc",
                preview =
                    RestoreArchivePreview(
                        smsCount = 1,
                        vaultAndTrashCount = 1,
                        protectedVaultCount = 1,
                        includesProtectedVault = true,
                        conversations =
                            listOf(
                                RestoreConversationSummary("+15550007777", "Public", 1, 1_000L, 1_000L, "Public msg", false),
                                RestoreConversationSummary("+15550008888", "ViewerVaultContact", 1, 2_000L, 2_000L, "SECRET", true),
                            ),
                    ),
            )
        val lockedHandoff =
            buildSingleConversationRestorePreview(
                template = unlockedTemplate,
                conversationKey = "+15550008888",
                includeProtectedVault = false,
            )
        assertEquals(1, lockedHandoff.preview.totalMessageCount)
        assertFalse(lockedHandoff.preview.conversations.any { it.isProtected })
        assertTrue(lockedHandoff.selection.selectedConversationKeys.isEmpty())
    }

    private suspend fun previewArchive(
        archiveFile: File,
        recoveryKey: RecoveryKey,
        includeProtected: Boolean,
    ): RestoreArchivePreview {
        val restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), PrivacySafeLogger())
        val outcome =
            restoreManager.restoreFromArchiveStream(
                openArchiveStream = { FileInputStream(archiveFile) },
                credential = BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode),
                conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                stagingDirectory = tempFolder.newFolder("staging_${UUID.randomUUID()}"),
                requirePreview = true,
                includeProtectedVaultInPreview = includeProtected,
            ) as RestoreOutcome.PreviewReady
        outcome.pendingSession?.close()
        return outcome.preview
    }

    private fun buildEncryptedPsmsbk01Archive(
        recoveryKey: RecoveryKey,
        writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
    ): File {
        val archiveFile = tempFolder.newFile("vault_gate_${UUID.randomUUID()}.psmsbak")
        val backupId = UUID.randomUUID()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = FileOutputStream(archiveFile)

                override fun openInputStream(): InputStream = FileInputStream(archiveFile)
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = "vault-gating-test-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = 1_765_000_000_000L,
                    backupId = backupId.toString(),
                    appVersion = "1.0.0",
                ),
            )
            writeRecords(writer::writeRecord)
            writer.flush()
        }
        return archiveFile
    }
}

private fun publicSms(
    address: String,
    body: String,
    timestampEpochMs: Long,
): SmsMessageRecord =
    SmsMessageRecord(
        address = address,
        body = body,
        timestampEpochMs = timestampEpochMs,
        isIncoming = true,
    )

private fun trashedVaultMmsRecord(): VaultTrashMmsRecord =
    VaultTrashMmsRecord(
        originalMessageMetaId = 22L,
        threadId = 22L,
        address = "+15550004444",
        storageState = "TRASH_OWNED",
        originBeforeTrash = "VAULT_OWNED",
        timestampMillis = 1_765_000_005_000L,
        displayTitle = "TrashedVaultMmsContact",
        previewSummary = "TRASHED_VAULT_MMS_SECRET",
        createdAtMillis = 1_765_000_005_000L,
        updatedAtMillis = 1_765_000_005_000L,
        pdu = ArchivedMmsPduRecord(msgBox = 1, dateSeconds = 1_765_000_005L),
    )

@Suppress("LongParameterList")
private fun vaultSmsRecord(
    id: Long,
    address: String,
    displayTitle: String,
    body: String,
    storageState: String,
    timestampMillis: Long,
    originBeforeTrash: String? = null,
): VaultTrashSmsRecord =
    VaultTrashSmsRecord(
        originalMessageMetaId = id,
        threadId = id,
        address = address,
        storageState = storageState,
        originBeforeTrash = originBeforeTrash,
        timestampMillis = timestampMillis,
        displayTitle = displayTitle,
        previewSummary = body,
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
        body = body,
    )
