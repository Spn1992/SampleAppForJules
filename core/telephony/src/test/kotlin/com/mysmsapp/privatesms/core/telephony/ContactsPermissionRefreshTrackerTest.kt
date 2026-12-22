package com.mysmsapp.privatesms.core.telephony

import android.net.Uri
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContactsPermissionRefreshTrackerTest {
    private class MutablePermissionContactsResolver(
        var granted: Boolean = false,
        var throwOnCheck: Boolean = false,
    ) : ContactsResolver {
        override fun hasReadContactsPermission(): Boolean {
            if (throwOnCheck) error("Permission check failed")
            return granted
        }

        override fun lookupByPhoneNumber(address: String): ContactSummary? = null

        override fun searchContacts(
            query: String,
            limit: Int,
        ): List<ContactSummary> = emptyList()

        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
    }

    @Test
    fun syncPermissionIfChanged_isNoOpBeforeFirstObservation() {
        val resolver = MutablePermissionContactsResolver(granted = true)
        val cache = ContactDisplayNameCache().apply { populateSampleEntry() }
        val tracker = ContactsPermissionRefreshTracker(resolver, cache)

        assertFalse(tracker.syncPermissionIfChanged())
        assertEquals(0, tracker.refreshTrigger.value)
        assertEquals(1, cache.size)
    }

    @Test
    fun syncPermissionIfChanged_clearsCacheAndRefreshesOnRevocation() {
        val resolver = MutablePermissionContactsResolver(granted = true)
        val cache = ContactDisplayNameCache().apply { populateSampleEntry() }
        val tracker = ContactsPermissionRefreshTracker(resolver, cache)

        assertTrue(tracker.recordCurrentPermission())
        assertFalse(tracker.syncPermissionIfChanged())
        assertEquals(0, tracker.refreshTrigger.value)
        assertEquals(1, cache.size)

        resolver.granted = false
        assertTrue(tracker.syncPermissionIfChanged())
        assertEquals(1, tracker.refreshTrigger.value)
        assertEquals(0, cache.size)

        assertFalse(tracker.syncPermissionIfChanged())
        assertEquals(1, tracker.refreshTrigger.value)
    }

    @Test
    fun syncPermissionIfChanged_refreshesWithoutClearingCacheOnGrant() {
        val resolver = MutablePermissionContactsResolver(granted = false)
        val cache = ContactDisplayNameCache().apply { populateSampleEntry() }
        val tracker = ContactsPermissionRefreshTracker(resolver, cache)

        assertFalse(tracker.recordCurrentPermission())

        resolver.granted = true
        assertTrue(tracker.syncPermissionIfChanged())
        assertEquals(1, tracker.refreshTrigger.value)
        assertEquals(1, cache.size)
    }

    @Test
    fun syncPermissionIfChanged_treatsExceptionsAsDeniedAndClearsCache() {
        val resolver = MutablePermissionContactsResolver(granted = true)
        val cache = ContactDisplayNameCache().apply { populateSampleEntry() }
        val tracker = ContactsPermissionRefreshTracker(resolver, cache)

        assertTrue(tracker.recordCurrentPermission())

        resolver.throwOnCheck = true
        assertTrue(tracker.syncPermissionIfChanged())
        assertEquals(1, tracker.refreshTrigger.value)
        assertEquals(0, cache.size)
    }

    @Test
    fun invalidateAndRefresh_clearsCacheAndIncrementsTrigger() {
        val resolver = MutablePermissionContactsResolver(granted = true)
        val cache = ContactDisplayNameCache().apply { populateSampleEntry() }
        val tracker = ContactsPermissionRefreshTracker(resolver, cache)

        tracker.invalidateAndRefresh()
        assertEquals(0, cache.size)
        assertEquals(1, tracker.refreshTrigger.value)
    }

    private fun ContactDisplayNameCache.populateSampleEntry() {
        syncGeneration(1L)
        putIfGenerationUnchanged(
            key = "9820144510",
            value = "Ananya Sharma",
            expectedGeneration = 1L,
        )
    }
}
