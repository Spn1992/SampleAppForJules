package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleDao
import com.mysmsapp.privatesms.core.database.KeywordSortingRuleEntity
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleDao
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.AndroidXVaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultPinKeyPolicy
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.security.VaultPinStore
import com.mysmsapp.privatesms.core.security.rememberVaultAuthOrchestrator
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
                viewModel.uiState.value.snackbarEvent
                    ?.message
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
                viewModel.uiState.value.snackbarEvent
                    ?.message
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
            val keywordRuleDao = WaveAm1InMemoryKeywordSortingRuleDao()
            val keywordStore = KeywordSortingRulesStore(metadataDao, keywordRuleDao)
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
        val expectedError =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.settings_keyword_rule_min_length_error)
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_VALIDATION_ERROR, useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        composeRule.onAllNodesWithText(expectedError, useUnmergedTree = true).assertCountEquals(1)
        composeRule
            .onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Error, expectedError))
        assertEquals(null, savedKeyword)

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_INPUT).performTextInput("yz")
        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.KEYWORD_RULE_SAVE_BUTTON).performClick()
        assertEquals("xyz", savedKeyword)
    }

    @Test
    fun `SettingsSmartSortingCard rename dialog rejects duplicate folder and allows case-only rename`() {
        val renamedCalls = mutableListOf<Pair<String, String>>()
        val folders =
            listOf(
                CustomFolderSummary(folderId = "f1", displayName = "bills"),
                CustomFolderSummary(folderId = "f2", displayName = "Travel"),
            )
        composeRule.setContent {
            MySmsTheme {
                SettingsSmartSortingCard(
                    savedMoveRules = emptyList(),
                    customFolders = folders,
                    onDeleteMoveRule = {},
                    onDeleteCustomFolder = { _, _ -> },
                    onRenameCustomFolder = { oldName, newName -> renamedCalls += oldName to newName },
                    onResortAllMessages = {},
                    initialExpanded = true,
                )
            }
        }

        val duplicateError =
            ApplicationProvider
                .getApplicationContext<Context>()
                .getString(R.string.settings_smart_sorting_create_folder_duplicate_error)

        composeRule.onNodeWithTag(SettingsTestTags.renameFolderButton("f1")).performClick()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextInput("TRAVEL")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON).performClick()

        composeRule.onNodeWithText(duplicateError).assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).assertIsDisplayed()
        assertTrue(renamedCalls.isEmpty())

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextClearance()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextInput("Bills")
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON).performClick()

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).assertDoesNotExist()
        assertEquals(listOf("bills" to "Bills"), renamedCalls)
    }

    @Test
    fun `onUpdateMoveRule rejects JUST_THIS_MESSAGE and recomputes scopedCompositeKey when scope toggles`() =
        runTest(testDispatcher) {
            val initialModel =
                ScopedMoveRule(
                    ruleId = "rule-1",
                    normalizedSender = "HDFCBK",
                    displaySender = "HDFCBK",
                    scope = RuleScope.SIMILAR_MESSAGES,
                    targetCategory = SmsCategory.TRANSACTIONS,
                    customFolderName = null,
                    normalizedTemplateHash = "hash-abc",
                    intentLabels = emptySet(),
                    createdAtEpochMs = 1_000L,
                    updatedAtEpochMs = 1_000L,
                )
            val initialEntity = ScopedMoveRuleEntity.fromModel(initialModel)
            val moveRuleDao = WaveAm1InMemoryScopedMoveRuleDao(listOf(initialEntity))
            val viewModel = buildSettingsViewModel(scopedMoveRuleDao = moveRuleDao)
            advanceUntilIdle()

            // JUST_THIS_MESSAGE must be ignored
            viewModel.onUpdateMoveRule(
                ruleId = "rule-1",
                destinationCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.JUST_THIS_MESSAGE,
                customFolderName = null,
            )
            advanceUntilIdle()
            assertEquals(initialEntity.scope, moveRuleDao.getAllRules().single().scope)
            assertEquals(initialEntity.scopedCompositeKey, moveRuleDao.getAllRules().single().scopedCompositeKey)

            // Toggling to ALL_NON_OTP must recompute scopedCompositeKey
            viewModel.onUpdateMoveRule(
                ruleId = "rule-1",
                destinationCategory = SmsCategory.PROMOTIONS,
                scope = RuleScope.ALL_NON_OTP,
                customFolderName = "Deals",
            )
            advanceUntilIdle()
            val toggledAll = moveRuleDao.getAllRules().single()
            assertEquals(RuleScope.ALL_NON_OTP.name, toggledAll.scope)
            assertEquals("ALL_NON_OTP:HDFCBK", toggledAll.scopedCompositeKey)
            assertEquals("Deals", toggledAll.customFolderName)

            // Toggling back to SIMILAR_MESSAGES must recompute scopedCompositeKey
            viewModel.onUpdateMoveRule(
                ruleId = "rule-1",
                destinationCategory = SmsCategory.PERSONAL,
                scope = RuleScope.SIMILAR_MESSAGES,
                customFolderName = null,
            )
            advanceUntilIdle()
            val toggledSimilar = moveRuleDao.getAllRules().single()
            assertEquals(RuleScope.SIMILAR_MESSAGES.name, toggledSimilar.scope)
            assertEquals(initialEntity.scopedCompositeKey, toggledSimilar.scopedCompositeKey)
        }

    @Test
    fun `SettingsEraseAllPinOverlay verifies PIN for action without unlocking vault and wires device lock recovery`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                configureVaultPin("123456".toCharArray())
                lockVaultSession()
            }
        var authenticated = false
        var retriedBiometric = 0

        composeRule.setContent {
            val orchestrator =
                rememberVaultAuthOrchestrator(
                    authSessionManager = authSession,
                    biometricAuthenticator = AndroidXVaultBiometricAuthenticator(),
                )
            MySmsTheme {
                SettingsEraseAllPinOverlay(
                    authSessionManager = authSession,
                    authOrchestrator = orchestrator,
                    isBiometricAvailable = true,
                    errorMessage = null,
                    failedMessage = "Incorrect PIN",
                    onDismiss = {},
                    onRetryBiometric = { retriedBiometric++ },
                    onAuthenticated = { authenticated = true },
                    onPinError = {},
                )
            }
        }

        composeRule.onNodeWithTag(SettingsWaveAm1TestTags.ERASE_ALL_PIN_SHEET_OVERLAY).assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_pin_forgot_btn")
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        assertEquals(1, retriedBiometric)

        "123456".forEach { digit ->
            composeRule
                .onNodeWithTag("vault_pin_key_$digit")
                .performScrollTo()
                .performClick()
        }
        composeRule
            .onNodeWithTag("vault_pin_submit_btn")
            .performScrollTo()
            .performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            testDispatcher.scheduler.advanceUntilIdle()
            authenticated
        }

        assertTrue("PIN verification must authorize data erasure", authenticated)
        assertFalse(
            "Settings data erasure PIN check must not unlock Private Vault session",
            authSession.isUnlocked.value,
        )
    }

    private fun buildSettingsViewModel(
        maintenance: SettingsDataMaintenanceGateway = WaveAm1FakeMaintenanceGateway(),
        authSession: VaultAuthSessionManager? = null,
        mmsStore: MmsAutoDownloadPreferencesStore? = null,
        keywordStore: KeywordSortingRulesStore? = null,
        scopedMoveRuleDao: ScopedMoveRuleDao? = null,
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
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            scopedMoveRuleDao = scopedMoveRuleDao,
            distributionFlavor = DistributionFlavor.OFFLINE,
            dataMaintenanceGateway = maintenance,
            mmsAutoDownloadPreferencesStore = mmsStore,
            keywordSortingRulesStore = keywordStore,
            vaultAuthSessionManager = authSession,
        )
    }
}

