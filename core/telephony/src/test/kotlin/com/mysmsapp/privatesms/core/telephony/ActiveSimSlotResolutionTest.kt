package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import android.telephony.SubscriptionInfo
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSubscriptionManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ActiveSimSlotResolutionTest {
    private lateinit var app: Application
    private lateinit var subscriptionManager: SubscriptionManager
    private lateinit var androidProvider: AndroidActiveSimProvider

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        subscriptionManager = app.getSystemService(SubscriptionManager::class.java)
        androidProvider = AndroidActiveSimProvider(app)
    }

    @Test
    fun `resolves swapped and non-contiguous subscription IDs to real physical SIM slots instead of subId mod 2`() {
        // subId 12 is even (would be guessed as SIM 2 by % 2), but physically in slot 0 -> SIM 1
        // subId 7 is odd (would be guessed as SIM 1 by % 2), but physically in slot 1 -> SIM 2
        val activeSims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 12,
                    simSlotIndex = 0,
                    carrierName = "Jio",
                    displayName = "Jio 5G",
                    isDefaultSms = false,
                ),
                ActiveSimSlot(
                    subscriptionId = 7,
                    simSlotIndex = 1,
                    carrierName = "Airtel",
                    displayName = "Airtel",
                    isDefaultSms = true,
                ),
            )

        assertEquals(1, SubscriptionIdExtractor.resolveActiveSimSlot(12, activeSims)?.slotNumber)
        assertEquals(2, SubscriptionIdExtractor.resolveActiveSimSlot(7, activeSims)?.slotNumber)
        assertEquals("SIM 1", SubscriptionIdExtractor.resolveActiveSimBadgeLabel(12, activeSims))
        assertEquals("SIM 2", SubscriptionIdExtractor.resolveActiveSimBadgeLabel(7, activeSims))
        assertEquals(
            "SIM 1 · Jio",
            SubscriptionIdExtractor.resolveActiveSimBadgeLabel(12, activeSims, includeCarrier = true),
        )
        assertEquals(
            "SIM 2 · Airtel",
            SubscriptionIdExtractor.resolveActiveSimBadgeLabel(7, activeSims, includeCarrier = true),
        )
    }

    @Test
    fun `returns null gracefully for inactive or removed SIMs and invalid subscription IDs`() {
        val activeSims =
            listOf(
                ActiveSimSlot(
                    subscriptionId = 12,
                    simSlotIndex = 0,
                    carrierName = "Jio",
                    displayName = "Jio",
                ),
            )

        // Removed SIM (subId 7 no longer active) must return null rather than guessing SIM 1
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(7, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(7, activeSims)?.slotNumber)
        assertNull(SubscriptionIdExtractor.resolveActiveSimBadgeLabel(7, activeSims))

        // Invalid and negative subscription IDs must return null
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(SubscriptionManager.INVALID_SUBSCRIPTION_ID, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimSlot(-1, activeSims))
        assertNull(SubscriptionIdExtractor.resolveActiveSimBadgeLabel(-5, activeSims))
    }

    @Test
    fun `returns null gracefully when READ_PHONE_STATE permission is denied`() {
        val deniedProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = false

                override fun getActiveSims(): List<ActiveSimSlot> =
                    listOf(
                        ActiveSimSlot(subscriptionId = 12, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio"),
                    )

                override fun getDefaultSmsSubscriptionId(): Int = 12
            }

        assertNull(deniedProvider.findSimBySubscriptionId(12))
        assertNull(deniedProvider.resolveSimSlotNumber(12))
        assertNull(deniedProvider.resolveSimBadgeLabel(12))
        assertTrue(deniedProvider.buildActiveSimSlotMap().isEmpty())
        assertNull(SubscriptionIdExtractor.resolveActiveSimBadgeLabel(12, deniedProvider))
    }

    @Test
    fun `AndroidActiveSimProvider resolves SubscriptionManager active slots accurately and handles missing permission`() {
        val subSlot0: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(22)
                .setSimSlotIndex(0)
                .setCarrierName("Jio")
                .setDisplayName("Jio")
                .buildSubscriptionInfo()
        val subSlot1: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setSimSlotIndex(1)
                .setCarrierName("Airtel")
                .setDisplayName("Airtel")
                .buildSubscriptionInfo()

        shadowOf(subscriptionManager).setActiveSubscriptionInfos(subSlot1, subSlot0)

        // Denied permission -> returns null, never guesses
        shadowOf(app).denyPermissions(Manifest.permission.READ_PHONE_STATE)
        assertNull(androidProvider.resolveSimSlotNumber(22))
        assertNull(androidProvider.resolveSimBadgeLabel(11))

        // Granted permission -> resolves real physical slot numbers
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)
        assertEquals(1, androidProvider.resolveSimSlotNumber(22))
        assertEquals(2, androidProvider.resolveSimSlotNumber(11))
        assertEquals("SIM 1", androidProvider.resolveSimBadgeLabel(22))
        assertEquals("SIM 2", androidProvider.resolveSimBadgeLabel(11))
        assertEquals("SIM 1 · Jio", androidProvider.resolveSimBadgeLabel(22, includeCarrier = true))
        assertEquals("SIM 2 · Airtel", androidProvider.resolveSimBadgeLabel(11, includeCarrier = true))
        assertNull(androidProvider.resolveSimBadgeLabel(99))
    }

    @Test
    fun `AndroidActiveSimProvider populates trimmed optional iccId for backup mapping`() {
        val simWithIccId: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(22)
                .setSimSlotIndex(0)
                .setCarrierName("Jio")
                .setDisplayName("Jio")
                .setIccId("  8991000000000000001  ")
                .buildSubscriptionInfo()
        val simWithBlankIccId: SubscriptionInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setSimSlotIndex(1)
                .setCarrierName("Airtel")
                .setDisplayName("Airtel")
                .setIccId("   ")
                .buildSubscriptionInfo()

        shadowOf(subscriptionManager).setActiveSubscriptionInfos(simWithBlankIccId, simWithIccId)
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)

        val activeSims = androidProvider.getActiveSims()
        assertEquals(2, activeSims.size)
        assertEquals("8991000000000000001", activeSims[0].iccId)
        assertNull(activeSims[1].iccId)
    }

    @Test
    fun `ActiveSimProvider readSubscriptionTintMap guards permission filters invalid entries and propagates CancellationException`() {
        val deniedContext =
            object : ContextWrapper(app) {
                override fun checkPermission(
                    permission: String,
                    pid: Int,
                    uid: Int,
                ): Int = PackageManager.PERMISSION_DENIED
            }
        assertEquals(emptyMap<Int, Int>(), ActiveSimProvider.readSubscriptionTintMap(deniedContext))

        val cancellingContext =
            object : ContextWrapper(app) {
                override fun checkPermission(
                    permission: String,
                    pid: Int,
                    uid: Int,
                ): Int =
                    if (permission == Manifest.permission.READ_PHONE_STATE) {
                        PackageManager.PERMISSION_GRANTED
                    } else {
                        super.checkPermission(permission, pid, uid)
                    }

                override fun getSystemService(name: String): Any? {
                    if (name == Context.TELEPHONY_SUBSCRIPTION_SERVICE) {
                        throw CancellationException("coroutine cancelled")
                    }
                    return super.getSystemService(name)
                }
            }
        var caughtCancellation = false
        try {
            ActiveSimProvider.readSubscriptionTintMap(cancellingContext)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("CancellationException must propagate from readSubscriptionTintMap", caughtCancellation)

        val validInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(11)
                .setIconTint(0xFF00796B.toInt())
                .buildSubscriptionInfo()
        val zeroTintInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(12)
                .setIconTint(0)
                .buildSubscriptionInfo()
        val negativeIdInfo =
            ShadowSubscriptionManager.SubscriptionInfoBuilder
                .newBuilder()
                .setId(-1)
                .setIconTint(0xFF3949AB.toInt())
                .buildSubscriptionInfo()
        shadowOf(subscriptionManager).setActiveSubscriptionInfos(validInfo, zeroTintInfo, negativeIdInfo)
        shadowOf(app).grantPermissions(Manifest.permission.READ_PHONE_STATE)

        assertEquals(
            mapOf(11 to 0xFF00796B.toInt()),
            ActiveSimProvider.readSubscriptionTintMap(app),
        )
    }

    @Test
    fun `ContentResolverTelephonyInboxThreadLoader resolves SIM badges via ActiveSimProvider without modulo-2 fallback`() =
        kotlinx.coroutines.test.runTest {
            val provider = org.robolectric.Robolectric.setupContentProvider(SimBadgeTestSmsProvider::class.java, "sms")
            provider.rows.clear()
            provider.rows += SimBadgeTestSmsRow(id = 1L, threadId = 10L, address = "+919800001111", body = "Hi from sub 12", subId = 12)
            provider.rows += SimBadgeTestSmsRow(id = 2L, threadId = 20L, address = "+919800002222", body = "Hi from sub 7", subId = 7)

            val guard =
                TelephonyAccessGuard(
                    onboardingStateStore =
                        object : OnboardingStateStore {
                            private val state =
                                kotlinx.coroutines.flow.MutableStateFlow<OnboardingCompletionState>(
                                    OnboardingCompletionState.Completed,
                                )
                            override val completionState: kotlinx.coroutines.flow.StateFlow<OnboardingCompletionState> = state

                            override fun completionStateSync(): OnboardingCompletionState = state.value

                            override suspend fun markOnboardingCompleted() = Unit

                            override suspend fun resetOnboarding() = Unit
                        },
                    smsRoleController =
                        object : SmsRoleController {
                            override val packageName: String = app.packageName
                            override val sdkInt: Int = 34

                            override fun isSmsRoleAvailable(): Boolean = true

                            override fun isSmsRoleHeld(): Boolean = true

                            override fun isNotificationsPermissionGranted(): Boolean = true

                            override fun createRequestSmsRoleIntent(): android.content.Intent = android.content.Intent("test.ROLE")

                            override fun createAppInfoSettingsIntent(): android.content.Intent = android.content.Intent("test.SETTINGS")
                        },
                )
            val activeProvider =
                object : ActiveSimProvider {
                    override fun hasReadPhoneStatePermission(): Boolean = true

                    override fun getActiveSims(): List<ActiveSimSlot> =
                        listOf(
                            ActiveSimSlot(subscriptionId = 12, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio"),
                            ActiveSimSlot(subscriptionId = 7, simSlotIndex = 1, carrierName = "Airtel", displayName = "Airtel"),
                        )

                    override fun getDefaultSmsSubscriptionId(): Int = 12
                }

            val loaderWithSim =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                    activeSimProvider = activeProvider,
                )
            val resolvedThreads = loaderWithSim.loadThreadsReadOnly()
            assertEquals("SIM 1", resolvedThreads.first { it.threadId == 10L }.simBadgeLabel)
            assertEquals("SIM 2", resolvedThreads.first { it.threadId == 20L }.simBadgeLabel)

            // With EmptyActiveSimProvider, must return null rather than guessing via subId % 2
            val loaderWithoutSim =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
                    activeSimProvider = EmptyActiveSimProvider,
                )
            val unresolvedThreads = loaderWithoutSim.loadThreadsReadOnly()
            assertNull(unresolvedThreads.first { it.threadId == 10L }.simBadgeLabel)
            assertNull(unresolvedThreads.first { it.threadId == 20L }.simBadgeLabel)
        }

    @Test
    fun `resolveUnambiguousFallbackSim returns sole default SIM only when unambiguous`() {
        fun provider(
            hasPermission: Boolean = true,
            sims: List<ActiveSimSlot>,
            defaultSubId: Int,
        ): ActiveSimProvider =
            object : ActiveSimProvider {
                override fun hasReadPhoneStatePermission(): Boolean = hasPermission

                override fun getActiveSims(): List<ActiveSimSlot> = sims

                override fun getDefaultSmsSubscriptionId(): Int = defaultSubId
            }

        val simA = ActiveSimSlot(subscriptionId = 10, simSlotIndex = 0, carrierName = "Jio", displayName = "Jio")
        val simADefaultFlag = simA.copy(isDefaultSms = true)
        val simB = ActiveSimSlot(subscriptionId = 20, simSlotIndex = 1, carrierName = "Airtel", displayName = "Airtel")

        // Single active SIM matching default SMS subId -> unambiguous fallback
        assertEquals(simA, provider(sims = listOf(simA), defaultSubId = 10).resolveUnambiguousFallbackSim())
        // Single active SIM marked isDefaultSms when platform default subId is invalid -> unambiguous fallback
        assertEquals(
            simADefaultFlag,
            provider(sims = listOf(simADefaultFlag), defaultSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                .resolveUnambiguousFallbackSim(),
        )
        // Single active SIM not matching default SMS subscription -> null
        assertNull(
            provider(sims = listOf(simA), defaultSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID)
                .resolveUnambiguousFallbackSim(),
        )
        assertNull(provider(sims = listOf(simADefaultFlag), defaultSubId = 99).resolveUnambiguousFallbackSim())
        // Multiple active SIMs (ambiguous) -> null
        assertNull(provider(sims = listOf(simADefaultFlag, simB), defaultSubId = 10).resolveUnambiguousFallbackSim())
        // Zero active SIMs -> null
        assertNull(provider(sims = emptyList(), defaultSubId = 10).resolveUnambiguousFallbackSim())
        // Missing READ_PHONE_STATE permission -> null
        assertNull(provider(hasPermission = false, sims = listOf(simADefaultFlag), defaultSubId = 10).resolveUnambiguousFallbackSim())
    }
}

