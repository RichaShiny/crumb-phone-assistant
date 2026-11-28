// Loads the data shared by every language's starter from ../shared.
package crumb

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.nio.file.Path
import java.nio.file.Paths
import kotlin.io.path.readText

val SHARED_DIR: Path = Paths.get("..", "shared").toAbsolutePath().normalize()

private fun loadJson(name: String): JsonElement = Json.parseToJsonElement(SHARED_DIR.resolve(name).readText())

private val locations by lazy { loadJson("locations.json").jsonObject }
private val slotCapacity by lazy { loadJson("slot_capacity.json").jsonObject }
private val toolSpecs by lazy { loadJson("tools.json").jsonArray }

fun loadLocations(): JsonObject = locations

fun loadSlotCapacity(): JsonObject = slotCapacity

fun loadToolSpecs(): JsonArray = toolSpecs

fun loadSystemPromptTemplate(): String = SHARED_DIR.resolve("system_prompt.md").readText()

fun loadCases(): List<JsonObject> =
    SHARED_DIR.resolve("evals").resolve("cases.jsonl").readText()
        .lines()
        .filter { it.isNotBlank() }
        .map { Json.parseToJsonElement(it).jsonObject }
