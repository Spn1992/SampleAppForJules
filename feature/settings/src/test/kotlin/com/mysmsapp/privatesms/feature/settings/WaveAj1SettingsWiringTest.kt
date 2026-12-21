package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.DatabaseKeyRecoveryState
import com.mysmsapp.privatesms.core.database.DatabaseRecoveryController
import com.mysmsapp.privatesms.core.database.DatabaseResetResult
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyCoordinator
import com.mysmsapp.privatesms.core.database.SqlCipherRekeyExecutor
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.DistributionFlavor
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.security.DatabaseKeyFailureReason
import com.mysmsapp.privatesms.core.security.DatabaseKeyHealth
import com.mysmsapp.privatesms.core.security.DatabaseKeyProvider
import com.mysmsapp.privatesms.core.security.DatabaseKeyResult
import com.mysmsapp.privatesms.core.security.DatabaseMasterKeyPolicy
import com.mysmsapp.privatesms.core.security.WrappingKeyRotationResult
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DefaultBackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.OnboardingCompletionState
import com.mysmsapp.privatesms.core.telephony.OnboardingStateStore
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.TelephonyAccessGuard
import com.mysmsapp.privatesms.core.telephony.TelephonyInboxCounter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveAj1SettingsWiringTest {
    private val testDispatcher = StandardTestDispatcher()

    @get:Rule(order = 0)
    val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `database encryption controller inspects health, rotates wrapping key, and rekeys SQLCipher database`() =
        runTest(testDispatcher) {
            val keyProvider = FakeDatabaseKeyProvider()
            val recoveryController = FakeDatabaseRecoveryController()
            var rekeyCalls = 0
            val rekeyCoordinator =
                SqlCipherRekeyCoordinator(
                    keyProvider = keyProvider,
                    rekeyExecutor =
                        SqlCipherRekeyExecutor {
                            rekeyCalls += 1
                        },
                    recoveryController = recoveryController,
                )
            val controller =
                SettingsDatabaseEncryptionController(
                    context = ApplicationProvider.getApplicationContext(),
                    keyProvider = keyProvider,
                    rekeyCoordinator = rekeyCoordinator,
                    recoveryController = recoveryController,
                    ioDispatcher = testDispatcher,
                )

            val initial = controller.inspectStatus()
            assertEquals(1, initial.wrappingKeyVersion)
            assertTrue(initial.canRotateOrRekey)
            assertFalse(initial.isRecoveryMode)

            val rotateOutcome = controller.rotateWrappingKey()
            assertTrue(rotateOutcome.success)
            assertTrue(rotateOutcome.message.contains("v1"))
            assertTrue(rotateOutcome.message.contains("v2"))

            val afterRotate = controller.inspectStatus()
            assertEquals(2, afterRotate.wrappingKeyVersion)

            val rekeyOutcome = controller.rekeyDatabase()
            assertTrue(rekeyOutcome.success)
            assertEquals(1, rekeyCalls)
            assertTrue(rekeyOutcome.message.contains("Encryption key refreshed", ignoreCase = true))
            assertTrue(rekeyOutcome.message.contains("Key v2"))
            assertFalse(rekeyOutcome.message.contains("re-key", ignoreCase = true))
            assertFalse(rekeyOutcome.message.contains("256-bit key", ignoreCase = true))

            // Recovery mode disables rotation/rekeying and surfaces clear reason
            recoveryController.recordKeyUnwrapFailure(
                reason = DatabaseKeyFailureReason.AEAD_TAG_MISMATCH,
                existingDatabasePreserved = true,
                preservedDatabasePath = "/data/user/0/app/databases/privatesms_encrypted.db",
                message = "GCM tag mismatch",
            )
            val recoveryStatus = controller.inspectStatus()
            assertTrue(recoveryStatus.isRecoveryMode)
            assertFalse(recoveryStatus.canRotateOrRekey)
            assertTrue(recoveryStatus.statusLabel.contains("encryption key verification failed", ignoreCase = true))
            assertFalse(recoveryStatus.statusLabel.contains("AEAD_TAG_MISMATCH"))
        }

    @Test
    fun `SettingsViewModel wires database key rotation, OTP auto-clear delay, and global plus per-SIM SMS signatures`() =
        runTest(testDispatcher) {
            val metadataDao = FakeAj1AppMetadataDao()
            val otpAutoClearStore = OtpClipboardAutoClearPreferencesStore(metadataDao)
            val signatureStore = SmsSignaturePreferencesStore(metadataDao)
            val encryptionGateway = FakeEncryptionGateway()
            val activeSims =
                listOf(
                    ActiveSimSlot(subscriptionId = 11, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel"),
                    ActiveSimSlot(subscriptionId = 22, simSlotIndex = 1, carrierName = "Jio", displayName = "Jio"),
                )
            val simProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> = activeSims

                    override fun getDefaultSmsSubscriptionId(): Int = 11
                }

            val viewModel =
                createSettingsViewModel(
                    encryptionGateway = encryptionGateway,
                    otpClipboardAutoClearPreferencesStore = otpAutoClearStore,
                    smsSignaturePreferencesStore = signatureStore,
                    activeSimProvider = simProvider,
                )
            advanceUntilIdle()

            // 1. Encryption status + rotation + rekey
            assertEquals(1, viewModel.uiState.value.databaseEncryptionState.wrappingKeyVersion)
            viewModel.onRotateWrappingKeyClicked()
            advanceUntilIdle()
            assertEquals(DatabaseKeyOperationStatus.SUCCESS, viewModel.uiState.value.databaseEncryptionState.operationStatus)
            assertEquals(2, viewModel.uiState.value.databaseEncryptionState.wrappingKeyVersion)

            viewModel.onRekeySqlCipherDatabaseClicked()
            advanceUntilIdle()
            assertEquals(DatabaseKeyOperationStatus.SUCCESS, viewModel.uiState.value.databaseEncryptionState.operationStatus)
            assertTrue(
                viewModel.uiState.value.databaseEncryptionState.operationMessage
                    .contains("refreshed", ignoreCase = true),
            )
            assertFalse(
                viewModel.uiState.value.databaseEncryptionState.operationMessage
                    .contains("re-key", ignoreCase = true),
            )

            // 2. OTP clipboard auto-clear delay
            assertEquals(0, viewModel.uiState.value.otpClipboardAutoClearSeconds)
            viewModel.onSelectOtpClipboardAutoClearSeconds(60)
            advanceUntilIdle()
            assertEquals(60, viewModel.uiState.value.otpClipboardAutoClearSeconds)
            assertEquals(60, otpAutoClearStore.observeDelaySeconds().first())

            // 3. Global & per-SIM SMS signatures persist under canonical SmsSignatureResolver keys
            viewModel.onSaveGlobalSmsSignature("  -- Global Sig  ")
            viewModel.onSavePerSimSmsSignature(11, "  -- Personal Airtel  ")
            viewModel.onSavePerSimSmsSignature(22, "  -- Work Jio  ")
            viewModel.onToggleSmsSignatureEnabled(false)
            advanceUntilIdle()

            assertEquals("-- Global Sig", metadataDao.getByKey(SmsSignatureResolver.KEY_GLOBAL_SIGNATURE)?.metadataValue)
            assertEquals("-- Personal Airtel", metadataDao.getByKey(SmsSignatureResolver.simSignatureKey(11))?.metadataValue)
            assertEquals("-- Work Jio", metadataDao.getByKey(SmsSignatureResolver.simSignatureKey(22))?.metadataValue)
            assertEquals("false", metadataDao.getByKey(SmsSignatureResolver.KEY_SIGNATURE_ENABLED)?.metadataValue)

            // Clearing a per-SIM signature deletes its key cleanly
            viewModel.onSavePerSimSmsSignature(22, "   ")
            advanceUntilIdle()
            assertNull(metadataDao.getByKey(SmsSignatureResolver.simSignatureKey(22)))

            val reloaded = signatureStore.loadSettings(subscriptionIds = listOf(11, 22))
            assertFalse(reloaded.isEnabled)
            assertEquals("-- Global Sig", reloaded.globalSignature)
            assertEquals(mapOf(11 to "-- Personal Airtel"), reloaded.perSimSignatures)
        }

    @Test
    fun `SettingsLegalContent parses unknownLicenses URLs and omits OkHttp in offline fallback`() {
        val sampleJson =
            """
            [
              {
                "groupId": "org.bouncycastle",
                "artifactId": "bcprov-jdk18on",
                "version": "1.78.1",
                "name": "Bouncy Castle Provider",
                "unknownLicenses": [{"url": "https://www.bouncycastle.org/licence.html"}]
              },
              {
                "groupId": "com.lambdapioneer.argon2kt",
                "artifactId": "argon2kt",
                "version": "1.6.0",
                "name": "argon2kt",
                "unknownLicenses": [{"url": "https://github.com/lambdapioneer/argon2kt/blob/master/LICENSE"}]
              }
            ]
            """.trimIndent()
        val parsed = SettingsLegalContent.parseLicenseeArtifactsJson(sampleJson)
        assertEquals(2, parsed.size)
        assertEquals("argon2kt", parsed[0].name)
        assertTrue(parsed[0].license.contains("argon2kt"))
        assertEquals("Bouncy Castle Provider", parsed[1].name)
        assertTrue(parsed[1].license.contains("bouncycastle.org"))

        val offlineFallback = SettingsLegalContent.fallbackOpenSourceLicenses(offlineOnly = true)
        assertFalse("Offline flavor must not list OkHttp", offlineFallback.any { it.coordinate.contains("okhttp") })
        assertTrue(offlineFallback.any { it.coordinate.contains("bouncycastle") })
        assertTrue(offlineFallback.any { it.coordinate.contains("argon2kt") })

        val standardFallback = SettingsLegalContent.fallbackOpenSourceLicenses(offlineOnly = false)
        assertTrue("Standard flavor should include OkHttp", standardFallback.any { it.coordinate.contains("okhttp") })
    }

    @Test
    fun `Wave AJ1 database encryption and OTP auto-clear cards invoke callbacks`() {
        var rotated = false
        var rekeyed = false
        var selectedDelay = 0

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDatabaseEncryptionCard(
                        encryptionState =
                            DatabaseEncryptionUiState(
                                statusLabel = "SQLCipher AES-256 active (Keystore v1)",
                                wrappingKeyVersion = 1,
                                wrappingKeyAlias = "privatesms_sqlcipher_wrapping_key_v1",
                            ),
                        onRefreshStatus = {},
                        onRotateWrappingKeyClick = { rotated = true },
                        onRekeyDatabaseClick = { rekeyed = true },
                    )
                    SettingsOtpClipboardAutoClearCard(
                        selectedDelaySeconds = 60,
                        onSelectDelaySeconds = { selectedDelay = it },
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_CONFIRM_BUTTON)
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON)
            .performScrollTo()
            .assertIsEnabled()
            .performClick()
        composeRule
            .onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_CONFIRM_BUTTON)
            .performClick()
        assertTrue(rotated)
        assertTrue(rekeyed)

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.otpClipboardAutoClearOption(60)).performScrollTo().assertIsSelected()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.otpClipboardAutoClearOption(120)).performScrollTo().performClick()
        assertEquals(120, selectedDelay)
    }

    @Test
    fun `Wave AJ1 SMS signature card saves global and per-SIM signatures`() {
        var savedGlobal = ""
        var savedSimSubId = -1
        var savedSimSig = ""
        val sim1 = ActiveSimSlot(subscriptionId = 7, simSlotIndex = 0, carrierName = "Airtel", displayName = "Airtel")

        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsSmsSignatureCard(
                        isSignatureEnabled = true,
                        globalSignature = "-- Old",
                        activeSims = listOf(sim1),
                        perSimSignatures = emptyMap(),
                        onToggleSignatureEnabled = {},
                        onSaveGlobalSignature = { savedGlobal = it },
                        onSavePerSimSignature = { subId, sig ->
                            savedSimSubId = subId
                            savedSimSig = sig
                        },
                    )
                }
            }
        }

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_INPUT).performTextInput("-- New Global")
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.SMS_GLOBAL_SIGNATURE_SAVE_BUTTON).performScrollTo().performClick()
        assertEquals("-- New Global", savedGlobal)

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.smsSimSignatureInput(7)).performScrollTo().performTextInput("-- Airtel Work")
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.smsSimSignatureSaveButton(7)).performScrollTo().performClick()
        assertEquals(7, savedSimSubId)
        assertEquals("-- Airtel Work", savedSimSig)
    }

    @Test
    fun `SettingsDatabaseEncryptionCard disables rotation and rekey buttons while in recovery mode`() {
        composeRule.setContent {
            MySmsTheme {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    SettingsDatabaseEncryptionCard(
                        encryptionState =
                            DatabaseEncryptionUiState(
                                statusLabel = "Recovery required (KEYSTORE_KEY_MISSING)",
                                isRecoveryMode = true,
                                operationMessage = "Keystore alias missing.",
                            ),
                        onRefreshStatus = {},
                        onRotateWrappingKeyClick = {},
                        onRekeyDatabaseClick = {},
                    )
                }
            }
        }

        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.DB_ENCRYPTION_STATUS).performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.ROTATE_WRAPPING_KEY_BUTTON).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithTag(SettingsWaveAj1TestTags.REKEY_SQLCIPHER_BUTTON).performScrollTo().assertIsNotEnabled()
        composeRule.onNodeWithText("Keystore alias missing.").performScrollTo().assertIsDisplayed()
    }

    private fun createSettingsViewModel(
        encryptionGateway: SettingsDatabaseEncryptionGateway,
        otpClipboardAutoClearPreferencesStore: OtpClipboardAutoClearPreferencesStore,
        smsSignaturePreferencesStore: SmsSignaturePreferencesStore,
        activeSimProvider: ActiveSimProvider,
    ): SettingsViewModel {
        val roleController = FakeAj1RoleController()
        val onboardingStore = FakeAj1OnboardingStore()
        val guard = TelephonyAccessGuard(onboardingStore, roleController)
        val sorter =
            DefaultBackgroundInboxSorter(
                onboardingStateStore = onboardingStore,
                smsRoleController = roleController,
                accessGuard = guard,
                inboxCounter =
                    object : TelephonyInboxCounter {
                        override suspend fun countInboxMessagesReadOnly(): Int = 0
                    },
                ioDispatcher = testDispatcher,
            )
        val detector =
            object : InstallSourceDetector {
                override fun classifyInstallSource(): InstallSourceClassification =
                    InstallSourceClassification.fromApi33InstallSource(34, 2)

                override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
            }
        return SettingsViewModel(
            context = ApplicationProvider.getApplicationContext(),
            installSourceDetector = detector,
            smsRoleController = roleController,
            backgroundInboxSorter = sorter,
            distributionFlavor = DistributionFlavor.OFFLINE,
            databaseEncryptionGateway = encryptionGateway,
            otpClipboardAutoClearPreferencesStore = otpClipboardAutoClearPreferencesStore,
            smsSignaturePreferencesStore = smsSignaturePreferencesStore,
            activeSimProvider = activeSimProvider,
        )
    }
}

