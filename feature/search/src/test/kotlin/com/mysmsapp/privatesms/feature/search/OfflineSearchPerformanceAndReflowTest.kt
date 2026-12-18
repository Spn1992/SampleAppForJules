package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfflineSearchPerformanceAndReflowTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun searchTimestampFormatter_reusesCachedFormatterPerLocaleAndBucket() {
        val usTimeFirst = searchTimestampFormatter(isSameDay = true, locale = Locale.US)
        val usTimeSecond = searchTimestampFormatter(isSameDay = true, locale = Locale.US)
        val usDateFirst = searchTimestampFormatter(isSameDay = false, locale = Locale.US)
        val usDateSecond = searchTimestampFormatter(isSameDay = false, locale = Locale.US)
        val frTime = searchTimestampFormatter(isSameDay = true, locale = Locale.FRANCE)

        assertSame(usTimeFirst, usTimeSecond)
        assertSame(usDateFirst, usDateSecond)
        assertNotSame(usTimeFirst, usDateFirst)
        assertNotSame(usTimeFirst, frTime)
    }

    @Test
    fun offlineSearchErrorBanner_reflowsCleanlyAt200PercentFontScaleOn320dpWidth() {
        var retryClicks = 0
        val errorMessage = "Unable to search offline index right now."

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        OfflineSearchTab(
                            results = emptyList(),
                            query = "invoice",
                            onQueryChange = {},
                            onOpenConversation = {},
                            errorMessage = errorMessage,
                            onRetrySearch = { retryClicks++ },
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("offline_search_error_state").assertIsDisplayed()
        composeRule.onNodeWithText(errorMessage).assertIsDisplayed()
        composeRule
            .onNodeWithTag("offline_search_retry_button")
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, retryClicks)
    }
}
