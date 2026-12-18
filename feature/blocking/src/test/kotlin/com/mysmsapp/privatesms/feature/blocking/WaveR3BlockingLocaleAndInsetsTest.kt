package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertNotEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Instant
import java.time.ZoneOffset
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w640dp-h320dp-xxhdpi")
class WaveR3BlockingLocaleAndInsetsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun formatQuarantineTimestamp_respectsProvidedLocale() {
        val sampleMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val usFormatted = formatQuarantineTimestamp(sampleMillis, locale = Locale.US, zoneId = ZoneOffset.UTC)
        val frFormatted = formatQuarantineTimestamp(sampleMillis, locale = Locale.FRANCE, zoneId = ZoneOffset.UTC)
        assertNotEquals(usFormatted, frFormatted)
    }

    @Test
    fun blockingScreen_addRuleOverlayRendersInCompactLandscape() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            selectedTab = BlockingTab.BLOCK_RULES,
                            activeOverlay = BlockingOverlayState.AddRule(),
                        ),
                )
            }
        }

        composeRule.onNodeWithTag("add_block_rule_card").assertIsDisplayed()
    }
}
