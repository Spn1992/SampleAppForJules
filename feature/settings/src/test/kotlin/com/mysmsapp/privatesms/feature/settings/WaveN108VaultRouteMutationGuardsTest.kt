package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.ContextWrapper
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.ArchivedSmsEnvelopeEntity
import com.mysmsapp.privatesms.core.database.ArchivedSmsSearchTextProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionDialogTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferences
import com.mysmsapp.privatesms.core.notifications.DiscreetVaultNotificationPreferencesStore
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.InsertedProviderMessage
import com.mysmsapp.privatesms.core.telephony.TelephonyProviderGateway
import com.mysmsapp.privatesms.core.telephony.TelephonySyncReconciler
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class WaveN108VaultRouteMutationGuardsTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun runVaultGuarded_returnsSuccessCatchesFailureAndRethrowsCancellationException() =
        runBlocking {
            val ok = runVaultGuarded { 42 }
            assertEquals(42, ok.getOrNull())

            val failed = runVaultGuarded<Int> { throw IOException("disk full /data/secret") }
            assertTrue(failed.isFailure)
            assertTrue(failed.exceptionOrNull() is IOException)

            try {
                runVaultGuarded<Unit> { throw CancellationException("scope cancelled") }
                fail("Expected CancellationException to be rethrown")
            } catch (expected: CancellationException) {
                assertEquals("scope cancelled", expected.message)
            }
        }

    @Test
    fun launchGuardedVaultMutation_doesNotShowErrorFeedbackWhenCancelled() =
        runBlocking {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val feedback = VaultRouteFeedbackCoordinator(scope = scope)
                var successCalled = false
                val job =
                    launchGuardedVaultMutation(
                        scope = scope,
                        feedback = feedback,
                        errorMessage = "Should not appear",
                        retryLabel = "Retry",
                        showErrorAsBanner = true,
                        mutation = { throw CancellationException("user left screen") },
                        onSuccess = { successCalled = true },
                    )
                job.join()
                assertTrue(job.isCancelled)
                assertFalse(successCalled)
                assertNull(feedback.statusBanner)
                assertNull(feedback.snackbarHostState.currentSnackbarData)
            } finally {
                scope.cancel()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun privateVaultMutations_catchTransitionErrorsOfferRetryAndDismissStaleSnackbarOnNavigate() {
        val baseProvider = UiTestTelephonyProvider()
        val provider = FaultInjectingTelephonyProvider(baseProvider)
        val sms1 = baseProvider.seedSms("+919811100101", "Vault secret 1")
        val sms2 = baseProvider.seedSms("+919811100102", "Vault secret 2")
        val baseDao = db.vaultTrashDao()
        val dao = FaultInjectingVaultTrashDao(baseDao)
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n108_vault"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(baseDao, baseProvider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val (id1, id2) =
            runBlocking {
                reconciler.reconcileWithProvider()
                val v1 = baseDao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val v2 = baseDao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.lockToVault(listOf(v1, v2))
                v1 to v2
            }

        setRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()

        // Inject TelephonyProvider insert failure -> unvaultToInbox throws VaultTrashTransitionException.
        provider.failInsertSms.set(true)
        composeRule.onNodeWithTag("unvault_btn_$id1").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_cleartext_unvault_confirm_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Couldn't restore conversation to your standard inbox. Please try again.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule
            .onNodeWithText("Couldn't restore conversation to your standard inbox. Please try again.")
            .assertIsDisplayed()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Conversation restored to your standard inbox.")
                .fetchSemanticsNodes()
                .size,
        )
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("RAW_PROVIDER_INSERT_SECRET", substring = true)
                .fetchSemanticsNodes()
                .size,
        )

        // Clear fault and tap Retry -> succeeds and displays success snackbar.
        provider.failInsertSms.set(false)
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Conversation restored to your standard inbox.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Inject DAO failure on moveToTrash -> shows move-to-bin error snackbar and does NOT show success.
        dao.failUpdateState.set(true)
        composeRule.onNodeWithTag("trash_vault_btn_$id2").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Couldn't move message to Recycle Bin. Please try again.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Moved private message to encrypted Recycle Bin.")
                .fetchSemanticsNodes()
                .size,
        )

        // Navigating back to Hub dismisses the stale error snackbar.
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Couldn't move message to Recycle Bin. Please try again.")
                .fetchSemanticsNodes()
                .size,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun recycleBinRestoreAndEmpty_catchFailuresDoNotNavigateToHubAndRecoverOnRetry() {
        val baseProvider = UiTestTelephonyProvider()
        val provider = FaultInjectingTelephonyProvider(baseProvider)
        val sms1 = baseProvider.seedSms("Parcel Express", "Trashed item 1")
        val sms2 = baseProvider.seedSms("City Gym", "Trashed item 2")
        val baseDao = db.vaultTrashDao()
        val dao = FaultInjectingVaultTrashDao(baseDao)
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n108_bin"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val reconciler = TelephonySyncReconciler(baseDao, baseProvider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val id1 =
            runBlocking {
                reconciler.reconcileWithProvider()
                val t1 = baseDao.findByProviderMessage(MessageProtocol.SMS, sms1)!!.messageMetaId
                val t2 = baseDao.findByProviderMessage(MessageProtocol.SMS, sms2)!!.messageMetaId
                stateMachine.moveToTrash(listOf(t1, t2))
                t1
            }

        setRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()

        // Restore to inbox fails when provider refuses SMS insert.
        provider.failInsertSms.set(true)
        composeRule.onNodeWithTag("restore_inbox_btn_$id1").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Couldn't restore message from Recycle Bin. Please try again.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Message restored to your standard inbox.")
                .fetchSemanticsNodes()
                .size,
        )

        // Retry restore succeeds after clearing fault.
        provider.failInsertSms.set(false)
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Message restored to your standard inbox.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        // Empty Recycle Bin fails -> stays on Recycle Bin (does NOT navigate to Hub) and offers Retry.
        dao.failDeleteMeta.set(true)
        composeRule.onNodeWithTag("bin_review_empty_all_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(DestructiveActionDialogTestTags.CONFIRM_BUTTON).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Couldn't delete Recycle Bin items. Please try again.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag("vault_recycle_bin_screen").fetchSemanticsNodes().size)

        // Clear fault and tap Retry -> purges remaining item and navigates to Hub with info banner.
        dao.failDeleteMeta.set(false)
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_recycle_bin_screen").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_status_banner").assertIsDisplayed()
    }

    @Test
    fun executeEmptyRecycleBinConfirm_rethrowsCancellationExceptionAndGuardsLockedFailure() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val baseProvider = UiTestTelephonyProvider()
            val sms = baseProvider.seedSms("Sender", "Body")
            val baseDao = db.vaultTrashDao()
            val dao = FaultInjectingVaultTrashDao(baseDao)
            val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n108_empty_cancel"), EphemeralAesGcmKeyWrapper())
            val stateMachine = VaultTrashStateMachine(dao, baseProvider, crypto)
            val reconciler = TelephonySyncReconciler(baseDao, baseProvider, stateMachine)
            val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
            reconciler.reconcileWithProvider()
            val id = baseDao.findByProviderMessage(MessageProtocol.SMS, sms)!!.messageMetaId
            stateMachine.moveToTrash(listOf(id))

            val feedbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                val feedback = VaultRouteFeedbackCoordinator(scope = feedbackScope)
                var navigatedToHub = false

                // Locked failure on HUB sets error banner and never navigates.
                dao.failDeleteMeta.set(true)
                executeEmptyRecycleBinConfirm(
                    confirmSource = VaultSettingsDestination.HUB,
                    dao = dao,
                    stateMachine = stateMachine,
                    authSessionManager = authSession,
                    feedback = feedback,
                    lockedPurgeRequiresUnlockMsg = "Unlock required",
                    context = context,
                    onNavigateToHub = { navigatedToHub = true },
                    onPromptUnlockForLockedOnlyTrash = {},
                )
                assertFalse(navigatedToHub)
                assertNotNull(feedback.statusBanner)
                assertEquals(AccessibleStatusBannerSeverity.Error, feedback.statusBanner?.severity)

                // CancellationException must be rethrown rather than swallowed.
                dao.failDeleteMeta.set(false)
                dao.cancelOnNonVaultIds.set(true)
                try {
                    executeEmptyRecycleBinConfirm(
                        confirmSource = VaultSettingsDestination.HUB,
                        dao = dao,
                        stateMachine = stateMachine,
                        authSessionManager = authSession,
                        feedback = feedback,
                        lockedPurgeRequiresUnlockMsg = "Unlock required",
                        context = context,
                        onNavigateToHub = { navigatedToHub = true },
                        onPromptUnlockForLockedOnlyTrash = {},
                    )
                    fail("Expected CancellationException to propagate")
                } catch (_: CancellationException) {
                    // Expected
                }
            } finally {
                feedbackScope.cancel()
            }
        }

    @Test
    fun offboardingRestoreFailure_staysOnOffboardingShowsErrorBannerDoesNotLaunchPickerAndRecoversOnRetry() {
        val baseProvider = UiTestTelephonyProvider()
        val provider = FaultInjectingTelephonyProvider(baseProvider)
        val sms = baseProvider.seedSms("Parcel Carrier", "Hidden trash thread")
        val baseDao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n108_offboard"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(baseDao, provider, crypto)
        val reconciler = TelephonySyncReconciler(baseDao, baseProvider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        val pickerLaunchCount = AtomicInteger(0)

        runBlocking {
            reconciler.reconcileWithProvider()
            val id = baseDao.findByProviderMessage(MessageProtocol.SMS, sms)!!.messageMetaId
            stateMachine.moveToTrash(listOf(id))
        }

        setRouteContent(
            stateMachine = stateMachine,
            dao = baseDao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
            onLaunchSystemDefaultSmsPicker = {
                pickerLaunchCount.incrementAndGet()
                true
            },
        )

        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        composeRule.waitForIdle()

        // Inject provider insert failure -> restoreHiddenThreadsForOffboarding throws VaultTrashTransitionException.
        provider.failInsertSms.set(true)
        composeRule.onNodeWithTag("offboarding_confirm_restore_and_switch_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("offboarding_status_banner").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("default_sms_offboarding_screen").assertIsDisplayed()
        composeRule
            .onNodeWithTag("offboarding_status_banner")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNode(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("offboarding_status_banner_dismiss")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        assertEquals(0, pickerLaunchCount.get())

        // Clear fault and tap Retry -> restores thread, navigates to Hub, and launches system SMS picker.
        provider.failInsertSms.set(false)
        composeRule.onNodeWithText("Retry").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            pickerLaunchCount.get() == 1 &&
                composeRule.onAllNodesWithTag("vault_recycle_bin_screen").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(1, pickerLaunchCount.get())
    }

    @Test
    @Suppress("LongMethod")
    fun discreetNotificationSettings_handleNullStoreWriteFailuresRetryAndCancellation() {
        val baseProvider = UiTestTelephonyProvider()
        val baseDao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n108_discreet"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(baseDao, baseProvider, crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        val clearCount = AtomicInteger(0)

        // Part 1: Locked calls abort immediately without writes or feedback; unlocked null store shows error.
        assertLockedAndNullStoreDiscreetGuards(clearCount)

        // Part 2: Locked Hub and Decoy Private Vault hide discreet controls and never observe preferences.
        val fakeStore = FaultInjectingDiscreetStore()
        authSession.unlockVaultWithBiometricSuccess()
        authSession.configureVaultPin("123456".toCharArray())
        authSession.configureDecoyVaultPin("654321".toCharArray())
        authSession.lockVaultSession()
        setRouteContent(
            stateMachine = stateMachine,
            dao = baseDao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
            discreetVaultNotificationStore = fakeStore,
            onClearDiscreetVaultNotification = { clearCount.incrementAndGet() },
        )

        composeRule.onNodeWithTag("vault_discreet_alerts_card").assertDoesNotExist()
        assertEquals(0, fakeStore.observeSubscriptionCount.get())

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_discreet_alerts_card").assertDoesNotExist()
        assertEquals(0, fakeStore.observeSubscriptionCount.get())

        assertEquals(
            VaultSessionMode.UNLOCKED_DECOY,
            authSession.unlockVaultWithPinForMode("654321".toCharArray()),
        )
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_empty_state").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_discreet_alerts_card").assertDoesNotExist()
        assertEquals(0, fakeStore.observeSubscriptionCount.get())

        // Part 3: Real-unlocked Private Vault subscribes, handles write failure + Retry, and rejects post-lock Retry.
        authSession.lockVaultSession()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            fakeStore.observeSubscriptionCount.get() > 0 &&
                composeRule.onAllNodesWithTag("private_vault_empty_state").fetchSemanticsNodes().isNotEmpty()
        }

        assertUnlockedDiscreetToggleAndLabelRetries(
            composeRule = composeRule,
            authSession = authSession,
            fakeStore = fakeStore,
        )
    }

    @Test
    @Suppress("LongMethod")
    fun archivedVaultSearchAndReaderLoadFailures_degradeGracefullyAndShowErrorFeedback() {
        val baseProvider = UiTestTelephonyProvider()
        val sms = baseProvider.seedSms("+919811100202", "Archived confidential body")
        val otherSms = baseProvider.seedSms("+919822200303", "Secondary archived body")
        val baseDao = db.vaultTrashDao()
        val dao = FaultInjectingVaultTrashDao(baseDao)
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("n108_search_reader"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, baseProvider, crypto)
        val reconciler = TelephonySyncReconciler(baseDao, baseProvider, stateMachine)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        val vaultId =
            runBlocking {
                reconciler.reconcileWithProvider()
                val id = baseDao.findByProviderMessage(MessageProtocol.SMS, sms)!!.messageMetaId
                val otherId = baseDao.findByProviderMessage(MessageProtocol.SMS, otherSms)!!.messageMetaId
                stateMachine.lockToVault(listOf(id, otherId))
                id
            }

        dao.failSearchTextLoad.set(true)
        dao.failReaderLoad.set(true)

        setRouteContent(
            stateMachine = stateMachine,
            dao = dao,
            authSession = authSession,
            fakeBiometric = fakeBiometric,
        )

        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_item_$vaultId").fetchSemanticsNodes().isNotEmpty()
        }

        // Trigger archived search text load failure -> degrades gracefully and shows generic error snackbar.
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("98111")
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Couldn't load archived Vault messages for full-text search.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_item_$vaultId").assertIsDisplayed()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("SQLCIPHER_RAW_SEARCH_ERROR", substring = true)
                .fetchSemanticsNodes()
                .size,
        )

        // Open conversation thread, then open reader sheet when archived SMS load fails -> sheet still opens with fallback preview and shows error.
        composeRule.onNodeWithTag("vault_item_$vaultId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("vault_msg_details_btn_$vaultId").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_msg_details_btn_$vaultId").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("private_vault_reader_sheet").fetchSemanticsNodes().isNotEmpty() &&
                composeRule
                    .onAllNodesWithText("Couldn't load the full encrypted message.")
                    .fetchSemanticsNodes()
                    .isNotEmpty()
        }
        composeRule.onNodeWithTag("vault_reader_body").assertIsDisplayed()
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("SQLCIPHER_RAW_READER_ERROR", substring = true)
                .fetchSemanticsNodes()
                .size,
        )
    }

    @Test
    fun discreetNotificationDismissal_runsOnInjectedIoDispatcherGuardsFailuresAndRethrowsCancellation() {
        assertDiscreetDismissalRunsOnInjectedIoDispatcher(composeRule)
        assertDiscreetToggleDismissesAsynchronouslyWithoutBlockingFeedback()
    }

    @Suppress("LongParameterList")
    private fun setRouteContent(
        stateMachine: VaultTrashStateMachine,
        dao: VaultTrashDao,
        authSession: VaultAuthSessionManager,
        fakeBiometric: FakeVaultBiometricAuthenticator,
        onLaunchSystemDefaultSmsPicker: () -> Boolean = { true },
        discreetVaultNotificationStore: DiscreetVaultNotificationPreferencesStore? = null,
        onClearDiscreetVaultNotification: (() -> Unit)? = null,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = dao,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = onLaunchSystemDefaultSmsPicker,
                        onRequestEncryptedSafBackup = {},
                        discreetVaultNotificationStore = discreetVaultNotificationStore,
                        onClearDiscreetVaultNotification = onClearDiscreetVaultNotification,
                    )
                }
            }
        }
        composeRule.waitForIdle()
    }
}

