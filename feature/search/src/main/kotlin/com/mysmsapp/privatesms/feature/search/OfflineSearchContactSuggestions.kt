package com.mysmsapp.privatesms.feature.search

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.ContactAvatar
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveRowSurface
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveSurfaceDefaults
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsInteractiveTonalSurface
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveMaxLines
import com.mysmsapp.privatesms.core.designsystem.component.adaptiveTextOverflow
import com.mysmsapp.privatesms.core.designsystem.component.currentChipAvailableWidth
import com.mysmsapp.privatesms.core.designsystem.component.shouldWrapChipLabel

@Composable
internal fun SuggestedContactsStrip(
    contacts: List<SearchContactSuggestion>,
    onSelectContact: (SearchContactSuggestion) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (contacts.isEmpty()) return
    val availableWidth = currentChipAvailableWidth()
    val shouldWrap = shouldWrapChipLabel(availableWidth = availableWidth)
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
    val chipMinWidth = 72.dp * fontScale.coerceAtMost(1.35f)
    val chipMaxWidth = if (shouldWrap) maxOf(chipMinWidth, availableWidth) else 104.dp * fontScale
    val labelMaxLines = adaptiveMaxLines(standardMaxLines = 1, availableWidth = availableWidth)
    val labelOverflow = adaptiveTextOverflow(availableWidth = availableWidth)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.offline_search_suggested_contacts_header),
            style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("suggested_contacts_section"),
        )
        LazyRow(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .testTag("suggested_contacts_row"),
            contentPadding = PaddingValues(end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = contacts,
                key = { _, item -> "suggested_contact_${item.normalizedAddress.ifEmpty { item.address }}_${item.threadId}" },
            ) { index, suggestion ->
                val chipCd = stringResource(R.string.offline_search_suggested_contact_cd, suggestion.displayName)
                PrivateSmsInteractiveRowSurface(
                    onClick = { onSelectContact(suggestion) },
                    shape = MaterialTheme.shapes.large,
                    role = Role.Button,
                    modifier =
                        Modifier
                            .widthIn(min = chipMinWidth, max = chipMaxWidth)
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = chipCd
                            }.testTag("suggested_contact_chip_$index"),
                ) {
                    Column(
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        ContactAvatar(
                            initials = suggestion.avatarInitials,
                            photoUri = suggestion.photoThumbnailUri,
                            baseSize = 40.dp,
                            maxFontScale = 1.3f,
                            maxDimensionPx = 128,
                            initialsTextStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = suggestion.displayName,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = labelMaxLines,
                            overflow = labelOverflow,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun LiveContactSuggestionsStrip(
    suggestions: List<SearchContactSuggestion>,
    onSelectContact: (SearchContactSuggestion) -> Unit,
    modifier: Modifier = Modifier,
    scopeHint: ContactSuggestionScopeHint? = null,
) {
    if (suggestions.isEmpty()) return
    val visibleSuggestions = suggestions.take(OfflineSearchViewModel.MAX_LIVE_MATCHING_CONTACTS)
    val availableWidth = currentChipAvailableWidth()
    val shouldWrap = shouldWrapChipLabel(availableWidth = availableWidth)
    val chipShape = if (shouldWrap) RoundedCornerShape(16.dp) else CircleShape
    val labelMaxLines = adaptiveMaxLines(standardMaxLines = 1, availableWidth = availableWidth)
    val labelOverflow = adaptiveTextOverflow(availableWidth = availableWidth)

    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("live_contact_suggestions_strip"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Text(
            text = stringResource(R.string.offline_search_live_contacts_header),
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )
        LazyRow(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(end = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            itemsIndexed(
                items = visibleSuggestions,
                key = { _, item -> "live_contact_${item.normalizedAddress.ifEmpty { item.address }}_${item.threadId}" },
            ) { index, suggestion ->
                val chipCd = stringResource(R.string.offline_search_live_contact_cd, suggestion.displayName)
                PrivateSmsInteractiveTonalSurface(
                    onClick = { onSelectContact(suggestion) },
                    shape = chipShape,
                    role = Role.Button,
                    modifier =
                        Modifier
                            .then(if (shouldWrap) Modifier.widthIn(max = availableWidth) else Modifier)
                            .heightIn(min = 48.dp)
                            .semantics(mergeDescendants = true) {
                                contentDescription = chipCd
                            }.testTag("live_contact_suggestion_$index"),
                ) {
                    Row(
                        modifier = Modifier.padding(start = 8.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ContactAvatar(
                            initials = suggestion.avatarInitials,
                            photoUri = suggestion.photoThumbnailUri,
                            baseSize = 28.dp,
                            maxFontScale = 1.25f,
                            maxDimensionPx = 96,
                            initialsTextStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        )
                        Text(
                            text = suggestion.displayName,
                            style = MaterialTheme.typography.labelLarge,
                            color = PrivateSmsInteractiveSurfaceDefaults.tonalContentColor(),
                            maxLines = labelMaxLines,
                            overflow = labelOverflow,
                            modifier = if (shouldWrap) Modifier else Modifier.widthIn(max = 160.dp),
                        )
                    }
                }
            }
        }
        if (scopeHint != null) {
            ContactSuggestionScopeHintText(
                scopeHint = scopeHint,
                testTag = "live_contact_suggestions_scope_hint",
            )
        }
    }
}

@Composable
internal fun FilterSheetContactAutocompleteList(
    suggestions: List<SearchContactSuggestion>,
    onSelectContact: (SearchContactSuggestion) -> Unit,
    modifier: Modifier = Modifier,
    scopeHint: ContactSuggestionScopeHint? = null,
) {
    if (suggestions.isEmpty() && scopeHint == null) return
    val availableWidth = currentChipAvailableWidth()
    val textMaxLines = adaptiveMaxLines(standardMaxLines = 1, availableWidth = availableWidth)
    val textOverflow = adaptiveTextOverflow(availableWidth = availableWidth)
    Column(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag("filter_sheet_contact_suggestions"),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (suggestions.isNotEmpty()) {
            Text(
                text = stringResource(R.string.offline_search_filter_sender_suggestions_header),
                style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { heading() },
            )
        }
        suggestions.forEachIndexed { index, suggestion ->
            PrivateSmsInteractiveRowSurface(
                onClick = { onSelectContact(suggestion) },
                role = Role.Button,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .semantics(mergeDescendants = true) {}
                        .testTag("filter_sheet_contact_suggestion_$index"),
            ) {
                Row(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    ContactAvatar(
                        initials = suggestion.avatarInitials,
                        photoUri = suggestion.photoThumbnailUri,
                        baseSize = 36.dp,
                        maxFontScale = 1.25f,
                        maxDimensionPx = 112,
                        initialsTextStyle = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.SemiBold),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = suggestion.displayName,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = textMaxLines,
                            overflow = textOverflow,
                        )
                        val subtitle = suggestion.subtitle
                        if (!subtitle.isNullOrBlank()) {
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = textMaxLines,
                                overflow = textOverflow,
                            )
                        }
                    }
                }
            }
        }
        if (scopeHint != null) {
            ContactSuggestionScopeHintText(
                scopeHint = scopeHint,
                testTag = "filter_sheet_contact_suggestions_scope_hint",
            )
        }
    }
}

@Composable
private fun ContactSuggestionScopeHintText(
    scopeHint: ContactSuggestionScopeHint,
    testTag: String,
) {
    val hintRes =
        when (scopeHint) {
            ContactSuggestionScopeHint.CONTACTS_PERMISSION_DENIED ->
                R.string.offline_search_contact_suggestions_hint_permission_denied
            ContactSuggestionScopeHint.FALLBACK_SCAN_CAP_REACHED ->
                R.string.offline_search_contact_suggestions_hint_scan_cap
        }
    Text(
        text = stringResource(hintRes),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.testTag(testTag),
    )
}
