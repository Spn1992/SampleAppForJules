package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.pm.ActivityInfo
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertContentDescriptionContains
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.fragment.app.FragmentActivity
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.designsystem.component.PinIntrusionAuditTestTags
import com.mysmsapp.privatesms.core.designsystem.theme.MySmsTheme
import com.mysmsapp.privatesms.core.security.EphemeralAesGcmKeyWrapper
import com.mysmsapp.privatesms.core.security.FinanceAuthSessionManager
import com.mysmsapp.privatesms.core.security.InMemoryFinancePinStore
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.TinkStreamingAttachmentCrypto
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultBiometricAuthResult
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.DefaultSmsRoleController
import com.mysmsapp.privatesms.core.telephony.VaultTrashStateMachine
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xxhdpi")
class VaultIntrusionAuditRouteUiTest {
    private val tempFolder = TemporaryFolder()
    private lateinit var db: PrivateSmsDatabase

    private val registerActivityRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val activityInfo =
                    ActivityInfo().apply {
                        name = FragmentActivity::class.java.name
                        packageName = context.packageName
                    }
                Shadows.shadowOf(context.packageManager).addOrUpdateActivity(activityInfo)
            }
        }

    private val databaseRule =
        object : ExternalResource() {
            override fun before() {
                val context = ApplicationProvider.getApplicationContext<Context>()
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

    val composeRule = createAndroidComposeRule<FragmentActivity>()

    @get:Rule
    val ruleChain: RuleChain =
        RuleChain
            .outerRule(tempFolder)
            .around(registerActivityRule)
            .around(databaseRule)
            .around(composeRule)

    @Test
    fun vaultRoute_hidesWhenLocked_showsOnRealUnlock_andPersistsDismiss() {
        val fixture = createFixtureWithFailedVaultAttempts()
        renderRoute(fixture)

        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertDoesNotExist()

        assertTrue(fixture.authSession.unlockVaultWithPin("1234".toCharArray()))
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.LiveRegion))
        composeRule
            .onNodeWithText("Failed PIN attempts detected", substring = true)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Assertive))
        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD)
            .performScrollTo()
            .assertIsDisplayed()
        composeRule
            .onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}0")
            .assertContentDescriptionContains("App Lock", substring = true)
        composeRule
            .onNodeWithTag("${PinIntrusionAuditTestTags.DEFAULT_HISTORY_ITEM_PREFIX}1")
            .assertContentDescriptionContains("Private Vault", substring = true)

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_DISMISS_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()

        assertEquals(0, fixture.authSession.unacknowledgedFailedAttempts.value)
        assertEquals(2, fixture.authSession.intrusionAuditEntries.value.size)
        assertEquals(0, fixture.pinStore.read().unacknowledgedFailedAttempts)
        assertEquals(
            2,
            fixture.pinStore
                .read()
                .intrusionAuditEntries.size,
        )
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertIsDisplayed()
    }

    @Test
    fun vaultRoute_clearHistoryConfirmDialog_clearsPersistedAuditLog() {
        val fixture = createFixtureWithFailedVaultAttempts()
        assertTrue(fixture.authSession.unlockVaultWithPin("1234".toCharArray()))
        renderRoute(fixture)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CANCEL_BUTTON).performClick()
        composeRule.waitForIdle()
        assertEquals(2, fixture.authSession.intrusionAuditEntries.value.size)

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertEquals(0, fixture.authSession.unacknowledgedFailedAttempts.value)
        assertTrue(
            fixture.authSession.intrusionAuditEntries.value
                .isEmpty(),
        )
        assertEquals(0, fixture.pinStore.read().unacknowledgedFailedAttempts)
        assertTrue(
            fixture.pinStore
                .read()
                .intrusionAuditEntries
                .isEmpty(),
        )
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertDoesNotExist()
    }

    @Test
    fun vaultRoute_decoyUnlock_hidesRealIntrusionUiAndPreservesPersistedRecords() {
        val fixture = createFixtureWithFailedVaultAttempts()
        renderRoute(fixture)

        val mode = fixture.authSession.unlockVaultWithPinForMode("9999".toCharArray())
        assertEquals(VaultSessionMode.UNLOCKED_DECOY, mode)
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_ALERT_BANNER).assertDoesNotExist()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CARD).assertDoesNotExist()
        assertEquals(2, fixture.authSession.unacknowledgedFailedAttempts.value)
        assertEquals(2, fixture.authSession.intrusionAuditEntries.value.size)
    }

    @Test
    fun vaultRoute_realUnlockAndClear_doesNotRevealOrMutateFinanceIntrusionRecords() {
        val fixture = createFixtureWithFailedVaultAttempts()
        val financeStore = InMemoryFinancePinStore()
        val financeAuth =
            FinanceAuthSessionManager(
                pinStore = financeStore,
                clockMillis = { 1_700_000_020_000L },
                pbkdf2Iterations = 10_000,
            ).apply {
                configureFinancePin("2468".toCharArray())
                setFinanceLockEnabled(enabled = true, unlockCurrentSession = false)
                assertFalse(unlockWithPin("0000".toCharArray()))
            }

        assertTrue(fixture.authSession.unlockVaultWithPin("1234".toCharArray()))
        renderRoute(fixture)

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
                .fetchSemanticsNodes()
                .isNotEmpty()
        }
        composeRule.waitForIdle()

        composeRule
            .onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_BUTTON)
            .performScrollTo()
            .performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithTag(PinIntrusionAuditTestTags.DEFAULT_HISTORY_CLEAR_CONFIRM_BUTTON).performClick()
        composeRule.waitForIdle()

        assertTrue(
            fixture.authSession.intrusionAuditEntries.value
                .isEmpty(),
        )
        assertEquals(1, financeAuth.unacknowledgedFailedAttempts.value)
        assertEquals(1, financeAuth.intrusionAuditEntries.value.size)
        assertEquals(1, financeStore.read().intrusionAuditEntries.size)
    }

    private fun renderRoute(fixture: RouteFixture) {
        composeRule.setContent {
            MySmsTheme {
                VaultAndRecycleBinStatefulRoute(
                    stateMachine = fixture.stateMachine,
                    dao = fixture.dao,
                    authSessionManager = fixture.authSession,
                    roleController = DefaultSmsRoleController(fixture.context),
                    biometricAuthenticator = FakeVaultBiometricAuthenticator(nextResult = VaultBiometricAuthResult.Cancelled),
                    onNavigateUpFromHub = {},
                    onLaunchSystemDefaultSmsPicker = { true },
                    onRequestEncryptedSafBackup = {},
                )
            }
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule
                .onAllNodesWithTag("private_vault_card")
                .fetchSemanticsNodes()
                .isNotEmpty() &&
                composeRule
                    .onAllNodesWithTag("private_vault_loading_badge")
                    .fetchSemanticsNodes()
                    .isEmpty()
        }
        composeRule.waitForIdle()
    }

    private fun createFixtureWithFailedVaultAttempts(): RouteFixture {
        var now = 1_700_000_001_000L
        val context = ApplicationProvider.getApplicationContext<Context>()
        val pinStore = InMemoryVaultPinStore()
        val authSession =
            VaultAuthSessionManager(
                pinStore = pinStore,
                clockMillis = { now },
                pbkdf2Iterations = 10_000,
            ).apply {
                unlockVaultWithBiometricSuccess()
                configureVaultPin("1234".toCharArray())
                configureDecoyVaultPin("9999".toCharArray())
                lockVaultSession()
                assertFalse(unlockVaultWithPin("0000".toCharArray()))
                now += 60_000L
                assertFalse(unlockAppWithPin("0001".toCharArray()))
                now += 60_000L
            }
        val dao = db.vaultTrashDao()
        val crypto = TinkStreamingAttachmentCrypto(tempFolder.newFolder("vault_intrusion_route"), EphemeralAesGcmKeyWrapper())
        val stateMachine = VaultTrashStateMachine(dao, UiTestTelephonyProvider(), crypto)
        return RouteFixture(
            context = context,
            dao = dao,
            stateMachine = stateMachine,
            pinStore = pinStore,
            authSession = authSession,
        )
    }

    private class RouteFixture(
        val context: Context,
        val dao: com.mysmsapp.privatesms.core.database.VaultTrashDao,
        val stateMachine: VaultTrashStateMachine,
        val pinStore: InMemoryVaultPinStore,
        val authSession: VaultAuthSessionManager,
    )
}
