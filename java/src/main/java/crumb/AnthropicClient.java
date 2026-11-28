// ModelClient backed by the Anthropic Messages API.
package crumb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class AnthropicClient implements ModelClient {
    public static final Set<Integer> RETRYABLE_STATUSES = Set.of(429, 500, 502, 503, 529);
    public static final int MAX_ATTEMPTS = 3;

    private static final Duration TIMEOUT = Duration.ofSeconds(60);

    private final String apiKey;
    private final String model;
    private final String baseUrl;
    private final int maxTokens;
    private final double retryDelaySeconds;
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(TIMEOUT).build();

    public AnthropicClient(String apiKey, String model) {
        this(apiKey, model, "https://api.anthropic.com", 1024, 2.0);
    }

    public AnthropicClient(String apiKey, String model, String baseUrl, int maxTokens, double retryDelaySeconds) {
        this.apiKey = apiKey;
        this.model = model;
        this.baseUrl = baseUrl;
        this.maxTokens = maxTokens;
        this.retryDelaySeconds = retryDelaySeconds;
    }

    @Override
    public AssistantTurn complete(String system, List<Message> messages, List<ToolSpec> tools) {
        ObjectNode body = Json.object()
                .put("model", model)
                .put("max_tokens", maxTokens);
        body.putObject("thinking").put("type", "disabled");
        body.put("system", system);
        ArrayNode wireMessages = body.putArray("messages");
        messages.forEach(m -> wireMessages.add(toWire(m)));
        ArrayNode wireTools = body.putArray("tools");
        for (ToolSpec t : tools) {
            wireTools.addObject()
                    .put("name", t.name())
                    .put("description", t.description())
                    .set("input_schema", t.inputSchema());
        }

        JsonNode response = postWithRetries(body);
        JsonNode content = response.get("content");
        List<String> texts = new ArrayList<>();
        List<ToolCall> toolCalls = new ArrayList<>();
        for (JsonNode block : content) {
            String type = block.get("type").asText();
            if (type.equals("text")) {
                texts.add(block.get("text").asText());
            } else if (type.equals("tool_use")) {
                toolCalls.add(new ToolCall(
                        block.get("id").asText(), block.get("name").asText(), (ObjectNode) block.get("input")));
            }
        }
        return new AssistantTurn(String.join(" ", texts), toolCalls, response.get("stop_reason").textValue(), content);
    }

    private JsonNode postWithRetries(ObjectNode body) {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/messages"))
                .timeout(TIMEOUT)
                .header("x-api-key", apiKey)
                .header("anthropic-version", "2023-06-01")
                .header("content-type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()))
                .build();
        HttpResponse<String> response;
        for (int attempt = 1; ; attempt++) {
            try {
                response = send(request);
                if (!RETRYABLE_STATUSES.contains(response.statusCode()) || attempt == MAX_ATTEMPTS) {
                    break;
                }
            } catch (UncheckedIOException e) {
                if (attempt == MAX_ATTEMPTS) {
                    throw e;
                }
            }
            sleep((long) (retryDelaySeconds * attempt * 1000));
        }
        if (response.statusCode() >= 400) {
            throw new AnthropicApiException(
                    response.statusCode(), "Anthropic API returned " + response.statusCode() + ": " + response.body());
        }
        return Json.parse(response.body());
    }

    private HttpResponse<String> send(HttpRequest request) {
        try {
            return http.send(request, HttpResponse.BodyHandlers.ofString());
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while calling the Anthropic API", e);
        }
    }

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting to retry", e);
        }
    }

    private static ObjectNode toWire(Message message) {
        if (message instanceof UserText user) {
            return Json.object().put("role", "user").put("content", user.text());
        }
        if (message instanceof AssistantTurn turn) {
            ObjectNode wire = Json.object().put("role", "assistant");
            // Replay the exact content blocks we received; the API requires this for thinking blocks.
            if (turn.raw() != null) {
                wire.set("content", turn.raw());
                return wire;
            }
            ArrayNode blocks = wire.putArray("content");
            if (!turn.text().isEmpty()) {
                blocks.addObject().put("type", "text").put("text", turn.text());
            }
            for (ToolCall c : turn.toolCalls()) {
                blocks.addObject()
                        .put("type", "tool_use")
                        .put("id", c.id())
                        .put("name", c.name())
                        .set("input", c.input());
            }
            return wire;
        }
        if (message instanceof ToolResults toolResults) {
            ObjectNode wire = Json.object().put("role", "user");
            ArrayNode blocks = wire.putArray("content");
            for (Map.Entry<String, ToolOutput> entry : toolResults.results().entrySet()) {
                blocks.addObject()
                        .put("type", "tool_result")
                        .put("tool_use_id", entry.getKey())
                        .put("content", Json.dumps(entry.getValue().result()))
                        .put("is_error", entry.getValue().isError());
            }
            return wire;
        }
        throw new IllegalArgumentException("Unsupported message type: " + message.getClass().getSimpleName());
    }
}
