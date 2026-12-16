package com.mysmsapp.privatesms.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InstallSourceAndOemSkinTest {
    @Test
    fun `API 33+ local and downloaded package sources are flagged as restricted-settings guarded`() {
        val local33 =
            InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 33,
                rawPackageSource = 3,
            )
        val downloaded34 =
            InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 34,
                rawPackageSource = 4,
            )
        val downloaded35 =
            InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 35,
                rawPackageSource = 4,
            )

        assertTrue(local33.isRestrictedSettingsGuarded)
        assertEquals(PackageSourceKind.LOCAL_FILE, local33.sourceKind)

        assertTrue(downloaded34.isRestrictedSettingsGuarded)
        assertEquals(PackageSourceKind.DOWNLOADED_FILE, downloaded34.sourceKind)

        assertTrue(downloaded35.isRestrictedSettingsGuarded)
    }

    @Test
    fun `store, unspecified, and API 26-32 installs are not flagged as restricted-settings guarded`() {
        val store34 =
            InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 34,
                rawPackageSource = 2,
            )
        val defaultAdb35 =
            InstallSourceClassification.fromApi33InstallSource(
                sdkInt = 35,
                rawPackageSource = 0,
            )
        val legacy32 = InstallSourceClassification.preAndroid13(sdkInt = 32)
        val legacy26 = InstallSourceClassification.preAndroid13(sdkInt = 26)

        assertFalse(store34.isRestrictedSettingsGuarded)
        assertFalse(defaultAdb35.isRestrictedSettingsGuarded)
        assertFalse(legacy32.isRestrictedSettingsGuarded)
        assertFalse(legacy26.isRestrictedSettingsGuarded)
    }

    @Test
    fun `manufacturer detection maps Pixel, Samsung, Xiaomi, OnePlus, and Vivo accurately`() {
        assertEquals(OemSkin.PIXEL, OemSkin.fromDeviceManufacturer("Google", "google"))
        assertEquals(OemSkin.SAMSUNG, OemSkin.fromDeviceManufacturer("samsung", "samsung"))
        assertEquals(OemSkin.XIAOMI, OemSkin.fromDeviceManufacturer("Xiaomi", "POCO"))
        assertEquals(OemSkin.XIAOMI, OemSkin.fromDeviceManufacturer("Xiaomi", "Redmi"))
        assertEquals(OemSkin.ONEPLUS, OemSkin.fromDeviceManufacturer("OnePlus", "OnePlus"))
        assertEquals(OemSkin.ONEPLUS, OemSkin.fromDeviceManufacturer("OPPO", "realme"))
        assertEquals(OemSkin.VIVO, OemSkin.fromDeviceManufacturer("vivo", "iQOO"))
    }

    @Test
    fun `androidVersionLabel maps API 33 through 36 and higher values to plain Android version labels`() {
        assertEquals(
            "Android 13",
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 33, rawPackageSource = 4).androidVersionLabel,
        )
        assertEquals(
            "Android 14",
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 34, rawPackageSource = 4).androidVersionLabel,
        )
        assertEquals(
            "Android 15",
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 35, rawPackageSource = 4).androidVersionLabel,
        )
        assertEquals(
            "Android 16",
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 36, rawPackageSource = 4).androidVersionLabel,
        )
        assertEquals(
            "Android 13+",
            InstallSourceClassification.fromApi33InstallSource(sdkInt = 37, rawPackageSource = 4).androidVersionLabel,
        )
        assertEquals(
            "Android",
            InstallSourceClassification.preAndroid13(sdkInt = 32).androidVersionLabel,
        )
    }
}
