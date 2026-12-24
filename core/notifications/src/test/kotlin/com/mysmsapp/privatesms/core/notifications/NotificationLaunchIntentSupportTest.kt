package com.mysmsapp.privatesms.core.notifications

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.AppLaunchIntentContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class NotificationLaunchIntentSupportTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `builds explicit MainActivity PendingIntent even when package manager has no launch intent for package`() {
        val expectedComponent =
            ComponentName(context.packageName, AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME)

        val destinationPendingIntent =
            NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                context = context,
                requestCode = 101,
                destination = NotificationActionContract.DESTINATION_PASSBOOK,
            )
        assertNotNull(destinationPendingIntent)
        val destinationShadow = shadowOf(destinationPendingIntent!!)
        assertEquals(expectedComponent, destinationShadow.savedIntent.component)
        assertEquals(
            NotificationActionContract.DESTINATION_PASSBOOK,
            destinationShadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )

        val launchPendingIntent =
            NotificationLaunchIntentSupport.buildLaunchPendingIntent(
                context = context,
                requestCode = 102,
            )
        assertNotNull(launchPendingIntent)
        assertEquals(expectedComponent, shadowOf(launchPendingIntent!!).savedIntent.component)
    }

    @Test
    fun `buildDestinationLaunchPendingIntent omits destination extra when destination is null or blank`() {
        val nullDestPendingIntent =
            NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                context = context,
                requestCode = 201,
                destination = null,
            )
        assertNotNull(nullDestPendingIntent)
        val shadowNullDest = shadowOf(nullDestPendingIntent!!)
        assertEquals(201, shadowNullDest.requestCode)
        assertEquals(
            ComponentName(context.packageName, AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME),
            shadowNullDest.savedIntent.component,
        )
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            shadowNullDest.flags,
        )
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
            shadowNullDest.savedIntent.flags,
        )
        assertFalse(shadowNullDest.savedIntent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION))

        val blankDestPendingIntent =
            NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                context = context,
                requestCode = 202,
                destination = "   ",
            )
        assertNotNull(blankDestPendingIntent)
        val shadowBlankDest = shadowOf(blankDestPendingIntent!!)
        assertFalse(shadowBlankDest.savedIntent.hasExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION))
    }

    @Test
    fun `buildDestinationLaunchPendingIntent sets destination extra and standard flags when destination is non-blank`() {
        val pendingIntent =
            NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                context = context,
                requestCode = 301,
                destination = NotificationActionContract.DESTINATION_PASSBOOK,
            )
        assertNotNull(pendingIntent)

        val shadow = shadowOf(pendingIntent!!)
        assertEquals(301, shadow.requestCode)
        assertEquals(
            ComponentName(context.packageName, AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME),
            shadow.savedIntent.component,
        )
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            shadow.flags,
        )
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
            shadow.savedIntent.flags,
        )
        assertEquals(
            NotificationActionContract.DESTINATION_PASSBOOK,
            shadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_NOTIFICATION_DESTINATION),
        )
    }

    @Test
    fun `buildLaunchPendingIntent applies custom conversation extras alongside standard flags`() {
        val pendingIntent =
            NotificationLaunchIntentSupport.buildLaunchPendingIntent(
                context = context,
                requestCode = 401,
            ) {
                putExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, true)
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, "+15551234567")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 42L)
            }
        assertNotNull(pendingIntent)

        val shadow = shadowOf(pendingIntent!!)
        assertEquals(401, shadow.requestCode)
        assertEquals(
            ComponentName(context.packageName, AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME),
            shadow.savedIntent.component,
        )
        assertEquals(
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            shadow.flags,
        )
        assertEquals(
            Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                Intent.FLAG_ACTIVITY_SINGLE_TOP,
            shadow.savedIntent.flags,
        )
        assertTrue(shadow.savedIntent.getBooleanExtra(NotificationActionContract.EXTRA_OPEN_CONVERSATION, false))
        assertEquals(
            "+15551234567",
            shadow.savedIntent.getStringExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER),
        )
        assertEquals(
            42L,
            shadow.savedIntent.getLongExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, -1L),
        )
    }

    @Test
    fun `suffixed package names target canonical MainActivity class name`() {
        val suffixedContext =
            object : ContextWrapper(context) {
                override fun getPackageName(): String = "com.mysmsapp.privatesms.offline.debug"
            }

        val pendingIntent =
            NotificationLaunchIntentSupport.buildDestinationLaunchPendingIntent(
                context = suffixedContext,
                requestCode = 501,
                destination = NotificationActionContract.DESTINATION_REMINDERS,
            )
        assertNotNull(pendingIntent)
        val savedIntent = shadowOf(pendingIntent!!).savedIntent
        assertEquals("com.mysmsapp.privatesms.offline.debug", savedIntent.component?.packageName)
        assertEquals(AppLaunchIntentContract.MAIN_ACTIVITY_CLASS_NAME, savedIntent.component?.className)
    }
}
