package com.mysmsapp.privatesms.feature.backup

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.ConflictResolutionPolicy
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SidecarBlobReference
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.SuppressionTombstoneRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.NoOpDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.export.SmsBackupRestoreXmlImporter
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreArchivePreview
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationKeyNormalizer
import com.mysmsapp.privatesms.feature.backup.restore.RestoreConversationSummary
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import com.mysmsapp.privatesms.feature.backup.restore.SidecarBlobSource
import com.mysmsapp.privatesms.feature.backup.restore.XmlImportOutcome
import com.mysmsapp.privatesms.feature.backup.restore.XmlPreviewOutcome
import com.mysmsapp.privatesms.feature.backup.saf.DirectoryBackedSafTreeGateway
import com.mysmsapp.privatesms.feature.backup.saf.SafBackupStorage
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModel
import com.mysmsapp.privatesms.feature.backup.ui.BackupSettingsViewModelOptions
import com.mysmsapp.privatesms.feature.backup.ui.BackupStatusKind
import com.mysmsapp.privatesms.feature.backup.ui.PendingRestorePreview
import com.mysmsapp.privatesms.feature.backup.ui.RestoreArchiveSource
import com.mysmsapp.privatesms.feature.backup.ui.RestorePreviewBottomSheet
import com.mysmsapp.privatesms.feature.backup.ui.RestoreStagingDirectoryProvider
import com.mysmsapp.privatesms.feature.backup.worker.BackupOrchestrator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN284RestoreConversationAndDateFilterTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    private data class BuiltMultiThreadArchive(
        val archiveBytes: ByteArray,
        val blobs: Map<String, ByteArray>,
        val aliceBlobSha: String,
        val bobBlobSha: String,
    )

    private fun createEncryptedBlob(
        payload: ByteArray,
        backupId: UUID,
    ): Pair<SidecarBlobReference, ByteArray> {
        val sha = PartPayloadHasher.sha256Hex(payload)
        val out = ByteArrayOutputStream()
        val meta =
            SidecarBlobCipher.encryptBlob(
                plaintextInput = ByteArrayInputStream(payload),
                ciphertextOutput = out,
                expectedSha256Hex = sha,
                backupId = backupId,
            )
        return SidecarBlobReference(
            sha256Hex = meta.sha256Hex,
            keyBase64 = meta.keyBase64,
            plaintextSizeBytes = meta.plaintextSizeBytes,
            originBackupId = backupId.toString(),
        ) to out.toByteArray()
    }

    private fun buildMultiThreadStreamingArchive(passphrase: CharArray): BuiltMultiThreadArchive {
        val backupId = UUID.randomUUID()
        val (aliceBlobRef, aliceBlobBytes) = createEncryptedBlob("alice-photo-bytes".encodeToByteArray(), backupId)
        val (bobBlobRef, bobBlobBytes) = createEncryptedBlob("bob-photo-bytes".encodeToByteArray(), backupId)
        val archiveOut = ByteArrayOutputStream()
        val artifactStore =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveOut

                override fun openInputStream(): InputStream = ByteArrayInputStream(archiveOut.toByteArray())
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = artifactStore,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = backupId,
            createdAtEpochMillis = T_DAY_3,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    schemaVersion = BackupPayload.CURRENT_SCHEMA_VERSION,
                    backupId = backupId.toString(),
                    createdAtEpochMs = T_DAY_3,
                ),
            )
            writer.writeRecord(NdjsonArchiveRecord.BlobRef(aliceBlobRef))
            writer.writeRecord(NdjsonArchiveRecord.BlobRef(bobBlobRef))
            writeAliceArchiveRecords(writer::writeRecord, aliceBlobRef)
            writeBobArchiveRecords(writer::writeRecord, bobBlobRef)
            writer.flush()
        }
        return BuiltMultiThreadArchive(
            archiveBytes = archiveOut.toByteArray(),
            blobs =
                mapOf(
                    aliceBlobRef.sha256Hex.lowercase() to aliceBlobBytes,
                    bobBlobRef.sha256Hex.lowercase() to bobBlobBytes,
                ),
            aliceBlobSha = aliceBlobRef.sha256Hex.lowercase(),
            bobBlobSha = bobBlobRef.sha256Hex.lowercase(),
        )
    }

    private fun writeAliceArchiveRecords(
        write: (NdjsonArchiveRecord) -> Unit,
        aliceBlobRef: SidecarBlobReference,
    ) {
        val longSnippetBody = "A".repeat(140) + " end-of-body"
        write(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = ALICE_NUMBER,
                    body = "Alice day 1 hello",
                    timestampEpochMs = T_DAY_1,
                    isIncoming = true,
                    simSlot = 1,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    messageId = "mms-alice-1",
                    timestampEpochMs = T_DAY_2,
                    messageBox = 1,
                    subject = "Alice photo",
                    addresses = listOf(MmsAddressRecord(type = 137, address = ALICE_NUMBER)),
                    parts =
                        listOf(
                            MmsPartRecord(
                                contentType = "text/plain",
                                inlineText = longSnippetBody,
                                byteSize = longSnippetBody.length.toLong(),
                            ),
                            MmsPartRecord(
                                contentType = "image/jpeg",
                                fileName = "alice.jpg",
                                blobSha256 = aliceBlobRef.sha256Hex,
                                byteSize = aliceBlobRef.plaintextSizeBytes,
                            ),
                        ),
                ),
            ),
        )
        writeAliceVaultRecords(write)
    }

    private fun writeAliceVaultRecords(write: (NdjsonArchiveRecord) -> Unit) {
        write(
            NdjsonArchiveRecord.VaultTrashSms(
                VaultTrashSmsRecord(
                    originalMessageMetaId = 101L,
                    threadId = 10L,
                    address = ALICE_NUMBER,
                    storageState = "VAULT_OWNED",
                    timestampMillis = T_DAY_3,
                    displayTitle = "Alice",
                    previewSummary = "Alice secret vault note",
                    createdAtMillis = T_DAY_3,
                    updatedAtMillis = T_DAY_3,
                    body = "Alice secret vault note",
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.SuppressionTombstone(
                SuppressionTombstoneRecord(
                    originalMessageMetaId = 101L,
                    protocol = "SMS",
                    suppressedProviderId = 501L,
                    suppressedProviderUri = "content://sms/501",
                    envelopeFingerprint = "fp-alice-vault",
                    ownershipState = "VAULT_OWNED",
                    createdAtMillis = T_DAY_3,
                ),
            ),
        )
    }

    private fun writeBobArchiveRecords(
        write: (NdjsonArchiveRecord) -> Unit,
        bobBlobRef: SidecarBlobReference,
    ) {
        write(
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = BOB_NUMBER,
                    body = "Bob day 1 message",
                    timestampEpochMs = T_DAY_1 + 1_000L,
                    isIncoming = true,
                    simSlot = 1,
                ),
            ),
        )
        write(
            NdjsonArchiveRecord.Mms(
                MmsMessageRecord(
                    messageId = "mms-bob-1",
                    timestampEpochMs = T_DAY_3 + 1_000L,
                    messageBox = 1,
                    subject = "Bob photo",
                    addresses = listOf(MmsAddressRecord(type = 137, address = BOB_NUMBER)),
                    parts =
                        listOf(
                            MmsPartRecord(contentType = "text/plain", inlineText = "Bob latest pic", byteSize = 14L),
                            MmsPartRecord(
                                contentType = "image/jpeg",
                                fileName = "bob.jpg",
                                blobSha256 = bobBlobRef.sha256Hex,
                                byteSize = bobBlobRef.plaintextSizeBytes,
                            ),
                        ),
                ),
            ),
        )
    }

    private fun createTrackingBlobSource(
        blobs: Map<String, ByteArray>,
        openedShas: MutableSet<String>,
    ): SidecarBlobSource =
        object : SidecarBlobSource {
            override fun blobExists(sha256Hex: String): Boolean = blobs.containsKey(sha256Hex.lowercase())

            override fun openBlobInputStream(sha256Hex: String): InputStream {
                val key = sha256Hex.lowercase()
                openedShas.add(key)
                return ByteArrayInputStream(blobs.getValue(key))
            }
        }

    @Test
    fun psmsbak_pass1ScanCollectsBoundedConversationSummariesAndDateBounds_withoutWritingToStore() =
        runBlocking {
            val passphrase = "wave-n284-passphrase".toCharArray()
            val built = buildMultiThreadStreamingArchive(passphrase)
            val openedBlobs = ConcurrentHashMap.newKeySet<String>()
            val store = InMemorySmsRestoreStore()
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val outcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(built.archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.REQUIRE_USER_CONFIRMATION,
                    blobSource = createTrackingBlobSource(built.blobs, openedBlobs),
                    stagingDirectory = tempFolder.newFolder("staging-scan"),
                    requirePreview = true,
                    includeProtectedVaultInPreview = true,
                )

            assertTrue(outcome is RestoreOutcome.PreviewReady)
            val ready = outcome as RestoreOutcome.PreviewReady
            val preview = ready.preview

            assertEquals(2, preview.smsCount)
            assertEquals(2, preview.mmsCount)
            assertEquals(1, preview.vaultAndTrashCount)
            assertEquals(2, preview.attachmentCount)
            assertEquals(T_DAY_1, preview.earliestTimestampEpochMs)
            assertEquals(T_DAY_3 + 1_000L, preview.latestTimestampEpochMs)
            assertEquals(2, preview.conversations.size)

            // Sorted by latest timestamp descending: Bob (T_DAY_3 + 1000) then Alice (T_DAY_3)
            val bobSummary = preview.conversations[0]
            val aliceSummary = preview.conversations[1]
            assertEquals(BOB_NUMBER, bobSummary.conversationKey)
            assertEquals(2, bobSummary.messageCount)
            assertEquals("Bob latest pic", bobSummary.latestSnippet)
            assertEquals(ALICE_NUMBER, aliceSummary.conversationKey)
            assertEquals(3, aliceSummary.messageCount)
            assertEquals(T_DAY_1, aliceSummary.earliestTimestampEpochMs)
            assertEquals(T_DAY_3, aliceSummary.latestTimestampEpochMs)
            assertTrue(
                "Snippet must be bounded to <= ${RestoreConversationKeyNormalizer.MAX_SNIPPET_LENGTH} chars",
                aliceSummary.latestSnippet.length <= RestoreConversationKeyNormalizer.MAX_SNIPPET_LENGTH,
            )

            // Zero writes and zero blob downloads during Pass 1
            assertTrue(store.currentMessages().isEmpty())
            assertTrue(store.currentMmsMessages().isEmpty())
            assertTrue(openedBlobs.isEmpty())
            ready.pendingSession?.close()
            Unit
        }

    @Test
    fun psmsbak_conversationFilter_restoresOnlySelectedThreadAndItsAttachments_leavingOtherLocalThreadsUntouched() =
        runBlocking {
            val passphrase = "wave-n284-conv-filter".toCharArray()
            val built = buildMultiThreadStreamingArchive(passphrase)
            val openedBlobs = ConcurrentHashMap.newKeySet<String>()
            val existingLocalOtherThread =
                SmsMessageRecord(
                    address = CHARLIE_NUMBER,
                    body = "Charlie stays untouched",
                    timestampEpochMs = T_DAY_1,
                    isIncoming = true,
                    simSlot = 1,
                )
            val store = InMemorySmsRestoreStore(initialMessages = listOf(existingLocalOtherThread))
            val manager = BackupRestoreManager(store = store, logger = PrivacySafeLogger())

            val previewOutcome =
                manager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(built.archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    blobSource = createTrackingBlobSource(built.blobs, openedBlobs),
                    stagingDirectory = tempFolder.newFolder("staging-conv"),
                    requirePreview = true,
                ) as RestoreOutcome.PreviewReady

            val completed =
                manager.resumePendingRestore(
                    session = previewOutcome.pendingSession!!,
                    conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                    contentSelection =
                        previewOutcome.preview.defaultSelection().copy(
                            selectedConversationKeys = setOf(ALICE_NUMBER),
                        ),
                ) as RestoreOutcome.Completed

            // Alice's SMS + Charlie's existing SMS; zero Bob SMS
            val restoredSms = store.currentMessages()
            assertEquals(2, restoredSms.size)
            assertTrue(restoredSms.any { it.address == ALICE_NUMBER })
            assertTrue(restoredSms.any { it.address == CHARLIE_NUMBER })
            assertFalse(restoredSms.any { it.address == BOB_NUMBER })

            // Only Alice's MMS and Alice's blob restored; Bob's blob never opened
            val restoredMms = store.currentMmsMessages()
            assertEquals(1, restoredMms.size)
            assertEquals("mms-alice-1", restoredMms.single().messageId)
            assertTrue(built.aliceBlobSha in openedBlobs)
            assertFalse(built.bobBlobSha in openedBlobs)
            assertEquals(1, completed.summary.vaultItemsRestored)
            assertEquals(1, completed.summary.tombstonesRestored)
        }

    private suspend fun restoreFilteredArchive(
        built: BuiltMultiThreadArchive,
        passphrase: CharArray,
        selection: RestoreContentSelection,
        stagingName: String,
    ): Triple<InMemorySmsRestoreStore, RestoreOutcome.Completed, Set<String>> {
        val store = InMemorySmsRestoreStore()
        val openedBlobs = ConcurrentHashMap.newKeySet<String>()
        val result =
            BackupRestoreManager(store = store, logger = PrivacySafeLogger()).restoreFromArchiveStream(
                openArchiveStream = { ByteArrayInputStream(built.archiveBytes) },
                credential = BackupUnlockCredential.Passphrase(passphrase.copyOf()),
                conflictPolicy = ConflictResolutionPolicy.KEEP_EXISTING,
                blobSource = createTrackingBlobSource(built.blobs, openedBlobs),
                stagingDirectory = tempFolder.newFolder(stagingName),
                requirePreview = false,
                contentSelection = selection,
            ) as RestoreOutcome.Completed
        return Triple(store, result, openedBlobs)
    }

    @Test
    fun psmsbak_dateRangeAndCombinedAndFilter_andClearFiltersRestoreFullDataset() =
        runBlocking {
            val passphrase = "wave-n284-date-filter".toCharArray()
            val built = buildMultiThreadStreamingArchive(passphrase)

            val (dateStore, dateResult, dateOpenedBlobs) =
                restoreFilteredArchive(
                    built,
                    passphrase,
                    RestoreContentSelection(dateRangeStartEpochMs = T_DAY_2, dateRangeEndEpochMs = T_DAY_2),
                    "staging-date",
                )
            assertTrue(dateStore.currentMessages().isEmpty())
            assertEquals(1, dateStore.currentMmsMessages().size)
            assertEquals("mms-alice-1", dateStore.currentMmsMessages().single().messageId)
            assertEquals(0, dateResult.summary.vaultItemsRestored)
            assertEquals(0, dateResult.summary.tombstonesRestored)
            assertEquals(setOf(built.aliceBlobSha), dateOpenedBlobs)

            val (andStore, _, andOpenedBlobs) =
                restoreFilteredArchive(
                    built,
                    passphrase,
                    RestoreContentSelection(selectedConversationKeys = setOf(BOB_NUMBER), dateRangeStartEpochMs = T_DAY_2),
                    "staging-and",
                )
            assertTrue(andStore.currentMessages().isEmpty())
            assertEquals("mms-bob-1", andStore.currentMmsMessages().single().messageId)
            assertEquals(setOf(built.bobBlobSha), andOpenedBlobs)

            val cleared =
                RestoreContentSelection(selectedConversationKeys = setOf(BOB_NUMBER), dateRangeStartEpochMs = T_DAY_2)
                    .clearMessageFilters()
            assertFalse(cleared.hasMessageFilter)
            val (fullStore, _, _) = restoreFilteredArchive(built, passphrase, cleared, "staging-full")
            assertEquals(2, fullStore.currentMessages().size)
            assertEquals(2, fullStore.currentMmsMessages().size)
        }

    private fun buildMultiThreadXmlBytes(): ByteArray {
        val aliceImg = Base64.getEncoder().encodeToString("alice-xml-jpg".encodeToByteArray())
        val bobImg = Base64.getEncoder().encodeToString("bob-xml-jpg".encodeToByteArray())
        val xml =
            """
            <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
            <smses count="4">
              <sms address="$ALICE_NUMBER" date="$T_DAY_1" type="1" body="Alice XML day 1" contact_name="Alice" />
              <sms address="$BOB_NUMBER" date="$T_DAY_1" type="1" body="Bob XML day 1" contact_name="Bob" />
              <mms date="$T_DAY_2" msg_box="1" m_id="xml-alice-mms" sub="Alice Photo" contact_name="Alice">
                <parts>
                  <part seq="0" ct="text/plain" text="Alice XML day 2 mms" />
                  <part seq="1" ct="image/jpeg" name="alice.jpg" data="$aliceImg" />
                </parts>
                <addrs><addr address="$ALICE_NUMBER" type="137" /></addrs>
              </mms>
              <mms date="$T_DAY_3" msg_box="1" m_id="xml-bob-mms" sub="Bob Photo" contact_name="Bob">
                <parts>
                  <part seq="0" ct="text/plain" text="Bob XML day 3 mms" />
                  <part seq="1" ct="image/jpeg" name="bob.jpg" data="$bobImg" />
                </parts>
                <addrs><addr address="$BOB_NUMBER" type="137" /></addrs>
              </mms>
            </smses>
            """.trimIndent()
        return xml.toByteArray(StandardCharsets.UTF_8)
    }

    @Test
    fun xml_pass1ScanAndFilteredImport_supportsConversationDateAndCombinedFilters() =
        runBlocking {
            val xmlBytes = buildMultiThreadXmlBytes()

            val previewStore = InMemorySmsRestoreStore()
            val previewOutcome =
                BackupRestoreManager(
                    store = previewStore,
                    logger = PrivacySafeLogger(),
                ).previewSmsBackupRestoreXml(ByteArrayInputStream(xmlBytes))
            val preview = (previewOutcome as XmlPreviewOutcome.Ready).preview
            assertEquals(2, preview.smsCount)
            assertEquals(2, preview.mmsCount)
            assertEquals(2, preview.attachmentCount)
            assertEquals(T_DAY_1, preview.earliestTimestampEpochMs)
            assertEquals(T_DAY_3, preview.latestTimestampEpochMs)
            assertEquals(listOf("Bob", "Alice"), preview.conversations.map { it.displayLabel })
            assertTrue(previewStore.currentMessages().isEmpty())

            val convStore = InMemorySmsRestoreStore()
            val convReport =
                SmsBackupRestoreXmlImporter(stagingDirectory = tempFolder.newFolder("xml-conv")).importStream(
                    inputStream = ByteArrayInputStream(xmlBytes),
                    restoreStore = convStore,
                    contentSelection = RestoreContentSelection(selectedConversationKeys = setOf(ALICE_NUMBER)),
                )
            assertEquals(1, convReport.importedSms)
            assertEquals(1, convReport.importedMms)
            assertEquals(ALICE_NUMBER, convStore.currentMessages().single().address)
            assertEquals("xml-alice-mms", convStore.currentMmsMessages().single().messageId)

            val andStore = InMemorySmsRestoreStore()
            val andReport =
                SmsBackupRestoreXmlImporter(stagingDirectory = tempFolder.newFolder("xml-and")).importStream(
                    inputStream = ByteArrayInputStream(xmlBytes),
                    restoreStore = andStore,
                    contentSelection = RestoreContentSelection(selectedConversationKeys = setOf(BOB_NUMBER), dateRangeEndEpochMs = T_DAY_2),
                )
            assertEquals(1, andReport.importedSms)
            assertEquals(0, andReport.importedMms)
            assertEquals(BOB_NUMBER, andStore.currentMessages().single().address)

            val fullStore = InMemorySmsRestoreStore()
            val fullOutcome =
                BackupRestoreManager(store = fullStore, logger = PrivacySafeLogger()).importSmsBackupRestoreXml(
                    inputStream = ByteArrayInputStream(xmlBytes),
                    stagingDirectory = tempFolder.newFolder("xml-full"),
                    contentSelection = RestoreContentSelection(selectedConversationKeys = setOf(BOB_NUMBER)).clearMessageFilters(),
                ) as XmlImportOutcome.Completed
            assertEquals(2, fullOutcome.report.importedSms)
            assertEquals(2, fullOutcome.report.importedMms)
        }

    private fun createTestViewModel(
        store: InMemorySmsRestoreStore,
        dispatcher: kotlinx.coroutines.CoroutineDispatcher,
        viewModelStore: ViewModelStore,
    ): BackupSettingsViewModel {
        val logger = PrivacySafeLogger()
        val dispatcherProvider = RoundTripTestDispatcherProvider(dispatcher)
        val safStorage = SafBackupStorage(DirectoryBackedSafTreeGateway(tempFolder.newFolder("saf")), logger)
        val configRepo = FakeBackupConfigRepository()
        val orchestrator =
            BackupOrchestrator(
                configRepository = configRepo,
                safStorage = safStorage,
                driveSyncClient = NoOpDriveSyncClient,
                logger = logger,
                dispatcherProvider = dispatcherProvider,
            )
        val restoreManager = BackupRestoreManager(store = store, logger = logger, dispatcherProvider = dispatcherProvider)
        return registerBackupViewModelInStore(
            viewModelStore,
            BackupSettingsViewModel(
                configRepository = configRepo,
                orchestrator = orchestrator,
                restoreManager = restoreManager,
                restoreStagingDirectoryProvider = RestoreStagingDirectoryProvider { tempFolder.newFolder("vm-staging") },
                dispatcherProvider = dispatcherProvider,
                options = BackupSettingsViewModelOptions(ioDispatcher = dispatcher),
                safStorage = safStorage,
                resources = ApplicationProvider.getApplicationContext<Application>().resources,
            ),
        )
    }

    @Test
    fun viewModel_xmlPreviewFlow_filtersAndImportsSelectedConversationOnConfirm() =
        runTest {
            val viewModelStore = ViewModelStore()
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            Dispatchers.setMain(dispatcher)
            try {
                val xmlBytes =
                    """
                    <smses count="2">
                      <sms address="$ALICE_NUMBER" date="$T_DAY_1" type="1" body="Alice msg" contact_name="Alice" />
                      <sms address="$BOB_NUMBER" date="$T_DAY_2" type="1" body="Bob msg" contact_name="Bob" />
                    </smses>
                    """.trimIndent().toByteArray(StandardCharsets.UTF_8)
                val store = InMemorySmsRestoreStore()
                val viewModel = createTestViewModel(store, dispatcher, viewModelStore)
                advanceUntilIdle()

                viewModel.onPreviewXmlStream(
                    openInputStream = { ByteArrayInputStream(xmlBytes) },
                    displayName = "synctech-export.xml",
                )
                advanceUntilIdle()

                val pending = viewModel.uiState.value.pendingRestorePreview
                assertNotNull("Expected XML preview sheet state to open", pending)
                assertEquals("synctech-export.xml", pending!!.displayName)
                assertEquals(2, pending.preview.conversations.size)
                assertTrue("No writes should happen before confirm", store.currentMessages().isEmpty())

                viewModel.onUpdateRestorePreviewSelection(
                    pending.selection.copy(selectedConversationKeys = setOf(ALICE_NUMBER)),
                )
                viewModel.onConfirmRestorePreview()
                advanceUntilIdle()

                assertNull(viewModel.uiState.value.pendingRestorePreview)
                assertEquals(BackupStatusKind.SUCCESS, viewModel.uiState.value.statusKind)
                assertEquals(1, store.currentMessages().size)
                assertEquals(ALICE_NUMBER, store.currentMessages().single().address)
            } finally {
                tearDownBackupViewModelTest(
                    viewModelStore = viewModelStore,
                    beforeResetMain = { advanceUntilIdle() },
                )
            }
        }

    private fun sampleUiPreview(): RestoreArchivePreview =
        RestoreArchivePreview(
            smsCount = 5,
            mmsCount = 1,
            attachmentCount = 1,
            conversations =
                listOf(
                    RestoreConversationSummary(ALICE_NUMBER, "Alice Family", 4, T_DAY_1, T_DAY_3, "Dinner tonight?"),
                    RestoreConversationSummary(BOB_NUMBER, "Bob Work", 2, T_DAY_1, T_DAY_2, "Project update"),
                ),
            earliestTimestampEpochMs = T_DAY_1,
            latestTimestampEpochMs = T_DAY_3,
        )

    @Test
    fun restorePreviewBottomSheet_conversationPickerSearchSelectAndClearFiltersUpdatesEstimate() {
        val preview = sampleUiPreview()
        var selection by mutableStateOf(preview.defaultSelection())

        composeRule.setContent {
            MySmsTheme {
                RestorePreviewBottomSheet(
                    pending =
                        PendingRestorePreview(
                            archiveSource = RestoreArchiveSource.InMemoryBytes(ByteArray(0)),
                            displayName = "family-backup.psmsbak",
                            verifiedPayloadSha256 = "sha",
                            preview = preview,
                            selection = selection,
                            credential = BackupUnlockCredential.RecoveryKey("KEY"),
                        ),
                    isRestoring = false,
                    onSelectionChange = { selection = it },
                    onConflictPolicyChange = {},
                    onConfirmRestore = {},
                    onDismiss = {},
                )
            }
        }

        composeRule.onNodeWithTag("restore_preview_conversations_btn").performScrollTo().performClick()
        composeRule.onNodeWithTag("restore_conversation_picker_sheet").assertIsDisplayed()
        composeRule.onNodeWithTag("restore_conversation_search_input").performTextInput("Dinner")
        composeRule.onNodeWithTag("restore_conversation_item_$ALICE_NUMBER").performClick()
        composeRule.onNodeWithTag("restore_conversation_apply_btn").performClick()

        assertEquals(setOf(ALICE_NUMBER), selection.selectedConversationKeys)
        composeRule
            .onNodeWithTag("restore_preview_filtered_count")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains("4 matching filters", substring = true)

        composeRule.onNodeWithTag("restore_preview_clear_filters_btn").performScrollTo().performClick()
        assertFalse(selection.hasMessageFilter)
        composeRule.onNodeWithText("All conversations (2)").assertIsDisplayed()
    }

    companion object {
        private const val ALICE_NUMBER = "+15550001111"
        private const val BOB_NUMBER = "+15550002222"
        private const val CHARLIE_NUMBER = "+15550003333"
        private const val T_DAY_1 = 1_765_000_000_000L
        private const val T_DAY_2 = 1_765_086_400_000L
        private const val T_DAY_3 = 1_765_172_800_000L
    }
}
