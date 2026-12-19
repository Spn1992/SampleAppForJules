package com.mysmsapp.privatesms

import android.content.Intent
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.core.util.Consumer
import androidx.fragment.app.FragmentActivity
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mysmsapp.privatesms.core.common.OtpCodeExtractor
import com.mysmsapp.privatesms.core.common.SensitiveClipboardCopier
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.designsystem.theme.ThemePreferenceStore
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.MessageLabel
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthenticator
import com.mysmsapp.privatesms.core.security.awaitAutoLockDeadline
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.feature.applock.AppLockGateOverlay
import com.mysmsapp.privatesms.feature.inbox.ConversationMoveRuleScreen
import com.mysmsapp.privatesms.feature.inbox.LiveConversationViewModel
import dagger.Lazy
import dagger.hilt.android.AndroidEntryPoint
import kotlinx.coroutines.flow.MutableStateFlow
import javax.inject.Inject

/**
 * Lightweight embedded activity for Android conversation Bubbles (`android:allowEmbedded="true"`,
 * `android:resizeableActivity="true"`, `android:documentLaunchMode="always"`).
 *
 * Strictly enforces Whole-App Lock gating, inactivity timeout and background locking, and
 * `FLAG_SECURE` screen protection (during hydration, when Whole-App Lock or whole-app
 * `FLAG_SECURE` is active, or when displaying OTPs), and safely finishes if launched without
 * a valid conversation target.
 */
@AndroidEntryPoint
class BubbleConversationActivity : FragmentActivity() {
    @Inject
    lateinit var themePreferenceStore: ThemePreferenceStore

    @Inject
    lateinit var vaultAuthSessionManager: Lazy<VaultAuthSessionManager>

    @Inject
    lateinit var appSecurityPreferencesStore: Lazy<AppSecurityPreferencesStore>

    @Inject
    lateinit var vaultBiometricAuthenticator: VaultBiometricAuthenticator

    @Inject
    lateinit var backgroundInboxSorter: BackgroundInboxSorter

    private data class BubbleConversationTarget(
        val senderAddress: String,
        val threadId: Long,
    )

    private val conversationTarget = MutableStateFlow<BubbleConversationTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val initialTarget = extractBubbleTarget(intent)
        if (initialTarget == null) {
            finish()
            return
        }
        conversationTarget.value = initialTarget

        val newIntentListener =
            Consumer<Intent> { incomingIntent ->
                extractBubbleTarget(incomingIntent)?.let { updated ->
                    conversationTarget.value = updated
                }
            }
        addOnNewIntentListener(newIntentListener)

