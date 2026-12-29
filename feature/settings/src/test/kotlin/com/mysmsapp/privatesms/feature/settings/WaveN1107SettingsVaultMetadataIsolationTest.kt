package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.PromoOptOutStore
import com.mysmsapp.privatesms.core.database.ScopedMoveRuleEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxSortingState
import com.mysmsapp.privatesms.core.model.InstallSourceClassification
import com.mysmsapp.privatesms.core.model.OemSkin
import com.mysmsapp.privatesms.core.model.PromoOptOutMode
import com.mysmsapp.privatesms.core.model.PromoOptOutRecord
import com.mysmsapp.privatesms.core.model.RuleScope
import com.mysmsapp.privatesms.core.model.ScopedMoveRule
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.security.VaultSessionMode
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import com.mysmsapp.privatesms.core.telephony.InstallSourceDetector
import com.mysmsapp.privatesms.core.telephony.SmsRoleController
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreferencesStore
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModePreset
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyDeliveryOutcome
import com.mysmsapp.privatesms.core.telephony.autoreply.AwayModeReplyLogEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1107SettingsVaultMetadataIsolationTest {
    @Test
    fun lockedAndDecoyModes_hideVaultedSendersFromBothSources_whileKeepingPublicVisible() =
        runBlocking {
            withSeededFixture { fixture ->
                assertEquals(VaultSessionMode.LOCKED, fixture.vaultAuth.vaultSessionMode.value)
                assertOnlyPublicVisible(fixture.viewModel.uiState.value)

                val decoyMode = fixture.vaultAuth.unlockVaultWithPinForMode(DECOY_PIN.toCharArray())
                assertEquals(VaultSessionMode.UNLOCKED_DECOY, decoyMode)
                assertFalse(fixture.vaultAuth.isUnlocked.value)
                drainMainLooper()
                assertOnlyPublicVisible(fixture.viewModel.uiState.value)
            }
        }

    @Test
    fun realUnlockRevealsVaultedSenders_andRelockOrDecoyImmediatelyClearsThem() =
        runBlocking {
            withSeededFixture { fixture ->
                assertOnlyPublicVisible(fixture.viewModel.uiState.value)

                val realMode = fixture.vaultAuth.unlockVaultWithPinForMode(REAL_PIN.toCharArray())
                assertEquals(VaultSessionMode.UNLOCKED_REAL, realMode)
                assertTrue(fixture.vaultAuth.isUnlocked.value)
                drainMainLooper()
                assertAllThreeSendersVisible(fixture.viewModel.uiState.value)

                fixture.vaultAuth.lockVaultSession()
                drainMainLooper()
                assertOnlyPublicVisible(fixture.viewModel.uiState.value)

                assertEquals(
                    VaultSessionMode.UNLOCKED_REAL,
                    fixture.vaultAuth.unlockVaultWithPinForMode(REAL_PIN.toCharArray()),
                )
                drainMainLooper()
                assertAllThreeSendersVisible(fixture.viewModel.uiState.value)

                assertEquals(
                    VaultSessionMode.UNLOCKED_DECOY,
                    fixture.vaultAuth.unlockVaultWithPinForMode(DECOY_PIN.toCharArray()),
                )
                drainMainLooper()
                assertOnlyPublicVisible(fixture.viewModel.uiState.value)
            }
        }

    @Test
    fun lockedMode_blocksVaultedMutations_andAllowsPublicMutations() =
        runBlocking {
            withSeededFixture { fixture ->
                assertEquals(VaultSessionMode.LOCKED, fixture.vaultAuth.vaultSessionMode.value)
                exerciseVaultedMutationsAreBlocked(fixture)
                exercisePublicMutationsSucceed(fixture)
            }
        }

    @Test
    fun decoyMode_blocksVaultedMutations_andPreservesVaultedReplyLogOnClear() =
        runBlocking {
            withSeededFixture { fixture ->
                val decoyMode = fixture.vaultAuth.unlockVaultWithPinForMode(DECOY_PIN.toCharArray())
                assertEquals(VaultSessionMode.UNLOCKED_DECOY, decoyMode)
                assertFalse(fixture.vaultAuth.isUnlocked.value)
                exerciseVaultedMutationsAreBlocked(fixture)
                exercisePublicMutationsSucceed(fixture)
            }
        }

    @Test
    fun failClosed_whenPreRegisteredContactsJsonIsCorruptedWhileLocked() =
        runBlocking {
            withSeededFixture { fixture ->
                fixture.db.appMetadataDao().upsertValue(
                    key = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    value = "{corrupted-json",
                    nowMillis = 9_999L,
                )
                awaitUntil {
                    val s = fixture.viewModel.uiState.value
                    s.promoOptOutRecords.isEmpty() &&
                        s.savedMoveRules.isEmpty() &&
                        s.awayModeReplyLog.isEmpty() &&
                        s.awayModeSettings.doNotReplyExclusions.isEmpty()
                }

                val state = fixture.viewModel.uiState.value
                assertTrue(state.promoOptOutRecords.isEmpty())
                assertTrue(state.savedMoveRules.isEmpty())
                assertTrue(state.awayModeReplyLog.isEmpty())
                assertTrue(state.awayModeSettings.doNotReplyExclusions.isEmpty())

                fixture.viewModel.clearPromoOptOut(PUBLIC_SENDER)
                fixture.viewModel.onDeleteMoveRule(RULE_PUBLIC_ID)
                fixture.viewModel.onUpdateMoveRule(RULE_PUBLIC_ID, SmsCategory.PROMOTIONS, RuleScope.ALL_NON_OTP)
                fixture.viewModel.onRemoveAwayModeDoNotReplyExclusion(PUBLIC_SENDER)
                fixture.viewModel.onClearAwayModeReplyLog()

                assertNotNull(fixture.promoOptOutStore.getOptOut(PUBLIC_SENDER))
                assertNotNull(fixture.db.scopedMoveRuleDao().getRuleById(RULE_PUBLIC_ID))
                assertEquals(
                    SmsCategory.TRANSACTIONS.name,
                    fixture.db
                        .scopedMoveRuleDao()
                        .getRuleById(RULE_PUBLIC_ID)
                        ?.targetCategory,
                )
                assertTrue(PUBLIC_SENDER in fixture.awayModeStore.loadSettings().doNotReplyExclusions)
                assertEquals(3, fixture.awayModeStore.loadReplyLog().size)
            }
        }

    @Test
    fun failClosed_whenVaultMembershipResolverIsUnavailableWhileLocked() =
        runBlocking {
            withSeededFixture(provideResolver = false) { fixture ->
                val state = fixture.viewModel.uiState.value
                assertTrue(state.promoOptOutRecords.isEmpty())
                assertTrue(state.savedMoveRules.isEmpty())
                assertTrue(state.awayModeReplyLog.isEmpty())
                assertTrue(state.awayModeSettings.doNotReplyExclusions.isEmpty())

                fixture.viewModel.clearPromoOptOut(VAULTED_PREREG_SENDER)
                fixture.viewModel.clearPromoOptOut(PUBLIC_SENDER)
                fixture.viewModel.onDeleteMoveRule(RULE_VAULTED_PREREG_ID)
                fixture.viewModel.onDeleteMoveRule(RULE_PUBLIC_ID)
                fixture.viewModel.onRemoveAwayModeDoNotReplyExclusion(PUBLIC_SENDER)
                fixture.viewModel.onClearAwayModeReplyLog()

                assertNotNull(fixture.promoOptOutStore.getOptOut(VAULTED_PREREG_SENDER))
                assertNotNull(fixture.promoOptOutStore.getOptOut(PUBLIC_SENDER))
                assertNotNull(fixture.db.scopedMoveRuleDao().getRuleById(RULE_VAULTED_PREREG_ID))
                assertNotNull(fixture.db.scopedMoveRuleDao().getRuleById(RULE_PUBLIC_ID))
                assertEquals(3, fixture.awayModeStore.loadReplyLog().size)
            }
        }

    private suspend fun exerciseVaultedMutationsAreBlocked(fixture: SeededVaultSettingsFixture) {
        fixture.viewModel.clearPromoOptOut(VAULTED_PREREG_SENDER)
        fixture.viewModel.clearPromoOptOut(VAULTED_THREAD_SENDER)
        assertNotNull(fixture.promoOptOutStore.getOptOut(VAULTED_PREREG_SENDER))
        assertNotNull(fixture.promoOptOutStore.getOptOut(VAULTED_THREAD_SENDER))

        fixture.viewModel.restorePromoOptOut(
            PromoOptOutRecord(
                normalizedSenderKey = VAULTED_PREREG_SENDER,
                rawSender = VAULTED_PREREG_SENDER,
                mode = PromoOptOutMode.STOP_SMS_SENT,
                optedOutAtEpochMillis = 99_000L,
            ),
        )
        assertEquals(
            PromoOptOutMode.LOCAL_PROMO_MUTE,
            fixture.promoOptOutStore.getOptOut(VAULTED_PREREG_SENDER)?.mode,
        )

        fixture.viewModel.onDeleteMoveRule(RULE_VAULTED_PREREG_ID)
        fixture.viewModel.onDeleteMoveRule(RULE_VAULTED_THREAD_ID)
        assertNotNull(fixture.db.scopedMoveRuleDao().getRuleById(RULE_VAULTED_PREREG_ID))
        assertNotNull(fixture.db.scopedMoveRuleDao().getRuleById(RULE_VAULTED_THREAD_ID))

        fixture.viewModel.onUpdateMoveRule(RULE_VAULTED_PREREG_ID, SmsCategory.PROMOTIONS, RuleScope.ALL_NON_OTP)
        assertEquals(
            SmsCategory.PERSONAL.name,
            fixture.db
                .scopedMoveRuleDao()
                .getRuleById(RULE_VAULTED_PREREG_ID)
                ?.targetCategory,
        )

        fixture.viewModel.onRemoveAwayModeDoNotReplyExclusion(VAULTED_PREREG_SENDER)
        fixture.viewModel.onRemoveAwayModeDoNotReplyExclusion(VAULTED_THREAD_SENDER)
        val exclusions = fixture.awayModeStore.loadSettings().doNotReplyExclusions
        assertTrue(VAULTED_PREREG_SENDER in exclusions)
        assertTrue(VAULTED_THREAD_SENDER in exclusions)
    }

    private suspend fun exercisePublicMutationsSucceed(fixture: SeededVaultSettingsFixture) {
        fixture.viewModel.clearPromoOptOut(PUBLIC_SENDER)
        assertNull(fixture.promoOptOutStore.getOptOut(PUBLIC_SENDER))

        fixture.viewModel.restorePromoOptOut(
            PromoOptOutRecord(
                normalizedSenderKey = PUBLIC_SENDER,
                rawSender = PUBLIC_SENDER,
                mode = PromoOptOutMode.STOP_SMS_SENT,
                optedOutAtEpochMillis = 55_000L,
            ),
        )
        assertEquals(PromoOptOutMode.STOP_SMS_SENT, fixture.promoOptOutStore.getOptOut(PUBLIC_SENDER)?.mode)

        fixture.viewModel.onUpdateMoveRule(RULE_PUBLIC_ID, SmsCategory.PROMOTIONS, RuleScope.ALL_NON_OTP)
        assertEquals(
            SmsCategory.PROMOTIONS.name,
            fixture.db
                .scopedMoveRuleDao()
                .getRuleById(RULE_PUBLIC_ID)
                ?.targetCategory,
        )

        fixture.viewModel.onDeleteMoveRule(RULE_PUBLIC_ID)
        assertNull(fixture.db.scopedMoveRuleDao().getRuleById(RULE_PUBLIC_ID))

        fixture.viewModel.onRemoveAwayModeDoNotReplyExclusion(PUBLIC_SENDER)
        assertFalse(PUBLIC_SENDER in fixture.awayModeStore.loadSettings().doNotReplyExclusions)

        fixture.viewModel.onClearAwayModeReplyLog()
        val remainingLogSenders =
            fixture.awayModeStore
                .loadReplyLog()
                .map { it.normalizedSender }
                .toSet()
        assertEquals(setOf(VAULTED_PREREG_SENDER, VAULTED_THREAD_SENDER), remainingLogSenders)
        assertTrue(
            fixture.viewModel.uiState.value.awayModeReplyLog
                .isEmpty(),
        )
    }

    private fun assertOnlyPublicVisible(state: SettingsUiState) {
        assertEquals(listOf(PUBLIC_SENDER), state.promoOptOutRecords.map { it.rawSender })
        assertEquals(listOf(PUBLIC_SENDER), state.savedMoveRules.map { it.sender })
        assertEquals(listOf(PUBLIC_SENDER), state.awayModeReplyLog.map { it.normalizedSender })
        assertEquals(listOf(PUBLIC_SENDER), state.awayModeSettings.doNotReplyExclusions)
    }

    private fun assertAllThreeSendersVisible(state: SettingsUiState) {
        val expected = setOf(PUBLIC_SENDER, VAULTED_PREREG_SENDER, VAULTED_THREAD_SENDER)
        assertEquals(expected, state.promoOptOutRecords.map { it.rawSender }.toSet())
        assertEquals(expected, state.savedMoveRules.map { it.sender }.toSet())
        assertEquals(expected, state.awayModeReplyLog.map { it.normalizedSender }.toSet())
        assertEquals(expected, state.awayModeSettings.doNotReplyExclusions.toSet())
    }

    private suspend fun withSeededFixture(
        provideResolver: Boolean = true,
        block: suspend (SeededVaultSettingsFixture) -> Unit,
    ) {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = PrivateSmsDatabase.buildInMemoryForTest(context)
        try {
            val fixture = createSeededFixture(context = context, db = db, provideResolver = provideResolver)
            drainMainLooper()
            block(fixture)
        } finally {
            db.close()
        }
    }

    private fun drainMainLooper() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    private suspend fun awaitUntil(predicate: () -> Boolean) {
        repeat(40) {
            drainMainLooper()
            if (predicate()) return
            delay(25L)
        }
        drainMainLooper()
    }

    private companion object {
        const val REAL_PIN = "123456"
        const val DECOY_PIN = "654321"
        const val VAULTED_PREREG_SENDER = "+15550199999"
        const val VAULTED_THREAD_SENDER = "+15550188888"
        const val PUBLIC_SENDER = "+15550100001"
        const val RULE_VAULTED_PREREG_ID = "rule-vaulted-prereg"
        const val RULE_VAULTED_THREAD_ID = "rule-vaulted-thread"
        const val RULE_PUBLIC_ID = "rule-public"
    }
}

