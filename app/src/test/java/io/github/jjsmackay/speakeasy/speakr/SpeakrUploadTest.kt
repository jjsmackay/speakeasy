package io.github.jjsmackay.speakeasy.speakr

import io.github.jjsmackay.speakeasy.sync.UploadFile
import java.io.IOException
import java.io.InputStream
import java.time.Instant
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import mockwebserver3.SocketEffect
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartReader
import okio.Buffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SpeakrUploadTest {
    private val token = "made-up-token-1234"
    private val audio = "made-up audio bytes".encodeToByteArray()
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

    private fun client() = SpeakrClient(server.url("").toString().trimEnd('/'), token)

    private fun file(
        tagId: Long? = null,
        folderId: Long? = null,
        fileLastModifiedMillis: Long? = 1_765_400_000_000,
        open: () -> InputStream = { audio.inputStream() },
    ) = UploadFile(
        displayName = "Standup.m4a",
        sizeBytes = audio.size.toLong(),
        sha256 = "ab12",
        fileLastModifiedMillis = fileLastModifiedMillis,
        tagId = tagId,
        folderId = folderId,
        open = open,
    )

    private fun respond(code: Int, body: String = "{}", header: Pair<String, String>? = null) {
        server.enqueue(
            MockResponse.Builder().code(code).body(body)
                .apply { header?.let { addHeader(it.first, it.second) } }
                .build(),
        )
    }

    private class Part(val filename: String?, val contentType: String?, val body: String)

    /** The form fields of a recorded multipart request, by name. */
    private fun fields(request: RecordedRequest): Map<String, Part> {
        val type = request.headers["Content-Type"]!!.toMediaType()
        val boundary = type.parameter("boundary")!!
        val parts = mutableMapOf<String, Part>()
        MultipartReader(Buffer().write(request.body!!), boundary).use { reader ->
            while (true) {
                val part = reader.nextPart() ?: break
                val disposition = part.headers["Content-Disposition"]!!
                val name = Regex("""name="([^"]*)"""").find(disposition)!!.groupValues[1]
                val filename = Regex("""filename="([^"]*)"""").find(disposition)?.groupValues?.get(1)
                parts[name] = Part(filename, part.headers["Content-Type"], part.body.readUtf8())
            }
        }
        return parts
    }

    @Test
    fun tagSetFolderNot() = runBlocking {
        respond(202, """{"id": 123, "status": "PENDING"}""")

        assertEquals(UploadResult.Accepted(123, replay = false), client().upload(file(tagId = 7)))

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/api/v1/recordings/upload", request.url.encodedPath)
        assertEquals("Bearer $token", request.headers["Authorization"])
        val f = fields(request)
        assertEquals(
            setOf("file", "idempotency_key", "notes", "file_last_modified", "tag_ids[0]"),
            f.keys,
        )
        assertEquals("Standup.m4a", f["file"]!!.filename)
        assertEquals("audio/mp4", f["file"]!!.contentType)
        assertEquals("made-up audio bytes", f["file"]!!.body)
        assertEquals("pixel-recorder-ab12", f["idempotency_key"]!!.body)
        assertEquals("Pixel Recorder: Standup.m4a", f["notes"]!!.body)
        assertEquals("1765400000000", f["file_last_modified"]!!.body)
        assertEquals("7", f["tag_ids[0]"]!!.body)
    }

    @Test
    fun folderSetTagNot() = runBlocking {
        respond(202, """{"id": 124}""")
        client().upload(file(folderId = 5))
        val f = fields(server.takeRequest())
        assertEquals("5", f["folder_id"]!!.body)
        assertFalse("tag_ids[0]" in f)
        assertFalse("title" in f)
        assertFalse("meeting_date" in f)
    }

    @Test
    fun neitherTagNorFolder() = runBlocking {
        respond(202, """{"id": 125}""")
        client().upload(file())
        val f = fields(server.takeRequest())
        assertEquals(setOf("file", "idempotency_key", "notes", "file_last_modified"), f.keys)
    }

    @Test
    fun backlogFileOmitsLastModified() = runBlocking {
        respond(202, """{"id": 126}""")
        client().upload(file(fileLastModifiedMillis = null))
        assertFalse("file_last_modified" in fields(server.takeRequest()))
    }

    @Test
    fun replayIsAccepted() = runBlocking {
        respond(200, """{"id": 123, "idempotent_replay": true}""")
        assertEquals(UploadResult.Accepted(123, replay = true), client().upload(file()))
    }

    @Test
    fun successWithoutAnIdIsRetried() = runBlocking {
        respond(202, "not json")
        assertEquals(UploadResult.Transient(httpCode = 202), client().upload(file()))
    }

    @Test
    fun badRequestIsRejectedWithItsCode() = runBlocking {
        respond(400, """{"error": "The uploaded file could not be read as audio.", "code": "audio_decode_failed"}""")
        assertEquals(UploadResult.Rejected("audio_decode_failed"), client().upload(file()))
    }

    @Test
    fun tooLargeIsRejected() = runBlocking {
        respond(413, "<html>Request Entity Too Large</html>")
        assertEquals(UploadResult.Rejected("http_413"), client().upload(file()))
    }

    @Test
    fun createdWithAnIdIsAccepted() = runBlocking {
        respond(201, """{"id": 127}""")
        assertEquals(UploadResult.Accepted(127, replay = false), client().upload(file()))
    }

    @Test
    fun notFoundIsAWrongUrl() = runBlocking {
        respond(404, "<html>Not Found</html>")
        assertEquals(UploadResult.WrongUrl(404), client().upload(file()))
    }

    @Test
    fun methodNotAllowedIsAWrongUrl() = runBlocking {
        respond(405, "<html>Method Not Allowed</html>")
        assertEquals(UploadResult.WrongUrl(405), client().upload(file()))
    }

    @Test
    fun otherClientErrorIsRejectedWithTheStatus() = runBlocking {
        respond(422, """{"error": "Unprocessable"}""")
        respond(409, "conflict")
        assertEquals(UploadResult.Rejected("http_422"), client().upload(file()))
        assertEquals(UploadResult.Rejected("http_409"), client().upload(file()))
    }

    @Test
    fun unauthorisedAndForbiddenAreAuthFailures() = runBlocking {
        respond(401, """{"error": "Invalid token"}""")
        respond(403, """{"code": "insufficient_scope", "required_scopes": ["upload"]}""")
        assertEquals(UploadResult.AuthFailed, client().upload(file()))
        assertEquals(UploadResult.AuthFailed, client().upload(file()))
    }

    @Test
    fun rateLimitCarriesRetryAfter() = runBlocking {
        respond(429, """{"error": "Rate limit reached"}""", "Retry-After" to "120")
        assertEquals(UploadResult.RateLimited(120), client().upload(file()))
    }

    @Test
    fun rateLimitWithoutRetryAfterUsesTheDefault() = runBlocking {
        respond(429)
        assertEquals(UploadResult.RateLimited(SpeakrClient.DEFAULT_RETRY_AFTER_SECONDS), client().upload(file()))
    }

    @Test
    fun retryAfterAsAnHttpDate() {
        val now = Instant.parse("2026-12-10T00:00:00Z")
        assertEquals(90L, retryAfterSeconds("Thu, 10 Dec 2026 00:01:30 GMT", now))
        assertEquals(0L, retryAfterSeconds("-5", now))
        assertEquals(SpeakrClient.DEFAULT_RETRY_AFTER_SECONDS, retryAfterSeconds("soon", now))
    }

    @Test
    fun storageFullIsQuotaFull() = runBlocking {
        respond(507, """{"code": "storage_quota_exceeded", "used_bytes": 244862976}""")
        assertEquals(UploadResult.QuotaFull, client().upload(file()))
    }

    @Test
    fun serverErrorIsTransient() = runBlocking {
        respond(500, """{"code": "audio_conversion_timeout"}""")
        assertEquals(UploadResult.Transient(httpCode = 500), client().upload(file()))
    }

    @Test
    fun droppedConnectionIsTransient() = runBlocking {
        // OkHttp may retry a failed connection once, so drop every attempt.
        repeat(3) {
            server.enqueue(MockResponse.Builder().onRequestStart(SocketEffect.CloseSocket()).build())
        }
        val result = client().upload(file())
        assertTrue(result is UploadResult.Transient)
        assertNull((result as UploadResult.Transient).httpCode)
        assertTrue(result.unreachable != null)
    }

    // The recording, not the server, fails mid-upload

    @Test
    fun permissionLostBeforeTheBodyIsWrittenIsSourceUnreadable() = runBlocking {
        respond(202, """{"id": 1}""")
        val result = client().upload(file(open = { throw SecurityException("READ_MEDIA_AUDIO revoked") }))
        assertEquals(UploadResult.SourceUnreadable, result)
    }

    @Test
    fun fileDeletedMidBodyIsSourceUnreadable() = runBlocking {
        respond(202, """{"id": 1}""")
        val vanishing = {
            object : InputStream() {
                private var served = 0

                override fun read(): Int =
                    if (served++ < 4) 'x'.code else throw IOException("ENOENT")
            }
        }
        assertEquals(UploadResult.SourceUnreadable, client().upload(file(open = vanishing)))
    }

    @Test
    fun fileShorterThanItsSizeIsSourceUnreadable() = runBlocking {
        respond(202, """{"id": 1}""")
        val truncated = { audio.copyOf(audio.size - 3).inputStream() }
        assertEquals(UploadResult.SourceUnreadable, client().upload(file(open = truncated)))
    }

    @Test
    fun noResultCarriesTheRawBody() = runBlocking {
        // A server that echoes the request back, token included, in every error.
        val echo = """{"error": "Bearer $token was not accepted", "code": "Bearer $token"}"""
        val results = listOf(400, 413, 401, 403, 429, 507, 500, 502, 404).map { code ->
            respond(code, echo)
            client().upload(file())
        }
        for (result in results) {
            assertFalse(result.toString(), result.toString().contains(token))
            assertFalse(result.toString(), result.toString().contains("not accepted"))
        }
        assertEquals(UploadResult.Rejected("http_400"), results[0])
    }

    @Test
    fun safeCodeKeepsOnlyCodeShapedValues() {
        assertEquals("empty_file", safeCode("empty_file"))
        assertNull(safeCode("Bearer abc"))
        assertNull(safeCode(""))
        assertNull(safeCode("x".repeat(65)))
        assertNull(safeCode(null))
    }
}
