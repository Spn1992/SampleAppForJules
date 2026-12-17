package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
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
import kotlinx.coroutines.launch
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
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAm1SettingsTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `destructive erasure requires auth when Vault PIN is configured and wipes only after auth succeeds`() =
        runTest(testDispatcher) {
            val authSession =
                VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    configureVaultPin("123456".toCharArray())
                }
            val fakeMaintenance = WaveAm1FakeMaintenanceGateway()
            val viewModel = buildSettingsViewModel(maintenance = fakeMaintenance, authSession = authSession)
            advanceUntilIdle()

            val effects = mutableListOf<SettingsEffect>()
            val collector = launch { viewModel.effects.collect { effects.add(it) } }

            viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = false)
            advanceUntilIdle()

            assertFalse("Data must not be erased before authentication succeeds", fakeMaintenance.fullErasureCalled)
            assertTrue(
                "RequestEraseAllAuthentication effect must be emitted",
                effects.contains(SettingsEffect.RequestEraseAllAuthentication),
            )

            viewModel.onEraseAllAuthenticationSucceeded()
            advanceUntilIdle()

            assertTrue("Data must be erased after authentication succeeds", fakeMaintenance.fullErasureCalled)
            collector.cancel()
        }

    @Test
    fun `destructive erasure cancels cleanly without wiping data when auth is cancelled`() =
        runTest(testDispatcher) {
            val authSession =
                VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    configureVaultPin("654321".toCharArray())
                }
            val fakeMaintenance = WaveAm1FakeMaintenanceGateway()
            val viewModel = buildSettingsViewModel(maintenance = fakeMaintenance, authSession = authSession)
            advanceUntilIdle()

            viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = true)
            advanceUntilIdle()
            assertFalse(fakeMaintenance.fullErasureCalled)

            viewModel.onEraseAllAuthenticationCancelled()
            advanceUntilIdle()

            assertFalse("Cancelled auth must never wipe data", fakeMaintenance.fullErasureCalled)
            assertTrue(
                viewModel.uiState.value.statusAnnouncement
                    .orEmpty()
                    .contains("cancelled", ignoreCase = true),
            )
        }

    @Test
    fun `destructive erasure fails closed on PIN storage read error`() =
        runTest(testDispatcher) {
            val failingPinStorage =
                object : VaultPinStore {
                    override val policy: VaultPinKeyPolicy = VaultPinKeyPolicy()

                    override fun read(): VaultPinRecord = throw IllegalStateException("Keystore corrupted")

                    override fun write(record: VaultPinRecord) = Unit

                    override fun clear() = Unit
                }
            val authSession = VaultAuthSessionManager(pinStore = failingPinStorage, pbkdf2Iterations = 10_000)
            val fakeMaintenance = WaveAm1FakeMaintenanceGateway()
            val viewModel = buildSettingsViewModel(maintenance = fakeMaintenance, authSession = authSession)
            advanceUntilIdle()

            viewModel.onRequestEraseAllAppManagedData(isBiometricAvailable = false)
            advanceUntilIdle()

            assertFalse("Fail-closed PIN storage read error must block erasure", fakeMaintenance.fullErasureCalled)
            assertTrue(
                viewModel.uiState.value.statusAnnouncement
                    .orEmpty()
                    .contains("not erased", ignoreCase = true),
            )
        }

    @Test
    fun `MMS auto-download and roaming toggles persist and disabling home auto-download disables roaming`() =
        runTest(testDispatcher) {
            val metadataDao = WaveAm1InMemoryAppMetadataDao()
            val mmsStore = MmsAutoDownloadPreferencesStore(metadataDao)
            val viewModel = buildSettingsViewModel(mmsStore = mmsStore)
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.autoDownloadMmsEnabled)
            assertFalse(viewModel.uiState.value.autoDownloadMmsWhenRoamingEnabled)

            viewModel.onToggleAutoDownloadMmsWhenRoaming(true)
            advanceUntilIdle()
            assertTrue(viewModel.uiState.value.autoDownloadMmsWhenRoamingEnabled)
            assertTrue(mmsStore.observePreferences().first().autoDownloadMmsWhenRoaming)

            viewModel.onToggleAutoDownloadMms(false)
            advanceUntilIdle()
            assertFalse(viewModel.uiState.value.autoDownloadMmsEnabled)
            assertFalse(
                "Disabling home MMS auto-download must also disable roaming auto-download",
                viewModel.uiState.value.autoDownloadMmsWhenRoamingEnabled,
            )
            assertFalse(mmsStore.observePreferences().first().autoDownloadMms)
            assertFalse(mmsStore.observePreferences().first().autoDownloadMmsWhenRoaming)
        }

    @Test
    fun `keyword rule creation, validation, in-place editing, and deletion persist via store`() =
        runTest(testDispatcher) {
            val metadataDao = WaveAm1InMemoryAppMetadataDao()
            val keywordStore = KeywordSortingRulesStore(metadataDao)
            val viewModel = buildSettingsViewModel(keywordStore = keywordStore)
            advanceUntilIdle()

            // Validation rejects 1-character keyword
            viewModel.onSaveKeywordRule(
                ruleId = null,
                keyword = "a",
                matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                destinationCategory = SmsCategory.PROMOTIONS,
                customFolderName = null,
            )
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.savedKeywordRules
                    .isEmpty(),
            )

            // Create valid keyword rule
            viewModel.onSaveKeywordRule(
                ruleId = null,
                keyword = "invoice",
                matchStrategy = KeywordRuleMatchStrategy.WHOLE_WORD,
                destinationCategory = SmsCategory.TRANSACTIONS,
                customFolderName = null,
            )
            advanceUntilIdle()
            val created =
                viewModel.uiState.value.savedKeywordRules
                    .single()
            assertEquals("invoice", created.keyword)
            assertEquals(KeywordRuleMatchStrategy.WHOLE_WORD, created.matchStrategy)
            assertEquals(SmsCategory.TRANSACTIONS, created.destinationCategory)

            // Edit in place preserving ruleId
            viewModel.onSaveKeywordRule(
                ruleId = created.ruleId,
                keyword = "receipt",
                matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                destinationCategory = SmsCategory.PERSONAL,
                customFolderName = "Bills",
            )
            advanceUntilIdle()
            val edited =
                viewModel.uiState.value.savedKeywordRules
                    .single()
            assertEquals(created.ruleId, edited.ruleId)
            assertEquals("receipt", edited.keyword)
            assertEquals("Bills", edited.customFolderName)

            // Delete rule
            viewModel.onDeleteKeywordRule(edited.ruleId)
            advanceUntilIdle()
            assertTrue(
                viewModel.uiState.value.savedKeywordRules
                    .isEmpty(),
            )
        }

    @Test
    fun `SettingsMmsAutoDownloadCard disables roaming toggle when home auto-download is off`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsMmsAutoDownloadCard(
                    autoDownloadMms = false,
                    autoDownloadMmsWhenRoaming = false,
                    onToggleAutoDownloadMms = {},
                    onToggleAutoDownloadMmsWhenRoaming = {},
                )
            }
        }
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_SWITCH).assertIsEnabled()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.MMS_AUTO_DOWNLOAD_ROAMING_SWITCH).assertIsNotEnabled()
    }

    @Test
    fun `SettingsSmartSortingCard opens keyword editor and validates min keyword length`() {
        var savedKeyword: String? = null
        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = emptyList(),
                    customFolders = emptyList(),
                    onDeleteMoveRule = {},
                    onDeleteCustomFolder = { _, _ -> },
                    onRenameCustomFolder = { _, _ -> },
                    onResortAllMessages = {},
                    savedKeywordRules = emptyList(),
                    onSaveKeywordRule = { _, keyword, _, _, _ -> savedKeyword = keyword },
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_MANAGE_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.ADD_KEYWORD_RULE_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_EDITOR_SHEET).assertIsDisplayed()

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).performTextInput("x")
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_SAVE_BUTTON).performClick()
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_VALIDATION_ERROR).assertIsDisplayed()
        assertEquals(null, savedKeyword)

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).performTextInput("yz")
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_SAVE_BUTTON).performClick()
        assertEquals("xyz", savedKeyword)
    }

    private fun buildSettingsViewModel(
        maintenance: SettingsDataMaintenanceGateway = WaveAm1FakeMaintenanceGateway(),
        authSession: VaultAuthSessionManager? = null,
        mmsStore: MmsAutoDownloadPreferencesStore? = null,
        keywordStore: KeywordSortingRulesStore? = null,
    ): SettingsViewModel {
        val roleController = WaveAm1FakeRoleController()
        val onboardingStore = WaveAm1FakeOnboardingStore()
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = testDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            distributionFlavor = DistributionFlavor.OFFLINE,
            dataMaintenanceGateway = maintenance,
            mmsAutoDownloadPreferencesStore = mmsStore,
            keywordSortingRulesStore = keywordStore,
            vaultAuthSessionManager = authSession,
        )
    }
}

