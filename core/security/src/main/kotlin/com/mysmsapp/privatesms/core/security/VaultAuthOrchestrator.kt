package com.mysmsapp.privatesms.core.security

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.CoroutineContext
import kotlin.math.ceil

/**
 * Unwraps a [Context] chain to locate the hosting [Activity], returning `null` for non-Activity
 * contexts such as Application or Service contexts.
 */
tailrec fun Context.findHostActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext.findHostActivity()
        else -> null
    }

/**
 * UI-agnostic Compose state holder that centralizes Vault biometric prompt dispatch,
 * progressive lockout countdown state, and busy-guarded `Dispatchers.Default` PIN
 * verification/configuration coroutines with guaranteed [SecretMemory.zeroize] cleanup.
 */
@Stable
@Suppress("LongParameterList")
class VaultAuthOrchestrator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val authSessionManager: VaultAuthSessionManager,
    private val biometricAuthenticator: VaultBiometricAuthenticator,
    private val clockMillis: () -> Long = { System.currentTimeMillis() },
    private val mainDispatcher: CoroutineContext = Dispatchers.Main.immediate,
    private val computationDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val explicitActivity: Activity? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    var remainingThrottleSeconds by mutableLongStateOf(0L)
        private set

    var isBusy by mutableStateOf(false)
        private set

    var biometricAvailability by mutableStateOf<VaultBiometricAvailability?>(null)
        private set

    val isCachedBiometricAvailable: Boolean
        get() = biometricAvailability == VaultBiometricAvailability.AVAILABLE

    suspend fun refreshBiometricAvailability(allowDeviceCredentialFallback: Boolean = true): VaultBiometricAvailability {
        val resolved =
            withContext(ioDispatcher) {
                biometricAuthenticator.checkAvailability(
                    context = context,
                    allowDeviceCredentialFallback = allowDeviceCredentialFallback,
                )
            }
        biometricAvailability = resolved
        return resolved
    }

    fun isBiometricAvailable(allowDeviceCredentialFallback: Boolean = true): Boolean =
        biometricAuthenticator.checkAvailability(
            context = context,
            allowDeviceCredentialFallback = allowDeviceCredentialFallback,
        ) == VaultBiometricAvailability.AVAILABLE

    fun refreshThrottleSeconds(): Long {
        val remainingMs = authSessionManager.remainingThrottleMillis(clockMillis())
        remainingThrottleSeconds = computeThrottleSeconds(remainingMs)
        return remainingMs
    }

    fun resolveHostActivity(overrideActivity: Activity? = null): Activity? =
        overrideActivity ?: explicitActivity ?: context.findHostActivity()

    fun authenticateWithBiometrics(
        request: VaultBiometricPromptRequest,
        overrideActivity: Activity? = null,
        onActivityUnavailable: () -> Unit,
        onResult: (VaultBiometricAuthResult) -> Unit,
    ) {
        val activity = resolveHostActivity(overrideActivity)
        if (activity == null) {
            onActivityUnavailable()
            return
        }
        biometricAuthenticator.authenticate(
            activity = activity,
            request = request,
            onResult = onResult,
        )
    }

    fun submitPin(
        pin: CharArray,
        verify: (CharArray) -> Boolean,
        onSuccess: () -> Unit,
        onFailure: () -> Unit,
    ) {
        if (isBusy) {
            SecretMemory.zeroize(pin)
            return
        }
        isBusy = true
        scope.launch(mainDispatcher) {
            try {
                val matched =
                    withContext(computationDispatcher) {
                        verify(pin)
                    }
                if (matched) {
                    onSuccess()
                } else {
                    refreshThrottleSeconds()
                    onFailure()
                }
            } finally {
                SecretMemory.zeroize(pin)
                isBusy = false
            }
        }
    }

    fun configurePin(
        pin: CharArray,
        hasExistingProtectedVaultItems: Boolean = false,
        canConfigure: Boolean = true,
        onSuccess: () -> Unit,
        onFailure: (Throwable) -> Unit,
    ) {
        if (isBusy || !canConfigure) {
            SecretMemory.zeroize(pin)
            return
        }
        isBusy = true
        scope.launch(mainDispatcher) {
            try {
                val result =
                    withContext(computationDispatcher) {
                        runCatching {
                            authSessionManager.configureVaultPin(
                                pin = pin,
                                hasExistingProtectedVaultItems = hasExistingProtectedVaultItems,
                            )
                        }
                    }
                result.fold(
                    onSuccess = { onSuccess() },
                    onFailure = { error -> onFailure(error) },
                )
            } finally {
                SecretMemory.zeroize(pin)
                isBusy = false
            }
        }
    }

    companion object {
        const val THROTTLE_POLL_INTERVAL_MILLIS: Long = 250L

        internal fun computeThrottleSeconds(remainingMs: Long): Long =
            if (remainingMs > 0L) {
                ceil(remainingMs / 1000.0).toLong()
            } else {
                0L
            }
    }
}

