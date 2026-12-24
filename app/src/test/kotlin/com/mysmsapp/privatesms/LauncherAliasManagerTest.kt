package com.mysmsapp.privatesms

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Telephony
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.LauncherIconPreset
import com.mysmsapp.privatesms.core.security.InMemoryLauncherAliasPreferencesStore
import com.mysmsapp.privatesms.feature.settings.LauncherIconSwitchResult
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LauncherAliasManagerTest {
    private data class ComponentStateChange(
        val componentName: ComponentName,
        val newState: Int,
        val flags: Int,
    )

    private class FakeLauncherComponentController(
        initialStates: Map<String, Int> = emptyMap(),
    ) : LauncherComponentController {
        private val states = initialStates.toMutableMap()
        val recordedCalls = mutableListOf<ComponentStateChange>()

        override fun getComponentEnabledSetting(componentName: ComponentName): Int =
            states[componentName.className] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

        override fun setComponentEnabledSetting(
            componentName: ComponentName,
            newState: Int,
            flags: Int,
        ) {
            recordedCalls += ComponentStateChange(componentName, newState, flags)
            states[componentName.className] = newState
        }

        fun enabledClassNames(): Set<String> =
            LauncherIconPreset.entries
                .map { "${LauncherAliasManager.DEFAULT_ALIAS_NAMESPACE}${it.aliasClassSuffix}" }
                .filter { className ->
                    val state = states[className] ?: PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                    state == PackageManager.COMPONENT_ENABLED_STATE_ENABLED ||
                        (
                            state == PackageManager.COMPONENT_ENABLED_STATE_DEFAULT &&
                                className.endsWith(LauncherIconPreset.DEFAULT.aliasClassSuffix)
                        )
                }.toSet()
    }

    @Test
    fun selectPreset_enablesTargetAliasBeforeDisablingOthersAndUsesDontKillApp() {
        val store = InMemoryLauncherAliasPreferencesStore()
        val controller = FakeLauncherComponentController()
        val manager =
            LauncherAliasManager(
                packageName = "com.mysmsapp.privatesms.offline.debug",
                preferencesStore = store,
                componentController = controller,
            )

        manager.selectPreset(LauncherIconPreset.CALCULATOR)

        assertEquals(LauncherIconPreset.CALCULATOR, store.readSelectedPreset())
        assertEquals(LauncherIconPreset.CALCULATOR, manager.selectedPreset.value)
        assertEquals(LauncherIconPreset.entries.size, controller.recordedCalls.size)

        val firstCall = controller.recordedCalls.first()
        assertEquals(
            "com.mysmsapp.privatesms.LauncherCalculatorAlias",
            firstCall.componentName.className,
        )
        assertEquals("com.mysmsapp.privatesms.offline.debug", firstCall.componentName.packageName)
        assertEquals(PackageManager.COMPONENT_ENABLED_STATE_ENABLED, firstCall.newState)
        assertEquals(PackageManager.DONT_KILL_APP, firstCall.flags)

        val subsequentCalls = controller.recordedCalls.drop(1)
        assertTrue(subsequentCalls.all { it.newState == PackageManager.COMPONENT_ENABLED_STATE_DISABLED })
        assertTrue(subsequentCalls.all { it.flags == PackageManager.DONT_KILL_APP })
        assertEquals(
            setOf("com.mysmsapp.privatesms.LauncherCalculatorAlias"),
            controller.enabledClassNames(),
        )
    }

    @Test
    fun selectPreset_maintainsSingleActiveAliasInvariantAcrossSequentialSwitches() {
        val store = InMemoryLauncherAliasPreferencesStore()
        val controller = FakeLauncherComponentController()
        val manager =
            LauncherAliasManager(
                packageName = "com.mysmsapp.privatesms",
                preferencesStore = store,
                componentController = controller,
            )

        val sequence =
            listOf(
                LauncherIconPreset.NOTES,
                LauncherIconPreset.WEATHER,
                LauncherIconPreset.CALCULATOR,
                LauncherIconPreset.DEFAULT,
            )

        for (target in sequence) {
            controller.recordedCalls.clear()
            manager.selectPreset(target)
            assertEquals(target, manager.selectedPreset.value)
            assertEquals(target, store.readSelectedPreset())
            assertEquals(
                PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                controller.recordedCalls.first().newState,
            )
            assertEquals(
                setOf("${LauncherAliasManager.DEFAULT_ALIAS_NAMESPACE}${target.aliasClassSuffix}"),
                controller.enabledClassNames(),
            )
        }
    }

    @Test
    fun reconcileOnStartup_repairsMultipleEnabledAliasesAfterOemRestoreOrUpdate() {
        val store = InMemoryLauncherAliasPreferencesStore(initialPreset = LauncherIconPreset.NOTES)
        val controller =
            FakeLauncherComponentController(
                initialStates =
                    mapOf(
                        "com.mysmsapp.privatesms.LauncherDefaultAlias" to PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                        "com.mysmsapp.privatesms.LauncherNotesAlias" to PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
                    ),
            )
        val manager =
            LauncherAliasManager(
                packageName = "com.mysmsapp.privatesms",
                preferencesStore = store,
                componentController = controller,
            )

        val reconciled = manager.reconcileOnStartup()

        assertEquals(LauncherIconPreset.NOTES, reconciled)
        assertEquals(LauncherIconPreset.NOTES, manager.selectedPreset.value)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            controller.recordedCalls.first().newState,
        )
        assertEquals(
            "com.mysmsapp.privatesms.LauncherNotesAlias",
            controller.recordedCalls
                .first()
                .componentName.className,
        )
        assertEquals(
            setOf("com.mysmsapp.privatesms.LauncherNotesAlias"),
            controller.enabledClassNames(),
        )
    }

    @Test
    fun reconcileOnStartup_repairsZeroEnabledAliasesByEnablingPersistedPresetFirst() {
        val store = InMemoryLauncherAliasPreferencesStore(initialPreset = LauncherIconPreset.WEATHER)
        val controller =
            FakeLauncherComponentController(
                initialStates =
                    LauncherIconPreset.entries.associate { preset ->
                        "${LauncherAliasManager.DEFAULT_ALIAS_NAMESPACE}${preset.aliasClassSuffix}" to
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                    },
            )
        val manager =
            LauncherAliasManager(
                packageName = "com.mysmsapp.privatesms",
                preferencesStore = store,
                componentController = controller,
            )

        val reconciled = manager.reconcileOnStartup()

        assertEquals(LauncherIconPreset.WEATHER, reconciled)
        assertEquals(
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED,
            controller.recordedCalls.first().newState,
        )
        assertEquals(
            "com.mysmsapp.privatesms.LauncherWeatherAlias",
            controller.recordedCalls
                .first()
                .componentName.className,
        )
        assertEquals(
            setOf("com.mysmsapp.privatesms.LauncherWeatherAlias"),
            controller.enabledClassNames(),
        )
    }

    @Test
    fun reconcileOnStartup_skipsRedundantPackageManagerWritesWhenAlreadyConsistent() {
        val store = InMemoryLauncherAliasPreferencesStore(initialPreset = LauncherIconPreset.DEFAULT)
        val controller = FakeLauncherComponentController()
        val manager =
            LauncherAliasManager(
                packageName = "com.mysmsapp.privatesms",
                preferencesStore = store,
                componentController = controller,
            )

        val reconciled = manager.reconcileOnStartup()

        assertEquals(LauncherIconPreset.DEFAULT, reconciled)
        assertTrue(controller.recordedCalls.isEmpty())
    }

    @Test
    fun manifest_declaresMainActivityEnabledWithoutLauncherAndFourAliases() {
        val manifestFile = locateManifestFile()
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifestFile)

        // 1. MainActivity is enabled=true and has no LAUNCHER category
        val activities = doc.getElementsByTagName("activity")
        var foundMainActivity = false
        for (i in 0 until activities.length) {
            val node = activities.item(i)
            val name = node.attributes.getNamedItem("android:name")?.nodeValue
            if (name == ".MainActivity") {
                foundMainActivity = true
                assertEquals("true", node.attributes.getNamedItem("android:enabled")?.nodeValue)
                assertFalse(
                    "MainActivity must not declare LAUNCHER intent filter directly",
                    node.textContent.contains("android.intent.category.LAUNCHER"),
                )
            }
        }
        assertTrue("Expected .MainActivity in AndroidManifest.xml", foundMainActivity)

        // 2. One default enabled activity-alias + 3 neutral disabled aliases targeting .MainActivity
        val aliases = doc.getElementsByTagName("activity-alias")
        assertEquals(4, aliases.length)
        var enabledCount = 0
        var disabledCount = 0
        val aliasNames = mutableSetOf<String>()
        for (i in 0 until aliases.length) {
            val node = aliases.item(i)
            val name =
                node.attributes
                    .getNamedItem("android:name")
                    ?.nodeValue
                    .orEmpty()
            val target = node.attributes.getNamedItem("android:targetActivity")?.nodeValue
            val enabled = node.attributes.getNamedItem("android:enabled")?.nodeValue
            assertEquals(".MainActivity", target)
            aliasNames += name
            if (enabled == "true") enabledCount++ else disabledCount++
        }
        assertEquals(1, enabledCount)
        assertEquals(3, disabledCount)
        assertEquals(
            setOf(
                ".LauncherDefaultAlias",
                ".LauncherCalculatorAlias",
                ".LauncherNotesAlias",
                ".LauncherWeatherAlias",
            ),
            aliasNames,
        )
    }

    @Test
    fun manifest_keepsAllFourRoleSmsComponentsResolvable() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pm = context.packageManager
        assertTrue(
            pm
                .queryBroadcastReceivers(
                    Intent(Telephony.Sms.Intents.SMS_DELIVER_ACTION).setPackage(context.packageName),
                    0,
                ).isNotEmpty(),
        )
        assertTrue(
            pm
                .queryBroadcastReceivers(
                    Intent(Telephony.Sms.Intents.WAP_PUSH_DELIVER_ACTION)
                        .setType("application/vnd.wap.mms-message")
                        .setPackage(context.packageName),
                    0,
                ).isNotEmpty(),
        )
        assertTrue(
            pm
                .queryIntentActivities(
                    Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:9999999999")).setPackage(context.packageName),
                    0,
                ).isNotEmpty(),
        )
        assertTrue(
            pm
                .queryIntentServices(
                    Intent(TelephonyManager.ACTION_RESPOND_VIA_MESSAGE, Uri.parse("smsto:9999999999"))
                        .setPackage(context.packageName),
                    0,
                ).isNotEmpty(),
        )
    }

    @Test
    fun selectPreset_preservesPreviousStateWhenPackageManagerThrows() {
        val store = InMemoryLauncherAliasPreferencesStore(initialPreset = LauncherIconPreset.DEFAULT)
        val failingController =
            object : LauncherComponentController {
                override fun getComponentEnabledSetting(componentName: ComponentName): Int = PackageManager.COMPONENT_ENABLED_STATE_DEFAULT

                override fun setComponentEnabledSetting(
                    componentName: ComponentName,
                    newState: Int,
                    flags: Int,
                ): Unit = throw SecurityException("Simulated PackageManager failure")
            }
        val manager =
            LauncherAliasManager(
                packageName = "com.mysmsapp.privatesms",
                preferencesStore = store,
                componentController = failingController,
            )

        val failure = runCatching { manager.selectPreset(LauncherIconPreset.CALCULATOR) }.exceptionOrNull()

        assertTrue(failure is SecurityException)
        assertEquals(LauncherIconPreset.DEFAULT, manager.selectedPreset.value)
        assertEquals(LauncherIconPreset.DEFAULT, store.readSelectedPreset())
    }

    @Test
    fun switchLauncherIconPreset_returnsTypedSuccessAndFailureOffMainThread() =
        runBlocking {
            val store = InMemoryLauncherAliasPreferencesStore()
            val controller = FakeLauncherComponentController()
            val manager =
                LauncherAliasManager(
                    packageName = "com.mysmsapp.privatesms",
                    preferencesStore = store,
                    componentController = controller,
                )

            val successResult =
                switchLauncherIconPreset(
                    aliasManager = manager,
                    target = LauncherIconPreset.CALCULATOR,
                )
            assertEquals(LauncherIconSwitchResult.Success(LauncherIconPreset.CALCULATOR), successResult)
            assertEquals(LauncherIconPreset.CALCULATOR, manager.selectedPreset.value)

            val failingController =
                object : LauncherComponentController {
                    override fun getComponentEnabledSetting(componentName: ComponentName): Int =
                        if (componentName.className.endsWith(LauncherIconPreset.NOTES.aliasClassSuffix)) {
                            PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        } else {
                            PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                        }

                    override fun setComponentEnabledSetting(
                        componentName: ComponentName,
                        newState: Int,
                        flags: Int,
                    ): Unit = throw IllegalStateException("Alias unavailable")
                }
            val failingManager =
                LauncherAliasManager(
                    packageName = "com.mysmsapp.privatesms",
                    preferencesStore = InMemoryLauncherAliasPreferencesStore(initialPreset = LauncherIconPreset.NOTES),
                    componentController = failingController,
                )
            failingManager.reconcileOnStartup()

            val dispatcher = StandardTestDispatcher()
            var failureResult: LauncherIconSwitchResult? = null
            kotlinx.coroutines.test.runTest(dispatcher) {
                failureResult =
                    switchLauncherIconPreset(
                        aliasManager = failingManager,
                        target = LauncherIconPreset.WEATHER,
                        ioDispatcher = dispatcher,
                    )
            }
            assertTrue(failureResult is LauncherIconSwitchResult.Failure)
            assertEquals(
                LauncherIconPreset.WEATHER,
                (failureResult as LauncherIconSwitchResult.Failure).preset,
            )
            assertEquals(LauncherIconPreset.NOTES, failingManager.selectedPreset.value)
        }

    private fun locateManifestFile(): File {
        var dir: File? = File(System.getProperty("user.dir") ?: ".")
        while (dir != null) {
            val candidate = File(dir, "app/src/main/AndroidManifest.xml")
            if (candidate.exists()) return candidate
            dir = dir.parentFile
        }
        error("Could not locate app/src/main/AndroidManifest.xml")
    }
}
