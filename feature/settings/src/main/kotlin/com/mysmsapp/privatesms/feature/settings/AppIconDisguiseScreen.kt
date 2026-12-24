package com.mysmsapp.privatesms.feature.settings

import android.content.res.Resources
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.core.designsystem.component.LauncherIconPreview
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/**
 * Typed outcome returned by the launcher alias switch callback so UI surfaces can display
 * confirmation feedback or actionable error recovery without assuming success.
 */
sealed interface LauncherIconSwitchResult {
    data class Success(
        val preset: LauncherIconPreset,
    ) : LauncherIconSwitchResult

    data class Failure(
        val preset: LauncherIconPreset,
        val cause: Throwable? = null,
    ) : LauncherIconSwitchResult
}

object AppIconDisguiseTestTags {
    const val SCREEN = "app_icon_disguise_screen"
    const val BACK_BUTTON = "app_icon_disguise_back_button"
    const val CURRENT_ICON_CARD = "app_icon_disguise_current_icon_card"
    const val SELECTOR_CARD = "app_icon_disguise_selector_card"
    const val ERROR_BANNER = "app_icon_disguise_error_banner"
    const val ERROR_RETRY_BUTTON = "app_icon_disguise_error_retry_button"
    const val APPLYING_BANNER = "app_icon_disguise_applying_banner"
    const val SNACKBAR_HOST = "app_icon_disguise_snackbar_host"
}

@Composable
fun AppIconDisguiseRoute(
    selectedPreset: LauncherIconPreset,
    onBackClick: () -> Unit,
    onSelectPreset: suspend (LauncherIconPreset) -> LauncherIconSwitchResult,
    modifier: Modifier = Modifier,
) {
    AppIconDisguiseScreen(
        selectedPreset = selectedPreset,
        onBackClick = onBackClick,
        onSelectPreset = onSelectPreset,
        modifier = modifier,
    )
}

