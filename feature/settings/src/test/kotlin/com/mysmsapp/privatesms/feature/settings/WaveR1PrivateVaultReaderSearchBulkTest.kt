package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.os.Build
import android.provider.Settings
import android.text.format.DateFormat
import android.text.format.Formatter
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.TimeZone

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveR1PrivateVaultReaderSearchBulkTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val smsVaultItem =
        MessageMetaRecord(
            messageMetaId = 201L,
            threadId = 10L,
            address = "+15551112222",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_000_000L,
            isRead = true,
            displayTitle = "Dr. Patel",
            previewSummary = "Lab results ready...",
            attachmentCount = 0,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    private val mmsVaultItem =
        MessageMetaRecord(
            messageMetaId = 202L,
            threadId = 11L,
            address = "+15553334444",
            protocol = MessageProtocol.MMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            originBeforeTrash = null,
            timestampMillis = 1_730_000_050_000L,
            isRead = true,
            displayTitle = "Legal Counsel",
            previewSummary = "Contract draft",
            attachmentCount = 1,
            mmsPhotoCount = 0,
            trashedAtMillis = null,
            purgeEligibleAtMillis = null,
        )

    @Test
    fun filterPrivateVaultMessages_matchesArchivedBodyText() {
        val archivedBodies = mapOf(201L to "Full blood panel cholesterol normal 180")
        val matches =
            filterPrivateVaultMessages(
                messages = listOf(smsVaultItem, mmsVaultItem),
                query = "cholesterol 180",
                archivedSearchableTextById = archivedBodies,
            )
        assertEquals(listOf(smsVaultItem), matches)
    }

    @Suppress("LongMethod")
    @Test
    fun privateVaultManagementScreen_inPlaceReaderSearchBulkAndLockClearing() {
        var unlocked by mutableStateOf(true)
        var interactionCount = 0
        val unvaultedBatches = mutableListOf<List<Long>>()
        val trashedBatches = mutableListOf<List<Long>>()

        composeRule.setContent {
            MySmsTheme {
                PrivateVaultManagementScreen(
                    isUnlocked = unlocked,
                    vaultMessages = listOf(smsVaultItem, mmsVaultItem),
                    onNavigateBack = {},
                    onRequestBiometricUnlock = {},
                    onUnvaultMessageToInbox = { unvaultedBatches.add(listOf(it)) },
                    onMoveVaultMessageToTrash = { trashedBatches.add(listOf(it)) },
                    onUnvaultMessagesToInbox = { unvaultedBatches.add(it) },
                    onMoveVaultMessagesToTrash = { trashedBatches.add(it) },
                    archivedSearchableTextById = mapOf(201L to "secret hemoglobin value 14.2"),
                    onLoadReaderContent = { item -> buildFakeVaultReaderContent(item) },
                    onUserInteraction = { interactionCount++ },
                )
            }
        }

        // 1. Search matches archived body text
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("hemoglobin")
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag("vault_item_202").fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag("vault_item_201").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_item_202").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_search_clear_btn").performClick()
        composeRule.waitForIdle()

        // 2. Tap thread card opens full-screen conversation; tapping Details opens in-place reader sheet
        composeRule.onNodeWithTag("vault_item_202").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_msg_details_btn_202").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertIsDisplayed()
        composeRule
            .onNode(
                hasText("Confidential NDA", substring = true) and
                    hasAnyAncestor(hasTestTag("private_vault_reader_sheet")),
            ).assertIsDisplayed()
        composeRule
            .onNode(
                hasText("Full decrypted body for Legal Counsel", substring = true) and
                    hasAnyAncestor(hasTestTag("private_vault_reader_sheet")),
            ).assertIsDisplayed()
        composeRule.onNodeWithTag("vault_reader_attachment_0").assertTextEquals(
            "nda_final.pdf • PDF document • ${Formatter.formatShortFileSize(ApplicationProvider.getApplicationContext(), 2048L)}",
        )
        composeRule.onNodeWithText("application/pdf", substring = true).assertDoesNotExist()
        composeRule.onNodeWithText("SMS provider", substring = true).assertDoesNotExist()

        // 3. Direct Move to Trash from reader sheet invokes callback and closes sheet
        composeRule.onNodeWithTag("vault_reader_trash_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(202L)), trashedBatches)
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertDoesNotExist()

        // Return from conversation screen to thread list
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()

        // 4. Multi-select via Select button -> Select All -> bulk Unvault confirms cleartext dialog in single batch call
        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.onNodeWithTag("private_vault_select_all_btn").performClick()
        composeRule.onNodeWithTag("private_vault_bulk_unvault_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_dialog").assertIsDisplayed()
        assertEquals(emptyList<List<Long>>(), unvaultedBatches)
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitForIdle()
        assertEquals(listOf(listOf(201L, 202L)), unvaultedBatches)

        // 5. Re-open conversation + reader and lock -> reader & conversation immediately dismiss and lock gate is shown
        composeRule.onNodeWithTag("vault_item_201").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_msg_details_btn_201").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertIsDisplayed()

        unlocked = false
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_reader_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_conversation_screen").assertDoesNotExist()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").assertIsDisplayed()
        assertTrue(interactionCount > 0)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun privateVaultMessageReaderSheet_formatsMetadataWith12HourAnd24HourTime() {
        val originalTimeZone = TimeZone.getDefault()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalTime1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        val utc = ZoneId.of("UTC")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val zoned = ZonedDateTime.of(2026, 5, 15, 14, 5, 0, 0, utc)
            val item = smsVaultItem.copy(timestampMillis = zoned.toInstant().toEpochMilli())
            val content = buildFakeVaultReaderContent(item)
            var recomposeTick by mutableStateOf(0)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "12")

            composeRule.setContent {
                key(recomposeTick) {
                    MySmsTheme {
                        PrivateVaultMessageReaderSheet(
                            item = item,
                            content = content,
                            isLoading = false,
                            onDismiss = {},
                            onUnvault = {},
                            onMoveToTrash = {},
                        )
                    }
                }
            }

            composeRule.waitForIdle()
            val expectedUsDate = zoned.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.US))
            val expectedUs12h =
                zoned.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.US, "hm"), Locale.US))
            composeRule.onNodeWithTag("vault_reader_metadata").assertTextEquals("SMS • +15551112222 • $expectedUsDate • $expectedUs12h")

            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")
            recomposeTick += 1
            composeRule.waitForIdle()
            val expectedUs24h =
                zoned.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.US, "Hm"), Locale.US))
            composeRule.onNodeWithTag("vault_reader_metadata").assertTextEquals("SMS • +15551112222 • $expectedUsDate • $expectedUs24h")
        } finally {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTime1224)
            TimeZone.setDefault(originalTimeZone)
        }
    }

    @Test
    @Config(qualifiers = "fr-rFR-w411dp-h891dp-xxhdpi")
    fun privateVaultMessageReaderSheet_formatsLocalizedMediumDateAndAttachmentsInFrenchLocale() {
        val originalTimeZone = TimeZone.getDefault()
        val context = ApplicationProvider.getApplicationContext<Context>()
        val originalTime1224 = Settings.System.getString(context.contentResolver, Settings.System.TIME_12_24)
        val utc = ZoneId.of("UTC")
        try {
            TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
            val zoned = ZonedDateTime.of(2026, 5, 15, 14, 5, 0, 0, utc)
            val item = mmsVaultItem.copy(timestampMillis = zoned.toInstant().toEpochMilli())
            val content = buildFakeVaultReaderContent(item)
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, "24")

            composeRule.setContent {
                MySmsTheme {
                    PrivateVaultMessageReaderSheet(
                        item = item,
                        content = content,
                        isLoading = false,
                        onDismiss = {},
                        onUnvault = {},
                        onMoveToTrash = {},
                    )
                }
            }

            composeRule.waitForIdle()
            val expectedFrDate = zoned.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(Locale.FRANCE))
            val expectedFr24h =
                zoned.format(DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(Locale.FRANCE, "Hm"), Locale.FRANCE))
            composeRule
                .onNodeWithTag("vault_reader_metadata")
                .assertTextEquals("MMS • +15553334444 • $expectedFrDate • $expectedFr24h")
            val expectedFrSize = Formatter.formatShortFileSize(context, 2048L)
            composeRule
                .onNodeWithTag("vault_reader_attachment_0")
                .assertTextEquals("nda_final.pdf • PDF document • $expectedFrSize")
            composeRule.onNodeWithText("application/pdf", substring = true).assertDoesNotExist()
        } finally {
            Settings.System.putString(context.contentResolver, Settings.System.TIME_12_24, originalTime1224)
            TimeZone.setDefault(originalTimeZone)
        }
    }

    private fun buildFakeVaultReaderContent(item: MessageMetaRecord): VaultArchivedMessageContent =
        VaultArchivedMessageContent(
            meta = item,
            senderAddress = item.address,
            timestampMillis = item.timestampMillis,
            subject = if (item.protocol == MessageProtocol.MMS) "Confidential NDA" else null,
            bodyText = "Full decrypted body for ${item.displayTitle}",
            attachments =
                if (item.protocol == MessageProtocol.MMS) {
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "nda_final.pdf",
                            mimeType = "application/pdf",
                            byteSize = 2048L,
                        ),
                    )
                } else {
                    emptyList()
                },
        )
}