private data class SeededVaultSettingsFixture(
    val db: PrivateSmsDatabase,
    val vaultAuth: VaultAuthSessionManager,
    val promoOptOutStore: PromoOptOutStore,
    val awayModeStore: AwayModePreferencesStore,
    val viewModel: SettingsViewModel,
)

private suspend fun createSeededFixture(
    context: Context,
    db: PrivateSmsDatabase,
    provideResolver: Boolean,
): SeededVaultSettingsFixture {
    val vaultAuth = VaultAuthSessionManager(pbkdf2Iterations = 10_000)
    vaultAuth.unlockVaultWithBiometricSuccess()
    vaultAuth.configureVaultPin("123456".toCharArray())
    vaultAuth.configureDecoyVaultPin("654321".toCharArray())
    vaultAuth.lockVaultSession()

    val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
    val promoOptOutStore = PromoOptOutStore(db.appMetadataDao())
    val awayModeStore = AwayModePreferencesStore(appMetadataDao = db.appMetadataDao(), isUserUnlocked = { true })
    seedSenderMetadataRecords(
        db = db,
        preRegisteredStore = preRegisteredStore,
        promoOptOutStore = promoOptOutStore,
        awayModeStore = awayModeStore,
    )

    val resolver =
        if (provideResolver) {
            VaultMembershipResolver(db.vaultTrashDao(), preRegisteredStore)
        } else {
            null
        }
    val viewModel =
        SettingsViewModel(
            context = context,
            installSourceDetector = WaveN1107FakeInstallSourceDetector(),
            smsRoleController = WaveN1107FakeSmsRoleController(context.packageName),
            backgroundInboxSorter = WaveN1107FakeBackgroundInboxSorter(),
            scopedMoveRuleDao = db.scopedMoveRuleDao(),
            vaultAuthSessionManager = vaultAuth,
            awayModePreferencesStore = awayModeStore,
            promoOptOutStore = promoOptOutStore,
            vaultMembershipResolver = resolver,
            vaultTrashDao = if (provideResolver) db.vaultTrashDao() else null,
            ioDispatcher = Dispatchers.Unconfined,
        )
    return SeededVaultSettingsFixture(
        db = db,
        vaultAuth = vaultAuth,
        promoOptOutStore = promoOptOutStore,
        awayModeStore = awayModeStore,
        viewModel = viewModel,
    )
}

