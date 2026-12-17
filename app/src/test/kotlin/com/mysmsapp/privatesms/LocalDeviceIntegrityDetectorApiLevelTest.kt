package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class LocalDeviceIntegrityDetectorApiLevelTest {
    @Test
    @Config(sdk = [32])
    fun assess_api32_detectsInstalledAndMissingRootManagementPackages() {
        verifyPackageDetectionOnCurrentSdk()
    }

    @Test
    @Config(sdk = [34])
    fun assess_api34_detectsInstalledAndMissingRootManagementPackages() {
        verifyPackageDetectionOnCurrentSdk()
    }

    private fun verifyPackageDetectionOnCurrentSdk() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val missingDetector = AndroidLocalDeviceIntegrityDetector(context)
        val missingAssessment = missingDetector.assess()
        assertFalse(
            "Root management indicator must not fire when package is absent",
            DeviceIntegrityIndicator.ROOT_MANAGEMENT_INDICATOR in missingAssessment.indicators,
        )

        val magiskPackage =
            PackageInfo().apply {
                packageName = "com.topjohnwu.magisk"
            }
        shadowOf(context.packageManager).installPackage(magiskPackage)

        val installedDetector = AndroidLocalDeviceIntegrityDetector(context)
        val installedAssessment = installedDetector.assess()
        assertTrue(
            "Root management indicator must fire when root management package is installed",
            DeviceIntegrityIndicator.ROOT_MANAGEMENT_INDICATOR in installedAssessment.indicators,
        )
    }
}
