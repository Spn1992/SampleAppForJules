package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSwitch
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors

@Composable
internal fun UnknownSenderQuarantineCard(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    isContactsPermissionGranted: Boolean = true,
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val effectiveEnabled = enabled && isContactsPermissionGranted
    Surface(
        color = colors.surfaceContainerLow,
        shape = RoundedCornerShape(14.dp),
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
                .testTag("blocking_unknown_sender_quarantine_card"),
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .toggleable(
                            value = effectiveEnabled,
                            role = Role.Switch,
                            onValueChange = onToggle,
                        ).padding(horizontal = 12.dp, vertical = 6.dp)
                        .testTag("blocking_unknown_sender_quarantine_switch"),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.blocking_quarantine_unknown_title),
                        style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = colors.onSurface,
                    )
                    Text(
                        text = stringResource(R.string.blocking_quarantine_unknown_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.onSurfaceVariant,
                    )
                }
                PrivateSmsSwitch(
                    checked = effectiveEnabled,
                    onCheckedChange = null,
                    modifier = Modifier.clearAndSetSemantics {},
                )
            }
            if (!isContactsPermissionGranted) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.blocking_quarantine_unknown_contacts_required),
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.error,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .semantics { liveRegion = LiveRegionMode.Polite }
                                .testTag("blocking_unknown_sender_contacts_warning"),
                    )
                    PrivateSmsOutlinedButton(
                        onClick = onRequestContactsPermission,
                        modifier = Modifier.testTag("blocking_unknown_sender_grant_contacts_button"),
                    ) {
                        Text(
                            text =
                                if (isContactsPermissionPermanentlyDenied) {
                                    stringResource(R.string.blocking_quarantine_unknown_open_settings_cta)
                                } else {
                                    stringResource(R.string.blocking_quarantine_unknown_grant_contacts_cta)
                                },
                        )
                    }
                }
            }
        }
    }
}
