package com.mysmsapp.privatesms.feature.backup.viewer

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.SupportSQLiteStatement
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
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
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EphemeralArchiveViewerStoreTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private val testFactoryProvider = ArchiveViewerOpenHelperFactoryProvider { FrameworkSQLiteOpenHelperFactory() }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun insertAndQueryConversationsAndChronologicalFullMessages_paginatesAndDoesNotTruncateBodies() {
        val cacheRoot = tempFolder.newFolder("viewer_cache")
        val longBody =
            "This is a very long archived message body exceeding eighty characters so we can prove " +
                "the archive viewer never truncates message content in the chronological thread reader: " +
                "invoice #INV-2026-9942 approved for $1,250.00 on SIM 1."
        assertTrue(longBody.length > 160)

        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            store.insertMessageBatch(sampleConversationRows(longBody))

            val page1 = store.getConversationsPage(includeProtected = false, offset = 0, limit = 1)
            assertEquals(2, page1.totalCount)
            assertTrue(page1.hasMore)
            assertEquals("+15559876543", page1.items[0].conversationKey)
            assertEquals("Bob Jones", page1.items[0].displayLabel)

            val page2 = store.getConversationsPage(includeProtected = false, offset = 1, limit = 1)
            assertFalse(page2.hasMore)
            assertEquals("+15551234567", page2.items[0].conversationKey)
            assertEquals(2, page2.items[0].messageCount)

            val msgPage1 = store.getMessagesPage("+15551234567", includeProtected = false, offset = 0, limit = 1)
            assertEquals(2, msgPage1.totalCount)
            assertTrue(msgPage1.hasMore)
            assertEquals("First message", msgPage1.items[0].body)

            val msgPage2 = store.getMessagesPage("+15551234567", includeProtected = false, offset = 1, limit = 1)
            assertFalse(msgPage2.hasMore)
            assertEquals(longBody, msgPage2.items[0].body)
            assertEquals("Receipt", msgPage2.items[0].subject)
            assertEquals(1, msgPage2.items[0].simSlot)
            assertEquals("SIM 1 · Work", msgPage2.items[0].simLabel)
            assertEquals(1, msgPage2.items[0].attachments.size)
            assertEquals("image/jpeg", msgPage2.items[0].attachments[0].contentType)
            assertEquals("receipt.jpg", msgPage2.items[0].attachments[0].fileName)
            assertEquals(42_000L, msgPage2.items[0].attachments[0].byteSize)
        }
    }

    private fun sampleConversationRows(longBody: String): List<ArchiveMessageInsertRow> =
        listOf(
            ArchiveMessageInsertRow(
                conversationKey = "+15551234567",
                senderLabel = "Alice Smith",
                senderAddress = "+15551234567",
                timestampEpochMs = 1_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "First message",
                simSlot = 1,
                simLabel = "SIM 1 · Work",
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15551234567",
                senderLabel = "Alice Smith",
                senderAddress = "+15551234567",
                timestampEpochMs = 2_000L,
                isIncoming = false,
                protocol = ArchiveMessageProtocol.MMS,
                body = longBody,
                subject = "Receipt",
                simSlot = 1,
                simLabel = "SIM 1 · Work",
                attachments =
                    listOf(
                        ArchiveAttachmentMetadata(
                            contentType = "image/jpeg",
                            fileName = "receipt.jpg",
                            byteSize = 42_000L,
                        ),
                    ),
            ),
            ArchiveMessageInsertRow(
                conversationKey = "+15559876543",
                senderLabel = "Bob Jones",
                senderAddress = "+15559876543",
                timestampEpochMs = 3_000L,
                isIncoming = true,
                protocol = ArchiveMessageProtocol.SMS,
                body = "Latest conversation",
            ),
        )

    @Test
    fun searchMessages_matchesSenderNameNumberAndBodyWithHighlightsAndHandlesPunctuation() {
        val cacheRoot = tempFolder.newFolder("viewer_search_cache")
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            store.insertMessageBatch(
                listOf(
                    ArchiveMessageInsertRow(
                        conversationKey = "+15550001111",
                        senderLabel = "Dr. Elena Vance",
                        senderAddress = "+15550001111",
                        timestampEpochMs = 1_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.SMS,
                        body = "Your dental appointment is confirmed for Tuesday.",
                    ),
                    ArchiveMessageInsertRow(
                        conversationKey = "+15552223333",
                        senderLabel = "Acme Bank",
                        senderAddress = "+15552223333",
                        timestampEpochMs = 2_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.SMS,
                        body = "Wire transfer code: 884219",
                    ),
                ),
            )

            // Body match
            val bodyHits = store.searchMessages("dental", includeProtected = false)
            assertEquals(1, bodyHits.totalCount)
            assertEquals("+15550001111", bodyHits.items[0].conversationKey)
            assertTrue(bodyHits.items[0].bodyMatchRanges.isNotEmpty())

            // Sender name match
            val senderHits = store.searchMessages("Elena", includeProtected = false)
            assertEquals(1, senderHits.totalCount)
            assertEquals("Dr. Elena Vance", senderHits.items[0].senderLabel)
            assertTrue(senderHits.items[0].senderMatchRanges.isNotEmpty())

            // Sender number match with punctuation
            val phoneHits = store.searchMessages("5552223333", includeProtected = false)
            assertEquals(1, phoneHits.totalCount)
            assertEquals("+15552223333", phoneHits.items[0].conversationKey)

            // Query containing FTS special characters must not crash
            val punctuationHits = store.searchMessages("\"wire\" (code:) *", includeProtected = false)
            assertEquals(1, punctuationHits.totalCount)
        }
    }

    @Test
    fun vaultAndTrashMessages_areHiddenWhenLockedAndRevealedWhenUnlocked() {
        val cacheRoot = tempFolder.newFolder("viewer_vault_cache")
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            store.insertMessageBatch(
                listOf(
                    ArchiveMessageInsertRow(
                        conversationKey = "+15551110000",
                        senderLabel = "Regular Contact",
                        senderAddress = "+15551110000",
                        timestampEpochMs = 1_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.SMS,
                        body = "Public hello",
                        storageScope = ArchiveMessageScope.INBOX,
                    ),
                    ArchiveMessageInsertRow(
                        conversationKey = "+15559990000",
                        senderLabel = "Secret Vault Contact",
                        senderAddress = "+15559990000",
                        timestampEpochMs = 2_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.SMS,
                        body = "Confidential vault passcode",
                        storageScope = ArchiveMessageScope.VAULT,
                    ),
                    ArchiveMessageInsertRow(
                        conversationKey = "+15558880000",
                        senderLabel = "Deleted Thread",
                        senderAddress = "+15558880000",
                        timestampEpochMs = 3_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.SMS,
                        body = "Trashed confidential note",
                        storageScope = ArchiveMessageScope.TRASH,
                    ),
                ),
            )

            // Locked: only INBOX visible, protected count reported accurately, search excludes protected
            val lockedStats = store.getStats(includeProtected = false)
            assertEquals(1, lockedStats.totalConversations)
            assertEquals(1, lockedStats.totalMessages)
            assertEquals(2, lockedStats.protectedMessageCount)

            val lockedConversations = store.getConversationsPage(includeProtected = false)
            assertEquals(1, lockedConversations.items.size)
            assertEquals("+15551110000", lockedConversations.items[0].conversationKey)

            val lockedSearch = store.searchMessages("confidential", includeProtected = false)
            assertEquals(0, lockedSearch.totalCount)

            val lockedVaultThread = store.getMessagesPage("+15559990000", includeProtected = false)
            assertEquals(0, lockedVaultThread.totalCount)

            // Unlocked: all 3 visible and searchable
            val unlockedStats = store.getStats(includeProtected = true)
            assertEquals(3, unlockedStats.totalConversations)
            assertEquals(3, unlockedStats.totalMessages)

            val unlockedSearch = store.searchMessages("confidential", includeProtected = true)
            assertEquals(2, unlockedSearch.totalCount)
        }
    }

    @Test
    fun close_deletesDatabaseWalShmJournalAndZeroizesKey() {
        val cacheRoot = tempFolder.newFolder("viewer_cleanup_cache")
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider)
        val dbFile = store.dbFile
        store.insertMessageBatch(
            listOf(
                ArchiveMessageInsertRow(
                    conversationKey = "+15551234567",
                    senderLabel = "Alice",
                    senderAddress = "+15551234567",
                    timestampEpochMs = 1_000L,
                    isIncoming = true,
                    protocol = ArchiveMessageProtocol.SMS,
                    body = "Ephemeral secret",
                ),
            ),
        )
        assertTrue(dbFile.exists())
        // Simulate WAL/SHM/journal sidecars as well
        val walFile = File("${dbFile.path}-wal").apply { writeText("wal") }
        val shmFile = File("${dbFile.path}-shm").apply { writeText("shm") }
        val journalFile = File("${dbFile.path}-journal").apply { writeText("journal") }

        store.close()

        assertFalse("Main DB file must be deleted on close", dbFile.exists())
        assertFalse("WAL file must be deleted on close", walFile.exists())
        assertFalse("SHM file must be deleted on close", shmFile.exists())
        assertFalse("Journal file must be deleted on close", journalFile.exists())
        assertTrue("In-memory key must be zeroized on close", store.isKeyZeroizedForTesting())
    }

    @Test
    fun extractSearchTerms_tokenizesStripsPunctuationDeduplicatesAndHandlesBlankQueries() {
        assertEquals(emptyList<String>(), EphemeralArchiveViewerStore.extractSearchTerms(""))
        assertEquals(emptyList<String>(), EphemeralArchiveViewerStore.extractSearchTerms("   \t\n  "))
        assertEquals(emptyList<String>(), EphemeralArchiveViewerStore.extractSearchTerms("\"'()*^:"))
        assertEquals(
            listOf("wire", "code", "transfer"),
            EphemeralArchiveViewerStore.extractSearchTerms("  \"wire\"   (code:)  wire\t*transfer^  "),
        )
    }

    @Test
    fun findMatchRanges_mergesOverlappingMatchesAndHandlesEmptyInputs() {
        assertEquals(emptyList<IntRange>(), EphemeralArchiveViewerStore.findMatchRanges("", listOf("wire")))
        assertEquals(emptyList<IntRange>(), EphemeralArchiveViewerStore.findMatchRanges("wire transfer", emptyList()))
        assertEquals(
            listOf(0..5),
            EphemeralArchiveViewerStore.findMatchRanges("abcdef", listOf("abc", "bcd", "ef")),
        )
    }

    @Test
    fun close_waitsForInFlightReadAndRejectsNewReadsImmediately() {
        val cacheRoot = tempFolder.newFolder("viewer_lock_race_cache")
        val gateArmed = AtomicBoolean(false)
        val readEntered = CountDownLatch(1)
        val allowReadFinish = CountDownLatch(1)
        val gatedFactory = createGatedStoreFactoryProvider(gateArmed, readEntered, allowReadFinish)
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, gatedFactory)
        store.insertMessageBatch(sampleConversationRows("Body for lock race test"))

        val readResult = AtomicReference<ArchiveViewerPage<ArchiveViewerConversation>>()
        val readError = AtomicReference<Throwable>()
        gateArmed.set(true)
        val readerThread =
            thread(start = true) {
                runCatching { store.getConversationsPage(includeProtected = false) }
                    .onSuccess { readResult.set(it) }
                    .onFailure { readError.set(it) }
            }
        assertTrue("Reader must enter locked read path", readEntered.await(5, TimeUnit.SECONDS))

        val closeFinished = CountDownLatch(1)
        val closerThread =
            thread(start = true) {
                store.close()
                closeFinished.countDown()
            }
        assertTrue("close() must mark store closed before waiting on write lock", awaitCondition { store.isClosed })
        assertEquals("close() must wait for active reader", 1L, closeFinished.count)

        assertThrowsIllegalState { store.getStats(includeProtected = false) }
        assertThrowsIllegalState { store.getMessagesPage("+15551234567", includeProtected = false) }
        assertThrowsIllegalState { store.searchMessages("First", includeProtected = false) }
        store.close()

        allowReadFinish.countDown()
        readerThread.join(5_000L)
        closerThread.join(5_000L)

        assertEquals(null, readError.get())
        assertEquals(2, readResult.get()?.totalCount)
        assertTrue("close() must finish once active reader completes", closeFinished.await(5, TimeUnit.SECONDS))
        assertFalse("Main DB file must be deleted on close", store.dbFile.exists())
        assertTrue("In-memory key must be zeroized on close", store.isKeyZeroizedForTesting())
    }

    @Test
    fun concurrentReadersAndClose_neverThrowUnexpectedSqliteErrorsAndLeaveStoreClean() {
        val cacheRoot = tempFolder.newFolder("viewer_concurrent_close_cache")
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider)
        store.insertMessageBatch(sampleConversationRows("Concurrent close test body"))

        val readersStarted = CountDownLatch(4)
        val unexpectedErrors = CopyOnWriteArrayList<Throwable>()
        val readers =
            (0 until 4).map { workerIdx ->
                thread(start = true) {
                    readersStarted.countDown()
                    while (!store.isClosed) {
                        try {
                            when (workerIdx % 4) {
                                0 -> store.getConversationsPage(includeProtected = false)
                                1 -> store.getMessagesPage("+15551234567", includeProtected = false)
                                2 -> store.searchMessages("First", includeProtected = false)
                                else -> store.getStats(includeProtected = false)
                            }
                        } catch (_: IllegalStateException) {
                            break
                        } catch (t: Throwable) {
                            unexpectedErrors += t
                            break
                        }
                    }
                }
            }
        assertTrue(readersStarted.await(5, TimeUnit.SECONDS))

        val closers = (0 until 2).map { thread(start = true) { store.close() } }
        closers.forEach { it.join(5_000L) }
        readers.forEach { it.join(5_000L) }

        assertTrue("Unexpected errors during concurrent close: $unexpectedErrors", unexpectedErrors.isEmpty())
        assertTrue(store.isClosed)
        assertFalse(store.dbFile.exists())
        assertTrue(store.isKeyZeroizedForTesting())
    }

    @Test
    fun markClosed_returnsImmediatelyDuringInFlightReadRejectsNewReadsAndAllowsDeferredClose() {
        val cacheRoot = tempFolder.newFolder("viewer_mark_closed_cache")
        val gateArmed = AtomicBoolean(false)
        val readEntered = CountDownLatch(1)
        val allowReadFinish = CountDownLatch(1)
        val store =
            EphemeralArchiveViewerStore.open(
                context,
                cacheRoot,
                createGatedStoreFactoryProvider(gateArmed, readEntered, allowReadFinish),
            )
        store.insertMessageBatch(sampleConversationRows("Body for markClosed test"))
        val walFile = File("${store.dbFile.path}-wal").apply { writeText("wal") }

        val readResult = AtomicReference<ArchiveViewerPage<ArchiveViewerConversation>>()
        val readError = AtomicReference<Throwable>()
        gateArmed.set(true)
        val readerThread =
            thread(start = true) {
                runCatching { store.getConversationsPage(includeProtected = false) }
                    .onSuccess { readResult.set(it) }
                    .onFailure { readError.set(it) }
            }
        assertTrue("Reader must enter locked read path", readEntered.await(5, TimeUnit.SECONDS))

        store.markClosed()
        assertTrue("markClosed() must set isClosed immediately", store.isClosed)
        assertEquals("markClosed() must not wait for active reader", 1L, allowReadFinish.count)
        assertTrue("DB file remains until deferred close() runs", store.dbFile.exists())
        assertThrowsIllegalState { store.getStats(includeProtected = false) }
        assertThrowsIllegalState { store.getMessagesPage("+15551234567", includeProtected = false) }
        assertThrowsIllegalState { store.searchMessages("First", includeProtected = false) }

        allowReadFinish.countDown()
        readerThread.join(5_000L)
        assertEquals(null, readError.get())
        assertEquals(2, readResult.get()?.totalCount)

        store.close()
        store.close()
        assertFalse("Main DB file must be deleted on deferred close", store.dbFile.exists())
        assertFalse("WAL sidecar must be deleted on deferred close", walFile.exists())
        assertTrue("In-memory key must be zeroized on deferred close", store.isKeyZeroizedForTesting())
    }

    @Test
    fun mediaPreviewBlobs_putGetOverwriteAndStripUncachedKeys_behavesCorrectly() {
        val cacheRoot = tempFolder.newFolder("viewer_media_blobs_cache")
        EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider).use { store ->
            val blobA = byteArrayOf(1, 2, 3, 4)
            val blobAUpdated = byteArrayOf(9, 8, 7)
            store.putMediaPreviewBlob(
                mediaKey = "blob-a",
                contentType = "image/jpeg",
                previewBytes = blobA,
            )
            val loaded = store.getMediaPreviewBlob("blob-a")
            assertEquals("blob-a", loaded?.mediaKey)
            assertEquals("image/jpeg", loaded?.contentType)
            assertTrue(blobA.contentEquals(loaded?.previewBytes))
            assertEquals(null, store.getMediaPreviewBlob("missing-key"))

            // Overwrite existing key
            store.putMediaPreviewBlob(
                mediaKey = "blob-a",
                contentType = "image/jpeg",
                previewBytes = blobAUpdated,
            )
            assertTrue(blobAUpdated.contentEquals(store.getMediaPreviewBlob("blob-a")?.previewBytes))

            // Insert message referencing both a cached key and an uncached key
            store.insertMessageBatch(
                listOf(
                    ArchiveMessageInsertRow(
                        conversationKey = "+15551234567",
                        senderLabel = "Alice",
                        senderAddress = "+15551234567",
                        timestampEpochMs = 1_000L,
                        isIncoming = true,
                        protocol = ArchiveMessageProtocol.MMS,
                        body = "Two photos",
                        attachments =
                            listOf(
                                ArchiveAttachmentMetadata(
                                    contentType = "image/jpeg",
                                    fileName = "cached.jpg",
                                    byteSize = 1024L,
                                    previewMediaKey = "blob-a",
                                ),
                                ArchiveAttachmentMetadata(
                                    contentType = "image/png",
                                    fileName = "missing.png",
                                    byteSize = 2048L,
                                    previewMediaKey = "blob-missing",
                                ),
                            ),
                    ),
                ),
            )

            store.stripUncachedPreviewMediaKeys(setOf("blob-missing"))
            val page = store.getMessagesPage("+15551234567", includeProtected = false)
            assertEquals(1, page.items.size)
            val attachments = page.items[0].attachments
            assertEquals(2, attachments.size)
            assertEquals("blob-a", attachments[0].previewMediaKey)
            assertEquals(null, attachments[1].previewMediaKey)
        }
    }

    @Test
    fun close_withMediaPreviewBlobs_deletesDatabaseAndLeavesZeroResidualMediaFiles() {
        val cacheRoot = tempFolder.newFolder("viewer_media_cleanup_cache")
        val store = EphemeralArchiveViewerStore.open(context, cacheRoot, testFactoryProvider)
        store.putMediaPreviewBlob(
            mediaKey = "xml-0",
            contentType = "image/jpeg",
            previewBytes = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xD9.toByte()),
        )
        assertTrue(store.dbFile.exists())

        store.close()

        assertFalse("Main DB file must be deleted on close", store.dbFile.exists())
        assertTrue("In-memory key must be zeroized on close", store.isKeyZeroizedForTesting())
        val residualFiles = cacheRoot.walkTopDown().filter { it.isFile }.toList()
        assertTrue("Expected zero residual files in cacheRoot, found: $residualFiles", residualFiles.isEmpty())
    }

    @Test
    fun putMediaPreviewBlobBatch_reusesCompiledStatementInSingleTransaction_andStripAvoidsTableRewrite() {
        val cacheRoot = tempFolder.newFolder("viewer_batched_media_cache")
        val mediaInsertCompileCount = AtomicInteger(0)
        val messageUpdateCompileCount = AtomicInteger(0)
        val transactionCount = AtomicInteger(0)
        val recordingFactory =
            createRecordingMediaFactoryProvider(mediaInsertCompileCount, messageUpdateCompileCount, transactionCount)

        EphemeralArchiveViewerStore.open(context, cacheRoot, recordingFactory).use { store ->
            store.insertMessageBatch(listOf(sampleBatchPhotoMessageRow(count = 6)))
            mediaInsertCompileCount.set(0)
            messageUpdateCompileCount.set(0)
            transactionCount.set(0)

            val batch =
                (0 until 5).map { idx ->
                    ArchiveMediaBlob("batch-key-$idx", "image/jpeg", byteArrayOf(idx.toByte(), 1, 2, 3))
                }
            store.putMediaPreviewBlobBatch(batch)

            assertEquals("Expected single compiled INSERT for entire batch", 1, mediaInsertCompileCount.get())
            assertEquals("Expected single transaction for entire batch", 1, transactionCount.get())
            for (idx in 0 until 5) {
                assertTrue(byteArrayOf(idx.toByte(), 1, 2, 3).contentEquals(store.getMediaPreviewBlob("batch-key-$idx")?.previewBytes))
            }

            store.stripUncachedPreviewMediaKeys(setOf("batch-key-5"))
            assertEquals("stripUncachedPreviewMediaKeys must not rewrite viewer_messages", 0, messageUpdateCompileCount.get())

            val attachmentsAfterStrip = store.getMessagesPage("+15551234567", includeProtected = false).items[0].attachments
            assertEquals("batch-key-0", attachmentsAfterStrip[0].previewMediaKey)
            assertEquals(null, attachmentsAfterStrip[5].previewMediaKey)

            store.putMediaPreviewBlobBatch(listOf(ArchiveMediaBlob("batch-key-5", "image/jpeg", byteArrayOf(5, 6, 7))))
            val pageAfterPopulate = store.getMessagesPage("+15551234567", includeProtected = false)
            assertEquals("batch-key-5", pageAfterPopulate.items[0].attachments[5].previewMediaKey)
        }
    }

    private fun sampleBatchPhotoMessageRow(count: Int): ArchiveMessageInsertRow =
        ArchiveMessageInsertRow(
            conversationKey = "+15551234567",
            senderLabel = "Alice",
            senderAddress = "+15551234567",
            timestampEpochMs = 1_000L,
            isIncoming = true,
            protocol = ArchiveMessageProtocol.MMS,
            body = "Batch photos",
            attachments =
                (0 until count).map { idx ->
                    ArchiveAttachmentMetadata(
                        contentType = "image/jpeg",
                        fileName = "photo_$idx.jpg",
                        byteSize = 1_024L,
                        previewMediaKey = "batch-key-$idx",
                    )
                },
        )
}

