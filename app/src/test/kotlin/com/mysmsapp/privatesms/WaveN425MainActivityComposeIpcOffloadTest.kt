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
import org.junit.Assert.assertNotNull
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
import kotlin.system.measureNanoTime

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
                Intent(context, MainActivity::class.java).apply {
                    putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                    putExtra(ComposeDestination.EXTRA_BODY, "Stale slow draft")
                    putStringArrayListExtra(
                        ComposeDestination.EXTRA_ATTACHMENT_URIS,
                        arrayListOf("content://com.example.slow/media/1.jpg"),
                    )
                }
            val fastIntent =
                Intent(context, MainActivity::class.java).apply {
                    putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                    putExtra(ComposeDestination.EXTRA_BODY, "Latest fast draft")
                    putStringArrayListExtra(
                        ComposeDestination.EXTRA_ATTACHMENT_URIS,
                        arrayListOf("content://com.example.fast/media/2.jpg"),
                    )
                }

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
        val simulatedIpcLatencyMs = 45L
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "test-main-compose-bench-io") }
        val slowPm = createDelayedPackageManager(simulatedIpcLatencyMs)
        val shareIntent =
            createComposeShareIntent(
                body = "Benchmark multi-URI share",
                attachmentUris =
                    listOf(
                        "content://com.example.gallery/media/1.jpg",
                        "content://com.example.camera/media/2.jpg",
                        "content://com.example.downloads/media/3.jpg",
                    ),
            )

        // Baseline synchronous extraction cost for 3 URIs (~135ms)
        val syncBaselineMs =
            TimeUnit.NANOSECONDS.toMillis(
                measureNanoTime {
                    val draft = extractComposeDraftFromActivityIntent(shareIntent, context.packageName, slowPm)
                    assertNotNull(draft)
                },
            )
        assertTrue(
            "Expected sync baseline >= ${simulatedIpcLatencyMs * 3}ms, was ${syncBaselineMs}ms",
            syncBaselineMs >= simulatedIpcLatencyMs * 3,
        )

        try {
            val controller = Robolectric.buildActivity(MainActivity::class.java)
            val activity = controller.get()
            activity.composeGrantIoDispatcher = ioExecutor.asCoroutineDispatcher()
            activity.composePackageManagerProvider = { slowPm }
            controller.create()

            val mainThreadDispatchMs =
                TimeUnit.NANOSECONDS.toMillis(measureNanoTime { controller.newIntent(shareIntent) })

            assertTrue(
                "Main-thread newIntent dispatch (${mainThreadDispatchMs}ms) must stay far below sync IPC baseline (${syncBaselineMs}ms)",
                mainThreadDispatchMs < simulatedIpcLatencyMs,
            )

            awaitPendingDraft(activity) { it?.body == "Benchmark multi-URI share" }
            assertEquals(
                3,
                activity.pendingComposeDraftState.value
                    ?.attachmentUris
                    ?.size,
            )
            controller.destroy()
        } finally {
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun composeSmsEntryActivity_skipsPackageManagerIpcOnMainThread_withDelayedPackageManager() {
        val simulatedIpcLatencyMs = 60L
        val baselineResolveCalls = AtomicInteger(0)
        val baselinePm = createDelayedPackageManager(simulatedIpcLatencyMs, baselineResolveCalls)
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
        val syncBaselineMs =
            TimeUnit.NANOSECONDS.toMillis(
                measureNanoTime {
                    IncomingComposeUriValidator.filterValidIncomingAttachmentUris(
                        context = wrappedContext,
                        sourceIntent = shareIntent,
                        rawUris = uris.map(Uri::toString),
                        verifyProviderOwnership = true,
                    )
                },
            )
        assertEquals(3, baselineResolveCalls.get())
        assertTrue(
            "Expected sync baseline >= ${simulatedIpcLatencyMs * 3}ms, was ${syncBaselineMs}ms",
            syncBaselineMs >= simulatedIpcLatencyMs * 3,
        )

        val entryResolveCalls = AtomicInteger(0)
        val entryPm = createDelayedPackageManager(simulatedIpcLatencyMs, entryResolveCalls)
        val controller = Robolectric.buildActivity(ComposeSmsEntryActivity::class.java, shareIntent)
        controller.get().packageManagerOverride = entryPm
        val entryOnCreateMs = TimeUnit.NANOSECONDS.toMillis(measureNanoTime { controller.create() })
        shadowOf(Looper.getMainLooper()).idle()
        val forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        controller.destroy()

        assertEquals(0, entryResolveCalls.get())
        assertTrue(
            "ComposeSmsEntryActivity.onCreate() (${entryOnCreateMs}ms) must stay below sync IPC baseline (${syncBaselineMs}ms)",
            entryOnCreateMs < syncBaselineMs,
        )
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
            }
        }

    private fun createDelayedPackageManager(
        delayMs: Long,
        resolveCalls: AtomicInteger? = null,
    ): PackageManager {
        val pm = mockk<PackageManager>(relaxed = true)
        every {
            pm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers {
            resolveCalls?.incrementAndGet()
            Thread.sleep(delayMs)
            ProviderInfo().apply { packageName = "com.example.external" }
        }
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
