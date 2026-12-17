package com.mysmsapp.privatesms.feature.compose

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveR2ComposeDialogsTest {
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

    @Test
    fun multiNumberPickerRows_exposeButtonRoleAndScrollCleanly() {
        val choices =
            (0 until 10).map { idx ->
                ContactSummary(
                    lookupKey = "k_$idx",
                    displayName = "",
                    phoneNumber = "+9198765432${idx.toString().padStart(2, '0')}",
                    phoneTypeLabel = "Mobile $idx",
                )
            }

        composeRule.setContent {
            MySmsTheme {
                ComposeScreenDialogs(
                    uiState = ComposeUiState(multiNumberContactChoices = choices),
                    onConfirmSimPermissionRequest = {},
                    onDismissSimPermissionRationale = {},
                    onConfirmContactsPermissionRequest = {},
                    onDismissContactsPermissionRationale = {},
                    onSelectMultiNumberContact = {},
                    onDismissMultiNumberContactDialog = {},
                )
            }
        }
        composeRule.waitForIdle()

        val buttonRoleMatcher = SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button)
        composeRule.onNodeWithText("Choose phone number").assertIsDisplayed()
        composeRule.onNodeWithTag("compose_multi_number_option_0").assert(buttonRoleMatcher)
        composeRule
            .onNodeWithTag("compose_multi_number_option_9")
            .performScrollTo()
            .assertIsDisplayed()
            .assert(buttonRoleMatcher)
    }

    @Test
    fun contactsPermissionDialog_rendersExternalizedStrings() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreenDialogs(
                    uiState = ComposeUiState(showContactsPermissionRationale = true),
                    onConfirmSimPermissionRequest = {},
                    onDismissSimPermissionRationale = {},
                    onConfirmContactsPermissionRequest = {},
                    onDismissContactsPermissionRationale = {},
                    onSelectMultiNumberContact = {},
                    onDismissMultiNumberContactDialog = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Access contacts to find recipients").assertIsDisplayed()
        composeRule.onNodeWithText("Allow").assertIsDisplayed()
        composeRule.onNodeWithText("Not now").assertIsDisplayed()
    }
}
