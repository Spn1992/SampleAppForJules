package com.mysmsapp.privatesms

import android.app.Application
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ShortcutManager
import android.net.Uri
import android.os.Build
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.room.Room
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.database.AppMetadataEntity
import com.mysmsapp.privatesms.core.database.BlockRuleEntity
import com.mysmsapp.privatesms.core.database.BlockRuleMatcher
import com.mysmsapp.privatesms.core.database.BlockRuleType
import com.mysmsapp.privatesms.core.database.InboxThreadSummaryEntity
import com.mysmsapp.privatesms.core.database.MessageMetaEntity
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import com.mysmsapp.privatesms.core.database.VaultMembershipResolver
import com.mysmsapp.privatesms.core.database.VaultPreRegisteredContactsStore
import com.mysmsapp.privatesms.core.database.VaultedThreadEntity
import com.mysmsapp.privatesms.core.model.InboxThreadSummary
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.SmsCategory
import com.mysmsapp.privatesms.core.telephony.ContactSummary
import com.mysmsapp.privatesms.core.telephony.ContactsResolver
import com.mysmsapp.privatesms.core.telephony.EmptyContactsResolver
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.xmlpull.v1.XmlPullParser

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN1334DirectShareTargetsTest {
    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ConversationShortcutManager.clearAllShortcuts(context)
    }

    @After
    fun tearDown() {
        ConversationShortcutManager.clearAllShortcuts(context)
    }

    @Test
    fun shortcutsXml_declaresDirectShareTargetForComposeSmsEntryActivityAndAllRequiredMimeTypes() {
        val parsed = parseShortcutsXml(context)
        assertTrue("Static passbook_add_cash shortcut must remain declared", "passbook_add_cash" in parsed.shortcutIds)
        assertEquals(1, parsed.shareTargets.size)
        val target = parsed.shareTargets.single()
        assertEquals(ComposeSmsEntryActivity::class.java.name, target.targetClass)
        assertEquals(
            setOf("text/plain", "image/*", "video/*", "audio/*"),
            target.mimeTypes,
        )
        assertEquals(setOf(DIRECT_SHARE_SHORTCUT_CATEGORY), target.categories)
    }

    @Test
    fun manifest_attachesShortcutsOnlyToDefaultLauncherAlias_andExposesComposeSendMimeTypes() {
        val pm = context.packageManager
        val defaultAliasInfo =
            pm.getActivityInfo(
                ComponentName(context.packageName, "com.mysmsapp.privatesms.LauncherDefaultAlias"),
                PackageManager.GET_META_DATA,
            )
        assertEquals(R.xml.shortcuts, defaultAliasInfo.metaData?.getInt("android.app.shortcuts", 0))

        val disguisedAliases =
            listOf(
                "com.mysmsapp.privatesms.LauncherCalculatorAlias",
                "com.mysmsapp.privatesms.LauncherNotesAlias",
                "com.mysmsapp.privatesms.LauncherWeatherAlias",
            )
        for (aliasClass in disguisedAliases) {
            val info =
                pm.getActivityInfo(
                    ComponentName(context.packageName, aliasClass),
                    PackageManager.GET_META_DATA or PackageManager.MATCH_DISABLED_COMPONENTS,
                )
            assertEquals("Disguised alias $aliasClass must omit @xml/shortcuts", 0, info.metaData?.getInt("android.app.shortcuts", 0) ?: 0)
        }

        val requiredTypes = listOf("text/plain", "image/jpeg", "video/mp4", "audio/mpeg")
        for (action in listOf(Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE)) {
            for (mimeType in requiredTypes) {
                val queryIntent = Intent(action).apply { type = mimeType }
                val matches = pm.queryIntentActivities(queryIntent, 0).map { it.activityInfo.name }
                assertTrue(
                    "ComposeSmsEntryActivity must handle $action for $mimeType",
                    ComposeSmsEntryActivity::class.java.name in matches,
                )
            }
        }
    }

    @Test
    @Config(sdk = [Build.VERSION_CODES.P])
    fun conversationShortcutManager_publishesLongLivedDirectShareShortcutsWithPersonAndCategory() {
        val now = 1_760_000_000_000L
        val threads =
            listOf(
                sampleSummary(threadId = 101L, sender = "+15551110101", title = "Alice", ts = now + 1_000L),
                sampleSummary(threadId = 102L, sender = "+15551110102", title = "Bob", ts = now + 2_000L),
            )
        val candidates =
            ConversationShortcutManager.selectCandidates(
                threads = threads,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )
        assertTrue(
            ConversationShortcutManager.syncDynamicShortcuts(
                context = context,
                candidates = candidates,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            ),
        )

        val shortcutManager = context.getSystemService(ShortcutManager::class.java)!!
        val published = shortcutManager.dynamicShortcuts
        assertEquals(2, published.size)
        val bobShortcut = published.first { it.shortLabel?.toString() == "Bob" }
        assertTrue(
            "Direct Share shortcut must declare DIRECT_SHARE_SHORTCUT_CATEGORY",
            DIRECT_SHARE_SHORTCUT_CATEGORY in bobShortcut.categories.orEmpty(),
        )
        assertFalse("Shortcut ID must not expose raw phone number", bobShortcut.id.contains("5551110102"))
        val extras = bobShortcut.extras
        assertNotNull("Direct Share shortcut extras must be populated", extras)
        assertTrue("Direct Share shortcut must be long-lived", extras?.getBoolean("extraLongLived", false) == true)
        assertEquals(1, extras?.getInt("extraPersonCount", 0))
        val personBundle = extras?.getPersistableBundle("extraPerson_1")
        assertNotNull("Direct Share shortcut must attach a Person descriptor", personBundle)
        assertEquals("Bob", personBundle?.getString("name"))
        assertEquals(bobShortcut.id, personBundle?.getString("key"))
    }

    @Test
    fun conversationShortcutManager_suppressesAndClearsShortcutsForDisguisedAliasAndDecoyMode() {
        val thread = sampleSummary(threadId = 201L, sender = "+15552220201", title = "Dana", ts = 1_760_000_000_000L)
        val candidates =
            ConversationShortcutManager.selectCandidates(
                threads = listOf(thread),
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            )
        assertTrue(
            ConversationShortcutManager.syncDynamicShortcuts(
                context = context,
                candidates = candidates,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
            ),
        )
        assertEquals(1, ShortcutManagerCompat.getDynamicShortcuts(context).size)

        assertTrue(
            ConversationShortcutManager
                .selectCandidates(
                    threads = listOf(thread),
                    isAppLockEnabled = false,
                    isAuthStateHydrated = true,
                    isDisguisedLauncherAliasActive = true,
                ).isEmpty(),
        )
        assertFalse(
            ConversationShortcutManager.syncDynamicShortcuts(
                context = context,
                candidates = candidates,
                isAppLockEnabled = false,
                isAuthStateHydrated = true,
                isDisguisedLauncherAliasActive = true,
            ),
        )
        assertTrue(ShortcutManagerCompat.getDynamicShortcuts(context).isEmpty())

        assertTrue(
            ConversationShortcutManager
                .selectCandidates(
                    threads = listOf(thread),
                    isAppLockEnabled = false,
                    isAuthStateHydrated = true,
                    isDecoyVaultActive = true,
                ).isEmpty(),
        )
    }

    @Test
    fun composeSmsEntryActivity_forwardsDirectShareShortcutIdWithValidatedAttachmentsAndReadGrants() {
        val shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(301L, "+15553330301"))
        val imageUri = Uri.parse("content://com.example.gallery/media/direct_share.jpg")
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_TEXT, "Sharing photo")
                putExtra(Intent.EXTRA_STREAM, imageUri)
                putExtra(ShortcutManagerCompat.EXTRA_SHORTCUT_ID, shortcutId)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(shareIntent).use {
            forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        }

        assertEquals(shortcutId, forwarded.getStringExtra(ComposeDestination.EXTRA_DIRECT_SHARE_SHORTCUT_ID))
        assertEquals("Sharing photo", forwarded.getStringExtra(ComposeDestination.EXTRA_BODY))
        assertEquals(listOf(imageUri.toString()), forwarded.getStringArrayListExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS))
        assertTrue((forwarded.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertEquals(imageUri, forwarded.clipData?.getItemAt(0)?.uri)

        val snapshot = requireNotNull(snapshotComposeIntentForValidation(forwarded))
        assertEquals(shortcutId, snapshot.directShareShortcutId)
        val draft = validateComposeIntentSnapshot(snapshot)
        assertEquals(shortcutId, draft.directShareShortcutId)
        assertEquals("", draft.recipients)
        assertEquals("Sharing photo", draft.body)
        assertEquals(listOf(imageUri.toString()), draft.attachmentUris)
    }

    @Test
    fun resolveDirectShareShortcutRecipient_resolvesEligibleThreadAfterAuthAndAppLockPass() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(sampleEntity(threadId = 401L, sender = "+15554440401", snippet = "Hey there", ts = now)),
                )
                val shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(401L, "+15554440401"))
                val resolved =
                    resolveDirectShareShortcutRecipient(
                        shortcutId = shortcutId,
                        policy = eligibleResolutionPolicy(),
                        sources = directShareSourcesFor(db),
                    )
                assertEquals("+15554440401", resolved)
            } finally {
                db.close()
            }
        }

    @Test
    fun resolveDirectShareShortcutRecipient_failsClosedForVaultedTrashedBlockedAndUnknownThreads() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                seedHiddenAndBlockedThreads(db, now)

                val sources = directShareSourcesFor(db)

                suspend fun resolve(id: String): String =
                    resolveDirectShareShortcutRecipient(
                        shortcutId = id,
                        policy = eligibleResolutionPolicy(),
                        sources = sources,
                    )

                assertEquals(
                    "+15555550501",
                    resolve(requireNotNull(ConversationShortcutManager.shortcutIdForConversation(501L, "+15555550501"))),
                )
                assertEquals("", resolve(requireNotNull(ConversationShortcutManager.shortcutIdForConversation(502L, "+15555550502"))))
                assertEquals("", resolve(requireNotNull(ConversationShortcutManager.shortcutIdForConversation(503L, "+1 (555) 555-0503"))))
                assertEquals("", resolve(requireNotNull(ConversationShortcutManager.shortcutIdForConversation(504L, "+15555550504"))))
                assertEquals("", resolve(requireNotNull(ConversationShortcutManager.shortcutIdForConversation(505L, "SPAM-BLOCKED"))))
                assertEquals("", resolve("chat_deadbeefcafebabe"))
                assertEquals("", resolve("conv_deadbeefcafebabe"))
            } finally {
                db.close()
            }
        }

    @Test
    fun resolveDirectShareShortcutRecipient_failsClosedWhenAuthUnhydratedLockedDecoyDisguisedOrCorrupt() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(sampleEntity(threadId = 601L, sender = "+15556660601", snippet = "Hello", ts = now)),
                )
                val shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(601L, "+15556660601"))
                val suppressedPolicies =
                    listOf(
                        eligibleResolutionPolicy().copy(isAuthStateHydrated = false),
                        eligibleResolutionPolicy().copy(isAppLocked = true),
                        eligibleResolutionPolicy().copy(isAppLockEnabled = true),
                        eligibleResolutionPolicy().copy(hasPinStorageReadError = true),
                        eligibleResolutionPolicy().copy(isDecoyVaultActive = true),
                        eligibleResolutionPolicy().copy(isDisguisedLauncherAliasActive = true),
                    )
                val sources = directShareSourcesFor(db)
                for (policy in suppressedPolicies) {
                    val resolved =
                        resolveDirectShareShortcutRecipient(
                            shortcutId = shortcutId,
                            policy = policy,
                            sources = sources,
                        )
                    assertEquals("Expected fail-closed empty recipient for $policy", "", resolved)
                }

                db.appMetadataDao().upsert(
                    AppMetadataEntity(
                        metadataKey = VaultPreRegisteredContactsStore.KEY_VAULT_PRE_REGISTERED_CONTACTS,
                        metadataValue = "{corrupt-json",
                        createdAtEpochMillis = now,
                        updatedAtEpochMillis = now,
                    ),
                )
                val corruptedResult =
                    resolveDirectShareShortcutRecipient(
                        shortcutId = shortcutId,
                        policy = eligibleResolutionPolicy(),
                        sources = sources,
                    )
                assertEquals("Corrupted vault metadata must fail closed", "", corruptedResult)
            } finally {
                db.close()
            }
        }

    @Test
    @Suppress("LongMethod")
    fun resolveDirectShareShortcutRecipient_exemptsSavedContactFromBodyRules_andFailsClosedForUnsavedOrExplicitSender() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                val savedSender = "+15557770701"
                val unsavedSender = "+15557770702"
                val explicitBlockedSavedSender = "+15557770703"
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(
                        sampleEntity(threadId = 701L, sender = savedSender, snippet = "Need an instant loan?", ts = now),
                        sampleEntity(threadId = 702L, sender = unsavedSender, snippet = "Need an instant loan?", ts = now),
                        sampleEntity(threadId = 703L, sender = explicitBlockedSavedSender, snippet = "Hello", ts = now),
                    ),
                )
                db.blockRuleDao().upsertRulesInTransaction(
                    listOf(
                        BlockRuleEntity(
                            ruleId = "kw-loan",
                            ruleType = BlockRuleType.KEYWORD.name,
                            pattern = "instant loan",
                            normalizedPattern = "instant loan",
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                        BlockRuleEntity(
                            ruleId = "sender-explicit",
                            ruleType = BlockRuleType.SENDER.name,
                            pattern = explicitBlockedSavedSender,
                            normalizedPattern = explicitBlockedSavedSender,
                            createdAtEpochMillis = now,
                            updatedAtEpochMillis = now,
                        ),
                    ),
                )
                val fakeContacts =
                    object : ContactsResolver {
                        override fun hasReadContactsPermission(): Boolean = true

                        override fun lookupByPhoneNumber(address: String): ContactSummary? =
                            if (address == savedSender || address == explicitBlockedSavedSender) {
                                ContactSummary(displayName = "Saved", phoneNumber = address)
                            } else {
                                null
                            }

                        override fun searchContacts(
                            query: String,
                            limit: Int,
                        ): List<ContactSummary> = emptyList()

                        override fun resolveContactFromPickedUri(contactUri: Uri): List<ContactSummary> = emptyList()

                        override fun resolveSavedContactStatus(addresses: Collection<String>): Map<String, Boolean> =
                            addresses.distinct().associateWith { addr ->
                                addr == savedSender || addr == explicitBlockedSavedSender
                            }
                    }
                val sources = directShareSourcesFor(db, contactsResolver = fakeContacts)

                assertEquals(
                    savedSender,
                    resolveDirectShareShortcutRecipient(
                        shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(701L, savedSender)),
                        policy = eligibleResolutionPolicy(),
                        sources = sources,
                    ),
                )
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient(
                        shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(702L, unsavedSender)),
                        policy = eligibleResolutionPolicy(),
                        sources = sources,
                    ),
                )
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient(
                        shortcutId =
                            requireNotNull(ConversationShortcutManager.shortcutIdForConversation(703L, explicitBlockedSavedSender)),
                        policy = eligibleResolutionPolicy(),
                        sources = sources,
                    ),
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun resolveDirectShareShortcutRecipient_resolvesGroupMmsParticipantsAndExcludesSelfNumbers() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(
                        sampleEntity(
                            threadId = 701L,
                            sender = "+15557770701",
                            snippet = "See you all at 7",
                            ts = now,
                            latestMessageIsMms = true,
                        ),
                    ),
                )
                val shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(701L, "+15557770701"))
                val sources =
                    directShareSourcesFor(
                        db = db,
                        threadParticipantsLoader = { threadId ->
                            assertEquals(701L, threadId)
                            listOf(
                                "+15557770701",
                                "+1 (555) 777-0702",
                                "+15550009999",
                                "+1 (555) 777-0701",
                                "+15557770703",
                            )
                        },
                        selfNumbersProvider = { listOf("(555) 000-9999") },
                    )
                val resolved =
                    resolveDirectShareShortcutRecipient(
                        shortcutId = shortcutId,
                        policy = eligibleResolutionPolicy(),
                        sources = sources,
                    )
                assertEquals("+15557770701, +1 (555) 777-0702, +15557770703", resolved)
            } finally {
                db.close()
            }
        }

    @Test
    fun resolveDirectShareShortcutRecipient_preservesOneToOneSmsAndMmsParity() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(
                        sampleEntity(
                            threadId = 711L,
                            sender = "+15557770711",
                            snippet = "1:1 SMS",
                            ts = now,
                            latestMessageIsMms = false,
                        ),
                        sampleEntity(
                            threadId = 712L,
                            sender = "+15557770712",
                            snippet = "1:1 MMS",
                            ts = now + 1_000L,
                            latestMessageIsMms = true,
                        ),
                    ),
                )
                var loaderCalls = 0
                val sources =
                    directShareSourcesFor(
                        db = db,
                        threadParticipantsLoader = { threadId ->
                            loaderCalls += 1
                            assertEquals(712L, threadId)
                            listOf("+15557770712", "+15550009999")
                        },
                        selfNumbersProvider = { listOf("+15550009999") },
                    )
                val smsShortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(711L, "+15557770711"))
                assertEquals(
                    "+15557770711",
                    resolveDirectShareShortcutRecipient(smsShortcutId, eligibleResolutionPolicy(), sources),
                )
                assertEquals("1:1 SMS must not query MMS participants", 0, loaderCalls)

                val mmsShortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(712L, "+15557770712"))
                assertEquals(
                    "+15557770712",
                    resolveDirectShareShortcutRecipient(mmsShortcutId, eligibleResolutionPolicy(), sources),
                )
                assertEquals(1, loaderCalls)
            } finally {
                db.close()
            }
        }

    @Test
    fun resolveDirectShareShortcutRecipient_failsClosedOnMmsParticipantLookupErrorOrEmptyResult() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                db.inboxThreadSummaryDao().upsertAll(
                    listOf(
                        sampleEntity(
                            threadId = 721L,
                            sender = "+15557770721",
                            snippet = "Group photo",
                            ts = now,
                            latestMessageIsMms = true,
                        ),
                    ),
                )
                val shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(721L, "+15557770721"))

                val failingSources =
                    directShareSourcesFor(
                        db = db,
                        threadParticipantsLoader = { throw SecurityException("Telephony read denied") },
                    )
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient(shortcutId, eligibleResolutionPolicy(), failingSources),
                )

                val emptySources =
                    directShareSourcesFor(
                        db = db,
                        threadParticipantsLoader = { emptyList() },
                    )
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient(shortcutId, eligibleResolutionPolicy(), emptySources),
                )

                val selfOnlySources =
                    directShareSourcesFor(
                        db = db,
                        threadParticipantsLoader = { listOf("+15550009999") },
                        selfNumbersProvider = { listOf("+15550009999") },
                    )
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient(shortcutId, eligibleResolutionPolicy(), selfOnlySources),
                )

                val missingLoaderSources = directShareSourcesFor(db = db)
                assertEquals(
                    "",
                    resolveDirectShareShortcutRecipient(shortcutId, eligibleResolutionPolicy(), missingLoaderSources),
                )
            } finally {
                db.close()
            }
        }

    @Test
    fun resolveDirectShareShortcutRecipient_rejectsGroupMmsWhenAnyMemberIsVaultedTrashedOrBlocked() =
        runBlocking {
            val db = Room.inMemoryDatabaseBuilder(context, PrivateSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val now = 1_760_000_000_000L
                seedHiddenAndBlockedThreads(db, now)
                seedGroupMmsGuardThreads(db, now)
                val participantsByThread =
                    mapOf(
                        731L to listOf("+15557770731", "+1 (555) 555-0503"),
                        732L to listOf("+15557770732", "+15555550504"),
                        733L to listOf("+15557770733", "SPAM-BLOCKED"),
                    )
                val sources =
                    directShareSourcesFor(
                        db = db,
                        threadParticipantsLoader = { threadId -> participantsByThread[threadId].orEmpty() },
                    )
                val cases =
                    listOf(
                        Triple(731L, "+15557770731", "vaulted"),
                        Triple(732L, "+15557770732", "trashed"),
                        Triple(733L, "+15557770733", "blocked"),
                    )
                for ((threadId, sender, label) in cases) {
                    val shortcutId = requireNotNull(ConversationShortcutManager.shortcutIdForConversation(threadId, sender))
                    assertEquals(
                        "Group MMS with $label member must fail closed",
                        "",
                        resolveDirectShareShortcutRecipient(shortcutId, eligibleResolutionPolicy(), sources),
                    )
                }
            } finally {
                db.close()
            }
        }
}

