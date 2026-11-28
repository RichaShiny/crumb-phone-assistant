package crumb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.OutputStream;
import java.io.UncheckedIOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class AnthropicClientTest {
    private static final JsonNode TOOL_USE_RESPONSE = Json.parse("""
            {
              "content": [
                {"type": "thinking", "thinking": "Need slots.", "signature": "sig"},
                {"type": "text", "text": "Let me check."},
                {"type": "tool_use", "id": "toolu_1", "name": "check_pickup_slots",
                 "input": {"location_id": "lincoln-park", "date": "2026-11-03"}}
              ],
              "stop_reason": "tool_use"
            }
            """);
    private static final JsonNode FINAL_RESPONSE = Json.parse(
            "{\"content\": [{\"type\": \"text\", \"text\": \"See you at 5:15.\"}], \"stop_reason\": \"end_turn\"}");

    private record RecordedRequest(Map<String, String> headers, JsonNode body) {}

    private static final int DROP_CONNECTION = 0;

    private record StubResponse(int status, JsonNode payload) {}

    private final List<RecordedRequest> requests = Collections.synchronizedList(new ArrayList<>());
    private final List<StubResponse> responses = Collections.synchronizedList(new ArrayList<>());
    private HttpServer server;

    @BeforeEach
    void startStub() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            JsonNode body = Json.parse(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            Map<String, String> headers = new HashMap<>();
            exchange.getRequestHeaders().forEach((name, values) -> headers.put(name.toLowerCase(), values.get(0)));
            requests.add(new RecordedRequest(headers, body));
            StubResponse response = responses.remove(0);
            if (response.status() == DROP_CONNECTION) {
                exchange.close();
                return;
            }
            byte[] data = response.payload().toString().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("content-type", "application/json");
            exchange.sendResponseHeaders(response.status(), data.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(data);
            }
        });
        server.start();
    }

    @AfterEach
    void stopStub() {
        server.stop(0);
    }

    private AnthropicClient client() {
        return new AnthropicClient(
                "test-key", "test-model", "http://127.0.0.1:" + server.getAddress().getPort(), 1024, 0);
    }

    @Test
    void toolUseResponseBecomesToolCalls() {
        responses.add(new StubResponse(200, TOOL_USE_RESPONSE));
        AssistantTurn turn = client().complete("sys", List.of(new UserText("Slots?")), List.of());

        assertEquals("tool_use", turn.stopReason());
        assertEquals("Let me check.", turn.text());
        ObjectNode expectedInput = Json.object().put("location_id", "lincoln-park").put("date", "2026-11-03");
        assertEquals(List.of(new ToolCall("toolu_1", "check_pickup_slots", expectedInput)), turn.toolCalls());
        assertEquals("test-key", requests.get(0).headers().get("x-api-key"));
    }

    @Test
    void followUpRequestReplaysAssistantContentAndLeadsWithToolResult() {
        responses.addAll(List.of(new StubResponse(200, TOOL_USE_RESPONSE), new StubResponse(200, FINAL_RESPONSE)));
        AnthropicClient client = client();
        List<Message> history = new ArrayList<>(List.of(new UserText("Slots?")));
        AssistantTurn first = client.complete("sys", history, List.of());
        ToolResults results = new ToolResults();
        ObjectNode slots = Json.object();
        slots.putArray("slots").add("17:15");
        results.results().put("toolu_1", new ToolOutput(slots, false));
        history.add(first);
        history.add(results);

        AssistantTurn second = client.complete("sys", history, List.of());

        JsonNode sent = requests.get(1).body().get("messages");
        ObjectNode expectedReplay = Json.object().put("role", "assistant");
        expectedReplay.set("content", TOOL_USE_RESPONSE.get("content"));
        assertEquals(expectedReplay, sent.get(1));
        JsonNode firstBlock = sent.get(2).get("content").get(0);
        assertEquals("tool_result", firstBlock.get("type").asText());
        assertEquals("toolu_1", firstBlock.get("tool_use_id").asText());
        assertEquals("See you at 5:15.", second.text());
    }

    @Test
    void overloadedResponseIsRetried() {
        responses.addAll(List.of(
                new StubResponse(529, Json.object().put("type", "error")), new StubResponse(200, FINAL_RESPONSE)));
        AssistantTurn turn = client().complete("sys", List.of(new UserText("Hi")), List.of());

        assertEquals("See you at 5:15.", turn.text());
        assertEquals(2, requests.size());
    }

    @Test
    void badRequestRaises() {
        responses.add(new StubResponse(400, Json.parse("{\"type\": \"error\", \"error\": {\"message\": \"bad\"}}")));
        assertThrows(
                AnthropicApiException.class,
                () -> client().complete("sys", List.of(new UserText("Hi")), List.of()));
        assertEquals(1, requests.size());
    }

    @Test
    void droppedConnectionIsRetried() {
        responses.addAll(List.of(
                new StubResponse(DROP_CONNECTION, Json.object()), new StubResponse(200, FINAL_RESPONSE)));
        AssistantTurn turn = client().complete("sys", List.of(new UserText("Hi")), List.of());

        assertEquals("See you at 5:15.", turn.text());
        assertEquals(2, requests.size());
    }

    @Test
    void connectionThatKeepsDroppingRaises() {
        for (int i = 0; i < 3; i++) {
            responses.add(new StubResponse(DROP_CONNECTION, Json.object()));
        }
        assertThrows(UncheckedIOException.class,
                () -> client().complete("sys", List.of(new UserText("Hi")), List.of()));
        assertEquals(3, requests.size());
    }
}
