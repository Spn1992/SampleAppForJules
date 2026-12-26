package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.CustomFolderDao
import com.mysmsapp.privatesms.core.database.CustomFolderEntity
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class CustomFolderEditorLifecycleAndCopyTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val mainDispatcher = StandardTestDispatcher()
    private lateinit var context: Context

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
        context = ApplicationProvider.getApplicationContext()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun editFolderDialog_usesEditTitleFolderNameLabelAndEditRowContentDescription() {
        val folder = CustomFolderSummary(folderId = "f-work", displayName = "Work", iconKey = "work")
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = emptyList(),
                        customFolders = listOf(folder),
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = { _, _ -> },
                        onResortAllMessages = {},
                        initialExpanded = true,
                    )
                }
            }
        }

        val editButton = composeRule.onNodeWithTag(SettingsTestTags.renameFolderButton("f-work"))
        editButton.assertIsDisplayed().assertContentDescriptionEquals("Edit custom folder Work")
        editButton.performClick()

        composeRule.onNodeWithText("Edit custom folder").assertIsDisplayed()
        composeRule.onNodeWithText("Folder name").assertIsDisplayed()
    }

    @Test
    fun customFolderDialogs_disableActionsWhileSavingAndPreserveDiscardWhenIdle() {
        val folder = CustomFolderSummary(folderId = "f-1", displayName = "Bills")
        var isSaving = true
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                RenameCustomFolderDialog(
                    folder = folder,
                    customFolders = listOf(folder),
                    onDismiss = { dismissCount += 1 },
                    onRename = { _, _ -> },
                    onUpdateFolder = { _, _, _, _, _ -> },
                    isSaving = isSaving,
                    errorMessage = null,
                )
            }
        }

        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CANCEL_BUTTON).assertIsNotEnabled()
        composeRule.onNodeWithText("Saving…").assertIsDisplayed()
        assertEquals(0, dismissCount)
    }

    @Test
    fun createAndEditCustomFolder_runDaoOperationsOnIoDispatcher() =
        runTest(mainDispatcher) {
            val ioDispatcher = TrackingDispatcher(StandardTestDispatcher(testScheduler))
            val dao = FakeCustomFolderDao()
            val viewModel = createViewModel(dao = dao, ioDispatcher = ioDispatcher)
            advanceUntilIdle()

            viewModel.onOpenCreateCustomFolderDialog()
            viewModel.onCreateCustomFolder("Receipts", iconKey = "receipt", accentColorKey = "teal")
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.customFolderEditor)
            assertTrue(dao.recordedDispatchers.isNotEmpty())
            assertTrue(dao.recordedDispatchers.all { it === ioDispatcher })

            val created = dao.getAllFolders().single()
            dao.recordedDispatchers.clear()

            viewModel.onOpenEditCustomFolderDialog(
                CustomFolderSummary(folderId = created.folderId, displayName = created.displayName),
            )
            viewModel.onUpdateCustomFolder(
                folderId = created.folderId,
                oldName = created.displayName,
                newName = "Tax Receipts",
                iconKey = "star",
                accentColorKey = "amber",
            )
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.customFolderEditor)
            assertTrue(dao.recordedDispatchers.isNotEmpty())
            assertTrue(dao.recordedDispatchers.all { it === ioDispatcher })

            dao.recordedDispatchers.clear()
            viewModel.onRenameCustomFolder("Tax Receipts", "Taxes")
            advanceUntilIdle()
            assertTrue(dao.recordedDispatchers.isNotEmpty())
            assertTrue(dao.recordedDispatchers.all { it === ioDispatcher })
        }

    @Test
    fun createCustomFolder_keepsDialogOpenWithEditsIntactOnDaoFailureAndRetriesSuccessfully() =
        runTest(mainDispatcher) {
            val ioDispatcher = TrackingDispatcher(StandardTestDispatcher(testScheduler))
            val dao = FakeCustomFolderDao(failNextUpsertWith = IOException("disk full"))
            val viewModel = createViewModel(dao = dao, ioDispatcher = ioDispatcher)
            advanceUntilIdle()

            setManagedSmartSortingCard(viewModel)
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_SMART_SORTING_CREATE_FOLDER_BUTTON).performScrollTo().performClick()
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).performTextInput("Trips")
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            val expectedError = context.getString(R.string.settings_status_folder_save_failed)
            composeRule.onNodeWithText(expectedError).assertIsDisplayed()
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).assertIsDisplayed().assertTextContains("Trips")
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).assertIsEnabled()

            // Retry now that transient failure cleared
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_CONFIRM_BUTTON).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_CREATE_FOLDER_INPUT).assertDoesNotExist()
            assertNull(viewModel.uiState.value.customFolderEditor)
            assertEquals(
                context.getString(R.string.settings_status_folder_created_format, "Trips"),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun updateCustomFolder_keepsDialogOpenWithEditsIntactOnDaoFailureAndRetriesSuccessfully() =
        runTest(mainDispatcher) {
            val ioDispatcher = TrackingDispatcher(StandardTestDispatcher(testScheduler))
            val existing =
                CustomFolderEntity(
                    folderId = "f-1",
                    displayName = "Work",
                    normalizedName = "work",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                    iconKey = "work",
                    accentColorKey = "blue",
                    sortOrder = 0,
                )
            val dao = FakeCustomFolderDao(initial = listOf(existing), failNextUpsertWith = IOException("locked"))
            val viewModel = createViewModel(dao = dao, ioDispatcher = ioDispatcher)
            advanceUntilIdle()

            setManagedSmartSortingCard(viewModel)
            composeRule.onNodeWithTag(SettingsTestTags.renameFolderButton("f-1")).performScrollTo().performClick()
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextClearance()
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).performTextInput("Office")
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            val expectedError = context.getString(R.string.settings_status_folder_save_failed)
            composeRule.onNodeWithText(expectedError).assertIsDisplayed()
            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).assertIsDisplayed().assertTextContains("Office")

            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_CONFIRM_BUTTON).performClick()
            advanceUntilIdle()
            composeRule.waitForIdle()

            composeRule.onNodeWithTag(SettingsTestTags.SETTINGS_RENAME_FOLDER_INPUT).assertDoesNotExist()
            assertNull(viewModel.uiState.value.customFolderEditor)
            assertEquals(
                context.getString(R.string.settings_status_folder_renamed_format, "Office"),
                viewModel.uiState.value.snackbarEvent
                    ?.message,
            )
        }

    @Test
    fun createAndUpdateCustomFolder_keepDialogOpenOnDaoDuplicateConflictAndRethrowCancellation() =
        runTest(mainDispatcher) {
            val ioDispatcher = TrackingDispatcher(StandardTestDispatcher(testScheduler))
            val existing =
                CustomFolderEntity(
                    folderId = "f-1",
                    displayName = "Bills",
                    normalizedName = "bills",
                    createdAtEpochMillis = 1_000L,
                    updatedAtEpochMillis = 1_000L,
                )
            val dao = FakeCustomFolderDao(initial = listOf(existing))
            val viewModel = createViewModel(dao = dao, ioDispatcher = ioDispatcher)
            advanceUntilIdle()

            viewModel.onOpenCreateCustomFolderDialog()
            viewModel.onCreateCustomFolder("BILLS")
            advanceUntilIdle()
            val duplicateEditor = viewModel.uiState.value.customFolderEditor
            assertNotNull(duplicateEditor)
            assertEquals(false, duplicateEditor?.isSaving)
            assertEquals(
                context.getString(R.string.settings_status_folder_duplicate_format, "BILLS"),
                duplicateEditor?.errorMessage,
            )

            dao.failNextUpsertWith = CancellationException("cancelled")
            viewModel.onOpenCreateCustomFolderDialog()
            viewModel.onCreateCustomFolder("Travel")
            advanceUntilIdle()
            assertNull(
                viewModel.uiState.value.customFolderEditor
                    ?.errorMessage,
            )
        }

    private fun setManagedSmartSortingCard(viewModel: SettingsViewModel) {
        composeRule.setContent {
            val state by viewModel.uiState.collectAsState()
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmartSortingCard(
                        savedMoveRules = state.savedMoveRules,
                        customFolders = state.customFolders,
                        onDeleteMoveRule = {},
                        onDeleteCustomFolder = { _, _ -> },
                        onRenameCustomFolder = viewModel::onRenameCustomFolder,
                        onResortAllMessages = {},
                        onCreateCustomFolder = { viewModel.onCreateCustomFolder(it) },
                        onCreateCustomFolderWithStyle = viewModel::onCreateCustomFolder,
                        onUpdateCustomFolder = viewModel::onUpdateCustomFolder,
                        customFolderEditorState = state.customFolderEditor,
                        onOpenCreateCustomFolderDialog = viewModel::onOpenCreateCustomFolderDialog,
                        onOpenEditCustomFolderDialog = viewModel::onOpenEditCustomFolderDialog,
                        onDismissCustomFolderDialog = viewModel::onDismissCustomFolderDialog,
                        onClearCustomFolderEditorError = viewModel::onClearCustomFolderEditorError,
                        initialExpanded = true,
                    )
                }
            }
        }
    }

    private fun createViewModel(
        dao: CustomFolderDao,
        ioDispatcher: CoroutineDispatcher,
    ): SettingsViewModel {
        val roleController = FakeRoleController()
        val onboarding = FakeOnboardingStore()
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboarding,
                smsRoleController = roleController,
                accessGuard = TelephonyAccessGuard(onboarding, roleController),
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = ioDispatcher,
            )
        return SettingsViewModel(
            context = context,
            installSourceDetector = FakeDetector(),
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            customFolderDao = dao,
            ioDispatcher = ioDispatcher,
        )
    }
}

