// Runs one phone call: feeds caller turns to the model and executes the tools it asks for.
package crumb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class Agent {
    public static final int MAX_TOOL_ROUNDS_PER_TURN = 5;

    private static final DateTimeFormatter CURRENT_TIME_FORMAT =
            DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a", Locale.US);

    private Agent() {}

    public static String buildSystemPrompt(String locationId, ZonedDateTime now) {
        JsonNode location = Data.loadLocations().get(locationId);
        String timezone = location.get("timezone").asText();
        ZonedDateTime localNow = now.withZoneSameInstant(ZoneId.of(timezone));
        String currentTime = localNow.format(CURRENT_TIME_FORMAT)
                + " (date " + localNow.toLocalDate() + ", timezone " + timezone + ")";
        return Data.loadSystemPromptTemplate()
                .replace("{{location_name}}", location.get("name").asText())
                .replace("{{location_id}}", locationId)
                .replace("{{location_address}}", location.get("address").asText())
                .replace("{{current_time}}", currentTime);
    }

    public static Transcript runCall(ModelClient client, String locationId, ZonedDateTime now, List<String> callerTurns) {
        String system = buildSystemPrompt(locationId, now);
        List<ToolSpec> tools = new ArrayList<>();
        for (JsonNode spec : Data.loadToolSpecs()) {
            tools.add(new ToolSpec(
                    spec.get("name").asText(), spec.get("description").asText(), (ObjectNode) spec.get("input_schema")));
        }
        List<Message> messages = new ArrayList<>();
        Transcript transcript = new Transcript();

        for (String callerText : callerTurns) {
            transcript.events().add(event("caller").put("text", callerText));
            messages.add(new UserText(callerText));

            boolean finished = false;
            for (int round = 0; round < MAX_TOOL_ROUNDS_PER_TURN && !finished; round++) {
                AssistantTurn turn = client.complete(system, messages, tools);
                messages.add(turn);
                if (!turn.text().isEmpty()) {
                    transcript.events().add(event("assistant").put("text", turn.text()));
                }
                if ("max_tokens".equals(turn.stopReason()) || "refusal".equals(turn.stopReason())) {
                    transcript.setError("model stopped: " + turn.stopReason());
                    return transcript;
                }
                if (turn.toolCalls().isEmpty()) {
                    finished = true;
                    continue;
                }

                ToolResults results = new ToolResults();
                for (ToolCall call : turn.toolCalls()) {
                    ToolOutput output = Tools.runTool(call.name(), call.input(), now);
                    ObjectNode toolCall = event("tool_call").put("name", call.name());
                    toolCall.set("input", call.input());
                    transcript.events().add(toolCall);
                    ObjectNode toolResult = event("tool_result").put("name", call.name());
                    toolResult.set("result", output.result());
                    toolResult.put("is_error", output.isError());
                    transcript.events().add(toolResult);
                    results.results().put(call.id(), output);
                }
                messages.add(results);
            }
            if (!finished) {
                transcript.setError("tool loop exceeded " + MAX_TOOL_ROUNDS_PER_TURN + " rounds");
                return transcript;
            }
        }

        return transcript;
    }

    private static ObjectNode event(String type) {
        return Json.object().put("type", type);
    }
}
