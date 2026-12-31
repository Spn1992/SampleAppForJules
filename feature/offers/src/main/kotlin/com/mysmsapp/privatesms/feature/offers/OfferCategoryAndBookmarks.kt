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
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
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
    val offerCount: Int = 0,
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

internal interface OfferBookmarkDiskIo {
    fun read(bookmarksFile: File): Set<String>

    fun write(
        bookmarksFile: File,
        ids: Set<String>,
    )

    fun delete(bookmarksFile: File)
}

internal object DefaultOfferBookmarkDiskIo : OfferBookmarkDiskIo {
    override fun read(bookmarksFile: File): Set<String> {
        if (!bookmarksFile.exists()) return emptySet()
        return bookmarksFile
            .readLines(Charsets.UTF_8)
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()
    }

    override fun write(
        bookmarksFile: File,
        ids: Set<String>,
    ) {
        bookmarksFile.parentFile?.mkdirs()
        val tempFile = tempFileFor(bookmarksFile)
        tempFile.writeText(ids.sorted().joinToString(separator = "\n"), Charsets.UTF_8)
        if (!tempFile.renameTo(bookmarksFile)) {
            tempFile.copyTo(bookmarksFile, overwrite = true)
            tempFile.delete()
        }
    }

    override fun delete(bookmarksFile: File) {
        if (bookmarksFile.exists()) {
            bookmarksFile.delete()
        }
        val tempFile = tempFileFor(bookmarksFile)
        if (tempFile.exists()) {
            tempFile.delete()
        }
    }

    private fun tempFileFor(bookmarksFile: File): File = File(bookmarksFile.parentFile, "${bookmarksFile.name}.tmp")
}

