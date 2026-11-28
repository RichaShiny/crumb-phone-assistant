// ModelClient backed by the Anthropic Messages API.
package crumb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.io.IOException
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration

val RETRYABLE_STATUSES = setOf(429, 500, 502, 503, 529)
const val MAX_ATTEMPTS = 3

class AnthropicApiException(val statusCode: Int, message: String) : RuntimeException(message)

class AnthropicClient(
    private val apiKey: String,
    private val model: String,
    private val baseUrl: String = "https://api.anthropic.com",
    private val maxTokens: Int = 1024,
    private val retryDelaySeconds: Double = 2.0,
) : ModelClient {
    private val http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build()

    override fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): AssistantTurn {
        val body = buildJsonObject {
            put("model", model)
            put("max_tokens", maxTokens)
            putJsonObject("thinking") { put("type", "disabled") }
            put("system", system)
            put("messages", JsonArray(messages.map(::toWire)))
            putJsonArray("tools") {
                for (t in tools) {
                    addJsonObject {
                        put("name", t.name)
                        put("description", t.description)
                        put("input_schema", t.inputSchema)
                    }
                }
            }
        }
        val response = postWithRetries(body)
        val content = response.getValue("content").jsonArray
        val blocks = content.map { it.jsonObject }
        return AssistantTurn(
            text = blocks.filter { it.type == "text" }.joinToString(" ") { it.getValue("text").jsonPrimitive.content },
            toolCalls = blocks.filter { it.type == "tool_use" }.map {
                ToolCall(
                    id = it.getValue("id").jsonPrimitive.content,
                    name = it.getValue("name").jsonPrimitive.content,
                    input = it.getValue("input").jsonObject,
                )
            },
            stopReason = response.getValue("stop_reason").jsonPrimitive.content,
            raw = content,
        )
    }

    private fun postWithRetries(body: JsonObject): JsonObject {
        val request = HttpRequest.newBuilder(URI.create("$baseUrl/v1/messages"))
            .timeout(TIMEOUT)
            .header("x-api-key", apiKey)
            .header("anthropic-version", "2023-06-01")
            .header("content-type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
            .build()
        var response: HttpResponse<String>
        var attempt = 1
        while (true) {
            try {
                response = http.send(request, HttpResponse.BodyHandlers.ofString())
                if (response.statusCode() !in RETRYABLE_STATUSES || attempt == MAX_ATTEMPTS) break
            } catch (e: IOException) {
                if (attempt == MAX_ATTEMPTS) throw e
            }
            Thread.sleep((retryDelaySeconds * attempt * 1000).toLong())
            attempt++
        }
        if (response.statusCode() >= 400) {
            throw AnthropicApiException(
                response.statusCode(),
                "Anthropic API returned ${response.statusCode()}: ${response.body()}",
            )
        }
        return Json.parseToJsonElement(response.body()).jsonObject
    }

    private companion object {
        val TIMEOUT: Duration = Duration.ofSeconds(60)
    }
}

private val JsonObject.type: String get() = getValue("type").jsonPrimitive.content

private fun toWire(message: Message): JsonObject = when (message) {
    is UserText -> buildJsonObject {
        put("role", "user")
        put("content", message.text)
    }
    is AssistantTurn -> buildJsonObject {
        put("role", "assistant")
        // Replay the exact content blocks we received; the API requires this for thinking blocks.
        if (message.raw != null) {
            put("content", message.raw)
        } else {
            putJsonArray("content") {
                if (message.text.isNotEmpty()) {
                    addJsonObject { put("type", "text"); put("text", message.text) }
                }
                for (c in message.toolCalls) {
                    addJsonObject {
                        put("type", "tool_use")
                        put("id", c.id)
                        put("name", c.name)
                        put("input", c.input)
                    }
                }
            }
        }
    }
    is ToolResults -> buildJsonObject {
        put("role", "user")
        putJsonArray("content") {
            for ((callId, entry) in message.results) {
                val (result, isError) = entry
                addJsonObject {
                    put("type", "tool_result")
                    put("tool_use_id", callId)
                    put("content", dumps(result))
                    put("is_error", isError)
                }
            }
        }
    }
}

/** Single-line JSON, like Python's json.dumps(value). */
private fun dumps(value: JsonElement): String = when (value) {
    is JsonObject -> value.entries.joinToString(", ", "{", "}") { (k, v) -> "${JsonPrimitive(k)}: ${dumps(v)}" }
    is JsonArray -> value.joinToString(", ", "[", "]") { dumps(it) }
    else -> value.toString()
}
