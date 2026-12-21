package com.mysmsapp.privatesms.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

@Immutable
data class UrlSafetyWarningChip(
    val label: String,
    val testTag: String? = null,
)

@Immutable
data class UrlSafetyDialogTestTags(
    val dialog: String,
    val destinationHost: String,
    val fullUrl: String,
    val warningChipsRow: String? = null,
)

/**
 * Shared confirmation dialog wrapping [PrivateSmsAlertDialog] for reviewing external links before
 * opening or copying them.
 *
 * Renders the caller-supplied body text, an optional destination host card (highlighted as error or
 * secondary container according to [highlightHostAsError]), a monospace full URL box, and a
 * [FlowRow] of warning chips when [warningChips] is non-empty.
 */
@Composable
fun UrlSafetyConfirmationDialog(
    title: String,
    body: String,
    displayUrl: String,
    destinationHost: String,
    destinationHostLabel: String,
    highlightHostAsError: Boolean,
    warningChips: List<UrlSafetyWarningChip>,
    testTags: UrlSafetyDialogTestTags,
    onDismissRequest: () -> Unit,
    confirmButton: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    dismissButton: (@Composable () -> Unit)? = null,
    neutralButton: (@Composable () -> Unit)? = null,
) {
    val colors = MaterialTheme.colorScheme
    PrivateSmsAlertDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        modifier = modifier.testTag(testTags.dialog),
        confirmButton = confirmButton,
        neutralButton = neutralButton,
        dismissButton = dismissButton,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurfaceVariant,
            )
            if (destinationHost.isNotBlank()) {
                val hostContainerColor =
                    if (highlightHostAsError) colors.errorContainer else colors.secondaryContainer
                val hostContentColor =
                    if (highlightHostAsError) colors.onErrorContainer else colors.onSecondaryContainer
                Surface(
                    color = hostContainerColor,
                    shape = MaterialTheme.shapes.small,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(testTags.destinationHost),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = destinationHostLabel,
                            style = MaterialTheme.typography.labelSmall,
                            color = hostContentColor,
                        )
                        Text(
                            text = destinationHost,
                            style =
                                MaterialTheme.typography.titleSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                    fontWeight = FontWeight.Bold,
                                ),
                            color = hostContentColor,
                        )
                    }
                }
            }
            Surface(
                color = colors.surfaceContainerHigh,
                shape = MaterialTheme.shapes.small,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    text = displayUrl,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = colors.onSurface,
                    modifier =
                        Modifier
                            .padding(10.dp)
                            .testTag(testTags.fullUrl),
                )
            }
            if (warningChips.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier =
                        if (testTags.warningChipsRow != null) {
                            Modifier.testTag(testTags.warningChipsRow)
                        } else {
                            Modifier
                        },
                ) {
                    for (chip in warningChips) {
                        Surface(
                            color = colors.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier =
                                if (chip.testTag != null) {
                                    Modifier.testTag(chip.testTag)
                                } else {
                                    Modifier
                                },
                        ) {
                            Text(
                                text = chip.label,
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.onErrorContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
