package com.mysmsapp.privatesms.feature.compose

import android.app.PendingIntent
import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.provider.Telephony
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.model.InboxSortingState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class ComposeScreenDualSimAndSegmentsTest {

    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var smsProvider: RecordingSmsProvider

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        smsProvider = Robolectric.setupContentProvider(RecordingSmsProvider::class.java, "sms")
    }

    @Test
    fun `ComposeScreen displays 2 UCS-2 segments for 75-char Hindi draft and sends on selected SIM 2`() {
        val dispatchedSubIds = ArrayList<Int>()
        val gateway = object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) {
                dispatchedSubIds += subId
            }

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }
        val noOpNotifications = object : SmsNotificationDispatcher {
            override fun ensureChannelsRegistered() = Unit
            override fun notifyIncomingSms(
                messageUri: Uri?,
                sender: String,
                body: String,
                subId: Int,
                threadId: Long?,
            ) = Unit
            override fun notifyIncomingMms(
                mmsUri: Uri?,
                sender: String?,
                subject: String?,
                retryableDownloadPending: Boolean,
                subId: Int,
                threadId: Long?,
            ) = Unit
            override fun notifyFailedMessage(messageUri: Uri?, recipient: String) = Unit
        }
        val noOpSorter = object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))
            override fun syncAuthorizationState() = Unit
            override fun startInitialSortIfAuthorized() = Unit
        }
        val simProvider = object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = true
            override fun getActiveSims(): List<ActiveSimSlot> = listOf(
                ActiveSimSlot(subscriptionId = 1, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel", isDefaultSms = true),
                ActiveSimSlot(subscriptionId = 2, simSlotIndex = 1, carrierName = "Jio", displayName = "Jio", isDefaultSms = false),
            )
            override fun getDefaultSmsSubscriptionId(): Int = 1
        }
        val roleController = object : SmsRoleController {
            override val packageName: String = context.packageName
            override val sdkInt: Int = 34
            override fun isSmsRoleAvailable(): Boolean = true
            override fun isSmsRoleHeld(): Boolean = true
            override fun isNotificationsPermissionGranted(): Boolean = true
            override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent()
            override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent()
        }

        val hindi75 = "नमस्ते आरव, मीटिंग 3 बजे शुरू होगी। कृपया समय पर जुड़ें और सभी नोट्स लाएं।!"
        assertEquals(75, hindi75.length)

        val outboundHandler = OutboundSmsCustodyHandler(
            context = context,
            smsTransportGateway = gateway,
            notificationDispatcher = noOpNotifications,
            backgroundInboxSorter = noOpSorter,
        )
        val viewModel = ComposeViewModel(
            savedStateHandle = SavedStateHandle(
                mapOf(
                    ComposeDestination.ARG_RECIPIENTS to "+919820144120",
                    ComposeDestination.ARG_BODY to hindi75,
                ),
            ),
            smsRoleController = roleController,
            outboundSmsCustodyHandler = outboundHandler,
            activeSimProvider = simProvider,
            ioDispatcher = Dispatchers.Unconfined,
        )

        // Guardrail: external draft must never auto-send without explicit tap
        assertTrue(dispatchedSubIds.isEmpty())

        composeRule.setContent {
            MySmsTheme {
                ComposeRoute(
                    viewModel = viewModel,
                    onBackClick = {},
                    onMessageSent = {},
                )
            }
        }
        composeRule.waitForIdle()

        // 75-char Hindi string displays 2 SMS segments (UCS-2) instead of 1
        composeRule.onNodeWithText("75 chars · 2 SMS (UCS-2)").assertIsDisplayed()

        // Select SIM 2 · Jio via the SIM chip dropdown
        composeRule.onNodeWithTag(ComposeTestTags.SIM_CHIP).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("SIM 2 · Jio").performClick()
        composeRule.waitForIdle()

        // Tap Send -> passes subscriptionId = 2 and records Telephony.Sms.SUBSCRIPTION_ID = 2
        composeRule.onNodeWithTag(ComposeTestTags.SEND_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(listOf(2), dispatchedSubIds)
        assertEquals(1, smsProvider.insertedRows.size)
        val row = smsProvider.insertedRows.single()
        assertEquals(2, row.getAsInteger(Telephony.Sms.SUBSCRIPTION_ID).toInt())
        assertEquals(Telephony.Sms.MESSAGE_TYPE_OUTBOX, row.getAsInteger(Telephony.Sms.TYPE).toInt())
    }

    class RecordingSmsProvider : ContentProvider() {
        private var nextId = 1L
        val insertedRows = ArrayList<ContentValues>()

        override fun onCreate(): Boolean = true
        override fun insert(uri: Uri, values: ContentValues?): Uri {
            val id = nextId++
            val row = ContentValues(values ?: ContentValues()).apply {
                put(Telephony.Sms._ID, id)
            }
            insertedRows += row
            return ContentUris.withAppendedId(uri, id)
        }

        override fun query(
            uri: Uri,
            projection: Array<out String>?,
            selection: String?,
            selectionArgs: Array<out String>?,
            sortOrder: String?,
        ): Cursor = MatrixCursor(projection ?: arrayOf(Telephony.Sms._ID))

        override fun getType(uri: Uri): String? = null
        override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
        override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
    }
}
