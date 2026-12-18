package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.BatteryChargingFull
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.model.OemSkin
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Inject
import javax.inject.Singleton

object SettingsWaveD9TestTags {
    const val BATTERY_EXEMPTION_CARD = "settings_battery_exemption_card"
    const val BATTERY_STATUS_BADGE = "settings_battery_status_badge"
    const val BATTERY_OPEN_SETTINGS_BUTTON = "settings_battery_open_settings_button"
    const val QUICK_REPLIES_CARD = "settings_quick_replies_card"
    const val QUICK_REPLIES_MANAGE_BUTTON = "settings_quick_replies_manage_button"
    const val QUICK_REPLIES_ADD_BUTTON = "settings_quick_replies_add_button"
    const val QUICK_REPLIES_RESET_BUTTON = "settings_quick_replies_reset_button"
    const val QUICK_REPLIES_DIALOG_INPUT = "settings_quick_replies_dialog_input"
    const val QUICK_REPLIES_DIALOG_SAVE_BUTTON = "settings_quick_replies_dialog_save_button"
    const val QUICK_REPLIES_DIALOG_CANCEL_BUTTON = "settings_quick_replies_dialog_cancel_button"

    fun batteryOemOption(skin: OemSkin): String = "settings_battery_oem_${skin.name.lowercase()}"

    fun quickReplyEditButton(index: Int): String = "settings_quick_reply_edit_$index"

    fun quickReplyDeleteButton(index: Int): String = "settings_quick_reply_delete_$index"
}

enum class BatteryOptimizationStatus {
    EXEMPTED,
    RESTRICTED,
    UNKNOWN,
}

interface BatteryOptimizationChecker {
    fun checkStatus(): BatteryOptimizationStatus
}

@Singleton
class AndroidBatteryOptimizationChecker
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : BatteryOptimizationChecker {
        override fun checkStatus(): BatteryOptimizationStatus =
            evaluate(
                sdkInt = Build.VERSION.SDK_INT,
                isIgnoringBatteryOptimizations = {
                    val powerManager = context.getSystemService(PowerManager::class.java)
                    powerManager?.isIgnoringBatteryOptimizations(context.packageName)
                },
            )

        companion object {
            fun evaluate(
                sdkInt: Int,
                isIgnoringBatteryOptimizations: () -> Boolean?,
            ): BatteryOptimizationStatus {
                if (sdkInt < Build.VERSION_CODES.M) {
                    return BatteryOptimizationStatus.EXEMPTED
                }
                val ignored =
                    runCatching {
                        isIgnoringBatteryOptimizations()
                    }.getOrNull()
                return when (ignored) {
                    true -> BatteryOptimizationStatus.EXEMPTED
                    false -> BatteryOptimizationStatus.RESTRICTED
                    null -> BatteryOptimizationStatus.UNKNOWN
                }
            }
        }
    }

@Module
@InstallIn(SingletonComponent::class)
abstract class SettingsBatteryOptimizationModule {
    @Binds
    @Singleton
    abstract fun bindBatteryOptimizationChecker(impl: AndroidBatteryOptimizationChecker): BatteryOptimizationChecker
}

object BatteryOptimizationIntentFactory {
    fun buildBatteryOptimizationSettingsIntent(): Intent =
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun buildFallbackAppDetailsIntent(packageName: String): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.fromParts("package", packageName, null),
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    fun openBatteryOptimizationSettings(
        context: Context,
        packageName: String,
    ): Boolean {
        val primaryLaunched =
            runCatching {
                context.startActivity(buildBatteryOptimizationSettingsIntent())
                true
            }.getOrDefault(false)
        if (primaryLaunched) return true
        return runCatching {
            context.startActivity(buildFallbackAppDetailsIntent(packageName))
            true
        }.getOrDefault(false)
    }
}

