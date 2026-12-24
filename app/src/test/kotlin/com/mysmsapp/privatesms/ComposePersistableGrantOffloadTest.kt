package com.mysmsapp.privatesms

import android.app.Application
import android.content.ClipData
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ProviderInfo
import android.net.Uri
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ComposePersistableGrantOffloadTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun composeSmsEntryActivity_defersPersistableGrantAndForwardsPersistableFlagWhenOffered() {
        val imageUri = Uri.parse("content://com.example.gallery/media/persistable1.jpg")
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, imageUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(shareIntent).use {
            val shadowApp = shadowOf(context as Application)
            forwarded = requireNotNull(shadowApp.nextStartedActivity)
        }

        assertTrue(
            "ComposeSmsEntryActivity must not call takePersistableUriPermission synchronously on the main thread",
            context.contentResolver.persistedUriPermissions.isEmpty(),
        )
        assertEquals(MainActivity::class.java.name, forwarded.component?.className)
        assertEquals(
            listOf(imageUri.toString()),
            forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
        )
        assertTrue((forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertTrue((forwarded.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0)
    }

    @Test
    fun composeSmsEntryActivity_doesNotSetPersistableFlagWhenOnlyReadGrantIsOffered() {
        val imageUri = Uri.parse("content://com.example.gallery/media/temp1.jpg")
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, imageUri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(shareIntent).use {
            val shadowApp = shadowOf(context as Application)
            forwarded = requireNotNull(shadowApp.nextStartedActivity)
        }

        assertTrue((forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals(0, forwarded.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
    }

    @Test
    fun stripForwardedUriGrantFlags_clearsReadAndPersistableFlagsAndClipData() {
        val imageUri = Uri.parse("content://com.example.gallery/media/strip1.jpg")
        val launch =
            Intent(context, MainActivity::class.java).apply {
                flags =
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
                clipData = ClipData.newRawUri("Shared", imageUri)
            }

        stripForwardedUriGrantFlags(launch)

        assertNull(launch.clipData)
        assertEquals(0, launch.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION)
        assertEquals(0, launch.flags and Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
        assertTrue((launch.flags and Intent.FLAG_ACTIVITY_CLEAR_TOP) != 0)
        assertTrue((launch.flags and Intent.FLAG_ACTIVITY_SINGLE_TOP) != 0)
    }

    @Test
    fun launchPersistableReadGrants_runsOnIoDispatcherAndSwallowsSecurityException() =
        runBlocking {
            val executor =
                Executors.newSingleThreadExecutor { runnable ->
                    Thread(runnable, "test-compose-grant-io")
                }
            val dispatcher = executor.asCoroutineDispatcher()
            val scope = CoroutineScope(SupervisorJob() + dispatcher)
            try {
                val failingUri = Uri.parse("content://com.example.gallery/media/denied.jpg")
                val validUri = Uri.parse("content://com.example.gallery/media/allowed.jpg")
                val observedThreads = mutableListOf<String>()
                val resolver = mockk<ContentResolver>()
                every {
                    resolver.takePersistableUriPermission(failingUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } answers {
                    observedThreads.add(Thread.currentThread().name)
                    throw SecurityException("Not persistable")
                }
                every {
                    resolver.takePersistableUriPermission(validUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } answers {
                    observedThreads.add(Thread.currentThread().name)
                }

                val offeredIntent =
                    Intent().apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
                val job =
                    launchPersistableReadGrants(
                        scope = scope,
                        dispatcher = dispatcher,
                        contentResolver = resolver,
                        source = offeredIntent,
                        attachmentUris = listOf(failingUri.toString(), validUri.toString()),
                    )
                assertNotNull(job)
                job!!.join()

                assertEquals(2, observedThreads.size)
                assertTrue(
                    "Expected IO dispatcher threads, got $observedThreads",
                    observedThreads.all { it.startsWith("test-compose-grant-io") },
                )
                verify(exactly = 1) {
                    resolver.takePersistableUriPermission(failingUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
                verify(exactly = 1) {
                    resolver.takePersistableUriPermission(validUri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            } finally {
                scope.cancel()
                executor.shutdownNow()
            }
        }

    @Test
    fun launchPersistableReadGrants_skipsWhenPersistableFlagNotOffered() {
        val executor =
            Executors.newSingleThreadExecutor { runnable ->
                Thread(runnable, "test-compose-grant-io-skip")
            }
        val dispatcher = executor.asCoroutineDispatcher()
        val scope = CoroutineScope(SupervisorJob() + dispatcher)
        try {
            val resolver = mockk<ContentResolver>(relaxed = true)
            val observedThread = AtomicReference<String?>()
            every { resolver.takePersistableUriPermission(any(), any()) } answers {
                observedThread.set(Thread.currentThread().name)
            }

            val nonPersistableIntent =
                Intent().apply {
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                }
            val job =
                launchPersistableReadGrants(
                    scope = scope,
                    dispatcher = dispatcher,
                    contentResolver = resolver,
                    source = nonPersistableIntent,
                    attachmentUris = listOf("content://com.example.gallery/media/temp2.jpg"),
                )
            assertNull(job)
            assertFalse(
                shouldTakePersistableReadGrants(
                    nonPersistableIntent,
                    listOf("content://com.example.gallery/media/temp2.jpg"),
                ),
            )
            assertNull(observedThread.get())
        } finally {
            scope.cancel()
            executor.shutdownNow()
        }
    }

    @Test
    fun composeSmsEntryActivity_makesZeroResolveContentProviderCalls_andStripsUnsafeUris() {
        val resolveCalls = AtomicInteger(0)
        val trackingPm = mockk<PackageManager>(relaxed = true)
        every {
            trackingPm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers {
            resolveCalls.incrementAndGet()
            ProviderInfo().apply { packageName = "com.example.external" }
        }
        val safeUri = Uri.parse("content://com.example.gallery/media/safe.jpg")
        val shareIntent =
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "*/*"
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putParcelableArrayListExtra(
                    Intent.EXTRA_STREAM,
                    arrayListOf(
                        safeUri,
                        Uri.parse("file:///etc/passwd"),
                        Uri.parse("content://attacker@com.example.gallery/media/spoof.jpg"),
                        Uri.parse("content://com.example.gallery/media/%2e%2e/traversal.jpg"),
                        Uri.parse("content://settings/secure"),
                        Uri.parse("content://${context.packageName}.fileprovider/databases/vault.db"),
                    ),
                )
            }

        val controller = Robolectric.buildActivity(ComposeSmsEntryActivity::class.java, shareIntent)
        controller.get().packageManagerOverride = trackingPm
        controller.create()
        val forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        controller.destroy()

        assertEquals(0, resolveCalls.get())
        assertEquals(
            listOf(safeUri.toString()),
            forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS),
        )
    }

    @Test
    fun validateComposeIntentSnapshot_deduplicatesRepeatedAuthoritiesPerBatch() {
        val resolvedAuthorities = mutableListOf<String>()
        val ownPkg = context.packageName
        val trackingPm = mockk<PackageManager>()
        every {
            trackingPm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers {
            val authority = firstArg<String>()
            resolvedAuthorities.add(authority)
            ProviderInfo().apply {
                packageName = if (authority.equals("com.evil.alias.ownprovider", ignoreCase = true)) ownPkg else "com.example.external"
            }
        }
        val snapshot =
            RawComposeIntentSnapshot(
                recipients = "+15550001234",
                body = "Batch share",
                rawAttachmentUris =
                    listOf(
                        "content://com.example.gallery/media/1.jpg",
                        "content://COM.EXAMPLE.GALLERY/media/2.jpg",
                        "content://com.example.gallery/media/3.jpg",
                        "content://com.example.camera/media/4.jpg",
                        "content://com.evil.alias.ownprovider/secret1.db",
                        "content://com.evil.alias.ownprovider/secret2.db",
                    ),
                shouldTakePersistableReadGrants = false,
            )

        val firstDraft = validateComposeIntentSnapshot(snapshot, ownPackageName = ownPkg, packageManager = trackingPm)
        assertEquals(
            listOf(
                "content://com.example.gallery/media/1.jpg",
                "content://COM.EXAMPLE.GALLERY/media/2.jpg",
                "content://com.example.gallery/media/3.jpg",
                "content://com.example.camera/media/4.jpg",
            ),
            firstDraft.attachmentUris,
        )
        assertEquals(3, resolvedAuthorities.size)

        // Separate invocation starts with a fresh per-batch cache
        validateComposeIntentSnapshot(snapshot, ownPackageName = ownPkg, packageManager = trackingPm)
        assertEquals(6, resolvedAuthorities.size)
    }

    @Test
    fun filterValidIncomingAttachmentUris_deduplicatesRepeatedAuthoritiesPerBatch() {
        val resolveCalls = AtomicInteger(0)
        val trackingPm = mockk<PackageManager>()
        every {
            trackingPm.resolveContentProvider(any<String>(), any<PackageManager.ComponentInfoFlags>())
        } answers {
            resolveCalls.incrementAndGet()
            ProviderInfo().apply { packageName = "com.example.external" }
        }
        val wrappedContext =
            object : ContextWrapper(context) {
                override fun getPackageManager(): PackageManager = trackingPm
            }
        val grantedIntent = Intent(Intent.ACTION_SEND_MULTIPLE).apply { addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        val uris =
            listOf(
                "content://com.example.gallery/media/1.jpg",
                "content://com.example.gallery/media/2.jpg",
                "content://com.example.gallery/media/3.jpg",
                "content://com.example.docs/file/a.pdf",
            )

        val filtered = IncomingComposeUriValidator.filterValidIncomingAttachmentUris(wrappedContext, grantedIntent, uris)

        assertEquals(uris, filtered)
        assertEquals(2, resolveCalls.get())
    }
}
