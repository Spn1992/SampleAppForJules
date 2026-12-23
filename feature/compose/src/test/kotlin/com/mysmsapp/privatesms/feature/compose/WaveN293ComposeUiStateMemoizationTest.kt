package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.telephony.SmsSimpleCharacterTransliterator
import com.mysmsapp.privatesms.core.telephony.mms.DraftMmsAttachment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class WaveN293ComposeUiStateMemoizationTest {
    @Test
    fun composeUiState_evaluatesTransliterationAtMostOncePerSnapshot() {
        val calls = AtomicInteger(0)
        val previous = composeUiStateTransliterator
        composeUiStateTransliterator = { input ->
            calls.incrementAndGet()
            SmsSimpleCharacterTransliterator.transliterate(input)
        }
        try {
            val state =
                ComposeUiState(
                    body = "“Café” — naïve résumé… it’s €5",
                    isSignatureEnabled = true,
                    globalSignature = "Best — Team",
                    simpleCharactersEnabled = true,
                )

            val expected = "\"Café\" - naive résumé... it's €5\nBest - Team"
            repeat(5) {
                assertFalse(state.isMmsMode)
                assertEquals(expected, state.smsBodyWithSignature)
                assertEquals(expected, state.effectiveBodyWithSignature)
                assertFalse(state.isLongSmsAutoMms)
                assertFalse(state.longSmsConversionDecision.shouldConvertToMms)
            }
            assertEquals(1, calls.get())

            // Copy creates a new snapshot that caches independently and preserves data-class equality.
            val sameCopy = state.copy()
            assertEquals(state, sameCopy)
            assertEquals(state.hashCode(), sameCopy.hashCode())
            assertEquals(expected, sameCopy.effectiveBodyWithSignature)
            assertEquals(expected, sameCopy.smsBodyWithSignature)
            assertEquals(2, calls.get())
        } finally {
            composeUiStateTransliterator = previous
        }
    }

    @Test
    fun composeUiState_skipsTransliterationWhenDisabledOrMmsByAttachmentOrSubject() {
        val calls = AtomicInteger(0)
        val previous = composeUiStateTransliterator
        composeUiStateTransliterator = { input ->
            calls.incrementAndGet()
            SmsSimpleCharacterTransliterator.transliterate(input)
        }
        try {
            val disabledState =
                ComposeUiState(
                    body = "“Smart quotes”",
                    simpleCharactersEnabled = false,
                )
            assertEquals("“Smart quotes”", disabledState.smsBodyWithSignature)
            assertEquals("“Smart quotes”", disabledState.effectiveBodyWithSignature)
            assertFalse(disabledState.isMmsMode)
            assertEquals(0, calls.get())

            val mmsAttachmentState =
                ComposeUiState(
                    body = "“Smart quotes”",
                    simpleCharactersEnabled = true,
                    pendingAttachments =
                        listOf(
                            DraftMmsAttachment(
                                uri = "content://media/external/images/media/1",
                                displayName = "photo.jpg",
                                contentType = "image/jpeg",
                                sizeBytes = 1024L,
                            ),
                        ),
                )
            assertTrue(mmsAttachmentState.isMmsMode)
            assertEquals("“Smart quotes”", mmsAttachmentState.effectiveBodyWithSignature)
            assertEquals(0, calls.get())

            val mmsSubjectState =
                ComposeUiState(
                    body = "“Smart quotes”",
                    subject = "Subject line",
                    simpleCharactersEnabled = true,
                )
            assertTrue(mmsSubjectState.isMmsMode)
            assertEquals("“Smart quotes”", mmsSubjectState.effectiveBodyWithSignature)
            assertEquals(0, calls.get())
        } finally {
            composeUiStateTransliterator = previous
        }
    }
}
