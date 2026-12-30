package com.mysmsapp.privatesms.feature.compose

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.decodeSampledLocalImage
import com.mysmsapp.privatesms.core.designsystem.component.decorativeSemantics
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

data class SelectedRecipientChip(
    val phoneNumber: String,
    val displayName: String? = null,
    val photoThumbnailUri: String? = null,
) {
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: phoneNumber

    val initials: String
        get() = ContactSummary.computeContactInitials(label)
}

internal object ComposeRecipientChipHelpers {
    private val delimiterChars = charArrayOf(',', ';', '\n')

    fun normalizeKey(value: String): String {
        val digits = value.filter { it.isDigit() }
        return if (digits.length >= 7) digits.takeLast(10) else value.trim().lowercase(Locale.ROOT)
    }

    fun formatRecipientsString(
        chips: List<SelectedRecipientChip>,
        query: String,
    ): String {
        val tokens = ArrayList<String>(chips.size + 1)
        val seenKeys = HashSet<String>(chips.size + 1)
        for (chip in chips) {
            val number = chip.phoneNumber.trim()
            if (number.isEmpty()) continue
            val key = normalizeKey(number)
            if (seenKeys.add(key)) {
                tokens += number
            }
        }
        val trimmedQuery = query.trim()
        if (trimmedQuery.isNotEmpty() && seenKeys.add(normalizeKey(trimmedQuery))) {
            tokens += trimmedQuery
        }
        return tokens.joinToString(", ")
    }

    fun parseChipsFromString(rawRecipients: String): List<SelectedRecipientChip> {
        if (rawRecipients.isBlank()) return emptyList()
        val chips = ArrayList<SelectedRecipientChip>()
        val seenKeys = HashSet<String>()
        for (part in rawRecipients.split(',', ';', '\n')) {
            val cleaned = part.trim()
            if (cleaned.isEmpty()) continue
            val key = normalizeKey(cleaned)
            if (seenKeys.add(key)) {
                chips += SelectedRecipientChip(phoneNumber = cleaned)
            }
        }
        return chips
    }

    fun addChipIfAbsent(
        existing: List<SelectedRecipientChip>,
        newChip: SelectedRecipientChip,
    ): List<SelectedRecipientChip> {
        val cleanedNumber = newChip.phoneNumber.trim()
        if (cleanedNumber.isEmpty()) return existing
        val normalizedNew = normalizeKey(cleanedNumber)
        val existingIndex = existing.indexOfFirst { normalizeKey(it.phoneNumber) == normalizedNew }
        if (existingIndex >= 0) {
            val current = existing[existingIndex]
            val enrichedName = current.displayName?.takeIf { it.isNotBlank() } ?: newChip.displayName
            val enrichedPhoto = current.photoThumbnailUri?.takeIf { it.isNotBlank() } ?: newChip.photoThumbnailUri
            if (enrichedName == current.displayName && enrichedPhoto == current.photoThumbnailUri) {
                return existing
            }
            return existing.toMutableList().apply {
                this[existingIndex] =
                    current.copy(
                        displayName = enrichedName,
                        photoThumbnailUri = enrichedPhoto,
                    )
            }
        }
        return existing + newChip.copy(phoneNumber = cleanedNumber)
    }

    fun removeChip(
        existing: List<SelectedRecipientChip>,
        phoneNumber: String,
    ): List<SelectedRecipientChip> {
        val targetKey = normalizeKey(phoneNumber)
        return existing.filterNot { normalizeKey(it.phoneNumber) == targetKey }
    }

    /**
     * Processes typed or pasted text in the inline recipient query field.
     * Any tokens terminated by `,`, `;`, or newline are committed into [SelectedRecipientChip]s,
     * leaving the remaining tail as the active search query.
     */
    fun applyQueryInput(
        existingChips: List<SelectedRecipientChip>,
        rawInput: String,
    ): Pair<List<SelectedRecipientChip>, String> {
        if (rawInput.indexOfAny(delimiterChars) < 0) {
            return existingChips to rawInput
        }
        val parts = rawInput.split(*delimiterChars)
        var chips = existingChips
        for (index in 0 until parts.lastIndex) {
            val token = parts[index].trim()
            if (token.isNotEmpty()) {
                chips = addChipIfAbsent(chips, SelectedRecipientChip(phoneNumber = token))
            }
        }
        val trailing = parts.last().trimStart()
        return chips to trailing
    }

    fun filterUnselectedSuggestions(
        suggestions: List<ContactSummary>,
        selectedRecipients: List<SelectedRecipientChip>,
    ): List<ContactSummary> {
        if (suggestions.isEmpty() || selectedRecipients.isEmpty()) return suggestions
        val selectedKeys = selectedRecipients.mapTo(HashSet(selectedRecipients.size)) { normalizeKey(it.phoneNumber) }
        return suggestions.filterNot { suggestion -> normalizeKey(suggestion.phoneNumber) in selectedKeys }
    }

    fun mergeSelectedChips(chips: List<SelectedRecipientChip>): List<SelectedRecipientChip> {
        if (chips.isEmpty()) return emptyList()
        var merged = emptyList<SelectedRecipientChip>()
        for (chip in chips) {
            merged = addChipIfAbsent(merged, chip)
        }
        return merged
    }
}

