package com.mysmsapp.privatesms.feature.offers

import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.system.measureTimeMillis

class FileOfferBookmarkStoreConcurrencyTest {
    private lateinit var tempDir: File

    @Before
    fun setUp() {
        tempDir = Files.createTempDirectory("offer_bookmark_concurrency_test_").toFile()
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun `erasure notifier during in-flight initial load leaves bookmarks empty and deletes files`() =
        runBlocking {
            val bookmarksFile = File(tempDir, "private_sms_offer_bookmarks.txt")
            val tempFile = File(tempDir, "private_sms_offer_bookmarks.txt.tmp")
            bookmarksFile.writeText("offer-stale-1\noffer-stale-2", Charsets.UTF_8)
            tempFile.writeText("offer-temp", Charsets.UTF_8)

            val readStarted = CountDownLatch(1)
            val allowReadToFinish = CountDownLatch(1)
            val diskIo =
                ControlledDiskIo(
                    onRead = { file ->
                        readStarted.countDown()
                        assertTrue(allowReadToFinish.await(5, TimeUnit.SECONDS))
                        DefaultOfferBookmarkDiskIo.read(file)
                    },
                )

            val store = FileOfferBookmarkStore(bookmarksFile = bookmarksFile, ioDispatcher = Dispatchers.IO, diskIo = diskIo)
            try {
                assertTrue("Initial disk read should start", readStarted.await(5, TimeUnit.SECONDS))

                DatabaseDataErasureNotifier.notifyAllAppDataErased()
                assertTrue("In-memory bookmarks must clear immediately on erasure", store.bookmarkedOfferIds.value.isEmpty())

                allowReadToFinish.countDown()
                withTimeout(5_000L) {
                    store.awaitInitialLoadForTest()
                    store.awaitPendingPersistence()
                }

                assertTrue("Stale disk IDs must not resurrect after erasure", store.bookmarkedOfferIds.value.isEmpty())
                assertFalse("Bookmarks file must be deleted", bookmarksFile.exists())
                assertFalse("Bookmarks temp file must be deleted", tempFile.exists())
            } finally {
                allowReadToFinish.countDown()
                store.close()
            }
        }

    @Test
    fun `clearAll during in-flight initial load leaves bookmarks empty and deletes files`() =
        runBlocking {
            val bookmarksFile = File(tempDir, "private_sms_offer_bookmarks.txt")
            val tempFile = File(tempDir, "private_sms_offer_bookmarks.txt.tmp")
            bookmarksFile.writeText("offer-stale-1\noffer-stale-2", Charsets.UTF_8)
            tempFile.writeText("offer-temp", Charsets.UTF_8)

            val readStarted = CountDownLatch(1)
            val allowReadToFinish = CountDownLatch(1)
            val diskIo =
                ControlledDiskIo(
                    onRead = { file ->
                        readStarted.countDown()
                        assertTrue(allowReadToFinish.await(5, TimeUnit.SECONDS))
                        DefaultOfferBookmarkDiskIo.read(file)
                    },
                )

            val store = FileOfferBookmarkStore(bookmarksFile = bookmarksFile, ioDispatcher = Dispatchers.IO, diskIo = diskIo)
            try {
                assertTrue("Initial disk read should start", readStarted.await(5, TimeUnit.SECONDS))

                withTimeout(5_000L) {
                    store.clearAll()
                }
                assertTrue(store.bookmarkedOfferIds.value.isEmpty())
                assertFalse("Bookmarks file must be deleted by clearAll", bookmarksFile.exists())
                assertFalse("Bookmarks temp file must be deleted by clearAll", tempFile.exists())

                allowReadToFinish.countDown()
                withTimeout(5_000L) {
                    store.awaitInitialLoadForTest()
                    store.awaitPendingPersistence()
                }

                assertTrue("Stale disk IDs must not resurrect after clearAll", store.bookmarkedOfferIds.value.isEmpty())
                assertFalse("Bookmarks file must remain deleted", bookmarksFile.exists())
                assertFalse("Bookmarks temp file must remain deleted", tempFile.exists())
            } finally {
                allowReadToFinish.countDown()
                store.close()
            }
        }

    @Test
    fun `mutations await shared initial load before updating state`() =
        runBlocking {
            val bookmarksFile = File(tempDir, "private_sms_offer_bookmarks.txt")
            bookmarksFile.writeText("offer-disk-1\noffer-disk-2", Charsets.UTF_8)

            val readStarted = CountDownLatch(1)
            val allowReadToFinish = CountDownLatch(1)
            val readCount = AtomicInteger(0)
            val diskIo =
                ControlledDiskIo(
                    onRead = { file ->
                        readCount.incrementAndGet()
                        readStarted.countDown()
                        assertTrue(allowReadToFinish.await(5, TimeUnit.SECONDS))
                        DefaultOfferBookmarkDiskIo.read(file)
                    },
                )

            val store = FileOfferBookmarkStore(bookmarksFile = bookmarksFile, ioDispatcher = Dispatchers.IO, diskIo = diskIo)
            try {
                assertTrue(readStarted.await(5, TimeUnit.SECONDS))

                val toggleDeferred = async(Dispatchers.Default) { store.toggleBookmark("offer-disk-1") }
                val setDeferred = async(Dispatchers.Default) { store.setBookmarked("offer-new-3", true) }

                allowReadToFinish.countDown()
                val toggleResult = withTimeout(5_000L) { toggleDeferred.await() }
                withTimeout(5_000L) { setDeferred.await() }
                withTimeout(5_000L) { store.awaitPendingPersistence() }

                assertFalse("Toggling pre-existing disk bookmark should unbookmark it", toggleResult)
                assertEquals(1, readCount.get())
                assertEquals(setOf("offer-disk-2", "offer-new-3"), store.bookmarkedOfferIds.value)
                assertEquals(setOf("offer-disk-2", "offer-new-3"), DefaultOfferBookmarkDiskIo.read(bookmarksFile))
            } finally {
                allowReadToFinish.countDown()
                store.close()
            }
        }

    @Test
    fun `rapid burst of toggleBookmark and setBookmarked coalesces disk writes and matches final state`() =
        runBlocking {
            val bookmarksFile = File(tempDir, "private_sms_offer_bookmarks.txt")
            val writeCount = AtomicInteger(0)
            val firstWriteStarted = CountDownLatch(1)
            val allowWrites = CountDownLatch(1)
            val diskIo =
                ControlledDiskIo(
                    onWrite = { file, ids ->
                        val callIndex = writeCount.incrementAndGet()
                        if (callIndex == 1) {
                            firstWriteStarted.countDown()
                            assertTrue(allowWrites.await(5, TimeUnit.SECONDS))
                        }
                        DefaultOfferBookmarkDiskIo.write(file, ids)
                    },
                )

            val store = FileOfferBookmarkStore(bookmarksFile = bookmarksFile, ioDispatcher = Dispatchers.IO, diskIo = diskIo)
            try {
                withTimeout(5_000L) { store.awaitInitialLoadForTest() }

                val expected = linkedSetOf<String>()
                assertTrue(store.toggleBookmark("offer-0"))
                expected += "offer-0"
                assertTrue("First write should begin in background", firstWriteStarted.await(5, TimeUnit.SECONDS))

                val totalMutations = 60
                for (index in 1 until totalMutations) {
                    val offerId = "offer-${index % 15}"
                    if (index % 3 == 0) {
                        val bookmarked = index % 2 == 0
                        store.setBookmarked(offerId, bookmarked)
                        if (bookmarked) expected += offerId else expected -= offerId
                    } else {
                        val nowBookmarked = store.toggleBookmark(offerId)
                        if (nowBookmarked) expected += offerId else expected -= offerId
                    }
                }

                assertEquals("In-memory state must reflect all mutations before disk finishes", expected, store.bookmarkedOfferIds.value)
                allowWrites.countDown()
                withTimeout(5_000L) { store.awaitPendingPersistence() }

                assertEquals(expected, store.bookmarkedOfferIds.value)
                assertEquals(expected, DefaultOfferBookmarkDiskIo.read(bookmarksFile))
                assertTrue(
                    "Expected coalesced writes (< $totalMutations) but observed ${writeCount.get()}",
                    writeCount.get() < totalMutations,
                )
            } finally {
                allowWrites.countDown()
                store.close()
            }
        }

    @Test
    fun `rapid concurrent toggle throughput does not serialize callers on slow disk writes`() =
        runBlocking {
            val bookmarksFile = File(tempDir, "private_sms_offer_bookmarks.txt")
            val writeCount = AtomicInteger(0)
            val simulatedWriteDelayMs = 40L
            val diskIo =
                ControlledDiskIo(
                    onWrite = { file, ids ->
                        writeCount.incrementAndGet()
                        Thread.sleep(simulatedWriteDelayMs)
                        DefaultOfferBookmarkDiskIo.write(file, ids)
                    },
                )

            val store = FileOfferBookmarkStore(bookmarksFile = bookmarksFile, ioDispatcher = Dispatchers.IO, diskIo = diskIo)
            try {
                withTimeout(5_000L) { store.awaitInitialLoadForTest() }

                val mutationCount = 40
                val elapsedMs =
                    measureTimeMillis {
                        (0 until mutationCount)
                            .map { index ->
                                async(Dispatchers.Default) {
                                    store.toggleBookmark("offer-bench-$index")
                                }
                            }.awaitAll()
                    }

                val serialFloorMs = mutationCount * simulatedWriteDelayMs
                assertTrue(
                    "Callers should not block on slow disk writes (elapsed=${elapsedMs}ms, serialFloor=${serialFloorMs}ms)",
                    elapsedMs < serialFloorMs / 2,
                )

                withTimeout(5_000L) { store.awaitPendingPersistence() }
                val expected = (0 until mutationCount).map { "offer-bench-$it" }.toSet()
                assertEquals(expected, store.bookmarkedOfferIds.value)
                assertEquals(expected, DefaultOfferBookmarkDiskIo.read(bookmarksFile))
                assertTrue("Expected coalesced writes (< $mutationCount) but got ${writeCount.get()}", writeCount.get() < mutationCount)
            } finally {
                store.close()
            }
        }

    @Test
    fun `clearAll supersedes in-flight write and leaves bookmarks file deleted`() =
        runBlocking {
            val bookmarksFile = File(tempDir, "private_sms_offer_bookmarks.txt")
            val writeStarted = CountDownLatch(1)
            val allowWriteToFinish = CountDownLatch(1)
            val diskIo =
                ControlledDiskIo(
                    onWrite = { file, ids ->
                        writeStarted.countDown()
                        assertTrue(allowWriteToFinish.await(5, TimeUnit.SECONDS))
                        DefaultOfferBookmarkDiskIo.write(file, ids)
                    },
                )

            val store = FileOfferBookmarkStore(bookmarksFile = bookmarksFile, ioDispatcher = Dispatchers.IO, diskIo = diskIo)
            try {
                withTimeout(5_000L) { store.awaitInitialLoadForTest() }
                assertTrue(store.toggleBookmark("offer-1"))
                assertTrue(writeStarted.await(5, TimeUnit.SECONDS))

                val clearDeferred = async(Dispatchers.Default) { store.clearAll() }
                allowWriteToFinish.countDown()
                withTimeout(5_000L) { clearDeferred.await() }

                assertTrue(store.bookmarkedOfferIds.value.isEmpty())
                assertFalse("Bookmarks file must be deleted after in-flight write completes", bookmarksFile.exists())
            } finally {
                allowWriteToFinish.countDown()
                store.close()
            }
        }

    private class ControlledDiskIo(
        private val onRead: (File) -> Set<String> = DefaultOfferBookmarkDiskIo::read,
        private val onWrite: (File, Set<String>) -> Unit = DefaultOfferBookmarkDiskIo::write,
        private val onDelete: (File) -> Unit = DefaultOfferBookmarkDiskIo::delete,
    ) : OfferBookmarkDiskIo {
        override fun read(bookmarksFile: File): Set<String> = onRead(bookmarksFile)

        override fun write(
            bookmarksFile: File,
            ids: Set<String>,
        ) = onWrite(bookmarksFile, ids)

        override fun delete(bookmarksFile: File) = onDelete(bookmarksFile)
    }
}
