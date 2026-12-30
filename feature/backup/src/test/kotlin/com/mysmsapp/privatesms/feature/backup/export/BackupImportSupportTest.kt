package com.mysmsapp.privatesms.feature.backup.export

import com.mysmsapp.privatesms.core.model.MmsAddressRecord
import com.mysmsapp.privatesms.core.model.MmsMessageRecord
import com.mysmsapp.privatesms.core.model.MmsPartRecord
import com.mysmsapp.privatesms.feature.backup.MmsAddressRole
import com.mysmsapp.privatesms.feature.backup.PartPayloadHasher
import com.mysmsapp.privatesms.feature.backup.RestoreFingerprinter
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreContentSelection
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.Base64

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupImportSupportTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun normalizeBackupMmsTimestamp_convertsSecondsAndPreservesMillis() {
        assertEquals(1_765_000_000_000L, normalizeBackupMmsTimestamp(1_765_000_000L))
        assertEquals(1_765_000_000_123L, normalizeBackupMmsTimestamp(1_765_000_000_123L))
        assertEquals(0L, normalizeBackupMmsTimestamp(0L))
        assertEquals(-5L, normalizeBackupMmsTimestamp(-5L))
    }

    @Test
    fun base64PartDecoder_spillsWithExpectedPrefixAndDeletesOnClose() {
        val payload = ByteArray(12 * 1024) { idx -> ((idx * 7 + 3) and 0xFF).toByte() }
        val encoded = Base64.getEncoder().encodeToString(payload)
        val expectedSha = PartPayloadHasher.sha256Hex(payload)

        for (prefix in listOf("json-mms-part-", "xml-mms-part-")) {
            val stagingDir = tempFolder.newFolder("staging-$prefix")
            val decoder =
                BackupBase64PartDecoder(
                    stagingDirectory = stagingDir,
                    spillThresholdBytes = 4 * 1024,
                    tempFilePrefix = prefix,
                )
            val decoded = decoder.decodeOrNull(encoded)
            assertNotNull(decoded)
            assertEquals(expectedSha, decoded!!.sha256Hex)
            assertEquals(payload.size.toLong(), decoded.byteSize)

            val spilledFiles = stagingDir.listFiles().orEmpty()
            assertEquals(1, spilledFiles.size)
            assertTrue(
                "Expected spilled file name to start with '$prefix', got '${spilledFiles[0].name}'",
                spilledFiles[0].name.startsWith(prefix),
            )
            assertTrue(spilledFiles[0].name.endsWith(".bin"))

            val readBack = decoded.staged.openInputStream().use { it.readBytes() }
            assertArrayEquals(payload, readBack)

            decoded.staged.close()
            assertEquals(0, stagingDir.listFiles().orEmpty().size)
        }
    }

    @Test
    fun base64PartDecoder_cleansUpSpilledTempFileOnMalformedTail() {
        val stagingDir = tempFolder.newFolder("staging-malformed-tail")
        val decoder =
            BackupBase64PartDecoder(
                stagingDirectory = stagingDir,
                spillThresholdBytes = 256,
                tempFilePrefix = "json-mms-part-",
            )
        val validPrefix = Base64.getEncoder().encodeToString(ByteArray(1026) { 0x2A })
        val malformed = validPrefix + "@@@invalid@@@"

        assertNull(decoder.decodeOrNull(malformed))
        assertEquals(0, stagingDir.listFiles().orEmpty().size)
    }

    @Test
    fun stagedAttachmentSource_preservesFormatLabelInMissingDigestException() {
        val digest = "a".repeat(64)
        for (formatLabel in listOf("JSON", "XML")) {
            val source = StagedBackupAttachmentSource(emptyMap(), formatLabel = formatLabel)
            assertFalse(source.attachmentExists(digest))
            var caught: IOException? = null
            try {
                source.openAttachmentInputStream(digest)
            } catch (e: IOException) {
                caught = e
            }
            assertNotNull(caught)
            assertEquals("Missing staged $formatLabel attachment for digest $digest", caught!!.message)
        }
    }

    @Test
    fun backupImportSession_recordMalformedCapsWarningsAndSupportsWarningFreeCounting() =
        runBlocking {
            val fingerprinter = RestoreFingerprinter()
            val store = InMemorySmsRestoreStore()

            val jsonSession =
                BackupImportSession.create(
                    fingerprinter = fingerprinter,
                    restoreStore = store,
                    overwriteExisting = false,
                    contentSelection = RestoreContentSelection(),
                    onProgress = null,
                )
            repeat(40) { idx ->
                jsonSession.recordMalformed("Malformed entry #$idx")
            }
            val jsonReport = jsonSession.toReport()
            assertEquals(40, jsonReport.skippedMalformed)
            assertEquals(32, jsonReport.warnings.size)

            val xmlSession =
                BackupImportSession.create(
                    fingerprinter = fingerprinter,
                    restoreStore = store,
                    overwriteExisting = false,
                    contentSelection = RestoreContentSelection(),
                    onProgress = null,
                )
            repeat(5) {
                xmlSession.recordMalformed()
            }
            val xmlReport = xmlSession.toReport()
            assertEquals(5, xmlReport.skippedMalformed)
            assertTrue(xmlReport.warnings.isEmpty())
        }

    @Test
    fun fingerprintBackupMmsRecord_isDeterministicForBinaryAndTextParts() {
        val fingerprinter = RestoreFingerprinter()
        val sha = PartPayloadHasher.sha256Hex(byteArrayOf(1, 2, 3, 4))
        val record =
            MmsMessageRecord(
                timestampEpochMs = 1_765_000_000_000L,
                messageBox = 1,
                messageId = "mms-shared-fp-1",
                subject = "Test",
                addresses = listOf(MmsAddressRecord(type = MmsAddressRole.TYPE_FROM, address = "+15550001234")),
                parts =
                    listOf(
                        MmsPartRecord(
                            seq = 0,
                            contentType = "text/plain",
                            fileName = "",
                            inlineText = "Hello",
                            blobSha256 = null,
                            byteSize = 5L,
                        ),
                        MmsPartRecord(
                            seq = 1,
                            contentType = "image/jpeg",
                            fileName = "photo.jpg",
                            inlineText = null,
                            blobSha256 = sha.uppercase(),
                            byteSize = 4L,
                        ),
                    ),
            )
        val fp1 = fingerprintBackupMmsRecord(fingerprinter, record)
        val fp2 = fingerprintBackupMmsRecord(fingerprinter, record.copy())
        assertEquals(fp1, fp2)
        assertTrue(fp1.isNotBlank())
    }

    @Test
    fun backupPreviewMmsPartAccumulator_ignoresSmilAndTreatsBinaryTextPlainAsAttachment() {
        val parts = BackupPreviewMmsPartAccumulator()
        parts.recordPart(contentType = "   ", text = "ignored", hasBinaryData = false)
        parts.recordPart(contentType = "APPLICATION/SMIL", text = "<smil/>", hasBinaryData = false)
        assertFalse(parts.hasAnyPart)
        assertEquals(0, parts.binaryPartCount)
        assertNull(parts.textSnippet)

        // Binary text/plain part aligns with Pass 2 semantics: counted as attachment, not inline snippet.
        parts.recordPart(contentType = "text/plain; charset=utf-8", text = "Attached note", hasBinaryData = true)
        assertTrue(parts.hasAnyPart)
        assertEquals(1, parts.binaryPartCount)
        assertNull(parts.textSnippet)

        // First non-blank inline text/plain part populates the snippet; subsequent ones do not overwrite it.
        parts.recordPart(contentType = "text/plain", text = "   ", hasBinaryData = false)
        parts.recordPart(contentType = "text/plain", text = "First inline snippet", hasBinaryData = false)
        parts.recordPart(contentType = "text/plain", text = "Second inline snippet", hasBinaryData = false)
        parts.recordPart(contentType = "image/jpeg", text = null, hasBinaryData = true)
        assertEquals(2, parts.binaryPartCount)
        assertEquals("First inline snippet", parts.textSnippet)
    }

    @Test
    fun previewScanners_haveJsonAndXmlParityAcrossSmsMmsTimestampsSmilAndBinaryTextParts() =
        runBlocking {
            val binaryTextPayload = Base64.getEncoder().encodeToString("attached-text-file".toByteArray(Charsets.UTF_8))
            val imagePayload = Base64.getEncoder().encodeToString(byteArrayOf(1, 2, 3, 4))

            val json = buildParitySampleJson(imagePayload = imagePayload, binaryTextPayload = binaryTextPayload)
            val xml = buildParitySampleXml(imagePayload = imagePayload, binaryTextPayload = binaryTextPayload)

            val jsonPreview = scanUnifiedMessageBackupPreview(ByteArrayInputStream(json.toByteArray(Charsets.UTF_8)))
            val xmlPreview = scanUnifiedMessageBackupPreview(ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8)))

            assertEquals(xmlPreview, jsonPreview)
            assertEquals(1, jsonPreview.smsCount)
            assertEquals(2, jsonPreview.mmsCount)
            assertEquals(2, jsonPreview.attachmentCount)
            assertEquals(1_765_000_100_000L, jsonPreview.earliestTimestampEpochMs)
            assertEquals(1_765_000_300_456L, jsonPreview.latestTimestampEpochMs)
            assertEquals(3, jsonPreview.conversations.size)

            val byLabel = jsonPreview.conversations.associateBy { it.displayLabel }
            assertEquals("Plain SMS message", byLabel.getValue("+15551112222").latestSnippet)
            assertEquals("Inline MMS caption", byLabel.getValue("+15553334444").latestSnippet)
            assertEquals(1_765_000_200_000L, byLabel.getValue("+15553334444").latestTimestampEpochMs)
            assertEquals("Fallback subject", byLabel.getValue("+15555556666").latestSnippet)
            assertEquals(1_765_000_300_456L, byLabel.getValue("+15555556666").latestTimestampEpochMs)
        }

    private fun buildParitySampleJson(
        imagePayload: String,
        binaryTextPayload: String,
    ): String =
        """
        [
          {
            "backup_type": "SMS",
            "address": "+15551112222",
            "date": 1765000100000,
            "type": 1,
            "body": "Plain SMS message"
          },
          {
            "backup_type": "MMS",
            "date": 1765000200,
            "msg_box": 1,
            "sub": "Ignored because plain text exists",
            "addresses": [
              { "address": "+15553334444", "type": 137 }
            ],
            "parts": [
              { "ct": "application/smil", "text": "<smil/>" },
              { "ct": "text/plain", "text": "Inline MMS caption" },
              { "ct": "text/plain", "text": "Second caption ignored" },
              { "ct": "image/jpeg", "data": "$imagePayload" }
            ]
          },
          {
            "backup_type": "MMS",
            "date": 1765000300456,
            "msg_box": 1,
            "sub": "Fallback subject",
            "addresses": [
              { "address": "+15555556666", "type": 137 }
            ],
            "parts": [
              { "ct": "application/smil", "text": "<smil/>" },
              { "ct": "text/plain", "text": "Should not become snippet when binary data is present", "data": "$binaryTextPayload" }
            ]
          }
        ]
        """.trimIndent()

    private fun buildParitySampleXml(
        imagePayload: String,
        binaryTextPayload: String,
    ): String =
        """
        <?xml version="1.0" encoding="UTF-8"?>
        <smses count="3">
          <sms address="+15551112222" date="1765000100000" type="1" body="Plain SMS message" />
          <mms date="1765000200" msg_box="1" sub="Ignored because plain text exists">
            <parts>
              <part seq="-1" ct="application/smil" text="&lt;smil/&gt;" />
              <part seq="0" ct="text/plain" text="Inline MMS caption" />
              <part seq="1" ct="text/plain" text="Second caption ignored" />
              <part seq="2" ct="image/jpeg" data="$imagePayload" />
            </parts>
            <addrs>
              <addr address="+15553334444" type="137" />
            </addrs>
          </mms>
          <mms date="1765000300456" msg_box="1" sub="Fallback subject">
            <parts>
              <part seq="-1" ct="application/smil" text="&lt;smil/&gt;" />
              <part seq="0" ct="text/plain" text="Should not become snippet when binary data is present" data="$binaryTextPayload" />
            </parts>
            <addrs>
              <addr address="+15555556666" type="137" />
            </addrs>
          </mms>
        </smses>
        """.trimIndent()
}
