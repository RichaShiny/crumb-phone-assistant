// Runs one phone call: feeds caller turns to the model and executes the tools it asks for.
package crumb

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

const val MAX_TOOL_ROUNDS_PER_TURN = 5

private val CURRENT_TIME_FORMAT = DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a", Locale.US)

class Transcript(
    val events: MutableList<JsonObject> = mutableListOf(),
    var error: String? = null,
)

fun buildSystemPrompt(locationId: String, now: ZonedDateTime): String {
    val location = loadLocations().getValue(locationId).jsonObject
    val timezone = location.getValue("timezone").jsonPrimitive.content
    val localNow = now.withZoneSameInstant(ZoneId.of(timezone))
    val currentTime = "${localNow.format(CURRENT_TIME_FORMAT)} (date ${localNow.toLocalDate()}, timezone $timezone)"
    return loadSystemPromptTemplate()
        .replace("{{location_name}}", location.getValue("name").jsonPrimitive.content)
        .replace("{{location_id}}", locationId)
        .replace("{{location_address}}", location.getValue("address").jsonPrimitive.content)
        .replace("{{current_time}}", currentTime)
}

fun runCall(client: ModelClient, locationId: String, now: ZonedDateTime, callerTurns: List<String>): Transcript {
    val system = buildSystemPrompt(locationId, now)
    val tools = loadToolSpecs().map {
        val spec = it.jsonObject
        ToolSpec(
            name = spec.getValue("name").jsonPrimitive.content,
            description = spec.getValue("description").jsonPrimitive.content,
            inputSchema = spec.getValue("input_schema").jsonObject,
        )
    }
    val messages = mutableListOf<Message>()
    val transcript = Transcript()

    for (callerText in callerTurns) {
        transcript.events.add(buildJsonObject { put("type", "caller"); put("text", callerText) })
        messages.add(UserText(callerText))

        var finished = false
        for (round in 1..MAX_TOOL_ROUNDS_PER_TURN) {
            val turn = client.complete(system, messages, tools)
            messages.add(turn)
            if (turn.text.isNotEmpty()) {
                transcript.events.add(buildJsonObject { put("type", "assistant"); put("text", turn.text) })
            }
            if (turn.stopReason == "max_tokens" || turn.stopReason == "refusal") {
                transcript.error = "model stopped: ${turn.stopReason}"
                return transcript
            }
            if (turn.toolCalls.isEmpty()) {
                finished = true
                break
            }

            val results = ToolResults()
            for (call in turn.toolCalls) {
                val (result, isError) = runTool(call.name, call.input, now)
                transcript.events.add(buildJsonObject {
                    put("type", "tool_call")
                    put("name", call.name)
                    put("input", call.input)
                })
                transcript.events.add(buildJsonObject {
                    put("type", "tool_result")
                    put("name", call.name)
                    put("result", result)
                    put("is_error", isError)
                })
                results.results[call.id] = result to isError
            }
            messages.add(results)
        }
        if (!finished) {
            transcript.error = "tool loop exceeded $MAX_TOOL_ROUNDS_PER_TURN rounds"
            return transcript
        }
    }

    return transcript
}
