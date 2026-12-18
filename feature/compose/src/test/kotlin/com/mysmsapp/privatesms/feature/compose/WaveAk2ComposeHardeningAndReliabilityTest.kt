package com.mysmsapp.privatesms.feature.compose

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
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
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAk2ComposeHardeningAndReliabilityTest {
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
    fun attachmentUriValidator_blocksInternalSystemFileAndTraversalUris() {
        assertFalse(ComposeAttachmentValidator.isAllowedAttachmentUri("file:///data/data/secret.txt"))
        assertFalse(ComposeAttachmentValidator.isAllowedAttachmentUri("content://sms/1"))
        assertFalse(ComposeAttachmentValidator.isAllowedAttachmentUri("content://mms/part/1"))
        assertFalse(ComposeAttachmentValidator.isAllowedAttachmentUri("content://com.android.contacts/contacts/1"))
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://com.mysmsapp.privatesms.fileprovider/cache/a.jpg",
            ),
        )
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://media/external/../internal/secret.jpg",
            ),
        )
        assertFalse(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://user@media/external/images/media/42",
            ),
        )

        assertTrue(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://media/external/images/media/42",
            ),
        )
        assertTrue(
            ComposeAttachmentValidator.isAllowedAttachmentUri(
                "content://shared/photo.jpg",
            ),
        )
    }

    @Test
    fun recipientValidator_rejectsFreeTextNamesAndAcceptsPhoneNumbers() {
        val invalidResult = ComposeRecipientValidator.validate(listOf("John Doe"))
        assertTrue(invalidResult is RecipientValidationResult.Invalid)

        val validResult = ComposeRecipientValidator.validate(listOf("+919876543210", "56767"))
        assertEquals(RecipientValidationResult.Valid, validResult)
    }

    @Test
    fun draftStorage_persistsRestoresAttachmentsAndDropsBlockedUrisOnDecode() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                val storage =
                    ComposeDraftStorage(
                        appMetadataDao = db.appMetadataDao(),
                        telephonyThreadRepository = null,
                        ioDispatcher = Dispatchers.Unconfined,
                    )
                val validAttachment =
                    DraftMmsAttachment(
                        uri = "content://media/external/images/media/77",
                        displayName = "receipt.jpg",
                        contentType = "image/jpeg",
                        sizeBytes = 12_345L,
                    )

                storage.persist(
                    recipients = "+919876543210",
                    parsedRecipients = listOf("+919876543210"),
                    body = "See attached receipt",
                    roleHeld = false,
                    attachments = listOf(validAttachment),
                )

                val restored = storage.restore()
                assertNotNull(restored)
                assertEquals(1, restored!!.attachments.size)
                assertEquals(validAttachment, restored.attachments.first())

                val mixedEncoded =
                    ComposeDraftStorage.encodeAttachments(
                        listOf(
                            validAttachment,
                            DraftMmsAttachment(
                                uri = "content://sms/99",
                                displayName = "leak.txt",
                                contentType = "text/plain",
                                sizeBytes = 100L,
                            ),
                        ),
                    )
                val decoded = ComposeDraftStorage.decodeAttachments(mixedEncoded)
                assertEquals(1, decoded.size)
                assertEquals(validAttachment.uri, decoded.first().uri)
            } finally {
                db.close()
            }
        }

    @Test
    fun draftStorage_persistPreservesCreatedAtEpochMillisAcrossUpdates() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = PrivateSmsDatabase.buildInMemoryForTest(context)
            try {
                var currentTime = 1_000L
                val dao = db.appMetadataDao()
                val storage =
                    ComposeDraftStorage(
                        appMetadataDao = dao,
                        telephonyThreadRepository = null,
                        ioDispatcher = Dispatchers.Unconfined,
                        nowEpochMillis = { currentTime },
                    )
                val firstAttachment = DraftMmsAttachment("content://media/external/images/media/1", "first.jpg", "image/jpeg", 1_024L)
                val secondAttachment = DraftMmsAttachment("content://media/external/images/media/2", "second.jpg", "image/jpeg", 2_048L)

                storage.persist("+919876543210", listOf("+919876543210"), "Initial draft", false, listOf(firstAttachment))
                currentTime = 5_000L
                storage.persist("+919876543211", listOf("+919876543211"), "Updated draft", false, listOf(secondAttachment))

                val expectedValues =
                    mapOf(
                        ComposeDraftStorage.KEY_RECIPIENTS to "+919876543211",
                        ComposeDraftStorage.KEY_BODY to "Updated draft",
                        ComposeDraftStorage.KEY_ATTACHMENTS to ComposeDraftStorage.encodeAttachments(listOf(secondAttachment)),
                    )
                expectedValues.forEach { (key, expectedValue) ->
                    val row = dao.getByKey(key)!!
                    assertEquals(expectedValue, row.metadataValue)
                    assertEquals(1_000L, row.createdAtEpochMillis)
                    assertEquals(5_000L, row.updatedAtEpochMillis)
                }
            } finally {
                db.close()
            }
        }

    @Test
    fun composeScreen_scheduledEditShowsReadOnlyNoteAndAttachmentsShowScheduleNote() {
        val uiState =
            ComposeUiState(
                recipients = "+919876543210",
                body = "Reminder",
                editingScheduleUuid = "sched-42",
                isSmsRoleHeld = true,
                pendingAttachments =
                    listOf(
                        DraftMmsAttachment(
                            uri = "content://shared/photo.jpg",
                            displayName = "photo.jpg",
                            contentType = "image/jpeg",
                            sizeBytes = 8_000L,
                        ),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULED_RECIPIENT_READONLY_NOTE).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.PICK_CONTACT_BUTTON).assertDoesNotExist()
        composeRule.onNodeWithTag(ComposeTestTags.SCHEDULE_ATTACHMENTS_NOTE).assertIsDisplayed()
    }

    @Test
    fun composeScreen_hiddenSignatureShowsReversibleShowAction() {
        var toggledValue: Boolean? = null
        val uiState =
            ComposeUiState(
                recipients = "+919876543210",
                body = "Hello",
                isSmsRoleHeld = true,
                isSignatureEnabled = false,
                globalSignature = "Sent from PrivateSMS",
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = uiState,
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onBackClick = {},
                    onToggleSignatureEnabled = { toggledValue = it },
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_HIDDEN_ROW).assertIsDisplayed()
        composeRule.onNodeWithTag(ComposeTestTags.SIGNATURE_SHOW_BUTTON).assertIsDisplayed().performClick()
        assertEquals(true, toggledValue)
    }
}
