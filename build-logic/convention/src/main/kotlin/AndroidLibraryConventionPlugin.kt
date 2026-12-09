import com.android.build.api.variant.DeviceTestBuilder
import com.android.build.api.variant.HostTestBuilder
import com.android.build.api.variant.LibraryAndroidComponentsExtension
import com.android.build.gradle.LibraryExtension
import com.mysmsapp.privatesms.convention.configureKotlinAndroid
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidLibraryConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            with(pluginManager) {
                apply("com.android.library")
                apply("org.jetbrains.kotlin.android")
            }

            extensions.configure<LibraryExtension> {
                configureKotlinAndroid(this)
                defaultConfig.consumerProguardFiles("consumer-rules.pro")
            }

            if (path !in FLAVOR_TESTED_LIBRARY_MODULES) {
                extensions.configure<LibraryAndroidComponentsExtension> {
                    beforeVariants(selector().withFlavor("distribution", "offline")) { variantBuilder ->
                        // Keep offline* library runtime AAR variants enabled for :app while skipping duplicate tests.
                        variantBuilder.hostTests[HostTestBuilder.UNIT_TEST_TYPE]?.enable = false
                        variantBuilder.deviceTests[DeviceTestBuilder.ANDROID_TEST_TYPE]?.enable = false
                    }
                }
            }

            pluginManager.apply("privatesms.isolation.verification")
        }
    }

    private companion object {
        val FLAVOR_TESTED_LIBRARY_MODULES = setOf(
            ":feature:backup",
            ":feature:onboarding",
            ":feature:settings",
        )
    }
}
