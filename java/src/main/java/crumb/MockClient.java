/*
 * ModelClient for "Vendor B", a second (mock) LLM provider.
 *
 * Vendor B's wire format differs from Anthropic's: the system prompt is the first message,
 * tool calls carry their arguments as a JSON string, tool results are separate "tool" messages,
 * and stop reasons use different names. The "model" itself is a few keyword rules so the
 * harness can run offline without an API key.
 */
package crumb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public class MockClient implements ModelClient {
    public static final Map<String, String> FINISH_REASONS = Map.of(
            "stop", "end_turn", "tool_calls", "tool_use", "length", "max_tokens", "content_filter", "refusal");

    private static final Pattern PICKUP = Pattern.compile("pick ?up", Pattern.CASE_INSENSITIVE);
    private static final Pattern LOCATION_ID = Pattern.compile("location id: ([a-z-]+)");
    private static final Pattern DATE = Pattern.compile("date (\\d{4}-\\d{2}-\\d{2})");

    private final AtomicInteger nextCallId = new AtomicInteger();

    @Override
    public AssistantTurn complete(String system, List<Message> messages, List<ToolSpec> tools) {
        ObjectNode request = Json.object();
        ArrayNode requestMessages = request.putArray("messages");
        requestMessages.addObject().put("role", "system").put("content", system);
        messages.forEach(m -> requestMessages.addAll(toVendorB(m)));
        ArrayNode requestTools = request.putArray("tools");
        for (ToolSpec t : tools) {
            requestTools.addObject()
                    .put("type", "function")
                    .putObject("function")
                    .put("name", t.name())
                    .put("description", t.description())
                    .set("parameters", t.inputSchema());
        }

        JsonNode choice = vendorBChat(request).get("choices").get(0);
        JsonNode message = choice.get("message");
        String finishReason = choice.get("finish_reason").asText();
        List<ToolCall> toolCalls = new ArrayList<>();
        for (JsonNode c : message.path("tool_calls")) {
            JsonNode function = c.get("function");
            toolCalls.add(new ToolCall(
                    c.get("id").asText(),
                    function.get("name").asText(),
                    (ObjectNode) Json.parse(function.get("arguments").asText())));
        }
        return new AssistantTurn(
                message.path("content").asText(""),
                toolCalls,
                FINISH_REASONS.getOrDefault(finishReason, finishReason),
                message);
    }

    private ObjectNode vendorBChat(ObjectNode request) {
        JsonNode requestMessages = request.get("messages");
        String system = requestMessages.get(0).get("content").asText();
        JsonNode last = requestMessages.get(requestMessages.size() - 1);

        if (last.get("role").asText().equals("tool")) {
            JsonNode slots = Json.parse(last.get("content").asText()).path("slots");
            String text = slots.isArray() && !slots.isEmpty()
                    ? "You're all set for pickup at " + slots.get(0).asText() + "."
                    : "Sorry, there are no pickup slots open then.";
            return reply(text);
        }

        Matcher location = LOCATION_ID.matcher(system);
        Matcher today = DATE.matcher(system);
        if (PICKUP.matcher(last.get("content").asText()).find()) {
            if (!(location.find() && today.find())) {
                return reply("Which location and day would you like to pick up from?");
            }
            int callId = nextCallId.incrementAndGet();
            ObjectNode arguments = Json.object().put("location_id", location.group(1)).put("date", today.group(1));
            ObjectNode response = Json.object();
            ObjectNode choice = response.putArray("choices").addObject();
            ObjectNode message = choice.putObject("message").put("role", "assistant").putNull("content");
            message.putArray("tool_calls").addObject()
                    .put("id", "call_" + callId)
                    .put("type", "function")
                    .putObject("function")
                    .put("name", "check_pickup_slots")
                    .put("arguments", Json.dumps(arguments));
            choice.put("finish_reason", "tool_calls");
            return response;
        }

        return reply("Thanks for calling Crumb and Co.! How can I help?");
    }

    private static ObjectNode reply(String text) {
        ObjectNode response = Json.object();
        ObjectNode choice = response.putArray("choices").addObject();
        choice.putObject("message").put("role", "assistant").put("content", text);
        choice.put("finish_reason", "stop");
        return response;
    }

    private static List<ObjectNode> toVendorB(Message message) {
        if (message instanceof UserText user) {
            return List.of(Json.object().put("role", "user").put("content", user.text()));
        }
        if (message instanceof AssistantTurn turn) {
            ObjectNode wire = Json.object().put("role", "assistant");
            if (turn.text().isEmpty()) {
                wire.putNull("content");
            } else {
                wire.put("content", turn.text());
            }
            if (turn.toolCalls().isEmpty()) {
                wire.putNull("tool_calls");
            } else {
                ArrayNode calls = wire.putArray("tool_calls");
                for (ToolCall c : turn.toolCalls()) {
                    calls.addObject()
                            .put("id", c.id())
                            .put("type", "function")
                            .putObject("function")
                            .put("name", c.name())
                            .put("arguments", Json.dumps(c.input()));
                }
            }
            return List.of(wire);
        }
        if (message instanceof ToolResults toolResults) {
            List<ObjectNode> wire = new ArrayList<>();
            for (Map.Entry<String, ToolOutput> entry : toolResults.results().entrySet()) {
                wire.add(Json.object()
                        .put("role", "tool")
                        .put("tool_call_id", entry.getKey())
                        .put("content", Json.dumps(entry.getValue().result())));
            }
            return wire;
        }
        throw new IllegalArgumentException("Unsupported message type: " + message.getClass().getSimpleName());
    }
}
