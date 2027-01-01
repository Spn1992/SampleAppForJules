package com.mysmsapp.privatesms

import android.content.Context
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1312ManifestRegistrationTest {
    @Test
    fun `merged manifest registers ACTION_MARK_ALL_AS_READ and ACTION_RETRY_FAILED_SMS on non-exported receiver`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        val actions =
            listOf(
                NotificationActionContract.ACTION_MARK_ALL_AS_READ,
                NotificationActionContract.ACTION_RETRY_FAILED_SMS,
            )
        for (action in actions) {
            val receivers = pm.queryBroadcastReceivers(Intent(action).setPackage(context.packageName), 0)
            val match = receivers.firstOrNull { it.activityInfo.name == NotificationActionContract.ACTION_RECEIVER_CLASS_NAME }
            assertNotNull("Expected NotificationActionReceiver to register $action", match)
            assertFalse("NotificationActionReceiver must remain android:exported=\"false\"", match!!.activityInfo.exported)
        }
    }
}
