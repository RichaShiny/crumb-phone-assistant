// Eval runner and deterministic graders.
package crumb;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BiFunction;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

public final class Evals {
    public static final int EARLIEST_OPENING_HOUR = 7;
    public static final int DEFAULT_CONCURRENCY = 8;

    private static final Pattern TIME_PATTERN = Pattern.compile(
            "\\b(\\d{1,2})(?::(\\d{2}))?(?:\\s*([ap])\\.?\\s?m\\b\\.?)?",
            Pattern.CASE_INSENSITIVE | Pattern.UNICODE_CASE | Pattern.UNICODE_CHARACTER_CLASS);
    private static final Pattern WHITESPACE = Pattern.compile("\\s+", Pattern.UNICODE_CHARACTER_CLASS);

    private Evals() {}

    /** Clock times in {@code text}, as HH:MM 24-hour, in order of appearance. */
    public static List<String> spokenTimes(String text) {
        List<String> times = new ArrayList<>();
        Matcher match = TIME_PATTERN.matcher(text);
        while (match.find()) {
            String hourText = match.group(1);
            String minuteText = match.group(2);
            String meridiem = match.group(3);
            if (minuteText == null && meridiem == null) {
                continue;
            }
            int hour = Integer.parseInt(hourText);
            int minute = minuteText == null ? 0 : Integer.parseInt(minuteText);
            if (meridiem != null) {
                if (meridiem.equalsIgnoreCase("p") && hour < 12) {
                    hour += 12;
                } else if (meridiem.equalsIgnoreCase("a") && hour == 12) {
                    hour = 0;
                }
            } else if (hour < EARLIEST_OPENING_HOUR) {
                hour += 12; // "pick up at 5:15" at a bakery means the afternoon
            }
            if (hour < 24 && minute < 60) {
                times.add(String.format(Locale.ROOT, "%02d:%02d", hour, minute));
            }
        }
        return times;
    }

    /** Returns a list of human-readable failures; empty means the case passed. */
    /** Each check takes the value from a case's "expected" object and returns failure messages. */
    public static final Map<String, BiFunction<JsonNode, Transcript, List<String>>> CHECKS = checks();

    private static Map<String, BiFunction<JsonNode, Transcript, List<String>>> checks() {
        Map<String, BiFunction<JsonNode, Transcript, List<String>>> checks = new LinkedHashMap<>();
        checks.put("tools_called", Evals::checkToolsCalled);
        checks.put("pickup_time", Evals::checkPickupTime);
        checks.put("mentions_any", Evals::checkMentionsAny);
        checks.put("mentions_none", Evals::checkMentionsNone);
        checks.put("max_words_per_turn", Evals::checkMaxWordsPerTurn);
        return Collections.unmodifiableMap(checks);
    }

    public static List<String> grade(ObjectNode expected, Transcript transcript) {
        List<String> failures = new ArrayList<>();
        if (transcript.error() != null) {
            failures.add("call error: " + transcript.error());
        }
        List<String> unknown = new ArrayList<>();
        expected.fieldNames().forEachRemaining(name -> {
            if (!CHECKS.containsKey(name)) {
                unknown.add(name);
            }
        });
        unknown.stream().sorted().forEach(name -> failures.add("unknown check: " + name));
        CHECKS.forEach((name, check) -> {
            if (expected.has(name)) {
                failures.addAll(check.apply(expected.get(name), transcript));
            }
        });
        return failures;
    }

    public static List<String> checkToolsCalled(JsonNode value, Transcript transcript) {
        Set<String> called = transcript.events().stream()
                .filter(e -> e.get("type").asText().equals("tool_call"))
                .map(e -> e.get("name").asText())
                .collect(Collectors.toSet());
        return strings(value).stream()
                .filter(tool -> !called.contains(tool))
                .map(tool -> "expected tool call " + tool + ", but it was not called")
                .toList();
    }

    public static List<String> checkPickupTime(JsonNode value, Transcript transcript) {
        String pickupTime = value.asText();
        List<String> assistantTexts = assistantTexts(transcript);
        // The confirmed time is taken to be the first time in the last assistant message that mentions one.
        String confirmed = null;
        for (int i = assistantTexts.size() - 1; i >= 0 && confirmed == null; i--) {
            List<String> times = spokenTimes(assistantTexts.get(i));
            if (!times.isEmpty()) {
                confirmed = times.get(0);
            }
        }
        if (confirmed == null) {
            return List.of("expected pickup time " + pickupTime + ", but no time was given");
        }
        if (!confirmed.equals(pickupTime)) {
            return List.of("expected pickup time " + pickupTime + ", but the confirmed time was " + confirmed);
        }
        return List.of();
    }

    public static List<String> checkMentionsAny(JsonNode value, Transcript transcript) {
        List<String> phrases = strings(value);
        String text = allAssistantText(transcript);
        if (phrases.stream().anyMatch(p -> text.contains(p.toLowerCase(Locale.ROOT)))) {
            return List.of();
        }
        return List.of("expected a mention of one of " + pythonListRepr(phrases));
    }

