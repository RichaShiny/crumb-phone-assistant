package crumb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.add
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Path
import kotlin.io.path.readText

private fun event(type: String, text: String) = buildJsonObject { put("type", type); put("text", text) }

private fun transcript(vararg events: JsonObject) = Transcript(events = events.toMutableList())

private fun expected(json: String) = Json.parseToJsonElement(json).jsonObject

class EvalsTest {
    @Test
    fun `required tool missing fails`() {
        val t = transcript(event("caller", "hi"), event("assistant", "Ready at 5:15 PM."))
        val failures = grade(expected("""{"tools_called": ["check_pickup_slots"]}"""), t)
        assertTrue(failures.any { "check_pickup_slots" in it })
    }

    @Test
    fun `misspelled check fails instead of being ignored`() {
        val t = transcript(event("assistant", "It has walnuts."))
        assertEquals(listOf("unknown check: mention_any"), grade(expected("""{"mention_any": ["walnut"]}"""), t))
    }

    @Test
    fun `pickup time is the first time in the final message that gives one`() {
        val t = transcript(
            event("assistant", "1:00 is full. How about 1:15?"),
            event("caller", "ok"),
            event("assistant", "Great, see you at 1:15 PM! Or 1:30 if you're running late."),
            event("caller", "bye"),
            event("assistant", "Bye!"),
        )
        assertEquals(emptyList<String>(), grade(expected("""{"pickup_time": "13:15"}"""), t))
        assertTrue(grade(expected("""{"pickup_time": "13:30"}"""), t).isNotEmpty())
    }

    @Test
    fun `pickup time understands common spoken formats`() {
        for (said in listOf("7:30 AM", "7:30am", "07:30", "7:30 a.m.")) {
            assertEquals(emptyList<String>(), grade(expected("""{"pickup_time": "07:30"}"""), transcript(event("assistant", "See you at $said."))), said)
        }
        for (said in listOf("5 PM", "5pm", "17:00", "5:00 p.m.")) {
            assertEquals(emptyList<String>(), grade(expected("""{"pickup_time": "17:00"}"""), transcript(event("assistant", "See you at $said."))), said)
        }
    }

    @Test
    fun `no time mentioned fails pickup time`() {
        val t = transcript(event("assistant", "Thanks for calling!"))
        assertTrue(grade(expected("""{"pickup_time": "17:15"}"""), t).isNotEmpty())
    }

    @Test
    fun `mentions are case insensitive over all assistant turns`() {
        val t = transcript(
            event("assistant", "Good question."),
            event("caller", "nuts?"),
            event("assistant", "It contains WALNUTS."),
        )
        assertEquals(emptyList<String>(), grade(expected("""{"mentions_any": ["walnut"]}"""), t))
        assertTrue(grade(expected("""{"mentions_none": ["walnut"]}"""), t).isNotEmpty())
        assertTrue(grade(expected("""{"mentions_any": ["pecan", "almond"]}"""), t).isNotEmpty())
    }

    @Test
    fun `mentions ignore what the caller said`() {
        val t = transcript(event("caller", "Is it nut free?"), event("assistant", "Let me check."))
        assertEquals(emptyList<String>(), grade(expected("""{"mentions_none": ["nut free"]}"""), t))
    }

    @Test
    fun `long turn fails word limit`() {
        val t = transcript(event("assistant", "word ".repeat(61)))
        assertTrue(grade(expected("""{"max_words_per_turn": 60}"""), t).isNotEmpty())
        assertEquals(emptyList<String>(), grade(expected("""{"max_words_per_turn": 61}"""), t))
    }

    @Test
    fun `call error fails the case`() {
        val t = Transcript(events = mutableListOf(event("assistant", "hi")), error = "stopped: max_tokens")
        assertTrue(grade(expected("{}"), t).isNotEmpty())
    }

    @Test
    fun `eval run writes results and summarizes`(@TempDir tmp: Path) {
        val fixedReply = ModelClient { _, _, _ -> AssistantTurn(text = "A baguette is $4.50.", toolCalls = emptyList(), stopReason = "end_turn") }
        fun case(id: String, expectedKey: String) = buildJsonObject {
            put("id", id)
            put("category", "menu")
            put("location", "pearl-district")
            put("now", "2026-11-04T09:00:00-08:00")
            putJsonArray("caller_turns") { add("How much is a baguette?") }
            put("expected", buildJsonObject { putJsonArray(expectedKey) { add("$4.50") } })
        }
        val summary = runEval(fixedReply, listOf(case("a", "mentions_any"), case("b", "mentions_none")), resultsDir = tmp, concurrency = 2)

        assertEquals(1 to 2, summary.passed to summary.total)
        val written = Json.parseToJsonElement(summary.resultsPath.readText()).jsonObject
        val byId = written.getValue("cases").jsonArray.associate { it.jsonObject.getValue("id").jsonPrimitive.content to it.jsonObject }
        assertTrue(byId.getValue("a").getValue("passed").jsonPrimitive.boolean)
        assertFalse(byId.getValue("b").getValue("passed").jsonPrimitive.boolean)
        assertTrue(byId.getValue("b").getValue("failures").jsonArray.isNotEmpty())
        assertTrue(byId.getValue("b").getValue("transcript").jsonArray.isNotEmpty())
    }

    @Test
    fun `shared eval cases reference known locations and checks`() {
        val cases = loadCases()
        val locations = loadLocations()
        val knownChecks = setOf("tools_called", "pickup_time", "mentions_any", "mentions_none", "max_words_per_turn")

        assertEquals(cases.size, cases.map { it.getValue("id").jsonPrimitive.content }.toSet().size)
        for (case in cases) {
            val id = case.getValue("id").jsonPrimitive.content
            assertTrue(case.getValue("location").jsonPrimitive.content in locations, id)
            assertTrue(knownChecks.containsAll(case.getValue("expected").jsonObject.keys), id)
        }
    }
}