private class FakeAj1AppMetadataDao : AppMetadataDao {
    private val store = MutableStateFlow<Map<String, AppMetadataEntity>>(emptyMap())

    override suspend fun getByKey(key: String): AppMetadataEntity? = store.value[key]

    override fun observeByKey(key: String): Flow<AppMetadataEntity?> = store.map { it[key] }

    override suspend fun upsert(entity: AppMetadataEntity) {
        store.value = store.value + (entity.metadataKey to entity)
    }

    override suspend fun deleteByKey(key: String) {
        store.value = store.value - key
    }
}

private class FakeDatabaseKeyProvider : DatabaseKeyProvider {
    private var version = 1
    private var stagedKey: ByteArray? = null
    private var activeKey = ByteArray(DatabaseMasterKeyPolicy.RAW_DB_KEY_BYTES) { 7 }

    override val policy: DatabaseMasterKeyPolicy
        get() = DatabaseMasterKeyPolicy.policyForWrappingKeyVersion(version)

    override fun getOrCreateDatabaseKey(): ByteArray = activeKey.copyOf()

    override fun inspectKeyHealth(): DatabaseKeyHealth =
        DatabaseKeyHealth.Healthy(
            wrappingKeyVersion = version,
            wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            hasOrphanedStagingEnvelope = stagedKey != null,
        )

