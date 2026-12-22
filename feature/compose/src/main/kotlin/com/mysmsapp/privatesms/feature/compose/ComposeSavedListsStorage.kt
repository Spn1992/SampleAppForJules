package com.mysmsapp.privatesms.feature.compose

import com.mysmsapp.privatesms.core.database.AppMetadataDao
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

/**
 * Compact member snapshot stored inside a locally saved composer recipient list.
 */
data class SavedRecipientListMember(
    val phoneNumber: String,
    val displayName: String? = null,
) {
    val label: String
        get() = displayName?.takeIf { it.isNotBlank() } ?: phoneNumber
}

/**
 * Local broadcast/group recipient list persisted in encrypted `app_metadata` via [AppMetadataDao].
 */
data class SavedRecipientList(
    val id: String,
    val name: String,
    val defaultSendMode: MultiRecipientSendMode = MultiRecipientSendMode.GROUP_MMS,
    val members: List<SavedRecipientListMember>,
    val updatedAtEpochMillis: Long = 0L,
) {
    val memberCount: Int
        get() = members.size
}

internal sealed interface SaveRecipientListResult {
    data class Success(
        val savedList: SavedRecipientList,
        val updatedLists: List<SavedRecipientList>,
        val wasOverwritten: Boolean,
    ) : SaveRecipientListResult

    data object BlankName : SaveRecipientListResult

    data object TooFewMembers : SaveRecipientListResult

    data object LimitReached : SaveRecipientListResult
}

/**
 * Versioned serializer and metadata-backed persistence for saved composer recipient lists,
 * modeled on [ComposeDraftStorage] and backed by the existing encrypted `app_metadata` table.
 */
