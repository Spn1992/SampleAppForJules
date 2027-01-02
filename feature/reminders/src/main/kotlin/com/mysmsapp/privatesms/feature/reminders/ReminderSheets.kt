@file:Suppress("TooManyFunctions")

package com.mysmsapp.privatesms.feature.reminders

import androidx.annotation.StringRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusText
import com.mysmsapp.privatesms.core.designsystem.component.AccessibleInlineStatusTone
import com.mysmsapp.privatesms.core.designsystem.component.AdaptiveHeaderRow
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerModalTestTags
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerModals
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerSection
import com.mysmsapp.privatesms.core.designsystem.component.CustomDateTimePickerSectionTestTags
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterControls
import com.mysmsapp.privatesms.core.designsystem.component.DateTimeDeltaAdjusterTestTags
import com.mysmsapp.privatesms.core.designsystem.component.DestructiveActionConfirmDialog
import com.mysmsapp.privatesms.core.designsystem.component.MySmsModalBottomSheet
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionBlockedBanner
import com.mysmsapp.privatesms.core.designsystem.component.NotificationPermissionGuardState
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsLabeledTextField
import com.mysmsapp.privatesms.core.designsystem.component.PrivateSmsSingleSelectChipGroup
import com.mysmsapp.privatesms.core.designsystem.component.SingleSelectChipLayout
import com.mysmsapp.privatesms.core.designsystem.component.disclosureState
import com.mysmsapp.privatesms.core.designsystem.component.rememberCustomDateTimePickerState
import com.mysmsapp.privatesms.core.designsystem.component.shouldReflowAdaptiveLayout
import com.mysmsapp.privatesms.core.designsystem.theme.LocalPrivateSmsExtendedColors
import com.mysmsapp.privatesms.core.model.ReminderType
import com.mysmsapp.privatesms.core.security.FlagSecureScreenEffect
import java.math.BigDecimal
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

private val ReminderDateTimeDeltaAdjusterTestTags =
    DateTimeDeltaAdjusterTestTags(
        pickDateButton = "reminder_pick_date_button",
        pickTimeButton = "reminder_pick_time_button",
        minusDayButton = "reminder_custom_minus_1d",
        plusDayButton = "reminder_custom_plus_1d",
        minusHourButton = "reminder_custom_minus_1h",
        plusHourButton = "reminder_custom_plus_1h",
        minus15MinButton = "reminder_custom_minus_15m",
        plus15MinButton = "reminder_custom_plus_15m",
        minus1MinButton = "reminder_custom_minus_1m",
        plus1MinButton = "reminder_custom_plus_1m",
    )

private val ReminderCustomDateTimePickerModalTestTags =
    CustomDateTimePickerModalTestTags(
        dateConfirm = "reminder_date_picker_confirm",
        timeModal = "reminder_time_picker_modal",
        timeConfirm = "reminder_time_picker_confirm",
    )

private val SnoozeCustomDateTimePickerSectionTestTags =
    CustomDateTimePickerSectionTestTags(
        deltaAdjuster = ReminderDateTimeDeltaAdjusterTestTags,
        modals = ReminderCustomDateTimePickerModalTestTags,
        previewText = "snooze_custom_preview",
        pastTimeErrorText = "snooze_custom_past_error",
        confirmButton = "snooze_custom_confirm_button",
    )

internal enum class ReminderTimePreset(
    @StringRes val labelRes: Int,
) {
    KEEP_CURRENT(R.string.reminder_preset_keep_current),
    IN_ONE_HOUR(R.string.reminder_preset_in_one_hour),
    TONIGHT_8_PM(R.string.reminder_preset_tonight_8_pm),
    TOMORROW_9_AM(R.string.reminder_preset_tomorrow_9_am),
    CUSTOM(R.string.reminder_preset_custom),
}

internal enum class SnoozeDurationOption(
    @StringRes val labelRes: Int,
    val testTagSuffix: String,
    val durationMillis: Long?,
) {
    FIFTEEN_MINUTES(R.string.reminder_snooze_15m, "15m", 15L * 60_000L),
    ONE_HOUR(R.string.reminder_snooze_1h, "1h", 60L * 60_000L),
    THREE_HOURS(R.string.reminder_snooze_3h, "3h", 3L * 60L * 60_000L),
    TOMORROW_9_AM(R.string.reminder_snooze_tomorrow_9am, "tomorrow_9am", null),
    CUSTOM(R.string.reminder_snooze_custom, "custom", null),
}

private const val TRIGGER_TIME_PATTERN = "EEE, MMM d · h:mm a"

private val REMINDER_TRIGGER_TIME_FORMATTERS = ConcurrentHashMap<Locale, DateTimeFormatter>()

internal fun reminderTriggerTimeFormatter(locale: Locale = Locale.getDefault()): DateTimeFormatter =
    REMINDER_TRIGGER_TIME_FORMATTERS.computeIfAbsent(locale) {
        DateTimeFormatter.ofPattern(TRIGGER_TIME_PATTERN, it)
    }

internal fun formatReminderTriggerTimestamp(
    epochMillis: Long,
    zone: ZoneId = ZoneId.systemDefault(),
    locale: Locale = Locale.getDefault(),
): String =
    Instant
        .ofEpochMilli(epochMillis)
        .atZone(zone)
        .format(reminderTriggerTimeFormatter(locale))

