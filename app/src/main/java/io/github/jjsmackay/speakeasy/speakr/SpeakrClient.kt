package io.github.jjsmackay.speakeasy.speakr

import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Forbidden
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.HttpError
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Ok
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Unauthorized
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Unreachable
import io.github.jjsmackay.speakeasy.sync.UploadFile
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
import java.time.Duration
import java.time.Instant
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import okio.BufferedSink
import okio.source

/** What `GET /api/v1/tokens/current` says about the token. A scopeless token reports `full`. */
@Serializable
data class TokenInfo(val name: String? = null, val scopes: List<String> = emptyList())

/** A tag or folder as the pickers show it. */
@Serializable
data class Named(val id: Long, val name: String)

@Serializable
private class TagsResponse(val tags: List<Named> = emptyList())

/** Scopes Speakeasy needs: `upload` to send recordings, `read` to list tags and folders. */
val REQUIRED_SCOPES = listOf("upload", "read")

/** The required scopes [scopes] lacks; none if it includes `full`. */
fun missingScopes(scopes: List<String>): List<String> =
    if ("full" in scopes) emptyList() else REQUIRED_SCOPES.filterNot { it in scopes }

internal val SpeakrJson = Json { ignoreUnknownKeys = true }

/** One client for long-lived connection reuse; each [SpeakrClient] adds its own bearer header. */
private val sharedHttpClient: OkHttpClient by lazy {
    OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

/**
 * Talks to one Speakr instance with one token. [baseUrl] is a stored, validated base URL with no
 * trailing slash. The token is only ever sent in the `Authorization` header, and only to that
 * server. There is deliberately no logging interceptor.
 */
class SpeakrClient(baseUrl: String, token: String, http: OkHttpClient = sharedHttpClient) {
    private val base: HttpUrl = baseUrl.toHttpUrl()

    private val http: OkHttpClient = http.newBuilder()
        // Never follow a redirect from https down to http.
        .followSslRedirects(false)
        .addInterceptor(BearerInterceptor(base, token))
        .build()

    /** Fetches the token's details, and reports [Forbidden] if it lacks [REQUIRED_SCOPES]. */
    suspend fun tokenInfo(): SpeakrResult<TokenInfo> =
        when (val result = get("tokens/current", TokenInfo.serializer())) {
            is Ok -> missingScopes(result.value.scopes).let { if (it.isEmpty()) result else Forbidden(it) }
            else -> result
        }

    /** Tags the token's user can apply, from `{"tags": [...]}`. Needs `read`. */
    suspend fun tags(): SpeakrResult<List<Named>> = get("tags", TagsResponse.serializer()).map { it.tags }

    /** Folders the token's user can file into; empty when folders are off. Needs `read`. */
    suspend fun folders(): SpeakrResult<List<Named>> = get("folders", ListSerializer(Named.serializer()))

    /**
     * Uploads one recording to `POST /api/v1/recordings/upload`. Needs `upload`. The file is
     * streamed from [UploadFile.open], never copied, and nothing from the response body but the
     * recording ID and Speakr's error `code` leaves this method.
     */
    suspend fun upload(file: UploadFile): UploadResult {
        val url = base.newBuilder().addPathSegments("api/v1/recordings/upload").build()
        val request = Request.Builder().url(url).post(uploadBody(file)).build()
        return try {
            runInterruptible(Dispatchers.IO) {
                uploadHttp.newCall(request).execute().use(::readUpload)
            }
        } catch (e: IOException) {
            if (e.causes().any { it is SourceReadException }) {
                UploadResult.SourceUnreadable
            } else {
                UploadResult.Transient(unreachable = reasonFor(e))
            }
        }
    }

    // Speakr probes the file before it answers, so allow longer than a read call.
    private val uploadHttp: OkHttpClient by lazy {
        this.http.newBuilder().readTimeout(UPLOAD_READ_TIMEOUT_SECONDS, TimeUnit.SECONDS).build()
    }

    private fun readUpload(response: Response): UploadResult {
        val body = response.body.string()
        val status = response.code
        return when (status) {
            // Any 2xx with an ID is taken as stored: safer than sending it again. One without an
            // ID is retried; the idempotency key stops a second copy.
            in 200..299 -> decodeOrNull(UploadBody.serializer(), body)
                ?.let { b -> b.id?.let { UploadResult.Accepted(it, b.replay) } }
                ?: UploadResult.Transient(httpCode = status)
            401, 403 -> UploadResult.AuthFailed
            // No upload endpoint here: the server URL points somewhere else.
            404, 405 -> UploadResult.WrongUrl(status)
            429 -> UploadResult.RateLimited(retryAfterSeconds(response.header("Retry-After")))
            // 400, 413 and any other 4xx: this file, as it is, won't be taken.
            in 400..499 -> UploadResult.Rejected(
                safeCode(decodeOrNull(ErrorBody.serializer(), body)?.code) ?: "http_$status",
            )
            507 -> UploadResult.QuotaFull
            else -> UploadResult.Transient(httpCode = status)
        }
    }

    private suspend fun <T> get(path: String, serializer: KSerializer<T>): SpeakrResult<T> {
        val url = base.newBuilder().addPathSegments("api/v1/").addPathSegments(path).build()
        val request = Request.Builder().url(url).get().build()
        return try {
            runInterruptible(Dispatchers.IO) {
                http.newCall(request).execute().use { response -> read(response, serializer) }
            }
        } catch (e: IOException) {
            Unreachable(reasonFor(e))
        }
    }

    private fun <T> read(response: Response, serializer: KSerializer<T>): SpeakrResult<T> {
        val body = response.body.string()
        return when {
            response.code == 401 -> Unauthorized
            response.code == 403 -> Forbidden(decodeOrNull(ErrorBody.serializer(), body)?.requiredScopes.orEmpty())
            !response.isSuccessful -> HttpError(response.code, safeCode(decodeOrNull(ErrorBody.serializer(), body)?.code))
            else -> decodeOrNull(serializer, body)?.let { Ok(it) } ?: HttpError(response.code, INVALID_RESPONSE)
        }
    }

    private fun <T> decodeOrNull(serializer: KSerializer<T>, body: String): T? =
        try {
            SpeakrJson.decodeFromString(serializer, body)
        } catch (_: SerializationException) {
            null
        } catch (_: IllegalArgumentException) {
            null
        }

    @Serializable
    private class UploadBody(
        val id: Long? = null,
        @SerialName("idempotent_replay") val replay: Boolean = false,
    )

    @Serializable
    private class ErrorBody(
        val code: String? = null,
        @SerialName("required_scopes") val requiredScopes: List<String>? = null,
    )

    companion object {
        /** [SpeakrResult.HttpError.errorCode] for a success response whose body didn't parse. */
        const val INVALID_RESPONSE = "invalid_response"

        /** Used when a 429 carries no usable `Retry-After`. */
        const val DEFAULT_RETRY_AFTER_SECONDS = 60L

        private const val UPLOAD_READ_TIMEOUT_SECONDS = 120L
    }
}

/** Adds the bearer header, but only to requests for the configured server. */
private class BearerInterceptor(private val base: HttpUrl, private val token: String) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url
        val sameServer = url.scheme == base.scheme && url.host == base.host && url.port == base.port
        if (!sameServer) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("Authorization", "Bearer $token").build())
    }
}

