package com.mysmsapp.privatesms.feature.offers

import android.content.Context
import com.mysmsapp.privatesms.core.database.DatabaseDataErasureNotifier
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

enum class OfferCategory {
    FOOD_AND_DINING,
    SHOPPING,
    TRAVEL,
    ELECTRONICS,
    ENTERTAINMENT,
    OTHER,
}

data class OfferBrandOption(
    val normalizedKey: String,
    val displayName: String,
)

internal object OfferCategoryClassifier {
    private val foodKeywords =
        listOf(
            "swiggy",
            "zomato",
            "ubereats",
            "doordash",
            "dominos",
            "pizzahut",
            "kfc",
            "mcdonald",
            "starbucks",
            "blinkit",
            "zepto",
            "instamart",
            "bigbasket",
            "food",
            "dining",
            "restaurant",
            "pizza",
            "burger",
            "coffee",
            "grocery",
            "groceries",
            "cafe",
            "meal",
        )

    private val travelKeywords =
        listOf(
            "uber",
            "ola",
            "rapido",
            "makemytrip",
            "goibibo",
            "indigo",
            "airindia",
            "vistara",
            "airbnb",
            "oyo",
            "booking",
            "expedia",
            "cleartrip",
            "redbus",
            "irctc",
            "flight",
            "hotel",
            "cab",
            "ride",
            "travel",
            "trip",
            "bus",
            "train",
        )

    private val electronicsKeywords =
        listOf(
            "apple",
            "samsung",
            "oneplus",
            "croma",
            "reliance digital",
            "bestbuy",
            "boat",
            "sony",
            "laptop",
            "mobile",
            "phone",
            "electronics",
            "gadget",
            "headphone",
            "appliance",
        )

    private val entertainmentKeywords =
        listOf(
            "bookmyshow",
            "netflix",
            "hotstar",
            "spotify",
            "prime video",
            "pvr",
            "inox",
            "movie",
            "cinema",
            "ticket",
            "concert",
            "stream",
            "music",
            "gaming",
        )

    private val shoppingKeywords =
        listOf(
            "amazon",
            "flipkart",
            "myntra",
            "ajio",
            "nykaa",
            "meesho",
            "tatacliq",
            "zara",
            "nike",
            "adidas",
            "target",
            "walmart",
            "shop",
            "fashion",
            "apparel",
            "clothing",
            "shoes",
            "beauty",
            "cart",
            "store",
        )

    fun classify(
        merchantNormalized: String,
        merchantDisplayName: String,
        discountSummary: String,
        sourceBodyPreview: String,
    ): OfferCategory {
        val haystack =
            buildString {
                append(merchantNormalized)
                append(' ')
                append(merchantDisplayName)
                append(' ')
                append(discountSummary)
                append(' ')
                append(sourceBodyPreview)
            }.lowercase(Locale.ROOT)

        return when {
            foodKeywords.any { haystack.contains(it) } -> OfferCategory.FOOD_AND_DINING
            travelKeywords.any { haystack.contains(it) } -> OfferCategory.TRAVEL
            electronicsKeywords.any { haystack.contains(it) } -> OfferCategory.ELECTRONICS
            entertainmentKeywords.any { haystack.contains(it) } -> OfferCategory.ENTERTAINMENT
            shoppingKeywords.any { haystack.contains(it) } -> OfferCategory.SHOPPING
            else -> OfferCategory.OTHER
        }
    }
}

interface OfferBookmarkStore {
    val bookmarkedOfferIds: StateFlow<Set<String>>

    suspend fun toggleBookmark(offerId: String): Boolean

    suspend fun setBookmarked(
        offerId: String,
        bookmarked: Boolean,
    )

    suspend fun clearAll()
}