private class WaveAm1InMemoryScopedMoveRuleDao(
    initial: List<ScopedMoveRuleEntity> = emptyList(),
) : ScopedMoveRuleDao {
    private val rules = MutableStateFlow(initial.associateBy { it.ruleId })

    override suspend fun upsertRule(entity: ScopedMoveRuleEntity) {
        rules.value = rules.value + (entity.ruleId to entity)
    }

    override suspend fun upsertRules(entities: List<ScopedMoveRuleEntity>) {
        rules.value = rules.value + entities.associateBy { it.ruleId }
    }

    override suspend fun getRulesForSender(normalizedSender: String): List<ScopedMoveRuleEntity> =
        rules.value.values.filter { it.normalizedSender == normalizedSender }

    override suspend fun getAllRules(): List<ScopedMoveRuleEntity> = rules.value.values.toList()

    override fun observeAllRules(): Flow<List<ScopedMoveRuleEntity>> = rules.map { it.values.toList() }

    override suspend fun insertAllIgnore(entities: List<ScopedMoveRuleEntity>) {
        val current = rules.value.toMutableMap()
        entities.forEach { entity -> current.putIfAbsent(entity.ruleId, entity) }
        rules.value = current
    }

    override suspend fun countAll(): Int = rules.value.size

    override suspend fun getMaxUpdatedAt(): Long = rules.value.values.maxOfOrNull { it.updatedAtEpochMs } ?: 0L

    override suspend fun deleteRuleById(ruleId: String) {
        rules.value = rules.value - ruleId
    }

    override suspend fun deleteRulesByCustomFolderName(folderName: String): Int = 0

    override suspend fun renameCustomFolderInRules(
        oldFolderName: String,
        newFolderName: String,
        updatedAtEpochMs: Long,
    ): Int = 0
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

@Suppress("TooManyFunctions")
private class WaveAm1InMemoryKeywordSortingRuleDao : KeywordSortingRuleDao {
    private val rules = MutableStateFlow<Map<String, KeywordSortingRuleEntity>>(emptyMap())

    private fun Map<String, KeywordSortingRuleEntity>.sortedRules(): List<KeywordSortingRuleEntity> =
        values.sortedWith(
            compareByDescending<KeywordSortingRuleEntity> { it.priority }
                .thenByDescending { it.updatedAtEpochMs },
        )

    override fun observeAll(): Flow<List<KeywordSortingRuleEntity>> = rules.map { it.sortedRules() }

    override fun observeEnabled(): Flow<List<KeywordSortingRuleEntity>> = rules.map { it.sortedRules().filter { rule -> rule.isEnabled } }

    override suspend fun getAllSnapshot(): List<KeywordSortingRuleEntity> = rules.value.sortedRules()

    override suspend fun getEnabledSnapshot(): List<KeywordSortingRuleEntity> = rules.value.sortedRules().filter { it.isEnabled }

    override suspend fun getById(ruleId: String): KeywordSortingRuleEntity? = rules.value[ruleId]

    override suspend fun upsert(entity: KeywordSortingRuleEntity) {
        rules.value = rules.value + (entity.ruleId to entity)
    }

    override suspend fun setEnabled(
        ruleId: String,
        isEnabled: Boolean,
        updatedAtEpochMs: Long,
    ) {
        val existing = rules.value[ruleId] ?: return
        rules.value =
            rules.value + (ruleId to existing.copy(isEnabled = isEnabled, updatedAtEpochMs = updatedAtEpochMs))
    }

    override suspend fun deleteById(ruleId: String) {
        rules.value = rules.value - ruleId
    }

    override suspend fun clearAll() {
        rules.value = emptyMap()
    }

    override suspend fun countAll(): Int = rules.value.size

    override suspend fun getMaxUpdatedAt(): Long = rules.value.values.maxOfOrNull { it.updatedAtEpochMs } ?: 0L

    override suspend fun deleteByCustomFolderName(folderName: String) {
        rules.value = rules.value.filterValues { !it.customFolderName.equals(folderName, ignoreCase = true) }
    }

    override suspend fun renameCustomFolder(
        oldFolderName: String,
        newFolderName: String,
        updatedAtEpochMs: Long,
    ) {
        rules.value =
            rules.value.mapValues { (_, entity) ->
                if (entity.customFolderName.equals(oldFolderName, ignoreCase = true)) {
                    entity.copy(customFolderName = newFolderName, updatedAtEpochMs = updatedAtEpochMs)
                } else {
                    entity
                }
            }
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
