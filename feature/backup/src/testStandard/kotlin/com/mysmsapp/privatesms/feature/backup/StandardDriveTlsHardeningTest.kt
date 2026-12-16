package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.feature.backup.di.BackupModule
import com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClientFactory
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.PkceBrowserDriveOAuthClient
import okhttp3.ConnectionSpec
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.net.UnknownServiceException

class StandardDriveTlsHardeningTest {
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    @Test
    fun productionDriveSyncClient_enforcesModernTlsTimeouts_andRejectsCleartextHttp() {
        val prodDriveClient = BackupModule.provideDriveSyncClient(PrivacySafeLogger())
        assertTrue(prodDriveClient is OkHttpGoogleDriveSyncClient)
        assertHardenedModernTlsClient(
            httpClient = extractPrivateHttpClient(prodDriveClient),
            probePath = "/drive/v3/files",
            authHeader = "Bearer synthetic-tls-probe-marker",
        )
    }

    @Test
    fun productionDriveOAuthClient_enforcesModernTlsTimeouts_andRejectsCleartextHttp() {
        val prodOAuthClient = DriveOAuthClientFactory.create(PrivacySafeLogger())
        assertTrue(prodOAuthClient is PkceBrowserDriveOAuthClient)
        assertHardenedModernTlsClient(
            httpClient = extractPrivateHttpClient(prodOAuthClient),
            probePath = "/token",
            authHeader = null,
        )
    }

    private fun extractPrivateHttpClient(instance: Any): OkHttpClient {
        val field = instance.javaClass.getDeclaredField("httpClient")
        field.isAccessible = true
        return field.get(instance) as OkHttpClient
    }

    private fun assertHardenedModernTlsClient(
        httpClient: OkHttpClient,
        probePath: String,
        authHeader: String?,
    ) {
        assertEquals(listOf(ConnectionSpec.MODERN_TLS), httpClient.connectionSpecs)
        assertFalse(httpClient.followSslRedirects)
        assertEquals(30_000, httpClient.connectTimeoutMillis)
        assertEquals(60_000, httpClient.readTimeoutMillis)
        assertEquals(60_000, httpClient.writeTimeoutMillis)

        server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
        val requestBuilder =
            Request
                .Builder()
                .url(server.url(probePath))
                .get()
        if (authHeader != null) {
            requestBuilder.header("Authorization", authHeader)
        }

        try {
            httpClient.newCall(requestBuilder.build()).execute().use {
                fail("Expected cleartext HTTP request to $probePath to be rejected by ConnectionSpec.MODERN_TLS")
            }
        } catch (_: UnknownServiceException) {
            // Expected: cleartext communication not permitted by connection specs
        }
        assertEquals(0, server.requestCount)
    }
}