private suspend fun seedSenderMetadataRecords(
    db: PrivateSmsDatabase,
    preRegisteredStore: VaultPreRegisteredContactsStore,
    promoOptOutStore: PromoOptOutStore,
    awayModeStore: AwayModePreferencesStore,
) {
    preRegisteredStore.registerContact(rawAddress = "+15550199999", displayName = "Vaulted PreReg", nowMillis = 1_000L)
    db.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(
            threadId = 42L,
            normalizedAddressKey = "+15550188888",
            lockedAtMillis = 1_000L,
        ),
    )
    promoOptOutStore.recordOptOut("+15550199999", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 3_000L)
    promoOptOutStore.recordOptOut("+15550188888", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 2_000L)
    promoOptOutStore.recordOptOut("+15550100001", PromoOptOutMode.LOCAL_PROMO_MUTE, nowMillis = 1_000L)
    db.scopedMoveRuleDao().upsertRules(
        listOf(
            seedMoveRule("rule-vaulted-prereg", "+15550199999", SmsCategory.PERSONAL),
            seedMoveRule("rule-vaulted-thread", "+15550188888", SmsCategory.PERSONAL),
            seedMoveRule("rule-public", "+15550100001", SmsCategory.TRANSACTIONS),
        ),
    )
    listOf("+15550199999", "+15550188888", "+15550100001").forEachIndexed { idx, sender ->
        awayModeStore.addDoNotReplyExclusion(sender, nowMillis = 1_000L + idx)
        awayModeStore.appendReplyLogEntry(
            AwayModeReplyLogEntry(
                normalizedSender = sender,
                sentAtEpochMillis = 2_000L + idx,
                preset = AwayModePreset.DRIVING,
                outcome = AwayModeReplyDeliveryOutcome.SENT,
            ),
        )
    }
}

