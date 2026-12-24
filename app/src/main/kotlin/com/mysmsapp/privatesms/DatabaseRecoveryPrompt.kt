package com.mysmsapp.privatesms

import android.app.Activity
import android.content.Intent
import android.os.Process
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract
import com.mysmsapp.privatesms.core.common.runSuspendCatching
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseResetResult
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicator
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleProgressIndicatorVariant
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsAlertDialog
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import kotlinx.coroutines.launch

object DatabaseRecoveryTestTags {
    const val OVERLAY = "database_recovery_overlay"
    const val FAILURE_REASON = "database_recovery_failure_reason"
    const val RESET_BUTTON = "database_recovery_reset_button"
    const val CONFIRM_DIALOG = "database_recovery_confirm_dialog"
    const val CONFIRM_RESET_BUTTON = "database_recovery_confirm_reset_button"
    const val CONTINUE_TEMP_BUTTON = "database_recovery_continue_temp_button"
    const val ERROR_MESSAGE = "database_recovery_error_message"
    const val RESET_COMPLETED_CARD = "database_recovery_reset_completed_card"
    const val RESTART_APP_BUTTON = "database_recovery_restart_app_button"
}

/**
 * Launches a fresh root task for the application and terminates the current OS process so
 * process-scoped Hilt singletons (including [PrivateSmsDatabase] and [DatabaseRecoveryController])
 * re-initialize cleanly against the newly provisioned encrypted database instead of looping back
 * to the recovery screen on an in-memory fallback instance.
 */
internal fun restartApplicationProcess(
    activity: Activity,
    terminateProcess: () -> Unit = {
        Process.killProcess(Process.myPid())
        Runtime.getRuntime().exit(0)
    },
) {
    val launchIntent =
        AppLaunchIntentContract.buildMainActivityIntent(
            context = activity,
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK,
        )
    activity.startActivity(launchIntent)
    activity.finishAffinity()
    terminateProcess()
}

/**
 * Full-screen recovery prompt shown by [MainActivity] whenever [DatabaseKeyRecoveryState]
 * indicates an Android Keystore unwrap failure or a completed user-confirmed database reset.
 *
 * Guardrail: NEVER automatically deletes `privatesms_encrypted.db` — requires an explicit
 * user confirmation dialog before invoking [onConfirmReset].
 */