private class FaultInjectingTelephonyProvider(
    private val delegate: UiTestTelephonyProvider,
) : TelephonyProviderGateway by delegate {
    val failInsertSms = AtomicBoolean(false)

    override fun insertSms(envelope: SmsEnvelope): InsertedProviderMessage {
        if (failInsertSms.get()) {
            throw IOException("RAW_PROVIDER_INSERT_SECRET")
        }
        return delegate.insertSms(envelope)
    }
}

private class FaultInjectingVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    val failUpdateState = AtomicBoolean(false)
    val failDeleteMeta = AtomicBoolean(false)
    val cancelOnNonVaultIds = AtomicBoolean(false)
    val failSearchTextLoad = AtomicBoolean(false)
    val failReaderLoad = AtomicBoolean(false)

    override suspend fun updateMessageMeta(entity: MessageMetaEntity) {
        if (failUpdateState.get()) {
            throw IllegalStateException("SQLCIPHER_RAW_UPDATE_ERROR")
        }
        delegate.updateMessageMeta(entity)
    }

    override suspend fun transitionEncryptedOwnershipWithoutProviderIo(
        updatedMeta: MessageMetaEntity,
        updatedTombstoneState: MessageStorageState,
    ) {
        if (failUpdateState.get()) {
            throw IllegalStateException("SQLCIPHER_RAW_UPDATE_ERROR")
        }
        delegate.transitionEncryptedOwnershipWithoutProviderIo(updatedMeta, updatedTombstoneState)
    }

    override suspend fun transitionEncryptedOwnershipBatchWithoutProviderIo(
        updatedMetas: List<MessageMetaEntity>,
        updatedTombstoneState: MessageStorageState,
    ) {
        if (failUpdateState.get()) {
            throw IllegalStateException("SQLCIPHER_RAW_UPDATE_ERROR")
        }
        delegate.transitionEncryptedOwnershipBatchWithoutProviderIo(updatedMetas, updatedTombstoneState)
    }

    override suspend fun deleteMessageMetaById(messageMetaId: Long) {
        if (failDeleteMeta.get()) {
            throw IllegalStateException("SQLCIPHER_RAW_DELETE_ERROR")
        }
        delegate.deleteMessageMetaById(messageMetaId)
    }

    override suspend fun deleteMessageMetasByIds(ids: List<Long>) {
        if (failDeleteMeta.get()) {
            throw IllegalStateException("SQLCIPHER_RAW_DELETE_ERROR")
        }
        delegate.deleteMessageMetasByIds(ids)
    }

    override suspend fun deleteMessageMetasAndFtsByIds(ids: List<Long>) {
        if (failDeleteMeta.get()) {
            throw IllegalStateException("SQLCIPHER_RAW_DELETE_ERROR")
        }
        delegate.deleteMessageMetasAndFtsByIds(ids)
    }

    override suspend fun getNonVaultTrashedMessageIds(): List<Long> {
        if (cancelOnNonVaultIds.get()) {
            throw CancellationException("DAO cancelled")
        }
        return delegate.getNonVaultTrashedMessageIds()
    }

    override suspend fun getArchivedSmsSearchTextByIds(messageMetaIds: List<Long>): List<ArchivedSmsSearchTextProjection> {
        if (failSearchTextLoad.get()) {
            throw IOException("SQLCIPHER_RAW_SEARCH_ERROR")
        }
        return delegate.getArchivedSmsSearchTextByIds(messageMetaIds)
    }

    override suspend fun findArchivedSmsIdsMatchingLike(
        messageMetaIds: List<Long>,
        likePattern: String,
    ): List<Long> {
        if (failSearchTextLoad.get()) {
            throw IOException("SQLCIPHER_RAW_SEARCH_ERROR")
        }
        return delegate.findArchivedSmsIdsMatchingLike(messageMetaIds, likePattern)
    }

    override suspend fun getArchivedSms(messageMetaId: Long): ArchivedSmsEnvelopeEntity? {
        if (failReaderLoad.get()) {
            throw IOException("SQLCIPHER_RAW_READER_ERROR")
        }
        return delegate.getArchivedSms(messageMetaId)
    }
}

