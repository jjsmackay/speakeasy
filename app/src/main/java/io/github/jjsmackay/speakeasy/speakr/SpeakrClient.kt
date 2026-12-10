package io.github.jjsmackay.speakeasy.speakr

import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Forbidden
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.HttpError
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Ok
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Unauthorized
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Unreachable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.UnknownHostException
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
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response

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
            !response.isSuccessful -> HttpError(response.code, decodeOrNull(ErrorBody.serializer(), body)?.code)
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
    private class ErrorBody(
        val code: String? = null,
        @SerialName("required_scopes") val requiredScopes: List<String>? = null,
    )

    companion object {
        /** [SpeakrResult.HttpError.errorCode] for a success response whose body didn't parse. */
        const val INVALID_RESPONSE = "invalid_response"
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

private fun reasonFor(e: IOException): UnreachableReason {
    // OkHttp tries each address in turn and throws the last failure with the earlier ones
    // suppressed, and coroutines may rethrow a copy with the original as its cause. A TLS failure
    // on any address says more than a refusal on another, for example a server that answers on
    // IPv4 but not on IPv6.
    val failures = generateSequence<Throwable>(e) { it.cause }.flatMap { sequenceOf(it) + it.suppressed }
    return if (failures.any { it is SSLException }) UnreachableReason.TLS_FAILED else reasonForOne(e)
}

private fun reasonForOne(e: IOException): UnreachableReason = when (e) {
    is UnknownHostException -> UnreachableReason.HOST_NOT_FOUND
    is ConnectException -> UnreachableReason.CONNECTION_REFUSED
    is InterruptedIOException -> UnreachableReason.TIMED_OUT
    else -> UnreachableReason.NETWORK
}
