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
