package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import android.view.inputmethod.EditorInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InterceptPlatformTextInput
import androidx.compose.ui.platform.PlatformTextInputInterceptor
import androidx.compose.ui.platform.PlatformTextInputMethodRequest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.input.ImeAction
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.EvaluatedSmsMessage
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.ClassificationDecision
import com.mysmsapp.privatesms.core.model.IncomingSms
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.model.SenderKind
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.model.TraiHeaderInfo
import com.mysmsapp.privatesms.core.model.TraiSuffix
import com.mysmsapp.privatesms.core.model.WhyIsThisHereInfo
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.FlagSecureWindowController
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.VaultBiometricAvailability
import com.mysmsapp.privatesms.core.security.VaultBiometricPromptRequest
import com.mysmsapp.privatesms.feature.applock.AppLockTestTags
import kotlinx.coroutines.awaitCancellation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class AppSecurityHostsTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun `AppLockSecurityGateHost invokes onResumeTimeoutCheck on ON_RESUME`() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        val lifecycleOwner = TestLifecycleOwner(initialState = Lifecycle.State.STARTED)
        var extraResumeChecks = 0

        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    AppLockSecurityGateHost(
                        authSessionManager = authSession,
                        securityPreferencesStore = securityStore,
                        biometricAuthenticator = fakeBiometricAuthenticator(),
                        appName = "PrivateSMS",
                        presentation = AppLockGatePresentation.OVERLAY,
                        onResumeTimeoutCheck = { extraResumeChecks += 1 },
                    ) {
                        Text(
                            text = "Host Content",
                            modifier = Modifier.testTag(HOST_CONTENT_TAG),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()
        assertEquals(0, extraResumeChecks)

        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(1, extraResumeChecks)

        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()
        assertEquals(2, extraResumeChecks)
    }

    @Test
    fun `AppLockSecurityGateHost keeps foreground auto-lock timer active when extraTimerActive is true`() {
        var nowMillis = 20_000L
        val timeoutMillis = 500L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = timeoutMillis,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                setAppLockEnabled(false)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        assertTrue(authSession.isUnlocked.value)
        assertFalse(authSession.isAppLockEnabled.value)

        composeRule.setContent {
            MySmsTheme {
                val isVaultUnlocked by authSession.isUnlocked.collectAsStateWithLifecycle()
                AppLockSecurityGateHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    appName = "PrivateSMS",
                    presentation = AppLockGatePresentation.OVERLAY,
                    extraTimerActive = isVaultUnlocked,
                ) {
                    Text(
                        text = "Vault Active",
                        modifier = Modifier.testTag(HOST_CONTENT_TAG),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(authSession.isUnlocked.value)

        nowMillis += timeoutMillis
        composeRule.mainClock.advanceTimeBy(timeoutMillis + 50L)
        composeRule.waitForIdle()

        assertFalse(
            "Foreground auto-lock timer must lock Vault session when extraTimerActive is true",
            authSession.isUnlocked.value,
        )
    }

    @Test
    fun `AppLockSecurityGateHost locks unlocked Finance session after 5-minute virtual timeout without Passbook`() {
        var nowMillis = 500_000_000L
        val timeoutMillis = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        val vaultAuth =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = timeoutMillis * 2,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
            }
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = timeoutMillis,
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        assertTrue(financeAuth.isFinanceUnlocked.value)
        assertTrue(vaultAuth.isUnlocked.value)

        composeRule.setContent {
            MySmsTheme {
                AppLockSecurityGateHost(
                    authSessionManager = vaultAuth,
                    financeAuthSessionManager = financeAuth,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    appName = "PrivateSMS",
                    presentation = AppLockGatePresentation.OVERLAY,
                ) {
                    Text(
                        text = "Reminders Surface",
                        modifier = Modifier.testTag(HOST_CONTENT_TAG),
                    )
                }
            }
        }
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)

        // Just before 5 minutes, Finance session remains unlocked.
        nowMillis += timeoutMillis - 1L
        composeRule.mainClock.advanceTimeBy(timeoutMillis - 1L)
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)

        // Crossing the 5-minute deadline locks Finance session without composing FinancePassbookSection.
        nowMillis += 2L
        composeRule.mainClock.advanceTimeBy(2L)
        composeRule.waitUntil(timeoutMillis = 5_000L) { !financeAuth.isFinanceUnlocked.value }

        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertTrue(financeAuth.isCurrentlyLocked())
        assertTrue("Finance timeout must remain isolated from Vault session", vaultAuth.isUnlocked.value)
    }

    @Test
    fun `AppLockSecurityGateHost checks Finance timeout on ON_RESUME`() {
        var nowMillis = 700_000_000L
        val timeoutMillis = FinanceAuthSessionManager.DEFAULT_INACTIVITY_TIMEOUT_MILLIS
        val vaultAuth = VaultAuthSessionManager(clockMillis = { nowMillis }, pbkdf2Iterations = 10_000)
        val financeAuth =
            FinanceAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = timeoutMillis,
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = true)
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        val lifecycleOwner = TestLifecycleOwner(initialState = Lifecycle.State.STARTED)

        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            MySmsTheme {
                CompositionLocalProvider(LocalLifecycleOwner provides lifecycleOwner) {
                    AppLockSecurityGateHost(
                        authSessionManager = vaultAuth,
                        financeAuthSessionManager = financeAuth,
                        securityPreferencesStore = securityStore,
                        biometricAuthenticator = fakeBiometricAuthenticator(),
                        appName = "PrivateSMS",
                        presentation = AppLockGatePresentation.OVERLAY,
                    ) {
                        Text(
                            text = "Settings Surface",
                            modifier = Modifier.testTag(HOST_CONTENT_TAG),
                        )
                    }
                }
            }
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertTrue(financeAuth.isFinanceUnlocked.value)

        nowMillis += timeoutMillis + 1L
        composeRule.runOnIdle {
            lifecycleOwner.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }
        composeRule.waitForIdle()

        assertFalse(financeAuth.isFinanceUnlocked.value)
        assertTrue(financeAuth.isCurrentlyLocked())
    }

    @Test
    fun `AppLockSecurityGateHost supports OVERLAY versus REPLACE gating presentation modes`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
                lockSession()
            }
        val securityStore = InMemoryAppSecurityPreferencesStore(initialWholeAppFlagSecureEnabled = false)
        var presentation by mutableStateOf(AppLockGatePresentation.OVERLAY)
        var overlayContentComposed = false
        var replaceContentComposed = false

        composeRule.setContent {
            MySmsTheme {
                AppLockSecurityGateHost(
                    authSessionManager = authSession,
                    securityPreferencesStore = securityStore,
                    biometricAuthenticator = fakeBiometricAuthenticator(),
                    appName = "PrivateSMS",
                    presentation = presentation,
                ) { securityState ->
                    if (presentation == AppLockGatePresentation.OVERLAY) {
                        overlayContentComposed = true
                    } else {
                        replaceContentComposed = true
                    }
                    Text(
                        text = "Locked=${securityState.isAppLocked}",
                        modifier = Modifier.testTag(HOST_CONTENT_TAG),
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // OVERLAY mode composes underlying content (hidden from accessibility) behind AppLockGateOverlay.
        assertTrue(overlayContentComposed)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()

        // REPLACE mode omits content completely while locked.
        presentation = AppLockGatePresentation.REPLACE
        composeRule.waitForIdle()
        assertFalse(replaceContentComposed)
        composeRule.onNodeWithTag(AppLockTestTags.GATE_OVERLAY).assertIsDisplayed()
        assertEquals(0, composeRule.onAllNodesWithTag(HOST_CONTENT_TAG).fetchSemanticsNodes().size)

        // Unlocking composes content in REPLACE mode.
        authSession.unlockAppWithBiometricSuccess()
        composeRule.waitForIdle()
        assertTrue(replaceContentComposed)
        composeRule.onNodeWithTag(HOST_CONTENT_TAG).assertIsDisplayed()
    }

    @Test
    fun `ConversationSecurityBindingEffect defers mark-as-read until unlock and toggles OTP FLAG_SECURE`() {
        var isAppLocked by mutableStateOf(true)
        var messages by mutableStateOf(listOf(sampleMessage(id = "sms:1", body = "Hello friend", labels = emptySet())))
        val bindCalls = mutableListOf<Triple<String, Long, Boolean>>()
        var markReadCount = 0

        composeRule.setContent {
            MySmsTheme {
                ConversationSecurityBindingEffect(
                    senderAddress = "AX-HDFCBK",
                    threadId = 88L,
                    isAppLocked = isAppLocked,
                    messages = messages,
                    highlightedMessageId = "sms:1",
                    onBindConversation = { sender, threadId, _, allowMarkAsRead ->
                        bindCalls += Triple(sender, threadId, allowMarkAsRead)
                    },
                    onMarkBoundThreadAsRead = {
                        markReadCount += 1
                    },
                )
            }
        }
        composeRule.waitForIdle()

        val window = composeRule.activity.window
        assertEquals(listOf(Triple("AX-HDFCBK", 88L, false)), bindCalls)
        assertEquals(0, markReadCount)
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))

        // Transitioning from locked to unlocked calls markBoundThreadAsRead once.
        isAppLocked = false
        composeRule.waitForIdle()
        assertEquals(1, markReadCount)

        // Adding an OTP message enables FLAG_SECURE; removing it clears FLAG_SECURE.
        messages = listOf(sampleMessage(id = "sms:2", body = "Your OTP is 482910", labels = setOf(MessageLabel.OTP)))
        composeRule.waitForIdle()
        assertTrue(FlagSecureWindowController.isFlagSecureActive(window))

        messages = listOf(sampleMessage(id = "sms:1", body = "Hello friend", labels = emptySet()))
        composeRule.waitForIdle()
        assertFalse(FlagSecureWindowController.isFlagSecureActive(window))
    }

    @OptIn(ExperimentalComposeUiApi::class)
    @Test
    fun `AppLockSecurityGateHost sets IME_FLAG_NO_PERSONALIZED_LEARNING only when incognito keyboard is enabled and preserves draft`() {
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val securityStore =
            InMemoryAppSecurityPreferencesStore(
                initialWholeAppFlagSecureEnabled = false,
                initialIncognitoKeyboardEnabled = false,
            )
        var draftText by mutableStateOf("")
        val capturedRequests = mutableListOf<PlatformTextInputMethodRequest>()

        composeRule.setContent {
            MySmsTheme {
                InterceptPlatformTextInput(
                    interceptor =
                        PlatformTextInputInterceptor { request, _ ->
                            capturedRequests += request
                            awaitCancellation()
                        },
                ) {
                    AppLockSecurityGateHost(
                        authSessionManager = authSession,
                        securityPreferencesStore = securityStore,
                        biometricAuthenticator = fakeBiometricAuthenticator(),
                        appName = "PrivateSMS",
                        presentation = AppLockGatePresentation.OVERLAY,
                    ) {
                        PrivateSmsLabeledTextField(
                            value = draftText,
                            onValueChange = { draftText = it },
                            label = "Draft",
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            modifier = Modifier.testTag(TEST_INPUT_TAG),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        // Focus text input and type draft text while incognito keyboard is disabled.
        composeRule.onNodeWithTag(TEST_INPUT_TAG).performClick()
        composeRule.onNodeWithTag(TEST_INPUT_TAG).performTextInput("Private draft")
        composeRule.waitForIdle()

        assertTrue("Expected text input session request to be intercepted", capturedRequests.isNotEmpty())
        val initialRequest = capturedRequests.last()
        assertIncognitoImeOptions(initialRequest, expectedIncognito = false)

        // Toggle incognito keyboard ON while text input is active: draft stays intact and session does not restart.
        val requestCountBeforeToggle = capturedRequests.size
        securityStore.setIncognitoKeyboardEnabled(true)
        composeRule.waitForIdle()
        assertEquals("Private draft", draftText)
        assertEquals(requestCountBeforeToggle, capturedRequests.size)
        assertIncognitoImeOptions(initialRequest, expectedIncognito = true)

        // Toggle incognito keyboard OFF again: flag is omitted on subsequent createInputConnection.
        securityStore.setIncognitoKeyboardEnabled(false)
        composeRule.waitForIdle()
        assertIncognitoImeOptions(initialRequest, expectedIncognito = false)
        assertEquals("Private draft", draftText)
    }

    private fun assertIncognitoImeOptions(
        request: PlatformTextInputMethodRequest,
        expectedIncognito: Boolean,
    ) {
        val attributes = EditorInfo()
        request.createInputConnection(attributes)
        val expectedFlag = if (expectedIncognito) EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING else 0
        assertEquals(
            expectedFlag,
            attributes.imeOptions and EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING,
        )
        assertEquals(
            EditorInfo.IME_ACTION_SEARCH,
            attributes.imeOptions and EditorInfo.IME_MASK_ACTION,
        )
    }

    private fun sampleMessage(
        id: String,
        body: String,
        labels: Set<MessageLabel>,
    ): EvaluatedSmsMessage =
        EvaluatedSmsMessage(
            sms =
                IncomingSms(
                    messageId = id,
                    sender = "AX-HDFCBK",
                    body = body,
                    timestampEpochMs = 1_770_000_000_000L,
                ),
            decision =
                ClassificationDecision(
                    messageId = id,
                    category = SmsCategory.TRANSACTIONS,
                    labels = labels,
                    transactionScore = 1.0,
                    promotionScore = 0.0,
                    confidence = 1.0,
                    traiHeader =
                        TraiHeaderInfo(
                            rawSender = "AX-HDFCBK",
                            normalizedSender = "HDFCBK",
                            suffix = TraiSuffix.S,
                            senderKind = SenderKind.DLT_HEADER,
                        ),
                    normalizedTemplateHash = "tpl-$id",
                    winningRuleId = "rule-test",
                    rulePackVersion = "1.0",
                    whyIsThisHere =
                        WhyIsThisHereInfo(
                            traiSuffix = TraiSuffix.S,
                            traiSignalSummary = "Service sender",
                            traiPriorWeight = 0.5,
                            winningRuleId = "rule-test",
                            winningSignalSummary = "Test rule",
                            compactCardSummary = "Test",
                            passbookNote = "",
                        ),
                ),
            financialTransaction = null,
        )

    private fun fakeBiometricAuthenticator(): VaultBiometricAuthenticator =
        object : VaultBiometricAuthenticator {
            override fun checkAvailability(
                context: Context,
                allowDeviceCredentialFallback: Boolean,
            ): VaultBiometricAvailability = VaultBiometricAvailability.AVAILABLE

            override fun authenticate(
                activity: Activity,
                request: VaultBiometricPromptRequest,
                onResult: (VaultBiometricAuthResult) -> Unit,
            ) {
                onResult(VaultBiometricAuthResult.Succeeded)
            }
        }

    private class TestLifecycleOwner(
        initialState: Lifecycle.State,
    ) : LifecycleOwner {
        private val registry =
            LifecycleRegistry(this).apply {
                currentState = initialState
            }

        override val lifecycle: Lifecycle
            get() = registry

        fun handleLifecycleEvent(event: Lifecycle.Event) {
            registry.handleLifecycleEvent(event)
        }
    }

    companion object {
        private const val HOST_CONTENT_TAG = "app_security_host_test_content"
        private const val TEST_INPUT_TAG = "app_security_host_test_input"
    }
}
