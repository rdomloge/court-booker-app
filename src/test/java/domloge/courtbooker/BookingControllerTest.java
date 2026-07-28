package domloge.courtbooker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class BookingControllerTest {

    private static final String STRATEGY_NAME = "Test Strategy";

    private BetterApiClient client;
    private BookingFlow flow;
    private WebhookNotifier notifier;
    private BookingController controller;

    @BeforeEach
    void setUp() throws Exception {
        client = mock(BetterApiClient.class);
        flow = mock(BookingFlow.class);
        notifier = mock(WebhookNotifier.class);
        BookingStrategy strategy = mock(BookingStrategy.class);
        when(strategy.getName()).thenReturn(STRATEGY_NAME);

        controller = new BookingController(client, flow, List.of(strategy), notifier);
        ReflectionTestUtils.setField(controller, "username", "user@example.com");
        ReflectionTestUtils.setField(controller, "password", "not-a-real-password");
        ReflectionTestUtils.setField(controller, "confirmBooking", false);

        when(client.login(any(), any())).thenReturn(new BetterApiClient.LoginResponse(
            "success",
            new BetterApiClient.User("John", "Doe", "user@example.com", "REF", 1L, "uuid"),
            "token"));
    }

    @Test
    void executeRunSync_bookingFlowThrows_marksRunFailed() throws Exception {
        when(flow.execute(any(), anyBoolean(), any(), any()))
            .thenThrow(new BookingUnavailableException("opening retry window expired"));

        RunLog log = controller.executeRunSync(STRATEGY_NAME);

        assertEquals(RunLog.Status.FAILED, log.getStatus());
        assertTrue(log.toString().contains("opening retry window expired"));
        verify(notifier, times(1)).notify(eq(STRATEGY_NAME), same(log));
    }

    @Test
    void executeRunSync_bookingFlowSucceeds_marksRunCompleted() throws Exception {
        when(flow.execute(any(), anyBoolean(), any(), any()))
            .thenReturn(List.of(new BookingResult("19:00", "Court 2", null)));

        RunLog log = controller.executeRunSync(STRATEGY_NAME);

        assertEquals(RunLog.Status.COMPLETED, log.getStatus());
        verify(notifier, times(1)).notify(eq(STRATEGY_NAME), same(log));
    }

    @Test
    void executeRunSync_concurrentRunActive_rejectsSecondRun() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        when(flow.execute(any(), anyBoolean(), any(), any())).thenAnswer(invocation -> {
            firstStarted.countDown();
            releaseFirst.await(5, TimeUnit.SECONDS);
            return List.of(new BookingResult("19:00", "Court 2", null));
        });

        Thread first = new Thread(() -> controller.executeRunSync(STRATEGY_NAME));
        first.start();
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

        RunLog second = controller.executeRunSync(STRATEGY_NAME);

        assertEquals(RunLog.Status.FAILED, second.getStatus());
        assertTrue(second.toString().contains("Another booking run is already active"));

        releaseFirst.countDown();
        first.join(5000);
        verify(flow, times(1)).execute(any(), anyBoolean(), any(), any());
    }

    @Test
    void executeRun_secondManualRunSubmittedWhileFirstActive_rejectsBeforeExecutorQueue() throws Exception {
        CountDownLatch firstStarted = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);
        when(flow.execute(any(), anyBoolean(), any(), any())).thenAnswer(invocation -> {
            firstStarted.countDown();
            releaseFirst.await(5, TimeUnit.SECONDS);
            return List.of(new BookingResult("19:00", "Court 2", null));
        });

        controller.executeRun(STRATEGY_NAME);
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS));

        controller.executeRun(STRATEGY_NAME);

        // The rejection is decided on the calling thread: the failed webhook fires before
        // the first (still-blocked) run finishes, proving the second never queued.
        ArgumentCaptor<RunLog> rejected = ArgumentCaptor.forClass(RunLog.class);
        verify(notifier, times(1)).notify(eq(STRATEGY_NAME), rejected.capture());
        assertEquals(RunLog.Status.FAILED, rejected.getValue().getStatus());
        assertTrue(rejected.getValue().toString().contains("Another booking run is already active"));

        releaseFirst.countDown();
        verify(notifier, timeout(5000).times(2)).notify(eq(STRATEGY_NAME), any());
        verify(flow, times(1)).execute(any(), anyBoolean(), any(), any());
    }

    @Test
    void executeRunSync_success_logsInBeforeBookingFlow() throws Exception {
        when(flow.execute(any(), anyBoolean(), any(), any()))
            .thenReturn(List.of(new BookingResult("19:00", "Court 2", null)));

        controller.executeRunSync(STRATEGY_NAME);

        InOrder inOrder = inOrder(client, flow);
        inOrder.verify(client).login(any(), any());
        inOrder.verify(flow).execute(any(), anyBoolean(), any(), any());
    }

    @Test
    void executeRunSync_failure_releasesPermitForNextRun() throws Exception {
        when(flow.execute(any(), anyBoolean(), any(), any()))
            .thenThrow(new BookingUnavailableException("no slots"))
            .thenReturn(List.of(new BookingResult("19:00", "Court 2", null)));

        RunLog failed = controller.executeRunSync(STRATEGY_NAME);
        RunLog next = controller.executeRunSync(STRATEGY_NAME);

        assertEquals(RunLog.Status.FAILED, failed.getStatus());
        assertEquals(RunLog.Status.COMPLETED, next.getStatus(),
            "a failed run must release the permit for the next run");
    }

    @Test
    void executeRun_executorRejectsSubmission_releasesPermitBeforeNotification() throws Exception {
        ExecutorService executor = (ExecutorService) ReflectionTestUtils.getField(controller, "runExecutor");
        executor.shutdown();
        Semaphore permit = (Semaphore) ReflectionTestUtils.getField(controller, "bookingPermit");
        AtomicInteger permitsAtNotify = new AtomicInteger(-1);
        doAnswer(invocation -> {
            permitsAtNotify.set(permit.availablePermits());
            return null;
        }).when(notifier).notify(eq(STRATEGY_NAME), any());

        controller.executeRun(STRATEGY_NAME);

        ArgumentCaptor<RunLog> captor = ArgumentCaptor.forClass(RunLog.class);
        verify(notifier, times(1)).notify(eq(STRATEGY_NAME), captor.capture());
        assertEquals(RunLog.Status.FAILED, captor.getValue().getStatus());
        assertEquals(1, permitsAtNotify.get(), "permit must be released before webhook notification");
        verify(flow, never()).execute(any(), anyBoolean(), any(), any());
    }

    @Test
    void executeRunSync_successfulResultLog_doesNotContainCartResponseOrItemHash() throws Exception {
        BetterApiClient.CartResponse cartResponse =
            new BetterApiClient.CartResponse(null, "SECRET_CART_PAYLOAD_MARKER", null);
        when(flow.execute(any(), anyBoolean(), any(), any()))
            .thenReturn(List.of(new BookingResult("19:00", "Court 2", cartResponse)));

        RunLog log = controller.executeRunSync(STRATEGY_NAME);

        assertEquals(RunLog.Status.COMPLETED, log.getStatus());
        String text = log.toString();
        assertTrue(text.contains("19:00"));
        assertTrue(text.contains("Court 2"));
        assertFalse(text.contains("SECRET_CART_PAYLOAD_MARKER"), "cart response must not be rendered");
        assertFalse(text.toLowerCase().contains("itemhash"), "item hash must not be rendered");
    }
}
