package com.mysmsapp.privatesms

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.notifications.SmsNotificationDispatcher
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1282ManualLockPrivacyTest {
    @Before
    fun setUp() {
        SensitiveClipboardCopier.clearTrackedSensitiveClipboard(ApplicationProvider.getApplicationContext())
    }

    @After
    fun tearDown() {
        SensitiveClipboardCopier.clearTrackedSensitiveClipboard(ApplicationProvider.getApplicationContext())
    }

    @Test
    fun `lockAppSessionsImmediately locks Finance unconditionally during active picker grace while background stop preserves grace`() {
        val now = 1_736_935_200_000L
        val (vaultAuth, financeAuth) = createUnlockedManagers { now }
        val tracker = AppForegroundActivityTracker()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(activity)

        // Background stop during active picker grace must preserve Finance unlock
        assertTrue(financeAuth.armExternalPickerGraceWindow())
        val bgJob =
            handleActivityStopSessionLock(
                activity = activity,
                foregroundActivityTracker = tracker,
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = financeAuth,
                smsNotificationDispatcherProvider = { null },
            )
        runBlocking { bgJob?.join() }
        assertFalse("Whole-App Lock must lock on background stop", vaultAuth.isAppUnlocked.value)
        assertTrue("Finance Lock must remain unlocked during active picker grace on onStop", financeAuth.isFinanceUnlocked.value)

        // Re-unlock app and re-arm picker grace, then invoke manual immediate lock
        vaultAuth.unlockAppWithBiometricSuccess()
        assertTrue(financeAuth.armExternalPickerGraceWindow())

        val cancelAllCalls = AtomicInteger(0)
        val cancelThread = AtomicReference<String?>()
        val executor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "wave-n1282-manual-lock-worker") }
        val backgroundDispatcher = executor.asCoroutineDispatcher()
        try {
            val dispatcher =
                createRecordingCancelAllDispatcher {
                    cancelThread.set(Thread.currentThread().name)
                    cancelAllCalls.incrementAndGet()
                }
            val immediateJob =
                lockAppSessionsImmediately(
                    vaultAuthSessionManager = vaultAuth,
                    financeAuthSessionManager = financeAuth,
                    smsNotificationDispatcherProvider = { dispatcher },
                    notificationCancelDispatcher = backgroundDispatcher,
                )

            assertFalse("Whole-App Lock must lock immediately", vaultAuth.isAppUnlocked.value)
            assertFalse("Finance Lock must lock unconditionally on manual Lock app now", financeAuth.isFinanceUnlocked.value)
            assertFalse("Active external picker grace window must be cleared", financeAuth.consumeExternalPickerGraceWindow())
            assertNotNull(immediateJob)
            runBlocking { immediateJob?.join() }

            assertEquals(1, cancelAllCalls.get())
            assertTrue(
                "Expected notification cancellation off main thread, got ${cancelThread.get()}",
                cancelThread.get().orEmpty().startsWith("wave-n1282-manual-lock-worker"),
            )
        } finally {
            backgroundDispatcher.close()
            executor.shutdownNow()
        }
    }

    private fun createUnlockedManagers(clockMillis: () -> Long): Pair<VaultAuthSessionManager, FinanceAuthSessionManager> {
        val vaultAuth =
            VaultAuthSessionManager(clockMillis = clockMillis, pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }
        val financeAuth =
            FinanceAuthSessionManager(clockMillis = clockMillis, pbkdf2Iterations = 10_000).apply {
                unlockWithBiometricSuccess()
                configureFinancePin("5678".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        return vaultAuth to financeAuth
    }

    private fun createRecordingCancelAllDispatcher(onCancelAll: () -> Unit): SmsNotificationDispatcher =
        object : SmsNotificationDispatcher {
            override fun ensureChannelsRegistered() = Unit

            override fun notifyIncomingSms(
                messageUri: Uri?,
                sender: String,
                body: String,
                subId: Int,
                threadId: Long?,
            ) = Unit

            override fun notifyIncomingMms(
                mmsUri: Uri?,
                sender: String?,
                subject: String?,
                retryableDownloadPending: Boolean,
                subId: Int,
                threadId: Long?,
            ) = Unit

            override fun notifyFailedMessage(
                messageUri: Uri?,
                recipient: String,
            ) = Unit

            override fun cancelAllActiveNotifications() {
                onCancelAll()
            }
        }

    @Test
    fun `background activity stop preserves tracked sensitive clipboard while manual lock clears it immediately`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val clipboardManager = context.getSystemService(ClipboardManager::class.java)!!
        val vaultAuth =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }
        val tracker = AppForegroundActivityTracker()
        val activity = Robolectric.buildActivity(Activity::class.java).create().get()
        tracker.onActivityStarted(activity)

        assertTrue(
            SensitiveClipboardCopier.copyText(
                context = context,
                label = "Private Vault",
                text = "cross-app-paste-secret",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = { _, _ -> },
            ),
        )
        assertEquals(
            "cross-app-paste-secret",
            clipboardManager.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )

        // Automatic background ON_STOP must NOT prematurely erase clipboard
        val bgJob =
            handleActivityStopSessionLock(
                activity = activity,
                foregroundActivityTracker = tracker,
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = null,
                smsNotificationDispatcherProvider = { null },
            )
        runBlocking { bgJob?.join() }
        assertFalse(vaultAuth.isAppUnlocked.value)
        assertEquals(
            "cross-app-paste-secret",
            clipboardManager.primaryClip
                ?.getItemAt(0)
                ?.text
                ?.toString(),
        )

        // Manual Lock App Now clears tracked sensitive clipboard synchronously before locking
        vaultAuth.unlockAppWithBiometricSuccess()
        assertTrue(SensitiveClipboardCopier.clearTrackedSensitiveClipboard(context))
        val manualJob =
            lockAppSessionsImmediately(
                vaultAuthSessionManager = vaultAuth,
                financeAuthSessionManager = null,
                smsNotificationDispatcherProvider = { null },
            )
        runBlocking { manualJob?.join() }
        assertFalse(vaultAuth.isAppUnlocked.value)
        assertNull(clipboardManager.primaryClip)
    }
}
