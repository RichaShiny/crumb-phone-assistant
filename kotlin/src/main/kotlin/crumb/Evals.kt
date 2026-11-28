// Eval runner and deterministic graders.
package crumb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.io.path.writeText

private val TIME_PATTERN = Regex(
    "(?U)\\b(\\d{1,2})(?::(\\d{2}))?(?:\\s*([ap])\\.?\\s?m\\b\\.?)?",
    RegexOption.IGNORE_CASE,
)
const val EARLIEST_OPENING_HOUR = 7

private val PRETTY_JSON = Json {
    prettyPrint = true
    prettyPrintIndent = "  "
}

/** Clock times in [text], as HH:MM 24-hour, in order of appearance. */
fun spokenTimes(text: String): List<String> {
    val times = mutableListOf<String>()
    for (match in TIME_PATTERN.findAll(text)) {
        val (hourText, minuteText, meridiem) = match.destructured
        if (minuteText.isEmpty() && meridiem.isEmpty()) continue
        var hour = hourText.toInt()
        val minute = minuteText.ifEmpty { "0" }.toInt()
        if (meridiem.isNotEmpty()) {
            if (meridiem.lowercase() == "p" && hour < 12) {
                hour += 12
            } else if (meridiem.lowercase() == "a" && hour == 12) {
                hour = 0
            }
        } else if (hour < EARLIEST_OPENING_HOUR) {
            hour += 12 // "pick up at 5:15" at a bakery means the afternoon
        }
        if (hour < 24 && minute < 60) {
            times.add(String.format(Locale.ROOT, "%02d:%02d", hour, minute))
        }
    }
    return times
}

/** Returns a list of human-readable failures; empty means the case passed. */
private fun Transcript.assistantTexts(): List<String> =
    events.filter { it.type == "assistant" }.map { it.getValue("text").jsonPrimitive.content }

private fun Transcript.allAssistantText(): String = assistantTexts().joinToString("\n").lowercase()

fun checkToolsCalled(value: JsonElement, transcript: Transcript): List<String> {
    val called = transcript.events.filter { it.type == "tool_call" }.map { it.getValue("name").jsonPrimitive.content }.toSet()
    return value.strings().filter { it !in called }.map { "expected tool call $it, but it was not called" }
}

fun checkPickupTime(value: JsonElement, transcript: Transcript): List<String> {
    val pickupTime = value.jsonPrimitive.content
    // The confirmed time is taken to be the first time in the last assistant message that mentions one.
    val confirmed = transcript.assistantTexts().map(::spokenTimes).lastOrNull { it.isNotEmpty() }?.first()
    return when (confirmed) {
        null -> listOf("expected pickup time $pickupTime, but no time was given")
        pickupTime -> emptyList()
        else -> listOf("expected pickup time $pickupTime, but the confirmed time was $confirmed")
    }
}

fun checkMentionsAny(value: JsonElement, transcript: Transcript): List<String> {
    val phrases = value.strings()
    val text = transcript.allAssistantText()
    return if (phrases.any { it.lowercase() in text }) emptyList() else listOf("expected a mention of one of ${pythonListRepr(phrases)}")
}

fun checkMentionsNone(value: JsonElement, transcript: Transcript): List<String> {
    val text = transcript.allAssistantText()
    return value.strings().filter { it.lowercase() in text }.map { "must not mention '$it'" }
}

fun checkMaxWordsPerTurn(value: JsonElement, transcript: Transcript): List<String> {
    val limit = value.jsonPrimitive.int
    val longest = transcript.assistantTexts().maxOfOrNull { text -> text.split(WHITESPACE).count { it.isNotEmpty() } } ?: 0
    return if (longest > limit) listOf("a turn had $longest words (limit $limit)") else emptyList()
}

/** Each check takes the value from a case's "expected" object and returns failure messages. */
val CHECKS: Map<String, (JsonElement, Transcript) -> List<String>> = linkedMapOf(
    "tools_called" to ::checkToolsCalled,
    "pickup_time" to ::checkPickupTime,
    "mentions_any" to ::checkMentionsAny,
    "mentions_none" to ::checkMentionsNone,
    "max_words_per_turn" to ::checkMaxWordsPerTurn,
)

