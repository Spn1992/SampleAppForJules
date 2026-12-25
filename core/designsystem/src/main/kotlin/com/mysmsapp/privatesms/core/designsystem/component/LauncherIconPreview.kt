package com.mysmsapp.privatesms.core.designsystem.component

import android.content.res.Resources
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mysmsapp.privatesms.core.designsystem.R
import com.mysmsapp.privatesms.core.model.AppBrandConfig
import com.mysmsapp.privatesms.core.model.LauncherIconPreset

/**
 * Resolves the user-facing label for [preset], formatting the default launcher option with
 * [appName] (falling back to [AppBrandConfig.DEFAULT_APP_NAME] when blank).
 */
@Composable
fun launcherIconPresetLabel(
    preset: LauncherIconPreset,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
): String {
    val resolvedAppName = appName.ifBlank { AppBrandConfig.DEFAULT_APP_NAME }
    return when (preset) {
        LauncherIconPreset.DEFAULT ->
            stringResource(R.string.launcher_icon_preset_default_format, resolvedAppName)

        LauncherIconPreset.CALCULATOR ->
            stringResource(R.string.launcher_icon_preset_calculator)

        LauncherIconPreset.NOTES ->
            stringResource(R.string.launcher_icon_preset_notes)

        LauncherIconPreset.WEATHER ->
            stringResource(R.string.launcher_icon_preset_weather)
    }
}

/**
 * Non-composable counterpart to [launcherIconPresetLabel] for resolving preset labels from
 * [Resources] inside coroutines or callbacks.
 */
fun resolveLauncherIconPresetLabel(
    resources: Resources,
    preset: LauncherIconPreset,
    appName: String = AppBrandConfig.DEFAULT_APP_NAME,
): String {
    val resolvedAppName = appName.ifBlank { AppBrandConfig.DEFAULT_APP_NAME }
    return when (preset) {
        LauncherIconPreset.DEFAULT ->
            resources.getString(R.string.launcher_icon_preset_default_format, resolvedAppName)

        LauncherIconPreset.CALCULATOR ->
            resources.getString(R.string.launcher_icon_preset_calculator)

        LauncherIconPreset.NOTES ->
            resources.getString(R.string.launcher_icon_preset_notes)

        LauncherIconPreset.WEATHER ->
            resources.getString(R.string.launcher_icon_preset_weather)
    }
}

/**
 * Renders an original adaptive vector icon preview for [preset] by layering its background and
 * foreground vector drawables inside a rounded icon frame.
 */
@Composable
fun LauncherIconPreview(
    preset: LauncherIconPreset,
    modifier: Modifier = Modifier,
    size: Dp = 44.dp,
    contentDescription: String? = null,
) {
    val layers = preset.toDrawableLayers()
    Box(
        modifier =
            modifier
                .size(size)
                .clip(RoundedCornerShape(12.dp)),
    ) {
        Image(
            painter = painterResource(id = layers.backgroundRes),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
        Image(
            painter = painterResource(id = layers.foregroundRes),
            contentDescription = contentDescription,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize(),
        )
    }
}

private data class LauncherIconDrawableLayers(
    @DrawableRes val backgroundRes: Int,
    @DrawableRes val foregroundRes: Int,
)

private fun LauncherIconPreset.toDrawableLayers(): LauncherIconDrawableLayers =
    when (this) {
        LauncherIconPreset.DEFAULT ->
            LauncherIconDrawableLayers(
                backgroundRes = R.drawable.ic_launcher_default_bg,
                foregroundRes = R.drawable.ic_launcher_default_fg,
            )

        LauncherIconPreset.CALCULATOR ->
            LauncherIconDrawableLayers(
                backgroundRes = R.drawable.ic_launcher_calculator_bg,
                foregroundRes = R.drawable.ic_launcher_calculator_fg,
            )

        LauncherIconPreset.NOTES ->
            LauncherIconDrawableLayers(
                backgroundRes = R.drawable.ic_launcher_notes_bg,
                foregroundRes = R.drawable.ic_launcher_notes_fg,
            )

        LauncherIconPreset.WEATHER ->
            LauncherIconDrawableLayers(
                backgroundRes = R.drawable.ic_launcher_weather_bg,
                foregroundRes = R.drawable.ic_launcher_weather_fg,
            )
    }
