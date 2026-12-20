package com.mysmsapp.privatesms.feature.search

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveV12SearchLocalizationTest {
    private val resources
        get() = ApplicationProvider.getApplicationContext<Context>().resources

    @Test
    fun savedSearchHelpers_resolveDefaultNameAndFilterTokensFromResources() {
        assertEquals(
            resources.getString(R.string.offline_search_saved_default_name),
            buildDefaultSavedSearchName(resources, "", SearchFilterCriteria()),
        )

        val filters =
            SearchFilterCriteria(
                starredOnly = true,
                unreadOnly = true,
                category = SmsCategory.TRANSACTIONS,
                customStartMillis = 1_700_000_000_000L,
                contactFilter = "HDFC",
            )
        val defaultName = buildDefaultSavedSearchName(resources, "OTP", filters)
        assertEquals("OTP · Starred, Unread", defaultName)

        val preset =
            SavedSearchPreset(
                id = "preset-1",
                name = defaultName,
                query = "OTP",
                filters = filters,
            )
        val subtitle = formatSavedSearchSubtitle(resources, preset)
        assertTrue(subtitle.contains("\"OTP\""))
        assertTrue(subtitle.contains(resources.getString(R.string.offline_search_filter_starred)))
        assertTrue(subtitle.contains(resources.getString(R.string.offline_search_category_transactions)))
        assertTrue(subtitle.contains(resources.getString(R.string.offline_search_filter_custom_dates)))
        assertTrue(subtitle.contains(resources.getString(R.string.offline_search_filter_sender_value, "HDFC")))
    }

    @Test
    fun offlineSearchMatchSummaryPlural_formatsSingularAndPlural() {
        assertEquals(
            "Showing 1 match across full inbox history",
            resources.getQuantityString(R.plurals.offline_search_match_summary, 1, 1),
        )
        assertEquals(
            "Showing 5 matches across full inbox history",
            resources.getQuantityString(R.plurals.offline_search_match_summary, 5, 5),
        )
    }

    @Test
    fun offlineSearchErrorResources_matchExpectedUserFacingCopy() {
        assertEquals(
            OfflineSearchViewModel.SEARCH_ERROR_MESSAGE,
            resources.getString(R.string.offline_search_error_search),
        )
        assertEquals(
            OfflineSearchViewModel.SAVE_PRESET_ERROR_MESSAGE,
            resources.getString(R.string.offline_search_error_save_preset),
        )
    }
}
