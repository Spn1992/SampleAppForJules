package com.mysmsapp.privatesms.feature.inbox

import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w320dp-h480dp-xxhdpi")
class WaveN45DialogAndGalleryReflowA11yTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun groupRenameDialog_scrollsAndKeepsHeadingInputCounterAnd48dpActionsClickableAt200PercentScaleAnd320dp() {
        var savedValue: String? = "unset"
        var dismissed = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    GroupRenameDialog(
                        currentName = "Family Weekend Planning Group",
                        fallbackTitle = "Aarav, Meera, Kabir",
                        onSave = { savedValue = it },
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("group_rename_dialog").assertIsDisplayed()
        composeRule
            .onNodeWithText("Rename group")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithTag("group_rename_text_field").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag("group_rename_char_counter", useUnmergedTree = true).performScrollTo().assertIsDisplayed()

        assertScrollable48dpActionClickable("group_rename_clear_button")
        assertEquals(null, savedValue)

        assertScrollable48dpActionClickable("group_rename_save_button")
        assertEquals("Family Weekend Planning Group", savedValue)

        assertScrollable48dpActionClickable("group_rename_cancel_button")
        assertTrue(dismissed)
    }

    @Test
    fun threadGalleryFileItemCard_keepsInlineAtDefaultScaleAndStacksAtNarrowWidthOrLargeFontScale() {
        val longFileName = "Quarterly_Consolidated_Tax_Statement_FY2026_Final_Signed.pdf"
        var cardWidthDp by mutableStateOf(326.dp)
        var cardFontScale by mutableStateOf(1.0f)
        var showInChatClicks = 0
        var fileClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = cardFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(cardWidthDp)) {
                        ThreadGalleryFileItemCard(
                            item = sampleFileItem(longFileName),
                            index = 0,
                            isSelectionMode = false,
                            isSelected = false,
                            selectedStateLabel = "Selected",
                            notSelectedStateLabel = "Not selected",
                            onToggleSelect = {},
                            onFileClick = { fileClicks += 1 },
                            onShowInChat = { showInChatClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val inlineFile = fileNameBounds(longFileName)
        val inlineAction = showInChatBounds()
        assertTrue("Expected inline action at 326.dp/1.0f", inlineAction.left >= inlineFile.right && inlineAction.top < inlineFile.bottom)

        cardWidthDp = 288.dp
        composeRule.waitForIdle()
        assertTrue("Expected stacked action at 288.dp (< 300.dp)", showInChatBounds().top >= fileNameBounds(longFileName).bottom)

        cardWidthDp = 326.dp
        cardFontScale = 1.3f
        composeRule.waitForIdle()
        assertTrue("Expected stacked action at fontScale 1.3f", showInChatBounds().top >= fileNameBounds(longFileName).bottom)

        cardWidthDp = 320.dp
        cardFontScale = 2.0f
        composeRule.waitForIdle()
        val scaled200File = fileNameBounds(longFileName)
        assertTrue("Expected stacked action at 200% scale / 320.dp", showInChatBounds().top >= scaled200File.bottom)
        assertTrue("Expected filename wrapping at 200% scale", scaled200File.height > inlineFile.height * 2f)

        composeRule
            .onNodeWithTag("thread_gallery_file_show_in_chat_0", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
        assertEquals(1, showInChatClicks)

        composeRule.onNodeWithTag("thread_gallery_file_item_0").assertIsDisplayed().performClick()
        assertEquals(1, fileClicks)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h800dp-xxhdpi")
    fun threadGallerySelectionTopBar_keepsInlineAtDefaultScaleAndWrapsAt320dpAnd200PercentScale() {
        var barWidthDp by mutableStateOf(390.dp)
        var barFontScale by mutableStateOf(1.0f)
        var exitClicks = 0
        var selectAllClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = barFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(barWidthDp)) {
                        ThreadGallerySelectionTopBar(
                            selectedCount = 12,
                            selectedBytes = 14_500_000L,
                            allVisibleSelected = false,
                            onExitSelection = { exitClicks += 1 },
                            onToggleSelectAll = { selectAllClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val inlineSummary = tagBounds("thread_gallery_selection_summary")
        val inlineSelectAll = tagBounds("thread_gallery_select_all")
        assertTrue(
            "Expected inline Select all at 390.dp/1.0f",
            inlineSelectAll.left >= inlineSummary.right && inlineSelectAll.top < inlineSummary.bottom,
        )

        barWidthDp = 320.dp
        barFontScale = 2.0f
        composeRule.waitForIdle()

        val wrappedExit = tagBounds("thread_gallery_exit_selection")
        val wrappedSummary = tagBounds("thread_gallery_selection_summary")
        val wrappedSelectAll = tagBounds("thread_gallery_select_all")
        assertTrue("Expected summary beside close button at 320.dp/2.0f", wrappedSummary.left >= wrappedExit.right)
        assertTrue("Expected Select all wrapped below summary at 320.dp/2.0f", wrappedSelectAll.top >= wrappedSummary.bottom)

        composeRule
            .onNodeWithTag("thread_gallery_selection_summary")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assert48dpActionClickable("thread_gallery_exit_selection")
        assertEquals(1, exitClicks)
        assert48dpActionClickable("thread_gallery_select_all")
        assertEquals(1, selectAllClicks)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h800dp-xxhdpi")
    fun threadGalleryBulkActionBar_keepsInlineAtDefaultScaleAndStacksAtNarrowWidthOrLargeFontScale() {
        var barWidthDp by mutableStateOf(390.dp)
        var barFontScale by mutableStateOf(1.0f)
        var exportClicks = 0
        var deleteClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = barFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(barWidthDp)) {
                        ThreadGalleryBulkActionBar(
                            selectedCount = 3,
                            isBusy = false,
                            isSmsRoleHeld = true,
                            canDelete = true,
                            onExportSelected = { exportClicks += 1 },
                            onDeleteSelected = { deleteClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val inlineExport = tagBounds("thread_gallery_bulk_export")
        val inlineDelete = tagBounds("thread_gallery_bulk_delete")
        assertTrue(
            "Expected side-by-side bulk buttons at 390.dp/1.0f",
            inlineDelete.left >= inlineExport.right && inlineDelete.top < inlineExport.bottom,
        )

        barWidthDp = 320.dp
        composeRule.waitForIdle()
        assertBulkButtonsStacked("Expected stacked bulk buttons at 320.dp (< 340.dp)")

        barWidthDp = 390.dp
        barFontScale = 2.0f
        composeRule.waitForIdle()
        assertBulkButtonsStacked("Expected stacked bulk buttons at fontScale 2.0f")

        barWidthDp = 320.dp
        barFontScale = 2.0f
        composeRule.waitForIdle()
        assertBulkButtonsStacked("Expected stacked bulk buttons at 320.dp/2.0f")

        assert48dpActionClickable("thread_gallery_bulk_export")
        assertEquals(1, exportClicks)
        assert48dpActionClickable("thread_gallery_bulk_delete")
        assertEquals(1, deleteClicks)
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h800dp-xxhdpi")
    fun threadGalleryTopBar_keepsInlineAtDefaultScaleAndWrapsAt320dpAnd200PercentScale() {
        var barWidthDp by mutableStateOf(390.dp)
        var barFontScale by mutableStateOf(1.0f)
        var backClicks = 0
        var searchClicks = 0
        var selectClicks = 0

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            val focusRequester = remember { FocusRequester() }
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = barFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(barWidthDp)) {
                        ThreadGalleryTopBar(
                            threadTitle = "Family Weekend Planning Group",
                            isLoading = false,
                            canSelectOnCurrentTab = true,
                            isSearchExpanded = false,
                            searchQuery = "",
                            searchFocusRequester = focusRequester,
                            onBackClick = { backClicks += 1 },
                            onToggleSearch = { searchClicks += 1 },
                            onSearchQueryChange = {},
                            onClearSearchQuery = {},
                            onEnterSelection = { selectClicks += 1 },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val inlineHeading = textBounds("Media, links, and files")
        val inlineSearch = tagBounds("thread_gallery_search_toggle")
        val inlineSelect = tagBounds("thread_gallery_enter_selection")
        assertTrue(
            "Expected inline search action at 390.dp/1.0f",
            inlineSearch.left >= inlineHeading.right && inlineSearch.top < inlineHeading.bottom,
        )
        assertTrue(
            "Expected inline Select action at 390.dp/1.0f",
            inlineSelect.left >= inlineSearch.right && inlineSelect.top < inlineHeading.bottom,
        )

        barWidthDp = 320.dp
        barFontScale = 2.0f
        composeRule.waitForIdle()

        assertThreadGalleryTopBarWrapped()
        assertEquals(listOf(1, 1, 1), listOf(backClicks, searchClicks, selectClicks))
    }

    private fun assertThreadGalleryTopBarWrapped() {
        val wrappedBack = tagBounds("thread_gallery_close")
        val wrappedHeading = textBounds("Media, links, and files")
        val wrappedSearch = tagBounds("thread_gallery_search_toggle")
        val wrappedSelect = tagBounds("thread_gallery_enter_selection")
        assertTrue("Expected heading beside back button at 320.dp/2.0f", wrappedHeading.left >= wrappedBack.right)
        assertTrue("Expected search action wrapped below heading at 320.dp/2.0f", wrappedSearch.top >= wrappedHeading.bottom)
        assertTrue("Expected Select action wrapped below heading at 320.dp/2.0f", wrappedSelect.top >= wrappedHeading.bottom)

        composeRule
            .onNodeWithText("Media, links, and files")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        assert48dpActionClickable("thread_gallery_close")
        assert48dpActionClickable("thread_gallery_search_toggle")
        assert48dpActionClickable("thread_gallery_enter_selection")
    }

    @Test
    @Config(sdk = [34], qualifiers = "w412dp-h800dp-xxhdpi")
    fun threadGalleryStorageSummaryCard_keepsInlineAtDefaultScaleAndWrapsAt320dpAnd200PercentScale() {
        var cardWidthDp by mutableStateOf(390.dp)
        var cardFontScale by mutableStateOf(1.0f)
        var toggleSortClicks = 0
        val summary =
            ThreadGalleryStorageSummary(
                totalBytes = 14_500_000L,
                photosCount = 3,
                photosBytes = 9_500_000L,
                filesCount = 2,
                filesBytes = 5_000_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = cardFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(cardWidthDp)) {
                        ThreadGalleryStorageSummaryCard(
                            summary = summary,
                            sortOrder = ThreadGallerySortOrder.NEWEST_FIRST,
                            onToggleSortOrder = { toggleSortClicks += 1 },
                            isEnrichingSizes = true,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val inlineHeading = headingBounds()
        val inlineSort = tagBounds("thread_gallery_sort_toggle")
        assertTrue(
            "Expected inline sort button at 390.dp/1.0f",
            inlineSort.left >= inlineHeading.right && inlineSort.top < inlineHeading.bottom,
        )

        cardWidthDp = 320.dp
        cardFontScale = 2.0f
        composeRule.waitForIdle()

        val wrappedHeading = headingBounds()
        val wrappedSort = tagBounds("thread_gallery_sort_toggle")
        assertTrue(
            "Expected sort button wrapped below storage heading at 320.dp/2.0f",
            wrappedSort.top >= wrappedHeading.bottom,
        )

        composeRule.onNodeWithTag("thread_gallery_storage_enriching").assertIsDisplayed()
        assert48dpActionClickable("thread_gallery_sort_toggle")
        assertEquals(1, toggleSortClicks)
    }

    private fun textBounds(text: String) = composeRule.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun headingBounds() =
        composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)).fetchSemanticsNode().boundsInRoot

    private fun assertBulkButtonsStacked(message: String) {
        val exportBounds = tagBounds("thread_gallery_bulk_export")
        val deleteBounds = tagBounds("thread_gallery_bulk_delete")
        assertTrue(message, deleteBounds.top >= exportBounds.bottom)
    }

    private fun assert48dpActionClickable(tag: String) {
        composeRule
            .onNodeWithTag(tag)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
    }

    private fun tagBounds(tag: String) = composeRule.onNodeWithTag(tag, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun assertScrollable48dpActionClickable(tag: String) {
        composeRule
            .onNodeWithTag(tag)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assertHasClickAction()
            .performClick()
    }

    private fun fileNameBounds(fileName: String) =
        composeRule.onNodeWithText(fileName, useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun showInChatBounds() =
        composeRule.onNodeWithTag("thread_gallery_file_show_in_chat_0", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot

    private fun sampleFileItem(fileName: String) =
        ThreadGalleryFileItem(
            messageId = "mms-45",
            part =
                ThreadMmsPart(
                    partId = 45L,
                    contentType = "application/pdf",
                    partUri = Uri.parse("content://mms/part/45"),
                    filename = fileName,
                ),
            timestampEpochMs = 1_760_000_000_000L,
            displayName = fileName,
            typeLabel = "PDF",
            sizeBytes = 2_450_000L,
        )
}
