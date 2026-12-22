package com.mysmsapp.privatesms.feature.backup

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import com.mysmsapp.privatesms.core.model.DriveSyncScopeMode
import com.mysmsapp.privatesms.core.model.SmsMessageRecord
import com.mysmsapp.privatesms.core.security.Argon2idConfig
import com.mysmsapp.privatesms.core.security.RecoveryKey
import com.mysmsapp.privatesms.core.security.SidecarBlobCipher
import com.mysmsapp.privatesms.feature.backup.drive.DriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.DriveUploadOutcome
import com.mysmsapp.privatesms.feature.backup.drive.OkHttpGoogleDriveSyncClient
import com.mysmsapp.privatesms.feature.backup.drive.PkceBrowserDriveOAuthClient
import com.mysmsapp.privatesms.feature.backup.restore.BackupRestoreManager
import com.mysmsapp.privatesms.feature.backup.restore.InMemorySmsRestoreStore
import com.mysmsapp.privatesms.feature.backup.restore.RestoreOutcome
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.UUID
import com.mysmsapp.privatesms.core.security.BackupUnlockCredential as CoreUnlockCredential

private typealias MockWebServer = okhttp3.mockwebserver.MockWebServer
private typealias MockResponse = okhttp3.mockwebserver.MockResponse

@Suppress("TooManyFunctions")
class StandardDriveSyncTest {
    private lateinit var server: MockWebServer

    private val testArgon2Config =
        Argon2idConfig(
            memoryKiB = Argon2idConfig.MIN_MEMORY_KIB,
            iterations = Argon2idConfig.MIN_ITERATIONS,
            parallelism = 1,
        )

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun createPsmsbk01ArchiveBytes(
        passphrase: CharArray,
        messages: List<SmsMessageRecord>,
    ): ByteArray {
        val out = ByteArrayOutputStream()
        val store =
            SafDocumentBackupStore(
                outputOpener = {
                    out.reset()
                    out
                },
                inputOpener = { ByteArrayInputStream(out.toByteArray()) },
            )
        val engine = StreamingBackupEngine(allowCloudBackup = true)
        val backupId = UUID.randomUUID()
        engine.createAndVerifyBackup(
            destinationStore = store,
            passphrase = passphrase.copyOf(),
            recoveryKey = RecoveryKey.generate(),
            argon2Config = testArgon2Config,
            backupId = backupId,
            createdAtEpochMillis = 1_764_928_800_000L,
        ) { plaintextOut ->
            val writer = BackupArchiveNdjsonCodec.openWriter(plaintextOut)
            writer.writeRecord(
                NdjsonArchiveRecord.Header(
                    backupId = backupId.toString(),
                    createdAtEpochMs = 1_764_928_800_000L,
                ),
            )
            for (msg in messages) {
                writer.writeRecord(NdjsonArchiveRecord.Sms(msg))
            }
            writer.flush()
        }
        return out.toByteArray()
    }

