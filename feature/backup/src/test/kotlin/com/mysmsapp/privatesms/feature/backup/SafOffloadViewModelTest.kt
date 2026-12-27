package com.mysmsapp.privatesms.feature.backup

import android.content.ContentResolver
import android.content.Context
import android.database.MatrixCursor
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupArchiveDocumentMetadata
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.fallbackArchiveDisplayName
import com.mysmsapp.privatesms.feature.backup.ui.queryBackupArchiveDocumentMetadata
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SafOffloadViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testArgon2 =
        Argon2idConfig(
            iterations = 1,
            memoryKiB = 1024,
            parallelism = 1,
        )

    private lateinit var viewModelStore: ViewModelStore
    private lateinit var ioExecutor: ExecutorService
    private lateinit var ioDispatcher: CoroutineDispatcher

    @Before
    fun setUp() {
        viewModelStore = ViewModelStore()
        Dispatchers.setMain(Dispatchers.Unconfined)
        ioExecutor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "test-backup-saf-io")
            }
        ioDispatcher = ioExecutor.asCoroutineDispatcher()
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            ioExecutor,
        )
    }

    private fun createViewModel(repo: FakeBackupConfigRepository = FakeBackupConfigRepository()): BackupSettingsViewModel {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val logger = PrivacySafeLogger()
        val safStorage =
            SafBackupStorage(
                DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf_offload_${System.nanoTime()}")),
                logger,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = repo,
                orchestrator = BackupOrchestrator(repo, safStorage, NoOpDriveSyncClient, logger, argon2Config = testArgon2),
                restoreManager = BackupRestoreManager(InMemorySmsRestoreStore(), logger),
                options =
                    BackupSettingsViewModelOptions(
                        isDriveSupportedOverride = false,
                        ioDispatcher = ioDispatcher,
                    ),
                safStorage = safStorage,
                resources = context.resources,
            ),
        )
    }

    private fun awaitCondition(
        timeoutMs: Long = 5_000L,
        condition: () -> Boolean,
    ) {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (!condition() && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L)
        }
        assertTrue("Condition was not satisfied within ${timeoutMs}ms", condition())
    }

    @Test
    fun onSafTreeUriSelected_runsPersistOnIoDispatcherAndUpdatesConfig() {
        val repo = FakeBackupConfigRepository()
        val viewModel = createViewModel(repo)
        val observedThread = AtomicReference<String?>()
        val expectedConfig =
            SafFolderConfig(
                treeUri = "content://com.android.externalstorage.documents/tree/primary%3ABackups",
                displayPath = "Backups",
                providerType = SafProviderType.LOCAL_STORAGE,
                hasPersistedReadWritePermission = true,
            )

        viewModel.onSafTreeUriSelected {
            observedThread.set(Thread.currentThread().name)
            expectedConfig
        }

        awaitCondition {
            viewModel.uiState.value.safFolder
                ?.treeUri == expectedConfig.treeUri
        }
        assertTrue(
            "Expected IO dispatcher thread, got ${observedThread.get()}",
            observedThread.get()?.startsWith("test-backup-saf-io") == true,
        )
        assertEquals(expectedConfig.treeUri, repo.getSafFolderConfig()?.treeUri)
    }

    @Test
    fun onSafTreeUriSelected_handlesSecurityExceptionWithoutCrashing() {
        val repo = FakeBackupConfigRepository()
        val viewModel = createViewModel(repo)
        val invoked = CountDownLatch(1)

        viewModel.onSafTreeUriSelected {
            invoked.countDown()
            throw SecurityException("Provider denied persistable grant")
        }

        assertTrue(invoked.await(5, TimeUnit.SECONDS))
        assertNull(repo.getSafFolderConfig())
    }

    @Test
    fun onRestoreArchiveDocumentSelected_runsMetadataQueryOnIoDispatcherAndAppliesResult() {
        val viewModel = createViewModel()
        val observedThread = AtomicReference<String?>()
        val archiveUri = "content://com.example.docs/document/backup-2026.psmsbak"

        viewModel.onRestoreArchiveDocumentSelected(
            uriString = archiveUri,
            fallbackDisplayName = "backup-2026.psmsbak",
            resolveMetadata = {
                observedThread.set(Thread.currentThread().name)
                BackupArchiveDocumentMetadata(
                    displayName = "resolved-backup.psmsbak",
                    sizeBytes = 4096L,
                )
            },
        )

        awaitCondition {
            viewModel.uiState.value.pendingRestoreUnlock
                ?.archiveUriString == archiveUri
        }
        assertTrue(
            "Expected IO dispatcher thread, got ${observedThread.get()}",
            observedThread.get()?.startsWith("test-backup-saf-io") == true,
        )
        assertEquals(
            "resolved-backup.psmsbak",
            viewModel.uiState.value.pendingRestoreUnlock
                ?.displayName,
        )
        assertEquals(
            4096L,
            viewModel.uiState.value.pendingRestoreUnlock
                ?.archiveSizeBytes,
        )
    }

    @Test
    fun onRestoreArchiveDocumentSelected_cancelsPreviousInFlightJobWhenNewArchiveSelected() {
        val viewModel = createViewModel()
        val firstStarted = CountDownLatch(1)
        val allowFirstToFinish = CountDownLatch(1)
        val firstUri = "content://com.example.docs/document/first.psmsbak"
        val secondUri = "content://com.example.docs/document/second.psmsbak"

        try {
            viewModel.onRestoreArchiveDocumentSelected(
                uriString = firstUri,
                fallbackDisplayName = "first.psmsbak",
                resolveMetadata = {
                    firstStarted.countDown()
                    allowFirstToFinish.await(5, TimeUnit.SECONDS)
                    BackupArchiveDocumentMetadata(displayName = "first-resolved.psmsbak", sizeBytes = 100L)
                },
            )

            assertTrue(firstStarted.await(5, TimeUnit.SECONDS))

            viewModel.onRestoreArchiveDocumentSelected(
                uriString = secondUri,
                fallbackDisplayName = "second.psmsbak",
                resolveMetadata = {
                    BackupArchiveDocumentMetadata(displayName = "second-resolved.psmsbak", sizeBytes = 200L)
                },
            )
        } finally {
            allowFirstToFinish.countDown()
        }

        awaitCondition {
            viewModel.uiState.value.pendingRestoreUnlock
                ?.archiveUriString == secondUri
        }
        assertEquals(
            "second-resolved.psmsbak",
            viewModel.uiState.value.pendingRestoreUnlock
                ?.displayName,
        )
        assertEquals(
            200L,
            viewModel.uiState.value.pendingRestoreUnlock
                ?.archiveSizeBytes,
        )
    }

    @Test
    fun onRestoreArchiveDocumentSelected_fallsBackToLastPathSegmentOnSecurityException() {
        val viewModel = createViewModel()
        val archiveUri = "content://com.example.docs/document/primary%3ABackups%2Ffallback.psmsbak"
        val fallback = fallbackArchiveDisplayName(Uri.parse(archiveUri))

        viewModel.onRestoreArchiveDocumentSelected(
            uriString = archiveUri,
            fallbackDisplayName = fallback,
            resolveMetadata = { throw SecurityException("Permission revoked") },
        )

        awaitCondition {
            viewModel.uiState.value.pendingRestoreUnlock
                ?.archiveUriString == archiveUri
        }
        assertEquals(
            "fallback.psmsbak",
            viewModel.uiState.value.pendingRestoreUnlock
                ?.displayName,
        )
        assertNull(
            viewModel.uiState.value.pendingRestoreUnlock
                ?.archiveSizeBytes,
        )
    }

    @Test
    fun queryBackupArchiveDocumentMetadata_readsColumnsAndFallsBackOnProviderFailure() {
        val uri = Uri.parse("content://com.example.docs/document/primary%3ABackups%2Farchive.psmsbak")
        val cursor =
            MatrixCursor(arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)).apply {
                addRow(arrayOf<Any>("sms-backup.psmsbak", 8192L))
            }
        val resolver = mockk<ContentResolver>()
        every {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)
        } returns cursor

        val metadata = queryBackupArchiveDocumentMetadata(resolver, uri)
        assertEquals("sms-backup.psmsbak", metadata.displayName)
        assertEquals(8192L, metadata.sizeBytes)

        val failingResolver = mockk<ContentResolver>()
        every {
            failingResolver.query(uri, any(), any(), any(), any())
        } throws SecurityException("Denied")

        val fallbackMetadata = queryBackupArchiveDocumentMetadata(failingResolver, uri)
        assertEquals("archive.psmsbak", fallbackMetadata.displayName)
        assertNull(fallbackMetadata.sizeBytes)
    }
}
