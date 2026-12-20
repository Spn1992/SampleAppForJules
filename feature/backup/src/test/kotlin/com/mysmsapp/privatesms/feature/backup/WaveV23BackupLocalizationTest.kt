package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.DriveSyncStatus
import com.mysmsapp.privatesms.core.model.RestoreSummary
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafStorageErrorMessages
import com.mysmsapp.privatesms.feature.backup.saf.SafWriteAndVerifyResult
import com.mysmsapp.privatesms.feature.backup.ui.formatBackupExecutionOutcome
import com.mysmsapp.privatesms.feature.backup.ui.formatDriveAuthErrorMessage
import com.mysmsapp.privatesms.feature.backup.ui.formatOrganizationCountsDetail
import com.mysmsapp.privatesms.feature.backup.ui.formatRestoreCompletedStatus
import com.mysmsapp.privatesms.feature.backup.ui.formatSafMetadata
import com.mysmsapp.privatesms.feature.backup.worker.BackupContentSelection
import com.mysmsapp.privatesms.feature.backup.worker.BackupExecutionReport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV23BackupLocalizationTest {
    private val resources
        get() = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun waveV23Plurals_renderSingularAndPluralWithoutParentheticalS() {
        val pluralIds =
            listOf(
                R.plurals.backup_restore_preview_conflicts_header_plural,
                R.plurals.backup_restore_status_missing_attachments,
                R.plurals.backup_drive_delete_pruned_blobs,
                R.plurals.backup_drive_delete_all_archives_count,
                R.plurals.backup_drive_delete_all_blobs_count,
                R.plurals.backup_xml_import_duplicates_skipped,
                R.plurals.backup_restore_status_messages_inserted,
                R.plurals.backup_restore_status_duplicates_skipped,
                R.plurals.backup_restore_org_folders,
                R.plurals.backup_restore_org_block_rules,
                R.plurals.backup_restore_org_overrides,
                R.plurals.backup_restore_org_thread_states,
                R.plurals.backup_restore_org_settings,
                R.plurals.backup_restore_org_passbook_overrides,
                R.plurals.backup_restore_org_cash_expenses,
                R.plurals.backup_restore_org_transaction_notes,
                R.plurals.backup_restore_org_hidden_accounts,
                R.plurals.backup_restore_org_account_nicknames,
            )

        pluralIds.forEach { pluralId ->
            val one = resources.getQuantityString(pluralId, 1, 1)
            val two = resources.getQuantityString(pluralId, 2, 2)
            assertFalse("Singular plural resource should not contain '(s)': $one", one.contains("(s)"))
            assertFalse("Plural resource should not contain '(s)': $two", two.contains("(s)"))
            assertTrue("Expected singular and plural forms to differ: '$one' vs '$two'", one != two)
        }

        val exportOne = resources.getQuantityString(R.plurals.backup_plaintext_export_complete, 1, 1, "CSV")
        val exportTwo = resources.getQuantityString(R.plurals.backup_plaintext_export_complete, 2, 2, "CSV")
        assertTrue(exportOne.contains("1 message "))
        assertTrue(exportTwo.contains("2 messages "))
        assertFalse(exportOne.contains("(s)"))
        assertFalse(exportTwo.contains("(s)"))
    }

    @Test
    fun restoreStatusAndOrganizationCounts_useAndroidResourcesForSingularAndPlural() {
        val singularSummary =
            RestoreSummary(
                totalInArchive = 2,
                messagesInserted = 1,
                duplicatesSkipped = 1,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 0,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "abc123",
                mmsMessagesInserted = 1,
                attachmentsRestored = 1,
                vaultItemsRestored = 1,
                trashItemsRestored = 1,
                missingAttachments = 1,
            )
        val singularStatus = formatRestoreCompletedStatus(singularSummary, resources = resources)
        assertTrue(singularStatus.contains("Restored 1 message (1 duplicate skipped)"))
        assertTrue(singularStatus.contains("1 media attachment"))
        assertTrue(singularStatus.contains("Warning: 1 media attachment missing"))
        assertFalse(singularStatus.contains("(s)"))

        val pluralSummary =
            RestoreSummary(
                totalInArchive = 8,
                messagesInserted = 5,
                duplicatesSkipped = 3,
                conflictsPreserved = 0,
                conflictsOverwritten = 0,
                rulesMerged = 0,
                remindersMerged = 0,
                financeRecordsMerged = 0,
                verifiedPayloadSha256 = "abc123",
                missingAttachments = 2,
            )
        val pluralStatus = formatRestoreCompletedStatus(pluralSummary, resources = resources)
        assertTrue(pluralStatus.contains("Restored 5 messages (3 duplicates skipped)"))
        assertTrue(pluralStatus.contains("Warning: 2 media attachments missing"))
    }

    @Test
    fun organizationCounts_useAndroidResourcesForSingularAndPlural() {
        val singularOrg =
            formatOrganizationCountsDetail(
                RestoredOrganizationCounts(
                    customFoldersRestored = 1,
                    blockRulesRestored = 1,
                    starredMessagesRestored = 1,
                    singleMessageOverridesRestored = 1,
                    threadTriageStatesRestored = 1,
                    settingsRestored = 1,
                    passbookTransactionOverridesRestored = 1,
                    passbookManualCashExpensesRestored = 1,
                    passbookTransactionAnnotationsRestored = 1,
                    passbookHiddenAccountsRestored = 1,
                    passbookAccountNicknamesRestored = 1,
                ),
                resources,
            )
        assertEquals(
            "1 folder, 1 block rule, 1 starred, 1 override, 1 thread state, 1 setting, " +
                "1 passbook override, 1 cash expense, 1 transaction note, 1 hidden account, 1 account nickname",
            singularOrg,
        )
    }

    @Test
    fun safMetadata_contentSelection_andPlaintextFormats_resolveViaResources() {
        assertEquals(
            resources.getString(R.string.backup_saf_metadata_choose_folder),
            formatSafMetadata(null, Locale.US, resources),
        )
        assertEquals(
            resources.getString(R.string.backup_saf_metadata_access_expired),
            formatSafMetadata(
                SafFolderConfig(
                    treeUri = "content://tree/1",
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = false,
                ),
                Locale.US,
                resources,
            ),
        )
        assertEquals(
            resources.getString(R.string.backup_saf_metadata_ready),
            formatSafMetadata(
                SafFolderConfig(
                    treeUri = "content://tree/1",
                    displayPath = "Backups",
                    providerType = SafProviderType.LOCAL_STORAGE,
                    hasPersistedReadWritePermission = true,
                ),
                Locale.US,
                resources,
            ),
        )

        val selection =
            BackupContentSelection(
                includeMmsAttachments = true,
                includeRules = false,
                includeReminders = false,
                includeFinance = true,
                includeSettings = false,
            )
        assertEquals("SMS · MMS attachments · Finance", selection.summaryLabel(resources))

        PlaintextExportFormat.entries.forEach { format ->
            assertEquals(format.displayName, resources.getString(format.displayNameRes))
        }
    }

    @Test
    fun driveOAuthAlerts_authErrors_rejections_andExecutionOutcome_resolveViaResources() {
        val status =
            DriveSyncStatus(
                enabled = true,
                scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                lastErrorType = DriveOAuthErrorType.INVALID_GRANT,
            )
        val alert =
            DriveOAuthTokenTracker.evaluateAlert(
                status = status,
                nowEpochMs = 2_000L,
                resources = resources,
            )
        assertNotNull(alert)
        assertEquals(R.string.backup_drive_reconnect_action, alert!!.actionLabelRes)
        assertEquals(resources.getString(R.string.backup_drive_alert_invalid_grant), alert.message)

        assertEquals(
            resources.getString(R.string.backup_drive_rejection_quota),
            DriveOAuthTokenTracker.formatNonAuthDriveRejectionMessage("quota_exceeded", resources),
        )
        assertEquals(
            resources.getString(R.string.backup_drive_auth_error_network),
            formatDriveAuthErrorMessage(DriveOAuthErrorType.NETWORK_UNAVAILABLE, resources = resources),
        )

        val outcome =
            formatBackupExecutionOutcome(
                BackupExecutionReport(
                    safResult =
                        SafWriteAndVerifyResult(
                            writtenEntry =
                                SafArchiveEntry(
                                    name = "backup.psmsbak",
                                    uriString = "content://tree/1/backup.psmsbak",
                                    sizeBytes = 1024L,
                                    lastModifiedEpochMs = 2_000L,
                                ),
                            verifiedPayloadSha256 = "abc123",
                            rotatedOutCount = 0,
                            retainedArchiveCount = 1,
                        ),
                    driveMirrored = true,
                    messageCount = 1,
                ),
                resources,
            )
        assertEquals("Encrypted backup verified (1 message) · Synced to Google Drive", outcome.message)
    }

    @Test
    fun safStorageErrorMessages_resolveFromResources() {
        assertEquals(
            SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED,
            SafStorageErrorMessages.resolve(
                resources,
                R.string.backup_saf_error_folder_access_expired,
                SafStorageErrorMessages.FOLDER_ACCESS_EXPIRED,
            ),
        )
        assertEquals(
            SafStorageErrorMessages.UNABLE_TO_VERIFY_BACKUP_FILE,
            SafStorageErrorMessages.resolve(
                resources,
                R.string.backup_saf_error_unable_to_verify_backup_file,
                SafStorageErrorMessages.UNABLE_TO_VERIFY_BACKUP_FILE,
            ),
        )
    }
}
