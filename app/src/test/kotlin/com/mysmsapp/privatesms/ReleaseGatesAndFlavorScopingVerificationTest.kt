package com.mysmsapp.privatesms

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

@Suppress("LargeClass")
class ReleaseGatesAndFlavorScopingVerificationTest {
    private val repoRoot: File by lazy {
        generateSequence(File(System.getProperty("user.dir") ?: ".")) { it.parentFile }
            .firstOrNull { File(it, "settings.gradle.kts").exists() && File(it, "SPEC.md").exists() }
            ?: error("Unable to locate repository root containing settings.gradle.kts and SPEC.md")
    }

    @Test
    fun `distribution flavors are scoped strictly to app, feature-backup, and feature-settings leaving 20 Android libraries unflavored`() {
        assertConventionPluginFlavorDefaults()

        val pureJvmModules = setOf(":domain", ":core:model")
        val flavoredModules = setOf(":app", ":feature:backup", ":feature:settings")
        val allModules =
            Regex(""""(:[a-z0-9:_-]+)"""")
                .findAll(File(repoRoot, "settings.gradle.kts").readText())
                .map { it.groupValues[1] }
                .distinct()
                .toList()

        assertEquals(25, allModules.size)
        val unflavoredAndroidLibraries = allModules.filter { it !in pureJvmModules && it !in flavoredModules }
        assertEquals(20, unflavoredAndroidLibraries.size)

        unflavoredAndroidLibraries.forEach { modulePath ->
            val buildFile = File(repoRoot, "${modulePath.removePrefix(":").replace(":", "/")}/build.gradle.kts")
            val content = buildFile.readText()
            assertFalse(
                content.contains("configureDistributionFlavors"),
                "Flavor-agnostic library $modulePath must not opt into distribution flavors",
            )
            assertFalse(
                content.contains("productFlavors"),
                "Flavor-agnostic library $modulePath must not declare productFlavors",
            )
        }

        listOf("feature/backup/build.gradle.kts", "feature/settings/build.gradle.kts").forEach { rel ->
            val content = File(repoRoot, rel).readText()
            assertTrue(content.contains("configureDistributionFlavors()"), "$rel must call configureDistributionFlavors()")
        }

        // Bounded 256m heap guardrails preserved on core:security and feature:backup
        assertTrue(File(repoRoot, "core/security/build.gradle.kts").readText().contains("maxHeapSize = \"256m\""))
        assertTrue(File(repoRoot, "feature/backup/build.gradle.kts").readText().contains("maxHeapSize = \"256m\""))
    }

    private fun assertConventionPluginFlavorDefaults() {
        val kotlinAndroid =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/com/mysmsapp/privatesms/convention/KotlinAndroid.kt",
            ).readText()
        assertTrue(
            kotlinAndroid.contains("fun CommonExtension.configureDistributionFlavors()"),
            "KotlinAndroid.kt must expose configureDistributionFlavors() helper",
        )
        assertTrue(
            kotlinAndroid.contains("checkReleaseBuilds = true"),
            "KotlinAndroid.kt must enforce checkReleaseBuilds = true",
        )
        assertTrue(
            kotlinAndroid.contains("isIncludeAndroidResources = true"),
            "KotlinAndroid.kt must centralize isIncludeAndroidResources = true",
        )
        assertTrue(
            kotlinAndroid.contains("robolectric.graphicsMode"),
            "KotlinAndroid.kt must centralize robolectric.graphicsMode",
        )
        assertTrue(
            kotlinAndroid.contains("--add-opens=java.base/java.io=ALL-UNNAMED"),
            "KotlinAndroid.kt must centralize JDK 21 --add-opens flags",
        )

        val configureKotlinBody = kotlinAndroid.substringAfter("internal fun Project.configureKotlinAndroid(")
        assertFalse(
            configureKotlinBody.contains("flavorDimensions += \"distribution\""),
            "configureKotlinAndroid must not apply global distribution flavors to every Android library",
        )

        val appPlugin =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt",
            ).readText()
        assertTrue(appPlugin.contains("configureDistributionFlavors()"))

