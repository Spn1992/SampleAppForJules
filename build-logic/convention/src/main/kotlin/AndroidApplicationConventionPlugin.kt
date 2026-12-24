import com.android.build.api.dsl.ApplicationExtension
import com.mysmsapp.privatesms.convention.configureDistributionFlavors
import com.mysmsapp.privatesms.convention.configureKotlinAndroid
import com.mysmsapp.privatesms.convention.libs
import com.mysmsapp.privatesms.convention.resolveBrandingProperty
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.kotlin.dsl.configure
import java.io.File
import java.util.Properties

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
            val versionCodeVal =
                providers
                    .gradleProperty("versionCode")
                    .orNull
                    ?.trim()
                    ?.toIntOrNull() ?: 1
            val targetSdkVal =
                libs
                    .findVersion("targetSdk")
                    .get()
                    .requiredVersion
                    .toInt()

            val validApplicationIdRegex = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
            if (applicationIdVal != applicationIdVal.lowercase() || !validApplicationIdRegex.matches(applicationIdVal)) {
                throw GradleException(
                    "Invalid applicationId '$applicationIdVal'. Android guide for app modules requires a lowercase, multi-segment reverse-DNS identifier.",
                )
            }

            val localSigningProps =
                Properties().also { props ->
                    val propsFile = rootProject.file("signing.properties")
                    if (propsFile.isFile) {
                        propsFile.inputStream().use(props::load)
                    }
                }

            fun resolveReleaseSigningValue(key: String): String? =
                providers
                    .gradleProperty(key)
                    .orNull
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
                    ?: providers
                        .environmentVariable("ORG_GRADLE_PROJECT_$key")
                        .orNull
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    ?: localSigningProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }

            val releaseStoreFilePath = resolveReleaseSigningValue("RELEASE_STORE_FILE")
            val releaseStorePassword = resolveReleaseSigningValue("RELEASE_STORE_PASSWORD")
            val releaseKeyAlias = resolveReleaseSigningValue("RELEASE_KEY_ALIAS")
            val releaseKeyPassword = resolveReleaseSigningValue("RELEASE_KEY_PASSWORD")

            extensions.configure<ApplicationExtension> {
                configureKotlinAndroid(this)
                configureDistributionFlavors()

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

                dependenciesInfo {
                    // Omit encrypted Google Play SDK dependency block (sdkDependencyData.pb) for sideload privacy
                    includeInApk = false
                    includeInBundle = false
                }

                productFlavors.named("standard") {
                    buildConfigField("boolean", "OFFLINE_ONLY", "false")
                }

                productFlavors.named("offline") {
                    applicationIdSuffix = ".offline"
                    resValue("string", "app_name", "$appNameVal (Offline)")
                    buildConfigField("boolean", "OFFLINE_ONLY", "true")
                }

                val releaseSigningConfig =
                    signingConfigs.create("release") {
                        if (releaseStoreFilePath != null) {
                            val expandedPath =
                                if (releaseStoreFilePath.startsWith("~/")) {
                                    System.getProperty("user.home") + releaseStoreFilePath.removePrefix("~")
                                } else {
                                    releaseStoreFilePath
                                }
                            val candidate = File(expandedPath)
                            storeFile = if (candidate.isAbsolute) candidate else rootProject.file(expandedPath)
                            storePassword = releaseStorePassword
                            keyAlias = releaseKeyAlias
                            keyPassword = releaseKeyPassword
                        }
                        enableV1Signing = false
                        enableV2Signing = true
                        enableV3Signing = true
                    }

                buildTypes {
                    debug {
                        applicationIdSuffix = ".debug"
                    }
                    release {
                        isMinifyEnabled = true
                        isShrinkResources = true
                        vcsInfo {
                            include = false
                        }
                        if (releaseSigningConfig.storeFile != null) {
                            signingConfig = releaseSigningConfig
                        }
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

                lint {
                    checkDependencies = true
                    error += "UnusedResources"
                }
            }

            pluginManager.apply("privatesms.isolation.verification")
            pluginManager.apply("privatesms.verification.dependencies")
        }
    }
}
