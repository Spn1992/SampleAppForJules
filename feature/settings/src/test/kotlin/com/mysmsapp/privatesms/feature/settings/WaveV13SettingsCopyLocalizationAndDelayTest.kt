package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveV13SettingsCopyLocalizationAndDelayTest {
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
    fun `encryption settings copy avoids residual technical jargon`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val stringsToAudit =
            listOf(
                context.getString(R.string.settings_hub_advanced_summary),
                context.getString(R.string.settings_help_faq_backup_body),
                context.getString(R.string.settings_db_encryption_title),
                context.getString(R.string.settings_db_encryption_body),
                context.getString(R.string.settings_db_encryption_active_format, 2),
                context.getString(R.string.settings_db_encryption_active_update_pending_format, 2),
                context.getString(R.string.settings_db_encryption_rotate_cta),
                context.getString(R.string.settings_db_encryption_rekey_cta),
            )
        val forbiddenTerms = listOf("sqlcipher", "256-bit", "aes-256", "re-key", "keystore")

        stringsToAudit.forEach { copy ->
            val lower = copy.lowercase()
            forbiddenTerms.forEach { jargon ->
                assertFalse("Found technical jargon '$jargon' in: $copy", lower.contains(jargon))
            }
        }
    }

    @Test
    fun `plural resources format singular and plural counts cleanly and license fallback is localized`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val res = context.resources

        assertEquals("1 rule", res.getQuantityString(R.plurals.settings_rules_count, 1, 1))
        assertEquals("3 rules", res.getQuantityString(R.plurals.settings_rules_count, 3, 3))
        assertEquals("1 saved rule", res.getQuantityString(R.plurals.settings_saved_rules_count, 1, 1))
        assertEquals("2 saved rules", res.getQuantityString(R.plurals.settings_saved_rules_count, 2, 2))
        assertEquals("1 custom folder", res.getQuantityString(R.plurals.settings_custom_folders_count, 1, 1))
        assertEquals("4 custom folders", res.getQuantityString(R.plurals.settings_custom_folders_count, 4, 4))
        assertEquals(
            "Too many failed attempts. Try again in 1 second.",
            res.getQuantityString(R.plurals.vault_pin_error_throttled_seconds, 1, 1L),
        )
        assertEquals(
            "Too many failed attempts. Try again in 5 seconds.",
            res.getQuantityString(R.plurals.vault_pin_error_throttled_seconds, 5, 5L),
        )

        val entries =
            SettingsLegalContent.parseLicenseeArtifactsJson(
                rawJson = """[{"groupId":"org.example","artifactId":"demo","version":"1.0","name":"Demo"}]""",
                fallbackLicenseLabel = "Localized License",
            )
        assertEquals(1, entries.size)
        assertEquals("Localized License", entries.first().license)
    }

    @Test
    fun `SettingsExperiencePreferencesStore persists SMS send delay preference`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryMetadataDao()
            val store = SettingsExperiencePreferencesStore(metadataDao)

            assertEquals(SmsSendDelayOption.OFF, store.observePreferences().first().smsSendDelay)
            assertEquals(SmsSendDelayOption.OFF, store.observeSmsSendDelay().first())
            assertEquals(0L, SmsSendDelayOption.OFF.delayMillis)

            store.setSmsSendDelay(SmsSendDelayOption.THREE_SECONDS, nowMillis = 100L)
            assertEquals(SmsSendDelayOption.THREE_SECONDS, store.observePreferences().first().smsSendDelay)
            assertEquals(SmsSendDelayOption.THREE_SECONDS, store.observeSmsSendDelay().first())
            assertEquals(3_000L, SmsSendDelayOption.THREE_SECONDS.delayMillis)

            store.setSmsSendDelay(SmsSendDelayOption.FIVE_SECONDS, nowMillis = 200L)
            assertEquals(SmsSendDelayOption.FIVE_SECONDS, store.observePreferences().first().smsSendDelay)
            assertEquals(SmsSendDelayOption.FIVE_SECONDS, store.observeSmsSendDelay().first())
            assertEquals(5_000L, SmsSendDelayOption.FIVE_SECONDS.delayMillis)

            store.setSmsSendDelay(SmsSendDelayOption.THIRTY_SECONDS, nowMillis = 300L)
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, store.observePreferences().first().smsSendDelay)
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, store.observeSmsSendDelay().first())
            assertEquals(30_000L, SmsSendDelayOption.THIRTY_SECONDS.delayMillis)

            assertEquals(SmsSendDelayOption.OFF, SmsSendDelayOption.fromStorageValue(null))
            assertEquals(SmsSendDelayOption.OFF, SmsSendDelayOption.fromStorageValue("unknown"))
            assertEquals(SmsSendDelayOption.THREE_SECONDS, SmsSendDelayOption.fromStorageValue("THREE_SECONDS"))
            assertEquals(SmsSendDelayOption.FIVE_SECONDS, SmsSendDelayOption.fromStorageValue("5"))
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, SmsSendDelayOption.fromStorageValue("30"))
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, SmsSendDelayOption.fromStorageValue("THIRTY_SECONDS"))
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, SmsSendDelayOption.fromSeconds(45))
        }

    @Test
    fun `SettingsViewModel updates SMS send delay with persistence and snackbar feedback`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryMetadataDao()
            val store = SettingsExperiencePreferencesStore(metadataDao)
            val viewModel = createSettingsViewModel(store)
            advanceUntilIdle()

            assertEquals(SmsSendDelayOption.OFF, viewModel.uiState.value.smsSendDelay)

            viewModel.onSelectSmsSendDelay(SmsSendDelayOption.THREE_SECONDS)
            advanceUntilIdle()
            assertEquals(SmsSendDelayOption.THREE_SECONDS, viewModel.uiState.value.smsSendDelay)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("3 seconds", ignoreCase = true),
            )
            assertEquals(SmsSendDelayOption.THREE_SECONDS, store.observeSmsSendDelay().first())

            viewModel.onSelectSmsSendDelay(SmsSendDelayOption.FIVE_SECONDS)
            advanceUntilIdle()
            assertEquals(SmsSendDelayOption.FIVE_SECONDS, viewModel.uiState.value.smsSendDelay)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("5 seconds", ignoreCase = true),
            )

            viewModel.onSelectSmsSendDelay(SmsSendDelayOption.THIRTY_SECONDS)
            advanceUntilIdle()
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, viewModel.uiState.value.smsSendDelay)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("30 seconds", ignoreCase = true),
            )
            assertEquals(SmsSendDelayOption.THIRTY_SECONDS, store.observeSmsSendDelay().first())

            viewModel.onSelectSmsSendDelay(SmsSendDelayOption.OFF)
            advanceUntilIdle()
            assertEquals(SmsSendDelayOption.OFF, viewModel.uiState.value.smsSendDelay)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("immediately", ignoreCase = true),
            )
        }

    @Test
    fun `SettingsSmsSendDelayCard enforces accessible touch targets and updates selection`() {
        var selected by mutableStateOf(SmsSendDelayOption.OFF)

        composeRule.setContent {
            MySmsTheme {
                SettingsSmsSendDelayCard(
                    selectedDelay = selected,
                    onSelectDelay = { selected = it },
                )
            }
        }

        SmsSendDelayOption.entries.forEach { option ->
            composeRule
                .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(option))
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
        }

        composeRule
            .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(SmsSendDelayOption.OFF))
            .assertIsSelected()
        composeRule
            .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(SmsSendDelayOption.FIVE_SECONDS))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SmsSendDelayOption.FIVE_SECONDS, selected)
        composeRule
            .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(SmsSendDelayOption.FIVE_SECONDS))
            .assertIsSelected()

        composeRule
            .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(SmsSendDelayOption.THIRTY_SECONDS))
            .assertIsNotSelected()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SmsSendDelayOption.THIRTY_SECONDS, selected)
        composeRule
            .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(SmsSendDelayOption.THIRTY_SECONDS))
            .assertIsSelected()
    }

    @Test
    fun `SettingsScreen indexes SMS send delay in search and displays card in Messaging subscreen`() {
        var selectedDelay by mutableStateOf(SmsSendDelayOption.OFF)

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            isSmsRoleHeld = true,
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            smsSendDelay = selectedDelay,
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onSelectSmsSendDelay = { selectedDelay = it },
                )
            }
        }

        composeRule
            .onNodeWithTag(SettingsTestTags.SETTINGS_SEARCH_INPUT)
            .performTextInput("delay before sending")
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Delay before sending")
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()

        composeRule
            .scrollToSettingsTag(SettingsWaveV13TestTags.SMS_SEND_DELAY_CARD)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag(SettingsWaveV13TestTags.smsSendDelayOption(SmsSendDelayOption.THREE_SECONDS))
            .performClick()
        composeRule.waitForIdle()

        assertEquals(SmsSendDelayOption.THREE_SECONDS, selectedDelay)
    }

    private fun createSettingsViewModel(store: SettingsExperiencePreferencesStore): SettingsViewModel {
        val roleController = FakeRoleController()
        val onboardingStore = FakeOnboardingStore()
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
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            settingsExperiencePreferencesStore = store,
        )
    }

    private class InMemoryMetadataDao : AppMetadataDao {
        private val entries = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = entries.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = entries.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            entries.value = entries.value + (entity.metadataKey to entity)
        }

        override suspend fun deleteByKey(key: String) {
            entries.value = entries.value - key
        }
    }

    private class FakeRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }

        override suspend fun resetOnboarding() = Unit
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }
}
