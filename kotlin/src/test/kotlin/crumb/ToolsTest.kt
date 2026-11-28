package crumb

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime

class ToolsTest {
    private fun args(vararg pairs: Pair<String, String>) = JsonObject(pairs.associate { (k, v) -> k to JsonPrimitive(v) })

    private fun JsonObject.slots() = getValue("slots").jsonArray.map { it.jsonPrimitive.content }

    @Test
    fun `full slots are not offered`() {
        val now = ZonedDateTime.parse("2026-11-02T06:00:00-06:00")
        val result = checkPickupSlots(args("location_id" to "lincoln-park", "date" to "2026-11-03", "earliest" to "12:45"), now)
        assertFalse("13:00" in result.slots())
        assertTrue("13:15" in result.slots())
    }

    @Test
    fun `returns at most eight slots from earliest`() {
        val now = ZonedDateTime.parse("2026-11-03T06:00:00-06:00")
        val result = checkPickupSlots(args("location_id" to "pearl-district", "date" to "2026-11-05", "earliest" to "09:00"), now)
        assertFalse(result.getValue("closed").jsonPrimitive.boolean)
        assertEquals(listOf("09:00", "09:15", "09:30", "09:45", "10:00", "10:15", "10:30", "10:45"), result.slots())
    }

    @Test
    fun `no slots after closing`() {
        val now = ZonedDateTime.parse("2026-11-03T06:00:00-06:00")
        val result = checkPickupSlots(args("location_id" to "lincoln-park", "date" to "2026-11-05", "earliest" to "17:40"), now)
        assertEquals(listOf("17:45"), result.slots())
    }

    @Test
    fun `closed day has no slots`() {
        val now = ZonedDateTime.parse("2026-11-08T14:00:00-06:00")
        val result = checkPickupSlots(args("location_id" to "lincoln-park", "date" to "2026-11-09"), now)
        assertTrue(result.getValue("closed").jsonPrimitive.boolean)
        assertEquals(emptyList<String>(), result.slots())
    }

    @Test
    fun `unknown location is an error`() {
        val now = ZonedDateTime.parse("2026-11-03T06:00:00-06:00")
        val result = checkPickupSlots(args("location_id" to "wicker-park", "date" to "2026-11-03"), now)
        assertTrue("error" in result)
    }
}