private data class ParsedShareTarget(
    val targetClass: String,
    val mimeTypes: Set<String>,
    val categories: Set<String>,
)

private data class ParsedShortcutsXml(
    val shortcutIds: Set<String>,
    val shareTargets: List<ParsedShareTarget>,
)

private class ShortcutsXmlParseState {
    val shortcutIds = linkedSetOf<String>()
    val shareTargets = mutableListOf<ParsedShareTarget>()
    var currentTargetClass: String? = null
    val currentMimeTypes = linkedSetOf<String>()
    val currentCategories = linkedSetOf<String>()

    fun onStartTag(
        xml: XmlPullParser,
        androidNs: String,
    ) {
        when (xml.name) {
            "shortcut" -> xml.getAttributeValue(androidNs, "shortcutId")?.let(shortcutIds::add)
            "share-target" -> {
                currentTargetClass = xml.getAttributeValue(androidNs, "targetClass").orEmpty()
                currentMimeTypes.clear()
                currentCategories.clear()
            }
            "data" ->
                currentTargetClass?.let {
                    xml.getAttributeValue(androidNs, "mimeType")?.let(currentMimeTypes::add)
                }
            "category" ->
                currentTargetClass?.let {
                    xml.getAttributeValue(androidNs, "name")?.let(currentCategories::add)
                }
        }
    }

