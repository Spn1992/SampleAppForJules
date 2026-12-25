package com.mysmsapp.privatesms.feature.inbox

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.UUID
import kotlin.math.PI
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Per-conversation wallpaper categories persisted as JSON metadata in encrypted `AppMetadataDao`.
 */
enum class ChatWallpaperKind(
    val storageValue: String,
) {
    DEFAULT("DEFAULT"),
    SOLID("SOLID"),
    GRADIENT("GRADIENT"),
    PATTERN("PATTERN"),
    PHOTO("PHOTO"),
    ;

    companion object {
        fun fromStorageValue(raw: String?): ChatWallpaperKind =
            entries.firstOrNull { it.storageValue.equals(raw?.trim(), ignoreCase = true) }
                ?: DEFAULT
    }
}

/**
 * Curated offline solid-color wallpapers with distinct light and dark/AMOLED surface palettes.
 */
enum class ChatWallpaperSolidPreset(
    val storageId: String,
    @StringRes val labelRes: Int,
    val lightColor: Color,
    val darkColor: Color,
) {
    SAND(
        storageId = "SAND",
        labelRes = R.string.inbox_wallpaper_solid_sand,
        lightColor = Color(0xFFF5EFE6),
        darkColor = Color(0xFF1F1C18),
    ),
    SAGE(
        storageId = "SAGE",
        labelRes = R.string.inbox_wallpaper_solid_sage,
        lightColor = Color(0xFFEAF3EC),
        darkColor = Color(0xFF16211A),
    ),
    MIST(
        storageId = "MIST",
        labelRes = R.string.inbox_wallpaper_solid_mist,
        lightColor = Color(0xFFEAF1F8),
        darkColor = Color(0xFF151E28),
    ),
    LAVENDER(
        storageId = "LAVENDER",
        labelRes = R.string.inbox_wallpaper_solid_lavender,
        lightColor = Color(0xFFF1ECF8),
        darkColor = Color(0xFF1E1826),
    ),
    BLUSH(
        storageId = "BLUSH",
        labelRes = R.string.inbox_wallpaper_solid_blush,
        lightColor = Color(0xFFF8ECEF),
        darkColor = Color(0xFF25171C),
    ),
    SLATE(
        storageId = "SLATE",
        labelRes = R.string.inbox_wallpaper_solid_slate,
        lightColor = Color(0xFFECEFF1),
        darkColor = Color(0xFF181C20),
    ),
    ;

    fun resolvedColor(isDarkTheme: Boolean): Color = if (isDarkTheme) darkColor else lightColor

    companion object {
        fun fromStorageId(raw: String?): ChatWallpaperSolidPreset? =
            entries.firstOrNull { it.storageId.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Curated offline subtle vertical gradient wallpapers.
 */
enum class ChatWallpaperGradientPreset(
    val storageId: String,
    @StringRes val labelRes: Int,
    val lightStart: Color,
    val lightEnd: Color,
    val darkStart: Color,
    val darkEnd: Color,
) {
    DAWN(
        storageId = "DAWN",
        labelRes = R.string.inbox_wallpaper_gradient_dawn,
        lightStart = Color(0xFFFBEDE4),
        lightEnd = Color(0xFFF6E6F2),
        darkStart = Color(0xFF261B1A),
        darkEnd = Color(0xFF1D1824),
    ),
    SEAFOAM(
        storageId = "SEAFOAM",
        labelRes = R.string.inbox_wallpaper_gradient_seafoam,
        lightStart = Color(0xFFE6F4F1),
        lightEnd = Color(0xFFE8EEF8),
        darkStart = Color(0xFF142224),
        darkEnd = Color(0xFF161C29),
    ),
    TWILIGHT(
        storageId = "TWILIGHT",
        labelRes = R.string.inbox_wallpaper_gradient_twilight,
        lightStart = Color(0xFFECEAF8),
        lightEnd = Color(0xFFE4EEF7),
        darkStart = Color(0xFF1B1829),
        darkEnd = Color(0xFF141E28),
    ),
    MEADOW(
        storageId = "MEADOW",
        labelRes = R.string.inbox_wallpaper_gradient_meadow,
        lightStart = Color(0xFFEBF4E8),
        lightEnd = Color(0xFFF5F1E3),
        darkStart = Color(0xFF162118),
        darkEnd = Color(0xFF211E16),
    ),
    ;

    fun resolvedColors(isDarkTheme: Boolean): List<Color> = if (isDarkTheme) listOf(darkStart, darkEnd) else listOf(lightStart, lightEnd)

    companion object {
        fun fromStorageId(raw: String?): ChatWallpaperGradientPreset? =
            entries.firstOrNull { it.storageId.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Curated offline vector pattern wallpapers drawn directly on Compose `Canvas`.
 */
enum class ChatWallpaperPatternPreset(
    val storageId: String,
    @StringRes val labelRes: Int,
    val lightBase: Color,
    val lightAccent: Color,
    val darkBase: Color,
    val darkAccent: Color,
) {
    DOTS(
        storageId = "DOTS",
        labelRes = R.string.inbox_wallpaper_pattern_dots,
        lightBase = Color(0xFFEDF3F8),
        lightAccent = Color(0x2E1565C0),
        darkBase = Color(0xFF151C24),
        darkAccent = Color(0x3390CAF9),
    ),
    DIAGONAL_LINES(
        storageId = "DIAGONAL_LINES",
        labelRes = R.string.inbox_wallpaper_pattern_lines,
        lightBase = Color(0xFFEDF4EE),
        lightAccent = Color(0x281B5E3A),
        darkBase = Color(0xFF152019),
        darkAccent = Color(0x3081C784),
    ),
    DIAMONDS(
        storageId = "DIAMONDS",
        labelRes = R.string.inbox_wallpaper_pattern_diamonds,
        lightBase = Color(0xFFF3EEF8),
        lightAccent = Color(0x285E2B8A),
        darkBase = Color(0xFF1D1724),
        darkAccent = Color(0x30CE93D8),
    ),
    WAVES(
        storageId = "WAVES",
        labelRes = R.string.inbox_wallpaper_pattern_waves,
        lightBase = Color(0xFFF6F0E8),
        lightAccent = Color(0x289E3B00),
        darkBase = Color(0xFF211B16),
        darkAccent = Color(0x30FFAB91),
    ),
    ;

    fun resolvedBase(isDarkTheme: Boolean): Color = if (isDarkTheme) darkBase else lightBase

    fun resolvedAccent(isDarkTheme: Boolean): Color = if (isDarkTheme) darkAccent else lightAccent

    companion object {
        fun fromStorageId(raw: String?): ChatWallpaperPatternPreset? =
            entries.firstOrNull { it.storageId.equals(raw?.trim(), ignoreCase = true) }
    }
}

/**
 * Per-thread wallpaper configuration persisted in encrypted `AppMetadataDao`.
 */
@Immutable
data class ChatWallpaperConfig(
    val kind: ChatWallpaperKind = ChatWallpaperKind.DEFAULT,
    val presetId: String? = null,
    val photoFileName: String? = null,
    val dimInDarkTheme: Boolean = true,
    val dimAmount: Float = DEFAULT_DARK_DIM_AMOUNT,
) {
    val isDefault: Boolean
        get() = kind == ChatWallpaperKind.DEFAULT

    val isBackupEligible: Boolean
        get() = kind == ChatWallpaperKind.SOLID || kind == ChatWallpaperKind.GRADIENT || kind == ChatWallpaperKind.PATTERN

    val sanitizedDimAmount: Float
        get() = sanitizeDimAmount(dimAmount)

    fun effectiveDarkDimAlpha(isDarkTheme: Boolean): Float =
        if (isDarkTheme && dimInDarkTheme && !isDefault) {
            sanitizedDimAmount
        } else {
            0f
        }

    fun toStorageJson(): String {
        val json = JSONObject()
        json.put(KEY_VERSION, STORAGE_VERSION)
        json.put(KEY_KIND, kind.storageValue)
        if (presetId != null && kind != ChatWallpaperKind.DEFAULT && kind != ChatWallpaperKind.PHOTO) {
            json.put(KEY_PRESET_ID, presetId)
        }
        if (kind == ChatWallpaperKind.PHOTO && photoFileName != null) {
            json.put(KEY_PHOTO_FILE_NAME, photoFileName)
        }
        json.put(KEY_DIM_IN_DARK, dimInDarkTheme)
        json.put(KEY_DIM_AMOUNT, (sanitizedDimAmount * 100f).roundToInt() / 100.0)
        return json.toString()
    }

    companion object {
        const val STORAGE_VERSION: Int = 1
        const val MIN_DARK_DIM_AMOUNT: Float = 0f
        const val MAX_DARK_DIM_AMOUNT: Float = 0.75f
        const val DEFAULT_DARK_DIM_AMOUNT: Float = 0.35f

        private const val KEY_VERSION = "v"
        private const val KEY_KIND = "kind"
        private const val KEY_PRESET_ID = "presetId"
        private const val KEY_PHOTO_FILE_NAME = "photoFileName"
        private const val KEY_DIM_IN_DARK = "dimInDarkTheme"
        private const val KEY_DIM_AMOUNT = "dimAmount"

        val DEFAULT: ChatWallpaperConfig = ChatWallpaperConfig()

        fun solid(
            preset: ChatWallpaperSolidPreset,
            dimInDarkTheme: Boolean = true,
            dimAmount: Float = DEFAULT_DARK_DIM_AMOUNT,
        ): ChatWallpaperConfig =
            ChatWallpaperConfig(
                kind = ChatWallpaperKind.SOLID,
                presetId = preset.storageId,
                dimInDarkTheme = dimInDarkTheme,
                dimAmount = sanitizeDimAmount(dimAmount),
            )

        fun gradient(
            preset: ChatWallpaperGradientPreset,
            dimInDarkTheme: Boolean = true,
            dimAmount: Float = DEFAULT_DARK_DIM_AMOUNT,
        ): ChatWallpaperConfig =
            ChatWallpaperConfig(
                kind = ChatWallpaperKind.GRADIENT,
                presetId = preset.storageId,
                dimInDarkTheme = dimInDarkTheme,
                dimAmount = sanitizeDimAmount(dimAmount),
            )

        fun pattern(
            preset: ChatWallpaperPatternPreset,
            dimInDarkTheme: Boolean = true,
            dimAmount: Float = DEFAULT_DARK_DIM_AMOUNT,
        ): ChatWallpaperConfig =
            ChatWallpaperConfig(
                kind = ChatWallpaperKind.PATTERN,
                presetId = preset.storageId,
                dimInDarkTheme = dimInDarkTheme,
                dimAmount = sanitizeDimAmount(dimAmount),
            )

        fun photo(
            fileName: String,
            dimInDarkTheme: Boolean = true,
            dimAmount: Float = DEFAULT_DARK_DIM_AMOUNT,
        ): ChatWallpaperConfig =
            if (ConversationWallpaperStorage.isSafePhotoFileName(fileName)) {
                ChatWallpaperConfig(
                    kind = ChatWallpaperKind.PHOTO,
                    photoFileName = fileName,
                    dimInDarkTheme = dimInDarkTheme,
                    dimAmount = sanitizeDimAmount(dimAmount),
                )
            } else {
                DEFAULT
            }

        fun sanitizeDimAmount(raw: Float): Float =
            if (raw.isFinite()) {
                raw.coerceIn(MIN_DARK_DIM_AMOUNT, MAX_DARK_DIM_AMOUNT)
            } else {
                DEFAULT_DARK_DIM_AMOUNT
            }

        @Suppress("TooGenericExceptionCaught")
        fun fromStorageJson(raw: String?): ChatWallpaperConfig {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty()) return DEFAULT
            return try {
                val json = JSONObject(trimmed)
                val kind = ChatWallpaperKind.fromStorageValue(json.optString(KEY_KIND, ""))
                val dimInDark = json.optBoolean(KEY_DIM_IN_DARK, true)
                val dimAmount = sanitizeDimAmount(json.optDouble(KEY_DIM_AMOUNT, DEFAULT_DARK_DIM_AMOUNT.toDouble()).toFloat())
                parseValidatedConfig(
                    kind = kind,
                    presetId = json.optString(KEY_PRESET_ID, "").takeIf { it.isNotBlank() },
                    photoFileName = json.optString(KEY_PHOTO_FILE_NAME, "").takeIf { it.isNotBlank() },
                    dimInDark = dimInDark,
                    dimAmount = dimAmount,
                )
            } catch (_: Exception) {
                DEFAULT
            }
        }

        private fun parseValidatedConfig(
            kind: ChatWallpaperKind,
            presetId: String?,
            photoFileName: String?,
            dimInDark: Boolean,
            dimAmount: Float,
        ): ChatWallpaperConfig =
            when (kind) {
                ChatWallpaperKind.DEFAULT -> DEFAULT
                ChatWallpaperKind.SOLID ->
                    ChatWallpaperSolidPreset.fromStorageId(presetId)?.let {
                        solid(preset = it, dimInDarkTheme = dimInDark, dimAmount = dimAmount)
                    } ?: DEFAULT
                ChatWallpaperKind.GRADIENT ->
                    ChatWallpaperGradientPreset.fromStorageId(presetId)?.let {
                        gradient(preset = it, dimInDarkTheme = dimInDark, dimAmount = dimAmount)
                    } ?: DEFAULT
                ChatWallpaperKind.PATTERN ->
                    ChatWallpaperPatternPreset.fromStorageId(presetId)?.let {
                        pattern(preset = it, dimInDarkTheme = dimInDark, dimAmount = dimAmount)
                    } ?: DEFAULT
                ChatWallpaperKind.PHOTO ->
                    photoFileName?.let {
                        photo(fileName = it, dimInDarkTheme = dimInDark, dimAmount = dimAmount)
                    } ?: DEFAULT
            }
    }
}

/**
 * Manages downsampled app-private copies of Photo Picker wallpapers under `filesDir/chat_wallpapers/`
 * so revoked gallery URIs never break rendering and obsolete copies are cleaned up on replace/reset.
 */
object ConversationWallpaperStorage {
    internal const val WALLPAPER_DIR_NAME: String = "chat_wallpapers"
    internal const val MAX_WALLPAPER_DIMENSION_PX: Int = 1440
    private const val JPEG_QUALITY: Int = 86
    private val SAFE_FILE_NAME_REGEX = Regex("^[A-Za-z0-9._-]{1,128}$")

    fun wallpaperDirectory(context: Context): File = File(context.filesDir, WALLPAPER_DIR_NAME)

    fun isSafePhotoFileName(fileName: String?): Boolean {
        val candidate = fileName?.trim().orEmpty()
        if (candidate.isEmpty()) return false
        if (candidate.contains("..") || candidate.contains('/') || candidate.contains('\\')) return false
        return SAFE_FILE_NAME_REGEX.matches(candidate)
    }

    fun resolvePhotoFile(
        context: Context,
        fileName: String?,
    ): File? {
        if (!isSafePhotoFileName(fileName)) return null
        val dir = wallpaperDirectory(context)
        val candidate = File(dir, fileName!!.trim())
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return null
        val candidateCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return null
        if (!candidateCanonical.startsWith("$dirCanonical${File.separator}")) return null
        return candidate.takeIf { it.isFile && it.canRead() && it.length() > 0L }
    }

    fun deletePhotoFile(
        context: Context,
        fileName: String?,
    ): Boolean {
        if (!isSafePhotoFileName(fileName)) return false
        val dir = wallpaperDirectory(context)
        val candidate = File(dir, fileName!!.trim())
        val dirCanonical = runCatching { dir.canonicalPath }.getOrNull() ?: return false
        val candidateCanonical = runCatching { candidate.canonicalPath }.getOrNull() ?: return false
        if (!candidateCanonical.startsWith("$dirCanonical${File.separator}")) return false
        ConversationWallpaperBitmapCache.evict(candidate.absolutePath)
        return if (candidate.exists()) candidate.delete() else false
    }

    /**
     * Downsamples and copies the Photo Picker [sourceUri] into app-private storage.
     * Must be invoked off the main thread.
     */
    @Suppress("TooGenericExceptionCaught")
    fun importWallpaperPhoto(
        context: Context,
        sourceUri: Uri,
        threadKey: String,
    ): String? {
        val decoded = decodeBoundedBitmap(context, sourceUri) ?: return null
        val dir = wallpaperDirectory(context)
        if (!dir.exists() && !dir.mkdirs()) {
            decoded.recycle()
            return null
        }
        val safeHash = (threadKey.hashCode() and 0x7FFFFFFF).toString(16)
        val fileName = "wp_${safeHash}_${UUID.randomUUID().toString().replace("-", "").take(12)}.jpg"
        val tempFile = File(dir, "$fileName.tmp")
        val targetFile = File(dir, fileName)
        return try {
            tempFile.outputStream().use { output ->
                val compressed = decoded.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, output)
                output.flush()
                if (!compressed) {
                    tempFile.delete()
                    return null
                }
            }
            if (!tempFile.renameTo(targetFile)) {
                tempFile.copyTo(targetFile, overwrite = true)
                tempFile.delete()
            }
            fileName
        } catch (_: Exception) {
            tempFile.delete()
            targetFile.delete()
            null
        } finally {
            decoded.recycle()
        }
    }

    @Suppress("TooGenericExceptionCaught")
    private fun decodeBoundedBitmap(
        context: Context,
        sourceUri: Uri,
    ): Bitmap? {
        var sampled: Bitmap? = null
        var oriented: Bitmap? = null
        var scaled: Bitmap? = null
        var result: Bitmap? = null
        return try {
            val sampleSize = WallpaperExifHelper.computeSampleSizeForUri(context, sourceUri, MAX_WALLPAPER_DIMENSION_PX) ?: return null
            val orientation = WallpaperExifHelper.readExifOrientation(context, sourceUri)
            sampled = WallpaperExifHelper.decodeSampledBitmap(context, sourceUri, sampleSize) ?: return null
            oriented = WallpaperExifHelper.applyExifOrientation(sampled, orientation)
            WallpaperExifHelper.recycleIfReplaced(previous = sampled, replacement = oriented)
            scaled = scaleDownIfNeeded(oriented, MAX_WALLPAPER_DIMENSION_PX)
            WallpaperExifHelper.recycleIfReplaced(previous = oriented, replacement = scaled)
            result = scaled
            result
        } catch (_: Exception) {
            null
        } finally {
            WallpaperExifHelper.recycleExcept(result, scaled, oriented, sampled)
        }
    }

    internal fun computeInSampleSize(
        width: Int,
        height: Int,
        maxDimensionPx: Int,
    ): Int {
        var sampleSize = 1
        val maxSide = max(width, height)
        while ((maxSide / sampleSize) > maxDimensionPx * 2) {
            sampleSize *= 2
        }
        return sampleSize.coerceAtLeast(1)
    }

    private fun scaleDownIfNeeded(
        bitmap: Bitmap,
        maxDimensionPx: Int,
    ): Bitmap {
        val maxSide = max(bitmap.width, bitmap.height)
        if (maxSide <= maxDimensionPx) return bitmap
        val scale = maxDimensionPx.toFloat() / maxSide.toFloat()
        val targetWidth = (bitmap.width * scale).roundToInt().coerceAtLeast(1)
        val targetHeight = (bitmap.height * scale).roundToInt().coerceAtLeast(1)
        val scaled = Bitmap.createScaledBitmap(bitmap, targetWidth, targetHeight, true)
        if (scaled !== bitmap) {
            bitmap.recycle()
        }
        return scaled
    }
}

private object WallpaperExifHelper {
    private val TRANSFORMABLE_EXIF_ORIENTATIONS =
        intArrayOf(
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL,
            ExifInterface.ORIENTATION_ROTATE_180,
            ExifInterface.ORIENTATION_FLIP_VERTICAL,
            ExifInterface.ORIENTATION_TRANSPOSE,
            ExifInterface.ORIENTATION_ROTATE_90,
            ExifInterface.ORIENTATION_TRANSVERSE,
            ExifInterface.ORIENTATION_ROTATE_270,
        )

    fun openUriInputStream(
        context: Context,
        sourceUri: Uri,
    ) = if (sourceUri.scheme.equals("file", ignoreCase = true)) {
        sourceUri.path
            ?.let { File(it) }
            ?.takeIf { it.isFile && it.canRead() }
            ?.inputStream()
    } else {
        context.contentResolver.openInputStream(sourceUri)
    }

    fun computeSampleSizeForUri(
        context: Context,
        sourceUri: Uri,
        maxDimensionPx: Int,
    ): Int? {
        val boundsOptions = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = openUriInputStream(context, sourceUri) ?: return null
        boundsStream.use { stream ->
            BitmapFactory.decodeStream(stream, null, boundsOptions)
        }
        val rawWidth = boundsOptions.outWidth
        val rawHeight = boundsOptions.outHeight
        if (rawWidth <= 0 || rawHeight <= 0) return null
        return ConversationWallpaperStorage.computeInSampleSize(rawWidth, rawHeight, maxDimensionPx)
    }

    fun decodeSampledBitmap(
        context: Context,
        sourceUri: Uri,
        sampleSize: Int,
    ): Bitmap? {
        val decodeOptions =
            BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
        return openUriInputStream(context, sourceUri)?.use { stream ->
            BitmapFactory.decodeStream(stream, null, decodeOptions)
        }
    }

    fun readExifOrientation(
        context: Context,
        sourceUri: Uri,
    ): Int =
        try {
            openUriInputStream(context, sourceUri)?.use { stream ->
                val rawOrientation =
                    ExifInterface(stream).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL,
                    )
                if (rawOrientation in TRANSFORMABLE_EXIF_ORIENTATIONS) {
                    rawOrientation
                } else {
                    ExifInterface.ORIENTATION_NORMAL
                }
            } ?: ExifInterface.ORIENTATION_NORMAL
        } catch (_: IOException) {
            ExifInterface.ORIENTATION_NORMAL
        } catch (_: IllegalArgumentException) {
            ExifInterface.ORIENTATION_NORMAL
        }

    fun applyExifOrientation(
        bitmap: Bitmap,
        orientation: Int,
    ): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.setScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.setRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.setScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.setRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.setRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.setRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.setRotate(270f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    fun recycleIfReplaced(
        previous: Bitmap,
        replacement: Bitmap,
    ) {
        if (replacement !== previous && !previous.isRecycled) {
            previous.recycle()
        }
    }

    fun recycleExcept(
        keep: Bitmap?,
        vararg candidates: Bitmap?,
    ) {
        candidates
            .filterNotNull()
            .distinct()
            .filter { it !== keep && !it.isRecycled }
            .forEach(Bitmap::recycle)
    }
}

/**
 * Small bounded in-memory bitmap cache so conversation recompositions and scrolling never re-decode
 * custom wallpaper images on the main thread.
 */
internal object ConversationWallpaperBitmapCache {
    private const val MAX_ENTRIES = 4
    private val cache = LruCache<String, ImageBitmap>(MAX_ENTRIES)

    fun get(key: String): ImageBitmap? = synchronized(cache) { cache.get(key) }

    fun put(
        key: String,
        bitmap: ImageBitmap,
    ) {
        synchronized(cache) { cache.put(key, bitmap) }
    }

    fun evict(pathPrefix: String) {
        synchronized(cache) {
            val snapshot = cache.snapshot()
            snapshot.keys.filter { it.startsWith(pathPrefix) }.forEach { cache.remove(it) }
        }
    }

    fun clear() {
        synchronized(cache) { cache.evictAll() }
    }
}

internal class ConversationWallpaperController(
    val effectiveWallpaper: ChatWallpaperConfig,
    val isImportingWallpaperPhoto: Boolean = false,
    val onSelectWallpaper: (ChatWallpaperConfig) -> Unit,
    val onChoosePhoto: () -> Unit,
    val onResetWallpaper: () -> Unit,
)

@Composable
internal fun rememberConversationWallpaperController(
    threadKey: String,
    stateWallpaper: ChatWallpaperConfig,
    bridge: ConversationActionBridge?,
    reportActionFeedback: (String) -> Unit,
    stateIsImportingWallpaperPhoto: Boolean = false,
): ConversationWallpaperController {
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var localWallpaper by remember(threadKey) { mutableStateOf<ChatWallpaperConfig?>(null) }
    var localIsImportingWallpaperPhoto by remember(threadKey) { mutableStateOf(false) }
    val updatedFeedback = stringResource(R.string.inbox_feedback_chat_wallpaper_updated)
    val resetFeedback = stringResource(R.string.inbox_feedback_chat_wallpaper_reset)
    val photoErrorFeedback = stringResource(R.string.inbox_feedback_chat_wallpaper_photo_error)

    val onSelectBridge = bridge?.onSelectChatWallpaper
    val onPhotoBridge = bridge?.onSelectChatWallpaperPhoto
    val onResetBridge = bridge?.onResetChatWallpaper
    val effectiveWallpaper =
        if (onSelectBridge != null) {
            stateWallpaper
        } else {
            localWallpaper ?: stateWallpaper
        }
    val isImportingWallpaperPhoto =
        if (onPhotoBridge != null) {
            stateIsImportingWallpaperPhoto
        } else {
            localIsImportingWallpaperPhoto
        }

    val photoPickerLauncher =
        rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            if (uri == null) return@rememberLauncherForActivityResult
            if (onPhotoBridge != null) {
                onPhotoBridge(uri)
            } else {
                localIsImportingWallpaperPhoto = true
                coroutineScope.launch(Dispatchers.IO) {
                    try {
                        val previousFile = effectiveWallpaper.photoFileName
                        val importedFile =
                            ConversationWallpaperStorage.importWallpaperPhoto(
                                context = context,
                                sourceUri = uri,
                                threadKey = threadKey,
                            )
                        withContext(Dispatchers.Main) {
                            if (importedFile != null) {
                                localWallpaper =
                                    ChatWallpaperConfig.photo(
                                        fileName = importedFile,
                                        dimInDarkTheme = effectiveWallpaper.dimInDarkTheme,
                                        dimAmount = effectiveWallpaper.sanitizedDimAmount,
                                    )
                                reportActionFeedback(updatedFeedback)
                                if (previousFile != null && previousFile != importedFile) {
                                    coroutineScope.launch(Dispatchers.IO) {
                                        ConversationWallpaperStorage.deletePhotoFile(context, previousFile)
                                    }
                                }
                            } else {
                                reportActionFeedback(photoErrorFeedback)
                            }
                        }
                    } finally {
                        withContext(Dispatchers.Main) {
                            localIsImportingWallpaperPhoto = false
                        }
                    }
                }
            }
        }

    return ConversationWallpaperController(
        effectiveWallpaper = effectiveWallpaper,
        isImportingWallpaperPhoto = isImportingWallpaperPhoto,
        onSelectWallpaper = { wallpaper ->
            if (onSelectBridge != null) {
                onSelectBridge(wallpaper)
            } else {
                localWallpaper = wallpaper
                reportActionFeedback(updatedFeedback)
            }
        },
        onChoosePhoto = {
            photoPickerLauncher.launch(
                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
            )
        },
        onResetWallpaper = {
            if (onResetBridge != null) {
                onResetBridge()
            } else if (onSelectBridge != null) {
                onSelectBridge(ChatWallpaperConfig.DEFAULT)
            } else {
                localWallpaper = ChatWallpaperConfig.DEFAULT
                reportActionFeedback(resetFeedback)
            }
        },
    )
}

@Composable
internal fun ConversationWallpaperLayer(
    wallpaper: ChatWallpaperConfig,
    modifier: Modifier = Modifier,
) {
    if (wallpaper.isDefault) return
    val colors = MaterialTheme.colorScheme
    val isDarkTheme = colors.surface.luminance() < 0.5f
    val dimAlpha = wallpaper.effectiveDarkDimAlpha(isDarkTheme)

    Box(modifier = modifier.testTag("conversation_wallpaper_layer")) {
        when (wallpaper.kind) {
            ChatWallpaperKind.DEFAULT -> Unit
            ChatWallpaperKind.SOLID -> {
                val preset = ChatWallpaperSolidPreset.fromStorageId(wallpaper.presetId)
                if (preset != null) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(preset.resolvedColor(isDarkTheme))
                                .testTag("conversation_wallpaper_solid_${preset.name}"),
                    )
                }
            }

            ChatWallpaperKind.GRADIENT -> {
                val preset = ChatWallpaperGradientPreset.fromStorageId(wallpaper.presetId)
                if (preset != null) {
                    Box(
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .background(Brush.verticalGradient(preset.resolvedColors(isDarkTheme)))
                                .testTag("conversation_wallpaper_gradient_${preset.name}"),
                    )
                }
            }

            ChatWallpaperKind.PATTERN -> {
                val preset = ChatWallpaperPatternPreset.fromStorageId(wallpaper.presetId)
                if (preset != null) {
                    ConversationPatternCanvas(
                        preset = preset,
                        isDarkTheme = isDarkTheme,
                        modifier =
                            Modifier
                                .fillMaxSize()
                                .testTag("conversation_wallpaper_pattern_${preset.name}"),
                    )
                }
            }

            ChatWallpaperKind.PHOTO -> {
                ConversationPhotoWallpaper(
                    fileName = wallpaper.photoFileName,
                    isDarkTheme = isDarkTheme,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }

        if (dimAlpha > 0f) {
            Box(
                modifier =
                    Modifier
                        .fillMaxSize()
                        .background(Color.Black.copy(alpha = dimAlpha))
                        .testTag("conversation_wallpaper_dim_scrim"),
            )
        }
    }
}

@Composable
private fun ConversationPhotoWallpaper(
    fileName: String?,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val loadedBitmap by produceState<ImageBitmap?>(initialValue = null, key1 = fileName, key2 = context) {
        value =
            withContext(Dispatchers.IO) {
                val file = ConversationWallpaperStorage.resolvePhotoFile(context, fileName) ?: return@withContext null
                val cacheKey = "${file.absolutePath}:${file.lastModified()}"
                ConversationWallpaperBitmapCache.get(cacheKey)?.let { return@withContext it }
                val bitmap = runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() ?: return@withContext null
                val imageBitmap = bitmap.asImageBitmap()
                ConversationWallpaperBitmapCache.put(cacheKey, imageBitmap)
                imageBitmap
            }
    }

    val bitmap = loadedBitmap
    if (bitmap != null) {
        Box(modifier = modifier.testTag("conversation_wallpaper_photo")) {
            Image(
                bitmap = bitmap,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize(),
            )
            if (!isDarkTheme) {
                Box(
                    modifier =
                        Modifier
                            .fillMaxSize()
                            .background(Color.White.copy(alpha = 0.08f)),
                )
            }
        }
    }
}

@Composable
private fun ConversationPatternCanvas(
    preset: ChatWallpaperPatternPreset,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier,
) {
    val baseColor = preset.resolvedBase(isDarkTheme)
    val accentColor = preset.resolvedAccent(isDarkTheme)
    Canvas(modifier = modifier) {
        drawRect(color = baseColor)
        when (preset) {
            ChatWallpaperPatternPreset.DOTS -> drawDotsPattern(accentColor)
            ChatWallpaperPatternPreset.DIAGONAL_LINES -> drawDiagonalLinesPattern(accentColor)
            ChatWallpaperPatternPreset.DIAMONDS -> drawDiamondsPattern(accentColor)
            ChatWallpaperPatternPreset.WAVES -> drawWavesPattern(accentColor)
        }
    }
}

private fun DrawScope.drawDotsPattern(accentColor: Color) {
    val spacing = 24.dp.toPx()
    val radius = 2.2.dp.toPx()
    var row = 0
    var y = spacing / 2f
    while (y < size.height + spacing) {
        val xOffset = if (row % 2 == 0) 0f else spacing / 2f
        var x = xOffset
        while (x < size.width + spacing) {
            drawCircle(color = accentColor, radius = radius, center = Offset(x, y))
            x += spacing
        }
        y += spacing
        row++
    }
}

private fun DrawScope.drawDiagonalLinesPattern(accentColor: Color) {
    val spacing = 28.dp.toPx()
    val strokeWidth = 1.25.dp.toPx()
    var offset = -size.height
    while (offset < size.width + size.height) {
        drawLine(
            color = accentColor,
            start = Offset(offset, 0f),
            end = Offset(offset + size.height, size.height),
            strokeWidth = strokeWidth,
        )
        offset += spacing
    }
}

private fun DrawScope.drawDiamondsPattern(accentColor: Color) {
    val spacing = 36.dp.toPx()
    val half = 9.dp.toPx()
    val stroke = Stroke(width = 1.2.dp.toPx())
    var y = spacing / 2f
    var row = 0
    while (y < size.height + spacing) {
        val xOffset = if (row % 2 == 0) 0f else spacing / 2f
        var x = xOffset
        while (x < size.width + spacing) {
            val path =
                Path().apply {
                    moveTo(x, y - half)
                    lineTo(x + half, y)
                    lineTo(x, y + half)
                    lineTo(x - half, y)
                    close()
                }
            drawPath(path = path, color = accentColor, style = stroke)
            x += spacing
        }
        y += spacing
        row++
    }
}

private fun DrawScope.drawWavesPattern(accentColor: Color) {
    val rowSpacing = 32.dp.toPx()
    val amplitude = 6.dp.toPx()
    val wavelength = 64.dp.toPx()
    val stroke = Stroke(width = 1.3.dp.toPx())
    var baseY = rowSpacing / 2f
    while (baseY < size.height + rowSpacing) {
        val path = Path()
        var x = 0f
        var first = true
        while (x <= size.width + 8f) {
            val y = baseY + amplitude * sin((x / wavelength) * 2.0 * PI).toFloat()
            if (first) {
                path.moveTo(x, y)
                first = false
            } else {
                path.lineTo(x, y)
            }
            x += 8f
        }
        drawPath(path = path, color = accentColor, style = stroke)
        baseY += rowSpacing
    }
}
