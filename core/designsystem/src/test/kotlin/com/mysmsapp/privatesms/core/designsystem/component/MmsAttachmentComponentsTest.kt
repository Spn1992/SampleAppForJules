package com.mysmsapp.privatesms.core.designsystem.component

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class MmsAttachmentComponentsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val componentActivityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(componentActivityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Before
    fun clearImageCacheBeforeTest() {
        clearSampledLocalImageCache()
    }

    @Test
    fun stagedAttachmentStripRendersAllKindsPreservesTagsTouchTargetsAndRemovesItem() {
        val removedUris = mutableListOf<String>()
        val items =
            listOf(
                StagedAttachmentItem("content://test/photo.jpg", "vacation_photo.jpg", StagedAttachmentKind.IMAGE),
                StagedAttachmentItem("content://test/clip.mp4", "birthday_clip.mp4", StagedAttachmentKind.VIDEO),
                StagedAttachmentItem("content://test/note.m4a", "voice_note.m4a", StagedAttachmentKind.AUDIO),
                StagedAttachmentItem("content://test/contact.vcf", "Priya_Sharma.vcf", StagedAttachmentKind.VCARD),
                StagedAttachmentItem(
                    "content://test/statement.pdf",
                    "very_long_monthly_bank_statement_2026.pdf",
                    StagedAttachmentKind.FILE,
                ),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StagedAttachmentStrip(
                        attachments = items,
                        onRemoveAttachment = { removedUris += it },
                        stripTestTag = "custom_strip_tag",
                        removeButtonTestTag = { index -> "custom_remove_$index" },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("custom_strip_tag").assertIsDisplayed()
        composeRule
            .onNodeWithTag("custom_remove_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)
        composeRule
            .onNodeWithContentDescription("Remove vacation_photo.jpg")
            .assertIsDisplayed()
        composeRule.onNodeWithText("birthday_clip.mp4").assertIsDisplayed()
        composeRule
            .onNodeWithTag("custom_remove_1")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertWidthIsAtLeast(48.dp)

        val screenshotFile = File("/tmp/mms_attachment_components_showcase.png")
        saveRootScreenshot(screenshotFile)
        assertTrue("Showcase screenshot must be non-empty", screenshotFile.exists() && screenshotFile.length() > 1024)

        composeRule.onNodeWithTag("custom_remove_0").performClick()
        composeRule.onNodeWithTag("custom_remove_1").performClick()
        assertEquals(listOf("content://test/photo.jpg", "content://test/clip.mp4"), removedUris)
    }

    @Test
    fun stagedAttachmentStripReadOnlyModeRendersAllKindsAsNonRemovableChipsWithMergedSemantics() {
        val items =
            listOf(
                StagedAttachmentItem("content://test/photo.jpg", "sunset.jpg", StagedAttachmentKind.IMAGE),
                StagedAttachmentItem("content://test/clip.mp4", "birthday_clip.mp4", StagedAttachmentKind.VIDEO),
                StagedAttachmentItem("content://test/note.m4a", "voice_note.m4a", StagedAttachmentKind.AUDIO),
                StagedAttachmentItem("content://test/contact.vcf", "Priya_Sharma.vcf", StagedAttachmentKind.VCARD),
                StagedAttachmentItem("content://test/statement.pdf", "statement.pdf", StagedAttachmentKind.FILE),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    StagedAttachmentStrip(
                        attachments = items,
                        onRemoveAttachment = null,
                        stripTestTag = "readonly_strip",
                        itemTestTag = { index -> "readonly_item_$index" },
                        showImageThumbnails = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("readonly_strip").assertIsDisplayed()

        val screenshotFile = File("/tmp/mms_attachment_readonly_strip.png")
        saveRootScreenshot(screenshotFile)
        assertTrue("Read-only screenshot must be non-empty", screenshotFile.exists() && screenshotFile.length() > 1024)

        items.forEachIndexed { index, item ->
            val node = composeRule.onNodeWithTag("readonly_item_$index")
            node
                .assertIsDisplayed()
                .assertHeightIsAtLeast(56.dp)
                .assertTextContains(item.displayName)
            assertTrue(
                "Read-only chip at index $index should merge descendants for accessibility",
                node.fetchSemanticsNode().config.isMergingSemanticsOfDescendants,
            )
            composeRule.onNodeWithTag("remove_attachment_$index").assertDoesNotExist()
            composeRule.onNodeWithContentDescription("Remove ${item.displayName}").assertDoesNotExist()
        }
    }

    @Test
    fun stagedAttachmentStripFallsBackToImageIconChipWhenImageUriIsBlank() {
        val items =
            listOf(
                StagedAttachmentItem(uri = "", displayName = "scheduled_photo.jpg", kind = StagedAttachmentKind.IMAGE),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                StagedAttachmentStrip(
                    attachments = items,
                    onRemoveAttachment = null,
                    stripTestTag = "blank_uri_strip",
                    itemTestTag = { index -> "blank_uri_item_$index" },
                    showImageThumbnails = true,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("blank_uri_strip").assertIsDisplayed()
        composeRule
            .onNodeWithTag("blank_uri_item_0")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(56.dp)
            .assertTextContains("scheduled_photo.jpg")
        composeRule.onNodeWithTag("remove_attachment_0").assertDoesNotExist()
    }

    @Test
    fun stagedAttachmentStrip_wrapsItemsWithin320dpAt200PercentFontScaleWithoutHorizontalScroll() {
        val items =
            listOf(
                StagedAttachmentItem("content://test/clip.mp4", "birthday_clip.mp4", StagedAttachmentKind.VIDEO),
                StagedAttachmentItem("content://test/note.m4a", "voice_note.m4a", StagedAttachmentKind.AUDIO),
                StagedAttachmentItem("content://test/contact.vcf", "Priya_Sharma.vcf", StagedAttachmentKind.VCARD),
            )
        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme(darkTheme = false) {
                    Box(modifier = Modifier.width(320.dp).testTag("attachment_reflow_container")) {
                        StagedAttachmentStrip(
                            attachments = items,
                            onRemoveAttachment = {},
                            stripTestTag = "attachment_reflow_strip",
                            itemTestTag = { index -> "attachment_reflow_item_$index" },
                            removeButtonTestTag = { index -> "attachment_reflow_remove_$index" },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val container = composeRule.onNodeWithTag("attachment_reflow_container").fetchSemanticsNode().boundsInRoot
        val itemBounds =
            items.indices.map { index ->
                val node = composeRule.onNodeWithTag("attachment_reflow_item_$index").assertIsDisplayed()
                composeRule
                    .onNodeWithTag("attachment_reflow_remove_$index")
                    .assertIsDisplayed()
                    .assertHeightIsAtLeast(48.dp)
                node.fetchSemanticsNode().boundsInRoot
            }
        itemBounds.forEachIndexed { index, bounds ->
            assertTrue(
                "Attachment $index should remain within 320dp container ($bounds vs $container)",
                bounds.left >= container.left - 1f && bounds.right <= container.right + 1f,
            )
        }
        assertTrue(
            "Expected multi-row wrapping at 320dp / 2.0f fontScale",
            itemBounds.maxOf { it.top } >= itemBounds.minOf { it.bottom } - 1f,
        )
    }

    @Test
    fun sampledLocalImageThumbnailFallsBackAndDecodesLocalUri() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val tempFile = createTempPng(context, width = 512, height = 512)
        try {
            val validUri = Uri.fromFile(tempFile).toString()
            val decoded = decodeSampledLocalImage(context, validUri, maxDimensionPx = 128)
            assertNotNull("Valid local PNG should decode", decoded)
            assertEquals(128, decoded?.width)
            assertEquals(128, decoded?.height)

            assertNull(
                "Missing URI should return null safely",
                decodeSampledLocalImage(context, "content://nonexistent/missing.jpg", maxDimensionPx = 128),
            )

            composeRule.setContent {
                MySmsTheme(darkTheme = false) {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        SampledLocalImageThumbnail(
                            uriString = "content://nonexistent/missing.jpg",
                            contentDescription = "Missing photo",
                            placeholderIconSize = 28.dp,
                            modifier =
                                Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .testTag("fallback_thumbnail"),
                        )
                        SampledLocalImageThumbnail(
                            uriString = validUri,
                            contentDescription = "Decoded photo",
                            maxDimensionPx = 128,
                            modifier =
                                Modifier
                                    .size(56.dp)
                                    .clip(RoundedCornerShape(12.dp))
                                    .testTag("decoded_thumbnail"),
                        )
                    }
                }
            }
            composeRule.waitForIdle()
            awaitNodeWithTagAndContentDescription("decoded_thumbnail", "Decoded photo")

            composeRule
                .onNodeWithTag("fallback_thumbnail")
                .assertIsDisplayed()
            composeRule
                .onNodeWithContentDescription("Missing photo")
                .assertIsDisplayed()
            composeRule
                .onNodeWithTag("decoded_thumbnail")
                .assertIsDisplayed()
                .assertContentDescriptionEquals("Decoded photo")
        } finally {
            tempFile.delete()
        }
    }

    @Test
    fun decodeSampledLocalImage_cachesHitClearsCleanlyAndSkipsOversizedLightbox() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pngBytes = createPngBytes(width = 512, height = 512)
        val openCounts = AtomicInteger(0)
        val uri = Uri.parse("content://mms/part/cache_test_1")
        shadowOf(context.contentResolver).registerInputStreamSupplier(uri) {
            openCounts.incrementAndGet()
            ByteArrayInputStream(pngBytes)
        }

        // First decode opens 2 streams (bounds pass + pixel pass)
        val first = decodeSampledLocalImage(context, uri.toString(), maxDimensionPx = 360)
        assertNotNull(first)
        assertEquals(2, openCounts.get())
        assertSame(first, getCachedSampledLocalImage(uri.toString(), maxDimensionPx = 360))

        // Repeated decode hits cache with zero ContentResolver.openInputStream calls
        val second = decodeSampledLocalImage(context, uri.toString(), maxDimensionPx = 360)
        assertSame(first, second)
        assertEquals(2, openCounts.get())

        // Oversized lightbox dimension (2048 > 1024) decodes but is NOT cached and does not evict thumbnail
        val lightbox = decodeSampledLocalImage(context, uri.toString(), maxDimensionPx = 2048)
        assertNotNull(lightbox)
        assertEquals(4, openCounts.get())
        assertNull(getCachedSampledLocalImage(uri.toString(), maxDimensionPx = 2048))
        assertSame(first, getCachedSampledLocalImage(uri.toString(), maxDimensionPx = 360))

        // Clearing cache forces a fresh decode
        clearSampledLocalImageCache()
        assertNull(getCachedSampledLocalImage(uri.toString(), maxDimensionPx = 360))
        val afterClear = decodeSampledLocalImage(context, uri.toString(), maxDimensionPx = 360)
        assertNotNull(afterClear)
        assertEquals(6, openCounts.get())
    }

    @Test
    fun sampledLocalImageMemoryCache_evictsLruEntriesWithinByteBudget() {
        // 64x64 ARGB_8888 bitmap = 16,384 bytes = 16 KiB each.
        // Budget = 96 KiB -> max single entry = 96 / 4 = 24 KiB (16 KiB fits).
        // Up to 6 entries (96 KiB) fit; adding a 7th evicts the LRU entry.
        val cache = SampledLocalImageMemoryCache(maxSizeKiB = 96)
        val bitmaps =
            (1..7).map { idx ->
                val bmp = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.rgb(idx * 20, 100, 150))
                "content://mms/part/budget_$idx" to bmp.asImageBitmap()
            }

        for (i in 0 until 6) {
            val (uri, img) = bitmaps[i]
            assertTrue(cache.put(uri, 192, img))
        }
        assertEquals(96, cache.sizeKiB())
        // Touch entry 0 so entry 1 becomes LRU
        assertNotNull(cache.get(bitmaps[0].first, 192))

        // Adding 7th entry evicts entry 1 while keeping entry 0 and total <= 96 KiB
        assertTrue(cache.put(bitmaps[6].first, 192, bitmaps[6].second))
        assertTrue(cache.sizeKiB() <= 96)
        assertNotNull(cache.get(bitmaps[0].first, 192))
        assertNull(cache.get(bitmaps[1].first, 192))
        assertNotNull(cache.get(bitmaps[6].first, 192))

        // Oversized single entry (> 24 KiB) is rejected without evicting existing entries
        val hugeBmp = Bitmap.createBitmap(256, 256, Bitmap.Config.ARGB_8888).asImageBitmap()
        assertFalse(cache.put("content://mms/part/huge", 360, hugeBmp))
        assertNotNull(cache.get(bitmaps[6].first, 192))
    }

    @Test
    fun decodeSampledLocalImage_usesOpenInputStreamSinglePassAndPreservesContentResolverFallback() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pngBytes = createPngBytes(width = 512, height = 512)
        val draftUri = "privatesms-draft://attachment/test-encrypted-1"
        val customOpens = AtomicInteger(0)
        val opener: (String) -> ByteArrayInputStream? = { uri ->
            if (uri == draftUri) {
                customOpens.incrementAndGet()
                ByteArrayInputStream(pngBytes)
            } else {
                null
            }
        }

        val decodedDraft = decodeSampledLocalImage(context, draftUri, maxDimensionPx = 128, openInputStream = opener)
        assertNotNull("Custom-scheme draft URI should decode via openInputStream", decodedDraft)
        assertEquals(128, decodedDraft?.width)
        assertEquals(128, decodedDraft?.height)
        assertEquals("Markable custom stream should decrypt only once per cache miss", 1, customOpens.get())

        val cachedDraft = decodeSampledLocalImage(context, draftUri, maxDimensionPx = 128, openInputStream = opener)
        assertSame(decodedDraft, cachedDraft)
        assertEquals(1, customOpens.get())

        assertNull(
            "Missing custom-scheme URI should return null safely",
            decodeSampledLocalImage(context, "privatesms-draft://attachment/missing", 128, openInputStream = opener),
        )

        val contentUri = Uri.parse("content://mms/part/fallback_custom_opener_test")
        val resolverOpens = AtomicInteger(0)
        shadowOf(context.contentResolver).registerInputStreamSupplier(contentUri) {
            resolverOpens.incrementAndGet()
            ByteArrayInputStream(pngBytes)
        }
        val decodedFallback =
            decodeSampledLocalImage(context, contentUri.toString(), maxDimensionPx = 128, openInputStream = opener)
        assertNotNull("ContentResolver fallback should decode when openInputStream returns null", decodedFallback)
        assertEquals(128, decodedFallback?.width)
        assertEquals(2, resolverOpens.get())
    }

    @Test
    fun stagedAttachmentStrip_decodesEncryptedDraftThumbnailViaOpenInputStream() {
        val pngBytes = createPngBytes(width = 256, height = 256)
        val validDraftUri = "privatesms-draft://attachment/strip-valid-1"
        val missingDraftUri = "privatesms-draft://attachment/strip-missing-2"
        val openCounts = AtomicInteger(0)
        val opener: (String) -> ByteArrayInputStream? = { uri ->
            if (uri == validDraftUri) {
                openCounts.incrementAndGet()
                ByteArrayInputStream(pngBytes)
            } else {
                null
            }
        }
        val items =
            listOf(
                StagedAttachmentItem(validDraftUri, "encrypted_photo.png", StagedAttachmentKind.IMAGE),
                StagedAttachmentItem(missingDraftUri, "missing_photo.png", StagedAttachmentKind.IMAGE),
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column(modifier = Modifier.padding(16.dp)) {
                    StagedAttachmentStrip(
                        attachments = items,
                        onRemoveAttachment = {},
                        stripTestTag = "encrypted_draft_strip",
                        itemTestTag = { index -> "encrypted_draft_item_$index" },
                        openInputStream = opener,
                    )
                }
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            getCachedSampledLocalImage(validDraftUri, maxDimensionPx = 192) != null
        }
        composeRule.waitForIdle()

        assertEquals(1, openCounts.get())
        composeRule.onNodeWithTag("encrypted_draft_strip").assertIsDisplayed()
        composeRule.onNodeWithTag("encrypted_draft_item_0").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("encrypted_photo.png").assertIsDisplayed()
        composeRule.onNodeWithTag("encrypted_draft_item_1").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("missing_photo.png").assertIsDisplayed()

        val screenshotFile = File("/tmp/mms_encrypted_draft_thumbnail_strip.png")
        saveRootScreenshot(screenshotFile)
        assertTrue("Encrypted draft strip screenshot must be non-empty", screenshotFile.exists() && screenshotFile.length() > 1024)
    }

    private fun createPngBytes(
        width: Int,
        height: Int,
    ): ByteArray {
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(32, 112, 214))
        val out = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        bitmap.recycle()
        return out.toByteArray()
    }

    private fun awaitNodeWithTagAndContentDescription(
        tag: String,
        contentDescription: String,
    ) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            shadowOf(Looper.getMainLooper()).idle()
            composeRule
                .onAllNodes(hasTestTag(tag) and hasContentDescription(contentDescription))
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun createTempPng(
        context: Context,
        width: Int,
        height: Int,
    ): File {
        val file = File(context.cacheDir, "sampled_test_${System.nanoTime()}.png")
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.rgb(32, 112, 214))
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }

    private fun saveRootScreenshot(outputFile: File) {
        val views: List<View> = getWindowRootViews()
        require(views.isNotEmpty()) { "No root views found to render screenshot" }
        val baseRoot = views.first()
        val baseView = baseRoot.findViewById<View>(android.R.id.content) ?: baseRoot
        val width = baseView.width.coerceAtLeast(1)
        val height = baseView.height.coerceAtLeast(1)
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        views.forEach { view -> view.draw(canvas) }
        outputFile.parentFile?.mkdirs()
        FileOutputStream(outputFile).use { fos ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
        }
    }

    @Suppress("UNCHECKED_CAST")
    private fun getWindowRootViews(): List<View> =
        runCatching {
            val wmgClass = Class.forName("android.view.WindowManagerGlobal")
            val instance = wmgClass.getMethod("getInstance").invoke(null)
            val mViewsField = wmgClass.getDeclaredField("mViews").apply { isAccessible = true }
            (mViewsField.get(instance) as List<View>).filter { it.isShown && it.width > 0 && it.height > 0 }
        }.getOrElse { emptyList() }
}
