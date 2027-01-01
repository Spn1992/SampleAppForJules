package com.mysmsapp.privatesms

import android.content.Context
import android.provider.Settings
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import com.mysmsapp.privatesms.feature.applock.ApplockDestination
import kotlin.math.roundToInt

internal const val NAV_TRANSITION_ENTER_DURATION_MS = 250
internal const val NAV_TRANSITION_EXIT_DURATION_MS = 220
internal const val NAV_TRANSITION_ONBOARDING_FADE_DURATION_MS = 160
internal const val NAV_SHARED_AXIS_SLIDE_FRACTION = 0.12f
internal const val NAV_MODAL_SLIDE_FRACTION = 0.18f

/**
 * Returns `true` when system animations are disabled (reduced-motion / zero animator or
 * transition scale) so navigation falls back to instant transitions without directional slide.
 */
internal fun isReducedMotionEnabled(context: Context): Boolean {
    val resolver = context.contentResolver
    val animatorScale =
        runCatching {
            Settings.Global.getFloat(resolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        }.getOrDefault(1f)
    val transitionScale =
        runCatching {
            Settings.Global.getFloat(resolver, Settings.Global.TRANSITION_ANIMATION_SCALE, 1f)
        }.getOrDefault(1f)
    return animatorScale <= 0f || transitionScale <= 0f
}

@Composable
internal fun rememberReducedMotionEnabled(): Boolean {
    val context = LocalContext.current
    return remember(context) { isReducedMotionEnabled(context) }
}

internal data class NavTransitionSpecs(
    val enter: EnterTransition,
    val exit: ExitTransition,
    val popEnter: EnterTransition,
    val popExit: ExitTransition,
)

internal data class SecuritySessionSnapshot(
    val isAppLocked: Boolean,
    val isVaultUnlocked: Boolean,
    val isDecoyMode: Boolean,
)

/**
 * Reusable Material 3 directional navigation transition specs for `:app`'s root `NavHost`.
 *
 * - Default drill-down routes use a crisp horizontal shared-axis slide + fade (250ms enter,
 *   220ms exit, symmetrical pop).
 * - Modal routes (`ComposeDestination`) use a short vertical modal slide + fade.
 * - Onboarding uses a fast non-directional fade.
 * - Security-sensitive routes (`ApplockDestination`, `AppRoutes.VaultAndRecycleBin`) use
 *   instant non-leaking transitions (`EnterTransition.None` / `ExitTransition.None`) on both
 *   sides of the transition so vault/lock content never animates over an unlocked background.
 * - Reduced-motion settings disable directional slides and use instant transitions.
 */
internal object AppNavigationTransitions {
    private val instantSpecs =
        NavTransitionSpecs(
            enter = EnterTransition.None,
            exit = ExitTransition.None,
            popEnter = EnterTransition.None,
            popExit = ExitTransition.None,
        )

    private fun NavDestination?.isSecuritySensitiveRoute(): Boolean =
        this != null &&
            (
                hasRoute<ApplockDestination>() ||
                    hasRoute<AppRoutes.VaultAndRecycleBin>()
            )

    private fun AnimatedContentTransitionScope<NavBackStackEntry>.involvesSecurityRoute(): Boolean =
        initialState.destination.isSecuritySensitiveRoute() ||
            targetState.destination.isSecuritySensitiveRoute()

    fun defaultSpecs(reducedMotion: Boolean): NavTransitionSpecs =
        if (reducedMotion) {
            instantSpecs
        } else {
            val enterTween = tween<IntOffset>(NAV_TRANSITION_ENTER_DURATION_MS, easing = FastOutSlowInEasing)
            val exitTween = tween<IntOffset>(NAV_TRANSITION_EXIT_DURATION_MS, easing = FastOutSlowInEasing)
            val fadeInTween = tween<Float>(NAV_TRANSITION_ENTER_DURATION_MS, easing = FastOutSlowInEasing)
            val fadeOutTween = tween<Float>(NAV_TRANSITION_EXIT_DURATION_MS, easing = FastOutSlowInEasing)
            NavTransitionSpecs(
                enter =
                    slideInHorizontally(
                        animationSpec = enterTween,
                        initialOffsetX = { fullWidth -> (fullWidth * NAV_SHARED_AXIS_SLIDE_FRACTION).roundToInt() },
                    ) + fadeIn(animationSpec = fadeInTween),
                exit =
                    slideOutHorizontally(
                        animationSpec = exitTween,
                        targetOffsetX = { fullWidth -> -(fullWidth * NAV_SHARED_AXIS_SLIDE_FRACTION).roundToInt() },
                    ) + fadeOut(animationSpec = fadeOutTween),
                popEnter =
                    slideInHorizontally(
                        animationSpec = enterTween,
                        initialOffsetX = { fullWidth -> -(fullWidth * NAV_SHARED_AXIS_SLIDE_FRACTION).roundToInt() },
                    ) + fadeIn(animationSpec = fadeInTween),
                popExit =
                    slideOutHorizontally(
                        animationSpec = exitTween,
                        targetOffsetX = { fullWidth -> (fullWidth * NAV_SHARED_AXIS_SLIDE_FRACTION).roundToInt() },
                    ) + fadeOut(animationSpec = fadeOutTween),
            )
        }

    fun defaultSpecs(
        scope: AnimatedContentTransitionScope<NavBackStackEntry>,
        reducedMotion: Boolean,
    ): NavTransitionSpecs =
        if (scope.involvesSecurityRoute()) {
            instantSpecs
        } else {
            defaultSpecs(reducedMotion)
        }

    fun modalSpecs(reducedMotion: Boolean): NavTransitionSpecs =
        if (reducedMotion) {
            instantSpecs
        } else {
            val enterTween = tween<IntOffset>(NAV_TRANSITION_ENTER_DURATION_MS, easing = FastOutSlowInEasing)
            val exitTween = tween<IntOffset>(NAV_TRANSITION_EXIT_DURATION_MS, easing = FastOutSlowInEasing)
            val fadeInTween = tween<Float>(NAV_TRANSITION_ENTER_DURATION_MS, easing = FastOutSlowInEasing)
            val fadeOutTween = tween<Float>(NAV_TRANSITION_EXIT_DURATION_MS, easing = FastOutSlowInEasing)
            NavTransitionSpecs(
                enter =
                    slideInVertically(
                        animationSpec = enterTween,
                        initialOffsetY = { fullHeight -> (fullHeight * NAV_MODAL_SLIDE_FRACTION).roundToInt() },
                    ) + fadeIn(animationSpec = fadeInTween),
                exit = fadeOut(animationSpec = fadeOutTween),
                popEnter = fadeIn(animationSpec = fadeInTween),
                popExit =
                    slideOutVertically(
                        animationSpec = exitTween,
                        targetOffsetY = { fullHeight -> (fullHeight * NAV_MODAL_SLIDE_FRACTION).roundToInt() },
                    ) + fadeOut(animationSpec = fadeOutTween),
            )
        }

    fun onboardingSpecs(reducedMotion: Boolean): NavTransitionSpecs =
        if (reducedMotion) {
            instantSpecs
        } else {
            val fadeTween = tween<Float>(NAV_TRANSITION_ONBOARDING_FADE_DURATION_MS, easing = FastOutSlowInEasing)
            NavTransitionSpecs(
                enter = fadeIn(animationSpec = fadeTween),
                exit = fadeOut(animationSpec = fadeTween),
                popEnter = fadeIn(animationSpec = fadeTween),
                popExit = fadeOut(animationSpec = fadeTween),
            )
        }

    fun securitySpecs(): NavTransitionSpecs = instantSpecs
}

/**
 * Pure helper determining whether inbox filters and offline search queries should reset
 * across a security boundary transition (entering App Lock, locking Private Vault, or
 * entering Decoy mode).
 */
internal fun shouldResetInboxFiltersForSecurityTransition(
    previous: SecuritySessionSnapshot,
    current: SecuritySessionSnapshot,
): Boolean {
    val enteredAppLock = !previous.isAppLocked && current.isAppLocked
    val vaultJustLocked = previous.isVaultUnlocked && !current.isVaultUnlocked
    val enteredDecoyMode = !previous.isDecoyMode && current.isDecoyMode
    return enteredAppLock || vaultJustLocked || enteredDecoyMode
}
