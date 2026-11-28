package crumb;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;

public record AssistantTurn(
        String text,
        List<ToolCall> toolCalls,
        // One of: "end_turn", "tool_use", "max_tokens", "refusal", or a provider-specific value.
        String stopReason,
        // Provider-specific payload for this turn. A provider may use it to replay the turn exactly.
        JsonNode raw) implements Message {

    public AssistantTurn(String text, List<ToolCall> toolCalls, String stopReason) {
        this(text, toolCalls, stopReason, null);
    }
}
