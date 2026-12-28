package com.mysmsapp.privatesms.core.security

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.security.GeneralSecurityException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

class PassbookReceiptVaultCryptoTest {
    private lateinit var tempDir: File
    private lateinit var wrappingKey: SecretKey
    private lateinit var vaultCrypto: PassbookReceiptVaultCrypto

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("passbook_receipt_vault_test").toFile()
        wrappingKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
        vaultCrypto = PassbookReceiptVaultCrypto.createForTest(tempDir, wrappingKey)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `encryptAndStore writes unreadable ciphertext on disk and decrypts accurately for images and PDFs`() {
        val samplePayloads =
            listOf(
                Triple("att_jpeg_1", PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG, "JPEG-RECEIPT-SECRET-TOTAL-4500-INR".encodeToByteArray()),
                Triple("att_png_2", PassbookReceiptVaultCrypto.MIME_IMAGE_PNG, "PNG-INVOICE-SECRET-MERCHANT-ACME".encodeToByteArray()),
                Triple("att_webp_3", PassbookReceiptVaultCrypto.MIME_IMAGE_WEBP, "WEBP-WARRANTY-SERIAL-998877".encodeToByteArray()),
                Triple(
                    "att_pdf_4",
                    PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                    "%PDF-1.4\nTax Invoice 123456\n%%EOF".encodeToByteArray(),
                ),
            )

        for ((id, mime, plaintext) in samplePayloads) {
            val stored = vaultCrypto.encryptAndStore(id, mime, plaintext)
            assertTrue(stored.relativeFilePath.startsWith("${PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME}/"))
            assertEquals(plaintext.size.toLong(), stored.plaintextByteSize)
            assertTrue(stored.encryptedByteSize > stored.plaintextByteSize)
            assertEquals(PassbookReceiptVaultCrypto.computeSha256Hex(plaintext), stored.sha256Hex)

            val onDiskFile = vaultCrypto.resolveSafeReceiptFile(stored.relativeFilePath)
            assertTrue(onDiskFile.isFile)
            val diskBytes = onDiskFile.readBytes()
            val diskAsLatin1 = String(diskBytes, Charsets.ISO_8859_1)
            val plaintextSnippet = String(plaintext, Charsets.ISO_8859_1)
            assertFalse("Encrypted receipt on disk must not contain plaintext", diskAsLatin1.contains(plaintextSnippet))

            val decrypted =
                vaultCrypto.decryptReceipt(
                    relativeFilePath = stored.relativeFilePath,
                    attachmentId = id,
                    mimeType = mime,
                    expectedSha256Hex = stored.sha256Hex,
                )
            assertArrayEquals(plaintext, decrypted)
        }
    }

    @Test(expected = GeneralSecurityException::class)
    fun `decryptReceipt rejects tampered ciphertext`() {
        val plaintext = "CONFIDENTIAL-RECEIPT-PAYLOAD".encodeToByteArray()
        val stored =
            vaultCrypto.encryptAndStore(
                attachmentId = "att_tamper",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG,
                plaintextBytes = plaintext,
            )
        val file = vaultCrypto.resolveSafeReceiptFile(stored.relativeFilePath)
        val tampered = file.readBytes()
        tampered[tampered.lastIndex] = (tampered.last().toInt() xor 0xFF).toByte()
        file.writeBytes(tampered)

        vaultCrypto.decryptReceipt(
            relativeFilePath = stored.relativeFilePath,
            attachmentId = "att_tamper",
            mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_JPEG,
            expectedSha256Hex = stored.sha256Hex,
        )
    }

    @Test(expected = GeneralSecurityException::class)
    fun `decryptReceipt rejects AAD mismatch when attachmentId or mimeType differs`() {
        val plaintext = "%PDF-1.4\nReceipt".encodeToByteArray()
        val stored =
            vaultCrypto.encryptAndStore(
                attachmentId = "att_aad_1",
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                plaintextBytes = plaintext,
            )
        vaultCrypto.decryptReceipt(
            relativeFilePath = stored.relativeFilePath,
            attachmentId = "att_aad_2",
            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `encryptAndStore rejects oversized file above MAX_RECEIPT_FILE_BYTES`() {
        val oversized = ByteArray(PassbookReceiptVaultCrypto.MAX_RECEIPT_FILE_BYTES + 1) { 0x2A }
        vaultCrypto.encryptAndStore(
            attachmentId = "att_huge",
            mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
            plaintextBytes = oversized,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `resolveSafeReceiptFile blocks path traversal`() {
        vaultCrypto.resolveSafeReceiptFile("passbook_receipts/../../secrets.txt")
    }

    @Test
    fun `deleteReceiptFile and wipeVaultDirectory remove encrypted files without orphans`() {
        val first =
            vaultCrypto.encryptAndStore(
                attachmentId = "att_del_1",
                mimeType = PassbookReceiptVaultCrypto.MIME_IMAGE_PNG,
                plaintextBytes = byteArrayOf(1, 2, 3, 4),
            )
        val second =
            vaultCrypto.encryptAndStore(
                attachmentId = "att_del_2",
                mimeType = PassbookReceiptVaultCrypto.MIME_APPLICATION_PDF,
                plaintextBytes = "%PDF-1.4\nbody".encodeToByteArray(),
            )
        val firstFile = vaultCrypto.resolveSafeReceiptFile(first.relativeFilePath)
        val secondFile = vaultCrypto.resolveSafeReceiptFile(second.relativeFilePath)
        assertTrue(firstFile.exists())
        assertTrue(secondFile.exists())

        assertTrue(vaultCrypto.deleteReceiptFile(first.relativeFilePath))
        assertFalse(firstFile.exists())
        assertTrue(secondFile.exists())

        vaultCrypto.wipeVaultDirectory()
        val receiptsDir = File(tempDir, PassbookReceiptVaultCrypto.PASSBOOK_RECEIPTS_DIR_NAME)
        assertTrue(receiptsDir.listFiles().orEmpty().isEmpty())
    }
}
