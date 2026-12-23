package com.mysmsapp.privatesms.feature.blocking

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsOutlinedButton
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode

@Composable
internal fun UnknownSenderQuarantineCard(
    mode: UnknownSenderQuarantineMode,
    onSelectMode: (UnknownSenderQuarantineMode) -> Unit,
    isContactsPermissionGranted: Boolean = true,
    isContactsPermissionPermanentlyDenied: Boolean = false,
    onRequestContactsPermission: () -> Unit = {},
) {
    val colors = MaterialTheme.colorScheme
    val controlBorder = LocalPrivateSmsExtendedColors.current.controlBorder
    val effectiveMode = if (isContactsPermissionGranted) mode else UnknownSenderQuarantineMode.OFF
    val subtitleRes =
        when (effectiveMode) {
            UnknownSenderQuarantineMode.OFF -> R.string.blocking_quarantine_unknown_subtitle_off
            UnknownSenderQuarantineMode.LINKS_ONLY -> R.string.blocking_quarantine_unknown_subtitle_links_only
            UnknownSenderQuarantineMode.ALL -> R.string.blocking_quarantine_unknown_subtitle_all
        }
    Surface(
        color = colors.surfaceContainerLow,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, controlBorder),
        modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, end = 16.dp, bottom = 4.dp)
                .testTag("blocking_unknown_sender_quarantine_card"),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.blocking_quarantine_unknown_title),
                    style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
                    color = colors.onSurface,
                )
                Text(
                    text = stringResource(subtitleRes),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant,
                )
            }
            PrivateSmsSingleSelectChipGroup(
                layout = SingleSelectChipLayout.FlowWrap,
                horizontalSpacing = 8.dp,
                groupModifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("blocking_unknown_sender_mode_group"),
            ) {
                for (option in UnknownSenderQuarantineMode.entries) {
                    val isSelected = effectiveMode == option
                    val labelRes =
                        when (option) {
                            UnknownSenderQuarantineMode.OFF -> R.string.blocking_quarantine_unknown_mode_off
                            UnknownSenderQuarantineMode.LINKS_ONLY -> R.string.blocking_quarantine_unknown_mode_links_only
                            UnknownSenderQuarantineMode.ALL -> R.string.blocking_quarantine_unknown_mode_all
                        }
                    RadioChip(
                        selected = isSelected,
                        onClick = { onSelectMode(option) },
                        label = {
                            Text(
                                text = stringResource(labelRes),
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        modifier = Modifier.testTag("blocking_unknown_sender_mode_${option.name}"),
                    )
                }
            }
            if (!isContactsPermissionGranted) {
                Column(
                    modifier = Modifier.fillMaxWidth(),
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
