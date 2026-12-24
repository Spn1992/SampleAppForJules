package com.mysmsapp.privatesms.feature.finance

import com.mysmsapp.privatesms.core.common.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class PassbookCsvExportCancellationTest {
    @Test
    fun `CSV export propagates CancellationException without setting failure feedback`() =
        runTest {
            var localCsvFeedback: String? = null

            val job =
                launch {
                    localCsvFeedback =
                        runSuspendCatching {
                            withContext(Dispatchers.Default) {
                                throw CancellationException("disposed")
                            }
                        }.fold(
                            onSuccess = { "exported" },
                            onFailure = { "failed" },
                        )
                }
            job.join()

            assertTrue(job.isCancelled)
            assertNull("CancellationException must not assign failure feedback", localCsvFeedback)
        }

    @Test
    fun `CSV export catches non-cancellation IOException and sets failure feedback`() =
        runTest {
            var localCsvFeedback: String? = null

            val job =
                launch {
                    localCsvFeedback =
                        runSuspendCatching<Int> {
                            withContext(Dispatchers.Default) {
                                throw IOException("document stream closed")
                            }
                        }.fold(
                            onSuccess = { "exported" },
                            onFailure = { "failed" },
                        )
                }
            job.join()

            assertFalse(job.isCancelled)
            assertEquals("failed", localCsvFeedback)
        }

    @Test
    fun `PassbookScreen createCsvDocumentLauncher uses runSuspendCatching`() {
        val screenFile =
            File("src/main/kotlin/com/mysmsapp/privatesms/feature/finance/PassbookScreen.kt").takeIf { it.exists() }
                ?: File("feature/finance/src/main/kotlin/com/mysmsapp/privatesms/feature/finance/PassbookScreen.kt")
        val source = screenFile.readText()
        val launcherBlock =
            source
                .substringAfter("val createCsvDocumentLauncher =")
                .substringBefore("val resolvedLoadErrorMessage =")

        assertTrue(
            "Expected createCsvDocumentLauncher to use runSuspendCatching",
            launcherBlock.contains("runSuspendCatching {"),
        )
        assertFalse(
            "Expected createCsvDocumentLauncher not to use bare runCatching",
            launcherBlock.contains("runCatching {"),
        )
    }
}