@Suppress("LongMethod")
private fun assertLockedAndNullStoreDiscreetGuards(clearCount: AtomicInteger) {
    val feedbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val unitStore = FaultInjectingDiscreetStore()
    try {
        val feedback = VaultRouteFeedbackCoordinator(scope = feedbackScope)
        toggleDiscreetVaultNotifications(
            enabled = true,
            store = unitStore,
            clearDiscreetNotificationAction = { clearCount.incrementAndGet() },
            scope = feedbackScope,
            feedback = feedback,
            enabledStatusMsg = "Enabled",
            disabledStatusMsg = "Disabled",
            unavailableErrorMsg = "Unavailable",
            saveErrorMsg = "Save failed",
            retryLabel = "Retry",
            isUnlocked = { false },
        )
        saveDiscreetVaultNotificationLabel(
            label = "Sync",
            store = unitStore,
            scope = feedbackScope,
            feedback = feedback,
            savedStatusMsg = "Saved",
            unavailableErrorMsg = "Unavailable",
            saveErrorMsg = "Save failed",
            retryLabel = "Retry",
            isUnlocked = { false },
        )
        assertEquals(0, unitStore.writeCount.get())
        assertEquals(0, clearCount.get())
        assertNull(feedback.snackbarHostState.currentSnackbarData)

        toggleDiscreetVaultNotifications(
            enabled = false,
            store = null,
            clearDiscreetNotificationAction = { clearCount.incrementAndGet() },
            scope = feedbackScope,
            feedback = feedback,
            enabledStatusMsg = "Enabled",
            disabledStatusMsg = "Disabled",
            unavailableErrorMsg = "Unavailable",
            saveErrorMsg = "Save failed",
            retryLabel = "Retry",
            isUnlocked = { true },
        )
        assertEquals(0, clearCount.get())
        assertEquals(
            "Unavailable",
            feedback.snackbarHostState.currentSnackbarData
                ?.visuals
                ?.message,
        )
        assertNull(
            feedback.snackbarHostState.currentSnackbarData
                ?.visuals
                ?.actionLabel,
        )

        saveDiscreetVaultNotificationLabel(
            label = "Sync",
            store = null,
            scope = feedbackScope,
            feedback = feedback,
            savedStatusMsg = "Saved",
            unavailableErrorMsg = "Unavailable",
            saveErrorMsg = "Save failed",
            retryLabel = "Retry",
            isUnlocked = { true },
        )
        assertEquals(
            "Unavailable",
            feedback.snackbarHostState.currentSnackbarData
                ?.visuals
                ?.message,
        )
    } finally {
        feedbackScope.cancel()
    }
}

