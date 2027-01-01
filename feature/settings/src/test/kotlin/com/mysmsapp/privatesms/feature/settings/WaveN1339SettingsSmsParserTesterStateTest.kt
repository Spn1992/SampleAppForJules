package com.mysmsapp.privatesms.feature.settings

import android.content.Intent
import android.os.Build
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleDao
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleEntity
import com.mysmsapp.privatesms.core.database.CustomSmsParserRuleRepository
import com.mysmsapp.privatesms.core.database.OfflinePassbookRepository
import com.mysmsapp.privatesms.core.database.PassbookDao
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DetectedNumericCandidate
import com.mysmsapp.privatesms.core.model.ExtractionMatchSource
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.PassbookSmsRecord
import com.mysmsapp.privatesms.core.model.SmsExtractionDiagnostic
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import com.mysmsapp.privatesms.intelligence.extractors.PassbookLedgerEngine
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.lang.reflect.Proxy

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1339SettingsSmsParserTesterStateTest {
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
    fun `smsParserTester retains state in ViewModel and never writes sensitive SMS text to SavedStateHandle`() =
        runTest(testDispatcher) {
            val savedStateHandle = SavedStateHandle()
            val viewModel =
                createViewModel(
                    savedStateHandle = savedStateHandle,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            viewModel.onOpenSmsParserTester()
            viewModel.onSmsParserTesterSenderChanged("VM-HDFCBK-S")
            viewModel.onSmsParserTesterBodyChanged("Rs 1200.00 debited from A/c XX4321. Avl Bal Rs 9800.00")
            viewModel.onRunSmsParserTesterDiagnosis()
            advanceUntilIdle()

            val tester = viewModel.uiState.value.smsParserTester
            assertTrue(tester.isOpen)
            assertEquals("VM-HDFCBK-S", tester.sender)
            assertTrue(tester.body.contains("1200.00"))
            assertNotNull(tester.diagnostic)
            assertFalse(tester.isDiagnosing)

            // Sensitive SMS text must NEVER be persisted into SavedStateHandle.
            val serializedValues = savedStateHandle.keys().mapNotNull { savedStateHandle.get<Any?>(it)?.toString() }
            assertTrue(
                "SavedStateHandle must not contain sensitive SMS sender/body",
                serializedValues.none { it.contains("HDFCBK") || it.contains("1200.00") || it.contains("XX4321") },
            )
        }

    @Test
    fun `smsParserTester clears selection and inline form on recent select body edit run click and dismiss`() =
        runTest(testDispatcher) {
            val viewModel = createViewModel(ioDispatcher = testDispatcher)
            advanceUntilIdle()

            val multiCandidateSms =
                PassbookSmsRecord(
                    smsId = "sms-multi",
                    senderAddress = "VM-HDFCBK-S",
                    body = "Spent Rs 1200.00 on card XX1234. Avl Bal Rs 9800.00",
                    timestampEpochMillis = 1_700_000_000_000L,
                )
            val singleCandidateSms =
                PassbookSmsRecord(
                    smsId = "sms-single",
                    senderAddress = "VM-ICICIB-S",
                    body = "Debited Rs 450.00 at CoffeeShop",
                    timestampEpochMillis = 1_700_000_010_000L,
                )

            viewModel.onOpenSmsParserTester()
            viewModel.onSelectRecentSmsForParserTester(multiCandidateSms)
            advanceUntilIdle()

            val firstDiagnostic = viewModel.uiState.value.smsParserTester.diagnostic
            assertNotNull(firstDiagnostic)
            val secondCandidateIndex = firstDiagnostic!!.numericCandidates.last().index

            viewModel.onToggleSmsParserTesterAmountIndex(secondCandidateIndex)
            viewModel.onOpenSmsParserTesterInlineRuleForm()
            assertEquals(secondCandidateIndex, viewModel.uiState.value.smsParserTester.selectedAmountIndex)
            assertTrue(viewModel.uiState.value.smsParserTester.showInlineRuleForm)

            // Switching to another recent SMS atomically clears stale selection & inline form.
            viewModel.onSelectRecentSmsForParserTester(singleCandidateSms)
            assertNull(viewModel.uiState.value.smsParserTester.selectedAmountIndex)
            assertFalse(viewModel.uiState.value.smsParserTester.showInlineRuleForm)
            assertFalse(viewModel.uiState.value.smsParserTester.ruleSaved)
            assertNull(viewModel.uiState.value.smsParserTester.ruleError)
            advanceUntilIdle()

            // Editing body atomically clears selection & inline form.
            viewModel.onToggleSmsParserTesterAmountIndex(0)
            viewModel.onOpenSmsParserTesterInlineRuleForm()
            viewModel.onSmsParserTesterBodyChanged("Debited Rs 700.00 at Store")
            assertNull(viewModel.uiState.value.smsParserTester.selectedAmountIndex)
            assertFalse(viewModel.uiState.value.smsParserTester.showInlineRuleForm)

            // Running diagnosis atomically clears selection & inline form.
            viewModel.onToggleSmsParserTesterAmountIndex(0)
            viewModel.onOpenSmsParserTesterInlineRuleForm()
            viewModel.onRunSmsParserTesterDiagnosis()
            assertNull(viewModel.uiState.value.smsParserTester.selectedAmountIndex)
            assertFalse(viewModel.uiState.value.smsParserTester.showInlineRuleForm)
            advanceUntilIdle()

            // Dismissing clears all sensitive tester state.
            viewModel.onDismissSmsParserTester()
            val dismissed = viewModel.uiState.value.smsParserTester
            assertFalse(dismissed.isOpen)
            assertEquals("", dismissed.sender)
            assertEquals("", dismissed.body)
            assertNull(dismissed.diagnostic)
            assertNull(dismissed.selectedAmountIndex)
        }

    @Test
    fun `resolveValidAmountTokenIndex drops out-of-range index and saved rule writes null`() =
        runTest(testDispatcher) {
            val savedEntities = mutableListOf<CustomSmsParserRuleEntity>()
            val fakeRuleRepo =
                CustomSmsParserRuleRepository(
                    dao = FakeCustomSmsParserRuleDao(savedEntities),
                    ledgerEngine = PassbookLedgerEngine(),
                )
            val viewModel =
                createViewModel(
                    customSmsParserRuleRepository = fakeRuleRepo,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            val singleDiagnostic =
                SmsExtractionDiagnostic(
                    transaction = null,
                    rejectionReason = null,
                    matchSource = ExtractionMatchSource.BUILT_IN,
                    numericCandidates =
                        listOf(
                            DetectedNumericCandidate(
                                index = 0,
                                rawText = "450.00",
                                startIndex = 11,
                                endExclusive = 17,
                                parsedMinorUnits = 45_000L,
                            ),
                        ),
                )
            assertNull(resolveValidAmountTokenIndex(selectedAmountIndex = 2, diagnostic = singleDiagnostic))
            assertEquals(0, resolveValidAmountTokenIndex(selectedAmountIndex = 0, diagnostic = singleDiagnostic))

            // Force an out-of-range index via direct toggle then save on a single-candidate SMS.
            viewModel.onOpenSmsParserTester()
            viewModel.onSmsParserTesterSenderChanged("VM-ICICIB-S")
            viewModel.onSmsParserTesterBodyChanged("Debited Rs 450.00 at Cafe")
            viewModel.onRunSmsParserTesterDiagnosis()
            advanceUntilIdle()

            viewModel.onToggleSmsParserTesterAmountIndex(99)
            viewModel.onOpenSmsParserTesterInlineRuleForm()
            viewModel.onSaveSmsParserTesterCustomRule()
            advanceUntilIdle()

            assertEquals(1, savedEntities.size)
            assertNull(
                "Out-of-range selectedAmountIndex must be sanitized to null when saving custom rule",
                savedEntities.single().amountTokenIndex,
            )
            assertTrue(viewModel.uiState.value.smsParserTester.ruleSaved)
        }

    @Test
    fun `financeLock cancels tester state and wipes sensitive fields while keeping sheet lock-aware`() =
        runTest(testDispatcher) {
            val financeManager =
                FinanceAuthSessionManager(
                    pinStore = InMemoryFinancePinStore(),
                    pbkdf2Iterations = 10_000,
                )
            financeManager.awaitHydration()
            financeManager.configureFinancePin("654321".toCharArray())
            financeManager.setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            financeManager.flushPendingPersistence()

            val passbookRepository =
                OfflinePassbookRepository(
                    createSnapshotPassbookDao {
                        listOf(sampleSmsMeta(smsId = "sms-1", sender = "VM-HDFCBK-S", body = "Rs 1200 debited"))
                    },
                )
            val viewModel =
                createViewModel(
                    financeAuthSessionManager = financeManager,
                    passbookRepository = passbookRepository,
                    ioDispatcher = testDispatcher,
                )
            advanceUntilIdle()

            viewModel.onOpenSmsParserTester()
            viewModel.onSmsParserTesterSenderChanged("VM-HDFCBK-S")
            viewModel.onSmsParserTesterBodyChanged("Rs 1200 debited from account")
            viewModel.onRunSmsParserTesterDiagnosis()
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.smsParserTester.diagnostic)

            financeManager.lockSession()
            advanceUntilIdle()

            assertTrue(viewModel.uiState.value.isFinanceLockedForParserTester)
            val lockedTester = viewModel.uiState.value.smsParserTester
            assertTrue(lockedTester.isOpen)
            assertEquals("", lockedTester.sender)
            assertEquals("", lockedTester.body)
            assertNull(lockedTester.diagnostic)
            assertNull(lockedTester.selectedAmountIndex)
            assertFalse(lockedTester.isDiagnosing)
            assertFalse(lockedTester.showInlineRuleForm)
        }

    @Test
    fun `smsParserTesterSheet disables run on blank body shows progress while diagnosing and retains state across recreation`() {
        val restorationTester = StateRestorationTester(composeRule)
        val viewModel = createViewModel(ioDispatcher = Dispatchers.Unconfined)
        viewModel.onOpenSmsParserTester()

        restorationTester.setContent {
            MySmsTheme {
                val uiState by viewModel.uiState.collectAsState()
                SettingsSmsParserTesterSheet(
                    state = uiState.smsParserTester,
                    isFinanceLocked = false,
                    recentLocalSms = emptyList(),
                    onLoadRecentLocalSms = {},
                    onSelectRecentSms = viewModel::onSelectRecentSmsForParserTester,
                    onSenderChange = viewModel::onSmsParserTesterSenderChanged,
                    onBodyChange = viewModel::onSmsParserTesterBodyChanged,
                    onRunDiagnosis = viewModel::onRunSmsParserTesterDiagnosis,
                    onToggleAmountIndex = viewModel::onToggleSmsParserTesterAmountIndex,
                    onOpenInlineRuleForm = viewModel::onOpenSmsParserTesterInlineRuleForm,
                    onDebitKeywordsChange = viewModel::onSmsParserTesterDebitKeywordsChanged,
                    onCreditKeywordsChange = viewModel::onSmsParserTesterCreditKeywordsChanged,
                    onSaveCustomRule = viewModel::onSaveSmsParserTesterCustomRule,
                    onDismiss = viewModel::onDismissSmsParserTester,
                )
            }
        }
        composeRule.waitForIdle()

        // Blank body -> RUN_BUTTON disabled.
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON).assertIsNotEnabled()

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).performTextInput("VM-HDFCBK-S")
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT).performTextInput("Rs 500.00 debited")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON).assertIsEnabled()

        // Emulate Activity recreation (Compose tree recreated while ViewModel survives).
        restorationTester.emulateSavedInstanceStateRestore()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.SENDER_INPUT).assertTextContains("VM-HDFCBK-S")
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.BODY_INPUT).assertTextContains("Rs 500.00 debited")
    }

    @Test
    fun `smsParserTesterSheet disables run button and shows progress indicator while diagnosing`() {
        composeRule.setContent {
            MySmsTheme {
                SettingsSmsParserTesterSheet(
                    state =
                        SmsParserTesterUiState(
                            isOpen = true,
                            sender = "VM-HDFCBK-S",
                            body = "Rs 500.00 debited",
                            isDiagnosing = true,
                        ),
                    isFinanceLocked = false,
                    recentLocalSms = emptyList(),
                    onLoadRecentLocalSms = {},
                    onSelectRecentSms = {},
                    onSenderChange = {},
                    onBodyChange = {},
                    onRunDiagnosis = {},
                    onToggleAmountIndex = {},
                    onOpenInlineRuleForm = {},
                    onDebitKeywordsChange = {},
                    onCreditKeywordsChange = {},
                    onSaveCustomRule = {},
                    onDismiss = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(SettingsSmsParserTesterTestTags.RUN_PROGRESS, useUnmergedTree = true).assertIsDisplayed()
    }

    private fun createViewModel(
        financeAuthSessionManager: FinanceAuthSessionManager? = null,
        passbookRepository: OfflinePassbookRepository? = null,
        customSmsParserRuleRepository: CustomSmsParserRuleRepository? = null,
        savedStateHandle: SavedStateHandle = SavedStateHandle(),
        ioDispatcher: CoroutineDispatcher = testDispatcher,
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
                ioDispatcher = ioDispatcher,
            )
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = FakeInstallSourceDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            financeAuthSessionManager = financeAuthSessionManager,
            passbookRepository = passbookRepository,
            customSmsParserRuleRepository = customSmsParserRuleRepository,
            ioDispatcher = ioDispatcher,
            defaultDispatcher = ioDispatcher,
            savedStateHandle = savedStateHandle,
        )
    }

    private class FakeCustomSmsParserRuleDao(
        private val saved: MutableList<CustomSmsParserRuleEntity>,
    ) : CustomSmsParserRuleDao {
        private val flow = MutableStateFlow<List<CustomSmsParserRuleEntity>>(emptyList())

        override fun observeAll(): Flow<List<CustomSmsParserRuleEntity>> = flow

        override suspend fun getAllSnapshot(): List<CustomSmsParserRuleEntity> = saved.toList()

        override suspend fun getEnabledSnapshot(): List<CustomSmsParserRuleEntity> = saved.filter { it.enabled }

        override suspend fun getById(ruleId: String): CustomSmsParserRuleEntity? = saved.firstOrNull { it.ruleId == ruleId }

        override suspend fun getByIds(ruleIds: List<String>): List<CustomSmsParserRuleEntity> = saved.filter { it.ruleId in ruleIds }

        override suspend fun upsert(entity: CustomSmsParserRuleEntity) {
            saved.removeAll { it.ruleId == entity.ruleId }
            saved.add(entity)
            flow.value = saved.toList()
        }

        override suspend fun upsertAll(entities: List<CustomSmsParserRuleEntity>) {
            entities.forEach { upsert(it) }
        }

        override suspend fun setEnabled(
            ruleId: String,
            enabled: Boolean,
            updatedAtEpochMillis: Long,
        ): Int {
            val idx = saved.indexOfFirst { it.ruleId == ruleId }
            if (idx < 0) return 0
            saved[idx] = saved[idx].copy(enabled = enabled, updatedAtEpochMillis = updatedAtEpochMillis)
            flow.value = saved.toList()
            return 1
        }

        override suspend fun deleteById(ruleId: String): Int {
            val removed = saved.removeAll { it.ruleId == ruleId }
            flow.value = saved.toList()
            return if (removed) 1 else 0
        }
    }

    private fun createSnapshotPassbookDao(onGetAllMessagesSnapshot: suspend () -> List<SmsMessageMetaEntity>): PassbookDao {
        val unsupportedDelegate =
            Proxy.newProxyInstance(
                PassbookDao::class.java.classLoader,
                arrayOf(PassbookDao::class.java),
            ) { _, method, _ ->
                throw UnsupportedOperationException("Unexpected PassbookDao call: ${method.name}")
            } as PassbookDao

        return object : PassbookDao by unsupportedDelegate {
            override suspend fun getAllMessagesSnapshot(): List<SmsMessageMetaEntity> = onGetAllMessagesSnapshot()

            override suspend fun getRecentMessagesSnapshot(limit: Int): List<SmsMessageMetaEntity> =
                onGetAllMessagesSnapshot()
                    .sortedByDescending { it.timestampEpochMillis }
                    .take(limit)
        }
    }

    private fun sampleSmsMeta(
        smsId: String,
        sender: String,
        body: String,
        timestampEpochMillis: Long = 1_700_000_000_000L,
    ): SmsMessageMetaEntity =
        SmsMessageMetaEntity(
            smsId = smsId,
            senderAddress = sender,
            previewBody = body,
            timestampEpochMillis = timestampEpochMillis,
            simSlot = 0,
            category = "TRANSACTIONAL",
            createdAt = timestampEpochMillis,
            updatedAt = timestampEpochMillis,
        )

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

        override suspend fun markOnboardingCompleted() = Unit
    }
}
