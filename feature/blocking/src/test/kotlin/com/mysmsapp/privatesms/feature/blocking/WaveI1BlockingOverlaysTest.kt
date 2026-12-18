package com.mysmsapp.privatesms.feature.blocking

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w640dp-h320dp-xxhdpi")
class WaveI1BlockingOverlaysTest {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun addBlockRuleOverlay_scrollsOnCompactViewport_andDismissesOnBackPress() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.AddRule(
                                    draftRuleType = BlockRuleType.SENDER,
                                    draftPattern = "+919876543210",
                                ),
                        ),
                    onDismissAddRule = { dismissCount++ },
                )
            }
        }

        composeRule
            .onNode(hasTestTag("add_block_rule_overlay") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("add_block_rule_save")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("add_block_rule_overlay").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
    }

    @Test
    fun report1909Overlay_scrollsOnCompactViewport_andDismissesOnBackPress() {
        var dismissCount = 0

        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft =
                                        Report1909Draft(
                                            senderAddress = "VM-SPAMCO",
                                            messageExcerpt = "Instant loan approved today",
                                        ),
                                ),
                        ),
                    onDismissReport1909 = { dismissCount++ },
                )
            }
        }

        composeRule
            .onNode(hasTestTag("report_1909_overlay") and hasAnyAncestor(isDialog()))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("report_1909_confirm_send_button")
            .performScrollTo()
            .assertIsDisplayed()

        composeRule.onNodeWithTag("report_1909_overlay").performKeyInput {
            pressKey(Key.Escape)
        }
        composeRule.waitForIdle()

        assertEquals(1, dismissCount)
    }
}
