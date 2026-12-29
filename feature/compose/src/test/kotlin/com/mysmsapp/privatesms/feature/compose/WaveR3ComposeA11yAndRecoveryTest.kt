package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendTimeCalculator
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import org.junit.Assert.assertEquals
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveR3ComposeA11yAndRecoveryTest {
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
    fun scheduleSendTimeCalculator_formatDateTimeRespectsProvidedLocale() {
        val sampleMillis = Instant.parse("2026-05-15T14:30:00Z").toEpochMilli()
        val usFormatted = ScheduleSendTimeCalculator.formatDateTime(sampleMillis, ZoneOffset.UTC, Locale.US)
        val frFormatted = ScheduleSendTimeCalculator.formatDateTime(sampleMillis, ZoneOffset.UTC, Locale.FRANCE)
        assertNotEquals(usFormatted, frFormatted)
    }

    @Test
    fun composeScreen_contactSuggestionsRowsExposeButtonRole() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            hasReadContactsPermission = true,
                            recipients = "Aditi",
                            contactSuggestions =
                                listOf(
                                    ContactSummary(
                                        displayName = "Aditi Sharma",
                                        phoneNumber = "+919876543210",
                                        phoneTypeLabel = "Mobile",
                                    ),
                                ),
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.contactSuggestionRow(0))
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
        composeRule
            .onNodeWithTag(ComposeTestTags.OPEN_SYSTEM_CONTACTS_BUTTON)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
    }

    @Test
    fun composeScreen_statusErrorWithoutSmsRoleExposesSetDefaultSmsAction() {
        var roleRequests = 0
        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState =
                        ComposeUiState(
                            isSmsRoleHeld = false,
                            statusMessage = "Set PrivateSMS as default SMS app to send.",
                            isStatusError = true,
                            lastFailedAction = null,
                        ),
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onRequestDefaultSmsRoleClick = { roleRequests += 1 },
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.STATUS_REQUEST_ROLE_BUTTON)
            .assertIsDisplayed()
            .performClick()
        assertEquals(1, roleRequests)
    }
}
