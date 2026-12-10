package io.github.jjsmackay.speakeasy.settings

import io.github.jjsmackay.speakeasy.speakr.SpeakrResult
import io.github.jjsmackay.speakeasy.speakr.TokenInfo
import io.github.jjsmackay.speakeasy.speakr.UnreachableReason
import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionStatusTest {
    @Test
    fun eachResultMapsToItsOutcome() {
        assertEquals(ConnectionStatus.Ready, connectionStatusOf(SpeakrResult.Ok(TokenInfo(scopes = listOf("full")))))
        assertEquals(
            ConnectionStatus.MissingScopes(listOf("upload")),
            connectionStatusOf(SpeakrResult.Forbidden(listOf("upload"))),
        )
        assertEquals(ConnectionStatus.Rejected, connectionStatusOf(SpeakrResult.Unauthorized))
        assertEquals(
            ConnectionStatus.Unreachable(UnreachableReason.TLS_FAILED),
            connectionStatusOf(SpeakrResult.Unreachable(UnreachableReason.TLS_FAILED)),
        )
        assertEquals(ConnectionStatus.Failed(502, null), connectionStatusOf(SpeakrResult.HttpError(502, null)))
    }
}