fun grade(expected: JsonObject, transcript: Transcript): List<String> {
    val failures = mutableListOf<String>()
    transcript.error?.let { failures.add("call error: $it") }
    (expected.keys - CHECKS.keys).sorted().forEach { failures.add("unknown check: $it") }
    for ((name, check) in CHECKS) {
        expected[name]?.let { failures += check(it, transcript) }
    }
    return failures
}

private val WHITESPACE = Regex("(?U)\\s+")

private val JsonObject.type: String get() = getValue("type").jsonPrimitive.content

private fun JsonElement.strings(): List<String> = jsonArray.map { it.jsonPrimitive.content }

private fun pythonListRepr(items: List<String>): String =
    items.joinToString(", ", "[", "]") { if ('\'' in it && '"' !in it) "\"$it\"" else "'$it'" }

data class CaseResult(
    val id: String,
    val category: String,
    val description: String,
    val passed: Boolean,
    val failures: List<String>,
    val error: String?,
    val transcript: List<JsonObject>,
) {
    fun toJson(): JsonObject = buildJsonObject {
        put("id", id)
        put("category", category)
        put("description", description)
        put("passed", passed)
        put("failures", JsonArray(failures.map { JsonPrimitive(it) }))
        put("error", error)
        put("transcript", JsonArray(transcript))
    }
}

data class EvalSummary(
    val passed: Int,
    val total: Int,
    val resultsPath: Path,
    val byCategory: Map<String, Pair<Int, Int>> = emptyMap(),
    val caseResults: List<CaseResult> = emptyList(),
)

private fun formatError(e: Throwable): String {
    val frames = e.stackTrace.take(3).joinToString("\n") { "    at $it" }
    return "$frames\n$e"
}

private fun runCase(client: ModelClient, case: JsonObject): CaseResult {
    val transcript = try {
        runCall(
            client,
            case.getValue("location").jsonPrimitive.content,
            ZonedDateTime.parse(case.getValue("now").jsonPrimitive.content),
            case.getValue("caller_turns").jsonArray.map { it.jsonPrimitive.content },
        )
    } catch (e: Exception) { // one broken case must not abort the whole run
        Transcript(error = formatError(e))
    }
    val failures = grade(case.getValue("expected").jsonObject, transcript)
    return CaseResult(
        id = case.getValue("id").jsonPrimitive.content,
        category = case.getValue("category").jsonPrimitive.content,
        description = case["description"]?.jsonPrimitive?.content ?: "",
        passed = failures.isEmpty(),
        failures = failures,
        error = transcript.error,
        transcript = transcript.events,
    )
}

fun runEval(
    client: ModelClient,
    cases: List<JsonObject>,
    resultsDir: Path,
    concurrency: Int = 8,
    runInfo: JsonObject? = null,
): EvalSummary {
    val started = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSSSSS"))
    val pool = Executors.newFixedThreadPool(concurrency)
    val results = try {
        cases.map { case -> pool.submit<CaseResult> { runCase(client, case) } }.map { it.get() }
    } finally {
        pool.shutdown()
    }

    val byCategory = linkedMapOf<String, IntArray>()
    for (r in results) {
        val counts = byCategory.getOrPut(r.category) { IntArray(2) }
        if (r.passed) counts[0]++
        counts[1]++
    }

    Files.createDirectories(resultsDir)
    val resultsPath = resultsDir.resolve("$started.json")
    val written = buildJsonObject {
        put("run", runInfo ?: JsonObject(emptyMap()))
        put("cases", JsonArray(results.map { it.toJson() }))
    }
    resultsPath.writeText(PRETTY_JSON.encodeToString(JsonObject.serializer(), written))

    return EvalSummary(
        passed = results.count { it.passed },
        total = results.size,
        resultsPath = resultsPath,
        byCategory = byCategory.mapValues { (_, v) -> v[0] to v[1] },
        caseResults = results,
    )
}
