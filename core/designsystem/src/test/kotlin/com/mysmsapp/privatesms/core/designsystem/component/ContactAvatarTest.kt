package com.mysmsapp.privatesms.core.designsystem.component

import android.graphics.Bitmap
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ContactAvatarTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun fallbackInitials_rendersVisiblyWhenPhotoUriIsNullOrBlank() {
        composeRule.setContent {
            MySmsTheme {
                Column {
                    TaggedContactAvatar(tag = "avatar_empty", initials = "", photoUri = null)
                    TaggedContactAvatar(tag = "avatar_null_uri", initials = "AS", photoUri = null)
                    TaggedContactAvatar(tag = "avatar_blank_uri", initials = "BK", photoUri = "   ")
                }
            }
        }
        composeRule.waitForIdle()

        val emptyBitmap =
            composeRule
                .onNodeWithTag("avatar_empty")
                .assertIsDisplayed()
                .captureToImage()
                .asAndroidBitmap()
        val nullUriBitmap =
            composeRule
                .onNodeWithTag("avatar_null_uri")
                .assertIsDisplayed()
                .captureToImage()
                .asAndroidBitmap()
        val blankUriBitmap =
            composeRule
                .onNodeWithTag("avatar_blank_uri")
                .assertIsDisplayed()
                .captureToImage()
                .asAndroidBitmap()

        assertFalse("Expected initials 'AS' to render visibly over empty avatar", emptyBitmap.sameAs(nullUriBitmap))
        assertFalse("Expected initials 'BK' to render visibly when photoUri is blank", emptyBitmap.sameAs(blankUriBitmap))
        assertFalse("Expected distinct initials to render differently", nullUriBitmap.sameAs(blankUriBitmap))
    }

    @Test
    fun customColors_overrideDefaultContainerAndContentColors() {
        val customContainer = Color(0xFFB71C1C)
        val customContent = Color(0xFFFFEB3B)

        composeRule.setContent {
            MySmsTheme {
                Column {
                    TaggedContactAvatar(tag = "avatar_default", initials = "JD", photoUri = null)
                    TaggedContactAvatar(
                        tag = "avatar_custom_container",
                        initials = "JD",
                        photoUri = null,
                        containerColor = customContainer,
                    )
                    TaggedContactAvatar(
                        tag = "avatar_custom_content",
                        initials = "JD",
                        photoUri = null,
                        contentColor = customContent,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val defaultBitmap = composeRule.onNodeWithTag("avatar_default").captureToImage().asAndroidBitmap()
        val customContainerBitmap = composeRule.onNodeWithTag("avatar_custom_container").captureToImage().asAndroidBitmap()
        val customContentBitmap = composeRule.onNodeWithTag("avatar_custom_content").captureToImage().asAndroidBitmap()

        assertFalse("Expected custom containerColor to change rendered avatar", defaultBitmap.sameAs(customContainerBitmap))
        assertFalse("Expected custom contentColor to change rendered avatar", defaultBitmap.sameAs(customContentBitmap))
        assertTrue(
            "Expected custom containerColor pixels in rendered avatar",
            bitmapContainsColor(customContainerBitmap, customContainer.toArgb()),
        )
    }

    @Test
    fun fontScaleClamping_clampsBelowOneScalesWithinRangeAndCapsAtMaxFontScale() {
        var fontScale by mutableFloatStateOf(0.85f)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = fontScale)) {
                MySmsTheme {
                    TaggedContactAvatar(tag = "avatar_scaled", initials = "AS", photoUri = null)
                }
            }
        }

        // Below 1f clamps to 1f -> 40.dp
        composeRule.waitForIdle()
        val belowOneBounds = composeRule.onNodeWithTag("avatar_scaled").getUnclippedBoundsInRoot()
        assertEquals(40f, belowOneBounds.width.value, 0.5f)
        assertEquals(40f, belowOneBounds.height.value, 0.5f)

        // Within 1f..maxFontScale scales proportionally -> 40.dp * 1.25f = 50.dp
        fontScale = 1.25f
        composeRule.waitForIdle()
        val midScaleBounds = composeRule.onNodeWithTag("avatar_scaled").getUnclippedBoundsInRoot()
        assertEquals(50f, midScaleBounds.width.value, 0.5f)
        assertEquals(50f, midScaleBounds.height.value, 0.5f)

        // Above maxFontScale clamps to 1.5f -> 40.dp * 1.5f = 60.dp
        fontScale = 2.5f
        composeRule.waitForIdle()
        val cappedBounds = composeRule.onNodeWithTag("avatar_scaled").getUnclippedBoundsInRoot()
        assertEquals(60f, cappedBounds.width.value, 0.5f)
        assertEquals(60f, cappedBounds.height.value, 0.5f)
    }

    @Test
    fun decorativeSemantics_exposesHideFromAccessibilityAndExcludesInitialsFromParent() {
        composeRule.setContent {
            MySmsTheme {
                Row(
                    modifier =
                        Modifier
                            .semantics(mergeDescendants = true) {}
                            .testTag("contact_row"),
                ) {
                    ContactAvatar(
                        initials = "AS",
                        photoUri = null,
                        baseSize = 40.dp,
                        maxFontScale = 1.5f,
                        maxDimensionPx = 128,
                        initialsTextStyle = MaterialTheme.typography.titleSmall,
                    )
                    Text(text = "Aditi Sharma")
                }
            }
        }
        composeRule.waitForIdle()

        val mergedRow = composeRule.onNodeWithTag("contact_row", useUnmergedTree = false).fetchSemanticsNode()
        val mergedTexts =
            mergedRow.config
                .getOrNull(SemanticsProperties.Text)
                ?.map { it.text }
                .orEmpty()
        assertEquals(listOf("Aditi Sharma"), mergedTexts)
        assertFalse("Expected initials 'AS' to be excluded from merged parent text", "AS" in mergedTexts)

        val unmergedRoot = composeRule.onNodeWithTag("contact_row", useUnmergedTree = true).fetchSemanticsNode()
        val hiddenNodes = mutableListOf<SemanticsNode>()

        fun walk(node: SemanticsNode) {
            if (SemanticsProperties.HideFromAccessibility in node.config) {
                hiddenNodes += node
            }
            node.children.forEach(::walk)
        }
        walk(unmergedRoot)

        assertTrue("Expected ContactAvatar to expose HideFromAccessibility", hiddenNodes.isNotEmpty())
        hiddenNodes.forEach { node ->
            assertNull(node.config.getOrNull(SemanticsProperties.Text))
            assertNull(node.config.getOrNull(SemanticsProperties.ContentDescription))
        }
    }

    @Composable
    private fun TaggedContactAvatar(
        tag: String,
        initials: String,
        photoUri: String?,
        containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Box(modifier = Modifier.testTag(tag)) {
            ContactAvatar(
                initials = initials,
                photoUri = photoUri,
                baseSize = 40.dp,
                maxFontScale = 1.5f,
                maxDimensionPx = 128,
                initialsTextStyle = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                containerColor = containerColor,
                contentColor = contentColor,
            )
        }
    }

    private fun bitmapContainsColor(
        bitmap: Bitmap,
        targetArgb: Int,
    ): Boolean {
        for (y in 0 until bitmap.height) {
            for (x in 0 until bitmap.width) {
                if (bitmap.getPixel(x, y) == targetArgb) {
                    return true
                }
            }
        }
        return false
    }
}
