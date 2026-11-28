package crumb;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ToolsTest {
    private static ObjectNode args(String json) {
        return (ObjectNode) Json.parse(json);
    }

    private static List<String> slots(JsonNode result) {
        List<String> slots = new ArrayList<>();
        result.get("slots").forEach(slot -> slots.add(slot.asText()));
        return slots;
    }

    @Test
    void fullSlotsAreNotOffered() {
        ZonedDateTime now = ZonedDateTime.parse("2026-11-02T06:00:00-06:00");
        ObjectNode result = Tools.checkPickupSlots(
                args("{\"location_id\": \"lincoln-park\", \"date\": \"2026-11-03\", \"earliest\": \"12:45\"}"), now);
        assertFalse(slots(result).contains("13:00"));
        assertTrue(slots(result).contains("13:15"));
    }

    @Test
    void returnsAtMostEightSlotsFromEarliest() {
        ZonedDateTime now = ZonedDateTime.parse("2026-11-03T06:00:00-06:00");
        ObjectNode result = Tools.checkPickupSlots(
                args("{\"location_id\": \"pearl-district\", \"date\": \"2026-11-05\", \"earliest\": \"09:00\"}"), now);
        assertFalse(result.get("closed").asBoolean());
        assertEquals(List.of("09:00", "09:15", "09:30", "09:45", "10:00", "10:15", "10:30", "10:45"), slots(result));
    }

    @Test
    void noSlotsAfterClosing() {
        ZonedDateTime now = ZonedDateTime.parse("2026-11-03T06:00:00-06:00");
        ObjectNode result = Tools.checkPickupSlots(
                args("{\"location_id\": \"lincoln-park\", \"date\": \"2026-11-05\", \"earliest\": \"17:40\"}"), now);
        assertEquals(List.of("17:45"), slots(result));
    }

    @Test
    void closedDayHasNoSlots() {
        ZonedDateTime now = ZonedDateTime.parse("2026-11-08T14:00:00-06:00");
        ObjectNode result = Tools.checkPickupSlots(
                args("{\"location_id\": \"lincoln-park\", \"date\": \"2026-11-09\"}"), now);
        assertTrue(result.get("closed").asBoolean());
        assertEquals(List.of(), slots(result));
    }

    @Test
    void unknownLocationIsAnError() {
        ZonedDateTime now = ZonedDateTime.parse("2026-11-03T06:00:00-06:00");
        ObjectNode result = Tools.checkPickupSlots(
                args("{\"location_id\": \"wicker-park\", \"date\": \"2026-11-03\"}"), now);
        assertTrue(result.has("error"));
    }
}
