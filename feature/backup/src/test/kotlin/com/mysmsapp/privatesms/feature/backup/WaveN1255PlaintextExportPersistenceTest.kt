package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.common.ExportDateRangePreset
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupRetryOperation
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.BackupWaveU2TestTags
import com.mysmsapp.privatesms.feature.backup.ui.PendingPlaintextExportRequest
import com.mysmsapp.privatesms.feature.backup.ui.PendingPlaintextExportRequestSaver
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class WaveN1255PlaintextExportPersistenceTest {
    class ConfigChangeAwareTestActivity : FragmentActivity() {
        var simulateConfigChange: Boolean = false

        override fun isChangingConfigurations(): Boolean = simulateConfigChange || super.isChangingConfigurations()
    }

    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ConfigChangeAwareTestActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ConfigChangeAwareTestActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()

    @Test
    fun pendingPlaintextExportRequestSaver_roundTripsAllFieldsAndHandlesInvalidPayloads() {
        val allowAll = SaverScope { true }
        val request =
            PendingPlaintextExportRequest(
                format = PlaintextExportFormat.XML,
                includeVaultAndTrash = true,
                dateRange = ExportDateRangeFilter.custom(1_700_000_000_000L, 1_700_100_000_000L),
                includeMmsMedia = false,
                includedThreadIds = setOf(11L, 42L),
            )
        val saved = with(PendingPlaintextExportRequestSaver) { allowAll.save(request) }
        assertEquals(request, PendingPlaintextExportRequestSaver.restore(saved!!))

        val nullSaved = with(PendingPlaintextExportRequestSaver) { allowAll.save(null) }
        assertNull(nullSaved)
        assertNull(PendingPlaintextExportRequestSaver.restore(emptyList<Any?>()))

        val corrupt =
            PendingPlaintextExportRequestSaver.restore(
                listOf("UNKNOWN_FORMAT", true, ExportDateRangePreset.ALL_MESSAGES.name, null, null, true, longArrayOf()),
            )
        assertNull(corrupt)
    }

    @Test
    fun onExportPlaintextToStream_expiredAuthDeletesEmptySafDestinationAndSurfacesRetryableError() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val viewModel = createViewModel(dispatcher)
                advanceUntilIdle()

                val deletedEmptyDoc = AtomicBoolean(false)
                val output = ByteArrayOutputStream()
                viewModel.onExportPlaintextToStream(
                    format = PlaintextExportFormat.JSON,
                    includeVaultAndTrash = false,
                    openOutputStream = { output },
                    onDeleteEmptyDestination = { deletedEmptyDoc.set(true) },
                )
                advanceUntilIdle()

                assertTrue("Expired auth must delete orphaned SAF destination", deletedEmptyDoc.get())
                assertEquals(0, output.size())
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertEquals(BackupRetryOperation.PlaintextExport, viewModel.uiState.value.failedOperation)
                assertTrue(
                    viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("Verify your identity", ignoreCase = true),
                )
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun onPlaintextExportOrphanedDestination_deletesEmptySafFileAndSetsRetryableError() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val viewModel = createViewModel(dispatcher)
                advanceUntilIdle()
                viewModel.onPlaintextExportAuthenticated()

                val deletedEmptyDoc = AtomicBoolean(false)
                viewModel.onPlaintextExportOrphanedDestination(
                    onDeleteEmptyDestination = { deletedEmptyDoc.set(true) },
                )
                advanceUntilIdle()

                assertTrue("Orphaned destination handler must delete empty SAF file", deletedEmptyDoc.get())
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertEquals(BackupRetryOperation.PlaintextExport, viewModel.uiState.value.failedOperation)
                assertTrue(
                    viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("could not be resumed", ignoreCase = true),
                )
                assertFalse(viewModel.uiState.value.showPlaintextExportDialog)
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun backupSettingsRoute_preservesPendingExportAndAuthAcrossConfigChangeRecreation() {
        val viewModel = createViewModel(Dispatchers.IO)
        val outputFile = File(tempFolder.root, "recreated-plaintext-export.txt")
        val deferredRegistry = DeferredPlaintextExportRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = deferredRegistry
            }
        val restorationTester = StateRestorationTester(composeRule)

        try {
            composeRule.runOnUiThread { viewModel.onPlaintextExportAuthenticated() }
            restorationTester.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MySmsTheme {
                        BackupSettingsRoute(viewModel = viewModel)
                    }
                }
            }
            composeRule.waitForIdle()

            composeRule
                .onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN)
                .performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { deferredRegistry.lastPlaintextLaunchRequestCode != null }

            composeRule.activity.simulateConfigChange = true
            restorationTester.emulateSavedInstanceStateRestore()
            composeRule.activity.simulateConfigChange = false
            composeRule.waitForIdle()

            val requestCode = deferredRegistry.lastPlaintextLaunchRequestCode!!
            composeRule.runOnUiThread {
                deferredRegistry.dispatchResultUri(requestCode, Uri.fromFile(outputFile))
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) { outputFile.exists() && outputFile.length() > 0L }
            assertTrue(outputFile.readText().contains("Plaintext export sample"))
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun backupSettingsRoute_revokesAuthOnRealNavigationDisposalAndDeletesOrphanedSafFile() {
        val authority = "com.mysmsapp.privatesms.test.waven1255.backup.orphan"
        val providerInfo = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(OrphanBackupSafProvider::class.java).create(providerInfo).get()
        val viewModel = createViewModel(Dispatchers.IO)
        val deferredRegistry = DeferredPlaintextExportRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry = deferredRegistry
            }
        var showScreen by mutableStateOf(true)
        try {
            composeRule.runOnUiThread { viewModel.onPlaintextExportAuthenticated() }
            composeRule.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MySmsTheme { if (showScreen) BackupSettingsRoute(viewModel = viewModel) }
                }
            }
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(BackupWaveU2TestTags.EXPORT_PLAINTEXT_CONFIRM_BTN).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { deferredRegistry.lastPlaintextLaunchRequestCode != null }

            composeRule.activity.simulateConfigChange = false
            composeRule.runOnUiThread { showScreen = false }
            composeRule.waitForIdle()

            val revokedDeleteCalled = AtomicBoolean(false)
            viewModel.onExportPlaintextToStream(
                format = PlaintextExportFormat.JSON,
                includeVaultAndTrash = false,
                openOutputStream = { ByteArrayOutputStream() },
                onDeleteEmptyDestination = { revokedDeleteCalled.set(true) },
            )
            composeRule.waitUntil(timeoutMillis = 3_000L) { revokedDeleteCalled.get() }
            assertTrue("Real navigation disposal must revoke plaintext export auth", revokedDeleteCalled.get())

            composeRule.runOnUiThread { showScreen = true }
            composeRule.waitForIdle()
            composeRule.runOnUiThread {
                deferredRegistry.dispatchOrphanedCreateDocumentResult(
                    DocumentsContract.buildDocumentUri(authority, "orphan-backup"),
                )
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) { provider.deleteDocumentCalled.get() }
            assertTrue("Orphaned backup SAF document must be deleted", provider.deleteDocumentCalled.get())
            composeRule.onNodeWithTag("status_feedback_text").assertIsDisplayed()
            composeRule.onNodeWithText("could not be resumed", substring = true).assertIsDisplayed()
            composeRule.onNodeWithTag("status_error_retry_button").assertIsDisplayed()
        } finally {
            viewModelStore.clear()
        }
    }

    private fun createViewModel(dispatcher: CoroutineDispatcher): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf-${System.nanoTime()}")), logger)
        val sampleMessage =
            SmsMessageRecord(
                providerMessageId = 1L,
                address = "+15551234567",
                body = "Plaintext export sample",
                timestampEpochMs = 1_700_000_000_000L,
                isIncoming = true,
                simSlot = 1,
                category = "PERSONAL",
                smsType = 1,
            )
        val dataSource =
            object : StreamingBackupDataSource {
                override val createdAtEpochMs: Long = 1_766_000_000_000L

                override fun smsMessages(): Flow<SmsMessageRecord> = listOf(sampleMessage).asFlow()
            }
        val repo =
            object : FakeBackupConfigRepository() {
                override suspend fun openStreamingBackupSource(nowEpochMs: Long): StreamingBackupDataSource = dataSource
            }
        val argon2 = Argon2idConfig(memoryKiB = Argon2idConfig.MIN_MEMORY_KIB, iterations = Argon2idConfig.MIN_ITERATIONS, parallelism = 1)
        val orchestrator = BackupOrchestrator(repo, safStorage, NoOpDriveSyncClient, logger, argon2Config = argon2)
        val dispatcherProvider =
            object : DispatcherProvider {
                override val io: CoroutineDispatcher = dispatcher
                override val default: CoroutineDispatcher = dispatcher
                override val main: CoroutineDispatcher = dispatcher
            }
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = orchestrator,
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = context.resources,
                vaultAuthSessionManager = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000),
            ),
        )
    }

    private class DeferredPlaintextExportRegistry : ActivityResultRegistry() {
        var lastPlaintextLaunchRequestCode: Int? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (contract is ActivityResultContracts.CreateDocument && input is String && input.startsWith("privatesms-export.")) {
                lastPlaintextLaunchRequestCode = requestCode
            }
        }

        fun dispatchOrphanedCreateDocumentResult(uri: Uri?) {
            val callbacksField = ActivityResultRegistry::class.java.getDeclaredField("keyToCallback")
            callbacksField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val keyToCallback = callbacksField.get(this) as Map<String, Any>
            val keyToRcField = ActivityResultRegistry::class.java.getDeclaredField("keyToRc")
            keyToRcField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val keyToRc = keyToRcField.get(this) as Map<String, Int>
            val launchedKeysField = ActivityResultRegistry::class.java.getDeclaredField("launchedKeys")
            launchedKeysField.isAccessible = true
            @Suppress("UNCHECKED_CAST")
            val launchedKeys = launchedKeysField.get(this) as MutableList<String>
            val matchingKey =
                keyToCallback.entries
                    .first { (_, callbackAndContract) ->
                        val contractField = callbackAndContract.javaClass.getDeclaredField("contract")
                        contractField.isAccessible = true
                        contractField.get(callbackAndContract) is ActivityResultContracts.CreateDocument
                    }.key
            if (!launchedKeys.contains(matchingKey)) {
                launchedKeys.add(matchingKey)
            }
            dispatchResult(requireNotNull(keyToRc[matchingKey]), uri)
        }

        fun dispatchResultUri(
            requestCode: Int,
            uri: Uri?,
        ) {
            dispatchResult(requestCode, uri)
        }
    }

    class OrphanBackupSafProvider : ContentProvider() {
        val deleteDocumentCalled = AtomicBoolean(false)

        override fun onCreate(): Boolean = true

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String? = "application/json"

        override fun insert(
            uri: Uri,
            values: ContentValues?,
        ): Uri? = null

        override fun delete(
            uri: Uri,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int {
            deleteDocumentCalled.set(true)
            return 1
        }

        override fun update(
            uri: Uri,
            values: ContentValues?,
            selection: String?,
            selectionArgs: Array<out String>?,
        ): Int = 0

        override fun openFile(
            uri: Uri,
            mode: String,
        ): ParcelFileDescriptor? = null

        override fun call(
            method: String,
            arg: String?,
            extras: Bundle?,
        ): Bundle? {
            if (method == "android:deleteDocument") {
                deleteDocumentCalled.set(true)
                return Bundle()
            }
            return super.call(method, arg, extras)
        }
    }
}
