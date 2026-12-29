package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.ContextWrapper
import android.os.Build
import android.os.Looper
import android.telephony.SubscriptionManager
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.EmptyActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class WaveN1067VaultRoleAndSimIoOffloadTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun privateVaultEntry_runsRoleAndSimQueriesOnceOffMainThread_andSkipsRedundantDefaultSubIdQuery() {
        val simProvider =
            ThreadAssertingActiveSimProvider(
                sims =
                    listOf(
                        simSlot(subId = 11, slotIndex = 0, carrier = "Alpha", displayName = "SIM 1", isDefault = true),
                        simSlot(subId = 12, slotIndex = 1, carrier = "Beta", displayName = "SIM 2", isDefault = false),
                    ),
                defaultSubId = 11,
            )
        withVaultRouteFixture(
            messageId = 401L,
            unlockVault = true,
            activeSimProvider = simProvider,
        ) { roleContext ->
            openVaultThreadFromHub(itemTag = "vault_item_401")
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("vault_sim_chip_11").fetchSemanticsNodes().isNotEmpty() &&
                    composeRule.onAllNodesWithTag("vault_sim_chip_12").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("vault_sim_chip_11").assertIsDisplayed().assertIsSelected()
            composeRule.onNodeWithTag("vault_sim_chip_12").assertIsDisplayed()

            assertEquals("Expected zero main-thread role queries", 0, roleContext.mainThreadRoleCalls.get())
            assertEquals("Expected single initial role query on IO", 1, roleContext.backgroundRoleCalls.get())
            assertEquals("Expected zero main-thread getActiveSims calls", 0, simProvider.mainThreadGetActiveSimsCalls.get())
            assertEquals("Expected single initial getActiveSims call on IO", 1, simProvider.backgroundGetActiveSimsCalls.get())
            assertEquals(
                "Expected zero main-thread getDefaultSmsSubscriptionId calls",
                0,
                simProvider.mainThreadGetDefaultSubIdCalls.get(),
            )
            assertEquals(
                "Expected zero redundant getDefaultSmsSubscriptionId calls when isDefaultSms is set",
                0,
                simProvider.backgroundGetDefaultSubIdCalls.get(),
            )
        }
    }

    @Test
    fun privateVaultEntry_fallsBackToGetDefaultSmsSubscriptionIdOnIo_whenNoSlotMarksDefaultSms() {
        val simProvider =
            ThreadAssertingActiveSimProvider(
                sims =
                    listOf(
                        simSlot(subId = 21, slotIndex = 0, carrier = "Alpha", displayName = "SIM 1", isDefault = false),
                        simSlot(subId = 22, slotIndex = 1, carrier = "Beta", displayName = "SIM 2", isDefault = false),
                    ),
                defaultSubId = 22,
            )
        withVaultRouteFixture(
            messageId = 402L,
            unlockVault = true,
            activeSimProvider = simProvider,
        ) { roleContext ->
            openVaultThreadFromHub(itemTag = "vault_item_402")
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("vault_sim_chip_22").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("vault_sim_chip_22").assertIsDisplayed().assertIsSelected()

            assertEquals(0, simProvider.mainThreadGetDefaultSubIdCalls.get())
            assertEquals(1, simProvider.backgroundGetDefaultSubIdCalls.get())
            assertEquals(0, simProvider.mainThreadGetActiveSimsCalls.get())
            assertEquals(1, simProvider.backgroundGetActiveSimsCalls.get())
            assertEquals(0, roleContext.mainThreadRoleCalls.get())
            assertEquals(1, roleContext.backgroundRoleCalls.get())
        }
    }

    @Test
    fun hubCheckDefaultSmsStatusClick_offloadsRoleQueryToIoAndDisplaysBanner() {
        withVaultRouteFixture(
            messageId = null,
            unlockVault = false,
            activeSimProvider = EmptyActiveSimProvider,
        ) { roleContext ->
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("check_default_sms_status_button").fetchSemanticsNodes().isNotEmpty()
            }
            assertEquals(0, roleContext.mainThreadRoleCalls.get())
            assertEquals(0, roleContext.backgroundRoleCalls.get())

            composeRule.onNodeWithTag("check_default_sms_status_button").performClick()
            composeRule.waitUntil(timeoutMillis = 5_000) {
                composeRule.onAllNodesWithTag("vault_status_banner").fetchSemanticsNodes().isNotEmpty()
            }
            composeRule.onNodeWithTag("vault_status_banner").assertIsDisplayed()

            assertEquals("Expected zero main-thread role queries on status check", 0, roleContext.mainThreadRoleCalls.get())
            assertEquals("Expected single IO role query on status check", 1, roleContext.backgroundRoleCalls.get())
        }
    }

    @Test
    fun privateVaultEntry_handlesTelephonyExceptionsOnIoWithoutCrashing() {
        val simProvider =
            ThreadAssertingActiveSimProvider(
                sims = emptyList(),
                defaultSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                throwOnGetActiveSims = true,
                throwOnGetDefaultSubId = true,
            )
        withVaultRouteFixture(
            messageId = 403L,
            unlockVault = true,
            activeSimProvider = simProvider,
            throwOnRoleQuery = true,
        ) { roleContext ->
            openVaultThreadFromHub(itemTag = "vault_item_403")
            composeRule.waitUntil(timeoutMillis = 5_000) {
                roleContext.backgroundRoleCalls.get() == 1 &&
                    simProvider.backgroundGetActiveSimsCalls.get() == 1 &&
                    simProvider.backgroundGetDefaultSubIdCalls.get() == 1
            }

            assertEquals(0, roleContext.mainThreadRoleCalls.get())
            assertEquals(0, simProvider.mainThreadGetActiveSimsCalls.get())
            assertEquals(0, simProvider.mainThreadGetDefaultSubIdCalls.get())
            assertTrue(composeRule.onAllNodesWithTag("vault_sim_chip_11").fetchSemanticsNodes().isEmpty())
        }
    }

    private fun withVaultRouteFixture(
        messageId: Long?,
        unlockVault: Boolean,
        activeSimProvider: ActiveSimProvider,
        throwOnRoleQuery: Boolean = false,
        block: (ThreadAssertingRoleContext) -> Unit,
    ) {
        val appContext = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(appContext)
        val tempDir = File(appContext.cacheDir, "vault_io_offload_${System.nanoTime()}").apply { mkdirs() }
        try {
            val dao = db.vaultTrashDao()
            if (messageId != null) {
                runBlocking { dao.insertMessageMeta(createVaultMetaEntity(id = messageId)) }
            }
            val stateMachine =
                VaultTrashStateMachine(
                    dao = dao,
                    providerGateway = UiTestTelephonyProvider(),
                    attachmentCrypto = TinkStreamingAttachmentCrypto(tempDir, EphemeralAesGcmKeyWrapper()),
                )
            val authSession =
                VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    if (unlockVault) {
                        unlockVaultWithBiometricSuccess()
                    }
                }
            val roleContext = ThreadAssertingRoleContext(appContext, throwOnRoleQuery = throwOnRoleQuery)
            val roleController = DefaultSmsRoleController(roleContext)
            val testLifecycleOwner = TestLifecycleOwner()

            composeRule.setContent {
                CompositionLocalProvider(LocalLifecycleOwner provides testLifecycleOwner) {
                    MySmsTheme {
                        Box(modifier = Modifier.size(width = 411.dp, height = 891.dp)) {
                            VaultAndRecycleBinStatefulRoute(
                                stateMachine = stateMachine,
                                dao = dao,
                                authSessionManager = authSession,
                                roleController = roleController,
                                biometricAuthenticator = FakeVaultBiometricAuthenticator(),
                                onNavigateUpFromHub = {},
                                onLaunchSystemDefaultSmsPicker = { true },
                                onRequestEncryptedSafBackup = {},
                                activeSimProvider = activeSimProvider,
                            )
                        }
                    }
                }
            }
            block(roleContext)
        } finally {
            db.close()
            tempDir.deleteRecursively()
        }
    }

    private fun openVaultThreadFromHub(itemTag: String) {
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag("manage_vault_button").fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("manage_vault_button").performClick()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithTag(itemTag).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(itemTag).performClick()
    }

    private fun createVaultMetaEntity(id: Long): MessageMetaEntity =
        MessageMetaEntity(
            messageMetaId = id,
            threadId = 40L,
            address = "+15556667777",
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = MessageStorageState.VAULT_OWNED,
            timestampMillis = 1_750_000_000_000L,
            isRead = true,
            displayTitle = "Eve Secure",
            previewSummary = "IO offload check",
            createdAtMillis = 1_750_000_000_000L,
            updatedAtMillis = 1_750_000_000_000L,
            isOutbound = false,
        )

    private fun simSlot(
        subId: Int,
        slotIndex: Int,
        carrier: String,
        displayName: String,
        isDefault: Boolean,
    ): ActiveSimSlot =
        ActiveSimSlot(
            subscriptionId = subId,
            simSlotIndex = slotIndex,
            carrierName = carrier,
            displayName = displayName,
            isDefaultSms = isDefault,
        )

    private class ThreadAssertingRoleContext(
        base: Context,
        private val throwOnRoleQuery: Boolean = false,
    ) : ContextWrapper(base) {
        val mainThreadRoleCalls = AtomicInteger(0)
        val backgroundRoleCalls = AtomicInteger(0)

        override fun getSystemService(name: String): Any? {
            if (name == Context.ROLE_SERVICE) {
                if (Looper.myLooper() == Looper.getMainLooper()) {
                    mainThreadRoleCalls.incrementAndGet()
                } else {
                    backgroundRoleCalls.incrementAndGet()
                }
                if (throwOnRoleQuery) {
                    throw SecurityException("Simulated RoleManager IPC failure")
                }
            }
            return super.getSystemService(name)
        }
    }

    private class ThreadAssertingActiveSimProvider(
        private val sims: List<ActiveSimSlot>,
        private val defaultSubId: Int,
        private val throwOnGetActiveSims: Boolean = false,
        private val throwOnGetDefaultSubId: Boolean = false,
    ) : ActiveSimProvider {
        val mainThreadGetActiveSimsCalls = AtomicInteger(0)
        val backgroundGetActiveSimsCalls = AtomicInteger(0)
        val mainThreadGetDefaultSubIdCalls = AtomicInteger(0)
        val backgroundGetDefaultSubIdCalls = AtomicInteger(0)

        override fun hasReadPhoneStatePermission(): Boolean = true

        override fun getActiveSims(): List<ActiveSimSlot> {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                mainThreadGetActiveSimsCalls.incrementAndGet()
            } else {
                backgroundGetActiveSimsCalls.incrementAndGet()
            }
            if (throwOnGetActiveSims) {
                throw SecurityException("Simulated active SIM IPC failure")
            }
            return sims
        }

        override fun getDefaultSmsSubscriptionId(): Int {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                mainThreadGetDefaultSubIdCalls.incrementAndGet()
            } else {
                backgroundGetDefaultSubIdCalls.incrementAndGet()
            }
            if (throwOnGetDefaultSubId) {
                throw IllegalStateException("Simulated default SMS subId IPC failure")
            }
            return defaultSubId
        }
    }

    private class TestLifecycleOwner : LifecycleOwner {
        private val registry = LifecycleRegistry(this)

        init {
            registry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            registry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        }

        override val lifecycle: Lifecycle
            get() = registry
    }
}
