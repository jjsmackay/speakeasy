package io.github.jjsmackay.speakeasy.speakr

import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Forbidden
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.HttpError
import io.github.jjsmackay.speakeasy.speakr.SpeakrResult.Ok
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/** Response shapes follow docs/user-guide/api-reference.md in murtaza-nasir/speakr. */
class SpeakrListsTest {
    private lateinit var server: MockWebServer
    private lateinit var client: SpeakrClient

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        client = SpeakrClient(server.url("/").toString().trimEnd('/'), "made-up-token")
    }

    @After
    fun tearDown() {
        server.close()
    }

    private fun respond(code: Int, body: String) {
        server.enqueue(MockResponse.Builder().code(code).body(body).build())
    }

    @Test
    fun tagsParseFromTheWrappedList() = runBlocking {
        respond(
            200,
            """
            {"tags": [
              {"id": 1, "name": "Work Meetings", "color": "#3B82F6", "is_group_tag": false, "group_id": null,
               "custom_prompt": "Focus on action items...", "default_language": "en",
               "default_min_speakers": 2, "default_max_speakers": 10, "protect_from_deletion": false,
               "can_edit": true},
              {"id": 7, "name": "Voice notes", "some_future_field": {"nested": true}}
            ]}
            """.trimIndent(),
        )
        assertEquals(Ok(listOf(Named(1, "Work Meetings"), Named(7, "Voice notes"))), client.tags())
        val request = server.takeRequest()
        assertEquals("/api/v1/tags", request.url.encodedPath)
        assertEquals("Bearer made-up-token", request.headers["Authorization"])
    }

    @Test
    fun noTagsIsAnEmptyList() = runBlocking {
        respond(200, """{"tags": []}""")
        assertEquals(Ok(emptyList<Named>()), client.tags())
    }

    @Test
    fun foldersParseFromABareArray() = runBlocking {
        respond(
            200,
            """
            [
              {"id": 5, "name": "Client Calls", "color": "#10B981", "group_id": null, "parent_id": null,
               "is_group_folder": false, "group_name": null, "custom_prompt": "Focus on action items...",
               "default_language": "en", "default_min_speakers": 2, "default_max_speakers": 5,
               "default_hotwords": null, "retention_days": null, "auto_share_on_apply": true,
               "created_at": "2024-01-10T08:00:00Z", "recording_count": 12, "can_edit": true, "user_role": null}
            ]
            """.trimIndent(),
        )
        assertEquals(Ok(listOf(Named(5, "Client Calls"))), client.folders())
        assertEquals("/api/v1/folders", server.takeRequest().url.encodedPath)
    }

    @Test
    fun foldersTurnedOffIsAnEmptyList() = runBlocking {
        respond(200, "[]")
        assertEquals(Ok(emptyList<Named>()), client.folders())
    }

    @Test
    fun missingReadScopeIsForbidden() = runBlocking {
        respond(
            403,
            """{"error": "no", "code": "insufficient_scope", "required_scopes": ["read"], "token_scopes": ["upload"]}""",
        )
        assertEquals(Forbidden(listOf("read")), client.tags())
    }

    @Test
    fun wrongShapeIsAnHttpError() = runBlocking {
        respond(200, """{"folders": []}""")
        assertEquals(HttpError(200, SpeakrClient.INVALID_RESPONSE), client.folders())
    }
}