private class WaveAm1InMemoryAppMetadataDao : AppMetadataDao {
    private val map = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override suspend fun getByKey(key: String): AppMetadataEntity? = map.value[key]

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = map.map { it[key] }

    override suspend fun upsert(entity: AppMetadataEntity) {
        map.value = map.value + (entity.metadataKey to entity)
    }

    override suspend fun deleteByKey(key: String) {
        map.value = map.value - key
    }
}

private class WaveAm1FakeMaintenanceGateway : SettingsDataMaintenanceGateway {
    var fullErasureCalled = false

    override suspend fun computeStorageBreakdown(): LocalStorageBreakdown = LocalStorageBreakdown(0L, 0L, 0L)

    override suspend fun runIntegrityCheck(): DbMaintenanceResult = DbMaintenanceResult(DbMaintenanceStatus.PASS, "ok")

    override suspend fun runVacuum(): DbMaintenanceResult = DbMaintenanceResult(DbMaintenanceStatus.PASS, "ok")

    override suspend fun clearCaches(): String = "Cleared caches."

    override suspend fun clearSelectiveData(targets: Set<SelectiveClearTarget>): String = "Cleared selected."

    override suspend fun eraseAllAppManagedData(): String {
        fullErasureCalled = true
        return "Erased all app-managed local data. TelephonyProvider remains intact."
    }
}

private class WaveAm1FakeOnboardingStore : OnboardingStateStore {
    override val completionState: StateFlow<OnboardingCompletionState> =
        MutableStateFlow(OnboardingCompletionState.Completed)

    override fun completionStateSync(): OnboardingCompletionState = OnboardingCompletionState.Completed

    override suspend fun markOnboardingCompleted() = Unit

    override suspend fun resetOnboarding() = Unit
}

private class WaveAm1FakeRoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent("TEST_ROLE")

    override fun createAppInfoSettingsIntent(): Intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
}
