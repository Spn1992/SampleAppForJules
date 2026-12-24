package com.mysmsapp.privatesms

import android.app.Application
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Looper
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.feature.compose.ComposeDestination
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [Build.VERSION_CODES.UPSIDE_DOWN_CAKE])
class WaveN475ComposeAttachmentHandoffTokenTest {
    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun unsolicitedExternalIntent_withListAttachmentExtra_withoutToken_stripsAttachmentsAndGrants() {
        val unsolicitedWithoutFlags =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, "+15550100")
                putExtra(ComposeDestination.EXTRA_BODY, "External body")
                putStringArrayListExtra(
                    ComposeDestination.EXTRA_ATTACHMENT_URIS,
                    arrayListOf(
                        "content://media/external/images/media/1",
                        "content://com.android.providers.downloads.documents/document/42",
                    ),
                )
            }

        val snapshotWithoutFlags = requireNotNull(snapshotComposeIntentForValidation(unsolicitedWithoutFlags))
        assertTrue(snapshotWithoutFlags.rawAttachmentUris.isEmpty())
        assertFalse(snapshotWithoutFlags.shouldTakePersistableReadGrants)
        val draftWithoutFlags = validateComposeIntentSnapshot(snapshotWithoutFlags)
        assertEquals("+15550100", draftWithoutFlags.recipients)
        assertEquals("External body", draftWithoutFlags.body)
        assertTrue(draftWithoutFlags.attachmentUris.isEmpty())

        val unsolicitedWithGrantFlags =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_RECIPIENTS, "+15550101")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                putStringArrayListExtra(
                    ComposeDestination.EXTRA_ATTACHMENT_URIS,
                    arrayListOf("content://media/external/images/media/2"),
                )
            }

        val snapshotWithFlags = requireNotNull(snapshotComposeIntentForValidation(unsolicitedWithGrantFlags))
        assertTrue(snapshotWithFlags.rawAttachmentUris.isEmpty())
        assertFalse(snapshotWithFlags.shouldTakePersistableReadGrants)
    }

    @Test
    fun unsolicitedExternalIntent_withEncodedAttachmentExtra_withoutToken_stripsAttachmentsAndGrants() {
        val encoded =
            ComposeDestination.encodeAttachmentUris(
                listOf(
                    "content://media/external/images/media/10",
                    "content://com.example.docs/file/99",
                ),
            )
        val unsolicitedEncoded =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS, encoded)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }

        val snapshot = requireNotNull(snapshotComposeIntentForValidation(unsolicitedEncoded))
        assertTrue(snapshot.rawAttachmentUris.isEmpty())
        assertFalse(snapshot.shouldTakePersistableReadGrants)
        val draft = validateComposeIntentSnapshot(snapshot)
        assertTrue(draft.attachmentUris.isEmpty())
    }

    @Test
    fun unsolicitedExternalIntent_withStreamAndClipData_withoutToken_stripsAttachmentsAndGrants() {
        val uri = Uri.parse("content://com.example.gallery/media/private_photo.jpg")
        val unsolicitedStream =
            Intent(context, MainActivity::class.java).apply {
                action = Intent.ACTION_SEND
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putExtra(Intent.EXTRA_STREAM, uri)
                clipData = ClipData.newRawUri("Shared", uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }

        val snapshot = requireNotNull(snapshotComposeIntentForValidation(unsolicitedStream))
        assertTrue(snapshot.rawAttachmentUris.isEmpty())
        assertFalse(snapshot.shouldTakePersistableReadGrants)
        val draft = validateComposeIntentSnapshot(snapshot)
        assertTrue(draft.attachmentUris.isEmpty())
    }

    @Test
    fun composeAttachmentToken_failsClosedOnReuse_andOnExpiry_andOnWrongKind() {
        val authorizedIntent =
            BubbleMainActivityHandoff.createForwardIntent(
                context = context,
                body = "Forwarded photo",
                attachmentUris = listOf("content://com.example.gallery/media/photo.jpg"),
            )
        assertTrue(authorizedIntent.hasExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))

        // First consumption succeeds
        val firstSnapshot = requireNotNull(snapshotComposeIntentForValidation(authorizedIntent))
        val firstDraft = validateComposeIntentSnapshot(firstSnapshot)
        assertEquals(listOf("content://com.example.gallery/media/photo.jpg"), firstDraft.attachmentUris)

        // Second consumption (token reuse) fails closed
        val replayedSnapshot = requireNotNull(snapshotComposeIntentForValidation(authorizedIntent))
        assertTrue(replayedSnapshot.rawAttachmentUris.isEmpty())
        assertFalse(replayedSnapshot.shouldTakePersistableReadGrants)

        // Wrong token kind (BLOCKING token) fails closed
        val blockingIntent =
            BubbleMainActivityHandoff.createBlockingIntent(
                context = context,
                sender = "+15550199",
            )
        val wrongKindToken = requireNotNull(blockingIntent.getStringExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))
        val forgedWithBlockingToken =
            Intent(context, MainActivity::class.java).apply {
                putExtra(ComposeDestination.EXTRA_OPEN_COMPOSE, true)
                putStringArrayListExtra(
                    ComposeDestination.EXTRA_ATTACHMENT_URIS,
                    arrayListOf("content://com.example.gallery/media/forged.jpg"),
                )
                putExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN, wrongKindToken)
            }
        val wrongKindSnapshot = requireNotNull(snapshotComposeIntentForValidation(forgedWithBlockingToken))
        assertTrue(wrongKindSnapshot.rawAttachmentUris.isEmpty())
        assertFalse(wrongKindSnapshot.shouldTakePersistableReadGrants)

        // Expired token fails closed
        var fakeNow = 5_000_000L
        val originalClock = BubbleMainActivityHandoff.nowMillisProvider
        try {
            BubbleMainActivityHandoff.nowMillisProvider = { fakeNow }
            val expiringIntent =
                BubbleMainActivityHandoff
                    .createForwardIntent(
                        context = context,
                        body = "Expiring forward",
                        attachmentUris = listOf("content://com.example.gallery/media/expiring.jpg"),
                    ).apply {
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
                    }
            fakeNow += 120_000L
            val expiredSnapshot = requireNotNull(snapshotComposeIntentForValidation(expiringIntent))
            assertTrue(expiredSnapshot.rawAttachmentUris.isEmpty())
            assertFalse(expiredSnapshot.shouldTakePersistableReadGrants)
        } finally {
            BubbleMainActivityHandoff.nowMillisProvider = originalClock
        }
    }

    @Test
    fun composeSmsEntryActivity_issuesSingleUseToken_andMainActivityNewIntentClearsExtras() {
        val imageUri = Uri.parse("content://com.example.gallery/media/authorized_share.jpg")
        val shareIntent =
            Intent(Intent.ACTION_SEND).apply {
                type = "image/jpeg"
                putExtra(Intent.EXTRA_STREAM, imageUri)
                putExtra(Intent.EXTRA_TEXT, "Authorized share")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION)
            }

        lateinit var forwarded: Intent
        ActivityScenario.launch<ComposeSmsEntryActivity>(shareIntent).use {
            shadowOf(Looper.getMainLooper()).idle()
            forwarded = requireNotNull(shadowOf(context as Application).nextStartedActivity)
        }

        assertTrue(forwarded.hasExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))
        val snapshot = requireNotNull(snapshotComposeIntentForValidation(forwarded))
        assertEquals(listOf(imageUri.toString()), snapshot.rawAttachmentUris)
        assertTrue(snapshot.shouldTakePersistableReadGrants)

        // Replay of the same forwarded intent fails closed
        val replayed = requireNotNull(snapshotComposeIntentForValidation(forwarded))
        assertTrue(replayed.rawAttachmentUris.isEmpty())
        assertFalse(replayed.shouldTakePersistableReadGrants)

        // MainActivity.onNewIntent clears compose, stream, clipData, and handoff token extras
        val controller = Robolectric.buildActivity(MainActivity::class.java)
        controller.create()
        try {
            val warmIntent =
                BubbleMainActivityHandoff
                    .createForwardIntent(
                        context = context,
                        body = "Warm forward",
                        attachmentUris = listOf(imageUri.toString()),
                    ).apply {
                        putExtra(Intent.EXTRA_STREAM, imageUri)
                        clipData = ClipData.newRawUri("Shared", imageUri)
                    }
            controller.newIntent(warmIntent)
            assertFalse(warmIntent.hasExtra(ComposeDestination.EXTRA_OPEN_COMPOSE))
            assertFalse(warmIntent.hasExtra(ComposeDestination.EXTRA_ATTACHMENT_URIS))
            assertFalse(warmIntent.hasExtra(Intent.EXTRA_STREAM))
            assertNull(warmIntent.clipData)
            assertFalse(warmIntent.hasExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun textOnlyComposeLaunchers_continueToWorkWithoutAttachmentHandoffToken() {
        val widgetIntent = InboxUnreadWidgetRenderer.buildComposeIntent(context)
        assertFalse(widgetIntent.hasExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))
        val widgetSnapshot = snapshotComposeIntentForValidation(widgetIntent)
        assertNotNull(widgetSnapshot)
        val widgetDraft = validateComposeIntentSnapshot(widgetSnapshot!!)
        assertTrue(widgetDraft.attachmentUris.isEmpty())

        val recipientIntent = BubbleMainActivityHandoff.createComposeToRecipientIntent(context, "+15550123")
        assertFalse(recipientIntent.hasExtra(BubbleMainActivityHandoff.EXTRA_HANDOFF_TOKEN))
        val recipientSnapshot = snapshotComposeIntentForValidation(recipientIntent)
        assertNotNull(recipientSnapshot)
        val recipientDraft = validateComposeIntentSnapshot(recipientSnapshot!!)
        assertEquals("+15550123", recipientDraft.recipients)
        assertTrue(recipientDraft.attachmentUris.isEmpty())
    }
}
