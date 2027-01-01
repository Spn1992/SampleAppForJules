package com.mysmsapp.privatesms.feature.settings

import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.EncryptedAttachmentMetadata
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

@Suppress("LargeClass")
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class PrivateVaultConversationMultiSelectUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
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
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun longPressBubble_entersMultiSelect_setsTalkBackSemantics_andReplacesTopBar() {
        val m1 = testMessage(101L, 1_750_000_000_000L, "First secret message")
        val m2 = testMessage(102L, 1_750_000_060_000L, "Second secret message", isOutbound = true)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(m1, m2),
                    isLoading = false,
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
                    onNavigateBack = {},
                    onUserInteraction = {},
                    onMoveSelectedMessagesToTrash = {},
                    onUnvaultSelectedMessages = {},
                    onExportSelectedMessages = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("vault_thread_msg_bubble_101").performTouchInput { longClick() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("1 selected")
        composeRule.onNodeWithTag("vault_msg_selection_icon_101", useUnmergedTree = true).assertIsDisplayed()
        val checkboxMatcher = { state: ToggleableState, label: String ->
            SemanticsMatcher("checkbox $label") { node ->
                node.config.getOrNull(SemanticsProperties.Role) == Role.Checkbox &&
                    node.config.getOrNull(SemanticsProperties.ToggleableState) == state &&
                    node.config.getOrNull(SemanticsProperties.Selected) == null &&
                    node.config.getOrNull(SemanticsProperties.StateDescription) == label
            }
        }
        composeRule.onNodeWithTag("vault_thread_msg_bubble_101").assert(checkboxMatcher(ToggleableState.On, "Selected"))
        composeRule.onNodeWithTag("vault_thread_msg_bubble_102").assert(checkboxMatcher(ToggleableState.Off, "Not selected"))

        // Tap second bubble to add it to selection.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_102").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("2 selected")

        // Tap Select All again (when all selected) to deselect all.
        composeRule.onNodeWithTag("vault_multiselect_select_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("0 selected")

        // Tap Select All when none selected to select all messages.
        composeRule.onNodeWithTag("vault_multiselect_select_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("2 selected")

        // Close exits multi-select mode.
        composeRule.onNodeWithTag("vault_multiselect_close_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()
    }

    @Test
    fun topBarSelectButton_systemBackPress_andSearchMutualExclusion() {
        val m1 = testMessage(201L, 1_750_000_000_000L, "Alpha message")
        val m2 = testMessage(202L, 1_750_000_060_000L, "Beta message")
        var navigateBackCalls = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(m1, m2),
                    isLoading = false,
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
                    onNavigateBack = { navigateBackCalls += 1 },
                    onUserInteraction = {},
                    onMoveSelectedMessagesToTrash = {},
                    onUnvaultSelectedMessages = {},
                    onExportSelectedMessages = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        // Open search first, then long-press a bubble -> search closes and multi-select opens.
        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_bar").assertIsDisplayed()

        composeRule.onNodeWithTag("vault_thread_msg_bubble_201").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()

        // System Back clears multi-select without calling onNavigateBack.
        composeRule.runOnUiThread {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()
        assertEquals(0, navigateBackCalls)

        // Top-bar Select messages button enters multi-select mode.
        composeRule.onNodeWithTag("vault_thread_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("0 selected")
    }

    @Test
    fun vaultLockAndThreadSwitch_clearSelectionAndPendingExportDialog() {
        var unlocked by mutableStateOf(true)
        var currentThread by mutableStateOf(testThread(threadKey = "thread:10", title = "Alice Vance"))
        val m1 = testMessage(301L, 1_750_000_000_000L, "Private line 1")

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = currentThread,
                    messages = listOf(m1),
                    isLoading = false,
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
                    onNavigateBack = {},
                    onUserInteraction = {},
                    isVaultUnlocked = unlocked,
                    onExportSelectedMessages = { _, _ -> },
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_thread_msg_bubble_301").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_export_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_export_confirm_dialog").assertIsDisplayed()

        // Vault lock clears selection & export dialog immediately.
        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_export_confirm_dialog").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()

        // Unlocking does not resurrect previous selection or dialog.
        unlocked = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_export_confirm_dialog").assertDoesNotExist()

        // Re-select and switch thread -> selection clears.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_301").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()

        currentThread = testThread(threadKey = "thread:20", title = "Bob Stone")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()
    }

    @Test
    fun batchCopy_marksClipboardSensitive_sortsChronologically_andShowsAutoClearBanner() {
        val m1 = testMessage(401L, 1_750_000_000_000L, "Older vault note")
        val m2 = testMessage(402L, 1_750_000_060_000L, "Newer vault reply", isOutbound = true)

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(m1, m2),
                    isLoading = false,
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
                    onNavigateBack = {},
                    onUserInteraction = {},
                )
            }
        }
        composeRule.waitForIdle()

        // Select newer first, then older to prove chronological ordering on copy.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_402").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_msg_bubble_401").performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_multiselect_copy_btn").performClick()
        composeRule.waitForIdle()

        val clipboard =
            composeRule.activity.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val clip = clipboard.primaryClip
        assertNotNull(clip)
        assertTrue(
            "Clipboard must be marked EXTRA_IS_SENSITIVE",
            clip!!.description.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true,
        )
        val copied = clip.getItemAt(0).text.toString()
        assertTrue(copied.indexOf("Older vault note") in 0 until copied.indexOf("Newer vault reply"))
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()
        composeRule
            .onNodeWithText(
                composeRule.activity.getString(
                    R.string.private_vault_reader_copy_success,
                    VAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                ),
            ).assertIsDisplayed()
    }

    @Test
    @Suppress("LongMethod")
    fun batchTrashAndUnvault_integrateWithStateMachine_undoSnackbar_andCleartextConfirmDialog() {
        val provider = UiTestTelephonyProvider()
        val sms1 = provider.seedSms("+919833300101", "Vault secret 1")
        val sms2 = provider.seedSms("+919833300101", "Vault secret 2")
        val sharedThreadId = provider.smsRows[sms1]!!.originalThreadId
        provider.smsRows[sms2] = provider.smsRows[sms2]!!.copy(originalThreadId = sharedThreadId)
        val dao = db.vaultTrashDao()
        val crypto =
            TinkStreamingAttachmentCrypto(
                tempFolder.newFolder("vault_multiselect_route"),
                EphemeralAesGcmKeyWrapper(),
            )
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(dao, provider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val (id1, id2) =
            runBlocking {
                reconciler.reconcileWithProvider()
                val v1 = dao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val v2 = dao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.lockToVault(listOf(v1, v2))
                v1 to v2
            }
        val latestId = maxOf(id1, id2)

        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = dao,
                    authSessionManager = authSession,
                    roleController = DefaultSmsRoleController(context),
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }

        // Open Vault, unlock, and enter conversation thread.
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$latestId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_$latestId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("vault_thread_msg_bubble_$id1")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Select first message and tap Move to Recycle Bin -> moves to Recycle Bin + shows Undo snackbar.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_$id1").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_trash_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { dao.getMessagesByState(MessageStorageState.TRASH_OWNED).size == 1 }
        }
        assertEquals(0, provider.smsRows.size)
        composeRule.onNodeWithText("Undo").assertIsDisplayed()

        // Tap Undo -> restores message back to VAULT_OWNED with zero provider writes.
        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size == 2 }
        }
        assertEquals(0, provider.smsRows.size)

        // Select second message and tap Restore to Inbox -> opens cleartext confirmation dialog.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_$id2").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_unvault_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertIsDisplayed()
        assertEquals(0, provider.smsRows.size)

        // Confirm unvault -> restores selected message to TelephonyProvider.
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            provider.smsRows.size == 1 &&
                runBlocking { dao.getMessagesByState(MessageStorageState.VAULT_OWNED).size == 1 }
        }
    }

    @Test
    @Suppress("LongMethod")
    fun batchExport_usesPickerHandoffGuard_writesRedactedExport_andAbortsWhenLockedDuringHandoff() {
        var unlocked by mutableStateOf(true)
        var handoffBegins = 0
        var handoffEnds = 0
        var lockDuringHandoff = false
        val exportedBytes = ByteArrayOutputStream()
        val fakeUri = Uri.parse("content://com.example.documents/document/vault-export.json")

        val fakeRegistry =
            object : ActivityResultRegistry() {
                override fun <I, O> onLaunch(
                    requestCode: Int,
                    contract: ActivityResultContract<I, O>,
                    input: I,
                    options: ActivityOptionsCompat?,
                ) {
                    if (lockDuringHandoff) {
                        unlocked = false
                    }
                    dispatchResult(requestCode, fakeUri)
                }
            }
        val fakeRegistryOwner =
            object : ActivityResultRegistryOwner {
                override val activityResultRegistry: ActivityResultRegistry = fakeRegistry
            }

        val msg =
            MessageMetaRecord(
                messageMetaId = 701L,
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                threadId = 70L,
                address = "+15559990000",
                displayTitle = "Security Ops",
                timestampMillis = 1_750_000_000_000L,
                isRead = true,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                previewSummary = "Your verification code is 314159",
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
            )

        composeRule.setContent {
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides fakeRegistryOwner) {
                MySmsTheme {
                    PrivateVaultManagementScreen(
                        isUnlocked = unlocked,
                        isVaultUnlockedNow = { unlocked },
                        vaultMessages = listOf(msg),
                        onNavigateBack = {},
                        onRequestBiometricUnlock = {},
                        onUnvaultMessageToInbox = {},
                        onMoveVaultMessageToTrash = {},
                        onLoadReaderContent = { item ->
                            VaultArchivedMessageContent(
                                meta = item,
                                senderAddress = item.address,
                                bodyText = item.previewSummary,
                                subject = null,
                                timestampMillis = item.timestampMillis,
                                attachments = emptyList(),
                            )
                        },
                        onBeginExternalPickerHandoff = { handoffBegins += 1 },
                        onEndExternalPickerHandoff = { handoffEnds += 1 },
                        openExportOutputStream = { exportedBytes },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Open thread, long-press bubble, choose Export -> warning dialog appears.
        composeRule.onNodeWithTag("vault_item_701").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("vault_thread_msg_bubble_701")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_thread_msg_bubble_701").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_export_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_export_confirm_dialog").assertIsDisplayed()

        // Select JSON format and confirm.
        composeRule.onNodeWithTag("vault_export_format_json").performClick()
        composeRule.onNodeWithTag("vault_export_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            exportedBytes.size() > 0 &&
                composeRule
                    .onAllNodesWithTag("private_vault_multiselect_top_bar")
                    .fetchSemanticsNodes()
                    .isEmpty()
        }

        assertEquals(1, handoffBegins)
        assertEquals(1, handoffEnds)
        val written = exportedBytes.toString(StandardCharsets.UTF_8.name())
        assertTrue("Expected JSON export output to be written", written.isNotEmpty())
        assertFalse("OTP must be redacted in exported JSON", written.contains("314159"))
        assertTrue(written.contains(VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER))
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertDoesNotExist()

        // Now verify abort when vault locks during SAF handoff: zero additional bytes written.
        exportedBytes.reset()
        lockDuringHandoff = true
        composeRule.onNodeWithTag("vault_thread_msg_bubble_701").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_export_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_export_confirm_btn").performClick()
        composeRule.waitForIdle()

        assertEquals(2, handoffBegins)
        assertEquals(2, handoffEnds)
        assertEquals("No bytes should be written if vault locked during handoff", 0, exportedBytes.size())
    }

    @Test
    @Suppress("LongMethod")
    fun photoOnlyAndFallbackAttachments_routeTapsAndLongPressToMultiSelect_andToggleExpandBadge() {
        val loadedBitmap = Bitmap.createBitmap(120, 120, Bitmap.Config.ARGB_8888).asImageBitmap()
        val photoMeta =
            EncryptedAttachmentMetadata(
                relativeFilePath = "vault/photo_only.tink",
                plaintextSha256 = "sha-plain-1",
                ciphertextSha256 = "sha-cipher-1",
                plaintextByteSize = 4096L,
                associatedData = "vault:msg:801:part:0",
            )
        val fallbackMeta =
            EncryptedAttachmentMetadata(
                relativeFilePath = "vault/fallback_doc.tink",
                plaintextSha256 = "sha-plain-2",
                ciphertextSha256 = "sha-cipher-2",
                plaintextByteSize = 8192L,
                associatedData = "vault:msg:802:part:0",
            )
        val photoOnlyMsg =
            testMessage(801L, 1_750_000_000_000L, body = "").copy(
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "vault_snap.jpg",
                            mimeType = "image/jpeg",
                            byteSize = 4096L,
                            encryptedAttachment = photoMeta,
                        ),
                    ),
            )
        val fallbackMsg =
            testMessage(802L, 1_750_000_060_000L, body = "").copy(
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "statement.pdf",
                            mimeType = "application/pdf",
                            byteSize = 8192L,
                            encryptedAttachment = fallbackMeta,
                        ),
                    ),
            )
        var lightboxOpens = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(photoOnlyMsg, fallbackMsg),
                    isLoading = false,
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
                    onNavigateBack = {},
                    onUserInteraction = {},
                    onOpenPhotoPreview = { _, _ -> lightboxOpens += 1 },
                    onLoadVaultThumbnail = { meta, _ ->
                        if (meta.relativeFilePath == photoMeta.relativeFilePath) loadedBitmap else null
                    },
                )
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("vault_thread_attachment_thumbnail_801_0", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Photo-only bubble has full-width >= 48dp interactive hit target and shows expand badge outside multi-select.
        composeRule
            .onNodeWithTag("vault_thread_msg_bubble_801")
            .assertIsDisplayed()
            .assertWidthIsAtLeast(48.dp)
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("vault_thread_attachment_expand_badge_801_0", useUnmergedTree = true)
            .assertIsDisplayed()

        // Outside multi-select, tapping photo opens lightbox.
        composeRule.onNodeWithTag("vault_thread_attachment_801_0").performClick()
        composeRule.waitForIdle()
        assertEquals(1, lightboxOpens)

        // Long-pressing the photo thumbnail enters multi-select mode and selects message 801.
        composeRule.onNodeWithTag("vault_thread_attachment_801_0").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("1 selected")
        composeRule
            .onNodeWithTag("vault_thread_attachment_expand_badge_801_0", useUnmergedTree = true)
            .assertDoesNotExist()

        // Tapping fallback attachment row during multi-select adds message 802 to selection.
        composeRule.onNodeWithTag("vault_thread_attachment_802_0", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("2 selected")

        // Tapping photo thumbnail during multi-select toggles selection off without opening lightbox.
        composeRule.onNodeWithTag("vault_thread_attachment_801_0", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("1 selected")
        assertEquals("Photo lightbox must not open during multi-select", 1, lightboxOpens)

        // Tapping photo-only bubble padding during multi-select toggles message 801 back on.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_801").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("2 selected")

        // Closing multi-select restores expand badge.
        composeRule.onNodeWithTag("vault_multiselect_close_btn").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("vault_thread_attachment_expand_badge_801_0", useUnmergedTree = true)
            .assertIsDisplayed()

        // Long-pressing fallback attachment row also enters multi-select mode.
        composeRule.onNodeWithTag("vault_thread_attachment_802_0").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("1 selected")
    }

    @Test
    fun failedOutboundBubble_suppressesRetryButtonDuringMultiSelect() {
        val failedOutbound =
            testMessage(811L, 1_750_000_000_000L, "Failed outbound secret", isOutbound = true).copy(
                sendStatus = VaultMessageSendStatus.FAILED,
            )
        var retryCount = 0

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(failedOutbound),
                    isLoading = false,
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    onSendReply = {},
                    onRetryFailedMessage = { retryCount += 1 },
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                    onUserInteraction = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("vault_retry_btn_811").assertIsDisplayed()

        // Entering multi-select suppresses inline Retry so tapping selects safely without resending.
        composeRule.onNodeWithTag("vault_thread_msg_bubble_811").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_retry_btn_811").assertDoesNotExist()
        assertEquals(0, retryCount)

        // Exiting multi-select restores inline Retry.
        composeRule.onNodeWithTag("vault_multiselect_close_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_retry_btn_811").assertIsDisplayed()
    }

    @Test
    fun multiSelectTopBar_on360dpViewport_givesCountLabelAtLeast200dpWithoutTruncation() {
        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(360.dp)) {
                    PrivateVaultConversationMultiSelectTopBar(
                        selectedCount = 12,
                        totalCount = 24,
                        callbacks =
                            VaultConversationMultiSelectCallbacks(
                                onClose = {},
                                onToggleSelectAll = {},
                                onCopySelected = {},
                                onExportSelected = {},
                                onUnvaultSelected = {},
                                onMoveSelectedToTrash = {},
                            ),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val countNode = composeRule.onNodeWithTag("vault_multiselect_count_label")
        countNode.assertIsDisplayed().assertTextContains("12 selected")
        val bounds = countNode.getUnclippedBoundsInRoot()
        val labelWidth = bounds.right - bounds.left
        assertTrue(
            "Expected countLabel width >= 200.dp on 360dp viewport, was $labelWidth",
            labelWidth >= 200.dp,
        )

        val layoutResults = mutableListOf<TextLayoutResult>()
        val succeeded =
            countNode
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layoutResults) == true
        assertTrue("Expected GetTextLayoutResult to succeed", succeeded && layoutResults.isNotEmpty())
        assertFalse(
            "Count label must not ellipsize or overflow on 360dp viewport",
            layoutResults.first().hasVisualOverflow,
        )

        // All five actions remain visible and reachable with >= 48dp touch targets.
        for (tag in listOf(
            "vault_multiselect_close_btn",
            "vault_multiselect_select_all_btn",
            "vault_multiselect_copy_btn",
            "vault_multiselect_export_btn",
            "vault_multiselect_unvault_btn",
            "vault_multiselect_trash_btn",
        )) {
            composeRule
                .onNodeWithTag(tag)
                .assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp)
                .assertHeightIsAtLeast(48.dp)
        }
    }

    @Test
    fun selectedAndInboundSearchMatchBubbles_renderTimestampsWithoutRegression() {
        val inboundMsg = testMessage(901L, 1_750_000_000_000L, "Inbound alpha secret note")
        val outboundMsg = testMessage(902L, 1_750_000_120_000L, "Outbound beta reply", isOutbound = true)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultConversationScreen(
                    thread = testThread(),
                    messages = listOf(inboundMsg, outboundMsg),
                    isLoading = false,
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
                    onNavigateBack = {},
                    onUserInteraction = {},
                    searchDebounceMs = 0L,
                )
            }
        }
        composeRule.waitForIdle()

        val inboundTime = formatVaultReaderTimestamp(composeRule.activity, inboundMsg.timestampMillis)
        val outboundTime = formatVaultReaderTimestamp(composeRule.activity, outboundMsg.timestampMillis)
        composeRule.onNodeWithText(inboundTime, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(outboundTime, useUnmergedTree = true).assertIsDisplayed()

        // Activate inbound search match (renders on secondaryContainer with onSecondaryContainer).
        composeRule.onNodeWithTag("vault_thread_search_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_thread_search_input").performTextInput("alpha")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag("vault_thread_search_counter").assertTextEquals("1 / 1")
                true
            }.getOrDefault(false)
        }
        composeRule.onNodeWithTag("vault_thread_msg_bubble_901").assertIsDisplayed()
        composeRule.onNodeWithText(inboundTime, useUnmergedTree = true).assertIsDisplayed()

        // Long-press inbound bubble to enter multi-select (selected state also uses secondaryContainer / onSecondaryContainer).
        composeRule.onNodeWithTag("vault_thread_msg_bubble_901").performTouchInput { longClick() }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_multiselect_top_bar").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_multiselect_count_label").assertTextContains("1 selected")
        composeRule.onNodeWithText(inboundTime, useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText(outboundTime, useUnmergedTree = true).assertIsDisplayed()
    }
}

private fun testThread(
    threadKey: String = "thread:10",
    title: String = "Alice Vance",
): PrivateVaultThreadSummary =
    PrivateVaultThreadSummary(
        threadKey = threadKey,
        threadId = 10L,
        address = "+15551112222",
        normalizedAddress = "+15551112222",
        displayTitle = title,
    )

private fun testMessage(
    id: Long,
    timestampMillis: Long,
    body: String,
    isOutbound: Boolean = false,
): PrivateVaultConversationItem =
    PrivateVaultConversationItem(
        meta =
            MessageMetaRecord(
                messageMetaId = id,
                threadId = 10L,
                address = "+15551112222",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                originBeforeTrash = null,
                timestampMillis = timestampMillis,
                isRead = true,
                displayTitle = "Alice Vance",
                previewSummary = body,
                attachmentCount = 0,
                mmsPhotoCount = 0,
                trashedAtMillis = null,
                purgeEligibleAtMillis = null,
                isOutbound = isOutbound,
            ),
        bodyText = body,
        subject = null,
        isOutbound = isOutbound,
        timestampMillis = timestampMillis,
    )
