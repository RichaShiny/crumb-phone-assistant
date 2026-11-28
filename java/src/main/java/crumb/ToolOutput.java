package crumb;

import com.fasterxml.jackson.databind.JsonNode;

public record ToolOutput(JsonNode result, boolean isError) {}