@Composable
fun AppIconDisguiseScreen(
    selectedPreset: LauncherIconPreset,
    onBackClick: () -> Unit,
    onSelectPreset: suspend (LauncherIconPreset) -> LauncherIconSwitchResult,
    modifier: Modifier = Modifier,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    var pendingPreset by remember { mutableStateOf<LauncherIconPreset?>(null) }
    var failedPreset by remember { mutableStateOf<LauncherIconPreset?>(null) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var isApplying by remember { mutableStateOf(false) }

    fun applyPreset(target: LauncherIconPreset) {
        if (isApplying) return
        isApplying = true
        failedPreset = null
        errorMessage = null
        scope.launch {
            val result =
                try {
                    onSelectPreset(target)
                } finally {
                    isApplying = false
                }
            when (result) {
                is LauncherIconSwitchResult.Success -> {
                    val presetLabel = resolveLauncherIconPresetLabel(resources, result.preset)
                    snackbarHostState.currentSnackbarData?.dismiss()
                    snackbarHostState.showSnackbar(
                        message =
                            resources.getString(
                                R.string.app_icon_disguise_status_switched_format,
                                presetLabel,
                            ),
                        duration = SnackbarDuration.Short,
                    )
                }

                is LauncherIconSwitchResult.Failure -> {
                    val presetLabel = resolveLauncherIconPresetLabel(resources, result.preset)
                    failedPreset = result.preset
                    errorMessage =
                        resources.getString(
                            R.string.app_icon_disguise_error_switch_failed_format,
                            presetLabel,
                        )
                }
            }
        }
    }

    Scaffold(
        modifier = modifier.fillMaxSize().testTag(AppIconDisguiseTestTags.SCREEN),
        containerColor = MaterialTheme.colorScheme.surface,
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier =
                    Modifier
                        .testTag(AppIconDisguiseTestTags.SNACKBAR_HOST)
                        .semantics { liveRegion = LiveRegionMode.Polite },
            )
        },
        topBar = {
            AppIconDisguiseTopBar(onBackClick = onBackClick)
        },
    ) { innerPadding ->
        val snackbarClearance = if (snackbarHostState.currentSnackbarData != null) 88.dp else 0.dp
        LazyColumn(
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(bottom = snackbarClearance),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            if (isApplying) {
                item(key = "app_icon_disguise_applying") {
                    AccessibleStatusBanner(
                        message = stringResource(R.string.app_icon_disguise_applying_status),
                        severity = AccessibleStatusBannerSeverity.Progress,
                        modifier = Modifier.testTag(AppIconDisguiseTestTags.APPLYING_BANNER),
                    )
                }
            }

            val currentError = errorMessage
            val retryTarget = failedPreset
            if (currentError != null) {
                item(key = "app_icon_disguise_error") {
                    AccessibleStatusBanner(
                        message = currentError,
                        severity = AccessibleStatusBannerSeverity.Error,
                        modifier = Modifier.testTag(AppIconDisguiseTestTags.ERROR_BANNER),
                        actionsContent =
                            if (retryTarget != null) {
                                {
                                    TextButton(
                                        onClick = { applyPreset(retryTarget) },
                                        enabled = !isApplying,
                                        modifier =
                                            Modifier
                                                .heightIn(min = 48.dp)
                                                .testTag(AppIconDisguiseTestTags.ERROR_RETRY_BUTTON),
                                    ) {
                                        Text(
                                            text = stringResource(R.string.vault_action_retry),
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.onErrorContainer,
                                        )
                                    }
                                }
                            } else {
                                null
                            },
                    )
                }
            }

            item(key = "app_icon_disguise_current") {
                CurrentLauncherIconCard(selectedPreset = selectedPreset)
            }

            item(key = "app_icon_disguise_selector") {
                Surface(
                    shape = MaterialTheme.shapes.medium,
                    color = extended.surfaceLowest,
                    border = BorderStroke(1.dp, extended.cardBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(AppIconDisguiseTestTags.SELECTOR_CARD),
                ) {
                    AppIconDisguiseSelectorSection(
                        selectedPreset = selectedPreset,
                        enabled = !isApplying,
                        onRequestSelectPreset = { candidate ->
                            if (!isApplying && candidate != selectedPreset) {
                                pendingPreset = candidate
                            }
                        },
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
        }
    }

    val confirmTarget = pendingPreset
    if (confirmTarget != null) {
        AppIconDisguiseConfirmDialog(
            targetPreset = confirmTarget,
            onDismiss = { pendingPreset = null },
            onConfirm = {
                pendingPreset = null
                applyPreset(confirmTarget)
            },
        )
    }
}

@Composable
private fun AppIconDisguiseTopBar(onBackClick: () -> Unit) {
    FlowRow(
        modifier =
            Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.align(Alignment.CenterVertically),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(
                onClick = onBackClick,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(AppIconDisguiseTestTags.BACK_BUTTON),
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = stringResource(R.string.vault_bin_nav_back),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Text(
                text = stringResource(R.string.vault_icon_disguise_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
        }
        Box(modifier = Modifier.align(Alignment.CenterVertically)) {
            OfflinePrivateBadge()
        }
    }
}

@Composable
private fun CurrentLauncherIconCard(selectedPreset: LauncherIconPreset) {
    val extended = LocalPrivateSmsExtendedColors.current
    val activeLabel = launcherIconPresetLabel(selectedPreset)
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = extended.surfaceLowest,
        border = BorderStroke(1.dp, extended.cardBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(AppIconDisguiseTestTags.CURRENT_ICON_CARD),
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            LauncherIconPreview(
                preset = selectedPreset,
                size = 52.dp,
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.app_icon_disguise_current_label),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = activeLabel,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
    }
}

internal fun resolveLauncherIconPresetLabel(
    resources: Resources,
    preset: LauncherIconPreset,
): String =
    when (preset) {
        LauncherIconPreset.DEFAULT -> resources.getString(R.string.vault_icon_disguise_preset_default)
        LauncherIconPreset.CALCULATOR -> resources.getString(R.string.vault_icon_disguise_preset_calculator)
        LauncherIconPreset.NOTES -> resources.getString(R.string.vault_icon_disguise_preset_notes)
        LauncherIconPreset.WEATHER -> resources.getString(R.string.vault_icon_disguise_preset_weather)
    }

@Suppress("LongParameterList")
internal fun buildLauncherIconPresetSelectionCallback(
    scope: CoroutineScope,
    resources: Resources,
    feedback: VaultRouteFeedbackCoordinator,
    retryLabel: String,
    onUserInteraction: () -> Unit,
    onSelectLauncherIconPreset: (LauncherIconPreset) -> Unit,
    onSelectLauncherIconPresetResult: (suspend (LauncherIconPreset) -> LauncherIconSwitchResult)?,
): (LauncherIconPreset) -> Unit =
    { preset ->
        onUserInteraction()
        if (onSelectLauncherIconPresetResult != null) {
            launchLauncherIconPresetSwitch(
                target = preset,
                scope = scope,
                resources = resources,
                feedback = feedback,
                retryLabel = retryLabel,
                onUserInteraction = onUserInteraction,
                onSelectLauncherIconPresetResult = onSelectLauncherIconPresetResult,
            )
        } else {
            onSelectLauncherIconPreset(preset)
        }
    }

@Suppress("LongParameterList")
private fun launchLauncherIconPresetSwitch(
    target: LauncherIconPreset,
    scope: CoroutineScope,
    resources: Resources,
    feedback: VaultRouteFeedbackCoordinator,
    retryLabel: String,
    onUserInteraction: () -> Unit,
    onSelectLauncherIconPresetResult: suspend (LauncherIconPreset) -> LauncherIconSwitchResult,
) {
    scope.launch {
        when (val result = onSelectLauncherIconPresetResult(target)) {
            is LauncherIconSwitchResult.Success -> {
                val label = resolveLauncherIconPresetLabel(resources, result.preset)
                feedback.showTransientFeedback(
                    resources.getString(
                        R.string.app_icon_disguise_status_switched_format,
                        label,
                    ),
                )
            }

            is LauncherIconSwitchResult.Failure -> {
                val label = resolveLauncherIconPresetLabel(resources, result.preset)
                feedback.showErrorFeedback(
                    message =
                        resources.getString(
                            R.string.app_icon_disguise_error_switch_failed_format,
                            label,
                        ),
                    retryLabel = retryLabel,
                    onRetry = {
                        onUserInteraction()
                        launchLauncherIconPresetSwitch(
                            target = result.preset,
                            scope = scope,
                            resources = resources,
                            feedback = feedback,
                            retryLabel = retryLabel,
                            onUserInteraction = onUserInteraction,
                            onSelectLauncherIconPresetResult = onSelectLauncherIconPresetResult,
                        )
                    },
                )
            }
        }
    }
}
