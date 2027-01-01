package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.ThreadDraftTarget
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachmentStore
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftAttachmentCodec
import com.mysmsapp.privatesms.core.telephony.mms.codec.MmsAttachmentInput
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class InboxDiscardDraftTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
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
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `overflow menu shows Discard draft only for draft threads and respects cancel and confirm`() {
        val draftThread = sampleThread(id = 701L, title = "Priya", draft = "See you at 6")
        val normalThread = sampleThread(id = 702L, title = "Bank Alert", draft = null)
        val discardedCalls = mutableListOf<List<String>>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    onOpenSettingsClick = {},
                    threads = listOf(draftThread, normalThread),
                    onDiscardDraftThreads = { targets -> discardedCalls += targets.map { it.threadKey } },
                )
            }
        }
        composeRule.waitForIdle()

        // Non-draft thread overflow menu must not show Discard draft
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:702")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:702", "discard_draft")).assertDoesNotExist()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:702", "pin")).performClick()
        composeRule.waitForIdle()

        // Draft thread overflow menu shows Discard draft -> cancel does not invoke callback
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:701")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:701", "discard_draft")).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.DISCARD_DRAFT_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.DISCARD_DRAFT_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertTrue(discardedCalls.isEmpty())

        // Confirm invokes callback with draft thread
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowMenu("thread:701")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadOverflowAction("thread:701", "discard_draft")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.DISCARD_DRAFT_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf("thread:701")), discardedCalls)
    }

    @Test
    fun `selection bar shows Discard draft only when selection includes a draft and targets only draft threads`() {
        val draftThread = sampleThread(id = 703L, title = "Asha", draft = "Pending note")
        val normalThread = sampleThread(id = 704L, title = "Vikram", draft = null)
        val discardedCalls = mutableListOf<List<String>>()

        composeRule.setContent {
            MySmsTheme {
                InboxHomeScreen(
                    appName = "MySMSApp",
                    isSmsRoleHeld = true,
                    sortingState = InboxSortingState.UpToDate(2),
                    onOpenSettingsClick = {},
                    threads = listOf(draftThread, normalThread),
                    onDiscardDraftThreads = { targets -> discardedCalls += targets.map { it.threadKey } },
                )
            }
        }
        composeRule.waitForIdle()

        // Selecting only non-draft thread hides selection Discard draft item in More overflow
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:704")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_DISCARD_DRAFT_BUTTON).assertDoesNotExist()
        // Exit selection mode via back press, then select both non-draft + draft thread -> Discard draft appears
        composeRule.activityRule.scenario.onActivity { activity ->
            activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:704")).performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.threadRow("thread:703")).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_MORE_BUTTON).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_DISCARD_DRAFT_BUTTON).assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(InboxTestTags.DISCARD_DRAFT_CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(InboxTestTags.DISCARD_DRAFT_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(listOf("thread:703")), discardedCalls)
        composeRule.onNodeWithTag(InboxTestTags.SELECTION_TOP_BAR).assertDoesNotExist()
    }

    @Test
    @Suppress("LongMethod")
    fun `discardInboxThreadDrafts clears provider drafts, metadata keys, and staged tink files while isolating sibling threads`() =
        withInMemoryDb { db ->
            val context = ApplicationProvider.getApplicationContext<Context>()
            val crypto = TinkStreamingAttachmentCrypto(context.filesDir, EphemeralAesGcmKeyWrapper())
            val attachmentStore = DraftMmsAttachmentStore(context = context, attachmentCrypto = crypto)
            try {
                val stagedAttachment =
                    attachmentStore.stageAttachmentInput(
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = "jpeg-bytes".toByteArray(),
                            filename = "photo.jpg",
                        ),
                    )
                val siblingAttachment =
                    attachmentStore.stageAttachmentInput(
                        MmsAttachmentInput(
                            contentType = "image/jpeg",
                            bytes = "keep-bytes".toByteArray(),
                            filename = "keep.jpg",
                        ),
                    )
                assertNotNull(stagedAttachment)
                assertNotNull(siblingAttachment)
                assertTrue(attachmentStore.isStagedTokenReadable(stagedAttachment!!.uri))
                assertTrue(attachmentStore.isStagedTokenReadable(siblingAttachment!!.uri))

                val now = 1_765_500_000_000L
                val targetThread =
                    sampleThread(id = 801L, sender = "+91 98201-44801", draft = "Unsent text")

                val serializedTargetAttachments = MmsDraftAttachmentCodec.encodeAttachments(listOf(stagedAttachment))
                val serializedSiblingAttachments = MmsDraftAttachmentCodec.encodeAttachments(listOf(siblingAttachment))

                db.appMetadataDao().upsertAll(
                    listOf(
                        AppMetadataEntity("reply_draft:thread:801", "Unsent text", now, now),
                        AppMetadataEntity("reply_draft_subject:thread:801", "Subject", now, now),
                        AppMetadataEntity("reply_draft_attachments:thread:801", serializedTargetAttachments, now, now),
                        AppMetadataEntity("reply_draft:addr:+91 98201-44801", "Raw addr draft", now, now),
                        AppMetadataEntity("reply_draft:addr:+919820144801", "Normalized addr draft", now, now),
                        AppMetadataEntity("reply_draft:thread:802", "Sibling draft", now, now),
                        AppMetadataEntity("reply_draft_attachments:thread:802", serializedSiblingAttachments, now, now),
                    ),
                )

                val providerBatches = mutableListOf<List<ThreadDraftTarget>>()
                val result =
                    discardInboxThreadDrafts(
                        threads = listOf(targetThread),
                        appMetadataDao = db.appMetadataDao(),
                        draftMmsAttachmentStore = attachmentStore,
                        appPackageName = context.packageName,
                        isSmsRoleHeld = true,
                        providerDraftThreadKeys = setOf("thread:801"),
                        clearProviderDrafts = { targets ->
                            providerBatches += targets
                            targets.size
                        },
                    )

                assertEquals(listOf(listOf(ThreadDraftTarget(801L, "+91 98201-44801"))), providerBatches)
                assertEquals(1, result.clearedProviderDraftRows)
                assertEquals(5, result.clearedMetadataKeys)
                assertEquals(1, result.deletedStagedAttachments)
                assertFalse(result.hasRemainingProviderDrafts)

                // All target keys deleted
                assertNull(db.appMetadataDao().getByKey("reply_draft:thread:801"))
                assertNull(db.appMetadataDao().getByKey("reply_draft_subject:thread:801"))
                assertNull(db.appMetadataDao().getByKey("reply_draft_attachments:thread:801"))
                assertNull(db.appMetadataDao().getByKey("reply_draft:addr:+91 98201-44801"))
                assertNull(db.appMetadataDao().getByKey("reply_draft:addr:+919820144801"))
                // Target staged .tink file deleted
                assertFalse(attachmentStore.isStagedTokenReadable(stagedAttachment.uri))

                // Sibling thread draft metadata & staged file untouched
                assertEquals("Sibling draft", db.appMetadataDao().getByKey("reply_draft:thread:802")?.metadataValue)
                assertTrue(attachmentStore.isStagedTokenReadable(siblingAttachment.uri))
            } finally {
                attachmentStore.clearAllStagedAttachments()
            }
        }

    @Test
    fun `discardInboxThreadDrafts without SMS role cleans fallback metadata and flags remaining provider draft accurately`() =
        withInMemoryDb { db ->
            val now = 1_765_500_000_000L
            val fallbackOnlyThread = sampleThread(id = -1L, sender = " +91 98201-44900 ", draft = "Fallback draft")
            val providerOnlyThread = sampleThread(id = 901L, sender = "+919820144901", draft = "System SMS draft")

            db.appMetadataDao().upsertAll(
                listOf(
                    AppMetadataEntity("reply_draft:addr:+91 98201-44900", "Fallback draft", now, now),
                    AppMetadataEntity("reply_draft:addr:+919820144900", "Fallback draft", now, now),
                ),
            )

            // Case 1: Fallback-only draft without SMS role -> cleaned without prompting for SMS role or calling provider
            var providerClearInvocations = 0
            val fallbackResult =
                discardInboxThreadDrafts(
                    threads = listOf(fallbackOnlyThread),
                    appMetadataDao = db.appMetadataDao(),
                    draftMmsAttachmentStore = null,
                    appPackageName = null,
                    isSmsRoleHeld = false,
                    providerDraftThreadKeys = emptySet(),
                    clearProviderDrafts = {
                        providerClearInvocations++
                        0
                    },
                )
            assertEquals(0, providerClearInvocations)
            assertFalse(fallbackResult.hasRemainingProviderDrafts)
            assertNull(db.appMetadataDao().getByKey("reply_draft:addr:+91 98201-44900"))
            assertNull(db.appMetadataDao().getByKey("reply_draft:addr:+919820144900"))

            // Case 2: System provider draft without SMS role -> skips provider delete & flags hasRemainingProviderDrafts = true
            val providerResult =
                discardInboxThreadDrafts(
                    threads = listOf(providerOnlyThread),
                    appMetadataDao = db.appMetadataDao(),
                    draftMmsAttachmentStore = null,
                    appPackageName = null,
                    isSmsRoleHeld = false,
                    providerDraftThreadKeys = setOf(providerOnlyThread.threadKey),
                    clearProviderDrafts = {
                        providerClearInvocations++
                        0
                    },
                )
            assertEquals(0, providerClearInvocations)
            assertTrue(providerResult.hasRemainingProviderDrafts)
        }

    @Test
    fun `discardInboxThreadDrafts batches provider clearDrafts filtered to providerDraftThreadKeys`() =
        withInMemoryDb { db ->
            val threadA = sampleThread(id = 951L, sender = "+919820144951", draft = "Provider draft A")
            val threadB = sampleThread(id = 952L, sender = "+919820144952", draft = "Room-only draft B")
            val threadC = sampleThread(id = 953L, sender = "+919820144953", draft = "Provider draft C")
            val providerBatches = mutableListOf<List<ThreadDraftTarget>>()

            val result =
                discardInboxThreadDrafts(
                    threads = listOf(threadA, threadB, threadC),
                    appMetadataDao = db.appMetadataDao(),
                    draftMmsAttachmentStore = null,
                    appPackageName = null,
                    isSmsRoleHeld = true,
                    providerDraftThreadKeys = setOf(threadA.threadKey, threadC.threadKey),
                    clearProviderDrafts = { targets ->
                        providerBatches += targets
                        targets.size
                    },
                )

            assertEquals(1, providerBatches.size)
            assertEquals(
                listOf(
                    ThreadDraftTarget(951L, "+919820144951"),
                    ThreadDraftTarget(953L, "+919820144953"),
                ),
                providerBatches.single(),
            )
            assertEquals(2, result.clearedProviderDraftRows)
            assertEquals(3, result.discardedThreadCount)
            assertFalse(result.hasRemainingProviderDrafts)
        }

    private fun withInMemoryDb(block: suspend (PrivateSmsDatabase) -> Unit) =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                block(db)
            } finally {
                db.close()
            }
        }

    private fun sampleThread(
        id: Long,
        title: String = "Contact $id",
        sender: String = "+9198201${id.toString().padStart(5, '0')}",
        draft: String? = null,
    ): InboxThreadSummary =
        InboxThreadSummary(
            threadKey = if (id > 0L) "thread:$id" else "addr:${sender.trim()}",
            threadId = id,
            senderAddress = sender,
            displayTitle = title,
            avatarInitials = title.take(1),
            snippet = "Latest received message",
            timestampEpochMs = 1_765_500_000_000L,
            formattedTimestamp = "2m",
            unreadCount = 0,
            isMms = false,
            category = SmsCategory.PERSONAL,
            hasDraft = draft != null,
            draftPreview = draft,
        )
}
