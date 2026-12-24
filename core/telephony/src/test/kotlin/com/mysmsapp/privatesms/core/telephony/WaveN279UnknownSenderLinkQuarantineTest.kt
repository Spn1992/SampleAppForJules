package com.mysmsapp.privatesms.core.telephony

import android.net.Uri
import com.mysmsapp.privatesms.core.telephony.custody.OfflineUrlDetector
import com.mysmsapp.privatesms.core.telephony.custody.TelephonyMetadataPreferenceReader
import com.mysmsapp.privatesms.core.telephony.custody.UnknownSenderQuarantineMode
import com.mysmsapp.privatesms.core.telephony.custody.shouldQuarantineUnknownSenderSuspend
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveN279UnknownSenderLinkQuarantineTest {
    @Test
    fun unknownSenderQuarantineMode_parsesAndSerializesMetadataValues() {
        assertEquals(UnknownSenderQuarantineMode.OFF, UnknownSenderQuarantineMode.fromMetadataValue(null))
        assertEquals(UnknownSenderQuarantineMode.OFF, UnknownSenderQuarantineMode.fromMetadataValue("false"))
        assertEquals(UnknownSenderQuarantineMode.LINKS_ONLY, UnknownSenderQuarantineMode.fromMetadataValue("links_only"))
        assertEquals(UnknownSenderQuarantineMode.LINKS_ONLY, UnknownSenderQuarantineMode.fromMetadataValue("LINKS_ONLY"))
        assertEquals(UnknownSenderQuarantineMode.ALL, UnknownSenderQuarantineMode.fromMetadataValue("true"))
        assertEquals(UnknownSenderQuarantineMode.ALL, UnknownSenderQuarantineMode.fromMetadataValue("ALL"))

        assertEquals("false", UnknownSenderQuarantineMode.OFF.toMetadataValue())
        assertEquals("links_only", UnknownSenderQuarantineMode.LINKS_ONLY.toMetadataValue())
        assertEquals("true", UnknownSenderQuarantineMode.ALL.toMetadataValue())
    }

    @Test
    fun offlineUrlDetector_detectsUrlsAndAvoidsFalsePositives() {
        assertTrue(OfflineUrlDetector.containsUrl("Click https://evil.example/login to verify"))
        assertTrue(OfflineUrlDetector.containsUrl("Visit http://promo.co/deal now"))
        assertTrue(OfflineUrlDetector.containsUrl("Check www.my-prize.org today"))
        assertTrue(OfflineUrlDetector.containsUrl("Claim at bit.ly/3xYz9a"))
        assertTrue(OfflineUrlDetector.containsUrl("Update KYC at kyc-alert.in/verify?id=1"))

        assertFalse(OfflineUrlDetector.containsUrl(null))
        assertFalse(OfflineUrlDetector.containsUrl(""))
        assertFalse(OfflineUrlDetector.containsUrl("Hey, are we still meeting at 6pm?"))
        assertFalse(OfflineUrlDetector.containsUrl("Email me at support@example.com for details"))
        assertFalse(OfflineUrlDetector.containsUrl("Your balance is Rs.500.00 as of 12.05"))
        assertFalse(OfflineUrlDetector.containsUrl("App updated to v2.4 today"))
    }

    @Test
    fun offlineUrlDetector_detectsObfuscatedAndPrefixedUrls() {
        // Userinfo spoofing
        assertTrue(OfflineUrlDetector.containsUrl("Verify at https://hdfcbank.com@evil.com/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("Login http://user:pass@evil.example/login"))
        assertTrue(OfflineUrlDetector.containsUrl("Check http://bank.com@[::1]/kyc"))

        // IDN homoglyphs and Unicode domains
        assertTrue(OfflineUrlDetector.containsUrl("Urgent https://h\u0501fcbank.com/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("Visit https://пример.рф/kyc now"))
        assertTrue(OfflineUrlDetector.containsUrl("Update at h\u0501fcbank.com/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("Visit www.h\u0501fcbank.com/kyc"))

        // Punycode TLDs
        assertTrue(OfflineUrlDetector.containsUrl("Open https://example.xn--p1ai/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("Open www.example.xn--p1ai/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("Open example.xn--p1ai/kyc"))

        // Bracketed IPv6 literals
        assertTrue(OfflineUrlDetector.containsUrl("Tap http://[::1]/kyc immediately"))
        assertTrue(OfflineUrlDetector.containsUrl("Tap https://[2001:db8::1]:8080/login"))

        // Colon- and equals-prefixed links
        assertTrue(OfflineUrlDetector.containsUrl("Link:https://evil.com/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("KYC:bit.ly/abc123"))
        assertTrue(OfflineUrlDetector.containsUrl("url=https://evil.com/kyc"))
        assertTrue(OfflineUrlDetector.containsUrl("redirect=bit.ly/abc123"))
        assertTrue(OfflineUrlDetector.containsUrl("site=www.evil.com/kyc"))
    }

    @Test
    fun offlineUrlDetector_rejectsEmailsDecimalsTimesAndBareSchemes() {
        assertFalse(OfflineUrlDetector.containsUrl("Contact support@example.com for help"))
        assertFalse(OfflineUrlDetector.containsUrl("Contact support@example.com/help"))
        assertFalse(OfflineUrlDetector.containsUrl("Contact first.last@example.com/help"))
        assertFalse(OfflineUrlDetector.containsUrl("Plan costs Rs.500.00/month after trial"))
        assertFalse(OfflineUrlDetector.containsUrl("Amount:Rs.500.00/month due tomorrow"))
        assertFalse(OfflineUrlDetector.containsUrl("Ratio=1.5/2.0 recorded"))
        assertFalse(OfflineUrlDetector.containsUrl("Slots open at 10:30/11:00 today"))
        assertFalse(OfflineUrlDetector.containsUrl("Meeting:10:30/11:00 confirmed"))
        assertFalse(OfflineUrlDetector.containsUrl("Broken link http:// in message"))
        assertFalse(OfflineUrlDetector.containsUrl("Broken link https:// in message"))
        assertFalse(OfflineUrlDetector.containsUrl("Link:http://"))
        assertFalse(OfflineUrlDetector.containsUrl("url=https://"))
        assertFalse(OfflineUrlDetector.containsUrl("Path fragment /evil.com/kyc only"))
    }

    @Test
    fun shouldQuarantineUnknownSenderSuspend_quarantinesObfuscatedAndPrefixedUrlsInLinksOnlyMode() =
        runTest {
            val resolver = FakeContactsResolver(savedNumbers = setOf("+919876500001"), permissionGranted = true)
            val linksOnlyPrefs =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersMode = UnknownSenderQuarantineMode.LINKS_ONLY,
                )

            val phishingBodies =
                listOf(
                    "Verify now https://hdfcbank.com@evil.com/kyc",
                    "Urgent https://h\u0501fcbank.com/kyc",
                    "Open example.xn--p1ai/kyc",
                    "Tap http://[::1]/kyc immediately",
                    "Link:https://evil.com/kyc",
                    "KYC:bit.ly/abc123",
                    "url=https://evil.com/kyc",
                )
            for (body in phishingBodies) {
                assertTrue(
                    "Expected quarantine for: $body",
                    shouldQuarantineUnknownSenderSuspend(
                        context = null,
                        preferenceReader = linksOnlyPrefs,
                        contactsResolver = resolver,
                        senderAddress = "+919999000111",
                        messageBody = body,
                        isUserUnlocked = { true },
                    ),
                )
            }

            val benignBodies =
                listOf(
                    "Email support@example.com for invoice",
                    "Your EMI is Rs.500.00/month",
                    "Call between 10:30/11:00 tomorrow",
                    "Incomplete scheme https:// without host",
                )
            for (body in benignBodies) {
                assertFalse(
                    "Expected no quarantine for: $body",
                    shouldQuarantineUnknownSenderSuspend(
                        context = null,
                        preferenceReader = linksOnlyPrefs,
                        contactsResolver = resolver,
                        senderAddress = "+919999000111",
                        messageBody = body,
                        isUserUnlocked = { true },
                    ),
                )
            }
        }

    @Test
    fun shouldQuarantineUnknownSenderSuspend_enforcesLinksOnlyModeAndPreservesExemptions() =
        runTest {
            val resolver = FakeContactsResolver(savedNumbers = setOf("+919876500001"), permissionGranted = true)
            val linksOnlyPrefs =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersMode = UnknownSenderQuarantineMode.LINKS_ONLY,
                )

            // Unknown sender WITH URL -> quarantined
            assertTrue(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = linksOnlyPrefs,
                    contactsResolver = resolver,
                    senderAddress = "+919999000111",
                    messageBody = "Claim reward at https://phish.example/win",
                    isUserUnlocked = { true },
                ),
            )
            // Unknown sender WITHOUT URL -> NOT quarantined in LINKS_ONLY mode
            assertFalse(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = linksOnlyPrefs,
                    contactsResolver = resolver,
                    senderAddress = "+919999000111",
                    messageBody = "Hi, I am at the gate with your parcel",
                    isUserUnlocked = { true },
                ),
            )
            // Saved contact WITH URL -> NOT quarantined
            assertFalse(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = linksOnlyPrefs,
                    contactsResolver = resolver,
                    senderAddress = "+919876500001",
                    messageBody = "Check out https://photos.example/trip",
                    isUserUnlocked = { true },
                ),
            )
            // TRAI/DLT alphanumeric header WITH URL -> NOT quarantined
            assertFalse(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = linksOnlyPrefs,
                    contactsResolver = resolver,
                    senderAddress = "VM-HDFCBK",
                    messageBody = "Track card at https://hdfcbank.com/track",
                    isUserUnlocked = { true },
                ),
            )
            // Denied Contacts permission -> fails open (NOT quarantined)
            val deniedResolver = FakeContactsResolver(savedNumbers = emptySet(), permissionGranted = false)
            assertFalse(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = linksOnlyPrefs,
                    contactsResolver = deniedResolver,
                    senderAddress = "+919999000111",
                    messageBody = "Click https://phish.example/win",
                    isUserUnlocked = { true },
                ),
            )
        }

    @Test
    fun shouldQuarantineUnknownSenderSuspend_handlesOffAndAllModes() =
        runTest {
            val resolver = FakeContactsResolver(savedNumbers = emptySet(), permissionGranted = true)
            val offPrefs =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersMode = UnknownSenderQuarantineMode.OFF,
                )
            val allPrefs =
                TelephonyMetadataPreferenceReader.fixed(
                    quarantineUnknownSendersMode = UnknownSenderQuarantineMode.ALL,
                )

            assertFalse(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = offPrefs,
                    contactsResolver = resolver,
                    senderAddress = "+919999000111",
                    messageBody = "Click https://phish.example/win",
                    isUserUnlocked = { true },
                ),
            )
            assertTrue(
                shouldQuarantineUnknownSenderSuspend(
                    context = null,
                    preferenceReader = allPrefs,
                    contactsResolver = resolver,
                    senderAddress = "+919999000111",
                    messageBody = "Plain text without any link",
                    isUserUnlocked = { true },
                ),
            )
        }

    private class FakeContactsResolver(
        private val savedNumbers: Set<String>,
        private val permissionGranted: Boolean,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean = permissionGranted

        override fun lookupByPhoneNumber(address: String): ContactSummary? =
            if (address in savedNumbers) {
                ContactSummary(
                    displayName = "Saved Contact",
                    phoneNumber = address,
                )
            } else {
                null
            }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }
}
