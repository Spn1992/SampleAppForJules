package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Fingerprint
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sms
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.OemSkin

/**
 * Active step inside the 3-step restricted-settings unlock checklist.
 */
enum class UnlockChecklistPhase {
    /** Step 1 complete; Step 2 (Open App Info -> Allow restricted settings) highlighted. */
    ALLOW_RESTRICTED_SETTINGS,

    /** Step 1 & 2 complete; Step 3 (Set default SMS role) highlighted. */
    SET_DEFAULT_SMS_ROLE,
}

object UnlockGuideTestTags {
    const val TOP_BAR_STEP = "unlock_top_bar_step"
    const val OFFLINE_BADGE = "unlock_offline_badge"
    const val OPEN_APP_INFO_BUTTON = "unlock_open_app_info_button"
    const val RETRY_ROLE_BUTTON = "unlock_retry_role_button"
    const val OEM_TOGGLE_BUTTON = "unlock_oem_toggle_button"
    const val STATUS_BANNER = "unlock_status_banner"
    const val APP_INFO_DIAGRAM = "unlock_app_info_diagram"
}

@Composable
fun OfflinePrivateBadge(modifier: Modifier = Modifier) {
    val badgeCd = stringResource(R.string.unlock_offline_private_badge_cd)
    Surface(
        modifier =
            modifier
                .testTag(UnlockGuideTestTags.OFFLINE_BADGE)
                .semantics(mergeDescendants = true) {
                    contentDescription = badgeCd
                },
        shape = CircleShape,
        color = MaterialTheme.colorScheme.secondaryContainer,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(
                imageVector = Icons.Filled.Shield,
                contentDescription = null,
                modifier = Modifier.size(15.dp),
                tint = MaterialTheme.colorScheme.onSecondaryContainer,
            )
            Text(
                text = stringResource(R.string.unlock_offline_private_badge_label),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
            )
        }
    }
}

/**
 * Shared TopAppBar matching the Stitch onboarding header (`Back` | `Step X of Y` | `Offline & Private`).
 */
@Composable
fun GuidedStepTopBar(
    stepLabel: String,
    onBackClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(
        modifier =
            modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surface)
                .statusBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
    ) {
        val reflowTopBar = fontScale >= 1.5f || maxWidth < 360.dp
        if (reflowTopBar) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBackClick != null) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.unlock_go_back_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Text(
                    text = stepLabel,
                    modifier = Modifier.testTag(UnlockGuideTestTags.TOP_BAR_STEP),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OfflinePrivateBadge()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                if (onBackClick != null) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.unlock_go_back_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                } else {
                    Spacer(modifier = Modifier.width(48.dp))
                }

                Text(
                    text = stepLabel,
                    modifier = Modifier.testTag(UnlockGuideTestTags.TOP_BAR_STEP),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                OfflinePrivateBadge()
            }
        }
    }
}

/**
 * Full-screen guided restricted-settings unlock layout used in `:feature:onboarding`
 * and reusable in `:feature:settings` when `RoleManager.ROLE_SMS` access needs recovery.
 */