internal data class SimBadgeTestSmsRow(
    val id: Long,
    val threadId: Long,
    val address: String,
    val body: String,
    val subId: Int,
)

internal class SimBadgeTestSmsProvider : android.content.ContentProvider() {
    val rows = mutableListOf<SimBadgeTestSmsRow>()

    override fun onCreate(): Boolean = true

    override fun query(
        uri: android.net.Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): android.database.Cursor {
        val cols =
            projection ?: arrayOf(
                android.provider.Telephony.Sms._ID,
                android.provider.Telephony.Sms.THREAD_ID,
                android.provider.Telephony.Sms.ADDRESS,
                android.provider.Telephony.Sms.BODY,
                android.provider.Telephony.Sms.DATE,
                android.provider.Telephony.Sms.DATE_SENT,
                android.provider.Telephony.Sms.READ,
                android.provider.Telephony.Sms.TYPE,
                android.provider.Telephony.Sms.SUBSCRIPTION_ID,
            )
        val cursor = android.database.MatrixCursor(cols)
        val now = System.currentTimeMillis()
        for (row in rows) {
            cursor.addRow(
                cols
                    .map { col ->
                        when (col) {
                            android.provider.Telephony.Sms._ID -> row.id
                            android.provider.Telephony.Sms.THREAD_ID -> row.threadId
                            android.provider.Telephony.Sms.ADDRESS -> row.address
                            android.provider.Telephony.Sms.BODY -> row.body
                            android.provider.Telephony.Sms.DATE, android.provider.Telephony.Sms.DATE_SENT -> now
                            android.provider.Telephony.Sms.READ -> 1
                            android.provider.Telephony.Sms.TYPE -> android.provider.Telephony.Sms.MESSAGE_TYPE_INBOX
                            android.provider.Telephony.Sms.SUBSCRIPTION_ID -> row.subId
                            else -> null
                        }
                    }.toTypedArray<Any?>(),
            )
        }
        return cursor
    }

    override fun getType(uri: android.net.Uri): String? = null

    override fun insert(
        uri: android.net.Uri,
        values: android.content.ContentValues?,
    ): android.net.Uri? = null

    override fun delete(
        uri: android.net.Uri,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0

    override fun update(
        uri: android.net.Uri,
        values: android.content.ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?,
    ): Int = 0
}
