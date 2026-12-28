package com.mysmsapp.privatesms.feature.finance

import android.graphics.Bitmap
import android.os.Build
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class PdfRendererSessionHolderTest {
    private lateinit var cacheDir: File
    private val samplePdfBytes = "%PDF-1.4\n1 0 obj << /Type /Catalog >> endobj\n%%EOF".encodeToByteArray()

    @Before
    fun setUp() {
        cacheDir = Files.createTempDirectory("pdf_renderer_session_holder_test").toFile()
    }

    @After
    fun tearDown() {
        cacheDir.deleteRecursively()
    }

    @Test
    fun `closeAsync returns immediately while renderPage holds lock and recycles bitmap on mid-render close`() {
        val renderEntered = CountDownLatch(1)
        val allowRenderFinish = CountDownLatch(1)
        val createdBitmapRef = AtomicReference<Bitmap?>(null)
        val openedFileRef = AtomicReference<File?>(null)
        val closeCount = AtomicInteger(0)
        val cleanupDispatcher = StandardTestDispatcher()

        val holder =
            PdfRendererSessionHolder(
                cleanupDispatcher = cleanupDispatcher,
                openDocument = { file ->
                    openedFileRef.set(file)
                    FakePdfDocumentHandle(
                        pageCount = 2,
                        onRenderPage = {
                            renderEntered.countDown()
                            assertTrue(allowRenderFinish.await(5, TimeUnit.SECONDS))
                            Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).also(createdBitmapRef::set)
                        },
                        onClose = { closeCount.incrementAndGet() },
                    )
                },
            )

        val renderResult = AtomicReference<PdfRenderedPage?>(null)
        val worker =
            Thread {
                renderResult.set(holder.renderPage(cacheDir, samplePdfBytes, requestedPage = 0))
            }.apply { start() }

        assertTrue("renderPage should enter synchronized block", renderEntered.await(5, TimeUnit.SECONDS))

        val startNanos = System.nanoTime()
        holder.closeAsync()
        val elapsedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos)

        assertTrue("closeAsync() should return immediately without waiting for lock (took ${elapsedMillis}ms)", elapsedMillis < 50L)

        allowRenderFinish.countDown()
        worker.join(5_000L)
        assertFalse("Worker thread should complete after latch release", worker.isAlive)

        cleanupDispatcher.scheduler.advanceUntilIdle()

        assertNull("renderPage must return null when closed mid-render", renderResult.get())
        val createdBitmap = createdBitmapRef.get()
        assertNotNull("Test handle should have created a bitmap before mid-render close check", createdBitmap)
        assertTrue("Bitmap created during mid-render close must be recycled", createdBitmap!!.isRecycled)
        assertEquals("Native document handle must be closed exactly once", 1, closeCount.get())
        val tempFile = openedFileRef.get()
        assertNotNull(tempFile)
        assertFalse("Temp PDF file must be deleted after mid-render close", tempFile!!.exists())
    }

    @Test
    fun `fast close before renderPage creates no temp file and returns null`() {
        val openCalled = AtomicBoolean(false)
        val cleanupDispatcher = StandardTestDispatcher()
        val holder =
            PdfRendererSessionHolder(
                cleanupDispatcher = cleanupDispatcher,
                openDocument = {
                    openCalled.set(true)
                    FakePdfDocumentHandle(pageCount = 1)
                },
            )

        holder.closeAsync()
        val result = holder.renderPage(cacheDir, samplePdfBytes, requestedPage = 0)
        cleanupDispatcher.scheduler.advanceUntilIdle()

        assertNull(result)
        assertFalse("openDocument must not be invoked after closeAsync()", openCalled.get())
        val viewerDir = File(cacheDir, "receipt_pdf_viewer")
        assertTrue(
            "No temp PDF files should be created after fast close",
            !viewerDir.exists() || viewerDir.listFiles().orEmpty().isEmpty(),
        )
    }

    @Test
    fun `background cleanup deletes temp file and closes handle on cleanupDispatcher`() {
        val openedFileRef = AtomicReference<File?>(null)
        val closeCount = AtomicInteger(0)
        val cleanupDispatcher = StandardTestDispatcher()
        val holder =
            PdfRendererSessionHolder(
                cleanupDispatcher = cleanupDispatcher,
                openDocument = { file ->
                    openedFileRef.set(file)
                    FakePdfDocumentHandle(
                        pageCount = 3,
                        onClose = { closeCount.incrementAndGet() },
                    )
                },
            )

        val rendered = holder.renderPage(cacheDir, samplePdfBytes, requestedPage = 1)
        assertNotNull(rendered)
        assertEquals(3, rendered!!.pageCount)
        val tempFile = openedFileRef.get()
        assertNotNull(tempFile)
        assertTrue("Temp PDF file should exist while session is active", tempFile!!.exists())

        holder.closeAsync()
        // Cleanup has been scheduled on cleanupDispatcher, not run synchronously on caller thread
        assertTrue("Temp PDF file should remain until cleanupDispatcher runs", tempFile.exists())
        assertEquals(0, closeCount.get())

        cleanupDispatcher.scheduler.advanceUntilIdle()

        assertFalse("Temp PDF file must be deleted by background cleanup", tempFile.exists())
        assertEquals("Native document handle must be closed once", 1, closeCount.get())
        rendered.bitmap.recycle()
    }

    @Test
    fun `close during openDocument closes handle, deletes temp file, and returns null`() {
        val openEntered = CountDownLatch(1)
        val allowOpenFinish = CountDownLatch(1)
        val openedFileRef = AtomicReference<File?>(null)
        val closeCount = AtomicInteger(0)
        val cleanupDispatcher = StandardTestDispatcher()

        val holder =
            PdfRendererSessionHolder(
                cleanupDispatcher = cleanupDispatcher,
                openDocument = { file ->
                    openedFileRef.set(file)
                    openEntered.countDown()
                    assertTrue(allowOpenFinish.await(5, TimeUnit.SECONDS))
                    FakePdfDocumentHandle(
                        pageCount = 1,
                        onClose = { closeCount.incrementAndGet() },
                    )
                },
            )

        val renderResult = AtomicReference<PdfRenderedPage?>(null)
        val worker =
            Thread {
                renderResult.set(holder.renderPage(cacheDir, samplePdfBytes, requestedPage = 0))
            }.apply { start() }

        assertTrue(openEntered.await(5, TimeUnit.SECONDS))
        holder.closeAsync()
        allowOpenFinish.countDown()
        worker.join(5_000L)
        cleanupDispatcher.scheduler.advanceUntilIdle()

        assertNull(renderResult.get())
        assertEquals(1, closeCount.get())
        val tempFile = openedFileRef.get()
        assertNotNull(tempFile)
        assertFalse(tempFile!!.exists())
    }

    private class FakePdfDocumentHandle(
        override val pageCount: Int,
        private val onRenderPage: (Int) -> Bitmap = { Bitmap.createBitmap(8, 8, Bitmap.Config.ARGB_8888) },
        private val onClose: () -> Unit = {},
    ) : PdfDocumentHandle {
        override fun renderPage(pageIndex: Int): Bitmap = onRenderPage(pageIndex)

        override fun close() {
            onClose()
        }
    }
}