    fun onEndTag(tagName: String) {
        val targetClass = currentTargetClass
        if (tagName == "share-target" && targetClass != null) {
            shareTargets.add(
                ParsedShareTarget(
                    targetClass = targetClass,
                    mimeTypes = currentMimeTypes.toSet(),
                    categories = currentCategories.toSet(),
                ),
            )
            currentTargetClass = null
        }
    }
}

private fun parseShortcutsXml(context: Context): ParsedShortcutsXml {
    val androidNs = "http://schemas.android.com/apk/res/android"
    val state = ShortcutsXmlParseState()
    context.resources.getXml(R.xml.shortcuts).use { xml ->
        var event = xml.eventType
        while (event != XmlPullParser.END_DOCUMENT) {
            when (event) {
                XmlPullParser.START_TAG -> state.onStartTag(xml, androidNs)
                XmlPullParser.END_TAG -> state.onEndTag(xml.name)
            }
            event = xml.next()
        }
    }
    return ParsedShortcutsXml(shortcutIds = state.shortcutIds, shareTargets = state.shareTargets)
}

private fun directShareSourcesFor(
    db: PrivateSmsDatabase,
    contactsResolver: ContactsResolver = EmptyContactsResolver,
    threadParticipantsLoader: (suspend (Long) -> List<String>)? = null,
    selfNumbersProvider: (() -> Collection<String>)? = null,
): DirectShareLookupSources =
    DirectShareLookupSources(
        inboxThreadSummaryDaoProvider = { db.inboxThreadSummaryDao() },
        vaultTrashDaoProvider = { db.vaultTrashDao() },
        blockRuleMatcherProvider = { BlockRuleMatcher(db.blockRuleDao(), db.trustedSenderDao()) },
        vaultMembershipResolverProvider = { VaultMembershipResolver(db.vaultTrashDao(), db.appMetadataDao()) },
        contactsResolverProvider = { contactsResolver },
        threadParticipantsLoader = threadParticipantsLoader,
        selfNumbersProvider = selfNumbersProvider,
    )

