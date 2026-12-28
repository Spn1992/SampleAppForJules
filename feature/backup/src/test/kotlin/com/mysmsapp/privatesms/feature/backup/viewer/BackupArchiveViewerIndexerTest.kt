package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import android.provider.Telephony
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.BackupPayload
import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.model.VaultTrashSmsRecord
import com.mysmsapp.privatesms.core.model.VaultedThreadRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.feature.backup.BackupArchiveNdjsonCodec
import com.mysmsapp.privatesms.feature.backup.BackupArtifactStore
import com.mysmsapp.privatesms.feature.backup.BackupStorageKind
import com.mysmsapp.privatesms.feature.backup.NdjsonArchiveRecord
import com.mysmsapp.privatesms.feature.backup.SimSubscriptionBackupRecord
import com.mysmsapp.privatesms.feature.backup.StreamingBackupEngine
import com.mysmsapp.privatesms.feature.backup.buildLegacyPsmsbak1ArchiveBytes
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupArchiveViewerIndexerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }
    private val fastArgon2 =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun indexLegacyPsmsbak1_indexesSmsMmsWithoutTouchingLiveStore() =
        runTest {
            val cacheRoot = tempFolder.newFolder("legacy_viewer_cache")
            val passphrase = "correct-horse-battery-staple"
            val longBody =
                "Full legacy archive message body exceeding eighty characters to ensure zero truncation " +
                    "when viewing historical messages inside the ephemeral archive viewer."
            val archiveBytes = buildLegacyPsmsbak1ArchiveBytes(buildLegacySamplePayload(longBody), passphrase.toCharArray())

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val result =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = cacheRoot,
                    openArchiveStream = { ByteArrayInputStream(archiveBytes) },
                    credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                )

            val dbFile = result.store.dbFile
            result.use { indexed ->
                val stats = indexed.store.getStats(includeProtected = false)
                assertEquals(1, stats.totalConversations)
                assertEquals(2, stats.totalMessages)

                val msgs = indexed.store.getMessagesPage("+15551002000", includeProtected = false)
                assertEquals(2, msgs.totalCount)
                assertEquals(longBody, msgs.items[0].body)
                assertEquals(ArchiveMessageProtocol.MMS, msgs.items[1].protocol)
                assertEquals("Photo", msgs.items[1].subject)
                assertEquals("Check out this photo", msgs.items[1].body)
                assertEquals(1, msgs.items[1].attachments.size)
                assertEquals("image/png", msgs.items[1].attachments[0].contentType)
                assertEquals("sunset.png", msgs.items[1].attachments[0].fileName)
            }
            assertFalse("Ephemeral DB must be deleted on close", dbFile.exists())
        }

    @Test
    fun indexStreamingPsmsbak2_indexesMessagesSimLabelsVaultAndTrashScopes() =
        runTest {
            val cacheRoot = tempFolder.newFolder("streaming_viewer_cache")
            val stagingDir = tempFolder.newFolder("streaming_staging")
            val archiveFile = File(tempFolder.root, "viewer-streaming.psmsbak")
            val passphrase = "streaming-viewer-passphrase"
            writeStreamingSampleArchive(archiveFile, passphrase)

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val result =
                indexer.indexPsmsbakArchive(
                    context = context,
                    cacheRoot = cacheRoot,
                    openArchiveStream = { archiveFile.inputStream() },
                    credential = BackupUnlockCredential.Passphrase(passphrase.toCharArray()),
                    stagingDirectory = stagingDir,
                )

            val dbFile = result.store.dbFile
            result.use { indexed ->
                val lockedStats = indexed.store.getStats(includeProtected = false)
                assertEquals(1, lockedStats.totalConversations)
                assertEquals(1, lockedStats.totalMessages)
                assertEquals(2, lockedStats.protectedMessageCount)

                val lockedHits = indexed.store.searchMessages("invoice", includeProtected = false)
                assertEquals(1, lockedHits.totalCount)
                assertEquals("+15553334444", lockedHits.items[0].conversationKey)

                val msgs = indexed.store.getMessagesPage("+15553334444", includeProtected = false)
                assertEquals(1, msgs.totalCount)
                assertEquals(2, msgs.items[0].simSlot)
                assertTrue(
                    msgs.items[0]
                        .simLabel
                        .orEmpty()
                        .contains("Personal"),
                )

                val unlockedHits = indexed.store.searchMessages("invoice", includeProtected = true)
                assertEquals(3, unlockedHits.totalCount)
            }
            assertFalse("Ephemeral DB must be deleted on close", dbFile.exists())
        }

    private fun buildLegacySamplePayload(longBody: String): BackupPayload =
        BackupPayload(
            createdAtEpochMs = 1_700_000_000_000L,
            messages =
                listOf(
                    SmsMessageRecord(
                        address = "+15551002000",
                        body = longBody,
                        timestampEpochMs = 1_000L,
                        isIncoming = true,
                        simSlot = 1,
                    ),
                ),
            mmsMessages =
                listOf(
                    MmsMessageRecord(
                        timestampEpochMs = 1_500L,
                        messageBox = Telephony.Mms.MESSAGE_BOX_SENT,
                        subject = "Photo",
                        addresses = listOf(MmsAddressRecord(type = 151, address = "+15551002000")),
                        parts =
                            listOf(
                                MmsPartRecord(seq = 0, contentType = "text/plain", inlineText = "Check out this photo"),
                                MmsPartRecord(seq = 1, contentType = "image/png", fileName = "sunset.png", byteSize = 2048L),
                            ),
                        simSlot = 1,
                    ),
                ),
        )

    private fun writeStreamingSampleArchive(
        archiveFile: File,
        passphrase: String,
    ) {
        val store =
            object : BackupArtifactStore {
                override val storageKind: BackupStorageKind = BackupStorageKind.LOCAL_SAF

                override fun openOutputStream(): OutputStream = archiveFile.outputStream()

                override fun openInputStream(): InputStream = archiveFile.inputStream()
            }
        StreamingBackupEngine().createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.toCharArray(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = fastArgon2,
            backupId = UUID.randomUUID(),
            createdAtEpochMillis = 1_765_002_100_000L,
        ) { sink ->
            val writer = BackupArchiveNdjsonCodec.openWriter(sink)
            sampleStreamingRecords().forEach(writer::writeRecord)
            writer.flush()
        }
    }

    private fun sampleStreamingRecords(): List<NdjsonArchiveRecord> =
        listOf(
            NdjsonArchiveRecord.Header(
                schemaVersion = 1,
                backupId = UUID.randomUUID().toString(),
                createdAtEpochMs = 1_765_002_100_000L,
                simSubscriptions =
                    listOf(
                        SimSubscriptionBackupRecord(
                            subscriptionId = 2,
                            simSlotIndex = 1,
                            displayName = "Personal",
                            carrierName = "T-Mobile",
                        ),
                    ),
            ),
            NdjsonArchiveRecord.VaultedThread(
                VaultedThreadRecord(threadId = 77L, normalizedAddressKey = "+15559998888", lockedAtMillis = 1_900L),
            ),
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15553334444",
                    body = "Streaming archive message with invoice 4242",
                    timestampEpochMs = 5_000L,
                    isIncoming = true,
                    simSlot = 2,
                ),
            ),
            NdjsonArchiveRecord.Sms(
                SmsMessageRecord(
                    address = "+15559998888",
                    body = "Secret vaulted invoice 9999",
                    timestampEpochMs = 6_000L,
                    isIncoming = true,
                ),
            ),
            NdjsonArchiveRecord.VaultTrashSms(
                VaultTrashSmsRecord(
                    originalMessageMetaId = 901L,
                    threadId = 88L,
                    address = "+15557776666",
                    storageState = "TRASH",
                    timestampMillis = 7_000L,
                    body = "Trashed confidential invoice 7777",
                    createdAtMillis = 7_000L,
                    updatedAtMillis = 7_000L,
                ),
            ),
        )

    @Test
    fun indexSyncTechXmlStream_indexesSmsMmsContactNamesAndAttachments() =
        runTest {
            val cacheRoot = tempFolder.newFolder("xml_viewer_cache")
            val xml =
                """
                <?xml version='1.0' encoding='UTF-8' standalone='yes' ?>
                <smses count="2">
                  <sms protocol="0" address="+15556667777" date="1700000001000" type="1" body="Hello from SyncTech XML backup with full text" contact_name="Clara Oswald" sub_id="1" />
                  <mms date="1700000002000" msg_box="2" address="+15556667777" contact_name="Clara Oswald" sub="Dinner plans">
                    <parts>
                      <part seq="0" ct="text/plain" text="See you at 7pm!" />
                      <part seq="1" ct="image/jpeg" name="menu.jpg" cl="menu.jpg" data="aGVsbG8=" />
                    </parts>
                  </mms>
                </smses>
                """.trimIndent()

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val result =
                indexer.indexSyncTechXmlStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    xmlInputStream = ByteArrayInputStream(xml.toByteArray(StandardCharsets.UTF_8)),
                )

            result.use { indexed ->
                val convs = indexed.store.getConversationsPage(includeProtected = false)
                assertEquals(1, convs.totalCount)
                assertEquals("Clara Oswald", convs.items[0].displayLabel)
                assertEquals(2, convs.items[0].messageCount)

                val msgs = indexed.store.getMessagesPage("+15556667777", includeProtected = false)
                assertEquals(2, msgs.totalCount)
                assertEquals("Hello from SyncTech XML backup with full text", msgs.items[0].body)
                assertEquals(ArchiveMessageProtocol.MMS, msgs.items[1].protocol)
                assertEquals("See you at 7pm!", msgs.items[1].body)
                assertEquals(1, msgs.items[1].attachments.size)
                assertEquals("image/jpeg", msgs.items[1].attachments[0].contentType)
                assertEquals("menu.jpg", msgs.items[1].attachments[0].fileName)

                val hits = indexed.store.searchMessages("Clara", includeProtected = false)
                assertEquals(2, hits.totalCount)
            }
        }

    @Test
    fun indexPlaintextBackupStream_indexesPlaintextV1JsonAndSkipsMalformedEntries() =
        runTest {
            val cacheRoot = tempFolder.newFolder("json_v1_viewer_cache")
            val json =
                """
                {
                  "format": "mysmsapp_plaintext_v1",
                  "exportedAt": "2026-01-15T10:00:00Z",
                  "messages": [
                    {
                      "sender": "+15551112222",
                      "timestampEpochMs": 1700000001000,
                      "direction": "RECEIVED",
                      "body": "Hello from plaintext v1 JSON"
                    },
                    {
                      "address": "+15551112222",
                      "timestampIso": "2026-01-15T10:05:00Z",
                      "direction": "SENT",
                      "body": "Reply with ISO timestamp"
                    },
                    "not-an-object",
                    {
                      "sender": "",
                      "timestampEpochMs": 1700000003000,
                      "body": "Missing sender should be skipped"
                    },
                    {
                      "sender": "+15559990000",
                      "timestampEpochMs": 0,
                      "body": "Invalid timestamp should be skipped"
                    }
                  ]
                }
                """.trimIndent()

            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val result =
                indexer.indexPlaintextBackupStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    inputStream = ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)),
                )

            val dbFile = result.store.dbFile
            result.use { indexed ->
                assertEquals(2, indexed.preview.smsCount)
                assertEquals(0, indexed.preview.mmsCount)

                val convs = indexed.store.getConversationsPage(includeProtected = false)
                assertEquals(1, convs.totalCount)
                assertEquals(2, convs.items[0].messageCount)

                val msgs = indexed.store.getMessagesPage("+15551112222", includeProtected = false)
                assertEquals(2, msgs.totalCount)
                assertEquals("Hello from plaintext v1 JSON", msgs.items[0].body)
                assertTrue(msgs.items[0].isIncoming)
                assertEquals("Reply with ISO timestamp", msgs.items[1].body)
                assertFalse(msgs.items[1].isIncoming)
            }
            assertFalse("Ephemeral DB must be deleted on close", dbFile.exists())
        }

    @Test
    fun indexPlaintextBackupStream_indexesFossifySmsMmsAttachmentsAndSkipsMalformedEntries() =
        runTest {
            val cacheRoot = tempFolder.newFolder("fossify_viewer_cache")
            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)
            val result =
                indexer.indexPlaintextBackupStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    inputStream = ByteArrayInputStream(sampleFossifyJson().toByteArray(Charsets.UTF_8)),
                )

            result.use { indexed ->
                assertEquals(1, indexed.preview.smsCount)
                assertEquals(1, indexed.preview.mmsCount)
                assertEquals(1, indexed.preview.attachmentCount)

                val convs = indexed.store.getConversationsPage(includeProtected = false)
                assertEquals(1, convs.totalCount)
                assertEquals(2, convs.items[0].messageCount)

                val msgs = indexed.store.getMessagesPage("+15553334444", includeProtected = false)
                assertEquals(2, msgs.totalCount)
                assertEquals("Fossify SMS hello", msgs.items[0].body)
                assertEquals(2, msgs.items[0].simSlot)
                assertEquals(ArchiveMessageProtocol.MMS, msgs.items[1].protocol)
                assertEquals("Trip photos", msgs.items[1].subject)
                assertEquals("Here is the sunset", msgs.items[1].body)
                assertEquals(1, msgs.items[1].attachments.size)
                assertEquals("image/jpeg", msgs.items[1].attachments[0].contentType)
                assertEquals("sunset.jpg", msgs.items[1].attachments[0].fileName)
            }
        }

    private fun sampleFossifyJson(): String =
        """
        [
          {
            "address": "+15553334444",
            "body": "Fossify SMS hello",
            "date": 1700000010000,
            "type": 1,
            "subscription_id": 2
          },
          {
            "backup_type": "mms",
            "date": 1700000020,
            "msg_box": 2,
            "sub": "Trip photos",
            "addresses": [
              { "address": "+15553334444", "type": 151 }
            ],
            "parts": [
              { "ct": "application/smil", "text": "<smil/>" },
              { "ct": "text/plain", "text": "Here is the sunset" },
              { "ct": "image/jpeg", "name": "sunset.jpg", "data": "aGVsbG8=" }
            ]
          },
          12345,
          {
            "address": "",
            "body": "Malformed SMS without address",
            "date": 1700000030000
          }
        ]
        """.trimIndent()

    @Test
    fun indexPlaintextBackupStream_rejectsMalformedAndUnsupportedStreams() =
        runTest {
            val cacheRoot = tempFolder.newFolder("malformed_viewer_cache")
            val indexer = BackupArchiveViewerIndexer(factoryProvider = testFactoryProvider)

            assertThrowsIoException {
                indexer.indexPlaintextBackupStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    inputStream = ByteArrayInputStream("not xml or json".toByteArray(Charsets.UTF_8)),
                )
            }
            assertThrowsIoException {
                indexer.indexPlaintextBackupStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    inputStream = ByteArrayInputStream("""{"format":"unknown_v9","messages":[]}""".toByteArray(Charsets.UTF_8)),
                )
            }
            assertThrowsIoException {
                indexer.indexPlaintextBackupStream(
                    context = context,
                    cacheRoot = cacheRoot,
                    inputStream = ByteArrayInputStream("""[{"address":"+15551112222","body":"truncated""".toByteArray(Charsets.UTF_8)),
                )
            }
            val viewerDir = File(cacheRoot, "archive_viewer")
            assertTrue(
                "Ephemeral DB files must be cleaned up on indexing failure",
                !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
            )
        }

    private suspend fun assertThrowsIoException(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IOException to be thrown")
        } catch (_: IOException) {
            // Expected
        }
    }
}