@Singleton
class FileOfferBookmarkStore internal constructor(
    private val bookmarksFile: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val diskIo: OfferBookmarkDiskIo = DefaultOfferBookmarkDiskIo,
) : OfferBookmarkStore {
    @Inject
    constructor(
        @ApplicationContext context: Context,
    ) : this(
        bookmarksFile = File(context.filesDir, BOOKMARKS_FILE_NAME),
        ioDispatcher = Dispatchers.IO,
    )

    private data class PersistenceProgress(
        val erasureGen: Int = 0,
        val writeGen: Long = 0L,
    )

    private sealed interface PendingDiskAction {
        data class Delete(
            val erasureGen: Int,
        ) : PendingDiskAction

        data class Write(
            val erasureGen: Int,
            val writeGen: Long,
            val snapshot: Set<String>,
        ) : PendingDiskAction
    }

    private val stateLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val state = MutableStateFlow<Set<String>>(emptySet())
    override val bookmarkedOfferIds: StateFlow<Set<String>> = state.asStateFlow()

    private var loadedFromDisk: Boolean = false
    private var erasureGeneration: Int = 0
    private var writeGeneration: Long = 0L
    private var persistedErasureGeneration: Int = 0
    private var persistedWriteGeneration: Long = 0L

    private val persistenceSignals = Channel<Unit>(Channel.CONFLATED)
    private val persistedProgressFlow = MutableStateFlow(PersistenceProgress())

    private val erasureListener: () -> Unit = {
        markErasedAndSignal()
    }

    private val initialLoadJob: Job

    init {
        scope.launch {
            while (persistenceSignals.receiveCatching().isSuccess) {
                drainPendingPersistence()
            }
        }
        DatabaseDataErasureNotifier.registerListener(erasureListener)
        initialLoadJob =
            scope.launch {
                performInitialLoad()
            }
    }

    override suspend fun toggleBookmark(offerId: String): Boolean {
        awaitInitialLoad()
        val nowBookmarked =
            synchronized(stateLock) {
                val current = state.value
                val nextBookmarked = offerId !in current
                state.value = if (nextBookmarked) current + offerId else current - offerId
                writeGeneration += 1L
                nextBookmarked
            }
        persistenceSignals.trySend(Unit)
        return nowBookmarked
    }

    override suspend fun setBookmarked(
        offerId: String,
        bookmarked: Boolean,
    ) {
        awaitInitialLoad()
        val changed =
            synchronized(stateLock) {
                val current = state.value
                val updated = if (bookmarked) current + offerId else current - offerId
                if (updated != current) {
                    state.value = updated
                    writeGeneration += 1L
                    true
                } else {
                    false
                }
            }
        if (changed) {
            persistenceSignals.trySend(Unit)
        }
    }

    override suspend fun clearAll() {
        val targetErasureGen = markErasedAndSignal()
        persistedProgressFlow.first { it.erasureGen >= targetErasureGen }
    }

    private suspend fun awaitInitialLoad() {
        val alreadyLoaded = synchronized(stateLock) { loadedFromDisk }
        if (!alreadyLoaded) {
            initialLoadJob.join()
        }
    }

    private fun performInitialLoad() {
        val loadErasureGen =
            synchronized(stateLock) {
                if (loadedFromDisk) return
                erasureGeneration
            }
        val diskIds = runCatching { diskIo.read(bookmarksFile) }.getOrDefault(emptySet())
        synchronized(stateLock) {
            if (!loadedFromDisk && erasureGeneration == loadErasureGen) {
                loadedFromDisk = true
                if (diskIds.isNotEmpty()) {
                    state.value = state.value + diskIds
                }
            }
        }
    }

    private fun markErasedAndSignal(): Int {
        val targetErasureGen =
            synchronized(stateLock) {
                erasureGeneration += 1
                loadedFromDisk = true
                state.value = emptySet()
                persistedWriteGeneration = writeGeneration
                erasureGeneration
            }
        persistenceSignals.trySend(Unit)
        return targetErasureGen
    }

    private fun drainPendingPersistence() {
        while (true) {
            val action =
                synchronized(stateLock) {
                    when {
                        persistedErasureGeneration < erasureGeneration -> {
                            PendingDiskAction.Delete(erasureGen = erasureGeneration)
                        }
                        persistedWriteGeneration < writeGeneration -> {
                            PendingDiskAction.Write(
                                erasureGen = erasureGeneration,
                                writeGen = writeGeneration,
                                snapshot = state.value,
                            )
                        }
                        else -> null
                    }
                } ?: return

            when (action) {
                is PendingDiskAction.Delete -> {
                    runCatching { diskIo.delete(bookmarksFile) }
                    val progress =
                        synchronized(stateLock) {
                            if (persistedErasureGeneration < action.erasureGen) {
                                persistedErasureGeneration = action.erasureGen
                            }
                            PersistenceProgress(persistedErasureGeneration, persistedWriteGeneration)
                        }
                    persistedProgressFlow.value = progress
                }
                is PendingDiskAction.Write -> {
                    runCatching { diskIo.write(bookmarksFile, action.snapshot) }
                    val progress =
                        synchronized(stateLock) {
                            if (erasureGeneration == action.erasureGen && persistedWriteGeneration < action.writeGen) {
                                persistedWriteGeneration = action.writeGen
                            }
                            PersistenceProgress(persistedErasureGeneration, persistedWriteGeneration)
                        }
                    persistedProgressFlow.value = progress
                }
            }
        }
    }

    internal suspend fun awaitInitialLoadForTest() {
        initialLoadJob.join()
    }

    internal suspend fun awaitPendingPersistence() {
        val (targetErasureGen, targetWriteGen) =
            synchronized(stateLock) {
                erasureGeneration to writeGeneration
            }
        persistedProgressFlow.first { progress ->
            progress.erasureGen >= targetErasureGen &&
                (progress.writeGen >= targetWriteGen || progress.erasureGen > targetErasureGen)
        }
    }

    internal fun close() {
        DatabaseDataErasureNotifier.unregisterListener(erasureListener)
        persistenceSignals.close()
        scope.cancel()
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