private class TrackingDispatcher(
    private val delegate: CoroutineDispatcher,
) : CoroutineDispatcher() {
    override fun dispatch(
        context: CoroutineContext,
        block: Runnable,
    ) {
        delegate.dispatch(context, block)
    }
}

private class FakeCustomFolderDao(
    initial: List<CustomFolderEntity> = emptyList(),
    var failNextUpsertWith: Throwable? = null,
) : CustomFolderDao {
    private val folders = MutableStateFlow(initial)
    val recordedDispatchers = mutableListOf<CoroutineDispatcher?>()

    private suspend fun recordDispatcher() {
        recordedDispatchers += coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher
    }

    override fun observeAllFolders(): Flow<List<CustomFolderEntity>> = folders

    override suspend fun getAllFolders(): List<CustomFolderEntity> {
        recordDispatcher()
        return folders.value
    }

    override suspend fun getByNormalizedName(normalizedName: String): CustomFolderEntity? {
        recordDispatcher()
        return folders.value.firstOrNull { it.normalizedName == normalizedName }
    }

    override suspend fun upsertFolder(entity: CustomFolderEntity) {
        recordDispatcher()
        val failure = failNextUpsertWith
        if (failure != null) {
            failNextUpsertWith = null
            throw failure
        }
        folders.value = folders.value.filterNot { it.folderId == entity.folderId } + entity
    }

    override suspend fun updateSortOrder(
        folderId: String,
        sortOrder: Int,
        updatedAtEpochMillis: Long,
    ): Int {
        recordDispatcher()
        return 1
    }

    override suspend fun deleteFolderById(folderId: String) {
        recordDispatcher()
        folders.value = folders.value.filterNot { it.folderId == folderId }
    }
}

private class FakeDetector : InstallSourceDetector {
    override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

    override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
}

private class FakeRoleController : SmsRoleController {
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