private const val ONE_HOUR_MILLIS = 3_600_000L
private const val ONE_MINUTE_MILLIS = 60_000L
private const val PAISE_DECIMAL_SCALE = 2
private val BILL_AMOUNT_PATTERN = Regex("^(?:\\d+(?:,\\d+)*)(?:\\.\\d{1,2})?$|^\\.\\d{1,2}$")
private val MAX_BILL_AMOUNT_PAISE_DECIMAL = BigDecimal.valueOf(Long.MAX_VALUE)

internal sealed interface BillAmountParseResult {
    data object Empty : BillAmountParseResult

    data class Valid(
        val amountPaise: Long,
    ) : BillAmountParseResult

    data object Invalid : BillAmountParseResult

    data object Overflow : BillAmountParseResult
}

internal fun parseOptionalBillAmountPaise(input: String): BillAmountParseResult {
    val trimmed = input.trim()
    return when {
        trimmed.isEmpty() -> BillAmountParseResult.Empty
        !BILL_AMOUNT_PATTERN.matches(trimmed) -> BillAmountParseResult.Invalid
        else -> parseValidatedBillAmountDecimal(trimmed.replace(",", ""))
    }
}

private fun parseValidatedBillAmountDecimal(normalized: String): BillAmountParseResult {
    val decimal = runCatching { BigDecimal(normalized) }.getOrNull() ?: return BillAmountParseResult.Invalid
    if (decimal.compareTo(BigDecimal.ZERO) <= 0) return BillAmountParseResult.Invalid
    val paiseDecimal = decimal.movePointRight(PAISE_DECIMAL_SCALE)
    if (paiseDecimal.compareTo(MAX_BILL_AMOUNT_PAISE_DECIMAL) > 0) {
        return BillAmountParseResult.Overflow
    }
    val paise = runCatching { paiseDecimal.longValueExact() }.getOrNull()
    return when {
        paise == null -> BillAmountParseResult.Overflow
        paise > 0L -> BillAmountParseResult.Valid(paise)
        else -> BillAmountParseResult.Invalid
    }
}

@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long) -> Unit,
) {
    ReminderEditorBottomSheet(
        sheetTitle = sheetTitle,
        initialTitle = initialTitle,
        initialType = initialType,
        initialEventEpochMillis = initialEventEpochMillis,
        initialRecurrenceRule = null,
        nowProvider = nowProvider,
        onDismiss = onDismiss,
        onSave = { title, type, triggerMillis, _ -> onSave(title, type, triggerMillis) },
    )
}

@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    initialRecurrenceRule: String? = null,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long, String?) -> Unit,
) {
    ReminderEditorBottomSheet(
        sheetTitle = sheetTitle,
        initialTitle = initialTitle,
        initialType = initialType,
        initialEventEpochMillis = initialEventEpochMillis,
        initialRecurrenceRule = initialRecurrenceRule,
        initialAlertOffsetsMillis = listOf(0L),
        nowProvider = nowProvider,
        onDismiss = onDismiss,
        onSave = { title, type, triggerMillis, recurrenceRule, _ ->
            onSave(title, type, triggerMillis, recurrenceRule)
        },
    )
}

@Suppress("LongParameterList")
@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    initialRecurrenceRule: String? = null,
    initialAlertOffsetsMillis: List<Long> = listOf(0L),
    nowProvider: () -> Long = System::currentTimeMillis,
    zoneId: ZoneId = ZoneId.systemDefault(),
    notificationPermissionGuard: NotificationPermissionGuardState? = null,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long, String?, List<Long>) -> Unit,
) {
    ReminderEditorBottomSheet(
        sheetTitle = sheetTitle,
        initialTitle = initialTitle,
        initialType = initialType,
        initialEventEpochMillis = initialEventEpochMillis,
        initialRecurrenceRule = initialRecurrenceRule,
        initialAlertOffsetsMillis = initialAlertOffsetsMillis,
        initialProviderName = null,
        initialAmountPaise = null,
        isFinanceLocked = false,
        hidePassbookBalances = false,
        nowProvider = nowProvider,
        zoneId = zoneId,
        notificationPermissionGuard = notificationPermissionGuard,
        onDismiss = onDismiss,
        onSave = { title, type, triggerMillis, recurrenceRule, alertOffsetsMillis, _, _ ->
            onSave(title, type, triggerMillis, recurrenceRule, alertOffsetsMillis)
        },
    )
}

