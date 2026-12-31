package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortMode
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveG15InboxPreferencesSettingsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `InboxPreferencesStore returns defaults when AppMetadataDao is empty`() =
        runTest(testDispatcher) {
            val dao = InMemoryAppMetadataDao()
            val store = InboxPreferencesStore(dao)

            val observed = store.observePreferences().first()
            val fetched = store.getPreferences()

            assertTrue(observed.showIphoneReactionsAsEmoji)
            assertTrue(observed.unansweredNudgesEnabled)
            assertEquals(InboxPreviewLineDensityOption.BALANCED, observed.inboxPreviewLineDensity)
            assertEquals(InboxSortMode.NEWEST_FIRST, observed.inboxSortMode)
            assertFalse(observed.keepArchivedChatsArchived)
            assertEquals(observed, fetched)
        }

    @Test
    fun `InboxPreferencesStore loads persisted values and matches inbox parsing edge cases`() =
        runTest(testDispatcher) {
            val dao = InMemoryAppMetadataDao()
            val store = InboxPreferencesStore(dao)

            dao.upsertValue(InboxPreferencesStore.KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI, " off ", nowMillis = 100L)
            dao.upsertValue(InboxPreferencesStore.KEY_UNANSWERED_NUDGES_ENABLED, "0", nowMillis = 100L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_PREVIEW_LINES, "1", nowMillis = 100L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_SORT_MODE, "unread_first", nowMillis = 100L)
            dao.upsertValue(InboxPreferencesStore.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED, " TRUE ", nowMillis = 100L)

            var prefs = store.observePreferences().first()
            assertFalse(prefs.showIphoneReactionsAsEmoji)
            assertFalse(prefs.unansweredNudgesEnabled)
            assertEquals(InboxPreviewLineDensityOption.COMPACT, prefs.inboxPreviewLineDensity)
            assertEquals(InboxSortMode.UNREAD_FIRST, prefs.inboxSortMode)
            assertTrue(prefs.keepArchivedChatsArchived)

            dao.upsertValue(InboxPreferencesStore.KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI, "no", nowMillis = 200L)
            dao.upsertValue(InboxPreferencesStore.KEY_UNANSWERED_NUDGES_ENABLED, "FALSE", nowMillis = 200L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_PREVIEW_LINES, "comfortable", nowMillis = 200L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_SORT_MODE, " SENDER_A_Z ", nowMillis = 200L)
            dao.upsertValue(InboxPreferencesStore.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED, "false", nowMillis = 200L)

            prefs = store.getPreferences()
            assertFalse(prefs.showIphoneReactionsAsEmoji)
            assertFalse(prefs.unansweredNudgesEnabled)
            assertEquals(InboxPreviewLineDensityOption.COMFORTABLE, prefs.inboxPreviewLineDensity)
            assertEquals(InboxSortMode.SENDER_A_Z, prefs.inboxSortMode)
            assertFalse(prefs.keepArchivedChatsArchived)

            dao.upsertValue(InboxPreferencesStore.KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI, "unexpected", nowMillis = 300L)
            dao.upsertValue(InboxPreferencesStore.KEY_UNANSWERED_NUDGES_ENABLED, "yes", nowMillis = 300L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_PREVIEW_LINES, "99", nowMillis = 300L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_SORT_MODE, "invalid_mode", nowMillis = 300L)
            dao.upsertValue(InboxPreferencesStore.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED, "yes", nowMillis = 300L)

            prefs = store.getPreferences()
            assertTrue(prefs.showIphoneReactionsAsEmoji)
            assertTrue(prefs.unansweredNudgesEnabled)
            assertEquals(InboxPreviewLineDensityOption.BALANCED, prefs.inboxPreviewLineDensity)
            assertEquals(InboxSortMode.NEWEST_FIRST, prefs.inboxSortMode)
            assertFalse(prefs.keepArchivedChatsArchived)
        }

    @Test
    fun `InboxPreferencesStore saves exact keys and serialized values`() =
        runTest(testDispatcher) {
            val dao = InMemoryAppMetadataDao()
            val store = InboxPreferencesStore(dao)

            store.setShowIphoneReactionsAsEmoji(enabled = false, nowMillis = 1_000L)
            store.setUnansweredNudgesEnabled(enabled = false, nowMillis = 1_000L)
            store.setInboxPreviewLineDensity(InboxPreviewLineDensityOption.COMFORTABLE, nowMillis = 1_000L)
            store.setInboxSortMode(InboxSortMode.OLDEST_FIRST, nowMillis = 1_000L)
            store.setKeepArchivedChatsArchived(enabled = true, nowMillis = 1_000L)

            assertEquals(
                "false",
                dao.getByKey("pref_show_iphone_reactions_as_emoji")?.metadataValue,
            )
            assertEquals(
                "false",
                dao.getByKey("pref_unanswered_nudges_enabled")?.metadataValue,
            )
            assertEquals(
                "3",
                dao.getByKey("pref_inbox_preview_lines")?.metadataValue,
            )
            assertEquals(
                "oldest_first",
                dao.getByKey("pref_inbox_sort_mode")?.metadataValue,
            )
            assertEquals(
                "true",
                dao.getByKey("pref_keep_archived_chats_archived")?.metadataValue,
            )

            store.setShowIphoneReactionsAsEmoji(enabled = true, nowMillis = 2_000L)
            store.setUnansweredNudgesEnabled(enabled = true, nowMillis = 2_000L)
            store.setInboxPreviewLineDensity(InboxPreviewLineDensityOption.COMPACT, nowMillis = 2_000L)
            store.setInboxSortMode(InboxSortMode.NEWEST_FIRST, nowMillis = 2_000L)
            store.setKeepArchivedChatsArchived(enabled = false, nowMillis = 2_000L)

            assertEquals("true", dao.getByKey("pref_show_iphone_reactions_as_emoji")?.metadataValue)
            assertEquals("true", dao.getByKey("pref_unanswered_nudges_enabled")?.metadataValue)
            assertEquals("1", dao.getByKey("pref_inbox_preview_lines")?.metadataValue)
            assertEquals("newest_first", dao.getByKey("pref_inbox_sort_mode")?.metadataValue)
            assertEquals("false", dao.getByKey("pref_keep_archived_chats_archived")?.metadataValue)
        }

    @Test
    fun `SettingsViewModel loads persisted inbox preferences and persists updates`() =
        runTest(testDispatcher) {
            val dao = InMemoryAppMetadataDao()
            dao.upsertValue(InboxPreferencesStore.KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI, "false", nowMillis = 500L)
            dao.upsertValue(InboxPreferencesStore.KEY_UNANSWERED_NUDGES_ENABLED, "false", nowMillis = 500L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_PREVIEW_LINES, "3", nowMillis = 500L)
            dao.upsertValue(InboxPreferencesStore.KEY_INBOX_SORT_MODE, "unread_first", nowMillis = 500L)
            dao.upsertValue(InboxPreferencesStore.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED, "true", nowMillis = 500L)

            val store = InboxPreferencesStore(dao)
            val viewModel = createSettingsViewModel(inboxPreferencesStore = store)
            advanceUntilIdle()

            assertFalse(viewModel.uiState.value.showIphoneReactionsAsEmoji)
            assertFalse(viewModel.uiState.value.unansweredNudgesEnabled)
            assertEquals(InboxPreviewLineDensityOption.COMFORTABLE, viewModel.uiState.value.inboxPreviewLineDensity)
            assertEquals(InboxSortMode.UNREAD_FIRST, viewModel.uiState.value.inboxSortMode)
            assertTrue(viewModel.uiState.value.keepArchivedChatsArchived)

            viewModel.onToggleShowIphoneReactionsAsEmoji(true)
            viewModel.onToggleUnansweredNudges(true)
            viewModel.onSelectInboxPreviewLineDensity(InboxPreviewLineDensityOption.COMPACT)
            viewModel.onSelectInboxSortMode(InboxSortMode.SENDER_A_Z)
            viewModel.onToggleKeepArchivedChatsArchived(false)
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.showIphoneReactionsAsEmoji)
            assertTrue(viewModel.uiState.value.unansweredNudgesEnabled)
            assertEquals(InboxPreviewLineDensityOption.COMPACT, viewModel.uiState.value.inboxPreviewLineDensity)
            assertEquals(InboxSortMode.SENDER_A_Z, viewModel.uiState.value.inboxSortMode)
            assertFalse(viewModel.uiState.value.keepArchivedChatsArchived)
            assertEquals("true", dao.getByKey(InboxPreferencesStore.KEY_SHOW_IPHONE_REACTIONS_AS_EMOJI)?.metadataValue)
            assertEquals("true", dao.getByKey(InboxPreferencesStore.KEY_UNANSWERED_NUDGES_ENABLED)?.metadataValue)
            assertEquals("1", dao.getByKey(InboxPreferencesStore.KEY_INBOX_PREVIEW_LINES)?.metadataValue)
            assertEquals("sender_a_z", dao.getByKey(InboxPreferencesStore.KEY_INBOX_SORT_MODE)?.metadataValue)
            assertEquals("false", dao.getByKey(InboxPreferencesStore.KEY_KEEP_ARCHIVED_CHATS_ARCHIVED)?.metadataValue)
        }

    @Test
    fun `SettingsScreen renders inbox experience controls and handles clicks`() {
        var selectedDensity: InboxPreviewLineDensityOption? = null
        var reactionsToggled: Boolean? = null
        var nudgesToggled: Boolean? = null
        var keepArchivedToggled: Boolean? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            isSmsRoleHeld = true,
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onSelectInboxPreviewLineDensity = { selectedDensity = it },
                    onToggleShowIphoneReactionsAsEmoji = { reactionsToggled = it },
                    onToggleUnansweredNudges = { nudgesToggled = it },
                    onToggleKeepArchivedChatsArchived = { keepArchivedToggled = it },
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.INBOX_EXPERIENCE_CARD)
            .assertIsDisplayed()

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.inboxPreviewDensityOption(InboxPreviewLineDensityOption.BALANCED))
            .assertIsSelected()

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.inboxPreviewDensityOption(InboxPreviewLineDensityOption.COMFORTABLE))
            .performClick()
        assertEquals(InboxPreviewLineDensityOption.COMFORTABLE, selectedDensity)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.inboxPreviewDensityOption(InboxPreviewLineDensityOption.COMPACT))
            .performClick()
        assertEquals(InboxPreviewLineDensityOption.COMPACT, selectedDensity)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.SHOW_IPHONE_REACTIONS_SWITCH)
            .assertIsOn()
            .performClick()
        assertEquals(false, reactionsToggled)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.UNANSWERED_NUDGES_SWITCH)
            .assertIsOn()
            .performClick()
        assertEquals(false, nudgesToggled)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.KEEP_ARCHIVED_CHATS_SWITCH)
            .assertIsOff()
            .performClick()
        assertEquals(true, keepArchivedToggled)
    }

    @Test
    fun `SettingsScreen renders inbox sort mode controls and handles clicks`() {
        var selectedSortMode: InboxSortMode? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            isSmsRoleHeld = true,
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onSelectInboxSortMode = { selectedSortMode = it },
                )
            }
        }

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.inboxSortModeOption(InboxSortMode.NEWEST_FIRST))
            .assertIsSelected()

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.inboxSortModeOption(InboxSortMode.UNREAD_FIRST))
            .performClick()
        assertEquals(InboxSortMode.UNREAD_FIRST, selectedSortMode)

        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.inboxSortModeOption(InboxSortMode.SENDER_A_Z))
            .performClick()
        assertEquals(InboxSortMode.SENDER_A_Z, selectedSortMode)
    }

    @Test
    fun `SettingsScreen search finds inbox experience card for reactions, nudges, and preview lines`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            isSmsRoleHeld = true,
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                )
            }
        }

        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT)
            .performTextInput("iphone reactions")
        composeRule
            .scrollToSettingsTag(SettingsTestTags.searchResultItem("inbox_experience"))
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
        composeRule
            .scrollToSettingsTag(SettingsWaveG15TestTags.INBOX_EXPERIENCE_CARD)
            .assertIsDisplayed()

        composeRule.navigateBackSettingsSubScreen()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT)
            .performTextInput("unanswered nudges")
        composeRule
            .scrollToSettingsTag(SettingsTestTags.searchResultItem("inbox_experience"))
            .assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON).performClick()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT)
            .performTextInput("preview lines")
        composeRule
            .scrollToSettingsTag(SettingsTestTags.searchResultItem("inbox_experience"))
            .assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_CLEAR_BUTTON).performClick()
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SEARCH_INPUT)
            .performTextInput("keep chats archived")
        composeRule
            .scrollToSettingsTag(SettingsTestTags.searchResultItem("inbox_experience"))
            .assertIsDisplayed()
    }

    @Test
    fun `SettingsInboxExperienceCard reflects disabled toggles and compact selection`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsInboxExperienceCard(
                    selectedPreviewDensity = InboxPreviewLineDensityOption.COMPACT,
                    showIphoneReactionsAsEmoji = false,
                    unansweredNudgesEnabled = false,
                    keepArchivedChatsArchived = true,
                    onSelectPreviewDensity = {},
                    onToggleShowIphoneReactionsAsEmoji = {},
                    onToggleUnansweredNudges = {},
                    onToggleKeepArchivedChatsArchived = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsWaveG15TestTags.inboxPreviewDensityOption(InboxPreviewLineDensityOption.COMPACT))
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsWaveG15TestTags.SHOW_IPHONE_REACTIONS_SWITCH)
            .assertIsOff()
        composeRule
            .onNodeWithTag(SettingsWaveG15TestTags.UNANSWERED_NUDGES_SWITCH)
            .assertIsOff()
        composeRule
            .onNodeWithTag(SettingsWaveG15TestTags.KEEP_ARCHIVED_CHATS_SWITCH)
            .assertIsOn()
    }

    private fun createSettingsViewModel(inboxPreferencesStore: InboxPreferencesStore): SettingsViewModel {
        val roleController =
            object : SmsRoleController {
                override val packageName: String = "com.mysmsapp.privatesms"
                override val sdkInt: Int = 34

                override fun isSmsRoleAvailable(): Boolean = true

                override fun isSmsRoleHeld(): Boolean = true

                override fun isNotificationsPermissionGranted(): Boolean = true

                override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

                override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
            }
        val installSourceDetector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        val onboardingStore =
            object : OnboardingStateStore {
                private val state = MutableStateFlow(OnboardingCompletionState.Completed)
                override val completionState: StateFlow<OnboardingCompletionState> = state

                override fun completionStateSync(): OnboardingCompletionState = state.value

                override suspend fun markOnboardingCompleted() {
                    state.value = OnboardingCompletionState.Completed
                }
            }
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboardingStore, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = testDispatcher,
            )
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = installSourceDetector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            inboxPreferencesStore = inboxPreferencesStore,
        )
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val backing = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = backing.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = backing.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            backing.value = backing.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            backing.value = backing.value - key
        }
    }
}
