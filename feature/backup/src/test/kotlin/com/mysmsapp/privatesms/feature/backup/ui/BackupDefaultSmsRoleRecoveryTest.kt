package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.R
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.XmlImportOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class BackupDefaultSmsRoleRecoveryTest {
    @get:Rule(order = 0)
    val tempFolder = TemporaryFolder()

    @get:Rule(order = 1)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 2)
    val composeRule = createComposeRule()

    private val viewModelStore = ViewModelStore()

    @Test
    fun roleRequiredBanner_showsSetAsDefaultAction_dispatchesCallback_andMeets48dpTouchTarget() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val expectedMessage = app.getString(R.string.backup_xml_import_role_required, "Private SMS")
        val setAsDefaultLabel = app.getString(R.string.backup_status_set_default_sms)
        val retryLabel = app.getString(R.string.backup_status_retry)
        val dismissLabel = app.getString(R.string.backup_status_dismiss)

        var roleRequestCount = 0
        var retryCount = 0
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            statusMessage = expectedMessage,
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
                        ),
                    onDismissStatusMessage = { dismissCount++ },
                    onRetryFailedOperation = { retryCount++ },
                    onRequestDefaultSmsRole = { roleRequestCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
        composeRule
            .onNodeWithText(setAsDefaultLabel)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.onNodeWithText(retryLabel).assertDoesNotExist()
        composeRule
            .onNodeWithText(dismissLabel)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, roleRequestCount)
        assertEquals(0, retryCount)
        assertEquals(1, dismissCount)
    }

    @Test
    fun nonRoleErrorBanner_preservesRetryLabelAndCallback() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val retryLabel = app.getString(R.string.backup_status_retry)
        val setAsDefaultLabel = app.getString(R.string.backup_status_set_default_sms)

        var roleRequestCount = 0
        var retryCount = 0

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK, dynamicColor = false) {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            statusMessage = "Restore failed because the archive was unreadable.",
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.Restore,
                        ),
                    onRetryFailedOperation = { retryCount++ },
                    onRequestDefaultSmsRole = { roleRequestCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(setAsDefaultLabel).assertDoesNotExist()
        composeRule
            .onNodeWithText(retryLabel)
            .assertIsDisplayed()
            .performClick()

        assertEquals(1, retryCount)
        assertEquals(0, roleRequestCount)
    }

    @Test
    fun roleRequiredMessages_neverContainRoleSmsOrHardcodedBrand_andFormatConfiguredAppName() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val xmlFormatted =
            resolveRoleRequiredMessage(
                resId = R.string.backup_xml_import_role_required,
                fallback = XmlImportOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                resources = app.resources,
                appName = "Private SMS",
            )
        val restoreFormatted =
            resolveRoleRequiredMessage(
                resId = R.string.backup_restore_role_required,
                fallback = RestoreOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                resources = app.resources,
                appName = "Private SMS",
            )
        val xmlFallback =
            resolveRoleRequiredMessage(
                resId = R.string.backup_xml_import_role_required,
                fallback = XmlImportOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                resources = null,
                appName = null,
            )
        val restoreFallback =
            resolveRoleRequiredMessage(
                resId = R.string.backup_restore_role_required,
                fallback = RestoreOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
                resources = null,
                appName = null,
            )

        assertEquals("To import messages, set Private SMS as your default messaging app first.", xmlFormatted)
        assertEquals("To restore messages, set Private SMS as your default messaging app first.", restoreFormatted)

        listOf(
            xmlFormatted,
            restoreFormatted,
            xmlFallback,
            restoreFallback,
            RestoreOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
            XmlImportOutcome.DEFAULT_ROLE_REQUIRED_MESSAGE,
        ).forEach { message ->
            assertFalse("Message must not contain ROLE_SMS: $message", message.contains("ROLE_SMS"))
            assertFalse("Message must not hardcode MySMSApp: $message", message.contains("MySMSApp"))
        }
    }

    @Test
    fun applyRestoreOutcomeState_roleRequired_usesLocalizedResourceAndRequestDefaultSmsRole() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val sources =
            listOf(
                RestoreArchiveSource.DocumentUri("content://test/archive.psmsbak") to null,
                RestoreArchiveSource.DocumentUri("content://test/saf.psmsbak") to "content://tree/backup",
                RestoreArchiveSource.DriveFile(
                    fileId = "drive-1",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    displayName = "drive.psmsbak",
                ) to null,
            )

        sources.forEach { (source, treeUri) ->
            val (updated, keepCredential) =
                applyRestoreOutcomeState(
                    current = BackupSettingsUiState(isRestoring = true),
                    archiveSource = source,
                    credential = BackupUnlockCredential.Passphrase("secret".toCharArray()),
                    outcome = RestoreOutcome.RoleRequired(reason = "raw ROLE_SMS MySMSApp reason"),
                    blobTreeUri = treeUri,
                    resources = app.resources,
                    appName = "Private SMS",
                )

            assertFalse(keepCredential)
            assertFalse(updated.isRestoring)
            assertEquals(BackupStatusKind.ERROR, updated.statusKind)
            assertEquals(BackupRetryOperation.RequestDefaultSmsRole, updated.failedOperation)
            assertEquals(
                "To restore messages, set Private SMS as your default messaging app first.",
                updated.statusMessage,
            )
            assertFalse(updated.statusMessage.orEmpty().contains("ROLE_SMS"))
            assertFalse(updated.statusMessage.orEmpty().contains("MySMSApp"))
        }
    }

    @Test
    fun onBackupSettingsResumed_autoClearsRoleRequiredBannerWhenRoleGranted_evenInOfflineFlavor() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val app = ApplicationProvider.getApplicationContext<Application>()
                var roleHeld = false
                val restoreStore = MutableRoleRestoreStore(canWriteProvider = { roleHeld })
                val viewModel =
                    createViewModel(
                        app = app,
                        restoreStore = restoreStore,
                        dispatcher = dispatcher,
                        isDriveSupported = false,
                        appName = "Private SMS",
                    )
                advanceUntilIdle()

                viewModel.onRequestXmlImport()
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.pendingXmlImportPickerLaunch)
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertEquals(BackupRetryOperation.RequestDefaultSmsRole, viewModel.uiState.value.failedOperation)
                assertEquals(
                    "To import messages, set Private SMS as your default messaging app first.",
                    viewModel.uiState.value.statusMessage,
                )

                // Resuming while role is still missing keeps the banner visible
                viewModel.onBackupSettingsResumed()
                advanceUntilIdle()
                assertEquals(BackupRetryOperation.RequestDefaultSmsRole, viewModel.uiState.value.failedOperation)
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)

                // Grant default SMS role and resume -> banner clears automatically
                roleHeld = true
                viewModel.onBackupSettingsResumed()
                advanceUntilIdle()
                assertNull(viewModel.uiState.value.statusMessage)
                assertEquals(BackupStatusKind.INFO, viewModel.uiState.value.statusKind)
                assertNull(viewModel.uiState.value.failedOperation)
                viewModel.onRequestXmlImport()
                advanceUntilIdle()
                assertTrue(viewModel.uiState.value.pendingXmlImportPickerLaunch)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    @Test
    fun roleRequiredBanner_withoutCallback_hidesPrimaryActionButton() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val message = app.getString(R.string.backup_restore_role_required, "Private SMS")

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.AMOLED, dynamicColor = false) {
                BackupSettingsScreen(
                    state =
                        BackupSettingsUiState(
                            statusMessage = message,
                            statusKind = BackupStatusKind.ERROR,
                            failedOperation = BackupRetryOperation.RequestDefaultSmsRole,
                        ),
                    onRequestDefaultSmsRole = null,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(message).assertIsDisplayed()
        composeRule.onNodeWithTag("status_error_dismiss_button").assertIsDisplayed()
        composeRule.onNodeWithTag("status_error_retry_button").assertDoesNotExist()
    }

    @Test
    fun backupSettingsRoute_tappingSetAsDefaultAndResumingWithRoleGranted_clearsBanner() =
        runTest {
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val app = ApplicationProvider.getApplicationContext<Application>()
                var roleHeld = false
                var roleRequests = 0
                val restoreStore = MutableRoleRestoreStore(canWriteProvider = { roleHeld })
                val viewModel =
                    createViewModel(
                        app = app,
                        restoreStore = restoreStore,
                        dispatcher = dispatcher,
                        isDriveSupported = true,
                        appName = "Private SMS",
                    )
                advanceUntilIdle()

                val testLifecycleOwner =
                    object : LifecycleOwner {
                        val registry = LifecycleRegistry(this)

                        override val lifecycle: Lifecycle
                            get() = registry
                    }
                testLifecycleOwner.registry.currentState = Lifecycle.State.RESUMED

                composeRule.setContent {
                    CompositionLocalProvider(LocalLifecycleOwner provides testLifecycleOwner) {
                        MySmsTheme(themePreference = ThemePreference.LIGHT, dynamicColor = false) {
                            BackupSettingsRoute(
                                viewModel = viewModel,
                                onRequestDefaultSmsRole = { roleRequests++ },
                            )
                        }
                    }
                }
                composeRule.waitForIdle()

                viewModel.onRequestXmlImport()
                advanceUntilIdle()
                assertFalse(viewModel.uiState.value.pendingXmlImportPickerLaunch)
                composeRule.waitForIdle()

                val expectedMessage = app.getString(R.string.backup_xml_import_role_required, "Private SMS")
                val setAsDefaultLabel = app.getString(R.string.backup_status_set_default_sms)

                composeRule.onNodeWithText(expectedMessage).assertIsDisplayed()
                composeRule.onNodeWithText(setAsDefaultLabel).assertIsDisplayed().performClick()
                assertEquals(1, roleRequests)

                // Simulate returning from system default SMS dialog after granting the role
                roleHeld = true
                composeRule.runOnUiThread {
                    testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
                    testLifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
                }
                composeRule.waitForIdle()

                composeRule.onNodeWithText(expectedMessage).assertDoesNotExist()
                composeRule.onNodeWithText(setAsDefaultLabel).assertDoesNotExist()
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun createViewModel(
        app: Application,
        restoreStore: SmsRestoreStore,
        dispatcher: CoroutineDispatcher,
        isDriveSupported: Boolean,
        appName: String,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val configRepo = FakeBackupConfigRepository()
        val dispatchers =
            object : DispatcherProvider {
                override val io = dispatcher
                override val default = dispatcher
                override val main = dispatcher
            }
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator =
                    BackupOrchestrator(
                        configRepository = configRepo,
                        safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger),
                        driveSyncClient = NoOpDriveSyncClient,
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                restoreManager =
                    BackupRestoreManager(
                        store = restoreStore,
                        logger = logger,
                        dispatcherProvider = dispatchers,
                    ),
                dispatcherProvider = dispatchers,
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = isDriveSupported,
                        ioDispatcher = dispatcher,
                        appName = appName,
                    ),
                resources = app.resources,
            ),
        )
    }

    private class MutableRoleRestoreStore(
        private val canWriteProvider: () -> Boolean,
        private val delegate: InMemorySmsRestoreStore = InMemorySmsRestoreStore(),
    ) : SmsRestoreStore by delegate {
        override fun canWriteSmsToDevice(): Boolean = canWriteProvider()
    }
}
