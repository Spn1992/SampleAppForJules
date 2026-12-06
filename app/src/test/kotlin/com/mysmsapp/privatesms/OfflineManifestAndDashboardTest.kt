package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MmsMetadataSyncRepositoryFactory
import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.telephony.MmsCarrierConfigReader
import com.mysmsapp.privatesms.core.telephony.MmsEngineContainer
import com.mysmsapp.privatesms.core.telephony.MmsEngineLocator
import com.mysmsapp.privatesms.core.telephony.MmsPduPayloadBuilder
import com.mysmsapp.privatesms.core.telephony.MmsPersistenceCoordinator
import com.mysmsapp.privatesms.core.telephony.MmsStagingFileManager
import com.mysmsapp.privatesms.core.telephony.PlatformMmsClient
import com.mysmsapp.privatesms.core.telephony.SubscriptionSmsManagerFactory
import com.mysmsapp.privatesms.core.telephony.WapPushProcessor
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Bitmap
import android.graphics.Canvas
import android.telephony.SubscriptionManager
import org.robolectric.Shadows
import org.robolectric.shadows.ShadowLooper
import org.robolectric.shadows.ShadowSubscriptionManager
import java.io.File
import java.io.FileOutputStream

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w412dp-h915dp-xxhdpi")
class OfflineManifestAndDashboardTest {

    @Before
    fun setUp() {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val logger = PrivacySafeLogger(emitToLogcat = false)
        val syncRepo = MmsMetadataSyncRepositoryFactory.createInMemoryForTesting(appContext)
        val subProvider = SubscriptionSmsManagerFactory(appContext, logger)
        val carrierReader = MmsCarrierConfigReader(subProvider)
        val payloadBuilder = MmsPduPayloadBuilder(appContext, logger)
        val stagingManager = MmsStagingFileManager(appContext, logger = logger)
        val persistence = MmsPersistenceCoordinator(appContext, syncRepo, logger = logger)
        val mmsClient = PlatformMmsClient(
            context = appContext,
            smsManagerProvider = subProvider,
            carrierConfigReader = carrierReader,
            payloadBuilder = payloadBuilder,
            stagingFileManager = stagingManager,
            persistenceCoordinator = persistence,
            logger = logger
        )
        val wapPushProcessor = WapPushProcessor(
            smsManagerProvider = subProvider,
            carrierConfigReader = carrierReader,
            persistenceCoordinator = persistence,
            mmsClient = mmsClient,
            logger = logger
        )
        MmsEngineLocator.setOverrideForTesting(
            MmsEngineContainer(
                logger = logger,
                subscriptionProvider = subProvider,
                carrierConfigReader = carrierReader,
                stagingFileManager = stagingManager,
                mmsClient = mmsClient,
                wapPushProcessor = wapPushProcessor
            )
        )
    }

    @After
    fun tearDown() {
        MmsEngineLocator.setOverrideForTesting(null)
    }

    @Test
    fun `manifest permissions match flavor contract and omit forbidden network-state or foreground-service permissions`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toSet().orEmpty()

        assertTrue(requestedPermissions.contains("android.permission.SEND_SMS"))
        assertTrue(requestedPermissions.contains("android.permission.RECEIVE_MMS"))
        assertTrue(requestedPermissions.contains("android.permission.RECEIVE_WAP_PUSH"))

        assertFalse(requestedPermissions.contains("android.permission.CHANGE_NETWORK_STATE"))
        assertFalse(requestedPermissions.contains("android.permission.FOREGROUND_SERVICE"))

        if (BuildConfig.IS_OFFLINE_FLAVOR) {
            assertFalse(
                "Offline flavor APK MUST NOT request android.permission.INTERNET",
                requestedPermissions.contains("android.permission.INTERNET")
            )
            assertFalse(
                "Offline flavor APK MUST NOT request android.permission.ACCESS_NETWORK_STATE",
                requestedPermissions.contains("android.permission.ACCESS_NETWORK_STATE")
            )
        } else {
            assertTrue(requestedPermissions.contains("android.permission.INTERNET"))
        }

        val mmsProvider = pkgInfo.providers?.firstOrNull {
            it.authority == "${context.packageName}.mmsprovider"
        }
        assertNotNull("Scoped MmsFileProvider must be registered in manifest", mmsProvider)
        assertFalse("MmsFileProvider must not be exported", mmsProvider!!.exported)
        assertTrue("MmsFileProvider must support URI permission grants", mmsProvider.grantUriPermissions)
    }

    @Test
    fun `MainActivity launches cleanly in both standard and offline flavors`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val subMgr = context.getSystemService(SubscriptionManager::class.java)
        Shadows.shadowOf(subMgr).setActiveSubscriptionInfos(
            ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder()
                .setId(1)
                .setSimSlotIndex(0)
                .setCarrierName("Jio 5G")
                .setDisplayName("Jio 5G (Personal)")
                .buildSubscriptionInfo(),
            ShadowSubscriptionManager.SubscriptionInfoBuilder.newBuilder()
                .setId(2)
                .setSimSlotIndex(1)
                .setCarrierName("Airtel")
                .setDisplayName("Airtel (Work)")
                .buildSubscriptionInfo()
        )

        Robolectric.buildActivity(MainActivity::class.java).use { controller ->
            controller.setup()
            ShadowLooper.idleMainLooper()
            val activity = controller.get()
            assertNotNull(activity)

            val outPath = System.getProperty("captureScreenshotPath")
            if (!outPath.isNullOrBlank()) {
                val decor = activity.window.decorView
                if (decor.width > 0 && decor.height > 0) {
                    val bmp = Bitmap.createBitmap(decor.width, decor.height, Bitmap.Config.ARGB_8888)
                    val canvas = Canvas(bmp)
                    decor.draw(canvas)
                    val outFile = File(outPath)
                    outFile.parentFile?.mkdirs()
                    FileOutputStream(outFile).use { fos ->
                        bmp.compress(Bitmap.CompressFormat.PNG, 100, fos)
                    }
                    bmp.recycle()
                }
            }
        }
    }
}
