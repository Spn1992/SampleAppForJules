package com.mysmsapp.privatesms.feature.search

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h920dp-xxhdpi")
class WaveN902OfflineSearchFontScaleTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val app = ApplicationProvider.getApplicationContext<Application>()
                val info =
                    ActivityInfo().apply {
                        packageName = app.packageName
                        name = ComponentActivity::class.java.name
                    }
                Shadows.shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private fun extractLayoutByText(
        text: String,
        substring: Boolean = false,
    ): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithText(text, substring = substring, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for '$text'", layouts.isNotEmpty())
        return layouts.first()
    }

    private fun extractLayoutByTag(tag: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        composeRule
            .onNodeWithTag(tag, useUnmergedTree = true)
            .assertIsDisplayed()
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        assertTrue("Expected TextLayoutResult for tag '$tag'", layouts.isNotEmpty())
        return layouts.first()
    }

    private fun assertWrappedWithoutEllipsis(
        label: String,
        layout: TextLayoutResult,
    ) {
        assertTrue("Expected $label to wrap onto >1 line, got ${layout.lineCount}", layout.lineCount > 1)
        assertFalse("Expected $label not to overflow visually", layout.hasVisualOverflow)
        for (line in 0 until layout.lineCount) {
            assertFalse("Expected $label line $line not to be ellipsized", layout.isLineEllipsized(line))
        }
    }

    @Test
    fun offlineSearchEmptyState_wrapsPresetTitleSubtitleAndRecentQueryAt200PercentFontScale() {
        val longPresetName = "Quarterly Household Utility And Property Tax Verification Receipts"
        val longQuery = "property_tax_receipt_confirmation_2026_final"
        val longRecent = "electricity_water_municipal_statement_confirmation_number"
        val preset =
            SavedSearchPreset(
                id = "preset-n902",
                name = longPresetName,
                query = longQuery,
                filters = SearchFilterCriteria(starredOnly = true, linksOnly = true),
                createdAtEpochMillis = 1_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OfflineSearchTab(
                            results = emptyList(),
                            query = "",
                            onQueryChange = {},
                            onOpenConversation = {},
                            savedSearches = listOf(preset),
                            recentQueries = listOf(longRecent),
                            onApplySavedSearch = {},
                            onDeleteSavedSearch = {},
                            onDeleteRecentQuery = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertWrappedWithoutEllipsis("preset title", extractLayoutByText(longPresetName))
        assertWrappedWithoutEllipsis("preset subtitle", extractLayoutByText(longQuery, substring = true))
        assertWrappedWithoutEllipsis("recent query", extractLayoutByText(longRecent))
    }

    @Test
    fun offlineSearchEmptyState_preservesSingleLineTruncationAtStandardFontScale() {
        val longPresetName = "Quarterly Household Utility And Property Tax Verification Receipts Extended"
        val longQuery = "property_tax_receipt_confirmation_2026_final_extended_query"
        val longRecent = "electricity_water_municipal_statement_confirmation_number_extended"
        val preset =
            SavedSearchPreset(
                id = "preset-n902-std",
                name = longPresetName,
                query = longQuery,
                filters = SearchFilterCriteria(starredOnly = true, linksOnly = true),
                createdAtEpochMillis = 1_000L,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 1.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(390.dp)) {
                        OfflineSearchTab(
                            results = emptyList(),
                            query = "",
                            onQueryChange = {},
                            onOpenConversation = {},
                            savedSearches = listOf(preset),
                            recentQueries = listOf(longRecent),
                            onApplySavedSearch = {},
                            onDeleteSavedSearch = {},
                            onDeleteRecentQuery = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertEquals(1, extractLayoutByText(longPresetName).lineCount)
        assertEquals(1, extractLayoutByText(longQuery, substring = true).lineCount)
        assertEquals(1, extractLayoutByText(longRecent).lineCount)
    }

    @Test
    fun offlineSearchResultCard_wrapsAddressSubtitleAt150PercentFontScaleAndCapsAt100Percent() {
        val longAddress = "alerts-notifications-priority-desk@regional-financial-services-support.example.com"
        val item =
            MessageMetaRecord(
                messageMetaId = 42L,
                threadId = 7L,
                address = longAddress,
                protocol = MessageProtocol.SMS,
                providerMessageId = 42L,
                storageState = MessageStorageState.PROVIDER_BACKED,
                timestampMillis = 1_765_000_000_000L,
                isRead = true,
                displayTitle = "Regional Financial Support",
                previewSummary = "Your invoice statement is available.",
                originBeforeTrash = null,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        var activeFontScale by mutableStateOf(1.5f)
        var activeWidth by mutableStateOf(320.dp)

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = activeFontScale)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(activeWidth)) {
                        OfflineSearchTab(
                            results = listOf(item),
                            query = "invoice",
                            onQueryChange = {},
                            onOpenConversation = {},
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertWrappedWithoutEllipsis(
            "result address",
            extractLayoutByTag("offline_search_result_address_42"),
        )

        activeFontScale = 1.0f
        activeWidth = 390.dp
        composeRule.waitForIdle()

        assertEquals(1, extractLayoutByTag("offline_search_result_address_42").lineCount)
    }
}
