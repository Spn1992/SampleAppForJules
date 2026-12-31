package com.mysmsapp.privatesms.feature.backup.ui

import android.content.Context
import android.database.sqlite.SQLiteException
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.buildLegacyPsmsbak1ArchiveBytes
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafArchiveEntry
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.shutdownAndAwaitExecutors
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerOpenHelperFactoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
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
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupArchiveViewerViewModelTest {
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
        cacheRoot = tempFolder.newFolder("vm_viewer_cache")
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    @Suppress("LongParameterList")
    private fun createViewModel(
        restoreStore: InMemorySmsRestoreStore,
        archiveStreamOpener: BackupArchiveStreamOpener =
            BackupArchiveStreamOpener { throw UnsupportedOperationException() },
        vaultAuthSessionManager: VaultAuthSessionManager? = null,
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        factoryProvider: ArchiveViewerOpenHelperFactoryProvider = testFactoryProvider,
        store: ViewModelStore = viewModelStore,
    ): BackupSettingsViewModel =
        buildArchiveViewerTestViewModel(
            tempFolder = tempFolder,
            context = context,
            cacheRoot = cacheRoot,
            dispatcherProvider = testDispatcherProvider,
            restoreStore = restoreStore,
            archiveStreamOpener = archiveStreamOpener,
            vaultAuthSessionManager = vaultAuthSessionManager,
            ioDispatcher = ioDispatcher,
            factoryProvider = factoryProvider,
            store = store,
        )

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
            assertSingleConversationHandoffAndCleanup(viewModel, cacheRoot, "+15551112222")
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
            advanceUntilIdle()
            val viewerDir = File(cacheRoot, "archive_viewer")
            assertTrue(
                "Ephemeral viewer DB files must be deleted after async teardown",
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
                "Held passphrase CharArray must be zeroized immediately on auth revocation",
                passphraseChars.all { it == '\u0000' },
            )
            advanceUntilIdle()
            assertTrue(
                "Ephemeral viewer DB files must be deleted on auth revocation",
                viewerDir.listFiles().orEmpty().isEmpty(),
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

    @Test
    fun vaultOnlyArchive_unlockedInsideViewer_hydratesRestoreHandoffAndConfirmsRestore() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val vaultKey = "+15559990001"
            val archiveBytes = buildVaultOnlyArchiveBytes(recoveryKey, vaultKey, "VaultOnlyContact", "Vault-only secret message")
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456")
            val restoreStore = InMemorySmsRestoreStore()
            val viewModel =
                createViewModel(
                    restoreStore = restoreStore,
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "vault-only.psmsbak")
            advanceUntilIdle()

            val lockedViewer = viewModel.uiState.value.archiveViewer
            assertNotNull(lockedViewer)
            assertEquals(0, lockedViewer!!.totalConversations)
            assertEquals(1, lockedViewer.hiddenProtectedMessageCount)

            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()
            assertEquals(
                1,
                viewModel.uiState.value.archiveViewer
                    ?.totalConversations,
            )

            viewModel.onArchiveViewerRestoreConversation(vaultKey)
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.archiveViewer)
            val handoff = viewModel.uiState.value.pendingRestorePreview
            assertNotNull(handoff)
            assertTrue(handoff!!.preview.includesProtectedVault)
            assertEquals(1, handoff.preview.totalMessageCount)
            assertEquals(1, handoff.preview.vaultAndTrashCount)
            assertEquals(1, handoff.preview.protectedVaultCount)
            assertTrue(handoff.selection.includeSms)
            assertTrue(handoff.selection.hasAnySelection)
            assertEquals(setOf(vaultKey), handoff.selection.selectedConversationKeys)
            assertEquals(
                1,
                handoff.preview.estimatedSelectedMessageCount(handoff.selection, includeProtected = true),
            )

            viewModel.onConfirmRestorePreview()
            advanceUntilIdle()
            assertEquals(1, restoreStore.restoredVaultTrashSms().size)
            assertEquals("Vault-only secret message", restoreStore.restoredVaultTrashSms().single().body)
        }

    @Test
    fun mixedArchive_unlockedInsideViewer_hydratesVaultedThreadCountsAndSelection() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val vaultKey = "+15559990002"
            val archiveBytes = buildMixedVaultArchiveBytes(recoveryKey, "+15551110001", vaultKey)
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456")
            val viewModel =
                createViewModel(
                    restoreStore = InMemorySmsRestoreStore(),
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "mixed-vault.psmsbak")
            advanceUntilIdle()
            assertEquals(
                1,
                viewModel.uiState.value.archiveViewer
                    ?.totalConversations,
            )

            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()
            assertEquals(
                2,
                viewModel.uiState.value.archiveViewer
                    ?.totalConversations,
            )

            viewModel.onArchiveViewerRestoreConversation(vaultKey)
            advanceUntilIdle()

            val handoff = viewModel.uiState.value.pendingRestorePreview
            assertNotNull(handoff)
            assertTrue(handoff!!.preview.includesProtectedVault)
            assertEquals(1, handoff.preview.smsCount)
            assertEquals(2, handoff.preview.vaultAndTrashCount)
            assertEquals(2, handoff.preview.protectedVaultCount)
            assertEquals(3, handoff.preview.totalMessageCount)
            assertEquals(2, handoff.preview.conversations.size)
            assertEquals(setOf(vaultKey), handoff.selection.selectedConversationKeys)
            assertEquals(
                2,
                handoff.preview.estimatedSelectedMessageCount(handoff.selection, includeProtected = true),
            )
            viewModel.onCancelRestorePreview()
        }

    @Test
    fun vaultRelockedBeforeRestoreTap_fallsBackToLockedGatingWithoutExposingProtectedMetadata() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val vaultKey = "+15559990003"
            val archiveBytes = buildSinglePublicAndVaultArchiveBytes(recoveryKey, "+15551110002", vaultKey, "RELOCKED_SECRET_BODY")
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456")
            val viewModel =
                createViewModel(
                    restoreStore = InMemorySmsRestoreStore(),
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "relock-vault.psmsbak")
            advanceUntilIdle()

            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()

            vaultAuth.lockVaultSession()
            viewModel.onArchiveViewerRestoreConversation(vaultKey)
            advanceUntilIdle()

            val handoff = viewModel.uiState.value.pendingRestorePreview
            assertNotNull(handoff)
            assertFalse(handoff!!.preview.includesProtectedVault)
            assertEquals(1, handoff.preview.totalMessageCount)
            assertFalse(handoff.preview.conversations.any { it.isProtected || it.conversationKey == vaultKey })
            assertTrue(handoff.selection.selectedConversationKeys.isEmpty())
            viewModel.onCancelRestorePreview()
        }

    @Test
    fun decoySessionBeforeRestoreTap_doesNotExposeProtectedMetadata() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val vaultKey = "+15559990004"
            val archiveBytes = buildSinglePublicAndVaultArchiveBytes(recoveryKey, "+15551110003", vaultKey, "DECOY_HIDDEN_SECRET")
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456", decoyPin = "654321")
            val viewModel =
                createViewModel(
                    restoreStore = InMemorySmsRestoreStore(),
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "decoy-vault.psmsbak")
            advanceUntilIdle()

            vaultAuth.unlockVaultWithPinForMode("654321".toCharArray())
            viewModel.onArchiveViewerRestoreConversation(vaultKey)
            advanceUntilIdle()

            val handoff = viewModel.uiState.value.pendingRestorePreview
            assertNotNull(handoff)
            assertFalse(handoff!!.preview.includesProtectedVault)
            assertEquals(1, handoff.preview.totalMessageCount)
            assertFalse(handoff.preview.conversations.any { it.isProtected || it.conversationKey == vaultKey })
            assertTrue(handoff.selection.selectedConversationKeys.isEmpty())
            viewModel.onCancelRestorePreview()
        }

    @Test
    fun viewerClosedWhileHydrationPending_abortsHandoffSafelyWithoutLeakingPreview() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val vaultKey = "+15559990005"
            val archiveBytes =
                buildStreamingPsmsbk01Bytes(recoveryKey) { writeRecord ->
                    writeRecord(
                        NdjsonArchiveRecord.VaultTrashSms(
                            viewerVaultSmsRecord(
                                id = 501L,
                                address = vaultKey,
                                displayTitle = "StaleSessionContact",
                                body = "Stale session secret",
                                timestampMillis = 1_765_000_005_000L,
                            ),
                        ),
                    )
                }
            val vaultAuth = createLockedVaultAuthManager(realPin = "123456")
            val viewModel =
                createViewModel(
                    restoreStore = InMemorySmsRestoreStore(),
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                    vaultAuthSessionManager = vaultAuth,
                )
            advanceUntilIdle()

            openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "stale-session.psmsbak")
            advanceUntilIdle()

            vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            advanceUntilIdle()

            // Start async hydration then immediately close the viewer before the coroutine runs.
            viewModel.onArchiveViewerRestoreConversation(vaultKey)
            viewModel.onCloseArchiveViewer()
            advanceUntilIdle()

            assertNull(viewModel.uiState.value.archiveViewer)
            assertNull(viewModel.uiState.value.pendingRestorePreview)
            val viewerDir = File(cacheRoot, "archive_viewer")
            assertTrue(
                "No ephemeral viewer DB files may remain after closing viewer",
                !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
            )
        }

    @Test
    fun closeDuringPendingPaginationThreadOpenSearchAndVaultRefresh_cancelsSafelyWithoutStaleUi() =
        runTest(testDispatcher) {
            val recoveryKey = RecoveryKey.generate()
            val primaryKey = "+15550000000"
            val archiveBytes = buildLargePaginatedArchiveBytes(recoveryKey, primaryKey)
            val viewModel =
                createViewModel(
                    restoreStore = InMemorySmsRestoreStore(),
                    archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                )
            advanceUntilIdle()

            openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "paginated-race.psmsbak")
            advanceUntilIdle()
            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            viewModel.onArchiveViewerOpenConversation(primaryKey, "Invoice")
            advanceUntilIdle()

            val viewer = checkNotNull(viewModel.uiState.value.archiveViewer)
            assertTrue(viewer.hasMoreConversations)
            assertTrue(viewer.hasMoreSearchHits)
            assertTrue(viewer.hasMoreThreadMessages)

            viewModel.onArchiveViewerLoadMoreConversations()
            viewModel.onArchiveViewerLoadMoreSearchHits()
            viewModel.onArchiveViewerLoadMoreMessages()
            viewModel.onArchiveViewerOpenConversation("+15550000001")
            viewModel.onArchiveViewerSearchQueryChange("Invoice")
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
            viewModel.onCloseArchiveViewer()

            assertNull(viewModel.uiState.value.archiveViewer)
            advanceUntilIdle()
            assertNoViewerDbFilesRemain(cacheRoot)
            assertNull(viewModel.uiState.value.archiveViewer)
        }

    @Test
    fun restoreHandoffDuringInFlightBackgroundQuery_completesCleanlyWithoutStaleUiUpdates() =
        runTest(testDispatcher) {
            val passphrase = "vm-viewer-bg-race-passphrase"
            val archiveBytes = buildTwoThreadArchiveBytes(passphrase)
            val gateArmed = AtomicBoolean(false)
            val readEntered = CountDownLatch(1)
            val allowReadFinish = CountDownLatch(1)
            val bgExecutorService = Executors.newSingleThreadExecutor()
            val bgExecutor = bgExecutorService.asCoroutineDispatcher()
            try {
                val viewModel =
                    createViewModel(
                        restoreStore = InMemorySmsRestoreStore(),
                        archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                        ioDispatcher = bgExecutor,
                        factoryProvider = createGatedVmFactoryProvider(gateArmed, readEntered, allowReadFinish),
                    )
                advanceUntilIdle()
                viewModel.onViewSafArchive(
                    SafArchiveEntry("content://docs/bg-race.psmsbak", "bg-race.psmsbak", 1_700_000_000_000L, archiveBytes.size.toLong()),
                )
                viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
                assertTrue(awaitViewerReady(viewModel) { advanceUntilIdle() })

                gateArmed.set(true)
                viewModel.onArchiveViewerOpenConversation("+15551112222")
                assertTrue(awaitLatchWithIdle(readEntered) { advanceUntilIdle() })

                val releaser =
                    thread(start = true) {
                        Thread.sleep(25L)
                        allowReadFinish.countDown()
                    }
                viewModel.onArchiveViewerRestoreConversation("+15551112222")
                releaser.join(5_000L)
                advanceUntilIdle()
                assertTrue(awaitNoViewerDbFilesRemain(cacheRoot))

                assertSingleConversationHandoffAndCleanup(viewModel, cacheRoot, "+15551112222")
            } finally {
                allowReadFinish.countDown()
                try {
                    viewModelStore.clear()
                } finally {
                    shutdownAndAwaitExecutors(bgExecutorService)
                    bgExecutor.close()
                }
            }
        }

    @Test
    fun onCloseArchiveViewer_returnsImmediatelyDuringInFlightBackgroundReadAndDeletesDbAsync() =
        runTest(testDispatcher) {
            verifyNonBlockingTeardownDuringGatedRead(
                cacheRoot,
                "vm-viewer-nonblocking-close",
                "nonblocking-close.psmsbak",
                { io, f, s, op -> createViewModel(InMemorySmsRestoreStore(), op, ioDispatcher = io, factoryProvider = f, store = s) },
                { testDispatcher.scheduler.advanceUntilIdle() },
            ) { vm, _ ->
                vm.onCloseArchiveViewer()
                assertNull(vm.uiState.value.archiveViewer)
            }
        }

    @Test
    fun onCleared_returnsImmediatelyDuringInFlightReadAndCompletesAsyncTeardown() =
        runTest(testDispatcher) {
            verifyNonBlockingTeardownDuringGatedRead(
                cacheRoot,
                "vm-viewer-oncleared-async",
                "oncleared-async.psmsbak",
                { io, f, s, op -> createViewModel(InMemorySmsRestoreStore(), op, ioDispatcher = io, factoryProvider = f, store = s) },
                { testDispatcher.scheduler.advanceUntilIdle() },
            ) { _, localStore -> localStore.clear() }
        }

    private fun vaultLockTestEnv(): VaultLockTestEnv =
        VaultLockTestEnv(tempFolder, context, cacheRoot, testDispatcherProvider, testFactoryProvider, viewModelStore)

    @Test
    fun staleFlagSearchAndThreadOpen_afterVaultLockSession_leaksZeroProtectedRecordsAndFallsBackToLockedState() =
        runTest(testDispatcher) { verifyStaleFlagLockCase(vaultLockTestEnv()) { advanceUntilIdle() } }

    @Test
    fun inactivityTimeoutExpiration_whileViewerOpen_fallsBackToLockedStateWithoutLeakingProtectedData() =
        runTest(testDispatcher) { verifyTimeoutLockCase(vaultLockTestEnv()) { advanceUntilIdle() } }

    @Test
    fun replayFailedVaultRefresh_afterVaultLocks_ignoresStaleUnlockedFlagAndStaysLocked() =
        runTest(testDispatcher) { verifyFailedVaultRefreshReplayCase(vaultLockTestEnv()) { advanceUntilIdle() } }

    @Test
    fun inFlightSearchPausedBeforeVaultLock_resumedAfterLock_doesNotWriteProtectedHitsIntoUiState() =
        runTest(testDispatcher) { verifyInFlightSearchAfterVaultLockCase(vaultLockTestEnv()) { advanceUntilIdle() } }

    @Test
    fun lockFollowedByUnlockWhilePreLockQueryPending_generationCounterPreventsStaleOverwrite() =
        runTest(testDispatcher) { verifyLockThenUnlockGenerationGuardCase(vaultLockTestEnv()) { advanceUntilIdle() } }
}

