package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import android.os.Build
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferEntity
import com.mysmsapp.privatesms.core.database.ExtractedOfferStatus
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.SmsMessageMetaEntity
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class OffersViewModelVaultIsolationTest {
    private val testDispatcher = UnconfinedTestDispatcher()
    private lateinit var database: PrivateSmsDatabase
    private val nowMillis = 1_760_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = PrivateSmsDatabase.buildInMemoryForTest(context)
    }

    @After
    fun tearDown() {
        database.close()
        Dispatchers.resetMain()
    }

    @Test
    fun preRegisteredVaultContactOffersAreHiddenAndPublicOffersRemainVisible() =
        runTest {
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = nowMillis)
            database.vaultTrashDao().upsertVaultedThread(
                VaultedThreadEntity(
                    threadId = 404L,
                    normalizedAddressKey = "+15550109999",
                    lockedAtMillis = nowMillis,
                ),
            )

            insertOffers(
                listOf(
                    sampleOffer(
                        offerId = "offer-prereg-raw",
                        senderAddress = "+1 (555) 010-7788",
                        normalizedSenderKey = null,
                        sourceThreadId = null,
                    ),
                    sampleOffer(
                        offerId = "offer-prereg-key",
                        senderAddress = "PROMO-GENERIC",
                        normalizedSenderKey = "+15550107788",
                        sourceThreadId = null,
                    ),
                    sampleOffer(
                        offerId = "offer-vault-thread",
                        senderAddress = "PROMO-THREAD",
                        normalizedSenderKey = null,
                        sourceThreadId = 404L,
                    ),
                    sampleOffer(
                        offerId = "offer-public",
                        senderAddress = "VM-SWIGGY-P",
                        normalizedSenderKey = "VM-SWIGGY-P",
                        sourceThreadId = 12L,
                    ),
                ),
            )

            val viewModel = buildViewModel(preRegStore)

            val initialState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading }
                }
            assertEquals(listOf("offer-public"), initialState.visibleOffers.map { it.offerId })

            // Removing the pre-registered contact makes its offers visible reactively
            preRegStore.removeContact(addressOrNormalized = "+15550107788")
            val afterRemoval =
                withTimeout(5_000L) {
                    viewModel.uiState.first { state ->
                        !state.isLoading && state.visibleOffers.size == 3
                    }
                }
            assertEquals(
                setOf("offer-prereg-raw", "offer-prereg-key", "offer-public"),
                afterRemoval.visibleOffers.map { it.offerId }.toSet(),
            )
        }

    @Test
    fun malformedPreRegisteredContactsJsonFailsClosedToEmptyOfferList() =
        runTest {
            val preRegStore = VaultPreRegisteredContactsStore(database.appMetadataDao())
            preRegStore.registerContact(rawAddress = "+15550107788", nowMillis = nowMillis)

            insertOffers(
                listOf(
                    sampleOffer(
                        offerId = "offer-prereg",
                        senderAddress = "+15550107788",
                        normalizedSenderKey = "+15550107788",
                        sourceThreadId = null,
                    ),
                    sampleOffer(
                        offerId = "offer-public",
                        senderAddress = "VM-ZOMATO-P",
                        normalizedSenderKey = "VM-ZOMATO-P",
                        sourceThreadId = 99L,
                    ),
                ),
            )

            val viewModel = buildViewModel(preRegStore)

            val initialState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.visibleOffers.size == 1 }
                }
            assertEquals(listOf("offer-public"), initialState.visibleOffers.map { it.offerId })

            database.appMetadataDao().upsert(
                AppMetadataEntity(
                    metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                    metadataValue = "broken-json",
                    createdAtEpochMillis = nowMillis + 1L,
                    updatedAtEpochMillis = nowMillis + 1L,
                ),
            )

            val failClosedState =
                withTimeout(5_000L) {
                    viewModel.uiState.first { !it.isLoading && it.visibleOffers.isEmpty() }
                }
            assertEquals(emptyList<String>(), failClosedState.visibleOffers.map { it.offerId })
            assertEquals(0, failClosedState.activeCount)
        }

    private fun buildViewModel(preRegStore: VaultPreRegisteredContactsStore): OffersViewModel =
        OffersViewModel(
            extractedOfferDao = database.extractedOfferDao(),
            clockMillis = { nowMillis },
            zoneId = { ZoneId.of("UTC") },
            clockRefreshIntervalMillis = Long.MAX_VALUE,
            computationDispatcher = testDispatcher,
            ioDispatcher = testDispatcher,
            vaultMembershipResolver = VaultMembershipResolver(database.vaultTrashDao(), preRegStore),
        )

    private suspend fun insertOffers(offers: List<ExtractedOfferEntity>) {
        database.passbookDao().upsertSmsMessages(
            offers.map { offer ->
                SmsMessageMetaEntity(
                    smsId = offer.sourceSmsId,
                    senderAddress = offer.senderAddress,
                    previewBody = offer.sourceBodyPreview,
                    timestampEpochMillis = offer.receivedAtEpochMillis,
                    simSlot = 0,
                    category = "PROMOTIONS",
                    createdAt = offer.createdAtEpochMillis,
                    updatedAt = offer.updatedAtEpochMillis,
                )
            },
        )
        database.extractedOfferDao().upsertAll(offers)
    }

    private fun sampleOffer(
        offerId: String,
        senderAddress: String,
        normalizedSenderKey: String?,
        sourceThreadId: Long?,
    ): ExtractedOfferEntity =
        ExtractedOfferEntity(
            offerId = offerId,
            sourceSmsId = "sms:$offerId",
            senderAddress = senderAddress,
            merchantNormalized = "merchant_$offerId",
            merchantDisplayName = "Merchant $offerId",
            couponCode = "SAVE20",
            discountSummary = "20% off",
            expiryEpochMillis = nowMillis + 86_400_000L,
            confidence = 0.95f,
            status = ExtractedOfferStatus.ACTIVE,
            sourceBodyPreview = "20% off with SAVE20",
            receivedAtEpochMillis = nowMillis - 1_000L,
            createdAtEpochMillis = nowMillis - 1_000L,
            updatedAtEpochMillis = nowMillis - 1_000L,
            sourceThreadId = sourceThreadId,
            normalizedSenderKey = normalizedSenderKey,
        )
}