/**
 * Queries [VaultBiometricAuthenticator.checkAvailability] off the main thread on [ioDispatcher],
 * caching the nullable [VaultBiometricAvailability] result across recompositions and refreshing
 * on initial composition and each subsequent [Lifecycle.Event.ON_RESUME].
 */
@Composable
fun rememberBiometricAvailability(
    biometricAuthenticator: VaultBiometricAuthenticator,
    allowDeviceCredentialFallback: Boolean = true,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): State<VaultBiometricAvailability?> {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val availabilityState =
        remember(context, biometricAuthenticator, allowDeviceCredentialFallback) {
            mutableStateOf<VaultBiometricAvailability?>(null)
        }
    var resumeTrigger by remember(lifecycleOwner) { mutableIntStateOf(0) }

    DisposableEffect(lifecycleOwner) {
        var isObserving = false
        val observer =
            LifecycleEventObserver { _, event ->
                if (isObserving && event == Lifecycle.Event.ON_RESUME) {
                    resumeTrigger += 1
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        isObserving = true
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(
        context,
        biometricAuthenticator,
        allowDeviceCredentialFallback,
        ioDispatcher,
        resumeTrigger,
    ) {
        availabilityState.value =
            withContext(ioDispatcher) {
                biometricAuthenticator.checkAvailability(
                    context = context,
                    allowDeviceCredentialFallback = allowDeviceCredentialFallback,
                )
            }
    }

    return availabilityState
}

/**
 * Remembers a [VaultAuthOrchestrator] bound to [authSessionManager] and [biometricAuthenticator],
 * running the 250ms throttle countdown loop automatically whenever lockout state changes and
 * refreshing cached biometric availability off the main thread on initial composition and resume.
 */
@Composable
fun rememberVaultAuthOrchestrator(
    authSessionManager: VaultAuthSessionManager,
    biometricAuthenticator: VaultBiometricAuthenticator,
    clockMillis: () -> Long = { System.currentTimeMillis() },
    mainDispatcher: CoroutineContext = Dispatchers.Main.immediate,
    explicitActivity: Activity? = null,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
): VaultAuthOrchestrator {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val orchestrator =
        remember(
            context,
            scope,
            authSessionManager,
            biometricAuthenticator,
            mainDispatcher,
            explicitActivity,
            ioDispatcher,
        ) {
            VaultAuthOrchestrator(
                context = context,
                scope = scope,
                authSessionManager = authSessionManager,
                biometricAuthenticator = biometricAuthenticator,
                clockMillis = clockMillis,
                mainDispatcher = mainDispatcher,
                explicitActivity = explicitActivity,
                ioDispatcher = ioDispatcher,
            )
        }

    val throttledUntilMillis by authSessionManager.throttledUntilMillis.collectAsStateWithLifecycle()
    LaunchedEffect(throttledUntilMillis, orchestrator) {
        while (orchestrator.refreshThrottleSeconds() > 0L) {
            delay(VaultAuthOrchestrator.THROTTLE_POLL_INTERVAL_MILLIS)
        }
    }

    var resumeTrigger by remember(lifecycleOwner) { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        var isObserving = false
        val observer =
            LifecycleEventObserver { _, event ->
                if (isObserving && event == Lifecycle.Event.ON_RESUME) {
                    resumeTrigger += 1
                }
            }
        lifecycleOwner.lifecycle.addObserver(observer)
        isObserving = true
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(orchestrator, resumeTrigger) {
        orchestrator.refreshBiometricAvailability()
    }

    return orchestrator
}