@Suppress("LongMethod", "CyclomaticComplexMethod", "LongParameterList")
@Composable
internal fun ReminderEditorBottomSheet(
    sheetTitle: String,
    initialTitle: String,
    initialType: ReminderType,
    initialEventEpochMillis: Long? = null,
    initialRecurrenceRule: String? = null,
    initialAlertOffsetsMillis: List<Long> = listOf(0L),
    initialProviderName: String? = null,
    initialAmountPaise: Long? = null,
    isFinanceLocked: Boolean = false,
    hidePassbookBalances: Boolean = false,
    nowProvider: () -> Long = System::currentTimeMillis,
    zoneId: ZoneId = ZoneId.systemDefault(),
    notificationPermissionGuard: NotificationPermissionGuardState? = null,
    onDismiss: () -> Unit,
    onSave: (String, ReminderType, Long, String?, List<Long>, String?, Long?) -> Unit,
) {
    val hasExistingTimestamp = initialEventEpochMillis != null && initialEventEpochMillis > 0L
    val normalizedInitialProvider = remember(initialProviderName) { initialProviderName?.trim().orEmpty() }
    val normalizedInitialAmountPaise = remember(initialAmountPaise) { initialAmountPaise?.takeIf { it > 0L } }
    val hasExistingBillAmount = normalizedInitialAmountPaise != null
    val isExistingAmountLocked = isFinanceLocked && hasExistingBillAmount
    val isLockedExistingBill = isExistingAmountLocked && initialType == ReminderType.BILL
    val isExistingAmountHidden = (isFinanceLocked || hidePassbookBalances) && hasExistingBillAmount
    val initialFormattedAmount =
        remember(normalizedInitialAmountPaise) {
            normalizedInitialAmountPaise?.let { formatMinorUnitsForDecimalInput(it) }.orEmpty()
        }
    val initialDisplayedAmount = if (isExistingAmountHidden) "" else initialFormattedAmount
    val normalizedInitialRecurrence =
        remember(initialRecurrenceRule) { ReminderRecurrencePreset.normalizeRule(initialRecurrenceRule) }
    val initialRecurrencePreset =
        remember(normalizedInitialRecurrence) { ReminderRecurrencePreset.fromRecurrenceRule(normalizedInitialRecurrence) }
    val normalizedInitialAlertsKey =
        remember(initialAlertOffsetsMillis) { ReminderAlertOffsetMath.serializeOffsets(initialAlertOffsetsMillis) }
    val hasNonDefaultRepeatOrAlerts =
        remember(normalizedInitialRecurrence, initialAlertOffsetsMillis) {
            normalizedInitialRecurrence != null ||
                ReminderAlertOffsetMath.normalizeOffsets(initialAlertOffsetsMillis) !=
                listOf(ReminderAlertOffsetPreset.AT_EVENT.offsetMillis)
        }
    val initialNowMillis = remember { nowProvider() }
    var validationNowMillis by remember { mutableLongStateOf(initialNowMillis) }
    val zone = remember(zoneId) { zoneId }
    val locale = LocalLocale.current.platformLocale
    val initialCustomSeedMillis =
        remember(initialEventEpochMillis, initialNowMillis, zone) {
            if (initialEventEpochMillis != null && initialEventEpochMillis > 0L) {
                initialEventEpochMillis
            } else {
                ReminderScheduleMath.computeTomorrowNineAmMillis(initialNowMillis, zone)
            }
        }
    val initialCustomZoned =
        remember(initialCustomSeedMillis, zone) {
            Instant.ofEpochMilli(initialCustomSeedMillis).atZone(zone)
        }

    var titleInput by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(initialTitle) }
    var titleDirty by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(false) }
    var billerInput by rememberSaveable(normalizedInitialProvider, initialEventEpochMillis) {
        mutableStateOf(normalizedInitialProvider)
    }
    var amountInput by rememberSaveable(initialDisplayedAmount, initialEventEpochMillis) {
        mutableStateOf(initialDisplayedAmount)
    }
    var amountDirty by rememberSaveable(initialDisplayedAmount, initialEventEpochMillis) {
        mutableStateOf(false)
    }
    var submitAttempted by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(false) }
    var selectedTypeName by rememberSaveable(initialType, initialEventEpochMillis) { mutableStateOf(initialType.name) }
    var selectedPresetName by rememberSaveable(initialEventEpochMillis) {
        mutableStateOf(
            if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT.name else ReminderTimePreset.TOMORROW_9_AM.name,
        )
    }
    var selectedRecurrenceName by rememberSaveable(normalizedInitialRecurrence, initialEventEpochMillis) {
        mutableStateOf(initialRecurrencePreset?.name)
    }
    var serializedAlertOffsets by rememberSaveable(normalizedInitialAlertsKey, initialEventEpochMillis) {
        mutableStateOf(normalizedInitialAlertsKey)
    }
    var isRepeatAndAlertsExpanded by rememberSaveable(
        normalizedInitialRecurrence,
        normalizedInitialAlertsKey,
        initialEventEpochMillis,
    ) {
        mutableStateOf(hasNonDefaultRepeatOrAlerts)
    }
    val customPickerState =
        rememberCustomDateTimePickerState(
            key = initialEventEpochMillis,
            initialSeedEpochMillis = initialCustomSeedMillis,
            nowProvider = nowProvider,
            zone = zone,
        )
    var showDiscardConfirmDialog by rememberSaveable(initialTitle, initialEventEpochMillis) { mutableStateOf(false) }

    LaunchedEffect(isExistingAmountHidden) {
        if (isExistingAmountHidden && !amountDirty) {
            amountInput = ""
        }
    }

    val initialPresetName =
        if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT.name else ReminderTimePreset.TOMORROW_9_AM.name
    val initialCustomEpochDay = initialCustomZoned.toLocalDate().toEpochDay()
    val initialCustomHour = initialCustomZoned.hour
    val initialCustomMinute = initialCustomZoned.minute

    val selectedAlertOffsetsMillis =
        remember(serializedAlertOffsets) {
            ReminderAlertOffsetMath.deserializeOffsets(serializedAlertOffsets)
        }

    val selectedType = runCatching { ReminderType.valueOf(selectedTypeName) }.getOrDefault(ReminderType.CUSTOM)
    val isBillTypeSelected = selectedType == ReminderType.BILL
    val billAmountParseResult =
        remember(amountInput) {
            parseOptionalBillAmountPaise(amountInput)
        }
    val isBillAmountValid =
        !isBillTypeSelected ||
            isExistingAmountLocked ||
            billAmountParseResult is BillAmountParseResult.Empty ||
            billAmountParseResult is BillAmountParseResult.Valid

    FlagSecureScreenEffect(
        enabled = isBillTypeSelected && (hasExistingBillAmount || amountInput.isNotBlank()),
    )
    val selectedPreset =
        runCatching { ReminderTimePreset.valueOf(selectedPresetName) }
            .getOrDefault(if (hasExistingTimestamp) ReminderTimePreset.KEEP_CURRENT else ReminderTimePreset.TOMORROW_9_AM)
    val selectedRecurrencePreset =
        selectedRecurrenceName?.let { name ->
            runCatching { ReminderRecurrencePreset.valueOf(name) }.getOrNull()
        }
    val resolvedRecurrenceRule =
        if (selectedRecurrencePreset != null) {
            selectedRecurrencePreset.rrule
        } else {
            normalizedInitialRecurrence
        }
    val availablePresets =
        remember(hasExistingTimestamp) {
            if (hasExistingTimestamp) {
                ReminderTimePreset.entries
            } else {
                ReminderTimePreset.entries.filter { it != ReminderTimePreset.KEEP_CURRENT }
            }
        }

    val effectiveNowMillis = maxOf(validationNowMillis, nowProvider())
    val triggerMillis =
        ReminderScheduleMath.computeEditorTriggerMillis(
            selectedPreset = selectedPreset,
            initialEventEpochMillis = initialEventEpochMillis,
            customEpochDay = customPickerState.epochDay,
            customHour = customPickerState.hour,
            customMinute = customPickerState.minute,
            nowMillis = effectiveNowMillis,
            zone = zone,
        )
    val resolvedAlertTriggers =
        remember(triggerMillis, selectedAlertOffsetsMillis) {
            ReminderAlertOffsetMath.computeTriggerEpochMillisList(triggerMillis, selectedAlertOffsetsMillis)
        }
    val upcomingAlertTriggers =
        remember(resolvedAlertTriggers, effectiveNowMillis) {
            resolvedAlertTriggers.filter { it > effectiveNowMillis }
        }
    val pastAlertCount = resolvedAlertTriggers.size - upcomingAlertTriggers.size
    val hasFutureAlertTrigger = upcomingAlertTriggers.isNotEmpty()
    val isPreservingExistingTimestamp = selectedPreset == ReminderTimePreset.KEEP_CURRENT && hasExistingTimestamp
    val alertsUnchanged = serializedAlertOffsets == normalizedInitialAlertsKey
    val isTimestampValid =
        (isPreservingExistingTimestamp && alertsUnchanged) ||
            (triggerMillis > effectiveNowMillis && hasFutureAlertTrigger)
    val hasUnsavedChanges =
        titleInput != initialTitle ||
            billerInput != normalizedInitialProvider ||
            amountInput != initialDisplayedAmount ||
            selectedTypeName != initialType.name ||
            selectedPresetName != initialPresetName ||
            selectedRecurrenceName != initialRecurrencePreset?.name ||
            serializedAlertOffsets != normalizedInitialAlertsKey ||
            (
                selectedPreset == ReminderTimePreset.CUSTOM &&
                    (
                        customPickerState.epochDay != initialCustomEpochDay ||
                            customPickerState.hour != initialCustomHour ||
                            customPickerState.minute != initialCustomMinute
                    )
            )
    val latestHasUnsavedChanges by rememberUpdatedState(hasUnsavedChanges)
    val latestHasInnerModal by rememberUpdatedState(customPickerState.hasOpenModal)
    val requestDismiss: () -> Unit = {
        if (!latestHasInnerModal) {
            if (latestHasUnsavedChanges) {
                showDiscardConfirmDialog = true
            } else {
                onDismiss()
            }
        }
    }
    MySmsModalBottomSheet(
        onDismissRequest = requestDismiss,
        confirmDismiss = {
            if (latestHasInnerModal || latestHasUnsavedChanges) {
                if (!latestHasInnerModal) {
                    showDiscardConfirmDialog = true
                }
                false
            } else {
                true
            }
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = "new_reminder_sheet",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 20.dp)
                    .padding(top = 4.dp, bottom = 8.dp),
        ) {
            SheetHeaderRow(title = sheetTitle, closeTestTag = "new_reminder_close_button", onDismiss = requestDismiss)
        }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp)
                    .padding(top = 4.dp, bottom = 12.dp)
                    .testTag("new_reminder_form_body"),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (notificationPermissionGuard != null && !notificationPermissionGuard.canPostNotifications) {
                NotificationPermissionBlockedBanner(
                    message = stringResource(R.string.reminders_notification_permission_blocked),
                    onOpenSettings = notificationPermissionGuard::openSettings,
                    bannerTestTag = RemindersTestTags.SHEET_NOTIFICATION_PERMISSION_BANNER,
                    settingsButtonTestTag = RemindersTestTags.SHEET_NOTIFICATION_PERMISSION_OPEN_SETTINGS_BUTTON,
                )
            }

            val showTitleError = (titleDirty || submitAttempted) && titleInput.isBlank()
            val titleErrorMessage =
                if (showTitleError) {
                    stringResource(R.string.reminder_sheet_title_required_error)
                } else {
                    null
                }
            PrivateSmsLabeledTextField(
                value = titleInput,
                onValueChange = {
                    titleInput = it
                    titleDirty = true
                },
                label = stringResource(R.string.reminder_sheet_title_label),
                placeholder = stringResource(R.string.reminder_sheet_title_placeholder),
                errorMessage = titleErrorMessage,
                errorTestTag = "new_reminder_title_error",
                singleLine = true,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag("new_reminder_title_input"),
            )

            ReminderTypeChipRow(
                selectedType = selectedType,
                onSelectType = { type ->
                    if (!isLockedExistingBill || type == ReminderType.BILL) {
                        selectedTypeName = type.name
                    }
                },
                lockToBill = isLockedExistingBill,
            )

            if (isBillTypeSelected) {
                ReminderBillMetadataSection(
                    billerInput = billerInput,
                    onBillerChange = { billerInput = it },
                    amountInput = amountInput,
                    onAmountChange = {
                        amountInput = it
                        amountDirty = true
                    },
                    billAmountParseResult = billAmountParseResult,
                    isExistingAmountLocked = isExistingAmountLocked,
                    isExistingAmountHidden = isExistingAmountHidden,
                )
            }

            ReminderPresetChipRow(
                presets = availablePresets,
                selectedPreset = selectedPreset,
                onSelectPreset = { selectedPresetName = it.name },
            )

            if (selectedPreset == ReminderTimePreset.CUSTOM) {
                DateTimeDeltaAdjusterControls(
                    onOpenDatePicker = { customPickerState.showDatePicker = true },
                    onOpenTimePicker = { customPickerState.showTimePicker = true },
                    onAdjustDelta = { deltaDays, deltaMinutes ->
                        customPickerState.adjustDelta(deltaDays = deltaDays, deltaMinutes = deltaMinutes, zone = zone)
                    },
                    testTags = ReminderDateTimeDeltaAdjusterTestTags,
                )
            }

            ReminderRepeatAndAlertsDisclosureSection(
                expanded = isRepeatAndAlertsExpanded,
                onToggleExpanded = { isRepeatAndAlertsExpanded = !isRepeatAndAlertsExpanded },
                selectedRecurrencePreset = selectedRecurrencePreset,
                resolvedRecurrenceRule = resolvedRecurrenceRule,
                onSelectRecurrencePreset = { selectedRecurrenceName = it.name },
                selectedAlertOffsetsMillis = selectedAlertOffsetsMillis,
                onToggleAlertOffset = { offsetMillis ->
                    val current = ReminderAlertOffsetMath.deserializeOffsets(serializedAlertOffsets)
                    val updated =
                        if (offsetMillis in current) {
                            if (current.size > 1) current - offsetMillis else current
                        } else {
                            current + offsetMillis
                        }
                    serializedAlertOffsets = ReminderAlertOffsetMath.serializeOffsets(updated)
                },
                onAddCustomAlertOffset = { customOffsetMillis ->
                    val current = ReminderAlertOffsetMath.deserializeOffsets(serializedAlertOffsets)
                    serializedAlertOffsets =
                        ReminderAlertOffsetMath.serializeOffsets(current + customOffsetMillis)
                },
            )
        }

        val nextUpcomingAlertFormatted =
            remember(upcomingAlertTriggers, zone, locale) {
                upcomingAlertTriggers.firstOrNull()?.let { formatReminderTriggerTimestamp(it, zone, locale) }
            }
        val previewText =
            when {
                nextUpcomingAlertFormatted == null ->
                    stringResource(R.string.reminder_sheet_all_alerts_past_preview)
                upcomingAlertTriggers.size > 1 && pastAlertCount > 0 ->
                    stringResource(
                        R.string.reminder_sheet_multi_upcoming_with_past_format,
                        upcomingAlertTriggers.size,
                        nextUpcomingAlertFormatted,
                        pastAlertCount,
                    )
                upcomingAlertTriggers.size > 1 ->
                    stringResource(
                        R.string.reminder_sheet_multi_alerts_format,
                        upcomingAlertTriggers.size,
                        nextUpcomingAlertFormatted,
                    )
                pastAlertCount > 0 ->
                    stringResource(
                        R.string.reminder_sheet_single_upcoming_with_past_format,
                        nextUpcomingAlertFormatted,
                        pastAlertCount,
                    )
                else ->
                    stringResource(R.string.reminder_sheet_rings_at_format, nextUpcomingAlertFormatted)
            }

        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .imePadding()
                    .navigationBarsPadding()
                    .testTag("new_reminder_sticky_footer"),
        ) {
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Column(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                AccessibleInlineStatusText(
                    text = previewText,
                    tone = AccessibleInlineStatusTone.Neutral,
                    modifier = Modifier.testTag("new_reminder_trigger_preview"),
                )

                if (!isTimestampValid) {
                    Text(
                        text = stringResource(R.string.reminder_sheet_past_time_error),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                        modifier =
                            Modifier
                                .semantics { liveRegion = LiveRegionMode.Assertive }
                                .testTag("new_reminder_past_time_error"),
                    )
                }

                Button(
                    onClick = {
                        submitAttempted = true
                        if (titleInput.isBlank() || !isBillAmountValid) return@Button
                        val saveNowMillis = nowProvider()
                        validationNowMillis = saveNowMillis
                        val resolvedTriggerMillis =
                            ReminderScheduleMath.computeEditorTriggerMillis(
                                selectedPreset = selectedPreset,
                                initialEventEpochMillis = initialEventEpochMillis,
                                customEpochDay = customPickerState.epochDay,
                                customHour = customPickerState.hour,
                                customMinute = customPickerState.minute,
                                nowMillis = saveNowMillis,
                                zone = zone,
                            )
                        val preserveExisting = isPreservingExistingTimestamp && alertsUnchanged
                        val saveAlertTriggers =
                            ReminderAlertOffsetMath.computeTriggerEpochMillisList(
                                eventEpochMillis = resolvedTriggerMillis,
                                offsetsMillis = selectedAlertOffsetsMillis,
                            )
                        val hasFutureSaveTrigger =
                            resolvedTriggerMillis > saveNowMillis && saveAlertTriggers.any { it > saveNowMillis }
                        if (preserveExisting || hasFutureSaveTrigger) {
                            val trimmedTitle = titleInput.trim()
                            val effectiveSelectedType =
                                if (isLockedExistingBill) ReminderType.BILL else selectedType
                            val resolvedProviderName =
                                when {
                                    isLockedExistingBill -> normalizedInitialProvider.takeIf { it.isNotBlank() }
                                    isBillTypeSelected -> billerInput.trim().takeIf { it.isNotBlank() }
                                    initialType == ReminderType.BILL -> null
                                    else -> normalizedInitialProvider.takeIf { it.isNotBlank() }
                                }
                            val resolvedAmountPaise =
                                when {
                                    isExistingAmountLocked -> normalizedInitialAmountPaise
                                    !isBillTypeSelected ->
                                        if (initialType == ReminderType.BILL) null else normalizedInitialAmountPaise
                                    billAmountParseResult is BillAmountParseResult.Valid ->
                                        billAmountParseResult.amountPaise
                                    billAmountParseResult is BillAmountParseResult.Empty ->
                                        if (isExistingAmountHidden) normalizedInitialAmountPaise else null
                                    else -> null
                                }
                            val performSave = {
                                onSave(
                                    trimmedTitle,
                                    effectiveSelectedType,
                                    resolvedTriggerMillis,
                                    resolvedRecurrenceRule,
                                    selectedAlertOffsetsMillis,
                                    resolvedProviderName,
                                    resolvedAmountPaise,
                                )
                            }
                            if (notificationPermissionGuard != null) {
                                notificationPermissionGuard.requestPermission { _ ->
                                    performSave()
                                }
                            } else {
                                performSave()
                            }
                        }
                    },
                    enabled = isTimestampValid,
                    shape = CircleShape,
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .testTag("new_reminder_save_button"),
                ) {
                    Text(stringResource(R.string.reminder_sheet_save_cta))
                }
            }
        }
    }

    CustomDateTimePickerModals(
        state = customPickerState,
        testTags = ReminderCustomDateTimePickerModalTestTags,
    )

    if (showDiscardConfirmDialog) {
        DestructiveActionConfirmDialog(
            title = stringResource(R.string.reminder_editor_discard_title),
            impactSummary = stringResource(R.string.reminder_editor_discard_body),
            confirmLabel = stringResource(R.string.reminder_editor_discard_confirm_cta),
            cancelLabel = stringResource(R.string.reminder_editor_discard_keep_cta),
            dialogTestTag = "reminder_editor_discard_dialog",
            confirmTestTag = "reminder_editor_discard_confirm_button",
            dismissTestTag = "reminder_editor_discard_keep_button",
            onConfirm = {
                showDiscardConfirmDialog = false
                onDismiss()
            },
            onDismiss = { showDiscardConfirmDialog = false },
        )
    }
}

