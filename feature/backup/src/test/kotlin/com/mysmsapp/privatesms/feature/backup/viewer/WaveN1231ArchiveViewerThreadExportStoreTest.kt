package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.feature.backup.export.PlaintextExportFormat
import com.mysmsapp.privatesms.feature.backup.export.PlaintextMessageExporter
import com.mysmsapp.privatesms.feature.backup.ui.ArchiveViewerExportVaultLockedException
import com.mysmsapp.privatesms.feature.backup.ui.buildArchiveViewerExportFileName
import com.mysmsapp.privatesms.feature.backup.ui.buildArchiveViewerThreadExportDataSource
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1231ArchiveViewerThreadExportStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun streamConversationMessages_streamsAcrossMultipleBatchesInStrictChronologicalAndIdOrder() =
        runTest {
            val cacheRoot = tempFolder.newFolder("wave_n1231_stream_order")
            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                store.insertMessageBatch(
                    listOf(
                        smsRow(body = "Msg 5", timestampMs = 3_000L),
                        smsRow(body = "Msg 1", timestampMs = 1_000L),
                        smsRow(body = "Msg 2 tie A", timestampMs = 2_000L, isIncoming = false),
                        smsRow(body = "Msg 3 tie B", timestampMs = 2_000L),
                        smsRow(key = "+15559999999", body = "Different conversation", timestampMs = 2_500L),
                        smsRow(body = "Msg 4 tie C", timestampMs = 2_000L, isIncoming = false),
                        smsRow(body = "Msg 6", timestampMs = 4_000L),
                    ),
                )

                val streamed =
                    store
                        .streamConversationMessages(
                            conversationKey = "+15551234567",
                            includeProtected = false,
                            batchSize = 2,
                        ).toList()

                assertEquals(
                    listOf("Msg 1", "Msg 2 tie A", "Msg 3 tie B", "Msg 4 tie C", "Msg 5", "Msg 6"),
                    streamed.map { it.body },
                )
            }
        }

    @Test
    fun streamConversationMessages_filtersProtectedScopesWhenLockedAndIncludesWhenUnlocked() =
        runTest {
            val cacheRoot = tempFolder.newFolder("wave_n1231_stream_scopes")
            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                store.insertMessageBatch(
                    listOf(
                        smsRow(body = "Inbox first", timestampMs = 1_000L, scope = ArchiveMessageScope.INBOX),
                        smsRow(body = "Vault middle", timestampMs = 2_000L, scope = ArchiveMessageScope.VAULT),
                        smsRow(body = "Trash third", timestampMs = 3_000L, scope = ArchiveMessageScope.TRASH),
                        smsRow(body = "Inbox last", timestampMs = 4_000L, scope = ArchiveMessageScope.INBOX),
                    ),
                )

                val locked =
                    store
                        .streamConversationMessages("+15551234567", includeProtected = false, batchSize = 2)
                        .toList()
                assertEquals(listOf("Inbox first", "Inbox last"), locked.map { it.body })

                val unlocked =
                    store
                        .streamConversationMessages("+15551234567", includeProtected = true, batchSize = 2)
                        .toList()
                assertEquals(
                    listOf("Inbox first", "Vault middle", "Trash third", "Inbox last"),
                    unlocked.map { it.body },
                )
            }
        }

    @Test
    fun adapterWithPlaintextExporter_redactsOtpsAndEmitsInlineCssHtml() =
        runTest {
            val cacheRoot = tempFolder.newFolder("wave_n1231_adapter_html")
            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertOtpAndMmsSampleRows(store)
                val dataSource =
                    buildArchiveViewerThreadExportDataSource(
                        store = store,
                        conversationKey = "+15551234567",
                        includeProtected = false,
                        createdAtEpochMs = 1_700_000_010_000L,
                        isExportAuthorized = { true },
                    )
                val htmlOut = ByteArrayOutputStream()
                val htmlSummary =
                    PlaintextMessageExporter().exportStream(
                        dataSource = dataSource,
                        format = PlaintextExportFormat.HTML,
                        outputStream = htmlOut,
                        includeVaultAndTrash = false,
                    )
                assertEquals(2, htmlSummary.exportedCount)
                val html = htmlOut.toString(StandardCharsets.UTF_8.name())
                assertTrue(html.contains("<style>"))
                assertFalse(html.contains("<link"))
                assertFalse(html.contains("<script>alert(1)</script>"))
                assertTrue(html.contains("&lt;script&gt;alert(1)&lt;/script&gt;"))
                assertFalse("OTP digits must be redacted in HTML", html.contains("482910"))
                assertTrue(html.contains("Statement"))
                assertTrue(html.contains("statement.pdf"))
            }
        }

    @Test
    fun adapterWithPlaintextExporter_sanitizesCsvAndWritesPdfTxtJsonWithOtpRedaction() =
        runTest {
            val cacheRoot = tempFolder.newFolder("wave_n1231_adapter_other_formats")
            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                insertOtpAndMmsSampleRows(store)
                store.insertMessageBatch(listOf(smsRow(key = "+15557770000", body = "=CMD|' /C calc'!A0", timestampMs = 3L)))
                val exporter = PlaintextMessageExporter()

                val formulaCsvOut = ByteArrayOutputStream()
                exporter.exportStream(
                    dataSource =
                        buildArchiveViewerThreadExportDataSource(
                            store = store,
                            conversationKey = "+15557770000",
                            includeProtected = false,
                            createdAtEpochMs = 1_700_000_010_000L,
                            isExportAuthorized = { true },
                        ),
                    format = PlaintextExportFormat.CSV,
                    outputStream = formulaCsvOut,
                    includeVaultAndTrash = false,
                )
                assertTrue("CSV formula must be prefixed", formulaCsvOut.toString("UTF-8").contains("'=CMD"))

                val dataSource =
                    buildArchiveViewerThreadExportDataSource(
                        store = store,
                        conversationKey = "+15551234567",
                        includeProtected = false,
                        createdAtEpochMs = 1_700_000_010_000L,
                        isExportAuthorized = { true },
                    )
                val pdfOut = ByteArrayOutputStream()
                val pdfSummary = exporter.exportStream(dataSource, PlaintextExportFormat.PDF, pdfOut, includeVaultAndTrash = false)
                assertEquals(2, pdfSummary.exportedCount)
                assertTrue(String(pdfOut.toByteArray().copyOfRange(0, 8), StandardCharsets.US_ASCII).startsWith("%PDF-1.4"))

                for (format in listOf(PlaintextExportFormat.CSV, PlaintextExportFormat.TXT, PlaintextExportFormat.JSON)) {
                    val out = ByteArrayOutputStream()
                    val summary = exporter.exportStream(dataSource, format, out, includeVaultAndTrash = false)
                    assertEquals(2, summary.exportedCount)
                    val text = out.toString(StandardCharsets.UTF_8.name())
                    assertFalse("OTP digits must be redacted in ${format.name}", text.contains("482910"))
                    assertTrue(text.contains("statement.pdf"))
                }
            }
        }

    @Test
    fun adapterThrowsVaultLockedException_whenAuthorizationRevokedMidStream() =
        runTest {
            val cacheRoot = tempFolder.newFolder("wave_n1231_adapter_lock")
            EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
                store.insertMessageBatch((1..5).map { idx -> smsRow(body = "Message $idx", timestampMs = 1_000L * idx) })
                val checks = AtomicInteger(0)
                val dataSource =
                    buildArchiveViewerThreadExportDataSource(
                        store = store,
                        conversationKey = "+15551234567",
                        includeProtected = true,
                        createdAtEpochMs = 1_700_000_010_000L,
                        isExportAuthorized = { checks.incrementAndGet() <= 2 },
                    )
                try {
                    dataSource.smsMessages().toList()
                    fail("Expected ArchiveViewerExportVaultLockedException")
                } catch (_: ArchiveViewerExportVaultLockedException) {
                    // Expected cancellation on vault lock
                }
            }
        }

    @Test
    fun buildArchiveViewerExportFileName_sanitizesLabelAndAppendsFormatExtension() {
        assertEquals(
            "thread-Alice_Smith.html",
            buildArchiveViewerExportFileName("Alice Smith", "+15551234567", PlaintextExportFormat.HTML),
        )
        assertEquals(
            "thread-1_555_123-4567.csv",
            buildArchiveViewerExportFileName("../+1 (555) 123-4567", "+15551234567", PlaintextExportFormat.CSV),
        )
        assertEquals(
            "thread-conversation.pdf",
            buildArchiveViewerExportFileName("   ///...   ", "   ", PlaintextExportFormat.PDF),
        )
    }

    private fun smsRow(
        body: String,
        timestampMs: Long,
        key: String = "+15551234567",
        isIncoming: Boolean = true,
        scope: ArchiveMessageScope = ArchiveMessageScope.INBOX,
    ): ArchiveMessageInsertRow =
        ArchiveMessageInsertRow(
            conversationKey = key,
            senderLabel = "Alice Smith",
            senderAddress = key,
            timestampEpochMs = timestampMs,
            isIncoming = isIncoming,
            protocol = ArchiveMessageProtocol.SMS,
            body = body,
            storageScope = scope,
        )

    private fun insertOtpAndMmsSampleRows(store: EphemeralArchiveViewerStore) {
        store.insertMessageBatch(
            listOf(
                smsRow(
                    body = "Your verification code is 482910. Do not share.",
                    timestampMs = 1_700_000_001_000L,
                ),
                ArchiveMessageInsertRow(
                    conversationKey = "+15551234567",
                    senderLabel = "Acme Bank",
                    senderAddress = "+15551234567",
                    timestampEpochMs = 1_700_000_002_000L,
                    isIncoming = false,
                    protocol = ArchiveMessageProtocol.MMS,
                    body = "=SUM(A1:A2) <script>alert(1)</script>",
                    subject = "Statement",
                    attachments =
                        listOf(
                            ArchiveAttachmentMetadata(
                                contentType = "application/pdf",
                                fileName = "statement.pdf",
                                byteSize = 12_345L,
                            ),
                        ),
                ),
            ),
        )
    }
}