@Composable
@Suppress("LongParameterList")
internal fun ComposeRecipientChipsField(
    selectedRecipients: List<SelectedRecipientChip>,
    queryText: String,
    isEditingScheduledSms: Boolean,
    isError: Boolean,
    onQueryChange: (String) -> Unit,
    onCommitQuery: () -> Unit,
    onRemoveRecipient: (String) -> Unit,
    onPickContactClick: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenGroupsClick: (() -> Unit)? = null,
    errorMessage: String? = null,
    isLocked: Boolean = isEditingScheduledSms,
) {
    val colors = MaterialTheme.colorScheme
    val borderColor = if (isError) colors.error else colors.outline
    val recipientsInputCd = stringResource(R.string.compose_recipients_input_cd)
    val fallbackErrorText = stringResource(R.string.compose_recipients_invalid_fallback_error)
    val resolvedErrorText =
        errorMessage?.takeIf { it.isNotBlank() }
            ?: if (isError) fallbackErrorText else null

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        color = colors.surface,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.compose_recipients_label),
                style = MaterialTheme.typography.labelSmall,
                color = if (isError) colors.error else colors.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    selectedRecipients.forEachIndexed { index, chip ->
                        ComposeRecipientInputChip(
                            chip = chip,
                            index = index,
                            removable = !isLocked,
                            onRemove = { onRemoveRecipient(chip.phoneNumber) },
                        )
                    }

                    Box(
                        modifier =
                            Modifier
                                .widthIn(min = 120.dp)
                                .heightIn(min = 48.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (queryText.isEmpty() && selectedRecipients.isEmpty()) {
                            Text(
                                text = stringResource(R.string.compose_recipients_placeholder),
                                style = MaterialTheme.typography.bodyLarge,
                                color = colors.onSurfaceVariant,
                            )
                        } else if (queryText.isEmpty() && !isLocked) {
                            Text(
                                text = stringResource(R.string.compose_add_another_recipient_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = colors.onSurfaceVariant,
                            )
                        }
                        BasicTextField(
                            value = queryText,
                            onValueChange = { next ->
                                if (!isLocked) {
                                    onQueryChange(next)
                                }
                            },
                            readOnly = isLocked,
                            singleLine = true,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface),
                            cursorBrush = SolidColor(colors.primary),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                            keyboardActions = KeyboardActions(onDone = { onCommitQuery() }),
                            modifier =
                                Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .padding(vertical = 12.dp)
                                    .semantics {
                                        contentDescription = recipientsInputCd
                                        if (resolvedErrorText != null) {
                                            error(resolvedErrorText)
                                        }
                                        if (selectedRecipients.isNotEmpty()) {
                                            text =
                                                AnnotatedString(
                                                    selectedRecipients.joinToString(separator = ", ") {
                                                        it.phoneNumber
                                                    },
                                                )
                                        }
                                    }.testTag(ComposeTestTags.RECIPIENTS_INPUT),
                        )
                    }
                }

                if (!isLocked) {
                    if (onOpenGroupsClick != null) {
                        IconButton(
                            onClick = onOpenGroupsClick,
                            modifier =
                                Modifier
                                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                    .testTag(ComposeTestTags.GROUPS_BUTTON),
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Groups,
                                contentDescription = stringResource(R.string.compose_groups_button_cd),
                                tint = colors.primary,
                            )
                        }
                    }
                    IconButton(
                        onClick = onPickContactClick,
                        modifier =
                            Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .testTag(ComposeTestTags.PICK_CONTACT_BUTTON),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.PersonAdd,
                            contentDescription = stringResource(R.string.compose_pick_contact_cd),
                            tint = colors.primary,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ComposeRecipientInputChip(
    chip: SelectedRecipientChip,
    index: Int,
    removable: Boolean,
    onRemove: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val removeCd = stringResource(R.string.compose_remove_recipient_cd, chip.label)
    Surface(
        shape = InputChipDefaults.shape,
        color = colors.surfaceContainerLow,
        border = BorderStroke(1.dp, LocalPrivateSmsExtendedColors.current.controlBorder),
        modifier =
            Modifier
                .heightIn(min = 48.dp)
                .testTag(ComposeTestTags.recipientChip(index)),
    ) {
        Row(
            modifier =
                Modifier.padding(
                    start = 8.dp,
                    end = if (removable) 0.dp else 12.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ComposeContactAvatar(
                initials = chip.initials,
                photoUri = chip.photoThumbnailUri,
                baseSize = 24.dp,
                maxFontScale = 2f,
                maxDimensionPx = 96,
                initialsTextStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
            )
            Text(
                text = chip.label,
                style = MaterialTheme.typography.labelLarge,
                color = colors.onSurface,
                modifier =
                    Modifier
                        .weight(1f, fill = false)
                        .padding(vertical = 8.dp),
            )
            if (removable) {
                IconButton(
                    onClick = onRemove,
                    modifier =
                        Modifier
                            .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                            .testTag(ComposeTestTags.recipientChipRemove(index)),
                ) {
                    Icon(
                        imageVector = Icons.Filled.Close,
                        contentDescription = removeCd,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun ComposeContactAvatar(
    initials: String,
    photoUri: String?,
    baseSize: Dp,
    maxFontScale: Float,
    maxDimensionPx: Int,
    initialsTextStyle: TextStyle,
) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val bitmap by produceState<ImageBitmap?>(initialValue = null, key1 = photoUri, key2 = maxDimensionPx) {
        value =
            if (photoUri.isNullOrBlank()) {
                null
            } else {
                withContext(Dispatchers.IO) {
                    decodeSampledLocalImage(context, photoUri, maxDimensionPx = maxDimensionPx)
                }
            }
    }

    val avatarSize = baseSize * LocalDensity.current.fontScale.coerceIn(1f, maxFontScale)
    Box(
        modifier =
            Modifier
                .size(avatarSize)
                .clip(CircleShape)
                .background(colors.secondaryContainer)
                .decorativeSemantics(),
        contentAlignment = Alignment.Center,
    ) {
        val loaded = bitmap
        if (loaded != null) {
            Image(
                bitmap = loaded,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Text(
                text = initials,
                style = initialsTextStyle,
                color = colors.primary,
                maxLines = 1,
            )
        }
    }
}
