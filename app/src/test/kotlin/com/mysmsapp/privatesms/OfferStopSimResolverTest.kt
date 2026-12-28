package com.mysmsapp.privatesms

import android.content.Context
import android.telephony.SubscriptionManager
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.telephony.ActiveSimProvider
import com.mysmsapp.privatesms.core.telephony.ActiveSimSlot
import com.mysmsapp.privatesms.feature.offers.OfferStopSimTarget
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class OfferStopSimResolverTest {
    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_766_000_000_000L

    private val sim1 =
        ActiveSimSlot(
            subscriptionId = 1,
            simSlotIndex = 0,
            carrierName = "Airtel",
            displayName = "Airtel",
            isDefaultSms = true,
        )

    private val sim2 =
        ActiveSimSlot(
            subscriptionId = 2,
            simSlotIndex = 1,
            carrierName = "Jio",
            displayName = "Jio",
            isDefaultSms = false,
        )

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
    }

    private fun fakeActiveSimProvider(
        activeSims: List<ActiveSimSlot>,
        defaultSubId: Int,
        hasPermission: Boolean = activeSims.isNotEmpty(),
    ): ActiveSimProvider =
        object : ActiveSimProvider {
            override fun hasReadPhoneStatePermission(): Boolean = hasPermission

            override fun getActiveSims(): List<ActiveSimSlot> = activeSims

            override fun getDefaultSmsSubscriptionId(): Int = defaultSubId
        }

    private suspend fun insertMessageMeta(
        providerMessageId: Long,
        subscriptionId: Int?,
        simSlot: Int?,
    ) {
        database.vaultTrashDao().insertMessageMeta(
            MessageMetaEntity(
                threadId = 100L,
                address = "56161",
                protocol = MessageProtocol.SMS,
                providerMessageId = providerMessageId,
                timestampMillis = nowMillis,
                isRead = true,
                displayTitle = "Deals Club",
                previewSummary = "25% OFF",
                createdAtMillis = nowMillis,
                updatedAtMillis = nowMillis,
                subscriptionId = subscriptionId,
                simSlot = simSlot,
            ),
        )
    }

    private suspend fun insertPassbookSms(
        smsId: String,
        simSlot: Int,
    ) {
        database.passbookDao().upsertSmsMessages(
            listOf(
                SmsMessageMetaEntity(
                    smsId = smsId,
                    senderAddress = "56161",
                    previewBody = "25% OFF",
                    timestampEpochMillis = nowMillis,
                    simSlot = simSlot,
                    category = "PROMOTIONS",
                    createdAt = nowMillis,
                    updatedAt = nowMillis,
                ),
            ),
        )
    }

    @Test
    fun resolve_matchesSecondarySimByMessageMetaSubscriptionId() =
        runBlocking {
            insertMessageMeta(providerMessageId = 42L, subscriptionId = 2, simSlot = 2)
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1, sim2), defaultSubId = 1),
                )

            val target = resolver.resolve("sms:42")

            assertEquals(OfferStopSimTarget(subscriptionId = 2, simLabel = "SIM 2 · Jio"), target)
        }

    @Test
    fun resolve_fallsBackToPassbookSmsMessageMetaSimSlotWhenMessageMetaMissing() =
        runBlocking {
            insertPassbookSms(smsId = "sms:55", simSlot = 2)
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1, sim2), defaultSubId = 1),
                )

            val target = resolver.resolve("sms:55")

            assertEquals(OfferStopSimTarget(subscriptionId = 2, simLabel = "SIM 2 · Jio"), target)
        }

    @Test
    fun resolve_matchesMessageMetaSimSlotWhenSubscriptionIdIsNull() =
        runBlocking {
            insertMessageMeta(providerMessageId = 60L, subscriptionId = null, simSlot = 2)
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1, sim2), defaultSubId = 1),
                )

            val target = resolver.resolve("60")

            assertEquals(OfferStopSimTarget(subscriptionId = 2, simLabel = "SIM 2 · Jio"), target)
        }

    @Test
    fun resolve_fallsBackToDefaultSmsSimWhenReceivingSimIsRemoved() =
        runBlocking {
            insertMessageMeta(providerMessageId = 71L, subscriptionId = 2, simSlot = 2)
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1), defaultSubId = 1),
                )

            val target = resolver.resolve("sms:71")

            assertEquals(OfferStopSimTarget(subscriptionId = 1, simLabel = "SIM 1 · Airtel"), target)
        }

    @Test
    fun resolve_fallsBackCleanlyWhenActiveSimsIsEmpty() =
        runBlocking {
            insertMessageMeta(providerMessageId = 80L, subscriptionId = 2, simSlot = 2)
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider =
                        fakeActiveSimProvider(
                            activeSims = emptyList(),
                            defaultSubId = 1,
                            hasPermission = false,
                        ),
                )

            val target = resolver.resolve("sms:80")

            assertEquals(OfferStopSimTarget(subscriptionId = 1, simLabel = null), target)
        }

    @Test
    fun resolve_fallsBackCleanlyWhenActiveSimsEmptyAndDefaultSubIdInvalid() =
        runBlocking {
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider =
                        fakeActiveSimProvider(
                            activeSims = emptyList(),
                            defaultSubId = SubscriptionManager.INVALID_SUBSCRIPTION_ID,
                            hasPermission = false,
                        ),
                )

            val target = resolver.resolve("sms:80")

            assertEquals(OfferStopSimTarget(subscriptionId = null, simLabel = null), target)
        }

    @Test
    fun resolve_fallsBackToDefaultSimForBlankMalformedOrMissingSourceSmsId() =
        runBlocking {
            val resolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1, sim2), defaultSubId = 1),
                )
            val expectedDefault = OfferStopSimTarget(subscriptionId = 1, simLabel = "SIM 1 · Airtel")

            assertEquals(expectedDefault, resolver.resolve(null))
            assertEquals(expectedDefault, resolver.resolve("   "))
            assertEquals(expectedDefault, resolver.resolve("not-an-id"))
            assertEquals(expectedDefault, resolver.resolve("sms:0"))
            assertEquals(expectedDefault, resolver.resolve("sms:-9"))
            assertEquals(expectedDefault, resolver.resolve("sms:9999"))
        }

    @Test
    fun resolveDispatchSubscriptionId_usesValidActiveResolvedSubId_reresolvesOnNull_andFallsBackWhenRemoved() =
        runBlocking {
            insertMessageMeta(providerMessageId = 90L, subscriptionId = 2, simSlot = 2)
            val dualSimResolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1, sim2), defaultSubId = 1),
                )

            // Valid active resolved subscriptionId is preserved directly.
            assertEquals(2, dualSimResolver.resolveDispatchSubscriptionId(resolvedSubscriptionId = 2, sourceSmsId = "sms:90"))
            // Null resolvedSubscriptionId re-resolves from sourceSmsId.
            assertEquals(2, dualSimResolver.resolveDispatchSubscriptionId(resolvedSubscriptionId = null, sourceSmsId = "sms:90"))

            // Removed SIM falls back to default SMS subscriptionId.
            val singleSimResolver =
                OfferStopSimResolver(
                    vaultTrashDao = database.vaultTrashDao(),
                    passbookDao = database.passbookDao(),
                    activeSimProvider = fakeActiveSimProvider(activeSims = listOf(sim1), defaultSubId = 1),
                )
            assertEquals(1, singleSimResolver.resolveDispatchSubscriptionId(resolvedSubscriptionId = 2, sourceSmsId = "sms:90"))
        }
}
