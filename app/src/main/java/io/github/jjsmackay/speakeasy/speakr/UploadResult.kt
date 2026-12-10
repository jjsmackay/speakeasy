package io.github.jjsmackay.speakeasy.speakr

/**
 * Speakr's answer to one upload, reduced to what the sync engine acts on. No variant carries the
 * raw response body; [Rejected] carries only Speakr's parsed `code`.
 */
sealed interface UploadResult {
    /** 202, or 200 with `idempotent_replay: true`. [id] is the Speakr recording ID. */
    data class Accepted(val id: Long, val replay: Boolean) : UploadResult

    /** 400 or 413: this file won't be accepted as it is. [code] is Speakr's `code`, if any. */
    data class Rejected(val code: String?) : UploadResult

    /** 401 or 403: the token is wrong, revoked, or lacks the `upload` scope. */
    data object AuthFailed : UploadResult

    /** 429. [retryAfterSeconds] comes from `Retry-After`, or a default when it is missing. */
    data class RateLimited(val retryAfterSeconds: Long) : UploadResult

    /** 507: the user's storage quota on Speakr is full. */
    data object QuotaFull : UploadResult

    /**
     * Try again later: a 5xx or other unexpected answer ([httpCode] set), or no answer at all
     * ([unreachable] set).
     */
    data class Transient(val httpCode: Int? = null, val unreachable: UnreachableReason? = null) : UploadResult

    /**
     * The recording couldn't be opened or read while it was being sent, or changed length: it was
     * deleted, or read access went. Says nothing about the server.
     */
    data object SourceUnreadable : UploadResult
}
