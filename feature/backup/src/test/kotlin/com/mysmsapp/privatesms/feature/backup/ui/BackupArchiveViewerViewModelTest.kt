package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.buildLegacyPsmsbak1ArchiveBytes
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.StandardCharsets

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupArchiveViewerViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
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
        Dispatchers.setMain(testDispatcher)
        context = ApplicationProvider.getApplicationContext()
        cacheRoot = tempFolder.newFolder("vm_viewer_cache")
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        restoreStore: InMemorySmsRestoreStore,
        archiveStreamOpener: BackupArchiveStreamOpener =
            BackupArchiveStreamOpener { throw UnsupportedOperationException() },
    ): BackupSettingsViewModel {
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
        return BackupSettingsViewModel(
            configRepository = configRepo,
            orchestrator = orchestrator,
            restoreManager = restoreManager,
            archiveStreamOpener = archiveStreamOpener,
            dispatcherProvider = testDispatcherProvider,
            options = BackupSettingsViewModelOptions(ioDispatcher = testDispatcher),
            archiveViewerEnvironment =
                ArchiveViewerEnvironment(
                    context = context,
                    cacheRoot = cacheRoot,
                    factoryProvider = testFactoryProvider,
                ),
        )
    }

    @Test
    fun safViewBackup_unlocksIntoEphemeralViewerAndHandsOffSingleConversationRestoreWithoutLiveWrites() =
        runTest(testDispatcher) {
            val passphrase = "vm-viewer-passphrase"
            val archiveBytes = buildTwoThreadArchiveBytes(passphrase)
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                )
            advanceUntilIdle()

            viewModel.onViewSafArchive(
                SafArchiveEntry(
                    uriString = "content://docs/backup-2026.psmsbak",
                    name = "backup-2026.psmsbak",
                    lastModifiedEpochMs = 1_700_000_000_000L,
                    sizeBytes = archiveBytes.size.toLong(),
                ),
            )
            assertTrue(
                viewModel.uiState.value.pendingRestoreUnlock
                    ?.openInViewerAfterUnlock == true,
            )

            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
            advanceUntilIdle()
            assertEquals(
                2,
                viewModel.uiState.value.archiveViewer
                    ?.totalConversations,
            )
            assertTrue("Viewing an archive must not write to live restore store", restoreStore.currentMessages().isEmpty())

            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            advanceUntilIdle()
            assertEquals(
                1,
                viewModel.uiState.value.archiveViewer
                    ?.searchTotalCount,
            )

            viewModel.onArchiveViewerOpenConversation("+15551112222", "Invoice")
            advanceUntilIdle()
            assertEquals(
                "Invoice #7711 for Alice",
                viewModel.uiState.value.archiveViewer
                    ?.threadMessages
                    ?.first()
                    ?.body,
            )

            viewModel.onArchiveViewerRestoreConversation("+15551112222")
            advanceUntilIdle()
            assertSingleConversationHandoffAndCleanup(viewModel, "+15551112222")
        }

    private fun buildTwoThreadArchiveBytes(passphrase: String): ByteArray =
        buildLegacyPsmsbak1ArchiveBytes(
            BackupPayload(
                createdAtEpochMs = 1_700_000_000_000L,
                messages =
                    listOf(
                        SmsMessageRecord(
                            address = "+15551112222",
                            body = "Invoice #7711 for Alice",
                            timestampEpochMs = 1_000L,
                            isIncoming = true,
                        ),
                        SmsMessageRecord(
                            address = "+15553334444",
                            body = "Unrelated message for Bob",
                            timestampEpochMs = 2_000L,
                            isIncoming = true,
                        ),
                    ),
            ),
            passphrase.toCharArray(),
        )

    private fun assertSingleConversationHandoffAndCleanup(
        viewModel: BackupSettingsViewModel,
        expectedConversationKey: String,
    ) {
        assertNull(viewModel.uiState.value.archiveViewer)
        val handoff = viewModel.uiState.value.pendingRestorePreview
        assertNotNull(handoff)
        assertTrue(handoff!!.selection.includeSms)
        assertFalse(handoff.selection.includeRules)
        assertFalse(handoff.selection.includeFinance)
        assertEquals(setOf(expectedConversationKey), handoff.selection.selectedConversationKeys)
        val viewerDir = File(cacheRoot, "archive_viewer")
        assertTrue(
            "No ephemeral viewer DB files may remain after closing viewer",
            !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
        )
        viewModel.onCancelRestorePreview()
    }

    @Test
    fun xmlRestorePreview_viewBackupOpensViewerAndClosesCleanlyOnExit() =
        runTest(testDispatcher) {
            val xml =
                """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <smses count="1">
                  <sms protocol="0" address="+15558889999" date="1700000001000" type="1" body="XML viewer test message" contact_name="River Song" />
                </smses>
                """.trimIndent()
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel = createViewModel(restoreStore = restoreStore)
            advanceUntilIdle()

            viewModel.onPreviewXmlStream(
                openInputStream = { ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)) },
                displayName = "sms-backup.xml",
            )
            advanceUntilIdle()
            assertNotNull(viewModel.uiState.value.pendingRestorePreview)

            viewModel.onViewPendingRestorePreview()
            advanceUntilIdle()

            val viewer = viewModel.uiState.value.archiveViewer
            assertNotNull(viewer)
            assertEquals(1, viewer!!.totalConversations)
            assertEquals("River Song", viewer.conversations.first().displayLabel)
            assertTrue("Viewing an XML archive must not write to live restore store", restoreStore.currentMessages().isEmpty())

            viewModel.onCloseArchiveViewer()
            assertNull(viewModel.uiState.value.archiveViewer)
            val viewerDir = File(cacheRoot, "archive_viewer")
            assertTrue(
                "Ephemeral viewer DB files must be deleted immediately on exit",
                !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
            )
        }

    @Test
    fun onRevokeBackupAuthState_closesViewerDeletesDbZeroizesPassphraseAndBlocksRestore() =
        runTest(testDispatcher) {
            val passphrase = "vm-viewer-revoke-passphrase"
            val archiveBytes = buildTwoThreadArchiveBytes(passphrase)
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                )
            advanceUntilIdle()

            viewModel.onViewSafArchive(
                SafArchiveEntry(
                    uriString = "content://docs/backup-revoke.psmsbak",
                    name = "backup-revoke.psmsbak",
                    lastModifiedEpochMs = 1_700_000_000_000L,
                    sizeBytes = archiveBytes.size.toLong(),
                ),
            )
            val passphraseChars = passphrase.toCharArray()
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphraseChars))
            advanceUntilIdle()

            val viewerDir = File(cacheRoot, "archive_viewer")
            assertNotNull(viewModel.uiState.value.archiveViewer)
            assertTrue(
                "Expected ephemeral viewer DB file while viewer session is open",
                viewerDir.listFiles().orEmpty().isNotEmpty(),
            )

            viewModel.onRevokeBackupAuthState()

            assertNull(viewModel.uiState.value.archiveViewer)
            assertTrue(
                "Ephemeral viewer DB files must be deleted on auth revocation",
                viewerDir.listFiles().orEmpty().isEmpty(),
            )
            assertTrue(
                "Held passphrase CharArray must be zeroized on auth revocation",
                passphraseChars.all { it == '\u0000' },
            )

            viewModel.onArchiveViewerRestoreConversation("+15551112222")
            viewModel.onConfirmRestorePreview()
            advanceUntilIdle()
            assertTrue(
                "Post-revocation restore attempts must not write to live store",
                restoreStore.currentMessages().isEmpty(),
            )
        }

    @Test
    fun onRevokeBackupAuthState_duringInFlightIndexingCancelsJobCleansUpAndKeepsViewerNull() =
        runTest(testDispatcher) {
            val passphrase = "vm-viewer-inflight-passphrase"
            val archiveBytes = buildTwoThreadArchiveBytes(passphrase)
            val restoreStore = InMemorySmsRestoreStore()
            lateinit var viewModel: BackupSettingsViewModel
            viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener =
                        BackupArchiveStreamOpener {
                            // Simulate ON_STOP firing while archive indexing is in flight.
                            viewModel.onRevokeBackupAuthState()
                            ByteArrayInputStream(archiveBytes)
                        },
                )
            advanceUntilIdle()

            viewModel.onViewSafArchive(
                SafArchiveEntry(
                    uriString = "content://docs/backup-inflight.psmsbak",
                    name = "backup-inflight.psmsbak",
                    lastModifiedEpochMs = 1_700_000_000_000L,
                    sizeBytes = archiveBytes.size.toLong(),
                ),
            )
            val passphraseChars = passphrase.toCharArray()
            viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphraseChars))
            assertTrue(
                viewModel.uiState.value.archiveViewer
                    ?.isIndexing == true,
            )

            advanceUntilIdle()

            assertNull(viewModel.uiState.value.archiveViewer)
            val viewerDir = File(cacheRoot, "archive_viewer")
            assertTrue(
                "No ephemeral viewer DB files may remain after in-flight cancellation",
                !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
            )
            assertTrue(
                "Passphrase CharArray must be zeroized when in-flight indexing is revoked",
                passphraseChars.all { it == '\u0000' },
            )
            assertTrue(restoreStore.currentMessages().isEmpty())
        }
}
