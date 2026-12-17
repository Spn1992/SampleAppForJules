package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
class ResolveAppVersionLabelTest {
    @Test
    @Config(sdk = [Build.VERSION_CODES.O])
    fun resolveAppVersionLabel_preApi28_formatsVersionNameAndCode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        installPackageInfo(context = context, versionName = "2.4.1", versionCode = 42L)

        assertEquals("2.4.1 (42)", resolveAppVersionLabel(context))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun resolveAppVersionLabel_api28Plus_formatsVersionNameAndLongVersionCode() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        installPackageInfo(context = context, versionName = "3.0.0", versionCode = 20260417L)

        assertEquals("3.0.0 (20260417)", resolveAppVersionLabel(context))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun resolveAppVersionLabel_api33Plus_handlesEmptyVersionNameAndZeroCodeFallbacks() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        installPackageInfo(context = context, versionName = "   ", versionCode = 15L)
        assertEquals("(15)", resolveAppVersionLabel(context))

        installPackageInfo(context = context, versionName = "", versionCode = 0L)
        assertEquals("", resolveAppVersionLabel(context))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.O])
    fun resolveAppVersionLabel_preApi28_handlesEmptyVersionNameAndZeroCodeFallbacks() {
        val context = ApplicationProvider.getApplicationContext<Context>()

        installPackageInfo(context = context, versionName = null, versionCode = 7L)
        assertEquals("(7)", resolveAppVersionLabel(context))

        installPackageInfo(context = context, versionName = "", versionCode = 0L)
        assertEquals("", resolveAppVersionLabel(context))
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.TIRAMISU])
    fun resolveAppVersionLabel_missingPackage_returnsEmptyString() {
        val baseContext = ApplicationProvider.getApplicationContext<Context>()
        val missingPackageContext =
            object : ContextWrapper(baseContext) {
                override fun getPackageName(): String = "com.mysmsapp.nonexistent.package"
            }

        assertEquals("", resolveAppVersionLabel(missingPackageContext))
    }

    private fun installPackageInfo(
        context: Context,
        versionName: String?,
        versionCode: Long,
    ) {
        val packageInfo =
            PackageInfo().apply {
                packageName = context.packageName
                this.versionName = versionName
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    longVersionCode = versionCode
                } else {
                    @Suppress("DEPRECATION")
                    this.versionCode = versionCode.toInt()
                }
            }
        val shadowPm = shadowOf(context.packageManager)
        shadowPm.installPackage(packageInfo)
        // Ensure PackageManager resolves the installed package info immediately.
        assertEquals(
            context.packageName,
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(context.packageName, 0).packageName,
        )
    }
}
