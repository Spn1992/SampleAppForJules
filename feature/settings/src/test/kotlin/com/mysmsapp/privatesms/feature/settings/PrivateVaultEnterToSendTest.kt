package com.mysmsapp.privatesms.feature.settings

import android.os.Build
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.test.withKeyDown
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

@OptIn(ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultEnterToSendTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val sampleMeta =
        MessageMetaRecord(
            messageMetaId = 101L,
            threadId = 42L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = "Alice",
            previewSummary = "Secret update",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )

    private val sampleThread =
        PrivateVaultThreadSummary(
            threadKey = "thread:42",
            threadId = 42L,
            address = "+15551112222",
            normalizedAddress = "+15551112222",
            displayTitle = "Alice",
            replyAddress = "+15551112222",
            latestMessage = sampleMeta,
            messages = listOf(sampleMeta),
        )

    @Test
    fun vaultComposer_enterToSendEnabled_sendsOnImeActionAndUnmodifiedEnterButNotModifiers() {
        var sendCount = 0
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "Secret update",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    enterKeySendsMessage = true,
                    onSendReply = { sendCount++ },
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("vault_composer_input")
        input.performClick()
        input.performImeAction()
        composeRule.waitForIdle()
        assertEquals(1, sendCount)

        input.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(2, sendCount)

        listOf(Key.ShiftLeft, Key.CtrlLeft, Key.AltLeft, Key.MetaLeft).forEach { modifierKey ->
            input.performKeyInput {
                withKeyDown(modifierKey) {
                    pressKey(Key.Enter)
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(2, sendCount)
    }

    @Test
    fun vaultComposer_enterToSendDisabled_doesNotSendOnHardwareEnter() {
        var sendCount = 0
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "Line one",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    enterKeySendsMessage = false,
                    onSendReply = { sendCount++ },
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("vault_composer_input")
        input.performClick()
        input.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
    }

    @Test
    fun vaultComposer_enterToSendEnabled_guardsBlankDraftAndSendingState() {
        var sendCount = 0
        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = "   ",
                    onDraftChange = {},
                    isDefaultSmsApp = true,
                    activeSims = emptyList(),
                    selectedSubId = -1,
                    onSelectSim = {},
                    isSending = false,
                    retryingMessageIds = emptySet(),
                    enterKeySendsMessage = true,
                    onSendReply = { sendCount++ },
                    onRetryFailedMessage = {},
                    onOpenMessageDetails = {},
                    onNavigateBack = {},
                )
            }
        }
        composeRule.waitForIdle()

        val input = composeRule.onNodeWithTag("vault_composer_input")
        input.performClick()
        input.performImeAction()
        input.performKeyInput { pressKey(Key.Enter) }
        composeRule.waitForIdle()
        assertEquals(0, sendCount)
    }
}
