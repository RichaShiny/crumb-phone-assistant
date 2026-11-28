// Provider-neutral types for talking to an LLM, and the ModelClient interface.
package crumb

import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

data class ToolCall(val id: String, val name: String, val input: JsonObject)

sealed interface Message

data class AssistantTurn(
    val text: String,
    val toolCalls: List<ToolCall>,
    // One of: "end_turn", "tool_use", "max_tokens", "refusal", or a provider-specific value.
    val stopReason: String,
    // Provider-specific payload for this turn. A provider may use it to replay the turn exactly.
    val raw: JsonElement? = null,
) : Message

data class UserText(val text: String) : Message

data class ToolResults(
    // tool_call_id -> (result payload, is_error)
    val results: MutableMap<String, Pair<JsonElement, Boolean>> = linkedMapOf(),
) : Message

data class ToolSpec(val name: String, val description: String, val inputSchema: JsonObject)

fun interface ModelClient {
    fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): AssistantTurn
}
