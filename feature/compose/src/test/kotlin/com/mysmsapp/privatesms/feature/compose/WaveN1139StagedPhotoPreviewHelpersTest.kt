package com.mysmsapp.privatesms.feature.compose

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import com.mysmsapp.privatesms.core.designsystem.component.NormalizedCropRect
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentItem
import com.mysmsapp.privatesms.core.designsystem.component.StagedAttachmentKind
import com.mysmsapp.privatesms.core.designsystem.component.StagedPhotoTransform
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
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
import java.io.ByteArrayOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class WaveN1139StagedPhotoPreviewHelpersTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `toStagedAttachmentItem maps every DraftMmsAttachment kind and preserves metadata`() {
        val cases =
            listOf(
                DraftMmsAttachment(
                    uri = "content://draft/image.png",
                    contentType = "image/png",
                    displayName = "receipt.png",
                    sizeBytes = 128L,
                ) to StagedAttachmentKind.IMAGE,
                DraftMmsAttachment(
                    uri = "content://draft/contact.vcf",
                    contentType = "text/vcard",
                    displayName = "alex.vcf",
                    sizeBytes = 64L,
                ) to StagedAttachmentKind.VCARD,
                DraftMmsAttachment(
                    uri = "content://draft/voice.m4a",
                    contentType = "audio/mp4",
                    displayName = "note.m4a",
                    sizeBytes = 256L,
                ) to StagedAttachmentKind.AUDIO,
                DraftMmsAttachment(
                    uri = "content://draft/clip.mp4",
                    contentType = "video/mp4",
                    displayName = "clip.mp4",
                    sizeBytes = 512L,
                ) to StagedAttachmentKind.VIDEO,
                DraftMmsAttachment(
                    uri = "content://draft/doc.pdf",
                    contentType = "application/pdf",
                    displayName = "statement.pdf",
                    sizeBytes = 1024L,
                ) to StagedAttachmentKind.FILE,
            )

        cases.forEach { (attachment, expectedKind) ->
            assertEquals(
                StagedAttachmentItem(
                    uri = attachment.uri,
                    displayName = attachment.displayName,
                    kind = expectedKind,
                ),
                attachment.toStagedAttachmentItem(),
            )
        }
    }

    @Test
    fun `transformAndRestageStagedPhoto rotates crops and restages into encrypted draft store`() =
        runBlocking {
            val store = DraftMmsAttachmentStore.createForTest(tempFolder.newFolder("restage_ok"))
            val originalStaged =
                store.stageAttachmentInput(
                    MmsAttachmentInput(
                        contentType = "image/png",
                        bytes = createTestPngBytes(width = 200, height = 100),
                        filename = "photo.png",
                    ),
                )!!

            val restaged =
                transformAndRestageStagedPhoto(
                    sourceUri = originalStaged.uri,
                    transform =
                        StagedPhotoTransform(
                            rotationDegrees = 450,
                            cropRect = NormalizedCropRect(0f, 0f, 1f, 0.5f),
                        ),
                    draftMmsAttachmentStore = store,
                )

            assertNotNull(restaged)
            val edited = restaged!!
            assertNotEquals(originalStaged.uri, edited.uri)
            assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(edited.uri))
            assertNotNull(store.inspectStagedToken(edited.uri))

            val decrypted = store.readStagedAttachmentInput(edited.uri)!!
            val decoded = BitmapFactory.decodeByteArray(decrypted.bytes, 0, decrypted.bytes.size)!!
            // 200x100 rotated 450 (=90) deg -> 100x200, cropped top half -> 100x100
            assertEquals(100, decoded.width)
            assertEquals(100, decoded.height)
            decoded.recycle()
        }

    @Test
    fun `transformAndRestageStagedPhoto returns null when source attachment cannot be read`() =
        runBlocking {
            val store = DraftMmsAttachmentStore.createForTest(tempFolder.newFolder("restage_missing"))

            val restaged =
                transformAndRestageStagedPhoto(
                    sourceUri = "content://missing/unreadable.png",
                    transform = StagedPhotoTransform(rotationDegrees = 90),
                    draftMmsAttachmentStore = store,
                )

            assertNull(restaged)
        }

    private fun createTestPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        Canvas(bitmap).drawColor(Color.BLUE)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }
}
