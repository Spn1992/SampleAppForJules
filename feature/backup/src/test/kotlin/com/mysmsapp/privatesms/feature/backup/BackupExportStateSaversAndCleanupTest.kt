package com.mysmsapp.privatesms.feature.backup

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.ActivityInfo
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.core.app.ActivityOptionsCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.common.ExportDateRangeFilter
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.ArchiveViewerEnvironment
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveStreamOpener
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveViewerTestTags
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsRoute
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.ExportDateRangeFilterSaver
import com.mysmsapp.privatesms.feature.backup.ui.PendingArchiveViewerThreadExportRequest
import com.mysmsapp.privatesms.feature.backup.ui.PendingArchiveViewerThreadExportRequestSaver
import com.mysmsapp.privatesms.feature.backup.ui.conversationSelectionKeySetSaver
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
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
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class BackupExportStateSaversAndCleanupTest {
    class ArchiveExportTestActivity : FragmentActivity() {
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
                        name = ArchiveExportTestActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ArchiveExportTestActivity>()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val viewModelStore = ViewModelStore()

    @Test
    fun pendingArchiveViewerThreadExportRequestSaver_roundTripsAndRejectsInvalidPayloads() {
        val allowAll = SaverScope { true }
        val request =
            PendingArchiveViewerThreadExportRequest(
                conversationKey = "+15551234567",
                conversationLabel = "Alice",
                format = PlaintextExportFormat.PDF,
                includeProtected = true,
                generation = 7L,
                suggestedFileName = "thread-Alice.pdf",
            )
        val saved = with(PendingArchiveViewerThreadExportRequestSaver) { allowAll.save(request) }
        assertEquals(request, PendingArchiveViewerThreadExportRequestSaver.restore(saved!!))

        val nullSaved = with(PendingArchiveViewerThreadExportRequestSaver) { allowAll.save(null) }
        assertNull(nullSaved)
        assertNull(PendingArchiveViewerThreadExportRequestSaver.restore(emptyList<Any?>()))
        assertNull(
            PendingArchiveViewerThreadExportRequestSaver.restore(
                listOf("+15551234567", "Alice", "UNKNOWN", true, 7L, "thread-Alice.pdf"),
            ),
        )
    }

    @Test
    fun exportDateRangeFilterSaver_roundTripsPresetsCustomBoundsAndFallbacks() {
        val allowAll = SaverScope { true }
        val custom = ExportDateRangeFilter.custom(1_700_000_000_000L, 1_700_100_000_000L)
        val savedCustom = with(ExportDateRangeFilterSaver) { allowAll.save(custom) }
        assertEquals(custom, ExportDateRangeFilterSaver.restore(savedCustom!!))

        val preset = ExportDateRangeFilter.last30Days(1_760_000_000_000L)
        val savedPreset = with(ExportDateRangeFilterSaver) { allowAll.save(preset) }
        assertEquals(preset, ExportDateRangeFilterSaver.restore(savedPreset!!))

        val fallback = ExportDateRangeFilterSaver.restore(listOf("INVALID_PRESET", null, null))
        assertEquals(ExportDateRangeFilter.allMessages(), fallback)
    }

    @Test
    fun conversationSelectionKeySetSaver_roundTripsLongStringAndEmptySets() {
        val allowAll = SaverScope { true }
        val longSaver = conversationSelectionKeySetSaver<Long>()
        val savedLongs = with(longSaver) { allowAll.save(setOf(10L, 20L)) }
        assertEquals(setOf(10L, 20L), longSaver.restore(savedLongs!!))

        val stringSaver = conversationSelectionKeySetSaver<String>()
        val savedStrings = with(stringSaver) { allowAll.save(setOf("conv-a", "conv-b")) }
        assertEquals(setOf("conv-a", "conv-b"), stringSaver.restore(savedStrings!!))

        val savedEmpty = with(longSaver) { allowAll.save(emptySet()) }
        assertEquals(emptySet<Long>(), longSaver.restore(savedEmpty!!))
        assertEquals(emptySet<Long>(), longSaver.restore(listOf("unknown")))
    }

    @Test
    fun onArchiveViewerThreadExportOrphanedDestination_deletesSafFileAndSurfacesRetryableError() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val viewModel = createViewModel(dispatcher)
                advanceUntilIdle()

                val deletedEmptyDoc = AtomicBoolean(false)
                viewModel.onArchiveViewerThreadExportOrphanedDestination(
                    onDeleteEmptyDestination = { deletedEmptyDoc.set(true) },
                )
                advanceUntilIdle()

                assertTrue("Orphaned archive export must delete empty SAF file", deletedEmptyDoc.get())
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertTrue(
                    viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("could not be resumed", ignoreCase = true),
                )
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun onExportArchiveViewerThreadToStream_missingSessionDeletesEmptySafFileAndSurfacesError() =
        runTest {
            val dispatcher = StandardTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val viewModel = createViewModel(dispatcher)
                advanceUntilIdle()

                val deletedEmptyDoc = AtomicBoolean(false)
                val output = ByteArrayOutputStream()
                viewModel.onExportArchiveViewerThreadToStream(
                    conversationKey = "+15551234567",
                    format = PlaintextExportFormat.TXT,
                    includeProtected = false,
                    generation = 1L,
                    openOutputStream = { output },
                    onDeleteEmptyDestination = { deletedEmptyDoc.set(true) },
                )
                advanceUntilIdle()

                assertTrue("Missing viewer session must delete empty SAF destination", deletedEmptyDoc.get())
                assertEquals(0, output.size())
                assertEquals(BackupStatusKind.ERROR, viewModel.uiState.value.statusKind)
                assertTrue(
                    viewModel.uiState.value.statusMessage
                        .orEmpty()
                        .contains("could not be resumed", ignoreCase = true),
                )
            } finally {
                tearDownBackupViewModelTest(viewModelStore) { advanceUntilIdle() }
            }
        }

    @Test
    fun backupSettingsRoute_preservesArchiveViewerExportAcrossConfigChangeRecreation() {
        val recoveryKey = RecoveryKey.generate()
        val archiveBytes = buildSingleMessageArchiveBytes(recoveryKey)
        val viewModel =
            createViewModel(
                dispatcher = Dispatchers.IO,
                archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
            )
        val outputFile = File(tempFolder.root, "recreated-thread-export.txt")
        val deferredRegistry = DeferredArchiveExportRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = deferredRegistry
            }
        val restorationTester = StateRestorationTester(composeRule)

        try {
            restorationTester.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MySmsTheme { BackupSettingsRoute(viewModel = viewModel) }
                }
            }
            composeRule.waitForIdle()
            openArchiveThreadInViewModel(viewModel, recoveryKey, archiveBytes.size.toLong())
            composeRule.waitForIdle()
            composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_BTN).performClick()
            composeRule.onNodeWithTag("archive_viewer_export_format_txt").performClick()
            composeRule.onNodeWithTag(BackupArchiveViewerTestTags.EXPORT_THREAD_CONFIRM_BTN).performClick()
            composeRule.waitUntil(timeoutMillis = 5_000L) { deferredRegistry.lastArchiveLaunchRequestCode != null }

            composeRule.activity.simulateConfigChange = true
            restorationTester.emulateSavedInstanceStateRestore()
            composeRule.activity.simulateConfigChange = false
            composeRule.waitForIdle()

            assertNotNull("Archive viewer session must stay open across config change", viewModel.uiState.value.archiveViewer)
            val requestCode = requireNotNull(deferredRegistry.lastArchiveLaunchRequestCode)
            composeRule.runOnUiThread {
                deferredRegistry.dispatchResultUri(requestCode, Uri.fromFile(outputFile))
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) { outputFile.exists() && outputFile.length() > 0L }
            assertTrue(outputFile.readText().contains("Archive export survives rotation"))
        } finally {
            viewModelStore.clear()
        }
    }

    @Test
    fun backupSettingsRoute_orphanedArchiveExportUriDeletesSafDocumentAndShowsError() {
        val authority = "com.mysmsapp.privatesms.test.archiveexport.orphan"
        val providerInfo = ProviderInfo().apply { this.authority = authority }
        val provider = Robolectric.buildContentProvider(OrphanArchiveSafProvider::class.java).create(providerInfo).get()
        val viewModel = createViewModel(Dispatchers.IO)
        val deferredRegistry = DeferredArchiveExportRegistry()
        val owner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = deferredRegistry
            }

        try {
            composeRule.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MySmsTheme { BackupSettingsRoute(viewModel = viewModel) }
                }
            }
            composeRule.waitForIdle()
            composeRule.runOnUiThread {
                deferredRegistry.dispatchOrphanedArchiveExportResult(
                    DocumentsContract.buildDocumentUri(authority, "orphan-archive-thread"),
                )
            }
            composeRule.waitUntil(timeoutMillis = 5_000L) { provider.deleteDocumentCalled.get() }
            assertTrue("Orphaned archive export SAF document must be deleted", provider.deleteDocumentCalled.get())
            composeRule.onNodeWithTag("status_feedback_text").assertIsDisplayed()
            composeRule.onNodeWithText("could not be resumed", substring = true).assertIsDisplayed()
        } finally {
            viewModelStore.clear()
        }
    }

    private fun openArchiveThreadInViewModel(
        viewModel: BackupSettingsViewModel,
        recoveryKey: RecoveryKey,
        sizeBytes: Long,
    ) {
        val entry =
            SafArchiveEntry(
                uriString = "content://test/archive-export.psmsbak",
                name = "archive-export.psmsbak",
                lastModifiedEpochMs = 1_766_000_000_000L,
                sizeBytes = sizeBytes,
            )
        composeRule.runOnUiThread {
            viewModel.onViewSafArchive(entry)
            viewModel.onUnlockAndRestore(BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode))
        }
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            val state = viewModel.uiState.value
            val viewer = state.archiveViewer
            val unlockError = state.pendingRestoreUnlock?.errorMessage
            assertNull("Unexpected unlock error: $unlockError", unlockError)
            assertNull("Unexpected viewer error: ${viewer?.errorMessage}", viewer?.errorMessage)
            viewer != null && !viewer.isIndexing && viewer.conversations.isNotEmpty()
        }
        val firstConv =
            viewModel.uiState.value.archiveViewer!!
                .conversations
                .first()
        composeRule.runOnUiThread {
            viewModel.onArchiveViewerOpenConversation(firstConv.conversationKey)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            Shadows.shadowOf(Looper.getMainLooper()).idle()
            viewModel.uiState.value.archiveViewer
                ?.threadMessages
                ?.isNotEmpty() == true
        }
    }

    private fun buildSingleMessageArchiveBytes(recoveryKey: RecoveryKey): ByteArray {
        val output = ByteArrayOutputStream()
        var writtenBytes = ByteArray(0)
        val backupId = UUID.randomUUID()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream =
                    object : OutputStream() {
                        override fun write(b: Int) {
                            output.write(b)
                        }

                        override fun write(
                            b: ByteArray,
                            off: Int,
                            len: Int,
                        ) {
                            output.write(b, off, len)
                        }

                        override fun close() {
                            writtenBytes = output.toByteArray()
                        }
                    }

                override fun openInputStream(): InputStream = ByteArrayInputStream(writtenBytes)
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = "archive-export-test-passphrase".toCharArray(),
            recoveryKey = recoveryKey,
            argon2Config = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1),
            backupId = backupId,
            createdAtEpochMillis = 1_766_000_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    createdAtEpochMs = 1_766_000_000_000L,
                    backupId = backupId.toString(),
                    appVersion = "1.0.0",
                ),
            )
            writer.writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = "+15551234567",
                        body = "Archive export survives rotation",
                        timestampEpochMs = 1_766_000_000_000L,
                        isIncoming = true,
                    ),
                ),
            )
            writer.flush()
        }
        return writtenBytes
    }

    private fun createViewModel(
        dispatcher: CoroutineDispatcher,
        archiveStreamOpener: BackupArchiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(ByteArray(0)) },
    ): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf-${System.nanoTime()}")), logger)
        val repo = FakeBackupConfigRepository()
        val argon2 = Argon2idConfig(Argon2idConfig.MIN_MEMORY_KIB, Argon2idConfig.MIN_ITERATIONS, 1)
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
                archiveStreamOpener = archiveStreamOpener,
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = context.resources,
                vaultAuthSessionManager = VaultAuthSessionManager(pinStore = InMemoryVaultPinStore(), pbkdf2Iterations = 1_000),
                archiveViewerEnvironment =
                    ArchiveViewerEnvironment(
                        context = context,
                        cacheRoot = tempFolder.newFolder("viewer-cache-${System.nanoTime()}"),
                        factoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() },
                    ),
            ),
        )
    }

    private class DeferredArchiveExportRegistry : ActivityResultRegistry() {
        var lastArchiveLaunchRequestCode: Int? = null

        override fun <I, O> onLaunch(
            requestCode: Int,
            contract: ActivityResultContract<I, O>,
            input: I,
            options: ActivityOptionsCompat?,
        ) {
            if (contract is ActivityResultContracts.CreateDocument && input is String && input.startsWith("thread-")) {
                lastArchiveLaunchRequestCode = requestCode
            }
        }

        fun dispatchOrphanedArchiveExportResult(uri: Uri?) {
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
            val createDocKeys =
                keyToCallback.entries
                    .filter { (_, callbackAndContract) ->
                        val contractField = callbackAndContract.javaClass.getDeclaredField("contract")
                        contractField.isAccessible = true
                        contractField.get(callbackAndContract) is ActivityResultContracts.CreateDocument
                    }.map { it.key }
            val archiveKey = createDocKeys[1]
            if (!launchedKeys.contains(archiveKey)) {
                launchedKeys.add(archiveKey)
            }
            dispatchResult(requireNotNull(keyToRc[archiveKey]), uri)
        }

        fun dispatchResultUri(
            requestCode: Int,
            uri: Uri?,
        ) {
            dispatchResult(requestCode, uri)
        }
    }

    class OrphanArchiveSafProvider : ContentProvider() {
        val deleteDocumentCalled = AtomicBoolean(false)

        override fun onCreate(): Boolean = true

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

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor? = null

        override fun getType(uri: Uri): String = "application/octet-stream"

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
    }
}
