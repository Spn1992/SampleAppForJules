package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.notifications.NotificationActionContract
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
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

    companion object {
        private const val ANDROID_NS = "http://schemas.android.com/apk/res/android"
    }
}
