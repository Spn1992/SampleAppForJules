package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultContactValidationError
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactSaveResult
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@Suppress("TooManyFunctions")
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN912PrivateVaultDirectChatUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private lateinit var database: PrivateSmsDatabase
    private lateinit var store: VaultPreRegisteredContactsStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database =
            Room
                .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                .allowMainThreadQueries()
                .setQueryExecutor(Runnable::run)
                .setTransactionExecutor(Runnable::run)
                .build()
        store = VaultPreRegisteredContactsStore(database.appMetadataDao())
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun lockedAndDecoyViews_strictlyHideNewChatFabAndPreRegisteredContacts() {
        val secretContact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Secret Advisor",
                createdAtMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = false,
                    isDecoyMode = false,
                    vaultMessages = emptyList(),
                    preRegisteredContacts = listOf(secretContact),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_new_chat_fab").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_contact_row_+919876543210").fetchSemanticsNodes().size)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
    }

    @Test
    fun decoyUnlockedView_strictlyHidesNewChatFabAndRealPreRegisteredContacts() {
        val secretContact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Secret Advisor",
                createdAtMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = true,
                    vaultMessages = emptyList(),
                    preRegisteredContacts = listOf(secretContact),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_new_chat_fab").fetchSemanticsNodes().size)
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_contact_row_+919876543210").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
    }

    @Test
    fun unlockedRealVault_shows48dpFabUpdatedEmptyCopyAndValidatesPickerSheet() {
        var savedAddress: String? = null
        var removedAddress: String? = null
        val fakeContactsResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> =
                    if (query.contains("9876")) {
                        listOf(ContactSummary(displayName = "Dr. Sharma", phoneNumber = "+91 98765-43210"))
                    } else {
                        emptyList()
                    }

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = false,
                    vaultMessages = emptyList(),
                    preRegisteredContacts = emptyList(),
                    contactsResolver = fakeContactsResolver,
                    onRegisterPrivateContact = { raw, name ->
                        savedAddress = raw
                        store.registerContact(rawAddress = raw, displayName = name, nowMillis = 5_000L)
                    },
                    onRemovePrivateContact = { removedAddress = it },
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
        composeRule.onNodeWithText("Start a private chat or add a private contact", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_new_chat_fab").assertIsDisplayed().assertHeightIsAtLeast(48.dp)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        composeRule.onNodeWithTag("private_vault_new_chat_fab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_new_chat_sheet").assertIsDisplayed()

        // Reject empty input
        composeRule.onNodeWithTag("private_vault_save_contact_only_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_contact_phone_error", useUnmergedTree = true).assertIsDisplayed()

        // Enter formatted number and verify canonical preview via SenderAddressNormalizer
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("09876543210")
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_contact_canonical_preview")
            .assertIsDisplayed()
            .assertTextContains("+919876543210", substring = true)

        composeRule.onNodeWithTag("private_vault_save_contact_only_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { savedAddress != null }
        assertEquals("+919876543210", savedAddress)
        assertEquals(null, removedAddress)
    }

    @Test
    fun startPrivateChat_opensVaultScopedComposerAndDispatchesOutboundMessage() {
        var sentThread: PrivateVaultThreadSummary? = null
        var sentBody: String? = null

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = false,
                    vaultMessages = emptyList(),
                    isDefaultSmsApp = true,
                    onRegisterPrivateContact = { raw, name ->
                        store.registerContact(rawAddress = raw, displayName = name, nowMillis = 9_000L)
                    },
                    onSendVaultReply = { thread, body, _ ->
                        sentThread = thread
                        sentBody = body
                        OutboundSmsResult.Sent(listOf(Uri.parse("content://privatesms/vault/sms/1")))
                    },
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_new_chat_fab").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("+91 98765-43210")
        composeRule.onNodeWithTag("private_vault_contact_name_input").performScrollTo().performTextInput("Alex")
        composeRule.onNodeWithTag("private_vault_start_chat_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_conversation_screen").fetchSemanticsNodes().isNotEmpty()
        }

        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_conversation_empty_state").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Encrypted first message")
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { sentThread != null }

        assertEquals("+919876543210", sentThread?.normalizedAddress)
        assertEquals(0L, sentThread?.threadId)
        assertEquals("Encrypted first message", sentBody)
    }

    @Test
    @Config(fontScale = 2.0f, qualifiers = "w390dp-h844dp-xxhdpi")
    fun preRegisteredContactRowAndPickerSheet_reflowCleanlyAt200PercentFontScale() {
        var removedNormalized: String? = null
        val contact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Confidential Lawyer",
                createdAtMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = false,
                    vaultMessages = emptyList(),
                    preRegisteredContacts = listOf(contact),
                    onRemovePrivateContact = { removedNormalized = it },
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_contacts_section_header").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_contact_row_+919876543210").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_remove_contact_btn_+919876543210").assertHeightIsAtLeast(48.dp).performClick()
        composeRule.waitForIdle()
        assertEquals("+919876543210", removedNormalized)

        composeRule.onNodeWithTag("private_vault_new_chat_fab").performClick()
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_start_chat_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule
            .onNodeWithTag("private_vault_save_contact_only_btn")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))
    }

    @Test
    fun preRegisteredContactRow_exposesSiblingOpenAndRemoveButtonsWithoutNestedSemantics() {
        var openCount = 0
        var removeCount = 0
        val contact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Confidential Lawyer",
                createdAtMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultPreRegisteredContactRow(
                    contact = contact,
                    onOpenChat = { openCount++ },
                    onRemoveRule = { removeCount++ },
                )
            }
        }
        composeRule.waitForIdle()

        val rowNode =
            composeRule
                .onNodeWithTag("private_vault_contact_row_+919876543210")
                .assertIsDisplayed()
                .assert(!hasClickAction())
                .fetchSemanticsNode()

        val openNode =
            composeRule
                .onNodeWithTag("private_vault_open_contact_btn_+919876543210")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(hasClickAction())
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .assert(
                    SemanticsMatcher.expectValue(
                        SemanticsProperties.ContentDescription,
                        listOf("Open private chat with Confidential Lawyer"),
                    ),
                ).fetchSemanticsNode()

        assertFalse(SemanticsProperties.Text in openNode.config)

        val removeNode =
            composeRule
                .onNodeWithTag("private_vault_remove_contact_btn_+919876543210")
                .assertIsDisplayed()
                .assertHeightIsAtLeast(48.dp)
                .assert(hasClickAction())
                .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
                .fetchSemanticsNode()

        assertFalse(openNode.id == removeNode.id)
        assertFalse(openNode.children.any { it.id == removeNode.id })
        assertFalse(removeNode.children.any { it.id == openNode.id })
        assertTrue(rowNode.children.any { it.id == openNode.id })
        assertTrue(rowNode.children.any { it.id == removeNode.id })

        composeRule.onNodeWithTag("private_vault_open_contact_btn_+919876543210").performClick()
        composeRule.onNodeWithTag("private_vault_remove_contact_btn_+919876543210").performClick()
        composeRule.waitForIdle()
        assertEquals(1, openCount)
        assertEquals(1, removeCount)
    }

    @Test
    fun preRegisteredContactRow_withoutRemoveAction_spansFullRowWidthWithoutTrailingSpacing() {
        val contact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Confidential Lawyer",
                createdAtMillis = 1_000L,
            )

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultPreRegisteredContactRow(
                    contact = contact,
                    onOpenChat = {},
                    onRemoveRule = null,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            0,
            composeRule.onAllNodesWithTag("private_vault_remove_contact_btn_+919876543210").fetchSemanticsNodes().size,
        )
        val rowBounds =
            composeRule
                .onNodeWithTag("private_vault_contact_row_+919876543210")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val openBounds =
            composeRule
                .onNodeWithTag("private_vault_open_contact_btn_+919876543210")
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertEquals(rowBounds.width, openBounds.width, 2f)
    }

    @Test
    @Config(fontScale = 2.0f, qualifiers = "w320dp-h844dp-xxhdpi")
    fun preRegisteredContactRowAndSuggestions_at200PercentFontScale_wrapWithoutTruncation() {
        val shortContact =
            VaultPreRegisteredContact("+919876543210", "+91 98765-43210", "Alex", 1_000L)
        val longContact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543211",
                displayAddress = "+91 98765-43211",
                displayName = "Dr. Krishnamurthy Venkataraman Senior Legal Counsel And Estate Advisor",
                createdAtMillis = 2_000L,
            )
        val longSuggestionName = "Dr. Krishnamurthy Venkataraman Senior Legal Counsel"
        val resolver =
            fakeSearchResolver { query ->
                if (query.contains("9876")) {
                    listOf(ContactSummary(longSuggestionName, "+91 98765-43210 ext 889900112233"))
                } else {
                    emptyList()
                }
            }

        var showSheet by mutableStateOf(false)
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Column {
                    PrivateVaultPreRegisteredContactRow(shortContact, onOpenChat = {}, onRemoveRule = {})
                    PrivateVaultPreRegisteredContactRow(longContact, onOpenChat = {}, onRemoveRule = {})
                    if (showSheet) {
                        PrivateVaultNewChatSheet(
                            contactsResolver = resolver,
                            isBusy = false,
                            onDismiss = { showSheet = false },
                            onStartPrivateChat = { _, _ -> },
                            onSavePrivateContactOnly = { _, _ -> },
                            ioDispatcher = Dispatchers.Main.immediate,
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        assertTrue(nodeHeight("private_vault_contact_row_+919876543211") > nodeHeight("private_vault_contact_row_+919876543210") * 1.5f)

        showSheet = true
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("9876")
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("private_vault_contact_suggestion_0").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("private_vault_contact_suggestion_0").performScrollTo().assertIsDisplayed()

        val titleNode = composeRule.onNodeWithText(longSuggestionName, useUnmergedTree = true).fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        assertEquals(true, titleNode.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts))
        assertTrue(layouts.isNotEmpty() && !layouts.first().hasVisualOverflow && layouts.first().lineCount > 1)
    }

    @Test
    fun newChatSheet_announcesSuggestionCountsPolitelyAndHidesWhenZeroOrCleared() {
        val fakeContactsResolver =
            object : ContactsResolver {
                override fun hasReadContactsPermission(): Boolean = true

                override fun lookupByPhoneNumber(address: String): ContactSummary? = null

                override fun searchContacts(
                    query: String,
                    limit: Int,
                ): List<ContactSummary> =
                    when {
                        query.contains("9876") ->
                            listOf(
                                ContactSummary(displayName = "Dr. Sharma", phoneNumber = "+91 98765-43210"),
                                ContactSummary(displayName = "Anita Rao", phoneNumber = "+91 98765-00001"),
                            )
                        query.contains("7777") ->
                            listOf(
                                ContactSummary(displayName = "Ravi Patel", phoneNumber = "+91 77770-12345"),
                            )
                        else -> emptyList()
                    }

                override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultNewChatSheet(
                    contactsResolver = fakeContactsResolver,
                    isBusy = false,
                    onDismiss = {},
                    onStartPrivateChat = { _, _ -> },
                    onSavePrivateContactOnly = { _, _ -> },
                    ioDispatcher = Dispatchers.Main.immediate,
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            0,
            composeRule.onAllNodesWithTag("private_vault_contact_suggestions_status").fetchSemanticsNodes().size,
        )

        // Two matches -> polite live region announces plural count.
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("9876")
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_contact_suggestions_status")
            .assertIsDisplayed()
            .assertTextContains("2 matching contacts", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // One match -> polite live region announces singular count.
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("7777")
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitForIdle()
        composeRule
            .onNodeWithTag("private_vault_contact_suggestions_status")
            .assertIsDisplayed()
            .assertTextContains("1 matching contact", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        // Zero matches -> status node is hidden to prevent stale announcements.
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("0000")
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("private_vault_contact_suggestions_status").fetchSemanticsNodes().size,
        )

        // Re-match then clear phone field -> status node is hidden.
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextClearance()
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("9876")
        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_contact_suggestions_status").assertIsDisplayed()

        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextClearance()
        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("private_vault_contact_suggestions_status").fetchSemanticsNodes().size,
        )
    }

    @Test
    fun newChatSheet_debouncesRapidContactSearchKeystrokesAndClearsImmediatelyOnBlank() {
        val searchQueries = mutableListOf<String>()
        val countingResolver =
            fakeSearchResolver { query ->
                searchQueries += query
                if (query.contains("98765")) {
                    listOf(ContactSummary(displayName = "Dr. Sharma", phoneNumber = "+91 98765-43210"))
                } else {
                    emptyList()
                }
            }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultNewChatSheet(
                    contactsResolver = countingResolver,
                    isBusy = false,
                    onDismiss = {},
                    onStartPrivateChat = { _, _ -> },
                    onSavePrivateContactOnly = { _, _ -> },
                    searchDebounceMs = VAULT_SEARCH_DEBOUNCE_MS,
                    ioDispatcher = Dispatchers.Main.immediate,
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        for (digit in listOf("9", "8", "7", "6", "5")) {
            composeRule.onNodeWithTag("private_vault_contact_phone_input").performTextInput(digit)
            composeRule.mainClock.advanceTimeBy(40L)
        }
        assertTrue("Expected rapid keystrokes to be coalesced before debounce elapses", searchQueries.isEmpty())

        composeRule.mainClock.advanceTimeBy(VAULT_SEARCH_DEBOUNCE_MS + 50L)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertEquals(listOf("98765"), searchQueries)
        composeRule.onNodeWithTag("private_vault_contact_suggestion_0").performScrollTo().assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performTextClearance()
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.mainClock.advanceTimeByFrame()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_contact_suggestion_0").fetchSemanticsNodes().size)
        assertEquals(1, searchQueries.size)
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun newChatSheetHost_rendersSaveFailureInlineWithAssertiveLiveRegionAndClearsOnEditOrSuccess() {
        val transientMessages = mutableListOf<String>()
        var shouldFailSave = true
        var dismissed = false
        val saveFailedMsg = "Couldn't save private contact right now. Please try again."

        composeRule.setContent {
            var isBusy by remember { mutableStateOf(false) }
            var visible by remember { mutableStateOf(true) }
            MySmsTheme(darkTheme = false) {
                if (visible) {
                    PrivateVaultNewChatSheetHost(
                        contactsResolver = null,
                        isBusy = isBusy,
                        contactSavedStatusMsg = "Private contact rule saved.",
                        contactSaveFailedMsg = saveFailedMsg,
                        onRegisterPrivateContact = { raw, name ->
                            if (shouldFailSave) {
                                VaultPreRegisteredContactSaveResult(null, VaultContactValidationError.INVALID_ADDRESS)
                            } else {
                                store.registerContact(rawAddress = raw, displayName = name, nowMillis = 7_000L)
                            }
                        },
                        onSetBusy = { isBusy = it },
                        onDismiss = {
                            dismissed = true
                            visible = false
                        },
                        onOpenComposerForContact = {},
                        onBeginExternalPickerHandoff = {},
                        onEndExternalPickerHandoff = {},
                        onShowTransientMessage = { transientMessages.add(it) },
                        onUserInteraction = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_contact_phone_input").performScrollTo().performTextInput("+91 98765-43210")
        composeRule.onNodeWithTag("private_vault_save_contact_only_btn").performScrollTo().performClick()
        waitForTagPresent("private_vault_new_chat_error_banner")

        composeRule
            .onNodeWithTag("private_vault_new_chat_error_banner")
            .performScrollTo()
            .assertIsDisplayed()
            .assertTextContains(saveFailedMsg, substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        assertTrue(transientMessages.isEmpty() && !dismissed)

        composeRule.onNodeWithTag("private_vault_contact_name_input").performScrollTo().performTextInput("Advisor")
        composeRule.waitForIdle()
        assertEquals(0, composeRule.onAllNodesWithTag("private_vault_new_chat_error_banner").fetchSemanticsNodes().size)

        composeRule.onNodeWithTag("private_vault_save_contact_only_btn").performScrollTo().performClick()
        waitForTagPresent("private_vault_new_chat_error_banner")
        composeRule.onNodeWithTag("private_vault_new_chat_error_banner").performScrollTo().assertIsDisplayed()

        shouldFailSave = false
        composeRule.onNodeWithTag("private_vault_save_contact_only_btn").performScrollTo().performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) { dismissed }
        assertTrue(dismissed && composeRule.onAllNodesWithTag("private_vault_new_chat_sheet").fetchSemanticsNodes().isEmpty())
        assertEquals(listOf("Private contact rule saved."), transientMessages)
    }

    private fun waitForTagPresent(tag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun nodeHeight(tag: String): Float =
        composeRule
            .onNodeWithTag(tag)
            .fetchSemanticsNode()
            .boundsInRoot.height

    private fun fakeSearchResolver(onSearch: (String) -> List<ContactSummary>): ContactsResolver =
        object : ContactsResolver {
            override fun hasReadContactsPermission(): Boolean = true

            override fun lookupByPhoneNumber(address: String): ContactSummary? = null

            override fun searchContacts(
                query: String,
                limit: Int,
            ): List<ContactSummary> = onSearch(query)

            override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
        }
}
