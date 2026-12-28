package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.github.takahirom.roborazzi.RobolectricDeviceQualifiers
import com.mysmsapp.privatesms.core.database.AppMetadataDao
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = RobolectricDeviceQualifiers.Pixel7)
class WaveN1011PrivateContactRemovalUndoUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
                        .setQueryExecutor(Runnable::run)
                        .setTransactionExecutor(Runnable::run)
                        .build()
            }

            override fun after() {
                db.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun removePrivateContact_showsUndoSnackbarAndRestoresContactWithOriginalMetadata() {
        val metadataDao = FaultInjectingAppMetadataDao(db.appMetadataDao())
        val contactsStore = VaultPreRegisteredContactsStore(metadataDao)
        runBlocking {
            contactsStore.registerContact(
                rawAddress = "+91 98765-43210",
                displayName = "Dr. Sharma",
                nowMillis = 1_000L,
            )
            contactsStore.registerContact(
                rawAddress = "+1 415 555 0199",
                displayName = "Alex",
                nowMillis = 2_000L,
            )
        }

        val authSession = mountUnlockedPrivateVault(contactsStore = contactsStore)
        assertTrue(authSession.isUnlocked.value)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("private_vault_contact_row_+919876543210")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag("private_vault_remove_contact_btn_+919876543210").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Private contact rule removed. Existing vaulted messages were kept.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.onNodeWithText("Undo").assertIsDisplayed()
        assertEquals(
            listOf("+14155550199"),
            runBlocking { contactsStore.getContacts().map { it.normalizedAddress } },
        )

        composeRule.onNodeWithText("Undo").performClick()

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Private contact rule restored. Incoming messages will auto-lock to Private Vault.")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("private_vault_contact_row_+919876543210")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        val contactsAfterUndo = runBlocking { contactsStore.getContacts() }
        assertEquals(listOf("+14155550199", "+919876543210"), contactsAfterUndo.map { it.normalizedAddress })
        val restored = contactsAfterUndo.first { it.normalizedAddress == "+919876543210" }
        assertEquals("+91 98765-43210", restored.displayAddress)
        assertEquals("Dr. Sharma", restored.displayName)
        assertEquals(1_000L, restored.createdAtMillis)
    }

    @Test
    fun undoPrivateContactRemoval_afterVaultLocks_performsNoStoreMutation() {
        val metadataDao = FaultInjectingAppMetadataDao(db.appMetadataDao())
        val contactsStore = VaultPreRegisteredContactsStore(metadataDao)
        runBlocking {
            contactsStore.registerContact(
                rawAddress = "+91 98765-43210",
                displayName = "Dr. Sharma",
                nowMillis = 1_000L,
            )
        }

        val authSession = mountUnlockedPrivateVault(contactsStore = contactsStore)

        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("private_vault_contact_row_+919876543210")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        composeRule.onNodeWithTag("private_vault_remove_contact_btn_+919876543210").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText("Undo")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }

        val mutationsBeforeLock = metadataDao.mutationCount.get()
        authSession.lockVaultSession()
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Undo").performClick()
        composeRule.waitForIdle()

        assertEquals(mutationsBeforeLock, metadataDao.mutationCount.get())
        assertTrue(runBlocking { contactsStore.getContacts().isEmpty() })
    }

    @Test
    fun removePrivateContactFailure_showsRemoveFailedCopyAndRetries() {
        val metadataDao = FaultInjectingAppMetadataDao(db.appMetadataDao())
        val contactsStore = VaultPreRegisteredContactsStore(metadataDao)
        runBlocking {
            contactsStore.registerContact(
                rawAddress = "+91 98765-43210",
                displayName = "Dr. Sharma",
                nowMillis = 1_000L,
            )
        }

        mountUnlockedPrivateVault(contactsStore = contactsStore)
        awaitContactRow("+919876543210")

        metadataDao.failNextDelete.set(true)
        composeRule.onNodeWithTag("private_vault_remove_contact_btn_+919876543210").performClick()

        awaitText("Couldn't remove private contact right now. Please try again.")
        assertEquals(
            0,
            composeRule
                .onAllNodesWithText("Couldn't save private contact right now. Please try again.")
                .fetchSemanticsNodes()
                .size,
        )
        composeRule.onNodeWithText("Retry").assertIsDisplayed()

        // Clear removal fault and tap Retry -> removal succeeds and shows Undo snackbar.
        metadataDao.failNextDelete.set(false)
        composeRule.onNodeWithText("Retry").performClick()

        awaitText("Private contact rule removed. Existing vaulted messages were kept.")
        composeRule.onNodeWithText("Undo").assertIsDisplayed()
        assertTrue(runBlocking { contactsStore.getContacts().isEmpty() })
    }

    @Test
    fun undoPrivateContactRemovalFailure_showsSaveFailedCopyAndRetries() {
        val metadataDao = FaultInjectingAppMetadataDao(db.appMetadataDao())
        val contactsStore = VaultPreRegisteredContactsStore(metadataDao)
        runBlocking {
            contactsStore.registerContact(
                rawAddress = "+91 98765-43210",
                displayName = "Dr. Sharma",
                nowMillis = 1_000L,
            )
        }

        mountUnlockedPrivateVault(contactsStore = contactsStore)
        awaitContactRow("+919876543210")

        composeRule.onNodeWithTag("private_vault_remove_contact_btn_+919876543210").performClick()
        awaitText("Undo")

        // Inject write failure during Undo -> shows save failed copy with Retry, then succeeds on Retry.
        metadataDao.failNextUpsert.set(true)
        composeRule.onNodeWithText("Undo").performClick()

        awaitText("Couldn't save private contact right now. Please try again.")
        composeRule.onNodeWithText("Retry").assertIsDisplayed()

        metadataDao.failNextUpsert.set(false)
        composeRule.onNodeWithText("Retry").performClick()

        awaitText("Private contact rule restored. Incoming messages will auto-lock to Private Vault.")
        val restored = runBlocking { contactsStore.getContacts() }.single()
        assertEquals("+91 98765-43210", restored.displayAddress)
        assertEquals("Dr. Sharma", restored.displayName)
        assertEquals(1_000L, restored.createdAtMillis)
    }

    private fun awaitContactRow(normalizedAddress: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithTag("private_vault_contact_row_$normalizedAddress")
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun awaitText(text: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule
                .onAllNodesWithText(text)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun mountUnlockedPrivateVault(contactsStore: VaultPreRegisteredContactsStore): VaultAuthSessionManager {
        val provider = UiTestTelephonyProvider()
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder(), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = dao,
                    authSessionManager = authSession,
                    roleController = DefaultSmsRoleController(ApplicationProvider.getApplicationContext()),
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                    preRegisteredContactsStore = contactsStore,
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("unlock_vault_biometric_btn").performClick()
        composeRule.waitForIdle()
        return authSession
    }
}

private class FaultInjectingAppMetadataDao(
    private val delegate: AppMetadataDao,
) : AppMetadataDao by delegate {
    val failNextDelete = AtomicBoolean(false)
    val failNextUpsert = AtomicBoolean(false)
    val mutationCount = AtomicInteger(0)

    override suspend fun upsert(entity: AppMetadataEntity) {
        mutationCount.incrementAndGet()
        if (failNextUpsert.get()) {
            throw IOException("Simulated upsert failure")
        }
        delegate.upsert(entity)
    }

    override suspend fun upsertValue(
        key: String,
        value: String,
        nowMillis: Long,
    ) {
        mutationCount.incrementAndGet()
        if (failNextUpsert.get()) {
            throw IOException("Simulated upsertValue failure")
        }
        delegate.upsertValue(key, value, nowMillis)
    }

    override suspend fun deleteByKey(key: String) {
        mutationCount.incrementAndGet()
        if (failNextDelete.get()) {
            throw IOException("Simulated deleteByKey failure")
        }
        delegate.deleteByKey(key)
    }
}