@Suppress("LongMethod")
private fun assertUnlockedDiscreetToggleAndLabelRetries(
    composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule,
    authSession: VaultAuthSessionManager,
    fakeStore: FaultInjectingDiscreetStore,
) {
    fakeStore.failNextWrite.set(true)
    composeRule
        .onNode(hasScrollAction())
        .performScrollToNode(hasTestTag("vault_discreet_alerts_card"))
    composeRule.onNodeWithTag("vault_discreet_alerts_switch").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
        composeRule
            .onAllNodesWithText("Couldn't save discreet Vault alert settings. Please try again.")
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    assertEquals(
        0,
        composeRule.onAllNodesWithText("Discreet Vault alerts turned on.").fetchSemanticsNodes().size,
    )
    assertFalse(fakeStore.state.value.enabled)

    fakeStore.failNextWrite.set(false)
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
        composeRule
            .onAllNodesWithText("Discreet Vault alerts turned on.")
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    assertTrue(fakeStore.state.value.enabled)

    composeRule.mainClock.advanceTimeBy(5_000)
    composeRule.waitForIdle()

    fakeStore.failNextWrite.set(true)
    composeRule
        .onNode(hasScrollAction())
        .performScrollToNode(hasTestTag("vault_discreet_alerts_card"))
    composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
    composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("System check")
    composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
        composeRule
            .onAllNodesWithText("Couldn't save discreet Vault alert settings. Please try again.")
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    assertEquals(
        0,
        composeRule.onAllNodesWithText("Discreet alert text updated.").fetchSemanticsNodes().size,
    )

    fakeStore.failNextWrite.set(false)
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
        composeRule
            .onAllNodesWithText("Discreet alert text updated.")
            .fetchSemanticsNodes()
            .isNotEmpty()
    }
    assertEquals("System check", fakeStore.state.value.customLabel)

    composeRule.mainClock.advanceTimeBy(5_000)
    composeRule.waitForIdle()

    fakeStore.failNextWrite.set(true)
    composeRule
        .onNode(hasScrollAction())
        .performScrollToNode(hasTestTag("vault_discreet_alerts_card"))
    composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextClearance()
    composeRule.onNodeWithTag("vault_discreet_alerts_label_input").performTextInput("After lock")
    composeRule.onNodeWithTag("vault_discreet_alerts_label_save_button").performClick()
    composeRule.waitUntil(timeoutMillis = 5_000) {
        composeRule
            .onAllNodesWithText("Couldn't save discreet Vault alert settings. Please try again.")
            .fetchSemanticsNodes()
            .isNotEmpty()
    }

    val writesBeforeLockRetry = fakeStore.writeCount.get()
    fakeStore.failNextWrite.set(false)
    authSession.lockVaultSession()
    composeRule.waitForIdle()
    composeRule.onNodeWithTag("vault_discreet_alerts_card").assertDoesNotExist()
    composeRule.onNodeWithText("Retry").performClick()
    composeRule.waitForIdle()
    assertEquals(writesBeforeLockRetry, fakeStore.writeCount.get())
    assertEquals("System check", fakeStore.state.value.customLabel)
}

