package com.mysmsapp.privatesms.intelligence.rules

import com.mysmsapp.privatesms.core.model.SmsCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DeterministicSmartReplyEngineTest {
    private val engine = DeterministicSmartReplyEngine()

    @Test
    fun `matches core daily personal SMS intents with up to 3 natural replies`() {
        val cases =
            listOf(
                "Hey, call me when you get a minute" to "Calling you now",
                "Where are you right now?" to "On my way!",
                "What time will you reach?" to "About 10 mins",
                "Thanks a lot for helping out!" to "You're welcome!",
                "Sorry I missed your message earlier" to "No worries!",
                "Good morning!" to "Good morning!",
                "Good night, talk tomorrow" to "Good night!",
                "Hey, how are you doing?" to "Doing great, you?",
                "Are you free tonight for dinner?" to "Sounds good!",
                "Can you send the address please?" to "Sure, sending now",
                "Hey!" to "Hey!",
                "Did you lock the front door?" to "Yes",
                "I'm on my way now" to "Sounds good!",
            )

        for ((body, expectedFirst) in cases) {
            val replies =
                engine.generateReplies(
                    body = body,
                    sender = "+919876543210",
                    category = SmsCategory.PERSONAL,
                )
            assertTrue("Expected non-empty replies for '$body'", replies.isNotEmpty())
            assertTrue("Expected at most 3 replies for '$body'", replies.size <= SmartReplyContext.MAX_SUGGESTIONS)
            assertEquals("Unexpected primary reply for '$body'", expectedFirst, replies.first())
        }
    }

    @Test
    fun `respects maxSuggestions cap and clamps values above 3 or below 1`() {
        val cappedToTwo =
            engine.generateReplies(
                SmartReplyContext(
                    body = "Where are you?",
                    sender = "+919876543210",
                    category = SmsCategory.PERSONAL,
                    maxSuggestions = 2,
                ),
            )
        assertEquals(2, cappedToTwo.size)

        val cappedToThree =
            engine.generateReplies(
                SmartReplyContext(
                    body = "Where are you?",
                    sender = "+919876543210",
                    category = SmsCategory.PERSONAL,
                    maxSuggestions = 10,
                ),
            )
        assertEquals(3, cappedToThree.size)

        val zeroCap =
            engine.generateReplies(
                SmartReplyContext(
                    body = "Where are you?",
                    sender = "+919876543210",
                    category = SmsCategory.PERSONAL,
                    maxSuggestions = 0,
                ),
            )
        assertTrue(zeroCap.isEmpty())
    }

    @Test
    fun `strictly suppresses OTP transactional promotional scam and non-personal messages`() {
        val suppressedContexts =
            listOf(
                SmartReplyContext(body = "Your OTP is 849201 for login. Do not share.", sender = "+919876543210"),
                SmartReplyContext(body = "Where are you?", sender = "+919876543210", isOtp = true),
                SmartReplyContext(body = "Where are you?", sender = "+919876543210", isScamFlagged = true),
                SmartReplyContext(body = "Where are you?", sender = "+919876543210", category = SmsCategory.TRANSACTIONS),
                SmartReplyContext(body = "Where are you?", sender = "+919876543210", category = SmsCategory.PROMOTIONS),
                SmartReplyContext(body = "Where are you?", sender = "+919876543210", category = SmsCategory.SPAM),
                SmartReplyContext(body = "Thanks for banking with us!", sender = "AX-HDFCBK-S"),
                SmartReplyContext(body = "Thanks for shopping!", sender = "AD-MYSHOP-P"),
                SmartReplyContext(body = "Call me for a loan!", sender = "1408001234"),
                SmartReplyContext(body = "Thanks for banking with us!", sender = "1600123456"),
                SmartReplyContext(body = "Please call back regarding your card.", sender = "+911600123456"),
                SmartReplyContext(body = "Rs. 1,250.00 debited from A/c XX4821 on 05-Dec-2026.", sender = "+919876543210"),
                SmartReplyContext(body = "Flat 50% off! Use code SAVE50. Shop now!", sender = "+919876543210"),
                SmartReplyContext(
                    body = "Urgent: Your KYC suspended, click bit.ly/kyc to verify now",
                    sender = "+919876543210",
                ),
            )

        for (ctx in suppressedContexts) {
            assertTrue(
                "Expected suppression for sender=${ctx.sender} category=${ctx.category}",
                engine.generateReplies(ctx).isEmpty(),
            )
        }
    }

    @Test
    fun `returns empty list for blank overly long code-like url-only and unrecognized messages`() {
        val emptyCases =
            listOf(
                "",
                "   ",
                "a",
                "x".repeat(350),
                "482910",
                "XJ92K481P002",
                "https://example.com/meet",
                "The quarterly report sits on the top shelf in the study.",
            )

        for (body in emptyCases) {
            val replies = engine.generateReplies(body = body, sender = "+919876543210", category = SmsCategory.PERSONAL)
            assertTrue("Expected empty replies for '$body'", replies.isEmpty())
        }
    }

    @Test
    fun `executes deterministically well under 10ms latency budget`() {
        val sample =
            SmartReplyContext(
                body = "Hey, are you free tonight for dinner?",
                sender = "+919876543210",
                category = SmsCategory.PERSONAL,
            )
        val first = engine.generateReplies(sample)
        val startNanos = System.nanoTime()
        repeat(200) {
            assertEquals(first, engine.generateReplies(sample))
        }
        val avgMs = (System.nanoTime() - startNanos) / 1_000_000.0 / 200.0
        assertTrue("Expected average latency < 10ms, was ${"%.4f".format(avgMs)} ms", avgMs < 10.0)
    }
}