    @Test
    fun visibleDriveFileSync_createsVisibleFolder_uploadsEncryptedPsmsbk01_andAllowsBrowserDownloadDecryption() =
        runTest {
            val passphrase = "browser-download-passphrase".toCharArray()
            val encryptedArchive =
                createPsmsbk01ArchiveBytes(
                    passphrase = passphrase,
                    messages =
                        listOf(
                            SmsMessageRecord(
                                address = "JD-IRCTC-T",
                                timestampEpochMs = 1_764_920_000_000L,
                                body = "PNR 8241937461 confirmed",
                                category = "Transactions",
                            ),
                        ),
                )

            // 1. Folder lookup returns empty -> triggers creation of visible "PrivateSMS Backups" folder
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            // 2. Folder creation response
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id": "visible_folder_123", "name": "${DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME}"}"""),
            )
            // 3. Resumable upload session initiation + single-chunk PUT response
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Location", server.url("/upload/session/archive-1").toString()),
            )
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .setBody("""{"id": "uploaded_psmsbak_1", "name": "sms-backup-20261205.psmsbak"}"""),
            )
            // 4. Rotation listing response (3 files, keepLastN = 2 -> deletes oldest 1)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """
                    {
                      "files": [
                        {"id": "uploaded_psmsbak_1", "name": "sms-backup-3.psmsbak"},
                        {"id": "uploaded_psmsbak_0", "name": "sms-backup-2.psmsbak"},
                        {"id": "stale_psmsbak_old", "name": "sms-backup-1.psmsbak"}
                      ]
                    }
                    """.trimIndent(),
                ),
            )
            // 5. Delete stale file response
            server.enqueue(MockResponse().setResponseCode(204))

            val logger = PrivacySafeLogger()
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = logger,
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val outcome =
                client.uploadEncryptedArchiveStream(
                    accessToken = "ya29.test-drive-file-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "sms-backup-20261205.psmsbak",
                    archiveSizeBytes = encryptedArchive.size.toLong(),
                    openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
                    keepLastN = 2,
                )

            assertTrue(outcome is DriveUploadOutcome.Success)
            val success = outcome as DriveUploadOutcome.Success
            assertEquals("uploaded_psmsbak_1", success.fileId)
            assertEquals("visible_folder_123", success.folderId)
            assertEquals(1, success.rotatedOutCount)

            // Inspect requests to verify visible folder creation & encrypted binary payload
            val listFolderReq = server.takeRequest()
            assertTrue(listFolderReq.path!!.contains("spaces=drive"))
            val createFolderReq = server.takeRequest()
            assertTrue(createFolderReq.body.readUtf8().contains(DriveSyncClient.VISIBLE_BACKUP_FOLDER_NAME))

            val initUploadReq = server.takeRequest()
            assertTrue(initUploadReq.path!!.contains("uploadType=resumable"))
            assertTrue(initUploadReq.body.readUtf8().contains("sms-backup-20261205.psmsbak"))

            val uploadReq = server.takeRequest()
            val rawUploadedBytes = uploadReq.body.readByteArray()
            val rawIso = String(rawUploadedBytes, Charsets.ISO_8859_1)
            assertTrue("Resumable upload must contain PSMSBK01 magic header", rawIso.contains("PSMSBK01"))
            assertTrue("Plaintext SMS must never appear in upload body", !rawIso.contains("PNR 8241937461"))

            // Simulate user downloading the uploaded .psmsbak bytes in a web browser and decrypting locally
            val restoreStore = InMemorySmsRestoreStore()
            val restoreManager = BackupRestoreManager(restoreStore, logger)
            val restored =
                restoreManager.restoreFromArchiveStream(
                    openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
                    credential = CoreUnlockCredential.Passphrase(passphrase),
                ) as RestoreOutcome.Completed
            assertEquals(1, restored.summary.messagesInserted)
            assertEquals("PNR 8241937461 confirmed", restoreStore.currentMessages().single().body)
        }

    @Test
    fun driveBlobsSubfolder_uploadsStreams_checksExistence_downloads_andPrunesUnreferencedBlobs() =
        runTest {
            val rawAttachment = "secret-mms-photo-bytes-123456".toByteArray()
            val sha256 = PartPayloadHasher.sha256Hex(rawAttachment)
            val staleSha = "b".repeat(64)
            val backupId = UUID.randomUUID()

            val encryptedOut = ByteArrayOutputStream()
            val encMeta =
                SidecarBlobCipher.encryptBlob(
                    plaintextInput = ByteArrayInputStream(rawAttachment),
                    ciphertextOutput = encryptedOut,
                    expectedSha256Hex = sha256,
                    backupId = backupId,
                )
            val encryptedBlobBytes = encryptedOut.toByteArray()

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            // Upload blob: 1. root folder found, 2. blobs subfolder not found, 3. create blobs subfolder,
            // 4. initiate resumable session, 5. PUT blob bytes
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "root_1", "name": "PrivateSMS Backups"}]}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"files": []}"""))
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blobs_1", "name": "blobs"}"""))
            server.enqueue(
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Location", server.url("/upload/session/blob-1").toString()),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody("""{"id": "blob_file_1", "name": "$sha256.psmsblob"}"""))

            val uploadOutcome =
                client.uploadEncryptedBlobStream(
                    accessToken = "ya29.token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    sha256Hex = sha256,
                    encryptedSizeBytes = encryptedBlobBytes.size.toLong(),
                    openBlobStream = { ByteArrayInputStream(encryptedBlobBytes) },
                )
            assertTrue(uploadOutcome is DriveUploadOutcome.Success)
            assertEquals("blob_file_1", (uploadOutcome as DriveUploadOutcome.Success).fileId)

            // Drain 5 upload requests and verify plaintext media never appears in upload body
            server.takeRequest()
            server.takeRequest()
            server.takeRequest()
            val initBlobReq = server.takeRequest()
            assertTrue(initBlobReq.path!!.contains("uploadType=resumable"))
            val blobUploadReq = server.takeRequest()
            val uploadedBody = String(blobUploadReq.body.readByteArray(), Charsets.ISO_8859_1)
            assertTrue(!uploadedBody.contains("secret-mms-photo-bytes"))

            // Download blob & decrypt (reuses cached root & blobs folder IDs)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody("""{"files": [{"id": "blob_file_1", "name": "$sha256.psmsblob"}]}"""),
            )
            server.enqueue(MockResponse().setResponseCode(200).setBody(okio.Buffer().write(encryptedBlobBytes)))

            val decryptedOut = ByteArrayOutputStream()
            client.openRemoteBlobInputStream("ya29.token", DriveSyncScopeMode.DRIVE_FILE_VISIBLE, sha256).use { remoteIn ->
                SidecarBlobCipher.decryptBlob(
                    ciphertextInput = remoteIn,
                    plaintextOutput = decryptedOut,
                    keyBase64 = encMeta.keyBase64,
                    expectedSha256Hex = sha256,
                    originBackupId = backupId,
                )
            }
            assertArrayEquals(rawAttachment, decryptedOut.toByteArray())

            // Prune unreferenced blobs: keep sha256, delete staleSha (reuses cached root & blobs folder IDs)
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"files": [{"id": "blob_file_1", "name": "$sha256.psmsblob"}, """ +
                        """{"id": "blob_stale_2", "name": "$staleSha.psmsblob"}]}""",
                ),
            )
            server.enqueue(MockResponse().setResponseCode(204))

            val pruned =
                client.pruneUnreferencedBlobs(
                    accessToken = "ya29.token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    referencedBlobShas = setOf(sha256),
                )
            assertEquals(1, pruned)
        }

    @Test
    fun oauthErrors_invalidGrantAndClientUserMismatch_areClassifiedCleanly() =
        runTest {
            val encryptedArchive =
                createPsmsbk01ArchiveBytes(
                    passphrase = "pass".toCharArray(),
                    messages = emptyList(),
                )

            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            server.enqueue(
                MockResponse()
                    .setResponseCode(400)
                    .setBody("""{"error": "invalid_grant", "error_description": "Token has been expired or revoked."}"""),
            )
            val invalidGrantOutcome =
                client.uploadEncryptedArchiveStream(
                    accessToken = "expired-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "backup.psmsbak",
                    archiveSizeBytes = encryptedArchive.size.toLong(),
                    openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
                    keepLastN = 5,
                ) as DriveUploadOutcome.Failure
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, invalidGrantOutcome.errorType)

            server.enqueue(
                MockResponse()
                    .setResponseCode(403)
                    .setBody(
                        """{"error": {"status": "PERMISSION_DENIED", """ +
                            """"message": "client_user_mismatch: Package name and certificate fingerprint do not match"}}""",
                    ),
            )
            val mismatchOutcome =
                client.uploadEncryptedArchiveStream(
                    accessToken = "wrong-keystore-token",
                    scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                    fileName = "backup.psmsbak",
                    archiveSizeBytes = encryptedArchive.size.toLong(),
                    openArchiveStream = { ByteArrayInputStream(encryptedArchive) },
                    keepLastN = 5,
                ) as DriveUploadOutcome.Failure
            assertEquals(DriveOAuthErrorType.CLIENT_USER_MISMATCH, mismatchOutcome.errorType)
        }

    @Test
    fun pkceBrowserDriveOAuthClient_buildsMinimalScopeS256Url_andValidatesRedirectState() {
        val oauthClient = createTestPkceOAuthClient(server)

        val request = oauthClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        assertTrue(request.authorizationUrl.contains("code_challenge_method=S256"))
        assertTrue(request.authorizationUrl.contains("response_type=code"))
        assertTrue(request.authorizationUrl.contains("drive.file"))
        assertTrue(!request.authorizationUrl.contains("auth%2Fdrive&"))

        val mismatch =
            oauthClient.parseRedirectUri(
                redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?code=abc&state=wrong",
                expectedState = request.state,
            )
        assertTrue(mismatch is com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.Failed)

        val cancelled =
            oauthClient.parseRedirectUri(
                redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?error=access_denied&state=${request.state}",
                expectedState = request.state,
            )
        assertTrue(cancelled is com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.Cancelled)

        val parsed =
            oauthClient.parseRedirectUri(
                redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?code=valid_code_123&state=${request.state}",
                expectedState = request.state,
            ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.AuthorizationCode
        assertEquals("valid_code_123", parsed.code)
    }

    @Test
    fun pkceBrowserDriveOAuthClient_exchangesCode_andRefreshesOrClassifiesRevokedTokens() =
        runTest {
            val fixedNow = 1_765_000_000_000L
            val oauthClient = createTestPkceOAuthClient(server)
            val request = oauthClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"access_token": "ya29.pkce_access", "refresh_token": "1//pkce_refresh", "expires_in": 3600}""",
                ),
            )
            val exchanged =
                oauthClient.exchangeAuthorizationCode(
                    code = "valid_code_123",
                    codeVerifier = request.codeVerifier,
                    redirectUri = request.redirectUri,
                    nowEpochMs = fixedNow,
                ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult.Authorized
            assertEquals("ya29.pkce_access", exchanged.token.accessToken)
            assertEquals("1//pkce_refresh", exchanged.token.refreshToken)
            assertEquals(fixedNow + 3_600_000L, exchanged.token.expiresAtEpochMs)

            val exchangeBody = server.takeRequest().body.readUtf8()
            assertTrue(exchangeBody.contains("grant_type=authorization_code"))
            assertTrue(exchangeBody.contains("code=valid_code_123"))
            assertTrue(exchangeBody.contains("code_verifier="))

            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"access_token": "ya29.pkce_refreshed", "expires_in": 1800}""",
                ),
            )
            val refreshed =
                oauthClient.refreshAccessToken(
                    refreshToken = "1//pkce_refresh",
                    nowEpochMs = fixedNow,
                ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult.Authorized
            assertEquals("ya29.pkce_refreshed", refreshed.token.accessToken)
            assertEquals("1//pkce_refresh", refreshed.token.refreshToken)
            assertEquals(fixedNow + 1_800_000L, refreshed.token.expiresAtEpochMs)

            server.enqueue(
                MockResponse().setResponseCode(400).setBody(
                    """{"error": "invalid_grant", "error_description": "Token has been expired or revoked."}""",
                ),
            )
            val failedRefresh =
                oauthClient.refreshAccessToken(
                    refreshToken = "1//revoked",
                    nowEpochMs = fixedNow,
                ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthResult.Failed
            assertEquals(DriveOAuthErrorType.INVALID_GRANT, failedRefresh.errorType)
        }

    @Test
    fun pkceBrowserDriveOAuthClient_usesDynamicPackageRedirectUri_andRejectsBlankClientId() {
        val debugClient =
            com.mysmsapp.privatesms.feature.backup.drive.PkceBrowserDriveOAuthClient(
                logger = PrivacySafeLogger(),
                clientId = "1234567890-debugclient.apps.googleusercontent.com",
                redirectUri = "com.mysmsapp.privatesms.debug:/oauth2redirect",
            )
        val debugRequest = debugClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        assertEquals("com.mysmsapp.privatesms.debug:/oauth2redirect", debugRequest.redirectUri)
        assertTrue(
            debugRequest.authorizationUrl.contains("redirect_uri=com.mysmsapp.privatesms.debug%3A%2Foauth2redirect"),
        )

        val unconfiguredClient =
            com.mysmsapp.privatesms.feature.backup.drive.PkceBrowserDriveOAuthClient(
                logger = PrivacySafeLogger(),
                clientId = "",
                redirectUri = "com.mysmsapp.privatesms.debug:/oauth2redirect",
            )
        var failureMessage: String? = null
        try {
            unconfiguredClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
        } catch (e: IllegalArgumentException) {
            failureMessage = e.message
        }
        assertTrue(
            "Expected blank client ID to fail fast with a plain-language Google Drive sign-in message",
            failureMessage.orEmpty().contains("Google Drive sign-in"),
        )
        assertTrue(
            "OAuth failure message must not expose DRIVE_OAUTH_CLIENT_ID",
            !failureMessage.orEmpty().contains("DRIVE_OAUTH_CLIENT_ID"),
        )

        val factoryClient =
            com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthClientFactory.create(
                logger = PrivacySafeLogger(),
                redirectUri = "com.mysmsapp.privatesms.debug:/oauth2redirect",
            )
        if (BuildConfig.DRIVE_OAUTH_CLIENT_ID.isBlank()) {
            var factoryError: IllegalArgumentException? = null
            try {
                factoryClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            } catch (e: IllegalArgumentException) {
                factoryError = e
            }
            assertTrue("Unset BuildConfig.DRIVE_OAUTH_CLIENT_ID must fail fast", factoryError != null)
        }
    }

    @Test
    fun http403ScopeErrors_mapToInsufficientScope_andSurfaceReconnectAlert() =
        runTest {
            val archive = createPsmsbk01ArchiveBytes("pass".toCharArray(), emptyList())
            val client =
                OkHttpGoogleDriveSyncClient(
                    logger = PrivacySafeLogger(),
                    baseApiUrl = server.url("").toString().trimEnd('/'),
                    httpClient = OkHttpClient(),
                )

            val payloads =
                listOf(
                    DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN to
                        """{"error":{"code":403,"errors":[{"reason":"insufficientPermissions"}]}}""",
                    DriveSyncScopeMode.DRIVE_FILE_VISIBLE to
                        """{"error":{"code":403,"status":"PERMISSION_DENIED","details":[{"reason":"ACCESS_TOKEN_SCOPE_INSUFFICIENT"}]}}""",
                )
            for ((scopeMode, body) in payloads) {
                server.enqueue(MockResponse().setResponseCode(403).setBody(body))
                val outcome =
                    client.uploadEncryptedArchiveStream(
                        accessToken = "wrong-scope-token",
                        scopeMode = scopeMode,
                        fileName = "backup.psmsbak",
                        archiveSizeBytes = archive.size.toLong(),
                        openArchiveStream = { ByteArrayInputStream(archive) },
                        keepLastN = 5,
                    ) as DriveUploadOutcome.Failure
                assertEquals(DriveOAuthErrorType.INSUFFICIENT_SCOPE, outcome.errorType)
            }

            val alert =
                com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthTokenTracker.evaluateAlert(
                    status =
                        com.mysmsapp.privatesms.core.model.DriveSyncStatus(
                            enabled = true,
                            scopeMode = DriveSyncScopeMode.DRIVE_APPDATA_HIDDEN,
                            lastErrorType = DriveOAuthErrorType.INSUFFICIENT_SCOPE,
                        ),
                    nowEpochMs = 1_765_000_000_000L,
                )
            assertEquals(com.mysmsapp.privatesms.core.model.DriveTokenHealthState.AUTH_ERROR, alert?.healthState)
            assertEquals("Reconnect", alert?.actionLabel)
        }

    @Test
    fun pkceBrowserDriveOAuthClient_rejectsForgedErrorCallbackWithMissingOrWrongStateBeforeErrorInspection() {
        val oauthClient = createTestPkceOAuthClient(server)
        val request = oauthClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)

        val missingState =
            oauthClient.parseRedirectUri(
                redirectUriString =
                    "com.mysmsapp.privatesms:/oauth2redirect?error=invalid_grant&error_description=Forged+phishing+banner",
                expectedState = request.state,
            ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.Failed
        assertTrue(missingState.isInvalidState)
        assertTrue(!missingState.message.contains("Forged", ignoreCase = true))

        val wrongState =
            oauthClient.parseRedirectUri(
                redirectUriString =
                    "com.mysmsapp.privatesms:/oauth2redirect?error=invalid_grant&error_description=Forged+phishing+banner&state=wrong",
                expectedState = request.state,
            ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.Failed
        assertTrue(wrongState.isInvalidState)
        assertTrue(!wrongState.message.contains("Forged", ignoreCase = true))

        val forgedAccessDenied =
            oauthClient.parseRedirectUri(
                redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?error=access_denied&state=wrong",
                expectedState = request.state,
            ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.Failed
        assertTrue(forgedAccessDenied.isInvalidState)

        val validStateError =
            oauthClient.parseRedirectUri(
                redirectUriString =
                    "com.mysmsapp.privatesms:/oauth2redirect?error=invalid_grant&error_description=Legit+error&state=${request.state}",
                expectedState = request.state,
            ) as com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthRedirectResult.Failed
        assertTrue(!validStateError.isInvalidState)
        assertEquals("Legit error", validStateError.message)
    }

    @Test
    fun processPendingDriveOAuthRedirect_ignoresForgedErrorWithoutClearingPendingOrRecordingError() =
        runTest {
            val oauthClient = createTestPkceOAuthClient(server)
            val request = oauthClient.createAuthorizationRequest(DriveSyncScopeMode.DRIVE_FILE_VISIBLE)
            val fixedNow = 1_765_000_000_000L
            val repo =
                FakeBackupConfigRepository(
                    driveSyncStatus =
                        com.mysmsapp.privatesms.core.model.DriveSyncStatus(
                            enabled = true,
                            scopeMode = DriveSyncScopeMode.DRIVE_FILE_VISIBLE,
                            lastErrorType = DriveOAuthErrorType.NONE,
                        ),
                )
            repo.setPendingDriveOAuthRequest(request.toPending(createdAtEpochMs = fixedNow))

            val redirectContext =
                com.mysmsapp.privatesms.feature.backup.ui.DriveOAuthRedirectContext(
                    configRepository = repo,
                    driveOAuthClient = oauthClient,
                    clockEpochMs = { fixedNow + 1_000L },
                    ioDispatcher = kotlinx.coroutines.Dispatchers.Unconfined,
                    onExchangingChanged = {},
                )

            val forgedMissingState =
                com.mysmsapp.privatesms.feature.backup.ui.processPendingDriveOAuthRedirect(
                    context = redirectContext,
                    redirectUriString =
                        "com.mysmsapp.privatesms:/oauth2redirect?error=invalid_grant&error_description=Attacker+controlled+message",
                )
            assertEquals(null, forgedMissingState)
            assertEquals(request.state, repo.getPendingDriveOAuthRequest()?.state)
            assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)

            val forgedWrongState =
                com.mysmsapp.privatesms.feature.backup.ui.processPendingDriveOAuthRedirect(
                    context = redirectContext,
                    redirectUriString =
                        "com.mysmsapp.privatesms:/oauth2redirect?error=invalid_grant&error_description=Attacker+msg&state=wrong-state",
                )
            assertEquals(null, forgedWrongState)
            assertEquals(request.state, repo.getPendingDriveOAuthRequest()?.state)
            assertEquals(DriveOAuthErrorType.NONE, repo.getDriveSyncStatus().lastErrorType)

            // Legitimate callback with matching state still succeeds afterwards.
            server.enqueue(
                MockResponse().setResponseCode(200).setBody(
                    """{"access_token": "ya29.legit_token", "refresh_token": "1//legit_refresh", "expires_in": 3600}""",
                ),
            )
            val legitResult =
                com.mysmsapp.privatesms.feature.backup.ui.processPendingDriveOAuthRedirect(
                    context = redirectContext,
                    redirectUriString = "com.mysmsapp.privatesms:/oauth2redirect?code=legit_code&state=${request.state}",
                )
            assertEquals(
                com.mysmsapp.privatesms.feature.backup.ui.DriveOAuthFlowOutcome
                    .Connected("Google Drive connected"),
                legitResult,
            )
            assertEquals(null, repo.getPendingDriveOAuthRequest())
            assertEquals("ya29.legit_token", repo.getDriveAccessToken())
        }
}

private fun createTestPkceOAuthClient(server: MockWebServer): PkceBrowserDriveOAuthClient =
    PkceBrowserDriveOAuthClient(
        logger = PrivacySafeLogger(),
        clientId = "1234567890-testclient.apps.googleusercontent.com",
        redirectUri = "com.mysmsapp.privatesms:/oauth2redirect",
        endpoints =
            com.mysmsapp.privatesms.feature.backup.drive.DriveOAuthEndpoints(
                tokenEndpoint = server.url("/token").toString(),
            ),
        httpClient = OkHttpClient(),
    )
