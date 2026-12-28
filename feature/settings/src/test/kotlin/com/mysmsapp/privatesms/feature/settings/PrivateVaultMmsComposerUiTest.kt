package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import com.mysmsapp.privatesms.core.telephony.mms.MmsDraftBudgetState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultMmsComposerUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val setupRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(setupRule)
            .around(composeRule)

    private val sampleThread =
        PrivateVaultThreadSummary(
            threadKey = "addr:+15551112222",
            threadId = 10L,
            address = "+15551112222",
            normalizedAddress = "+15551112222",
            displayTitle = "Alice Vance",
            latestMessage =
                MessageMetaRecord(
                    messageMetaId = 101L,
                    threadId = 10L,
                    address = "+15551112222",
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = 1_750_000_000_000L,
                    isRead = true,
                    displayTitle = "Alice Vance",
                    previewSummary = "Secret thread",
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    isOutbound = false,
                ),
            messages =
                listOf(
                    MessageMetaRecord(
                        messageMetaId = 101L,
                        threadId = 10L,
                        address = "+15551112222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        originBeforeTrash = null,
                        timestampMillis = 1_750_000_000_000L,
                        isRead = true,
                        displayTitle = "Alice Vance",
                        previewSummary = "Secret thread",
                        attachmentCount = 0,
                        mmsPhotoCount = 0,
                        trashedAtMillis = null,
                        purgeEligibleAtMillis = null,
                        isOutbound = false,
                    ),
                ),
            replyAddress = "+15551112222",
        )

    @Test
    fun vaultComposer_displaysAttachButtonsWith48dpTargetsAndInvokesCallbacks() {
        var mediaClicks = 0
        var docClicks = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onAttachVisualMediaClick = { mediaClicks++ },
                    onAttachDocumentClick = { docClicks++ },
                    onNavigateBack = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("vault_composer_attach_media_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        composeRule
            .onNodeWithTag("vault_composer_attach_document_btn")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertEquals(1, mediaClicks)
        assertEquals(1, docClicks)
    }

    @Test
    fun vaultComposer_stagedAttachmentChipsShowFilenameTypeAndRemoveControl_andAllowAttachmentOnlySend() {
        val photo =
            DraftMmsAttachment(
                uri = "content://media/external/images/media/1",
                contentType = "image/jpeg",
                displayName = "passport.jpg",
                sizeBytes = 40_000L,
            )
        var attachments by mutableStateOf(listOf(photo))
        var sendCount = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = { sendCount++ },
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    pendingAttachments = attachments,
                    mmsBudget =
                        MmsDraftBudgetState(
                            estimatedAttachmentsBytes = 40_000,
                            estimatedTotalBytes = 40_000,
                            maxMessageSizeBytes = 300 * 1024,
                        ),
                    onRemoveAttachment = { uri -> attachments = attachments.filterNot { it.uri == uri } },
                    onNavigateBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("vault_composer_attachments_row").assertIsDisplayed()
        composeRule.onNodeWithText("passport.jpg").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_mms_budget").assertIsDisplayed()

        // Attachment-only send must be enabled even when draft text is blank
        composeRule
            .onNodeWithTag("vault_composer_send_btn")
            .assertIsEnabled()
            .performClick()
        assertEquals(1, sendCount)

        // Removing the chip clears attachments and disables send when draft is blank
        composeRule
            .onNodeWithTag("vault_composer_remove_attachment_0")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
            .performClick()

        assertTrue(attachments.isEmpty())
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()
    }

    @Test
    fun vaultComposer_overCarrierLimitBlocksSendAndDisplaysErrorBudget() {
        val video =
            DraftMmsAttachment(
                uri = "content://media/external/video/media/9",
                contentType = "video/mp4",
                displayName = "clip.mp4",
                sizeBytes = 450_000L,
            )

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "Watch this",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    pendingAttachments = listOf(video),
                    mmsBudget =
                        MmsDraftBudgetState(
                            estimatedAttachmentsBytes = 450_000,
                            estimatedTotalBytes = 450_010,
                            maxMessageSizeBytes = 300 * 1024,
                        ),
                    onNavigateBack = {},
                )
            }
        }

        composeRule
            .onNodeWithTag("vault_composer_mms_budget")
            .assertIsDisplayed()
            .assertTextContains("limit", substring = true, ignoreCase = true)
        composeRule.onNodeWithTag("vault_composer_send_btn").assertIsNotEnabled()
    }

    @Test
    fun vaultComposer_attachmentErrorBannerDisplaysAndDismisses() {
        var errorMsg by mutableStateOf<String?>("Could not read selected file")

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    attachmentErrorMessage = errorMsg,
                    onDismissAttachmentError = { errorMsg = null },
                    onNavigateBack = {},
                )
            }
        }

        composeRule.onNodeWithTag("vault_composer_attachment_error_banner").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_attachment_error_dismiss_btn").performClick()
        composeRule.onNodeWithTag("vault_composer_attachment_error_banner").assertDoesNotExist()
    }

    @Test
    fun vaultExternalPickerHandoffGuard_suppressesSingleOnStopOnlyDuringActivePickerHandoff() {
        val guard = VaultExternalPickerHandoffGuard()
        assertFalse(guard.consumeStopIfPickerHandoff())

        // Arming allows exactly one ON_STOP suppression
        guard.beginPickerHandoff()
        assertTrue(guard.consumeStopIfPickerHandoff())
        assertFalse("Second ON_STOP must not be suppressed", guard.consumeStopIfPickerHandoff())

        // Ending handoff disarms pending suppression
        guard.beginPickerHandoff()
        guard.endPickerHandoff()
        assertFalse(guard.consumeStopIfPickerHandoff())
    }

    @Test
    fun vaultSessionLifecycleEffects_normalOnStopLocksImmediately_whilePickerHandoffSuppressesSingleOnStop() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
            }
        val guard = VaultExternalPickerHandoffGuard()
        val lifecycleOwner =
            object : androidx.lifecycle.LifecycleOwner {
                val registry = androidx.lifecycle.LifecycleRegistry(this)
                override val lifecycle: Lifecycle
                    get() = registry
            }
        composeRule.runOnIdle { lifecycleOwner.registry.currentState = Lifecycle.State.RESUMED }

        composeRule.setContent {
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.lifecycle.compose.LocalLifecycleOwner provides lifecycleOwner,
            ) {
                VaultSessionLifecycleEffects(
                    authSessionManager = authSession,
                    vaultSessionMode = com.mysmsapp.privatesms.core.security.VaultSessionMode.UNLOCKED_REAL,
                    inactivityTimeoutMillis = 60_000L,
                    throttledUntilMillis = 0L,
                    clockMillis = { authSession.currentTimeMillis() },
                    pickerHandoffGuard = guard,
                    onThrottleSecondsChanged = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)

        // 1. Arm picker handoff -> ON_STOP keeps vault unlocked
        guard.beginPickerHandoff()
        composeRule.runOnIdle { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        composeRule.waitForIdle()
        assertTrue("Vault must remain unlocked across single picker handoff ON_STOP", authSession.isUnlocked.value)

        // Return to foreground
        composeRule.runOnIdle { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME) }
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)

        // 2. Normal ON_STOP without picker handoff locks immediately
        composeRule.runOnIdle { lifecycleOwner.registry.handleLifecycleEvent(Lifecycle.Event.ON_STOP) }
        composeRule.waitForIdle()
        assertFalse("Normal ON_STOP without picker handoff must lock vault immediately", authSession.isUnlocked.value)
    }
}