@Composable
internal fun SnoozeDurationBottomSheet(
    reminderTitle: String,
    nowProvider: () -> Long = System::currentTimeMillis,
    onDismiss: () -> Unit,
    onSelectSnooze: (durationMillis: Long, summaryLabel: String) -> Unit,
) {
    val zone = remember { ZoneId.systemDefault() }
    val locale = LocalLocale.current.platformLocale
    val formatTargetTime =
        remember(locale) {
            { epochMillis: Long, targetZone: ZoneId ->
                formatReminderTriggerTimestamp(epochMillis, targetZone, locale)
            }
        }
    var showCustomPicker by rememberSaveable { mutableStateOf(false) }
    val customPickerState =
        rememberCustomDateTimePickerState(
            nowProvider = nowProvider,
            zone = zone,
        )

    MySmsModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLowest,
        testTag = "snooze_duration_sheet",
        scrollable = false,
    ) {
        Column(
            modifier =
                Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .imePadding()
                    .navigationBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SheetHeaderRow(
                title = stringResource(R.string.reminder_snooze_title),
                closeTestTag = "snooze_sheet_close_button",
                onDismiss = onDismiss,
            )
            Text(
                text = reminderTitle,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            val extended = LocalPrivateSmsExtendedColors.current
            SnoozeDurationOption.entries.forEach { option ->
                val optionLabel = stringResource(option.labelRes)
                OutlinedButton(
                    onClick = {
                        when (option) {
                            SnoozeDurationOption.CUSTOM -> showCustomPicker = !showCustomPicker
                            SnoozeDurationOption.TOMORROW_9_AM -> {
                                val nowMillis = nowProvider()
                                val target = ReminderScheduleMath.computeTomorrowNineAmMillis(nowMillis, zone)
                                val duration = (target - nowMillis).coerceAtLeast(ONE_MINUTE_MILLIS)
                                onSelectSnooze(duration, optionLabel)
                            }
                            else -> onSelectSnooze(option.durationMillis ?: ONE_HOUR_MILLIS, optionLabel)
                        }
                    },
                    shape = CircleShape,
                    border = BorderStroke(1.dp, extended.controlBorder),
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .let { base ->
                                if (option == SnoozeDurationOption.CUSTOM) {
                                    base.disclosureState(expanded = showCustomPicker)
                                } else {
                                    base
                                }
                            }.testTag("snooze_option_${option.testTagSuffix}"),
                ) {
                    Text(optionLabel, style = MaterialTheme.typography.labelLarge)
                }
            }

            if (showCustomPicker) {
                CustomDateTimePickerSection(
                    formatTargetTime = formatTargetTime,
                    previewText = { formattedCustom ->
                        stringResource(R.string.reminder_snooze_until_format, formattedCustom)
                    },
                    pastTimeErrorText = stringResource(R.string.reminder_snooze_past_error),
                    confirmButtonLabel = stringResource(R.string.reminder_snooze_custom_confirm),
                    onConfirm = { targetEpochMillis, confirmNowMillis ->
                        val duration = (targetEpochMillis - confirmNowMillis).coerceAtLeast(ONE_MINUTE_MILLIS)
                        onSelectSnooze(duration, formatReminderTriggerTimestamp(targetEpochMillis, zone, locale))
                    },
                    nowProvider = nowProvider,
                    zone = zone,
                    state = customPickerState,
                    verticalSpacing = 10.dp,
                    testTags = SnoozeCustomDateTimePickerSectionTestTags,
                )
            }
        }
    }
}

