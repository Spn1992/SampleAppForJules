package com.mysmsapp.privatesms.feature.backup.drive

import com.mysmsapp.privatesms.core.logging.PrivacySafeLogger
import com.mysmsapp.privatesms.core.model.DriveOAuthErrorType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.InputStream

internal const val RESUMABLE_CHUNK_ALIGNMENT_BYTES: Int = 256 * 1024
internal const val DEFAULT_RESUMABLE_CHUNK_BYTES: Int = 4 * 1024 * 1024

internal sealed interface ResumableUploadResult<out T> {
    data class Success<T>(
        val value: T,
    ) : ResumableUploadResult<T>

    data class Failure(
        val failure: DriveUploadOutcome.Failure,
    ) : ResumableUploadResult<Nothing>
}

internal class GoogleDriveResumableUploader(
    private val baseApiUrl: String,
    private val chunkSizeBytes: Int,
    private val logger: PrivacySafeLogger,
    private val executeCancellable: suspend (Request) -> Response,
) {
    init {
        require(chunkSizeBytes > 0 && chunkSizeBytes % RESUMABLE_CHUNK_ALIGNMENT_BYTES == 0) {
            "chunkSizeBytes must be a positive multiple of $RESUMABLE_CHUNK_ALIGNMENT_BYTES (got $chunkSizeBytes)"
        }
    }

    @Suppress("LongParameterList")
    suspend fun <T> upload(
        accessToken: String,
        metadataJson: String,
        totalSizeBytes: Long,
        openStream: () -> InputStream,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
        parseCompleted: (String) -> T,
    ): ResumableUploadResult<T> {
        for (sessionAttempt in 0..MAX_SESSION_RESTARTS) {
            currentCoroutineContext().ensureActive()
            val sessionUrl =
                when (
                    val init =
                        initiateSession(
                            accessToken = accessToken,
                            metadataJson = metadataJson,
                            totalSizeBytes = totalSizeBytes,
                            onAuthOrNotFound = onAuthOrNotFound,
                            diagnosticPrefix = diagnosticPrefix,
                            logFailureEvent = logFailureEvent,
                        )
                ) {
                    is SessionInitOutcome.Ready -> init.sessionUrl
                    is SessionInitOutcome.RetryableError -> {
                        if (sessionAttempt < MAX_SESSION_RESTARTS) {
                            continue
                        }
                        return ResumableUploadResult.Failure(init.failure)
                    }
                    is SessionInitOutcome.FatalFailure -> return ResumableUploadResult.Failure(init.failure)
                }

            val chunkBuffer = ByteArray(chunkSizeBytes)
            when (
                val sessionOutcome =
                    uploadChunksForSession(
                        sessionUrl = sessionUrl,
                        chunkBuffer = chunkBuffer,
                        totalSizeBytes = totalSizeBytes,
                        openStream = openStream,
                        onAuthOrNotFound = onAuthOrNotFound,
                        diagnosticPrefix = diagnosticPrefix,
                        logFailureEvent = logFailureEvent,
                        parseCompleted = parseCompleted,
                    )
            ) {
                is SessionUploadOutcome.Completed -> return ResumableUploadResult.Success(sessionOutcome.value)
                is SessionUploadOutcome.Failed -> return ResumableUploadResult.Failure(sessionOutcome.failure)
                is SessionUploadOutcome.RestartSession -> {
                    if (sessionAttempt >= MAX_SESSION_RESTARTS) {
                        return ResumableUploadResult.Failure(
                            DriveUploadOutcome.Failure(
                                errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                                diagnosticCode = "${diagnosticPrefix}_session_expired",
                            ),
                        )
                    }
                }
            }
        }
        return ResumableUploadResult.Failure(
            DriveUploadOutcome.Failure(
                errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                diagnosticCode = "${diagnosticPrefix}_session_expired",
            ),
        )
    }

    @Suppress("LongParameterList")
    private suspend fun initiateSession(
        accessToken: String,
        metadataJson: String,
        totalSizeBytes: Long,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
    ): SessionInitOutcome {
        val initUrl = "$baseApiUrl/upload/drive/v3/files?uploadType=resumable&fields=id,name,size,md5Checksum"
        val reqBuilder =
            Request
                .Builder()
                .url(initUrl)
                .header("Authorization", "Bearer $accessToken")
                .header("X-Upload-Content-Type", OCTET_STREAM_MIME)
                .post(metadataJson.toRequestBody(JSON_MEDIA_TYPE))
        if (totalSizeBytes >= 0L) {
            reqBuilder.header("X-Upload-Content-Length", totalSizeBytes.toString())
        }

        return try {
            executeCancellable(reqBuilder.build()).use { resp ->
                parseSessionInitResponse(
                    resp = resp,
                    onAuthOrNotFound = onAuthOrNotFound,
                    diagnosticPrefix = diagnosticPrefix,
                    logFailureEvent = logFailureEvent,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            SessionInitOutcome.FatalFailure(
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "${diagnosticPrefix}_io_exception",
                ),
            )
        }
    }

    private fun parseSessionInitResponse(
        resp: Response,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
    ): SessionInitOutcome {
        val respBody = resp.body?.string().orEmpty()
        if (!resp.isSuccessful) {
            val failure =
                handleHttpErrorResponse(
                    code = resp.code,
                    respBody = respBody,
                    onAuthOrNotFound = onAuthOrNotFound,
                    diagnosticPrefix = diagnosticPrefix,
                    logFailureEvent = logFailureEvent,
                )
            return if (resp.code in HTTP_SERVER_ERROR_MIN..HTTP_SERVER_ERROR_MAX) {
                SessionInitOutcome.RetryableError(failure)
            } else {
                SessionInitOutcome.FatalFailure(failure)
            }
        }
        val validatedUrl = validateSessionLocation(resp.header("Location"), baseApiUrl)
        if (validatedUrl == null) {
            logger.warn(
                event = logFailureEvent,
                attributes = mapOf("reason" to "invalid_resumable_location"),
            )
            return SessionInitOutcome.FatalFailure(
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NONE,
                    diagnosticCode = "${diagnosticPrefix}_invalid_location",
                ),
            )
        }
        return SessionInitOutcome.Ready(validatedUrl)
    }

    @Suppress("LongParameterList", "LongMethod", "CyclomaticComplexMethod")
    private suspend fun <T> uploadChunksForSession(
        sessionUrl: HttpUrl,
        chunkBuffer: ByteArray,
        totalSizeBytes: Long,
        openStream: () -> InputStream,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
        parseCompleted: (String) -> T,
    ): SessionUploadOutcome<T> {
        var offset = 0L
        var transientRetries = 0
        var activeStream: LookaheadStream? = null

        try {
            while (true) {
                currentCoroutineContext().ensureActive()
                activeStream = ensurePositionedStream(activeStream, offset, openStream)
                val bytesRead = activeStream.readChunk(chunkBuffer, chunkBuffer.size)
                if (bytesRead == 0 && totalSizeBytes >= 0L && offset < totalSizeBytes) {
                    logger.warn(
                        event = logFailureEvent,
                        attributes = mapOf("reason" to "unexpected_eof"),
                    )
                    return SessionUploadOutcome.Failed(
                        DriveUploadOutcome.Failure(
                            errorType = DriveOAuthErrorType.NONE,
                            diagnosticCode = "${diagnosticPrefix}_unexpected_eof",
                        ),
                    )
                }
                val isFinalChunk =
                    if (totalSizeBytes >= 0L) {
                        bytesRead == 0 || (offset + bytesRead >= totalSizeBytes)
                    } else {
                        bytesRead < chunkBuffer.size || activeStream.isAtEof()
                    }

                val contentRange =
                    if (bytesRead == 0) {
                        "bytes */$offset"
                    } else {
                        formatChunkContentRange(offset, bytesRead, totalSizeBytes, isFinalChunk)
                    }
                val body =
                    if (bytesRead == 0) {
                        ByteArray(0).toRequestBody(null)
                    } else {
                        chunkBuffer.toRequestBody(OCTET_STREAM_MEDIA_TYPE, offset = 0, byteCount = bytesRead)
                    }
                val putReq =
                    Request
                        .Builder()
                        .url(sessionUrl)
                        .header("Content-Range", contentRange)
                        .put(body)
                        .build()

                val putResult =
                    sendChunkPut(
                        putReq = putReq,
                        offset = offset,
                        bytesRead = bytesRead,
                        onAuthOrNotFound = onAuthOrNotFound,
                        diagnosticPrefix = diagnosticPrefix,
                        logFailureEvent = logFailureEvent,
                        parseCompleted = parseCompleted,
                    )

                val terminal =
                    when (putResult) {
                        is ChunkPutOutcome.Completed -> SessionUploadOutcome.Completed(putResult.value)
                        is ChunkPutOutcome.AdvanceOffset -> {
                            val stalled = putResult.nextOffset <= offset
                            transientRetries = nextTransientRetryCount(stalled, transientRetries)
                            offset = putResult.nextOffset
                            checkStalled308(logger, stalled, transientRetries, diagnosticPrefix, logFailureEvent)
                                ?.let(SessionUploadOutcome<T>::Failed)
                        }
                        is ChunkPutOutcome.RestartSession -> SessionUploadOutcome.RestartSession
                        is ChunkPutOutcome.FatalFailure -> SessionUploadOutcome.Failed(putResult.failure)
                        is ChunkPutOutcome.TransientError -> {
                            activeStream.closeQuietly()
                            activeStream = null
                            transientRetries++
                            handleTransientChunkError(
                                failure = putResult.failure,
                                transientRetries = transientRetries,
                                sessionUrl = sessionUrl,
                                totalSizeBytes = totalSizeBytes,
                                onAuthOrNotFound = onAuthOrNotFound,
                                diagnosticPrefix = diagnosticPrefix,
                                logFailureEvent = logFailureEvent,
                                parseCompleted = parseCompleted,
                                onResumeAt = { offset = it },
                            )
                        }
                    }
                if (terminal != null) return terminal
            }
        } finally {
            activeStream?.closeQuietly()
        }
    }

    @Suppress("LongParameterList")
    private suspend fun <T> handleTransientChunkError(
        failure: DriveUploadOutcome.Failure,
        transientRetries: Int,
        sessionUrl: HttpUrl,
        totalSizeBytes: Long,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
        parseCompleted: (String) -> T,
        onResumeAt: (Long) -> Unit,
    ): SessionUploadOutcome<T>? {
        if (transientRetries > MAX_TRANSIENT_RETRIES) {
            return SessionUploadOutcome.Failed(failure)
        }
        val probe =
            queryUploadOffset(
                sessionUrl = sessionUrl,
                totalSizeBytes = totalSizeBytes,
                onAuthOrNotFound = onAuthOrNotFound,
                diagnosticPrefix = diagnosticPrefix,
                logFailureEvent = logFailureEvent,
                parseCompleted = parseCompleted,
            )
        return applyProbeOutcome(probe, transientRetries, onResumeAt)
    }

    private fun <T> applyProbeOutcome(
        probe: ProbeOutcome<T>,
        transientRetries: Int,
        onResumeAt: (Long) -> Unit,
    ): SessionUploadOutcome<T>? =
        when (probe) {
            is ProbeOutcome.Completed -> SessionUploadOutcome.Completed(probe.value)
            is ProbeOutcome.ResumeAt -> {
                onResumeAt(probe.offset)
                null
            }
            is ProbeOutcome.RestartSession -> SessionUploadOutcome.RestartSession
            is ProbeOutcome.Failed -> SessionUploadOutcome.Failed(probe.failure)
            is ProbeOutcome.TransientError ->
                if (transientRetries >= MAX_TRANSIENT_RETRIES) {
                    SessionUploadOutcome.Failed(probe.failure)
                } else {
                    null
                }
        }

    @Suppress("LongParameterList")
    private fun <T> classifyChunkPutResponse(
        resp: Response,
        offset: Long,
        bytesRead: Int,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
        parseCompleted: (String) -> T,
    ): ChunkPutOutcome<T> {
        val code = resp.code
        val respBody = resp.body?.string().orEmpty()
        return when {
            code == HTTP_OK || code == HTTP_CREATED ->
                ChunkPutOutcome.Completed(parseCompleted(respBody))
            code == HTTP_RESUME_INCOMPLETE -> {
                val nextOffset = parseRangeNextOffset(resp.header("Range")) ?: (offset + bytesRead)
                ChunkPutOutcome.AdvanceOffset(nextOffset)
            }
            code == HTTP_NOT_FOUND || code == HTTP_GONE ->
                ChunkPutOutcome.RestartSession
            code in HTTP_SERVER_ERROR_MIN..HTTP_SERVER_ERROR_MAX ->
                ChunkPutOutcome.TransientError(
                    handleHttpErrorResponse(
                        code = code,
                        respBody = respBody,
                        onAuthOrNotFound = onAuthOrNotFound,
                        diagnosticPrefix = diagnosticPrefix,
                        logFailureEvent = logFailureEvent,
                    ),
                )
            else ->
                ChunkPutOutcome.FatalFailure(
                    handleHttpErrorResponse(
                        code = code,
                        respBody = respBody,
                        onAuthOrNotFound = onAuthOrNotFound,
                        diagnosticPrefix = diagnosticPrefix,
                        logFailureEvent = logFailureEvent,
                    ),
                )
        }
    }

    @Suppress("LongParameterList")
    private suspend fun <T> queryUploadOffset(
        sessionUrl: HttpUrl,
        totalSizeBytes: Long,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
        parseCompleted: (String) -> T,
    ): ProbeOutcome<T> {
        val rangeHeader = if (totalSizeBytes >= 0L) "bytes */$totalSizeBytes" else "bytes */*"
        val probeReq =
            Request
                .Builder()
                .url(sessionUrl)
                .header("Content-Range", rangeHeader)
                .put(ByteArray(0).toRequestBody(null))
                .build()
        return try {
            executeCancellable(probeReq).use { resp ->
                val code = resp.code
                val respBody = resp.body?.string().orEmpty()
                when {
                    code == HTTP_OK || code == HTTP_CREATED ->
                        ProbeOutcome.Completed(parseCompleted(respBody))
                    code == HTTP_RESUME_INCOMPLETE -> {
                        val nextOffset = parseRangeNextOffset(resp.header("Range")) ?: 0L
                        ProbeOutcome.ResumeAt(nextOffset)
                    }
                    code == HTTP_NOT_FOUND || code == HTTP_GONE ->
                        ProbeOutcome.RestartSession
                    code in HTTP_SERVER_ERROR_MIN..HTTP_SERVER_ERROR_MAX ->
                        ProbeOutcome.TransientError(
                            handleHttpErrorResponse(
                                code = code,
                                respBody = respBody,
                                onAuthOrNotFound = onAuthOrNotFound,
                                diagnosticPrefix = diagnosticPrefix,
                                logFailureEvent = logFailureEvent,
                            ),
                        )
                    else ->
                        ProbeOutcome.Failed(
                            handleHttpErrorResponse(
                                code = code,
                                respBody = respBody,
                                onAuthOrNotFound = onAuthOrNotFound,
                                diagnosticPrefix = diagnosticPrefix,
                                logFailureEvent = logFailureEvent,
                            ),
                        )
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            ProbeOutcome.TransientError(
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "${diagnosticPrefix}_io_exception",
                ),
            )
        }
    }

    private fun handleHttpErrorResponse(
        code: Int,
        respBody: String,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
    ): DriveUploadOutcome.Failure {
        if (code == HTTP_NOT_FOUND || code == HTTP_UNAUTHORIZED || code == HTTP_FORBIDDEN) {
            onAuthOrNotFound()
        }
        val errType = DriveOAuthTokenTracker.classifyOAuthErrorPayload(code, respBody)
        val diagCode =
            if (DriveOAuthTokenTracker.isQuotaErrorPayload(respBody)) {
                "${diagnosticPrefix}_quota_$code"
            } else {
                "${diagnosticPrefix}_$code"
            }
        logger.warn(
            event = logFailureEvent,
            attributes = mapOf("statusCode" to code.toString()),
        )
        return DriveUploadOutcome.Failure(errType, diagCode)
    }

    @Suppress("LongParameterList")
    private suspend fun <T> sendChunkPut(
        putReq: Request,
        offset: Long,
        bytesRead: Int,
        onAuthOrNotFound: () -> Unit,
        diagnosticPrefix: String,
        logFailureEvent: String,
        parseCompleted: (String) -> T,
    ): ChunkPutOutcome<T> =
        try {
            executeCancellable(putReq).use { resp ->
                classifyChunkPutResponse(
                    resp = resp,
                    offset = offset,
                    bytesRead = bytesRead,
                    onAuthOrNotFound = onAuthOrNotFound,
                    diagnosticPrefix = diagnosticPrefix,
                    logFailureEvent = logFailureEvent,
                    parseCompleted = parseCompleted,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: IOException) {
            ChunkPutOutcome.TransientError(
                DriveUploadOutcome.Failure(
                    errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
                    diagnosticCode = "${diagnosticPrefix}_io_exception",
                ),
            )
        }

    private sealed interface SessionInitOutcome {
        data class Ready(
            val sessionUrl: HttpUrl,
        ) : SessionInitOutcome

        data class RetryableError(
            val failure: DriveUploadOutcome.Failure,
        ) : SessionInitOutcome

        data class FatalFailure(
            val failure: DriveUploadOutcome.Failure,
        ) : SessionInitOutcome
    }

    private sealed interface SessionUploadOutcome<out T> {
        data class Completed<T>(
            val value: T,
        ) : SessionUploadOutcome<T>

        data object RestartSession : SessionUploadOutcome<Nothing>

        data class Failed(
            val failure: DriveUploadOutcome.Failure,
        ) : SessionUploadOutcome<Nothing>
    }

    private sealed interface ChunkPutOutcome<out T> {
        data class Completed<T>(
            val value: T,
        ) : ChunkPutOutcome<T>

        data class AdvanceOffset(
            val nextOffset: Long,
        ) : ChunkPutOutcome<Nothing>

        data object RestartSession : ChunkPutOutcome<Nothing>

        data class TransientError(
            val failure: DriveUploadOutcome.Failure,
        ) : ChunkPutOutcome<Nothing>

        data class FatalFailure(
            val failure: DriveUploadOutcome.Failure,
        ) : ChunkPutOutcome<Nothing>
    }

    private sealed interface ProbeOutcome<out T> {
        data class Completed<T>(
            val value: T,
        ) : ProbeOutcome<T>

        data class ResumeAt(
            val offset: Long,
        ) : ProbeOutcome<Nothing>

        data object RestartSession : ProbeOutcome<Nothing>

        data class TransientError(
            val failure: DriveUploadOutcome.Failure,
        ) : ProbeOutcome<Nothing>

        data class Failed(
            val failure: DriveUploadOutcome.Failure,
        ) : ProbeOutcome<Nothing>
    }

    companion object {
        private const val MAX_SESSION_RESTARTS = 2
        private const val MAX_TRANSIENT_RETRIES = 3
        private const val OCTET_STREAM_MIME = "application/octet-stream"
        private const val HTTP_OK = 200
        private const val HTTP_CREATED = 201
        private const val HTTP_RESUME_INCOMPLETE = 308
        private const val HTTP_UNAUTHORIZED = 401
        private const val HTTP_FORBIDDEN = 403
        private const val HTTP_NOT_FOUND = 404
        private const val HTTP_GONE = 410
        private const val HTTP_SERVER_ERROR_MIN = 500
        private const val HTTP_SERVER_ERROR_MAX = 599
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val OCTET_STREAM_MEDIA_TYPE = OCTET_STREAM_MIME.toMediaType()
    }
}

private const val SKIP_BUFFER_BYTES = 16 * 1024
private const val MAX_STALLED_308_RETRIES = 3
private val RANGE_HEADER_REGEX = Regex("""bytes=0-(\d+)""", RegexOption.IGNORE_CASE)

private fun nextTransientRetryCount(
    stalled: Boolean,
    currentRetries: Int,
): Int = if (stalled) currentRetries + 1 else 0

private fun checkStalled308(
    logger: PrivacySafeLogger,
    stalled: Boolean,
    transientRetries: Int,
    diagnosticPrefix: String,
    logFailureEvent: String,
): DriveUploadOutcome.Failure? {
    if (!stalled || transientRetries <= MAX_STALLED_308_RETRIES) return null
    logger.warn(
        event = logFailureEvent,
        attributes = mapOf("reason" to "stalled_308"),
    )
    return DriveUploadOutcome.Failure(
        errorType = DriveOAuthErrorType.NETWORK_UNAVAILABLE,
        diagnosticCode = "${diagnosticPrefix}_stalled_308",
    )
}

private fun validateSessionLocation(
    locationHeader: String?,
    baseApiUrl: String,
): HttpUrl? {
    val raw = locationHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val baseUrl = baseApiUrl.toHttpUrl()
    val resolved = baseUrl.resolve(raw) ?: return null
    if (resolved.isHttps) return resolved
    if (isLocalhostUrl(resolved) && isLocalhostUrl(baseUrl)) return resolved
    return null
}

private fun isLocalhostUrl(url: HttpUrl): Boolean =
    url.host.equals("localhost", ignoreCase = true) ||
        url.host == "127.0.0.1" ||
        url.host == "::1"

private fun formatChunkContentRange(
    offset: Long,
    bytesRead: Int,
    totalSizeBytes: Long,
    isFinalChunk: Boolean,
): String {
    if (bytesRead == 0 && offset == 0L) {
        return "bytes */0"
    }
    val lastByte = offset + bytesRead - 1L
    return when {
        totalSizeBytes >= 0L -> "bytes $offset-$lastByte/$totalSizeBytes"
        isFinalChunk -> "bytes $offset-$lastByte/${offset + bytesRead}"
        else -> "bytes $offset-$lastByte/*"
    }
}

private fun parseRangeNextOffset(rangeHeader: String?): Long? {
    if (rangeHeader.isNullOrBlank()) return null
    val match = RANGE_HEADER_REGEX.find(rangeHeader.trim()) ?: return null
    val endInclusive = match.groupValues[1].toLongOrNull() ?: return null
    return endInclusive + 1L
}

private fun ensurePositionedStream(
    current: LookaheadStream?,
    targetOffset: Long,
    openStream: () -> InputStream,
): LookaheadStream {
    if (current != null && current.position == targetOffset) {
        return current
    }
    current?.closeQuietly()
    val fresh = LookaheadStream(openStream())
    try {
        fresh.skipExact(targetOffset)
        return fresh
    } catch (ioe: IOException) {
        fresh.closeQuietly()
        throw ioe
    }
}

private class LookaheadStream(
    private val input: InputStream,
) {
    var position: Long = 0L
        private set
    private var hasLookahead: Boolean = false
    private var lookaheadByte: Int = -1

    fun readChunk(
        buffer: ByteArray,
        maxBytes: Int,
    ): Int {
        var total = 0
        if (hasLookahead && total < maxBytes) {
            hasLookahead = false
            if (lookaheadByte < 0) return 0
            buffer[total++] = lookaheadByte.toByte()
            position++
        }
        while (total < maxBytes) {
            val r = input.read(buffer, total, maxBytes - total)
            if (r < 0) break
            if (r > 0) {
                total += r
                position += r
            }
        }
        return total
    }

    fun isAtEof(): Boolean {
        if (!hasLookahead) {
            lookaheadByte = input.read()
            hasLookahead = true
        }
        return lookaheadByte < 0
    }

    fun skipExact(bytesToSkip: Long) {
        var remaining = bytesToSkip
        val discard = ByteArray(SKIP_BUFFER_BYTES)
        while (remaining > 0L) {
            val toRead = minOf(remaining, discard.size.toLong()).toInt()
            val r = input.read(discard, 0, toRead)
            if (r < 0) {
                throw IOException("Unexpected EOF while seeking upload stream to offset $bytesToSkip")
            }
            if (r > 0) {
                remaining -= r
                position += r
            }
        }
    }

    fun closeQuietly() {
        runCatching { input.close() }
    }
}