    override fun rotateWrappingKey(): WrappingKeyRotationResult {
        val prev = version
        version += 1
        return WrappingKeyRotationResult.Rotated(
            previousVersion = prev,
            newVersion = version,
            newAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
            previousAliasRetired = true,
        )
    }

    override fun stageDatabaseKeyForRekey(newRawKey: ByteArray): DatabaseKeyResult {
        stagedKey = newRawKey.copyOf()
        return DatabaseKeyResult.Success(
            keyBytes = newRawKey.copyOf(),
            wrappingKeyVersion = version,
            wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
        )
    }

    override fun promoteStagedDatabaseKey(expectedRawKey: ByteArray): DatabaseKeyResult {
        activeKey = expectedRawKey.copyOf()
        stagedKey = null
        return DatabaseKeyResult.Success(
            keyBytes = activeKey.copyOf(),
            wrappingKeyVersion = version,
            wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
        )
    }

    override fun hasStagedDatabaseKey(): Boolean = stagedKey != null

    override fun discardStagedDatabaseKey(): Boolean {
        stagedKey = null
        return true
    }
}

private class FakeDatabaseRecoveryController : DatabaseRecoveryController {
    private val state = MutableStateFlow<DatabaseKeyRecoveryState>(DatabaseKeyRecoveryState.Healthy)
    override val recoveryState: StateFlow<DatabaseKeyRecoveryState> = state
    override val isResetInProgress: StateFlow<Boolean> = MutableStateFlow(false)