@Composable
fun RestrictedSettingsUnlockScreen(
    appName: String,
    stepLabel: String,
    phase: UnlockChecklistPhase,
    selectedOemSkin: OemSkin,
    isOemGuideExpanded: Boolean,
    statusAnnouncement: String?,
    onBackClick: (() -> Unit)?,
    onOpenAppInfoClick: () -> Unit,
    onRetryRolePromptClick: () -> Unit,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            GuidedStepTopBar(
                stepLabel = stepLabel,
                onBackClick = onBackClick,
            )
        },
        bottomBar = {
            Surface(
                color = MaterialTheme.colorScheme.surface,
            ) {
                Column(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .navigationBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    val primaryIsAppInfo = phase == UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS
                    PrivateSmsPrimaryButton(
                        onClick = if (primaryIsAppInfo) onOpenAppInfoClick else onRetryRolePromptClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .testTag(
                                    if (primaryIsAppInfo) {
                                        UnlockGuideTestTags.OPEN_APP_INFO_BUTTON
                                    } else {
                                        UnlockGuideTestTags.RETRY_ROLE_BUTTON
                                    },
                                ),
                        shape = CircleShape,
                        contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
                    ) {
                        if (primaryIsAppInfo) {
                            Text(
                                text = stringResource(R.string.unlock_open_app_info_cta),
                                style = MaterialTheme.typography.labelLarge,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                        } else {
                            Text(
                                text = stringResource(R.string.unlock_set_default_sms_format, appName),
                                style = MaterialTheme.typography.labelLarge,
                            )
                        }
                    }

                    TextButton(
                        onClick = if (primaryIsAppInfo) onRetryRolePromptClick else onOpenAppInfoClick,
                        modifier =
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .testTag(
                                    if (primaryIsAppInfo) {
                                        UnlockGuideTestTags.RETRY_ROLE_BUTTON
                                    } else {
                                        UnlockGuideTestTags.OPEN_APP_INFO_BUTTON
                                    },
                                ),
                        shape = CircleShape,
                    ) {
                        Text(
                            text =
                                if (primaryIsAppInfo) {
                                    stringResource(R.string.unlock_enabled_try_again_cta)
                                } else {
                                    stringResource(R.string.unlock_open_app_info_again_cta)
                                },
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
            }
        },
    ) { innerPadding ->
        RestrictedSettingsUnlockChecklistContent(
            appName = appName,
            phase = phase,
            selectedOemSkin = selectedOemSkin,
            isOemGuideExpanded = isOemGuideExpanded,
            statusAnnouncement = statusAnnouncement,
            onToggleOemGuide = onToggleOemGuide,
            onSelectOemSkin = onSelectOemSkin,
            modifier =
                Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
        )
    }
}

/**
 * Embeddable 3-step guided checklist + App Info overflow diagram + OEM skin instructions.
 * Used directly by [RestrictedSettingsUnlockScreen] and inside `:feature:settings`.
 */
@Composable
fun RestrictedSettingsUnlockChecklistContent(
    appName: String,
    phase: UnlockChecklistPhase,
    selectedOemSkin: OemSkin,
    isOemGuideExpanded: Boolean,
    statusAnnouncement: String?,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = stringResource(R.string.unlock_screen_title),
                modifier = Modifier.semantics { heading() },
                style = MaterialTheme.typography.headlineMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = stringResource(R.string.unlock_screen_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (!statusAnnouncement.isNullOrBlank()) {
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(UnlockGuideTestTags.STATUS_BANNER)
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

        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // Task 1: Completed
            CompletedChecklistCard(
                title = stringResource(R.string.unlock_step1_title),
                subtitle = stringResource(R.string.unlock_step1_subtitle),
            )

            // Task 2: Active or Completed depending on phase
            if (phase == UnlockChecklistPhase.ALLOW_RESTRICTED_SETTINGS) {
                ActiveStepTwoCard(
                    appName = appName,
                    selectedOemSkin = selectedOemSkin,
                    isOemGuideExpanded = isOemGuideExpanded,
                    onToggleOemGuide = onToggleOemGuide,
                    onSelectOemSkin = onSelectOemSkin,
                )
            } else {
                CompletedChecklistCard(
                    title = stringResource(R.string.unlock_step2_title),
                    subtitle = stringResource(R.string.unlock_step2_subtitle_done),
                )
            }

            // Task 3: Upcoming or Active depending on phase
            val isStepThreeActive = phase == UnlockChecklistPhase.SET_DEFAULT_SMS_ROLE
            Surface(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .alpha(if (isStepThreeActive) 1f else 0.85f),
                shape = RoundedCornerShape(12.dp),
                color =
                    if (isStepThreeActive) {
                        MaterialTheme.colorScheme.surfaceContainerLowest
                    } else {
                        MaterialTheme.colorScheme.surfaceContainerLow
                    },
                border =
                    if (isStepThreeActive) {
                        BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
                    } else {
                        null
                    },
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                    verticalAlignment = Alignment.Top,
                ) {
                    ChecklistStatusIndicator(
                        status =
                            if (isStepThreeActive) {
                                ChecklistItemStatus.ACTIVE
                            } else {
                                ChecklistItemStatus.PENDING
                            },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            text = stringResource(R.string.unlock_set_default_sms_format, appName),
                            style = MaterialTheme.typography.titleMedium,
                            color =
                                if (isStepThreeActive) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                        )
                        Text(
                            text =
                                if (isStepThreeActive) {
                                    stringResource(R.string.unlock_step3_subtitle_active)
                                } else {
                                    stringResource(R.string.unlock_step3_subtitle_upcoming)
                                },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CompletedChecklistCard(
    title: String,
    subtitle: String,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.Top,
        ) {
            ChecklistStatusIndicator(status = ChecklistItemStatus.COMPLETED)
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
private fun ActiveStepTwoCard(
    appName: String,
    selectedOemSkin: OemSkin,
    isOemGuideExpanded: Boolean,
    onToggleOemGuide: () -> Unit,
    onSelectOemSkin: (OemSkin) -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                ChecklistStatusIndicator(status = ChecklistItemStatus.ACTIVE)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = stringResource(R.string.unlock_step2_title),
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = selectedOemSkin.menuSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            // Simulated Android App Info Top Bar & Overflow Menu Popover (from Stitch design)
            SimulatedAppInfoDiagram(
                appName = appName,
                menuTriggerLabel = selectedOemSkin.menuTriggerLabel,
            )

            // Biometric / PIN helper note
            Row(
                modifier = Modifier.padding(horizontal = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Filled.Fingerprint,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
                Text(
                    text = stringResource(R.string.unlock_confirm_biometric_pin),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Accessible OEM instructions toggle (Pixel, Samsung, Xiaomi, OnePlus, Vivo)
            val oemToggleState =
                if (isOemGuideExpanded) {
                    stringResource(R.string.unlock_state_expanded)
                } else {
                    stringResource(R.string.unlock_state_collapsed)
                }
            TextButton(
                onClick = onToggleOemGuide,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(UnlockGuideTestTags.OEM_TOGGLE_BUTTON)
                        .semantics {
                            stateDescription = oemToggleState
                        },
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.unlock_phone_skin_steps_format, selectedOemSkin.displayName),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.weight(1f),
                    )
                    Icon(
                        imageVector =
                            if (isOemGuideExpanded) {
                                Icons.Filled.ExpandLess
                            } else {
                                Icons.Filled.ExpandMore
                            },
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            AnimatedVisibility(visible = isOemGuideExpanded) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        OemSkin.entries.forEach { skin ->
                            PrivateSmsFilterChip(
                                selected = skin == selectedOemSkin,
                                onClick = { onSelectOemSkin(skin) },
                                modifier = Modifier.heightIn(min = 48.dp),
                                label = {
                                    Text(
                                        text = skin.displayName,
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                },
                            )
                        }
                    }

                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLowest,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            selectedOemSkin.steps.forEachIndexed { idx, stepText ->
                                Text(
                                    text = stringResource(R.string.unlock_numbered_step_format, idx + 1, stepText),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                            }
                            selectedOemSkin.extraSecurityNote?.let { note ->
                                Text(
                                    text = note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SimulatedAppInfoDiagram(
    appName: String,
    menuTriggerLabel: String,
) {
    val diagramCd =
        stringResource(
            R.string.unlock_diagram_cd_format,
            menuTriggerLabel,
            appName,
        )
    Surface(
        modifier =
            Modifier
                .fillMaxWidth()
                .testTag(UnlockGuideTestTags.APP_INFO_DIAGRAM)
                .semantics(mergeDescendants = true) {
                    contentDescription = diagramCd
                },
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLowest,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Text(
                        text = stringResource(R.string.unlock_diagram_app_info),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                Box(
                    modifier =
                        Modifier
                            .size(28.dp)
                            .background(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = CircleShape,
                            ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Filled.MoreVert,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
            }

            HorizontalDivider(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f),
            )

            val fontScale = LocalDensity.current.fontScale
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val reflowDiagramRow = fontScale >= 1.5f || maxWidth < 320.dp
                if (reflowDiagramRow) {
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                        itemVerticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(32.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(8.dp),
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Sms,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                            Column {
                                Text(
                                    text = appName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                )
                                Text(
                                    text = stringResource(R.string.unlock_diagram_installed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border =
                                BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VerifiedUser,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = stringResource(R.string.unlock_step2_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Box(
                                modifier =
                                    Modifier
                                        .size(32.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = RoundedCornerShape(8.dp),
                                        ),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.Sms,
                                    contentDescription = null,
                                    modifier = Modifier.size(17.dp),
                                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                                )
                            }
                            Column {
                                Text(
                                    text = appName,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = stringResource(R.string.unlock_diagram_installed),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }

                        Spacer(modifier = Modifier.width(6.dp))

                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            border =
                                BorderStroke(
                                    1.dp,
                                    MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                                ),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.VerifiedUser,
                                    contentDescription = null,
                                    modifier = Modifier.size(14.dp),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                                Text(
                                    text = stringResource(R.string.unlock_step2_title),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private enum class ChecklistItemStatus {
    COMPLETED,
    ACTIVE,
    PENDING,
}

@Composable
private fun ChecklistStatusIndicator(status: ChecklistItemStatus) {
    when (status) {
        ChecklistItemStatus.COMPLETED -> {
            Box(
                modifier =
                    Modifier
                        .size(28.dp)
                        .background(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = CircleShape,
                        ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Filled.Check,
                    contentDescription = stringResource(R.string.unlock_step_completed_cd),
                    modifier = Modifier.size(16.dp),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        }

        ChecklistItemStatus.ACTIVE -> {
            val currentStepCd = stringResource(R.string.unlock_step_current_cd)
            Box(
                modifier =
                    Modifier
                        .size(28.dp)
                        .background(
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            shape = CircleShape,
                        ).semantics {
                            contentDescription = currentStepCd
                        },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                        Modifier
                            .size(12.dp)
                            .background(
                                color = MaterialTheme.colorScheme.primary,
                                shape = CircleShape,
                            ),
                )
            }
        }

        ChecklistItemStatus.PENDING -> {
            val upcomingStepCd = stringResource(R.string.unlock_step_upcoming_cd)
            Box(
                modifier =
                    Modifier
                        .size(28.dp)
                        .border(
                            width = 2.dp,
                            color = LocalPrivateSmsExtendedColors.current.controlBorder,
                            shape = CircleShape,
                        ).semantics {
                            contentDescription = upcomingStepCd
                        },
            )
        }
    }
}
