package crumb;

import com.fasterxml.jackson.databind.node.ObjectNode;

public record ToolCall(String id, String name, ObjectNode input) {}
