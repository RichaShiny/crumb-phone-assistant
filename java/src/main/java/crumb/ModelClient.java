// Provider-neutral types for talking to an LLM, and the ModelClient interface.
package crumb;

import java.util.List;

@FunctionalInterface
public interface ModelClient {
    AssistantTurn complete(String system, List<Message> messages, List<ToolSpec> tools);
}
