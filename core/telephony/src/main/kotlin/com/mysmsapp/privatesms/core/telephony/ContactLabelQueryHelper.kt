package com.mysmsapp.privatesms.core.telephony

import android.content.Context
import android.content.res.Resources
import android.database.Cursor
import android.provider.ContactsContract
import java.util.Locale

internal object ContactLabelQueryHelper {
    private const val BATCH_QUERY_CHUNK_SIZE = 50
    private const val MAX_MEMBERS_PER_CONTACT_LABEL = 200

    private val CONTACT_GROUPS_PROJECTION =
        arrayOf(
            ContactsContract.Groups._ID,
            ContactsContract.Groups.TITLE,
            ContactsContract.Groups.DELETED,
            ContactsContract.Groups.AUTO_ADD,
        )

    private val GROUP_MEMBERSHIP_PROJECTION =
        arrayOf(
            ContactsContract.Data.CONTACT_ID,
            ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID,
        )

    private val GROUP_MEMBER_PHONE_PROJECTION =
        arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI,
            ContactsContract.CommonDataKinds.Phone.TYPE,
            ContactsContract.CommonDataKinds.Phone.LABEL,
            ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY,
        )

    fun queryContactLabels(
        context: Context,
        limit: Int,
    ): List<ContactLabelGroup> {
        val groupTitlesById = queryContactGroupTitles(context, limit)
        if (groupTitlesById.isEmpty()) return emptyList()
        val contactIdsByGroupId = queryGroupMemberContactIds(context, groupTitlesById.keys)
        if (contactIdsByGroupId.isEmpty()) return emptyList()
        val allContactIds = LinkedHashSet<String>()
        contactIdsByGroupId.values.forEach { allContactIds.addAll(it) }
        if (allContactIds.isEmpty()) return emptyList()
        val phonesByContactId = queryPhonesForContactIds(context, allContactIds)
        return buildContactLabelGroups(groupTitlesById, contactIdsByGroupId, phonesByContactId)
    }

    private fun queryContactGroupTitles(
        context: Context,
        limit: Int,
    ): Map<Long, String> =
        try {
            context.contentResolver
                .query(
                    ContactsContract.Groups.CONTENT_URI,
                    CONTACT_GROUPS_PROJECTION,
                    "${ContactsContract.Groups.DELETED} = 0",
                    null,
                    "${ContactsContract.Groups.TITLE} ASC",
                )?.use { cursor -> cursor.collectContactGroupTitles(limit) }
                .orEmpty()
        } catch (_: SecurityException) {
            emptyMap()
        } catch (_: IllegalArgumentException) {
            emptyMap()
        } catch (_: RuntimeException) {
            emptyMap()
        }

    private fun queryGroupMemberContactIds(
        context: Context,
        groupIds: Set<Long>,
    ): Map<Long, LinkedHashSet<String>> {
        val result = LinkedHashMap<Long, LinkedHashSet<String>>()
        for (chunk in groupIds.toList().chunked(BATCH_QUERY_CHUNK_SIZE)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val selection =
                "${ContactsContract.Data.MIMETYPE} = ? AND " +
                    "${ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID} IN ($placeholders)"
            val selectionArgs =
                Array(chunk.size + 1) { index ->
                    if (index == 0) {
                        ContactsContract.CommonDataKinds.GroupMembership.CONTENT_ITEM_TYPE
                    } else {
                        chunk[index - 1].toString()
                    }
                }
            try {
                context.contentResolver
                    .query(
                        ContactsContract.Data.CONTENT_URI,
                        GROUP_MEMBERSHIP_PROJECTION,
                        selection,
                        selectionArgs,
                        null,
                    )?.use { cursor -> cursor.collectGroupMemberships(result) }
            } catch (_: SecurityException) {
                return emptyMap()
            } catch (_: IllegalArgumentException) {
                continue
            } catch (_: RuntimeException) {
                continue
            }
        }
        return result
    }

    private fun queryPhonesForContactIds(
        context: Context,
        contactIds: Set<String>,
    ): Map<String, List<ContactSummary>> {
        val result = HashMap<String, MutableList<ContactSummary>>()
        for (chunk in contactIds.toList().chunked(BATCH_QUERY_CHUNK_SIZE)) {
            val placeholders = chunk.joinToString(",") { "?" }
            val selection = "${ContactsContract.CommonDataKinds.Phone.CONTACT_ID} IN ($placeholders)"
            try {
                context.contentResolver
                    .query(
                        ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                        GROUP_MEMBER_PHONE_PROJECTION,
                        selection,
                        chunk.toTypedArray(),
                        "${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME} ASC",
                    )?.use { cursor -> cursor.collectPhonesByContactId(context.resources, result) }
            } catch (_: SecurityException) {
                return emptyMap()
            } catch (_: IllegalArgumentException) {
                continue
            } catch (_: RuntimeException) {
                continue
            }
        }
        return result
    }

    private fun buildContactLabelGroups(
        groupTitlesById: Map<Long, String>,
        contactIdsByGroupId: Map<Long, LinkedHashSet<String>>,
        phonesByContactId: Map<String, List<ContactSummary>>,
    ): List<ContactLabelGroup> =
        groupTitlesById
            .mapNotNull { (groupId, title) ->
                val contactIds = contactIdsByGroupId[groupId] ?: return@mapNotNull null
                val members = collectUniqueGroupMembers(contactIds, phonesByContactId)
                if (members.isEmpty()) {
                    null
                } else {
                    ContactLabelGroup(groupId = groupId, title = title, members = members)
                }
            }.sortedBy { it.title.lowercase(Locale.ROOT) }

    private fun collectUniqueGroupMembers(
        contactIds: Set<String>,
        phonesByContactId: Map<String, List<ContactSummary>>,
    ): List<ContactSummary> {
        val members = ArrayList<ContactSummary>()
        val seenNumbers = HashSet<String>()
        for (contactId in contactIds) {
            for (summary in phonesByContactId[contactId].orEmpty()) {
                if (members.size >= MAX_MEMBERS_PER_CONTACT_LABEL) return members
                if (seenNumbers.add(AndroidContactsResolver.normalizeLookupKey(summary.phoneNumber))) {
                    members += summary
                }
            }
        }
        return members
    }

    private fun Cursor.collectContactGroupTitles(limit: Int): Map<Long, String> {
        val result = LinkedHashMap<Long, String>()
        val idIndex = getColumnIndex(ContactsContract.Groups._ID)
        if (idIndex < 0) return result
        val deletedIndex = getColumnIndex(ContactsContract.Groups.DELETED)
        val autoAddIndex = getColumnIndex(ContactsContract.Groups.AUTO_ADD)
        while (moveToNext() && result.size < limit) {
            if (isNull(idIndex) || isFlagColumnTrue(deletedIndex) || isFlagColumnTrue(autoAddIndex)) continue
            val title = getStringOrEmpty(ContactsContract.Groups.TITLE).trim()
            if (title.isNotEmpty()) {
                result.putIfAbsent(getLong(idIndex), title)
            }
        }
        return result
    }

    private fun Cursor.collectGroupMemberships(target: MutableMap<Long, LinkedHashSet<String>>) {
        val groupIdIndex = getColumnIndex(ContactsContract.CommonDataKinds.GroupMembership.GROUP_ROW_ID)
        if (groupIdIndex < 0) return
        while (moveToNext()) {
            if (isNull(groupIdIndex)) continue
            val contactId = getStringOrEmpty(ContactsContract.Data.CONTACT_ID).trim()
            if (contactId.isNotEmpty()) {
                target.getOrPut(getLong(groupIdIndex)) { LinkedHashSet() }.add(contactId)
            }
        }
    }

    private fun Cursor.collectPhonesByContactId(
        resources: Resources,
        target: MutableMap<String, MutableList<ContactSummary>>,
    ) {
        while (moveToNext()) {
            val contactId = getStringOrEmpty(ContactsContract.CommonDataKinds.Phone.CONTACT_ID).trim()
            val number = getStringOrEmpty(ContactsContract.CommonDataKinds.Phone.NUMBER).trim()
            if (contactId.isEmpty() || number.isEmpty()) continue
            val displayName =
                getStringOrEmpty(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME)
                    .trim()
                    .ifEmpty { number }
            val photoUri =
                getStringOrEmpty(ContactsContract.CommonDataKinds.Phone.PHOTO_THUMBNAIL_URI)
                    .takeIf { it.isNotBlank() }
            val lookupKey =
                getStringOrEmpty(ContactsContract.CommonDataKinds.Phone.LOOKUP_KEY)
                    .takeIf { it.isNotBlank() }
            target.getOrPut(contactId) { ArrayList() }.add(
                ContactSummary(
                    displayName = displayName,
                    phoneNumber = number,
                    photoThumbnailUri = photoUri,
                    phoneTypeLabel = resolvePhoneTypeLabel(resources),
                    lookupKey = lookupKey,
                ),
            )
        }
    }
}

private fun Cursor.isFlagColumnTrue(columnIndex: Int): Boolean = columnIndex >= 0 && !isNull(columnIndex) && getInt(columnIndex) != 0

private fun Cursor.resolvePhoneTypeLabel(resources: Resources): String? {
    val typeIdx = getColumnIndex(ContactsContract.CommonDataKinds.Phone.TYPE)
    if (typeIdx < 0 || isNull(typeIdx)) return null
    val type = getInt(typeIdx)
    val customLabel = getStringOrEmpty(ContactsContract.CommonDataKinds.Phone.LABEL)
    return runCatching {
        ContactsContract.CommonDataKinds.Phone
            .getTypeLabel(resources, type, customLabel)
            ?.toString()
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }.getOrNull()
}
