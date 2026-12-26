package com.mysmsapp.privatesms.core.designsystem.theme

import androidx.annotation.StringRes
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Label
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Flight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.LocalHospital
import androidx.compose.material.icons.filled.School
import androidx.compose.material.icons.filled.ShoppingBag
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Work
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.mysmsapp.privatesms.core.designsystem.R
import java.util.Locale

@Immutable
data class CustomFolderStyle(
    val iconKey: String? = null,
    val accentColorKey: String? = null,
)

@Immutable
data class CustomFolderIconOption(
    val key: String,
    @StringRes val labelRes: Int,
    val imageVector: ImageVector,
)

@Immutable
data class CustomFolderAccentOption(
    val key: String,
    @StringRes val labelRes: Int,
    val lightSelectedContainer: Color,
    val lightSelectedContent: Color,
    val lightIndicator: Color,
    val darkSelectedContainer: Color,
    val darkSelectedContent: Color,
    val darkIndicator: Color,
) {
    fun selectedContainer(isDarkTheme: Boolean): Color = if (isDarkTheme) darkSelectedContainer else lightSelectedContainer

    fun selectedContent(isDarkTheme: Boolean): Color = if (isDarkTheme) darkSelectedContent else lightSelectedContent

    fun indicator(isDarkTheme: Boolean): Color = if (isDarkTheme) darkIndicator else lightIndicator
}

/**
 * Curated offline vector icon and WCAG AA contrast-safe Material 3 accent palette
 * shared by custom folder settings and inbox category chips.
 *
 * Unknown or blank keys always resolve safely to `null` so legacy or future backups
 * fall back cleanly to default styling without crashing.
 */
object CustomFolderPalette {
    val iconOptions: List<CustomFolderIconOption> =
        listOf(
            CustomFolderIconOption("work", R.string.custom_folder_icon_work, Icons.Filled.Work),
            CustomFolderIconOption("home", R.string.custom_folder_icon_home, Icons.Filled.Home),
            CustomFolderIconOption("finance", R.string.custom_folder_icon_finance, Icons.Filled.AccountBalanceWallet),
            CustomFolderIconOption("receipt", R.string.custom_folder_icon_receipt, Icons.AutoMirrored.Filled.ReceiptLong),
            CustomFolderIconOption("shopping", R.string.custom_folder_icon_shopping, Icons.Filled.ShoppingBag),
            CustomFolderIconOption("travel", R.string.custom_folder_icon_travel, Icons.Filled.Flight),
            CustomFolderIconOption("star", R.string.custom_folder_icon_star, Icons.Filled.Star),
            CustomFolderIconOption("favorite", R.string.custom_folder_icon_favorite, Icons.Filled.Favorite),
            CustomFolderIconOption("school", R.string.custom_folder_icon_school, Icons.Filled.School),
            CustomFolderIconOption("health", R.string.custom_folder_icon_health, Icons.Filled.LocalHospital),
            CustomFolderIconOption("folder", R.string.custom_folder_icon_folder, Icons.Filled.Folder),
            CustomFolderIconOption("label", R.string.custom_folder_icon_label, Icons.AutoMirrored.Filled.Label),
        )

