// Tools the assistant can call during a call.
package crumb

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

const val MAX_SLOTS_RETURNED = 8

private val SLOT_LABEL = DateTimeFormatter.ofPattern("HH:mm")

fun checkPickupSlots(args: JsonObject, now: ZonedDateTime): JsonObject {
    val locationId = args.getValue("location_id").jsonPrimitive.content
    val locations = loadLocations()
    if (locationId !in locations) {
        return buildJsonObject {
            put("error", "Unknown location '$locationId'. Known locations: ${locations.keys.joinToString(", ")}")
        }
    }

    val day = LocalDate.parse(args.getValue("date").jsonPrimitive.content)
    val hours = locations.getValue(locationId).jsonObject.getValue("hours").jsonObject
        .getValue(day.dayOfWeek.name.lowercase())
    if (hours is JsonNull) {
        return slotsResult(locationId, day, closed = true, slots = emptyList())
    }
    val (opening, closingTime) = hours.jsonArray.map { LocalTime.parse(it.jsonPrimitive.content) }

    val capacity = loadSlotCapacity()
    val slotMinutes = capacity.getValue("slot_minutes").jsonPrimitive.int.toLong()
    val capacityPerSlot = capacity.getValue("capacity_per_slot").jsonPrimitive.int
    val booked = capacity.getValue("booked").jsonObject[locationId]?.jsonObject?.get(day.toString())?.jsonObject
        ?: JsonObject(emptyMap())
    val earliestAllowed = now.withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime()
        .plusMinutes(capacity.getValue("lead_time_minutes").jsonPrimitive.int.toLong())
    val earliestRequested = args["earliest"]
        ?.takeIf { it is JsonPrimitive && it !is JsonNull }
        ?.jsonPrimitive?.content
        ?.takeIf { it.isNotEmpty() }
        ?.let { LocalTime.parse(it) }
        ?: LocalTime.MIN

    var slot = LocalDateTime.of(day, opening)
    val closing = LocalDateTime.of(day, closingTime)
    val slots = mutableListOf<String>()
    while (!slot.plusMinutes(slotMinutes).isAfter(closing) && slots.size < MAX_SLOTS_RETURNED) {
        val label = slot.format(SLOT_LABEL)
        val isOpen = (booked[label]?.jsonPrimitive?.int ?: 0) < capacityPerSlot
        if (isOpen && !slot.isBefore(earliestAllowed) && !slot.toLocalTime().isBefore(earliestRequested)) {
            slots.add(label)
        }
        slot = slot.plusMinutes(slotMinutes)
    }

    return slotsResult(locationId, day, closed = false, slots = slots)
}

private fun slotsResult(locationId: String, day: LocalDate, closed: Boolean, slots: List<String>) = buildJsonObject {
    put("location_id", locationId)
    put("date", day.toString())
    put("closed", closed)
    put("slots", JsonArray(slots.map { JsonPrimitive(it) }))
}

val TOOLS: Map<String, (JsonObject, ZonedDateTime) -> JsonObject> = mapOf(
    "check_pickup_slots" to ::checkPickupSlots,
)

/** Runs a tool requested by the model. Returns (result, isError). */
fun runTool(name: String, args: JsonObject, now: ZonedDateTime): Pair<JsonObject, Boolean> {
    val tool = TOOLS[name] ?: return buildJsonObject { put("error", "Unknown tool '$name'") } to true
    val result = try {
        tool(args, now)
    } catch (e: NoSuchElementException) {
        return buildJsonObject { put("error", "Invalid arguments for $name: ${e.message}") } to true
    } catch (e: IllegalArgumentException) {
        return buildJsonObject { put("error", "Invalid arguments for $name: ${e.message}") } to true
    } catch (e: DateTimeException) {
        return buildJsonObject { put("error", "Invalid arguments for $name: ${e.message}") } to true
    }
    return result to ("error" in result)
}