    override fun recordHealthyOpen() {
        state.value = DatabaseKeyRecoveryState.Healthy
    }

    override fun recordKeyUnwrapFailure(
        reason: DatabaseKeyFailureReason,
        existingDatabasePreserved: Boolean,
        preservedDatabasePath: String?,
        message: String,
    ) {
        state.value =
            DatabaseKeyRecoveryState.KeyUnwrapFailed(
                reason = reason,
                existingDatabasePreserved = existingDatabasePreserved,
                preservedDatabasePath = preservedDatabasePath,
                message = message,
            )
    }

    override suspend fun resetCorruptedAppDatabase(): DatabaseResetResult {
        state.value =
            DatabaseKeyRecoveryState.ResetCompleted(
                removedDatabaseFiles = listOf("privatesms_encrypted.db"),
                newWrappingKeyVersion = 2,
                resetAtEpochMillis = 1_700_000_000_000L,
            )
        return DatabaseResetResult.Success(
            removedDatabaseFiles = listOf("privatesms_encrypted.db"),
            newWrappingKeyVersion = 2,
            newWrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(2),
        )
    }
}

private class FakeEncryptionGateway : SettingsDatabaseEncryptionGateway {
    private var version = 1

    override suspend fun inspectStatus(): DatabaseEncryptionUiState =
        DatabaseEncryptionUiState(
            statusLabel = "SQLCipher AES-256 active (Keystore v$version)",
            wrappingKeyVersion = version,
            wrappingKeyAlias = DatabaseMasterKeyPolicy.wrappingKeyAliasForVersion(version),
        )

    override suspend fun rotateWrappingKey(): DatabaseEncryptionOperationOutcome {
        val prev = version
        version += 1
        return DatabaseEncryptionOperationOutcome(
            success = true,
            message = "Rotated device protection key from v$prev to v$version.",
        )
    }

    override suspend fun rekeyDatabase(): DatabaseEncryptionOperationOutcome =
        DatabaseEncryptionOperationOutcome(
            success = true,
            message = "Encryption key refreshed (Key v$version).",
        )
}

private class FakeAj1RoleController : SmsRoleController {
    override val packageName: String = "com.mysmsapp.privatesms.offline"
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent("test.ROLE_SMS")

    override fun createAppInfoSettingsIntent(): Intent = Intent("test.APP_INFO")
}

private class FakeAj1OnboardingStore : OnboardingStateStore {
    override val completionState: StateFlow<OnboardingCompletionState> =
        MutableStateFlow(OnboardingCompletionState.Completed)

    override suspend fun markOnboardingCompleted() = Unit

    override suspend fun resetOnboarding() = Unit
}
