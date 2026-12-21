package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAw3SettingsRulesAndMetadataTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var context: Context
    private lateinit var database: PrivateSmsDatabase

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun `KeywordSortingRulesStore renames and deletes custom folder rules in Room`() =
        runBlocking {
            val roomStore = KeywordSortingRulesStore(database.appMetadataDao(), database.keywordSortingRuleDao())
            val rule =
                SavedKeywordRuleSummary(
                    ruleId = "kw-receipt",
                    keyword = "receipt",
                    matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                    destinationCategory = SmsCategory.PERSONAL,
                    customFolderName = "Receipts",
                    isEnabled = true,
                )
            roomStore.upsertRule(rule, nowMillis = 1_000L)
            val renamed = roomStore.renameCustomFolder("Receipts", "Tax Receipts", nowMillis = 2_000L)
            assertEquals("Tax Receipts", renamed.single().customFolderName)

            val afterDelete = roomStore.deleteRulesByCustomFolderName("tax receipts")
            assertTrue(afterDelete.isEmpty())
        }

    @Test
    fun `SettingsViewModel fallback custom folder rename and delete cleans up keyword sorting rules`() =
        runTest(testDispatcher) {
            val store = KeywordSortingRulesStore(database.appMetadataDao(), database.keywordSortingRuleDao())
            database.customFolderDao().upsertFolder(
                CustomFolderEntity(
                    folderId = "folder-1",
                    displayName = "Receipts",
                    normalizedName = "receipts",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            store.upsertRule(
                SavedKeywordRuleSummary(
                    ruleId = "kw-1",
                    keyword = "invoice",
                    matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                    destinationCategory = SmsCategory.PERSONAL,
                    customFolderName = "Receipts",
                ),
                nowMillis = 1_000L,
            )

            val viewModel = createViewModel(store)
            advanceUntilIdle()
            assertEquals(
                "Receipts",
                viewModel.uiState.value.savedKeywordRules
                    .single()
                    .customFolderName,
            )

            viewModel.onRenameCustomFolder("Receipts", "Tax Receipts")
            advanceUntilIdle()
            assertEquals("Tax Receipts", store.getRules().single().customFolderName)

            viewModel.onDeleteCustomFolder("folder-1", "Tax Receipts")
            advanceUntilIdle()
            assertTrue(store.getRules().isEmpty())
        }

    @Test
    fun `SettingsViewModel onRenameCustomFolder rejects colliding folder rename without overwriting other folder`() =
        runTest(testDispatcher) {
            val store = KeywordSortingRulesStore(database.appMetadataDao(), database.keywordSortingRuleDao())
            database.customFolderDao().upsertFolder(
                CustomFolderEntity(
                    folderId = "folder-bills",
                    displayName = "bills",
                    normalizedName = "bills",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            database.customFolderDao().upsertFolder(
                CustomFolderEntity(
                    folderId = "folder-travel",
                    displayName = "Travel",
                    normalizedName = "travel",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            store.upsertRule(
                SavedKeywordRuleSummary(
                    ruleId = "kw-bills",
                    keyword = "electricity",
                    matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                    destinationCategory = SmsCategory.PERSONAL,
                    customFolderName = "bills",
                ),
                nowMillis = 1_000L,
            )

            val viewModel = createViewModel(store)
            advanceUntilIdle()

            viewModel.onRenameCustomFolder("bills", "TRAVEL")
            advanceUntilIdle()

            val folders = database.customFolderDao().getAllFolders()
            assertEquals(2, folders.size)
            assertEquals("bills", folders.first { it.folderId == "folder-bills" }.displayName)
            assertEquals("Travel", folders.first { it.folderId == "folder-travel" }.displayName)
            assertEquals("bills", store.getRules().single().customFolderName)
            assertEquals(
                context.getString(R.string.settings_status_folder_duplicate_format, "TRAVEL"),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun `SettingsViewModel onRenameCustomFolder allows case-only folder rename and skips missing folder`() =
        runTest(testDispatcher) {
            val store = KeywordSortingRulesStore(database.appMetadataDao(), database.keywordSortingRuleDao())
            database.customFolderDao().upsertFolder(
                CustomFolderEntity(
                    folderId = "folder-bills",
                    displayName = "bills",
                    normalizedName = "bills",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                ),
            )
            store.upsertRule(
                SavedKeywordRuleSummary(
                    ruleId = "kw-bills",
                    keyword = "electricity",
                    matchStrategy = KeywordRuleMatchStrategy.CONTAINS,
                    destinationCategory = SmsCategory.PERSONAL,
                    customFolderName = "bills",
                ),
                nowMillis = 1_000L,
            )

            val viewModel = createViewModel(store)
            advanceUntilIdle()

            viewModel.onRenameCustomFolder("nonexistent", "Other")
            advanceUntilIdle()
            assertNull(viewModel.uiState.value.snackbarEvent)

            viewModel.onRenameCustomFolder("bills", "Bills")
            advanceUntilIdle()

            val renamedFolder = database.customFolderDao().getAllFolders().single()
            assertEquals("folder-bills", renamedFolder.folderId)
            assertEquals("Bills", renamedFolder.displayName)
            assertEquals("bills", renamedFolder.normalizedName)
            assertEquals("Bills", store.getRules().single().customFolderName)
            assertEquals(
                context.getString(R.string.settings_status_folder_renamed_format, "Bills"),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun `settings preference stores preserve createdAtEpochMillis via AppMetadataDao upsertValue`() =
        runBlocking {
            val dao = database.appMetadataDao()
            val experienceStore = SettingsExperiencePreferencesStore(dao)
            experienceStore.setChatFontSize(ChatFontSizeOption.LARGE, nowMillis = 1_000L)
            experienceStore.setChatFontSize(ChatFontSizeOption.EXTRA_LARGE, nowMillis = 2_000L)
            val fontMeta = dao.getByKey(SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE)!!
            assertEquals(ChatFontSizeOption.EXTRA_LARGE.storageValue, fontMeta.metadataValue)
            assertEquals(1_000L, fontMeta.createdAtEpochMillis)
            assertEquals(2_000L, fontMeta.updatedAtEpochMillis)

            experienceStore.setSimpleCharactersEnabled(true, nowMillis = 1_500L)
            experienceStore.setSimpleCharactersEnabled(false, nowMillis = 2_500L)
            val simpleMeta = dao.getByKey(SettingsExperiencePreferencesStore.KEY_SIMPLE_CHARACTERS_ENABLED)!!
            assertEquals("false", simpleMeta.metadataValue)
            assertEquals(1_500L, simpleMeta.createdAtEpochMillis)
            assertEquals(2_500L, simpleMeta.updatedAtEpochMillis)

            val deliveryStore = SmsDeliveryReportPreferencesStore(dao)
            deliveryStore.setEnabled(true, nowMillis = 3_000L)
            deliveryStore.setEnabled(false, nowMillis = 4_000L)
            val deliveryMeta = dao.getByKey(SmsDeliveryReportPreferencesStore.KEY_SMS_DELIVERY_REPORTS_ENABLED)!!
            assertEquals(3_000L, deliveryMeta.createdAtEpochMillis)
            assertEquals(4_000L, deliveryMeta.updatedAtEpochMillis)

            val mmsStore = MmsAutoDownloadPreferencesStore(dao)
            mmsStore.setAutoDownloadMms(false, nowMillis = 5_000L)
            mmsStore.setAutoDownloadMms(true, nowMillis = 6_000L)
            val mmsMeta = dao.getByKey(MmsAutoDownloadPreferencesStore.KEY_MMS_AUTO_DOWNLOAD_ENABLED)!!
            assertEquals(5_000L, mmsMeta.createdAtEpochMillis)
            assertEquals(6_000L, mmsMeta.updatedAtEpochMillis)

            val otpStore = OtpClipboardAutoClearPreferencesStore(dao)
            otpStore.setDelaySeconds(30, nowMillis = 7_000L)
            otpStore.setDelaySeconds(120, nowMillis = 8_000L)
            val otpMeta = dao.getByKey(OtpClipboardAutoClearPreferencesStore.KEY_OTP_CLIPBOARD_AUTO_CLEAR_SECONDS)!!
            assertEquals(7_000L, otpMeta.createdAtEpochMillis)
            assertEquals(8_000L, otpMeta.updatedAtEpochMillis)

            val flagSecureStore = WholeAppFlagSecurePreferencesStore(dao)
            flagSecureStore.setWholeAppFlagSecureEnabled(true, nowMillis = 9_000L)
            flagSecureStore.setWholeAppFlagSecureEnabled(false, nowMillis = 10_000L)
            val flagMeta = dao.getByKey(WholeAppFlagSecurePreferencesStore.KEY_WHOLE_APP_FLAG_SECURE_ENABLED)!!
            assertEquals(9_000L, flagMeta.createdAtEpochMillis)
            assertEquals(10_000L, flagMeta.updatedAtEpochMillis)

            val signatureStore = SmsSignaturePreferencesStore(dao)
            signatureStore.setGlobalSignature("Sent securely", nowMillis = 11_000L)
            signatureStore.setGlobalSignature("Updated sig", nowMillis = 12_000L)
            assertEquals("Updated sig", signatureStore.loadSettings().globalSignature)
            assertEquals(ChatFontSizeOption.EXTRA_LARGE, experienceStore.observePreferences().first().chatFontSize)
        }

    private fun createViewModel(keywordSortingRulesStore: KeywordSortingRulesStore): SettingsViewModel {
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
            customFolderDao = database.customFolderDao(),
            keywordSortingRulesStore = keywordSortingRulesStore,
        )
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

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.INFO")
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
}