        setContent {
            BubbleConversationRoot()
        }
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        if (::vaultAuthSessionManager.isInitialized) {
            vaultAuthSessionManager.get().onAppUserInteraction()
        }
    }

    override fun onStop() {
        if (::vaultAuthSessionManager.isInitialized) {
            vaultAuthSessionManager.get().lockSession()
        }
        super.onStop()
    }

    @Composable
    private fun BubbleConversationRoot() {
        val themeState by themePreferenceStore.themeState.collectAsStateWithLifecycle()
        val target by conversationTarget.collectAsStateWithLifecycle()
        val authSessionManager = remember { vaultAuthSessionManager.get() }
        val securityPreferencesStore = remember { appSecurityPreferencesStore.get() }

        MySmsTheme(
            themePreference = themeState.themePreference,
            dynamicColor = themeState.dynamicColor,
        ) {
            BubbleConversationRootHost(
                authSessionManager = authSessionManager,
                securityPreferencesStore = securityPreferencesStore,
                biometricAuthenticator = vaultBiometricAuthenticator,
                hasTarget = target != null,
            ) { isLocked ->
                val resolvedTarget = target ?: return@BubbleConversationRootHost
                BubbleConversationContent(
                    senderAddress = resolvedTarget.senderAddress,
                    threadId = resolvedTarget.threadId,
                    isAppLocked = isLocked,
                    onClose = ::finish,
                    onCopyOtp = { otpCode ->
                        SensitiveClipboardCopier.copyOtp(
                            context = this@BubbleConversationActivity,
                            otpCode = otpCode,
                            autoClearDelaySeconds = NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                        )
                    },
                    onCopyMessage = { text ->
                        copyConversationMessageToClipboard(
                            context = this@BubbleConversationActivity,
                            label = getString(R.string.inbox_feedback_message_clipboard_label),
                            messageBody = text,
                            isOtp = OtpCodeExtractor.isOtpMessage(text),
                            otpClipboardAutoClearSeconds = NotificationActionContract.DEFAULT_CLIPBOARD_AUTO_CLEAR_SECONDS,
                        )
                    },
                    onRefreshInbox = backgroundInboxSorter::refreshInboxIfAuthorized,
                )
            }
        }
    }

    internal companion object {
        internal fun extractSenderAndThreadId(source: Intent?): Pair<String, Long>? {
            if (source == null) return null
            val sender =
                source
                    .getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER)
                    ?.trim()
                    .orEmpty()
            val threadId = source.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L)
            if (sender.isEmpty() && threadId <= 0L) return null
            return sender to threadId
        }
    }

    private fun extractBubbleTarget(source: Intent?): BubbleConversationTarget? =
        extractSenderAndThreadId(source)?.let { (sender, threadId) ->
            BubbleConversationTarget(
                senderAddress = sender,
                threadId = threadId,
            )
        }
}

@Composable
internal fun BubbleConversationRootHost(
    authSessionManager: VaultAuthSessionManager,
    securityPreferencesStore: AppSecurityPreferencesStore,
    biometricAuthenticator: VaultBiometricAuthenticator,
    hasTarget: Boolean,
    conversationContent: @Composable (isLocked: Boolean) -> Unit,
) {
    val isAuthStateHydrated by authSessionManager.isAuthStateHydrated.collectAsStateWithLifecycle()
    val isAppLockEnabled by authSessionManager.isAppLockEnabled.collectAsStateWithLifecycle()
    val hasPinStorageReadError by authSessionManager.hasPinStorageReadError.collectAsStateWithLifecycle()
    val isAppUnlocked by authSessionManager.isAppUnlocked.collectAsStateWithLifecycle()
    val inactivityTimeoutMillis by authSessionManager.inactivityTimeoutMillis.collectAsStateWithLifecycle()
    val wholeAppFlagSecureEnabled by securityPreferencesStore.wholeAppFlagSecureEnabled.collectAsStateWithLifecycle()
    val isAppLockRequired = isAppLockEnabled || hasPinStorageReadError
    val isLocked = !isAuthStateHydrated || (isAppLockRequired && !isAppUnlocked)
    val activityLifecycleOwner = LocalLifecycleOwner.current

    // Check Whole-App Lock inactivity timeout whenever the bubble resumes.
    DisposableEffect(activityLifecycleOwner, authSessionManager) {
        val observer =
            LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    authSessionManager.checkAutoLockOnTimeout()
                }
            }
        activityLifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            activityLifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    // Foreground inactivity deadline timer while Whole-App Lock is active and unlocked.
    LaunchedEffect(
        isAppLockRequired,
        isAppUnlocked,
        inactivityTimeoutMillis,
        authSessionManager,
    ) {
        if (!(isAppLockRequired && isAppUnlocked)) return@LaunchedEffect
        awaitAutoLockDeadline(
            nextDelayMillis = authSessionManager::nextAutoLockDelayMillis,
            checkAutoLockOnTimeout = authSessionManager::checkAutoLockOnTimeout,
        )
    }

    // Keep FLAG_SECURE active during hydration, whenever whole-app lock is enabled, on PIN storage
    // read error, or when optional whole-app screen capture protection is enabled. Uses separate
    // reference-counted FlagSecureScreenEffect tokens matching MainActivity so toggling one off
    // never clears FLAG_SECURE while another holder (or OTP detection) remains active.
    FlagSecureScreenEffect(enabled = !isAuthStateHydrated || isAppLockRequired)
    FlagSecureScreenEffect(enabled = wholeAppFlagSecureEnabled)

    when {
        !isAuthStateHydrated -> {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                AccessibleProgressIndicator(
                    contentDescription = stringResource(R.string.app_loading_state_message),
                )
            }
        }

        isAppLockRequired && !isAppUnlocked -> {
            AppLockGateOverlay(
                authSessionManager = authSessionManager,
                biometricAuthenticator = biometricAuthenticator,
                appName = AppBrandConfig.DEFAULT_APP_NAME,
                modifier = Modifier.fillMaxSize(),
            )
        }

        hasTarget -> {
            conversationContent(isLocked)
        }
    }
}

