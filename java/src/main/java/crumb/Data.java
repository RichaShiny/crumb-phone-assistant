// Loads the data shared by every language's starter from ../shared.
package crumb;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.List;

public final class Data {
    public static final Path SHARED_DIR = Paths.get("..", "shared").toAbsolutePath().normalize();

    private static ObjectNode locations;
    private static ObjectNode slotCapacity;
    private static ArrayNode toolSpecs;

    private Data() {}

    public static synchronized ObjectNode loadLocations() {
        if (locations == null) {
            locations = (ObjectNode) Json.parse(read(SHARED_DIR.resolve("locations.json")));
        }
        return locations;
    }

    public static synchronized ObjectNode loadSlotCapacity() {
        if (slotCapacity == null) {
            slotCapacity = (ObjectNode) Json.parse(read(SHARED_DIR.resolve("slot_capacity.json")));
        }
        return slotCapacity;
    }

    public static synchronized ArrayNode loadToolSpecs() {
        if (toolSpecs == null) {
            toolSpecs = (ArrayNode) Json.parse(read(SHARED_DIR.resolve("tools.json")));
        }
        return toolSpecs;
    }

    public static String loadSystemPromptTemplate() {
        return read(SHARED_DIR.resolve("system_prompt.md"));
    }

    public static List<ObjectNode> loadCases() {
        return read(SHARED_DIR.resolve("evals").resolve("cases.jsonl")).lines()
                .filter(line -> !line.isBlank())
                .map(line -> (ObjectNode) Json.parse(line))
                .toList();
    }

    private static String read(Path path) {
        try {
            return Files.readString(path);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
