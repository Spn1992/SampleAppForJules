package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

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
        composeRule.waitForIdle()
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
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_conversation_empty_state").assertIsDisplayed()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(composeRule.activity.window))

        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Encrypted first message")
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitForIdle()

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
}
