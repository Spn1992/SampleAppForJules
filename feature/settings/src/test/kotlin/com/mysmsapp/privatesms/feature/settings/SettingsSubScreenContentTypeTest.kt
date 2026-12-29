package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSubScreenContentTypeTest {
    private data class RecordedSlot(
        val key: Any?,
        val contentType: Any?,
    )

    private class RecordingLazyListScope : LazyListScope {
        val slots = mutableListOf<RecordedSlot>()

        override fun item(
            key: Any?,
            contentType: Any?,
            content: @Composable LazyItemScope.() -> Unit,
        ) {
            slots.add(RecordedSlot(key = key, contentType = contentType))
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { index ->
                slots.add(
                    RecordedSlot(
                        key = key?.invoke(index),
                        contentType = contentType(index),
                    ),
                )
            }
        }
    }

    private fun dummySummaries(): SettingsHubSummaryTexts =
        SettingsHubSummaryTexts(
            appearanceInbox = "System · 0 rules",
            messagingSim = "Off",
            notifications = "On",
            privacySecurity = "Vault, Spam & Access",
            backupStorage = "24h",
            advanced = "Encrypted",
            aboutSupport = "v2.0",
            smsSignatures = "Off",
            quickReplies = "3",
            autoReply = "Off",
            autoDelete = "24h",
            smartSorting = "0",
            repeatUnreadAlerts = "Off",
            notificationActionButtons = "Reply",
            quietHours = "Off",
            perSimNotificationChannels = "Off",
        )

    private fun sampleUiState(): SettingsUiState =
        SettingsUiState(
            isSmsRoleHeld = false,
            showRestrictedUnlockGuide = true,
            isContactsGranted = false,
            rootTamperStatus = RootTamperStatus(isRiskDetected = true, indicators = listOf("su")),
            isRootWarningDismissed = false,
            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
        )

    private fun assertAllSettingsContentTypes(scope: RecordingLazyListScope) {
        assertTrue("Expected slots to be emitted", scope.slots.isNotEmpty())
        scope.slots.forEach { slot ->
            assertNotNull("Expected non-null contentType for key=${slot.key}", slot.contentType)
            assertTrue(
                "Expected SettingsListContentType for key=${slot.key}, got ${slot.contentType}",
                slot.contentType is SettingsListContentType,
            )
        }
    }

    @Test
    fun appearanceAndMessagingSubScreens_emitNonNullLayoutMatchedContentTypes() {
        val uiState = sampleUiState()
        val summaries = dummySummaries()
        val scope = RecordingLazyListScope()
        scope.appearanceInboxSubScreenItems(
            uiState = uiState,
            summaries = summaries,
            showDynamicColorToggle = true,
            onSelectThemePreference = {},
            onSelectChatFontSize = {},
            onToggleDynamicColor = {},
            onSelectLeftSwipeOption = {},
            onSelectRightSwipeOption = {},
            onSelectDefaultInboxTab = {},
            onSelectInboxPreviewLineDensity = {},
            onToggleShowIphoneReactionsAsEmoji = {},
            onToggleUnansweredNudges = {},
            onOpenSmartSorting = {},
        )
        scope.messagingSimSubScreenItems(
            uiState = uiState,
            summaries = summaries,
            onRestoreDefaultSmsClick = {},
            onToggleOemGuide = {},
            onSelectOemSkin = {},
            onOpenAppInfoClick = {},
            onRetryRolePromptClick = {},
            onToggleSmsDeliveryReports = {},
            onToggleSimpleCharacters = {},
            onSelectLongSmsToMmsMode = {},
            onSelectLongSmsToMmsCustomThreshold = {},
            onSelectSmsSendDelay = {},
            onToggleAskSimEveryTime = {},
            onToggleAutoDownloadMms = {},
            onToggleAutoDownloadMmsWhenRoaming = {},
            onToggleGroupMmsDefault = {},
            onOpenSmsSignatures = {},
            onOpenQuickReplies = {},
            onOpenAutoReply = {},
        )
        assertAllSettingsContentTypes(scope)
        val byKey = scope.slots.associate { it.key to it.contentType }
        assertEquals(SettingsListContentType.SECTION_HEADER, byKey[SettingsSectionGroup.APPEARANCE.headerKey])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.BS_DRILLDOWN_SMART_SORTING])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.MSG_DRILLDOWN_SMS_SIGNATURES])
        assertEquals(SettingsListContentType.TOGGLE_SETTING_CARD, byKey[SettingsItemKeys.MSG_DELIVERY_REPORTS])
    }

    @Test
    fun notificationsPrivacyBackupAdvancedAndAboutSubScreens_emitNonNullLayoutMatchedContentTypes() {
        val uiState = sampleUiState()
        val summaries = dummySummaries()
        val scope = RecordingLazyListScope()
        scope.notificationsSubScreenItems(
            uiState = uiState,
            summaries = summaries,
            onOpenAppNotificationSettings = {},
            onOpenChannelSettings = {},
            onToggleHideNotificationPreviews = {},
            onOpenRepeatUnreadAlerts = {},
            onOpenNotificationActionButtons = {},
            onOpenQuietHours = {},
            onOpenPerSimNotificationChannels = {},
            onSelectOemSkin = {},
            onOpenBatteryOptimizationSettingsClick = {},
        )
        scope.privacySecuritySubScreenItems(
            uiState = uiState,
            onRequestContactsPermissionClick = {},
            onOpenContactsAppInfoClick = {},
            onDismissRootWarning = {},
            onToggleWholeAppFlagSecure = {},
            onToggleIncognitoKeyboard = {},
            onSelectOtpClipboardAutoClearSeconds = {},
            onOpenAppLockClick = {},
            onOpenVaultAndRecycleBinClick = {},
            onOpenSpamAndBlockedClick = {},
            onOpenAppIconDisguiseClick = {},
        )
        scope.backupStorageSubScreenItems(summaries, {}, {})
        scope.advancedMaintenanceSubScreenItems(uiState, {}, {}, {}, {}, {}, {}, {}, {}, {})
        scope.aboutSupportSubScreenItems(uiState, {}, {}, {})

        assertAllSettingsContentTypes(scope)
        val byKey = scope.slots.associate { it.key to it.contentType }
        assertEquals(
            SettingsListContentType.SECTION_HEADER,
            byKey[SettingsSectionGroup.ALERTS_CHANNELS.headerKey],
        )
        assertEquals(
            SettingsListContentType.SECTION_HEADER,
            byKey[SettingsSectionGroup.PROMOTIONAL_CONTROLS.headerKey],
        )
        assertEquals(
            SettingsListContentType.SECTION_HEADER,
            byKey[SettingsSectionGroup.VAULT_SPAM_ACCESS.headerKey],
        )
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_DRILLDOWN_PROMO_OPT_OUTS])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.BS_DRILLDOWN_AUTO_DELETE])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_APP_LOCK])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_VAULT_BIN])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_SPAM_AND_BLOCKED])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.BS_BACKUP_RESTORE])
        assertEquals(SettingsListContentType.TOGGLE_SETTING_CARD, byKey[SettingsItemKeys.NP_FLAG_SECURE])
    }
}
