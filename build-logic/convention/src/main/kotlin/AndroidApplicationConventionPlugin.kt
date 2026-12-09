import com.android.build.api.dsl.ApplicationExtension
import com.mysmsapp.privatesms.convention.configureKotlinAndroid
import com.mysmsapp.privatesms.convention.libs
import com.mysmsapp.privatesms.convention.resolveBrandingProperty
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure

class AndroidApplicationConventionPlugin : Plugin<Project> {
    override fun apply(target: Project) {
        with(target) {
            with(pluginManager) {
                apply("com.android.application")
                apply("org.jetbrains.kotlin.android")
            }

            val appNameVal = resolveBrandingProperty("appName")
            val applicationIdVal = resolveBrandingProperty("applicationId")
            val companyNameVal = providers.gradleProperty("companyName").orNull?.trim() ?: appNameVal
            val versionNameVal = providers.gradleProperty("versionName").orNull?.trim() ?: "0.1.0"
            val versionCodeVal = providers.gradleProperty("versionCode").orNull?.trim()?.toIntOrNull() ?: 1
            val targetSdkVal = libs.findVersion("targetSdk").get().requiredVersion.toInt()

            val validApplicationIdRegex = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
            if (applicationIdVal != applicationIdVal.lowercase() || !validApplicationIdRegex.matches(applicationIdVal)) {
                throw GradleException(
                    "Invalid applicationId '$applicationIdVal'. Android guide for app modules requires a lowercase, multi-segment reverse-DNS identifier."
                )
            }

            extensions.configure<ApplicationExtension> {
                configureKotlinAndroid(this)

                defaultConfig {
                    applicationId = applicationIdVal
                    targetSdk = targetSdkVal
                    versionCode = versionCodeVal
                    versionName = versionNameVal

                    resValue("string", "app_name", appNameVal)
                    buildConfigField("String", "APP_NAME", "\"$appNameVal\"")
                    buildConfigField("String", "BRAND_APP_NAME", "\"$appNameVal\"")
                    buildConfigField("String", "BRAND_PACKAGE_ID", "\"$applicationIdVal\"")
                    buildConfigField("String", "COMPANY_NAME", "\"$companyNameVal\"")
                }

                buildFeatures {
                    buildConfig = true
                }

                productFlavors.named("standard") {
                    buildConfigField("boolean", "OFFLINE_ONLY", "false")
                    buildConfigField("boolean", "IS_OFFLINE_FLAVOR", "false")
                }

                productFlavors.named("offline") {
                    applicationIdSuffix = ".offline"
                    resValue("string", "app_name", "$appNameVal (Offline)")
                    buildConfigField("boolean", "OFFLINE_ONLY", "true")
                    buildConfigField("boolean", "IS_OFFLINE_FLAVOR", "true")
                }

                buildTypes {
                    debug {
                        applicationIdSuffix = ".debug"
                    }
                    release {
                        isMinifyEnabled = true
                        isShrinkResources = true
                        proguardFiles(
                            getDefaultProguardFile("proguard-android-optimize.txt"),
                            "proguard-rules.pro",
                        )
                    }
                }

                packaging {
                    resources {
                        excludes += "/META-INF/{AL2.0,LGPL2.1}"
                    }
                }
            }

            pluginManager.apply("privatesms.isolation.verification")
        }
    }
}
