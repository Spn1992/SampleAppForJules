package com.mysmsapp.privatesms.feature.backup.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBanner
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleStatusBannerSeverity
import com.mysmsapp.privatesms.feature.backup.R

private const val DISABLED_ACTION_ALPHA = 0.38f

@Composable
internal fun BackupVaultLockedBanner(
    message: String,
    modifier: Modifier = Modifier,
    onRequestUnlockVault: (() -> Unit)? = null,
    unlockEnabled: Boolean = true,
    bannerTestTag: String? = null,
    unlockButtonTestTag: String? = null,
) {
    val bannerModifier =
        if (bannerTestTag != null) {
            modifier.testTag(bannerTestTag)
        } else {
            modifier
        }
    AccessibleStatusBanner(
        message = message,
        severity = AccessibleStatusBannerSeverity.Info,
        leadingIcon = Icons.Filled.Lock,
        modifier = bannerModifier,
        actionsContent =
            if (onRequestUnlockVault != null) {
                {
                    val contentColor = MaterialTheme.colorScheme.onSecondaryContainer
                    val disabledColor = contentColor.copy(alpha = DISABLED_ACTION_ALPHA)
                    val buttonModifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .let { base ->
                                if (unlockButtonTestTag != null) {
                                    base.testTag(unlockButtonTestTag)
                                } else {
                                    base
                                }
                            }
                    OutlinedButton(
                        onClick = onRequestUnlockVault,
                        enabled = unlockEnabled,
                        border = BorderStroke(1.dp, if (unlockEnabled) contentColor else disabledColor),
                        colors =
                            ButtonDefaults.outlinedButtonColors(
                                contentColor = contentColor,
                                disabledContentColor = disabledColor,
                            ),
                        modifier = buttonModifier,
                    ) {
                        Text(text = stringResource(R.string.backup_viewer_unlock_vault_btn))
                    }
                }
            } else {
                null
            },
    )
}
