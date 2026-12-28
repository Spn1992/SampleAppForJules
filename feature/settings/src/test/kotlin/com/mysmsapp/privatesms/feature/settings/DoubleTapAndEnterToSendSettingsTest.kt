package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ConversationDoubleTapAction
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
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
class DoubleTapAndEnterToSendSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun `preferences store defaults double-tap to OFF, enter-to-send to false, and preserves persisted updates`() =
        runTest {
            val dao = FakeExperienceMetadataDao()
            val store = SettingsExperiencePreferencesStore(dao)

            val defaults = store.observePreferences().first()
            assertEquals(ConversationDoubleTapAction.OFF, defaults.doubleTapMessageAction)
            assertFalse(defaults.enterKeySendsMessage)

            store.setDoubleTapMessageAction(ConversationDoubleTapAction.STAR, nowMillis = 50L)
            assertEquals(ConversationDoubleTapAction.STAR, store.observePreferences().first().doubleTapMessageAction)

            store.setDoubleTapMessageAction(ConversationDoubleTapAction.QUICK_REACT, nowMillis = 100L)
            store.setEnterKeySendsMessage(true, nowMillis = 200L)
            val updated = store.observePreferences().first()
            assertEquals(ConversationDoubleTapAction.QUICK_REACT, updated.doubleTapMessageAction)
            assertTrue(updated.enterKeySendsMessage)

            // Invalid persisted value falls back to DEFAULT (OFF).
            dao.upsertValue(
                key = SettingsExperiencePreferencesStore.KEY_CONVERSATION_DOUBLE_TAP_ACTION,
                value = "CORRUPT",
                nowMillis = 300L,
            )
            val fallback = store.observePreferences().first()
            assertEquals(ConversationDoubleTapAction.OFF, fallback.doubleTapMessageAction)
        }

    @Test
    fun `settings registry search routes double-tap to Conversation Gestures and enter-to-send to its entry`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val uiState = sampleUiState()
        val availability = SettingsCallbackAvailability()

        val doubleTapMatches =
            SettingsItemRegistry.matchingEntries(
                query = "double tap",
                uiState = uiState,
                callbacks = availability,
                resolveString = { context.getString(it) },
            )
        assertTrue(doubleTapMatches.any { it.itemKey == SettingsItemKeys.MSG_CONVERSATION_GESTURES })
        assertFalse(doubleTapMatches.any { it.itemKey == SettingsItemKeys.MSG_SWIPE_GESTURES })

        val enterMatches =
            SettingsItemRegistry.matchingEntries(
                query = "enter",
                uiState = uiState,
                callbacks = availability,
                resolveString = { context.getString(it) },
            )
        assertTrue(enterMatches.any { it.itemKey == SettingsItemKeys.MSG_ENTER_KEY_SENDS })
    }

    @Test
    fun `appearance sub-screen renders dedicated conversation gestures card with carrier SMS note`() {
        var selectedAction: ConversationDoubleTapAction? = null
        composeRule.setContent {
            MySmsTheme {
                LazyColumn(modifier = Modifier.testTag("appearance_list")) {
                    appearanceInboxSubScreenItems(
                        uiState = sampleUiState(doubleTapMessageAction = ConversationDoubleTapAction.STAR),
                        summaries = sampleHubSummaries(),
                        showDynamicColorToggle = false,
                        onSelectThemePreference = {},
                        onSelectChatFontSize = {},
                        onToggleDynamicColor = {},
                        onSelectLeftSwipeOption = {},
                        onSelectRightSwipeOption = {},
                        onSelectDoubleTapMessageAction = { selectedAction = it },
                        onSelectDefaultInboxTab = {},
                        onSelectInboxPreviewLineDensity = {},
                        onToggleShowIphoneReactionsAsEmoji = {},
                        onToggleUnansweredNudges = {},
                        onOpenSmartSorting = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("appearance_list").performScrollToKey(SettingsItemKeys.MSG_SWIPE_GESTURES)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SWIPE_GESTURES_CARD).assertIsDisplayed()

        composeRule.onNodeWithTag("appearance_list").performScrollToKey(SettingsItemKeys.MSG_CONVERSATION_GESTURES)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CONVERSATION_GESTURES_CARD).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_DOUBLE_TAP_QUICK_REACT_NOTE).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.doubleTapMessageActionOption(ConversationDoubleTapAction.STAR))
            .assertIsDisplayed()
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsTestTags.doubleTapMessageActionOption(ConversationDoubleTapAction.REPLY))
            .performClick()
        assertEquals(ConversationDoubleTapAction.REPLY, selectedAction)
    }

    @Test
    fun `messaging sub-screen renders enter-to-send toggle card and dispatches toggle`() {
        var toggledValue: Boolean? = null
        composeRule.setContent {
            MySmsTheme {
                LazyColumn(modifier = Modifier.testTag("messaging_list")) {
                    messagingSimSubScreenItems(
                        uiState = sampleUiState(enterKeySendsMessage = false),
                        summaries = sampleHubSummaries(),
                        onRestoreDefaultSmsClick = {},
                        onToggleOemGuide = {},
                        onSelectOemSkin = {},
                        onOpenAppInfoClick = {},
                        onRetryRolePromptClick = {},
                        onToggleSmsDeliveryReports = {},
                        onToggleSimpleCharacters = {},
                        onToggleEnterKeySendsMessage = { toggledValue = it },
                        onSelectLongSmsToMmsMode = {},
                        onSelectLongSmsToMmsCustomThreshold = {},
                        onSelectSmsSendDelay = {},
                        onToggleAutoDownloadMms = {},
                        onToggleAutoDownloadMmsWhenRoaming = {},
                        onToggleGroupMmsDefault = {},
                        onOpenSmsSignatures = {},
                        onOpenQuickReplies = {},
                        onOpenAutoReply = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag("messaging_list").performScrollToKey(SettingsItemKeys.MSG_ENTER_KEY_SENDS)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_ENTER_KEY_SENDS_CARD).assertIsDisplayed()
        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_ENTER_KEY_SENDS_SWITCH)
            .assertIsOff()
            .performClick()
        assertEquals(true, toggledValue)
    }

    @Test
    fun `enter-to-send card reflects enabled switch state`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsEnterKeySendsCard(
                    enabled = true,
                    onToggleEnabled = {},
                )
            }
        }
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_ENTER_KEY_SENDS_SWITCH).assertIsOn()
    }
}

