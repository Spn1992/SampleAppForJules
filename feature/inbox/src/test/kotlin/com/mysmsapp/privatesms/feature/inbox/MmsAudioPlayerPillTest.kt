package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.telephony.ThreadMmsPart
import kotlinx.coroutines.ExecutorCoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class MmsAudioPlayerPillTest {
    @get:Rule
    val composeRule = createComposeRule()

    private lateinit var context: Context
    private lateinit var ioDispatcher: ExecutorCoroutineDispatcher

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ioDispatcher =
            Executors
                .newSingleThreadExecutor { runnable ->
                    Thread(runnable, "mms-audio-io-test").apply { isDaemon = true }
                }.asCoroutineDispatcher()
    }

    @After
    fun tearDown() {
        ioDispatcher.close()
    }

    @Test
    fun `MmsAudioPlayerPill runs setup and disposal teardown off the main thread and preserves UI tags`() {
        val part = sampleAudioPart(partId = 202L)
        val createdPlayers = CopyOnWriteArrayList<RecordingMmsAudioMediaPlayer>()
        var showPill by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                if (showPill) {
                    MmsAudioPlayerPill(
                        part = part,
                        isOutbound = false,
                        ioDispatcher = ioDispatcher,
                        playerFactory = {
                            RecordingMmsAudioMediaPlayer().also(createdPlayers::add)
                        },
                    )
                }
            }
        }

        val playCd = context.getString(R.string.inbox_media_play_audio_cd)
        val pauseCd = context.getString(R.string.inbox_media_pause_audio_cd)

        composeRule.onNodeWithTag("mms_audio_part_202", useUnmergedTree = true).assertIsDisplayed()
        composeRule
            .onNodeWithTag("mms_audio_toggle_202", useUnmergedTree = true)
            .assertIsDisplayed()
            .assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithContentDescription(playCd, useUnmergedTree = true).assertIsDisplayed()

        // First tap prepares off-main and starts playback
        composeRule.onNodeWithTag("mms_audio_toggle_202", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            createdPlayers.size == 1 && createdPlayers.single().startCount.get() == 1
        }
        composeRule.onNodeWithContentDescription(pauseCd, useUnmergedTree = true).assertIsDisplayed()

        val player = createdPlayers.single()
        assertSingleOffMainCall(player.setDataSourceCalls)
        assertSingleOffMainCall(player.prepareCalls)

        // Pause and resume reuse the prepared player
        composeRule.onNodeWithTag("mms_audio_toggle_202", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { player.pauseCount.get() == 1 }
        composeRule.onNodeWithContentDescription(playCd, useUnmergedTree = true).assertIsDisplayed()

        composeRule.onNodeWithTag("mms_audio_toggle_202", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) { player.startCount.get() == 2 }
        composeRule.onNodeWithContentDescription(pauseCd, useUnmergedTree = true).assertIsDisplayed()
        assertEquals(1, createdPlayers.size)

        // Completion listener resets playing state on main thread
        player.triggerCompletion()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription(playCd, useUnmergedTree = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }

        // Removing pill disposes player off the main thread
        composeRule.runOnIdle { showPill = false }
        composeRule.waitForIdle()
        assertTrue(player.releasedLatch.await(3, TimeUnit.SECONDS))
        assertSingleOffMainCall(player.stopCalls)
        assertSingleOffMainCall(player.releaseCalls)
    }

    @Test
    fun `MmsAudioPlayerPill ignores rapid double tap during in-flight preparation`() {
        val part = sampleAudioPart(partId = 303L)
        val prepareEntered = CountDownLatch(1)
        val allowPrepareFinish = CountDownLatch(1)
        val createdPlayers = CopyOnWriteArrayList<RecordingMmsAudioMediaPlayer>()

        composeRule.setContent {
            MySmsTheme {
                MmsAudioPlayerPill(
                    part = part,
                    isOutbound = true,
                    ioDispatcher = ioDispatcher,
                    playerFactory = {
                        RecordingMmsAudioMediaPlayer(
                            onPrepare = {
                                prepareEntered.countDown()
                                allowPrepareFinish.await(3, TimeUnit.SECONDS)
                            },
                        ).also(createdPlayers::add)
                    },
                )
            }
        }

        composeRule.onNodeWithTag("mms_audio_toggle_303", useUnmergedTree = true).performClick()
        assertTrue(prepareEntered.await(3, TimeUnit.SECONDS))

        // Second tap while preparation is still in flight must not create a second player
        composeRule.onNodeWithTag("mms_audio_toggle_303", useUnmergedTree = true).performClick()
        composeRule.waitForIdle()
        assertEquals(1, createdPlayers.size)

        allowPrepareFinish.countDown()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            createdPlayers.single().startCount.get() == 1
        }
        assertEquals(1, createdPlayers.size)
        val pauseCd = context.getString(R.string.inbox_media_pause_audio_cd)
        composeRule.onNodeWithContentDescription(pauseCd, useUnmergedTree = true).assertIsDisplayed()
    }

    @Test
    fun `MmsAudioPlayerPill releases late-prepared player without starting when disposed mid-prepare`() {
        val part = sampleAudioPart(partId = 404L)
        val prepareEntered = CountDownLatch(1)
        val allowPrepareFinish = CountDownLatch(1)
        val createdPlayers = CopyOnWriteArrayList<RecordingMmsAudioMediaPlayer>()
        var showPill by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                if (showPill) {
                    MmsAudioPlayerPill(
                        part = part,
                        isOutbound = false,
                        ioDispatcher = ioDispatcher,
                        playerFactory = {
                            RecordingMmsAudioMediaPlayer(
                                onPrepare = {
                                    prepareEntered.countDown()
                                    allowPrepareFinish.await(3, TimeUnit.SECONDS)
                                },
                            ).also(createdPlayers::add)
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithTag("mms_audio_toggle_404", useUnmergedTree = true).performClick()
        assertTrue(prepareEntered.await(3, TimeUnit.SECONDS))

        // Dispose composition while prepare() is still running on ioDispatcher
        composeRule.runOnIdle { showPill = false }
        composeRule.waitForIdle()
        allowPrepareFinish.countDown()

        val player = createdPlayers.single()
        assertTrue(player.releasedLatch.await(3, TimeUnit.SECONDS))
        assertEquals(0, player.startCount.get())
        assertEquals(1, player.releaseCalls.size)
        assertFalse(player.releaseCalls.single().onMainThread)
        assertTrue(
            player.releaseCalls
                .single()
                .threadName
                .startsWith("mms-audio-io-test"),
        )
    }

    @Test
    fun `MmsAudioPlayerPill releases temporary player on prepare failure and resets state on playback error`() {
        val part = sampleAudioPart(partId = 505L)
        val createdPlayers = CopyOnWriteArrayList<RecordingMmsAudioMediaPlayer>()
        val factoryCalls = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                MmsAudioPlayerPill(
                    part = part,
                    isOutbound = false,
                    ioDispatcher = ioDispatcher,
                    playerFactory = {
                        val callIndex = factoryCalls.incrementAndGet()
                        val player =
                            if (callIndex == 1) {
                                RecordingMmsAudioMediaPlayer(
                                    onPrepare = { throw IOException("Missing MMS audio part") },
                                )
                            } else {
                                RecordingMmsAudioMediaPlayer()
                            }
                        player.also(createdPlayers::add)
                    },
                )
            }
        }

        val playCd = context.getString(R.string.inbox_media_play_audio_cd)
        val pauseCd = context.getString(R.string.inbox_media_pause_audio_cd)

        // First attempt fails during prepare(): temporary player is released off-main and UI stays Play
        composeRule.onNodeWithTag("mms_audio_toggle_505", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            createdPlayers.size == 1 && createdPlayers[0].releaseCalls.size == 1
        }
        val failedPreparePlayer = createdPlayers[0]
        assertEquals(0, failedPreparePlayer.startCount.get())
        assertFalse(failedPreparePlayer.releaseCalls.single().onMainThread)
        composeRule.onNodeWithContentDescription(playCd, useUnmergedTree = true).assertIsDisplayed()

        // Second attempt succeeds, then encounters an async playback error
        composeRule.onNodeWithTag("mms_audio_toggle_505", useUnmergedTree = true).performClick()
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            createdPlayers.size == 2 && createdPlayers[1].startCount.get() == 1
        }
        composeRule.onNodeWithContentDescription(pauseCd, useUnmergedTree = true).assertIsDisplayed()

        val activePlayer = createdPlayers[1]
        activePlayer.triggerError()

        assertTrue(activePlayer.releasedLatch.await(3, TimeUnit.SECONDS))
        assertEquals(1, activePlayer.releaseCalls.size)
        assertFalse(activePlayer.releaseCalls.single().onMainThread)
        assertTrue(
            activePlayer.releaseCalls
                .single()
                .threadName
                .startsWith("mms-audio-io-test"),
        )
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            runCatching {
                composeRule.onNodeWithContentDescription(playCd, useUnmergedTree = true).assertIsDisplayed()
                true
            }.getOrDefault(false)
        }
    }

    @Test
    fun `MmsAudioPlayerPill wraps long filename and duration without clipping at 200 percent font scale`() {
        val longFilename = "quarterly_family_reunion_voice_recording_final_cut.m4a"
        val part =
            ThreadMmsPart(
                partId = 606L,
                partUri = Uri.parse("content://mms/part/606"),
                contentType = "audio/mp4",
                filename = longFilename,
            )

        composeRule.setContent {
            val baseDensity = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density = baseDensity.density, fontScale = 2.0f),
            ) {
                MySmsTheme {
                    Box(modifier = Modifier.width(320.dp)) {
                        MmsAudioPlayerPill(
                            part = part,
                            isOutbound = false,
                            ioDispatcher = ioDispatcher,
                            playerFactory = { RecordingMmsAudioMediaPlayer() },
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("mms_audio_part_606", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("mms_audio_toggle_606", useUnmergedTree = true).assertHeightIsAtLeast(48.dp)
        composeRule.onNodeWithTag("mms_save_part_606", useUnmergedTree = true).assertHeightIsAtLeast(48.dp)

        val filenameLayout = getTextLayoutResult(longFilename)
        assertTrue("Expected wrapped filename at 200% font scale, got ${filenameLayout.lineCount}", filenameLayout.lineCount > 1)
        assertFalse("Expected filename without height overflow", filenameLayout.didOverflowHeight)
        for (line in 0 until filenameLayout.lineCount) {
            assertFalse("Expected filename line $line not to be ellipsized", filenameLayout.isLineEllipsized(line))
        }

        val durationFallback = context.getString(R.string.inbox_media_audio_clip_fallback)
        val durationLayout = getTextLayoutResult(durationFallback)
        assertFalse("Expected duration label without height overflow", durationLayout.didOverflowHeight)
        for (line in 0 until durationLayout.lineCount) {
            assertFalse("Expected duration line $line not to be ellipsized", durationLayout.isLineEllipsized(line))
        }
    }

    private fun getTextLayoutResult(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        val resolved =
            composeRule
                .onNodeWithText(text, useUnmergedTree = true)
                .fetchSemanticsNode()
                .config[SemanticsActions.GetTextLayoutResult]
                .action
                ?.invoke(layouts) == true
        assertTrue("Expected TextLayoutResult for '$text'", resolved && layouts.isNotEmpty())
        return layouts.first()
    }

    private fun assertSingleOffMainCall(calls: List<ThreadCall>) {
        assertEquals(1, calls.size)
        assertFalse(calls.single().onMainThread)
        assertTrue(calls.single().threadName.startsWith("mms-audio-io-test"))
    }

    private fun sampleAudioPart(partId: Long): ThreadMmsPart =
        ThreadMmsPart(
            partId = partId,
            partUri = Uri.parse("content://mms/part/$partId"),
            contentType = "audio/mp4",
            filename = "voice_note_$partId.m4a",
        )

    private data class ThreadCall(
        val threadName: String,
        val onMainThread: Boolean,
    )

    private class RecordingMmsAudioMediaPlayer(
        private val onPrepare: () -> Unit = {},
    ) : MmsAudioMediaPlayer {
        val setDataSourceCalls = CopyOnWriteArrayList<ThreadCall>()
        val prepareCalls = CopyOnWriteArrayList<ThreadCall>()
        val stopCalls = CopyOnWriteArrayList<ThreadCall>()
        val releaseCalls = CopyOnWriteArrayList<ThreadCall>()
        val startCount = AtomicInteger(0)
        val pauseCount = AtomicInteger(0)
        val releasedLatch = CountDownLatch(1)

        @Volatile
        private var completionListener: (() -> Unit)? = null

        @Volatile
        private var errorListener: (() -> Unit)? = null

        override fun setDataSource(
            context: Context,
            uri: Uri,
        ) {
            setDataSourceCalls.add(captureThread())
        }

        override fun setOnCompletionListener(listener: () -> Unit) {
            completionListener = listener
        }

        override fun setOnErrorListener(listener: () -> Unit) {
            errorListener = listener
        }

        override fun prepare() {
            prepareCalls.add(captureThread())
            onPrepare()
        }

        override fun start() {
            startCount.incrementAndGet()
        }

        override fun pause() {
            pauseCount.incrementAndGet()
        }

        override fun stop() {
            stopCalls.add(captureThread())
        }

        override fun release() {
            releaseCalls.add(captureThread())
            releasedLatch.countDown()
        }

        fun triggerCompletion() {
            completionListener?.invoke()
        }

        fun triggerError() {
            errorListener?.invoke()
        }

        private fun captureThread(): ThreadCall =
            ThreadCall(
                threadName = Thread.currentThread().name,
                onMainThread = Looper.getMainLooper().isCurrentThread,
            )
    }
}
