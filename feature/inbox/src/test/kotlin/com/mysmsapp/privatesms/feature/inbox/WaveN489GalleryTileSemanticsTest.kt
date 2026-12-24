package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import android.os.Build
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import com.mysmsapp.privatesms.core.designsystem.component.assertClickableNodesHaveRole
import com.mysmsapp.privatesms.core.designsystem.component.assertSubtreeVoiceLabelAndToggleSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN489GalleryTileSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun galleryMediaTiles_switchFromButtonWithLongClickToCheckboxInSelectionMode() {
        setGalleryDialogContent()

        val photoTile = composeRule.onNodeWithTag("thread_gallery_media_item_0")
        val videoTile = composeRule.onNodeWithTag("thread_gallery_media_item_1")

        assertNormalModeTileSemantics(tag = "thread_gallery_media_item_0", expectedClickLabel = "Open photo")
        assertNormalModeTileSemantics(tag = "thread_gallery_media_item_1", expectedClickLabel = "Open video")
        assertAllRootsSatisfyInvariants()

        photoTile.performTouchInput { longClick() }
        composeRule.waitForIdle()

        assertSelectionModeTileSemantics(
            tag = "thread_gallery_media_item_0",
            isChecked = true,
            expectedState = "Selected",
            expectedClickLabel = "Deselect receipt.jpg",
        )
        assertSelectionModeTileSemantics(
            tag = "thread_gallery_media_item_1",
            isChecked = false,
            expectedState = "Not selected",
            expectedClickLabel = "Select clip.mp4",
        )
        assertAllRootsSatisfyInvariants()

        videoTile.performClick()
        composeRule.waitForIdle()

        assertSelectionModeTileSemantics(
            tag = "thread_gallery_media_item_1",
            isChecked = true,
            expectedState = "Selected",
            expectedClickLabel = "Deselect clip.mp4",
        )
    }

    private fun setGalleryDialogContent() {
        val content =
            ThreadGalleryContent(
                media =
                    listOf(
                        ThreadGalleryMediaItem(
                            messageId = "mms:101",
                            timestampEpochMs = 1_760_000_200_000L,
                            part =
                                ThreadMmsPart(
                                    partId = 101L,
                                    contentType = "image/jpeg",
                                    partUri = Uri.parse("content://mms/part/101"),
                                    filename = "receipt.jpg",
                                ),
                            isVideo = false,
                        ),
                        ThreadGalleryMediaItem(
                            messageId = "mms:102",
                            timestampEpochMs = 1_760_000_100_000L,
                            part =
                                ThreadMmsPart(
                                    partId = 102L,
                                    contentType = "video/mp4",
                                    partUri = Uri.parse("content://mms/part/102"),
                                    filename = "clip.mp4",
                                ),
                            isVideo = true,
                        ),
                    ),
                links = emptyList(),
                files = emptyList(),
            )
        composeRule.setContent {
            MySmsTheme {
                ConversationThreadGalleryDialog(
                    threadTitle = "Alex",
                    content = content,
                    isLoading = false,
                    initialTab = ThreadGalleryTab.MEDIA,
                    onDismiss = {},
                    onOpenPhoto = { _, _ -> },
                    onOpenMediaFile = {},
                    onOpenLink = {},
                    onShowInChat = {},
                )
            }
        }
        composeRule.waitForIdle()
    }

    private fun assertNormalModeTileSemantics(
        tag: String,
        expectedClickLabel: String,
    ) {
        val tile = composeRule.onNodeWithTag(tag)
        tile
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ToggleableState))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
        val config = tile.fetchSemanticsNode().config
        assertEquals(expectedClickLabel, config.getOrNull(SemanticsActions.OnClick)?.label)
        assertEquals("Select items", config.getOrNull(SemanticsActions.OnLongClick)?.label)
        assertTrue(config.getOrNull(SemanticsActions.CustomActions).orEmpty().any { it.label == "Select items" })
    }

    private fun assertSelectionModeTileSemantics(
        tag: String,
        isChecked: Boolean,
        expectedState: String,
        expectedClickLabel: String,
    ) {
        val tile = composeRule.onNodeWithTag(tag)
        tile
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Checkbox))
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Selected))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, expectedState))
        if (isChecked) tile.assertIsOn() else tile.assertIsOff()
        val clickLabel =
            tile
                .fetchSemanticsNode()
                .config
                .getOrNull(SemanticsActions.OnClick)
                ?.label
        assertEquals(expectedClickLabel, clickLabel)
    }

    private fun assertAllRootsSatisfyInvariants() {
        composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().forEach { root ->
            root.assertClickableNodesHaveRole()
            root.assertSubtreeVoiceLabelAndToggleSemantics()
        }
    }
}