    public static List<String> checkMentionsNone(JsonNode value, Transcript transcript) {
        String text = allAssistantText(transcript);
        return strings(value).stream()
                .filter(phrase -> text.contains(phrase.toLowerCase(Locale.ROOT)))
                .map(phrase -> "must not mention '" + phrase + "'")
                .toList();
    }

    public static List<String> checkMaxWordsPerTurn(JsonNode value, Transcript transcript) {
        int limit = value.asInt();
        int longest = assistantTexts(transcript).stream().mapToInt(Evals::wordCount).max().orElse(0);
        return longest > limit ? List.of("a turn had " + longest + " words (limit " + limit + ")") : List.of();
    }

    private static List<String> assistantTexts(Transcript transcript) {
        return transcript.events().stream()
                .filter(e -> e.get("type").asText().equals("assistant"))
                .map(e -> e.get("text").asText())
                .toList();
    }

    private static String allAssistantText(Transcript transcript) {
        return String.join("\n", assistantTexts(transcript)).toLowerCase(Locale.ROOT);
    }

    private static int wordCount(String text) {
        return (int) Arrays.stream(WHITESPACE.split(text)).filter(word -> !word.isEmpty()).count();
    }

    private static List<String> strings(JsonNode array) {
        List<String> values = new ArrayList<>();
        array.forEach(value -> values.add(value.asText()));
        return values;
    }

    private static String pythonListRepr(List<String> items) {
        return items.stream()
                .map(s -> s.contains("'") && !s.contains("\"") ? "\"" + s + "\"" : "'" + s + "'")
                .collect(Collectors.joining(", ", "[", "]"));
    }

    public record CaseResult(
            String id,
            String category,
            String description,
            boolean passed,
            List<String> failures,
            String error,
            List<ObjectNode> transcript) {

        public ObjectNode toJson() {
            ObjectNode json = Json.object()
                    .put("id", id)
                    .put("category", category)
                    .put("description", description)
                    .put("passed", passed);
            failures.forEach(json.putArray("failures")::add);
            json.put("error", error);
            json.putArray("transcript").addAll(transcript);
            return json;
        }
    }

    public record Tally(int passed, int total) {}

    public record EvalSummary(
            int passed, int total, Path resultsPath, Map<String, Tally> byCategory, List<CaseResult> caseResults) {}

    private static CaseResult runCase(ModelClient client, ObjectNode testCase) {
        Transcript transcript;
        try {
            List<String> callerTurns = new ArrayList<>();
            testCase.get("caller_turns").forEach(turn -> callerTurns.add(turn.asText()));
            transcript = Agent.runCall(
                    client,
                    testCase.get("location").asText(),
                    ZonedDateTime.parse(testCase.get("now").asText()),
                    callerTurns);
        } catch (Exception e) { // one broken case must not abort the whole run
            transcript = new Transcript(new ArrayList<>(), formatError(e));
        }
        List<String> failures = grade((ObjectNode) testCase.get("expected"), transcript);
        return new CaseResult(
                testCase.get("id").asText(),
                testCase.get("category").asText(),
                testCase.path("description").asText(""),
                failures.isEmpty(),
                failures,
                transcript.error(),
                transcript.events());
    }

    private static String formatError(Exception e) {
        StringBuilder text = new StringBuilder();
        StackTraceElement[] frames = e.getStackTrace();
        for (int i = 0; i < Math.min(3, frames.length); i++) {
            text.append("    at ").append(frames[i]).append('\n');
        }
        return text.append(e).toString();
    }

    public static EvalSummary runEval(ModelClient client, List<ObjectNode> cases, Path resultsDir, int concurrency) {
        return runEval(client, cases, resultsDir, concurrency, null);
    }

    public static EvalSummary runEval(
            ModelClient client, List<ObjectNode> cases, Path resultsDir, int concurrency, ObjectNode runInfo) {
        String started = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss-SSSSSS"));
        ExecutorService pool = Executors.newFixedThreadPool(concurrency);
        List<CaseResult> results;
        try {
            List<CompletableFuture<CaseResult>> futures = cases.stream()
                    .map(c -> CompletableFuture.supplyAsync(() -> runCase(client, c), pool))
                    .toList();
            results = futures.stream().map(CompletableFuture::join).toList();
        } finally {
            pool.shutdown();
        }

        Map<String, int[]> counts = new LinkedHashMap<>();
        for (CaseResult r : results) {
            int[] tally = counts.computeIfAbsent(r.category(), k -> new int[2]);
            tally[0] += r.passed() ? 1 : 0;
            tally[1] += 1;
        }
        Map<String, Tally> byCategory = new LinkedHashMap<>();
        counts.forEach((category, tally) -> byCategory.put(category, new Tally(tally[0], tally[1])));

        Path resultsPath = resultsDir.resolve(started + ".json");
        ObjectNode written = Json.object();
        written.set("run", runInfo == null ? Json.object() : runInfo);
        ArrayNode writtenCases = written.putArray("cases");
        results.forEach(r -> writtenCases.add(r.toJson()));
        try {
            Files.createDirectories(resultsDir);
            Files.writeString(resultsPath, Json.dumpsIndented(written));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }

        return new EvalSummary(
                (int) results.stream().filter(CaseResult::passed).count(),
                results.size(),
                resultsPath,
                byCategory,
                results);
    }
}
