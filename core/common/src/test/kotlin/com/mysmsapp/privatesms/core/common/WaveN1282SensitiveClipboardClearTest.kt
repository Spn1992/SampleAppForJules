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

class WaveN1282SensitiveClipboardClearTest {
    @BeforeEach
    fun setUp() {
        SensitiveClipboardCopier.resetTrackedSensitiveEntryForTest()
    }

    @AfterEach
    fun tearDown() {
        SensitiveClipboardCopier.resetTrackedSensitiveEntryForTest()
    }

    private class FakeClipboardPlatform(
        override val sdkInt: Int = Build.VERSION_CODES.UPSIDE_DOWN_CAKE,
    ) : ClipboardPlatform {
        override fun newPlainText(
            label: String,
            text: String,
        ): ClipData {
            val item = mockk<ClipData.Item>(relaxed = true)
            every { item.text } returns text
            val clip = mockk<ClipData>(relaxed = true)
            every { clip.itemCount } returns 1
            every { clip.getItemAt(0) } returns item
            return clip
        }

        override fun applySensitiveExtra(clip: ClipData) = Unit

        override fun clearPrimaryClip(clipboardManager: ClipboardManager) {
            clipboardManager.clearPrimaryClip()
        }
    }

    private class RecordingScheduler : ClipboardClearScheduler {
        var scheduledAction: (() -> Unit)? = null
        var scheduleCount: Int = 0

        override fun schedule(
            delayMillis: Long,
            action: () -> Unit,
        ) {
            scheduleCount++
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

    private fun createStatefulClipboardManager(): Pair<ClipboardManager, (ClipData?) -> Unit> {
        var currentClip: ClipData? = null
        val clipboardManager = mockk<ClipboardManager>(relaxed = true)
        every { clipboardManager.setPrimaryClip(any()) } answers { currentClip = firstArg() }
        every { clipboardManager.clearPrimaryClip() } answers { currentClip = null }
        every { clipboardManager.primaryClip } answers { currentClip }
        return clipboardManager to { clip -> currentClip = clip }
    }

    @Test
    fun `clearTrackedSensitiveClipboard clears matching text immediately drops reference and cancels delayed clear`() {
        val platform = FakeClipboardPlatform()
        val scheduler = RecordingScheduler()
        val (clipboardManager, setClip) = createStatefulClipboardManager()
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Private Vault",
                text = "vault-secret-message",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )
        assertTrue(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        assertEquals(1, scheduler.scheduleCount)

        assertTrue(SensitiveClipboardCopier.clearTrackedSensitiveClipboardInternal(context, platform))
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        verify(exactly = 1) { clipboardManager.clearPrimaryClip() }

        // Even if an external scheduler fires the old callback later, it must be a no-op
        setClip(platform.newPlainText("Vault", "vault-secret-message"))
        scheduler.runScheduled()
        verify(exactly = 1) { clipboardManager.clearPrimaryClip() }

        // Second immediate clear call returns false and does not touch ClipboardManager
        assertFalse(SensitiveClipboardCopier.clearTrackedSensitiveClipboardInternal(context, platform))
        verify(exactly = 1) { clipboardManager.clearPrimaryClip() }
    }

    @Test
    fun `clearTrackedSensitiveClipboard preserves non-matching clipboard text and drops reference`() {
        val platform = FakeClipboardPlatform()
        val scheduler = RecordingScheduler()
        val (clipboardManager, setClip) = createStatefulClipboardManager()
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyTextWithResultInternal(
                context = context,
                label = "Private Vault",
                text = "vault-secret-message",
                isSensitive = true,
                autoClearDelaySeconds = 60,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )
        setClip(platform.newPlainText("Other App", "unrelated-note"))

        assertFalse(SensitiveClipboardCopier.clearTrackedSensitiveClipboardInternal(context, platform))
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }

        scheduler.runScheduled()
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }
    }

