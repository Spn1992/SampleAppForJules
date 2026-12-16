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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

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
    fun splitAttachPickerMenuInvokesSplitCallbacksAndFallbackWithMinTouchHeight() {
        var expanded by mutableStateOf(true)
        var dismissCount = 0
        var mediaClicks = 0
        var filesClicks = 0
        var fallbackClicks = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.padding(16.dp)) {
                    SplitAttachPickerMenu(
                        expanded = expanded,
                        onDismissRequest = {
                            dismissCount++
                            expanded = false
                        },
                        onFallbackAttachClick = { fallbackClicks++ },
                        onAttachVisualMediaClick = { mediaClicks++ },
                        onAttachDocumentClick = null,
                        mediaItemTestTag = "test_menu_media",
                        filesItemTestTag = "test_menu_files",
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag("test_menu_media")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("test_menu_files")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Photos & videos").assertIsDisplayed()
        composeRule.onNodeWithText("Audio & contact card").assertIsDisplayed()

        composeRule.onNodeWithTag("test_menu_media").performClick()
        composeRule.waitForIdle()
        assertEquals(1, mediaClicks)
        assertEquals(0, fallbackClicks)
        assertEquals(1, dismissCount)

        expanded = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("test_menu_files").performClick()
        composeRule.waitForIdle()
        assertEquals(0, filesClicks)
        assertEquals(1, fallbackClicks)
        assertEquals(2, dismissCount)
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