class InMemoryOfferBookmarkStore(
    initialIds: Set<String> = emptySet(),
) : OfferBookmarkStore {
    private val state = MutableStateFlow(initialIds)
    override val bookmarkedOfferIds: StateFlow<Set<String>> = state.asStateFlow()

    override suspend fun toggleBookmark(offerId: String): Boolean {
        var nowBookmarked = false
        state.update { current ->
            if (offerId in current) {
                nowBookmarked = false
                current - offerId
            } else {
                nowBookmarked = true
                current + offerId
            }
        }
        return nowBookmarked
    }

    override suspend fun setBookmarked(
        offerId: String,
        bookmarked: Boolean,
    ) {
        state.update { current ->
            if (bookmarked) current + offerId else current - offerId
        }
    }

    override suspend fun clearAll() {
        state.value = emptySet()
    }
}

@Singleton
class FileOfferBookmarkStore internal constructor(
    private val bookmarksFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : OfferBookmarkStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        bookmarksFile = File(context.filesDir, BOOKMARKS_FILE_NAME),
        ioDispatcher = Dispatchers.IO,
    )

    private val ioMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val state = MutableStateFlow<Set<String>>(emptySet())
    override val bookmarkedOfferIds: StateFlow<Set<String>> = state.asStateFlow()

    @Volatile
    private var loadedFromDisk = false

    private val erasureListener: () -> Unit = {
        state.value = emptySet()
        scope.launch {
            ioMutex.withLock {
                loadedFromDisk = true
                runCatching {
                    if (bookmarksFile.exists()) {
                        bookmarksFile.delete()
                    }
                }
            }
        }
    }

    init {
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        scope.launch {
            ensureLoadedLocked()
        }
    }

    override suspend fun toggleBookmark(offerId: String): Boolean =
        withContext(ioDispatcher) {
            ioMutex.withLock {
                ensureLoadedLocked()
                val current = state.value
                val nowBookmarked = offerId !in current
                val updated = if (nowBookmarked) current + offerId else current - offerId
                state.value = updated
                persistLocked(updated)
                nowBookmarked
            }
        }

    override suspend fun setBookmarked(
        offerId: String,
        bookmarked: Boolean,
    ) {
        withContext(ioDispatcher) {
            ioMutex.withLock {
                ensureLoadedLocked()
                val current = state.value
                val updated = if (bookmarked) current + offerId else current - offerId
                if (updated != current) {
                    state.value = updated
                    persistLocked(updated)
                }
            }
        }
    }

    override suspend fun clearAll() {
        withContext(ioDispatcher) {
            ioMutex.withLock {
                loadedFromDisk = true
                state.value = emptySet()
                runCatching {
                    if (bookmarksFile.exists()) {
                        bookmarksFile.delete()
                    }
                }
            }
        }
    }

    private fun ensureLoadedLocked() {
        if (loadedFromDisk) return
        val diskIds =
            runCatching {
                if (!bookmarksFile.exists()) {
                    emptySet()
                } else {
                    bookmarksFile
                        .readLines(Charsets.UTF_8)
                        .asSequence()
                        .map { it.trim() }
                        .filter { it.isNotEmpty() }
                        .toSet()
                }
            }.getOrDefault(emptySet())
        loadedFromDisk = true
        if (diskIds.isNotEmpty()) {
            state.update { it + diskIds }
        }
    }

    private fun persistLocked(ids: Set<String>) {
        runCatching {
            bookmarksFile.parentFile?.mkdirs()
            val tempFile = File(bookmarksFile.parentFile, "${bookmarksFile.name}.tmp")
            tempFile.writeText(ids.sorted().joinToString(separator = "\n"), Charsets.UTF_8)
            if (!tempFile.renameTo(bookmarksFile)) {
                tempFile.copyTo(bookmarksFile, overwrite = true)
                tempFile.delete()
            }
        }
    }

    companion object {
        private const val BOOKMARKS_FILE_NAME = "private_sms_offer_bookmarks.txt"
    }
}

@Module
@InstallIn(SingletonComponent::class)
internal abstract class OfferBookmarkModule {
    @Binds
    @Singleton
    abstract fun bindOfferBookmarkStore(impl: FileOfferBookmarkStore): OfferBookmarkStore
}