internal object OemBatteryGuidance {
    fun stepsFor(skin: OemSkin): List<String> =
        when (skin) {
            OemSkin.XIAOMI ->
                listOf(
                    "Open App info -> Battery saver and select \"No restrictions\".",
                    "Enable \"Autostart\" (or Background autostart) in MIUI / HyperOS security settings.",
                    "Lock the app in Recents if reminders or scheduled SMS are still delayed.",
                )
            OemSkin.SAMSUNG ->
                listOf(
                    "Open App info -> Battery and choose \"Unrestricted\".",
                    "In Device care -> Battery -> Background usage limits, add the app to \"Never auto sleeping apps\".",
                )
            OemSkin.ONEPLUS ->
                listOf(
                    "Open App info -> Battery usage and enable \"Allow background activity\" and \"Allow auto-launch\".",
                    "In OxygenOS / ColorOS Battery settings, disable \"Optimize battery use\" for this app.",
                )
            OemSkin.VIVO ->
                listOf(
                    "Open App info -> Battery and select \"Unrestricted\" or \"High background power consumption\".",
                    "In iManager -> App manager -> Autostart, allow this app to start in the background.",
                )
            OemSkin.PIXEL ->
                listOf(
                    "Open Battery Optimization Settings, find this app, and set App battery usage to \"Unrestricted\".",
                    "Keep Background usage allowed so reminders and scheduled SMS fire reliably on time.",
                )
        }
}

@Composable
internal fun SettingsBatteryExemptionCard(
    status: BatteryOptimizationStatus,
    selectedOemSkin: OemSkin,
    onSelectOemSkin: (OemSkin) -> Unit,
    onOpenBatteryOptimizationSettingsClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val statusText =
        when (status) {
            BatteryOptimizationStatus.EXEMPTED ->
                stringResource(R.string.settings_battery_status_exempted)
            BatteryOptimizationStatus.RESTRICTED ->
                stringResource(R.string.settings_battery_status_restricted)
            BatteryOptimizationStatus.UNKNOWN ->
                stringResource(R.string.settings_battery_status_unknown)
        }
    val statusIcon =
        when (status) {
            BatteryOptimizationStatus.EXEMPTED -> Icons.Filled.CheckCircle
            BatteryOptimizationStatus.RESTRICTED -> Icons.Filled.WarningAmber
            BatteryOptimizationStatus.UNKNOWN -> Icons.Filled.BatteryChargingFull
        }
    val statusTint =
        when (status) {
            BatteryOptimizationStatus.EXEMPTED -> MaterialTheme.colorScheme.primary
            BatteryOptimizationStatus.RESTRICTED -> MaterialTheme.colorScheme.error
            BatteryOptimizationStatus.UNKNOWN -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val guidanceSteps = OemBatteryGuidance.stepsFor(selectedOemSkin)

    Surface(
        modifier =
            modifier
                .fillMaxWidth()
                .testTag(SettingsWaveD9TestTags.BATTERY_EXEMPTION_CARD),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = stringResource(R.string.settings_battery_exemption_title),
                    modifier = Modifier.semantics { heading() },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.settings_battery_exemption_subtitle),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .testTag(SettingsWaveD9TestTags.BATTERY_STATUS_BADGE)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    tint = statusTint,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                )
            }

            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(R.string.settings_battery_oem_guide_header),
                    style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.SemiBold),
                    color = MaterialTheme.colorScheme.onSurface,
                )
                FlowRow(
                    modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OemSkin.entries.forEach { skin ->
                        SettingsSelectablePill(
                            label = skin.displayName,
                            selected = skin == selectedOemSkin,
                            onClick = { onSelectOemSkin(skin) },
                            testTag = SettingsWaveD9TestTags.batteryOemOption(skin),
                        )
                    }
                }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    guidanceSteps.forEachIndexed { index, step ->
                        Text(
                            text = "${index + 1}. $step",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            Button(
                onClick = onOpenBatteryOptimizationSettingsClick,
                modifier =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .testTag(SettingsWaveD9TestTags.BATTERY_OPEN_SETTINGS_BUTTON),
                shape = CircleShape,
                colors =
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer,
                        contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    ),
            ) {
                Text(
                    text = stringResource(R.string.settings_battery_open_settings_cta),
                    style = MaterialTheme.typography.labelLarge,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