private fun createRecordingMediaFactoryProvider(
    mediaInsertCompileCount: AtomicInteger,
    messageUpdateCompileCount: AtomicInteger,
    transactionCount: AtomicInteger,
): ArchiveViewerOpenHelperFactoryProvider =
    ArchiveViewerOpenHelperFactoryProvider {
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        SupportSQLiteOpenHelper.Factory { config ->
            val delegateHelper = delegateFactory.create(config)
            object : SupportSQLiteOpenHelper by delegateHelper {
                override val writableDatabase: SupportSQLiteDatabase
                    get() {
                        val db = delegateHelper.writableDatabase
                        return object : SupportSQLiteDatabase by db {
                            override fun beginTransaction() {
                                transactionCount.incrementAndGet()
                                db.beginTransaction()
                            }

                            override fun beginTransactionNonExclusive() {
                                transactionCount.incrementAndGet()
                                db.beginTransactionNonExclusive()
                            }

                            override fun compileStatement(sql: String): SupportSQLiteStatement {
                                if (sql.contains("INSERT OR REPLACE INTO archive_media_blobs", ignoreCase = true)) {
                                    mediaInsertCompileCount.incrementAndGet()
                                }
                                if (sql.contains("UPDATE viewer_messages", ignoreCase = true)) {
                                    messageUpdateCompileCount.incrementAndGet()
                                }
                                return db.compileStatement(sql)
                            }
                        }
                    }
            }
        }
    }