@Composable
@Suppress("LongParameterList")
private fun BubbleConversationContent(
    senderAddress: String,
    threadId: Long,
    isAppLocked: Boolean,
    onClose: () -> Unit,
    onCopyOtp: (String) -> Unit,
    onCopyMessage: (String) -> Unit,
    onRefreshInbox: () -> Unit,
) {
    val conversationViewModel: LiveConversationViewModel = hiltViewModel()
    val conversationState by conversationViewModel.uiState.collectAsStateWithLifecycle()

    LaunchedEffect(senderAddress, threadId) {
        conversationViewModel.bindConversation(
            senderAddress = senderAddress,
            threadId = threadId,
            allowMarkAsRead = !isAppLocked,
        )
    }

    var wasAppLocked by remember { mutableStateOf(isAppLocked) }
    LaunchedEffect(isAppLocked, senderAddress, threadId) {
        if (wasAppLocked && !isAppLocked) {
            conversationViewModel.markBoundThreadAsRead()
        }
        wasAppLocked = isAppLocked
    }

    val hasOtpInConversation =
        remember(conversationState.messages) {
            conversationState.messages.any { item ->
                MessageLabel.OTP in item.decision.labels ||
                    OtpCodeExtractor.isOtpMessage(item.sms.body)
            }
        }
    FlagSecureScreenEffect(enabled = hasOtpInConversation)

    ConversationMoveRuleScreen(
        state = conversationState,
        onBackClick = onClose,
        onSelectMessage = conversationViewModel::openMessageActions,
        onLongPressMessage = conversationViewModel::openMessageActionBar,
        onToggleStarMessage = conversationViewModel::toggleStarMessage,
        onMoveSelectedMessage = conversationViewModel::openMoveRuleForSelectedMessage,
        onSelectDestination = conversationViewModel::selectDestination,
        onSelectScope = conversationViewModel::selectScope,
        onApplyScopedMove = {
            conversationViewModel.applyScopedMove(onRefreshInbox)
        },
        onJustThisMessageClick = {
            conversationViewModel.applyJustThisMessageMove(onRefreshInbox)
        },
        onOpenWhyIsThisHere = conversationViewModel::openWhyIsThisHere,
        onEditRuleFromWhySheet = conversationViewModel::openEditRuleSheet,
        onDeleteActiveRule = { ruleId ->
            conversationViewModel.removeRule(ruleId, onRefreshInbox)
        },
        onDismissSheet = conversationViewModel::dismissSheet,
        onLoadOlderMessages = conversationViewModel::loadOlderMessages,
        onReplyDraftChanged = conversationViewModel::onReplyDraftChanged,
        onSendReply = conversationViewModel::onSendReply,
        onRetryFailedMessage = conversationViewModel::onRetryFailedMessage,
        onRetryMmsDownload = conversationViewModel::onRetryMmsDownload,
        onCopyOtp = onCopyOtp,
        onCopyMessage = onCopyMessage,
    )
}
