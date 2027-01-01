package com.mysmsapp.privatesms

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.ScopedInboxRepository
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyThreadRepository
import com.mysmsapp.privatesms.core.telephony.ThreadChangeSignature
import com.mysmsapp.privatesms.core.telephony.ThreadMessageCursor
import com.mysmsapp.privatesms.core.telephony.ThreadMessagePage
import com.mysmsapp.privatesms.core.telephony.ThreadSmsRecord
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsCustodyHandler
import com.mysmsapp.privatesms.core.telephony.custody.SmsTransportGateway
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import com.mysmsapp.privatesms.feature.settings.ChatFontSizeOption
import com.mysmsapp.privatesms.feature.settings.SettingsExperiencePreferencesStore
import dagger.Lazy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w390dp-h844dp-xxhdpi")
class BubbleConversationActivityTest {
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
    val composeRule = createEmptyComposeRule()

    @Test
    fun `merged AndroidManifest declares BubbleConversationActivity with required bubble attributes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component =
            ComponentName(
                context.packageName,
                NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME,
            )
        val info = context.packageManager.getActivityInfo(component, 0)
        assertNotNull(info)
        assertFalse("BubbleConversationActivity must be non-exported", info.exported)
        assertEquals(
            "BubbleConversationActivity must use documentLaunchMode=always",
            ActivityInfo.DOCUMENT_LAUNCH_ALWAYS,
            info.documentLaunchMode,
        )

        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val manifestFile = File(repoRoot, "app/src/main/AndroidManifest.xml")
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
        val doc = manifestFile.inputStream().use { factory.newDocumentBuilder().parse(it) }
        val activities = doc.getElementsByTagName("activity")
        var bubbleElement: Element? = null
        for (index in 0 until activities.length) {
            val element = activities.item(index) as? Element ?: continue
            val name = element.getAttributeNS(ANDROID_NS, "name").ifBlank { element.getAttribute("android:name") }
            if (name == ".BubbleConversationActivity" || name == NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME) {
                bubbleElement = element
                break
            }
        }
        assertNotNull("Expected BubbleConversationActivity in app/src/main/AndroidManifest.xml", bubbleElement)
        val element = bubbleElement!!
        assertEquals("true", element.getAttributeNS(ANDROID_NS, "allowEmbedded"))
        assertEquals("true", element.getAttributeNS(ANDROID_NS, "resizeableActivity"))
        assertEquals("always", element.getAttributeNS(ANDROID_NS, "documentLaunchMode"))
        assertEquals("false", element.getAttributeNS(ANDROID_NS, "exported"))
    }

    @Test
    fun `extractSenderAndThreadId parses valid targets and rejects empty intents`() {
        assertNull(BubbleConversationActivity.extractSenderAndThreadId(null))
        assertNull(BubbleConversationActivity.extractSenderAndThreadId(Intent()))

        val validIntent =
            Intent().apply {
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, " +919820111222 ")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 42L)
            }
        assertEquals("+919820111222" to 42L, BubbleConversationActivity.extractSenderAndThreadId(validIntent))

        val threadOnlyIntent =
            Intent().apply {
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 99L)
            }
        assertEquals("" to 99L, BubbleConversationActivity.extractSenderAndThreadId(threadOnlyIntent))
    }

    @Test
    fun `onUserInteraction extends active unlocked session and locks immediately once expired`() {
        var nowMillis = 100_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
            }

        val controller = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent()).create()
        val activity = controller.get()
        activity.vaultAuthSessionManager = Lazy { authSession }

        // User interacts at +40s: session remains unlocked and deadline extends to +100s.
        nowMillis += 40_000L
        activity.onUserInteraction()
        assertTrue(authSession.isAppUnlocked.value)

        // At +90s (50s after last interaction, past original 60s window): still unlocked due to extension.
        nowMillis += 50_000L
        authSession.checkAutoLockOnTimeout()
        assertTrue(
            "Session should remain unlocked because onUserInteraction extended the activity timestamp",
            authSession.isAppUnlocked.value,
        )

        // Advance >60s past last interaction: onUserInteraction must lock immediately.
        nowMillis += 11_000L
        activity.onUserInteraction()
        assertFalse(
            "Expired session must lock immediately on user interaction",
            authSession.isAppUnlocked.value,
        )
    }

    @Test
    fun `onStop locks unlocked session when bubble is collapsed or backgrounded`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        assertTrue(authSession.isAppUnlocked.value)

        val controller = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent()).create()
        val activity = controller.get()
        activity.vaultAuthSessionManager = Lazy { authSession }

        controller
            .start()
            .resume()
            .pause()
            .stop()
        assertFalse(
            "onStop must lock the whole-app session when collapsing or backgrounding a bubble",
            authSession.isAppUnlocked.value,
        )
    }

    @Test
    fun `onUserInteraction and onStop are safe when vaultAuthSessionManager is uninitialized`() {
        // Direct onUserInteraction invocation before onCreate / Hilt injection.
        val rawController = Robolectric.buildActivity(BubbleConversationActivity::class.java)
        rawController.get().onUserInteraction()

        // Early-finish onCreate path with missing conversation target extras must finish safely,
        // and both onUserInteraction() and onStop() must remain safe even if vaultAuthSessionManager
        // is uninitialized.
        val earlyFinishController = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent())
        earlyFinishController.create()
        val activity = earlyFinishController.get()
        assertTrue(activity.isFinishing)

        val fieldNames =
            listOf(
                "vaultAuthSessionManager",
                "getBootstrapMetadataUseCase",
                "smsRoleController",
                "defaultSmsRoleController",
            )
        for (fieldName in fieldNames) {
            val field = BubbleConversationActivity::class.java.getDeclaredField(fieldName)
            field.isAccessible = true
            field.set(activity, null)
        }

        earlyFinishController.start().resume()
        activity.onUserInteraction()
        earlyFinishController
            .pause()
            .stop()
            .destroy()
    }

    @Test
    fun `BubbleConversationContent observes live Settings font size and persists pinch adjustments`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val roleController = FakeBubbleSmsRoleController()
            val inboxSorter = FakeBubbleInboxSorter()
            val viewModel = createBubbleFontTestViewModel(context, db, roleController, inboxSorter)

            ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        MySmsTheme {
                            BubbleConversationContent(
                                senderAddress = "AX-HDFCBK",
                                threadId = 77L,
                                isAppLocked = false,
                                actions = createNoOpBubbleHostActions(),
                                smsRoleController = roleController,
                                defaultSmsRoleController = Lazy { DefaultSmsRoleController(context) },
                                backgroundInboxSorter = inboxSorter,
                                appName = "MySMSApp",
                                privateSmsDatabase = Lazy { db },
                                conversationViewModel = viewModel,
                            )
                        }
                    }
                }
                composeRule.waitForIdle()
                openBubbleTextSizeControls()
                waitForBubbleTextSizeLabel("100%")

                // 1. Live Settings font size update (LARGE -> 120%) updates Bubble immediately.
                upsertBubbleFontSize(db, ChatFontSizeOption.LARGE, nowMillis = 2_000L)
                waitForBubbleTextSizeLabel("120%")

                // 2. In-bubble adjustment forwards onChatFontScaleChanged, updates ViewModel, and persists to Room.
                composeRule.onNodeWithTag("conversation_text_size_increase_btn").performClick()
                composeRule.waitForIdle()
                waitForBubbleTextSizeLabel("135%")
                assertEquals(1.35f, viewModel.uiState.value.chatFontScale, 0.001f)
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    runBlocking { db.appMetadataDao().getByKey(METADATA_KEY_CHAT_FONT_SCALE) }
                        ?.metadataValue
                        ?.toFloatOrNull()
                        ?.let { kotlin.math.abs(it - 1.35f) < 0.001f } == true
                }

                // 3. Subsequent newer Settings font size update (EXTRA_LARGE -> 140%) resets local pinch override.
                upsertBubbleFontSize(db, ChatFontSizeOption.EXTRA_LARGE, nowMillis = System.currentTimeMillis() + 60_000L)
                waitForBubbleTextSizeLabel("140%")
            }
        } finally {
            db.close()
        }
    }

    private fun openBubbleTextSizeControls() {
        composeRule.onNodeWithTag("conversation_overflow_menu_button").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("conversation_menu_details_and_privacy").assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("conversation_menu_text_size")
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()
        composeRule.waitForIdle()
    }

    private fun upsertBubbleFontSize(
        db: PrivateSmsDatabase,
        option: ChatFontSizeOption,
        nowMillis: Long,
    ) {
        runBlocking {
            db.appMetadataDao().upsertValue(
                key = SettingsExperiencePreferencesStore.KEY_CHAT_FONT_SIZE,
                value = option.storageValue,
                nowMillis = nowMillis,
            )
        }
    }

    private fun waitForBubbleTextSizeLabel(expectedPercent: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule
                    .onNodeWithTag("conversation_text_size_value")
                    .assertTextContains(expectedPercent, substring = true)
                true
            }.getOrDefault(false)
        }
    }

    private fun createBubbleFontTestViewModel(
        context: Context,
        db: PrivateSmsDatabase,
        roleController: SmsRoleController,
        inboxSorter: BackgroundInboxSorter,
    ): LiveConversationViewModel {
        val smsRecord =
            ThreadSmsRecord(
                providerId = 901L,
                threadId = 77L,
                address = "AX-HDFCBK",
                body = "Your statement is ready.",
                timestampEpochMs = 1_770_000_000_000L,
                smsType = 1,
                isRead = true,
                subId = 101,
            )
        val outboundHandler =
            OutboundSmsCustodyHandler(
                context = context,
                smsTransportGateway =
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
                    },
                notificationDispatcher =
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

                        override fun cancelAllActiveNotifications() = Unit
                    },
                backgroundInboxSorter = inboxSorter,
            )
        return LiveConversationViewModel(
            scopedInboxRepository = ScopedInboxRepository(db, ioDispatcher = Dispatchers.Unconfined),
            telephonyThreadRepository = FakeBubbleThreadRepository(listOf(smsRecord)),
            outboundSmsCustodyHandler = outboundHandler,
            activeSimProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(
                                subscriptionId = 101,
                                simSlotIndex = 0,
                                displayName = "SIM 1",
                                carrierName = "Carrier",
                            ),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 101
                },
            smsRoleController = roleController,
            appMetadataDao = db.appMetadataDao(),
            ioDispatcher = Dispatchers.Unconfined,
            draftSaveDebounceMs = 0L,
        )
    }

    private fun createNoOpBubbleHostActions(): BubbleConversationHostActions =
        BubbleConversationHostActions(
            onClose = {},
            onRefreshInbox = {},
            onCopyOtp = { "" },
            onCopyMessage = { _, _ -> "" },
            onMoveMessagesToTrashBatch = { emptyMap() },
            onRestoreTrashedMessages = { _, _ -> emptyList() },
            onTransitionSenderInVaultTrash = { emptyList() },
            isVaultPinConfigured = { false },
            onHandoffVaultPinSetup = {},
            onHandoffForward = { _, _ -> },
            onHandoffBlocking = { _, _, _, _, _ -> },
            onHandoffScheduler = {},
            onHandoffMessageParticipant = {},
            onOpenSystemNotificationSettings = {},
        )

    private class FakeBubbleSmsRoleController : SmsRoleController {
        override val packageName: String = "com.mysmsapp.privatesms"
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE

        override fun isSmsRoleAvailable(): Boolean = true

        override fun isSmsRoleHeld(): Boolean = true

        override fun isNotificationsPermissionGranted(): Boolean = true

        override fun createRequestSmsRoleIntent(): Intent = Intent("test.REQUEST_SMS_ROLE")

        override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
    }

    private class FakeBubbleInboxSorter : BackgroundInboxSorter {
        override val sortingState: StateFlow<InboxSortingState> = MutableStateFlow(InboxSortingState.UpToDate(0))

        override fun syncAuthorizationState() = Unit

        override fun startInitialSortIfAuthorized() = Unit
    }

    private class FakeBubbleThreadRepository(
        private val records: List<ThreadSmsRecord>,
    ) : TelephonyThreadRepository {
        override suspend fun resolveThreadId(address: String): Long = 77L

        override suspend fun loadMessagesForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): List<ThreadSmsRecord> = records

        override suspend fun loadMessagesPageForThread(
            threadId: Long,
            fallbackAddress: String?,
            beforeTimestampEpochMs: Long?,
            pageSize: Int,
            beforeCursor: ThreadMessageCursor?,
        ): ThreadMessagePage = ThreadMessagePage(records = records, hasMoreOlder = false)

        override suspend fun readThreadSignature(
            threadId: Long,
            fallbackAddress: String?,
        ): ThreadChangeSignature =
            ThreadChangeSignature(
                smsCount = records.size,
                maxSmsId = 901L,
                mmsCount = 0,
                maxMmsId = 0L,
                latestSmsStatusHash = 0,
                latestMmsStatusHash = 0,
            )

        override suspend fun markThreadAsRead(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override suspend fun loadDraftForThread(
            threadId: Long,
            fallbackAddress: String?,
        ): String? = null

        override suspend fun saveDraft(
            threadId: Long,
            address: String,
            body: String,
        ): Boolean = true

        override suspend fun clearDraft(
            threadId: Long,
            fallbackAddress: String?,
        ): Int = 0

        override fun observeSmsChanges(): Flow<Unit> = emptyFlow()
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
