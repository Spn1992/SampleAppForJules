package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.RetentionPreferences
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeScheduleRule
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.DayOfWeek

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class SettingsDraftsAndModalsRestorationTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun awayModeCustomExpiryDialog_preservesDraftMinutesAndValidationAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        var confirmedMinutes: Int? = null

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsAwayModeCard(
                        settings = AwayModeSettings(isEnabled = false, carrierCostAcknowledged = true),
                        activeSims = emptyList(),
                        onToggleEnabled = {},
                        onConfirmCarrierCostAndEnable = {},
                        onSelectPreset = {},
                        onSavePresetMessage = { _, _ -> },
                        onSetExpiryDurationMinutes = { confirmedMinutes = it },
                        onSelectAudienceScope = {},
                        onAddDoNotReplyExclusion = {},
                        onRemoveDoNotReplyExclusion = {},
                        onSelectCooldownMinutes = {},
                        onTogglePauseWhileRoaming = {},
                        onToggleSimEnabled = { _, _ -> },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performScrollTo().performClick()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM).performScrollTo().performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextInput("2")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_ERROR, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM).assertIsNotEnabled()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).assertTextContains("2")
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_ERROR, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM).assertIsNotEnabled()

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextClearance()
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).performTextInput("180")
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_INPUT).assertTextContains("180")
        composeRule.onNodeWithTag(AwayModeTestTags.EXPIRY_CUSTOM_CONFIRM).assertIsEnabled().performClick()
        composeRule.waitForIdle()
        assertEquals(180, confirmedMinutes)
    }

    @Test
    fun awayModeScheduleEditorDialog_preservesDraftFieldsPickerAndDiscardAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        var savedRule: AwayModeScheduleRule? = null

        restorationTester.setContent {
            MySmsTheme {
                AwayModeScheduleEditorDialog(
                    initialRule = null,
                    onSave = { savedRule = it },
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_LABEL_INPUT).performTextInput("Evening commute")
        composeRule.onNodeWithTag(AwayModeTestTags.scheduleEditorPreset(AwayModePreset.MEETING)).performScrollTo().performClick()
        composeRule.onNodeWithTag(AwayModeTestTags.scheduleEditorDay(DayOfWeek.SATURDAY)).performScrollTo().performClick()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_START_BUTTON).performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_TIME_PANEL).assertIsDisplayed()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_DISCARD_KEEP_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_LABEL_INPUT).performScrollTo().assertTextContains("Evening commute")
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_TIME_PANEL).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(AwayModeTestTags.SCHEDULE_EDITOR_SAVE_BUTTON).performClick()
        composeRule.waitForIdle()

        val saved = savedRule
        assertNotNull(saved)
        assertTrue(saved!!.id.isNotBlank())
        assertEquals("Evening commute", saved.label)
        assertEquals(AwayModePreset.MEETING, saved.preset)
        assertTrue(DayOfWeek.SATURDAY in saved.activeDays)
    }

    @Test
    fun settingsSmsSignatureCard_preservesGlobalAndPerSimDraftsAndDirtyFlagsAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)
        var lastUnsaved = false
        val sim1 = ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "CarrierA", displayName = "Work")

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmsSignatureCard(
                        isSignatureEnabled = true,
                        globalSignature = "-- Old",
                        activeSims = listOf(sim1),
                        perSimSignatures = mapOf(1 to "-- Work"),
                        onToggleSignatureEnabled = {},
                        onSaveGlobalSignature = {},
                        onSavePerSimSignature = { _, _ -> },
                        onUnsavedChangesChanged = { lastUnsaved = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).performTextInput("-- New Global")
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.smsSimSignatureInput(1)).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.smsSimSignatureInput(1)).performScrollTo().performTextInput("-- New SIM 1")
        composeRule.waitForIdle()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).assertTextContains("-- New Global")
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON).assertIsEnabled()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.smsSimSignatureInput(1)).performScrollTo().assertTextContains("-- New SIM 1")
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.smsSimSignatureSaveButton(1)).performScrollTo().assertIsEnabled()
        assertTrue(lastUnsaved)
    }

    @Test
    fun settingsScreen_preservesSmsSignatureDiscardDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = restorationTestSettingsUiState(smsSignatureEnabled = true),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMS_SIGNATURES).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).performTextInput("-- Draft")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_SIGNATURE_DISCARD_DIALOG).assertIsDisplayed()
    }

    @Test
    fun settingsScreen_preservesAwayModeDiscardDialogAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = restorationTestSettingsUiState(smsSignatureEnabled = false),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).performClick()
        composeRule.waitForIdle()

        composeRule.scrollToSettingsTag(AwayModeTestTags.CONFIG_DISCLOSURE_TOGGLE).performClick()
        composeRule.scrollToSettingsTag(AwayModeTestTags.MESSAGE_INPUT).performTextClearance()
        composeRule.scrollToSettingsTag(AwayModeTestTags.MESSAGE_INPUT).performTextInput("Unsaved auto reply")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SUBSCREEN_BACK_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertIsDisplayed()

        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(AwayModeTestTags.BACK_DISCARD_DIALOG).assertIsDisplayed()
    }

    @Test
    fun settingsDataManagementAndLegalCards_preserveModalsAndSelectionsAcrossRecreation() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val restorationTester = StateRestorationTester(composeRule)
        var confirmedTargets: Set<SelectiveClearTarget>? = null

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDataManagementCard(
                        storageBreakdown = LocalStorageBreakdown(),
                        maintenanceResult = DbMaintenanceResult(),
                        onRefreshStorage = {},
                        onRunIntegrityCheck = {},
                        onRunVacuum = {},
                        onClearCaches = {},
                        onSelectiveClear = { confirmedTargets = it },
                    )
                    SettingsDangerZoneCard(onEraseAllAppData = {})
                    SettingsAboutAndLegalCard(loadLicenses = { emptyList() })
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_BUTTON).performScrollTo().performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_selective_clear_target_move_rules)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.settings_selective_clear_target_caches)).performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.SELECTIVE_CLEAR_CONFIRM_BUTTON).performClick()
        assertEquals(setOf(SelectiveClearTarget.SAVED_MOVE_RULES), confirmedTargets)

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_dialog_cancel)).performClick()

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.PRIVACY_POLICY_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.PRIVACY_POLICY_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.settings_dialog_close)).performClick()

        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsWaveU2TestTags.OPEN_SOURCE_LICENSES_DIALOG).assertIsDisplayed()
    }

    @Test
    fun settingsEncryptionHelpAndAutoDeleteCards_preserveDialogsAcrossRecreation() {
        val restorationTester = StateRestorationTester(composeRule)

        restorationTester.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDatabaseEncryptionCard(
                        encryptionState = DatabaseEncryptionUiState(statusLabel = "Healthy"),
                        onRefreshStatus = {},
                        onRotateWrappingKeyClick = {},
                        onRekeyDatabaseClick = {},
                    )
                    SettingsHelpAndSupportCard(onShareDiagnosticsClick = {})
                    SettingsAutoDeleteCard(
                        preferences = RetentionPreferences(),
                        onSelectOtpRetention = {},
                        onSelectPromotionsRetention = {},
                        onSelectBlockedRetention = {},
                        onSelectSpamRetention = {},
                        onRunCleanupNow = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_DISMISS_BUTTON).performClick()

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_DISMISS_BUTTON).performClick()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HELP_TROUBLESHOOTING_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_HELP_DIALOG).assertIsDisplayed()
        composeRule
            .onNodeWithText(ApplicationProvider.getApplicationContext<Context>().getString(R.string.settings_dialog_close))
            .performClick()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_BUTTON).performScrollTo().performClick()
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_AUTO_DELETE_RUN_NOW_CONFIRM_DIALOG).assertIsDisplayed()
    }
}

private fun restorationTestSettingsUiState(smsSignatureEnabled: Boolean): SettingsUiState =
    SettingsUiState(
        isSmsRoleHeld = true,
        isNotificationsGranted = true,
        isContactsGranted = true,
        rootTamperStatus = RootTamperStatus(indicators = emptyList()),
        installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
        distributionFlavor = DistributionFlavor.OFFLINE,
        appVersionLabel = "2.0.0 (20)",
        isSmsSignatureEnabled = smsSignatureEnabled,
        awayModeSettings = AwayModeSettings(isEnabled = false, carrierCostAcknowledged = true),
    )