internal class ComposeSavedListsStorage(
    private val appMetadataDao: AppMetadataDao?,
    private val ioDispatcher: CoroutineDispatcher,
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() },
) {
    suspend fun loadAll(): List<SavedRecipientList> {
        val dao = appMetadataDao ?: return emptyList()
        return withContext(ioDispatcher) {
            val rawJson =
                runCatching {
                    dao.getByKey(KEY_SAVED_RECIPIENT_LISTS)?.metadataValue
                }.getOrNull()
            decode(rawJson)
        }
    }

    suspend fun saveAll(lists: List<SavedRecipientList>): List<SavedRecipientList> {
        val sanitized = sanitizeLists(lists)
        val dao = appMetadataDao ?: return sanitized
        withContext(ioDispatcher) {
            runCatching {
                if (sanitized.isEmpty()) {
                    dao.deleteByKey(KEY_SAVED_RECIPIENT_LISTS)
                } else {
                    dao.upsertValue(
                        key = KEY_SAVED_RECIPIENT_LISTS,
                        value = encode(sanitized),
                        nowMillis = nowEpochMillis(),
                    )
                }
            }
        }
        return sanitized
    }

    companion object {
        const val KEY_SAVED_RECIPIENT_LISTS = "compose_saved_recipient_lists_v1"
        const val SCHEMA_VERSION = 1
        const val MAX_SAVED_LISTS = 50
        const val MAX_MEMBERS_PER_LIST = 100
        const val MAX_LIST_NAME_LENGTH = 60
        const val MAX_MEMBER_LABEL_LENGTH = 80
        const val MAX_PHONE_NUMBER_LENGTH = 40
        private const val MAX_PAYLOAD_CHARS = 256_000

        private const val FIELD_VERSION = "v"
        private const val FIELD_LISTS = "lists"
        internal const val FIELD_ID = "id"
        internal const val FIELD_NAME = "name"
        internal const val FIELD_MODE = "mode"
        internal const val FIELD_UPDATED_AT = "updatedAt"
        internal const val FIELD_MEMBERS = "members"
        internal const val FIELD_PHONE = "p"
        internal const val FIELD_DISPLAY_NAME = "n"

        internal fun sanitizeListName(rawName: String): String =
            rawName
                .replace('\n', ' ')
                .replace('\r', ' ')
                .trim()
                .take(MAX_LIST_NAME_LENGTH)

        internal fun sanitizeMembers(members: List<SavedRecipientListMember>): List<SavedRecipientListMember> {
            val result = ArrayList<SavedRecipientListMember>(members.size.coerceAtMost(MAX_MEMBERS_PER_LIST))
            val seenKeys = HashSet<String>()
            for (member in members) {
                if (result.size >= MAX_MEMBERS_PER_LIST) break
                val cleanedNumber = member.phoneNumber.trim().take(MAX_PHONE_NUMBER_LENGTH)
                if (cleanedNumber.isEmpty()) continue
                val key = ComposeRecipientChipHelpers.normalizeKey(cleanedNumber)
                if (!seenKeys.add(key)) continue
                val cleanedName =
                    member.displayName
                        ?.replace('\n', ' ')
                        ?.replace('\r', ' ')
                        ?.trim()
                        ?.take(MAX_MEMBER_LABEL_LENGTH)
                        ?.takeIf { it.isNotEmpty() && it != cleanedNumber }
                result +=
                    SavedRecipientListMember(
                        phoneNumber = cleanedNumber,
                        displayName = cleanedName,
                    )
            }
            return result
        }

        internal fun sanitizeLists(lists: List<SavedRecipientList>): List<SavedRecipientList> {
            val result = ArrayList<SavedRecipientList>(lists.size.coerceAtMost(MAX_SAVED_LISTS))
            val seenIds = HashSet<String>()
            for (list in lists) {
                if (result.size >= MAX_SAVED_LISTS) break
                val id = list.id.trim().take(64)
                val name = sanitizeListName(list.name)
                if (id.isEmpty() || name.isEmpty() || !seenIds.add(id)) continue
                val boundedMembers = sanitizeMembers(list.members)
                if (boundedMembers.isEmpty()) continue
                result +=
                    SavedRecipientList(
                        id = id,
                        name = name,
                        defaultSendMode = list.defaultSendMode,
                        members = boundedMembers,
                        updatedAtEpochMillis = list.updatedAtEpochMillis.coerceAtLeast(0L),
                    )
            }
            return result
        }

        internal fun createOrOverwrite(
            existing: List<SavedRecipientList>,
            rawName: String,
            defaultSendMode: MultiRecipientSendMode,
            rawMembers: List<SavedRecipientListMember>,
            nowEpochMillis: Long,
        ): SaveRecipientListResult {
            val cleanedName = sanitizeListName(rawName)
            if (cleanedName.isEmpty()) return SaveRecipientListResult.BlankName
            val cleanedMembers = sanitizeMembers(rawMembers)
            if (cleanedMembers.size < 2) return SaveRecipientListResult.TooFewMembers

            val matchIndex =
                existing.indexOfFirst {
                    it.name.trim().equals(cleanedName, ignoreCase = true)
                }
            if (matchIndex >= 0) {
                val target = existing[matchIndex]
                val updated =
                    target.copy(
                        name = cleanedName,
                        defaultSendMode = defaultSendMode,
                        members = cleanedMembers,
                        updatedAtEpochMillis = nowEpochMillis.coerceAtLeast(0L),
                    )
                val updatedLists =
                    existing.toMutableList().apply {
                        this[matchIndex] = updated
                    }
                return SaveRecipientListResult.Success(
                    savedList = updated,
                    updatedLists = sanitizeLists(updatedLists),
                    wasOverwritten = true,
                )
            }

            if (existing.size >= MAX_SAVED_LISTS) {
                return SaveRecipientListResult.LimitReached
            }

            val created =
                SavedRecipientList(
                    id = UUID.randomUUID().toString(),
                    name = cleanedName,
                    defaultSendMode = defaultSendMode,
                    members = cleanedMembers,
                    updatedAtEpochMillis = nowEpochMillis.coerceAtLeast(0L),
                )
            return SaveRecipientListResult.Success(
                savedList = created,
                updatedLists = sanitizeLists(listOf(created) + existing),
                wasOverwritten = false,
            )
        }

        internal fun overwriteById(
            existing: List<SavedRecipientList>,
            listId: String,
            defaultSendMode: MultiRecipientSendMode,
            rawMembers: List<SavedRecipientListMember>,
            nowEpochMillis: Long,
        ): List<SavedRecipientList>? {
            val cleanedMembers = sanitizeMembers(rawMembers)
            if (cleanedMembers.size < 2) return null
            val index = existing.indexOfFirst { it.id == listId }
            if (index < 0) return null
            val updated =
                existing[index].copy(
                    defaultSendMode = defaultSendMode,
                    members = cleanedMembers,
                    updatedAtEpochMillis = nowEpochMillis.coerceAtLeast(0L),
                )
            val next =
                existing.toMutableList().apply {
                    this[index] = updated
                }
            return sanitizeLists(next)
        }

        internal fun renameById(
            existing: List<SavedRecipientList>,
            listId: String,
            rawNewName: String,
            nowEpochMillis: Long,
        ): List<SavedRecipientList>? {
            val cleanedName = sanitizeListName(rawNewName)
            if (cleanedName.isEmpty()) return null
            val index = existing.indexOfFirst { it.id == listId }
            if (index < 0) return null
            val updated =
                existing[index].copy(
                    name = cleanedName,
                    updatedAtEpochMillis = nowEpochMillis.coerceAtLeast(0L),
                )
            val next =
                existing.toMutableList().apply {
                    this[index] = updated
                }
            return sanitizeLists(next)
        }

        internal fun deleteById(
            existing: List<SavedRecipientList>,
            listId: String,
        ): List<SavedRecipientList> = existing.filterNot { it.id == listId }

        internal fun encode(lists: List<SavedRecipientList>): String {
            val sanitized = sanitizeLists(lists)
            val root = JSONObject()
            root.put(FIELD_VERSION, SCHEMA_VERSION)
            val listsArray = JSONArray()
            for (list in sanitized) {
                val listObj = JSONObject()
                listObj.put(FIELD_ID, list.id)
                listObj.put(FIELD_NAME, list.name)
                listObj.put(FIELD_MODE, list.defaultSendMode.name)
                listObj.put(FIELD_UPDATED_AT, list.updatedAtEpochMillis)
                val membersArray = JSONArray()
                for (member in list.members) {
                    val memberObj = JSONObject()
                    memberObj.put(FIELD_PHONE, member.phoneNumber)
                    if (!member.displayName.isNullOrBlank()) {
                        memberObj.put(FIELD_DISPLAY_NAME, member.displayName)
                    }
                    membersArray.put(memberObj)
                }
                listObj.put(FIELD_MEMBERS, membersArray)
                listsArray.put(listObj)
            }
            root.put(FIELD_LISTS, listsArray)
            return root.toString()
        }

        internal fun decode(rawJson: String?): List<SavedRecipientList> {
            if (rawJson.isNullOrBlank() || rawJson.length > MAX_PAYLOAD_CHARS) {
                return emptyList()
            }
            return runCatching {
                val root = JSONObject(rawJson)
                if (root.optInt(FIELD_VERSION, -1) != SCHEMA_VERSION) {
                    return@runCatching emptyList()
                }
                val listsArray = root.optJSONArray(FIELD_LISTS) ?: return@runCatching emptyList()
                val parsed = ArrayList<SavedRecipientList>(listsArray.length().coerceAtMost(MAX_SAVED_LISTS))
                val seenIds = HashSet<String>()
                for (index in 0 until listsArray.length()) {
                    if (parsed.size >= MAX_SAVED_LISTS) break
                    val listObj = listsArray.optJSONObject(index) ?: continue
                    val list = parseSavedListObject(listObj, seenIds) ?: continue
                    parsed += list
                }
                parsed
            }.getOrDefault(emptyList())
        }
    }
}

