package crumb

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.ZonedDateTime

private val NOW = ZonedDateTime.parse("2026-11-04T09:00:00-08:00")

private class ScriptedClient(turns: List<AssistantTurn>) : ModelClient {
    private val turns = turns.toMutableList()

    override fun complete(system: String, messages: List<Message>, tools: List<ToolSpec>): AssistantTurn =
        if (turns.size > 1) turns.removeAt(0) else turns[0]
}

class AgentTest {
    private fun Transcript.kinds() = events.map { it.getValue("type").jsonPrimitive.content }

    @Test
    fun `pickup request runs the slot tool and answers with its result`() {
        val transcript = runCall(MockClient(), "pearl-district", NOW, listOf("Can I get a baguette for pickup tomorrow?"))

        assertEquals(listOf("caller", "tool_call", "tool_result", "assistant"), transcript.kinds())
        assertEquals("check_pickup_slots", transcript.events[1].getValue("name").jsonPrimitive.content)
        val firstSlot = transcript.events[2].getValue("result").jsonObject.getValue("slots").jsonArray[0].jsonPrimitive.content
        assertTrue(firstSlot in transcript.events[3].getValue("text").jsonPrimitive.content)
    }

    @Test
    fun `each caller turn gets an assistant reply`() {
        val transcript = runCall(MockClient(), "lincoln-park", NOW, listOf("Hi there", "What time do you close?"))

        assertEquals(listOf("caller", "assistant", "caller", "assistant"), transcript.kinds())
    }

    @Test
    fun `unknown tool is reported back to the model as an error`() {
        val client = ScriptedClient(
            listOf(
                AssistantTurn(text = "", toolCalls = listOf(ToolCall("t1", "order_pizza", JsonObject(emptyMap()))), stopReason = "tool_use"),
                AssistantTurn(text = "Sorry, I can't do that.", toolCalls = emptyList(), stopReason = "end_turn"),
            ),
        )
        val transcript = runCall(client, "lincoln-park", NOW, listOf("Pizza please"))

        val resultEvent = transcript.events.first { it.getValue("type").jsonPrimitive.content == "tool_result" }
        assertTrue(resultEvent.getValue("is_error").jsonPrimitive.boolean)
        assertEquals(
            buildJsonObject { put("type", "assistant"); put("text", "Sorry, I can't do that.") },
            transcript.events.last(),
        )
    }

    @Test
    fun `runaway tool loop is cut off and recorded`() {
        val looping = AssistantTurn(
            text = "",
            toolCalls = listOf(
                ToolCall(
                    "t",
                    "check_pickup_slots",
                    JsonObject(mapOf("location_id" to JsonPrimitive("lincoln-park"), "date" to JsonPrimitive("2026-11-04"))),
                ),
            ),
            stopReason = "tool_use",
        )
        val transcript = runCall(ScriptedClient(listOf(looping)), "lincoln-park", NOW, listOf("Any slots?"))

        assertNotNull(transcript.error)
        assertEquals(5, transcript.kinds().count { it == "tool_call" })
    }

    @Test
    fun `truncated response is recorded without crashing`() {
        val client = ScriptedClient(listOf(AssistantTurn(text = "We have lovely", toolCalls = emptyList(), stopReason = "max_tokens")))
        val transcript = runCall(client, "lincoln-park", NOW, listOf("Tell me everything", "Hello?"))

        assertTrue("max_tokens" in transcript.error!!)
    }

    @Test
    fun `vendor B asks for details when the prompt has no location or date`() {
        val turn = MockClient().complete("You are a bakery assistant.", listOf(UserText("Can I order a baguette for pickup?")), emptyList())

        assertEquals(emptyList<ToolCall>(), turn.toolCalls)
        assertTrue(turn.text.isNotEmpty())
    }
}