private class VaultLockTestEnv(
    private val tempFolder: TemporaryFolder,
    private val context: Context,
    private val cacheRoot: File,
    private val dispatcherProvider: DispatcherProvider,
    private val defaultFactory: ArchiveViewerOpenHelperFactoryProvider,
    val viewModelStore: ViewModelStore,
) {
    fun createVm(
        bytes: ByteArray,
        vaultAuth: VaultAuthSessionManager,
        io: CoroutineDispatcher = dispatcherProvider.io,
        factory: ArchiveViewerOpenHelperFactoryProvider = defaultFactory,
    ): BackupSettingsViewModel =
        buildArchiveViewerTestViewModel(
            tempFolder = tempFolder,
            context = context,
            cacheRoot = cacheRoot,
            dispatcherProvider = dispatcherProvider,
            restoreStore = InMemorySmsRestoreStore(),
            archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(bytes) },
            vaultAuthSessionManager = vaultAuth,
            ioDispatcher = io,
            factoryProvider = factory,
            store = viewModelStore,
        )
}

private fun verifyStaleFlagLockCase(
    env: VaultLockTestEnv,
    pump: () -> Unit,
) {
    val auth = createLockedVaultAuthManager(realPin = "123456")
    verifyStaleVaultLockBlocksSearchAndThread(
        auth,
        "stale-lock.psmsbak",
        "+15551110021",
        "+15559990021",
        "STALE_LOCK_SECRET_MARKER",
        { env.createVm(it, auth) },
        { auth.lockVaultSession() },
        pump,
    )
}

