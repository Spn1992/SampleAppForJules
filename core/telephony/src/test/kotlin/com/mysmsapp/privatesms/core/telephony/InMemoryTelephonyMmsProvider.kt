package com.mysmsapp.privatesms.core.telephony

import android.content.ContentProvider
import android.content.ContentUris
import android.content.ContentValues
import android.content.pm.ProviderInfo
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.Telephony.Mms
import org.robolectric.Robolectric
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * Realistic Robolectric [ContentProvider] backing both `content://mms` and `content://mms-sms`
 * so `PduPersister.persist()`, `PduPersister.load()`, `PduPersister.move()`, `Threads.getOrCreateThreadId()`,
 * and `MmsPersistenceCoordinator` execute end-to-end against real `ContentValues` and binary part files.
 */
class InMemoryTelephonyMmsProvider : ContentProvider() {

    data class MessageRow(
        val id: Long,
        val values: ContentValues
    )

    data class PartRow(
        val id: Long,
        var mid: Long,
        val values: ContentValues,
        val binaryFile: File
    )

    data class AddrRow(
        val id: Long,
        val msgId: Long,
        val values: ContentValues
    )

    override fun onCreate(): Boolean = true

    override fun insert(uri: Uri, values: ContentValues?): Uri? {
        val incoming = ContentValues().apply {
            if (values != null) putAll(values)
        }
        val segments = uri.pathSegments

        // content://mms/<msgId>/part
        if (segments.size == 2 && segments[1] == "part") {
            val mid = segments[0].toLong()
            val partId = nextPartId.getAndIncrement()
            val dir = File(context!!.cacheDir, "fake_telephony_mms_parts").apply { mkdirs() }
            val blobFile = File(dir, "part_$partId.bin")
            incoming.put(Mms.Part._ID, partId)
            incoming.put(Mms.Part.MSG_ID, mid)
            if (!incoming.containsKey(Mms.Part._DATA) && incoming.getAsString(Mms.Part.TEXT) == null) {
                incoming.put(Mms.Part._DATA, blobFile.absolutePath)
            }
            partTable[partId] = PartRow(partId, mid, incoming, blobFile)
            return Uri.parse("content://mms/part/$partId")
        }

        // content://mms/<msgId>/addr
        if (segments.size == 2 && segments[1] == "addr") {
            val mid = segments[0].toLong()
            val addrId = nextAddrId.getAndIncrement()
            incoming.put(Mms.Addr._ID, addrId)
            incoming.put(Mms.Addr.MSG_ID, mid)
            addrTable[addrId] = AddrRow(addrId, mid, incoming)
            return Uri.parse("content://mms/$mid/addr/$addrId")
        }

        // content://mms/inbox | outbox | sent | drafts | content://mms
        val msgId = nextMsgId.getAndIncrement()
        val defaultBox = when (segments.firstOrNull()) {
            "inbox" -> Mms.MESSAGE_BOX_INBOX
            "sent" -> Mms.MESSAGE_BOX_SENT
            "drafts" -> Mms.MESSAGE_BOX_DRAFTS
            "outbox" -> Mms.MESSAGE_BOX_OUTBOX
            else -> incoming.getAsInteger(Mms.MESSAGE_BOX) ?: Mms.MESSAGE_BOX_ALL
        }
        incoming.put(Mms._ID, msgId)
        if (!incoming.containsKey(Mms.MESSAGE_BOX)) {
            incoming.put(Mms.MESSAGE_BOX, defaultBox)
        }
        messageTable[msgId] = MessageRow(msgId, incoming)
        return if (segments.isEmpty()) {
            ContentUris.withAppendedId(Mms.CONTENT_URI, msgId)
        } else {
            Uri.parse("content://mms/${segments[0]}/$msgId")
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        if (uri.authority == "mms-sms" && uri.pathSegments.firstOrNull() == "threadID") {
            val recipients = uri.getQueryParameters("recipient").sorted().joinToString(",")
            val threadId = threadMap.computeIfAbsent(recipients) { nextThreadId.getAndIncrement() }
            return MatrixCursor(arrayOf("_id")).apply {
                addRow(arrayOf<Any?>(threadId))
            }
        }

        val segments = uri.pathSegments

        // content://mms/<msgId>/part
        if (segments.size == 2 && segments[1] == "part") {
            val mid = segments[0].toLong()
            val rows = partTable.values.filter { it.mid == mid }.sortedBy { it.id }
            val cols = projection ?: arrayOf(Mms.Part._ID, Mms.Part.CONTENT_TYPE, Mms.Part.TEXT, Mms.Part._DATA)
            return MatrixCursor(cols).apply {
                rows.forEach { row ->
                    addRow(cols.map { col -> row.values.get(col) }.toTypedArray())
                }
            }
        }

        // content://mms/part/<partId>
        if (segments.size == 2 && segments[0] == "part") {
            val partId = segments[1].toLong()
            val row = partTable[partId]
            val cols = projection ?: arrayOf(Mms.Part._ID, Mms.Part.CONTENT_TYPE, Mms.Part.TEXT, Mms.Part._DATA)
            return MatrixCursor(cols).apply {
                if (row != null) {
                    addRow(cols.map { col -> row.values.get(col) }.toTypedArray())
                }
            }
        }

        // content://mms/<msgId>/addr
        if (segments.size == 2 && segments[1] == "addr") {
            val mid = segments[0].toLong()
            val rows = addrTable.values.filter { it.msgId == mid }.sortedBy { it.id }
            val cols = projection ?: arrayOf(Mms.Addr.ADDRESS, Mms.Addr.CHARSET, Mms.Addr.TYPE)
            return MatrixCursor(cols).apply {
                rows.forEach { row ->
                    addRow(cols.map { col -> row.values.get(col) }.toTypedArray())
                }
            }
        }

        // Message query: content://mms/<id> or content://mms/<box>/<id> or box collection
        val explicitId = segments.lastOrNull()?.toLongOrNull()
        val boxFilter = when (segments.firstOrNull()) {
            "inbox" -> Mms.MESSAGE_BOX_INBOX
            "sent" -> Mms.MESSAGE_BOX_SENT
            "drafts" -> Mms.MESSAGE_BOX_DRAFTS
            "outbox" -> Mms.MESSAGE_BOX_OUTBOX
            else -> null
        }

        val candidates = messageTable.values.filter { row ->
            (explicitId == null || row.id == explicitId) &&
                (boxFilter == null || explicitId != null || row.values.getAsInteger(Mms.MESSAGE_BOX) == boxFilter) &&
                matchesSelection(row.values, selection, selectionArgs)
        }.sortedBy { it.id }

        val cols = projection ?: arrayOf(
            Mms._ID,
            Mms.THREAD_ID,
            Mms.MESSAGE_BOX,
            Mms.MESSAGE_TYPE,
            Mms.SUBSCRIPTION_ID,
            Mms.MESSAGE_ID,
            Mms.STATUS,
            Mms.RESPONSE_STATUS,
            Mms.MESSAGE_SIZE
        )
        return MatrixCursor(cols).apply {
            candidates.forEach { row ->
                addRow(cols.map { col -> row.values.get(col) }.toTypedArray())
            }
        }
    }

    override fun update(
        uri: Uri,
        values: ContentValues?,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Int {
        if (values == null) return 0
        val segments = uri.pathSegments

        // content://mms/<placeholderId>/part -> rebind MSG_ID after message row insertion
        if (segments.size == 2 && segments[1] == "part") {
            val oldMid = segments[0].toLong()
            val newMid = values.getAsLong(Mms.Part.MSG_ID)
            var count = 0
            partTable.values.filter { it.mid == oldMid }.forEach { partRow ->
                if (newMid != null) {
                    partRow.mid = newMid
                }
                partRow.values.putAll(values)
                count++
            }
            return count
        }

        if (segments.size == 2 && segments[0] == "part") {
            val partId = segments[1].toLong()
            val partRow = partTable[partId] ?: return 0
            partRow.values.putAll(values)
            return 1
        }

        val explicitId = segments.lastOrNull()?.toLongOrNull()
        var updated = 0
        messageTable.values.forEach { row ->
            if ((explicitId == null || row.id == explicitId) && matchesSelection(row.values, selection, selectionArgs)) {
                row.values.putAll(values)
                updated++
            }
        }
        return updated
    }

    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int {
        val segments = uri.pathSegments
        if (segments.firstOrNull() == "drm") {
            return 0
        }
        if (segments.size == 2 && segments[1] == "addr") {
            val mid = segments[0].toLong()
            val toRemove = addrTable.values.filter {
                it.msgId == mid && matchesSelection(it.values, selection, selectionArgs)
            }
            toRemove.forEach { addrTable.remove(it.id) }
            return toRemove.size
        }
        if (segments.size == 2 && segments[1] == "part") {
            val mid = segments[0].toLong()
            val toRemove = partTable.values.filter {
                it.mid == mid && matchesSelection(it.values, selection, selectionArgs)
            }
            toRemove.forEach {
                it.binaryFile.delete()
                partTable.remove(it.id)
            }
            return toRemove.size
        }

        val explicitId = segments.lastOrNull()?.toLongOrNull()
        if (explicitId != null) {
            val removed = messageTable.remove(explicitId) != null
            if (removed) {
                partTable.values.filter { it.mid == explicitId }.forEach {
                    it.binaryFile.delete()
                    partTable.remove(it.id)
                }
                addrTable.values.filter { it.msgId == explicitId }.forEach {
                    addrTable.remove(it.id)
                }
                return 1
            }
        }
        return 0
    }

    override fun getType(uri: Uri): String = "vnd.android-dir/mms-sms"

    override fun openFile(uri: Uri, mode: String): ParcelFileDescriptor {
        val segments = uri.pathSegments
        if (segments.size == 2 && segments[0] == "part") {
            val partId = segments[1].toLong()
            val part = partTable[partId] ?: throw IllegalArgumentException("Unknown part URI: $uri")
            if (!part.binaryFile.exists()) {
                part.binaryFile.parentFile?.mkdirs()
                part.binaryFile.createNewFile()
            }
            val pfdMode = if (mode.contains("w")) {
                ParcelFileDescriptor.MODE_WRITE_ONLY or ParcelFileDescriptor.MODE_CREATE or ParcelFileDescriptor.MODE_TRUNCATE
            } else {
                ParcelFileDescriptor.MODE_READ_ONLY
            }
            return ParcelFileDescriptor.open(part.binaryFile, pfdMode)
        }
        throw IllegalArgumentException("Unsupported openFile URI: $uri")
    }

    private fun matchesSelection(
        values: ContentValues,
        selection: String?,
        selectionArgs: Array<out String>?
    ): Boolean {
        if (selection.isNullOrBlank()) return true
        val trimmed = selection.trim()

        // Simple "col = ?" or "col=val" matcher used by PduPersister and MmsPersistenceCoordinator
        val paramMatch = Regex("""^([a-zA-Z0-9_]+)\s*=\s*\?$""").find(trimmed)
        if (paramMatch != null && !selectionArgs.isNullOrEmpty()) {
            val col = paramMatch.groupValues[1]
            return values.get(col)?.toString() == selectionArgs[0]
        }
        val literalMatch = Regex("""^([a-zA-Z0-9_]+)\s*=\s*([0-9]+)$""").find(trimmed)
        if (literalMatch != null) {
            val col = literalMatch.groupValues[1]
            return values.get(col)?.toString() == literalMatch.groupValues[2]
        }
        return true
    }

    companion object {
        private val nextMsgId = AtomicLong(1L)
        private val nextPartId = AtomicLong(1000L)
        private val nextAddrId = AtomicLong(5000L)
        private val nextThreadId = AtomicLong(100L)

        val messageTable = ConcurrentHashMap<Long, MessageRow>()
        val partTable = ConcurrentHashMap<Long, PartRow>()
        val addrTable = ConcurrentHashMap<Long, AddrRow>()
        val threadMap = ConcurrentHashMap<String, Long>()

        fun resetAndRegister() {
            resetFileProviderStaticCache()
            messageTable.clear()
            partTable.values.forEach { it.binaryFile.delete() }
            partTable.clear()
            addrTable.clear()
            threadMap.clear()
            nextMsgId.set(1L)
            nextPartId.set(1000L)
            nextAddrId.set(5000L)
            nextThreadId.set(100L)

            listOf("mms", "mms-sms").forEach { authority ->
                val info = ProviderInfo().apply {
                    this.authority = authority
                    this.exported = true
                }
                Robolectric.buildContentProvider(InMemoryTelephonyMmsProvider::class.java).create(info)
            }
        }

        fun resetFileProviderStaticCache() {
            runCatching {
                val cacheField = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
                cacheField.isAccessible = true
                (cacheField.get(null) as? MutableMap<*, *>)?.clear()
            }
        }
    }
}