@Composable
fun DatabaseRecoveryOverlay(
    recoveryState: DatabaseKeyRecoveryState,
    onConfirmReset: suspend () -> DatabaseResetResult,
    onContinueTemporarySession: () -> Unit,
    onRestartApp: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (recoveryState is DatabaseKeyRecoveryState.Healthy) return

    FlagSecureScreenEffect(enabled = true)

    val scope = rememberCoroutineScope()
    val resetFailedFallback = stringResource(R.string.database_recovery_reset_failed_fallback)
    var showConfirmResetDialog by remember { mutableStateOf(false) }
    var isResetting by remember { mutableStateOf(false) }
    var resetErrorMessage by remember { mutableStateOf<String?>(null) }

    Surface(
        modifier =
            modifier
                .fillMaxSize()
                .testTag(DatabaseRecoveryTestTags.OVERLAY),
        color = MaterialTheme.colorScheme.surface,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxSize()
                    .statusBarsPadding()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            when (recoveryState) {
                is DatabaseKeyRecoveryState.KeyUnwrapFailed -> {
                    val plainLanguageReason = stringResource(recoveryState.reason.toPlainLanguageReasonResId())
                    val resettingDescription = stringResource(R.string.database_recovery_resetting_cd)
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.errorContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.WarningAmber,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onErrorContainer,
                                    modifier = Modifier.size(24.dp),
                                )
                                Text(
                                    text = stringResource(R.string.database_recovery_title),
                                    modifier = Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                            Text(
                                text = stringResource(R.string.database_recovery_body),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            Text(
                                text =
                                    stringResource(
                                        R.string.database_recovery_reason,
                                        plainLanguageReason,
                                    ),
                                modifier = Modifier.testTag(DatabaseRecoveryTestTags.FAILURE_REASON),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            if (recoveryState.existingDatabasePreserved) {
                                Text(
                                    text = stringResource(R.string.database_recovery_preserved_notice),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }

                    Surface(
                        shape = MaterialTheme.shapes.medium,
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.database_recovery_safe_title),
                                modifier = Modifier.semantics { heading() },
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                            Text(
                                text = stringResource(R.string.database_recovery_safe_body),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }

                    if (!resetErrorMessage.isNullOrBlank()) {
                        Text(
                            text = resetErrorMessage.orEmpty(),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .testTag(DatabaseRecoveryTestTags.ERROR_MESSAGE)
                                    .semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }

                    Button(
                        onClick = { showConfirmResetDialog = true },
                        enabled = !isResetting,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(DatabaseRecoveryTestTags.RESET_BUTTON),
                        shape = CircleShape,
                        colors =
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError,
                            ),
                    ) {
                        if (isResetting) {
                            AccessibleProgressIndicator(
                                contentDescription = resettingDescription,
                                variant = AccessibleProgressIndicatorVariant.Circular,
                                modifier = Modifier.size(18.dp),
                                strokeWidth = 2.dp,
                                color = MaterialTheme.colorScheme.onError,
                            )
                        } else {
                            Text(stringResource(R.string.database_recovery_reset_action))
                        }
                    }

                    PrivateSmsOutlinedButton(
                        onClick = onContinueTemporarySession,
                        enabled = !isResetting,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(DatabaseRecoveryTestTags.CONTINUE_TEMP_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.database_recovery_continue_temp_action))
                    }
                }

                is DatabaseKeyRecoveryState.ResetCompleted -> {
                    val removedCount = recoveryState.removedDatabaseFiles.size
                    val removedFilesText =
                        pluralStringResource(
                            R.plurals.database_recovery_removed_files_count,
                            removedCount,
                            removedCount,
                        )
                    Surface(
                        shape = MaterialTheme.shapes.large,
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(DatabaseRecoveryTestTags.RESET_COMPLETED_CARD)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                    ) {
                        Column(
                            modifier = Modifier.padding(18.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.size(24.dp),
                                )
                                Text(
                                    text = stringResource(R.string.database_recovery_completed_title),
                                    modifier = Modifier.semantics { heading() },
                                    style = MaterialTheme.typography.titleLarge,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                            Text(
                                text =
                                    stringResource(
                                        R.string.database_recovery_completed_body,
                                        recoveryState.newWrappingKeyVersion,
                                        removedFilesText,
                                    ),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        }
                    }

                    Button(
                        onClick = onRestartApp,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(DatabaseRecoveryTestTags.RESTART_APP_BUTTON),
                        shape = CircleShape,
                    ) {
                        Text(stringResource(R.string.database_recovery_restart_app_action))
                    }
                }

                DatabaseKeyRecoveryState.Healthy -> Unit
            }
        }
    }

    if (showConfirmResetDialog) {
        PrivateSmsAlertDialog(
            modifier = Modifier.testTag(DatabaseRecoveryTestTags.CONFIRM_DIALOG),
            onDismissRequest = { if (!isResetting) showConfirmResetDialog = false },
            title = stringResource(R.string.database_recovery_confirm_title),
            text = {
                Text(stringResource(R.string.database_recovery_confirm_body))
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showConfirmResetDialog = false
                        isResetting = true
                        resetErrorMessage = null
                        scope.launch {
                            val result =
                                try {
                                    runSuspendCatching { onConfirmReset() }.getOrElse { error ->
                                        DatabaseResetResult.Failed(
                                            message = resetFailedFallback,
                                            cause = error,
                                        )
                                    }
                                } finally {
                                    isResetting = false
                                }
                            if (result is DatabaseResetResult.Failed) {
                                resetErrorMessage =
                                    sanitizeDatabaseResetErrorMessage(
                                        rawMessage = result.message,
                                        fallback = resetFailedFallback,
                                    )
                            }
                        }
                    },
                    modifier =
                        Modifier
                            .heightIn(min = 48.dp)
                            .testTag(DatabaseRecoveryTestTags.CONFIRM_RESET_BUTTON),
                ) {
                    Text(
                        text = stringResource(R.string.database_recovery_confirm_action),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { showConfirmResetDialog = false },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
            },
        )
    }
}

private fun DatabaseKeyFailureReason.toPlainLanguageReasonResId(): Int =
    when (this) {
        DatabaseKeyFailureReason.KEYSTORE_KEY_MISSING -> R.string.database_recovery_reason_key_missing
        DatabaseKeyFailureReason.AEAD_TAG_MISMATCH -> R.string.database_recovery_reason_key_mismatch
        DatabaseKeyFailureReason.ENVELOPE_CORRUPTED -> R.string.database_recovery_reason_envelope_corrupted
        DatabaseKeyFailureReason.KEYSTORE_ERROR -> R.string.database_recovery_reason_keystore_error
        DatabaseKeyFailureReason.IO_ERROR -> R.string.database_recovery_reason_io_error
    }

private val TECHNICAL_ERROR_PATTERNS =
    listOf(
        "exception",
        "keystore",
        "sqlcipher",
        "sqlite",
        "aead",
        ".db",
        "privatesms_encrypted",
        "failed to delete unreadable database file",
        "java.",
        "javax.",
        "android.",
    )

internal fun sanitizeDatabaseResetErrorMessage(
    rawMessage: String,
    fallback: String,
): String {
    val trimmed = rawMessage.trim()
    if (trimmed.isEmpty()) return fallback
    val normalized = trimmed.lowercase()
    return if (TECHNICAL_ERROR_PATTERNS.any { pattern -> normalized.contains(pattern) }) {
        fallback
    } else {
        trimmed
    }
}