private fun verifyTimeoutLockCase(
    env: VaultLockTestEnv,
    pump: () -> Unit,
) {
    val nowMs = AtomicLong(1_000L)
    val auth = createLockedVaultAuthManager("123456", clockMillis = { nowMs.get() }, inactivityTimeoutMillis = 60_000L)
    verifyStaleVaultLockBlocksSearchAndThread(
        auth,
        "timeout-lock.psmsbak",
        "+15551110022",
        "+15559990022",
        "TIMEOUT_SECRET_MARKER",
        { env.createVm(it, auth) },
        { nowMs.addAndGet(120_000L) },
        pump,
    )
}

private fun verifyFailedVaultRefreshReplayCase(
    env: VaultLockTestEnv,
    pump: () -> Unit,
) {
    val nextFailure = AtomicReference<(() -> Throwable)?>(null)
    val auth = createLockedVaultAuthManager(realPin = "123456")
    verifyFailedVaultRefreshReplayAfterLock(
        auth,
        "+15559990023",
        nextFailure,
        { env.createVm(it, auth, factory = createFailOnceVmFactoryProvider(nextFailure)) },
        pump,
    )
}

private fun verifyInFlightSearchAfterVaultLockCase(
    env: VaultLockTestEnv,
    pump: () -> Unit,
) {
    val auth = createLockedVaultAuthManager(realPin = "123456")
    verifyInFlightSearchAfterVaultLock(
        env.viewModelStore,
        auth,
        "TOCTOU_SECRET_MARKER",
        { bytes, io, factory -> env.createVm(bytes, auth, io, factory) },
        pump,
    )
}

