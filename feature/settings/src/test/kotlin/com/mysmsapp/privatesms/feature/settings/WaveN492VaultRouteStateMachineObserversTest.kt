package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.dp
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.HiddenMessageInventoryProjection
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.TrashLeadItemProjection
import com.mysmsapp.privatesms.core.database.VaultTrashDao
import com.mysmsapp.privatesms.core.database.VaultTrashInventoryMetrics
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp")
class WaveN492VaultRouteStateMachineObserversTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase
    private lateinit var secondDb: PrivateSmsDatabase

    private val setupRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = ComponentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
                db = buildSyncInMemoryDb(context)
                secondDb = buildSyncInMemoryDb(context)
            }

            override fun after() {
                db.close()
                secondDb.close()
            }
        }

    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(setupRule)
            .around(composeRule)

    @Test
    fun vaultAndRecycleBinRoute_collectsAllObservedFlowsThroughStateMachineNotRawDao() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val realDao = db.vaultTrashDao()
        runBlocking { seedVaultAndTrashRows(realDao) }

        val provider = UiTestTelephonyProvider()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("route_sm_only"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(realDao, provider, crypto)
        val rawDaoGuard = ForbidDirectObserveVaultTrashDao(realDao)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply { unlockVaultWithBiometricSuccess() }

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = rawDaoGuard,
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded),
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Hub collects metrics + lead item through stateMachine
        composeRule.onNodeWithText("1 conversation", substring = true).assertIsDisplayed()
        composeRule.onNodeWithText("Standard Trash Item", substring = true).assertIsDisplayed()

        // Navigate to Private Vault
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Vault Secret Item", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()

        // Navigate to Recycle Bin
        composeRule.onNodeWithTag("review_recycle_bin_button").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Standard Trash Item", substring = true).assertIsDisplayed()
        composeRule.onNodeWithTag("nav_back_button").performClick()
        composeRule.waitForIdle()

        // Navigate to Default-SMS Offboarding
        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Vault Secret Item", substring = true).assertIsDisplayed()
    }

    @Test
    fun vaultAndRecycleBinRoute_rebindsObserversWhenStateMachineInstanceChanges() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val firstDao = db.vaultTrashDao()
        val secondDao = secondDb.vaultTrashDao()
        runBlocking {
            firstDao.insertMessageMeta(sampleTrashEntity(threadId = 1L, title = "First Machine Trash"))
            secondDao.insertMessageMeta(sampleTrashEntity(threadId = 2L, title = "Second Machine Trash"))
        }

        val provider = UiTestTelephonyProvider()
        val cryptoA = TinkStreamingAttachmentCrypto(tempFolder.newFolder("rebind_a"), EphemeralAesGcmKeyWrapper())
        val cryptoB = TinkStreamingAttachmentCrypto(tempFolder.newFolder("rebind_b"), EphemeralAesGcmKeyWrapper())
        val stateMachineA = VaultTrashStateMachine(firstDao, provider, cryptoA)
        val stateMachineB = VaultTrashStateMachine(secondDao, provider, cryptoB)
        val activeStateMachine = mutableStateOf(stateMachineA)
        val authSession = VaultAuthSessionManager(pbkdf2Iterations = 10_000)

        composeRule.setContent {
            MySmsTheme(darkTheme = false) {
                Box(modifier = Modifier.size(width = 390.dp, height = 844.dp)) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = activeStateMachine.value,
                        dao = ForbidDirectObserveVaultTrashDao(firstDao),
                        authSessionManager = authSession,
                        roleController = DefaultSmsRoleController(context),
                        biometricAuthenticator = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded),
                        onNavigateUpFromHub = {},
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("First Machine Trash", substring = true).assertIsDisplayed()

        composeRule.runOnIdle { activeStateMachine.value = stateMachineB }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Second Machine Trash", substring = true).assertIsDisplayed()
    }

    private fun buildSyncInMemoryDb(context: Context): PrivateSmsDatabase =
        Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor(Runnable::run)
            .setTransactionExecutor(Runnable::run)
            .build()

    private suspend fun seedVaultAndTrashRows(dao: VaultTrashDao) {
        val now = 1_765_000_000_000L
        dao.insertMessageMeta(
            MessageMetaEntity(
                threadId = 10L,
                address = "+15550001010",
                protocol = MessageProtocol.SMS,
                providerMessageId = null,
                storageState = MessageStorageState.VAULT_OWNED,
                timestampMillis = now,
                isRead = true,
                displayTitle = "Vault Secret Item",
                previewSummary = "Private Vault preview",
                createdAtMillis = now,
                updatedAtMillis = now,
            ),
        )
        dao.insertMessageMeta(sampleTrashEntity(threadId = 20L, title = "Standard Trash Item"))
    }

    private fun sampleTrashEntity(
        threadId: Long,
        title: String,
    ): MessageMetaEntity {
        val now = 1_765_000_000_500L
        return MessageMetaEntity(
            threadId = threadId,
            address = "+15550002020",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.TRASH_OWNED,
            originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
            timestampMillis = now,
            isRead = true,
            displayTitle = title,
            previewSummary = "Trash preview for $title",
            trashedAtMillis = now,
            purgeEligibleAtMillis = now + 30L * 86_400_000L,
            createdAtMillis = now,
            updatedAtMillis = now,
        )
    }
}

private class ForbidDirectObserveVaultTrashDao(
    private val delegate: VaultTrashDao,
) : VaultTrashDao by delegate {
    override fun observeVaultTrashInventoryMetrics(): Flow<VaultTrashInventoryMetrics> =
        throw AssertionError("Route must observe metrics via VaultTrashStateMachine")

    override fun observeLatestTrashLead(): Flow<TrashLeadItemProjection?> =
        throw AssertionError("Route must observe trash lead via VaultTrashStateMachine")

    override fun observeLatestNonVaultTrashLead(): Flow<TrashLeadItemProjection?> =
        throw AssertionError("Route must observe non-vault trash lead via VaultTrashStateMachine")

    override fun observeMessagesByState(state: MessageStorageState): Flow<List<MessageMetaEntity>> =
        throw AssertionError("Route must observe state messages via VaultTrashStateMachine")

    override fun observeNonVaultTrashedMessages(): Flow<List<MessageMetaEntity>> =
        throw AssertionError("Route must observe non-vault trash via VaultTrashStateMachine")

    override fun observeAllHiddenMessageInventoryProjections(): Flow<List<HiddenMessageInventoryProjection>> =
        throw AssertionError("Route must observe inventory via VaultTrashStateMachine")
}