@Composable
private fun SheetHeaderRow(
    title: String,
    closeTestTag: String,
    onDismiss: () -> Unit,
) {
    AdaptiveHeaderRow(
        titleContent = { titleModifier ->
            Text(
                text = title,
                style = MaterialTheme.typography.titleLarge,
                color = MaterialTheme.colorScheme.onSurface,
                modifier = titleModifier.semantics { heading() },
            )
        },
        trailingContent = {
            IconButton(
                onClick = onDismiss,
                modifier =
                    Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .testTag(closeTestTag),
            ) {
                Icon(
                    imageVector = Icons.Filled.Close,
                    contentDescription = stringResource(R.string.reminder_sheet_close_cd_format, title),
                )
            }
        },
    )
}

@Suppress("LongParameterList")
@Composable
private fun ReminderBillMetadataSection(
    billerInput: String,
    onBillerChange: (String) -> Unit,
    amountInput: String,
    onAmountChange: (String) -> Unit,
    billAmountParseResult: BillAmountParseResult,
    isExistingAmountLocked: Boolean,
    isExistingAmountHidden: Boolean,
) {
    val billAmountErrorMessage =
        if (isExistingAmountLocked) {
            null
        } else {
            when (billAmountParseResult) {
                BillAmountParseResult.Invalid ->
                    stringResource(R.string.reminder_sheet_bill_amount_error_invalid)
                BillAmountParseResult.Overflow ->
                    stringResource(R.string.reminder_sheet_bill_amount_error_overflow)
                BillAmountParseResult.Empty,
                is BillAmountParseResult.Valid,
                -> null
            }
        }
    val billAmountHelperText =
        when {
            isExistingAmountLocked -> stringResource(R.string.reminder_sheet_bill_amount_locked_helper)
            isExistingAmountHidden -> stringResource(R.string.reminder_sheet_bill_amount_hidden_helper)
            else -> null
        }
    val hiddenPlaceholderText = stringResource(R.string.reminder_sheet_bill_amount_hidden_placeholder)
    val hiddenPlaceholderCd = stringResource(R.string.reminder_sheet_bill_amount_hidden_cd)

    val billerField: @Composable (Modifier) -> Unit = { fieldModifier ->
        PrivateSmsLabeledTextField(
            value = billerInput,
            onValueChange = onBillerChange,
            label = stringResource(R.string.reminder_sheet_biller_label),
            placeholder = stringResource(R.string.reminder_sheet_biller_placeholder),
            enabled = !isExistingAmountLocked,
            singleLine = true,
            modifier =
                fieldModifier
                    .heightIn(min = 48.dp)
                    .testTag("new_reminder_biller_input"),
        )
    }

    val amountField: @Composable (Modifier) -> Unit = { fieldModifier ->
        PrivateSmsLabeledTextField(
            value = amountInput,
            onValueChange = onAmountChange,
            label = stringResource(R.string.reminder_sheet_bill_amount_label),
            placeholder =
                if (isExistingAmountHidden) {
                    null
                } else {
                    stringResource(R.string.reminder_sheet_bill_amount_placeholder)
                },
            placeholderContent =
                if (isExistingAmountHidden) {
                    {
                        Text(
                            text = hiddenPlaceholderText,
                            modifier = Modifier.semantics { contentDescription = hiddenPlaceholderCd },
                        )
                    }
                } else {
                    null
                },
            supportingText = billAmountHelperText,
            supportingTextModifier =
                if (billAmountHelperText != null) {
                    Modifier.testTag("new_reminder_bill_amount_helper")
                } else {
                    Modifier
                },
            enabled = !isExistingAmountLocked,
            isError = billAmountErrorMessage != null,
            errorMessage = billAmountErrorMessage,
            errorContent =
                billAmountErrorMessage?.let { message ->
                    { _ ->
                        Text(
                            text = message,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                            modifier =
                                Modifier
                                    .semantics { liveRegion = LiveRegionMode.Assertive }
                                    .testTag("new_reminder_bill_amount_error"),
                        )
                    }
                },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
            modifier =
                fieldModifier
                    .heightIn(min = 48.dp)
                    .testTag("new_reminder_bill_amount_input"),
        )
    }

    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val shouldStack =
            shouldReflowAdaptiveLayout(
                maxWidth = maxWidth,
                fontScale = fontScale,
                minWidthForInline = 320.dp,
            )
        if (shouldStack) {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                billerField(Modifier.fillMaxWidth())
                amountField(Modifier.fillMaxWidth())
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                billerField(Modifier.weight(1f))
                amountField(Modifier.weight(1f))
            }
        }
    }
}

