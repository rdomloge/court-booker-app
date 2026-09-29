package domloge.courtbooker;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.io.IOException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

public class BookingFlowTest {

    private static final Duration POLL_INTERVAL = Duration.ofMillis(500);
    private static final Duration RETRY_WINDOW = Duration.ofMinutes(2);
    private static final LocalDate TARGET_DATE = LocalDate.of(2026, 8, 4);

    private BetterApiClient client;
    private RunLog log;
    private AtomicLong clock;
    private List<Duration> sleeps;

    @BeforeEach
    void setUp() {
        client = mock(BetterApiClient.class);
        log = new RunLog();
        clock = new AtomicLong(0);
        sleeps = new ArrayList<>();
    }

    private BookingFlow newFlow() {
        return newFlow(POLL_INTERVAL, RETRY_WINDOW);
    }

    private BookingFlow newFlow(Duration pollInterval, Duration retryWindow) {
        return new BookingFlow("venue", "activity", pollInterval, retryWindow,
            clock::get,
            duration -> {
                sleeps.add(duration);
                clock.addAndGet(duration.toNanos());
            });
    }

    private static class TestStrategy implements BookingStrategy {
        private final List<String> times;

        TestStrategy(String... times) {
            this.times = List.of(times);
        }

        @Override
        public String getName() {
            return "Test Strategy";
        }

        @Override
        public LocalDate targetDate() {
            return TARGET_DATE;
        }

        @Override
        public List<BetterApiClient.TimeSlot> selectCandidateSlots(Map<String, BetterApiClient.TimeSlot> slotsByTime) {
            List<BetterApiClient.TimeSlot> candidates = new ArrayList<>();
            for (String time : times) {
                BetterApiClient.TimeSlot slot = BookingStrategy.getBookableSlot(slotsByTime, time);
                if (slot != null) {
                    candidates.add(slot);
                }
            }
            return candidates;
        }
    }

    // ---------- fixtures ----------

    private static BetterApiClient.TimeSlot slot(String start, String end, boolean bookable) {
        return new BetterApiClient.TimeSlot(
            new BetterApiClient.TimeFormat(null, start),
            new BetterApiClient.TimeFormat(null, end),
            "40min", null, "ck-" + start, 0L, null,
            bookable ? new BetterApiClient.ActionToShow("BOOK", null) : null,
            "badminton", "2026-08-04", "venue", "Multiple",
            bookable ? 4 : 0, "Badminton", false);
    }

    private static BetterApiClient.AvailabilityResponse availability(BetterApiClient.TimeSlot... slots) {
        return new BetterApiClient.AvailabilityResponse(List.of(slots));
    }

    private static BetterApiClient.CourtSlot court(String id, String name) {
        return court(id, name, "loc-" + id, true,
            new BetterApiClient.SlotDate("2026-08-04", null, null, null, null, null, null, "Europe/London"));
    }

    private static BetterApiClient.CourtSlot court(String id, String name, String locationId, boolean bookable,
                                                   BetterApiClient.SlotDate date) {
        return new BetterApiClient.CourtSlot(
            id, "Badminton", "badminton", "40min",
            new BetterApiClient.Location(locationId, name, "resource", "slug", 1L, "venue"),
            name,
            new BetterApiClient.SlotPrice(true, false, "£0.00", 0),
            new BetterApiClient.TimeFormat(null, "19:00"),
            new BetterApiClient.TimeFormat(null, "19:40"),
            null, "Venue", 993, "purchasableOccurrence", "ck-19:00", 0,
            bookable ? 1 : 0, 1,
            bookable ? new BetterApiClient.ActionToShow("BOOK", null) : null,
            null, "Daily Racquets", null, date,
            List.of(), null, null, false, false, List.of(), List.of(), false);
    }

    private static BetterApiClient.SlotsResponse slots(BetterApiClient.CourtSlot... courts) {
        return new BetterApiClient.SlotsResponse(List.of(courts));
    }

    private static BetterApiClient.CartDetailsResponse emptyCart() {
        return new BetterApiClient.CartDetailsResponse(
            new BetterApiClient.CartDetails(1L, "activity-booking", 0, "£0.00", 0, List.of(), null));
    }

