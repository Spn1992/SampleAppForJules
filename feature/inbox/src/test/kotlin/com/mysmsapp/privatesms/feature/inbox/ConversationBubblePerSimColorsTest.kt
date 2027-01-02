package com.mysmsapp.privatesms.feature.inbox

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.SimChipColors
import com.mysmsapp.privatesms.core.designsystem.component.SimColorResolver
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreference
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.SmsDeliveryReportStatus
import com.mysmsapp.privatesms.intelligence.rules.TraiHeaderParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class ConversationBubblePerSimColorsTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val lightIncomingBg = Color(0xFFECEBE7)
    private val darkIncomingBg = Color(0xFF282B29)
    private val lightOutboundBg = Color(0xFFB7F0E9)
    private val darkOutboundBg = Color(0xFF00504B)
    private val lightOutboundContent = Color(0xFF00201E)
    private val darkOutboundContent = Color(0xFFA7F3EB)
    private val lightErrorBg = Color(0xFFFFDAD6)
    private val darkErrorBg = Color(0xFF93000A)
    private val lightOnError = Color(0xFF410002)
    private val darkOnError = Color(0xFFFFDAD6)

    private val sim1Teal =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = true,
            iconTintArgb = 0xFF00796B.toInt(),
        )

    private val sim2Indigo =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            carrierName = "Jio",
            displayName = "Jio",
            isDefaultSms = false,
            iconTintArgb = 0xFF3949AB.toInt(),
        )

    @Test
    fun `InboxSimColorResolver disambiguates colliding OEM tints and meets WCAG AA across bubble surfaces`() {
        val collidingTint = 0xFF1976D2.toInt()
        val collidingSims =
            listOf(
                sim1Teal.copy(iconTintArgb = collidingTint),
                sim2Indigo.copy(iconTintArgb = collidingTint),
            )

        for (isDark in listOf(false, true)) {
            val incomingBg = if (isDark) darkIncomingBg else lightIncomingBg
            val resolved =
                InboxSimColorResolver.resolveColorsForSims(
                    availableSims = collidingSims,
                    surfaceColor = incomingBg,
                    isDarkTheme = isDark,
                )
            val sim1Colors = requireNotNull(resolved[1]) { "Expected SIM 1 resolved colors" }
            val sim2Colors = requireNotNull(resolved[2]) { "Expected SIM 2 resolved colors" }
            assertNotEquals(
                "Colliding OEM iconTint values must produce distinct colors for SIM 1 and SIM 2 (isDark=$isDark)",
                sim1Colors.containerColor,
                sim2Colors.containerColor,
            )
            assertBubbleSurfaceContrasts("SIM 1", sim1Colors, isDark)
            assertBubbleSurfaceContrasts("SIM 2", sim2Colors, isDark)
        }
    }

    private fun assertBubbleSurfaceContrasts(
        label: String,
        colors: SimChipColors,
        isDark: Boolean,
    ) {
        val incomingBg = if (isDark) darkIncomingBg else lightIncomingBg
        val outboundBg = if (isDark) darkOutboundBg else lightOutboundBg
        val failedBg = if (isDark) darkErrorBg else lightErrorBg
        val fallbackOutbound = if (isDark) darkOutboundContent else lightOutboundContent
        val fallbackFailed = if (isDark) darkOnError else lightOnError

        val incomingTextRatio = SimColorResolver.contrastRatio(colors.contentColor, colors.containerColor)
        assertTrue(
            "$label incoming badge text contrast ($incomingTextRatio) must be >= 4.5 (isDark=$isDark)",
            incomingTextRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
        val incomingBorderRatio = SimColorResolver.contrastRatio(colors.borderColor, incomingBg)
        assertTrue(
            "$label incoming badge border contrast ($incomingBorderRatio) must be >= 3.0 (isDark=$isDark)",
            incomingBorderRatio >= SimColorResolver.MIN_BORDER_CONTRAST_RATIO,
        )

        val outboundTextColor = InboxSimColorResolver.resolveContrastTextColor(colors, outboundBg, fallbackOutbound)
        val outboundRatio = SimColorResolver.contrastRatio(outboundTextColor, outboundBg)
        assertTrue(
            "$label outbound sent text contrast ($outboundRatio) must be >= 4.5 (isDark=$isDark)",
            outboundRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )

        val failedTextColor = InboxSimColorResolver.resolveContrastTextColor(colors, failedBg, fallbackFailed)
        val failedRatio = SimColorResolver.contrastRatio(failedTextColor, failedBg)
        assertTrue(
            "$label outbound failed text contrast ($failedRatio) must be >= 4.5 (isDark=$isDark)",
            failedRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
        )
    }

    @Test
    fun `InboxSimColorResolver guarantees WCAG AA contrast even for extreme OEM tint values`() {
        val extremeTints =
            listOf(
                0xFFFFFF00.toInt(), // Pure yellow
                0xFF00FFFF.toInt(), // Bright cyan
                0xFF0A0A30.toInt(), // Very dark navy
                0xFFFFFFFF.toInt(), // Pure white
                0xFF000000.toInt(), // Pure black
                0, // Zero -> fallback slot palette
            )
        for (isDark in listOf(false, true)) {
            val surfaces =
                if (isDark) {
                    listOf(darkIncomingBg, darkOutboundBg, darkErrorBg)
                } else {
                    listOf(lightIncomingBg, lightOutboundBg, lightErrorBg)
                }
            for (surface in surfaces) {
                for (tint in extremeTints) {
                    val simColors =
                        InboxSimColorResolver.resolveBubbleSimColors(
                            simLabel = "SIM 1",
                            simIconTint = tint,
                            simSlotIndex = 0,
                            surfaceColor = surface,
                            isDarkTheme = isDark,
                        )
                    assertNotNull(simColors)
                    val badgeRatio = SimColorResolver.contrastRatio(simColors!!.contentColor, simColors.containerColor)
                    assertTrue(
                        "Badge contrast ($badgeRatio) must be >= 4.5 for tint=0x${tint.toString(16)} isDark=$isDark",
                        badgeRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
                    )
                    val textOnBubble =
                        InboxSimColorResolver.resolveContrastTextColor(
                            simColors = simColors,
                            bubbleContainerColor = surface,
                            fallback = if (isDark) Color.White else Color.Black,
                        )
                    val bubbleRatio = SimColorResolver.contrastRatio(textOnBubble, surface)
                    assertTrue(
                        "Bubble text contrast ($bubbleRatio) must be >= 4.5 for tint=0x${tint.toString(16)} isDark=$isDark",
                        bubbleRatio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO,
                    )
                }
            }
        }
        assertNull(
            InboxSimColorResolver.resolveBubbleSimColors(
                simLabel = "",
                surfaceColor = lightIncomingBg,
                isDarkTheme = false,
            ),
        )
    }

    @Test
    fun `IncomingBubbleFooter renders tinted SIM badge when dual-SIM label is provided and omits it when null`() {
        val dualSimMessage = sampleEvaluatedSms(id = "in-dual-1", body = "Hi from SIM 2", time = "10:12 AM")
        val singleSimMessage = sampleEvaluatedSms(id = "in-single-1", body = "Hi on single SIM", time = "10:13 AM")

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Surface {
                    Column(modifier = Modifier.width(288.dp).padding(12.dp)) {
                        IncomingBubbleFooter(
                            item = dualSimMessage,
                            isStarred = false,
                            isOtpMessage = false,
                            extractedOtpCode = null,
                            otpCopied = false,
                            metaColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onCopyOtpClick = {},
                            simLabel = "SIM 2",
                            simIconTint = sim2Indigo.iconTintArgb,
                            simSlotIndex = 1,
                        )
                        IncomingBubbleFooter(
                            item = singleSimMessage,
                            isStarred = false,
                            isOtpMessage = false,
                            extractedOtpCode = null,
                            otpCopied = false,
                            metaColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            onCopyOtpClick = {},
                            simLabel = null,
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("incoming_sim_indicator_in-dual-1").assertIsDisplayed()
        composeRule.onNodeWithText("SIM 2").assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sim_indicator_in-single-1").assertDoesNotExist()
        composeRule.onNodeWithText(SmsCategory.PERSONAL.displayName).assertDoesNotExist()
        composeRule.onNodeWithText("10:12 AM").assertIsDisplayed()
        composeRule.onNodeWithText("10:13 AM").assertIsDisplayed()
    }

    @Test
    fun `OutboundSentFooter and OutboundFailedFooter render per-SIM icon and preserve visible text labels`() {
        val sentMsg = sampleEvaluatedSms(id = "out-sent-1", body = "Sent on SIM 1", time = "10:15 AM")
        val sentNoSimMsg = sampleEvaluatedSms(id = "out-sent-nosim", body = "Sent single SIM", time = "10:16 AM")

        composeRule.setContent {
            MySmsTheme(darkTheme = true) {
                Surface {
                    Column(modifier = Modifier.width(288.dp).padding(12.dp)) {
                        OutboundSentFooter(
                            item = sentMsg,
                            meta =
                                OutboundMessageMeta(
                                    providerUri = "content://sms/1",
                                    status = OutboundMessageStatus.SENT,
                                    simLabel = "SIM 1",
                                    subscriptionId = 1,
                                    simIconTint = sim1Teal.iconTintArgb,
                                    simSlotIndex = 0,
                                ),
                            isStarred = false,
                            metaColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        OutboundSentFooter(
                            item = sentNoSimMsg,
                            meta =
                                OutboundMessageMeta(
                                    providerUri = "content://sms/2",
                                    status = OutboundMessageStatus.SENT,
                                    simLabel = null,
                                ),
                            isStarred = false,
                            metaColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        )
                        OutboundFailedFooter(
                            messageId = "out-failed-2",
                            meta =
                                OutboundMessageMeta(
                                    providerUri = "content://sms/3",
                                    status = OutboundMessageStatus.FAILED,
                                    simLabel = "SIM 2",
                                    subscriptionId = 2,
                                    simIconTint = sim2Indigo.iconTintArgb,
                                    simSlotIndex = 1,
                                ),
                            mmsMeta = null,
                            onRetryClick = {},
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithTag("outbound_sim_indicator_out-sent-1").assertIsDisplayed()
        composeRule.onNodeWithText("10:15 AM · SIM 1 · Sent").assertIsDisplayed()
        composeRule.onNodeWithTag("outbound_sim_indicator_out-sent-nosim").assertDoesNotExist()
        composeRule.onNodeWithText("10:16 AM · Sent").assertIsDisplayed()
        composeRule.onNodeWithTag("outbound_failed_sim_indicator_out-failed-2").assertIsDisplayed()
        composeRule.onNodeWithText("Failed to send · SIM 2").assertIsDisplayed()
    }

    @Test
    fun `ConversationMoveRuleScreen renders dual-SIM tinted bubbles and SIM chip in light and dark themes`() {
        var selectedSubId by mutableStateOf(2)
        var darkMode by mutableStateOf(false)
        val uiState = buildDualSimConversationState(selectedSubId = selectedSubId)

        composeRule.setContent {
            MySmsTheme(darkTheme = darkMode) {
                Box(modifier = Modifier.width(390.dp).height(844.dp)) {
                    ConversationMoveRuleScreen(
                        state = uiState.copy(selectedSubscriptionId = selectedSubId),
                        onSelectSim = { selectedSubId = it },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("incoming_sim_indicator_sms:1", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sim_indicator_sms:3", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("outbound_sim_indicator_sms:2", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("10:11 AM · SIM 1 · Sent", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("outbound_failed_sim_indicator_sms:4", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithText("Failed to send · SIM 2", useUnmergedTree = true).assertIsDisplayed()

        val chipBounds = composeRule.onNodeWithTag("conversation_sim_chip").getUnclippedBoundsInRoot()
        val chipHeightDp = with(composeRule.density) { chipBounds.bottom - chipBounds.top }
        assertTrue("SIM chip height ($chipHeightDp) must be >= 48.dp", chipHeightDp >= 48.dp)
        composeRule.onNodeWithText("SIM 2 · Jio").assertIsDisplayed()

        composeRule
            .onNode(isRoot())
            .captureRoboImage(file = File("src/test/screenshots/dual_sim_conversation_bubbles_light.png"))

        composeRule.runOnIdle { darkMode = true }
        composeRule.waitForIdle()
        composeRule
            .onNode(isRoot())
            .captureRoboImage(file = File("src/test/screenshots/dual_sim_conversation_bubbles_dark.png"))

        composeRule.onNodeWithTag("conversation_sim_chip").performClick()
        composeRule.onNodeWithText("SIM 1 · Airtel").performClick()
        assertEquals(1, selectedSubId)
    }

    private fun buildDualSimConversationState(selectedSubId: Int): ConversationMoveUiState =
        ConversationMoveUiState(
            threadHeader = TraiHeaderParser.parse("Priya Nair"),
            dateLabel = "Today",
            messages =
                listOf(
                    sampleEvaluatedSms(id = "sms:1", body = "Arriving on SIM 1 — are you free for lunch?", time = "10:10 AM"),
                    sampleEvaluatedSms(id = "sms:2", body = "Yes! Sending from SIM 1 now.", time = "10:11 AM"),
                    sampleEvaluatedSms(id = "sms:3", body = "Also checking in on your work number (SIM 2).", time = "10:12 AM"),
                    sampleEvaluatedSms(id = "sms:4", body = "Retry needed on SIM 2.", time = "10:13 AM"),
                ),
            selectedMessageId = null,
            activeSheetMode = ActiveSheetMode.NONE,
            outboundMetaByMessageId =
                mapOf(
                    "sms:2" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/2",
                            status = OutboundMessageStatus.SENT,
                            simLabel = "SIM 1",
                            subscriptionId = 1,
                            simIconTint = sim1Teal.iconTintArgb,
                            simSlotIndex = 0,
                        ),
                    "sms:4" to
                        OutboundMessageMeta(
                            providerUri = "content://sms/4",
                            status = OutboundMessageStatus.FAILED,
                            simLabel = "SIM 2",
                            subscriptionId = 2,
                            simIconTint = sim2Indigo.iconTintArgb,
                            simSlotIndex = 1,
                        ),
                ),
            messageSimLabelByMessageId =
                mapOf("sms:1" to "SIM 1", "sms:2" to "SIM 1", "sms:3" to "SIM 2", "sms:4" to "SIM 2"),
            messageSubIdByMessageId = mapOf("sms:1" to 1, "sms:2" to 1, "sms:3" to 2, "sms:4" to 2),
            availableSims = listOf(sim1Teal, sim2Indigo),
            selectedSubscriptionId = selectedSubId,
            hasReadPhoneStatePermission = true,
            isSmsRoleHeld = true,
        )

    @Test
    fun `ConversationMoveRuleScreen hides incoming SIM badge on single-SIM devices`() {
        val incoming = sampleEvaluatedSms(id = "sms:single-in", body = "Single SIM message", time = "9:00 AM")
        val uiState =
            ConversationMoveUiState(
                threadHeader = TraiHeaderParser.parse("Single SIM Sender"),
                dateLabel = "Today",
                messages = listOf(incoming),
                selectedMessageId = null,
                activeSheetMode = ActiveSheetMode.NONE,
                messageSimLabelByMessageId = mapOf("sms:single-in" to "SIM 1"),
                messageSubIdByMessageId = mapOf("sms:single-in" to 1),
                availableSims = listOf(sim1Teal),
                selectedSubscriptionId = 1,
                hasReadPhoneStatePermission = true,
                isSmsRoleHeld = true,
            )

        composeRule.setContent {
            MySmsTheme {
                Box(modifier = Modifier.width(390.dp).height(640.dp)) {
                    ConversationMoveRuleScreen(state = uiState)
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Single SIM message").assertIsDisplayed()
        composeRule.onNodeWithTag("incoming_sim_indicator_sms:single-in").assertDoesNotExist()
    }

    @Test
    fun `OutboundSentFooter error pill meets WCAG AA contrast across Light Dark AMOLED and all Light ChatThemeColor presets`() {
        val errorPillContrasts = mutableMapOf<ThemePreference, Float>()
        val themes = listOf(ThemePreference.LIGHT, ThemePreference.DARK, ThemePreference.AMOLED)
        val failedMeta =
            OutboundMessageMeta(
                providerUri = "content://sms/fail",
                status = OutboundMessageStatus.SENT,
                deliveryReportStatus = SmsDeliveryReportStatus.FAILED,
                simLabel = "SIM 1",
                subscriptionId = 1,
                simIconTint = sim1Teal.iconTintArgb,
                simSlotIndex = 0,
            )
        val cases =
            ChatThemeColor.entries.map { Triple("out-fail-${it.name}", it, failedMeta) } +
                Triple("out-normal", ChatThemeColor.DEFAULT, failedMeta.copy(deliveryReportStatus = SmsDeliveryReportStatus.DELIVERED)) +
                Triple("out-large", ChatThemeColor.DEFAULT, failedMeta.copy(simLabel = "SIM 2 · Work"))
        composeRule.setContent {
            Column(modifier = Modifier.width(288.dp)) {
                themes.forEach { pref ->
                    MySmsTheme(themePreference = pref) {
                        val s = MaterialTheme.colorScheme
                        errorPillContrasts[pref] = SimColorResolver.contrastRatio(s.onErrorContainer, s.errorContainer)
                    }
                }
                MySmsTheme(themePreference = ThemePreference.LIGHT) {
                    cases.forEach { (id, preset, meta) ->
                        val palette = resolveChatBubblePalette(preset)
                        val density = if (id == "out-large") Density(LocalDensity.current.density, 2f) else LocalDensity.current
                        CompositionLocalProvider(LocalDensity provides density) {
                            Surface(color = palette.outboundContainer, modifier = Modifier.width(288.dp)) {
                                OutboundSentFooter(
                                    item = sampleEvaluatedSms(id = id, body = id, time = "10:20 AM"),
                                    meta = meta,
                                    isStarred = id == "out-fail-DEFAULT" || id == "out-large",
                                    metaColor = palette.outboundContent,
                                    bubbleContainerColor = palette.outboundContainer,
                                )
                            }
                        }
                    }
                }
            }
        }
        composeRule.waitForIdle()
        themes.forEach { pref ->
            val ratio = requireNotNull(errorPillContrasts[pref])
            assertTrue("Expected >= 4.5:1 & >= 3.0:1 for $pref, got $ratio", ratio >= SimColorResolver.MIN_TEXT_CONTRAST_RATIO)
        }
        ChatThemeColor.entries.forEach { preset ->
            listOf("delivery_error_pill", "delivery_status_indicator", "outbound_sim_indicator").forEach { tag ->
                composeRule.onNodeWithTag("${tag}_out-fail-${preset.name}").assertIsDisplayed()
            }
        }
        composeRule.onNodeWithTag("starred_indicator_out-fail-DEFAULT").assertIsDisplayed()
        composeRule.onNodeWithTag("delivery_error_pill_out-normal").assertDoesNotExist()
        val largeBounds = composeRule.onNodeWithTag("delivery_status_indicator_out-large").getUnclippedBoundsInRoot()
        assertTrue("Error icon must not clip past 288.dp bubble (right=${largeBounds.right})", largeBounds.right <= 288.dp)
    }

    private fun sampleEvaluatedSms(
        id: String,
        body: String,
        time: String,
    ): EvaluatedSmsMessage {
        val header = TraiHeaderParser.parse("Priya Nair")
        return EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "Priya Nair",
                    body = body,
                    timestampEpochMs = 1_764_920_000_000L,
                    formattedTime = time,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.PERSONAL,
                    customFolderName = null,
                    labels = emptySet(),
                    transactionScore = 0.0,
                    promotionScore = 0.0,
                    confidence = 0.95,
                    traiHeader = header,
                    phishingBanner = null,
                    normalizedTemplateHash = "hash-$id",
                    winningRuleId = "rule_personal",
                    rulePackVersion = "1.0.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = header.suffix,
                            traiSignalSummary = "Personal sender",
                            traiPriorWeight = 0.0,
                            winningRuleId = "rule_personal",
                            winningSignalSummary = "Personal conversation",
                            compactCardSummary = "Personal",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )
    }
}
