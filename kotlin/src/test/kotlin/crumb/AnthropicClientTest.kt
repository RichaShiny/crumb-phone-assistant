package crumb

import com.sun.net.httpserver.HttpServer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import java.io.IOException
import java.net.InetSocketAddress
import java.util.Collections

private val TOOL_USE_RESPONSE = Json.parseToJsonElement(
    """
    {
      "content": [
        {"type": "thinking", "thinking": "Need slots.", "signature": "sig"},
        {"type": "text", "text": "Let me check."},
        {"type": "tool_use", "id": "toolu_1", "name": "check_pickup_slots",
         "input": {"location_id": "lincoln-park", "date": "2026-11-03"}}
      ],
      "stop_reason": "tool_use"
    }
    """,
).jsonObject
private val FINAL_RESPONSE = Json.parseToJsonElement(
    """{"content": [{"type": "text", "text": "See you at 5:15."}], "stop_reason": "end_turn"}""",
).jsonObject

private const val DROP_CONNECTION = 0

class AnthropicClientTest {
    private class RecordedRequest(val headers: Map<String, String>, val body: JsonObject)

    private lateinit var server: HttpServer
    private val requests: MutableList<RecordedRequest> = Collections.synchronizedList(mutableListOf())
    private val responses: MutableList<Pair<Int, JsonObject>> = Collections.synchronizedList(mutableListOf())

    @BeforeEach
    fun startStub() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { exchange ->
            val body = Json.parseToJsonElement(exchange.requestBody.readAllBytes().decodeToString()).jsonObject
            val headers = exchange.requestHeaders.entries.associate { (k, v) -> k.lowercase() to v.first() }
            requests.add(RecordedRequest(headers, body))
            val (status, payload) = responses.removeAt(0)
            if (status == DROP_CONNECTION) {
                exchange.close()
                return@createContext
            }
            val data = payload.toString().toByteArray()
            exchange.responseHeaders.add("content-type", "application/json")
            exchange.sendResponseHeaders(status, data.size.toLong())
            exchange.responseBody.use { it.write(data) }
        }
        server.start()
    }

    @AfterEach
    fun stopStub() {
        server.stop(0)
    }

    private fun client() = AnthropicClient(
        apiKey = "test-key",
        model = "test-model",
        baseUrl = "http://127.0.0.1:${server.address.port}",
        retryDelaySeconds = 0.0,
    )

    @Test
    fun `tool use response becomes tool calls`() {
        responses.add(200 to TOOL_USE_RESPONSE)
        val turn = client().complete("sys", listOf(UserText("Slots?")), emptyList())

        assertEquals("tool_use", turn.stopReason)
        assertEquals("Let me check.", turn.text)
        val expectedInput = JsonObject(mapOf("location_id" to JsonPrimitive("lincoln-park"), "date" to JsonPrimitive("2026-11-03")))
        assertEquals(listOf(ToolCall("toolu_1", "check_pickup_slots", expectedInput)), turn.toolCalls)
        assertEquals("test-key", requests[0].headers["x-api-key"])
    }

    @Test
    fun `follow-up request replays assistant content and leads with tool result`() {
        responses.addAll(listOf(200 to TOOL_USE_RESPONSE, 200 to FINAL_RESPONSE))
        val client = client()
        val history = mutableListOf<Message>(UserText("Slots?"))
        val first = client.complete("sys", history, emptyList())
        history += first
        history += ToolResults(linkedMapOf("toolu_1" to (JsonObject(mapOf("slots" to JsonArray(listOf(JsonPrimitive("17:15"))))) to false)))

        val second = client.complete("sys", history, emptyList())

        val sent = requests[1].body.getValue("messages").jsonArray.map { it.jsonObject }
        assertEquals(
            buildJsonObject { put("role", "assistant"); put("content", TOOL_USE_RESPONSE.getValue("content")) },
            sent[1],
        )
        val firstBlock = sent[2].getValue("content").jsonArray[0].jsonObject
        assertEquals("tool_result", firstBlock.getValue("type").jsonPrimitive.content)
        assertEquals("toolu_1", firstBlock.getValue("tool_use_id").jsonPrimitive.content)
        assertEquals("""{"slots": ["17:15"]}""", firstBlock.getValue("content").jsonPrimitive.content)
        assertEquals("See you at 5:15.", second.text)
    }

    @Test
    fun `overloaded response is retried`() {
        responses.addAll(listOf(529 to buildJsonObject { put("type", "error") }, 200 to FINAL_RESPONSE))
        val turn = client().complete("sys", listOf(UserText("Hi")), emptyList())

        assertEquals("See you at 5:15.", turn.text)
        assertEquals(2, requests.size)
    }

    @Test
    fun `bad request raises`() {
        responses.add(400 to Json.parseToJsonElement("""{"type": "error", "error": {"message": "bad"}}""").jsonObject)
        assertThrows<AnthropicApiException> {
            client().complete("sys", listOf(UserText("Hi")), emptyList())
        }
        assertEquals(1, requests.size)
    }

    @Test
    fun `dropped connection is retried`() {
        responses.addAll(listOf(DROP_CONNECTION to JsonObject(emptyMap()), 200 to FINAL_RESPONSE))
        val turn = client().complete("sys", listOf(UserText("Hi")), emptyList())

        assertEquals("See you at 5:15.", turn.text)
        assertEquals(2, requests.size)
    }

    @Test
    fun `connection that keeps dropping raises`() {
        repeat(3) { responses.add(DROP_CONNECTION to JsonObject(emptyMap())) }
        assertThrows<IOException> {
            client().complete("sys", listOf(UserText("Hi")), emptyList())
        }
        assertEquals(3, requests.size)
    }
}
