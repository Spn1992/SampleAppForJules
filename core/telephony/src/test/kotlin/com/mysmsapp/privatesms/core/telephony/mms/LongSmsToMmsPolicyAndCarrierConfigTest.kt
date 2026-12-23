package com.mysmsapp.privatesms.core.telephony.mms

import android.app.PendingIntent
import android.net.Uri
import android.os.Bundle
import android.telephony.SmsManager
import com.mysmsapp.privatesms.core.telephony.SmsEncoding
import com.mysmsapp.privatesms.core.telephony.mms.carrier.AndroidMmsCarrierConfigResolver
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionMode
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsConversionReason
import com.mysmsapp.privatesms.core.telephony.mms.carrier.LongSmsToMmsPolicy
import com.mysmsapp.privatesms.core.telephony.mms.carrier.MmsCarrierConfig
import com.mysmsapp.privatesms.core.telephony.mms.transport.MmsSmsManagerGateway
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LongSmsToMmsPolicyAndCarrierConfigTest {
    @Test
    fun `fromCarrierBundle parses positive smsToMms thresholds`() {
        val bundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 4)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, 500)
            }

        val config = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 7, bundle = bundle)

        assertEquals(7, config.subscriptionId)
        assertEquals(4, config.smsToMmsTextThreshold)
        assertEquals(500, config.smsToMmsTextLengthThreshold)
    }

    @Test
    fun `fromCarrierBundle normalizes null bundle, missing, zero, and negative thresholds to minus one`() {
        val fromNull = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 1, bundle = null)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, fromNull.smsToMmsTextThreshold)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, fromNull.smsToMmsTextLengthThreshold)

        val missing = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 2, bundle = Bundle())
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, missing.smsToMmsTextThreshold)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, missing.smsToMmsTextLengthThreshold)

        val zeroBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 0)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, 0)
            }
        val fromZero = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 3, bundle = zeroBundle)
        assertEquals(-1, fromZero.smsToMmsTextThreshold)
        assertEquals(-1, fromZero.smsToMmsTextLengthThreshold)

        val negativeBundle =
            Bundle().apply {
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, -5)
                putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, -100)
            }
        val fromNegative = MmsCarrierConfig.fromCarrierBundle(subscriptionId = 4, bundle = negativeBundle)
        assertEquals(-1, fromNegative.smsToMmsTextThreshold)
        assertEquals(-1, fromNegative.smsToMmsTextLengthThreshold)
    }

    @Test
    fun `AndroidMmsCarrierConfigResolver resolves distinct thresholds per subscription ID`() {
        val bundlesBySubId =
            mapOf(
                11 to
                    Bundle().apply {
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 3)
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, 320)
                    },
                22 to
                    Bundle().apply {
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 6)
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_LENGTH_THRESHOLD, 0)
                    },
            )
        val resolver = AndroidMmsCarrierConfigResolver(FakeCarrierBundleGateway(bundlesBySubId))

        val sim1 = resolver.resolveForSubscription(11)
        val sim2 = resolver.resolveForSubscription(22)
        val sim3 = resolver.resolveForSubscription(33)

        assertEquals(3, sim1.smsToMmsTextThreshold)
        assertEquals(320, sim1.smsToMmsTextLengthThreshold)
        assertEquals(6, sim2.smsToMmsTextThreshold)
        assertEquals(-1, sim2.smsToMmsTextLengthThreshold)
        assertEquals(-1, sim3.smsToMmsTextThreshold)
        assertEquals(-1, sim3.smsToMmsTextLengthThreshold)
    }

    @Test
    fun `carrier default mode evaluates GSM-7 exact segment boundaries`() {
        // GSM-7 multipart: 3 segments = 3 * 153 = 459 chars; 4 segments starts at 460 chars
        val config = MmsCarrierConfig(subscriptionId = 1, smsToMmsTextThreshold = 4)

        val atThreeSegments = LongSmsToMmsPolicy.evaluate("a".repeat(459), config, LongSmsToMmsConversionMode.CarrierDefault)
        assertEquals(SmsEncoding.GSM_7, atThreeSegments.metrics.encoding)
        assertEquals(3, atThreeSegments.metrics.segmentCount)
        assertFalse(atThreeSegments.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, atThreeSegments.reason)
        assertEquals(4, atThreeSegments.effectiveSegmentThreshold)
        assertNull(atThreeSegments.effectiveTextLengthThreshold)

        val atFourSegments = LongSmsToMmsPolicy.evaluate("a".repeat(460), config, LongSmsToMmsConversionMode.CarrierDefault)
        assertEquals(SmsEncoding.GSM_7, atFourSegments.metrics.encoding)
        assertEquals(4, atFourSegments.metrics.segmentCount)
        assertTrue(atFourSegments.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD, atFourSegments.reason)
    }

    @Test
    fun `carrier default mode evaluates UCS-2 exact segment boundaries`() {
        // UCS-2 multipart: 3 segments = 3 * 67 = 201 chars; 4 segments starts at 202 chars
        val config = MmsCarrierConfig(subscriptionId = 2, smsToMmsTextThreshold = 4)

        val atThreeSegments = LongSmsToMmsPolicy.evaluate("न".repeat(201), config, LongSmsToMmsConversionMode.CarrierDefault)
        assertEquals(SmsEncoding.UCS_2, atThreeSegments.metrics.encoding)
        assertEquals(3, atThreeSegments.metrics.segmentCount)
        assertFalse(atThreeSegments.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, atThreeSegments.reason)

        val atFourSegments = LongSmsToMmsPolicy.evaluate("न".repeat(202), config, LongSmsToMmsConversionMode.CarrierDefault)
        assertEquals(SmsEncoding.UCS_2, atFourSegments.metrics.encoding)
        assertEquals(4, atFourSegments.metrics.segmentCount)
        assertTrue(atFourSegments.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD, atFourSegments.reason)
    }

    @Test
    fun `carrier default mode evaluates GSM-7 and UCS-2 exact character length boundaries`() {
        val gsmConfig = MmsCarrierConfig(subscriptionId = 1, smsToMmsTextLengthThreshold = 250)

        val belowGsmLength = LongSmsToMmsPolicy.evaluate("b".repeat(249), gsmConfig)
        assertFalse(belowGsmLength.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, belowGsmLength.reason)

        val atGsmLength = LongSmsToMmsPolicy.evaluate("b".repeat(250), gsmConfig)
        assertTrue(atGsmLength.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CARRIER_TEXT_LENGTH_THRESHOLD, atGsmLength.reason)
        assertEquals(250, atGsmLength.effectiveTextLengthThreshold)

        val ucs2Config = MmsCarrierConfig(subscriptionId = 2, smsToMmsTextLengthThreshold = 100)

        val belowUcs2Length = LongSmsToMmsPolicy.evaluate("न".repeat(99), ucs2Config)
        assertFalse(belowUcs2Length.shouldConvertToMms)

        val atUcs2Length = LongSmsToMmsPolicy.evaluate("न".repeat(100), ucs2Config)
        assertTrue(atUcs2Length.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CARRIER_TEXT_LENGTH_THRESHOLD, atUcs2Length.reason)
    }

    @Test
    fun `carrier default with disabled thresholds never converts and blank body never converts`() {
        val disabledConfig = MmsCarrierConfig(subscriptionId = 1)
        val longBody = "x".repeat(1000)

        val disabledDecision = LongSmsToMmsPolicy.evaluate(longBody, disabledConfig)
        assertFalse(disabledDecision.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, disabledDecision.reason)

        val strictConfig =
            MmsCarrierConfig(
                subscriptionId = 1,
                smsToMmsTextThreshold = 1,
                smsToMmsTextLengthThreshold = 1,
            )
        val blankDecision = LongSmsToMmsPolicy.evaluate("   ", strictConfig)
        assertFalse(blankDecision.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, blankDecision.reason)
    }

    @Test
    fun `custom segment threshold overrides carrier config for GSM-7 and UCS-2`() {
        val carrierDisabled = MmsCarrierConfig(subscriptionId = 1)
        val mode = LongSmsToMmsConversionMode.CustomSegmentThreshold(segmentThreshold = 2)

        // GSM-7: 160 chars = 1 segment, 161 chars = 2 segments
        val gsmSingle = LongSmsToMmsPolicy.evaluate("a".repeat(160), carrierDisabled, mode)
        assertFalse(gsmSingle.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, gsmSingle.reason)
        assertEquals(2, gsmSingle.effectiveSegmentThreshold)

        val gsmDouble = LongSmsToMmsPolicy.evaluate("a".repeat(161), carrierDisabled, mode)
        assertTrue(gsmDouble.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD, gsmDouble.reason)

        // UCS-2: 70 chars = 1 segment, 71 chars = 2 segments
        val ucsSingle = LongSmsToMmsPolicy.evaluate("न".repeat(70), carrierDisabled, mode)
        assertFalse(ucsSingle.shouldConvertToMms)

        val ucsDouble = LongSmsToMmsPolicy.evaluate("न".repeat(71), carrierDisabled, mode)
        assertTrue(ucsDouble.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CUSTOM_SEGMENT_THRESHOLD, ucsDouble.reason)
    }

    @Test
    fun `always SMS mode never converts even when carrier thresholds are exceeded`() {
        val strictCarrier =
            MmsCarrierConfig(
                subscriptionId = 1,
                smsToMmsTextThreshold = 2,
                smsToMmsTextLengthThreshold = 50,
            )

        val gsmDecision =
            LongSmsToMmsPolicy.evaluate(
                body = "a".repeat(600),
                carrierConfig = strictCarrier,
                mode = LongSmsToMmsConversionMode.AlwaysSms,
            )
        assertFalse(gsmDecision.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, gsmDecision.reason)
        assertNull(gsmDecision.effectiveSegmentThreshold)
        assertNull(gsmDecision.effectiveTextLengthThreshold)

        val ucs2Decision =
            LongSmsToMmsPolicy.evaluate(
                body = "न".repeat(300),
                carrierConfig = strictCarrier,
                mode = LongSmsToMmsConversionMode.AlwaysSms,
            )
        assertFalse(ucs2Decision.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, ucs2Decision.reason)
    }

    @Test
    fun `AndroidMmsCarrierConfigResolver resolves per-SIM carrier bundle for LongSmsToMmsPolicy evaluate`() {
        val bundlesBySubId =
            mapOf(
                101 to
                    Bundle().apply {
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 2)
                    },
                202 to
                    Bundle().apply {
                        putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 5)
                    },
            )
        val carrierConfigResolver = AndroidMmsCarrierConfigResolver(FakeCarrierBundleGateway(bundlesBySubId))
        val twoPartBody = "a".repeat(161)

        val sim101Decision =
            LongSmsToMmsPolicy.evaluate(
                body = twoPartBody,
                carrierConfig = carrierConfigResolver.resolveForSubscription(101),
            )
        val sim202Decision =
            LongSmsToMmsPolicy.evaluate(
                body = twoPartBody,
                carrierConfig = carrierConfigResolver.resolveForSubscription(202),
            )

        assertTrue(sim101Decision.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.CARRIER_SEGMENT_THRESHOLD, sim101Decision.reason)
        assertFalse(sim202Decision.shouldConvertToMms)
        assertEquals(LongSmsToMmsConversionReason.NONE, sim202Decision.reason)
    }

    @Test
    fun `AndroidMmsCarrierConfigResolver caches per subscription within TTL and refreshes after expiration or invalidate`() {
        var nowNanos = 1_000L
        var sim1Threshold = 3
        var sim2Threshold = 6
        val gateway =
            CountingCarrierBundleGateway { subId ->
                when (subId) {
                    11 ->
                        Bundle().apply {
                            putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, sim1Threshold)
                            putBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, true)
                        }
                    22 ->
                        Bundle().apply {
                            putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, sim2Threshold)
                            putBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, false)
                        }
                    else -> null
                }
            }
        val ttlNanos = 5_000L
        val resolver =
            AndroidMmsCarrierConfigResolver(
                smsManagerGateway = gateway,
                cacheTtlNanos = ttlNanos,
                nanoTimeProvider = { nowNanos },
            )

        val firstSim1 = resolver.resolveForSubscription(11)
        nowNanos += 1_000L
        val secondSim1 = resolver.resolveForSubscription(11)
        val firstSim2 = resolver.resolveForSubscription(22)
        val secondSim2 = resolver.resolveForSubscription(22)

        assertEquals(3, firstSim1.smsToMmsTextThreshold)
        assertEquals(firstSim1, secondSim1)
        assertEquals(6, firstSim2.smsToMmsTextThreshold)
        assertFalse(firstSim2.groupMmsEnabled)
        assertEquals(firstSim2, secondSim2)
        assertEquals(1, gateway.callCountFor(11))
        assertEquals(1, gateway.callCountFor(22))

        // Selective invalidation refreshes only the invalidated subscription
        sim1Threshold = 8
        resolver.invalidate(11)
        val refreshedSim1 = resolver.resolveForSubscription(11)
        val stillCachedSim2 = resolver.resolveForSubscription(22)
        assertEquals(8, refreshedSim1.smsToMmsTextThreshold)
        assertEquals(6, stillCachedSim2.smsToMmsTextThreshold)
        assertEquals(2, gateway.callCountFor(11))
        assertEquals(1, gateway.callCountFor(22))

        // Advancing clock past TTL refreshes cached entries
        sim2Threshold = 9
        nowNanos += ttlNanos
        val expiredSim2 = resolver.resolveForSubscription(22)
        assertEquals(9, expiredSim2.smsToMmsTextThreshold)
        assertEquals(2, gateway.callCountFor(22))

        // Global invalidation clears all cached subscriptions
        resolver.invalidate()
        resolver.resolveForSubscription(11)
        resolver.resolveForSubscription(22)
        assertEquals(3, gateway.callCountFor(11))
        assertEquals(3, gateway.callCountFor(22))
    }

    @Test
    fun `AndroidMmsCarrierConfigResolver does not cache null bundles or gateway exceptions`() {
        var nowNanos = 10_000L
        var attempt = 0
        val gateway =
            CountingCarrierBundleGateway { _ ->
                attempt += 1
                when (attempt) {
                    1 -> null
                    2 -> throw IllegalStateException("Transient telephony Binder failure")
                    else ->
                        Bundle().apply {
                            putInt(SmsManager.MMS_CONFIG_SMS_TO_MMS_TEXT_THRESHOLD, 5)
                            putBoolean(SmsManager.MMS_CONFIG_GROUP_MMS_ENABLED, false)
                        }
                }
            }
        val resolver =
            AndroidMmsCarrierConfigResolver(
                smsManagerGateway = gateway,
                cacheTtlNanos = 60_000L,
                nanoTimeProvider = { nowNanos },
            )

        // Attempt 1: null bundle returns default fallback and must NOT be cached
        val fallback = resolver.resolveForSubscription(42)
        assertEquals(MmsCarrierConfig.DISABLED_SMS_TO_MMS_THRESHOLD, fallback.smsToMmsTextThreshold)
        assertEquals(1, gateway.callCountFor(42))

        // Attempt 2: exception propagates and must NOT be cached
        val thrown = runCatching { resolver.resolveForSubscription(42) }.exceptionOrNull()
        assertTrue(thrown is IllegalStateException)
        assertEquals(2, gateway.callCountFor(42))

        // Attempt 3: valid bundle resolves and IS cached on subsequent calls within TTL
        val resolved = resolver.resolveForSubscription(42)
        val cached = resolver.resolveForSubscription(42)
        assertEquals(5, resolved.smsToMmsTextThreshold)
        assertFalse(resolved.groupMmsEnabled)
        assertEquals(resolved, cached)
        assertEquals(3, gateway.callCountFor(42))
    }

    private class CountingCarrierBundleGateway(
        private val provider: (Int) -> Bundle?,
    ) : MmsSmsManagerGateway {
        private val countsBySubId = mutableMapOf<Int, Int>()

        fun callCountFor(subscriptionId: Int): Int = countsBySubId[subscriptionId] ?: 0

        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? {
            countsBySubId[subscriptionId] = (countsBySubId[subscriptionId] ?: 0) + 1
            return provider(subscriptionId)
        }

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }

    private class FakeCarrierBundleGateway(
        private val bundlesBySubId: Map<Int, Bundle>,
    ) : MmsSmsManagerGateway {
        override fun getCarrierConfigValues(subscriptionId: Int): Bundle? = bundlesBySubId[subscriptionId]

        override fun sendMultimediaMessage(
            subscriptionId: Int,
            contentUri: Uri,
            locationUrl: String?,
            configOverrides: Bundle?,
            sentIntent: PendingIntent?,
        ) = Unit

        override fun downloadMultimediaMessage(
            subscriptionId: Int,
            locationUrl: String,
            contentUri: Uri,
            configOverrides: Bundle?,
            downloadedIntent: PendingIntent?,
        ) = Unit
    }
}
