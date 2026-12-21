package com.mysmsapp.privatesms.feature.compose

import android.os.Build
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN75ComposeScheduledMmsTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun canScheduleIsTrueForAttachmentOnlySubjectOnlyAndGroupMmsDrafts() {
        val attachmentOnly =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551234567",
                body = "",
                pendingAttachments =
                    listOf(DraftMmsAttachment("content://test/img1", "image/jpeg", "img1.jpg", 1024L)),
            )
        assertTrue(attachmentOnly.canSchedule)
        assertTrue(attachmentOnly.isMmsMode)

        val subjectOnly =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551234567",
                body = "",
                subject = "Quarterly Update",
            )
        assertTrue(subjectOnly.canSchedule)
        assertTrue(subjectOnly.isMmsMode)

        val groupMms =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551111111, +15552222222",
                body = "See you all soon",
                multiRecipientSendMode = MultiRecipientSendMode.GROUP_MMS,
            )
        assertTrue(groupMms.canSchedule)
        assertTrue(groupMms.isMmsMode)

        val emptyDraft =
            ComposeUiState(
                isSmsRoleHeld = true,
                recipients = "+15551234567",
                body = "",
            )
        assertFalse(emptyDraft.canSchedule)
    }

    @Test
    fun scheduleAttachmentsAndSubjectNotesReflectSupportedMmsScheduling() {
        composeRule.setContent {
            MySmsTheme {
                ComposeScheduleAttachmentsNote()
                ComposeScheduleSubjectNote()
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_ATTACHMENTS_NOTE)
            .assertIsDisplayed()
            .assertTextContains("encrypted", substring = true, ignoreCase = true)

        composeRule
            .onNodeWithTag(ComposeTestTags.SCHEDULE_SUBJECT_NOTE)
            .assertIsDisplayed()
            .assertTextContains("MMS", substring = true, ignoreCase = true)
    }
}