    @Test
    fun `tracked sensitive entry is dropped when delayed timer finishes`() {
        val platform = FakeClipboardPlatform()
        val scheduler = RecordingScheduler()
        val (clipboardManager, _) = createStatefulClipboardManager()
        val context = mockContextWithClipboard(clipboardManager)

        assertEquals(
            ClipboardCopyResult.Copied,
            SensitiveClipboardCopier.copyOtpWithResultInternal(
                context = context,
                otpCode = "112233",
                autoClearDelaySeconds = 30,
                clearScheduler = scheduler,
                platform = platform,
            ),
        )
        assertTrue(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        scheduler.runScheduled()
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        verify(exactly = 1) { clipboardManager.clearPrimaryClip() }
    }

    @Test
    fun `tracked sensitive entry is superseded by newer sensitive or non-sensitive copies`() {
        val platform = FakeClipboardPlatform()
        val firstScheduler = RecordingScheduler()
        val secondScheduler = RecordingScheduler()
        val (clipboardManager, _) = createStatefulClipboardManager()
        val context = mockContextWithClipboard(clipboardManager)

        SensitiveClipboardCopier.copyTextWithResultInternal(
            context = context,
            label = "Vault 1",
            text = "first-secret",
            isSensitive = true,
            autoClearDelaySeconds = 60,
            clearScheduler = firstScheduler,
            platform = platform,
        )
        SensitiveClipboardCopier.copyTextWithResultInternal(
            context = context,
            label = "Vault 2",
            text = "second-secret",
            isSensitive = true,
            autoClearDelaySeconds = 60,
            clearScheduler = secondScheduler,
            platform = platform,
        )
        firstScheduler.runScheduled()
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }
        assertTrue(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())

        SensitiveClipboardCopier.copyTextWithResultInternal(
            context = context,
            label = "Public",
            text = "public-message",
            isSensitive = false,
            autoClearDelaySeconds = 0,
            clearScheduler = secondScheduler,
            platform = platform,
        )
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        secondScheduler.runScheduled()
        verify(exactly = 0) { clipboardManager.clearPrimaryClip() }
    }

    @Test
    fun `clearTrackedSensitiveClipboard handles SecurityException and RuntimeException safely`() {
        val platform = FakeClipboardPlatform()
        val scheduler = RecordingScheduler()

        val readDeniedManager = mockk<ClipboardManager>(relaxed = true)
        every { readDeniedManager.primaryClip } throws SecurityException("Denied read")
        SensitiveClipboardCopier.copyTextWithResultInternal(
            context = mockContextWithClipboard(readDeniedManager),
            label = "Vault",
            text = "secret-a",
            isSensitive = true,
            autoClearDelaySeconds = 60,
            clearScheduler = scheduler,
            platform = platform,
        )
        assertFalse(SensitiveClipboardCopier.clearTrackedSensitiveClipboardInternal(mockContextWithClipboard(readDeniedManager), platform))
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())

        val (clearFailingManager, _) = createStatefulClipboardManager()
        every { clearFailingManager.clearPrimaryClip() } throws RuntimeException("Binder error")
        SensitiveClipboardCopier.copyTextWithResultInternal(
            context = mockContextWithClipboard(clearFailingManager),
            label = "Vault",
            text = "secret-b",
            isSensitive = true,
            autoClearDelaySeconds = 60,
            clearScheduler = scheduler,
            platform = platform,
        )
        assertFalse(
            SensitiveClipboardCopier.clearTrackedSensitiveClipboardInternal(mockContextWithClipboard(clearFailingManager), platform),
        )
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
        verify(exactly = 1) { clearFailingManager.clearPrimaryClip() }

        val throwingContext = mockk<Context>()
        every { throwingContext.getSystemService(ClipboardManager::class.java) } throws SecurityException("Denied")
        SensitiveClipboardCopier.copyTextWithResultInternal(
            context = mockContextWithClipboard(mockk(relaxed = true)),
            label = "Vault",
            text = "secret-c",
            isSensitive = true,
            autoClearDelaySeconds = 60,
            clearScheduler = scheduler,
            platform = platform,
        )
        assertFalse(SensitiveClipboardCopier.clearTrackedSensitiveClipboardInternal(throwingContext, platform))
        assertFalse(SensitiveClipboardCopier.hasTrackedSensitiveEntryForTest())
    }
}