private fun verifyLockThenUnlockGenerationGuardCase(
    env: VaultLockTestEnv,
    pump: () -> Unit,
) {
    val auth = createLockedVaultAuthManager(realPin = "123456")
    verifyLockThenUnlockGenerationGuard(
        env.viewModelStore,
        auth,
        { bytes, io, factory -> env.createVm(bytes, auth, io, factory) },
        pump,
    )
}

@Suppress("LongParameterList")
private fun buildArchiveViewerTestViewModel(
    tempFolder: TemporaryFolder,
    context: Context,
    cacheRoot: File,
    dispatcherProvider: DispatcherProvider,
    restoreStore: InMemorySmsRestoreStore,
    archiveStreamOpener: BackupArchiveStreamOpener,
    vaultAuthSessionManager: VaultAuthSessionManager?,
    ioDispatcher: CoroutineDispatcher,
    factoryProvider: ArchiveViewerOpenHelperFactoryProvider,
    store: ViewModelStore,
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
            dispatcherProvider = dispatcherProvider,
        )
    val restoreManager =
        BackupRestoreManager(
            store = restoreStore,
            logger = logger,
            dispatcherProvider = dispatcherProvider,
        )
    return registerBackupViewModelInStore(
        store,
        BackupSettingsViewModel(
            configRepository = configRepo,
            orchestrator = orchestrator,
            restoreManager = restoreManager,
            archiveStreamOpener = archiveStreamOpener,
            dispatcherProvider = dispatcherProvider,
            options = BackupSettingsViewModelOptions(ioDispatcher = ioDispatcher),
            vaultAuthSessionManager = vaultAuthSessionManager,
            archiveViewerEnvironment =
                ArchiveViewerEnvironment(
                    context = context,
                    cacheRoot = cacheRoot,
                    factoryProvider = factoryProvider,
                ),
        ),
    )
}

