package com.mysmsapp.privatesms.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mysmsapp.privatesms.core.model.MessageProtocol
import com.mysmsapp.privatesms.core.model.MessageStorageState
import com.mysmsapp.privatesms.core.model.MmsPduHeader
import com.mysmsapp.privatesms.core.model.SmsEnvelope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class WaveN61VaultProjectionDaoTest {
    private lateinit var db: PrivateSmsDatabase
    private lateinit var dao: VaultTrashDao

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = PrivateSmsDatabase.buildInMemoryForTest(context)
        dao = db.vaultTrashDao()
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun archivedSmsSearchTextProjection_handlesEmptyUnicodeAndOver500Ids() =
        runTest {
            assertTrue(dao.getArchivedSmsSearchTextByIds(emptyList()).isEmpty())

            val ids =
                (1..515).map { idx ->
                    seedArchivedSms(
                        index = idx,
                        subject = if (idx % 2 == 0) "Résumé #$idx" else null,
                        body = "Café secret body $idx 東京",
                    )
                }

            val projections = dao.getArchivedSmsSearchTextByIds(ids)
            assertEquals(515, projections.size)
            val byId = projections.associateBy { it.messageMetaId }
            val evenSample = byId.getValue(ids[1])
            assertEquals("+919800000002", evenSample.address)
            assertEquals("Résumé #2", evenSample.subject)
            assertEquals("Café secret body 2 東京", evenSample.body)
            val oddSample = byId.getValue(ids[0])
            assertEquals(null, oddSample.subject)
        }

    @Test
    fun archivedMmsSearchProjections_filterEmptySubjectsAndNonTextPartsInSql() =
        runTest {
            assertTrue(dao.getArchivedMmsSubjectsByIds(emptyList()).isEmpty())
            assertTrue(dao.getArchivedMmsTextPartsByIds(emptyList()).isEmpty())

            val mmsWithSubjectAndParts =
                seedArchivedMmsWithParts(
                    index = 1,
                    subject = "Confidential Lab Report",
                    parts =
                        listOf(
                            partSpec(seqOrder = 0, contentType = "application/smil", textContent = "<smil>ignored</smil>"),
                            partSpec(seqOrder = 1, contentType = "TEXT/PLAIN", textContent = "First line résumé"),
                            partSpec(seqOrder = 2, contentType = "image/jpeg", textContent = "binary-stub-must-be-excluded"),
                            partSpec(seqOrder = 3, contentType = "application/pdf", textContent = "pdf-stub-must-be-excluded"),
                            partSpec(seqOrder = 4, contentType = "text/plain", textContent = ""),
                            partSpec(seqOrder = 5, contentType = "text/plain", textContent = null),
                            partSpec(seqOrder = 6, contentType = "Text/Plain", textContent = "Second line 東京"),
                        ),
                )
            val mmsWithEmptySubject =
                seedArchivedMmsWithParts(
                    index = 2,
                    subject = "",
                    parts =
                        listOf(
                            partSpec(seqOrder = 0, contentType = "image/png", textContent = "ignored"),
                        ),
                )
            val mmsWithNullSubject =
                seedArchivedMmsWithParts(
                    index = 3,
                    subject = null,
                    parts =
                        listOf(
                            partSpec(seqOrder = 0, contentType = "text/plain", textContent = "Only text part"),
                        ),
                )

            val allIds = listOf(mmsWithSubjectAndParts, mmsWithEmptySubject, mmsWithNullSubject)
            val subjects = dao.getArchivedMmsSubjectsByIds(allIds)
            assertEquals(
                listOf(ArchivedMmsSubjectProjection(mmsWithSubjectAndParts, "Confidential Lab Report")),
                subjects,
            )

            val textParts = dao.getArchivedMmsTextPartsByIds(allIds)
            assertEquals(
                listOf(
                    ArchivedMmsTextPartProjection(mmsWithSubjectAndParts, "First line résumé"),
                    ArchivedMmsTextPartProjection(mmsWithSubjectAndParts, "Second line 東京"),
                    ArchivedMmsTextPartProjection(mmsWithNullSubject, "Only text part"),
                ),
                textParts,
            )
        }

    @Test
    fun archivedMmsSearchProjections_chunkOver500Ids() =
        runTest {
            val ids =
                (1..510).map { idx ->
                    seedArchivedMmsWithParts(
                        index = idx,
                        subject = "Sub $idx",
                        parts =
                            listOf(
                                partSpec(seqOrder = 0, contentType = "text/plain", textContent = "Text $idx"),
                                partSpec(seqOrder = 1, contentType = "image/jpeg", textContent = null),
                            ),
                    )
                }

            val subjects = dao.getArchivedMmsSubjectsByIds(ids)
            val textParts = dao.getArchivedMmsTextPartsByIds(ids)
            assertEquals(510, subjects.size)
            assertEquals(510, textParts.size)
            assertEquals(ids.toSet(), subjects.map { it.messageMetaId }.toSet())
            assertEquals(ids.toSet(), textParts.map { it.messageMetaId }.toSet())
        }

    @Test
    @Suppress("LongMethod")
    fun observeAllHiddenMessageInventoryProjections_returnsOnlyVaultAndTrashRowsWithProjectedFields() =
        runTest {
            val providerId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 1L,
                        address = "+919800000001",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = 10L,
                        storageState = MessageStorageState.PROVIDER_BACKED,
                        timestampMillis = 1_750_000_000_100L,
                        isRead = true,
                        displayTitle = "Inbox Sender",
                        previewSummary = "Should be excluded",
                        createdAtMillis = 1_750_000_000_100L,
                        updatedAtMillis = 1_750_000_000_100L,
                    ),
                )
            val vaultId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 2L,
                        address = "+919800000002",
                        protocol = MessageProtocol.MMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_750_000_000_200L,
                        isRead = true,
                        displayTitle = "Private Doctor",
                        previewSummary = "Large preview summary not projected",
                        attachmentCount = 2,
                        mmsPhotoCount = 1,
                        createdAtMillis = 1_750_000_000_200L,
                        updatedAtMillis = 1_750_000_000_200L,
                    ),
                )
            val trashId =
                dao.insertMessageMeta(
                    MessageMetaEntity(
                        threadId = 3L,
                        address = "+919800000003",
                        protocol = MessageProtocol.SMS,
                        providerMessageId = null,
                        storageState = MessageStorageState.TRASH_OWNED,
                        originBeforeTrash = MessageStorageState.VAULT_OWNED,
                        timestampMillis = 1_750_000_000_300L,
                        isRead = false,
                        displayTitle = "Trashed Vault Item",
                        previewSummary = "Also not projected",
                        trashedAtMillis = 1_750_000_000_400L,
                        purgeEligibleAtMillis = 1_750_000_000_900L,
                        createdAtMillis = 1_750_000_000_300L,
                        updatedAtMillis = 1_750_000_000_400L,
                    ),
                )

            val projections = dao.observeAllHiddenMessageInventoryProjections().first()
            assertEquals(2, projections.size)
            assertTrue(projections.none { it.messageMetaId == providerId })
            assertEquals(
                HiddenMessageInventoryProjection(
                    messageMetaId = vaultId,
                    threadId = 2L,
                    address = "+919800000002",
                    protocol = MessageProtocol.MMS,
                    storageState = MessageStorageState.VAULT_OWNED,
                    originBeforeTrash = null,
                    timestampMillis = 1_750_000_000_200L,
                    displayTitle = "Private Doctor",
                    attachmentCount = 2,
                    mmsPhotoCount = 1,
                    trashedAtMillis = null,
                ),
                projections[0],
            )
            assertEquals(
                HiddenMessageInventoryProjection(
                    messageMetaId = trashId,
                    threadId = 3L,
                    address = "+919800000003",
                    protocol = MessageProtocol.SMS,
                    storageState = MessageStorageState.TRASH_OWNED,
                    originBeforeTrash = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_750_000_000_300L,
                    displayTitle = "Trashed Vault Item",
                    attachmentCount = 0,
                    mmsPhotoCount = 0,
                    trashedAtMillis = 1_750_000_000_400L,
                ),
                projections[1],
            )
        }

    @Test
    @Suppress("LongMethod")
    fun sqlLikePreFilterQueries_matchAsciiCaseInsensitiveAndEscapeWildcards() =
        runTest {
            assertEquals("""100\%\_\\test""", escapeSqlLikePattern("""100%_\test"""))
            assertEquals("""%100\%\_\\test%""", buildSqlLikeContainsPattern("""100%_\test"""))

            assertTrue(dao.findArchivedSmsIdsMatchingLike(emptyList(), "%abc%").isEmpty())
            assertTrue(dao.findArchivedMmsIdsMatchingSubjectLike(emptyList(), "%abc%").isEmpty())
            assertTrue(dao.findArchivedMmsIdsMatchingTextPartLike(emptyList(), "%abc%").isEmpty())

            val smsPercent = seedArchivedSms(index = 1, subject = null, body = "Discount is 100% off today")
            val smsPercentDecoy = seedArchivedSms(index = 2, subject = null, body = "Discount is 1000 off today")
            val smsUnderscore = seedArchivedSms(index = 3, subject = "Ref user_id", body = "Regular body")
            val smsUnderscoreDecoy = seedArchivedSms(index = 4, subject = "Ref userXid", body = "Regular body")
            val smsBackslash = seedArchivedSms(index = 5, subject = null, body = """Saved at C:\vault\doc""")
            val smsBackslashDecoy = seedArchivedSms(index = 6, subject = null, body = "Saved at C:vaultdoc")
            val allSmsIds = listOf(smsPercent, smsPercentDecoy, smsUnderscore, smsUnderscoreDecoy, smsBackslash, smsBackslashDecoy)

            assertEquals(
                listOf(smsPercent),
                dao.findArchivedSmsIdsMatchingLike(allSmsIds, buildSqlLikeContainsPattern("100%")),
            )
            assertEquals(
                listOf(smsUnderscore),
                dao.findArchivedSmsIdsMatchingLike(allSmsIds, buildSqlLikeContainsPattern("USER_ID")),
            )
            assertEquals(
                listOf(smsBackslash),
                dao.findArchivedSmsIdsMatchingLike(allSmsIds, buildSqlLikeContainsPattern("""c:\vault\doc""")),
            )

            val mmsLiteral =
                seedArchivedMmsWithParts(
                    index = 1,
                    subject = """Board_Memo 50% \final""",
                    parts =
                        listOf(
                            partSpec(seqOrder = 0, contentType = "text/plain", textContent = "Literal 100% match"),
                            partSpec(seqOrder = 1, contentType = "TEXT/PLAIN", textContent = "Second 100% line"),
                        ),
                )
            val mmsDecoyAndNonText =
                seedArchivedMmsWithParts(
                    index = 2,
                    subject = "BoardXMemo 500 final",
                    parts =
                        listOf(
                            partSpec(seqOrder = 0, contentType = "application/smil", textContent = "100% smil ignored"),
                            partSpec(seqOrder = 1, contentType = "image/jpeg", textContent = "100% binary ignored"),
                            partSpec(seqOrder = 2, contentType = "text/plain", textContent = "1000 not percent"),
                        ),
                )
            val allMmsIds = listOf(mmsLiteral, mmsDecoyAndNonText)

            assertEquals(
                listOf(mmsLiteral),
                dao.findArchivedMmsIdsMatchingSubjectLike(allMmsIds, buildSqlLikeContainsPattern("board_memo")),
            )
            assertEquals(
                listOf(mmsLiteral),
                dao.findArchivedMmsIdsMatchingSubjectLike(allMmsIds, buildSqlLikeContainsPattern("""50% \FINAL""")),
            )
            assertEquals(
                listOf(mmsLiteral),
                dao.findArchivedMmsIdsMatchingTextPartLike(allMmsIds, buildSqlLikeContainsPattern("100%")),
            )
        }

    @Test
    fun sqlLikePreFilterQueries_chunkOver500Ids() =
        runTest {
            val smsIds =
                (1..515).map { idx ->
                    seedArchivedSms(
                        index = idx,
                        subject = null,
                        body = if (idx == 1 || idx == 515) "Needle_Alpha_$idx" else "Filler body $idx",
                    )
                }
            val mmsIds =
                (1..510).map { idx ->
                    seedArchivedMmsWithParts(
                        index = idx,
                        subject = if (idx == 2 || idx == 509) "SubNeedle_$idx" else "Regular sub $idx",
                        parts =
                            listOf(
                                partSpec(
                                    seqOrder = 0,
                                    contentType = "text/plain",
                                    textContent = if (idx == 3 || idx == 510) "PartNeedle_$idx" else "Regular part $idx",
                                ),
                            ),
                    )
                }

            assertEquals(
                setOf(smsIds[0], smsIds[514]),
                dao.findArchivedSmsIdsMatchingLike(smsIds, buildSqlLikeContainsPattern("needle_alpha_")).toSet(),
            )
            assertEquals(
                setOf(mmsIds[1], mmsIds[508]),
                dao.findArchivedMmsIdsMatchingSubjectLike(mmsIds, buildSqlLikeContainsPattern("subneedle_")).toSet(),
            )
            assertEquals(
                setOf(mmsIds[2], mmsIds[509]),
                dao.findArchivedMmsIdsMatchingTextPartLike(mmsIds, buildSqlLikeContainsPattern("partneedle_")).toSet(),
            )
        }

    private suspend fun seedArchivedSms(
        index: Int,
        subject: String?,
        body: String,
    ): Long {
        val address = "+9198" + index.toString().padStart(8, '0')
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = index.toLong(),
                    address = address,
                    protocol = MessageProtocol.SMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_750_000_000_000L + index,
                    isRead = true,
                    displayTitle = "Contact $index",
                    previewSummary = "Preview $index",
                    createdAtMillis = 1_750_000_000_000L + index,
                    updatedAtMillis = 1_750_000_000_000L + index,
                ),
            )
        dao.upsertArchivedSms(
            ArchivedSmsEnvelopeEntity.fromDomain(
                messageMetaId = metaId,
                envelope =
                    SmsEnvelope(
                        originalProviderId = index.toLong(),
                        originalThreadId = index.toLong(),
                        address = address,
                        body = body,
                        dateMillis = 1_750_000_000_000L + index,
                        dateSentMillis = 1_750_000_000_000L + index,
                        smsType = 1,
                        read = true,
                        seen = true,
                        status = -1,
                        subject = subject,
                        serviceCenter = null,
                        protocolId = null,
                        replyPathPresent = false,
                        locked = false,
                        subId = 1,
                        errorCode = 0,
                        creator = null,
                        person = null,
                    ),
            ),
        )
        return metaId
    }

    @Suppress("LongMethod")
    private suspend fun seedArchivedMmsWithParts(
        index: Int,
        subject: String?,
        parts: List<PartSpec>,
    ): Long {
        val address = "+9197" + index.toString().padStart(8, '0')
        val metaId =
            dao.insertMessageMeta(
                MessageMetaEntity(
                    threadId = 10_000L + index,
                    address = address,
                    protocol = MessageProtocol.MMS,
                    providerMessageId = null,
                    storageState = MessageStorageState.VAULT_OWNED,
                    timestampMillis = 1_750_000_100_000L + index,
                    isRead = true,
                    displayTitle = "MMS Contact $index",
                    previewSummary = "MMS Preview $index",
                    createdAtMillis = 1_750_000_100_000L + index,
                    updatedAtMillis = 1_750_000_100_000L + index,
                ),
            )
        dao.upsertArchivedMmsPdu(
            ArchivedMmsPduEntity.fromDomain(
                messageMetaId = metaId,
                header =
                    MmsPduHeader(
                        originalPduId = 10_000L + index,
                        originalThreadId = 10_000L + index,
                        msgBox = 1,
                        dateSeconds = 1_750_000_100L + index,
                        dateSentSeconds = 1_750_000_100L + index,
                        read = true,
                        seen = true,
                        messageIdHeader = null,
                        subject = subject,
                        subjectCharset = null,
                        contentType = "application/vnd.wap.multipart.related",
                        contentLocation = null,
                        expiry = null,
                        messageClass = null,
                        pduMessageType = 132,
                        mmsVersion = 18,
                        messageSize = null,
                        priority = 129,
                        readReport = null,
                        reportAllowed = null,
                        responseStatus = null,
                        status = null,
                        transactionId = null,
                        retrieveStatus = null,
                        retrieveText = null,
                        retrieveTextCharset = null,
                        readStatus = null,
                        contentClass = null,
                        responseText = null,
                        deliveryTime = null,
                        deliveryReport = null,
                        locked = false,
                        subId = 1,
                        textOnly = false,
                        creator = null,
                    ),
            ),
        )
        dao.insertArchivedMmsParts(
            parts.map { spec ->
                ArchivedMmsPartEntity(
                    messageMetaId = metaId,
                    seqOrder = spec.seqOrder,
                    seq = spec.seqOrder,
                    contentType = spec.contentType,
                    name = null,
                    charset = 106,
                    contentDisposition = null,
                    fileName = null,
                    contentId = null,
                    contentLocation = null,
                    contentTransferEncoding = null,
                    textContent = spec.textContent,
                    originalPartId = null,
                    encryptedFileRelativePath = null,
                    plaintextSha256 = null,
                    ciphertextSha256 = null,
                    plaintextByteSize = null,
                    associatedData = null,
                )
            },
        )
        return metaId
    }

    private data class PartSpec(
        val seqOrder: Int,
        val contentType: String,
        val textContent: String?,
    )

    private fun partSpec(
        seqOrder: Int,
        contentType: String,
        textContent: String?,
    ): PartSpec = PartSpec(seqOrder = seqOrder, contentType = contentType, textContent = textContent)
}