@Suppress("LongParameterList")
@Composable
private fun ReminderRepeatAndAlertsDisclosureSection(
    expanded: Boolean,
    onToggleExpanded: () -> Unit,
    selectedRecurrencePreset: ReminderRecurrencePreset?,
    resolvedRecurrenceRule: String?,
    onSelectRecurrencePreset: (ReminderRecurrencePreset) -> Unit,
    selectedAlertOffsetsMillis: List<Long>,
    onToggleAlertOffset: (Long) -> Unit,
    onAddCustomAlertOffset: (Long) -> Unit,
) {
    val extended = LocalPrivateSmsExtendedColors.current
    val repeatSummary =
        when {
            selectedRecurrencePreset != null -> stringResource(selectedRecurrencePreset.labelRes)
            resolvedRecurrenceRule != null -> stringResource(R.string.reminder_repeat_custom)
            else -> stringResource(R.string.reminder_repeat_none)
        }
    val alertsSummary =
        selectedAlertOffsetsMillis
            .map { offsetMillis -> formatAlertOffsetLabel(offsetMillis) }
            .joinToString(separator = ", ")
    val summaryText =
        stringResource(
            R.string.reminder_sheet_repeat_alerts_summary_format,
            repeatSummary,
            alertsSummary,
        )

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            onClick = onToggleExpanded,
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(1.dp, extended.controlBorder),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .semantics { role = Role.Button }
                    .disclosureState(expanded = expanded)
                    .testTag("new_reminder_repeat_alerts_toggle"),
        ) {
            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = stringResource(R.string.reminder_sheet_repeat_alerts_title),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface,
                    )
                    Text(
                        text = summaryText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.testTag("new_reminder_repeat_alerts_summary"),
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        if (expanded) {
            ReminderRecurrenceChipRow(
                selectedPreset = selectedRecurrencePreset,
                onSelectPreset = onSelectRecurrencePreset,
            )
            ReminderAlertOffsetsSection(
                selectedOffsetsMillis = selectedAlertOffsetsMillis,
                onToggleOffset = onToggleAlertOffset,
                onAddCustomOffset = onAddCustomAlertOffset,
            )
        }
    }
}

