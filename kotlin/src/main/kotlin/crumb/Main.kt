// Command line entry point: ./gradlew run --args="eval [options]"
package crumb

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import java.math.BigDecimal
import java.math.RoundingMode
import java.nio.file.Paths
import kotlin.system.exitProcess

val RESULTS_DIR = Paths.get("results").toAbsolutePath()
const val DEFAULT_MODEL = "claude-haiku-5-5"

private const val USAGE = "usage: crumb eval [--provider {anthropic,mock}] [--case CASE] [--concurrency CONCURRENCY]"

private class EvalArgs(val provider: String, val cases: List<String>, val concurrency: Int)

private fun usageError(message: String): Nothing {
    System.err.println(USAGE)
    System.err.println("crumb: error: $message")
    exitProcess(2)
}

private fun parseArgs(argv: Array<String>): EvalArgs {
    if (argv.firstOrNull() in setOf("-h", "--help")) {
        println(USAGE)
        exitProcess(0)
    }
    if (argv.firstOrNull() != "eval") usageError("the following arguments are required: command (choose from 'eval')")

    var provider = "anthropic"
    val cases = mutableListOf<String>()
    var concurrency = 8
    val rest = argv.drop(1).flatMap { if (it.startsWith("--") && '=' in it) it.split("=", limit = 2) else listOf(it) }
    var i = 0
    fun value(flag: String): String = rest.getOrNull(++i) ?: usageError("argument $flag: expected one argument")
    while (i < rest.size) {
        when (val flag = rest[i]) {
            "-h", "--help" -> {
                println(USAGE)
                exitProcess(0)
            }
            "--provider" -> provider = value(flag).also {
                if (it !in setOf("anthropic", "mock")) {
                    usageError("argument --provider: invalid choice: '$it' (choose from 'anthropic', 'mock')")
                }
            }
            "--case" -> cases.add(value(flag))
            "--concurrency" -> concurrency = value(flag).let {
                it.toIntOrNull() ?: usageError("argument --concurrency: invalid int value: '$it'")
            }
            else -> usageError("unrecognized arguments: $flag")
        }
        i++
    }
    return EvalArgs(provider, cases, concurrency)
}

fun main(argv: Array<String>) {
    val args = parseArgs(argv)

    val model: String
    val client: ModelClient
    if (args.provider == "anthropic") {
        val apiKey = System.getenv("ANTHROPIC_API_KEY")
        if (apiKey.isNullOrEmpty()) {
            System.err.println("ANTHROPIC_API_KEY is not set")
            exitProcess(2)
        }
        model = System.getenv("CRUMB_MODEL") ?: DEFAULT_MODEL
        client = AnthropicClient(apiKey = apiKey, model = model)
    } else {
        model = "vendor-b-mock"
        client = MockClient()
    }

    var cases = loadCases()
    if (args.cases.isNotEmpty()) {
        val wanted = args.cases.toSet()
        val unknown = wanted - cases.map { it.getValue("id").jsonPrimitive.content }.toSet()
        if (unknown.isNotEmpty()) {
            System.err.println("Unknown case id(s): ${unknown.sorted().joinToString(", ")}")
            exitProcess(2)
        }
        cases = cases.filter { it.getValue("id").jsonPrimitive.content in wanted }
    }

    val runInfo = buildJsonObject {
        put("provider", args.provider)
        put("model", model)
    }
    val summary = runEval(client, cases, RESULTS_DIR, args.concurrency, runInfo)

    for (r in summary.caseResults) {
        println("${if (r.passed) "PASS" else "FAIL"}  ${r.id.padEnd(14)} ${r.description}")
        for (failure in r.failures) {
            println("        - ${if (failure.startsWith("call error")) failure.trim().lines().last() else failure}")
        }
    }
    println()
    for ((category, counts) in summary.byCategory.toSortedMap()) {
        println("${category.padEnd(14)} ${counts.first}/${counts.second}")
    }
    val percent = BigDecimal(100.0 * summary.passed / maxOf(summary.total, 1)).setScale(0, RoundingMode.HALF_EVEN)
    println("\nTOTAL ${summary.passed}/${summary.total}  ($percent%)")
    println("Full transcripts: ${summary.resultsPath}")
}