private class FaultInjectingDiscreetStore : DiscreetVaultNotificationPreferencesStore {
    val state = MutableStateFlow(DiscreetVaultNotificationPreferences())
    val failNextWrite = AtomicBoolean(false)
    val observeSubscriptionCount = AtomicInteger(0)
    val writeCount = AtomicInteger(0)

    override fun observePreferences(): Flow<DiscreetVaultNotificationPreferences> {
        observeSubscriptionCount.incrementAndGet()
        return state
    }

    override suspend fun getPreferences(): DiscreetVaultNotificationPreferences = state.value

    override suspend fun setEnabled(enabled: Boolean) {
        writeCount.incrementAndGet()
        if (failNextWrite.get()) {
            throw IOException("RAW_DATASTORE_ERROR")
        }
        state.value = state.value.copy(enabled = enabled)
    }

    override suspend fun setCustomLabel(label: String?) {
        writeCount.incrementAndGet()
        if (failNextWrite.get()) {
            throw IOException("RAW_DATASTORE_ERROR")
        }
        state.value = state.value.copy(customLabel = label.orEmpty())
    }
}

private class TrackingNotificationContext(
    base: Context,
) : ContextWrapper(base) {
    val notificationServiceLookupCount = AtomicInteger(0)
    val lastLookupThreadName = AtomicReference<String?>(null)
    val lastLookupOnMainThread = AtomicBoolean(true)
    val nextFailure = AtomicReference<Throwable?>(null)

    override fun getSystemService(name: String): Any? {
        if (name == NOTIFICATION_SERVICE) {
            notificationServiceLookupCount.incrementAndGet()
            lastLookupThreadName.set(Thread.currentThread().name)
            lastLookupOnMainThread.set(Looper.myLooper() == Looper.getMainLooper())
            nextFailure.getAndSet(null)?.let { throw it }
        }
        return super.getSystemService(name)
    }
}