/** Recorder copies are MPEG-4 audio. */
private val AUDIO_MP4 = "audio/mp4".toMediaType()

/** The multipart form the spec's "Upload request" requirement sets out, and nothing more. */
internal fun uploadBody(file: UploadFile): MultipartBody {
    val builder = MultipartBody.Builder().setType(MultipartBody.FORM)
        .addFormDataPart("file", file.displayName, StreamBody(file))
        .addFormDataPart("idempotency_key", "pixel-recorder-${file.sha256}")
        .addFormDataPart("notes", "Pixel Recorder: ${file.displayName}")
    file.fileLastModifiedMillis?.let { builder.addFormDataPart("file_last_modified", it.toString()) }
    file.tagId?.let { builder.addFormDataPart("tag_ids[0]", it.toString()) }
    file.folderId?.let { builder.addFormDataPart("folder_id", it.toString()) }
    return builder.build()
}

/**
 * Streams the recording from a fresh stream on every write, so OkHttp may retry the body. A
 * failure to open or read the file, or a file that is no longer [UploadFile.sizeBytes] long, is
 * thrown as [SourceReadException], so [SpeakrClient.upload] can tell it from a network failure.
 */
private class StreamBody(private val file: UploadFile) : RequestBody() {
    override fun contentType(): MediaType = AUDIO_MP4