    val accentOptions: List<CustomFolderAccentOption> =
        listOf(
            CustomFolderAccentOption(
                key = "teal",
                labelRes = R.string.custom_folder_accent_teal,
                lightSelectedContainer = Color(0xFFCCE8E7),
                lightSelectedContent = Color(0xFF004D4D),
                lightIndicator = Color(0xFF005A5A),
                darkSelectedContainer = Color(0xFF184444),
                darkSelectedContent = Color(0xFFA4ECEB),
                darkIndicator = Color(0xFF7AD0CF),
            ),
            CustomFolderAccentOption(
                key = "blue",
                labelRes = R.string.custom_folder_accent_blue,
                lightSelectedContainer = Color(0xFFD3E3FD),
                lightSelectedContent = Color(0xFF0B3D91),
                lightIndicator = Color(0xFF1A56C4),
                darkSelectedContainer = Color(0xFF1B365D),
                darkSelectedContent = Color(0xFFB8D4FF),
                darkIndicator = Color(0xFF8AB4F8),
            ),
            CustomFolderAccentOption(
                key = "indigo",
                labelRes = R.string.custom_folder_accent_indigo,
                lightSelectedContainer = Color(0xFFDFE0FF),
                lightSelectedContent = Color(0xFF282C8A),
                lightIndicator = Color(0xFF3F45B5),
                darkSelectedContainer = Color(0xFF2C2F66),
                darkSelectedContent = Color(0xFFC8CAFF),
                darkIndicator = Color(0xFFA5A8FF),
            ),
            CustomFolderAccentOption(
                key = "purple",
                labelRes = R.string.custom_folder_accent_purple,
                lightSelectedContainer = Color(0xFFF0DBFF),
                lightSelectedContent = Color(0xFF541B7A),
                lightIndicator = Color(0xFF6E2C9B),
                darkSelectedContainer = Color(0xFF432459),
                darkSelectedContent = Color(0xFFE6C4FF),
                darkIndicator = Color(0xFFCF9BFF),
            ),
            CustomFolderAccentOption(
                key = "rose",
                labelRes = R.string.custom_folder_accent_rose,
                lightSelectedContainer = Color(0xFFFFD9E2),
                lightSelectedContent = Color(0xFF7C1437),
                lightIndicator = Color(0xFF9E1F47),
                darkSelectedContainer = Color(0xFF5C1E33),
                darkSelectedContent = Color(0xFFFFC2D1),
                darkIndicator = Color(0xFFFF8FA8),
            ),
            CustomFolderAccentOption(
                key = "amber",
                labelRes = R.string.custom_folder_accent_amber,
                lightSelectedContainer = Color(0xFFFFECB3),
                lightSelectedContent = Color(0xFF5C3D00),
                lightIndicator = Color(0xFF7A5200),
                darkSelectedContainer = Color(0xFF4D3800),
                darkSelectedContent = Color(0xFFFFE082),
                darkIndicator = Color(0xFFFFD54F),
            ),
            CustomFolderAccentOption(
                key = "green",
                labelRes = R.string.custom_folder_accent_green,
                lightSelectedContainer = Color(0xFFCBEED4),
                lightSelectedContent = Color(0xFF124D25),
                lightIndicator = Color(0xFF1B6633),
                darkSelectedContainer = Color(0xFF1A4227),
                darkSelectedContent = Color(0xFFA8E6B8),
                darkIndicator = Color(0xFF7FD197),
            ),
            CustomFolderAccentOption(
                key = "slate",
                labelRes = R.string.custom_folder_accent_slate,
                lightSelectedContainer = Color(0xFFDDE3EA),
                lightSelectedContent = Color(0xFF263544),
                lightIndicator = Color(0xFF3B4D5E),
                darkSelectedContainer = Color(0xFF2A3642),
                darkSelectedContent = Color(0xFFC6D4E1),
                darkIndicator = Color(0xFF9EB1C2),
            ),
        )

    private val iconsByKey: Map<String, CustomFolderIconOption> =
        iconOptions.associateBy { it.key }

    private val accentsByKey: Map<String, CustomFolderAccentOption> =
        accentOptions.associateBy { it.key }

    fun normalizeKey(rawKey: String?): String? = rawKey?.trim()?.takeIf { it.isNotEmpty() }?.lowercase(Locale.ROOT)

    fun resolveIcon(iconKey: String?): CustomFolderIconOption? {
        val normalized = normalizeKey(iconKey) ?: return null
        return iconsByKey[normalized]
    }

    fun resolveAccentColor(accentColorKey: String?): CustomFolderAccentOption? {
        val normalized = normalizeKey(accentColorKey) ?: return null
        return accentsByKey[normalized]
    }
}
