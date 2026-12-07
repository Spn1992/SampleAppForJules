package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.OfflinePrivateBadge
import kotlinx.coroutines.launch

object ComposeTestTags {
    const val RECIPIENTS_INPUT = "compose_recipients_input"
    const val BODY_INPUT = "compose_body_input"
    const val SAVE_DRAFT_BUTTON = "compose_save_draft_button"
    const val SEND_BUTTON = "compose_send_button"
    const val DRAFT_STATUS_BADGE = "compose_draft_saved_badge"
    const val BACK_BUTTON = "compose_back_button"
}

@Composable
fun ComposeMessageRoute(
    draftRepository: ComposeDraftRepository,
    initialDraftId: Long? = null,
    onBackClick: () -> Unit,
    onMessageSent: () -> Unit = onBackClick,
) {
    val scope = rememberCoroutineScope()
    var activeDraftId by remember(initialDraftId) { mutableLongStateOf(initialDraftId ?: 0L) }
    var recipientsText by remember { mutableStateOf("") }
    var bodyText by remember { mutableStateOf("") }
    var activeScheme by remember { mutableStateOf("smsto") }
    var selectedSimSlot by remember { mutableIntStateOf(1) }
    var statusLabel by remember { mutableStateOf("Encrypted local draft ready") }

    LaunchedEffect(initialDraftId) {
        val loaded = if (initialDraftId != null && initialDraftId > 0L) {
            draftRepository.loadDraft(initialDraftId)
        } else {
            null
        }
        if (loaded != null) {
            activeDraftId = loaded.draftId
            recipientsText = loaded.recipientsRaw
            bodyText = loaded.bodyText
            activeScheme = loaded.scheme
            if (loaded.subscriptionId > 0) {
                selectedSimSlot = loaded.subscriptionId
            }
            statusLabel = "Restored ${loaded.scheme}: draft from encrypted database"
        }
    }

    ComposeMessageScreen(
        recipientsText = recipientsText,
        bodyText = bodyText,
        selectedSimSlot = selectedSimSlot,
        statusLabel = statusLabel,
        onRecipientsChange = { updated ->
            recipientsText = updated
        },
        onBodyChange = { updated ->
            bodyText = updated
        },
        onSelectSimSlot = { slot ->
            selectedSimSlot = slot
        },
        onSaveDraftClick = {
            scope.launch {
                activeDraftId = draftRepository.saveEditedDraft(
                    existingDraftId = activeDraftId.takeIf { it > 0L },
                    recipientsRaw = recipientsText,
                    bodyText = bodyText,
                    scheme = activeScheme,
                    subscriptionId = selectedSimSlot,
                )
                statusLabel = "Draft saved in encrypted database"
            }
        },
        onSendClick = {
            scope.launch {
                val sent = draftRepository.sendDraftAndClear(
                    draftId = activeDraftId.takeIf { it > 0L },
                    recipientsRaw = recipientsText,
                    bodyText = bodyText,
                    subscriptionId = selectedSimSlot,
                )
                if (sent) {
                    statusLabel = "Queued for carrier delivery"
                    onMessageSent()
                }
            }
        },
        onBackClick = {
            if (recipientsText.isNotBlank() || bodyText.isNotBlank()) {
                scope.launch {
                    draftRepository.saveEditedDraft(
                        existingDraftId = activeDraftId.takeIf { it > 0L },
                        recipientsRaw = recipientsText,
                        bodyText = bodyText,
                        scheme = activeScheme,
                        subscriptionId = selectedSimSlot,
                    )
                    onBackClick()
                }
            } else {
                onBackClick()
            }
        },
    )
}

@Composable
fun ComposeMessageScreen(
    recipientsText: String,
    bodyText: String,
    selectedSimSlot: Int,
    statusLabel: String,
    onRecipientsChange: (String) -> Unit,
    onBodyChange: (String) -> Unit,
    onSelectSimSlot: (Int) -> Unit,
    onSaveDraftClick: () -> Unit,
    onSendClick: () -> Unit,
    onBackClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val isUnicode = remember(bodyText) { bodyText.any { it.code > 127 } }
    val segmentLimit = if (isUnicode) 70 else 160
    val segmentCount = if (bodyText.isEmpty()) 1 else ((bodyText.length - 1) / segmentLimit) + 1

    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.surface,
        topBar = {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    IconButton(
                        onClick = onBackClick,
                        modifier = Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(ComposeTestTags.BACK_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = "Back to Messages",
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                    Text(
                        text = "New Message",
                        modifier = Modifier.semantics { heading() },
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                }
                OfflinePrivateBadge()
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .semantics { liveRegion = LiveRegionMode.Polite }
                    .testTag(ComposeTestTags.DRAFT_STATUS_BADGE),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Lock,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                    )
                    Text(
                        text = statusLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            OutlinedTextField(
                value = recipientsText,
                onValueChange = onRecipientsChange,
                label = { Text("To (number or shortcode)") },
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag(ComposeTestTags.RECIPIENTS_INPUT),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                listOf(1, 2).forEach { simSlot ->
                    FilterChip(
                        selected = selectedSimSlot == simSlot,
                        onClick = { onSelectSimSlot(simSlot) },
                        modifier = Modifier.heightIn(min = 48.dp),
                        label = { Text("SIM $simSlot") },
                    )
                }
            }

            OutlinedTextField(
                value = bodyText,
                onValueChange = onBodyChange,
                label = { Text("Message") },
                minLines = 4,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .testTag(ComposeTestTags.BODY_INPUT),
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "${bodyText.length} chars · $segmentCount SMS ${if (isUnicode) "(Unicode)" else "(GSM)"}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = false,
                        onClick = onSaveDraftClick,
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SAVE_DRAFT_BUTTON),
                        label = { Text("Save Draft") },
                    )

                    Button(
                        onClick = onSendClick,
                        enabled = recipientsText.isNotBlank() && bodyText.isNotBlank(),
                        modifier = Modifier
                            .heightIn(min = 48.dp)
                            .testTag(ComposeTestTags.SEND_BUTTON),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer,
                            contentColor = MaterialTheme.colorScheme.onPrimary,
                        ),
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.Send,
                            contentDescription = null,
                            modifier = Modifier.padding(end = 6.dp),
                        )
                        Text(
                            text = "Send",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
        }
    }
}
