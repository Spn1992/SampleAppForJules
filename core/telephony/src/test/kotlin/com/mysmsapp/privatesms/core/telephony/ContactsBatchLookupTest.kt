package com.mysmsapp.privatesms.core.telephony

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsBatchLookupTest {
    private class CountingFakeContactsResolver(
        private val hasPermission: Boolean,
        private val contactsByLast10: Map<String, ContactSummary>,
    ) : ContactsResolver {
        var lookupCount: Int = 0

        override fun hasReadContactsPermission(): Boolean = hasPermission

        override fun lookupByPhoneNumber(address: String): ContactSummary? {
            lookupCount += 1
            val key = AndroidContactsResolver.normalizeLookupKey(address)
            return contactsByLast10[key]
        }

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    @Test
    fun `isSavedContact and resolveSavedContactStatus deduplicate phone formats and skip DLT headers`() {
        val savedContact =
            ContactSummary(
                displayName = "Ananya Sharma",
                phoneNumber = "+91 98201 44510",
            )
        val resolver =
            CountingFakeContactsResolver(
                hasPermission = true,
                contactsByLast10 = mapOf("9820144510" to savedContact),
            )

        assertTrue(resolver.isSavedContact("+91 98201 44510"))
        assertFalse(resolver.isSavedContact("VM-HDFCBK-T"))
        assertFalse(resolver.isSavedContact("1909"))
        assertFalse(resolver.isSavedContact(""))
        assertEquals(1, resolver.lookupCount)

        resolver.lookupCount = 0
        val batch =
            listOf(
                "+91 98201 44510",
                "9820144510",
                "098201-44510",
                "+91 99999 00000",
                "9999900000",
                "AX-HDFCBK-S",
                "1909",
            )

        val statuses = resolver.resolveSavedContactStatus(batch)
        // Only 2 unique normalized phone numbers queried (9820144510 and 9999900000); DLT and shortcode skipped
        assertEquals(2, resolver.lookupCount)
        assertEquals(true, statuses["+91 98201 44510"])
        assertEquals(true, statuses["9820144510"])
        assertEquals(true, statuses["098201-44510"])
        assertEquals(false, statuses["+91 99999 00000"])
        assertEquals(false, statuses["9999900000"])
        assertEquals(false, statuses["AX-HDFCBK-S"])
        assertEquals(false, statuses["1909"])
    }

    @Test
    fun `batch lookup returns null and false without querying when READ_CONTACTS is denied`() {
        val resolver =
            CountingFakeContactsResolver(
                hasPermission = false,
                contactsByLast10 =
                    mapOf(
                        "9820144510" to ContactSummary("Ananya Sharma", "+91 98201 44510"),
                    ),
            )

        assertFalse(resolver.isSavedContact("+91 98201 44510"))
        val summaries = resolver.lookupBatchByPhoneNumbers(listOf("+91 98201 44510", "9820144510"))
        assertNull(summaries["+91 98201 44510"])
        assertNull(summaries["9820144510"])
        val statuses = resolver.resolveSavedContactStatus(listOf("+91 98201 44510"))
        assertEquals(false, statuses["+91 98201 44510"])
        assertEquals(0, resolver.lookupCount)
    }
}
