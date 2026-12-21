package com.mysmsapp.privatesms.feature.inbox

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN75InboxScheduledMmsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun inlineScheduledMessageCardDisplaysMmsSubjectAttachmentCountAndGroupSummary() {
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-mms-1",
                bodyText = "See attached itinerary",
                scheduledForEpochMillis = System.currentTimeMillis() + 3_600_000L,
                simLabel = "SIM 1",
                isMms = true,
                mmsSubject = "Weekend Trip",
                attachmentCount = 2,
                groupRecipientCount = 3,
            )

        composeRule.setContent {
            MySmsTheme {
                InlineScheduledMessageCard(
                    scheduled = scheduled,
                    onEditClick = {},
                    onSendNowClick = {},
                    onCancelClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("inline_scheduled_subject_uuid-mms-1")
            .assertIsDisplayed()
            .assertTextContains("Weekend Trip", substring = true)

        composeRule
            .onNodeWithTag("inline_scheduled_mms_meta_uuid-mms-1")
            .assertIsDisplayed()
            .assertTextContains("3 recipients", substring = true)
            .assertTextContains("2 attachments", substring = true)

        composeRule
            .onNodeWithTag("inline_scheduled_body_uuid-mms-1")
            .assertIsDisplayed()
            .assertTextContains("See attached itinerary", substring = true)
    }

    @Test
    fun editScheduledMessageDialogAllowsBlankBodyWhenScheduledMmsHasAttachments() {
        var savedBody: String? = null
        val futureEpoch = System.currentTimeMillis() + 3_600_000L
        val scheduled =
            InlineScheduledMessageUiModel(
                scheduleUuid = "uuid-mms-2",
                bodyText = "",
                scheduledForEpochMillis = futureEpoch,
                isMms = true,
                attachmentCount = 1,
                groupRecipientCount = 1,
            )

        composeRule.setContent {
            MySmsTheme {
                EditScheduledMessageDialog(
                    scheduled = scheduled,
                    onConfirmEdit = { body, _ -> savedBody = body },
                    onDismiss = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("inline_scheduled_edit_save_btn")
            .assertIsDisplayed()
            .performClick()

        assertEquals("", savedBody)
    }
}