private fun createLockedVaultAuthManager(
    realPin: String,
    decoyPin: String? = null,
    clockMillis: () -> Long = System::currentTimeMillis,
    inactivityTimeoutMillis: Long = VaultAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS,
): VaultAuthSessionManager =
    VaultAuthSessionManager(
        pinStore = InMemoryVaultPinStore(),
        clockMillis = clockMillis,
        inactivityTimeoutMillis = inactivityTimeoutMillis,
        pbkdf2Iterations = 1_000,
    ).apply {
        configureVaultPin(realPin.toCharArray(), hasExistingProtectedVaultItems = false)
        if (decoyPin != null) {
            configureDecoyVaultPin(decoyPin.toCharArray())
        }
        lockVaultSession()
    }

private fun openArchiveInViewer(
    viewModel: BackupSettingsViewModel,
    archiveBytes: ByteArray,
    recoveryKey: RecoveryKey,
    displayName: String,
) {
    viewModel.onViewSafArchive(
        SafArchiveEntry(
            uriString = "content://docs/$displayName",
            name = displayName,
            lastModifiedEpochMs = 1_765_000_000_000L,
            sizeBytes = archiveBytes.size.toLong(),
        ),
    )
    viewModel.onUnlockAndRestore(BackupUnlockCredential.RecoveryKey(recoveryKey.printableCode))
}

private fun buildVaultOnlyArchiveBytes(
    recoveryKey: RecoveryKey,
    vaultKey: String,
    displayTitle: String,
    body: String,
): ByteArray =
    buildStreamingPsmsbk01Bytes(recoveryKey) { writeRecord ->
        writeRecord(
            NdjsonArchiveRecord.VaultTrashSms(
                viewerVaultSmsRecord(101L, vaultKey, displayTitle, body, 1_765_000_010_000L),
            ),
        )
    }

private fun buildMixedVaultArchiveBytes(
    recoveryKey: RecoveryKey,
    publicKey: String,
    vaultKey: String,
): ByteArray =
    buildStreamingPsmsbk01Bytes(recoveryKey) { writeRecord ->
        writeRecord(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = publicKey,
                    body = "Public inbox message",
                    timestampEpochMs = 1_765_000_001_000L,
                    isIncoming = true,
                ),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.VaultTrashSms(
                viewerVaultSmsRecord(201L, vaultKey, "MixedVaultContact", "First vaulted message", 1_765_000_002_000L),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.VaultTrashSms(
                viewerVaultSmsRecord(202L, vaultKey, "MixedVaultContact", "Second vaulted message", 1_765_000_003_000L),
            ),
        )
    }

private fun buildSinglePublicAndVaultArchiveBytes(
    recoveryKey: RecoveryKey,
    publicKey: String,
    vaultKey: String,
    vaultBody: String,
): ByteArray =
    buildStreamingPsmsbk01Bytes(recoveryKey) { writeRecord ->
        writeRecord(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = publicKey,
                    body = "Public message",
                    timestampEpochMs = 1_765_000_001_000L,
                    isIncoming = true,
                ),
            ),
        )
        writeRecord(
            NdjsonArchiveRecord.VaultTrashSms(
                viewerVaultSmsRecord(301L, vaultKey, "HiddenVaultContact", vaultBody, 1_765_000_002_000L),
            ),
        )
    }

private fun buildStreamingPsmsbk01Bytes(
    recoveryKey: RecoveryKey,
    writeRecords: ((NdjsonArchiveRecord) -> Unit) -> Unit,
): ByteArray {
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
        passphrase = "viewer-handoff-test-passphrase".toCharArray(),
        recoveryKey = recoveryKey,
        argon2Config =
            Argon2idConfig(
                memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
                iterations = Argon2idConfig.MIN_ITERATIONS,
                parallelism = 1,
            ),
        backupId = backupId,
        createdAtEpochMillis = 1_765_000_000_000L,
    ) { sink ->
        val writer = BackupArchiveNdjsonCodec.openWriter(sink)
        writer.writeRecord(
            NdjsonArchiveRecord.Header(
                schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                createdAtEpochMs = 1_765_000_000_000L,
                backupId = backupId.toString(),
                appVersion = "1.0.0",
            ),
        )
        writeRecords(writer::writeRecord)
        writer.flush()
    }
    return writtenBytes
}

private fun viewerVaultSmsRecord(
    id: Long,
    address: String,
    displayTitle: String,
    body: String,
    timestampMillis: Long,
): VaultTrashSmsRecord =
    VaultTrashSmsRecord(
        originalMessageMetaId = id,
        threadId = id,
        address = address,
        storageState = "VAULT_OWNED",
        timestampMillis = timestampMillis,
        displayTitle = displayTitle,
        previewSummary = body,
        createdAtMillis = timestampMillis,
        updatedAtMillis = timestampMillis,
        body = body,
    )