private fun eligibleResolutionPolicy(): DirectShareResolutionPolicy =
    DirectShareResolutionPolicy(
        isAuthStateHydrated = true,
        isAppLocked = false,
        isAppLockEnabled = false,
        hasPinStorageReadError = false,
        isDecoyVaultActive = false,
        isDisguisedLauncherAliasActive = false,
    )

private suspend fun seedHiddenAndBlockedThreads(
    db: PrivateSmsDatabase,
    now: Long,
) {
    db.inboxThreadSummaryDao().upsertAll(
        listOf(
            sampleEntity(threadId = 501L, sender = "+15555550501", snippet = "Eligible", ts = now + 1_000L),
            sampleEntity(threadId = 502L, sender = "+15555550502", snippet = "Vaulted ID", ts = now + 2_000L),
            sampleEntity(threadId = 503L, sender = "+1 (555) 555-0503", snippet = "Pre-registered Vault", ts = now + 3_000L),
            sampleEntity(threadId = 504L, sender = "+15555550504", snippet = "Trashed", ts = now + 4_000L),
            sampleEntity(threadId = 505L, sender = "SPAM-BLOCKED", snippet = "Blocked", ts = now + 5_000L),
        ),
    )
    db.vaultTrashDao().upsertVaultedThread(
        VaultedThreadEntity(threadId = 502L, normalizedAddressKey = "+15555550502", lockedAtMillis = now),
    )
    VaultPreRegisteredContactsStore(db.appMetadataDao()).registerContact("+15555550503", "Vault Contact", now)
    db.vaultTrashDao().insertMessageMeta(
        MessageMetaEntity(
            protocol = MessageProtocol.SMS,
            providerMessageId = 5040L,
            threadId = 504L,
            address = "+15555550504",
            displayTitle = "+15555550504",
            previewSummary = "Trashed",
            isRead = false,
            timestampMillis = now,
            storageState = MessageStorageState.TRASH_OWNED,
            createdAtMillis = now,
            updatedAtMillis = now,
        ),
    )
    db.blockRuleDao().upsertRule(
        BlockRuleEntity(
            ruleId = "block-505",
            ruleType = BlockRuleType.SENDER.name,
            pattern = "SPAM-BLOCKED",
            normalizedPattern = "spam-blocked",
            createdAtEpochMillis = now,
            updatedAtEpochMillis = now,
        ),
    )
}

