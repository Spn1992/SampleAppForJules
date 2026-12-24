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
            appearanceInbox = "System • Medium • Default tab: All",
            messagingSim = "Delivery reports Off • Ask SIM Off • 3 shortcuts",
            notificationsPrivacy = "Notifications On • Screen block Off",
            backupStorage = "OTP cleanup: 24h • 0 rules",
            advanced = "Database encryption, key rotation, and storage maintenance",
            aboutSupport = "Version 2.0.0 • Privacy policy, FAQ & diagnostics",
            smsSignatures = "Off",
            quickReplies = "3 quick replies",
            autoReply = "Off",
            autoDelete = "OTP: 24h • Promotions: Off",
            smartSorting = "0 rules • 0 folders",
        )

    private fun recordEmittedKeysForSubScreen(
        subScreen: SettingsSubScreen,
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability,
    ): List<String> {
        val scope = RecordingLazyListScope()
        val summaries = dummySummaries()
        when (subScreen) {
            SettingsSubScreen.APPEARANCE_INBOX -> scope.emitAppearanceInbox(uiState)
            SettingsSubScreen.MESSAGING_SIM -> scope.emitMessagingSim(uiState, summaries)
            SettingsSubScreen.NOTIFICATIONS_PRIVACY -> scope.emitNotificationsPrivacy(uiState, callbacks)
            SettingsSubScreen.BACKUP_STORAGE -> scope.emitBackupStorage(summaries, callbacks)
            SettingsSubScreen.ADVANCED_MAINTENANCE -> scope.emitAdvancedMaintenance(uiState)
            SettingsSubScreen.ABOUT_SUPPORT -> scope.emitAboutSupport(uiState)
            else -> Unit
        }
        return scope.emittedKeys
    }

    private fun RecordingLazyListScope.emitAppearanceInbox(uiState: SettingsUiState) {
        appearanceInboxSubScreenItems(
            uiState = uiState,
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

    private fun RecordingLazyListScope.emitNotificationsPrivacy(
        uiState: SettingsUiState,
        callbacks: SettingsCallbackAvailability,
    ) {
        notificationsPrivacySubScreenItems(
            uiState = uiState,
            onOpenAppNotificationSettings = {},
            onOpenChannelSettings = {},
            onToggleHideNotificationPreviews = {},
            onSelectOemSkin = {},
            onOpenBatteryOptimizationSettingsClick = {},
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
            onOpenAutoDelete = {},
            onOpenSmartSorting = {},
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
                SettingsSubScreen.NOTIFICATIONS_PRIVACY,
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
            4,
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

        val expectedMatches =
            mapOf(
                "quiet" to SettingsItemKeys.NP_NOTIFICATIONS,
                "dnd" to SettingsItemKeys.NP_NOTIFICATIONS,
                "mute" to SettingsItemKeys.NP_NOTIFICATIONS,
                "schedule" to SettingsItemKeys.NP_NOTIFICATIONS,
                "repeat" to SettingsItemKeys.NP_NOTIFICATIONS,
                "unread" to SettingsItemKeys.NP_NOTIFICATIONS,
                "reminder" to SettingsItemKeys.NP_NOTIFICATIONS,
                "notification action buttons" to SettingsItemKeys.NP_NOTIFICATIONS,
                "notification buttons" to SettingsItemKeys.NP_NOTIFICATIONS,
                "quick actions" to SettingsItemKeys.NP_NOTIFICATIONS,
                "mute duration" to SettingsItemKeys.NP_NOTIFICATIONS,
                "per-sim" to SettingsItemKeys.NP_NOTIFICATIONS,
                "sim tone" to SettingsItemKeys.NP_NOTIFICATIONS,
                "blocklist" to SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                "quarantine" to SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                "export" to SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                "import" to SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                "keyword" to SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                "regex" to SettingsItemKeys.NP_SPAM_AND_BLOCKED,
                "ask sim" to SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME,
                "dual sim" to SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME,
                "sim prompt" to SettingsItemKeys.MSG_ASK_SIM_EVERY_TIME,
            )

        expectedMatches.forEach { (query, expectedItemKey) ->
            val matches =
                SettingsItemRegistry.matchingEntries(
                    query = query,
                    uiState = state,
                    callbacks = callbacks,
                    resolveString = context::getString,
                )
            assertTrue(
                "Expected query '$query' to match $expectedItemKey, got ${matches.map { it.itemKey }}",
                matches.any { it.itemKey == expectedItemKey },
            )
        }
    }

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

        // Hub displays Appearance & Inbox and Messaging & SIM as distinct categories with live summaries
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX).assertIsDisplayed()
        composeRule.onNodeWithText("Appearance & Inbox").assertIsDisplayed()
        composeRule.onNodeWithText("System • Normal • Default tab: All Messages").assertIsDisplayed()

        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING).assertIsDisplayed()
        composeRule.onNodeWithText("Messaging & SIM").assertIsDisplayed()
        composeRule.onNodeWithText("Delivery reports Off • Ask SIM On • 3 shortcuts").assertIsDisplayed()

        // Appearance & Inbox renders only the 4 appearance/inbox cards
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_APPEARANCE_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SWIPE_GESTURES_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_DEFAULT_TAB_CARD).assertIsDisplayed()
        composeRule.scrollToSettingsTag(SettingsWaveG15TestTags.INBOX_EXPERIENCE_CARD).assertIsDisplayed()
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

        // Ask which SIM before sending scrolls straight to the card with zero index offset
        composeRule.scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("ask sim")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("ask_sim_every_time")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_ASK_SIM_EVERY_TIME_CARD).assertIsDisplayed()

        // MMS auto-download (below Ask SIM) also scrolls straight to the exact card
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("mms auto download")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("mms_auto_download")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_CARD).assertIsDisplayed()

        // Quiet Hours synonym jumps straight to Notifications card
        composeRule.navigateBackSettingsSubScreen()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT).performTextInput("quiet")
        composeRule.scrollToSettingsTag(SettingsTestTags.searchResultItem("notifications")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_NOTIFICATIONS_CARD).assertIsDisplayed()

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
                subScreen = SettingsSubScreen.NOTIFICATIONS_PRIVACY,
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
