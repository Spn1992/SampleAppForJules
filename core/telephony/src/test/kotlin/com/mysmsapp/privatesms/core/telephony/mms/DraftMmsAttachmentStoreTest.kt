package com.mysmsapp.privatesms.core.telephony.mms

import android.content.Context
import android.net.Uri
import androidx.core.net.toUri
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.testing.TestListenableWorkerBuilder
import androidx.work.workDataOf
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.TelephonyDataErasureCleaner
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsAttachmentPreparer
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsStagedFilePruneWorker
import io.mockk.spyk
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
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
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.InputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DraftMmsAttachmentStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        File(context.filesDir, DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME).deleteRecursively()
    }

    @After
    fun tearDown() {
        MmsStagedFilePruneWorker.testAppMetadataDaoOverride = null
        db.close()
        File(context.filesDir, DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME).deleteRecursively()
    }

    @Test
    fun `stages payload encrypted at rest with UUID filename and decrypts verified bytes`() {
        val rootDir = tempFolder.newFolder("draft_encrypt")
        val store = DraftMmsAttachmentStore.createForTest(rootDir)
        val payload = "SECRET_MMS_DRAFT_PAYLOAD_9820144120".toByteArray(Charsets.UTF_8)

        val staged =
            store.stageAttachmentInput(
                MmsAttachmentInput(
                    contentType = "image/jpeg",
                    bytes = payload,
                    filename = "private_passport_scan.jpg",
                ),
            )
        assertNotNull(staged)
        val attachment = checkNotNull(staged)
        assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(attachment.uri))

        val draftDir = File(rootDir, DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME)
        val files = draftDir.listFiles().orEmpty().filter { it.isFile }
        assertEquals(1, files.size)
        val cipherFile = files.single()
        assertTrue(cipherFile.name.startsWith("draft_"))
        assertTrue(cipherFile.name.endsWith(".tink"))
        assertFalse(cipherFile.name.contains("passport"))

        val rawCipherText = cipherFile.readBytes().toString(Charsets.ISO_8859_1)
        assertFalse(rawCipherText.contains("SECRET_MMS_DRAFT_PAYLOAD"))
        assertFalse(rawCipherText.contains("passport"))

        val decrypted = store.readStagedAttachmentInput(attachment.uri)
        assertNotNull(decrypted)
        assertArrayEquals(payload, decrypted!!.bytes)
        assertEquals("image/jpeg", decrypted.contentType)
        assertEquals("private_passport_scan.jpg", decrypted.filename)
    }

    @Test
    fun `detects tampered ciphertext and enforces per-file and total staging quotas`() {
        val rootDir = tempFolder.newFolder("draft_quota")
        val store =
            DraftMmsAttachmentStore.createForTest(
                appFilesDir = rootDir,
                maxSingleAttachmentBytes = 512L,
                maxTotalStagingBytes = 1_200L,
            )

        assertNull(store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", ByteArray(600) { 1 }, "too_big.jpg")))

        val first = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", ByteArray(400) { 2 }, "a.jpg"))
        val second = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", ByteArray(400) { 3 }, "b.jpg"))
        assertNotNull(first)
        assertNotNull(second)
        // Third exceeds total quota (two encrypted ~456B files + 400B > 1200B)
        assertNull(store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", ByteArray(400) { 4 }, "c.jpg")))

        // Tamper with first ciphertext file on disk
        val firstUuid = StagedDraftAttachmentToken.extractAttachmentId(first!!.uri)!!
        val cipherFile = File(rootDir, DraftMmsAttachmentStore.buildRelativeFilePath(firstUuid))
        val bytes = cipherFile.readBytes()
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        cipherFile.writeBytes(bytes)

        assertNull(store.readStagedAttachmentInput(first.uri))
    }

    @Test
    fun `AndroidMmsAttachmentUriLoader reads staged tokens and blocks unsafe external URIs`() {
        val store = DraftMmsAttachmentStore.createForTest(context.filesDir)
        val loader = AndroidMmsAttachmentUriLoader(context, store)
        val payload = byteArrayOf(10, 20, 30, 40)
        val staged = store.stageAttachmentInput(MmsAttachmentInput("image/png", payload, "pic.png"))!!

        val inspected = loader.inspectUri(staged.uri.toUri())
        assertEquals(staged, inspected)
        val read = loader.readAttachmentInput(staged.uri.toUri())
        assertArrayEquals(payload, read!!.bytes)

        // Unsafe external URIs remain blocked
        assertNull(loader.readAttachmentInput("file:///data/data/secret.txt".toUri()))
        assertNull(loader.readAttachmentInput("content://${context.packageName}.fileprovider/files/a.jpg".toUri()))
    }

    @Test
    fun `erasure notifier and TelephonyDataErasureCleaner wipe draft_mms_attachments`() {
        val store = DraftMmsAttachmentStore.createForTest(context.filesDir)
        val draftDir = File(context.filesDir, DraftMmsAttachmentStore.DRAFT_MMS_ATTACHMENTS_DIR_NAME)

        assertNotNull(store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2, 3), "one.jpg")))
        assertEquals(1, draftDir.listFiles().orEmpty().size)
        DatabaseDataErasureNotifier.notifyAllAppDataErased()
        assertTrue(draftDir.listFiles().orEmpty().isEmpty())

        assertNotNull(store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(4, 5, 6), "two.jpg")))
        assertEquals(1, draftDir.listFiles().orEmpty().size)
        TelephonyDataErasureCleaner.wipePersistedTelephonyState(context)
        assertTrue(draftDir.listFiles().orEmpty().isEmpty())
    }

    @Test
    fun `MmsStagedFilePruneWorker sweeps old orphan draft files while keeping active drafts`() =
        runBlocking {
            val store = DraftMmsAttachmentStore.createForTest(context.filesDir)
            val activeReply = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(1, 2), "reply.jpg"))!!
            val activeCompose = store.stageAttachmentInput(MmsAttachmentInput("image/png", byteArrayOf(3, 4), "compose.png"))!!
            val oldOrphan = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(5, 6), "orphan_old.jpg"))!!
            val freshOrphan = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", byteArrayOf(7, 8), "orphan_fresh.jpg"))!!

            db.appMetadataDao().upsertValue(
                key = "reply_draft_attachments:thread:42",
                value = MmsDraftAttachmentCodec.encodeAttachments(listOf(activeReply)),
                nowMillis = 1_000L,
            )
            db.appMetadataDao().upsertValue(
                key = "compose_draft_attachments_v1",
                value = MmsDraftAttachmentCodec.encodeAttachments(listOf(activeCompose)),
                nowMillis = 1_000L,
            )

            val nowMs = System.currentTimeMillis()
            val staleTimestamp = nowMs - 48L * 60L * 60L * 1000L
            for (tokenUri in listOf(activeReply.uri, activeCompose.uri, oldOrphan.uri)) {
                val uuid = StagedDraftAttachmentToken.extractAttachmentId(tokenUri)!!
                File(context.filesDir, DraftMmsAttachmentStore.buildRelativeFilePath(uuid)).setLastModified(staleTimestamp)
            }

            MmsStagedFilePruneWorker.testAppMetadataDaoOverride = db.appMetadataDao()
            val worker =
                TestListenableWorkerBuilder<MmsStagedFilePruneWorker>(context)
                    .setInputData(workDataOf(MmsStagedFilePruneWorker.KEY_MAX_AGE_MS to 24L * 60L * 60L * 1000L))
                    .build()

            val result = worker.doWork()
            assertTrue(result is ListenableWorker.Result.Success)
            val output = (result as ListenableWorker.Result.Success).outputData
            assertEquals(1, output.getInt(MmsStagedFilePruneWorker.KEY_PRUNED_DRAFT_ATTACHMENTS_COUNT, -1))
            assertNotNull(store.inspectStagedToken(activeReply.uri))
            assertNotNull(store.inspectStagedToken(activeCompose.uri))
            assertNotNull(store.inspectStagedToken(freshOrphan.uri))
            assertNull(store.inspectStagedToken(oldOrphan.uri))
        }

    @Test
    fun `isStagedTokenReadable validates token size and non-empty file without decrypting`() {
        val rootDir = tempFolder.newFolder("draft_probe")
        val cryptoSpy = spyk(TinkStreamingAttachmentCrypto(rootDir, EphemeralAesGcmKeyWrapper()))
        val store = DraftMmsAttachmentStore(appFilesDir = rootDir, attachmentCrypto = cryptoSpy, maxSingleAttachmentBytes = 512L)
        val staged = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", ByteArray(128) { 7 }, "probe.jpg"))!!

        assertTrue(store.isStagedTokenReadable(staged.uri))
        verify(exactly = 0) { cryptoSpy.decryptAndVerifyAttachment(any(), any()) }

        // Exceeding maxSingleAttachmentBytes is rejected without decrypting
        val strictStore = DraftMmsAttachmentStore(appFilesDir = rootDir, attachmentCrypto = cryptoSpy, maxSingleAttachmentBytes = 64L)
        assertFalse(strictStore.isStagedTokenReadable(staged.uri))

        // Empty (0-byte) .tink file is rejected
        val uuid = StagedDraftAttachmentToken.extractAttachmentId(staged.uri)!!
        val cipherFile = File(rootDir, DraftMmsAttachmentStore.buildRelativeFilePath(uuid))
        cipherFile.writeBytes(ByteArray(0))
        assertFalse(store.isStagedTokenReadable(staged.uri))

        // Missing file is rejected
        assertTrue(cipherFile.delete())
        assertFalse(store.isStagedTokenReadable(staged.uri))
        verify(exactly = 0) { cryptoSpy.decryptAndVerifyAttachment(any(), any()) }
    }

    @Test
    fun `AndroidMmsAttachmentUriLoader isAttachmentReadable probes without reading payload bytes`() {
        val cryptoSpy = spyk(TinkStreamingAttachmentCrypto(context.filesDir, EphemeralAesGcmKeyWrapper()))
        val store = DraftMmsAttachmentStore(appFilesDir = context.filesDir, attachmentCrypto = cryptoSpy)
        val loader = AndroidMmsAttachmentUriLoader(context, store)

        val staged = store.stageAttachmentInput(MmsAttachmentInput("video/mp4", byteArrayOf(1, 2, 3, 4), "clip.mp4"))!!
        assertTrue(loader.isAttachmentReadable(staged.uri.toUri()))
        verify(exactly = 0) { cryptoSpy.decryptAndVerifyAttachment(any(), any()) }

        val externalUri = "content://media/external/video/media/888".toUri()
        var closed = false
        val noReadStream =
            object : InputStream() {
                override fun read(): Int = error("Payload bytes must not be read during readability probe")

                override fun read(
                    b: ByteArray,
                    off: Int,
                    len: Int,
                ): Int = error("Payload bytes must not be read during readability probe")

                override fun close() {
                    closed = true
                }
            }
        Shadows.shadowOf(context.contentResolver).registerInputStream(externalUri, noReadStream)
        assertTrue(loader.isAttachmentReadable(externalUri))
        assertTrue(closed)

        assertFalse(loader.isAttachmentReadable("file:///data/data/secret.txt".toUri()))
        assertFalse(loader.isAttachmentReadable("content://${context.packageName}.fileprovider/files/a.jpg".toUri()))
        assertFalse(loader.isAttachmentReadable("content://sms/1".toUri()))
    }

    @Test
    fun `MmsDraftBudgetEstimator skips reads for non-raster attachments and cuts screen-open decryptions`() {
        val rootDir = tempFolder.newFolder("draft_budget_probe")
        val cryptoSpy = spyk(TinkStreamingAttachmentCrypto(rootDir, EphemeralAesGcmKeyWrapper()))
        val store = DraftMmsAttachmentStore(appFilesDir = rootDir, attachmentCrypto = cryptoSpy)
        val stagedVideo = store.stageAttachmentInput(MmsAttachmentInput("video/mp4", ByteArray(40_000) { 1 }, "v.mp4"))!!
        val stagedAudio = store.stageAttachmentInput(MmsAttachmentInput("audio/mp4", ByteArray(25_000) { 2 }, "a.m4a"))!!
        val stagedGif = store.stageAttachmentInput(MmsAttachmentInput("image/gif", ByteArray(15_000) { 3 }, "g.gif"))!!
        val stagedRaster = store.stageAttachmentInput(MmsAttachmentInput("image/jpeg", ByteArray(10_000) { 4 }, "p.jpg"))!!
        val attachments = listOf(stagedVideo, stagedAudio, stagedGif, stagedRaster)

        // Restore-time readability probe performs zero decryptions across all 4 staged attachments
        assertTrue(attachments.all { store.isStagedTokenReadable(it.uri) })
        verify(exactly = 0) { cryptoSpy.decryptAndVerifyAttachment(any(), any()) }

        val readUris = mutableListOf<String>()
        val loader =
            object : MmsAttachmentUriLoader {
                override fun inspectUri(uri: Uri): DraftMmsAttachment? = store.inspectStagedToken(uri.toString())

                override fun readAttachmentInput(uri: Uri): MmsAttachmentInput? {
                    readUris += uri.toString()
                    return store.readStagedAttachmentInput(uri.toString())
                }

                override fun isAttachmentReadable(uri: Uri): Boolean = store.isStagedTokenReadable(uri.toString())
            }
        val resolver =
            object : MmsCarrierConfigResolver {
                override fun resolveForSubscription(subscriptionId: Int): MmsCarrierConfig =
                    MmsCarrierConfig(subscriptionId = subscriptionId, maxMessageSizeBytes = 307_200)
            }
        val estimator = MmsDraftBudgetEstimator(MmsAttachmentPreparer(), resolver, loader)
        val budget = estimator.estimateBudget(attachments = attachments, textBody = "hi", subscriptionId = 1)

        // Only the raster image is decrypted; non-raster attachments reuse metadata sizeBytes
        assertEquals(listOf(stagedRaster.uri), readUris)
        verify(exactly = 1) { cryptoSpy.decryptAndVerifyAttachment(any(), any()) }
        assertEquals(90_000, budget.estimatedAttachmentsBytes)
        assertEquals(90_002, budget.estimatedTotalBytes)
    }

    @Test
    fun `openInputStream returns markable plaintext stream for valid draft and null for tampered or missing`() {
        val rootDir = tempFolder.newFolder("draft_open_stream")
        val store = DraftMmsAttachmentStore.createForTest(rootDir)
        val payload = "ENCRYPTED_DRAFT_THUMBNAIL_BYTES".toByteArray(Charsets.UTF_8)
        val staged = store.stageAttachmentInput(MmsAttachmentInput("image/png", payload, "thumb.png"))!!

        val stream = store.openInputStream(staged.uri)
        assertNotNull(stream)
        stream!!.use { input ->
            assertTrue("openInputStream must return a markable stream", input.markSupported())
            input.mark(Int.MAX_VALUE)
            assertArrayEquals(payload, input.readBytes())
            input.reset()
            assertArrayEquals(payload, input.readBytes())
        }

        assertNull(store.openInputStream("content://media/external/images/1"))
        assertNull(store.openInputStream("privatesms-draft://attachment/nonexistent"))

        // Tamper ciphertext file on disk -> openInputStream returns null
        val uuid = StagedDraftAttachmentToken.extractAttachmentId(staged.uri)!!
        val cipherFile = File(rootDir, DraftMmsAttachmentStore.buildRelativeFilePath(uuid))
        val bytes = cipherFile.readBytes()
        bytes[bytes.lastIndex] = (bytes[bytes.lastIndex].toInt() xor 0xFF).toByte()
        cipherFile.writeBytes(bytes)
        assertNull(store.openInputStream(staged.uri))

        // Delete ciphertext file -> openInputStream returns null
        assertTrue(cipherFile.delete())
        assertNull(store.openInputStream(staged.uri))
    }
}
