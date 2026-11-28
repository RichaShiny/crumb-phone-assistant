// Command line entry point: ./gradlew run --args="eval [options]"
package crumb;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

public final class Main {
    public static final Path RESULTS_DIR = Paths.get("results").toAbsolutePath();
    public static final String DEFAULT_MODEL = "claude-haiku-5-5";

    private static final String USAGE =
            "usage: crumb eval [--provider {anthropic,mock}] [--case CASE] [--concurrency CONCURRENCY]";

    private record EvalArgs(String provider, List<String> cases, int concurrency) {}

    private Main() {}

    public static void main(String[] argv) {
        System.exit(run(argv));
    }

    private static int run(String[] argv) {
        EvalArgs args = parseArgs(argv);

        String model;
        ModelClient client;
        if (args.provider().equals("anthropic")) {
            String apiKey = System.getenv("ANTHROPIC_API_KEY");
            if (apiKey == null || apiKey.isEmpty()) {
                System.err.println("ANTHROPIC_API_KEY is not set");
                return 2;
            }
            model = System.getenv().getOrDefault("CRUMB_MODEL", DEFAULT_MODEL);
            client = new AnthropicClient(apiKey, model);
        } else {
            model = "vendor-b-mock";
            client = new MockClient();
        }

        List<ObjectNode> cases = Data.loadCases();
        if (!args.cases().isEmpty()) {
            Set<String> wanted = Set.copyOf(args.cases());
            Set<String> unknown = new TreeSet<>(wanted);
            cases.forEach(c -> unknown.remove(c.get("id").asText()));
            if (!unknown.isEmpty()) {
                System.err.println("Unknown case id(s): " + String.join(", ", unknown));
                return 2;
            }
            cases = cases.stream().filter(c -> wanted.contains(c.get("id").asText())).toList();
        }

        ObjectNode runInfo = Json.object().put("provider", args.provider()).put("model", model);
        Evals.EvalSummary summary = Evals.runEval(client, cases, RESULTS_DIR, args.concurrency(), runInfo);

        for (Evals.CaseResult r : summary.caseResults()) {
            System.out.println(String.format("%s  %-14s %s", r.passed() ? "PASS" : "FAIL", r.id(), r.description()));
            for (String failure : r.failures()) {
                String shown = failure.startsWith("call error")
                        ? failure.strip().lines().reduce((first, second) -> second).orElse("")
                        : failure;
                System.out.println("        - " + shown);
            }
        }
        System.out.println();
        for (Map.Entry<String, Evals.Tally> entry : new TreeMap<>(summary.byCategory()).entrySet()) {
            System.out.println(String.format(
                    "%-14s %d/%d", entry.getKey(), entry.getValue().passed(), entry.getValue().total()));
        }
        BigDecimal percent = new BigDecimal(100.0 * summary.passed() / Math.max(summary.total(), 1))
                .setScale(0, RoundingMode.HALF_EVEN);
        System.out.println("\nTOTAL " + summary.passed() + "/" + summary.total() + "  (" + percent + "%)");
        System.out.println("Full transcripts: " + summary.resultsPath());
        return 0;
    }

    private static EvalArgs parseArgs(String[] argv) {
        if (argv.length > 0 && (argv[0].equals("-h") || argv[0].equals("--help"))) {
            System.out.println(USAGE);
            System.exit(0);
        }
        if (argv.length == 0 || !argv[0].equals("eval")) {
            usageError("the following arguments are required: command (choose from 'eval')");
        }

        List<String> rest = new ArrayList<>();
        for (int i = 1; i < argv.length; i++) {
            String arg = argv[i];
            if (arg.startsWith("--") && arg.contains("=")) {
                rest.addAll(List.of(arg.split("=", 2)));
            } else {
                rest.add(arg);
            }
        }

        String provider = "anthropic";
        List<String> cases = new ArrayList<>();
        int concurrency = Evals.DEFAULT_CONCURRENCY;
        for (int i = 0; i < rest.size(); i++) {
            String flag = rest.get(i);
            switch (flag) {
                case "-h", "--help" -> {
                    System.out.println(USAGE);
                    System.exit(0);
                }
                case "--provider" -> {
                    provider = value(rest, ++i, flag);
                    if (!provider.equals("anthropic") && !provider.equals("mock")) {
                        usageError("argument --provider: invalid choice: '" + provider + "' (choose from 'anthropic', 'mock')");
                    }
                }
                case "--case" -> cases.add(value(rest, ++i, flag));
                case "--concurrency" -> {
                    String text = value(rest, ++i, flag);
                    try {
                        concurrency = Integer.parseInt(text);
                    } catch (NumberFormatException e) {
                        usageError("argument --concurrency: invalid int value: '" + text + "'");
                    }
                }
                default -> usageError("unrecognized arguments: " + flag);
            }
        }
        return new EvalArgs(provider, cases, concurrency);
    }

    private static String value(List<String> rest, int index, String flag) {
        if (index >= rest.size()) {
            usageError("argument " + flag + ": expected one argument");
        }
        return rest.get(index);
    }

    private static void usageError(String message) {
        System.err.println(USAGE);
        System.err.println("crumb: error: " + message);
        System.exit(2);
    }
}
