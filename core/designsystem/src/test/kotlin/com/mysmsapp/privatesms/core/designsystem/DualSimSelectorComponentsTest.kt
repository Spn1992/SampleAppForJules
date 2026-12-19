package com.mysmsapp.privatesms.core.designsystem

import android.content.ComponentName
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.DualSimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.ScreenTopBar
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.component.SimPermissionRationaleDialog
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorChip
import com.mysmsapp.privatesms.core.designsystem.component.SimSelectorOption
import com.mysmsapp.privatesms.core.designsystem.theme.DarkColors
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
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
@Config(sdk = [34])
class DualSimSelectorComponentsTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<android.content.Context>()
                val shadowPm = Shadows.shadowOf(appContext.packageManager)
                val componentName = ComponentName(appContext, ComponentActivity::class.java)
                val info =
                    ActivityInfo().apply {
                        packageName = appContext.packageName
                        name = ComponentActivity::class.java.name
                    }
                shadowPm.addOrUpdateActivity(info)
                assertTrue(componentName.className.isNotEmpty())
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @Test
    fun `DualSimSelectorChip opens dropdown for dual SIMs and selects subscription`() {
        var selectedSubId = -1
        composeRule.setContent {
            MySmsTheme {
                DualSimSelectorChip(
                    selectedSimLabel = "SIM 1 · Jio",
                    availableSims =
                        listOf(
                            SimSelectorOption(subscriptionId = 1, chipLabel = "SIM 1 · Jio"),
                            SimSelectorOption(subscriptionId = 2, chipLabel = "SIM 2 · Airtel"),
                        ),
                    hasReadPhoneStatePermission = true,
                    onSelectSim = { selectedSubId = it },
                    onRequestSimPermissionRationale = {},
                    chipTestTag = "test_sim_chip",
                )
            }
        }

        composeRule.onNodeWithTag("test_sim_chip").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("SIM 2 · Airtel").assertIsDisplayed().performClick()
        assertEquals(2, selectedSubId)
    }

    @Test
    fun `DualSimSelectorChip requests permission rationale when READ_PHONE_STATE is missing`() {
        var rationaleRequested = false
        composeRule.setContent {
            MySmsTheme {
                DualSimSelectorChip(
                    selectedSimLabel = "Default SIM",
                    availableSims = emptyList(),
                    hasReadPhoneStatePermission = false,
                    onSelectSim = {},
                    onRequestSimPermissionRationale = { rationaleRequested = true },
                    chipTestTag = "test_sim_chip",
                )
            }
        }

        composeRule.onNodeWithTag("test_sim_chip").assertIsDisplayed().performClick()
        assertTrue(rationaleRequested)
    }

    @Test
    fun `SimPermissionRationaleDialog invokes confirm and dismiss callbacks`() {
        var confirmed = false
        var dismissed = false
        composeRule.setContent {
            MySmsTheme {
                SimPermissionRationaleDialog(
                    onConfirm = { confirmed = true },
                    onDismiss = { dismissed = true },
                    dialogTestTag = "test_sim_dialog",
                )
            }
        }

        composeRule.onNodeWithTag("test_sim_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Allow").performClick()
        assertTrue(confirmed)
        composeRule.onNodeWithText("Use default SIM").performClick()
        assertTrue(dismissed)
    }

    @Test
    fun `ScreenTopBar onTitleClick uses unified 48dp target while keeping Heading only on title`() {
        var titleClickCount = 0
        composeRule.setContent {
            MySmsTheme {
                ScreenTopBar(
                    title = "Ananya Sharma",
                    subtitle = "+91 98201 44510",
                    onTitleClick = { titleClickCount++ },
                    titleClickLabel = "View contact",
                )
            }
        }

        val clickableNodes =
            composeRule
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertEquals("Unified clickable header should expose a single focus/click stop", 1, clickableNodes.size)

        composeRule
            .onNodeWithText("Ananya Sharma")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .performClick()
        assertEquals(1, titleClickCount)

        composeRule
            .onNodeWithText("Ananya Sharma", useUnmergedTree = true)
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule
            .onNodeWithText("+91 98201 44510", useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.Heading))
    }

    @Test
    fun `DualSimSelectorChip renders per-SIM tinted options with visible labels and 48dp targets in dark theme`() {
        var selectedSubId = 1
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                DualSimSelectorChip(
                    selectedSimLabel = "SIM 1 · Jio",
                    selectedSimSubscriptionId = selectedSubId,
                    availableSims =
                        listOf(
                            SimSelectorOption(
                                subscriptionId = 1,
                                chipLabel = "SIM 1 · Jio",
                                iconTint = 0xFF00695C.toInt(),
                                slotIndex = 0,
                            ),
                            SimSelectorOption(
                                subscriptionId = 2,
                                chipLabel = "SIM 2 · Airtel",
                                iconTint = 0xFFAD1457.toInt(),
                                slotIndex = 1,
                            ),
                        ),
                    hasReadPhoneStatePermission = true,
                    onSelectSim = { selectedSubId = it },
                    onRequestSimPermissionRationale = {},
                    chipTestTag = "tinted_sim_chip",
                )
            }
        }

        composeRule
            .onNodeWithTag("tinted_sim_chip")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule
            .onNodeWithText("SIM 2 · Airtel")
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        assertEquals(2, selectedSubId)
    }

    @Test
    fun `SimSelectorChip accepts resolved per-SIM container and icon tint colors while keeping 48dp target`() {
        val resolved =
            SimColorResolver.resolveColors(
                iconTint = 0xFF3949AB.toInt(),
                slotIndex = 1,
                surfaceColor = DarkColors.surface,
                isDarkTheme = true,
            )
        var clicked = false
        composeRule.setContent {
            MySmsTheme(themePreference = ThemePreference.DARK) {
                SimSelectorChip(
                    label = "SIM 2 · Airtel",
                    onClick = { clicked = true },
                    containerColor = resolved.containerColor,
                    contentColor = resolved.contentColor,
                    borderColor = resolved.borderColor,
                    iconTintColor = resolved.iconTintColor,
                )
            }
        }

        val node = composeRule.onNodeWithText("SIM 2 · Airtel")
        node.assertIsDisplayed()
        val touchHeightDp =
            with(composeRule.density) {
                node
                    .fetchSemanticsNode()
                    .touchBoundsInRoot.height
                    .toDp()
            }
        assertTrue("Expected SimSelectorChip touch height >= 48.dp, got $touchHeightDp", touchHeightDp >= 48.dp)
        node.performClick()
        assertTrue(clicked)
    }
}