    override fun contentLength(): Long = file.sizeBytes

    override fun writeTo(sink: BufferedSink) {
        readingSource { file.open().source() }.use { source ->
            val buffer = Buffer()
            var total = 0L
            while (true) {
                val read = readingSource { source.read(buffer, READ_CHUNK) }
                if (read == -1L) break
                total += read
                if (total > file.sizeBytes) throw SourceReadException(null)
                sink.write(buffer, read)
            }
            if (total != file.sizeBytes) throw SourceReadException(null)
        }
    }

    /** Runs [block], which touches only the recording, turning any failure into [SourceReadException]. */
    private inline fun <T> readingSource(block: () -> T): T =
        try {
            block()
        } catch (e: IOException) {
            throw SourceReadException(e)
        } catch (e: RuntimeException) {
            // A SecurityException when the permission went, or a provider's IllegalStateException.
            throw SourceReadException(e)
        }

    private companion object {
        const val READ_CHUNK = 64 * 1024L
    }
}

/** The recording couldn't be opened or read mid-upload, or changed length. Not a network failure. */
private class SourceReadException(cause: Throwable?) : IOException("recording unreadable", cause)

/** [this], its causes, and everything suppressed along the way. */
private fun Throwable.causes(): Sequence<Throwable> =
    generateSequence(this) { it.cause }.flatMap { sequenceOf(it) + it.suppressed }

/**
 * Speakr's error `code` if it looks like one (`audio_decode_failed`), else null. Anything else
 * might be an echo of the request, so it is never shown.
 */
internal fun safeCode(code: String?): String? = code?.takeIf { SAFE_CODE.matches(it) }

private val SAFE_CODE = Regex("[a-z0-9_]{1,64}")

/** `Retry-After` in seconds, or an HTTP date; [SpeakrClient.DEFAULT_RETRY_AFTER_SECONDS] otherwise. */
internal fun retryAfterSeconds(header: String?, now: Instant = Instant.now()): Long {
    val value = header?.trim().orEmpty()
    value.toLongOrNull()?.let { return it.coerceAtLeast(0) }
    return try {
        val at = ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant()
        Duration.between(now, at).seconds.coerceAtLeast(0)
    } catch (_: DateTimeParseException) {
        SpeakrClient.DEFAULT_RETRY_AFTER_SECONDS
    }
}

private fun reasonFor(e: IOException): UnreachableReason {
    // OkHttp tries each address in turn and throws the last failure with the earlier ones
    // suppressed, and coroutines may rethrow a copy with the original as its cause. A TLS failure
    // on any address says more than a refusal on another, for example a server that answers on
    // IPv4 but not on IPv6.
    return if (e.causes().any { it is SSLException }) UnreachableReason.TLS_FAILED else reasonForOne(e)
}

private fun reasonForOne(e: IOException): UnreachableReason = when (e) {
    is UnknownHostException -> UnreachableReason.HOST_NOT_FOUND
    is ConnectException -> UnreachableReason.CONNECTION_REFUSED
    is InterruptedIOException -> UnreachableReason.TIMED_OUT
    else -> UnreachableReason.NETWORK
}
