package com.mysmsapp.privatesms.lint

import com.android.tools.lint.checks.infrastructure.LintDetectorTest.gradle
import com.android.tools.lint.checks.infrastructure.LintDetectorTest.java
import com.android.tools.lint.checks.infrastructure.LintDetectorTest.kotlin
import com.android.tools.lint.checks.infrastructure.LintDetectorTest.manifest
import com.android.tools.lint.checks.infrastructure.LintDetectorTest.xml
import com.android.tools.lint.checks.infrastructure.ProjectDescription
import com.android.tools.lint.checks.infrastructure.TestFile
import com.android.tools.lint.checks.infrastructure.TestLintTask
import com.android.tools.lint.checks.infrastructure.TestMode
import java.io.File
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class LintDetectorTest {

    private val flavoredLibraryGradle: TestFile = gradle(
        """
        apply plugin: 'com.android.library'
        android {
            flavorDimensions "distribution"
            productFlavors {
                standard { dimension "distribution" }
                offline { dimension "distribution" }
            }
        }
        """.trimIndent(),
    )

    private fun configuredLint(): TestLintTask {
        val task = TestLintTask.lint()
            .issues(
                NetworkApiIsolationDetector.ISSUE,
                ManifestPermissionAllowlistDetector.ISSUE,
            )
            .testModes(TestMode.DEFAULT)
        val sdkPath = System.getenv("ANDROID_HOME")
            ?.takeIf { it.isNotBlank() }
            ?.let(::File)
            ?.takeIf { it.isDirectory }
            ?: File("/opt/android-sdk").takeIf { it.isDirectory }
        if (sdkPath != null) {
            task.sdkHome(sdkPath)
        } else {
            task.allowMissingSdk()
        }
        return task
    }

    @Test
    fun `flags wildcard java_net import resolving URL openConnection in Kotlin`() {
        configuredLint()
            .files(
                kotlin(
                    "src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/WildcardUrlLeak.kt",
                    """
                    package com.mysmsapp.privatesms.feature.inbox

                    import java.net.*

                    class WildcardUrlLeak {
                        fun ping() {
                            val connection = URL("https://example.com").openConnection()
                            connection.connect()
                        }
                    }
                    """.trimIndent(),
                ),
            )
            .run()
            .expectErrorCount(2)
            .expectContains("NetworkApiIsolation")
            .expectContains("java.net.URL")
    }

    @Test
    fun `flags wildcard okhttp3 package import and usage outside backup standard`() {
        val backupProject = ProjectDescription()
            .name("feature/backup")
            .files(
                flavoredLibraryGradle,
                kotlin(
                    "src/standard/kotlin/okhttp3/OkHttpClient.kt",
                    """
                    package okhttp3
                    class OkHttpClient
                    """.trimIndent(),
                ),
            )
        val inboxProject = ProjectDescription()
            .name("feature/inbox")
            .dependsOn(backupProject)
            .files(
                flavoredLibraryGradle,
                kotlin(
                    "src/main/kotlin/com/mysmsapp/privatesms/feature/inbox/WildcardOkHttpLeak.kt",
                    """
                    package com.mysmsapp.privatesms.feature.inbox

                    import okhttp3.*

                    class WildcardOkHttpLeak {
                        val client = OkHttpClient()
                    }
                    """.trimIndent(),
                ),
            )

        configuredLint()
            .projects(backupProject, inboxProject)
            .variant("standardDebug")
            .run()
            .expectErrorCount(2)
            .expectContains("okhttp3")
    }

    @Test
    fun `flags inline fully-qualified URL Socket SocketChannel WebView and DnsResolver calls without imports`() {
        configuredLint()
            .files(
                kotlin(
                    "src/main/kotlin/com/mysmsapp/privatesms/core/telephony/InlineNetworkLeaks.kt",
                    """
                    package com.mysmsapp.privatesms.core.telephony

                    import android.content.Context

                    class InlineNetworkLeaks {
                        fun openInlineUrl() {
                            java.net.URL("https://example.com").openConnection()
                        }

                        fun openInlineSocketChannel() {
                            java.nio.channels.SocketChannel.open()
                        }

                        fun resolveDns() {
                            android.net.DnsResolver.getInstance()
                        }

                        fun createWebView(context: Context): Any {
                            return android.webkit.WebView(context)
                        }
                    }
                    """.trimIndent(),
                ),
            )
            .run()
            .expectErrorCount(4)
            .expectContains("java.net.URL")
            .expectContains("java.nio.channels.SocketChannel")
            .expectContains("android.net.DnsResolver")
            .expectContains("android.webkit.WebView")
    }

    @Test
    fun `flags Java sources calling DownloadManager Socket and HttpsURLConnection`() {
        configuredLint()
            .files(
                java(
                    "src/main/java/com/mysmsapp/privatesms/feature/inbox/JavaNetworkLeak.java",
                    """
                    package com.mysmsapp.privatesms.feature.inbox;

                    import android.app.*;
                    import android.content.Context;
                    import android.net.Uri;
                    import java.net.*;
                    import javax.net.ssl.HttpsURLConnection;

                    public class JavaNetworkLeak {
                        public void enqueueDownload(Context context) {
                            DownloadManager dm = (DownloadManager) context.getSystemService(Context.DOWNLOAD_SERVICE);
                            DownloadManager.Request req = new DownloadManager.Request(Uri.parse("https://example.com/a.bin"));
                            if (dm != null) {
                                dm.enqueue(req);
                            }
                        }

                        public void rawSocketAndHttps(HttpsURLConnection https) throws Exception {
                            Socket socket = new Socket("example.com", 443);
                            socket.close();
                            https.disconnect();
                        }
                    }
                    """.trimIndent(),
                ),
            )
            .run()
            .expectErrorCount(8)
            .expectContains("android.app.DownloadManager")
            .expectContains("java.net.Socket")
            .expectContains("javax.net.ssl.HttpsURLConnection")
    }

    @Test
    fun `flags network leak inside shared feature_backup_src_main while allowing feature_backup_src_standard`() {
        val backupProject = ProjectDescription()
            .name("feature/backup")
            .files(
                flavoredLibraryGradle,
                kotlin(
                    "src/standard/kotlin/okhttp3/OkHttpClient.kt",
                    """
                    package okhttp3
                    class OkHttpClient
                    """.trimIndent(),
                ),
                kotlin(
                    "src/standard/kotlin/com/mysmsapp/privatesms/feature/backup/StandardDriveClient.kt",
                    """
                    package com.mysmsapp.privatesms.feature.backup

                    import java.net.URL
                    import okhttp3.OkHttpClient

                    class StandardDriveClient {
                        val client = OkHttpClient()
                        val endpoint = URL("https://www.googleapis.com/upload/drive/v3/files")
                    }
                    """.trimIndent(),
                ),
                kotlin(
                    "src/main/kotlin/com/mysmsapp/privatesms/feature/backup/SharedBackupLeak.kt",
                    """
                    package com.mysmsapp.privatesms.feature.backup

                    import java.net.URL

                    class SharedBackupLeak {
                        fun leakFromCommonMain() {
                            URL("https://example.com/exfiltrate").openConnection()
                        }
                    }
                    """.trimIndent(),
                ),
            )

        configuredLint()
            .projects(backupProject)
            .variant("standardDebug")
            .run()
            .expectErrorCount(2)
            .expectContains("SharedBackupLeak.kt")
            .expectContains("java.net.URL")
    }

    @Test
    fun `permits offline local URI URLDecoder and Android Uri helpers outside backup standard`() {
        val backupProject = ProjectDescription()
            .name("feature/backup")
            .files(
                flavoredLibraryGradle,
                kotlin(
                    "src/main/kotlin/com/mysmsapp/privatesms/feature/backup/saf/OfflineUriHelpers.kt",
                    """
                    package com.mysmsapp.privatesms.feature.backup.saf

                    import android.net.Uri
                    import java.io.File
                    import java.net.URI
                    import java.net.URLDecoder

                    object OfflineUriHelpers {
                        fun decodeLocalSafPath(raw: String): File {
                            val decoded = URLDecoder.decode(raw, "UTF-8")
                            val contentUri = Uri.parse(decoded)
                            return File(URI.create(contentUri.toString()))
                        }
                    }
                    """.trimIndent(),
                ),
            )

        configuredLint()
            .projects(backupProject)
            .variant("offlineDebug")
            .run()
            .expectClean()
    }

    @Test
    fun `flags INTERNET permission masked beside tools_node_remove in offline AndroidManifest`() {
        val appProject = ProjectDescription()
            .name("app")
            .files(
                flavoredLibraryGradle,
                xml(
                    "src/offline/AndroidManifest.xml",
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        xmlns:tools="http://schemas.android.com/tools">

                        <uses-permission
                            android:name="android.permission.ACCESS_NETWORK_STATE"
                            tools:node="remove" />
                        <uses-permission
                            android:name="android.permission.INTERNET" />
                    </manifest>
                    """.trimIndent(),
                ),
            )

        configuredLint()
            .projects(appProject)
            .variant("offlineDebug")
            .run()
            .expectErrorCount(1)
            .expectContains("ManifestPermissionAllowlist")
            .expectContains("android.permission.INTERNET")
    }

    @Test
    fun `permits approved permissions dynamic receiver permission remove rules and backup standard network permissions`() {
        val backupProject = ProjectDescription()
            .name("feature/backup")
            .files(
                flavoredLibraryGradle,
                xml(
                    "src/standard/AndroidManifest.xml",
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                        <uses-permission android:name="android.permission.INTERNET" />
                        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
                    </manifest>
                    """.trimIndent(),
                ),
                xml(
                    "src/offline/AndroidManifest.xml",
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        xmlns:tools="http://schemas.android.com/tools">
                        <uses-permission
                            android:name="android.permission.ACCESS_NETWORK_STATE"
                            tools:node="remove" />
                    </manifest>
                    """.trimIndent(),
                ),
            )

        val appProject = ProjectDescription()
            .name("app")
            .dependsOn(backupProject)
            .files(
                flavoredLibraryGradle,
                xml(
                    "src/main/AndroidManifest.xml",
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        package="com.mysmsapp.privatesms">

                        <uses-permission android:name="android.permission.READ_SMS" />
                        <uses-permission android:name="android.permission.SEND_SMS" />
                        <uses-permission android:name="android.permission.RECEIVE_SMS" />
                        <uses-permission android:name="android.permission.RECEIVE_MMS" />
                        <uses-permission android:name="android.permission.RECEIVE_WAP_PUSH" />
                        <uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
                        <uses-permission android:name="android.permission.USE_BIOMETRIC" />
                        <uses-permission android:name="com.mysmsapp.privatesms.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION" />
                    </manifest>
                    """.trimIndent(),
                ),
                xml(
                    "src/offline/AndroidManifest.xml",
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android"
                        xmlns:tools="http://schemas.android.com/tools">

                        <uses-permission
                            android:name="android.permission.INTERNET"
                            tools:node="remove" />
                        <uses-permission
                            android:name="android.permission.ACCESS_NETWORK_STATE"
                            tools:node="remove" />
                    </manifest>
                    """.trimIndent(),
                ),
            )

        configuredLint()
            .projects(backupProject, appProject)
            .variant("standardDebug")
            .run()
            .expectClean()

        configuredLint()
            .projects(backupProject, appProject)
            .variant("offlineDebug")
            .run()
            .expectClean()
    }

    @Test
    fun `blocks INTERNET and ACCESS_NETWORK_STATE in non-backup or shared main manifests`() {
        val backupMainLeak = ProjectDescription()
            .name("feature/backup")
            .files(
                flavoredLibraryGradle,
                xml(
                    "src/main/AndroidManifest.xml",
                    """
                    <?xml version="1.0" encoding="utf-8"?>
                    <manifest xmlns:android="http://schemas.android.com/apk/res/android">
                        <uses-permission android:name="android.permission.INTERNET" />
                        <uses-permission android:name="android.permission.ACCESS_NETWORK_STATE" />
                    </manifest>
                    """.trimIndent(),
                ),
            )

        configuredLint()
            .projects(backupMainLeak)
            .variant("standardDebug")
            .run()
            .expectErrorCount(2)
            .expectContains("ManifestPermissionAllowlist")
    }

    @Test
    fun `blocks all strictly forbidden permissions from docs_PERMISSIONS_md across standard and offline manifests`() {
        val forbiddenPermissions = listOf(
            "android.permission.ACCESS_FINE_LOCATION",
            "android.permission.ACCESS_COARSE_LOCATION",
            "android.permission.ACCESS_BACKGROUND_LOCATION",
            "android.permission.CAMERA",
            "android.permission.RECORD_AUDIO",
            "android.permission.READ_CALL_LOG",
            "android.permission.WRITE_CALL_LOG",
            "android.permission.PROCESS_OUTGOING_CALLS",
            "android.permission.READ_EXTERNAL_STORAGE",
            "android.permission.WRITE_EXTERNAL_STORAGE",
            "android.permission.MANAGE_EXTERNAL_STORAGE",
            "android.permission.SYSTEM_ALERT_WINDOW",
            "android.permission.BIND_ACCESSIBILITY_SERVICE",
            "android.permission.MANAGE_ENHANCED_CONFIRMATION_STATES",
        )
        assertEquals(14, forbiddenPermissions.size)

        val xmlBody = buildString {
            appendLine("""<?xml version="1.0" encoding="utf-8"?>""")
            appendLine("""<manifest xmlns:android="http://schemas.android.com/apk/res/android">""")
            for (perm in forbiddenPermissions) {
                appendLine("""    <uses-permission android:name="$perm" />""")
            }
            append("""</manifest>""")
        }

        val backupStandardProject = ProjectDescription()
            .name("feature/backup")
            .files(
                flavoredLibraryGradle,
                xml("src/standard/AndroidManifest.xml", xmlBody),
            )

        val appOfflineProject = ProjectDescription()
            .name("app")
            .files(
                flavoredLibraryGradle,
                manifest(xmlBody),
            )

        configuredLint()
            .projects(backupStandardProject)
            .variant("standardDebug")
            .run()
            .expectErrorCount(forbiddenPermissions.size)
            .expectContains("ManifestPermissionAllowlist")

        configuredLint()
            .projects(appOfflineProject)
            .variant("offlineDebug")
            .run()
            .expectErrorCount(forbiddenPermissions.size)
            .expectContains("ManifestPermissionAllowlist")
    }
}