@Composable
private fun ReminderTypeChipRow(
    selectedType: ReminderType,
    onSelectType: (ReminderType) -> Unit,
    lockToBill: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.reminder_sheet_type_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("new_reminder_type_section_header"),
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            verticalSpacing = 4.dp,
        ) {
            listOf(
                ReminderType.CUSTOM to R.string.reminder_type_custom,
                ReminderType.BILL to R.string.reminder_type_bill,
                ReminderType.TRAVEL to R.string.reminder_type_travel,
                ReminderType.DELIVERY to R.string.reminder_type_delivery,
                ReminderType.EVENT to R.string.reminder_type_event,
                ReminderType.APPOINTMENT to R.string.reminder_type_appointment,
            ).forEach { (type, labelRes) ->
                val selected = selectedType == type
                val chipEnabled = !lockToBill || type == ReminderType.BILL
                RadioChip(
                    selected = selected,
                    onClick = { onSelectType(type) },
                    label = { Text(stringResource(labelRes)) },
                    enabled = chipEnabled,
                    modifier = Modifier.testTag("new_reminder_type_${type.name}"),
                )
            }
        }
    }
}

@Composable
private fun ReminderPresetChipRow(
    presets: List<ReminderTimePreset>,
    selectedPreset: ReminderTimePreset,
    onSelectPreset: (ReminderTimePreset) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = stringResource(R.string.reminder_sheet_time_label),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier =
                Modifier
                    .semantics { heading() }
                    .testTag("new_reminder_time_section_header"),
        )
        PrivateSmsSingleSelectChipGroup(
            layout = SingleSelectChipLayout.FlowWrap,
            verticalSpacing = 4.dp,
        ) {
            presets.forEach { preset ->
                val selected = selectedPreset == preset
                RadioChip(
                    selected = selected,
                    onClick = { onSelectPreset(preset) },
                    label = { Text(stringResource(preset.labelRes)) },
                    modifier = Modifier.testTag("new_reminder_preset_${preset.name}"),
                )
            }
        }
    }
}

