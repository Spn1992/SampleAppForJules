package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.launchGuarded
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MmsEnvelope
import com.mysmsapp.privatesms.core.model.MmsPartEntry
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.ProviderMmsRecord
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import dagger.Lazy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class CancellationSafeCoroutineWiringTest {
    @get:Rule(order = 0)
    val registerComponentActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
                val appContext = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = appContext.packageName
                    }
                shadowOf(appContext.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createComposeRule()

    @get:Rule(order = 2)
    val tempFolder = TemporaryFolder()

    @Test
    fun `runCatchingNonCancellation delegates to shared helper and captures non-cancellation failures`() {
        val failure = IOException("transient storage failure")
        val result = runCatchingNonCancellation<Unit> { throw failure }

        assertTrue(result.isFailure)
        assertSame(failure, result.exceptionOrNull())
    }

    @Test(expected = AssertionError::class)
    fun `runCatchingNonCancellation does not catch Error subclasses`() {
        runCatchingNonCancellation<Unit> {
            throw AssertionError("fatal error")
        }
    }

    @Test
    fun `ConversationVaultTrashCoordinator contains DAO and refresh exceptions without crashing`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_guard"), EphemeralAesGcmKeyWrapper())
            val failingProvider = FailingTelephonyProviderGateway(RuntimeException("provider unavailable"))
            val stateMachine = VaultTrashStateMachine(db.vaultTrashDao(), failingProvider, crypto)
            val reconciler = TelephonySyncReconciler(db.vaultTrashDao(), failingProvider, stateMachine)
            val failingSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized(): Unit = throw IllegalStateException("sorter unavailable")

                    override fun syncAuthorizationState() = Unit
                }

            val coordinator =
                ConversationVaultTrashCoordinator(
                    context = context,
                    privateSmsDatabase = Lazy { throw IllegalStateException("database closed") },
                    vaultTrashStateMachine = Lazy { stateMachine },
                    telephonySyncReconciler = Lazy { reconciler },
                    backgroundInboxSorter = failingSorter,
                )

            assertTrue(coordinator.transitionSenderInVaultTrash(senderAddress = "+919800000001", moveToTrash = false).isEmpty())
            assertTrue(coordinator.moveMessagesToTrashBatch(listOf("sms-1")).isEmpty())
            assertTrue(coordinator.restoreTrashedMessages(listOf("sms-1"), mutableMapOf()).isEmpty())

            db.close()
        }

    @Test(expected = CancellationException::class)
    fun `ConversationVaultTrashCoordinator rethrows CancellationException`() =
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_cancel"), EphemeralAesGcmKeyWrapper())
            val provider = FailingTelephonyProviderGateway(CancellationException("cancelled"))
            val stateMachine = VaultTrashStateMachine(db.vaultTrashDao(), provider, crypto)
            val reconciler = TelephonySyncReconciler(db.vaultTrashDao(), provider, stateMachine)
            val noopSorter =
                object : BackgroundInboxSorter {
                    override val sortingState: StateFlow<InboxSortingState> =
                        MutableStateFlow(InboxSortingState.UpToDate(0))

                    override fun startInitialSortIfAuthorized() = Unit

                    override fun refreshInboxIfAuthorized() = Unit

                    override fun syncAuthorizationState() = Unit
                }
            val coordinator =
                ConversationVaultTrashCoordinator(
                    context = context,
                    privateSmsDatabase = Lazy { throw CancellationException("cancelled") },
                    vaultTrashStateMachine = Lazy { stateMachine },
                    telephonySyncReconciler = Lazy { reconciler },
                    backgroundInboxSorter = noopSorter,
                )
            try {
                coordinator.transitionSenderInVaultTrash(senderAddress = "+919800000002", moveToTrash = false)
            } finally {
                db.close()
            }
        }

    @Test
    fun `DatabaseRecoveryPrompt does not show error on CancellationException and shows fallback on RuntimeException`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val fallbackError = context.getString(R.string.database_recovery_reset_failed_fallback)
        var shouldCancel = true
        val cancelledSignal = CompletableDeferred<Unit>()

        composeRule.setContent {
            MySmsTheme {
                DatabaseRecoveryOverlay(
                    recoveryState =
                        DatabaseKeyRecoveryState.KeyUnwrapFailed(
                            reason = DatabaseKeyFailureReason.IO_ERROR,
                            existingDatabasePreserved = true,
                            preservedDatabasePath = "/tmp/privatesms_encrypted.db",
                            message = "Keystore unwrap failed",
                        ),
                    onConfirmReset = {
                        if (shouldCancel) {
                            cancelledSignal.complete(Unit)
                            throw CancellationException("disposed")
                        }
                        throw IOException("sqlite failure")
                    },
                    onContinueTemporarySession = {},
                    onRestartApp = {},
                )
            }
        }

        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_RESET_BUTTON).performClick()
        composeRule.waitForIdle()

        assertTrue(cancelledSignal.isCompleted)
        composeRule.onNodeWithText(fallbackError).assertDoesNotExist()

        shouldCancel = false
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.RESET_BUTTON).performClick()
        composeRule.onNodeWithTag(DatabaseRecoveryTestTags.CONFIRM_RESET_BUTTON).performClick()
        composeRule.waitForIdle()

        composeRule.onNodeWithText(fallbackError).assertIsDisplayed()
    }

    @Test
    fun `launchGuarded isolates UI scope failures while preserving cancellation semantics`() =
        runTest {
            val errors = mutableListOf<String>()
            val job =
                launchGuarded(
                    onError = { err -> errors += err.message.orEmpty() },
                ) {
                    throw IOException("storage error")
                }
            job.join()

            assertEquals(listOf("storage error"), errors)
        }

    @Test
    fun `app UI coroutine sites adopt shared cancellation-safe helpers and preserve PIN zeroization`() {
        val hostSource = resolveAppSource("ConversationHostContent.kt").readText()
        assertFalse(
            "ConversationHostContent must not leave unguarded mutationScope.launch calls",
            hostSource.contains("mutationScope.launch("),
        )
        assertFalse(
            "ConversationHostContent must not leave unguarded conversationScope.launch calls",
            hostSource.contains("conversationScope.launch(") || hostSource.contains("conversationScope.launch {"),
        )

        val financeSectionSource = resolveAppSource("FinancePassbookSection.kt").readText()
        assertFalse(
            "FinancePassbookSection must not wrap suspending PIN auth calls in bare runCatching",
            financeSectionSource.contains("runCatching {"),
        )
        assertTrue(
            "FinancePassbookSection must preserve SecretMemory.zeroize(pin) in finally blocks",
            financeSectionSource.contains("SecretMemory.zeroize(pin)"),
        )

        val mainActivitySource = resolveAppSource("MainActivity.kt").readText()
        assertTrue(
            "MainActivity must import launchGuarded and runSuspendCatching",
            mainActivitySource.contains("com.mysmsapp.privatesms.core.common.launchGuarded") &&
                mainActivitySource.contains("com.mysmsapp.privatesms.core.common.runSuspendCatching"),
        )
        assertTrue(
            "MainActivity must preserve SecretMemory.zeroize(pin) in pre-lock PIN setup finally block",
            mainActivitySource.contains("SecretMemory.zeroize(pin)"),
        )
    }

    private fun resolveAppSource(fileName: String): File {
        val direct = File("src/main/kotlin/com/mysmsapp/privatesms/$fileName")
        return if (direct.exists()) direct else File("app/src/main/kotlin/com/mysmsapp/privatesms/$fileName")
    }

    private class FailingTelephonyProviderGateway(
        private val failure: Throwable,
    ) : TelephonyProviderGateway {
        override fun readSmsEnvelope(providerSmsId: Long): SmsEnvelope? = throw failure

        override fun readMmsRecord(providerPduId: Long): ProviderMmsRecord? = throw failure

        override fun openMmsPartInputStream(partId: Long): InputStream = throw failure

        override fun listAllSmsEnvelopes(): List<SmsEnvelope> = throw failure

        override fun listAllMmsRecords(): List<ProviderMmsRecord> = throw failure

        override fun deleteSms(providerSmsId: Long): Boolean = throw failure

        override fun deleteMms(providerPduId: Long): Boolean = throw failure

        override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage = throw failure

        override fun insertMms(
            envelope: MmsEnvelope,
            writeBinaryPart: (MmsPartEntry, OutputStream) -> Unit,
        ): InsertedProviderMessage = throw failure

        override fun canonicalUri(
            protocol: MessageProtocol,
            providerId: Long,
        ): String = "content://sms/$providerId"
    }
}
