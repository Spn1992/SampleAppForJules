package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CUSTOM_FOLDER_OPTION_ICON_TAG
import com.mysmsapp.privatesms.core.designsystem.component.CustomFolderPresentation
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class InboxMoveToCustomFolderStyleTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description?) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                shadowOf(context.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun moveToBottomSheet_rendersStyledAndFallbackCustomFolderChipsAndConfirmsMove() {
        var confirmedCategory: SmsCategory? = null
        var confirmedFolder: String? = null

        composeRule.setContent {
            MySmsTheme {
                InboxMoveToBottomSheet(
                    targetThreads = listOf(sampleThread()),
                    customFolderOptions =
                        listOf(
                            CustomFolderPresentation("Receipts", iconKey = "receipt", accentColorKey = "green"),
                            CustomFolderPresentation("Travel", iconKey = null, accentColorKey = "blue"),
                            CustomFolderPresentation("Legacy", iconKey = "bad_icon", accentColorKey = "bad_color"),
                        ),
                    onDismiss = {},
                    onConfirmMove = { _, _ -> },
                    onConfirmMoveToCustomFolder = { category, _: RuleScope, folder ->
                        confirmedCategory = category
                        confirmedFolder = folder
                    },
                )
            }
        }

        val receiptsNode =
            composeRule.onNodeWithTag(InboxTestTags.moveToCustomFolderOption("Receipts"), useUnmergedTree = true)
        receiptsNode
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton))
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .performClick()
        receiptsNode.assertIsSelected()
        val receiptsBounds = receiptsNode.getUnclippedBoundsInRoot()
        assertTrue((receiptsBounds.bottom - receiptsBounds.top) >= 48.dp)

        composeRule
            .onNodeWithTag(InboxTestTags.moveToCustomFolderOption("Travel"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))

        composeRule
            .onNodeWithTag(InboxTestTags.moveToCustomFolderOption("Legacy"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ICON_TAG)))
            .assert(!hasAnyDescendant(hasTestTag(CUSTOM_FOLDER_OPTION_ACCENT_DOT_TAG)))

        composeRule.onNodeWithTag(InboxTestTags.MOVE_TO_CONFIRM_BUTTON).performClick()
        assertEquals(SmsCategory.CUSTOM_FOLDER, confirmedCategory)
        assertEquals("Receipts", confirmedFolder)
    }

    private fun sampleThread(): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = "thread_1",
            threadId = 1L,
            senderAddress = "BILLER",
            displayTitle = "Utility Co",
            avatarInitials = "UC",
            snippet = "Monthly statement ready",
            timestampEpochMs = 1_770_000_000_000L,
            formattedTimestamp = "10:00 AM",
            category = SmsCategory.TRANSACTIONS,
            unreadCount = 0,
            isMms = false,
        )
}