private object ReminderScheduleMath {
    @Suppress("LongParameterList")
    fun computeEditorTriggerMillis(
        selectedPreset: ReminderTimePreset,
        initialEventEpochMillis: Long?,
        customEpochDay: Long,
        customHour: Int,
        customMinute: Int,
        nowMillis: Long,
        zone: ZoneId,
    ): Long {
        val nowZoned = Instant.ofEpochMilli(nowMillis).atZone(zone)
        return when (selectedPreset) {
            ReminderTimePreset.KEEP_CURRENT -> initialEventEpochMillis ?: computeTomorrowNineAmMillis(nowMillis, zone)
            ReminderTimePreset.IN_ONE_HOUR -> nowMillis + ONE_HOUR_MILLIS
            ReminderTimePreset.TONIGHT_8_PM -> {
                val tonight = nowZoned.toLocalDate().atTime(20, 0).atZone(zone)
                if (tonight.toInstant().toEpochMilli() > nowMillis + ONE_MINUTE_MILLIS) {
                    tonight.toInstant().toEpochMilli()
                } else {
                    tonight.plusDays(1).toInstant().toEpochMilli()
                }
            }
            ReminderTimePreset.TOMORROW_9_AM -> computeTomorrowNineAmMillis(nowMillis, zone)
            ReminderTimePreset.CUSTOM ->
                LocalDate
                    .ofEpochDay(customEpochDay)
                    .atTime(LocalTime.of(customHour.coerceIn(0, 23), customMinute.coerceIn(0, 59)))
                    .atZone(zone)
                    .toInstant()
                    .toEpochMilli()
        }
    }

    fun computeTomorrowNineAmMillis(
        nowMillis: Long,
        zone: ZoneId,
    ): Long =
        Instant
            .ofEpochMilli(nowMillis)
            .atZone(zone)
            .toLocalDate()
            .plusDays(1)
            .atTime(9, 0)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()
}
