package com.mysmsapp.privatesms.feature.inbox

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class WaveAl3InboxHardeningTest {
    @get:Rule(order = 0)
    val registerComposeActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase
    private lateinit var repository: ScopedInboxRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        repository = ScopedInboxRepository(database = db, ioDispatcher = Dispatchers.Unconfined)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `LiveConversationViewModel resolves IncomingSms simSlot to 1-based slot number instead of raw subId`() {
        val records =
            listOf(
                sampleInboundRecord(providerId = 601L, body = "Message on SIM 2 (subId 42)", subId = 42),
                sampleInboundRecord(providerId = 602L, body = "Message with unknown subId 99", subId = 99),
                sampleInboundRecord(providerId = 603L, body = "Message with invalid subId", subId = -1),
            )
        val vm =
            LiveConversationViewModel(
                scopedInboxRepository = repository,
                telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(records, resolvedThreadId = 77L),
                outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
                activeSimProvider = dualSimProvider(),
                ioDispatcher = Dispatchers.Unconfined,
                draftSaveDebounceMs = 0L,
            )

        vm.bindConversation(senderAddress = "+919820100101", threadId = 77L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.messages.size == 3
        }

        val slotById =
            vm.uiState.value.messages
                .associate { it.sms.messageId to it.sms.simSlot }
        assertEquals(2, slotById["sms:601"])
        assertEquals(0, slotById["sms:602"])
        assertEquals(0, slotById["sms:603"])
    }

    @Test
    fun `MmsPhotoViewerDialog allows single-finger swipe paging at 1x zoom and double-tap zoom on adjacent page`() {
        val parts =
            listOf(
                ThreadMmsPart(
                    partId = 101L,
                    contentType = "image/png",
                    partUri = Uri.fromFile(createTempPngFile("pager_photo_1.png")),
                    filename = "one.png",
                ),
                ThreadMmsPart(
                    partId = 102L,
                    contentType = "image/png",
                    partUri = Uri.fromFile(createTempPngFile("pager_photo_2.png")),
                    filename = "two.png",
                ),
            )

        composeRule.setContent {
            MySmsTheme {
                MmsPhotoViewerDialog(parts = parts, initialIndex = 0, onDismiss = {}, onShareClick = {})
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mms_photo_viewer_image").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("1 / 2").assertIsDisplayed()

        composeRule.onNodeWithTag("mms_photo_viewer_image").performTouchInput { swipeLeft() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodes(hasText("2 / 2")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("2 / 2").assertIsDisplayed()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("mms_photo_viewer_zoom_level").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("100%").assertIsDisplayed()

        composeRule.onNodeWithTag("mms_photo_viewer_image").performTouchInput { doubleClick() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodes(hasText("250%")).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText("250%").assertIsDisplayed()
    }

    @Test
    fun `ConversationMoveRuleScreen gates local contact vCard picker on READ_CONTACTS and degrades cleanly when denied`() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)

        val launchedContracts = mutableListOf<String>()
        var grantPermissionResult = false
        val registryOwner =
            fakeActivityResultRegistryOwner(
                onLaunchContract = { contractName -> launchedContracts += contractName },
                shouldGrantPermission = { grantPermissionResult },
            )
        val feedbackMessages = mutableListOf<String>()

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides registryOwner) {
                MySmsTheme {
                    ConversationMoveRuleScreen(
                        state = sampleUiState(listOf(evaluatedMessage("sms:1", "+919820100101", "Hello"))),
                        onAddAttachments = {},
                        onShowActionFeedback = { feedbackMessages += it },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("RequestPermission"), launchedContracts)
        assertEquals(listOf(context.getString(R.string.inbox_attach_contact_permission_denied)), feedbackMessages)

        launchedContracts.clear()
        grantPermissionResult = true
        composeRule.onNodeWithTag("conversation_attach_button").performClick()
        composeRule.onNodeWithTag("conversation_attach_menu_contact").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("RequestPermission", "PickContact"), launchedContracts)
    }

    @Test
    fun `ConversationMoveRuleScreen re-scrolls on repeated Show in chat jumps to the same message`() {
        val messages = buildLongJumpTestMessages()
        val galleryContent = buildSingleLinkGalleryContent(messageId = "sms:1")
        var galleryOpen by mutableStateOf(true)
        var highlightedId by mutableStateOf<String?>(null)

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(640.dp)) {
                    ConversationMoveRuleScreen(
                        state =
                            sampleUiState(messages).copy(
                                isThreadGalleryOpen = galleryOpen,
                                threadGalleryContent = galleryContent,
                                highlightedMessageId = highlightedId,
                            ),
                        onCloseThreadGallery = { galleryOpen = false },
                        onJumpToMessageFromGallery = { targetId ->
                            galleryOpen = false
                            highlightedId = targetId
                        },
                    )
                }
            }
        }

        jumpToFirstGalleryLink()
        composeRule.onNodeWithText("Oldest target link", substring = true).assertIsDisplayed()

        repeat(6) {
            composeRule
                .onAllNodes(hasText("Filler message", substring = true))
                .onFirst()
                .performTouchInput { swipeUp() }
            composeRule.waitForIdle()
        }
        composeRule.onAllNodes(hasText("Oldest target link", substring = true)).assertCountEquals(0)

        galleryOpen = true
        composeRule.waitForIdle()
        jumpToFirstGalleryLink()
        composeRule.onNodeWithText("Oldest target link", substring = true).assertIsDisplayed()
    }

    private fun jumpToFirstGalleryLink() {
        composeRule.onNodeWithTag("thread_gallery_tab_links").performClick()
        composeRule.onNodeWithTag("thread_gallery_link_show_in_chat_0").performClick()
        composeRule.waitForIdle()
    }

    private fun buildLongJumpTestMessages(): List<EvaluatedSmsMessage> =
        (1..30).map { index ->
            val body =
                if (index == 1) {
                    "Oldest target link https://example.com/repeat-jump"
                } else {
                    "Filler message #$index in long conversation"
                }
            evaluatedMessage(id = "sms:$index", sender = "+919820100101", body = body)
        }

    private fun buildSingleLinkGalleryContent(messageId: String): ThreadGalleryContent =
        ThreadGalleryContent(
            links =
                listOf(
                    ThreadGalleryLinkItem(
                        messageId = messageId,
                        rawUrl = "https://example.com/repeat-jump",
                        normalizedUrl = "https://example.com/repeat-jump",
                        displayUrl = "example.com/repeat-jump",
                        timestampEpochMs = 1_764_920_045_000L,
                        isOtpMessage = false,
                        requiresConfirmation = false,
                    ),
                ),
        )

    private fun fakeActivityResultRegistryOwner(
        onLaunchContract: (String) -> Unit,
        shouldGrantPermission: () -> Boolean,
    ): ActivityResultRegistryOwner {
        val registry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    onLaunchContract(contract::class.java.simpleName)
                    when (contract) {
                        is ActivityResultContracts.RequestPermission -> {
                            @Suppress("UNCHECKED_CAST")
                            dispatchResult(requestCode, shouldGrantPermission() as O)
                        }

                        is ActivityResultContracts.PickContact -> {
                            @Suppress("UNCHECKED_CAST")
                            dispatchResult(requestCode, null as O)
                        }
                    }
                }
            }
        return object : ActivityResultRegistryOwner {
            override val activityResultRegistry: ActivityResultRegistry = registry
        }
    }

    private fun sampleInboundRecord(
        providerId: Long,
        body: String,
        subId: Int,
    ): ThreadSmsRecord =
        ThreadSmsRecord(
            providerId = providerId,
            threadId = 77L,
            address = "+919820100101",
            body = body,
            timestampEpochMs = 1_764_920_000_000L + providerId * 1_000L,
            smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
            subId = subId,
            isRead = true,
        )

    private fun dualSimProvider(): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true

            override fun getActiveSims(): List<ActiveSimSlot> =
                listOf(
                    ActiveSimSlot(
                        subscriptionId = 17,
                        simSlotIndex = 0,
                        displayName = "Jio",
                        carrierName = "Jio",
                        isDefaultSms = true,
                    ),
                    ActiveSimSlot(
                        subscriptionId = 42,
                        simSlotIndex = 1,
                        displayName = "Airtel",
                        carrierName = "Airtel",
                        isDefaultSms = false,
                    ),
                )

            override fun getDefaultSmsSubscriptionId(): Int = 17
        }

    private fun createTempPngFile(name: String): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }

    private fun sampleUiState(messages: List<EvaluatedSmsMessage>): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("+919820100101"),
            messages = messages,
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            contactDisplayName = "Aarav",
        )

    private fun evaluatedMessage(
        id: String,
        sender: String,
        body: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse(sender)
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = sender,
                    body = body,
                    timestampEpochMs = 1_764_920_045_000L,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader = header,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "test-rule",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Test",
                            traiPriorWeight = 0.0,
                            winningRuleId = "test-rule",
                            winningSignalSummary = "Test",
                            compactCardSummary = "Test",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
