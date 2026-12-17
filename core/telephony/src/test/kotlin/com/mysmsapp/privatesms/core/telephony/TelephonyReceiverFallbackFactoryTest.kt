package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.notifications.isWholeAppLocked
import com.mysmsapp.privatesms.core.security.InMemoryVaultPinStore
import com.mysmsapp.privatesms.core.security.VaultPinRecord
import com.mysmsapp.privatesms.core.telephony.manifest.TelephonyCustodyDependencyResolver
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class TelephonyReceiverFallbackFactoryTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
    }

    @Test
    fun `FailClosedVaultPinStore always reports appLockEnabled and ignores mutations`() {
        assertTrue(FailClosedVaultPinStore.read().appLockEnabled)
        FailClosedVaultPinStore.write(VaultPinRecord(appLockEnabled = false))
        assertTrue(FailClosedVaultPinStore.read().appLockEnabled)
        FailClosedVaultPinStore.clear()
        assertTrue(FailClosedVaultPinStore.read().appLockEnabled)
    }

    @Test
    fun `createVaultAuthSessionManager falls back to fail-closed store when keystore initialization throws`() =
        runTest {
            val session =
                TelephonyReceiverFallbackFactory.createVaultAuthSessionManager(
                    context = context,
                    pinStoreFactory = { error("Simulated AndroidKeyStore unavailable") },
                )
            session.awaitHydration()
            assertTrue(session.isWholeAppLocked())
        }

    @Test
    fun `createVaultAuthSessionManager uses provided pin store when available`() =
        runTest {
            val unlockedStore =
                InMemoryVaultPinStore().apply {
                    write(VaultPinRecord(appLockEnabled = false))
                }
            val session =
                TelephonyReceiverFallbackFactory.createVaultAuthSessionManager(
                    context = context,
                    pinStoreFactory = { unlockedStore },
                )
            session.awaitHydration()
            assertFalse(session.isWholeAppLocked())
        }

    @Test
    fun `create wires complete fallback bundle and TelephonyCustodyDependencyResolver resolves non-Hilt context`() =
        runTest {
            val bundle =
                TelephonyReceiverFallbackFactory.create(
                    context = context,
                    pinStoreFactory = { error("Simulated AndroidKeyStore unavailable") },
                )
            assertNotNull(bundle.onboardingStateStore)
            assertNotNull(bundle.smsRoleController)
            assertNotNull(bundle.accessGuard)
            assertNotNull(bundle.backgroundInboxSorter)
            assertNotNull(bundle.notificationDispatcher)
            assertNotNull(bundle.smsTransportGateway)
            bundle.vaultAuthSessionManager.awaitHydration()
            assertTrue(bundle.vaultAuthSessionManager.isWholeAppLocked())

            val resolved = TelephonyCustodyDependencyResolver.resolve(context)
            assertNotNull(resolved.accessGuard)
            assertNotNull(resolved.inboundSmsHandler)
            assertNotNull(resolved.inboundMmsHandler)
            assertNotNull(resolved.outboundSmsHandler)
            assertNull(resolved.mmsTransportCoordinator)
        }
}
