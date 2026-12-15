package com.mysmsapp.privatesms

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.telephony.mms.staging.MmsPduFileProvider
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsTransferResultReceiver
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class MmsCleanRoomGuardrailsTest {
    private fun locateRepoRoot(): File =
        generateSequence(File(System.getProperty("user.dir") ?: ".").absoluteFile) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() }
            ?: error("Could not locate repository root")

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `merged manifest omits CHANGE_NETWORK_STATE and FOREGROUND_SERVICE and registers non-exported MMS FileProvider and ResultReceiver`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager

        val pkgInfo = pm.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        val permissions = pkgInfo.requestedPermissions?.toSet().orEmpty()

        assertFalse(
            "CHANGE_NETWORK_STATE must never be requested when using SmsManager IPC",
            Manifest.permission.CHANGE_NETWORK_STATE in permissions,
        )
        assertFalse(
            "FOREGROUND_SERVICE must never be requested in merged manifest",
            Manifest.permission.FOREGROUND_SERVICE in permissions,
        )
        if (BuildConfig.OFFLINE_ONLY) {
            assertFalse(Manifest.permission.INTERNET in permissions)
            assertFalse(Manifest.permission.ACCESS_NETWORK_STATE in permissions)
        }

        val authority = "${context.packageName}.mmsfileprovider"
        val providerInfo = pm.resolveContentProvider(authority, 0)
        assertNotNull("Expected MmsPduFileProvider registered at $authority", providerInfo)
        assertEquals(MmsPduFileProvider::class.java.name, providerInfo!!.name)
        assertFalse("MmsPduFileProvider must not be exported", providerInfo.exported)
        assertTrue("MmsPduFileProvider must allow temporary single-file URI grants", providerInfo.grantUriPermissions)

        val receiverInfo =
            pm.getReceiverInfo(
                ComponentName(context, MmsTransferResultReceiver::class.java),
                0,
            )
        assertFalse("MmsTransferResultReceiver must not be exported", receiverInfo.exported)
    }

    @Test
    fun `core telephony contains 100 percent first-party Kotlin MMS code with zero GPL, AOSP PDU ports, or HTTP clients`() {
        val root = locateRepoRoot()
        val telephonyMain = File(root, "core/telephony/src/main")
        assertTrue(telephonyMain.exists())

        val javaFiles =
            telephonyMain
                .walkTopDown()
                .filter { it.isFile && it.extension == "java" }
                .toList()
        assertTrue("Expected zero Java ports in :core:telephony, found $javaFiles", javaFiles.isEmpty())

        val forbiddenSourceTokens =
            listOf(
                "com.klinker",
                "com.android.mms.service_alt",
                "com.android.messaging.mmslib",
                "com.google.android.mms",
                "org.fossify",
                "moezbhatti",
                "GNU General Public License",
                "GPL-3.0",
                "okhttp3",
                "retrofit2",
                "io.ktor.client",
                "HttpURLConnection",
                "HttpsURLConnection",
            )

        val kotlinFiles =
            telephonyMain
                .walkTopDown()
                .filter { it.isFile && it.extension == "kt" }
                .toList()
        assertTrue("Expected non-empty Kotlin files in :core:telephony", kotlinFiles.isNotEmpty())

        for (ktFile in kotlinFiles) {
            val content = ktFile.readText()
            for (forbidden in forbiddenSourceTokens) {
                assertFalse(
                    "${ktFile.relativeTo(root)} contains forbidden third-party/GPL/HTTP token '$forbidden'",
                    content.contains(forbidden, ignoreCase = true),
                )
            }
        }

        val permissionsDoc = File(root, "docs/PERMISSIONS.md").readText()
        assertFalse(
            "docs/PERMISSIONS.md must omit CHANGE_NETWORK_STATE",
            permissionsDoc.contains("android.permission.CHANGE_NETWORK_STATE"),
        )
        assertFalse(
            "docs/PERMISSIONS.md must omit FOREGROUND_SERVICE",
            permissionsDoc.contains("android.permission.FOREGROUND_SERVICE"),
        )

        val compatibilityDoc = File(root, "docs/COMPATIBILITY.md").readText()
        for (carrier in listOf("Jio", "Airtel", "Vi", "BSNL")) {
            assertTrue("docs/COMPATIBILITY.md must document $carrier MMSC quirks", compatibilityDoc.contains(carrier))
        }
    }
}
