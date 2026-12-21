package com.mysmsapp.privatesms.core.designsystem.component

import android.app.Application
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class UrlSafetyConfirmationDialogTest {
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
    fun rendersHostCardFullUrlWarningChipsAndActionButtonsWithTags() {
        var confirmed = false
        var copied = false
        var dismissed = false

        setSuspiciousUrlDialogContent(
            onConfirm = { confirmed = true },
            onNeutral = { copied = true },
            onDismiss = { dismissed = true },
        )

        composeRule.onNodeWithTag("test_url_dialog").assertIsDisplayed()
        composeRule.onNodeWithText("Warning: suspicious link").assertIsDisplayed()
        composeRule.onNodeWithText("Check the actual destination before continuing.").assertIsDisplayed()
        composeRule.onNodeWithTag("test_url_host").assertIsDisplayed()
        composeRule.onNodeWithText("Actual destination").assertIsDisplayed()
        composeRule.onNodeWithText("evil.example").assertIsDisplayed()
        composeRule.onNodeWithTag("test_url_full").assertIsDisplayed()
        composeRule.onNodeWithText("https://sbi.co.in@evil.example/update.apk").assertIsDisplayed()
        composeRule.onNodeWithTag("test_url_chips").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_userinfo_spoof").assertIsDisplayed()
        composeRule.onNodeWithTag("chip_apk_download").assertIsDisplayed()
        composeRule.onNodeWithText("Deceptive @ link prefix").assertIsDisplayed()
        composeRule.onNodeWithText("Android app download (.apk)").assertIsDisplayed()

        composeRule.onNodeWithTag("test_confirm").performClick()
        composeRule.onNodeWithTag("test_neutral").performClick()
        composeRule.onNodeWithTag("test_dismiss").performClick()

        assertTrue(confirmed)
        assertTrue(copied)
        assertTrue(dismissed)
    }

    private fun setSuspiciousUrlDialogContent(
        onConfirm: () -> Unit,
        onNeutral: () -> Unit,
        onDismiss: () -> Unit,
    ) {
        composeRule.setContent {
            MySmsTheme {
                UrlSafetyConfirmationDialog(
                    title = "Warning: suspicious link",
                    body = "Check the actual destination before continuing.",
                    displayUrl = "https://sbi.co.in@evil.example/update.apk",
                    destinationHost = "evil.example",
                    destinationHostLabel = stringResource(R.string.url_safety_destination_host_label),
                    highlightHostAsError = true,
                    warningChips =
                        listOf(
                            UrlSafetyWarningChip(
                                label = stringResource(R.string.url_risk_userinfo_spoof),
                                testTag = "chip_userinfo_spoof",
                            ),
                            UrlSafetyWarningChip(
                                label = stringResource(R.string.url_risk_apk_download),
                                testTag = "chip_apk_download",
                            ),
                        ),
                    testTags =
                        UrlSafetyDialogTestTags(
                            dialog = "test_url_dialog",
                            destinationHost = "test_url_host",
                            fullUrl = "test_url_full",
                            warningChipsRow = "test_url_chips",
                        ),
                    onDismissRequest = onDismiss,
                    confirmButton = {
                        TextButton(onClick = onConfirm, modifier = Modifier.testTag("test_confirm")) {
                            Text("Open anyway")
                        }
                    },
                    neutralButton = {
                        TextButton(onClick = onNeutral, modifier = Modifier.testTag("test_neutral")) {
                            Text("Copy link")
                        }
                    },
                    dismissButton = {
                        TextButton(onClick = onDismiss, modifier = Modifier.testTag("test_dismiss")) {
                            Text("Cancel")
                        }
                    },
                )
            }
        }
    }

    @Test
    fun omitsHostCardAndWarningChipsWhenBlankOrEmpty() {
        composeRule.setContent {
            MySmsTheme {
                UrlSafetyConfirmationDialog(
                    title = "Check phone number",
                    body = "Verify this phone number before dialing.",
                    displayUrl = "+919820144510",
                    destinationHost = "",
                    destinationHostLabel = stringResource(R.string.url_safety_destination_host_label),
                    highlightHostAsError = false,
                    warningChips = emptyList(),
                    testTags =
                        UrlSafetyDialogTestTags(
                            dialog = "test_phone_dialog",
                            destinationHost = "test_phone_host",
                            fullUrl = "test_phone_full",
                            warningChipsRow = "test_phone_chips",
                        ),
                    onDismissRequest = {},
                    confirmButton = {
                        TextButton(onClick = {}) {
                            Text("Open in dialer")
                        }
                    },
                )
            }
        }

        composeRule.onNodeWithTag("test_phone_dialog").assertIsDisplayed()
        composeRule.onNodeWithTag("test_phone_host").assertDoesNotExist()
        composeRule.onNodeWithTag("test_phone_chips").assertDoesNotExist()
        composeRule.onNodeWithTag("test_phone_full").assertIsDisplayed()
        composeRule.onNodeWithText("+919820144510").assertIsDisplayed()
    }
}
