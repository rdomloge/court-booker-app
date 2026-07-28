package domloge.courtbooker;

import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

public class RunLogTest {

    @Test
    void complete_runAlreadyFailed_preservesFailedStatus() {
        RunLog log = new RunLog();
        log.fail("booking failed");

        log.complete();

        assertEquals(RunLog.Status.FAILED, log.getStatus());
    }

    @Test
    void complete_runStillRunning_marksCompleted() {
        RunLog log = new RunLog();

        log.complete();

        assertEquals(RunLog.Status.COMPLETED, log.getStatus());
    }

    @Test
    void fail_sameReasonCalledTwice_recordsReasonOnce() {
        RunLog log = new RunLog();

        log.fail("timeout waiting for opening");
        log.fail("timeout waiting for opening");

        String text = log.toString();
        int occurrences = text.split("timeout waiting for opening", -1).length - 1;
        assertEquals(1, occurrences);
        assertEquals(RunLog.Status.FAILED, log.getStatus());
    }

    @Test
    void fail_secondDistinctReason_keepsBothAndStaysFailed() {
        RunLog log = new RunLog();

        log.fail("first failure");
        log.fail("second failure");

        assertTrue(log.toString().contains("first failure"));
        assertTrue(log.toString().contains("second failure"));
        assertEquals(RunLog.Status.FAILED, log.getStatus());
    }

    @Test
    void append_writerAndReaderConcurrent_doesNotCorruptLog() throws Exception {
        RunLog log = new RunLog();
        int lineCount = 2000;
        AtomicBoolean writing = new AtomicBoolean(true);
        AtomicReference<Throwable> readerFailure = new AtomicReference<>();

        Thread reader = new Thread(() -> {
            try {
                while (writing.get()) {
                    log.getLines();
                    log.getLinesSince(10);
                    log.toString();
                    log.getStatus();
                }
            } catch (Throwable t) {
                readerFailure.set(t);
            }
        });
        reader.start();

        for (int i = 0; i < lineCount; i++) {
            log.append("line-" + i + "\n");
        }
        writing.set(false);
        reader.join(5000);

        assertNull(readerFailure.get(), "concurrent reads must never throw");
        assertEquals(lineCount, log.getLines().size());
        assertEquals("line-0", log.getLines().get(0));
        assertEquals("line-" + (lineCount - 1), log.getLines().get(lineCount - 1));
    }
}
