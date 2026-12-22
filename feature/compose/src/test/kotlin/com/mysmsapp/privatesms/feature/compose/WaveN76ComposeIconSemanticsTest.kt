package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveN76ComposeIconSemanticsTest {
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
    fun composeAttachControlButton_marksAttachIconDecorativeBesideVisibleLabel() {
        composeRule.setContent {
            MySmsTheme {
                ComposeAttachControlButton(
                    enabled = true,
                    attachMenuExpanded = false,
                    onExpandChange = {},
                    onAttachClick = {},
                    onAttachVisualMediaClick = null,
                    onAttachContactClick = null,
                    onAttachDocumentClick = null,
                )
            }
        }
        composeRule.waitForIdle()

        val buttonNode =
            composeRule
                .onNodeWithTag(ComposeTestTags.ATTACH_BUTTON, useUnmergedTree = true)
                .assertIsDisplayed()
                .fetchSemanticsNode()

        val childDescriptions =
            buttonNode
                .collectDescendants()
                .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                .flatten()
        assertTrue(
            "Attach button icon must be decorative beside visible text, got: $childDescriptions",
            childDescriptions.isEmpty(),
        )
    }

    @Test
    fun contactSuggestionRow_withLoadedPhotoAvatar_doesNotDuplicateDisplayNameDescription() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val photoFile = File(context.cacheDir, "contact_avatar_a11y_test.png")
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLUE) }
        FileOutputStream(photoFile).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()

        try {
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
                                            photoThumbnailUri = Uri.fromFile(photoFile).toString(),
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

            composeRule.waitUntil(timeoutMillis = 5_000L) {
                composeRule.onAllNodesWithText("AS", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
            }

            val rowNode =
                composeRule
                    .onNodeWithTag(ComposeTestTags.contactSuggestionRow(0), useUnmergedTree = true)
                    .assertIsDisplayed()
                    .fetchSemanticsNode()

            val childDescriptions =
                rowNode
                    .collectDescendants()
                    .mapNotNull { it.config.getOrNull(SemanticsProperties.ContentDescription) }
                    .flatten()
            assertTrue(
                "Contact photo Image must have contentDescription = null beside displayName text, got: $childDescriptions",
                childDescriptions.isEmpty(),
            )
        } finally {
            photoFile.delete()
        }
    }

    private fun SemanticsNode.collectDescendants(): List<SemanticsNode> =
        children.flatMap { child -> listOf(child) + child.collectDescendants() }
}