private fun buildLargePaginatedArchiveBytes(
    recoveryKey: RecoveryKey,
    primaryKey: String,
): ByteArray =
    buildStreamingPsmsbk01Bytes(recoveryKey) { writeRecord ->
        for (idx in 0 until 65) {
            writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = primaryKey,
                        body = "Invoice message #$idx",
                        timestampEpochMs = 1_765_000_000_000L + idx * 1_000L,
                        isIncoming = true,
                    ),
                ),
            )
        }
        for (convIdx in 1..32) {
            val address = "+1555000%04d".format(convIdx)
            writeRecord(
                NdjsonArchiveRecord.Sms(
                    SmsMessageRecord(
                        address = address,
                        body = "Conversation #$convIdx",
                        timestampEpochMs = 1_765_000_100_000L + convIdx * 1_000L,
                        isIncoming = true,
                    ),
                ),
            )
        }
    }

private fun createGatedVmFactoryProvider(
    gateArmed: AtomicBoolean,
    readEntered: CountDownLatch,
    allowReadFinish: CountDownLatch,
): ArchiveViewerOpenHelperFactoryProvider =
    ArchiveViewerOpenHelperFactoryProvider {
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        SupportSQLiteOpenHelper.Factory { config ->
            val delegateHelper = delegateFactory.create(config)
            object : SupportSQLiteOpenHelper by delegateHelper {
                override val readableDatabase: SupportSQLiteDatabase
                    get() {
                        if (gateArmed.compareAndSet(true, false)) {
                            readEntered.countDown()
                            allowReadFinish.await(5, TimeUnit.SECONDS)
                        }
                        return delegateHelper.readableDatabase
                    }
            }
        }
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
    cacheRoot: File,
    expectedConversationKey: String,
) {
    assertNull(viewModel.uiState.value.archiveViewer)
    val handoff = viewModel.uiState.value.pendingRestorePreview
    assertNotNull(handoff)
    assertTrue(handoff!!.selection.includeSms)
    assertFalse(handoff.selection.includeRules)
    assertFalse(handoff.selection.includeFinance)
    assertEquals(setOf(expectedConversationKey), handoff.selection.selectedConversationKeys)
    assertNoViewerDbFilesRemain(cacheRoot)
    viewModel.onCancelRestorePreview()
}

private fun assertNoViewerDbFilesRemain(cacheRoot: File) {
    val viewerDir = File(cacheRoot, "archive_viewer")
    assertTrue(
        "No ephemeral viewer DB files may remain after closing viewer",
        !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
    )
}

private fun awaitNoViewerDbFilesRemain(cacheRoot: File): Boolean {
    val viewerDir = File(cacheRoot, "archive_viewer")
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
    while (System.nanoTime() < deadline) {
        if (!viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty()) return true
        Thread.sleep(10L)
    }
    return !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty()
}

private fun openPassphraseArchiveInViewer(
    viewModel: BackupSettingsViewModel,
    archiveBytes: ByteArray,
    passphraseChars: CharArray,
    displayName: String,
) {
    viewModel.onViewSafArchive(
        SafArchiveEntry(
            uriString = "content://docs/$displayName",
            name = displayName,
            lastModifiedEpochMs = 1_700_000_000_000L,
            sizeBytes = archiveBytes.size.toLong(),
        ),
    )
    viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphraseChars))
}

private fun awaitViewerReady(
    viewModel: BackupSettingsViewModel,
    pump: () -> Unit,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
    while (System.nanoTime() < deadline) {
        pump()
        val viewer = viewModel.uiState.value.archiveViewer
        if (viewer != null && !viewer.isIndexing) return true
        Thread.sleep(10L)
    }
    return false
}

private fun awaitLatchWithIdle(
    latch: CountDownLatch,
    pump: () -> Unit,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
    while (System.nanoTime() < deadline) {
        pump()
        if (latch.await(10L, TimeUnit.MILLISECONDS)) return true
    }
    return false
}

private fun awaitViewerCondition(
    viewModel: BackupSettingsViewModel,
    pump: () -> Unit,
    predicate: (BackupArchiveViewerUiState) -> Boolean,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10L)
    while (System.nanoTime() < deadline) {
        pump()
        val viewer = viewModel.uiState.value.archiveViewer
        if (viewer != null && predicate(viewer)) return true
        Thread.sleep(10L)
    }
    return false
}

private fun createFailOnceVmFactoryProvider(nextFailure: AtomicReference<(() -> Throwable)?>): ArchiveViewerOpenHelperFactoryProvider =
    ArchiveViewerOpenHelperFactoryProvider {
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        SupportSQLiteOpenHelper.Factory { config ->
            val delegateHelper = delegateFactory.create(config)
            object : SupportSQLiteOpenHelper by delegateHelper {
                override val readableDatabase: SupportSQLiteDatabase
                    get() {
                        nextFailure.getAndSet(null)?.let { throw it() }
                        return delegateHelper.readableDatabase
                    }
            }
        }
    }

