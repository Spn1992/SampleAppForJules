package com.mysmsapp.privatesms.feature.compose

import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposeSimChipSemanticsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun composeSimChip_exposesButtonRoleAndSwitchSimOnClickLabel() {
        val state =
            ComposeUiState(
                availableSims =
                    listOf(
                        ActiveSimSlot(1, 0, "Airtel", "Airtel", isDefaultSms = true),
                        ActiveSimSlot(2, 1, "Jio", "Jio", isDefaultSms = false),
                    ),
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val simChip = composeRule.onNodeWithTag(ComposeTestTags.SIM_CHIP)
        simChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals("Switch SIM", simChip.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
    }

    @Test
    fun composeSimChip_exposesRequestPermissionOnClickLabelWhenPermissionMissing() {
        val state =
            ComposeUiState(
                hasReadPhoneStatePermission = false,
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                )
            }
        }
        composeRule.waitForIdle()

        val simChip = composeRule.onNodeWithTag(ComposeTestTags.SIM_CHIP)
        simChip.assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        assertEquals(
            "Request SIM permission",
            simChip.fetchSemanticsNode().config[SemanticsActions.OnClick].label,
        )
    }
}
