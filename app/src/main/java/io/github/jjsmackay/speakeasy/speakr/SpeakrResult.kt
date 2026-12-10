package io.github.jjsmackay.speakeasy.speakr

/** The outcome of one Speakr API call. */
sealed interface SpeakrResult<out T> {
    data class Ok<T>(val value: T) : SpeakrResult<T>

    /** 401: the token is unknown, revoked or expired. */
    data object Unauthorized : SpeakrResult<Nothing>

    /** The token lacks scopes the call needs. [missingScopes] may be empty if Speakr didn't say. */
    data class Forbidden(val missingScopes: List<String>) : SpeakrResult<Nothing>

    /** No HTTP answer at all. Callers treat this as "try again later". */
    data class Unreachable(val reason: UnreachableReason) : SpeakrResult<Nothing>

    /** Any other answer, or a body that couldn't be read. [errorCode] is Speakr's `code`, if any. */
    data class HttpError(val code: Int, val errorCode: String?) : SpeakrResult<Nothing>
}

enum class UnreachableReason {
    HOST_NOT_FOUND,
    CONNECTION_REFUSED,
    TIMED_OUT,
    TLS_FAILED,
    NETWORK,
}

/** Transforms a [SpeakrResult.Ok] value and passes every failure through unchanged. */
inline fun <T, R> SpeakrResult<T>.map(transform: (T) -> R): SpeakrResult<R> = when (this) {
    is SpeakrResult.Ok -> SpeakrResult.Ok(transform(value))
    SpeakrResult.Unauthorized -> SpeakrResult.Unauthorized
    is SpeakrResult.Forbidden -> this
    is SpeakrResult.Unreachable -> this
    is SpeakrResult.HttpError -> this
}
