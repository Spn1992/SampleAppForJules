package com.mysmsapp.privatesms.core.telephony.mms

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MmsDraftAttachmentCodecTest {
    @Test
    fun `encodeAttachments and decodeAttachments round trip metadata and UTF-8 names`() {
        val attachments =
            listOf(
                DraftMmsAttachment(
                    uri = "content://media/external/images/media/42",
                    contentType = "image/jpeg",
                    displayName = "receipt 2026\tfinal.jpg",
                    sizeBytes = 24_576L,
                ),
                DraftMmsAttachment(
                    uri = "content://com.android.contacts/contacts/as_vcard/0r1-ABC123",
                    contentType = "text/x-vcard",
                    displayName = "Alice Contact.vcf",
                    sizeBytes = 512L,
                ),
            )

        val encoded = MmsDraftAttachmentCodec.encodeAttachments(attachments)
        val decoded = MmsDraftAttachmentCodec.decodeAttachments(encoded)

        assertEquals(attachments, decoded)
    }

    @Test
    fun `decodeAttachments drops unsafe URIs and malformed lines`() {
        val valid =
            DraftMmsAttachment(
                uri = "content://shared/photo.jpg",
                contentType = "image/jpeg",
                displayName = "photo.jpg",
                sizeBytes = 1_024L,
            )
        val blocked =
            listOf(
                DraftMmsAttachment("file:///data/data/secret.txt", "text/plain", "secret.txt", 10L),
                DraftMmsAttachment("content://sms/1", "text/plain", "sms.txt", 10L),
                DraftMmsAttachment("content://mms/part/7", "image/png", "mms.png", 10L),
                DraftMmsAttachment("content://com.android.contacts/contacts/1", "text/x-vcard", "c.vcf", 10L),
                DraftMmsAttachment("content://com.mysmsapp.privatesms.fileprovider/cache/a.jpg", "image/jpeg", "a.jpg", 10L),
                DraftMmsAttachment("content://media/external/../internal/secret.jpg", "image/jpeg", "s.jpg", 10L),
                DraftMmsAttachment("content://user@media/external/images/media/42", "image/jpeg", "u.jpg", 10L),
            )

        val serialized =
            listOf(
                MmsDraftAttachmentCodec.encodeAttachments(listOf(valid) + blocked),
                "malformed_line_without_tabs",
                "   ",
            ).joinToString("\n")

        val decoded = MmsDraftAttachmentCodec.decodeAttachments(serialized)
        assertEquals(listOf(valid), decoded)
    }

    @Test
    fun `isAllowedAttachmentUri enforces scheme authority and custom appPackageName`() {
        assertTrue(MmsDraftAttachmentCodec.isAllowedAttachmentUri("content://media/external/images/media/10"))
        assertTrue(MmsDraftAttachmentCodec.isAllowedAttachmentUri("content://com.android.contacts/contacts/as_vcard/key1"))
        assertFalse(MmsDraftAttachmentCodec.isAllowedAttachmentUri("https://example.com/a.jpg"))
        assertFalse(MmsDraftAttachmentCodec.isAllowedAttachmentUri("content://com.android.contacts/contacts/as_vcard/a/b"))
        assertFalse(
            MmsDraftAttachmentCodec.isAllowedAttachmentUri(
                rawUri = "content://com.custom.app.fileprovider/files/a.jpg",
                appPackageName = "com.custom.app",
            ),
        )
    }

    @Test
    fun `staged draft token round trips in codec but is blocked for untrusted external intents`() {
        val token =
            StagedDraftAttachmentToken(
                attachmentUuid = "123e4567-e89b-12d3-a456-426614174000",
                contentType = "image/jpeg",
                displayName = "holiday photo.jpg",
                plaintextByteSize = 4_096L,
                plaintextSha256 = "a".repeat(64),
                ciphertextSha256 = "b".repeat(64),
            )
        val tokenUri = token.toTokenUri()

        assertTrue(MmsDraftAttachmentCodec.isStagedDraftTokenUri(tokenUri))
        assertTrue(MmsDraftAttachmentCodec.isAllowedPersistedAttachmentUri(tokenUri))
        assertFalse(MmsDraftAttachmentCodec.isAllowedAttachmentUri(tokenUri))
        assertEquals(token, StagedDraftAttachmentToken.parse(tokenUri))

        val attachment = DraftMmsAttachment(tokenUri, token.contentType, token.displayName, token.plaintextByteSize)
        val encoded = MmsDraftAttachmentCodec.encodeAttachments(listOf(attachment))
        assertEquals(listOf(attachment), MmsDraftAttachmentCodec.decodeAttachments(encoded))
    }

    @Test
    fun `decodeAttachments rejects malformed or path traversal staged draft tokens`() {
        val forgedTokens =
            listOf(
                DraftMmsAttachment(
                    "privatesms-draft://attachment/../etc/passwd?ct=text/plain&dn=x&sz=1&psha=${"a".repeat(64)}&csha=${"b".repeat(64)}",
                    "text/plain",
                    "x",
                    1L,
                ),
                DraftMmsAttachment(
                    "privatesms-draft://attachment/not-a-uuid?ct=image/jpeg&dn=a.jpg&sz=1&psha=${"a".repeat(64)}&csha=${"b".repeat(64)}",
                    "image/jpeg",
                    "a.jpg",
                    1L,
                ),
                DraftMmsAttachment(
                    "privatesms-draft://attachment/123e4567-e89b-12d3-a456-426614174000?ct=image/jpeg&dn=a.jpg&sz=1",
                    "image/jpeg",
                    "a.jpg",
                    1L,
                ),
            )
        val decoded = MmsDraftAttachmentCodec.decodeAttachments(MmsDraftAttachmentCodec.encodeAttachments(forgedTokens))
        assertTrue(decoded.isEmpty())
    }
}
