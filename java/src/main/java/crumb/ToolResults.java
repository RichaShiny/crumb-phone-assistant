package crumb;

import java.util.LinkedHashMap;
import java.util.Map;

public record ToolResults(
        // tool_call_id -> (result payload, is_error)
        Map<String, ToolOutput> results) implements Message {

    public ToolResults() {
        this(new LinkedHashMap<>());
    }
}