    private static BetterApiClient.CartDetailsResponse cartWithOneItem() {
        return new BetterApiClient.CartDetailsResponse(
            new BetterApiClient.CartDetails(1L, "activity-booking", 0, "£0.00", 1,
                List.of(new BetterApiClient.CartItem(1L, "Badminton", null, null)), "hash"));
    }

    private static BetterApiClient.CartDetailsResponse cartWithMissingCount() {
        return new BetterApiClient.CartDetailsResponse(
            new BetterApiClient.CartDetails(1L, "activity-booking", 0, "£0.00", null, List.of(), null));
    }

    /** A cart holding exactly the court produced by {@code court("c2", "Court 2")}. */
    private static BetterApiClient.CartDetailsResponse cartHolding(String locationId) {
        return new BetterApiClient.CartDetailsResponse(
            new BetterApiClient.CartDetails(1L, "activity-booking", 0, "£0.00", 1,
                List.of(new BetterApiClient.CartItem(1L, "Badminton",
                    new BetterApiClient.CartItemPrice("Daily Racquets", false, "£0.00", 0),
                    new BetterApiClient.CartableResource(
                        new BetterApiClient.Location(locationId, "Court 2", "resource", "slug", 1L, "venue"),
                        new BetterApiClient.SlotDate("2026-08-04", null, null, null, null, null, null, null),
                        new BetterApiClient.TimeFormat(null, "19:00"),
                        new BetterApiClient.TimeFormat(null, "19:40")))),
                "hash"));
    }

    private static BetterApiClient.CartResponse cartSuccess() {
        return new BetterApiClient.CartResponse(null, Map.of("id", 1), null);
    }

    private static BetterApiClient.CheckoutResponse checkoutResponse() {
        return new BetterApiClient.CheckoutResponse(1234L, List.of());
    }

    private static BetterApiException apiException(String operation, int status) {
        return new BetterApiException(operation, status, "{}");
    }

    // ---------- availability polling ----------

