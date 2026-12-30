package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.font.FontWeight
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SignatureSettings
import com.mysmsapp.privatesms.core.common.SmsSegmentWarningLevel
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.telephony.SmsSegmentCounter
import com.mysmsapp.privatesms.core.telephony.custody.OutboundSmsResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class PrivateVaultComposerCounterAndSignatureUiTest {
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
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain = RuleChain.outerRule(setupRule).around(composeRule)

    private val sampleMeta =
        MessageMetaRecord(
            messageMetaId = 201L,
            threadId = 20L,
            address = "+15552223333",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = "Jordan",
            previewSummary = "Private hello",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
            isOutbound = false,
        )

    private val sampleThread =
        PrivateVaultThreadSummary(
            threadKey = "addr:+15552223333",
            threadId = 20L,
            address = "+15552223333",
            normalizedAddress = "+15552223333",
            displayTitle = "Jordan",
            latestMessage = sampleMeta,
            messages = listOf(sampleMeta),
            replyAddress = "+15552223333",
        )

    @Test
    fun accentedDraftWithSimpleCharactersEnabled_reportsGsm7StandardSegmentCount() {
        var simpleChars by mutableStateOf(true)
        val accentedDraft = "Crème brûlée “hello”"

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = accentedDraft,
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
                    simpleCharactersEnabled = simpleChars,
                )
            }
        }

        val expectedGsm7 = SmsSegmentCounter.calculate("Creme brulee \"hello\"").formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithTag("vault_composer_char_counter").assertIsDisplayed().assertTextContains(expectedGsm7)

        composeRule.runOnIdle { simpleChars = false }
        val expectedUcs2 = SmsSegmentCounter.calculate(accentedDraft).formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithTag("vault_composer_char_counter").assertTextContains(expectedUcs2)
    }

    @Test
    fun counterWarningStyles_applyErrorSemiBoldForUcs2AndTertiaryForMultipartAndNearBoundary() {
        var draft by mutableStateOf("Hello \uD83D\uDE00")
        var errorColor = Color.Unspecified
        var tertiaryColor = Color.Unspecified
        var normalColor = Color.Unspecified

        composeRule.setContent {
            MySmsTheme {
                errorColor = MaterialTheme.colorScheme.error
                tertiaryColor = MaterialTheme.colorScheme.tertiary
                normalColor = MaterialTheme.colorScheme.onSurfaceVariant
                PrivateVaultConversationScreen(
                    thread = sampleThread,
                    messages = emptyList(),
                    isLoading = false,
                    draftText = draft,
                    onDraftChange = { draft = it },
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
                )
            }
        }

        assertCounterStyle(expectedColor = errorColor, expectedWeight = FontWeight.SemiBold, expectPoliteLiveRegion = true)

        composeRule.runOnIdle { draft = "A".repeat(170) }
        assertCounterStyle(expectedColor = tertiaryColor, expectedWeight = FontWeight.SemiBold, expectPoliteLiveRegion = true)

        composeRule.runOnIdle { draft = "A".repeat(145) }
        assertCounterStyle(expectedColor = tertiaryColor, expectedWeight = FontWeight.Medium, expectPoliteLiveRegion = true)

        composeRule.runOnIdle { draft = "Short note" }
        assertCounterStyle(expectedColor = normalColor, expectedWeight = FontWeight.Normal, expectPoliteLiveRegion = false)
    }

    @Test
    fun hidingSignatureForSession_updatesSegmentCounterAndDispatchedPayload() {
        val dispatched = mutableListOf<Pair<String, Boolean>>()
        val signature = "-- Sent from Vault"

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = true,
                    vaultMessages = listOf(sampleMeta),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = {},
                    onMoveVaultMessageToTrash = {},
                    isDefaultSmsApp = true,
                    signatureSettings = SignatureSettings(isEnabled = true, globalSignature = signature),
                    onSendVaultReplyWithSignatureOption = { _, body, _, includeSignature ->
                        dispatched += body to includeSignature
                        OutboundSmsResult.Sent(emptyList())
                    },
                )
            }
        }

        composeRule.onNodeWithTag("vault_item_201").performClick()
        composeRule.onNodeWithTag("vault_composer_signature_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Meet at 9")

        val withSigSummary = SmsSegmentCounter.calculate("Meet at 9\n$signature").formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithTag("vault_composer_char_counter").assertTextContains(withSigSummary)

        composeRule.onNodeWithTag("vault_composer_signature_hide_btn").performClick()
        composeRule.onNodeWithTag("vault_composer_signature_hidden_row").assertIsDisplayed()
        val withoutSigSummary = SmsSegmentCounter.calculate("Meet at 9").formatUserSummary(includeRemaining = true)
        composeRule.onNodeWithTag("vault_composer_char_counter").assertTextContains(withoutSigSummary)

        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Meet at 9" to false), dispatched)

        composeRule.onNodeWithTag("vault_composer_signature_show_btn").performClick()
        composeRule.onNodeWithTag("vault_composer_signature_preview").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_composer_input").performTextInput("Second note")
        composeRule.onNodeWithTag("vault_composer_send_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf("Meet at 9" to false, "Second note" to true), dispatched)
    }

    @Test
    fun resolveVaultCounterStyle_coversAllWarningLevels() {
        var ucs2: Pair<Color, FontWeight>? = null
        var multipart: Pair<Color, FontWeight>? = null
        var near: Pair<Color, FontWeight>? = null
        var normal: Pair<Color, FontWeight>? = null
        var errorColor = Color.Unspecified
        var tertiaryColor = Color.Unspecified
        var onSurfaceVariant = Color.Unspecified

        composeRule.setContent {
            MySmsTheme {
                errorColor = MaterialTheme.colorScheme.error
                tertiaryColor = MaterialTheme.colorScheme.tertiary
                onSurfaceVariant = MaterialTheme.colorScheme.onSurfaceVariant
                ucs2 = resolveVaultCounterStyle(SmsSegmentWarningLevel.UCS2, isNearSegmentBoundary = false)
                multipart = resolveVaultCounterStyle(SmsSegmentWarningLevel.MULTIPART, isNearSegmentBoundary = false)
                near = resolveVaultCounterStyle(SmsSegmentWarningLevel.NONE, isNearSegmentBoundary = true)
                normal = resolveVaultCounterStyle(SmsSegmentWarningLevel.NONE, isNearSegmentBoundary = false)
            }
        }

        assertEquals(errorColor to FontWeight.SemiBold, ucs2)
        assertEquals(tertiaryColor to FontWeight.SemiBold, multipart)
        assertEquals(tertiaryColor to FontWeight.Medium, near)
        assertEquals(onSurfaceVariant to FontWeight.Normal, normal)
    }

    private fun assertCounterStyle(
        expectedColor: Color,
        expectedWeight: FontWeight,
        expectPoliteLiveRegion: Boolean,
    ) {
        val node = composeRule.onNodeWithTag("vault_composer_char_counter")
        node.assertIsDisplayed()
        val semanticsNode = node.fetchSemanticsNode()
        val layouts = mutableListOf<TextLayoutResult>()
        val action = semanticsNode.config[SemanticsActions.GetTextLayoutResult].action
        assertTrue(action?.invoke(layouts) == true)
        val style = layouts.first().layoutInput.style
        assertEquals(expectedColor, style.color)
        assertEquals(expectedWeight, style.fontWeight)
        assertFalse(SemanticsActions.OnClick in semanticsNode.config)
        if (expectPoliteLiveRegion) {
            node.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        } else {
            assertNull(semanticsNode.config.getOrElseNullable(SemanticsProperties.LiveRegion) { null })
        }
    }
}
