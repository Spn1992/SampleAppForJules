package com.mysmsapp.privatesms.feature.settings

import android.net.Uri
import android.os.Build
import com.mysmsapp.privatesms.core.model.MessageMetaRecord
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.ZoneOffset

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PrivateVaultSelectionExporterTest {
    private fun sampleItem(
        id: Long,
        timestampMillis: Long,
        body: String,
        isOutbound: Boolean = false,
        attachments: List<VaultAttachmentMetadata> = emptyList(),
    ): PrivateVaultConversationItem =
        PrivateVaultConversationItem(
            meta =
                MessageMetaRecord(
                    messageMetaId = id,
                    threadId = 42L,
                    address = "+15551234567",
                    protocol = if (attachments.isNotEmpty()) MessageProtocol.MMS else MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = timestampMillis,
                    isRead = true,
                    displayTitle = "Alice Vance",
                    previewSummary = body,
                    attachmentCount = attachments.size,
                    mmsPhotoCount = attachments.count { it.mimeType.startsWith("image/") },
                    trashedAtMillis = null,
                    purgeEligibleAtMillis = null,
                    isOutbound = isOutbound,
                ),
            bodyText = body,
            subject = null,
            isOutbound = isOutbound,
            timestampMillis = timestampMillis,
            attachments = attachments,
        )

    @Test
    fun redactVaultOtpCodes_redactsSingleAndMultipleCodes_whilePreservingNonOtpText() {
        val (redactedSingle, didRedactSingle) =
            redactVaultOtpCodes("Your verification code is 482910. Do not share it.")
        assertTrue(didRedactSingle)
        assertFalse(redactedSingle.contains("482910"))
        assertTrue(redactedSingle.contains(VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER))
        assertTrue(redactedSingle.contains("Do not share it."))

        val (redactedMultiple, didRedactMultiple) =
            redactVaultOtpCodes("Primary OTP is 123456 and backup code is 654321 for login.")
        assertTrue(didRedactMultiple)
        assertFalse(redactedMultiple.contains("123456"))
        assertFalse(redactedMultiple.contains("654321"))
        assertEquals(
            2,
            Regex(Regex.escape(VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER)).findAll(redactedMultiple).count(),
        )

        val nonOtp = "Meet me at 5pm near building 2025."
        val (unchanged, didRedactNonOtp) = redactVaultOtpCodes(nonOtp)
        assertFalse(didRedactNonOtp)
        assertEquals(nonOtp, unchanged)
    }

    @Test
    fun buildSanitizedVaultExportFilename_stripsUnsafeCharactersAndAppendsExtension() {
        val date = LocalDate.of(2026, 6, 15)
        val txtName =
            buildSanitizedVaultExportFilename(
                threadTitle = "Alice / Bob: Secret*Thread?!",
                format = VaultSelectionExportFormat.TXT,
                date = date,
            )
        assertEquals("vault_Alice_Bob_Secret_Thread_2026-06-15.txt", txtName)
        assertFalse(txtName.contains("/"))
        assertFalse(txtName.contains(":"))

        val jsonName =
            buildSanitizedVaultExportFilename(
                threadTitle = "   ",
                format = VaultSelectionExportFormat.JSON,
                date = date,
            )
        assertEquals("vault_private_vault_2026-06-15.json", jsonName)
    }

    @Test
    fun formatVaultMessagesForClipboard_sortsChronologically_andIncludesHeadersAndAttachmentPlaceholders() {
        val newer =
            sampleItem(
                id = 2L,
                timestampMillis = 1_750_000_120_000L,
                body = "Second message",
                isOutbound = true,
            )
        val older =
            sampleItem(
                id = 1L,
                timestampMillis = 1_750_000_000_000L,
                body = "First message",
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "receipt.jpg",
                            mimeType = "image/jpeg",
                            byteSize = 4096L,
                        ),
                    ),
            ).copy(subject = "Quarterly Review")

        val formatted =
            formatVaultMessagesForClipboard(
                messages = listOf(newer, older),
                youLabel = "You",
                formatTimestamp = { ts -> "TS-$ts" },
            )

        val firstIdx = formatted.indexOf("First message")
        val secondIdx = formatted.indexOf("Second message")
        assertTrue("Older message should appear before newer message", firstIdx in 0 until secondIdx)
        assertTrue(formatted.contains("Alice Vance · TS-1750000000000"))
        assertTrue(formatted.contains("You · TS-1750000120000"))
        assertTrue(formatted.contains("Subject: Quarterly Review"))
        assertTrue(formatted.contains("[Attachment omitted: receipt.jpg (4096 bytes)]"))
    }

    @Test
    fun streamVaultSelectionExportToOutputStream_txtFormat_ordersChronologically_redactsOtps_andUsesAttachmentPlaceholders() {
        val older =
            sampleItem(
                id = 10L,
                timestampMillis = 1_750_000_000_000L,
                body = "Use OTP 994411 to sign in.",
            ).copy(subject = "Login code 994411")
        val newer =
            sampleItem(
                id = 11L,
                timestampMillis = 1_750_000_060_000L,
                body = "Attached contract PDF",
                isOutbound = true,
                attachments =
                    listOf(
                        VaultAttachmentMetadata(
                            displayName = "nda.pdf",
                            mimeType = "application/pdf",
                            byteSize = 12_345L,
                        ),
                    ),
            )

        val buffer = ByteArrayOutputStream()
        val result =
            streamVaultSelectionExportToOutputStream(
                payload =
                    VaultSelectionExportPayload(
                        threadTitle = "Alice Vance",
                        messages = listOf(newer, older),
                        format = VaultSelectionExportFormat.TXT,
                        zoneId = ZoneOffset.UTC,
                    ),
                outputStream = buffer,
            )

        val text = buffer.toString(StandardCharsets.UTF_8.name())
        assertEquals(2, result.exportedMessageCount)
        assertEquals(1, result.redactedOtpMessageCount)
        assertEquals(VaultSelectionExportFormat.TXT, result.format)
        assertFalse("OTP must be redacted in TXT export", text.contains("994411"))
        assertTrue(text.contains(VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER))
        assertTrue(text.contains("[Attachment omitted: nda.pdf (12345 bytes)]"))
        assertTrue(text.indexOf("Use OTP") < text.indexOf("Attached contract PDF"))
    }

    @Test
    fun streamVaultSelectionExportToOutputStream_jsonFormat_producesValidJson_redactsOtps_andExcludesBinaryMedia() {
        val item1 = sampleItem(id = 21L, timestampMillis = 1_750_000_000_000L, body = "Your security code is 771122.")
        val item2 =
            sampleItem(
                id = 22L,
                timestampMillis = 1_750_000_090_000L,
                body = "Photo sent",
                isOutbound = true,
                attachments = listOf(VaultAttachmentMetadata("scan.png", "image/png", 2048L)),
            )

        val buffer = ByteArrayOutputStream()
        val result =
            streamVaultSelectionExportToOutputStream(
                payload =
                    VaultSelectionExportPayload(
                        threadTitle = "Alice Vance",
                        messages = listOf(item2, item1),
                        format = VaultSelectionExportFormat.JSON,
                        zoneId = ZoneOffset.UTC,
                    ),
                outputStream = buffer,
            )

        assertEquals(2, result.exportedMessageCount)
        assertEquals(1, result.redactedOtpMessageCount)
        val rawJson = buffer.toString(StandardCharsets.UTF_8.name())
        assertFalse("OTP must not appear in JSON export", rawJson.contains("771122"))

        val root = JSONObject(rawJson)
        assertEquals("Alice Vance", root.getString("threadTitle"))
        assertFalse(root.getBoolean("encrypted"))
        assertTrue(root.getBoolean("otpCodesRedacted"))
        assertFalse(root.getBoolean("mmsBinaryMediaIncluded"))
        assertEquals(2, root.getInt("messageCount"))

        val messagesArray = root.getJSONArray("messages")
        val first = messagesArray.getJSONObject(0)
        assertEquals(21L, first.getLong("messageMetaId"))
        assertEquals("INBOUND", first.getString("direction"))
        assertTrue(first.getBoolean("otpRedacted"))
        assertTrue(first.getString("body").contains(VAULT_EXPORT_REDACTED_OTP_PLACEHOLDER))

        val second = messagesArray.getJSONObject(1)
        assertEquals(22L, second.getLong("messageMetaId"))
        assertEquals("OUTBOUND", second.getString("direction"))
        val attachmentJson = second.getJSONArray("attachments").getJSONObject(0)
        assertEquals("scan.png", attachmentJson.getString("displayName"))
        assertTrue(attachmentJson.getBoolean("binaryOmitted"))
        assertEquals("[Attachment omitted: scan.png (2048 bytes)]", attachmentJson.getString("placeholder"))
    }

    @Test
    fun exportVaultSelectionToUri_abortsWithoutWriting_whenVaultLocksBeforeOrDuringOpen() =
        runBlocking {
            val uri = Uri.parse("content://com.example.documents/document/export.txt")
            val payload =
                VaultSelectionExportPayload(
                    threadTitle = "Alice Vance",
                    messages = listOf(sampleItem(id = 1L, timestampMillis = 1_750_000_000_000L, body = "Secret")),
                    format = VaultSelectionExportFormat.TXT,
                )

            var openCalled = false
            val lockedBeforeOpen =
                exportVaultSelectionToUri(
                    payload = payload,
                    uri = uri,
                    isVaultUnlocked = { false },
                    openOutputStream = {
                        openCalled = true
                        ByteArrayOutputStream()
                    },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(VaultSelectionExportOutcome.AbortedVaultLocked, lockedBeforeOpen)
            assertFalse("OutputStream must not be opened when vault is already locked", openCalled)

            var checks = 0
            val writtenBuffer = ByteArrayOutputStream()
            val lockedAfterOpen =
                exportVaultSelectionToUri(
                    payload = payload,
                    uri = uri,
                    isVaultUnlocked = {
                        checks += 1
                        checks <= 2
                    },
                    openOutputStream = { writtenBuffer },
                    ioDispatcher = Dispatchers.Unconfined,
                )
            assertEquals(VaultSelectionExportOutcome.AbortedVaultLocked, lockedAfterOpen)
            assertEquals(0, writtenBuffer.size())
        }

    @Test
    fun exportVaultSelectionToUri_writesContent_whenVaultRemainsUnlocked() =
        runBlocking {
            val uri = Uri.parse("content://com.example.documents/document/export.json")
            val payload =
                VaultSelectionExportPayload(
                    threadTitle = "Alice Vance",
                    messages = listOf(sampleItem(id = 5L, timestampMillis = 1_750_000_000_000L, body = "Verified message")),
                    format = VaultSelectionExportFormat.JSON,
                )
            val buffer = ByteArrayOutputStream()

            val outcome =
                exportVaultSelectionToUri(
                    payload = payload,
                    uri = uri,
                    isVaultUnlocked = { true },
                    openOutputStream = { buffer },
                    ioDispatcher = Dispatchers.Unconfined,
                )

            assertTrue(outcome is VaultSelectionExportOutcome.Success)
            val success = outcome as VaultSelectionExportOutcome.Success
            assertEquals(1, success.result.exportedMessageCount)
            assertTrue(buffer.size() > 0)
            val parsed = JSONObject(buffer.toString(StandardCharsets.UTF_8.name()))
            assertEquals(
                "Verified message",
                parsed.getJSONArray("messages").getJSONObject(0).getString("body"),
            )
        }
}
