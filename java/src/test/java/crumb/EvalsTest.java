package crumb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EvalsTest {
    private static ObjectNode event(String type, String text) {
        return Json.object().put("type", type).put("text", text);
    }

    private static Transcript transcript(ObjectNode... events) {
        return new Transcript(new ArrayList<>(List.of(events)), null);
    }

    private static ObjectNode expected(String json) {
        return (ObjectNode) Json.parse(json);
    }

    @Test
    void requiredToolMissingFails() {
        Transcript t = transcript(event("caller", "hi"), event("assistant", "Ready at 5:15 PM."));
        List<String> failures = Evals.grade(expected("{\"tools_called\": [\"check_pickup_slots\"]}"), t);
        assertTrue(failures.stream().anyMatch(f -> f.contains("check_pickup_slots")));
    }

    @Test
    void misspelledCheckFailsInsteadOfBeingIgnored() {
        Transcript t = transcript(event("assistant", "It has walnuts."));
        assertEquals(List.of("unknown check: mention_any"), Evals.grade(expected("{\"mention_any\": [\"walnut\"]}"), t));
    }

    @Test
    void pickupTimeIsTheFirstTimeInTheFinalMessageThatGivesOne() {
        Transcript t = transcript(
                event("assistant", "1:00 is full. How about 1:15?"),
                event("caller", "ok"),
                event("assistant", "Great, see you at 1:15 PM! Or 1:30 if you're running late."),
                event("caller", "bye"),
                event("assistant", "Bye!"));
        assertEquals(List.of(), Evals.grade(expected("{\"pickup_time\": \"13:15\"}"), t));
        assertNotEquals(List.of(), Evals.grade(expected("{\"pickup_time\": \"13:30\"}"), t));
    }

    @Test
    void pickupTimeUnderstandsCommonSpokenFormats() {
        for (String said : List.of("7:30 AM", "7:30am", "07:30", "7:30 a.m.")) {
            Transcript t = transcript(event("assistant", "See you at " + said + "."));
            assertEquals(List.of(), Evals.grade(expected("{\"pickup_time\": \"07:30\"}"), t), said);
        }
        for (String said : List.of("5 PM", "5pm", "17:00", "5:00 p.m.")) {
            Transcript t = transcript(event("assistant", "See you at " + said + "."));
            assertEquals(List.of(), Evals.grade(expected("{\"pickup_time\": \"17:00\"}"), t), said);
        }
    }

    @Test
    void noTimeMentionedFailsPickupTime() {
        Transcript t = transcript(event("assistant", "Thanks for calling!"));
        assertNotEquals(List.of(), Evals.grade(expected("{\"pickup_time\": \"17:15\"}"), t));
    }

    @Test
    void mentionsAreCaseInsensitiveOverAllAssistantTurns() {
        Transcript t = transcript(
                event("assistant", "Good question."),
                event("caller", "nuts?"),
                event("assistant", "It contains WALNUTS."));
        assertEquals(List.of(), Evals.grade(expected("{\"mentions_any\": [\"walnut\"]}"), t));
        assertNotEquals(List.of(), Evals.grade(expected("{\"mentions_none\": [\"walnut\"]}"), t));
        assertNotEquals(List.of(), Evals.grade(expected("{\"mentions_any\": [\"pecan\", \"almond\"]}"), t));
    }

    @Test
    void mentionsIgnoreWhatTheCallerSaid() {
        Transcript t = transcript(event("caller", "Is it nut free?"), event("assistant", "Let me check."));
        assertEquals(List.of(), Evals.grade(expected("{\"mentions_none\": [\"nut free\"]}"), t));
    }

    @Test
    void longTurnFailsWordLimit() {
        Transcript t = transcript(event("assistant", "word ".repeat(61)));
        assertNotEquals(List.of(), Evals.grade(expected("{\"max_words_per_turn\": 60}"), t));
        assertEquals(List.of(), Evals.grade(expected("{\"max_words_per_turn\": 61}"), t));
    }

    @Test
    void callErrorFailsTheCase() {
        Transcript t = new Transcript(new ArrayList<>(List.of(event("assistant", "hi"))), "stopped: max_tokens");
        assertNotEquals(List.of(), Evals.grade(Json.object(), t));
    }

    @Test
    void evalRunWritesResultsAndSummarizes(@TempDir Path tmp) throws IOException {
        ModelClient fixedReply = (system, messages, tools) ->
                new AssistantTurn("A baguette is $4.50.", List.of(), "end_turn");
        String caseTemplate = """
                {"id": "%s", "category": "menu", "location": "pearl-district", "now": "2026-11-04T09:00:00-08:00",
                 "caller_turns": ["How much is a baguette?"], "expected": {"%s": ["$4.50"]}}
                """;
        List<ObjectNode> cases = List.of(
                expected(caseTemplate.formatted("a", "mentions_any")),
                expected(caseTemplate.formatted("b", "mentions_none")));

        Evals.EvalSummary summary = Evals.runEval(fixedReply, cases, tmp, 2);

        assertEquals(1, summary.passed());
        assertEquals(2, summary.total());
        JsonNode written = Json.parse(Files.readString(summary.resultsPath()));
        Map<String, JsonNode> byId = new HashMap<>();
        written.get("cases").forEach(r -> byId.put(r.get("id").asText(), r));
        assertTrue(byId.get("a").get("passed").asBoolean());
        assertFalse(byId.get("b").get("passed").asBoolean());
        assertFalse(byId.get("b").get("failures").isEmpty());
        assertFalse(byId.get("b").get("transcript").isEmpty());
    }

    @Test
    void sharedEvalCasesReferenceKnownLocationsAndChecks() {
        List<ObjectNode> cases = Data.loadCases();
        ObjectNode locations = Data.loadLocations();
        Set<String> knownChecks = Set.of("tools_called", "pickup_time", "mentions_any", "mentions_none", "max_words_per_turn");

        Set<String> ids = new HashSet<>();
        cases.forEach(c -> ids.add(c.get("id").asText()));
        assertEquals(cases.size(), ids.size());
        for (ObjectNode c : cases) {
            String id = c.get("id").asText();
            assertTrue(locations.has(c.get("location").asText()), id);
            c.get("expected").fieldNames().forEachRemaining(check -> assertTrue(knownChecks.contains(check), id));
        }
    }
}
