package com.mysmsapp.privatesms.feature.backup

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsScreen
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsUiState
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN744XmlMmsMediaDialogUiTest {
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
    fun xmlFormat_revealsMmsMediaCheckboxDefaultCheckedWithSizeNote_otherFormatsHideIt() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = true,
                )
            }
        }
        composeRule.waitForIdle()

        // Default TXT format hides MMS media checkbox
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_SIZE_NOTE).assertDoesNotExist()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING).assertDoesNotExist()

        // Selecting XML reveals checkbox (default checked) and file-size note
        composeRule.onNodeWithTag("export_format_xml").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX)
            .performScrollTo()
            .assertIsDisplayed()
            .assertIsOn()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_SIZE_NOTE)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING).assertDoesNotExist()

        // Switching back to CSV hides it again
        composeRule.onNodeWithTag("export_format_csv").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX).assertDoesNotExist()
    }

    @Test
    fun uncheckingMmsMediaCheckbox_showsOmissionWarningAndConfirmsWithFalse() {
        var confirmedFormat: PlaintextExportFormat? = null
        var confirmedIncludeMmsMedia: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = false,
                    onConfirmPlaintextExportWithOptions = { format, _, _, includeMmsMedia ->
                        confirmedFormat = format
                        confirmedIncludeMmsMedia = includeMmsMedia
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_xml").performScrollTo().performClick()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX)
            .performScrollTo()
            .performClick()
            .assertIsOff()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_SIZE_NOTE).assertDoesNotExist()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN)
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))

        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(PlaintextExportFormat.XML, confirmedFormat)
        assertEquals(false, confirmedIncludeMmsMedia)
    }

    @Test
    fun defaultCheckedXmlConfirm_passesIncludeMmsMediaTrue() {
        var confirmedFormat: PlaintextExportFormat? = null
        var confirmedIncludeMmsMedia: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = false,
                    onConfirmPlaintextExportWithOptions = { format, _, _, includeMmsMedia ->
                        confirmedFormat = format
                        confirmedIncludeMmsMedia = includeMmsMedia
                    },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_xml").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
        composeRule.waitForIdle()

        assertEquals(PlaintextExportFormat.XML, confirmedFormat)
        assertEquals(true, confirmedIncludeMmsMedia)
    }

    @Test
    fun recheckingMmsMediaCheckbox_restoresSizeNoteWithPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                BackupSettingsScreen(
                    state = BackupSettingsUiState(showPlaintextExportDialog = true),
                    canExportRealVault = false,
                    showVaultPlaintextExportOption = false,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("export_format_xml").performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX)
            .performScrollTo()
            .performClick()
            .assertIsOff()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_INCLUDE_MMS_MEDIA_CHECKBOX)
            .performScrollTo()
            .performClick()
            .assertIsOn()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_OMISSION_WARNING).assertDoesNotExist()
        composeRule
            .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_MMS_MEDIA_SIZE_NOTE)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }
}
