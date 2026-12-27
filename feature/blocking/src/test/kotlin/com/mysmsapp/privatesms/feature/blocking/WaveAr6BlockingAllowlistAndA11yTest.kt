package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveAr6BlockingAllowlistAndA11yTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun trustedSenderMatcher_matchesPhoneSuffixAndHeaderCaseInsensitively() {
        val allowlist = listOf("+91 98765-43210", "HDFCBK")
        assertTrue(TrustedSenderMatcher.isTrusted("9876543210", allowlist))
        assertTrue(TrustedSenderMatcher.isTrusted("+919876543210", allowlist))
        assertTrue(TrustedSenderMatcher.isTrusted("VM-HDFCBK", allowlist))
        assertTrue(TrustedSenderMatcher.isTrusted("hdfcbk", allowlist))
        assertFalse(TrustedSenderMatcher.isTrusted("+919999999999", allowlist))
        assertFalse(TrustedSenderMatcher.isTrusted("SPAMCO", allowlist))
    }

    @Test
    fun trustedSenderAllowlistStore_persistsDeduplicatesAndRemoves() =
        runTest {
            val dao = InMemoryAppMetadataDao()
            val store = TrustedSenderAllowlistStore(dao)

            assertEquals(TrustedSenderMutationResult.Success, store.addTrustedSender("+91 98765-43210"))
            // Equivalent phone number should be deduplicated
            assertEquals(TrustedSenderMutationResult.Duplicate, store.addTrustedSender("9876543210"))
            assertEquals(TrustedSenderMutationResult.Success, store.addTrustedSender("HDFCBK"))
            assertEquals(listOf("+91 98765-43210", "HDFCBK"), store.getTrustedSenders())

            assertEquals(TrustedSenderMutationResult.Success, store.removeTrustedSender("9876543210"))
            assertEquals(listOf("HDFCBK"), store.getTrustedSenders())
        }

    @Test
    fun trustedSenderAllowlistStore_persistLegacy_usesUpsertValueAndPreservesCreatedAt() =
        runTest {
            val dao = InMemoryAppMetadataDao()
            val store = TrustedSenderAllowlistStore(dao)

            assertEquals(
                TrustedSenderMutationResult.Success,
                store.addTrustedSender("+91 98765-43210", nowEpochMillis = 1_000L),
            )
            assertEquals(
                TrustedSenderMutationResult.Success,
                store.addTrustedSender("HDFCBK", nowEpochMillis = 4_000L),
            )
            assertEquals(
                TrustedSenderMutationResult.Success,
                store.removeTrustedSender("9876543210", nowEpochMillis = 9_000L),
            )

            assertEquals(3, dao.upsertValueCalls.size)
            assertTrue(dao.upsertValueCalls.all { it.first == TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS })
            assertEquals(listOf(1_000L, 4_000L, 9_000L), dao.upsertValueCalls.map { it.third })

            val persisted = dao.getByKey(TrustedSenderAllowlistStore.KEY_TRUSTED_SENDERS)
            assertEquals(1_000L, persisted?.createdAtEpochMillis)
            assertEquals(9_000L, persisted?.updatedAtEpochMillis)
            assertEquals(listOf("HDFCBK"), store.getTrustedSenders())
        }

    @Test
    fun unknownSenderQuarantineCard_showsContactsWarningWhenEnabledWithoutPermission() {
        composeRule.setContent {
            MySmsTheme {
                UnknownSenderQuarantineCard(
                    mode = UnknownSenderQuarantineMode.ALL,
                    onSelectMode = {},
                    isContactsPermissionGranted = false,
                )
            }
        }
        composeRule.onNodeWithTag("blocking_unknown_sender_contacts_warning").assertIsDisplayed()
    }

    @Test
    fun trustedSendersAllowlistCard_displaysEntriesAndHandlesRemoveClick() {
        var removedSender: String? = null
        composeRule.setContent {
            MySmsTheme {
                TrustedSendersAllowlistCard(
                    trustedSenders = listOf("HDFCBK"),
                    inputValue = "",
                    inputError = "Enter a valid phone number or sender ID.",
                    onInputChanged = {},
                    onAddClick = {},
                    onRemoveClick = { removedSender = it },
                )
            }
        }
        composeRule.onNodeWithTag("blocking_trusted_senders_card").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_trusted_sender_item_HDFCBK").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_trusted_sender_remove_HDFCBK").performClick()
        assertEquals("HDFCBK", removedSender)
    }

    @Test
    fun trustedSendersAllowlistCard_emptyStateExposesPoliteLiveRegion() {
        composeRule.setContent {
            MySmsTheme {
                TrustedSendersAllowlistCard(
                    trustedSenders = emptyList(),
                    inputValue = "",
                    inputError = null,
                    onInputChanged = {},
                    onAddClick = {},
                    onRemoveClick = {},
                )
            }
        }
        composeRule
            .onNodeWithTag("blocking_trusted_senders_empty")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    }

    @Test
    fun trustedSendersAllowlistCard_removingLastSenderRevealsPoliteEmptyStateLiveRegion() {
        composeRule.setContent {
            var trustedSenders by remember { mutableStateOf(listOf("HDFCBK")) }
            MySmsTheme {
                TrustedSendersAllowlistCard(
                    trustedSenders = trustedSenders,
                    inputValue = "",
                    inputError = null,
                    onInputChanged = {},
                    onAddClick = { trustedSenders = trustedSenders + "ICICIB" },
                    onRemoveClick = { sender -> trustedSenders = trustedSenders - sender },
                )
            }
        }
        composeRule.onNodeWithTag("blocking_trusted_sender_item_HDFCBK").assertIsDisplayed()
        composeRule.onNodeWithTag("blocking_trusted_senders_empty").assertDoesNotExist()

        composeRule.onNodeWithTag("blocking_trusted_sender_remove_HDFCBK").performClick()

        composeRule.onNodeWithTag("blocking_trusted_sender_item_HDFCBK").assertDoesNotExist()
        composeRule
            .onNodeWithTag("blocking_trusted_senders_empty")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))

        composeRule.onNodeWithTag("blocking_trusted_sender_add_button").performClick()

        composeRule.onNodeWithTag("blocking_trusted_senders_empty").assertDoesNotExist()
        composeRule.onNodeWithTag("blocking_trusted_sender_item_ICICIB").assertIsDisplayed()
    }

    @Test
    fun report1909Overlay_defersValidationErrorsUntilInteractionOrSubmitAttempt() {
        composeRule.setContent {
            MySmsTheme {
                BlockingScreen(
                    state =
                        BlockingUiState(
                            contentState = BlockingContentState.Empty,
                            activeOverlay =
                                BlockingOverlayState.Report1909(
                                    draft = Report1909Draft(senderAddress = "", messageExcerpt = ""),
                                ),
                        ),
                )
            }
        }
        composeRule.onNodeWithTag("report_1909_sender_input").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_excerpt_input").assertIsDisplayed()
        composeRule.onNodeWithTag("report_1909_validation_hint").assertDoesNotExist()
        composeRule.onNodeWithTag("report_1909_confirm_send_button").performClick()
        composeRule.onNodeWithTag("report_1909_validation_hint").assertIsDisplayed()
    }

    private class InMemoryAppMetadataDao : AppMetadataDao {
        private val state = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())
        val upsertValueCalls = mutableListOf<Triple<String, String, Long>>()

        override fun observeByKey(key: String): Flow<AppMetadataEntity?> = state.map { it[key] }

        override suspend fun getByKey(key: String): AppMetadataEntity? = state.value[key]

        override suspend fun upsert(entity: AppMetadataEntity) {
            state.value = state.value + (entity.metadataKey to entity)
        }

        override suspend fun upsertValue(
            key: String,
            value: String,
            nowMillis: Long,
        ) {
            upsertValueCalls += Triple(key, value, nowMillis)
            super.upsertValue(key, value, nowMillis)
        }

        override suspend fun deleteByKey(key: String) {
            state.value = state.value - key
        }
    }
}
