package com.mysmsapp.privatesms.core.telephony

import android.Manifest
import android.app.Application
import android.content.Intent
import android.net.Uri
import android.provider.ContactsContract
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ContactLookupLockDecouplingTest {
    private lateinit var app: Application
    private lateinit var contactsProvider: ContactsResolverTest.FakeContactsProvider
    private lateinit var smsProvider: ContactsResolverTest.FakeSmsProvider
    private lateinit var guard: TelephonyAccessGuard

    @Before
    fun setUp() {
        app = ApplicationProvider.getApplicationContext()
        contactsProvider =
            Robolectric.setupContentProvider(
                ContactsResolverTest.FakeContactsProvider::class.java,
                ContactsContract.AUTHORITY,
            )
        smsProvider =
            Robolectric.setupContentProvider(
                ContactsResolverTest.FakeSmsProvider::class.java,
                "sms",
            )
        guard = createAuthorizedGuard(app)
    }

    @Test
    fun `second loadThreadsReadOnly pass over 600 numeric threads triggers zero PhoneLookup queries`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val now = 1_765_000_000_000L
            for (i in 1..600) {
                val digits = (9_000_000_000L + i).toString()
                val address = "+91$digits"
                smsProvider.addSmsRow(
                    ContactsResolverTest.FakeSmsRow(
                        id = i.toLong(),
                        threadId = i.toLong(),
                        address = address,
                        body = "Hello thread $i",
                        date = now - i * 1_000L,
                        read = 1,
                    ),
                )
                contactsProvider.phoneLookupEntries[digits] =
                    ContactsResolverTest.FakeContactRow(
                        contactId = i.toString(),
                        displayName = "Contact $i",
                        number = address,
                        photoUri = "content://contacts/photo/$i",
                        type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                        lookupKey = "k-$i",
                    )
            }

            val resolver = AndroidContactsResolver(app)
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = resolver,
                )

            val firstPass = loader.loadThreadsReadOnly()
            assertEquals(600, firstPass.size)
            assertEquals("Contact 1", firstPass.first { it.threadId == 1L }.displayTitle)
            assertEquals("Contact 600", firstPass.first { it.threadId == 600L }.displayTitle)
            val queriesAfterFirstPass = contactsProvider.queryCount
            assertEquals(12, queriesAfterFirstPass)

            val secondPass = loader.loadThreadsReadOnly()
            assertEquals(600, secondPass.size)
            assertEquals("Contact 1", secondPass.first { it.threadId == 1L }.displayTitle)
            assertEquals("Contact 600", secondPass.first { it.threadId == 600L }.displayTitle)
            assertEquals(
                "Second loadThreadsReadOnly pass over 600 threads must perform zero PhoneLookup IPCs",
                queriesAfterFirstPass,
                contactsProvider.queryCount,
            )
        }

    @Test
    fun `repeated loadThreadsReadOnly pass over 1000 numeric threads performs zero PhoneLookup IPCs`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val now = 1_765_000_000_000L
            for (i in 1..1000) {
                val digits = (9_100_000_000L + i).toString()
                val address = "+91$digits"
                smsProvider.addSmsRow(
                    ContactsResolverTest.FakeSmsRow(
                        id = i.toLong(),
                        threadId = i.toLong(),
                        address = address,
                        body = "Message $i",
                        date = now - i * 1_000L,
                        read = 1,
                    ),
                )
                contactsProvider.phoneLookupEntries[digits] =
                    ContactsResolverTest.FakeContactRow(
                        contactId = i.toString(),
                        displayName = "Person $i",
                        number = address,
                        photoUri = null,
                        type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                        lookupKey = "p-$i",
                    )
            }

            val resolver = AndroidContactsResolver(app)
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = resolver,
                )

            val firstPass = loader.loadThreadsReadOnly()
            assertEquals(1000, firstPass.size)
            val queriesAfterFirstPass = contactsProvider.queryCount
            assertEquals(20, queriesAfterFirstPass)

            val secondPass = loader.loadThreadsReadOnly()
            assertEquals(1000, secondPass.size)
            assertEquals("Person 1000", secondPass.first { it.threadId == 1000L }.displayTitle)
            assertEquals(queriesAfterFirstPass, contactsProvider.queryCount)
        }

    @Test
    fun `markThreadReadInPlace sets target unreadCount to zero with zero lookupByPhoneNumber calls`() =
        runTest {
            val now = 1_765_000_000_000L
            smsProvider.addSmsRow(
                ContactsResolverTest.FakeSmsRow(
                    id = 1L,
                    threadId = 10L,
                    address = "+919820144510",
                    body = "Unread message 1",
                    date = now,
                    read = 0,
                ),
            )
            smsProvider.addSmsRow(
                ContactsResolverTest.FakeSmsRow(
                    id = 2L,
                    threadId = 20L,
                    address = "+919811277320",
                    body = "Unread message 2",
                    date = now - 5_000L,
                    read = 0,
                ),
            )

            val lookupCount = AtomicInteger(0)
            val countingResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary? {
                        lookupCount.incrementAndGet()
                        return when {
                            address.contains("9820144510") ->
                                ContactSummary(
                                    displayName = "Ananya Sharma",
                                    phoneNumber = address,
                                    photoThumbnailUri = "content://contacts/photo/10",
                                )
                            address.contains("9811277320") ->
                                ContactSummary(
                                    displayName = "Anand Verma",
                                    phoneNumber = address,
                                    photoThumbnailUri = "content://contacts/photo/20",
                                )
                            else -> null
                        }
                    }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = countingResolver,
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals(2, initial.size)
            assertEquals(1, initial.first { it.threadId == 10L }.unreadCount)
            assertEquals(1, initial.first { it.threadId == 20L }.unreadCount)
            val lookupsAfterLoad = lookupCount.get()
            assertEquals(2, lookupsAfterLoad)

            val updated = loader.markThreadReadInPlace(threadId = 10L)
            assertNotNull(updated)
            assertEquals(0, updated!!.first { it.threadId == 10L }.unreadCount)
            assertEquals("Ananya Sharma", updated.first { it.threadId == 10L }.displayTitle)
            assertEquals(1, updated.first { it.threadId == 20L }.unreadCount)
            assertEquals("Anand Verma", updated.first { it.threadId == 20L }.displayTitle)
            assertEquals(
                "markThreadReadInPlace must trigger zero ContactsResolver.lookupByPhoneNumber calls",
                lookupsAfterLoad,
                lookupCount.get(),
            )
        }

    @Test
    fun `currentTotalMessageCount and lookupCachedMmsMetadata do not wait while slow lookupByPhoneNumber runs`() =
        runTest {
            val now = 1_765_000_000_000L
            smsProvider.addSmsRow(
                ContactsResolverTest.FakeSmsRow(
                    id = 1L,
                    threadId = 10L,
                    address = "+919820144510",
                    body = "Slow contact lookup test",
                    date = now,
                    read = 0,
                ),
            )

            val enteredLookup = CountDownLatch(1)
            val releaseLookup = CountDownLatch(1)
            val slowContactsResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = true

                    override fun lookupByPhoneNumber(address: String): ContactSummary {
                        enteredLookup.countDown()
                        assertTrue(
                            "Slow lookup should be released by test",
                            releaseLookup.await(5, TimeUnit.SECONDS),
                        )
                        return ContactSummary(
                            displayName = "Slow Contact",
                            phoneNumber = address,
                        )
                    }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val executor = Executors.newFixedThreadPool(2)
            try {
                val loader =
                    ContentResolverTelephonyInboxThreadLoader(
                        context = app,
                        accessGuard = guard,
                        ioDispatcher = Dispatchers.IO,
                        contactsResolver = slowContactsResolver,
                    )

                val loadFuture =
                    executor.submit<List<com.mysmsapp.privatesms.core.model.InboxThreadSummary>> {
                        kotlinx.coroutines.runBlocking {
                            loader.loadThreadsReadOnly()
                        }
                    }

                assertTrue(
                    "loadThreadsReadOnly should reach ContactsResolver.lookupByPhoneNumber",
                    enteredLookup.await(5, TimeUnit.SECONDS),
                )

                val probeFuture =
                    executor.submit<Pair<Int?, Int>> {
                        val totalCount = loader.currentTotalMessageCount()
                        val mmsLookupCount = loader.probeCachedMmsMetadataLookup(listOf(1L, 2L))
                        totalCount to mmsLookupCount
                    }

                val (totalCount, mmsLookupCount) = probeFuture.get(2, TimeUnit.SECONDS)
                assertEquals(1, totalCount)
                assertEquals(0, mmsLookupCount)

                releaseLookup.countDown()
                val result = loadFuture.get(5, TimeUnit.SECONDS)
                assertEquals(1, result.size)
                assertEquals("Slow Contact", result.single().displayTitle)
            } finally {
                releaseLookup.countDown()
                executor.shutdownNow()
            }
        }

    @Test
    fun `revoking READ_CONTACTS immediately removes cached contact names and photos and re-granting resolves them`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val now = 1_765_000_000_000L
            smsProvider.addSmsRow(
                ContactsResolverTest.FakeSmsRow(
                    id = 1L,
                    threadId = 10L,
                    address = "+91 98201 44510",
                    body = "Hello!",
                    date = now,
                    read = 1,
                ),
            )
            contactsProvider.phoneLookupEntries["9820144510"] =
                ContactsResolverTest.FakeContactRow(
                    contactId = "101",
                    displayName = "Ananya Sharma",
                    number = "+91 98201 44510",
                    photoUri = "content://com.android.contacts/contacts/101/photo",
                    type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    lookupKey = "k-101",
                )

            val resolver = AndroidContactsResolver(app)
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = resolver,
                )

            val grantedThreads = loader.loadThreadsReadOnly()
            assertEquals("Ananya Sharma", grantedThreads.single().displayTitle)
            assertEquals("content://com.android.contacts/contacts/101/photo", grantedThreads.single().contactPhotoUri)
            assertEquals("AS", grantedThreads.single().avatarInitials)

            // Revoke READ_CONTACTS: cached contact name and photo must disappear immediately
            shadowOf(app).denyPermissions(Manifest.permission.READ_CONTACTS)
            val revokedThreads = loader.loadThreadsReadOnly()
            assertEquals("+91 98201 44510", revokedThreads.single().displayTitle)
            assertNull(revokedThreads.single().contactPhotoUri)

            // Re-grant READ_CONTACTS: contact name and photo must resolve again
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val regrantedThreads = loader.loadThreadsReadOnly()
            assertEquals("Ananya Sharma", regrantedThreads.single().displayTitle)
            assertEquals("content://com.android.contacts/contacts/101/photo", regrantedThreads.single().contactPhotoUri)
            assertEquals("AS", regrantedThreads.single().avatarInitials)
        }

    @Test
    fun `clearCache and ContactsContract observer notification refresh modified contact display names`() =
        runTest {
            shadowOf(app).grantPermissions(Manifest.permission.READ_CONTACTS)
            val now = 1_765_000_000_000L
            smsProvider.addSmsRow(
                ContactsResolverTest.FakeSmsRow(
                    id = 1L,
                    threadId = 10L,
                    address = "+91 98201 44510",
                    body = "Hi there",
                    date = now,
                    read = 1,
                ),
            )
            contactsProvider.phoneLookupEntries["9820144510"] =
                ContactsResolverTest.FakeContactRow(
                    contactId = "101",
                    displayName = "Ananya Old",
                    number = "+91 98201 44510",
                    photoUri = null,
                    type = ContactsContract.CommonDataKinds.Phone.TYPE_MOBILE,
                    lookupKey = "k-101",
                )

            val resolver = AndroidContactsResolver(app)
            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = resolver,
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals("Ananya Old", initial.single().displayTitle)
            val gen0 = resolver.cacheGeneration

            // Update contact and invoke clearCache()
            contactsProvider.phoneLookupEntries["9820144510"] =
                contactsProvider.phoneLookupEntries["9820144510"]!!.copy(displayName = "Ananya Cleared")
            resolver.clearCache()
            assertTrue("clearCache() must advance cacheGeneration", resolver.cacheGeneration > gen0)

            val afterClear = loader.loadThreadsReadOnly()
            assertEquals("Ananya Cleared", afterClear.single().displayTitle)
            val gen1 = resolver.cacheGeneration

            // Update contact and notify ContactsContract.Contacts.CONTENT_URI observer
            contactsProvider.phoneLookupEntries["9820144510"] =
                contactsProvider.phoneLookupEntries["9820144510"]!!.copy(displayName = "Ananya Observed")
            app.contentResolver.notifyChange(ContactsContract.Contacts.CONTENT_URI, null)
            shadowOf(resolver.observerLooper).idleFor(Duration.ofMillis(500L))
            assertTrue("Contacts observer must advance cacheGeneration", resolver.cacheGeneration > gen1)

            val afterObserver = loader.loadThreadsReadOnly()
            assertEquals("Ananya Observed", afterObserver.single().displayTitle)
        }

    @Test
    fun `markThreadReadInPlace strips contact fields when READ_CONTACTS is revoked without calling lookupByPhoneNumber`() =
        runTest {
            val now = 1_765_000_000_000L
            smsProvider.addSmsRow(
                ContactsResolverTest.FakeSmsRow(
                    id = 1L,
                    threadId = 10L,
                    address = "+919820144510",
                    body = "Unread message",
                    date = now,
                    read = 0,
                ),
            )
            val permissionGranted = AtomicBoolean(true)
            val lookupCalls = AtomicInteger(0)
            val toggleableResolver =
                object : ContactsResolver {
                    override fun hasReadContactsPermission(): Boolean = permissionGranted.get()

                    override fun lookupByPhoneNumber(address: String): ContactSummary? {
                        lookupCalls.incrementAndGet()
                        return if (permissionGranted.get()) {
                            ContactSummary(
                                displayName = "Ananya Sharma",
                                phoneNumber = address,
                                photoThumbnailUri = "content://photo/1",
                            )
                        } else {
                            null
                        }
                    }

                    override fun searchContacts(
                        query: String,
                        limit: Int,
                    ): List<ContactSummary> = emptyList()

                    override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()
                }

            val loader =
                ContentResolverTelephonyInboxThreadLoader(
                    context = app,
                    accessGuard = guard,
                    ioDispatcher = Dispatchers.Unconfined,
                    contactsResolver = toggleableResolver,
                )

            val initial = loader.loadThreadsReadOnly()
            assertEquals("Ananya Sharma", initial.single().displayTitle)
            assertEquals(1, lookupCalls.get())

            permissionGranted.set(false)
            val patched = loader.markThreadReadInPlace(threadId = 10L)
            assertNotNull(patched)
            assertEquals(0, patched!!.single().unreadCount)
            assertEquals("+919820144510", patched.single().displayTitle)
            assertNull(patched.single().contactPhotoUri)
            assertEquals(1, lookupCalls.get())
        }

    private fun createAuthorizedGuard(context: Application): TelephonyAccessGuard =
        TelephonyAccessGuard(
            onboardingStateStore =
                object : OnboardingStateStore {
                    override val completionState =
                        MutableStateFlow<OnboardingCompletionState>(OnboardingCompletionState.Completed)

                    override suspend fun markOnboardingCompleted() = Unit

                    override suspend fun resetOnboarding() = Unit

                    override fun isOnboardingCompletedSync(): Boolean = true
                },
            smsRoleController =
                object : SmsRoleController {
                    override val packageName: String = context.packageName
                    override val sdkInt: Int = 34

                    override fun isSmsRoleAvailable(): Boolean = true

                    override fun isSmsRoleHeld(): Boolean = true

                    override fun isNotificationsPermissionGranted(): Boolean = true

                    override fun createRequestSmsRoleIntent(): Intent = Intent()

                    override fun createAppInfoSettingsIntent(): Intent = Intent()
                },
        )
}
