package io.github.jjsmackay.speakeasy.settings

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

sealed interface ServerUrlCheck {
    /** [url] is ready to store: `https`, no trailing slash, any path prefix kept. */
    data class Valid(val url: String) : ServerUrlCheck

    data object NotHttps : ServerUrlCheck

    data object Invalid : ServerUrlCheck
}

/**
 * Checks a Speakr base URL as the user typed it. Only `https` is accepted; a path prefix is kept
 * for a Speakr behind a reverse proxy. Credentials, a query or a fragment make it invalid.
 */
fun checkServerUrl(input: String): ServerUrlCheck {
    val trimmed = input.trim()
    if (!trimmed.startsWith("https://", ignoreCase = true)) return ServerUrlCheck.NotHttps
    val parsed = trimmed.toHttpUrlOrNull() ?: return ServerUrlCheck.Invalid
    val hasExtras = parsed.username.isNotEmpty() || parsed.password.isNotEmpty() ||
        parsed.query != null || parsed.fragment != null
    if (hasExtras) return ServerUrlCheck.Invalid
    return ServerUrlCheck.Valid(parsed.toString().trimEnd('/'))
}

/**
 * True if [a] and [b] name the same server: scheme, host and port match. A different path prefix
 * on the same server counts as the same server.
 */
fun sameServer(a: String, b: String): Boolean {
    val x = a.toHttpUrlOrNull() ?: return false
    val y = b.toHttpUrlOrNull() ?: return false
    return x.scheme == y.scheme && x.host == y.host && x.port == y.port
}
