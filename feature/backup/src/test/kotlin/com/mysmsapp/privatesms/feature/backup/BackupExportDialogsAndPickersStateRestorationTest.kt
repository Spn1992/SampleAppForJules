package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.component.ExportDateRangePickerTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.ui.ArchiveViewerThreadExportConfirmationDialog
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupConversationPickerSheet
import com.mysmsapp.privatesms.feature.backup.ui.BackupScopeTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.PlaintextExportConfirmationDialog
import com.mysmsapp.privatesms.feature.backup.ui.PlaintextExportConversationPickerTags
import com.mysmsapp.privatesms.feature.backup.ui.RestoreConversationPickerSheet
import com.mysmsapp.privatesms.feature.backup.worker.BackupConversationSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BackupExportDialogsAndPickersStateRestorationTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @Test
    fun plaintextExportConfirmationDialog_preservesSelectionsAcrossRecreation() {
        var confirmedFormat: PlaintextExportFormat? = null
        var confirmedVault: Boolean? = null
        var confirmedMms: Boolean? = null
        var confirmedDateRange: ExportDateRangeFilter? = null
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                PlaintextExportConfirmationDialog(
                    onDismiss = {},
                    onConfirm = { format, includeVault, dateRange, includeMms ->
                        confirmedFormat = format
                        confirmedVault = includeVault
                        confirmedDateRange = dateRange
                        confirmedMms = includeMms
                    },
                    canExportRealVault = true,
                    showVaultExportControls = true,
                    matchedMessageCount = 12,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_xml").performScrollTo().performClick()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX).performScrollTo().performClick()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX).performScrollTo().performClick()
        composeRule.onNodeWithTag("${ExportDateRangePickerTestTags.CHIP_PREFIX}last_30_days").performScrollTo().performClick()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_xml").assertIsSelected()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX).assertIsOff()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_VAULT_CHECKBOX).assertIsOn()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()

        assertEquals(PlaintextExportFormat.XML, confirmedFormat)
        assertTrue(confirmedVault == true)
        assertFalse(confirmedMms == true)
        assertEquals(ExportDateRangePreset.LAST_30_DAYS, confirmedDateRange?.preset)
    }

    @Test
    fun archiveViewerThreadExportConfirmationDialog_preservesSelectedFormatAcrossRecreation() {
        var confirmedFormat: PlaintextExportFormat? = null
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                ArchiveViewerThreadExportConfirmationDialog(
                    onDismiss = {},
                    onConfirm = { confirmedFormat = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("archive_viewer_export_format_json").performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("archive_viewer_export_format_json").assertIsSelected()
        composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_CONFIRM_BTN).performClick()
        assertEquals(PlaintextExportFormat.JSON, confirmedFormat)
    }

    @Test
    fun backupConversationPickerSheet_preservesDraftSelectionAcrossRecreationForScopeAndPlaintext() {
        val conversations =
            listOf(
                BackupConversationSummary(10L, "Alice", "+14155550101", 5, 1_760_000_000_000L),
                BackupConversationSummary(20L, "Bob", "+14155550202", 3, 1_759_000_000_000L),
            )
        var appliedScope: Set<Long>? = null
        val scopeTester = StateRestorationTester(composeRule)
        scopeTester.setContent {
            MySmsTheme {
                BackupConversationPickerSheet(
                    conversations = conversations,
                    selectedThreadIds = emptySet(),
                    searchQuery = "",
                    isLoading = false,
                    onUpdateSearchQuery = {},
                    onApplySelection = { appliedScope = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backup_conversation_item_10").performClick()
        scopeTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("backup_conversation_item_10").assertIsOn()
        composeRule.onNodeWithTag(BackupScopeTestTags.CONVERSATION_APPLY_BTN).performClick()
        assertEquals(setOf(10L), appliedScope)
    }

    @Test
    fun plaintextConversationPickerSheet_preservesDraftSelectionAcrossRecreation() {
        val conversations =
            listOf(
                BackupConversationSummary(10L, "Alice", "+14155550101", 5, 1_760_000_000_000L),
                BackupConversationSummary(20L, "Bob", "+14155550202", 3, 1_759_000_000_000L),
            )
        var appliedPlaintext: Set<Long>? = null
        val plaintextTester = StateRestorationTester(composeRule)
        plaintextTester.setContent {
            MySmsTheme {
                BackupConversationPickerSheet(
                    conversations = conversations,
                    selectedThreadIds = emptySet(),
                    searchQuery = "",
                    isLoading = false,
                    onUpdateSearchQuery = {},
                    onApplySelection = { appliedPlaintext = it },
                    onDismiss = {},
                    subtitleRes = R.string.backup_export_plaintext_conversation_picker_subtitle,
                    tags = PlaintextExportConversationPickerTags,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("plaintext_export_conversation_item_20").performClick()
        plaintextTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("plaintext_export_conversation_item_20").assertIsOn()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONVERSATION_APPLY_BTN).performClick()
        assertEquals(setOf(20L), appliedPlaintext)
    }

    @Test
    fun restoreConversationPickerSheet_preservesDraftSelectionAndSearchQueryAcrossRecreation() {
        val conversations =
            listOf(
                RestoreConversationSummary("conv-alice", "Alice", 5, 1_759_000_000_000L, 1_760_000_000_000L, "Hello", false),
                RestoreConversationSummary("conv-bob", "Bob", 3, 1_758_000_000_000L, 1_759_000_000_000L, "World", false),
            )
        var appliedKeys: Set<String>? = null
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                RestoreConversationPickerSheet(
                    conversations = conversations,
                    selectedConversationKeys = emptySet(),
                    onApplySelection = { appliedKeys = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_conversation_item_conv-alice").performClick()
        composeRule.onNodeWithTag("restore_conversation_search_input").performTextInput("Alice")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("restore_conversation_search_input").assertTextContains("Alice")
        composeRule.onNodeWithTag("restore_conversation_item_conv-alice").assertIsOn()
        composeRule.onNodeWithTag("restore_conversation_apply_btn").performClick()
        assertEquals(setOf("conv-alice"), appliedKeys)
    }
}
