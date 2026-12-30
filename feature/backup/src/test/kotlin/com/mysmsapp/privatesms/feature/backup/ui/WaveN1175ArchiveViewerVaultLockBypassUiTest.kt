package com.mysmsapp.privatesms.feature.backup.ui

import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.lifecycle.ViewModelStore
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.DispatcherProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.ArchivedMmsAddrRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPartRecord
import com.mysmsapp.privatesms.core.model.ArchivedMmsPduRecord
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SafFolderConfig
import com.mysmsapp.privatesms.core.model.SafProviderType
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.VaultTrashMmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.FakeBackupConfigRepository
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.registerBackupViewModelInStore
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.tearDownBackupViewModelTest
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveAttachmentMetadata
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageProtocol
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveMessageScope
import com.mysmsapp.privatesms.feature.backup.viewer.ArchiveViewerMessage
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest
import java.util.UUID

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h920dp-xxhdpi")
class WaveN1175ArchiveViewerVaultLockBypassUiTest {
    @get:Rule(order = 0)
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

    @get:Rule(order = 1)
    val tempFolder = TemporaryFolder()

    @get:Rule(order = 2)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val testDispatcher = StandardTestDispatcher()
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }
    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )
    private lateinit var viewModelStore: ViewModelStore
    private lateinit var context: Context
    private lateinit var cacheRoot: File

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
        cacheRoot = tempFolder.newFolder("vm_vault_lock_cache")
    }

    @After
    fun tearDown() {
        tearDownBackupViewModelTest(
            viewModelStore = viewModelStore,
            beforeResetMain = { testDispatcher.scheduler.advanceUntilIdle() },
        )
    }

    @Test
    fun lockingVaultInMixedConversation_dismissesVaultLightbox_evictsCache_blocksUncachedVaultBlobs_andKeepsPublicPhotosWorking() =
        runTest(testDispatcher) {
            val (viewModel, fixture) = openMixedThreadArchiveInViewer()
            setArchiveViewerContent(viewModel)
            settleUiAndCoroutines()

            val lightboxDialogTag = "${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_dialog"
            val vaultThumbTag = "archive_viewer_attachment_thumb_${fixture.vaultBlobRef1.sha256Hex}"
            val publicThumbTag = "archive_viewer_attachment_thumb_${fixture.publicBlobRef.sha256Hex}"

            // Open Vault photo lightbox while Vault is unlocked.
            composeRule.onNodeWithTag(vaultThumbTag).assertIsDisplayed().performClick()
            settleUiAndCoroutines()
            composeRule.onNodeWithTag(lightboxDialogTag).assertIsDisplayed()

            // Lock Private Vault in the mixed conversation (selectedConversationKey remains "+15551234567").
            viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = false, showUnlockBanner = true)
            settleUiAndCoroutines()

            // Lightbox dialog must be dismissed and both cached & uncached Vault previews must return null.
            assertTrue(
                "Expected Vault photo lightbox dialog to close on Vault lock",
                composeRule.onAllNodesWithTag(lightboxDialogTag).fetchSemanticsNodes().isEmpty(),
            )
            assertNull(
                "Cached Vault image 1 must be evicted and denied when Vault is locked",
                viewModel.loadArchiveViewerPreviewBitmap(fixture.vaultBlobRef1.sha256Hex),
            )
            assertNull(
                "Uncached Vault image 2 must be denied when Vault is locked",
                viewModel.loadArchiveViewerPreviewBitmap(fixture.vaultBlobRef2.sha256Hex),
            )

            // Standard non-protected photo in the same conversation must still load and open in lightbox while locked.
            assertNotNull(
                "Standard non-protected photo must still load while Vault is locked",
                viewModel.loadArchiveViewerPreviewBitmap(fixture.publicBlobRef.sha256Hex),
            )
            composeRule.onNodeWithTag(publicThumbTag).assertIsDisplayed().performClick()
            settleUiAndCoroutines()
            composeRule.onNodeWithTag(lightboxDialogTag).assertIsDisplayed()
        }

    private fun openMixedThreadArchiveInViewer(): Pair<BackupSettingsViewModel, MixedThreadSafFixture> {
        val passphrase = "mixed-thread-passphrase"
        val safDir = tempFolder.newFolder("saf_mixed_dir")
        val safGateway =
            DirectoryBackedSafTreeGateway(safDir).apply {
                grantPersistablePermission(TEST_SAF_TREE_URI)
            }
        val fixture = buildMixedThreadSafFixture(safGateway, passphrase)
        val writeSession =
            safGateway.openArchiveOutputStream(
                treeUri = TEST_SAF_TREE_URI,
                fileName = "mixed-thread.psmsbak",
                epochMs = 1_700_000_000_000L,
            )
        writeSession.outputStream.use { it.write(fixture.archiveBytes) }
        val archiveEntry = writeSession.complete()
        val viewModel = createViewModel(safGateway, fixture.archiveBytes)
        testDispatcher.scheduler.advanceUntilIdle()

        viewModel.onArchiveViewerVaultAccessChanged(isVaultUnlocked = true, showUnlockBanner = false)
        viewModel.onViewSafArchive(archiveEntry)
        viewModel.onUnlockAndRestore(BackupUnlockCredential.Passphrase(passphrase.toCharArray()))
        testDispatcher.scheduler.advanceUntilIdle()
        assertNotNull(
            "Expected archive viewer to open after unlocking SAF archive; error=${viewModel.uiState.value.pendingRestoreUnlock?.errorMessage}",
            viewModel.uiState.value.archiveViewer,
        )
        viewModel.onArchiveViewerOpenConversation("+15551234567")
        testDispatcher.scheduler.advanceUntilIdle()
        return viewModel to fixture
    }

    private fun setArchiveViewerContent(viewModel: BackupSettingsViewModel) {
        composeRule.setContent {
            val uiState by viewModel.uiState.collectAsState()
            val viewerState = uiState.archiveViewer
            if (viewerState != null) {
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    BackupArchiveViewerScreen(
                        state = viewerState,
                        onSearchQueryChange = viewModel::onArchiveViewerSearchQueryChange,
                        onLoadMoreConversations = viewModel::onArchiveViewerLoadMoreConversations,
                        onLoadMoreSearchHits = viewModel::onArchiveViewerLoadMoreSearchHits,
                        onOpenConversation = viewModel::onArchiveViewerOpenConversation,
                        onBackToConversations = viewModel::onArchiveViewerBackToConversations,
                        onLoadMoreMessages = viewModel::onArchiveViewerLoadMoreMessages,
                        onRestoreConversation = viewModel::onArchiveViewerRestoreConversation,
                        onRequestUnlockVault = {},
                        onLoadAttachmentPreview = viewModel::loadArchiveViewerPreviewBitmap,
                    )
                }
            }
        }
    }

    private fun settleUiAndCoroutines() {
        composeRule.waitForIdle()
        testDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()
        testDispatcher.scheduler.advanceUntilIdle()
        composeRule.waitForIdle()
    }

    @Test
    fun threadReader_dismissesLightboxWhenActiveMediaKeyLeavesThreadMessages_andKeepsPublicLightboxWhileLocked() {
        val sampleBitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        val publicMsg =
            ArchiveViewerMessage(
                id = 1L,
                conversationKey = "+15551234567",
                senderLabel = "Alice",
                senderAddress = "+15551234567",
                timestampEpochMs = 1_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.MMS,
                body = "Public photo",
                storageScope = ArchiveMessageScope.INBOX,
                attachments = listOf(ArchiveAttachmentMetadata("image/png", "public.png", 512L, previewMediaKey = "pub-1")),
            )
        val uiStateHolder =
            mutableStateOf(
                BackupArchiveViewerUiState(
                    archiveDisplayName = "backup.psmsbak",
                    selectedConversationKey = "+15551234567",
                    selectedConversationLabel = "Alice",
                    isVaultUnlocked = false,
                    threadMessages = listOf(publicMsg),
                ),
            )

        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.LIGHT) {
                BackupArchiveViewerScreen(
                    state = uiStateHolder.value,
                    onSearchQueryChange = {},
                    onLoadMoreConversations = {},
                    onLoadMoreSearchHits = {},
                    onOpenConversation = { _, _ -> },
                    onBackToConversations = {},
                    onLoadMoreMessages = {},
                    onRestoreConversation = {},
                    onRequestUnlockVault = {},
                    onLoadAttachmentPreview = { sampleBitmap },
                )
            }
        }
        composeRule.waitForIdle()

        val lightboxDialogTag = "${BackupArchiveViewerTestTags.PHOTO_LIGHTBOX_PREFIX}_dialog"
        composeRule.onNodeWithTag("archive_viewer_attachment_thumb_pub-1").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(lightboxDialogTag).assertIsDisplayed()

        // Removing the message containing pub-1 from threadMessages must dismiss the active lightbox.
        uiStateHolder.value = uiStateHolder.value.copy(threadMessages = emptyList())
        composeRule.waitForIdle()
        assertTrue(
            "Expected lightbox to close when active media keys leave threadMessages",
            composeRule.onAllNodesWithTag(lightboxDialogTag).fetchSemanticsNodes().isEmpty(),
        )
    }

    private fun createViewModel(
        safGateway: DirectoryBackedSafTreeGateway,
        archiveBytes: ByteArray,
    ): BackupSettingsViewModel {
        val configRepo =
            FakeBackupConfigRepository(
                safFolderConfig =
                    SafFolderConfig(
                        treeUri = TEST_SAF_TREE_URI,
                        displayPath = "Backups",
                        providerType = SafProviderType.LOCAL_STORAGE,
                        hasPersistedReadWritePermission = true,
                    ),
            )
        val logger = PrivacySafeLogger()
        val safStorage = SafBackupStorage(safGateway, logger)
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
                store = InMemorySmsRestoreStore(),
                logger = logger,
                dispatcherProvider = testDispatcherProvider,
            )
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                archiveStreamOpener = BackupArchiveStreamOpener { ByteArrayInputStream(archiveBytes) },
                safStorage = safStorage,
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

    private data class MixedThreadSafFixture(
        val archiveBytes: ByteArray,
        val publicBlobRef: SidecarBlobReference,
        val vaultBlobRef1: SidecarBlobReference,
        val vaultBlobRef2: SidecarBlobReference,
    )

    private fun buildMixedThreadSafFixture(
        safGateway: DirectoryBackedSafTreeGateway,
        passphrase: String,
    ): MixedThreadSafFixture {
        val backupId = UUID.randomUUID()
        val publicRef = encryptAndWriteSafBlob(createSolidPngBytes(Color.BLUE), backupId, safGateway)
        val vaultRef1 = encryptAndWriteSafBlob(createSolidPngBytes(Color.RED), backupId, safGateway)
        val vaultRef2 = encryptAndWriteSafBlob(createSolidPngBytes(Color.MAGENTA), backupId, safGateway)
        val records = buildMixedThreadRecords(backupId, publicRef, vaultRef1, vaultRef2)

        val out = ByteArrayOutputStream()
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = out

                override fun openInputStream(): InputStream = ByteArrayInputStream(out.toByteArray())
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = 1_765_004_000_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            records.forEach(writer::writeRecord)
            writer.flush()
        }

        return MixedThreadSafFixture(
            archiveBytes = out.toByteArray(),
            publicBlobRef = publicRef,
            vaultBlobRef1 = vaultRef1,
            vaultBlobRef2 = vaultRef2,
        )
    }

    private fun buildMixedThreadRecords(
        backupId: UUID,
        publicRef: SidecarBlobReference,
        vaultRef1: SidecarBlobReference,
        vaultRef2: SidecarBlobReference,
    ): List<NdjsonArchiveRecord> =
        listOf(
            NdjsonArchiveRecord.Header(schemaVersion = 1, backupId = backupId.toString(), createdAtEpochMs = 1_765_004_000_000L),
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    timestampEpochMs = 10_000L,
                    messageBox = Telephony.Mms.MESSAGE_BOX_INBOX,
                    addresses = listOf(MmsAddressRecord(type = 137, address = "+15551234567")),
                    parts =
                        listOf(
                            MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = "Public photo"),
                            MmsPartRecord(
                                seq = 1,
                                contentType = "image/png",
                                fileName = "public.png",
                                byteSize = publicRef.plaintextSizeBytes,
                                blobSha256 = publicRef.sha256Hex,
                            ),
                        ),
                ),
            ),
            buildVaultMmsRecord("+15551234567", 11_000L, "Vault photo 1", "vault1.png", vaultRef1),
            buildVaultMmsRecord("+15559998888", 12_000L, "Vault photo 2", "vault2.png", vaultRef2),
            NdjsonArchiveRecord.BlobRef(publicRef),
            NdjsonArchiveRecord.BlobRef(vaultRef1),
            NdjsonArchiveRecord.BlobRef(vaultRef2),
        )

    private fun buildVaultMmsRecord(
        address: String,
        timestampMs: Long,
        body: String,
        fileName: String,
        blobRef: SidecarBlobReference,
    ): NdjsonArchiveRecord.VaultTrashMms =
        NdjsonArchiveRecord.VaultTrashMms(
            VaultTrashMmsRecord(
                originalMessageMetaId = timestampMs,
                threadId = 100L,
                address = address,
                storageState = "VAULT",
                timestampMillis = timestampMs,
                createdAtMillis = timestampMs,
                updatedAtMillis = timestampMs,
                pdu = ArchivedMmsPduRecord(msgBox = Telephony.Mms.MESSAGE_BOX_INBOX, subject = body),
                addresses = listOf(ArchivedMmsAddrRecord(seqOrder = 0, address = address, addrType = 137)),
                parts =
                    listOf(
                        ArchivedMmsPartRecord(seqOrder = 0, seq = 0, contentType = "text/plain", textContent = body),
                        ArchivedMmsPartRecord(
                            seqOrder = 1,
                            seq = 1,
                            contentType = "image/png",
                            fileName = fileName,
                            blobSha256 = blobRef.sha256Hex,
                            plaintextByteSize = blobRef.plaintextSizeBytes,
                        ),
                    ),
            ),
        )

    private fun createSolidPngBytes(color: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun encryptAndWriteSafBlob(
        plaintext: ByteArray,
        backupId: UUID,
        safGateway: DirectoryBackedSafTreeGateway,
    ): SidecarBlobReference {
        val sha = sha256Hex(plaintext)
        val ciphertextOut = ByteArrayOutputStream()
        val encrypted =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(plaintext),
                ciphertextOutput = ciphertextOut,
                expectedSha256Hex = sha,
                backupId = backupId,
            )
        val ciphertextBytes = ciphertextOut.toByteArray()
        safGateway.writeBlobStream(TEST_SAF_TREE_URI, sha) { out -> out.write(ciphertextBytes) }
        return SidecarBlobReference(
            sha256Hex = sha,
            keyBase64 = encrypted.keyBase64,
            originBackupId = backupId.toString(),
            plaintextSizeBytes = plaintext.size.toLong(),
            encryptedSizeBytes = ciphertextBytes.size.toLong(),
            contentType = "image/png",
        )
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    companion object {
        private const val TEST_SAF_TREE_URI = "content://saf/tree"
    }
}
