package com.mysmsapp.privatesms.core.common

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test

class SensitiveClipboardCopierTest {
    @BeforeEach
    fun setUp() {
        SensitiveClipboardCopier.resetTrackedSensitiveEntryForTest()
    }

    @AfterEach
    fun tearDown() {
        SensitiveClipboardCopier.resetTrackedSensitiveEntryForTest()
    }

    private class FakeClipboardPlatform(
        override val sdkInt: Int,
    ) : ClipboardPlatform {
        val createdClips = mutableListOf<Pair<String, String>>()
        val sensitiveClips = mutableListOf<ClipData>()

        override fun newPlainText(
            label: String,
            text: String,
        ): ClipData {
            createdClips += label to text
            val item = mockk<ClipData.Item>(relaxed = true)
            every { item.text } returns text
            val clip = mockk<ClipData>(relaxed = true)
            every { clip.itemCount } returns 1
            every { clip.getItemAt(0) } returns item
            return clip
        }

        override fun applySensitiveExtra(clip: ClipData) {
            sensitiveClips += clip
        }

        override fun clearPrimaryClip(clipboardManager: ClipboardManager) {
            clipboardManager.clearPrimaryClip()
        }
    }

    private class RecordingScheduler : ClipboardClearScheduler {
        var scheduledDelayMillis: Long? = null
        var scheduledAction: (() -> Unit)? = null
        var scheduleCount: Int = 0

        override fun schedule(
            delayMillis: Long,
            action: () -> Unit,
        ) {
            scheduleCount++
            scheduledDelayMillis = delayMillis
            scheduledAction = action
        }

        fun runScheduled() {
            scheduledAction?.invoke()
        }
    }

    private fun mockContextWithClipboard(clipboardManager: ClipboardManager?): Context {
        val context = mockk<Context>()
        every { context.getSystemService(ClipboardManager::class.java) } returns clipboardManager
        return context
    }

    @Test
    fun `copyOtp marks clip sensitive on API 33 plus and clears matching clip via clearPrimaryClip`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()
        var currentClip: ClipData? = null
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        every { clipboardManager.setPrimaryClip(any()) } answers {
            currentClip = firstArg()
        }
        every { clipboardManager.primaryClip } answers { currentClip }
        val context = mockContextWithClipboard(clipboardManager)

