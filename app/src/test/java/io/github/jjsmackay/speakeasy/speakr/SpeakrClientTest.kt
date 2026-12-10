package io.github.jjsmackay.speakeasy.speakr

import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Forbidden
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.HttpError
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Ok
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Unauthorized
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Unreachable
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpeakrClientTest {
    private val token = "made-up-token-1234"
    private lateinit var server: MockWebServer

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun baseUrl(prefix: String = "") = server.url(prefix).toString().trimEnd('/')

    private fun client(base: String = baseUrl(), http: OkHttpClient = OkHttpClient()) =
        SpeakrClient(base, token, http)

    private fun respond(code: Int, body: String) {
        server.enqueue(MockResponse.Builder().code(code).body(body).build())
    }

    private val tokenBody = """
        {"id": 14, "name": "Speakeasy", "scopes": %s, "created_at": "2026-10-02T09:00:00.000000Z",
         "expires_at": null, "via": "header", "sso_client_id": null, "sso_client_name": null}
    """.trimIndent()

    @Test
    fun uploadAndReadIsReady() = runBlocking {
        respond(200, tokenBody.format("""["read", "upload"]"""))
        val result = client().tokenInfo()
        assertEquals(Ok(TokenInfo("Speakeasy", listOf("read", "upload"))), result)
        assertEquals("/api/v1/tokens/current", server.takeRequest().url.encodedPath)
    }

    @Test
    fun fullAccessIsReady() = runBlocking {
        respond(200, tokenBody.format("""["full"]"""))
        assertTrue(client().tokenInfo() is Ok)
    }

    @Test
    fun missingScopesAreNamed() = runBlocking {
        respond(200, tokenBody.format("""["read", "write"]"""))
        assertEquals(Forbidden(listOf("upload")), client().tokenInfo())

        respond(200, tokenBody.format("[]"))
        assertEquals(Forbidden(listOf("upload", "read")), client().tokenInfo())
    }

    @Test
    fun unauthorizedIsRejected() = runBlocking {
        respond(401, """{"error": "Invalid or expired token"}""")
        assertEquals(Unauthorized, client().tokenInfo())
    }

    @Test
    fun forbiddenCarriesRequiredScopes() = runBlocking {
        respond(
            403,
            """{"error": "no", "code": "insufficient_scope", "required_scopes": ["read"], "token_scopes": []}""",
        )
        assertEquals(Forbidden(listOf("read")), client().tokenInfo())
    }

    @Test
    fun otherErrorsCarryTheCode() = runBlocking {
        respond(404, """{"error": "Not found", "code": "not_found"}""")
        assertEquals(HttpError(404, "not_found"), client().tokenInfo())

        respond(502, "<html>Bad gateway</html>")
        assertEquals(HttpError(502, null), client().tokenInfo())
    }

    @Test
    fun unreadableSuccessIsAnHttpError() = runBlocking {
        respond(200, "<html>login page</html>")
        assertEquals(HttpError(200, SpeakrClient.INVALID_RESPONSE), client().tokenInfo())
    }

    @Test
    fun refusedConnectionIsUnreachable() = runBlocking {
        val base = baseUrl()
        server.close()
        assertEquals(Unreachable(UnreachableReason.CONNECTION_REFUSED), client(base).tokenInfo())
    }

    @Test
    fun slowServerTimesOut() = runBlocking {
        server.enqueue(MockResponse.Builder().headersDelay(2, TimeUnit.SECONDS).body("{}").build())
        val impatient = OkHttpClient.Builder().readTimeout(200, TimeUnit.MILLISECONDS).build()
        assertEquals(Unreachable(UnreachableReason.TIMED_OUT), client(http = impatient).tokenInfo())
    }

    @Test
    fun pathPrefixIsKept() = runBlocking {
        respond(200, tokenBody.format("""["full"]"""))
        client(baseUrl("/speakr")).tokenInfo()
        assertEquals("/speakr/api/v1/tokens/current", server.takeRequest().url.encodedPath)
    }

    @Test
    fun tokenIsOnlyInTheAuthorizationHeader() = runBlocking {
        respond(200, tokenBody.format("""["full"]"""))
        client().tokenInfo()
        val request = server.takeRequest()
        assertEquals("Bearer $token", request.headers["Authorization"])
        assertFalse(request.url.toString().contains(token))
        assertFalse(request.body?.utf8().orEmpty().contains(token))
        val otherHeaders = request.headers.filterNot { it.first.equals("Authorization", ignoreCase = true) }
        assertFalse(otherHeaders.any { it.second.contains(token) })
    }
}
