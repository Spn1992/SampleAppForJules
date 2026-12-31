package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InboxFilterTab
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN174SettingsRegistryAndSplitSubScreensTest {
    @get:Rule
    val composeRule = createComposeRule()

    private class RecordingLazyListScope : LazyListScope {
        val emittedKeys = mutableListOf<String>()

        override fun item(
            key: Any?,
            contentType: Any?,
            content: @Composable LazyItemScope.() -> Unit,
        ) {
            requireNotNull(key) { "Every settings LazyColumn item must specify a stable key" }
            emittedKeys.add(key.toString())
        }

        override fun items(
            count: Int,
            key: ((index: Int) -> Any)?,
            contentType: (index: Int) -> Any?,
            itemContent: @Composable LazyItemScope.(index: Int) -> Unit,
        ) {
            repeat(count) { index ->
                val resolvedKey = requireNotNull(key?.invoke(index)) { "Every items() entry must specify a key" }
                emittedKeys.add(resolvedKey.toString())
            }
        }
    }

    private fun dummySummaries(): SettingsHubSummaryTexts =
        SettingsHubSummaryTexts(
            appearanceInbox = "System • Medium • Default tab: All • 0 rules",
            messagingSim = "Delivery reports Off • Ask SIM Off • 3 shortcuts",
            notifications = "Alerts On • Quiet hours: Off",
            privacySecurity = "Screen block Off • Incognito Off",
            backupStorage = "OTP cleanup: 24h • Recycle Bin: 30 days",
            advanced = "Database encryption, key rotation, and storage maintenance",
            aboutSupport = "Version 2.0.0 • Privacy policy, FAQ & diagnostics",
            smsSignatures = "Off",
            quickReplies = "3 quick replies",
            autoReply = "Off",
            autoDelete = "OTP: 24h • Promotions: Off",
            smartSorting = "0 rules • 0 folders",
            repeatUnreadAlerts = "Off • No repeat reminders",
            notificationActionButtons = "Reply · Mark as read · Delete",
            quietHours = "Quiet hours: Off",
            perSimNotificationChannels = "Per-SIM channels: Off",
        )

    private fun recordEmittedKeysForSubScreen(
        subScreen: SettingsSubScreen,
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability,
    ): List<String> {
        val scope = RecordingLazyListScope()
        val summaries = dummySummaries()
        when (subScreen) {
            SettingsSubScreen.APPEARANCE_INBOX -> scope.emitAppearanceInbox(uiState, summaries)
            SettingsSubScreen.MESSAGING_SIM -> scope.emitMessagingSim(uiState, summaries)
            SettingsSubScreen.NOTIFICATIONS -> scope.emitNotifications(uiState, summaries)
            SettingsSubScreen.PRIVACY_SECURITY -> scope.emitPrivacySecurity(uiState, callbacks)
            SettingsSubScreen.BACKUP_STORAGE -> scope.emitBackupStorage(summaries, callbacks)
            SettingsSubScreen.ADVANCED_MAINTENANCE -> scope.emitAdvancedMaintenance(uiState)
            SettingsSubScreen.ABOUT_SUPPORT -> scope.emitAboutSupport(uiState)
            else -> Unit
        }
        return scope.emittedKeys
    }

    private fun RecordingLazyListScope.emitAppearanceInbox(
        uiState: SettingsUiState,
        summaries: SettingsHubSummaryTexts,
    ) {
        appearanceInboxSubScreenItems(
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
    }

    private fun RecordingLazyListScope.emitMessagingSim(
        uiState: SettingsUiState,
        summaries: SettingsHubSummaryTexts,
    ) {
        messagingSimSubScreenItems(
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
    }

    private fun RecordingLazyListScope.emitNotifications(
        uiState: SettingsUiState,
        summaries: SettingsHubSummaryTexts,
    ) {
        notificationsSubScreenItems(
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
    }

    private fun RecordingLazyListScope.emitPrivacySecurity(
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability,
    ) {
        privacySecuritySubScreenItems(
            uiState = uiState,
            onRequestContactsPermissionClick = {},
            onOpenContactsAppInfoClick = {},
            onDismissRootWarning = {},
            onToggleWholeAppFlagSecure = {},
            onSelectOtpClipboardAutoClearSeconds = {},
            onOpenAppLockClick = if (callbacks.hasAppLock) ({}) else null,
            onOpenVaultAndRecycleBinClick = if (callbacks.hasVaultAndBin) ({}) else null,
            onOpenSpamAndBlockedClick = if (callbacks.hasSpamAndBlocked) ({}) else null,
            onOpenAppIconDisguiseClick = if (callbacks.hasAppIconDisguise) ({}) else null,
        )
    }

    private fun RecordingLazyListScope.emitBackupStorage(
        summaries: SettingsHubSummaryTexts,
        callbacks: SettingsCallbackAvailability,
    ) {
        backupStorageSubScreenItems(
            summaries = summaries,
            onOpenBackupClick = if (callbacks.hasBackup) ({}) else null,
            onExportSettingsAndRulesClick = if (callbacks.hasSettingsAndRulesTransfer) ({}) else null,
            onImportSettingsAndRulesClick = if (callbacks.hasSettingsAndRulesTransfer) ({}) else null,
            onOpenAutoDelete = {},
        )
    }

    private fun RecordingLazyListScope.emitAdvancedMaintenance(uiState: SettingsUiState) {
        advancedMaintenanceSubScreenItems(
            uiState = uiState,
            onRefreshDatabaseEncryptionStatus = {},
            onRotateWrappingKeyClick = {},
            onRekeySqlCipherDatabaseClick = {},
            onRefreshStorageUsage = {},
            onRunDatabaseIntegrityCheck = {},
            onRunDatabaseVacuum = {},
            onClearCaches = {},
            onClearSelectiveData = {},
            onEraseAllAppData = {},
        )
    }

    private fun RecordingLazyListScope.emitAboutSupport(uiState: SettingsUiState) {
        aboutSupportSubScreenItems(
            uiState = uiState,
            onCopyDiagnosticsClick = {},
            onExportDiagnosticsFileClick = {},
            onShareDiagnosticsClick = {},
        )
    }

    private fun parityTestStates(): List<SettingsUiState> =
        listOf(
            SettingsUiState(
                isSmsRoleHeld = true,
                showRestrictedUnlockGuide = false,
                isContactsGranted = true,
                rootTamperStatus = RootTamperStatus(isRiskDetected = false, indicators = emptyList()),
                isRootWarningDismissed = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            ),
            SettingsUiState(
                isSmsRoleHeld = false,
                showRestrictedUnlockGuide = true,
                isContactsGranted = false,
                rootTamperStatus = RootTamperStatus(isRiskDetected = true, indicators = listOf("su_binary")),
                isRootWarningDismissed = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            ),
        )

    private fun parityCallbackVariants(): List<SettingsCallbackAvailability> =
        listOf(
            SettingsCallbackAvailability(
                hasAppLock = false,
                hasAppIconDisguise = false,
                hasVaultAndBin = false,
                hasSpamAndBlocked = false,
                hasBackup = false,
            ),
            SettingsCallbackAvailability(
                hasAppLock = true,
                hasAppIconDisguise = true,
                hasVaultAndBin = true,
                hasSpamAndBlocked = true,
                hasBackup = true,
                hasSettingsAndRulesTransfer = true,
            ),
            SettingsCallbackAvailability(
                hasAppLock = true,
                hasAppIconDisguise = true,
                hasVaultAndBin = false,
                hasSpamAndBlocked = true,
                hasBackup = true,
            ),
        )

    @Test
    fun registryAndLazyColumnKeys_matchExactlyAcrossAllSubScreensAndStates() {
        val hubSubScreens =
            listOf(
                SettingsSubScreen.APPEARANCE_INBOX,
                SettingsSubScreen.MESSAGING_SIM,
                SettingsSubScreen.NOTIFICATIONS,
                SettingsSubScreen.PRIVACY_SECURITY,
                SettingsSubScreen.BACKUP_STORAGE,
                SettingsSubScreen.ADVANCED_MAINTENANCE,
                SettingsSubScreen.ABOUT_SUPPORT,
            )

        parityTestStates().forEach { state ->
            parityCallbackVariants().forEach { callbacks ->
                hubSubScreens.forEach { subScreen ->
                    val expectedRegistryKeys = settingsSubScreenItemKeys(subScreen, state, callbacks)
                    val emittedLazyKeys = recordEmittedKeysForSubScreen(subScreen, state, callbacks)
                    assertEquals(
                        "LazyColumn keys drifted from SettingsItemRegistry for $subScreen ($callbacks)",
                        expectedRegistryKeys,
                        emittedLazyKeys,
                    )
                }
            }
        }
    }

    @Test
    fun registry_everyRegisteredControlHasUniqueKeysAndMatchesSearch() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val entries = SettingsItemRegistry.entries

        assertEquals(entries.size, entries.map { it.itemKey }.distinct().size)
        assertEquals(entries.size, entries.map { it.searchKey }.distinct().size)
        assertEquals(
            6,
            entries.count { it.hostSubScreen == SettingsSubScreen.APPEARANCE_INBOX },
        )

        val allVisibleState =
            SettingsUiState(
                isSmsRoleHeld = false,
                showRestrictedUnlockGuide = true,
                isContactsGranted = false,
                rootTamperStatus = RootTamperStatus(isRiskDetected = true, indicators = listOf("su_binary")),
                isRootWarningDismissed = false,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )
        val allCallbacks =
            SettingsCallbackAvailability(
                hasAppLock = true,
                hasAppIconDisguise = true,
                hasVaultAndBin = true,
                hasSpamAndBlocked = true,
                hasBackup = true,
                hasSettingsAndRulesTransfer = true,
            )

        entries.forEach { entry ->
            val title = context.getString(entry.titleRes)
            val titleMatches =
                SettingsItemRegistry.matchingEntries(
                    query = title,
                    uiState = allVisibleState,
                    callbacks = allCallbacks,
                    resolveString = context::getString,
                )
            assertTrue(
                "Expected entry ${entry.itemKey} to match its own title '$title'",
                titleMatches.any { it.itemKey == entry.itemKey },
            )

            val firstKeyword =
                entry.keywords
                    .trim()
                    .split(Regex("\\s+"))
                    .first()
            val keywordMatches =
                SettingsItemRegistry.matchingEntries(
                    query = firstKeyword,
                    uiState = allVisibleState,
                    callbacks = allCallbacks,
                    resolveString = context::getString,
                )
            assertTrue(
                "Expected entry ${entry.itemKey} to match keyword '$firstKeyword'",
                keywordMatches.any { it.itemKey == entry.itemKey },
            )
        }
    }

    @Test
    fun search_indexesQuietHoursRepeatPerSimBlocklistAndAskSimSynonyms() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )
        val callbacks =
            SettingsCallbackAvailability(
                hasAppLock = true,
                hasAppIconDisguise = true,
                hasVaultAndBin = true,
                hasSpamAndBlocked = true,
                hasBackup = true,
            )

        expectedSearchSynonymTargets().forEach { (query, expected) ->
            val (expectedItemKey, expectedTargetSubScreen) = expected
            val matches =
                SettingsItemRegistry.matchingEntries(
                    query = query,
                    uiState = state,
                    callbacks = callbacks,
                    resolveString = context::getString,
                )
            val matched = matches.firstOrNull { it.itemKey == expectedItemKey }
            assertTrue(
                "Expected query '$query' to match $expectedItemKey, got ${matches.map { it.itemKey }}",
                matched != null,
            )
            assertEquals(
                "Expected query '$query' target sub-screen to be $expectedTargetSubScreen",
                expectedTargetSubScreen,
                matched?.searchTargetSubScreen,
            )
        }
    }

    private fun expectedSearchSynonymTargets(): Map<String, Pair<String, SettingsSubScreen>> =
        mapOf(
            "quiet" to (SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS to SettingsSubScreen.QUIET_HOURS),
            "dnd" to (SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS to SettingsSubScreen.QUIET_HOURS),
            "mute" to (SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS to SettingsSubScreen.QUIET_HOURS),
            "schedule" to (SettingsItemKeys.NP_DRILLDOWN_QUIET_HOURS to SettingsSubScreen.QUIET_HOURS),
            "repeat" to (SettingsItemKeys.NP_DRILLDOWN_REPEAT_UNREAD_ALERTS to SettingsSubScreen.REPEAT_UNREAD_ALERTS),
            "unread" to (SettingsItemKeys.NP_DRILLDOWN_REPEAT_UNREAD_ALERTS to SettingsSubScreen.REPEAT_UNREAD_ALERTS),
            "reminder" to (SettingsItemKeys.NP_DRILLDOWN_REPEAT_UNREAD_ALERTS to SettingsSubScreen.REPEAT_UNREAD_ALERTS),
            "notification action buttons" to
                (SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS to SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS),
            "action buttons" to
                (SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS to SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS),
            "notification buttons" to
                (SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS to SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS),
            "quick actions" to
                (SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS to SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS),
            "mute duration" to
                (SettingsItemKeys.NP_DRILLDOWN_NOTIFICATION_ACTION_BUTTONS to SettingsSubScreen.NOTIFICATION_ACTION_BUTTONS),
            "per-sim" to
                (SettingsItemKeys.NP_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS to SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS),
            "sim tone" to
                (SettingsItemKeys.NP_DRILLDOWN_PER_SIM_NOTIFICATION_CHANNELS to SettingsSubScreen.PER_SIM_NOTIFICATION_CHANNELS),
            "blocklist" to (SettingsItemKeys.NP_SPAM_AND_BLOCKED to SettingsSubScreen.PRIVACY_SECURITY),
            "quarantine" to (SettingsItemKeys.NP_SPAM_AND_BLOCKED to SettingsSubScreen.PRIVACY_SECURITY),
            "export" to (SettingsItemKeys.NP_SPAM_AND_BLOCKED to SettingsSubScreen.PRIVACY_SECURITY),
            "import" to (SettingsItemKeys.NP_SPAM_AND_BLOCKED to SettingsSubScreen.PRIVACY_SECURITY),
            "keyword" to (SettingsItemKeys.NP_SPAM_AND_BLOCKED to SettingsSubScreen.PRIVACY_SECURITY),
            "regex" to (SettingsItemKeys.NP_SPAM_AND_BLOCKED to SettingsSubScreen.PRIVACY_SECURITY),
            "ask sim" to (SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME to SettingsSubScreen.MESSAGING_SIM),
            "dual sim" to (SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME to SettingsSubScreen.MESSAGING_SIM),
            "sim prompt" to (SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME to SettingsSubScreen.MESSAGING_SIM),
        )

    @Test
    fun search_indexesAppIconDisguiseAndPresetSynonyms() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )
        val callbacks =
            SettingsCallbackAvailability(
                hasAppLock = true,
                hasAppIconDisguise = true,
                hasVaultAndBin = true,
                hasSpamAndBlocked = true,
                hasBackup = true,
            )

        listOf("app icon", "disguise", "launcher", "calculator", "notes", "weather").forEach { query ->
            val matches =
                SettingsItemRegistry.matchingEntries(
                    query = query,
                    uiState = state,
                    callbacks = callbacks,
                    resolveString = context::getString,
                )
            assertTrue(
                "Expected query '$query' to match ${SettingsItemKeys.NP_APP_ICON_DISGUISE}",
                matches.any { it.itemKey == SettingsItemKeys.NP_APP_ICON_DISGUISE },
            )
        }
    }

    @Test
    fun settingsHub_displaysSixCategoriesWithLiveSummariesAndFocusedSubScreens() {
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                themePreference = ThemePreference.SYSTEM,
                chatFontSize = ChatFontSizeOption.NORMAL,
                defaultInboxTab = InboxFilterTab.ALL_MESSAGES,
                smsDeliveryReportsEnabled = false,
                askSimEveryTimeEnabled = true,
                rootTamperStatus = RootTamperStatus(indicators = emptyList()),
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                distributionFlavor = DistributionFlavor.OFFLINE,
                appVersionLabel = "2.4.0",
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        assertSplitHubSummaries()

        // Appearance & Inbox renders appearance/inbox cards + Smart Sorting & Rules
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SWIPE_GESTURES_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DEFAULT_TAB_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsWaveG15TestTags.INBOX_EXPERIENCE_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_SMART_SORTING).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_CARD).assertDoesNotExist()

        // Messaging & SIM renders only carrier, SIM, and messaging automation controls
        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DEFAULT_SMS_ROLE_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DRILLDOWN_AUTO_REPLY).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SWIPE_GESTURES_CARD).assertDoesNotExist()
    }

    private fun assertSplitHubSummaries() {
        val expectedCards =
            listOf(
                Triple(
                    SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX,
                    "Appearance & Inbox",
                    "System • Normal • Default tab: All Messages • 0 rules",
                ),
                Triple(
                    SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING,
                    "Messaging & SIM",
                    "Delivery reports Off • Ask SIM On • 3 shortcuts",
                ),
                Triple(
                    SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS,
                    "Notifications",
                    "Alerts On • Quiet hours: Off",
                ),
                Triple(
                    SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY,
                    "Privacy & Security",
                    "Screen block Off • Incognito Off",
                ),
                Triple(
                    SettingsTestTags.SETTINGS_HUB_CARD_BACKUP_STORAGE,
                    "Backup & Storage",
                    "OTP cleanup: Off • Recycle Bin: 30 days",
                ),
            )
        expectedCards.forEach { (tag, title, summary) ->
            composeRule.scrollToSettingsTag(tag).assertIsDisplayed()
            composeRule.onNodeWithText(title).assertIsDisplayed()
            composeRule.onNodeWithText(summary).assertIsDisplayed()
        }
    }

    @Test
    fun settingsSearch_jumpsDirectlyToAskSimMmsQuietHoursAndBlocklist() {
        var spamClicks = 0
        var iconDisguiseClicks = 0
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                rootTamperStatus = RootTamperStatus(indicators = emptyList()),
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState = state,
                    onBackClick = {},
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenAppIconDisguiseClick = { iconDisguiseClicks++ },
                    onOpenSpamAndBlockedClick = { spamClicks++ },
                )
            }
        }

        // Ask which SIM & MMS auto-download scroll straight to their cards
        assertSearchOpensTag("ask sim", "ask_sim_every_time", SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_CARD)
        composeRule.navigateBackSettingsSubScreen()
        assertSearchOpensTag("mms auto download", "mms_auto_download", SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD)

        // Notification child sub-screens open directly from granular search results
        composeRule.navigateBackSettingsSubScreen()
        assertSearchOpensTag("quiet", "quiet_hours", SettingsTestTags.SETTINGS_QUIET_HOURS_SECTION)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD).assertDoesNotExist()
        composeRule.navigateBackSettingsSubScreen()
        assertSearchOpensTag("repeat", "repeat_unread_alerts", SettingsTestTags.repeatUnreadIntervalOption(0))
        composeRule.navigateBackSettingsSubScreen()
        assertSearchOpensTag("mute duration", "notification_action_buttons", SettingsTestTags.SETTINGS_NOTIFICATION_ACTIONS_SECTION)
        composeRule.navigateBackSettingsSubScreen()
        assertSearchOpensTag(
            "per-sim",
            "per_sim_notification_channels",
            SettingsTestTags.SETTINGS_PER_SIM_NOTIFICATION_CHANNELS_SWITCH,
        )

        // Blocklist synonym triggers Spam & Blocked direct action
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("blocklist")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("spam_and_blocked")).performClick()
        composeRule.waitForIdle()
        assertEquals(1, spamClicks)

        // Disguise / preset queries trigger App Icon Disguise direct action
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("calculator")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("app_icon_disguise")).performClick()
        composeRule.waitForIdle()
        assertEquals(1, iconDisguiseClicks)
    }

    private fun assertSearchOpensTag(
        query: String,
        searchKey: String,
        expectedTag: String,
    ) {
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput(query)
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem(searchKey)).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(expectedTag).assertIsDisplayed()
    }

    @Test
    fun stealthEntry_excludesVaultFromRegistryKeysAndSearchResults() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val state =
            SettingsUiState(
                isSmsRoleHeld = true,
                isNotificationsGranted = true,
                isContactsGranted = true,
                installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
            )
        val stealthCallbacks =
            SettingsCallbackAvailability(
                hasAppLock = true,
                hasVaultAndBin = false,
                hasSpamAndBlocked = true,
                hasBackup = true,
            )

        val keys =
            settingsSubScreenItemKeys(
                subScreen = SettingsSubScreen.PRIVACY_SECURITY,
                uiState = state,
                callbacks = stealthCallbacks,
            )
        assertFalse(SettingsItemKeys.NP_VAULT_BIN in keys)

        val vaultMatches =
            SettingsItemRegistry.matchingEntries(
                query = "vault",
                uiState = state,
                callbacks = stealthCallbacks,
                resolveString = context::getString,
            )
        assertTrue(vaultMatches.none { it.itemKey == SettingsItemKeys.NP_VAULT_BIN })
    }
}
