package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.feature.backup.R

@Composable
internal fun BackupRecoveryAuthErrorBanner(
    errorMessage: String,
    modifier: Modifier = Modifier,
    onSetupVaultPinForRecovery: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    bannerTestTag: String? = null,
    setupVaultPinButtonTestTag: String? = null,
    dismissButtonTestTag: String? = null,
) {
    val bannerModifier =
        if (bannerTestTag != null) {
            modifier.testTag(bannerTestTag)
        } else {
            modifier
        }
    val hasActions = onSetupVaultPinForRecovery != null || onDismiss != null
    AccessibleStatusBanner(
        message = errorMessage,
        severity = AccessibleStatusBannerSeverity.Error,
        leadingIcon = Icons.Filled.Warning,
        modifier = bannerModifier,
        actionsContent =
            if (hasActions) {
                {
                    if (onSetupVaultPinForRecovery != null) {
                        val setupPinButtonModifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .let { base ->
                                    if (setupVaultPinButtonTestTag != null) {
                                        base.testTag(setupVaultPinButtonTestTag)
                                    } else {
                                        base
                                    }
                                }
                        OutlinedButton(
                            onClick = onSetupVaultPinForRecovery,
                            shape = CircleShape,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                            colors =
                                ButtonDefaults.outlinedButtonColors(
                                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                ),
                            modifier = setupPinButtonModifier,
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Text(
                                text = stringResource(R.string.backup_setup_vault_pin),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }
                    if (onDismiss != null) {
                        val dismissButtonModifier =
                            Modifier
                                .heightIn(min = 48.dp)
                                .let { base ->
                                    if (dismissButtonTestTag != null) {
                                        base.testTag(dismissButtonTestTag)
                                    } else {
                                        base
                                    }
                                }
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            TextButton(
                                onClick = onDismiss,
                                modifier = dismissButtonModifier,
                            ) {
                                Text(
                                    text = stringResource(R.string.backup_status_dismiss),
                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                )
                            }
                        }
                    }
                }
            } else {
                null
            },
    )
}
