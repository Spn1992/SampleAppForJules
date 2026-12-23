package com.mysmsapp.privatesms.feature.inbox

import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import com.mysmsapp.privatesms.core.designsystem.component.clearSampledLocalImageCache
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.getCachedSampledLocalImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN302ConversationMediaPreviewCacheTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConversationMediaPreviewCache.evictAll()
        clearSampledLocalImageCache()
    }

    @After
    fun tearDown() {
        ConversationMediaPreviewCache.evictAll()
        clearSampledLocalImageCache()
    }

    @Test
    fun videoPosterBenchmark_threeScrollPassesPerformZeroRepeatDecodesAndDownscaleFrames() {
        val uris = (1..10).map { idx -> Uri.parse("content://mms/part/video_$idx") }
        val openCounts = AtomicInteger(0)
        val scaledCalls = AtomicInteger(0)
        val spec = FakeVideoSpec(durationMs = 75_000L, sourceWidth = 1920, sourceHeight = 1080)
        val retrieverFactory = { FakeMediaMetadataRetriever(openCounts, scaledCalls, spec = spec) }

        val baselineTotalOpens =
            uris.sumOf { uri ->
                ConversationMediaPreviewCache.evictAll()
                val before = openCounts.get()
                assertNotNull(
                    extractVideoPosterMeta(context, uri, 480, Build.VERSION_CODES.O_MR1, retrieverFactory).thumbnail,
                )
                openCounts.get() - before
            } * 3
        assertEquals(30, baselineTotalOpens)

        ConversationMediaPreviewCache.evictAll()
        openCounts.set(0)
        scaledCalls.set(0)

        val coldMetas =
            uris.map { uri ->
                extractVideoPosterMeta(context, uri, 480, Build.VERSION_CODES.O_MR1, retrieverFactory)
            }
        assertEquals(10, openCounts.get())
        assertEquals(10, scaledCalls.get())
        assertVideoBitmapsBounded(coldMetas, maxDimensionPx = 480, fullResBytes = 1920 * 1080 * 4)

        repeat(2) {
            uris.forEach { uri ->
                assertNotNull(ConversationMediaPreviewCache.getVideoPoster(uri.toString()))
                val loaded = extractVideoPosterMeta(context, uri, 480, Build.VERSION_CODES.O_MR1, retrieverFactory)
                assertEquals("1:15", loaded.durationLabel)
                assertNotNull(loaded.thumbnail)
            }
        }
        assertEquals(10, openCounts.get())
        assertTrue(openCounts.get() < baselineTotalOpens)
    }

    @Test
    fun extractVideoPosterMeta_api26FallbackDownscalesPreservingAspectRatioAndRecyclesOversizedSource() {
        val uri = Uri.parse("content://mms/part/video_api26")
        val openCounts = AtomicInteger(0)
        val scaledCalls = AtomicInteger(0)
        val fullFrameCalls = AtomicInteger(0)
        val capturedSources = mutableListOf<Bitmap>()
        val spec = FakeVideoSpec(durationMs = 12_000L, sourceWidth = 1920, sourceHeight = 1080)

        val retrieverFactory: () -> MediaMetadataRetriever = {
            FakeMediaMetadataRetriever(
                openCounts = openCounts,
                scaledFrameCalls = scaledCalls,
                fullFrameCalls = fullFrameCalls,
                spec = spec,
                onFullFrameAllocated = { capturedSources.add(it) },
            )
        }

        val meta = extractVideoPosterMeta(context, uri, 480, Build.VERSION_CODES.O, retrieverFactory)

        assertEquals(1, openCounts.get())
        assertEquals("API 26 path must not call getScaledFrameAtTime", 0, scaledCalls.get())
        assertEquals("API 26 path must call getFrameAtTime", 1, fullFrameCalls.get())
        assertEquals("0:12", meta.durationLabel)

        val scaledBitmap = requireNotNull(meta.thumbnail).asAndroidBitmap()
        assertEquals(480, scaledBitmap.width)
        assertEquals(270, scaledBitmap.height)
        assertFalse(scaledBitmap.isRecycled)

        val oversizedSource = capturedSources.single()
        assertTrue("Oversized source bitmap must be recycled after downscaling", oversizedSource.isRecycled)
        assertTrue(scaledBitmap.allocationByteCount < 1920 * 1080 * 4)
    }

    @Test
    fun audioDurationBenchmark_threeScrollPassesAndMissingDurationPerformZeroRepeatReads() {
        val uris = (1..10).map { idx -> Uri.parse("content://mms/part/audio_$idx") }
        val missingDurationUri = Uri.parse("content://mms/part/audio_no_meta")
        val openCounts = AtomicInteger(0)

        fun retriever(durationMs: Long?): MediaMetadataRetriever =
            FakeMediaMetadataRetriever(openCounts, spec = FakeVideoSpec(durationMs = durationMs))

        val baselineTotalOpens =
            uris.sumOf { uri ->
                ConversationMediaPreviewCache.evictAll()
                val before = openCounts.get()
                assertEquals("0:45", extractMediaDurationLabel(context, uri) { retriever(45_000L) })
                openCounts.get() - before
            } * 3
        assertEquals(30, baselineTotalOpens)

        ConversationMediaPreviewCache.evictAll()
        openCounts.set(0)
        uris.forEach { uri -> assertEquals("0:45", extractMediaDurationLabel(context, uri) { retriever(45_000L) }) }
        assertEquals(10, openCounts.get())

        repeat(2) {
            uris.forEach { uri ->
                assertEquals("0:45", ConversationMediaPreviewCache.getAudioDuration(uri.toString())?.value)
                assertEquals("0:45", extractMediaDurationLabel(context, uri) { retriever(45_000L) })
            }
        }
        assertEquals(10, openCounts.get())

        val beforeNull = openCounts.get()
        assertNull(extractMediaDurationLabel(context, missingDurationUri) { retriever(null) })
        assertEquals(beforeNull + 1, openCounts.get())
        repeat(2) {
            val cachedNull = ConversationMediaPreviewCache.getAudioDuration(missingDurationUri.toString())
            assertNotNull("Null duration must be wrapped as a cache hit", cachedNull)
            assertNull(cachedNull?.value)
            assertNull(extractMediaDurationLabel(context, missingDurationUri) { retriever(null) })
        }
        assertEquals(beforeNull + 1, openCounts.get())
    }

    @Test
    fun vCardNameBenchmark_threeScrollPassesAndMissingFnPerformZeroRepeatStreamReads() {
        val shadowResolver = Shadows.shadowOf(context.contentResolver)
        val openCounts = AtomicInteger(0)
        val uris =
            (1..10).map { idx ->
                val uri = Uri.parse("content://mms/part/vcard_$idx")
                val payload = "BEGIN:VCARD\nVERSION:3.0\nFN:Contact $idx\nEND:VCARD\n".toByteArray()
                shadowResolver.registerInputStreamSupplier(uri) {
                    openCounts.incrementAndGet()
                    ByteArrayInputStream(payload)
                }
                uri
            }
        val missingFnUri = Uri.parse("content://mms/part/vcard_no_fn")
        shadowResolver.registerInputStreamSupplier(missingFnUri) {
            openCounts.incrementAndGet()
            ByteArrayInputStream("BEGIN:VCARD\nVERSION:3.0\nTEL:+15551234567\nEND:VCARD\n".toByteArray())
        }

        val baselineTotalReads =
            uris.sumOf { uri ->
                ConversationMediaPreviewCache.evictAll()
                val before = openCounts.get()
                assertNotNull(extractVCardFormattedName(context, uri))
                openCounts.get() - before
            } * 3
        assertEquals(30, baselineTotalReads)

        ConversationMediaPreviewCache.evictAll()
        openCounts.set(0)
        uris.forEachIndexed { i, uri -> assertEquals("Contact ${i + 1}", extractVCardFormattedName(context, uri)) }
        assertEquals(10, openCounts.get())

        repeat(2) {
            uris.forEachIndexed { i, uri ->
                assertEquals("Contact ${i + 1}", ConversationMediaPreviewCache.getVCardName(uri.toString())?.value)
                assertEquals("Contact ${i + 1}", extractVCardFormattedName(context, uri))
            }
        }
        assertEquals(10, openCounts.get())

        val beforeMissing = openCounts.get()
        assertNull(extractVCardFormattedName(context, missingFnUri))
        assertEquals(beforeMissing + 1, openCounts.get())
        repeat(2) {
            val cachedMissing = ConversationMediaPreviewCache.getVCardName(missingFnUri.toString())
            assertNotNull("Missing FN vCard must still be cached as a hit", cachedMissing)
            assertNull(cachedMissing?.value)
            assertNull(extractVCardFormattedName(context, missingFnUri))
        }
        assertEquals(beforeMissing + 1, openCounts.get())
    }

    @Test
    fun topBarAvatarBenchmark_sampledAndCachedAcrossThreadReopensAllocatesFewerBytes() {
        val fullPngBytes = createPngBytes(width = 1024, height = 1024)
        val shadowResolver = Shadows.shadowOf(context.contentResolver)
        val openCounts = AtomicInteger(0)
        val uris =
            (1..5).map { idx ->
                val uri = Uri.parse("content://com.android.contacts/contacts/$idx/photo")
                shadowResolver.registerInputStreamSupplier(uri) {
                    openCounts.incrementAndGet()
                    ByteArrayInputStream(fullPngBytes)
                }
                uri.toString()
            }

        val fullResBytesPerAvatar =
            context.contentResolver.openInputStream(Uri.parse(uris.first()))!!.use { stream ->
                BitmapFactory.decodeStream(stream)!!.allocationByteCount
            }
        openCounts.set(0)
        val baselineTotalStreams = 5 * 3

        clearSampledLocalImageCache()
        uris.forEach { uri ->
            val decoded = decodeSampledLocalImage(context, uri, CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX)
            assertNotNull(decoded)
            assertAvatarBounded(requireNotNull(decoded).asAndroidBitmap(), fullResBytesPerAvatar)
        }
        val streamsAfterColdLoad = openCounts.get()
        assertEquals(10, streamsAfterColdLoad)

        repeat(2) {
            uris.forEach { uri ->
                assertNotNull(getCachedSampledLocalImage(uri, CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX))
                assertNotNull(decodeSampledLocalImage(context, uri, CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX))
            }
        }
        assertEquals(streamsAfterColdLoad, openCounts.get())
        assertTrue(openCounts.get() < baselineTotalStreams)
    }

    @Test
    fun memoryTrim_trimsHalfOnUiHiddenAndEvictsAllOnBackground() {
        val boundedStore = ConversationMediaPreviewMemoryCache(maxVideoPosterKiB = 200, maxMetadataEntries = 2)
        repeat(10) { idx ->
            val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).asImageBitmap()
            assertTrue(boundedStore.putVideoPoster("content://video/$idx", VideoPosterMeta(bmp, "0:0$idx")))
        }
        assertEquals(160, boundedStore.videoPosterSizeKiB)

        boundedStore.putAudioDuration("content://audio/1", "0:01")
        boundedStore.putAudioDuration("content://audio/2", "0:02")
        boundedStore.putAudioDuration("content://audio/3", "0:03")
        assertEquals(2, boundedStore.audioDurationSize)
        assertNull(boundedStore.getAudioDuration("content://audio/1"))

        boundedStore.putVCardName("content://vcard/1", "A")
        boundedStore.putVCardName("content://vcard/2", "B")
        boundedStore.putVCardName("content://vcard/3", "C")
        assertEquals(2, boundedStore.vCardNameSize)
        assertNull(boundedStore.getVCardName("content://vcard/1"))

        boundedStore.handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertTrue(boundedStore.videoPosterSizeKiB <= 100)

        boundedStore.handleTrimMemory(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND)
        assertEquals(0, boundedStore.videoPosterSizeKiB)
        assertEquals(0, boundedStore.audioDurationSize)
        assertEquals(0, boundedStore.vCardNameSize)
    }

    @Test
    fun dataErasure_clearsVideoAudioVCardAndSampledAvatarCaches() {
        val avatarPng = createPngBytes(width = 256, height = 256)
        val avatarUri = Uri.parse("content://com.android.contacts/contacts/99/photo")
        Shadows.shadowOf(context.contentResolver).registerInputStreamSupplier(avatarUri) {
            ByteArrayInputStream(avatarPng)
        }
        assertNotNull(decodeSampledLocalImage(context, avatarUri.toString(), CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX))
        ConversationMediaPreviewCache.putVideoPoster(
            "content://mms/part/erasure_video",
            VideoPosterMeta(Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).asImageBitmap(), "0:10"),
        )
        ConversationMediaPreviewCache.putAudioDuration("content://mms/part/erasure_audio", "0:20")
        ConversationMediaPreviewCache.putVCardName("content://mms/part/erasure_vcard", "Alice")

        ThreadGalleryImageCacheErasureHook.ensureRegistered()
        DatabaseDataErasureNotifier.notifyAllAppDataErased()

        assertNull(ConversationMediaPreviewCache.getVideoPoster("content://mms/part/erasure_video"))
        assertNull(ConversationMediaPreviewCache.getAudioDuration("content://mms/part/erasure_audio"))
        assertNull(ConversationMediaPreviewCache.getVCardName("content://mms/part/erasure_vcard"))
        assertNull(getCachedSampledLocalImage(avatarUri.toString(), CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX))
    }

    private fun assertVideoBitmapsBounded(
        metas: List<VideoPosterMeta>,
        maxDimensionPx: Int,
        fullResBytes: Int,
    ) {
        metas.forEach { meta ->
            val bitmap = requireNotNull(meta.thumbnail).asAndroidBitmap()
            assertTrue("Video poster width (${bitmap.width}) must not exceed $maxDimensionPx", bitmap.width <= maxDimensionPx)
            assertTrue("Video poster height (${bitmap.height}) must not exceed $maxDimensionPx", bitmap.height <= maxDimensionPx)
            assertTrue(bitmap.allocationByteCount < fullResBytes)
        }
    }

    private fun assertAvatarBounded(
        bitmap: Bitmap,
        fullResBytes: Int,
    ) {
        assertTrue(bitmap.width <= CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX)
        assertTrue(bitmap.height <= CONVERSATION_TOP_BAR_AVATAR_MAX_DIMENSION_PX)
        assertTrue(bitmap.allocationByteCount < fullResBytes)
    }

    private fun createPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.BLUE)
        return ByteArrayOutputStream().use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private data class FakeVideoSpec(
        val durationMs: Long? = null,
        val sourceWidth: Int = 1920,
        val sourceHeight: Int = 1080,
    )

    private class FakeMediaMetadataRetriever(
        private val openCounts: AtomicInteger,
        private val scaledFrameCalls: AtomicInteger = AtomicInteger(0),
        private val fullFrameCalls: AtomicInteger = AtomicInteger(0),
        private val spec: FakeVideoSpec = FakeVideoSpec(),
        private val onFullFrameAllocated: (Bitmap) -> Unit = {},
    ) : MediaMetadataRetriever() {
        override fun setDataSource(
            context: Context?,
            uri: Uri?,
        ) {
            openCounts.incrementAndGet()
        }

        override fun extractMetadata(keyCode: Int): String? = if (keyCode == METADATA_KEY_DURATION) spec.durationMs?.toString() else null

        override fun getScaledFrameAtTime(
            timeUs: Long,
            option: Int,
            dstWidth: Int,
            dstHeight: Int,
        ): Bitmap {
            scaledFrameCalls.incrementAndGet()
            val scale = minOf(dstWidth.toFloat() / spec.sourceWidth, dstHeight.toFloat() / spec.sourceHeight)
            val w = (spec.sourceWidth * scale).toInt().coerceAtLeast(1)
            val h = (spec.sourceHeight * scale).toInt().coerceAtLeast(1)
            return Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }

        override fun getFrameAtTime(
            timeUs: Long,
            option: Int,
        ): Bitmap {
            fullFrameCalls.incrementAndGet()
            return Bitmap
                .createBitmap(spec.sourceWidth, spec.sourceHeight, Bitmap.Config.ARGB_8888)
                .also(onFullFrameAllocated)
        }

        override fun release() = Unit
    }
}