private fun assertDiscreetDismissalRunsOnInjectedIoDispatcher(composeRule: androidx.compose.ui.test.junit4.ComposeContentTestRule) {
    val trackingContext = TrackingNotificationContext(ApplicationProvider.getApplicationContext())
    val ioDispatcher =
        Executors
            .newSingleThreadExecutor { runnable -> Thread(runnable, "test-discreet-io") }
            .asCoroutineDispatcher()
    var capturedControls: DiscreetVaultNotificationControls? = null
    try {
        composeRule.setContent {
            CompositionLocalProvider(LocalContext provides trackingContext) {
                capturedControls =
                    rememberDiscreetVaultNotificationControls(
                        discreetVaultNotificationStore = null,
                        onClearDiscreetVaultNotification = null,
                        destination = VaultSettingsDestination.PRIVATE_VAULT,
                        vaultSessionMode = VaultSessionMode.UNLOCKED_REAL,
                        ioDispatcher = ioDispatcher,
                    )
            }
        }
        composeRule.waitForIdle()
        val controls = requireNotNull(capturedControls)

        runBlocking { controls.clearNotificationAction() }
        assertEquals(1, trackingContext.notificationServiceLookupCount.get())
        assertFalse(trackingContext.lastLookupOnMainThread.get())
        assertTrue(
            trackingContext.lastLookupThreadName
                .get()
                .orEmpty()
                .startsWith("test-discreet-io"),
        )

        trackingContext.nextFailure.set(IllegalStateException("NotificationManager binder failure"))
        runBlocking { controls.clearNotificationAction() }
        assertEquals(2, trackingContext.notificationServiceLookupCount.get())
        assertFalse(trackingContext.lastLookupOnMainThread.get())

        trackingContext.nextFailure.set(CancellationException("Composition left"))
        try {
            runBlocking { controls.clearNotificationAction() }
            fail("Expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected structured concurrency cancellation propagation.
        }
    } finally {
        ioDispatcher.close()
    }
}

private fun assertDiscreetToggleDismissesAsynchronouslyWithoutBlockingFeedback() {
    val feedbackScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = FaultInjectingDiscreetStore()
    val dismissalStarted = CompletableDeferred<Unit>()
    val allowDismissalFinish = CompletableDeferred<Unit>()
    val dismissalCompleted = CompletableDeferred<Unit>()
    try {
        val feedback = VaultRouteFeedbackCoordinator(scope = feedbackScope)
        toggleDiscreetVaultNotifications(
            enabled = false,
            store = store,
            clearDiscreetNotificationAction = {
                dismissalStarted.complete(Unit)
                allowDismissalFinish.await()
                dismissalCompleted.complete(Unit)
            },
            scope = feedbackScope,
            feedback = feedback,
            enabledStatusMsg = "Enabled",
            disabledStatusMsg = "Disabled",
            unavailableErrorMsg = "Unavailable",
            saveErrorMsg = "Save failed",
            retryLabel = "Retry",
            isUnlocked = { true },
        )
        assertTrue(dismissalStarted.isCompleted)
        assertFalse(dismissalCompleted.isCompleted)
        assertEquals(
            "Disabled",
            feedback.snackbarHostState.currentSnackbarData
                ?.visuals
                ?.message,
        )
        allowDismissalFinish.complete(Unit)
        runBlocking { dismissalCompleted.await() }

        toggleDiscreetVaultNotifications(
            enabled = false,
            store = store,
            clearDiscreetNotificationAction = { throw IllegalStateException("System service error") },
            scope = feedbackScope,
            feedback = feedback,
            enabledStatusMsg = "Enabled",
            disabledStatusMsg = "Disabled",
            unavailableErrorMsg = "Unavailable",
            saveErrorMsg = "Save failed",
            retryLabel = "Retry",
            isUnlocked = { true },
        )
        assertEquals(
            "Disabled",
            feedback.snackbarHostState.currentSnackbarData
                ?.visuals
                ?.message,
        )
    } finally {
        feedbackScope.cancel()
    }
}
