package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Color
import android.net.Uri
import android.provider.Telephony
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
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
class WaveAl3InboxReviewFixesTest {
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
    fun `LiveConversationViewModel resolves IncomingSms simSlot from availableSims instead of raw subId`() {
        val knownSimRecord =
            ThreadSmsRecord(
                providerId = 601L,
                threadId = 43L,
                address = "+919820100101",
                body = "Known subId mapped to SIM slot 2",
                timestampEpochMs = 1_764_920_045_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 17,
                isRead = true,
            )
        val unknownSimRecord =
            ThreadSmsRecord(
                providerId = 602L,
                threadId = 43L,
                address = "+919820100101",
                body = "Unknown subId falls back to slot 0",
                timestampEpochMs = 1_764_920_055_000L,
                smsType = Telephony.Sms.MESSAGE_TYPE_INBOX,
                subId = 99,
                isRead = true,
            )
        val vm = buildViewModelWithSim17(listOf(knownSimRecord, unknownSimRecord))

        vm.bindConversation(senderAddress = "+919820100101", threadId = 43L)
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.messages.size == 2
        }

        val byId =
            vm.uiState.value.messages
                .associateBy { it.sms.messageId }
        assertEquals(2, byId.getValue(knownSimRecord.stableMessageId).sms.simSlot)
        assertEquals(17, vm.uiState.value.messageSubIdByMessageId[knownSimRecord.stableMessageId])
        assertEquals(0, byId.getValue(unknownSimRecord.stableMessageId).sms.simSlot)
    }

    @Test
    fun `MmsPhotoViewerDialog allows single-finger swipe paging at 1x zoom and double-tap zoom on adjacent page`() {
        val firstFile = writeTestPngFile("pager_first.png", Color.RED)
        val secondFile = writeTestPngFile("pager_second.png", Color.BLUE)
        try {
            val parts =
                listOf(
                    ThreadMmsPart(
                        partId = 11L,
                        contentType = "image/png",
                        partUri = Uri.fromFile(firstFile),
                        filename = "first.png",
                    ),
                    ThreadMmsPart(
                        partId = 12L,
                        contentType = "image/png",
                        partUri = Uri.fromFile(secondFile),
                        filename = "second.png",
                    ),
                )
            composeRule.setContent {
                MySmsTheme {
                    MmsPhotoViewerDialog(parts = parts, initialIndex = 0, onDismiss = {}, onShareClick = {})
                }
            }

            waitForZoomControls()
            composeRule.onNodeWithText("1 / 2").assertIsDisplayed()
            composeRule.onNodeWithText("100%").assertIsDisplayed()

            composeRule.onNodeWithTag("mms_photo_viewer_image").performTouchInput { swipeLeft() }
            waitForText("2 / 2")

            waitForZoomControls()
            composeRule.onNodeWithTag("mms_photo_viewer_image").performTouchInput { doubleClick() }
            waitForText("250%")
        } finally {
            firstFile.delete()
            secondFile.delete()
        }
    }

    private fun buildViewModelWithSim17(records: List<ThreadSmsRecord>): LiveConversationViewModel {
        val activeSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = true

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(
                            subscriptionId = 17,
                            simSlotIndex = 1,
                            displayName = "Airtel",
                            carrierName = "Airtel",
                            isDefaultSms = true,
                        ),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 17
            }
        return LiveConversationViewModel(
            scopedInboxRepository = repository,
            telephonyThreadRepository = FakeInMemoryTelephonyThreadRepository(records, resolvedThreadId = 43L),
            outboundSmsCustodyHandler = createNoOpOutboundSmsCustodyHandler(context),
            activeSimProvider = activeSimProvider,
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun waitForZoomControls() {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule
                .onAllNodesWithTag("mms_photo_viewer_zoom_controls")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun waitForText(text: String) {
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithText(text).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    private fun writeTestPngFile(
        name: String,
        color: Int,
    ): File {
        val file = File(context.cacheDir, name)
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(color)
        FileOutputStream(file).use { out ->
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        bitmap.recycle()
        return file
    }
}
