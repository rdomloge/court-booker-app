package domloge.courtbooker;

import java.util.ArrayList;
import java.util.List;

/**
 * Logging utility for recording booking run progress.
 *
 * <p>Booking threads write while SSE threads read, so all status and buffer access is
 * synchronized on this instance. Each read method derives its result from one snapshot.
 * Status transitions are one-way for failures: once FAILED, a run can never be marked
 * COMPLETED.</p>
 */
public class RunLog {

    public enum Status {
        RUNNING, COMPLETED, FAILED
    }

    private final StringBuilder log = new StringBuilder();
    private final List<String> failReasons = new ArrayList<>();
    private Status status = Status.RUNNING;

    public synchronized void append(String message) {
        log.append(message);
    }

    public synchronized void appendf(String format, Object... args) {
        log.append(String.format(format, args));
    }

    /** Marks the run completed only while it is still running; never overwrites FAILED. */
    public synchronized void complete() {
        if (status == Status.RUNNING) {
            status = Status.COMPLETED;
        }
    }

    /**
     * Records a failure. A repeated identical reason is recorded once; a second distinct
     * failure appends its reason without erasing the first. Status stays FAILED.
     */
    public synchronized void fail(String reason) {
        if (!failReasons.contains(reason)) {
            failReasons.add(reason);
            log.append("\nError: ").append(reason);
        }
        this.status = Status.FAILED;
    }

    public synchronized Status getStatus() {
        return status;
    }

    public synchronized List<String> getLines() {
        List<String> lines = new ArrayList<>();
        for (String line : log.toString().split("\n")) {
            lines.add(line);
        }
        return lines;
    }

    public synchronized List<String> getLinesSince(int cursor) {
        List<String> lines = getLines();
        if (cursor >= lines.size()) {
            return List.of();
        }
        return lines.subList(cursor, lines.size());
    }

    @Override
    public synchronized String toString() {
        return log.toString();
    }
}