        val composePlugin =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/AndroidComposeConventionPlugin.kt",
            ).readText()
        assertTrue(
            composePlugin.contains("add(\"testImplementation\", libs.findLibrary(\"androidx-compose-ui-test-manifest\").get())"),
            "AndroidComposeConventionPlugin must provide ui-test-manifest in testImplementation for release unit tests",
        )
    }

    @Test
    fun `release signing and Play or VCS metadata suppression are configured in AndroidApplicationConventionPlugin`() {
        val appPlugin =
            File(
                repoRoot,
                "build-logic/convention/src/main/kotlin/AndroidApplicationConventionPlugin.kt",
            ).readText()

        assertTrue(appPlugin.contains("signingConfigs.create(\"release\")"))
        assertTrue(appPlugin.contains("ORG_GRADLE_PROJECT_"))
        assertTrue(appPlugin.contains("enableV1Signing = false"))
        assertTrue(appPlugin.contains("enableV2Signing = true"))
        assertTrue(appPlugin.contains("enableV3Signing = true"))
        assertFalse(appPlugin.contains("enableV1Signing = true"))
        assertTrue(appPlugin.contains("includeInApk = false"))
        assertTrue(appPlugin.contains("includeInBundle = false"))
        assertTrue(appPlugin.contains("vcsInfo"))
        assertTrue(appPlugin.contains("include = false"))
    }

    @Test
    fun `consumer ProGuard rules eliminate wildcard Tink retention and R8 seeds omit unused Tink packages`() {
        val consumerRules = File(repoRoot, "core/security/consumer-rules.pro").readText()
        assertFalse(
            consumerRules.contains("com.google.crypto.tink.**"),
            "core/security/consumer-rules.pro must not retain wildcard com.google.crypto.tink.**",
        )
        assertTrue(consumerRules.contains("com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKeyManager"))
        assertTrue(consumerRules.contains("com.google.crypto.tink.aead.AesGcmKeyManager"))
        assertTrue(consumerRules.contains("com.google.crypto.tink.mac.HmacKeyManager"))

        listOf(
            File(repoRoot, "app/build/outputs/mapping/standardRelease/seeds.txt"),
            File(repoRoot, "app/build/outputs/mapping/offlineRelease/seeds.txt"),
        ).filter { it.isFile }.forEach { seedsFile ->
            val lines = seedsFile.readLines()
            assertTrue(
                lines.any { it.startsWith("com.google.crypto.tink.streamingaead.AesGcmHkdfStreamingKeyManager") },
                "${seedsFile.name} must retain AesGcmHkdfStreamingKeyManager",
            )
            val bloatedPackages =
                listOf(
                    "com.google.crypto.tink.jwt.",
                    "com.google.crypto.tink.signature.",
                    "com.google.crypto.tink.hybrid.",
                    "com.google.crypto.tink.daead.",
                    "com.google.crypto.tink.prf.",
                )
            bloatedPackages.forEach { forbiddenPrefix ->
                assertFalse(
                    lines.any { it.startsWith(forbiddenPrefix) },
                    "Unused Tink package $forbiddenPrefix must not appear in R8 seeds (${seedsFile.relativeTo(repoRoot)})",
                )
            }
        }
    }

    @Test
    @Suppress("ktlint:standard:max-line-length")
    fun `assembled release APKs omit Play and VCS metadata and enforce 16 KB ELF and uncompressed ZIP offsets on all 20 native libraries`() {
        val apks =
            listOf(
                File(repoRoot, "app/build/outputs/apk/standard/release/app-standard-release.apk"),
                File(repoRoot, "app/build/outputs/apk/offline/release/app-offline-release.apk"),
            ).filter { it.isFile }

        apks.forEach { apk ->
            ZipFile(apk).use { zip ->
                val names =
                    zip
                        .entries()
                        .asSequence()
                        .map { it.name }
                        .toSet()
                assertFalse("sdkDependencyData.pb" in names, "${apk.name} must omit sdkDependencyData.pb")
                assertFalse(
                    "META-INF/version-control-info.textproto" in names,
                    "${apk.name} must omit META-INF/version-control-info.textproto",
                )

                val soEntries = names.filter { it.startsWith("lib/") && it.endsWith(".so") }.sorted()
                assertEquals(20, soEntries.size, "${apk.name} must package all 20 native .so libraries across 4 ABIs")
            }

            // Verify uncompressed STORED method and 0x4000 (16 KB) ZIP data offset on every lib/<abi>/*.so
            RandomAccessFile(apk, "r").use { raf ->
                val len = raf.length()
                val searchSize = minOf(len, 65_557L).toInt()
                val tail = ByteArray(searchSize)
                raf.seek(len - searchSize)
                raf.readFully(tail)
                val tailBuf = ByteBuffer.wrap(tail).order(ByteOrder.LITTLE_ENDIAN)
                val eocd = (searchSize - 22 downTo 0).first { tailBuf.getInt(it) == 0x06054b50 }
                val totalEntries = tailBuf.getShort(eocd + 10).toInt() and 0xFFFF
                val cdSize = tailBuf.getInt(eocd + 12).toLong() and 0xFFFF_FFFFL
                val cdOffset = tailBuf.getInt(eocd + 16).toLong() and 0xFFFF_FFFFL

                val cd = ByteArray(cdSize.toInt())
                raf.seek(cdOffset)
                raf.readFully(cd)
                val cdBuf = ByteBuffer.wrap(cd).order(ByteOrder.LITTLE_ENDIAN)

                var cursor = 0
                var verifiedSo = 0
                repeat(totalEntries) {
                    val method = cdBuf.getShort(cursor + 10).toInt() and 0xFFFF
                    val nameLen = cdBuf.getShort(cursor + 28).toInt() and 0xFFFF
                    val extraLen = cdBuf.getShort(cursor + 30).toInt() and 0xFFFF
                    val commentLen = cdBuf.getShort(cursor + 32).toInt() and 0xFFFF
                    val localOffset = cdBuf.getInt(cursor + 42).toLong() and 0xFFFF_FFFFL
                    val name = String(cd, cursor + 46, nameLen, StandardCharsets.UTF_8)
                    cursor += 46 + nameLen + extraLen + commentLen

                    if (name.startsWith("lib/") && name.endsWith(".so")) {
                        verifiedSo++
                        assertEquals(ZipEntry.STORED, method, "${apk.name}!/$name must be stored uncompressed")
                        val localHdr = ByteArray(30)
                        raf.seek(localOffset)
                        raf.readFully(localHdr)
                        val localBuf = ByteBuffer.wrap(localHdr).order(ByteOrder.LITTLE_ENDIAN)
                        val localNameLen = localBuf.getShort(26).toInt() and 0xFFFF
                        val localExtraLen = localBuf.getShort(28).toInt() and 0xFFFF
                        val dataOffset = localOffset + 30L + localNameLen + localExtraLen
                        assertEquals(
                            0L,
                            dataOffset % 0x4000L,
                            "${apk.name}!/$name ZIP data offset 0x${dataOffset.toString(16)} must be 16 KB aligned",
                        )
                    }
                }
                assertEquals(20, verifiedSo)
            }
        }
    }

    @Test
    fun `CI workflow, Dependabot, Detekt config, and SHA-256 verification metadata enforce all release gates`() {
        val ci = File(repoRoot, ".github/workflows/ci.yml").readText()
        val verifyScriptFile = File(repoRoot, "scripts/ci/verify_gradle_gates.sh")
        assertTrue(verifyScriptFile.isFile)
        val verifyScript = verifyScriptFile.readText()

        val pushSection = ci.substringAfter("push:").substringBefore("workflow_dispatch:")
        assertFalse(pushSection.contains("stitch/**"), "on.push.branches must omit stitch/** wildcard")
        assertFalse(pushSection.contains("feat/**"), "on.push.branches must omit feat/** wildcard")
        assertTrue(pushSection.contains("main"), "on.push.branches must include main")
        assertTrue(pushSection.contains("master"), "on.push.branches must include master")
        assertTrue(
            pushSection.contains("feat/calculator-spa-10429529913694183197"),
            "on.push.branches must include the active default branch",
        )
        val concurrencySection = ci.substringAfter("concurrency:").substringBefore("permissions:")
        assertTrue(
            concurrencySection.contains("github.event.pull_request.head.repo.full_name || github.repository"),
            "concurrency.group must scope runs by head repository to isolate fork PRs",
        )
        assertTrue(
            concurrencySection.contains("github.head_ref || github.ref_name"),
            "concurrency.group must unify pull_request and push keys via github.head_ref || github.ref_name",
        )
        assertTrue(
            concurrencySection.contains("github.event_name == 'schedule' && '-schedule' || ''"),
            "concurrency.group must isolate schedule runs with a dedicated -schedule suffix",
        )
        assertTrue(
            concurrencySection.contains("cancel-in-progress: \${{ github.event_name == 'pull_request' }}"),
            "concurrency.cancel-in-progress must cancel only pull_request runs",
        )

        assertTrue(ci.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2"))
        assertTrue(ci.contains("./scripts/ci/verify_gradle_gates.sh --stage test --max-workers=2"))
        assertTrue(ci.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2"))
        assertTrue(ci.contains("--max-workers=2"))
        assertTrue(ci.contains("apksigner"))
        assertTrue(ci.contains("aapt2"))
        assertTrue(ci.contains("gitleaks"))
        assertTrue(ci.contains("--log-opts=\"HEAD\""))
        assertTrue(ci.contains("osv-scanner"))
        assertTrue(ci.contains("./scripts/ci/verify_action_pins.sh"))
        assertTrue(ci.contains("./scripts/ci/verify_action_pins.sh --self-test"))

        assertTrue(verifyScript.contains("--dependency-verification=strict"))
        assertTrue(verifyScript.contains("release-build"))
        assertTrue(verifyScript.contains("assembleStandardRelease"))
        assertTrue(verifyScript.contains("assembleOfflineRelease"))
        assertFalse(Regex("""\blintRelease\b""").containsMatchIn(verifyScript))
        assertTrue(verifyScript.contains(":app:lintStandardRelease"))
        assertTrue(verifyScript.contains(":app:lintOfflineRelease"))
        assertTrue(verifyScript.contains("detekt"))
        assertTrue(verifyScript.contains("spotlessCheck"))
        assertTrue(verifyScript.contains(":app:licensee"))
        assertTrue(verifyScript.contains("generateReleaseCycloneDxSbom"))

        assertTrue(File(repoRoot, ".github/dependabot.yml").isFile)
        assertTrue(File(repoRoot, "config/detekt/detekt.yml").isFile)
        val verificationXml = File(repoRoot, "gradle/verification-metadata.xml")
        assertTrue(verificationXml.isFile && verificationXml.length() > 10_000L)
        assertTrue(verificationXml.readText().contains("<sha256 "))
    }

    @Test
    fun `CI workflow enforces ephemeral-only signing without production secrets or release artifact names`() {
        val ci = File(repoRoot, ".github/workflows/ci.yml").readText()

        listOf(
            "secrets.RELEASE_KEYSTORE_BASE64",
            "secrets.RELEASE_STORE_PASSWORD",
            "secrets.RELEASE_KEY_ALIAS",
            "secrets.RELEASE_KEY_PASSWORD",
            "secrets.RELEASE_",
            "RELEASE_KEYSTORE_BASE64",
        ).forEach { forbiddenSecret ->
            assertFalse(
                ci.contains(forbiddenSecret),
                ".github/workflows/ci.yml must not reference production signing secret $forbiddenSecret",
            )
        }
        assertFalse(
            Regex("(?<!ORG_GRADLE_PROJECT_)RELEASE_(KEYSTORE_BASE64|STORE_PASSWORD|KEY_ALIAS|KEY_PASSWORD)")
                .containsMatchIn(ci),
            ".github/workflows/ci.yml must not reference production RELEASE_* signing secret names",
        )
        listOf(
            "apk-standard-release",
            "apk-offline-release",
            "sha256sums-release",
        ).forEach { forbiddenArtifact ->
            assertFalse(
                ci.contains(forbiddenArtifact),
                ".github/workflows/ci.yml must not upload production artifact name $forbiddenArtifact",
            )
        }
        listOf(
            "apk-standard-ci-ephemeral",
            "apk-offline-ci-ephemeral",
            "sha256sums-ci-ephemeral",
        ).forEach { ephemeralArtifact ->
            assertTrue(
                ci.contains(ephemeralArtifact),
                ".github/workflows/ci.yml must upload ephemeral verification artifact $ephemeralArtifact",
            )
        }
    }

    private fun extractWorkflowJobBlock(
        jobsSection: String,
        jobName: String,
    ): String {
        val header = "  $jobName:\n"
        assertTrue(jobsSection.contains(header), "release.yml must define job '$jobName'")
        val afterHeader = jobsSection.substringAfter(header)
        val nextJobMatch = Regex("""\n  [a-z0-9-]+:\n""").find(afterHeader)
        return if (nextJobMatch != null) afterHeader.substring(0, nextJobMatch.range.first) else afterHeader
    }

    @Test
    fun `release workflow isolates signing secrets to sign-and-package without GITHUB_ENV writes`() {
        val release = File(repoRoot, ".github/workflows/release.yml").readText()
        val jobsSection = release.substringAfter("\njobs:\n")

        val topLevelPermissions = release.substringAfter("permissions:").substringBefore("concurrency:")
        assertTrue(topLevelPermissions.contains("contents: read"))
        listOf("contents: write", "id-token: write", "attestations: write").forEach { assertFalse(topLevelPermissions.contains(it)) }

        assertFalse(release.contains("GITHUB_ENV"), ".github/workflows/release.yml must never write signing variables to GITHUB_ENV")
        assertFalse(
            Regex("""ORG_GRADLE_PROJECT_RELEASE_[^\n]*>>\s*"?${'$'}GITHUB_ENV"?""").containsMatchIn(release),
            ".github/workflows/release.yml must never export ORG_GRADLE_PROJECT_RELEASE_* to GITHUB_ENV",
        )
        assertFalse(jobsSection.contains("  build-and-verify:\n"), "release.yml must replace monolithic build-and-verify")

        val verifyQuick = extractWorkflowJobBlock(jobsSection, "verify-quick-and-version")
        val verifyIsolation = extractWorkflowJobBlock(jobsSection, "verify-isolation-gates")
        val verifyUnitTests = extractWorkflowJobBlock(jobsSection, "verify-unit-tests")
        val verifyRoborazziTests = extractWorkflowJobBlock(jobsSection, "verify-roborazzi-tests")
        val verifyAndroidLint = extractWorkflowJobBlock(jobsSection, "verify-android-lint")
        val verifyAndroidLintOffline = extractWorkflowJobBlock(jobsSection, "verify-android-lint-offline")
        val verifyStaticAndSbom = extractWorkflowJobBlock(jobsSection, "verify-static-and-sbom")
        val publishRelease = extractWorkflowJobBlock(jobsSection, "publish-release")

        mapOf(
            "verify-quick-and-version" to verifyQuick,
            "verify-isolation-gates" to verifyIsolation,
            "verify-unit-tests" to verifyUnitTests,
            "verify-roborazzi-tests" to verifyRoborazziTests,
            "verify-android-lint" to verifyAndroidLint,
            "verify-android-lint-offline" to verifyAndroidLintOffline,
            "verify-static-and-sbom" to verifyStaticAndSbom,
            "publish-release" to publishRelease,
        ).forEach { (jobName, jobBody) ->
            assertFalse(jobBody.contains("secrets.RELEASE_"), "Unprivileged job '$jobName' must not reference secrets.RELEASE_*")
            assertFalse(jobBody.contains("ORG_GRADLE_PROJECT_RELEASE_"), "Job '$jobName' must not reference ORG_GRADLE_PROJECT_RELEASE_*")
        }

        assertTrue(verifyQuick.contains("gitleaks") && verifyQuick.contains("./scripts/ci/verify_restricted_onboarding.sh --self-test"))
        assertTrue(verifyQuick.contains("./scripts/ci/verify_action_pins.sh"))
        assertTrue(verifyQuick.contains("./scripts/ci/verify_action_pins.sh --self-test"))
        assertReleaseIsolationJobConfig(verifyIsolation)
        assertTrue(verifyUnitTests.contains("./.github/actions/setup-android-gradle"))
        assertTrue(verifyUnitTests.contains("SKIP_ROBORAZZI: \"true\""))
        assertTrue(verifyUnitTests.contains("./scripts/ci/verify_gradle_gates.sh --stage test --max-workers=2"))
        assertTrue(verifyUnitTests.contains("name: unit-test-reports"))
        assertFalse(verifyUnitTests.contains("name: roborazzi-diffs"))
        assertTrue(verifyRoborazziTests.contains("./.github/actions/setup-android-gradle"))
        assertTrue(verifyRoborazziTests.contains("./scripts/ci/verify_gradle_gates.sh --stage roborazzi --max-workers=2"))
        assertTrue(verifyRoborazziTests.contains("name: roborazzi-diffs"))
        assertReleaseAndroidLintJobConfig(verifyAndroidLint, "lint-standard", "android-lint-standard-reports")
        assertReleaseAndroidLintJobConfig(verifyAndroidLintOffline, "lint-offline", "android-lint-offline-reports")
        assertTrue(verifyStaticAndSbom.contains("./.github/actions/setup-android-gradle"))
        assertTrue(verifyStaticAndSbom.contains("STATIC_TRACK: quality-and-sbom"))
        assertTrue(verifyStaticAndSbom.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2"))
        assertTrue(verifyStaticAndSbom.contains("osv-scanner") && verifyStaticAndSbom.contains("name: release-sboms"))
        assertTrue(verifyStaticAndSbom.contains("name: static-analysis-reports"))
        assertFalse(release.contains("actions/setup-java"), "release.yml must reuse ./.github/actions/setup-android-gradle")
        assertFalse(release.contains("android-actions/setup-android"), "release.yml must reuse ./.github/actions/setup-android-gradle")
        assertFalse(release.contains("./gradlew"), "release.yml must delegate Gradle invocations to verify_gradle_gates.sh")
    }

    private fun assertReleaseIsolationJobConfig(jobBody: String) {
        assertTrue(jobBody.contains("timeout-minutes: 35"), "release.yml verify-isolation-gates must set timeout-minutes: 35")
        assertTrue(jobBody.contains("persist-credentials: false"), "release.yml verify-isolation-gates must disable credential persistence")
        assertTrue(
            jobBody.contains("./.github/actions/setup-android-gradle"),
            "release.yml verify-isolation-gates must reuse setup-android-gradle",
        )
        assertTrue(jobBody.contains("BUILD_TRACK: isolation"), "release.yml verify-isolation-gates must set BUILD_TRACK: isolation")
        assertTrue(
            jobBody.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2"),
            "release.yml verify-isolation-gates must run verify_gradle_gates.sh --stage build --max-workers=2",
        )
        assertFalse(jobBody.contains("environment:"), "release.yml verify-isolation-gates must remain unprivileged without environment:")
        assertFalse(jobBody.contains("cache-read-only:"), "release.yml verify-isolation-gates must remain read-only on Gradle cache")
    }

    private fun assertReleaseAndroidLintJobConfig(
        jobBody: String,
        expectedTrack: String,
        expectedArtifactName: String,
    ) {
        assertTrue(jobBody.contains("./.github/actions/setup-android-gradle"))
        assertTrue(jobBody.contains("STATIC_TRACK: $expectedTrack"))
        assertTrue(jobBody.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2"))
        assertTrue(jobBody.contains("name: $expectedArtifactName"))
    }

    @Test
    fun `release workflow shreds keystore in sign-and-package and wires split outputs to publish-release`() {
        val release = File(repoRoot, ".github/workflows/release.yml").readText()
        val jobsSection = release.substringAfter("\njobs:\n")
        val signAndPackage = extractWorkflowJobBlock(jobsSection, "sign-and-package")
        val publishRelease = extractWorkflowJobBlock(jobsSection, "publish-release")

        val signNeeds = signAndPackage.substringAfter("needs:").substringBefore("runs-on:")
        listOf(
            "verify-quick-and-version",
            "verify-isolation-gates",
            "verify-unit-tests",
            "verify-roborazzi-tests",
            "verify-android-lint",
            "verify-android-lint-offline",
            "verify-static-and-sbom",
        ).forEach { dep -> assertTrue(signNeeds.contains(dep), "sign-and-package must depend on '$dep'") }

        listOf(
            "secrets.RELEASE_KEYSTORE_BASE64",
            "secrets.RELEASE_STORE_PASSWORD",
            "secrets.RELEASE_KEY_ALIAS",
            "secrets.RELEASE_KEY_PASSWORD",
        ).forEach { secretRef ->
            assertTrue(signAndPackage.contains(secretRef), "sign-and-package must bind $secretRef")
        }
        assertFalse(
            signAndPackage.contains("keytool -genkeypair"),
            "release.yml must never fall back to generating an ephemeral keystore",
        )

        assertTrue(
            signAndPackage.contains("./.github/actions/setup-android-gradle"),
            "sign-and-package must reuse ./.github/actions/setup-android-gradle",
        )
        assertTrue(
            signAndPackage.contains("./scripts/ci/verify_gradle_gates.sh --stage release-assemble --max-workers=2"),
            "sign-and-package must run verify_gradle_gates.sh --stage release-assemble --max-workers=2",
        )
        assertFalse(
            signAndPackage.contains("--stage release-build"),
            "sign-and-package must not repeat isolation checks via --stage release-build",
        )
        assertTrue(signAndPackage.contains("trap "), "Assembly step must register a bash trap for keystore cleanup")
        assertTrue(signAndPackage.contains("if: always()"), "sign-and-package must include an if: always() cleanup step")
        assertTrue(signAndPackage.contains("shred -u"), "Keystore cleanup must overwrite and delete with shred -u")
        assertTrue(signAndPackage.contains("rm -f"), "Keystore cleanup must include rm -f fallback")
        assertTrue(signAndPackage.contains("privatesms-release.jks"))

        val cleanupIdx = signAndPackage.indexOf("if: always()")
        val verifyApksIdx = signAndPackage.indexOf("id: verify-apks")
        assertTrue(cleanupIdx in 0 until verifyApksIdx, "if: always() keystore cleanup must run before verify-apks")
        assertFalse(
            signAndPackage.substring(cleanupIdx).contains("secrets.RELEASE_"),
            "Steps after keystore cleanup in sign-and-package must not receive signing secrets",
        )
        assertTrue(signAndPackage.contains("name: release-sboms"))
        assertTrue(signAndPackage.contains("name: release-bundle"))

        assertPublishReleaseWiring(publishRelease)
    }

    private fun assertPublishReleaseWiring(publishRelease: String) {
        val publishNeeds = publishRelease.substringAfter("needs:").substringBefore("runs-on:")
        assertTrue(publishNeeds.contains("verify-quick-and-version"))
        assertTrue(publishNeeds.contains("sign-and-package"))
        assertTrue(publishRelease.contains("needs.verify-quick-and-version.outputs.release_tag"))
        assertTrue(publishRelease.contains("needs.verify-quick-and-version.outputs.version_name"))
        assertTrue(publishRelease.contains("needs.sign-and-package.outputs.cert_sha256_colon"))
        assertTrue(publishRelease.contains("needs.sign-and-package.outputs.cert_sha256_hex"))
        assertTrue(publishRelease.contains("contents: write"))
        assertTrue(publishRelease.contains("id-token: write"))
        assertTrue(publishRelease.contains("attestations: write"))
    }

    @Test
    fun `release workflow enforces release environment and guarded manual dispatch`() {
        val release = File(repoRoot, ".github/workflows/release.yml").readText()
        val jobsSection = release.substringAfter("\njobs:\n")
        val verifyQuick = extractWorkflowJobBlock(jobsSection, "verify-quick-and-version")
        val signAndPackage = extractWorkflowJobBlock(jobsSection, "sign-and-package")
        val publishRelease = extractWorkflowJobBlock(jobsSection, "publish-release")

        val concurrencySection = release.substringAfter("concurrency:").substringBefore("\njobs:\n")
        assertTrue(
            concurrencySection.contains("group: release-\${{ inputs.tag || github.ref_name }}"),
            "release.yml must key top-level concurrency.group on inputs.tag || github.ref_name",
        )
        assertTrue(
            concurrencySection.contains("cancel-in-progress: false"),
            "release.yml must keep concurrency.cancel-in-progress: false",
        )
        assertTrue(
            publishRelease.contains("group: release-publish-\${{ needs.verify-quick-and-version.outputs.release_tag }}"),
            "publish-release must serialize on release-publish-<release_tag> with a distinct prefix",
        )
        assertTrue(
            publishRelease.substringAfter("concurrency:").substringBefore("permissions:").contains("cancel-in-progress: false"),
            "publish-release concurrency must keep cancel-in-progress: false",
        )

        val releaseEnvRegex = Regex("""^    environment:\s*release\s*$""", RegexOption.MULTILINE)
        assertTrue(
            releaseEnvRegex.containsMatchIn(signAndPackage),
            "sign-and-package must declare environment: release",
        )
        assertTrue(
            releaseEnvRegex.containsMatchIn(publishRelease),
            "publish-release must declare environment: release",
        )

        assertTrue(
            verifyQuick.contains("github.event.repository.default_branch"),
            "validate-version must read github.event.repository.default_branch for workflow_dispatch policy",
        )
        assertTrue(
            verifyQuick.contains("workflow_dispatch"),
            "validate-version must enforce ref guardrails for workflow_dispatch",
        )
        assertTrue(
            verifyQuick.contains("git rev-parse"),
            "validate-version must reject workflow_dispatch tags pointing to a different commit",
        )
    }

    @Test
    fun `release workflow publishes idempotently via draft upload before attestation and draft promotion`() {
        val release = File(repoRoot, ".github/workflows/release.yml").readText()
        val jobsSection = release.substringAfter("\njobs:\n")
        val publishRelease = extractWorkflowJobBlock(jobsSection, "publish-release")

        val viewIdx = publishRelease.indexOf("gh release view \"\$RELEASE_TAG\" --json isDraft")
        val createDraftIdx = publishRelease.indexOf("gh release create")
        val clobberUploadIdx = publishRelease.indexOf("gh release upload")
        val attestIdx =
            Regex(
                """uses:\s*actions/attest-build-provenance@""" +
                    """(?:e8998f949152b193b063cb0ec769d69d929409be\s+#\s*v2(?:\.[0-9]+)*""" +
                    """|4d101475d8b20a2381f78447822ac1eab6504dd8\s+#\s*v4(?:\.[0-9]+)*)\b""",
            ).find(publishRelease)
                ?.range
                ?.first ?: -1
        val promoteIdx = publishRelease.indexOf("gh release edit \"\$RELEASE_TAG\" --draft=false")

        assertTrue(viewIdx >= 0, "publish-release must inspect existing release via gh release view --json isDraft")
        assertTrue(
            attestIdx >= 0,
            "publish-release must run actions/attest-build-provenance pinned to the v2.4.0 or v4.2.2 commit SHA",
        )
        assertTrue(viewIdx < attestIdx, "gh release view check must run before actions/attest-build-provenance")
        assertTrue(
            publishRelease.substring(viewIdx, attestIdx).contains("--draft"),
            "publish-release must create missing releases as drafts (--draft) before attestation",
        )
        assertTrue(
            createDraftIdx in (viewIdx + 1) until attestIdx,
            "gh release create --draft must run after gh release view and before attestation",
        )
        assertTrue(
            clobberUploadIdx in (viewIdx + 1) until attestIdx,
            "gh release upload must run before attestation for draft retries",
        )
        assertTrue(
            publishRelease.substring(clobberUploadIdx, attestIdx).contains("--clobber"),
            "publish-release must re-upload draft assets with --clobber",
        )
        assertTrue(
            promoteIdx > attestIdx,
            "publish-release must promote the draft via gh release edit --draft=false after attestation",
        )
    }

    @Test
    fun `every GitHub Actions workflow job sets a positive timeout-minutes of 90 or less`() {
        val workflowsDir = File(repoRoot, ".github/workflows")
        val workflowFiles =
            workflowsDir
                .listFiles { file -> file.isFile && (file.extension == "yml" || file.extension == "yaml") }
                ?.sortedBy { it.name }
                .orEmpty()
        assertTrue(workflowFiles.isNotEmpty(), "Expected at least one workflow file under .github/workflows")

        val jobHeaderRegex = Regex("""^  ([A-Za-z0-9_-]+):\s*$""")
        val topLevelKeyRegex = Regex("""^[A-Za-z0-9_-]+:""")
        val jobTimeoutRegex = Regex("""^    timeout-minutes:\s*(\d+)\s*(?:#.*)?$""")

        workflowFiles.forEach { workflowFile ->
            val lines = workflowFile.readLines()
            val jobsStartIndex = lines.indexOfFirst { it.trimEnd() == "jobs:" }
            assertTrue(jobsStartIndex >= 0, "${workflowFile.name} must define a top-level jobs: section")

            val jobs = linkedMapOf<String, MutableList<String>>()
            var currentJob: String? = null
            for (line in lines.drop(jobsStartIndex + 1)) {
                if (topLevelKeyRegex.containsMatchIn(line)) {
                    break
                }
                val jobMatch = jobHeaderRegex.matchEntire(line)
                if (jobMatch != null) {
                    currentJob = jobMatch.groupValues[1]
                    jobs[currentJob] = mutableListOf()
                } else if (currentJob != null) {
                    jobs.getValue(currentJob).add(line)
                }
            }

            assertTrue(jobs.isNotEmpty(), "${workflowFile.name} must define at least one job")
            jobs.forEach { (jobName, jobLines) ->
                val timeoutMatch = jobLines.firstNotNullOfOrNull { jobTimeoutRegex.matchEntire(it) }
                assertTrue(
                    timeoutMatch != null,
                    "${workflowFile.name} job '$jobName' must set job-level timeout-minutes",
                )
                val timeoutMinutes = timeoutMatch!!.groupValues[1].toInt()
                assertTrue(
                    timeoutMinutes in 1..90,
                    "${workflowFile.name} job '$jobName' timeout-minutes ($timeoutMinutes) must be in 1..90",
                )
            }
        }

        val ci = File(workflowsDir, "ci.yml").readText()
        assertTrue(
            Regex("""timeout-minutes:\s*30\s*\n\s+uses:\s*reactivecircus/android-emulator-runner@[0-9a-f]{40}\s+#\s*v2(?:\.[0-9]+)*\b""")
                .containsMatchIn(ci),
            "ci.yml must set step-level timeout-minutes: 30 on reactivecircus/android-emulator-runner pinned to a v2 commit SHA",
        )
    }

    @Test
    fun `every GitHub Actions checkout disables credential persistence and refresh workflow isolates write privileges`() {
        val workflowsDir = File(repoRoot, ".github/workflows")
        val workflowFiles =
            workflowsDir
                .listFiles { file -> file.isFile && (file.extension == "yml" || file.extension == "yaml") }
                ?.sortedBy { it.name }
                .orEmpty()
        assertTrue(workflowFiles.isNotEmpty(), "Expected at least one workflow file under .github/workflows")

        val checkoutRegex = Regex("""(?m)^\s*(?:-\s+)?uses:\s*actions/checkout@[0-9a-f]{40}\b""")
        val persistFalseRegex = Regex("""(?m)^\s+persist-credentials:\s*false\s*(?:#.*)?$""")
        var totalCheckouts = 0

        workflowFiles.forEach { workflowFile ->
            parseWorkflowJobs(workflowFile).forEach { (jobName, jobBlock) ->
                val stepBlocks = extractWorkflowStepBlocks(jobBlock)
                stepBlocks.forEachIndexed { idx, stepBlock ->
                    if (checkoutRegex.containsMatchIn(stepBlock)) {
                        totalCheckouts++
                        assertTrue(
                            persistFalseRegex.containsMatchIn(stepBlock),
                            "${workflowFile.name} job '$jobName' step #${idx + 1} uses actions/checkout " +
                                "without 'persist-credentials: false'",
                        )
                    }
                }
            }
        }
        assertTrue(
            totalCheckouts >= 16,
            "Expected at least 16 hardened actions/checkout steps across .github/workflows/, found $totalCheckouts",
        )
        assertRefreshWorkflowPrivilegeSplit(workflowsDir)
    }

    private fun assertRefreshWorkflowPrivilegeSplit(workflowsDir: File) {
        val refreshJobs = parseWorkflowJobs(File(workflowsDir, "refresh-gradle-verification.yml"))
        val refreshJob = refreshJobs.getValue("refresh-verification-metadata")
        val commitJob = refreshJobs.getValue("commit-verification-metadata")

        assertFalse(
            refreshJob.contains("contents: write"),
            "refresh-verification-metadata must remain read-only and must not grant contents: write",
        )
        assertTrue(
            refreshJob.contains("contents: read") && refreshJob.contains("pull-requests: read"),
            "refresh-verification-metadata must declare contents: read and pull-requests: read",
        )
        assertTrue(
            refreshJob.contains("ref: \${{ steps.validate-pr.outputs.head_sha }}"),
            "refresh-verification-metadata must check out the validated head_sha commit instead of mutable head_ref",
        )
        assertFalse(
            Regex("""(?m)^\s+ref:\s*\$\{\{\s*steps\.validate-pr\.outputs\.head_ref\s*\}\}""").containsMatchIn(refreshJob),
            "refresh-verification-metadata must not check out mutable head_ref",
        )

        assertTrue(
            commitJob.contains("contents: write") && commitJob.contains("pull-requests: read"),
            "commit-verification-metadata must scope contents: write and pull-requests: read to the commit job",
        )
        assertFalse(
            commitJob.contains("./gradlew") ||
                commitJob.contains("refresh_verification_metadata.sh") ||
                commitJob.contains("setup-android-gradle"),
            "commit-verification-metadata must not execute Gradle commands",
        )
    }

    private fun extractWorkflowStepBlocks(jobBlock: String): List<String> {
        val lines = jobBlock.lines()
        val stepsStart = lines.indexOfFirst { it.trimEnd() == "    steps:" }
        if (stepsStart < 0) return emptyList()
        val blocks = mutableListOf<MutableList<String>>()
        for (line in lines.drop(stepsStart + 1)) {
            if (line.startsWith("      - ")) {
                blocks.add(mutableListOf(line))
            } else if (blocks.isNotEmpty()) {
                blocks.last().add(line)
            }
        }
        return blocks.map { it.joinToString("\n") }
    }

    @Test
    fun `CI and release workflows install verified security scanners without raw curl downloads`() {
        val rawCurlScannerRegex = Regex("""\bcurl\b[\s\S]{0,200}(gitleaks|osv-scanner|actionlint)""", RegexOption.IGNORE_CASE)
        val directScannerUrlRegex =
            Regex("""github\.com/(gitleaks/gitleaks|google/osv-scanner|rhysd/actionlint)/releases/""", RegexOption.IGNORE_CASE)

        listOf(".github/workflows/ci.yml", ".github/workflows/release.yml").forEach { path ->
            val workflow = File(repoRoot, path).readText()
            assertTrue(
                workflow.contains("./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\""),
                "$path must install security scanners via scripts/ci/install_security_scanners.sh",
            )
            assertTrue(
                workflow.contains("./scripts/ci/install_security_scanners.sh --self-test"),
                "$path must run ./scripts/ci/install_security_scanners.sh --self-test",
            )
            assertFalse(
                rawCurlScannerRegex.containsMatchIn(workflow),
                "$path must not download gitleaks or osv-scanner via raw curl",
            )
            assertFalse(
                directScannerUrlRegex.containsMatchIn(workflow),
                "$path must not embed direct gitleaks or osv-scanner release URLs",
            )
        }

        val ciJobs = File(repoRoot, ".github/workflows/ci.yml").readText().substringAfter("\njobs:\n")
        val quickChecks = extractWorkflowJobBlock(ciJobs, "quick-checks")
        val staticAnalysisAndSbom = extractWorkflowJobBlock(ciJobs, "static-analysis-and-sbom")

        val releaseJobs = File(repoRoot, ".github/workflows/release.yml").readText().substringAfter("\njobs:\n")
        val verifyQuick = extractWorkflowJobBlock(releaseJobs, "verify-quick-and-version")
        val verifyStaticAndSbom = extractWorkflowJobBlock(releaseJobs, "verify-static-and-sbom")
        assertTrue(quickChecks.contains("./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\" --only actionlint"))
        assertTrue(verifyQuick.contains("./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\""))
        assertTrue(verifyQuick.contains("./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\" --only actionlint"))
        assertTrue(verifyQuick.contains("./scripts/ci/install_security_scanners.sh --self-test"))
        assertTrue(verifyStaticAndSbom.contains("./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\""))
        assertTrue(verifyStaticAndSbom.contains("\"\$RUNNER_TEMP/security-bin/osv-scanner\""))

        listOf(
            "ci.yml:quick-checks" to quickChecks,
            "ci.yml:static-analysis-and-sbom" to staticAnalysisAndSbom,
            "release.yml:verify-quick-and-version" to verifyQuick,
            "release.yml:verify-static-and-sbom" to verifyStaticAndSbom,
        ).forEach { (jobLabel, jobBlock) ->
            assertScannerJobCachingAndAuth(jobLabel, jobBlock)
        }
    }

    private fun assertScannerJobCachingAndAuth(
        jobLabel: String,
        jobBlock: String,
    ) {
        val pinnedCacheRegex = Regex("""uses:\s*actions/cache@[0-9a-f]{40}\s+#\s*v[0-9]+(?:\.[0-9]+)*\b""")
        val cacheMatch = pinnedCacheRegex.find(jobBlock)
        assertTrue(
            cacheMatch != null,
            "$jobLabel must configure SHA-pinned actions/cache for security scanners",
        )
        val installIdx = jobBlock.indexOf("./scripts/ci/install_security_scanners.sh \"\$RUNNER_TEMP/security-bin\"")
        assertTrue(
            installIdx > cacheMatch!!.range.first,
            "$jobLabel must restore actions/cache before running install_security_scanners.sh",
        )
        assertTrue(
            jobBlock.contains("hashFiles('scripts/ci/install_security_scanners.sh')"),
            "$jobLabel must key actions/cache on scripts/ci/install_security_scanners.sh",
        )
        assertTrue(
            jobBlock.contains("path: \${{ runner.temp }}/security-scanner-cache"),
            "$jobLabel must cache \${{ runner.temp }}/security-scanner-cache",
        )
        assertTrue(
            jobBlock.contains("GITHUB_TOKEN: \${{ github.token }}"),
            "$jobLabel must pass GITHUB_TOKEN to install_security_scanners.sh",
        )
        assertTrue(
            jobBlock.contains("SECURITY_SCANNER_CACHE_DIR: \${{ runner.temp }}/security-scanner-cache"),
            "$jobLabel must pass SECURITY_SCANNER_CACHE_DIR to install_security_scanners.sh",
        )
    }

    @Test
    fun `Roborazzi checks run in verify_gradle_gates and instrumented matrix reuses upstream APKs`() {
        val verifyScript = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        listOf(
            ":feature:inbox:verifyRoborazziDebug",
            ":feature:finance:verifyRoborazziDebug",
            ":feature:settings:verifyRoborazziStandardDebug",
        ).forEach { task ->
            assertTrue(verifyScript.contains(task), "verify_gradle_gates.sh must include $task")
        }

        val ciJobs = File(repoRoot, ".github/workflows/ci.yml").readText().substringAfter("\njobs:\n")
        assertSplitCiApkBuildJobs(ciJobs)

        val unitTestsJob = extractWorkflowJobBlock(ciJobs, "unit-tests")
        val matrixJob = extractWorkflowJobBlock(ciJobs, "instrumented-sideload-matrix")

        assertFalse(
            unitTestsJob.contains("./gradlew"),
            "ci.yml unit-tests must delegate Roborazzi checks to verify_gradle_gates.sh",
        )
        assertTrue(
            matrixJob.contains("needs: [quick-checks, build-debug-apks]"),
            "instrumented-sideload-matrix must depend on [quick-checks, build-debug-apks]",
        )
        assertTrue(matrixJob.contains("name: apk-offline-debug"), "matrix job must download apk-offline-debug")
        assertTrue(
            matrixJob.contains("name: apk-offline-debug-androidTest"),
            "matrix job must download apk-offline-debug-androidTest",
        )
        assertTrue(matrixJob.contains("--diagnostics-dir"), "matrix job must pass --diagnostics-dir")
        assertTrue(
            matrixJob.contains("name: instrumented-diagnostics-api-\${{ matrix.api-level }}"),
            "matrix job must upload per-API diagnostics on failure",
        )
        assertFalse(matrixJob.contains("./gradlew"), "instrumented-sideload-matrix must not invoke ./gradlew")
    }

    private fun assertSplitCiApkBuildJobs(ciJobs: String) {
        assertFalse(
            ciJobs.contains("  build-and-sign-apks:\n"),
            "ci.yml must replace monolithic build-and-sign-apks with parallel APK build jobs",
        )
        assertVerifyIsolationGatesAndDebugBuildJobs(ciJobs)
        val standardReleaseJob = extractWorkflowJobBlock(ciJobs, "build-standard-release-apk")
        val offlineReleaseJob = extractWorkflowJobBlock(ciJobs, "build-offline-release-apk")
        val buildAndVerifyJob = extractWorkflowJobBlock(ciJobs, "build-and-verify")

        assertTrue(
            standardReleaseJob.contains("name: apk-standard-ci-ephemeral") &&
                standardReleaseJob.contains("name: sha256sums-standard-release-ci-ephemeral"),
            "build-standard-release-apk must upload standard release APK and checksum artifact",
        )
        assertTrue(
            offlineReleaseJob.contains("if: github.event_name != 'pull_request'") &&
                offlineReleaseJob.contains("name: apk-offline-ci-ephemeral") &&
                offlineReleaseJob.contains("name: sha256sums-offline-release-ci-ephemeral"),
            "build-offline-release-apk must gate on non-PR events and upload offline release APK and checksum artifact",
        )
        assertTrue(
            buildAndVerifyJob.contains("if: \${{ !cancelled() && github.event.action != 'closed' }}"),
            "build-and-verify must skip on cancelled and closed-PR CI runs via " +
                "if: \${{ !cancelled() && github.event.action != 'closed' }}",
        )
        assertFalse(
            buildAndVerifyJob.contains("if: always()"),
            "build-and-verify must not use if: always() which fails cancelled PR runs",
        )
        val buildAndVerifyNeeds = buildAndVerifyJob.substringAfter("needs:").substringBefore("runs-on:")
        listOf(
            "quick-checks",
            "verify-isolation-gates",
            "build-debug-apks",
            "build-standard-release-apk",
            "build-offline-release-apk",
            "unit-tests",
            "roborazzi-tests",
            "android-lint",
            "android-lint-offline",
            "static-analysis-and-sbom",
            "instrumented-sideload-matrix",
        ).forEach { dep -> assertTrue(buildAndVerifyNeeds.contains(dep), "build-and-verify must depend on '$dep'") }
        assertBuildAndVerifySideloadMatrixGate(buildAndVerifyJob)
        assertTrue(
            buildAndVerifyJob.contains("name: sha256sums-debug-ci-ephemeral") &&
                buildAndVerifyJob.contains("name: sha256sums-standard-release-ci-ephemeral") &&
                buildAndVerifyJob.contains("name: sha256sums-offline-release-ci-ephemeral") &&
                buildAndVerifyJob.contains("name: sha256sums-ci-ephemeral"),
            "build-and-verify must download per-job checksum artifacts and upload merged sha256sums-ci-ephemeral",
        )
    }

    private fun assertVerifyIsolationGatesAndDebugBuildJobs(ciJobs: String) {
        val isolationJob = extractWorkflowJobBlock(ciJobs, "verify-isolation-gates")
        assertTrue(
            isolationJob.contains("if: github.event.action != 'closed'"),
            "verify-isolation-gates must skip closed pull_request events",
        )
        assertTrue(
            isolationJob.contains("timeout-minutes: 35"),
            "verify-isolation-gates must set timeout-minutes: 35",
        )
        assertTrue(
            isolationJob.contains("BUILD_TRACK: isolation") &&
                isolationJob.contains("./scripts/ci/verify_gradle_gates.sh --stage build --max-workers=2"),
            "verify-isolation-gates must run verify_gradle_gates.sh --stage build --max-workers=2 with BUILD_TRACK: isolation",
        )
        assertFalse(
            isolationJob.contains("cache-read-only:"),
            "verify-isolation-gates must inherit the default read-only Gradle cache setting",
        )
        val debugBuildJob = extractWorkflowJobBlock(ciJobs, "build-debug-apks")
        assertTrue(
            debugBuildJob.contains("timeout-minutes: 35") &&
                debugBuildJob.contains("name: apk-standard-debug") &&
                debugBuildJob.contains("name: apk-offline-debug") &&
                debugBuildJob.contains("name: apk-offline-debug-androidTest") &&
                debugBuildJob.contains("name: sha256sums-debug-ci-ephemeral"),
            "build-debug-apks must set timeout-minutes: 35 and upload debug APKs, androidTest APK, and debug checksum artifact",
        )
    }

    private fun assertBuildAndVerifySideloadMatrixGate(buildAndVerifyJob: String) {
        assertTrue(
            buildAndVerifyJob.contains("VERIFY_ISOLATION_GATES_RESULT: \${{ needs.verify-isolation-gates.result }}") &&
                buildAndVerifyJob.contains("""[ "${'$'}VERIFY_ISOLATION_GATES_RESULT" != "success" ]"""),
            "build-and-verify must validate VERIFY_ISOLATION_GATES_RESULT == success",
        )
        assertTrue(
            buildAndVerifyJob.contains("ANDROID_LINT_RESULT: \${{ needs.android-lint.result }}") &&
                buildAndVerifyJob.contains("""[ "${'$'}ANDROID_LINT_RESULT" != "success" ]"""),
            "build-and-verify must validate ANDROID_LINT_RESULT == success",
        )
        assertTrue(
            buildAndVerifyJob.contains("ANDROID_LINT_OFFLINE_RESULT: \${{ needs.android-lint-offline.result }}") &&
                buildAndVerifyJob.contains("""echo "android-lint-offline: ${'$'}ANDROID_LINT_OFFLINE_RESULT""""),
            "build-and-verify must bind and log ANDROID_LINT_OFFLINE_RESULT",
        )
        val offlineLintPrSkipCheck =
            """elif [ "${'$'}{GITHUB_EVENT_NAME:-}" = "pull_request" ] && """ +
                """[ "${'$'}ANDROID_LINT_OFFLINE_RESULT" = "skipped" ]; then"""
        assertTrue(
            buildAndVerifyJob.contains("""if [ "${'$'}ANDROID_LINT_OFFLINE_RESULT" = "success" ]; then""") &&
                buildAndVerifyJob.contains(offlineLintPrSkipCheck) &&
                buildAndVerifyJob.contains("""[ "${'$'}ANDROID_LINT_OFFLINE_OK" != "true" ]"""),
            "build-and-verify must require android-lint-offline success on non-PR runs and allow skipped only on pull_request",
        )
        assertTrue(
            buildAndVerifyJob.contains("INSTRUMENTED_SIDELOAD_MATRIX_RESULT: \${{ needs.instrumented-sideload-matrix.result }}"),
            "build-and-verify must bind INSTRUMENTED_SIDELOAD_MATRIX_RESULT from needs.instrumented-sideload-matrix.result",
        )
        assertTrue(
            buildAndVerifyJob.contains("""echo "instrumented-sideload-matrix: ${'$'}INSTRUMENTED_SIDELOAD_MATRIX_RESULT""""),
            "build-and-verify must log instrumented-sideload-matrix job status",
        )
        assertTrue(
            buildAndVerifyJob.contains("""if [ "${'$'}INSTRUMENTED_SIDELOAD_MATRIX_RESULT" = "success" ]; then"""),
            "build-and-verify must require instrumented-sideload-matrix success on non-PR runs",
        )
        val prSkipCheck =
            """elif [ "${'$'}{GITHUB_EVENT_NAME:-}" = "pull_request" ] && """ +
                """[ "${'$'}INSTRUMENTED_SIDELOAD_MATRIX_RESULT" = "skipped" ]; then"""
        assertTrue(
            buildAndVerifyJob.contains(prSkipCheck),
            "build-and-verify must allow instrumented-sideload-matrix to skip only on pull_request events",
        )
        assertTrue(
            buildAndVerifyJob.contains("""[ "${'$'}SIDELOAD_MATRIX_OK" != "true" ]"""),
            "build-and-verify must fail when SIDELOAD_MATRIX_OK is not true",
        )
    }

    private fun parseWorkflowJobs(workflowFile: File): Map<String, String> {
        val lines = workflowFile.readLines()
        val jobsStart = lines.indexOfFirst { it.trimEnd() == "jobs:" }
        assertTrue(jobsStart >= 0, "${workflowFile.name} must define a jobs: section")

        val jobHeaderRegex = Regex("""^  ([A-Za-z0-9_-]+):\s*$""")
        val topLevelKeyRegex = Regex("""^[A-Za-z0-9_-]+:""")
        val jobs = linkedMapOf<String, MutableList<String>>()
        var currentJob: String? = null
        for (line in lines.drop(jobsStart + 1)) {
            if (topLevelKeyRegex.containsMatchIn(line)) break
            val match = jobHeaderRegex.matchEntire(line)
            if (match != null) {
                currentJob = match.groupValues[1]
                jobs[currentJob] = mutableListOf()
            } else if (currentJob != null) {
                jobs.getValue(currentJob).add(line)
            }
        }
        return jobs.mapValues { (_, jobLines) -> jobLines.joinToString("\n") }
    }

    @Test
    fun `setup-android-gradle defaults to read-only caching with single CI writer, no AVD caching, and scoped cache pruning`() {
        val actionYml = File(repoRoot, ".github/actions/setup-android-gradle/action.yml").readText()
        assertTrue(
            Regex("""(?m)^inputs:\s*\n\s+cache-read-only:\s*\n(?:[ \t]+[^\n]*\n)*?[ \t]+default:\s*['"]?true['"]?\s*$""")
                .containsMatchIn(actionYml),
            "setup-android-gradle/action.yml must declare inputs.cache-read-only with default 'true'",
        )
        assertTrue(
            Regex(
                """uses:\s*gradle/actions/setup-gradle@[0-9a-f]{40}\s+#\s*v[0-9.]+\s*\n""" +
                    """\s+with:\s*\n\s+cache-read-only:\s*\$\{\{\s*inputs\.cache-read-only\s*\}\}\s*\n""" +
                    """\s+cache-cleanup:\s*on-success\b""",
            ).containsMatchIn(actionYml),
            "setup-android-gradle/action.yml must pass inputs.cache-read-only and cache-cleanup: on-success to setup-gradle",
        )
        assertFalse(
            Regex("""gradle-home-cache-strict-match:\s*['"]?true['"]?""").containsMatchIn(actionYml),
            "setup-android-gradle/action.yml must keep gradle-home-cache-strict-match at default false",
        )

        val workflowFiles =
            File(repoRoot, ".github/workflows")
                .listFiles { file -> file.isFile && (file.extension == "yml" || file.extension == "yaml") }
                ?.sortedBy { it.name }
                .orEmpty()
        assertTrue(workflowFiles.isNotEmpty(), "Expected workflow files under .github/workflows")

        val cacheWriterJobs = linkedMapOf<String, String>()
        workflowFiles.forEach { workflowFile ->
            assertFalse(
                workflowFile.readText().contains("gradle/actions/setup-gradle"),
                "${workflowFile.name} must reuse ./.github/actions/setup-android-gradle instead of calling setup-gradle directly",
            )
            parseWorkflowJobs(workflowFile).forEach { (jobName, block) ->
                if (block.contains("cache-read-only:")) {
                    cacheWriterJobs["${workflowFile.name}:$jobName"] = block
                }
            }
        }

        assertEquals(
            setOf("ci.yml:android-lint"),
            cacheWriterJobs.keys,
            "Only ci.yml:android-lint may override cache-read-only across .github/workflows/",
        )
        val defaultBranchGuard = "github.event.repository != null && github.ref_name != github.event.repository.default_branch"
        assertTrue(
            cacheWriterJobs
                .getValue("ci.yml:android-lint")
                .contains("cache-read-only: \${{ $defaultBranchGuard }}"),
            "ci.yml:android-lint must restrict Gradle cache writes to the default branch",
        )

        assertCiNoAvdCacheAndScopedCachePruning()
    }

    private fun assertCiNoAvdCacheAndScopedCachePruning() {
        val ciFile = File(repoRoot, ".github/workflows/ci.yml")
        val ci = ciFile.readText()
        val topLevelPermissions = ci.substringAfter("permissions:").substringBefore("\njobs:\n")
        assertTrue(topLevelPermissions.contains("contents: read"), "ci.yml workflow permissions must retain contents: read")
        assertFalse(topLevelPermissions.contains("actions: write"), "ci.yml workflow permissions must not grant actions: write")

        val ciJobs = parseWorkflowJobs(ciFile)
        val matrixJob = ciJobs.getValue("instrumented-sideload-matrix")
        assertFalse(matrixJob.contains("actions/cache"), "instrumented-sideload-matrix must not cache AVD snapshots")
        assertFalse(matrixJob.contains("avd-"), "instrumented-sideload-matrix must not define avd-* cache keys")
        assertFalse(
            matrixJob.contains("Create AVD and generate snapshot for caching"),
            "instrumented-sideload-matrix must not run an extra AVD snapshot creation step",
        )
        assertTrue(matrixJob.contains("-no-snapshot "), "instrumented-sideload-matrix must launch emulator with -no-snapshot")
        assertTrue(
            Regex("""(?m)^\s*emulator-options:\s*(?:.*\s)?-no-metrics(?:\s|$)""").containsMatchIn(matrixJob),
            "instrumented-sideload-matrix must launch emulator with -no-metrics",
        )

        val actionsWriteJobs = ciJobs.filterValues { it.contains("actions: write") }.keys
        assertEquals(
            setOf("prune-stale-caches"),
            actionsWriteJobs,
            "Only prune-stale-caches in ci.yml may declare actions: write permission",
        )
        val pruneJob = ciJobs.getValue("prune-stale-caches")
        val quickChecksJob = ciJobs.getValue("quick-checks")
        assertTrue(pruneJob.contains("needs: [build-and-verify]"), "prune-stale-caches must run after build-and-verify")
        assertTrue(
            pruneJob.contains("contents: read") && pruneJob.contains("actions: write"),
            "prune-stale-caches must declare contents: read alongside actions: write",
        )
        assertTrue(
            pruneJob.contains("github.event_name == 'push'") &&
                pruneJob.contains("github.event_name == 'schedule'") &&
                pruneJob.contains("github.event_name == 'workflow_dispatch'") &&
                pruneJob.contains("github.ref_name == github.event.repository.default_branch"),
            "prune-stale-caches must run only on default-branch push, schedule, and workflow_dispatch events",
        )
        assertFalse(pruneJob.contains("pull_request"), "prune-stale-caches must not run on pull_request events")
        val usesLines = Regex("""(?m)^\s*uses:\s*(.+)$""").findAll(pruneJob).map { it.groupValues[1].trim() }.toList()
        val pinnedCheckoutRegex = Regex("""^actions/checkout@[0-9a-f]{40}(?:\s+#.*)?$""")
        assertTrue(
            usesLines.isNotEmpty() && usesLines.all { pinnedCheckoutRegex.matches(it) },
            "prune-stale-caches may only use pinned actions/checkout@<sha> (found: $usesLines)",
        )
        assertTrue(
            pruneJob.contains("./scripts/ci/prune_stale_caches.sh"),
            "prune-stale-caches must delegate to ./scripts/ci/prune_stale_caches.sh",
        )
        assertTrue(
            quickChecksJob.contains("./scripts/ci/prune_stale_caches.sh --self-test"),
            "quick-checks must run ./scripts/ci/prune_stale_caches.sh --self-test",
        )

        assertPruneStaleCachesScriptGuardrails()
    }

    private fun assertPruneStaleCachesScriptGuardrails() {
        val pruneScriptFile = File(repoRoot, "scripts/ci/prune_stale_caches.sh")
        assertTrue(pruneScriptFile.isFile, "scripts/ci/prune_stale_caches.sh must exist")
        val pruneScript = pruneScriptFile.readText()
        assertTrue(pruneScript.contains("gh api"), "prune_stale_caches.sh must call GitHub Actions Cache REST API via gh api")
        assertTrue(pruneScript.contains("404"), "prune_stale_caches.sh must handle HTTP 404 races gracefully")
        assertFalse(
            pruneScript.contains("| python3 -"),
            "prune_stale_caches.sh must not pipe into python3 - alongside a heredoc (stdin conflict)",
        )
        assertFalse(
            pruneScript.contains("json.load(sys.stdin)"),
            "prune_stale_caches.sh must read cached JSON from a file argument rather than heredoc-occupied sys.stdin",
        )
        assertTrue(
            pruneScript.contains("if ! gh api --paginate --slurp"),
            "prune_stale_caches.sh must handle gh api list failures cleanly instead of crashing",
        )
        assertTrue(
            pruneScript.contains("empty response") && pruneScript.contains("json.JSONDecodeError"),
            "prune_stale_caches.sh must handle empty and malformed gh api cache payloads cleanly",
        )
    }

    @Test
    fun `licensee removes stale Android SDK URL and CycloneDX 1_5 SBOMs include metadata, licenses, and hashes`() {
        val appGradle = File(repoRoot, "app/build.gradle.kts").readText()
        assertTrue(appGradle.contains("licensee {"), "app/build.gradle.kts must configure licensee")
        assertFalse(
            appGradle.contains("https://developer.android.com/studio/terms.html"),
            "app/build.gradle.kts must not retain stale Android SDK license URL",
        )

        val rootGradle = File(repoRoot, "build.gradle.kts").readText()
        assertTrue(rootGradle.contains("verificationMetadataFile.set("))
        assertTrue(rootGradle.contains("SOURCE_DATE_EPOCH"))

        listOf(
            "app/build/reports/sbom/standardRelease.cdx.json" to "com.mysmsapp.privatesms",
            "app/build/reports/sbom/offlineRelease.cdx.json" to "com.mysmsapp.privatesms.offline",
        ).forEach { (relPath, expectedAppId) ->
            val sbomFile = File(repoRoot, relPath)
            if (sbomFile.isFile) {
                val json = sbomFile.readText()
                assertTrue(json.contains("\"bomFormat\": \"CycloneDX\""), "$relPath missing bomFormat")
                assertTrue(json.contains("\"specVersion\": \"1.5\""), "$relPath missing specVersion 1.5")
                assertTrue(json.contains("\"serialNumber\": \"urn:uuid:"), "$relPath missing serialNumber")
                assertTrue(json.contains("\"metadata\":"), "$relPath missing metadata")
                assertTrue(json.contains("\"timestamp\":"), "$relPath missing metadata.timestamp")
                assertTrue(json.contains("\"group\": \"$expectedAppId\""), "$relPath missing flavor component $expectedAppId")
                assertTrue(json.contains("\"id\": \"Apache-2.0\""), "$relPath missing SPDX Apache-2.0 license")
                assertTrue(
                    json.contains("\"url\": \"https://www.zetetic.net/sqlcipher/license/\""),
                    "$relPath missing URL-mapped license",
                )
                assertTrue(json.contains("\"alg\": \"SHA-256\""), "$relPath missing SHA-256 hashes")
            }
        }
    }

    @Test
    fun `static code-quality and supply-chain phases are decoupled in verify_gradle_gates and CI or release workflows`() {
        assertStaticStageDecoupledInVerifyScript()
        assertCiStaticJobDecouplesOsvScanner()
        assertReleaseStaticJobDecouplesOsvScanner()
    }

    private fun assertStaticStageDecoupledInVerifyScript() {
        val verifyScript = File(repoRoot, "scripts/ci/verify_gradle_gates.sh").readText()
        val staticFn = verifyScript.substringAfter("run_static_stage() {").substringBefore("\n}\n")
        val qualityAndSbomFn =
            verifyScript.substringAfter("run_static_quality_and_sbom_phases() {").substringBefore("\n}\n")
        val staticTrackFn = verifyScript.substringAfter("run_static_track_stage() {").substringBefore("\n}\n")
        val runGradleCalls = Regex("""\brun_gradle\b""").findAll(qualityAndSbomFn).count()
        assertEquals(
            2,
            runGradleCalls,
            "run_static_quality_and_sbom_phases must invoke run_gradle separately for code-quality and supply-chain phases",
        )
        assertFalse(
            Regex("""\blintRelease\b""").containsMatchIn(staticFn),
            "run_static_stage must not invoke standalone library lintRelease",
        )
        listOf(
            ":app:lintStandardRelease",
            ":app:lintOfflineRelease",
            "detekt",
            "verifyDetektBaseline",
            "spotlessCheck",
        ).forEach { task ->
            assertTrue(staticFn.contains(task), "run_static_stage must include $task")
        }
        assertTrue(
            staticFn.contains("run_static_track_stage") && staticFn.contains("run_static_quality_and_sbom_phases"),
            "run_static_stage must support STATIC_TRACK delegation and decoupled quality/supply-chain execution",
        )
        assertTrue(
            staticTrackFn.contains("lint)") &&
                staticTrackFn.contains("lint-standard)") &&
                staticTrackFn.contains("lint-offline)") &&
                staticTrackFn.contains("quality-and-sbom)"),
            "run_static_track_stage must support lint, lint-standard, lint-offline, and quality-and-sbom tracks",
        )
        listOf(":app:licensee", "generateReleaseCycloneDxSbom").forEach { task ->
            assertTrue(qualityAndSbomFn.contains(task), "run_static_quality_and_sbom_phases must include $task")
        }
        assertTrue(
            qualityAndSbomFn.contains("|| quality_rc=\$?") && qualityAndSbomFn.contains("|| supply_chain_rc=\$?"),
            "run_static_quality_and_sbom_phases must capture exit codes for both phases safely under set -e",
        )
        assertTrue(
            qualityAndSbomFn.contains("return \"\$quality_rc\"") && qualityAndSbomFn.contains("return \"\$supply_chain_rc\""),
            "run_static_quality_and_sbom_phases must aggregate and return a non-zero exit code if either phase fails",
        )
    }

    private fun assertCiAndroidLintJob(ciJobs: Map<String, String>) {
        val lintJob = ciJobs.getValue("android-lint")
        assertTrue(lintJob.contains("timeout-minutes: 40"), "ci.yml android-lint must set timeout-minutes: 40")
        assertTrue(lintJob.contains("STATIC_TRACK: lint-standard"), "ci.yml android-lint must set STATIC_TRACK: lint-standard")
        assertTrue(
            lintJob.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2"),
            "ci.yml android-lint must run verify_gradle_gates.sh --stage static --max-workers=2",
        )
        assertTrue(
            lintJob.contains("name: android-lint-standard-reports") && lintJob.contains("**/build/reports/lint-results*"),
            "ci.yml android-lint must upload lint outputs as android-lint-standard-reports",
        )
        val defaultBranchGuard = "github.event.repository != null && github.ref_name != github.event.repository.default_branch"
        assertTrue(
            lintJob.contains("cache-read-only: \${{ $defaultBranchGuard }}"),
            "ci.yml android-lint must be the default-branch Gradle cache writer",
        )

        val offlineLintJob = ciJobs.getValue("android-lint-offline")
        assertTrue(
            offlineLintJob.contains("if: github.event_name != 'pull_request'"),
            "ci.yml android-lint-offline must gate on non-PR events",
        )
        assertTrue(offlineLintJob.contains("timeout-minutes: 40"), "ci.yml android-lint-offline must set timeout-minutes: 40")
        assertTrue(
            offlineLintJob.contains("STATIC_TRACK: lint-offline"),
            "ci.yml android-lint-offline must set STATIC_TRACK: lint-offline",
        )
        assertTrue(
            offlineLintJob.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2"),
            "ci.yml android-lint-offline must run verify_gradle_gates.sh --stage static --max-workers=2",
        )
        assertTrue(
            offlineLintJob.contains("name: android-lint-offline-reports") && offlineLintJob.contains("**/build/reports/lint-results*"),
            "ci.yml android-lint-offline must upload lint outputs as android-lint-offline-reports",
        )
        assertFalse(
            offlineLintJob.contains("cache-read-only:"),
            "ci.yml android-lint-offline must remain read-only",
        )
    }

    private fun assertCiStaticJobDecouplesOsvScanner() {
        val ciJobs = parseWorkflowJobs(File(repoRoot, ".github/workflows/ci.yml"))
        assertCiAndroidLintJob(ciJobs)
        val staticJob = ciJobs.getValue("static-analysis-and-sbom")
        assertFalse(
            staticJob.contains("cache-read-only:"),
            "ci.yml static-analysis-and-sbom must remain read-only",
        )
        val steps = extractWorkflowStepBlocks(staticJob)
        val staticGateStep =
            steps.single { it.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2") }
        assertTrue(
            staticGateStep.contains("STATIC_TRACK: quality-and-sbom"),
            "ci.yml static-analysis-and-sbom must set STATIC_TRACK: quality-and-sbom",
        )
        assertFalse(
            staticGateStep.contains("osv-scanner"),
            "ci.yml static-analysis-and-sbom must not couple osv-scanner inside the fail-fast static Gradle step",
        )

        val standardScanStep =
            steps.single { it.contains("osv-scanner") && it.contains("standardRelease.cdx.json") }
        assertTrue(
            standardScanStep.contains("if: \${{ !cancelled() }}"),
            "ci.yml standardRelease osv-scanner step must run under if: \${{ !cancelled() }}",
        )
        assertTrue(
            standardScanStep.contains("app/build/reports/licensee/androidStandardRelease/artifacts.json") &&
                standardScanStep.contains("app/build/reports/sbom/standardRelease.cdx.json"),
            "ci.yml standardRelease osv-scanner step must verify licensee and SBOM outputs",
        )

        val offlineScanStep =
            steps.single { it.contains("osv-scanner") && it.contains("offlineRelease.cdx.json") }
        assertTrue(
            offlineScanStep.contains("!cancelled()") &&
                offlineScanStep.contains("github.event_name != 'pull_request'"),
            "ci.yml offlineRelease osv-scanner step must combine !cancelled() with non-PR gating",
        )
        assertTrue(
            offlineScanStep.contains("app/build/reports/licensee/androidOfflineRelease/artifacts.json") &&
                offlineScanStep.contains("app/build/reports/sbom/offlineRelease.cdx.json"),
            "ci.yml offlineRelease osv-scanner step must verify licensee and SBOM outputs",
        )

        val staticReportsStep = steps.single { it.contains("name: static-analysis-reports") }
        assertTrue(
            staticReportsStep.contains("build/reports/detekt/**") &&
                !staticReportsStep.contains("lint-results*"),
            "ci.yml static-analysis-reports must upload Detekt reports without colliding with android-lint-reports",
        )

        val uploadStep = steps.single { it.contains("name: licensee-and-sbom-reports") }
        assertTrue(
            uploadStep.contains("if: \${{ !cancelled() }}"),
            "ci.yml licensee-and-sbom-reports upload must remain guarded with !cancelled()",
        )
    }

    private fun assertReleaseAndroidLintJobs(releaseJobs: Map<String, String>) {
        listOf(
            Triple("verify-android-lint", "lint-standard", "android-lint-standard-reports"),
            Triple("verify-android-lint-offline", "lint-offline", "android-lint-offline-reports"),
        ).forEach { (jobName, track, artifactName) ->
            val job = releaseJobs.getValue(jobName)
            assertTrue(job.contains("timeout-minutes: 40"), "release.yml $jobName must set timeout-minutes: 40")
            assertTrue(job.contains("STATIC_TRACK: $track"), "release.yml $jobName must set STATIC_TRACK: $track")
            assertTrue(
                job.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2"),
                "release.yml $jobName must run verify_gradle_gates.sh --stage static --max-workers=2",
            )
            assertTrue(
                job.contains("name: $artifactName") && job.contains("**/build/reports/lint-results*"),
                "release.yml $jobName must upload lint outputs as $artifactName",
            )
            assertFalse(job.contains("cache-read-only:"), "release.yml $jobName must remain read-only")
        }
    }

    private fun assertReleaseStaticJobDecouplesOsvScanner() {
        val releaseJobs = parseWorkflowJobs(File(repoRoot, ".github/workflows/release.yml"))
        assertReleaseAndroidLintJobs(releaseJobs)

        val verifyStaticJob = releaseJobs.getValue("verify-static-and-sbom")
        val steps = extractWorkflowStepBlocks(verifyStaticJob)
        val staticGateStep =
            steps.single { it.contains("./scripts/ci/verify_gradle_gates.sh --stage static --max-workers=2") }
        assertTrue(
            staticGateStep.contains("STATIC_TRACK: quality-and-sbom"),
            "release.yml verify-static-and-sbom must set STATIC_TRACK: quality-and-sbom",
        )
        assertFalse(
            staticGateStep.contains("osv-scanner"),
            "release.yml verify-static-and-sbom must not couple osv-scanner inside the fail-fast static Gradle step",
        )

        val scanSteps = steps.filter { it.contains("\"\$RUNNER_TEMP/security-bin/osv-scanner\"") }
        assertTrue(
            scanSteps.isNotEmpty(),
            "release.yml verify-static-and-sbom must have a dedicated osv-scanner verification step",
        )
        scanSteps.forEach { scanStep ->
            assertTrue(
                scanStep.contains("if: \${{ !cancelled() }}"),
                "release.yml osv-scanner step must run under if: \${{ !cancelled() }}",
            )
        }
        val combinedScans = scanSteps.joinToString("\n")
        assertTrue(
            combinedScans.contains("standardRelease.cdx.json") &&
                combinedScans.contains("offlineRelease.cdx.json"),
            "release.yml osv-scanner verification must scan both standardRelease and offlineRelease SBOMs",
        )

        val staticReportsStep = steps.single { it.contains("name: static-analysis-reports") }
        assertTrue(
            staticReportsStep.contains("build/reports/detekt/**") &&
                !staticReportsStep.contains("lint-results*"),
            "release.yml static-analysis-reports must upload Detekt reports without colliding with android-lint-reports",
        )

        val uploadStep = steps.single { it.contains("name: release-sboms") }
        assertTrue(
            uploadStep.contains("if-no-files-found: error"),
            "release.yml release-sboms upload must fail if SBOM files are missing",
        )
    }
}
