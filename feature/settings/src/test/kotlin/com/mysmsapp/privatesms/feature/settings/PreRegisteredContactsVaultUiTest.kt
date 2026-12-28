package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContact
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PreRegisteredContactsVaultUiTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun sampleVaultedMessage(
        id: Long = 101L,
        address: String = "+919876543210",
        displayTitle: String = "Confidential Lawyer",
    ): MessageMetaRecord =
        MessageMetaRecord(
            messageMetaId = id,
            threadId = 10L,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = displayTitle,
            previewSummary = "Encrypted legal update",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )

    @Test
    fun unlockedRealVault_showsActivePreRegisteredRuleForExistingThreadAndRemovesRuleOnly() {
        val contact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Confidential Lawyer",
                createdAtMillis = 1_000L,
            )
        val vaultedMessage = sampleVaultedMessage()
        var preRegisteredContacts by mutableStateOf(listOf(contact))
        val removedAddresses = mutableListOf<String>()

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = false,
                    vaultMessages = listOf(vaultedMessage),
                    preRegisteredContacts = preRegisteredContacts,
                    onRemovePrivateContact = { normalized ->
                        removedAddresses += normalized
                        preRegisteredContacts =
                            preRegisteredContacts.filterNot { it.normalizedAddress == normalized }
                    },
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
        composeRule.onNodeWithTag("vault_item_101").performScrollTo().assertIsDisplayed()
        composeRule
            .onNodeWithTag("vault_thread_auto_vault_rule_101", useUnmergedTree = true)
            .assertIsDisplayed()

        composeRule
            .onNodeWithTag("private_vault_remove_contact_btn_+919876543210")
            .performScrollTo()
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
            .performClick()
        composeRule.waitForIdle()

        assertEquals(listOf("+919876543210"), removedAddresses)
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("private_vault_contact_row_+919876543210").fetchSemanticsNodes().size,
        )
        assertEquals(
            0,
            composeRule
                .onAllNodesWithTag("vault_thread_auto_vault_rule_101", useUnmergedTree = true)
                .fetchSemanticsNodes()
                .size,
        )
        composeRule.onNodeWithTag("vault_item_101").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun decoyMode_hidesPreRegisteredRulesAndExistingVaultMessages() {
        val contact =
            VaultPreRegisteredContact(
                normalizedAddress = "+919876543210",
                displayAddress = "+91 98765-43210",
                displayName = "Confidential Lawyer",
                createdAtMillis = 1_000L,
            )
        val vaultedMessage = sampleVaultedMessage()
        var removeCalls = 0

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    isDecoyMode = true,
                    vaultMessages = listOf(vaultedMessage),
                    preRegisteredContacts = listOf(contact),
                    onRemovePrivateContact = { removeCalls++ },
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                )
            }
        }
        composeRule.waitForIdle()

        assertEquals(
            0,
            composeRule.onAllNodesWithTag("private_vault_contact_row_+919876543210").fetchSemanticsNodes().size,
        )
        assertEquals(
            0,
            composeRule.onAllNodesWithTag("vault_thread_auto_vault_rule_101").fetchSemanticsNodes().size,
        )
        assertEquals(0, composeRule.onAllNodesWithTag("vault_item_101").fetchSemanticsNodes().size)
        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
        assertEquals(0, removeCalls)
    }
}
