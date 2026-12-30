package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.notifications.NotificationPreviewPrivacyMode
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FinancePinKeyPolicy
import com.mysmsapp.privatesms.core.security.FinancePinRecord
import com.mysmsapp.privatesms.core.security.FinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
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
import java.util.Locale

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAr6SettingsFixesTest {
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
    fun `finance lock only passbook gates destructive data erasure until authenticated`() =
        runTest(testDispatcher) {
            val financePinStore = InMemoryFinancePinStore()
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = financePinStore,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()
            financeManager.awaitHydration()
            financeManager.configureFinancePin("123456".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true)
            financeManager.flushPendingPersistence()

            var eraseCount = 0
            val gateway = FakeEraseGateway(onErase = { eraseCount++ })
            val viewModel =
                createSettingsViewModel(
                    dataMaintenanceGateway = gateway,
                    financeAuthSessionManager = financeManager,
                )
            advanceUntilIdle()

            assertTrue(viewModel.requiresAuthenticationForDataErasure(isBiometricAvailable = false))

            viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = false)
            advanceUntilIdle()

            assertEquals(0, eraseCount)
            assertTrue(viewModel.uiState.value.isEraseAllAuthPending)
            assertEquals(SettingsEffect.RequestEraseAllAuthentication, viewModel.effects.first())

            viewModel.onEraseAllAuthenticationSucceeded()
            advanceUntilIdle()

            assertEquals(1, eraseCount)
            assertFalse(viewModel.uiState.value.isEraseAllAuthPending)
        }

    @Test
    fun `finance pin storage read error fails closed on destructive data erasure`() =
        runTest(testDispatcher) {
            val failingPinStore =
                object : FinancePinStore {
                    override val policy: FinancePinKeyPolicy = FinancePinKeyPolicy()

                    override fun read(): FinancePinRecord = error("Simulated keystore read failure")

                    override fun write(record: FinancePinRecord) = Unit

                    override fun clear() = Unit
                }
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = failingPinStore,
                    pbkdf2Iterations = 10_000,
                    ioDispatcher = testDispatcher,
                )
            var eraseCount = 0
            val viewModel =
                createSettingsViewModel(
                    dataMaintenanceGateway = FakeEraseGateway(onErase = { eraseCount++ }),
                    financeAuthSessionManager = financeManager,
                )
            advanceUntilIdle()

            viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = false)
            advanceUntilIdle()

            assertEquals(0, eraseCount)
            assertFalse(viewModel.uiState.value.isEraseAllAuthPending)
            assertTrue(
                viewModel.uiState.value.snackbarEvent
                    ?.message
                    .orEmpty()
                    .contains("not erased", ignoreCase = true),
            )
        }

    @Test
    fun `experience preferences persist notification previews, chat font size, simple characters, and swipe off or pin`() =
        runTest(testDispatcher) {
            val metadataDao = InMemoryMetadataDao()
            val store = SettingsExperiencePreferencesStore(metadataDao)
            val viewModel =
                createSettingsViewModel(
                    settingsExperiencePreferencesStore = store,
                )
            advanceUntilIdle()

            viewModel.onToggleHideNotificationPreviews(true)
            viewModel.onSelectChatFontSize(ChatFontSizeOption.LARGE)
            viewModel.onToggleSimpleCharacters(true)
            viewModel.onSelectLeftSwipeOption(SwipeActionUiOption.OFF)
            viewModel.onSelectRightSwipeOption(SwipeActionUiOption.PIN)
            advanceUntilIdle()

            val state = viewModel.uiState.value
            assertTrue(state.hideNotificationPreviews)
            assertEquals(ChatFontSizeOption.LARGE, state.chatFontSize)
            assertTrue(state.simpleCharactersEnabled)
            assertEquals(SwipeActionUiOption.OFF, state.leftSwipeOption)
            assertEquals(SwipeActionUiOption.PIN, state.rightSwipeOption)

            val persisted = store.observePreferences().first()
            assertTrue(persisted.hideNotificationPreviews)
            assertEquals(
                NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                persisted.notificationPreviewPrivacyMode,
            )
            assertEquals(ChatFontSizeOption.LARGE, persisted.chatFontSize)
            assertTrue(persisted.simpleCharactersEnabled)
            assertEquals(SwipeActionUiOption.OFF, persisted.leftSwipeOverride)
            assertEquals(SwipeActionUiOption.PIN, persisted.rightSwipeOverride)

            viewModel.onSelectNotificationPreviewPrivacyMode(NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY)
            advanceUntilIdle()
            assertEquals(
                NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY,
                viewModel.uiState.value.notificationPreviewPrivacyMode,
            )
            assertFalse(viewModel.uiState.value.hideNotificationPreviews)
            assertEquals(
                NotificationPreviewPrivacyMode.SHOW_SENDER_ONLY,
                store.observePreferences().first().notificationPreviewPrivacyMode,
            )
        }

    @Test
    fun `formatStorageSize formats decimal separator using provided locale`() {
        val bytes = 1_536L * 1_024L
        assertEquals("1.50 MB", formatStorageSize(bytes, locale = Locale.US))
        assertEquals("1,50 MB", formatStorageSize(bytes, locale = Locale.FRANCE))
    }

    @Test
    fun `settings screen hides unwired spam card and exposes new wave ar6 controls`() {
        var hidePreviewsToggled: Boolean? = null
        var selectedFontSize: ChatFontSizeOption? = null
        var simpleCharactersToggled: Boolean? = null
        var selectedLeftSwipe: SwipeActionUiOption? = null

        composeRule.setContent {
            MySmsTheme {
                SettingsScreen(
                    uiState =
                        SettingsUiState(
                            installSource = InstallSourceClassification.fromApi33InstallSource(34, 2),
                            isSmsRoleHeld = true,
                            snackbarEvent = SettingsSnackbarEvent(id = 1L, message = "Settings saved."),
                        ),
                    onBackClick = null,
                    onRestoreDefaultSmsClick = {},
                    onOpenAppInfoClick = {},
                    onRetryRolePromptClick = {},
                    onToggleOemGuide = {},
                    onSelectOemSkin = {},
                    onOpenSpamAndBlockedClick = null,
                    onToggleHideNotificationPreviews = { hidePreviewsToggled = it },
                    onSelectChatFontSize = { selectedFontSize = it },
                    onToggleSimpleCharacters = { simpleCharactersToggled = it },
                    onSelectLeftSwipeOption = { selectedLeftSwipe = it },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_STATUS_ANNOUNCEMENT).assertIsDisplayed()

        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_APPEARANCE_INBOX)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.chatFontSizeOption(ChatFontSizeOption.LARGE))
            .performClick()
        assertEquals(ChatFontSizeOption.LARGE, selectedFontSize)

        composeRule
            .scrollToSettingsTag(SettingsTestTags.leftSwipeUiOption(SwipeActionUiOption.PIN))
            .performClick()
        assertEquals(SwipeActionUiOption.PIN, selectedLeftSwipe)

        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_MESSAGING)
        composeRule
            .scrollToSettingsTag(SettingsTestTags.SETTINGS_SIMPLE_CHARACTERS_SWITCH)
            .performClick()
        assertEquals(true, simpleCharactersToggled)

        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_PRIVACY_SECURITY)
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_OPEN_SPAM_AND_BLOCKED_BUTTON).assertDoesNotExist()

        composeRule.navigateBackSettingsSubScreen()
        composeRule.openSettingsHubCategory(SettingsTestTags.SETTINGS_HUB_CARD_NOTIFICATIONS)
        composeRule
            .scrollToSettingsTag(
                SettingsTestTags.notificationPreviewPrivacyModeOption(
                    NotificationPreviewPrivacyMode.HIDE_SENDER_AND_CONTENT,
                ),
            ).performClick()
        assertEquals(true, hidePreviewsToggled)
    }

    private fun createSettingsViewModel(
        dataMaintenanceGateway: SettingsDataMaintenanceGateway? = null,
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        settingsExperiencePreferencesStore: SettingsExperiencePreferencesStore? = null,
    ): SettingsViewModel {
        val roleController = FakeSmsRoleController()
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
            dataMaintenanceGateway = dataMaintenanceGateway,
            financeAuthSessionManager = financeAuthSessionManager,
            settingsExperiencePreferencesStore = settingsExperiencePreferencesStore,
        )
    }

    private class FakeEraseGateway(
        private val onErase: () -> Unit,
    ) : SettingsDataMaintenanceGateway {
        override suspend fun computeStorageBreakdown(): LocalStorageBreakdown = LocalStorageBreakdown()

        override suspend fun runIntegrityCheck(): DbMaintenanceResult = DbMaintenanceResult()

        override suspend fun runVacuum(): DbMaintenanceResult = DbMaintenanceResult()

        override suspend fun clearCaches(): String = "Caches cleared."

        override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String = "Selective cleared."

        override suspend fun eraseAllAppManagedData(): String {
            onErase()
            return "All app-managed data erased."
        }
    }

    private class FakeInstallSourceDetector : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

        override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
    }

    private class FakeSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private class FakeOnboardingStore : OnboardingStateStore {
        private val state = MutableStateFlow(OnboardingCompletionState.Completed)
        override val completionState: StateFlow<OnboardingCompletionState> = state

        override fun completionStateSync(): OnboardingCompletionState = state.value

        override suspend fun markOnboardingCompleted() {
            state.value = OnboardingCompletionState.Completed
        }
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
}
