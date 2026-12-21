package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import dagger.Lazy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.w3c.dom.Element
import java.io.File
import javax.xml.XMLConstants
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class BubbleConversationActivityTest {
    @Test
    fun `merged AndroidManifest declares BubbleConversationActivity with required bubble attributes`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val component =
            ComponentName(
                context.packageName,
                NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME,
            )
        val info = context.packageManager.getActivityInfo(component, 0)
        assertNotNull(info)
        assertFalse("BubbleConversationActivity must be non-exported", info.exported)
        assertEquals(
            "BubbleConversationActivity must use documentLaunchMode=always",
            ActivityInfo.DOCUMENT_LAUNCH_ALWAYS,
            info.documentLaunchMode,
        )

        val repoRoot =
            generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
                .firstOrNull { File(it, "settings.gradle.kts").exists() }
                ?: error("Could not locate repository root")
        val manifestFile = File(repoRoot, "app/src/main/AndroidManifest.xml")
        val factory =
            DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                setFeature(XMLConstants.FEATURE_SECURE_PROCESSING, true)
                setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
            }
        val doc = manifestFile.inputStream().use { factory.newDocumentBuilder().parse(it) }
        val activities = doc.getElementsByTagName("activity")
        var bubbleElement: Element? = null
        for (index in 0 until activities.length) {
            val element = activities.item(index) as? Element ?: continue
            val name = element.getAttributeNS(ANDROID_NS, "name").ifBlank { element.getAttribute("android:name") }
            if (name == ".BubbleConversationActivity" || name == NotificationActionContract.BUBBLE_ACTIVITY_CLASS_NAME) {
                bubbleElement = element
                break
            }
        }
        assertNotNull("Expected BubbleConversationActivity in app/src/main/AndroidManifest.xml", bubbleElement)
        val element = bubbleElement!!
        assertEquals("true", element.getAttributeNS(ANDROID_NS, "allowEmbedded"))
        assertEquals("true", element.getAttributeNS(ANDROID_NS, "resizeableActivity"))
        assertEquals("always", element.getAttributeNS(ANDROID_NS, "documentLaunchMode"))
        assertEquals("false", element.getAttributeNS(ANDROID_NS, "exported"))
    }

    @Test
    fun `extractSenderAndThreadId parses valid targets and rejects empty intents`() {
        assertNull(BubbleConversationActivity.extractSenderAndThreadId(null))
        assertNull(BubbleConversationActivity.extractSenderAndThreadId(Intent()))

        val validIntent =
            Intent().apply {
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_SENDER, " +919820111222 ")
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 42L)
            }
        assertEquals("+919820111222" to 42L, BubbleConversationActivity.extractSenderAndThreadId(validIntent))

        val threadOnlyIntent =
            Intent().apply {
                putExtra(NotificationActionContract.EXTRA_CONVERSATION_THREAD_ID, 99L)
            }
        assertEquals("" to 99L, BubbleConversationActivity.extractSenderAndThreadId(threadOnlyIntent))
    }

    @Test
    fun `onUserInteraction extends active unlocked session and locks immediately once expired`() {
        var nowMillis = 100_000L
        val authSession =
            VaultAuthSessionManager(
                clockMillis = { nowMillis },
                inactivityTimeoutMillis = 60_000L,
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }

        val controller = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent()).create()
        val activity = controller.get()
        activity.vaultAuthSessionManager = Lazy { authSession }

        // User interacts at +40s: session remains unlocked and deadline extends to +100s.
        nowMillis += 40_000L
        activity.onUserInteraction()
        assertTrue(authSession.isAppUnlocked.value)

        // At +90s (50s after last interaction, past original 60s window): still unlocked due to extension.
        nowMillis += 50_000L
        authSession.checkAutoLockOnTimeout()
        assertTrue(
            "Session should remain unlocked because onUserInteraction extended the activity timestamp",
            authSession.isAppUnlocked.value,
        )

        // Advance >60s past last interaction: onUserInteraction must lock immediately.
        nowMillis += 11_000L
        activity.onUserInteraction()
        assertFalse(
            "Expired session must lock immediately on user interaction",
            authSession.isAppUnlocked.value,
        )
    }

    @Test
    fun `onStop locks unlocked session when bubble is collapsed or backgrounded`() {
        val authSession =
            VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                setAppLockEnabled(true)
            }
        assertTrue(authSession.isAppUnlocked.value)

        val controller = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent()).create()
        val activity = controller.get()
        activity.vaultAuthSessionManager = Lazy { authSession }

        controller
            .start()
            .resume()
            .pause()
            .stop()
        assertFalse(
            "onStop must lock the whole-app session when collapsing or backgrounding a bubble",
            authSession.isAppUnlocked.value,
        )
    }

    @Test
    fun `onUserInteraction and onStop are safe when vaultAuthSessionManager is uninitialized`() {
        // Direct onUserInteraction invocation before onCreate / Hilt injection.
        val rawController = Robolectric.buildActivity(BubbleConversationActivity::class.java)
        rawController.get().onUserInteraction()

        // Early-finish onCreate path with missing conversation target extras must finish safely,
        // and both onUserInteraction() and onStop() must remain safe even if vaultAuthSessionManager
        // is uninitialized.
        val earlyFinishController = Robolectric.buildActivity(BubbleConversationActivity::class.java, Intent())
        earlyFinishController.create()
        val activity = earlyFinishController.get()
        assertTrue(activity.isFinishing)

        val fieldNames =
            listOf(
                "vaultAuthSessionManager",
                "getBootstrapMetadataUseCase",
                "smsRoleController",
                "defaultSmsRoleController",
            )
        for (fieldName in fieldNames) {
            val field = BubbleConversationActivity::class.java.getDeclaredField(fieldName)
            field.isAccessible = true
            field.set(activity, null)
        }

        earlyFinishController.start().resume()
        activity.onUserInteraction()
        earlyFinishController
            .pause()
            .stop()
            .destroy()
    }

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