private fun sampleUiState(
    doubleTapMessageAction: ConversationDoubleTapAction = ConversationDoubleTapAction.DEFAULT,
    enterKeySendsMessage: Boolean = false,
): SettingsUiState =
    SettingsUiState(
        installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
        doubleTapMessageAction = doubleTapMessageAction,
        enterKeySendsMessage = enterKeySendsMessage,
    )

private fun sampleHubSummaries(): SettingsHubSummaryTexts =
    SettingsHubSummaryTexts(
        appearanceInbox = "System",
        messagingSim = "Off",
        notifications = "On",
        privacySecurity = "Vault",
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

private class FakeExperienceMetadataDao : AppMetadataDao {
    private val store = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override suspend fun upsert(entity: AppMetadataEntity) {
        store.value = store.value + (entity.metadataKey to entity)
    }

    override suspend fun getByKey(key: String): AppMetadataEntity? = store.value[key]

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = store.map { it[key] }

    override suspend fun getByKeys(keys: List<String>): List<AppMetadataEntity> = keys.mapNotNull { store.value[it] }

    override fun observeByKeys(keys: List<String>): Flow<List<AppMetadataEntity>> = store.map { map -> keys.mapNotNull { map[it] } }

    override suspend fun deleteByKey(key: String) {
        store.value = store.value - key
    }
}
