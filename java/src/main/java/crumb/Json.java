// JSON parsing and serialization, formatted the way Python's json.dumps formats it.
package crumb;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.util.DefaultIndenter;
import com.fasterxml.jackson.core.util.DefaultPrettyPrinter;
import com.fasterxml.jackson.core.util.Separators;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.ObjectWriter;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.io.UncheckedIOException;

public final class Json {
    public static final ObjectMapper MAPPER = new ObjectMapper();

    private static final ObjectWriter COMPACT =
            MAPPER.writer(printer(new DefaultPrettyPrinter.NopIndenter(), Separators.Spacing.AFTER));
    private static final ObjectWriter INDENTED =
            MAPPER.writer(printer(new DefaultIndenter("  ", "\n"), Separators.Spacing.NONE));

    private Json() {}

    public static JsonNode parse(String text) {
        try {
            return MAPPER.readTree(text);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    public static ObjectNode object() {
        return MAPPER.createObjectNode();
    }

    /** Single-line JSON, like json.dumps(value). */
    public static String dumps(Object value) {
        return write(COMPACT, value);
    }

    /** Multi-line JSON, like json.dumps(value, indent=2). */
    public static String dumpsIndented(Object value) {
        return write(INDENTED, value);
    }

    private static String write(ObjectWriter writer, Object value) {
        try {
            return writer.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static DefaultPrettyPrinter printer(DefaultPrettyPrinter.Indenter indenter, Separators.Spacing itemSpacing) {
        Separators separators = Separators.createDefaultInstance()
                .withObjectFieldValueSpacing(Separators.Spacing.AFTER)
                .withObjectEntrySpacing(itemSpacing)
                .withArrayValueSpacing(itemSpacing)
                .withObjectEmptySeparator("")
                .withArrayEmptySeparator("");
        DefaultPrettyPrinter printer = new DefaultPrettyPrinter(separators);
        printer.indentObjectsWith(indenter);
        printer.indentArraysWith(indenter);
        return printer;
    }
}
