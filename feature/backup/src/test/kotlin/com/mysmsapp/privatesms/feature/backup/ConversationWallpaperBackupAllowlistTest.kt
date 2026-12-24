package com.mysmsapp.privatesms.feature.backup

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationWallpaperBackupAllowlistTest {
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `BackupSettingsAllowlist exposes chat_wallpaper prefix and keeps raw thread keys out of global settings`() {
        assertEquals("chat_wallpaper:", BackupSettingsAllowlist.CHAT_WALLPAPER_KEY_PREFIX)
        assertFalse(BackupSettingsAllowlist.isAllowedKey("chat_wallpaper:thread:42"))
    }

    @Test
    fun `normalizeBackupWallpaperValue allows offline solid gradient and pattern presets and clamps dim amount`() {
        val solid =
            BackupSettingsAllowlist.normalizeBackupWallpaperValue(
                """{"v":1,"kind":"solid","presetId":"sage","dimInDarkTheme":true,"dimAmount":0.4}""",
            )
        assertNotNull(solid)
        assertTrue(solid!!.contains("\"kind\":\"SOLID\""))
        assertTrue(solid.contains("\"presetId\":\"SAGE\""))

        val gradient =
            BackupSettingsAllowlist.normalizeBackupWallpaperValue(
                """{"v":1,"kind":"GRADIENT","presetId":"SEAFOAM","dimInDarkTheme":false,"dimAmount":2.5}""",
            )
        assertNotNull(gradient)
        assertTrue(gradient!!.contains("\"dimAmount\":0.75"))
        assertTrue(gradient.contains("\"dimInDarkTheme\":false"))

        val pattern =
            BackupSettingsAllowlist.normalizeBackupWallpaperValue(
                """{"v":1,"kind":"PATTERN","presetId":"DIAGONAL_LINES","dimInDarkTheme":true,"dimAmount":0.35}""",
            )
        assertNotNull(pattern)
        assertTrue(pattern!!.contains("\"presetId\":\"DIAGONAL_LINES\""))
    }

    @Test
    fun `normalizeBackupWallpaperValue rejects local PHOTO paths DEFAULT unknown kinds and malformed JSON`() {
        assertNull(
            BackupSettingsAllowlist.normalizeBackupWallpaperValue(
                """{"v":1,"kind":"PHOTO","photoFileName":"wp_123.jpg","dimInDarkTheme":true,"dimAmount":0.35}""",
            ),
        )
        assertNull(
            BackupSettingsAllowlist.normalizeBackupWallpaperValue(
                """{"v":1,"kind":"DEFAULT"}""",
            ),
        )
        assertNull(
            BackupSettingsAllowlist.normalizeBackupWallpaperValue(
                """{"v":1,"kind":"SOLID","presetId":"../escape"}""",
            ),
        )
        assertNull(BackupSettingsAllowlist.normalizeBackupWallpaperValue(""))
        assertNull(BackupSettingsAllowlist.normalizeBackupWallpaperValue("not-json"))
    }

    @Test
    fun `ThreadCustomizationBackupRecord round-trips chatWallpaper and stays backward compatible`() {
        val wallpaperJson = """{"v":1,"kind":"PATTERN","presetId":"DOTS","dimInDarkTheme":true,"dimAmount":0.35}"""
        val record =
            ThreadCustomizationBackupRecord(
                threadKey = "thread:10",
                chatThemeColor = "OCEAN",
                chatWallpaper = wallpaperJson,
                updatedAtEpochMillis = 1_766_000_200_000L,
                normalizedAddressKey = "+15551234567",
            )
        val encoded = json.encodeToString(record)
        val decoded = json.decodeFromString<ThreadCustomizationBackupRecord>(encoded)
        assertEquals(record, decoded)

        val legacyJson =
            """{"threadKey":"thread:10","chatThemeColor":"OCEAN","updatedAtEpochMillis":1766000200000}"""
        val decodedLegacy = json.decodeFromString<ThreadCustomizationBackupRecord>(legacyJson)
        assertEquals("OCEAN", decodedLegacy.chatThemeColor)
        assertNull(decodedLegacy.chatWallpaper)
    }
}
