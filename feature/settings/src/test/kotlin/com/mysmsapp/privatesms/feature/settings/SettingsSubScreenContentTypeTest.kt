package com.mysmsapp.privatesms.feature.settings

import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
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
        assertEquals(SettingsListContentType.SECTION_HEADER, byKey[SettingsSectionGroup.ALERTS_CHANNELS.headerKey])
        assertEquals(SettingsListContentType.SECTION_HEADER, byKey[SettingsSectionGroup.PROMOTIONAL_CONTROLS.headerKey])
        assertEquals(SettingsListContentType.SECTION_HEADER, byKey[SettingsSectionGroup.VAULT_SPAM_ACCESS.headerKey])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_DRILLDOWN_PROMO_OPT_OUTS])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.BS_DRILLDOWN_AUTO_DELETE])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_APP_LOCK])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_VAULT_BIN])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.NP_SPAM_AND_BLOCKED])
        assertEquals(SettingsListContentType.DRILL_DOWN_CARD, byKey[SettingsItemKeys.BS_BACKUP_RESTORE])
        assertEquals(SettingsListContentType.TOGGLE_SETTING_CARD, byKey[SettingsItemKeys.NP_FLAG_SECURE])
        assertEquals(
            SettingsListContentType.NOTIFICATION_PREVIEW_PRIVACY_CARD,
            byKey[SettingsItemKeys.NP_NOTIFICATION_PREVIEW_PRIVACY],
        )
        assertEquals(SettingsListContentType.DANGER_ZONE_CARD, byKey[SettingsItemKeys.ADVANCED_DANGER_ZONE])
    }

    @Test
    fun smartSortingSubScreen_emitsStableKeysAndDistinctRowContentTypes() {
        val scope = RecordingLazyListScope()
        scope.smartSortingRulesSubScreenItems(
            savedMoveRules =
                listOf(
                    SavedMoveRuleSummary(
                        ruleId = "move_1",
                        sender = "ACME",
                        scope = RuleScope.SIMILAR_MESSAGES,
                        destinationCategory = SmsCategory.PERSONAL,
                        customFolderName = null,
                    ),
                ),
            savedKeywordRules =
                listOf(
                    SavedKeywordRuleSummary(
                        ruleId = "kw_1",
                        keyword = "invoice",
                        matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                        destinationCategory = SmsCategory.TRANSACTIONS,
                        isEnabled = true,
                    ),
                ),
            customFolders = listOf(CustomFolderSummary(folderId = "folder_1", displayName = "Receipts")),
            onToggleKeywordRuleEnabled = { _, _ -> },
            onMoveCustomFolder = { _, _ -> },
            onEditMoveRule = {},
            onRequestDeleteMoveRule = {},
            onEditKeywordRule = {},
            onRequestDeleteKeywordRule = {},
            onOpenCreateKeywordRule = {},
            onEditFolder = {},
            onRequestDeleteFolder = {},
            onOpenCreateFolder = {},
            onResortAllMessages = {},
        )

        assertAllSettingsContentTypes(scope)
        val keys = scope.slots.map { it.key }
        assertEquals("Expected all virtualized keys to be unique", keys.size, keys.toSet().size)
        val byKey = scope.slots.associate { it.key to it.contentType }
        assertEquals(SettingsListContentType.SMART_SORTING_HEADER, byKey["smart_sorting_header"])
        assertEquals(SettingsListContentType.SMART_SORTING_MOVE_RULE_ROW, byKey["smart_sorting_move_rule_move_1"])
        assertEquals(SettingsListContentType.SMART_SORTING_KEYWORD_RULE_ROW, byKey["smart_sorting_keyword_rule_kw_1"])
        assertEquals(SettingsListContentType.SMART_SORTING_CUSTOM_FOLDER_ROW, byKey["smart_sorting_folder_folder_1"])
        assertEquals(SettingsListContentType.SMART_SORTING_FOOTER, byKey["smart_sorting_footer"])
    }

    @Test
    fun promoOptOutsSubScreen_emitsStableKeysWithBlankFallbackAndRowContentTypes() {
        val scope = RecordingLazyListScope()
        scope.promoOptOutsSubScreenItems(
            records =
                listOf(
                    PromoOptOutRecord(
                        normalizedSenderKey = "sender_1",
                        rawSender = "ACME-PROMO",
                        mode = PromoOptOutMode.LOCAL_PROMO_MUTE,
                        optedOutAtEpochMillis = 1_700_000_000_000L,
                    ),
                    PromoOptOutRecord(
                        normalizedSenderKey = "",
                        rawSender = "BlankKeySender",
                        mode = PromoOptOutMode.STOP_SMS_SENT,
                        optedOutAtEpochMillis = 1_700_000_000_000L,
                    ),
                ),
            errorMessage = null,
            onReenableSender = {},
        )

        assertAllSettingsContentTypes(scope)
        val keys = scope.slots.map { it.key }
        assertEquals("Expected all virtualized keys to be unique", keys.size, keys.toSet().size)
        val byKey = scope.slots.associate { it.key to it.contentType }
        assertEquals(SettingsListContentType.PROMO_OPT_OUT_HEADER, byKey["promo_opt_outs_header"])
        assertEquals(SettingsListContentType.PROMO_OPT_OUT_ROW, byKey["promo_opt_out_sender_1"])
        assertEquals(SettingsListContentType.PROMO_OPT_OUT_ROW, byKey["promo_opt_out_blank_1"])
    }
}