    @Test
    void execute_availabilityChangesFrom422ToBookable_retriesAndBooks() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenThrow(apiException("availability", 422))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        assertEquals("Court 2", results.get(0).courtName());
        assertEquals(1, sleeps.size(), "one poll sleep after the 422");
        verify(client, times(2)).getAvailability(any(), any(), any());
        verify(client, times(1)).addToCart(any());
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_emptyAvailabilityThenBookable_retriesAndBooks() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", false)))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(2)).getAvailability(any(), any(), any());
    }

    @Test
    void execute_nonRetryableAvailabilityError_propagatesImmediately() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any())).thenThrow(apiException("availability", 403));

        BetterApiException exception = assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        assertTrue(exception.hasStatus(403));
        assertTrue(sleeps.isEmpty(), "no polling sleep before a fatal error propagates");
        verify(client, times(1)).getAvailability(any(), any(), any());
    }

    @Test
    void execute_retryDeadlineExpires_throwsBookingUnavailableException() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any())).thenThrow(apiException("availability", 422));

        BookingUnavailableException exception = assertThrows(BookingUnavailableException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        assertTrue(exception.getMessage().contains(TARGET_DATE.toString()));
        assertTrue(exception.getMessage().contains("attempt"));
        long totalSleptNanos = sleeps.stream().mapToLong(Duration::toNanos).sum();
        assertEquals(RETRY_WINDOW.toNanos(), totalSleptNanos, "polling fills exactly the retry window");
        verify(client, never()).addToCart(any());
    }

    @Test
    void execute_slotsLookupTimesOutThenSucceeds_refreshesAvailabilityAndBooks() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        assertEquals("Court 2", results.get(0).courtName());
        verify(client, times(2)).getAvailability(any(), any(), any());
        verify(client, times(2)).getSlots(any(), any(), any(), eq("19:00"), any(), any());
        assertTrue(log.toString().contains("got no response (HttpTimeoutException)"));
    }

    @Test
    void execute_slotsLookupTimesOutUntilDeadline_throwsBookingUnavailableException() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"));

        assertThrows(BookingUnavailableException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, never()).addToCart(any());
    }

    @Test
    void execute_dryRunSlotsLookupTimesOutThenSucceeds_refreshesAvailabilityAndSelects() throws Exception {
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"))
            .thenReturn(slots(court("c2", "Court 2")));

        List<BookingResult> results = newFlow().execute(client, false, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(2)).getAvailability(any(), any(), any());
    }

    // ---------- conflict fallback and reconciliation ----------

    @Test
    void execute_firstCourtConflictCartStillEmpty_reconcilesThenTriesNextCourt() throws Exception {
        BetterApiClient.CourtSlot court2 = court("c2", "Court 2");
        BetterApiClient.CourtSlot court3 = court("c3", "Court 3");
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court2, court3));
        when(client.addToCart(argThat(c -> c != null && "c2".equals(c.id()))))
            .thenThrow(new CourtUnavailableException(409, "court taken"));
        when(client.addToCart(argThat(c -> c != null && "c3".equals(c.id()))))
            .thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        assertEquals("Court 3", results.get(0).courtName());
        assertTrue(sleeps.isEmpty(), "fallback to the next court must not sleep");

        InOrder inOrder = inOrder(client);
        inOrder.verify(client).addToCart(argThat(c -> c != null && "c2".equals(c.id())));
        inOrder.verify(client).getCart();
        inOrder.verify(client).addToCart(argThat(c -> c != null && "c3".equals(c.id())));
    }

    @Test
    void execute_firstCourtConflictCartNonEmpty_abortsWithoutAnotherPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenReturn(cartWithOneItem());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2"), court("c3", "Court 3")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(409, "court taken"));

        assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, times(1)).addToCart(any());
        verify(client, never()).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_firstCourtConflictCartUnreadableUntilWindowExpires_pollsThenAbortsWithoutAnotherPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenThrow(new IOException("cart fetch failed"));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2"), court("c3", "Court 3")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(409, "court taken"));

        assertThrows(IOException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, times(1)).addToCart(any());
        // Reads are idempotent: the reconciliation GET is polled through the whole window
        // before the run gives up with the cart state unknown.
        verify(client, atLeast(10)).getCart();
        assertTrue(log.toString().contains("aborting to avoid a duplicate booking"));
    }

    @Test
    void execute_firstCourtConflictReconciliationFieldsMissing_abortsWithoutAnotherPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenReturn(cartWithMissingCount());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2"), court("c3", "Court 3")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(409, "court taken"));

        assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, times(1)).addToCart(any());
    }

    // ---------- time and cycle fallback ----------

    @Test
    void execute_allCourtsAtPreferredTimeLost_triesNextPreferredTime() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true), slot("19:40", "20:20", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.getSlots(any(), any(), any(), eq("19:40"), any(), any()))
            .thenReturn(slots(court("c3", "Court 3")));
        when(client.addToCart(argThat(c -> c != null && "c2".equals(c.id()))))
            .thenThrow(new CourtUnavailableException(410, "gone"));
        when(client.addToCart(argThat(c -> c != null && "c3".equals(c.id()))))
            .thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00", "19:40"));

        assertEquals(1, results.size());
        assertEquals("Court 3", results.get(0).courtName());
        verify(client).getSlots(any(), any(), any(), eq("19:40"), any(), any());
    }

    @Test
    void execute_allCandidatesLost_refreshesAvailabilityUntilDeadline() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(404, "taken"));

        assertThrows(BookingUnavailableException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, atLeast(2)).getAvailability(any(), any(), any());
        verify(client, times(1)).addToCart(any());
    }

    @Test
    void execute_sameLostOccurrenceAppearsAgain_doesNotRetryItsPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(409, "taken"));

        assertThrows(BookingUnavailableException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        // The same occurrence id reappears on every refresh but is never re-POSTed.
        verify(client, atLeast(3)).getSlots(any(), any(), any(), eq("19:00"), any(), any());
        verify(client, times(1)).addToCart(any());
    }

    // ---------- fatal cart-add failures ----------

    @Test
    void execute_genericCartHttp409_doesNotTryAnotherCourt() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2"), court("c3", "Court 3")));
        when(client.addToCart(any())).thenThrow(apiException("cart-add", 409));

        BetterApiException exception = assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        assertTrue(exception.hasStatus(409));
        verify(client, times(1)).addToCart(any());
        // No reconciliation cart GET either: a generic HTTP error never permits fallback.
        verify(client, times(1)).getCart();
    }

    @Test
    void execute_cartAddTimeoutCartStaysEmpty_resendsSameCourtUntilDeadline() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2"), court("c3", "Court 3")));
        when(client.addToCart(any())).thenAnswer(invocation -> {
            clock.addAndGet(Duration.ofSeconds(2).toNanos());
            throw new HttpTimeoutException("request timed out");
        });

        assertThrows(BookingUnavailableException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        ArgumentCaptor<BetterApiClient.CourtSlot> captor = ArgumentCaptor.forClass(BetterApiClient.CourtSlot.class);
        verify(client, atLeast(2)).addToCart(captor.capture());
        assertTrue(captor.getAllValues().stream().allMatch(c -> "c2".equals(c.id())),
            "an unanswered send is only ever retried for the same court, never a different one");
        verify(client, never()).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_cartAddTimeoutButCartHoldsCourt_checksOutWithoutSecondPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenReturn(cartHolding("loc-c2"));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenAnswer(invocation -> {
            clock.addAndGet(Duration.ofSeconds(2).toNanos());
            throw new HttpTimeoutException("request timed out");
        });
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        assertNotNull(results.get(0).cartResponse(), "a recovered cart-add is a real booking, not a dry run");
        verify(client, times(1)).addToCart(any());
        verify(client, times(1)).checkout(eq("Daily Racquets"), eq(0),
            argThat(c -> c != null && "c2".equals(c.id())), any());
    }

    @Test
    void execute_cartAddTimeoutThenEmptyCart_resendsAndBooks() throws Exception {
        AtomicInteger addCalls = new AtomicInteger();
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenAnswer(invocation -> {
            if (addCalls.incrementAndGet() == 1) {
                clock.addAndGet(Duration.ofSeconds(2).toNanos());
                throw new HttpTimeoutException("request timed out");
            }
            return cartSuccess();
        });
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(2)).addToCart(argThat(c -> c != null && "c2".equals(c.id())));
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_cartAddTimeoutAndCartFetchFailsTransiently_pollsCartThenResendsAndBooks() throws Exception {
        AtomicInteger addCalls = new AtomicInteger();
        when(client.getCart()).thenReturn(emptyCart())
            .thenThrow(new HttpTimeoutException("cart fetch timed out"))
            .thenThrow(new HttpTimeoutException("cart fetch timed out"))
            .thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenAnswer(invocation -> {
            if (addCalls.incrementAndGet() == 1) {
                clock.addAndGet(Duration.ofSeconds(2).toNanos());
                throw new HttpTimeoutException("request timed out");
            }
            return cartSuccess();
        });
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(4)).getCart();
        verify(client, times(2)).addToCart(argThat(c -> c != null && "c2".equals(c.id())));
        assertEquals(2, sleeps.size(), "one poll sleep after each failed cart verify");
    }

    @Test
    void execute_cartAddTimeoutAndCartUnreadableUntilWindowExpires_abortsWithoutSecondPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart())
            .thenThrow(new HttpTimeoutException("cart fetch timed out"));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenAnswer(invocation -> {
            clock.addAndGet(Duration.ofSeconds(2).toNanos());
            throw new HttpTimeoutException("request timed out");
        });

        assertThrows(IOException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, times(1)).addToCart(any());
        verify(client, atLeast(10)).getCart();
        verify(client, never()).checkout(any(), anyInt(), any(), any());
        assertTrue(log.toString().contains("aborting to avoid a duplicate booking"));
    }

    @Test
    void execute_cartAddTimeoutAndCartFetchRejected_abortsImmediatelyWithoutPolling() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenThrow(apiException("cart-get", 401));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenAnswer(invocation -> {
            clock.addAndGet(Duration.ofSeconds(2).toNanos());
            throw new HttpTimeoutException("request timed out");
        });

        BetterApiException exception = assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        assertTrue(exception.hasStatus(401));
        assertTrue(sleeps.isEmpty(), "a non-transient cart failure must not burn window time");
        verify(client, times(2)).getCart();
    }

    @Test
    void execute_conflictButCartAlreadyHoldsOurCourt_checksOut() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenReturn(cartHolding("loc-c2"));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(409, "already in cart"));
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(1)).addToCart(any());
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_checkoutTimeoutCartEmptied_completesRun() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"));

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
        assertTrue(log.toString().contains("checkout completed on the server"));
    }

    @Test
    void execute_checkoutTimeoutCartStillHeld_resendsCheckout() throws Exception {
        when(client.getCart()).thenReturn(emptyCart()).thenReturn(cartHolding("loc-c2"));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"))
            .thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(2)).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_checkoutTimeoutAndCartFetchFailsTransiently_pollsCartThenCompletesRun() throws Exception {
        when(client.getCart()).thenReturn(emptyCart())
            .thenThrow(new HttpTimeoutException("cart fetch timed out"))
            .thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"));

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
        verify(client, times(3)).getCart();
        assertTrue(log.toString().contains("checkout completed on the server"));
    }

    @Test
    void execute_checkoutTimeoutAndCartNeverReadable_abortsWhenReconcileWindowExpires() throws Exception {
        when(client.getCart()).thenReturn(emptyCart())
            .thenThrow(new HttpTimeoutException("cart fetch timed out"));
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any()))
            .thenThrow(new HttpTimeoutException("request timed out"));

        assertThrows(IOException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
        // Checkout ignores the opening deadline but its own reconcile window still bounds the loop.
        long totalSleptNanos = sleeps.stream().mapToLong(Duration::toNanos).sum();
        assertEquals(RETRY_WINDOW.toNanos(), totalSleptNanos,
            "cart polling fills exactly the checkout reconcile window, then aborts");
    }

    // ---------- checkout behavior ----------

    @Test
    void execute_cartAddSucceeds_checksOutExactlyOnce() throws Exception {
        BetterApiClient.CourtSlot court2 = court("c2", "Court 2");
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court2));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        InOrder inOrder = inOrder(client);
        inOrder.verify(client).addToCart(argThat(c -> c != null && "c2".equals(c.id())));
        inOrder.verify(client).checkout(eq("Daily Racquets"), eq(0),
            argThat(c -> c != null && "c2".equals(c.id())), any());
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
    }

    @Test
    void execute_checkoutFails_doesNotTryAnotherCourt() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2"), court("c3", "Court 3")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenThrow(apiException("checkout", 500));

        assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, times(1)).addToCart(any());
        verify(client, times(1)).checkout(any(), anyInt(), any(), any());
    }

    // ---------- dry-run behavior ----------

    @Test
    void execute_dryRun_selectsTopCandidateWithoutCartCalls() throws Exception {
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c5", "Court 5"), court("c2", "Court 2")));

        List<BookingResult> results = newFlow().execute(client, false, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        assertEquals("Court 2", results.get(0).courtName(), "dry-run picks the top-priority court");
        assertNull(results.get(0).cartResponse());
        assertTrue(log.toString().contains("DRY RUN"));
        verify(client, never()).getCart();
        verify(client, never()).addToCart(any());
        verify(client, never()).checkout(any(), anyInt(), any(), any());
    }

    // ---------- court ordering and filtering ----------

    @Test
    void execute_courtNamesIncludeCourt1AndCourt10_ordersCourt1BeforeUnknownCourt10() throws Exception {
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c10", "Sports Hall Court 10"), court("c1", "Sports Hall Court 1")));

        List<BookingResult> results = newFlow().execute(client, false, log, new TestStrategy("19:00"));

        assertEquals("Sports Hall Court 1", results.get(0).courtName());
    }

    @Test
    void execute_invalidCourtsExcludedAndOrderingIsCourt23451ThenStableUnknowns() throws Exception {
        BetterApiClient.SlotDate date = new BetterApiClient.SlotDate("2026-08-04", null, null, null, null, null, null, null);
        BetterApiClient.CourtSlot nullStatus = court("x1", "Court 6", "loc-x1", false, date);
        BetterApiClient.CourtSlot zeroSpaces = new BetterApiClient.CourtSlot(
            "x2", "Badminton", "badminton", "40min",
            new BetterApiClient.Location("loc-x2", "Court 7", "resource", "slug", 1L, "venue"),
            "Court 7", new BetterApiClient.SlotPrice(true, false, "£0.00", 0),
            new BetterApiClient.TimeFormat(null, "19:00"), new BetterApiClient.TimeFormat(null, "19:40"),
            null, "Venue", 993, "purchasableOccurrence", "ck", 0, 0, 1,
            new BetterApiClient.ActionToShow("BOOK", null), null, null, null, date,
            List.of(), null, null, false, false, List.of(), List.of(), false);
        BetterApiClient.CourtSlot nonBookStatus = new BetterApiClient.CourtSlot(
            "x3", "Badminton", "badminton", "40min",
            new BetterApiClient.Location("loc-x3", "Court 8", "resource", "slug", 1L, "venue"),
            "Court 8", new BetterApiClient.SlotPrice(true, false, "£0.00", 0),
            new BetterApiClient.TimeFormat(null, "19:00"), new BetterApiClient.TimeFormat(null, "19:40"),
            null, "Venue", 993, "purchasableOccurrence", "ck", 0, 1, 1,
            new BetterApiClient.ActionToShow("WAITLIST", null), null, null, null, date,
            List.of(), null, null, false, false, List.of(), List.of(), false);
        BetterApiClient.CourtSlot blankId = new BetterApiClient.CourtSlot(
            " ", "Badminton", "badminton", "40min",
            new BetterApiClient.Location("loc-x4", "Court 9", "resource", "slug", 1L, "venue"),
            "Court 9", new BetterApiClient.SlotPrice(true, false, "£0.00", 0),
            new BetterApiClient.TimeFormat(null, "19:00"), new BetterApiClient.TimeFormat(null, "19:40"),
            null, "Venue", 993, "purchasableOccurrence", "ck", 0, 1, 1,
            new BetterApiClient.ActionToShow("BOOK", null), null, null, null, date,
            List.of(), null, null, false, false, List.of(), List.of(), false);
        BetterApiClient.CourtSlot nullLocation = new BetterApiClient.CourtSlot(
            "x5", "Badminton", "badminton", "40min",
            null,
            "No location", new BetterApiClient.SlotPrice(true, false, "£0.00", 0),
            new BetterApiClient.TimeFormat(null, "19:00"), new BetterApiClient.TimeFormat(null, "19:40"),
            null, "Venue", 993, "purchasableOccurrence", "ck", 0, 1, 1,
            new BetterApiClient.ActionToShow("BOOK", null), null, null, null, date,
            List.of(), null, null, false, false, List.of(), List.of(), false);

        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)))
            .thenThrow(apiException("availability", 400));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(
                court("u1", "Main Hall B"),
                nullStatus,
                court("c5", "Court 5"),
                zeroSpaces,
                court("c4", "Court 4"),
                nonBookStatus,
                court("c3", "Court 3"),
                blankId,
                court("c2", "Court 2"),
                nullLocation,
                court("c1", "Court 1"),
                court("u2", "Main Hall A")));
        when(client.addToCart(any())).thenThrow(new CourtUnavailableException(409, "taken"));

        assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        ArgumentCaptor<BetterApiClient.CourtSlot> captor = ArgumentCaptor.forClass(BetterApiClient.CourtSlot.class);
        verify(client, times(7)).addToCart(captor.capture());
        List<String> attemptedNames = captor.getAllValues().stream()
            .map(c -> c.location().name())
            .collect(Collectors.toList());
        assertEquals(
            List.of("Court 2", "Court 3", "Court 4", "Court 5", "Court 1", "Main Hall B", "Main Hall A"),
            attemptedNames);
    }

    @Test
    void execute_firstDuplicateFullSecondDuplicateBookable_usesBookableDuplicate() throws Exception {
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", false), slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));

        List<BookingResult> results = newFlow().execute(client, false, log, new TestStrategy("19:00"));

        assertEquals(1, results.size());
        assertEquals("19:00", results.get(0).time());
        assertTrue(sleeps.isEmpty(), "the bookable duplicate must be seen on the first attempt");
    }

    // ---------- preflight and identity guards ----------

    @Test
    void execute_liveRunCartNotEmpty_abortsBeforeAvailability() throws Exception {
        when(client.getCart()).thenReturn(cartWithOneItem());

        BetterApiException exception = assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        assertTrue(exception.getMessage().contains("cart"));
        verify(client, never()).getAvailability(any(), any(), any());
    }

    @Test
    void execute_liveRunPreflightCartFieldsMissing_abortsBeforeAvailability() throws Exception {
        when(client.getCart()).thenReturn(cartWithMissingCount());

        assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, never()).getAvailability(any(), any(), any());
    }

    @Test
    void execute_liveCourtIdentityMissing_abortsBeforeCartPost() throws Exception {
        BetterApiClient.CourtSlot noDate = court("c2", "Court 2", "loc-c2", true, null);
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(noDate));

        assertThrows(BetterApiException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        verify(client, never()).addToCart(any());
    }

    @Test
    void execute_multipleCandidatesFirstAddSucceeds_stopsAfterOneCartPost() throws Exception {
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any()))
            .thenReturn(availability(slot("19:00", "19:40", true), slot("19:40", "20:20", true)));
        when(client.getSlots(any(), any(), any(), eq("19:00"), any(), any()))
            .thenReturn(slots(court("c2", "Court 2")));
        when(client.addToCart(any())).thenReturn(cartSuccess());
        when(client.checkout(any(), anyInt(), any(), any())).thenReturn(checkoutResponse());

        List<BookingResult> results = newFlow().execute(client, true, log, new TestStrategy("19:00", "19:40"));

        assertEquals(1, results.size());
        verify(client, times(1)).addToCart(any());
        verify(client, never()).getSlots(any(), any(), any(), eq("19:40"), any(), any());
    }

    // ---------- timing ----------

    @Test
    void execute_elapsedClockWraps_expiryStillWorks() throws Exception {
        clock.set(Long.MAX_VALUE - Duration.ofSeconds(30).toNanos());
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any())).thenThrow(apiException("availability", 422));

        assertThrows(BookingUnavailableException.class,
            () -> newFlow().execute(client, true, log, new TestStrategy("19:00")));

        long totalSleptNanos = sleeps.stream().mapToLong(Duration::toNanos).sum();
        assertEquals(RETRY_WINDOW.toNanos(), totalSleptNanos,
            "expiry must still trigger exactly at the window even when nanoTime wraps");
    }

    @Test
    void execute_sleepCappedByRemainingTime_andNoRequestStartedAfterExpiry() throws Exception {
        Duration unevenPoll = Duration.ofMillis(700);
        when(client.getCart()).thenReturn(emptyCart());
        when(client.getAvailability(any(), any(), any())).thenThrow(apiException("availability", 422));

        assertThrows(BookingUnavailableException.class,
            () -> newFlow(unevenPoll, RETRY_WINDOW).execute(client, true, log, new TestStrategy("19:00")));

        assertFalse(sleeps.isEmpty());
        for (Duration sleep : sleeps) {
            assertTrue(sleep.compareTo(unevenPoll) <= 0, "each sleep is capped at the poll interval");
        }
        Duration lastSleep = sleeps.get(sleeps.size() - 1);
        assertTrue(lastSleep.compareTo(unevenPoll) < 0, "final sleep is capped by remaining window time");
        long totalSleptNanos = sleeps.stream().mapToLong(Duration::toNanos).sum();
        assertEquals(RETRY_WINDOW.toNanos(), totalSleptNanos, "sleeping never crosses the deadline");
        // One availability attempt precedes each sleep; nothing is started after expiry.
        verify(client, times(sleeps.size())).getAvailability(any(), any(), any());
    }
}
