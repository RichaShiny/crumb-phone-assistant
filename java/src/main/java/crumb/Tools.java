// Tools the assistant can call during a call.
package crumb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiFunction;

public final class Tools {
    public static final int MAX_SLOTS_RETURNED = 8;

    private static final DateTimeFormatter SLOT_LABEL = DateTimeFormatter.ofPattern("HH:mm");

    public static final Map<String, BiFunction<ObjectNode, ZonedDateTime, ObjectNode>> TOOLS = Map.of(
            "check_pickup_slots", Tools::checkPickupSlots);

    private Tools() {}

    public static ObjectNode checkPickupSlots(ObjectNode args, ZonedDateTime now) {
        String locationId = required(args, "location_id").asText();
        ObjectNode locations = Data.loadLocations();
        if (!locations.has(locationId)) {
            List<String> known = new ArrayList<>();
            locations.fieldNames().forEachRemaining(known::add);
            return error("Unknown location '" + locationId + "'. Known locations: " + String.join(", ", known));
        }

        LocalDate day = LocalDate.parse(required(args, "date").asText());
        JsonNode hours = locations.get(locationId).get("hours").get(day.getDayOfWeek().name().toLowerCase(Locale.ROOT));
        if (hours.isNull()) {
            return slotsResult(locationId, day, true, List.of());
        }

        ObjectNode capacity = Data.loadSlotCapacity();
        long slotMinutes = capacity.get("slot_minutes").asLong();
        JsonNode booked = capacity.get("booked").path(locationId).path(day.toString());
        LocalDateTime earliestAllowed = now.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()
                .plusMinutes(capacity.get("lead_time_minutes").asLong());
        JsonNode earliest = args.get("earliest");
        LocalTime earliestRequested = earliest != null && !earliest.isNull() && !earliest.asText().isEmpty()
                ? LocalTime.parse(earliest.asText())
                : LocalTime.MIN;

        LocalDateTime slot = LocalDateTime.of(day, LocalTime.parse(hours.get(0).asText()));
        LocalDateTime closing = LocalDateTime.of(day, LocalTime.parse(hours.get(1).asText()));
        List<String> slots = new ArrayList<>();
        while (!slot.plusMinutes(slotMinutes).isAfter(closing) && slots.size() < MAX_SLOTS_RETURNED) {
            String label = slot.format(SLOT_LABEL);
            boolean isOpen = booked.path(label).asInt(0) < capacity.get("capacity_per_slot").asInt();
            if (isOpen && !slot.isBefore(earliestAllowed) && !slot.toLocalTime().isBefore(earliestRequested)) {
                slots.add(label);
            }
            slot = slot.plusMinutes(slotMinutes);
        }

        return slotsResult(locationId, day, false, slots);
    }

    /** Runs a tool requested by the model. Returns (result, isError). */
    public static ToolOutput runTool(String name, ObjectNode args, ZonedDateTime now) {
        BiFunction<ObjectNode, ZonedDateTime, ObjectNode> tool = TOOLS.get(name);
        if (tool == null) {
            return new ToolOutput(error("Unknown tool '" + name + "'"), true);
        }
        ObjectNode result;
        try {
            result = tool.apply(args, now);
        } catch (IllegalArgumentException | DateTimeException e) {
            return new ToolOutput(error("Invalid arguments for " + name + ": " + e.getMessage()), true);
        }
        return new ToolOutput(result, result.has("error"));
    }

    private static JsonNode required(ObjectNode args, String key) {
        JsonNode value = args.get(key);
        if (value == null) {
            throw new IllegalArgumentException("'" + key + "'");
        }
        return value;
    }

    private static ObjectNode error(String message) {
        return Json.object().put("error", message);
    }

    private static ObjectNode slotsResult(String locationId, LocalDate day, boolean closed, List<String> slots) {
        ObjectNode result = Json.object()
                .put("location_id", locationId)
                .put("date", day.toString())
                .put("closed", closed);
        slots.forEach(result.putArray("slots")::add);
        return result;
    }
}
