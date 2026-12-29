package com.mysmsapp.privatesms

import android.content.Context
import android.content.pm.ActivityInfo
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.security.VaultAuthSessionManager
import com.mysmsapp.privatesms.core.telephony.BackgroundInboxSorter
import dagger.Lazy
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TestWatcher
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.lang.reflect.ParameterizedType
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class WaveN1044VaultExitWiringTest {
    @get:Rule(order = 0)
    val registerActivityRule =
        object : TestWatcher() {
            override fun starting(description: Description) {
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
    val composeRule = createComposeRule()

    @Test
    fun `MainActivity injects VaultPreRegisteredContactsStore lazily`() {
        val field = MainActivity::class.java.getDeclaredField("vaultPreRegisteredContactsStore")
        assertTrue(
            "vaultPreRegisteredContactsStore must be Hilt @Inject-annotated",
            field.isAnnotationPresent(Inject::class.java),
        )
        assertEquals(Lazy::class.java, field.type)
        val genericType = field.genericType as ParameterizedType
        assertEquals(VaultPreRegisteredContactsStore::class.java, genericType.actualTypeArguments.single())
    }

    @Test
    fun `MainActivity VaultRouteLifecycleEffect preserves trashed and pre-registered contacts on Vault exit`() {
        val db = buildInMemoryDb()
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, IO_THREAD_NAME) }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        val cleanupScope = CoroutineScope(SupervisorJob() + ioDispatcher)

        try {
            val preRegisteredStore = VaultPreRegisteredContactsStore(db.appMetadataDao())
            runBlocking { seedVaultExitFixture(db, preRegisteredStore) }

            val tracker = VaultExitCallTracker()
            val activity = createWiredMainActivity(db, preRegisteredStore, tracker)
            val authSessionManager =
                VaultAuthSessionManager(pbkdf2Iterations = 10_000).apply {
                    unlockVaultWithBiometricSuccess()
                }
            var showVaultRoute by mutableStateOf(true)

            composeRule.setContent {
                if (showVaultRoute) {
                    activity.VaultRouteLifecycleEffect(
                        authSessionManager = authSessionManager,
                        cleanupScope = cleanupScope,
                        cleanupDispatcher = ioDispatcher,
                    )
                }
            }
            composeRule.waitForIdle()

            // Entering Vault route locks session and keeps Lazy dependencies unresolved.
            assertTrue(activity.isVaultRouteActive)
            assertFalse(authSessionManager.isUnlocked.value)
            assertEquals(0, tracker.dbGetCount.get())
            assertEquals(0, tracker.storeGetCount.get())

            // Simulate user unlocking Vault, then leaving the Vault route.
            authSessionManager.unlockVaultWithBiometricSuccess()
            assertTrue(authSessionManager.isUnlocked.value)

            composeRule.runOnUiThread { showVaultRoute = false }
            composeRule.waitForIdle()

            assertFalse(activity.isVaultRouteActive)
            assertFalse(authSessionManager.isUnlocked.value)
            assertVaultExitCleanupResults(db, preRegisteredStore, tracker)
        } finally {
            cleanupScope.cancel()
            ioDispatcher.close()
            ioExecutor.shutdownNow()
            db.close()
        }
    }

    private fun buildInMemoryDb(): PrivateSmsDatabase {
        val context = ApplicationProvider.getApplicationContext<Context>()
        return Room
            .inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java)
            .allowMainThreadQueries()
            .build()
    }

    private suspend fun seedVaultExitFixture(
        db: PrivateSmsDatabase,
        preRegisteredStore: VaultPreRegisteredContactsStore,
    ) {
        val dao = db.vaultTrashDao()
        dao.upsertVaultedThreads(
            listOf(
                VaultedThreadEntity(threadId = 100L, normalizedAddressKey = "+15551112222", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 200L, normalizedAddressKey = "+15559998888", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 250L, normalizedAddressKey = "+15554445555", lockedAtMillis = 1_000L),
                VaultedThreadEntity(threadId = 300L, normalizedAddressKey = "+15556667777", lockedAtMillis = 1_000L),
            ),
        )
        dao.insertMessageMeta(
            sampleVaultMeta(
                threadId = 100L,
                address = "+1 555-111-2222",
                state = MessageStorageState.VAULT_OWNED,
                title = "Active Vault Sender",
            ),
        )
        dao.insertMessageMeta(
            sampleVaultMeta(
                threadId = 250L,
                address = "+1 555-444-5555",
                state = MessageStorageState.TRASH_OWNED,
                originBeforeTrash = MessageStorageState.VAULT_OWNED,
                title = "Trashed Vault Sender",
            ),
        )

        assertTrue(preRegisteredStore.registerContact("+1 (555) 999-8888", "Purged Private Contact", 1_000L).isSuccess)
        assertTrue(preRegisteredStore.registerContact("+1 (555) 111-2222", "Active Vault Sender", 2_000L).isSuccess)
        assertTrue(preRegisteredStore.registerContact("+1 (555) 333-4444", "Zero-Msg Contact", 3_000L).isSuccess)
    }

    private fun sampleVaultMeta(
        threadId: Long,
        address: String,
        state: MessageStorageState,
        originBeforeTrash: MessageStorageState? = null,
        title: String,
    ): MessageMetaEntity =
        MessageMetaEntity(
            threadId = threadId,
            address = address,
            protocol = MessageProtocol.SMS,
            providerMessageId = null,
            storageState = state,
            originBeforeTrash = originBeforeTrash,
            timestampMillis = 1_000L,
            isRead = true,
            displayTitle = title,
            previewSummary = "Message",
            createdAtMillis = 1_000L,
            updatedAtMillis = 1_000L,
        )

    private fun createWiredMainActivity(
        db: PrivateSmsDatabase,
        preRegisteredStore: VaultPreRegisteredContactsStore,
        tracker: VaultExitCallTracker,
    ): MainActivity {
        val sorter = mockk<BackgroundInboxSorter>(relaxed = true)
        coEvery { sorter.refreshInboxIfAuthorized() } coAnswers {
            tracker.refreshThread.set(Thread.currentThread().name)
            tracker.refreshCompleted.countDown()
            false
        }
        return Robolectric.buildActivity(MainActivity::class.java).get().apply {
            privateSmsDatabase =
                Lazy {
                    tracker.dbGetCount.incrementAndGet()
                    db
                }
            vaultPreRegisteredContactsStore =
                Lazy {
                    tracker.storeGetCount.incrementAndGet()
                    tracker.storeResolveThread.set(Thread.currentThread().name)
                    preRegisteredStore
                }
            backgroundInboxSorter = sorter
        }
    }

    private fun assertVaultExitCleanupResults(
        db: PrivateSmsDatabase,
        preRegisteredStore: VaultPreRegisteredContactsStore,
        tracker: VaultExitCallTracker,
    ) {
        val mainThreadName = Looper.getMainLooper().thread.name
        assertTrue(
            "Vault exit cleanup and inbox refresh did not complete in time",
            tracker.refreshCompleted.await(5, TimeUnit.SECONDS),
        )
        assertEquals(1, tracker.dbGetCount.get())
        assertEquals(1, tracker.storeGetCount.get())
        assertTrue(
            "Expected VaultPreRegisteredContactsStore resolution off main thread, got ${tracker.storeResolveThread.get()}",
            tracker.storeResolveThread
                .get()
                .orEmpty()
                .startsWith(IO_THREAD_NAME),
        )
        assertFalse(tracker.storeResolveThread.get() == mainThreadName)
        assertTrue(
            "Expected inbox refresh on IO dispatcher, got ${tracker.refreshThread.get()}",
            tracker.refreshThread
                .get()
                .orEmpty()
                .startsWith(IO_THREAD_NAME),
        )

        runBlocking {
            val remainingRules =
                db
                    .vaultTrashDao()
                    .getAllVaultedThreads()
                    .map { it.threadId }
                    .toSet()
            assertEquals(setOf(100L, 200L, 250L), remainingRules)

            val remainingPreRegistered = preRegisteredStore.getNormalizedAddressesStrict()
            assertTrue("+15559998888" in remainingPreRegistered)
            assertTrue("+15551112222" in remainingPreRegistered)
            assertTrue("+15553334444" in remainingPreRegistered)
        }
    }

    private class VaultExitCallTracker {
        val dbGetCount = AtomicInteger(0)
        val storeGetCount = AtomicInteger(0)
        val storeResolveThread = AtomicReference<String?>(null)
        val refreshThread = AtomicReference<String?>(null)
        val refreshCompleted = CountDownLatch(1)
    }

    private companion object {
        const val IO_THREAD_NAME = "wave-n1044-vault-exit-io"
    }
}