@Suppress("LongParameterList")
private fun verifyNonBlockingTeardownDuringGatedRead(
    cacheRoot: File,
    passphrase: String,
    displayName: String,
    createVm: (
        CoroutineDispatcher,
        ArchiveViewerOpenHelperFactoryProvider,
        ViewModelStore,
        BackupArchiveStreamOpener,
    ) -> BackupSettingsViewModel,
    pump: () -> Unit,
    triggerTeardown: (BackupSettingsViewModel, ViewModelStore) -> Unit,
) {
    val archiveBytes = buildTwoThreadArchiveBytes(passphrase)
    val gateArmed = AtomicBoolean(false)
    val readEntered = CountDownLatch(1)
    val allowReadFinish = CountDownLatch(1)
    val bgExecutorService = Executors.newFixedThreadPool(2)
    val bgExecutor = bgExecutorService.asCoroutineDispatcher()
    val localViewModelStore = ViewModelStore()
    try {
        val viewModel =
            createVm(
                bgExecutor,
                createGatedVmFactoryProvider(gateArmed, readEntered, allowReadFinish),
                localViewModelStore,
                BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
            )
        pump()
        val passphraseChars = passphrase.toCharArray()
        openPassphraseArchiveInViewer(viewModel, archiveBytes, passphraseChars, displayName)
        assertTrue(awaitViewerReady(viewModel, pump))

        gateArmed.set(true)
        viewModel.onArchiveViewerOpenConversation("+15551112222")
        assertTrue(awaitLatchWithIdle(readEntered, pump))

        triggerTeardown(viewModel, localViewModelStore)

        assertEquals("Teardown must not block on active background read", 1L, allowReadFinish.count)
        assertTrue("Passphrase must be zeroized immediately", passphraseChars.all { it == '\u0000' })

        allowReadFinish.countDown()
        assertTrue("Background teardown must delete DB files after read finishes", awaitNoViewerDbFilesRemain(cacheRoot))
    } finally {
        allowReadFinish.countDown()
        try {
            localViewModelStore.clear()
        } finally {
            shutdownAndAwaitExecutors(bgExecutorService)
            bgExecutor.close()
        }
    }
}

@Suppress("LongParameterList")
private fun verifyStaleVaultLockBlocksSearchAndThread(
    vaultAuth: VaultAuthSessionManager,
    displayName: String,
    publicAddr: String,
    vaultAddr: String,
    marker: String,
    createVm: (ByteArray) -> BackupSettingsViewModel,
    triggerLock: () -> Unit,
    pump: () -> Unit,
) {
    val recoveryKey = RecoveryKey.generate()
    val archiveBytes = buildSinglePublicAndVaultArchiveBytes(recoveryKey, publicAddr, vaultAddr, marker)
    val viewModel = createVm(archiveBytes)
    pump()
    openArchiveInViewer(viewModel, archiveBytes, recoveryKey, displayName)
    pump()
    vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
    viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
    pump()
    assertEquals(
        2,
        viewModel.uiState.value.archiveViewer
            ?.totalConversations,
    )

    triggerLock()
    viewModel.onArchiveViewerSearchQueryChange(marker)
    pump()

    val afterSearch = checkNotNull(viewModel.uiState.value.archiveViewer)
    assertFalse(afterSearch.isVaultUnlocked)
    assertEquals(1, afterSearch.totalConversations)
    assertEquals(1, afterSearch.hiddenProtectedMessageCount)
    assertTrue(afterSearch.searchHits.none { it.body.contains(marker) })

    viewModel.onArchiveViewerOpenConversation(vaultAddr)
    pump()

    val afterOpen = checkNotNull(viewModel.uiState.value.archiveViewer)
    assertFalse(afterOpen.isVaultUnlocked)
    assertTrue(afterOpen.threadMessages.isEmpty())
    assertEquals(0, afterOpen.threadTotalMessageCount)
}

@Suppress("LongParameterList")
private fun verifyFailedVaultRefreshReplayAfterLock(
    vaultAuth: VaultAuthSessionManager,
    vaultAddr: String,
    nextFailure: AtomicReference<(() -> Throwable)?>,
    createVm: (ByteArray) -> BackupSettingsViewModel,
    pump: () -> Unit,
) {
    val recoveryKey = RecoveryKey.generate()
    val archiveBytes = buildSinglePublicAndVaultArchiveBytes(recoveryKey, "+15551110023", vaultAddr, "REPLAY_SECRET")
    val viewModel = createVm(archiveBytes)
    pump()
    openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "replay-lock.psmsbak")
    pump()

    vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
    nextFailure.set { SQLiteException("SQLITE_BUSY") }
    viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
    pump()
    assertNotNull(
        viewModel.uiState.value.archiveViewer
            ?.errorMessage,
    )

    vaultAuth.lockVaultSession()
    viewModel.onRetryArchiveViewer()
    pump()

    val viewer = checkNotNull(viewModel.uiState.value.archiveViewer)
    assertNull(viewer.errorMessage)
    assertFalse(viewer.isVaultUnlocked)
    assertEquals(1, viewer.totalConversations)
    assertEquals(1, viewer.hiddenProtectedMessageCount)
    assertTrue(viewer.conversations.none { it.conversationKey == vaultAddr })
}

