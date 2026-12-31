package com.mysmsapp.privatesms

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN425MainActivityComposeIpcOffloadTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun mainActivityColdStartAndNewIntent_resolveContentProviderExclusivelyOnIoDispatcher_andRejectUnsafeUris() {
        val ioThreadPrefix = "test-main-compose-io"
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadPrefix) }
        val observedThreads = CopyOnWriteArrayList<String>()
        val mainThreadName = Looper.getMainLooper().thread.name
        val recordingPm = createRecordingPackageManager(observedThreads = observedThreads)

        val coldStartIntent =
            createComposeShareIntent(
                recipients = "+15550001111",
                body = "Cold start share",
                attachmentUris =
                    listOf(
                        "content://com.example.gallery/media/safe1.jpg",
                        "content://com.evil.alias.ownprovider/secret.db",
                        "content://com.example.gallery/%2e%2e/traversal.jpg",
                        "file:///etc/hosts",
                    ),
            )
        val newShareIntent =
            createComposeShareIntent(
                recipients = "+15550002222",
                body = "Warm share",
                attachmentUris =
                    listOf(
                        "content://com.example.gallery/media/safe2.jpg",
                        "content://com.evil.alias.ownprovider/vault.db",
                    ),
            )

        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java, coldStartIntent)
            val activity = controller.get()
            activity.composeGrantIoDispatcher = ioExecutor.asCoroutineDispatcher()
            activity.composePackageManagerProvider = { recordingPm }

            controller.create()
            awaitPendingDraft(activity) { it?.body == "Cold start share" }
            val coldDraft = requireNotNull(activity.pendingComposeDraftState.value)
            assertEquals("+15550001111", coldDraft.recipients)
            assertEquals(listOf("content://com.example.gallery/media/safe1.jpg"), coldDraft.attachmentUris)

            controller.newIntent(newShareIntent)
            assertFalse(newShareIntent.hasExtra(ComposeDestination.EXTRA_OPEN_COMPOSE))
            assertFalse(newShareIntent.hasExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS))
            assertFalse(newShareIntent.hasExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))

            awaitPendingDraft(activity) { it?.body == "Warm share" }
            val warmDraft = requireNotNull(activity.pendingComposeDraftState.value)
            assertEquals("+15550002222", warmDraft.recipients)
            assertEquals(listOf("content://com.example.gallery/media/safe2.jpg"), warmDraft.attachmentUris)

            assertTrue("Expected resolveContentProvider calls to be recorded", observedThreads.size >= 4)
            assertTrue(
                "Zero calls on main thread ($mainThreadName): $observedThreads",
                observedThreads.none { it.startsWith(mainThreadName) },
            )
            assertTrue("All calls on IO dispatcher: $observedThreads", observedThreads.all { it.startsWith(ioThreadPrefix) })
            controller.destroy()
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun rapidNewIntentEvents_cancelPriorValidationJob_soLatestDraftWins() {
        val ioExecutor = Executors.newFixedThreadPool(2) { runnable -> Thread(runnable, "test-main-compose-race-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)

        val racingPm = mockk<PackageManager>()
        every {
            racingPm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers {
            val authority = firstArg<String>()
            if (authority == "com.example.slow") {
                firstStarted.countDown()
                releaseFirst.await(2, TimeUnit.SECONDS)
            }
            ProviderInfo().apply { packageName = "com.example.external" }
        }

        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java)
            val activity = controller.get()
            activity.composeGrantIoDispatcher = ioDispatcher
            activity.composePackageManagerProvider = { racingPm }
            controller.create()

            val slowIntent =
                createComposeShareIntent(
                    body = "Stale slow draft",
                    attachmentUris = listOf("content://com.example.slow/media/1.jpg"),
                )
            val fastIntent =
                createComposeShareIntent(
                    body = "Latest fast draft",
                    attachmentUris = listOf("content://com.example.fast/media/2.jpg"),
                )

            controller.newIntent(slowIntent)
            assertTrue(firstStarted.await(2, TimeUnit.SECONDS))

            controller.newIntent(fastIntent)
            awaitPendingDraft(activity) { it?.body == "Latest fast draft" }

            // Release the stale job and drain main looper to verify stale result never overwrites latest draft
            releaseFirst.countDown()
            Thread.sleep(50L)
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals("Latest fast draft", activity.pendingComposeDraftState.value?.body)

            controller.destroy()
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun simulatedBinderLatencyBenchmark_keepsNewIntentMainThreadDispatchBelowIpcLatency() {
        val ioThreadPrefix = "test-main-compose-bench-io"
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadPrefix) }
        val mainThreadName = Looper.getMainLooper().thread.name
        val firstIpcEntered = CountDownLatch(1)
        val releaseIpc = CountDownLatch(1)
        val observedThreads = CopyOnWriteArrayList<String>()
        val gatedPm = createGatedPackageManager(firstIpcEntered, releaseIpc, observedThreads)
        val benchmarkAttachments =
            listOf(
                "content://com.example.gallery/media/1.jpg",
                "content://com.example.camera/media/2.jpg",
                "content://com.example.downloads/media/3.jpg",
            )
        val asyncShareIntent = createComposeShareIntent(body = "Benchmark multi-URI share", attachmentUris = benchmarkAttachments)

        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java)
            val activity = controller.get()
            activity.composeGrantIoDispatcher = ioExecutor.asCoroutineDispatcher()
            activity.composePackageManagerProvider = { gatedPm }
            controller.create()

            controller.newIntent(asyncShareIntent)

            assertTrue("Expected resolveContentProvider to start on IO executor", firstIpcEntered.await(5, TimeUnit.SECONDS))
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("Draft must remain pending while IPC is blocked", activity.pendingComposeDraftState.value)
            assertTrue("Zero IPC calls on main thread: $observedThreads", observedThreads.none { it.startsWith(mainThreadName) })

            releaseIpc.countDown()

            awaitPendingDraft(activity) { it?.body == "Benchmark multi-URI share" }
            assertEquals(benchmarkAttachments, activity.pendingComposeDraftState.value?.attachmentUris)
            assertEquals(3, observedThreads.size)
            assertTrue("Zero IPC calls on main thread: $observedThreads", observedThreads.none { it.startsWith(mainThreadName) })
            assertTrue("All IPC calls on IO executor: $observedThreads", observedThreads.all { it.startsWith(ioThreadPrefix) })
            controller.destroy()
        } finally {
            releaseIpc.countDown()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun composeSmsEntryActivity_skipsPackageManagerIpcOnMainThread_withDelayedPackageManager() {
        val baselineResolveCalls = AtomicInteger(0)
        val baselinePm = createCountingPackageManager(baselineResolveCalls)
        val uris =
            arrayListOf(
                Uri.parse("content://com.example.gallery/media/1.jpg"),
                Uri.parse("content://com.example.camera/media/2.jpg"),
                Uri.parse("content://com.example.downloads/media/3.jpg"),
            )
        val shareIntent =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/jpeg"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        val wrappedContext =
            object : ContextWrapper(context) {
                override fun getPackageManager(): PackageManager = baselinePm
            }
        IncomingComposeUriValidator.filterValidIncomingAttachmentUris(
            context = wrappedContext,
            sourceIntent = shareIntent,
            rawUris = uris.map(Uri::toString),
            verifyProviderOwnership = true,
        )
        assertEquals(3, baselineResolveCalls.get())

        val entryResolveCalls = AtomicInteger(0)
        val entryPm = createCountingPackageManager(entryResolveCalls)
        val controller = Robolectric.buildActivity(ComposeSmsEntryActivity::class.java, shareIntent)
        controller.get().packageManagerOverride = entryPm
        controller.create()
        shadowOf(Looper.getMainLooper()).idle()
        val forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        controller.destroy()

        assertEquals(0, entryResolveCalls.get())
        assertEquals(uris.map(Uri::toString), forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS))
    }

    private fun createComposeShareIntent(
        recipients: String? = null,
        body: String? = null,
        attachmentUris: List<String> = emptyList(),
    ): Intent =
        Intent(context, MainActivity::class.java).apply {
            putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
            if (recipients != null) putExtra(ComposeDestination.EXTRA_RECIPIENTS, recipients)
            if (body != null) putExtra(ComposeDestination.EXTRA_BODY, body)
            if (attachmentUris.isNotEmpty()) {
                putStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS, ArrayList(attachmentUris))
                ComposeAttachmentHandoff.attachToken(this)
            }
        }

    private fun createCountingPackageManager(resolveCalls: AtomicInteger): PackageManager {
        val pm = mockk<PackageManager>(relaxed = true)
        val answer = {
            resolveCalls.incrementAndGet()
            ProviderInfo().apply { packageName = "com.example.external" }
        }
        every {
            pm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers { answer() }
        @Suppress("DEPRECATION")
        every {
            pm.resolveContentProvider(any<String>(), any<Int>())
        } answers { answer() }
        return pm
    }

    private fun createGatedPackageManager(
        firstIpcEntered: CountDownLatch,
        releaseIpc: CountDownLatch,
        observedThreads: CopyOnWriteArrayList<String>,
    ): PackageManager {
        val pm = mockk<PackageManager>(relaxed = true)
        val answer = {
            observedThreads.add(Thread.currentThread().name)
            firstIpcEntered.countDown()
            releaseIpc.await(5, TimeUnit.SECONDS)
            ProviderInfo().apply { packageName = "com.example.external" }
        }
        every {
            pm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers { answer() }
        @Suppress("DEPRECATION")
        every {
            pm.resolveContentProvider(any<String>(), any<Int>())
        } answers { answer() }
        return pm
    }

    private fun createRecordingPackageManager(observedThreads: CopyOnWriteArrayList<String>): PackageManager {
        val ownPkg = context.packageName
        val pm = mockk<PackageManager>()
        every {
            pm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers {
            observedThreads.add(Thread.currentThread().name)
            val authority = firstArg<String>()
            ProviderInfo().apply {
                packageName =
                    if (authority == "com.evil.alias.ownprovider") {
                        ownPkg
                    } else {
                        "com.example.external"
                    }
            }
        }
        return pm
    }

    private fun awaitPendingDraft(
        activity: MainActivity,
        timeoutMs: Long = 3_000L,
        predicate: (MainActivity.PendingComposeLaunchDraft?) -> Boolean,
    ) {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (predicate(activity.pendingComposeDraftState.value)) return
            Thread.sleep(5L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Timed out waiting for pendingComposeDraft", predicate(activity.pendingComposeDraftState.value))
    }
}
