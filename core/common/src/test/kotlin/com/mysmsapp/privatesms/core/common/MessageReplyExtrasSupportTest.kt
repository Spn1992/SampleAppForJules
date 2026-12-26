package com.mysmsapp.privatesms.core.common

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import android.telephony.SubscriptionManager
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class MessageReplyExtrasSupportTest {
    @Test
    fun `resolveActiveSignature prefers per-SIM over global and trims whitespace`() {
        assertEquals(
            "-- Work SIM",
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "  -- Global  ",
                perSimSignatures = mapOf(2 to "  -- Work SIM  "),
                selectedSubscriptionId = 2,
            ),
        )
        assertEquals(
            "-- Global",
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "  -- Global  ",
                perSimSignatures = mapOf(2 to "   "),
                selectedSubscriptionId = 2,
            ),
        )
        assertEquals(
            "-- Global",
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Personal"),
                selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
            ),
        )
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = false,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Personal"),
                selectedSubscriptionId = 1,
            ),
        )
    }

    @Test
    fun `resolveActiveSignature enforces thread override precedence over per-SIM and global`() {
        // Thread Disabled overrides per-SIM and global
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Disabled,
            ),
        )

        // Thread Custom overrides per-SIM and global and trims whitespace
        assertEquals(
            "-- Casual",
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Custom("  -- Casual  "),
            ),
        )

        // Thread Custom stays active even when global signatures are disabled
        assertEquals(
            "-- Work Client",
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = false,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Custom("-- Work Client"),
            ),
        )

        // Blank Custom input trims to null (effectively Disabled)
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Custom("   "),
            ),
        )

        // Inherit keeps global disabled effective when isSignatureEnabled is false
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = false,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Inherit,
            ),
        )
    }

    @Test
    fun `resolveActiveSignature suppresses Custom, per-SIM, and global when hidden for session`() {
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Custom("-- VIP Chat"),
                isSignatureHiddenForSession = true,
            ),
        )
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = false,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Custom("-- VIP Chat"),
                isSignatureHiddenForSession = true,
            ),
        )
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Inherit,
                isSignatureHiddenForSession = true,
            ),
        )
        assertNull(
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = true,
                globalSignature = "-- Global",
                perSimSignatures = emptyMap(),
                selectedSubscriptionId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                conversationOverride = ConversationSignatureOverride.Inherit,
                isSignatureHiddenForSession = true,
            ),
        )
        assertEquals(
            "-- VIP Chat",
            SmsSignatureResolver.resolveActiveSignature(
                isSignatureEnabled = false,
                globalSignature = "-- Global",
                perSimSignatures = mapOf(1 to "-- Work SIM"),
                selectedSubscriptionId = 1,
                conversationOverride = ConversationSignatureOverride.Custom("-- VIP Chat"),
                isSignatureHiddenForSession = false,
            ),
        )
    }

    @Test
    fun `threadSignatureKey and conversation override serialization round-trip cleanly`() {
        assertEquals("sms_signature_thread:thread:42", SmsSignatureResolver.threadSignatureKey("  thread:42  "))
        assertEquals("sms_signature_thread:sender:56767", SmsSignatureResolver.threadSignatureKey("sender:56767"))

        assertNull(SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Inherit))
        assertEquals(
            ConversationSignatureOverride.Inherit,
            SmsSignatureResolver.parseConversationOverride(null),
        )
        assertEquals(
            ConversationSignatureOverride.Inherit,
            SmsSignatureResolver.parseConversationOverride("   "),
        )

        val disabledRaw = SmsSignatureResolver.serializeConversationOverride(ConversationSignatureOverride.Disabled)
        assertEquals(
            ConversationSignatureOverride.Disabled,
            SmsSignatureResolver.parseConversationOverride(disabledRaw),
        )

        val customRaw =
            SmsSignatureResolver.serializeConversationOverride(
                ConversationSignatureOverride.Custom("  -- Sent from work  "),
            )
        assertEquals(
            ConversationSignatureOverride.Custom("-- Sent from work"),
            SmsSignatureResolver.parseConversationOverride(customRaw),
        )

        // Blank Custom normalizes and serializes to Disabled
        val blankCustomRaw =
            SmsSignatureResolver.serializeConversationOverride(
                ConversationSignatureOverride.Custom("   "),
            )
        assertEquals(
            ConversationSignatureOverride.Disabled,
            SmsSignatureResolver.parseConversationOverride(blankCustomRaw),
        )

        // Literal "disabled" custom text does not collide with Disabled sentinel
        val literalDisabledCustom =
            SmsSignatureResolver.serializeConversationOverride(
                ConversationSignatureOverride.Custom("disabled"),
            )
        assertEquals(
            ConversationSignatureOverride.Custom("disabled"),
            SmsSignatureResolver.parseConversationOverride(literalDisabledCustom),
        )
    }

    @Test
    fun `applySignatureToBody appends newline signature and guards against duplicates`() {
        assertEquals("", SmsSignatureResolver.applySignatureToBody("", "-- Sig"))
        assertEquals("   ", SmsSignatureResolver.applySignatureToBody("   ", "-- Sig"))
        assertEquals("Hello", SmsSignatureResolver.applySignatureToBody("Hello", "   "))
        assertEquals("Hello\n-- Sig", SmsSignatureResolver.applySignatureToBody("Hello", "  -- Sig  "))
        assertEquals("Hello\n-- Sig", SmsSignatureResolver.applySignatureToBody("Hello\n-- Sig", "-- Sig"))
        assertEquals("Hello\n-- Sig\n", SmsSignatureResolver.applySignatureToBody("Hello\n-- Sig\n", "-- Sig"))
        assertEquals("-- Sig", SmsSignatureResolver.applySignatureToBody("-- Sig", "-- Sig"))
    }

    @Test
    fun `loadSignatureSettings reads keys, trims values, deduplicates SIMs, and falls back on errors`() =
        runBlocking {
            val store =
                mapOf(
                    SmsSignatureResolver.KEY_SIGNATURE_ENABLED to " FALSE ",
                    SmsSignatureResolver.KEY_GLOBAL_SIGNATURE to "  -- Global  ",
                    SmsSignatureResolver.simSignatureKey(1) to "  -- SIM 1  ",
                    SmsSignatureResolver.simSignatureKey(2) to "   ",
                )
            val settings =
                SmsSignatureResolver.loadSignatureSettings(
                    subscriptionIds = listOf(1, 1, 2, SubscriptionManager.INVALID_SUBSCRIPTION_ID),
                    readMetadata = { key -> store[key] },
                )

            assertFalse(settings.isEnabled)
            assertEquals("-- Global", settings.globalSignature)
            assertEquals(mapOf(1 to "-- SIM 1"), settings.perSimSignatures)

            val fallbackSettings =
                SmsSignatureResolver.loadSignatureSettings(
                    subscriptionIds = listOf(1, 2),
                    readMetadata = { error("DAO unavailable") },
                )
            assertTrue(fallbackSettings.isEnabled)
            assertEquals("", fallbackSettings.globalSignature)
            assertTrue(fallbackSettings.perSimSignatures.isEmpty())
        }

    @Test
    fun `loadSignatureSettings and loadPerSimSignatures propagate CancellationException`() {
        assertThrows(CancellationException::class.java) {
            runBlocking {
                SmsSignatureResolver.loadSignatureSettings(
                    subscriptionIds = listOf(1),
                    readMetadata = { key ->
                        if (key == SmsSignatureResolver.KEY_SIGNATURE_ENABLED) {
                            throw CancellationException("cancelled enabled read")
                        }
                        null
                    },
                )
            }
        }

        assertThrows(CancellationException::class.java) {
            runBlocking {
                SmsSignatureResolver.loadSignatureSettings(
                    subscriptionIds = listOf(1),
                    readMetadata = { key ->
                        if (key == SmsSignatureResolver.KEY_GLOBAL_SIGNATURE) {
                            throw CancellationException("cancelled global read")
                        }
                        null
                    },
                )
            }
        }

        assertThrows(CancellationException::class.java) {
            runBlocking {
                SmsSignatureResolver.loadPerSimSignatures(
                    subscriptionIds = listOf(1),
                    readMetadata = { throw CancellationException("cancelled sim read") },
                )
            }
        }
    }

    @Test
    fun `QuickReplyDefaults inserts templates with expected spacing`() {
        assertEquals(5, QuickReplyDefaults.DEFAULT_TEMPLATES.size)
        assertEquals("On my way", QuickReplyDefaults.insertTemplate("", "  On my way  "))
        assertEquals("On my way", QuickReplyDefaults.insertTemplate("   ", "On my way"))
        assertEquals("Hello", QuickReplyDefaults.insertTemplate("Hello", "   "))
        assertEquals("Hello On my way", QuickReplyDefaults.insertTemplate("Hello", "On my way"))
        assertEquals("Hello On my way", QuickReplyDefaults.insertTemplate("Hello ", "On my way"))
        assertEquals("Hello\nOn my way", QuickReplyDefaults.insertTemplate("Hello\n", "On my way"))
    }

    @Test
    fun `VoiceTypingSupport extracts trimmed spoken text and appends via QuickReplyDefaults`() {
        val okIntent = mockk<Intent>()
        every { okIntent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) } returns arrayListOf("  See you soon  ")
        assertEquals("See you soon", VoiceTypingSupport.extractSpokenText(Activity.RESULT_OK, okIntent))
        assertNull(VoiceTypingSupport.extractSpokenText(Activity.RESULT_CANCELED, okIntent))
        assertNull(VoiceTypingSupport.extractSpokenText(Activity.RESULT_OK, null))

        val blankIntent = mockk<Intent>()
        every { blankIntent.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS) } returns arrayListOf("   ")
        assertNull(VoiceTypingSupport.extractSpokenText(Activity.RESULT_OK, blankIntent))

        assertEquals("Hi there", VoiceTypingSupport.appendSpokenText("Hi", "there"))
    }
}