private fun createGatedStoreFactoryProvider(
    gateArmed: AtomicBoolean,
    readEntered: CountDownLatch,
    allowReadFinish: CountDownLatch,
): ArchiveViewerOpenHelperFactoryProvider =
    ArchiveViewerOpenHelperFactoryProvider {
        val delegateFactory = FrameworkSQLiteOpenHelperFactory()
        SupportSQLiteOpenHelper.Factory { config ->
            val delegateHelper = delegateFactory.create(config)
            object : SupportSQLiteOpenHelper by delegateHelper {
                override val readableDatabase: SupportSQLiteDatabase
                    get() {
                        if (gateArmed.compareAndSet(true, false)) {
                            readEntered.countDown()
                            allowReadFinish.await(5, TimeUnit.SECONDS)
                        }
                        return delegateHelper.readableDatabase
                    }
            }
        }
    }

private fun awaitCondition(
    timeoutMs: Long = 5_000L,
    predicate: () -> Boolean,
): Boolean {
    val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
    while (System.nanoTime() < deadline) {
        if (predicate()) return true
        Thread.sleep(5L)
    }
    return predicate()
}

private fun assertThrowsIllegalState(block: () -> Unit) {
    try {
        block()
        fail("Expected IllegalStateException on closed store")
    } catch (_: IllegalStateException) {
        // Expected
    }
}