        val result =
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "482915",
                autoClearDelaySeconds = 60,
                clearScheduler = scheduler,
                platform = platform,
            )

        assertEquals(ClipboardCopyResult.Copied, result)
        assertEquals(1, platform.sensitiveClips.size)
        assertEquals(1, scheduler.scheduleCount)
        assertEquals(60_000L, scheduler.scheduledDelayMillis)
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }

        scheduler.runScheduled()
        verify(exactly = 1) { clipboardManager.clearPrimaryClip() }
    }

    @Test
    fun `copyOtp uses empty ClipData fallback when clearing matching clip on API below 28`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.O_MR1)
        val scheduler = RecordingScheduler()
        var currentClip: ClipData? = null
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        every { clipboardManager.setPrimaryClip(any()) } answers {
            currentClip = firstArg()
        }
        every { clipboardManager.primaryClip } answers { currentClip }
        val context = mockContextWithClipboard(clipboardManager)

        val result =
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "739104",
                autoClearDelaySeconds = 30,
                clearScheduler = scheduler,
                platform = platform,
            )

        assertEquals(ClipboardCopyResult.Copied, result)
        assertTrue(platform.sensitiveClips.isEmpty())
        assertEquals(30_000L, scheduler.scheduledDelayMillis)

        scheduler.runScheduled()
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }
        assertEquals(2, platform.createdClips.size)
        assertEquals("" to "", platform.createdClips[1])
        verify(exactly = 2) { clipboardManager.setPrimaryClip(any()) }
    }

    @Test
    fun `delayed clear preserves overwritten clipboard content`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        val scheduler = RecordingScheduler()
        var currentClip: ClipData? = null
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        every { clipboardManager.setPrimaryClip(any()) } answers {
            currentClip = firstArg()
        }
        every { clipboardManager.primaryClip } answers { currentClip }
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "482915",
                autoClearDelaySeconds = 45,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )

        // Simulate user copying something else before the timer fires
        currentClip = platform.newPlainText("Other", "Something else")
        scheduler.runScheduled()

        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }
        verify(exactly = 1) { clipboardManager.setPrimaryClip(any()) }
    }

    @Test
    fun `does not schedule delayed clear when autoClearDelaySeconds is zero or negative`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "482915",
                autoClearDelaySeconds = 0,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )
        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "482915",
                autoClearDelaySeconds = -10,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )

        assertEquals(0, scheduler.scheduleCount)
        assertEquals(2, platform.sensitiveClips.size)
    }

    @Test
    fun `handles SecurityException safely on Android 10 plus background restrictions`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        val readRestrictedScheduler = RecordingScheduler()
        val readRestrictedManager = mockk<ClipboardManager>(relaxed = true)
        every { readRestrictedManager.primaryClip } throws SecurityException("Background clipboard read denied")

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = mockContextWithClipboard(readRestrictedManager),
                otpCode = "482915",
                autoClearDelaySeconds = 15,
                clearScheduler = readRestrictedScheduler,
                platform = platform,
            ),
        )
        readRestrictedScheduler.runScheduled()
        verify(exactly = 0) { readRestrictedManager.clearPrimaryClip() }

        val clearRestrictedScheduler = RecordingScheduler()
        var currentClip: ClipData? = null
        val clearRestrictedManager = mockk<ClipboardManager>(relaxed = true)
        every { clearRestrictedManager.setPrimaryClip(any()) } answers { currentClip = firstArg() }
        every { clearRestrictedManager.primaryClip } answers { currentClip }
        every { clearRestrictedManager.clearPrimaryClip() } throws SecurityException("Background clear denied")

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = mockContextWithClipboard(clearRestrictedManager),
                otpCode = "482915",
                autoClearDelaySeconds = 15,
                clearScheduler = clearRestrictedScheduler,
                platform = platform,
            ),
        )
        clearRestrictedScheduler.runScheduled()
        verify(exactly = 1) { clearRestrictedManager.clearPrimaryClip() }
    }

    @Test
    fun `returns ClipboardUnavailable and does not schedule clear when ClipboardManager is unavailable`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()
        val context = mockContextWithClipboard(null)

        val result =
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "482915",
                autoClearDelaySeconds = 30,
                clearScheduler = scheduler,
                platform = platform,
            )

        assertEquals(ClipboardCopyResult.ClipboardUnavailable, result)
        assertFalse(result.isSuccess)
        assertEquals(0, scheduler.scheduleCount)
        assertTrue(platform.createdClips.isEmpty())
    }

    @Test
    fun `copyText schedules delayed auto-clear and clears matching clip when timer fires`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()
        var currentClip: ClipData? = null
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        every { clipboardManager.setPrimaryClip(any()) } answers {
            currentClip = firstArg()
        }
        every { clipboardManager.primaryClip } answers { currentClip }
        val context = mockContextWithClipboard(clipboardManager)

        val result =
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Recovery key",
                text = "recovery-key-1234",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = scheduler,
                platform = platform,
            )

        assertEquals(ClipboardCopyResult.Copied, result)
        assertEquals(listOf("Recovery key" to "recovery-key-1234"), platform.createdClips)
        assertEquals(1, platform.sensitiveClips.size)
        assertEquals(1, scheduler.scheduleCount)
        assertEquals(60_000L, scheduler.scheduledDelayMillis)
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }

        scheduler.runScheduled()
        verify(exactly = 1) { clipboardManager.clearPrimaryClip() }
    }

    @Test
    fun `copyText delayed clear preserves overwritten clipboard content`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
        val scheduler = RecordingScheduler()
        var currentClip: ClipData? = null
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        every { clipboardManager.setPrimaryClip(any()) } answers {
            currentClip = firstArg()
        }
        every { clipboardManager.primaryClip } answers { currentClip }
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Recovery key",
                text = "recovery-key-1234",
                isSensitive = true,
                autoClearDelaySeconds = 45,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )

        currentClip = platform.newPlainText("Other", "newer-clipboard-entry")
        scheduler.runScheduled()

        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }
        verify(exactly = 1) { clipboardManager.setPrimaryClip(any()) }
    }

    @Test
    fun `copyText does not schedule delayed clear when autoClearDelaySeconds is zero or negative`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Message",
                text = "hello-world",
                isSensitive = false,
                autoClearDelaySeconds = 0,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )
        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Recovery key",
                text = "recovery-key-1234",
                isSensitive = true,
                autoClearDelaySeconds = -5,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )

        assertEquals(0, scheduler.scheduleCount)
        assertEquals(1, platform.sensitiveClips.size)
    }

    @Test
    fun `copyText applies EXTRA_IS_SENSITIVE only when isSensitive is true on API 33 plus`() {
        val api33Platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val api32Platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.S_V2)
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Sensitive",
                text = "secret-text-1",
                isSensitive = true,
                platform = api33Platform,
            ),
        )
        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Public",
                text = "plain-text-1",
                isSensitive = false,
                platform = api33Platform,
            ),
        )
        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Sensitive pre-33",
                text = "secret-text-2",
                isSensitive = true,
                platform = api32Platform,
            ),
        )

        assertEquals(1, api33Platform.sensitiveClips.size)
        assertTrue(api32Platform.sensitiveClips.isEmpty())
    }

    @Test
    fun `copyText public overloads preserve defaults and return false when ClipboardManager is unavailable`() {
        val scheduler = RecordingScheduler()
        val context = mockContextWithClipboard(null)

        assertFalse(
            SensitiveClipboardCopier.copyText(
                context = context,
                label = "Message",
                text = "plain-text",
                isSensitive = false,
            ),
        )
        assertFalse(
            SensitiveClipboardCopier.copyText(
                context = context,
                label = "Recovery key",
                text = "recovery-key-1234",
                isSensitive = true,
                autoClearDelaySeconds = 30,
                clearScheduler = scheduler,
            ),
        )
        assertEquals(0, scheduler.scheduleCount)
    }

    @Test
    fun `copyTextWithResult returns typed failures when setPrimaryClip throws SecurityException or RuntimeException`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()

        val securityDeniedManager = mockk<ClipboardManager>(relaxed = true)
        every { securityDeniedManager.setPrimaryClip(any()) } throws SecurityException("Clipboard blocked")
        val securityResult =
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = mockContextWithClipboard(securityDeniedManager),
                label = "Code",
                text = "123456",
                isSensitive = true,
                autoClearDelaySeconds = 30,
                clearScheduler = scheduler,
                platform = platform,
            )
        assertEquals(ClipboardCopyResult.SecurityDenied, securityResult)
        assertFalse(securityResult.isSuccess)
        assertEquals(0, scheduler.scheduleCount)

        val runtimeErrorManager = mockk<ClipboardManager>(relaxed = true)
        every { runtimeErrorManager.setPrimaryClip(any()) } throws RuntimeException("Binder failure")
        val runtimeResult =
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = mockContextWithClipboard(runtimeErrorManager),
                label = "Diagnostics",
                text = "report",
                isSensitive = false,
                autoClearDelaySeconds = 30,
                clearScheduler = scheduler,
                platform = platform,
            )
        assertEquals(ClipboardCopyResult.Failed, runtimeResult)
        assertFalse(runtimeResult.isSuccess)
        assertEquals(0, scheduler.scheduleCount)

        val unavailableResult =
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = mockContextWithClipboard(null),
                label = "Diagnostics",
                text = "report",
                isSensitive = false,
                platform = platform,
            )
        assertEquals(ClipboardCopyResult.ClipboardUnavailable, unavailableResult)
        assertFalse(unavailableResult.isSuccess)
    }

    @Test
    fun `copyOtpWithResult returns Copied on success and SecurityDenied when system service throws`() {
        val platform = FakeClipboardPlatform(sdkInt = Build.VERSION_CODES.TIRAMISU)
        val scheduler = RecordingScheduler()
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)

        val success =
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = mockContextWithClipboard(clipboardManager),
                otpCode = "998877",
                autoClearDelaySeconds = 60,
                clearScheduler = scheduler,
                platform = platform,
            )
        assertEquals(ClipboardCopyResult.Copied, success)
        assertTrue(success.isSuccess)
        assertEquals(1, scheduler.scheduleCount)
        assertEquals(1, platform.sensitiveClips.size)

        val throwingContext = mockk<Context>()
        every { throwingContext.getSystemService(ClipboardManager::class.java) } throws SecurityException("Denied")
        val denied =
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = throwingContext,
                otpCode = "998877",
                autoClearDelaySeconds = 60,
                clearScheduler = scheduler,
                platform = platform,
            )
        assertEquals(ClipboardCopyResult.SecurityDenied, denied)
        assertFalse(denied.isSuccess)
        assertEquals(1, scheduler.scheduleCount)
    }
}
