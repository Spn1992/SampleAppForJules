package com.mysmsapp.privatesms.core.telephony.mms

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.ExifInterface
import android.net.Uri
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.concurrent.Executors
import kotlin.coroutines.CoroutineContext

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class DraftMmsPhotoEditorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `rotates 90 degrees clockwise swaps dimensions and encrypts re-staged output`() =
        runBlocking {
            val rootDir = tempFolder.newFolder("rotate_90")
            val store = DraftMmsAttachmentStore.createForTest(rootDir)
            val originalBytes = createLabeledBitmapBytes(width = 200, height = 100, format = Bitmap.CompressFormat.PNG)
            val originalStaged =
                store.stageAttachmentInput(
                    MmsAttachmentInput(
                        contentType = "image/png",
                        bytes = originalBytes,
                        filename = "receipt.png",
                    ),
                )!!

            val edited =
                store.transformAndRestagePhoto(
                    sourceUri = originalStaged.uri,
                    request = DraftMmsPhotoEditRequest(rotationDegrees = 90),
                )
            assertNotNull(edited)
            val result = checkNotNull(edited)
            assertNotEquals(originalStaged.uri, result.uri)
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(result.uri))
            assertEquals("image/png", result.contentType)
            assertEquals("receipt.png", result.displayName)

            val decrypted = store.readStagedAttachmentInput(result.uri)!!
            val decoded = BitmapFactory.decodeByteArray(decrypted.bytes, 0, decrypted.bytes.size)!!
            assertEquals(100, decoded.width)
            assertEquals(200, decoded.height)
            decoded.recycle()

            // Verify encrypted ciphertext file exists with draft_<uuid>.tink name
            val newUuid = StagedDraftAttachmentToken.extractAttachmentId(result.uri)!!
            val cipherFile = File(rootDir, DraftMmsAttachmentStore.buildRelativeFilePath(newUuid))
            assertTrue(cipherFile.isFile)
            assertTrue(cipherFile.name.startsWith("draft_"))
            assertTrue(cipherFile.name.endsWith(".tink"))
        }

    @Test
    fun `clamps out-of-bounds crop coordinates and produces cropped dimensions`() =
        runBlocking {
            val rootDir = tempFolder.newFolder("crop_clamp")
            val store = DraftMmsAttachmentStore.createForTest(rootDir)
            val originalBytes = createLabeledBitmapBytes(width = 200, height = 100, format = Bitmap.CompressFormat.JPEG)
            val originalStaged =
                store.stageAttachmentInput(
                    MmsAttachmentInput(
                        contentType = "image/jpeg",
                        bytes = originalBytes,
                        filename = "screenshot.jpg",
                    ),
                )!!

            val edited =
                store.transformAndRestagePhoto(
                    sourceUri = originalStaged.uri,
                    request =
                        DraftMmsPhotoEditRequest(
                            rotationDegrees = 0,
                            cropRect = DraftMmsPhotoCropRect(left = -0.25f, top = 0.25f, right = 0.5f, bottom = 1.5f),
                        ),
                )
            assertNotNull(edited)
            val decrypted = store.readStagedAttachmentInput(edited!!.uri)!!
            assertEquals("image/jpeg", decrypted.contentType)
            val decoded = BitmapFactory.decodeByteArray(decrypted.bytes, 0, decrypted.bytes.size)!!
            assertEquals(100, decoded.width)
            assertEquals(75, decoded.height)
            decoded.recycle()
        }

    @Test
    fun `strips EXIF metadata including GPS and camera tags when re-staging JPEG`() =
        runBlocking {
            val rootDir = tempFolder.newFolder("exif_strip")
            val store = DraftMmsAttachmentStore.createForTest(rootDir)
            val galleryFile = File(rootDir, "original_gallery_photo.jpg")
            galleryFile.writeBytes(
                createLabeledBitmapBytes(width = 160, height = 120, format = Bitmap.CompressFormat.JPEG),
            )
            // Attach sensitive EXIF metadata to the original file
            ExifInterface(galleryFile.absolutePath).apply {
                setAttribute(ExifInterface.TAG_MAKE, "PrivateCam")
                setAttribute(ExifInterface.TAG_MODEL, "SecretPhone 9")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE, "37/1,46/1,29/1")
                setAttribute(ExifInterface.TAG_GPS_LATITUDE_REF, "N")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE, "122/1,25/1,9/1")
                setAttribute(ExifInterface.TAG_GPS_LONGITUDE_REF, "W")
                saveAttributes()
            }
            val originalGalleryBytesBefore = galleryFile.readBytes()

            // Verify EXIF was written to source
            val sourceExif = ExifInterface(ByteArrayInputStream(originalGalleryBytesBefore))
            assertEquals("PrivateCam", sourceExif.getAttribute(ExifInterface.TAG_MAKE))
            assertNotNull(sourceExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))

            val fakeLoader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment =
                        DraftMmsAttachment(
                            uri.toString(),
                            "image/jpeg",
                            "original_gallery_photo.jpg",
                            originalGalleryBytesBefore.size.toLong(),
                        )

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                        MmsAttachmentInput("image/jpeg", galleryFile.readBytes(), "original_gallery_photo.jpg")
                }

            val edited =
                store.transformAndRestagePhoto(
                    sourceUri = "content://media/external/images/media/99",
                    request =
                        DraftMmsPhotoEditRequest(
                            rotationDegrees = 180,
                            cropRect = DraftMmsPhotoCropRect(0.1f, 0.1f, 0.9f, 0.9f),
                        ),
                    attachmentUriLoader = fakeLoader,
                )
            assertNotNull(edited)
            val decrypted = store.readStagedAttachmentInput(edited!!.uri)!!

            // Verify EXIF metadata is completely stripped from re-staged output
            val outputExif = ExifInterface(ByteArrayInputStream(decrypted.bytes))
            assertNull(outputExif.getAttribute(ExifInterface.TAG_MAKE))
            assertNull(outputExif.getAttribute(ExifInterface.TAG_MODEL))
            assertNull(outputExif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
            assertNull(outputExif.getAttribute(ExifInterface.TAG_GPS_LONGITUDE))

            // Verify original gallery file was never modified
            assertArrayEquals(originalGalleryBytesBefore, galleryFile.readBytes())
        }

    @Test
    fun `enforces per-attachment and total staging byte caps`() =
        runBlocking {
            val rootDir = tempFolder.newFolder("byte_caps")
            val tinyStore =
                DraftMmsAttachmentStore.createForTest(
                    appFilesDir = rootDir,
                    maxSingleAttachmentBytes = 128L,
                    maxTotalStagingBytes = 256L,
                )
            val originalBytes = createLabeledBitmapBytes(width = 160, height = 120, format = Bitmap.CompressFormat.PNG)
            val fakeLoader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment =
                        DraftMmsAttachment(uri.toString(), "image/png", "large.png", originalBytes.size.toLong())

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput =
                        MmsAttachmentInput("image/png", originalBytes, "large.png")
                }

            val rejected =
                tinyStore.transformAndRestagePhoto(
                    sourceUri = "content://media/external/images/media/100",
                    request = DraftMmsPhotoEditRequest(rotationDegrees = 90),
                    attachmentUriLoader = fakeLoader,
                )
            assertNull(rejected)
            assertFalse(tinyStore.hasStagedFiles())
        }

    @Test
    fun `replaceDraftAttachmentByUri preserves order and detects superseded staged URIs`() {
        val stagedOld =
            DraftMmsAttachment(
                uri =
                    StagedDraftAttachmentToken(
                        attachmentUuid = "11111111-1111-1111-1111-111111111111",
                        contentType = "image/jpeg",
                        displayName = "a.jpg",
                        plaintextByteSize = 100L,
                        plaintextSha256 = "a".repeat(64),
                        ciphertextSha256 = "b".repeat(64),
                    ).toTokenUri(),
                contentType = "image/jpeg",
                displayName = "a.jpg",
                sizeBytes = 100L,
            )
        val other = DraftMmsAttachment("content://media/other", "video/mp4", "v.mp4", 200L)
        val replacement =
            DraftMmsAttachment(
                uri =
                    StagedDraftAttachmentToken(
                        attachmentUuid = "22222222-2222-2222-2222-222222222222",
                        contentType = "image/jpeg",
                        displayName = "a.jpg",
                        plaintextByteSize = 90L,
                        plaintextSha256 = "c".repeat(64),
                        ciphertextSha256 = "d".repeat(64),
                    ).toTokenUri(),
                contentType = "image/jpeg",
                displayName = "a.jpg",
                sizeBytes = 90L,
            )

        val transition = replaceDraftAttachmentByUri(listOf(other, stagedOld), stagedOld.uri, replacement)
        assertTrue(transition.changed)
        assertTrue(transition.shouldRecalculateBudget)
        assertEquals(listOf(other, replacement), transition.attachments)
        assertTrue(shouldDeleteSupersededStagedAttachment(stagedOld.uri, transition.attachments))
        assertFalse(shouldDeleteSupersededStagedAttachment("content://media/other", transition.attachments))

        val missing = replaceDraftAttachmentByUri(listOf(other), stagedOld.uri, replacement)
        assertFalse(missing.changed)
    }

    @Test
    fun `transformAndRestagePhoto runs read and stage on ioDispatcher and transform on computeDispatcher`() =
        runBlocking {
            val rootDir = tempFolder.newFolder("dispatcher_split")
            val store = DraftMmsAttachmentStore.createForTest(rootDir)
            val originalBytes = createLabeledBitmapBytes(width = 160, height = 100, format = Bitmap.CompressFormat.PNG)
            val events = Collections.synchronizedList(mutableListOf<String>())
            val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "test-io-thread") }
            val computeExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "test-compute-thread") }
            val ioDelegate = ioExecutor.asCoroutineDispatcher()
            val computeDelegate = computeExecutor.asCoroutineDispatcher()
            val recordingIo =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        events += "io"
                        ioDelegate.dispatch(context, block)
                    }
                }
            val recordingCompute =
                object : CoroutineDispatcher() {
                    override fun dispatch(
                        context: CoroutineContext,
                        block: Runnable,
                    ) {
                        events += "compute"
                        computeDelegate.dispatch(context, block)
                    }
                }
            var readThreadName: String? = null
            val fakeLoader =
                object : MmsAttachmentUriLoader {
                    override fun inspectUri(uri: Uri): DraftMmsAttachment =
                        DraftMmsAttachment(uri.toString(), "image/png", "sample.png", originalBytes.size.toLong())

                    override fun readAttachmentInput(uri: Uri): MmsAttachmentInput {
                        readThreadName = Thread.currentThread().name
                        return MmsAttachmentInput("image/png", originalBytes, "sample.png")
                    }
                }
            try {
                val edited =
                    store.transformAndRestagePhoto(
                        sourceUri = "content://media/external/images/media/42",
                        request = DraftMmsPhotoEditRequest(rotationDegrees = 90),
                        attachmentUriLoader = fakeLoader,
                        ioDispatcher = recordingIo,
                        computeDispatcher = recordingCompute,
                    )
                assertNotNull(edited)
                assertTrue(readThreadName.orEmpty().startsWith("test-io-thread"))
                assertEquals(listOf("io", "compute", "io"), events)
            } finally {
                ioExecutor.shutdownNow()
                computeExecutor.shutdownNow()
            }
        }

    @Test
    fun `computeSampleSize caps both axes for large photos panoramas tall screenshots and in-bounds inputs`() {
        val maxDim = DraftMmsPhotoEditRequest.DEFAULT_MAX_EDIT_DIMENSION_PX
        assertEquals(2, DraftMmsPhotoEditor.computeSampleSize(4032, 3024, maxDim))
        assertEquals(4, DraftMmsPhotoEditor.computeSampleSize(8000, 1200, maxDim))
        assertEquals(16, DraftMmsPhotoEditor.computeSampleSize(1080, 18000, maxDim))
        assertEquals(1, DraftMmsPhotoEditor.computeSampleSize(2048, 1536, maxDim))
        assertEquals(1, DraftMmsPhotoEditor.computeSampleSize(1280, 720, maxDim))
        assertEquals(512, DraftMmsPhotoEditor.computeSampleSize(1000, 1000, 0))
    }

    private fun createLabeledBitmapBytes(
        width: Int,
        height: Int,
        format: Bitmap.CompressFormat,
    ): ByteArray {
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.rgb(30, 60, 120))
        val out = ByteArrayOutputStream()
        bmp.compress(format, 95, out)
        bmp.recycle()
        return out.toByteArray()
    }
}
