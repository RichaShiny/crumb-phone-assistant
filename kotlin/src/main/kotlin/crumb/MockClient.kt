/*
 * ModelClient for "Vendor B", a second (mock) LLM provider.
 *
 * Vendor B's wire format differs from Anthropic's: the system prompt is the first message,
 * tool calls carry their arguments as a JSON string, tool results are separate "tool" messages,
 * and stop reasons use different names. The "model" itself is a few keyword rules so the
 * harness can run offline without an API key.
 */
package crumb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import java.util.concurrent.atomic.AtomicInteger

val FINISH_REASONS = mapOf("stop" to "end_turn", "tool_calls" to "tool_use", "length" to "max_tokens", "content_filter" to "refusal")

private val PICKUP = Regex("pick ?up", RegexOption.IGNORE_CASE)
private val LOCATION_ID = Regex("location id: ([a-z-]+)")
private val DATE = Regex("date (\\d{4}-\\d{2}-\\d{2})")

class MockClient : ModelClient {
    private val nextCallId = AtomicInteger(0)

    override fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): AssistantTurn {
        val request = buildJsonObject {
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", system) }
                messages.flatMap(::toVendorB).forEach { add(it) }
            }
            putJsonArray("tools") {
                for (t in tools) {
                    addJsonObject {
                        put("type", "function")
                        putJsonObject("function") {
                            put("name", t.name)
                            put("description", t.description)
                            put("parameters", t.inputSchema)
                        }
                    }
                }
            }
        }
        val choice = vendorBChat(request).getValue("choices").jsonArray[0].jsonObject
        val message = choice.getValue("message").jsonObject
        val finishReason = choice.getValue("finish_reason").jsonPrimitive.content
        return AssistantTurn(
            text = message.stringOrNull("content") ?: "",
            toolCalls = (message["tool_calls"] as? JsonArray).orEmpty().map {
                val call = it.jsonObject
                val function = call.getValue("function").jsonObject
                ToolCall(
                    id = call.getValue("id").jsonPrimitive.content,
                    name = function.getValue("name").jsonPrimitive.content,
                    input = Json.parseToJsonElement(function.getValue("arguments").jsonPrimitive.content).jsonObject,
                )
            },
            stopReason = FINISH_REASONS[finishReason] ?: finishReason,
            raw = message,
        )
    }

    private fun vendorBChat(request: JsonObject): JsonObject {
        val requestMessages = request.getValue("messages").jsonArray.map { it.jsonObject }
        val system = requestMessages.first().getValue("content").jsonPrimitive.content
        val last = requestMessages.last()
        val lastContent = last.getValue("content").jsonPrimitive.content

        if (last.getValue("role").jsonPrimitive.content == "tool") {
            val slots = (Json.parseToJsonElement(lastContent).jsonObject["slots"] as? JsonArray).orEmpty()
            val text = if (slots.isNotEmpty()) {
                "You're all set for pickup at ${slots[0].jsonPrimitive.content}."
            } else {
                "Sorry, there are no pickup slots open then."
            }
            return reply(text)
        }

        val location = LOCATION_ID.find(system)
        val today = DATE.find(system)
        if (PICKUP.containsMatchIn(lastContent)) {
            if (location == null || today == null) {
                return reply("Which location and day would you like to pick up from?")
            }
            val callId = nextCallId.incrementAndGet()
            val arguments = buildJsonObject {
                put("location_id", location.groupValues[1])
                put("date", today.groupValues[1])
            }
            return buildJsonObject {
                putJsonArray("choices") {
                    addJsonObject {
                        putJsonObject("message") {
                            put("role", "assistant")
                            put("content", JsonNull)
                            putJsonArray("tool_calls") {
                                addJsonObject {
                                    put("id", "call_$callId")
                                    put("type", "function")
                                    putJsonObject("function") {
                                        put("name", "check_pickup_slots")
                                        put("arguments", arguments.toString())
                                    }
                                }
                            }
                        }
                        put("finish_reason", "tool_calls")
                    }
                }
            }
        }

        return reply("Thanks for calling Crumb and Co.! How can I help?")
    }
}

private fun JsonObject.stringOrNull(key: String): String? =
    get(key)?.takeIf { it !is JsonNull }?.jsonPrimitive?.content?.takeIf { it.isNotEmpty() }

private fun reply(text: String): JsonObject = buildJsonObject {
    putJsonArray("choices") {
        addJsonObject {
            putJsonObject("message") {
                put("role", "assistant")
                put("content", text)
            }
            put("finish_reason", "stop")
        }
    }
}

private fun toVendorB(message: Message): List<JsonElement> = when (message) {
    is UserText -> listOf(buildJsonObject { put("role", "user"); put("content", message.text) })
    is AssistantTurn -> listOf(
        buildJsonObject {
            put("role", "assistant")
            put("content", message.text.ifEmpty { null })
            if (message.toolCalls.isEmpty()) {
                put("tool_calls", JsonNull)
            } else {
                putJsonArray("tool_calls") {
                    for (c in message.toolCalls) {
                        addJsonObject {
                            put("id", c.id)
                            put("type", "function")
                            putJsonObject("function") {
                                put("name", c.name)
                                put("arguments", c.input.toString())
                            }
                        }
                    }
                }
            }
        },
    )
    is ToolResults -> message.results.map { (callId, entry) ->
        buildJsonObject {
            put("role", "tool")
            put("tool_call_id", callId)
            put("content", entry.first.toString())
        }
    }
}