private fun seedMoveRule(
    ruleId: String,
    sender: String,
    category: SmsCategory,
): ScopedMoveRuleEntity =
    ScopedMoveRuleEntity.fromModel(
        ScopedMoveRule(
            ruleId = ruleId,
            normalizedSender = sender,
            displaySender = sender,
            scope = RuleScope.SIMILAR_MESSAGES,
            targetCategory = category,
            customFolderName = null,
            normalizedTemplateHash = "hash-$ruleId",
            intentLabels = emptySet(),
            createdAtEpochMs = 1_000L,
            updatedAtEpochMs = 1_000L,
        ),
    )

private class WaveN1107FakeInstallSourceDetector : InstallSourceDetector {
    override fun classifyInstallSource(): InstallSourceClassification = InstallSourceClassification.fromApi33InstallSource(34, 2)

    override fun detectOemSkin(): OemSkin = OemSkin.PIXEL
}

private class WaveN1107FakeSmsRoleController(
    override val packageName: String,
) : SmsRoleController {
    override val sdkInt: Int = 34

    override fun isSmsRoleAvailable(): Boolean = true

    override fun isSmsRoleHeld(): Boolean = true

    override fun isNotificationsPermissionGranted(): Boolean = true

    override fun createRequestSmsRoleIntent(): Intent = Intent()

    override fun createAppInfoSettingsIntent(): Intent = Intent()
}

private class WaveN1107FakeBackgroundInboxSorter : BackgroundInboxSorter {
    override val sortingState: StateFlow<InboxSortingState> =
        MutableStateFlow(InboxSortingState.UpToDate(0))

    override fun syncAuthorizationState() = Unit

    override fun startInitialSortIfAuthorized() = Unit
}
