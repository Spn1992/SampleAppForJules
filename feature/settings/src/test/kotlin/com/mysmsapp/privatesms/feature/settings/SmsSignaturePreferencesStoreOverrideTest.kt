package com.mysmsapp.privatesms.feature.settings

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.common.ConversationSignatureOverride
import com.mysmsapp.privatesms.core.common.SmsSignatureResolver
import com.mysmsapp.privatesms.core.database.PrivateSmsDatabase
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmsSignaturePreferencesStoreOverrideTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var store: SmsSignaturePreferencesStore

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        store = SmsSignaturePreferencesStore(db.appMetadataDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `conversation overrides persist in AppMetadataDao and delete key on Inherit`() =
        runBlocking {
            val threadKey = "thread:42"
            val metadataKey = SmsSignatureResolver.threadSignatureKey(threadKey)

            assertEquals(ConversationSignatureOverride.Inherit, store.loadConversationOverride(threadKey))
            assertNull(db.appMetadataDao().getByKey(metadataKey))

            store.setConversationOverride(threadKey, ConversationSignatureOverride.Disabled, nowMillis = 1_000L)
            assertNotNull(db.appMetadataDao().getByKey(metadataKey))
            assertEquals(ConversationSignatureOverride.Disabled, store.loadConversationOverride(threadKey))

            store.setConversationOverride(
                threadKey,
                ConversationSignatureOverride.Custom("  -- Best, Alex  "),
                nowMillis = 2_000L,
            )
            assertEquals(
                ConversationSignatureOverride.Custom("-- Best, Alex"),
                store.loadConversationOverride(threadKey),
            )

            // Inherit removes the metadata key so app_metadata stays compact
            store.setConversationOverride(threadKey, ConversationSignatureOverride.Inherit, nowMillis = 3_000L)
            assertNull(db.appMetadataDao().getByKey(metadataKey))
            assertEquals(ConversationSignatureOverride.Inherit, store.loadConversationOverride(threadKey))
        }

    @Test
    fun `blank custom override trims to Disabled and blank threadKey is ignored`() =
        runBlocking {
            val shortCodeKey = "sender:56767"
            store.setConversationOverride(
                shortCodeKey,
                ConversationSignatureOverride.Custom("   "),
                nowMillis = 1_000L,
            )
            assertEquals(
                ConversationSignatureOverride.Disabled,
                store.loadConversationOverride(shortCodeKey),
            )

            store.setConversationOverride("   ", ConversationSignatureOverride.Disabled, nowMillis = 2_000L)
            assertEquals(ConversationSignatureOverride.Inherit, store.loadConversationOverride("   "))
        }
}