private fun runWithGatedBgExecutor(
    viewModelStore: ViewModelStore,
    createVm: (CoroutineDispatcher, ArchiveViewerOpenHelperFactoryProvider) -> BackupSettingsViewModel,
    block: (BackupSettingsViewModel, AtomicBoolean, CountDownLatch, CountDownLatch) -> Unit,
) {
    val gateArmed = AtomicBoolean(false)
    val readEntered = CountDownLatch(1)
    val allowReadFinish = CountDownLatch(1)
    val bgExecutorService = Executors.newFixedThreadPool(2)
    val bgExecutor = bgExecutorService.asCoroutineDispatcher()
    try {
        val viewModel = createVm(bgExecutor, createGatedVmFactoryProvider(gateArmed, readEntered, allowReadFinish))
        block(viewModel, gateArmed, readEntered, allowReadFinish)
    } finally {
        allowReadFinish.countDown()
        try {
            viewModelStore.clear()
        } finally {
            shutdownAndAwaitExecutors(bgExecutorService)
            bgExecutor.close()
        }
    }
}

private fun verifyInFlightSearchAfterVaultLock(
    viewModelStore: ViewModelStore,
    vaultAuth: VaultAuthSessionManager,
    marker: String,
    createVm: (ByteArray, CoroutineDispatcher, ArchiveViewerOpenHelperFactoryProvider) -> BackupSettingsViewModel,
    pump: () -> Unit,
) {
    val recoveryKey = RecoveryKey.generate()
    val archiveBytes = buildSinglePublicAndVaultArchiveBytes(recoveryKey, "+15551110024", "+15559990024", marker)
    runWithGatedBgExecutor(
        viewModelStore = viewModelStore,
        createVm = { io, factory -> createVm(archiveBytes, io, factory) },
    ) { viewModel, gateArmed, readEntered, allowReadFinish ->
        pump()
        openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "toctou-race.psmsbak")
        assertTrue(awaitViewerReady(viewModel, pump))
        vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
        viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
        assertTrue(awaitViewerCondition(viewModel, pump) { it.isVaultUnlocked && it.totalConversations == 2 })

        gateArmed.set(true)
        viewModel.onArchiveViewerSearchQueryChange(marker)
        assertTrue(awaitLatchWithIdle(readEntered, pump))

        vaultAuth.lockVaultSession()
        viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = false, showUnlockBanner = true)
        allowReadFinish.countDown()
        assertTrue(awaitViewerCondition(viewModel, pump) { !it.isVaultUnlocked && it.totalConversations == 1 })
        pump()

        val viewer = checkNotNull(viewModel.uiState.value.archiveViewer)
        assertFalse(viewer.isVaultUnlocked)
        assertTrue(viewer.searchHits.none { it.body.contains(marker) })
        assertEquals(1, viewer.hiddenProtectedMessageCount)
    }
}

private fun verifyLockThenUnlockGenerationGuard(
    viewModelStore: ViewModelStore,
    vaultAuth: VaultAuthSessionManager,
    createVm: (ByteArray, CoroutineDispatcher, ArchiveViewerOpenHelperFactoryProvider) -> BackupSettingsViewModel,
    pump: () -> Unit,
) {
    val recoveryKey = RecoveryKey.generate()
    val publicAddr = "+15551110025"
    val vaultAddr = "+15559990025"
    val archiveBytes = buildSinglePublicAndVaultArchiveBytes(recoveryKey, publicAddr, vaultAddr, "PRE_LOCK_STALE_MARKER")
    runWithGatedBgExecutor(
        viewModelStore = viewModelStore,
        createVm = { io, factory -> createVm(archiveBytes, io, factory) },
    ) { viewModel, gateArmed, readEntered, allowReadFinish ->
        pump()
        openArchiveInViewer(viewModel, archiveBytes, recoveryKey, "lock-unlock-gen.psmsbak")
        assertTrue(awaitViewerReady(viewModel, pump))
        vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
        viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
        assertTrue(awaitViewerCondition(viewModel, pump) { it.isVaultUnlocked && it.totalConversations == 2 })

        gateArmed.set(true)
        viewModel.onArchiveViewerOpenConversation(vaultAddr)
        assertTrue(awaitLatchWithIdle(readEntered, pump))

        vaultAuth.lockVaultSession()
        viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = false, showUnlockBanner = true)
        vaultAuth.unlockVaultWithPinForMode("123456".toCharArray())
        viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
        assertTrue(awaitViewerCondition(viewModel, pump) { it.isVaultUnlocked && it.totalConversations == 2 })

        viewModel.onArchiveViewerOpenConversation(publicAddr)
        assertTrue(
            awaitViewerCondition(viewModel, pump) {
                it.selectedConversationKey == publicAddr && !it.isLoadingMoreMessages && it.threadMessages.size == 1
            },
        )

        allowReadFinish.countDown()
        Thread.sleep(50L)
        pump()

        val viewer = checkNotNull(viewModel.uiState.value.archiveViewer)
        assertTrue(viewer.isVaultUnlocked)
        assertEquals(publicAddr, viewer.selectedConversationKey)
        assertEquals(listOf("Public message"), viewer.threadMessages.map { it.body })
    }
}
