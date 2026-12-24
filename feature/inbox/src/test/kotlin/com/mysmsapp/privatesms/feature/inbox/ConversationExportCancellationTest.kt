package com.mysmsapp.privatesms.feature.inbox

import com.mysmsapp.privatesms.core.common.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class ConversationExportCancellationTest {
    @Test
    fun `chat export rethrows CancellationException, resets progress in finally, and skips failure snackbar`() =
        runTest {
            var isExportInProgress = true
            var failureSnackbarShown = false

            val job =
                launch {
                    val result =
                        try {
                            runSuspendCatching<Unit> {
                                throw CancellationException("screen disposed")
                            }
                        } finally {
                            isExportInProgress = false
                        }
                    result.onFailure {
                        failureSnackbarShown = true
                    }
                }
            job.join()

            assertTrue(job.isCancelled)
            assertFalse("Progress flag must reset in finally on cancellation", isExportInProgress)
            assertFalse("CancellationException must not trigger export failure snackbar", failureSnackbarShown)
        }

    @Test
    fun `chat export catches IOException, resets progress in finally, and triggers failure snackbar`() =
        runTest {
            var isExportInProgress = true
            var failureSnackbarShown = false

            val job =
                launch {
                    val result =
                        try {
                            runSuspendCatching<Unit> {
                                throw IOException("write failed")
                            }
                        } finally {
                            isExportInProgress = false
                        }
                    result.onFailure {
                        failureSnackbarShown = true
                    }
                }
            job.join()

            assertFalse(job.isCancelled)
            assertFalse("Progress flag must reset in finally on failure", isExportInProgress)
            assertTrue("Non-cancellation IOException must trigger export failure snackbar", failureSnackbarShown)
        }

    @Test
    fun `ConversationMoveRuleScreen export flows use runSuspendCatching instead of bare runCatching`() {
        val screenFile =
            File("src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/ConversationMoveRuleScreen.kt")
                .takeIf { it.exists() }
                ?: File("feature/inbox/src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/ConversationMoveRuleScreen.kt")
        val source = screenFile.readText()
        val exportSection =
            source
                .substringAfter("val loadFullHistory = state.actionBridge?.onLoadFullExportMessages")
                .substringBefore("pendingExportFormat = normalizedRequest.format")

        assertTrue(
            "Expected save-to-device and share exports to use runSuspendCatching",
            exportSection.contains("runSuspendCatching {"),
        )
        assertFalse(
            "Expected save-to-device and share exports not to wrap suspending calls in bare runCatching",
            exportSection.contains("runCatching {"),
        )
    }
}
