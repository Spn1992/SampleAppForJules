package com.mysmsapp.privatesms.feature.backup.drive

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.launch
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DriveOAuthRedirectActivityOffloadTest {
    private val ioThreadName = "redirect-activity-io"
    private lateinit var ioExecutor: ExecutorService
    private lateinit var app: Application

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, ioThreadName) }
        DriveOAuthRedirectBridge.clearPendingRedirect(app)
        app
            .getSharedPreferences(REDIRECT_PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }

    @After
    fun tearDown() {
        DriveOAuthRedirectBridge.persistenceDispatcher = kotlinx.coroutines.Dispatchers.IO
        DriveOAuthRedirectBridge.clearPendingRedirect(app)
        ioExecutor.shutdownNow()
    }

    @Test
    fun handleIntent_deliversInMemoryImmediatelyAndPersistsOnIoDispatcher() {
        val persistenceThreads = CopyOnWriteArrayList<String>()
        val persistedLatch = CountDownLatch(1)
        DriveOAuthRedirectBridge.persistenceDispatcher =
            java.util.concurrent
                .Executor { runnable ->
                    ioExecutor.execute {
                        persistenceThreads.add(Thread.currentThread().name)
                        runnable.run()
                        persistedLatch.countDown()
                    }
                }.asCoroutineDispatcher()

        val redirectUri = "${app.packageName}:/oauth2redirect?code=act-code&state=act-state"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(redirectUri))
        val callerThreadName = Thread.currentThread().name
        val emittedRedirects = CopyOnWriteArrayList<String>()
        val collectJob =
            CoroutineScope(Dispatchers.Unconfined).launch {
                DriveOAuthRedirectBridge.redirectUris.collect { emittedRedirects.add(it) }
            }

        try {
            val controller = Robolectric.buildActivity(DriveOAuthRedirectActivity::class.java, intent).create()
            val activity = controller.get()

            assertTrue("Activity should finish immediately", activity.isFinishing)
            assertEquals(
                "In-memory redirect should be immediately available",
                listOf(redirectUri),
                emittedRedirects,
            )
            assertTrue("Background persistence should complete on IO dispatcher", persistedLatch.await(5, TimeUnit.SECONDS))
            assertTrue(
                "Persistence must run on IO thread, not caller thread ($callerThreadName): $persistenceThreads",
                persistenceThreads.isNotEmpty() && persistenceThreads.all { it.startsWith(ioThreadName) },
            )

            DriveOAuthRedirectBridge.clearInMemoryForTest(awaitPendingPersistence = true)
            assertEquals(redirectUri, DriveOAuthRedirectBridge.consumePendingRedirect(app))
        } finally {
            collectJob.cancel()
        }
    }

    companion object {
        private const val REDIRECT_PREFS_NAME = "privatesms_drive_oauth_redirect"
    }
}
