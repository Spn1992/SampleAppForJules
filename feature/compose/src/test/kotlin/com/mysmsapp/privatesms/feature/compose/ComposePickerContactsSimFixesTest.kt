package com.mysmsapp.privatesms.feature.compose

import android.Manifest
import android.app.Application
import android.app.PendingIntent
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.telephony.SubscriptionManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.BoundedMessageQueryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryDao
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.ScheduleSendPreset
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowSubscriptionManager
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ComposePickerContactsSimFixesTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val app = ApplicationProvider.getApplicationContext<Context>()
                val info =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = app.packageName
                    }
                shadowOf(app.packageManager).addOrUpdateActivity(info)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var db: PrivateSmsDatabase

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun composeScreen_attachButtonOpensSharedAttachmentPickerMenuWithFallbackAnd48dpTargets() {
        var fallbackClicks = 0
        var mediaClicks = 0

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = ComposeUiState(),
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                    onAttachClick = { fallbackClicks++ },
                    onAttachVisualMediaClick = { mediaClicks++ },
                    onAttachDocumentClick = null,
                    onAttachContactClick = null,
                )
            }
        }

        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_BUTTON).performClick()
        composeRule
            .onNodeWithTag(ComposeTestTags.ATTACH_MENU_MEDIA)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onAllNodesWithTag(ComposeTestTags.ATTACH_MENU_CONTACT).assertCountEquals(0)
        composeRule
            .onNodeWithTag(ComposeTestTags.ATTACH_MENU_FILES)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("Audio & contact card").assertIsDisplayed()

        // Document click falls back to onAttachClick when specialized callback is null
        composeRule.onNodeWithTag(ComposeTestTags.ATTACH_MENU_FILES).performClick()
        assertEquals(1, fallbackClicks)
        assertEquals(0, mediaClicks)
    }

    @Test
    fun composeViewModel_usesBoundedPaginationForRecentContactsWithoutCallingGetAll() {
        seedBoundedRecentContactThreads()

        val pageCalls = AtomicInteger(0)
        val getAllCalls = AtomicInteger(0)
        val spyBoundedDao =
            object : BoundedMessageQueryDao by db.boundedMessageQueryDao() {
                override suspend fun getInboxThreadSummariesPage(
                    cursorTimestampEpochMs: Long?,
                    cursorThreadKey: String,
                    limit: Int,
                ): List<InboxThreadSummaryEntity> {
                    pageCalls.incrementAndGet()
                    assertTrue("Bounded page limit must stay small (was $limit)", limit <= 32)
                    return db.boundedMessageQueryDao().getInboxThreadSummariesPage(
                        cursorTimestampEpochMs = cursorTimestampEpochMs,
                        cursorThreadKey = cursorThreadKey,
                        limit = limit,
                    )
                }
            }
        val spyUnboundedDao =
            object : InboxThreadSummaryDao by db.inboxThreadSummaryDao() {
                override suspend fun getAll(): List<InboxThreadSummaryEntity> {
                    getAllCalls.incrementAndGet()
                    return db.inboxThreadSummaryDao().getAll()
                }
            }

        val vm =
            buildViewModel(
                inboxThreadSummaryDao = spyUnboundedDao,
                boundedMessageQueryDao = spyBoundedDao,
            )

        composeRule.waitUntil(timeoutMillis = 3_000L) {
            vm.uiState.value.recentContacts.size == 8
        }

        assertEquals(0, getAllCalls.get())
        assertEquals(2, pageCalls.get())
        assertEquals(
            (1..8).map { "+91982010000$it" },
            vm.uiState.value.recentContacts
                .map { it.phoneNumber },
        )
    }

    private fun seedBoundedRecentContactThreads() =
        runBlocking {
            val rows = ArrayList<InboxThreadSummaryEntity>(80)
            for (i in 1..28) {
                rows +=
                    sampleThread(
                        threadId = i.toLong(),
                        address = "AD-BANK$i-S",
                        timestampMs = 5_000_000L - i * 1_000L,
                        isOtp = i % 2 == 0,
                    )
            }
            for (i in 1..4) {
                rows +=
                    sampleThread(
                        threadId = (100 + i).toLong(),
                        address = "+91982010000$i",
                        timestampMs = 4_000_000L - i * 1_000L,
                    )
            }
            for (i in 5..44) {
                val suffix = i.toString().padStart(2, '0')
                rows +=
                    sampleThread(
                        threadId = (100 + i).toLong(),
                        address = "+9198201000$suffix",
                        timestampMs = 3_000_000L - i * 1_000L,
                    )
            }
            db.inboxThreadSummaryDao().upsertAll(rows)
        }

    @Test
    fun composeViewModel_boundedRecentContactsRethrowsCancellationException() {
        val pageCalls = AtomicInteger(0)
        val cancellingBoundedDao =
            object : BoundedMessageQueryDao by db.boundedMessageQueryDao() {
                override suspend fun getInboxThreadSummariesPage(
                    cursorTimestampEpochMs: Long?,
                    cursorThreadKey: String,
                    limit: Int,
                ): List<InboxThreadSummaryEntity> {
                    pageCalls.incrementAndGet()
                    throw CancellationException("Simulated bounded query cancellation")
                }
            }
        var lookupCalled = false
        val trackingResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary> {
                    lookupCalled = true
                    return emptyMap()
                }

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> = emptyList()

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        val vm =
            buildViewModel(
                boundedMessageQueryDao = cancellingBoundedDao,
                contactsResolver = trackingResolver,
            )

        composeRule.waitUntil(timeoutMillis = 3_000L) { pageCalls.get() == 1 }
        composeRule.waitForIdle()
        assertFalse(lookupCalled)
        assertTrue(
            vm.uiState.value.recentContacts
                .isEmpty(),
        )
    }

    @Test
    fun simHighlightColors_fallsBackWhenUnsetAndAppliesDistinctPerSimTints() {
        val lightContainer = Color(0xFFCCE8E7)
        val lightSurface = Color(0xFFFAF9F6)
        val defaultBorder = Color(0xFF6E7979)
        val defaultContent = Color(0xFF005050)

        for (unsetTint in listOf(null, 0)) {
            val resolved =
                ComposeSimHighlightColors.resolveChipColors(
                    simTintArgb = unsetTint,
                    containerColor = lightContainer,
                    surfaceColor = lightSurface,
                    defaultBorderColor = defaultBorder,
                    defaultContentColor = defaultContent,
                )
            assertEquals(defaultBorder, resolved.borderColor)
            assertEquals(defaultContent, resolved.contentColor)
        }

        val sim1Blue =
            ComposeSimHighlightColors.resolveChipColors(
                simTintArgb = 0xFF1565C0.toInt(),
                containerColor = lightContainer,
                surfaceColor = lightSurface,
                defaultBorderColor = defaultBorder,
                defaultContentColor = defaultContent,
            )
        val sim2Magenta =
            ComposeSimHighlightColors.resolveChipColors(
                simTintArgb = 0xFFAD1457.toInt(),
                containerColor = lightContainer,
                surfaceColor = lightSurface,
                defaultBorderColor = defaultBorder,
                defaultContentColor = defaultContent,
            )
        assertNotEquals(sim1Blue.contentColor, sim2Magenta.contentColor)
        assertNotEquals(sim1Blue.borderColor, sim2Magenta.borderColor)
        assertTrue(ComposeSimHighlightColors.contrastRatio(sim1Blue.contentColor, lightContainer) >= 4.5f)
        assertTrue(ComposeSimHighlightColors.contrastRatio(sim1Blue.borderColor, lightSurface) >= 3.0f)
    }

    @Test
    fun simHighlightColors_adjustsLowContrastTintsForWcagAaInLightAndDarkThemes() {
        val lightContainer = Color(0xFFCCE8E7)
        val lightSurface = Color(0xFFFAF9F6)
        val lowContrastYellow =
            ComposeSimHighlightColors.resolveChipColors(
                simTintArgb = 0xFFFFFF00.toInt(),
                containerColor = lightContainer,
                surfaceColor = lightSurface,
                defaultBorderColor = Color(0xFF6E7979),
                defaultContentColor = Color(0xFF005050),
            )
        assertTrue(ComposeSimHighlightColors.contrastRatio(lowContrastYellow.contentColor, lightContainer) >= 4.5f)
        assertTrue(ComposeSimHighlightColors.contrastRatio(lowContrastYellow.borderColor, lightSurface) >= 3.0f)

        val darkContainer = Color(0xFF324B4B)
        val darkSurface = Color(0xFF121413)
        val darkBlue =
            ComposeSimHighlightColors.resolveChipColors(
                simTintArgb = 0xFF0D47A1.toInt(),
                containerColor = darkContainer,
                surfaceColor = darkSurface,
                defaultBorderColor = Color(0xFF889392),
                defaultContentColor = Color(0xFF84D4D3),
            )
        assertTrue(ComposeSimHighlightColors.contrastRatio(darkBlue.contentColor, darkContainer) >= 4.5f)
        assertTrue(ComposeSimHighlightColors.contrastRatio(darkBlue.borderColor, darkSurface) >= 3.0f)
    }

    @Test
    fun simHighlightColors_readsSubscriptionInfoIconTintWhenPermissionGranted() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val subscriptionManager = app.getSystemService(SubscriptionManager::class.java)
        val sim1 =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setSimSlotIndex(0)
                .setCarrierName("Airtel")
                .setDisplayName("Airtel")
                .setIconTint(0xFF1565C0.toInt())
                .buildSubscriptionInfo()
        val sim2 =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(22)
                .setSimSlotIndex(1)
                .setCarrierName("Jio")
                .setDisplayName("Jio")
                .setIconTint(0)
                .buildSubscriptionInfo()
        val negativeSubIdSim =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                .setSimSlotIndex(2)
                .setCarrierName("Invalid")
                .setDisplayName("Invalid")
                .setIconTint(0xFFAD1457.toInt())
                .buildSubscriptionInfo()
        shadowOf(subscriptionManager).setActiveSubscriptionInfos(sim1, sim2, negativeSubIdSim)

        // Permission denied -> empty map
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        assertTrue(ComposeSimHighlightColors.readSystemSimHighlightColors(app).isEmpty())

        // Permission granted -> reads non-zero iconTint, ignores 0 and negative subscriptionId
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val colors = ComposeSimHighlightColors.readSystemSimHighlightColors(app)
        assertEquals(mapOf(11 to 0xFF1565C0.toInt()), colors)
    }

    @Test
    fun simHighlightColors_rethrowsCancellationExceptionFromSubscriptionLookup() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        val cancellingContext =
            object : ContextWrapper(app) {
                override fun getSystemService(name: String): Any? {
                    if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) {
                        throw CancellationException("Simulated subscription lookup cancellation")
                    }
                    return super.getSystemService(name)
                }
            }

        var rethrown = false
        try {
            ComposeSimHighlightColors.readSystemSimHighlightColors(cancellingContext)
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue("CancellationException must propagate from readSystemSimHighlightColors", rethrown)
    }

    @Test
    fun simHighlightColors_delegatesContrastRatioAndEnforcesWcagAaWithSimColorResolver() {
        val container = Color(0xFFCCE8E7)
        val surface = Color(0xFFFAF9F6)
        val resolved =
            ComposeSimHighlightColors.resolveChipColors(
                simTintArgb = 0xFFEEEEEE.toInt(),
                containerColor = container,
                surfaceColor = surface,
                defaultBorderColor = Color(0xFF6E7979),
                defaultContentColor = Color(0xFF005050),
            )
        assertEquals(
            SimColorResolver.contrastRatio(resolved.contentColor, container),
            ComposeSimHighlightColors.contrastRatio(resolved.contentColor, container),
            0.0001f,
        )
        assertTrue(SimColorResolver.contrastRatio(resolved.contentColor, container) >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO)
        assertTrue(SimColorResolver.contrastRatio(resolved.borderColor, surface) >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO)
    }

    @Test
    fun sharedReplyWorkflowHelpers_formatsLocalizedSingularPluralUnreadableErrorsAndValidationRes() {
        val emptyUnreadable = StrictMmsAttachmentLoadResult.Unreadable(emptyList())
        assertEquals(
            context.getString(R.string.compose_attachment_unreadable_generic_error),
            emptyUnreadable.formatErrorMessage(context),
        )

        val singleUnreadable =
            StrictMmsAttachmentLoadResult.Unreadable(
                listOf(
                    DraftMmsAttachment(
                        uri = "content://media/external/images/media/1",
                        displayName = "receipt.pdf",
                        contentType = "application/pdf",
                        sizeBytes = 64L,
                    ),
                ),
            )
        assertEquals(
            "Couldn't open receipt.pdf. Remove or re-select it before sending.",
            singleUnreadable.formatErrorMessage(context),
        )

        val multiUnreadable =
            StrictMmsAttachmentLoadResult.Unreadable(
                listOf(
                    DraftMmsAttachment(
                        uri = "content://media/external/images/media/1",
                        displayName = "receipt.pdf",
                        contentType = "application/pdf",
                        sizeBytes = 64L,
                    ),
                    DraftMmsAttachment(
                        uri = "content://media/external/images/media/2",
                        displayName = "photo.jpg",
                        contentType = "image/jpeg",
                        sizeBytes = 128L,
                    ),
                ),
            )
        assertEquals(
            "Couldn't open 2 attachments (receipt.pdf, photo.jpg). Remove or re-select them before sending.",
            multiUnreadable.formatErrorMessage(context.resources),
        )

        val now = 1_700_000_000_000L
        val pastState =
            SharedSchedulePresetValidator.setCustomSchedule(
                epochMillis = now - 60_000L,
                nowEpochMillis = now,
            )
        assertEquals(R.string.compose_schedule_future_time_error, pastState.validationErrorRes)
        val futureState =
            SharedSchedulePresetValidator.selectPreset(
                preset = ScheduleSendPreset.TOMORROW_MORNING,
                currentCustomEpochMillis = null,
                nowEpochMillis = now,
            )
        assertEquals(null, futureState.validationErrorRes)
    }

    @Test
    fun composeScreen_rendersSimSelectorChipWithPerSimHighlightColors() {
        val state =
            ComposeUiState(
                availableSims =
                    listOf(
                        ActiveSimSlot(1, 0, "Airtel", "Airtel", isDefaultSms = true),
                        ActiveSimSlot(2, 1, "Jio", "Jio", isDefaultSms = false),
                    ),
                selectedSubscriptionId = 2,
                hasReadPhoneStatePermission = true,
                simHighlightColors =
                    mapOf(
                        1 to 0xFF1565C0.toInt(),
                        2 to 0xFFAD1457.toInt(),
                    ),
            )

        composeRule.setContent {
            MySmsTheme {
                ComposeScreen(
                    uiState = state,
                    onBackClick = {},
                    onRecipientsChanged = {},
                    onBodyChanged = {},
                    onSendClick = {},
                )
            }
        }

        composeRule
            .onNodeWithTag(ComposeTestTags.SIM_CHIP)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithText("SIM 2 · Jio").assertIsDisplayed()
    }

    private fun sampleThread(
        threadId: Long,
        address: String,
        timestampMs: Long,
        isOtp: Boolean = false,
    ): InboxThreadSummaryEntity =
        InboxThreadSummaryEntity(
            threadKey = "thread:$threadId",
            threadId = threadId,
            latestMessageRowId = threadId,
            latestMessageIsMms = false,
            senderAddress = address,
            snippet = "Sample message",
            timestampEpochMs = timestampMs,
            latestMessageIsRead = true,
            subId = 1,
            mmsDownloadState = "NONE",
            unreadCount = 0,
            isOtp = isOtp,
            hasAutoPayNotice = false,
            category = SmsCategory.PERSONAL.name,
            updatedAtEpochMs = timestampMs,
        )

    private fun buildViewModel(
        inboxThreadSummaryDao: InboxThreadSummaryDao? = null,
        boundedMessageQueryDao: BoundedMessageQueryDao? = null,
        contactsResolver: ContactsResolver = noOpContactsResolver,
    ): ComposeViewModel {
        val custody =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway = noOpGateway,
                notificationDispatcher = noOpNotifications,
                backgroundInboxSorter = noOpSorter,
            )
        return ComposeViewModel(
            savedStateHandle = SavedStateHandle(),
            smsRoleController = FakeSmsRoleController(context.packageName),
            outboundSmsCustodyHandler = custody,
            contactsResolver = contactsResolver,
            ioDispatcher = Dispatchers.Unconfined,
            inboxThreadSummaryDao = inboxThreadSummaryDao,
            boundedMessageQueryDao = boundedMessageQueryDao,
        )
    }

    private class FakeSmsRoleController(
        override val packageName: String,
    ) : SmsRoleController {
        override val sdkInt: Int = 34

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent()

        override fun createAppInfoSettingsIntent(): Intent = Intent()
    }

    private val noOpContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = false

            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

            override fun lookupBatchByPhoneNumbers(addresses: Collection<String>): Map<String, ContactSummary> = emptyMap()

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = emptyList()

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }

    private val noOpGateway =
        object : SmsTransportGateway {
            override fun sendTextSms(
                subId: Int,
                destinationAddress: String,
                body: String,
                sentIntent: PendingIntent?,
            ) = Unit

            override fun downloadMultimediaMessage(
                subId: Int,
                contentLocation: String,
                destinationContentUri: Uri,
                downloadedIntent: PendingIntent?,
            ) = Unit
        }

    private val noOpNotifications =
        object : SmsNotificationDispatcher {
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

            override fun notifyFailedMessage(
                messageUri: Uri?,
                recipient: String,
            ) = Unit
        }

    private val noOpSorter =
        object : BackgroundInboxSorter {
            override val sortingState: StateFlow<InboxSortingState> =
                MutableStateFlow(InboxSortingState.UpToDate(0))

            override fun syncAuthorizationState() = Unit

            override fun startInitialSortIfAuthorized() = Unit

            override fun refreshInboxIfAuthorized() = Unit
        }
}
