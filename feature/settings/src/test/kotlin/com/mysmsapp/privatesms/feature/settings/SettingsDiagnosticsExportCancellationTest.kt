package com.mysmsapp.privatesms.feature.settings

import com.mysmsapp.privatesms.core.common.runSuspendCatching
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException

class SettingsDiagnosticsExportCancellationTest {
    @Test
    fun `diagnostics export rethrows CancellationException without reporting failure callback`() =
        runTest {
            val exportResults = mutableListOf<Boolean>()
            val started = CompletableDeferred<Unit>()

            val job =
                launch {
                    val ok =
                        withContext(Dispatchers.Default) {
                            runSuspendCatching {
                                started.complete(Unit)
                                throw CancellationException("screen disposed")
                            }.getOrDefault(false)
                        }
                    exportResults += ok
                }

            started.await()
            job.cancelAndJoin()

            assertTrue("Cancellation must not invoke onDiagnosticsFileExported(false)", exportResults.isEmpty())
        }

    @Test
    fun `diagnostics export catches non-cancellation IOException and reports false`() =
        runTest {
            val exportResults = mutableListOf<Boolean>()

            val job =
                launch {
                    val ok =
                        withContext(Dispatchers.Default) {
                            runSuspendCatching<Boolean> {
                                throw IOException("storage full")
                            }.getOrDefault(false)
                        }
                    exportResults += ok
                }
            job.join()

            assertEquals(listOf(false), exportResults)
        }

    @Test
    fun `SettingsScreen diagnosticsExportLauncher uses runSuspendCatching`() {
        val screenFile =
            File("src/main/kotlin/com/mysmsapp/privatesms/feature/settings/SettingsScreen.kt").takeIf { it.exists() }
                ?: File("feature/settings/src/main/kotlin/com/mysmsapp/privatesms/feature/settings/SettingsScreen.kt")
        val source = screenFile.readText()
        val launcherBlock = source.substringAfter("val diagnosticsExportLauncher =").substringBefore("val roleLauncher =")

        assertTrue(
            "Expected diagnosticsExportLauncher to use runSuspendCatching",
            launcherBlock.contains("runSuspendCatching {"),
        )
        assertFalse(
            "Expected diagnosticsExportLauncher not to use bare runCatching",
            launcherBlock.contains("runCatching {"),
        )
    }
}
