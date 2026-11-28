package crumb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class AgentTest {
    private static final ZonedDateTime NOW = ZonedDateTime.parse("2026-11-04T09:00:00-08:00");

    private static final class ScriptedClient implements ModelClient {
        private final List<AssistantTurn> turns;

        ScriptedClient(List<AssistantTurn> turns) {
            this.turns = new ArrayList<>(turns);
        }

        @Override
        public AssistantTurn complete(String system, List<Message> messages, List<ToolSpec> tools) {
            return turns.size() > 1 ? turns.remove(0) : turns.get(0);
        }
    }

    private static List<String> kinds(Transcript transcript) {
        return transcript.events().stream().map(e -> e.get("type").asText()).toList();
    }

    @Test
    void pickupRequestRunsTheSlotToolAndAnswersWithItsResult() {
        Transcript transcript = Agent.runCall(
                new MockClient(), "pearl-district", NOW, List.of("Can I get a baguette for pickup tomorrow?"));

        assertEquals(List.of("caller", "tool_call", "tool_result", "assistant"), kinds(transcript));
        assertEquals("check_pickup_slots", transcript.events().get(1).get("name").asText());
        String firstSlot = transcript.events().get(2).get("result").get("slots").get(0).asText();
        assertTrue(transcript.events().get(3).get("text").asText().contains(firstSlot));
    }

    @Test
    void eachCallerTurnGetsAnAssistantReply() {
        Transcript transcript = Agent.runCall(
                new MockClient(), "lincoln-park", NOW, List.of("Hi there", "What time do you close?"));

        assertEquals(List.of("caller", "assistant", "caller", "assistant"), kinds(transcript));
    }

    @Test
    void unknownToolIsReportedBackToTheModelAsAnError() {
        ModelClient client = new ScriptedClient(List.of(
                new AssistantTurn("", List.of(new ToolCall("t1", "order_pizza", Json.object())), "tool_use"),
                new AssistantTurn("Sorry, I can't do that.", List.of(), "end_turn")));
        Transcript transcript = Agent.runCall(client, "lincoln-park", NOW, List.of("Pizza please"));

        ObjectNode resultEvent = transcript.events().stream()
                .filter(e -> e.get("type").asText().equals("tool_result"))
                .findFirst()
                .orElseThrow();
        assertTrue(resultEvent.get("is_error").asBoolean());
        assertEquals(
                Json.object().put("type", "assistant").put("text", "Sorry, I can't do that."),
                transcript.events().get(transcript.events().size() - 1));
    }

    @Test
    void runawayToolLoopIsCutOffAndRecorded() {
        AssistantTurn looping = new AssistantTurn(
                "",
                List.of(new ToolCall(
                        "t",
                        "check_pickup_slots",
                        Json.object().put("location_id", "lincoln-park").put("date", "2026-11-04"))),
                "tool_use");
        Transcript transcript = Agent.runCall(new ScriptedClient(List.of(looping)), "lincoln-park", NOW, List.of("Any slots?"));

        assertNotNull(transcript.error());
        assertEquals(5, kinds(transcript).stream().filter("tool_call"::equals).count());
    }

    @Test
    void truncatedResponseIsRecordedWithoutCrashing() {
        ModelClient client = new ScriptedClient(List.of(new AssistantTurn("We have lovely", List.of(), "max_tokens")));
        Transcript transcript = Agent.runCall(client, "lincoln-park", NOW, List.of("Tell me everything", "Hello?"));

        assertTrue(transcript.error().contains("max_tokens"));
    }

    @Test
    void vendorBAsksForDetailsWhenThePromptHasNoLocationOrDate() {
        AssistantTurn turn = new MockClient().complete(
                "You are a bakery assistant.", List.of(new UserText("Can I order a baguette for pickup?")), List.of());

        assertEquals(List.of(), turn.toolCalls());
        assertFalse(turn.text().isEmpty());
    }
}
