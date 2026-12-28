package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.InputStream
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupJsonArchiveViewerViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var context: Context
    private lateinit var cacheRoot: File
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    private val testDispatcherProvider =
        object : DispatcherProvider {
            override val main: CoroutineDispatcher = testDispatcher
            override val io: CoroutineDispatcher = testDispatcher
            override val default: CoroutineDispatcher = testDispatcher
        }

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        cacheRoot = tempFolder.newFolder("json_vm_viewer_cache")
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    private fun createViewModel(restoreStore: InMemorySmsRestoreStore): BackupSettingsViewModel {
        val configRepo = FakeBackupConfigRepository()
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder()), logger)
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        val restoreManager =
            BackupRestoreManager(
                store = restoreStore,
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                archiveStreamOpener = BackupArchiveStreamOpener { throw UnsupportedOperationException() },
                dispatcherProvider = testDispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = testDispatcher),
                archiveViewerEnvironment =
                    ArchiveViewerEnvironment(
                        context = context,
                        cacheRoot = cacheRoot,
                        factoryProvider = testFactoryProvider,
                    ),
            ),
        )
    }

    @Test
    fun previewAndViewBackup_opensPlaintextV1JsonArchiveWithoutLiveWrites() =
        runTest(testDispatcher) {
            val jsonBytes =
                """
                {
                  "format": "mysmsapp_plaintext_v1",
                  "messages": [
                    {
                      "sender": "+15551002000",
                      "timestampEpochMs": 1700000001000,
                      "direction": "RECEIVED",
                      "body": "Plaintext v1 message one"
                    },
                    {
                      "sender": "+15551002000",
                      "timestampEpochMs": 1700000002000,
                      "direction": "SENT",
                      "body": "Plaintext v1 message two"
                    }
                  ]
                }
                """.trimIndent().toByteArray(Charsets.UTF_8)
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel = createViewModel(restoreStore)
            advanceUntilIdle()

            viewModel.onPreviewXmlStream(
                openInputStream = { ByteArrayInputStream(jsonBytes) },
                displayName = "plaintext-export.json",
            )
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.pendingRestorePreview)

            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()

            val viewer = viewModel.uiState.value.archiveViewer
            assertNotNull("Expected archive viewer to open for mysmsapp_plaintext_v1 JSON", viewer)
            assertEquals("plaintext-export.json", viewer?.archiveDisplayName)
            assertEquals(1, viewer?.totalConversations)
            assertEquals(2, viewer?.totalMessages)
            assertTrue("Viewing JSON backup must be strictly read-only", restoreStore.currentMessages().isEmpty())
        }

    @Test
    fun previewAndViewBackup_opensFossifyJsonWithSmsAndMmsAttachments() =
        runTest(testDispatcher) {
            val jsonBytes =
                """
                [
                  {
                    "address": "+15557778888",
                    "body": "Fossify SMS body",
                    "date": 1700000001000,
                    "type": 1
                  },
                  {
                    "backup_type": "mms",
                    "date": 1700000002,
                    "msg_box": 1,
                    "sub": "Receipt",
                    "addresses": [
                      { "address": "+15557778888", "type": 137 }
                    ],
                    "parts": [
                      { "ct": "text/plain", "text": "Attached receipt" },
                      { "ct": "image/png", "name": "receipt.png", "data": "aGVsbG8=" }
                    ]
                  }
                ]
                """.trimIndent().toByteArray(Charsets.UTF_8)
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel = createViewModel(restoreStore)
            advanceUntilIdle()

            viewModel.onPreviewXmlStream(
                openInputStream = { ByteArrayInputStream(jsonBytes) },
                displayName = "fossify-backup.json",
            )
            advanceUntilIdle()

            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()

            val viewer = viewModel.uiState.value.archiveViewer
            assertNotNull(viewer)
            assertEquals(1, viewer?.totalConversations)
            assertEquals(2, viewer?.totalMessages)

            viewModel.onArchiveViewerOpenConversation("+15557778888")
            advanceUntilIdle()

            val messages =
                viewModel.uiState.value.archiveViewer
                    ?.threadMessages
                    .orEmpty()
            assertEquals(2, messages.size)
            assertEquals("Fossify SMS body", messages[0].body)
            assertEquals(ArchiveMessageProtocol.MMS, messages[1].protocol)
            assertEquals("Attached receipt", messages[1].body)
            assertEquals(1, messages[1].attachments.size)
            assertEquals("receipt.png", messages[1].attachments[0].fileName)
            assertTrue("Viewing Fossify JSON must not write live messages", restoreStore.currentMessages().isEmpty())
        }

    @Test
    fun viewPendingRestorePreview_failureShowsInlinePreviewErrorAndClearsOnDismissAndRetry() =
        runTest(testDispatcher) {
            val validJsonBytes = sampleRecoverableJsonBytes()
            val openCount = AtomicInteger(0)
            val streamProvider: () -> InputStream? = {
                when (openCount.incrementAndGet()) {
                    1 -> ByteArrayInputStream(validJsonBytes)
                    2 -> ByteArrayInputStream("""{"format":"mysmsapp_plaintext_v1","messages":[{"sender":"""".toByteArray(Charsets.UTF_8))
                    3 -> null
                    else -> ByteArrayInputStream(validJsonBytes)
                }
            }
            val viewModel = createViewModel(InMemorySmsRestoreStore())
            advanceUntilIdle()

            viewModel.onPreviewXmlStream(openInputStream = streamProvider, displayName = "flaky.json")
            advanceUntilIdle()
            val initialPreview = viewModel.uiState.value.pendingRestorePreview
            assertNull(initialPreview?.viewerErrorMessage)

            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()
            val afterFirstFailure = viewModel.uiState.value
            assertNull(afterFirstFailure.archiveViewer)
            assertNotNull(afterFirstFailure.pendingRestorePreview?.viewerErrorMessage)
            assertNull(afterFirstFailure.statusMessage)

            viewModel.onDismissRestorePreviewError()
            val afterDismiss = viewModel.uiState.value.pendingRestorePreview
            assertNotNull(afterDismiss)
            assertNull(afterDismiss?.viewerErrorMessage)

            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()
            assertNotNull(
                viewModel.uiState.value.pendingRestorePreview
                    ?.viewerErrorMessage,
            )

            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.archiveViewer)
            assertNull(viewModel.uiState.value.pendingRestorePreview)
        }

    @Test
    fun viewPendingRestorePreview_cancelClearsInlinePreviewError() =
        runTest(testDispatcher) {
            val validJsonBytes = sampleRecoverableJsonBytes()
            val openCount = AtomicInteger(0)
            val viewModel = createViewModel(InMemorySmsRestoreStore())
            advanceUntilIdle()

            viewModel.onPreviewXmlStream(
                openInputStream = {
                    if (openCount.incrementAndGet() == 1) ByteArrayInputStream(validJsonBytes) else null
                },
                displayName = "cancel-test.json",
            )
            advanceUntilIdle()
            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()
            val failedPreview = viewModel.uiState.value.pendingRestorePreview
            assertNotNull(failedPreview?.viewerErrorMessage)

            viewModel.onCancelRestorePreview()
            assertNull(viewModel.uiState.value.pendingRestorePreview)
        }

    private fun sampleRecoverableJsonBytes(): ByteArray =
        """
        {
          "format": "mysmsapp_plaintext_v1",
          "messages": [
            {
              "sender": "+15552223333",
              "timestampEpochMs": 1700000005000,
              "direction": "RECEIVED",
              "body": "Recoverable message"
            }
          ]
        }
        """.trimIndent().toByteArray(Charsets.UTF_8)
}
