package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object SafePreviewTestTags {
    const val TOP_BAR = "safe_preview_top_bar"
    const val SAFETY_ALERT_CARD = "safe_preview_safety_alert_card"
    const val BLOCKING_ROLE_HANDOFF_BANNER = "blocking_sms_role_handoff_banner"
    const val OPEN_DEFAULT_APPS_BUTTON = "open_default_apps_settings_button"
    const val READINESS_CARD_ZERO_LOSS = "safe_preview_zero_loss_card"
    const val READINESS_CARD_SHARE_LINKS = "safe_preview_share_links_card"
    const val SETTINGS_SAFE_PREVIEW_CARD = "settings_safe_preview_status_card"
    const val CONTINUE_SAFE_PREVIEW_BUTTON = "safe_preview_continue_button"
    const val CHECK_ROLE_SETTINGS_BUTTON = "safe_preview_check_settings_button"
}

@Composable
fun SafePreviewTopBar(
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .background(MaterialTheme.colorScheme.surface)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .testTag(SafePreviewTestTags.TOP_BAR),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Text(
            text = "Safe Preview Mode",
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OfflinePrivateBadge()
    }
}

/**
 * Safety alert & role-handoff card matching the approved Stitch Safe Preview Gate mockup
 * (`4a1449e7a3c34cf08c352b153ee3bd05`).
 */
@Composable
fun SmsRoleSafetyAlertCard(
    appName: String,
    isSmsRoleHeld: Boolean,
    onOpenDefaultAppsClick: () -> Unit,
    modifier: Modifier = Modifier,
    testTag: String = if (isSmsRoleHeld) {
        SafePreviewTestTags.BLOCKING_ROLE_HANDOFF_BANNER
    } else {
        SafePreviewTestTags.SAFETY_ALERT_CARD
    },
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(testTag)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.errorContainer,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Icon(
                    imageVector = Icons.Outlined.WarningAmber,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onErrorContainer,
                    modifier = Modifier
                        .padding(top = 2.dp)
                        .size(22.dp),
                )
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Default SMS role disabled for data safety",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                    Text(
                        text = if (isSmsRoleHeld) {
                            "$appName still holds Android's default SMS role on this upgraded install. Switch back to Google Messages or your stock SMS app below so carrier texts and MMS are never missed."
                        } else {
                            "If $appName was previously set as default on this phone, switch back to Google Messages below so carrier texts are never missed."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                    )
                }
            }

            Row(modifier = Modifier.padding(start = 34.dp)) {
                OutlinedButton(
                    onClick = onOpenDefaultAppsClick,
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag(SafePreviewTestTags.OPEN_DEFAULT_APPS_BUTTON),
                    shape = CircleShape,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.onErrorContainer),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                    ),
                    contentPadding = PaddingValues(horizontal = 18.dp, vertical = 10.dp),
                ) {
                    Text(
                        text = "Open Default Apps Settings",
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@Composable
fun SafePreviewReadinessCards(
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        SafePreviewDataSafetyCard(
            icon = Icons.Outlined.Lock,
            title = "Zero silent message loss",
            description = "Android routes live carrier SMS and MMS to your stock messaging app while full local persistence finishes.",
            testTag = SafePreviewTestTags.READINESS_CARD_ZERO_LOSS,
        )
        SafePreviewDataSafetyCard(
            icon = Icons.AutoMirrored.Filled.Redo,
            title = "External share links preserved",
            description = "Any sms: or 1909 spam report link automatically opens in your active messaging app with text intact.",
            testTag = SafePreviewTestTags.READINESS_CARD_SHARE_LINKS,
        )
    }
}

@Composable
fun SafePreviewStatusSummaryCard(
    appName: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .testTag(SafePreviewTestTags.SETTINGS_SAFE_PREVIEW_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Shield,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = "Safe Preview Mode: Current SMS app stays active",
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }
            Text(
                text = "$appName has paused default SMS role activation so incoming OTPs, bank alerts, and MMS messages continue arriving safely in your phone's stock messaging app.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SafePreviewDataSafetyCard(
    icon: ImageVector,
    title: String,
    description: String,
    testTag: String,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .testTag(testTag),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
            }
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

/**
 * Full-screen Safe Preview Gate / Blocking Role-Handoff layout matching Stitch node
 * `4a1449e7a3c34cf08c352b153ee3bd05`.
 *
 * - When [isSmsRoleHeld] is `false`, users can tap `"Continue in Safe Preview"` to explore
 *   the offline workspace while their stock SMS app remains active.
 * - When [isSmsRoleHeld] is `true` (an upgraded legacy install still holding `ROLE_SMS`),
 *   this screen acts as a blocking handoff gate until the user switches back to their stock
 *   SMS handler in Android Default Apps Settings.
 */
@Composable
fun SafePreviewGateScreen(
    appName: String,
    isSmsRoleHeld: Boolean,
    statusAnnouncement: String?,
    onOpenDefaultAppsClick: () -> Unit,
    onContinueInSafePreviewClick: () -> Unit,
    onCheckRoleStatusInSettingsClick: (() -> Unit)?,
    statusTestTag: String? = null,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            SafePreviewTopBar()
        },
        bottomBar = {
            Surface(color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Button(
                        onClick = if (isSmsRoleHeld) onOpenDefaultAppsClick else onContinueInSafePreviewClick,
                        enabled = !isSmsRoleHeld,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag(SafePreviewTestTags.CONTINUE_SAFE_PREVIEW_BUTTON),
                        shape = CircleShape,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                        ),
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        Text(
                            text = if (isSmsRoleHeld) {
                                "Restore stock SMS app to continue"
                            } else {
                                "Continue in Safe Preview"
                            },
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }

                    if (onCheckRoleStatusInSettingsClick != null) {
                        TextButton(
                            onClick = onCheckRoleStatusInSettingsClick,
                            modifier = Modifier
                                .heightIn(min = 48.dp)
                                .testTag(SafePreviewTestTags.CHECK_ROLE_SETTINGS_BUTTON),
                            shape = CircleShape,
                        ) {
                            Text(
                                text = "Check role status in Settings",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = if (isSmsRoleHeld) {
                        "Switch back to your stock SMS app"
                    } else {
                        "Your current SMS app stays active"
                    },
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.headlineMedium.copy(
                        fontSize = 28.sp,
                        lineHeight = 36.sp,
                        fontWeight = FontWeight.SemiBold,
                    ),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = "$appName has paused default SMS takeover so incoming OTPs, bank alerts, and MMS messages continue arriving safely in your phone's stock messaging app.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            if (!statusAnnouncement.isNullOrBlank()) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .let { base -> if (statusTestTag != null) base.testTag(statusTestTag) else base }
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Text(
                        text = statusAnnouncement,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                    )
                }
            }

            SmsRoleSafetyAlertCard(
                appName = appName,
                isSmsRoleHeld = isSmsRoleHeld,
                onOpenDefaultAppsClick = onOpenDefaultAppsClick,
            )

            SafePreviewReadinessCards()

            Spacer(modifier = Modifier.height(4.dp))
        }
    }
}
