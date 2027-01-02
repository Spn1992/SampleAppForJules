package com.mysmsapp.privatesms.feature.settings

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SettingsSplitCardsAndProgressUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun testInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

    private fun sampleNotificationsUiState(mode: NotificationPreviewPrivacyMode): SettingsUiState =
        SettingsUiState(
            installSource = testInstallSource(),
            isNotificationsGranted = true,
            notificationChannels =
                listOf(
                    NotificationChannelStatus(NotificationChannelStatusReader.CHANNEL_OTP, "OTP", "Enabled"),
                    NotificationChannelStatus(NotificationChannelStatusReader.CHANNEL_PERSONAL, "Personal", "Enabled"),
                ),
            notificationPreviewPrivacyMode = mode,
        )

    @Test
    fun notificationsSubScreen_usesSingleSystemButtonAndStandalonePreviewPrivacyCard() {
        var systemSettingsClicks = 0
        var clickedChannelId: String? = null
        var selectedMode = NotificationPreviewPrivacyMode.DEFAULT

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = sampleNotificationsUiState(selectedMode),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppNotificationSettings = { systemSettingsClicks++ },
                    onOpenChannelSettings = { clickedChannelId = it },
                    onSelectNotificationPreviewPrivacyMode = { selectedMode = it },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD).assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_SYSTEM_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(1, systemSettingsClicks)

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_ALL_CHANNELS_BUTTON).assertDoesNotExist()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.notificationChannelRow(NotificationChannelStatusReader.CHANNEL_OTP))
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(NotificationChannelStatusReader.CHANNEL_OTP, clickedChannelId)

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_CARD).assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(
                SettingsTestTags.notificationPreviewPrivacyModeOption(NotificationPreviewPrivacyMode.HIDE_OTP_CODES),
            ).performClick()
        assertEquals(NotificationPreviewPrivacyMode.HIDE_OTP_CODES, selectedMode)
    }

    @Test
    fun advancedMaintenanceSubScreen_splitsDataManagementSubsectionsAndDangerZoneCard() {
        var eraseConfirmed = false
        val uiState =
            SettingsUiState(
                installSource = testInstallSource(),
                storageBreakdown =
                    LocalStorageBreakdown(
                        databaseBytes = 1_048_576L,
                        vaultAttachmentsBytes = 2_048L,
                        cacheBytes = 512L,
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = uiState,
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onEraseAllAppData = { eraseConfirmed = true },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_ADVANCED)

        composeRule
            .scrollToSettingsTag(SettingsWaveU2TestTags.DATA_MANAGEMENT_CARD)
            .assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(SettingsWaveU2TestTags.DB_HEALTH_HEADER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .scrollToSettingsTag(SettingsWaveU2TestTags.ROUTINE_CLEANUP_HEADER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        composeRule
            .scrollToSettingsTag(SettingsWaveU2TestTags.DANGER_ZONE_CARD)
            .assertIsDisplayed()
        composeRule
            .scrollToSettingsTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON)
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_DIALOG)
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_CONFIRM_BUTTON)
            .performClick()
        composeRule.waitForIdle()

        assertTrue(eraseConfirmed)
    }

    private fun assertInlineProgressWithPoliteStatus(
        progressTag: String,
        statusTag: String,
        expectedDescription: String,
    ) {
        composeRule
            .onNodeWithTag(progressTag)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ContentDescription, listOf(expectedDescription)))
        composeRule
            .onNodeWithTag(statusTag)
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun dataManagementAndEncryptionCards_showInlineProgressIndicatorWithLiveRegionWhileRunning() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDataManagementCard(
                        storageBreakdown = LocalStorageBreakdown(),
                        maintenanceResult =
                            DbMaintenanceResult(
                                status = DbMaintenanceStatus.RUNNING,
                                message = "Running integrity check…",
                            ),
                        onRefreshStorage = {},
                        onRunIntegrityCheck = {},
                        onRunVacuum = {},
                        onClearCaches = {},
                        onSelectiveClear = {},
                    )
                    SettingsDatabaseEncryptionCard(
                        encryptionState =
                            DatabaseEncryptionUiState(
                                operationStatus = DatabaseKeyOperationStatus.REKEYING_DATABASE,
                                operationMessage = "Re-keying database…",
                            ),
                        onRefreshStatus = {},
                        onRotateWrappingKeyClick = {},
                        onRekeyDatabaseClick = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        assertInlineProgressWithPoliteStatus(
            progressTag = SettingsWaveU2TestTags.DB_MAINTENANCE_PROGRESS_INDICATOR,
            statusTag = SettingsWaveU2TestTags.DB_MAINTENANCE_STATUS,
            expectedDescription = "Running integrity check…",
        )
        assertInlineProgressWithPoliteStatus(
            progressTag = SettingsWaveAj1TestTags.DB_ENCRYPTION_PROGRESS_INDICATOR,
            statusTag = SettingsWaveAj1TestTags.DB_ENCRYPTION_OPERATION_FEEDBACK,
            expectedDescription = "Re-keying database…",
        )
    }

    @Test
    fun splitCards_renderAt200PercentFontScaleWith48dpTargets() {
        composeRule.setContent {
            val scaledDensity = Density(density = LocalDensity.current.density, fontScale = 2.0f)
            CompositionLocalProvider(LocalDensity provides scaledDensity) {
                MySmsTheme {
                    Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                        SettingsNotificationsCard(
                            isNotificationsGranted = true,
                            channels =
                                listOf(
                                    NotificationChannelStatus(
                                        channelId = NotificationChannelStatusReader.CHANNEL_OTP,
                                        title = "OTP",
                                        statusLabel = "Enabled",
                                    ),
                                ),
                            onOpenAppNotificationSettings = {},
                            onOpenChannelSettings = {},
                        )
                        SettingsNotificationPreviewPrivacyCard(
                            selectedMode = NotificationPreviewPrivacyMode.DEFAULT,
                            onSelectMode = {},
                        )
                        SettingsDangerZoneCard(onEraseAllAppData = {})
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_SYSTEM_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATION_PREVIEW_PRIVACY_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsWaveU2TestTags.ERASE_ALL_DATA_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
    }
}
