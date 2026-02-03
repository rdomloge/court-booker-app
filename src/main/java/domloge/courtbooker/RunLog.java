package domloge.courtbooker;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

public class RunLog {

    public enum Status { RUNNING, COMPLETED, FAILED }

    private final List<String> lines = Collections.synchronizedList(new ArrayList<>());
    private volatile Status status = Status.RUNNING;

    public void append(String line) {
        lines.add(line);
    }

    public void appendf(String fmt, Object... args) {
        lines.add(String.format(fmt, args));
    }

    public void complete() {
        status = Status.COMPLETED;
    }

    public void fail(String message) {
        lines.add("ERROR: " + message);
        status = Status.FAILED;
    }

    public Status getStatus() {
        return status;
    }

    public List<String> getLines() {
        return List.copyOf(lines);
    }

    public List<String> getLinesSince(int offset) {
        synchronized (lines) {
            if (offset >= lines.size()) {
                return List.of();
            }
            return List.copyOf(lines.subList(offset, lines.size()));
        }
    }

    public int size() {
        return lines.size();
    }
}