private suspend fun seedGroupMmsGuardThreads(
    db: PrivateSmsDatabase,
    now: Long,
) {
    db.inboxThreadSummaryDao().upsertAll(
        listOf(
            sampleEntity(731L, "+15557770731", "Group with vaulted member", now + 10_000L, latestMessageIsMms = true),
            sampleEntity(732L, "+15557770732", "Group with trashed member", now + 11_000L, latestMessageIsMms = true),
            sampleEntity(733L, "+15557770733", "Group with blocked member", now + 12_000L, latestMessageIsMms = true),
        ),
    )
}

private fun sampleSummary(
    threadId: Long,
    sender: String,
    title: String,
    ts: Long,
): InboxThreadSummary =
    InboxThreadSummary(
        threadKey = "thread:$threadId",
        threadId = threadId,
        senderAddress = sender,
        displayTitle = title,
        avatarInitials = title.take(2).uppercase(),
        snippet = "Snippet $threadId",
        timestampEpochMs = ts,
        formattedTimestamp = "10:00 AM",
        category = SmsCategory.PERSONAL,
        unreadCount = 1,
        isMms = false,
        isPinned = false,
        isArchived = false,
    )

private fun sampleEntity(
    threadId: Long,
    sender: String,
    snippet: String,
    ts: Long,
    latestMessageIsMms: Boolean = false,
): InboxThreadSummaryEntity =
    InboxThreadSummaryEntity(
        threadKey = "thread:$threadId",
        threadId = threadId,
        latestMessageRowId = threadId * 10L,
        latestMessageIsMms = latestMessageIsMms,
        senderAddress = sender,
        snippet = snippet,
        timestampEpochMs = ts,
        latestMessageIsRead = true,
        subId = 1,
        mmsDownloadState = "NONE",
        unreadCount = 0,
        isOtp = false,
        hasAutoPayNotice = false,
        category = SmsCategory.PERSONAL.name,
        updatedAtEpochMs = ts,
    )
