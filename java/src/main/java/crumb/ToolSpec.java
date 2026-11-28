package crumb;

import com.fasterxml.jackson.databind.node.ObjectNode;

public record ToolSpec(String name, String description, ObjectNode inputSchema) {}
