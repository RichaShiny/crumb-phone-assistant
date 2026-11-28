package crumb;

import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.ArrayList;
import java.util.List;

public final class Transcript {
    private final List<ObjectNode> events;
    private String error;

    public Transcript() {
        this(new ArrayList<>(), null);
    }

    public Transcript(List<ObjectNode> events, String error) {
        this.events = events;
        this.error = error;
    }

    public List<ObjectNode> events() {
        return events;
    }

    public String error() {
        return error;
    }

    public void setError(String error) {
        this.error = error;
    }
}
