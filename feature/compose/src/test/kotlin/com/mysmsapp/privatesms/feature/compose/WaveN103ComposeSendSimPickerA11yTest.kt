package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w640dp-h360dp-land-xxhdpi")
class WaveN103ComposeSendSimPickerA11yTest {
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

    private val testSims =
        listOf(
            ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio 5G", isDefaultSms = true),
            ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Airtel", displayName = "Airtel", isDefaultSms = false),
            ActiveSimSlot(subscriptionId = 33, simSlotIndex = 2, carrierName = "Work Carrier", displayName = "Work", isDefaultSms = false),
            ActiveSimSlot(subscriptionId = 44, simSlotIndex = 3, carrierName = "Travel eSIM", displayName = "Travel", isDefaultSms = false),
        )

    @Test
    fun `sim picker sheet scrolls vertically to reach all SIM options and cancel at 200 percent font scale in landscape`() {
        var selectedSubId: Int? = null
        var dismissed = false

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(baseDensity.density, fontScale = 2.0f)) {
                MySmsTheme {
                    ComposeSendSimPickerSheet(
                        availableSims = testSims,
                        simHighlightColors = emptyMap(),
                        onSelectSim = { selectedSubId = it },
                        onDismiss = { dismissed = true },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithText("Choose SIM to send")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))

        testSims.forEach { sim ->
            composeRule
                .onNodeWithTag(ComposeTestTags.sendSimPickerOption(sim.subscriptionId))
                .performScrollTo()
                .assertIsDisplayed()
                .assertHasClickAction()
                .assertHeightIsAtLeast(48.dp)
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.sendSimPickerOption(44))
            .performScrollTo()
            .performClick()
        assertEquals(44, selectedSubId)

        composeRule
            .onNodeWithTag(ComposeTestTags.SEND_SIM_PICKER_CANCEL_BUTTON)
            .performScrollTo()
            .assertIsDisplayed()
            .assertHasClickAction()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertTrue(dismissed)
    }
}
