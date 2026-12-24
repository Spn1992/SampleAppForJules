package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE], qualifiers = "w411dp-h891dp-xxhdpi")
class VaultBackHandlerTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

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
                db =
                    Room
                        .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
                        .allowMainThreadQueries()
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
            .around(setupRule)
            .around(composeRule)

    private fun triggerSystemBack() {
        composeRule.runOnIdle {
            composeRule.activity.onBackPressedDispatcher.onBackPressed()
        }
        composeRule.waitForIdle()
    }

    private fun waitForNodeWithTag(tag: String) {
        composeRule.waitUntil(timeoutMillis = ASYNC_LOAD_TIMEOUT_MILLIS) {
            composeRule
                .onAllNodesWithTag(tag)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
    }

    private fun createUnlockedAuthSession(): VaultAuthSessionManager =
        VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
            unlockVaultWithBiometricSuccess()
            configureVaultPin("1234".toCharArray())
        }

    private fun createRouteDependencies(
        folderName: String,
    ): Triple<VaultTrashStateMachine, DefaultSmsRoleController, FakeVaultBiometricAuthenticator> {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val provider = UiTestTelephonyProvider()
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder(folderName), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, provider, crypto)
        val roleController = DefaultSmsRoleController(context)
        val fakeBiometric = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Succeeded)
        return Triple(stateMachine, roleController, fakeBiometric)
    }

    @Test
    fun systemBackFromVaultSubDestinations_returnsToHubAndKeepsVaultUnlocked() {
        val authSession = createUnlockedAuthSession()
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("vault_sub_back")
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = db.vaultTrashDao(),
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()

        // 1. Private Vault -> Back -> Hub (still unlocked)
        composeRule.onNodeWithTag("manage_vault_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()

        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
        assertEquals(0, parentBackCount.get())

        // 2. Recycle Bin -> Back -> Hub (still unlocked)
        composeRule.onNodeWithTag("review_recycle_bin_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()

        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
        assertEquals(0, parentBackCount.get())

        // 3. Default-SMS Offboarding -> Back -> Hub (still unlocked)
        composeRule.onNodeWithTag("restore_or_backup_before_switching_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("default_sms_offboarding_screen").assertIsDisplayed()

        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
        assertEquals(0, parentBackCount.get())
    }

    @Test
    fun systemBackFromVaultHub_isNotInterceptedAndPopsRouteToLockSession() {
        val authSession = createUnlockedAuthSession()
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("vault_hub_back")
        var showVaultRoute by mutableStateOf(true)

        composeRule.setContent {
            MySmsTheme {
                BackHandler(enabled = showVaultRoute) {
                    showVaultRoute = false
                }
                if (showVaultRoute) {
                    VaultAndRecycleBinStatefulRoute(
                        stateMachine = stateMachine,
                        dao = db.vaultTrashDao(),
                        authSessionManager = authSession,
                        roleController = roleController,
                        biometricAuthenticator = fakeBiometric,
                        onNavigateUpFromHub = { showVaultRoute = false },
                        onLaunchSystemDefaultSmsPicker = { true },
                        onRequestEncryptedSafBackup = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)

        triggerSystemBack()

        assertFalse(showVaultRoute)
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertDoesNotExist()
        assertFalse(authSession.isUnlocked.value)
    }

    @Test
    fun systemBackDuringPrivateVaultMultiSelect_clearsSelectionBeforeReturningToHub() {
        val authSession = createUnlockedAuthSession()
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("vault_multiselect_back")
        val insertedId =
            runBlocking {
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 10L,
                        address = "+15551112222",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_730_000_000_000L,
                        isRead = true,
                        displayTitle = "Dr. Patel",
                        previewSummary = "Private note",
                        createdAtMillis = 1_730_000_000_000L,
                        updatedAtMillis = 1_730_000_000_000L,
                    ),
                )
            }

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = db.vaultTrashDao(),
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("manage_vault_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()

        // Enter multi-select and select the item
        waitForNodeWithTag("private_vault_select_btn")
        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_select_checkbox_$insertedId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("vault_item_$insertedId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // First system Back clears selection mode without leaving Private Vault
        triggerSystemBack()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("vault_select_checkbox_$insertedId", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(authSession.isUnlocked.value)

        // Second system Back returns to Vault Hub while keeping Vault unlocked
        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
    }

    @Test
    fun systemBackDuringRecycleBinMultiSelect_clearsSelectionBeforeReturningToHub() {
        val authSession = createUnlockedAuthSession()
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("recycle_bin_multiselect_back")
        val now = 1_730_000_000_000L
        val insertedId =
            runBlocking {
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 20L,
                        address = "+15553334444",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = now,
                        isRead = true,
                        displayTitle = "Alice Bank",
                        previewSummary = "Wire receipt",
                        trashedAtMillis = now,
                        purgeEligibleAtMillis = now + 30L * 86_400_000L,
                        createdAtMillis = now,
                        updatedAtMillis = now,
                    ),
                )
            }

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = db.vaultTrashDao(),
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_recycle_bin_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()

        // Enter multi-select and select the item
        waitForNodeWithTag("recycle_bin_select_btn")
        composeRule.onNodeWithTag("recycle_bin_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trash_select_checkbox_$insertedId", useUnmergedTree = true).assertIsDisplayed()
        composeRule.onNodeWithTag("trash_item_$insertedId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // First system Back clears selection mode without leaving Recycle Bin
        triggerSystemBack()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("trash_select_checkbox_$insertedId", useUnmergedTree = true).assertDoesNotExist()
        assertTrue(authSession.isUnlocked.value)

        // Second system Back returns to Vault Hub while keeping Vault unlocked
        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
    }

    @Test
    fun systemBackWhenPinSheetOpenInPrivateVault_closesSheetBeforeReturningToHub() {
        val authSession =
            createUnlockedAuthSession().apply {
                lockVaultSession()
            }
        assertFalse(authSession.isUnlocked.value)
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("vault_pin_sheet_back")
        val parentBackCount = AtomicInteger(0)

        composeRule.setContent {
            MySmsTheme {
                BackHandler { parentBackCount.incrementAndGet() }
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = db.vaultTrashDao(),
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("manage_vault_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()

        composeRule.onNodeWithTag("open_vault_pin_sheet_btn").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_pin_sheet").assertIsDisplayed()

        // First system Back closes the PIN sheet without leaving Private Vault
        triggerSystemBack()
        composeRule.onNodeWithTag("vault_pin_sheet").assertDoesNotExist()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()
        assertEquals(0, parentBackCount.get())

        // Second system Back returns to Vault Hub without popping the route
        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertEquals(0, parentBackCount.get())
    }

    @Test
    fun systemBackInPrivateVault_clearsSelectionThenSearchQueryBeforeReturningToHub() {
        val authSession = createUnlockedAuthSession()
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("vault_search_back")
        val insertedId =
            runBlocking {
                db.vaultTrashDao().insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 30L,
                        address = "+15554445555",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_730_000_000_000L,
                        isRead = true,
                        displayTitle = "Dr. Patel",
                        previewSummary = "Private lab results",
                        createdAtMillis = 1_730_000_000_000L,
                        updatedAtMillis = 1_730_000_000_000L,
                    ),
                )
            }

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = db.vaultTrashDao(),
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("manage_vault_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()

        // Activate search query and multi-selection
        waitForNodeWithTag("private_vault_search_input")
        composeRule.onNodeWithTag("private_vault_search_input").performTextInput("Patel")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("private_vault_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("vault_item_$insertedId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Back #1: clears multi-selection while keeping active search query
        triggerSystemBack()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_search_input").assertTextContains("Patel")

        // Back #2: clears active search query while staying on Private Vault
        triggerSystemBack()
        composeRule.onNodeWithTag("private_vault_management_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("private_vault_search_input").assertTextContains("")
        assertTrue(authSession.isUnlocked.value)

        // Back #3: returns to Vault Hub
        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
    }

    private fun insertTrashedMessage(
        threadId: Long,
        address: String,
        displayTitle: String,
        previewSummary: String,
    ): Long {
        val now = 1_730_000_000_000L
        return runBlocking {
            db.vaultTrashDao().insertMessageMeta(
                MessageMetaEntity(
                    threadId = threadId,
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.PROVIDER_BACKED,
                    timestampMillis = now,
                    isRead = true,
                    displayTitle = displayTitle,
                    previewSummary = previewSummary,
                    trashedAtMillis = now,
                    purgeEligibleAtMillis = now + 30L * 86_400_000L,
                    createdAtMillis = now,
                    updatedAtMillis = now,
                ),
            )
        }
    }

    @Test
    fun systemBackInRecycleBin_clearsSelectionThenSearchQueryThenFilterBeforeReturningToHub() {
        val authSession = createUnlockedAuthSession()
        val (stateMachine, roleController, fakeBiometric) = createRouteDependencies("recycle_bin_search_filter_back")
        val insertedId =
            insertTrashedMessage(
                threadId = 40L,
                address = "+15556667777",
                displayTitle = "Alice Bank",
                previewSummary = "Wire receipt",
            )

        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = stateMachine,
                    dao = db.vaultTrashDao(),
                    authSessionManager = authSession,
                    roleController = roleController,
                    biometricAuthenticator = fakeBiometric,
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag("review_recycle_bin_button").performScrollTo().performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()

        // Activate SMS filter, search query, and multi-selection
        waitForNodeWithTag("recycle_bin_filter_sms")
        composeRule.onNodeWithTag("recycle_bin_filter_sms").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_filter_sms").assertIsSelected()
        composeRule.onNodeWithTag("recycle_bin_search_input").performTextInput("Alice")
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("recycle_bin_select_btn").performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag("trash_item_$insertedId").assertIsDisplayed().performClick()
        composeRule.waitForIdle()

        // Back #1: clears multi-selection first
        triggerSystemBack()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_select_btn").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_search_input").assertTextContains("Alice")
        composeRule.onNodeWithTag("recycle_bin_filter_sms").assertIsSelected()

        // Back #2: clears search query while preserving active SMS filter
        triggerSystemBack()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_search_input").assertTextContains("")
        composeRule.onNodeWithTag("recycle_bin_filter_sms").assertIsSelected()

        // Back #3: clears active filter back to ALL
        triggerSystemBack()
        composeRule.onNodeWithTag("recycle_bin_review_screen").assertIsDisplayed()
        composeRule.onNodeWithTag("recycle_bin_filter_all").assertIsSelected()

        // Back #4: returns to Vault Hub
        triggerSystemBack()
        composeRule.onNodeWithTag("vault_recycle_bin_screen").assertIsDisplayed()
        assertTrue(authSession.isUnlocked.value)
    }

    private companion object {
        const val ASYNC_LOAD_TIMEOUT_MILLIS = 5_000L
    }
}