private fun parseSavedListObject(
    listObj: JSONObject,
    seenIds: MutableSet<String>,
): SavedRecipientList? {
    val id = listObj.optString(ComposeSavedListsStorage.FIELD_ID, "").trim().take(64)
    val name = ComposeSavedListsStorage.sanitizeListName(listObj.optString(ComposeSavedListsStorage.FIELD_NAME, ""))
    if (id.isEmpty() || name.isEmpty() || !seenIds.add(id)) return null

    val modeName = listObj.optString(ComposeSavedListsStorage.FIELD_MODE, "").trim().uppercase(Locale.ROOT)
    val defaultMode =
        if (modeName == MultiRecipientSendMode.MASS_SMS.name) {
            MultiRecipientSendMode.MASS_SMS
        } else {
            MultiRecipientSendMode.GROUP_MMS
        }
    val membersArray = listObj.optJSONArray(ComposeSavedListsStorage.FIELD_MEMBERS) ?: return null
    val sanitizedMembers = parseSavedListMembers(membersArray)
    if (sanitizedMembers.isEmpty()) return null
    return SavedRecipientList(
        id = id,
        name = name,
        defaultSendMode = defaultMode,
        members = sanitizedMembers,
        updatedAtEpochMillis = listObj.optLong(ComposeSavedListsStorage.FIELD_UPDATED_AT, 0L).coerceAtLeast(0L),
    )
}

private fun parseSavedListMembers(membersArray: JSONArray): List<SavedRecipientListMember> {
    val rawMembers =
        ArrayList<SavedRecipientListMember>(
            membersArray.length().coerceAtMost(ComposeSavedListsStorage.MAX_MEMBERS_PER_LIST),
        )
    for (memberIndex in 0 until membersArray.length()) {
        if (rawMembers.size >= ComposeSavedListsStorage.MAX_MEMBERS_PER_LIST) break
        val memberObj = membersArray.optJSONObject(memberIndex) ?: continue
        val phone = memberObj.optString(ComposeSavedListsStorage.FIELD_PHONE, "").trim()
        if (phone.isEmpty()) continue
        val displayName = memberObj.optString(ComposeSavedListsStorage.FIELD_DISPLAY_NAME, "").trim().ifEmpty { null }
        rawMembers += SavedRecipientListMember(phoneNumber = phone, displayName = displayName)
    }
    return ComposeSavedListsStorage.sanitizeMembers(rawMembers)
}
