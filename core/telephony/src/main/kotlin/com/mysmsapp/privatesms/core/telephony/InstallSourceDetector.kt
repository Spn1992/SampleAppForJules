package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.annotation.RequiresApi
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

interface InstallSourceDetector {
    fun classifyInstallSource(): InstallSourceClassification

    fun detectOemSkin(): OemSkin
}

/**
 * Queries public [PackageManager.getInstallSourceInfo] APIs on Android 13+ (API 33+) to identify
 * sideloaded packages (`PACKAGE_SOURCE_LOCAL_FILE` or `PACKAGE_SOURCE_DOWNLOADED_FILE`) without
 * calling hidden `@SystemApi` `EnhancedConfirmationManager` methods or reflection.
 */
@Singleton
class AndroidInstallSourceDetector
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
    ) : InstallSourceDetector {
        override fun classifyInstallSource(): InstallSourceClassification =
            when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU -> classifyApi33OrNewer()
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> classifyApi30To32()
                else -> InstallSourceClassification.preAndroid13(sdkInt = Build.VERSION.SDK_INT)
            }

        @RequiresApi(Build.VERSION_CODES.R)
        private fun classifyApi30To32(): InstallSourceClassification {
            val installer =
                runCatching {
                    context.packageManager.getInstallSourceInfo(context.packageName).installingPackageName
                }.getOrNull()
            return InstallSourceClassification.preAndroid13(
                sdkInt = Build.VERSION.SDK_INT,
                installingPackageName = installer,
            )
        }

        @RequiresApi(Build.VERSION_CODES.TIRAMISU)
        private fun classifyApi33OrNewer(): InstallSourceClassification {
            val sdkInt = Build.VERSION.SDK_INT
            return try {
                val info = context.packageManager.getInstallSourceInfo(context.packageName)
                InstallSourceClassification.fromApi33InstallSource(
                    sdkInt = sdkInt,
                    rawPackageSource = info.packageSource,
                    initiatingPackageName = info.initiatingPackageName,
                    installingPackageName = info.installingPackageName,
                )
            } catch (_: PackageManager.NameNotFoundException) {
                InstallSourceClassification.fromApi33InstallSource(
                    sdkInt = sdkInt,
                    rawPackageSource = 0,
                )
            } catch (_: SecurityException) {
                InstallSourceClassification.fromApi33InstallSource(
                    sdkInt = sdkInt,
                    rawPackageSource = 0,
                )
            }
        }

        override fun detectOemSkin(): OemSkin =
            OemSkin.fromDeviceManufacturer(
                manufacturer = Build.MANUFACTURER,
                brand = Build.BRAND,
            )
    }
