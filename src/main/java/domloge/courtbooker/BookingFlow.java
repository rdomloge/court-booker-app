package domloge.courtbooker;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Opening-aware booking state machine.
 *
 * <p>A run polls availability through Better's release boundary on one shared monotonic
 * timeout, attempts courts serially in priority order, falls back to alternatives only
 * after a confirmed no-effect race loss, books at most one slot, and checks out exactly
 * once after a validated cart-add success.</p>
 *
 * <p>The shared timeout prevents starting new work after expiry; one already in-flight
 * HTTP request may complete after the nominal deadline because it carries its own bounded
 * request timeout.</p>
 */
@Service
public class BookingFlow {

    private static final Logger logger = LoggerFactory.getLogger(BookingFlow.class);

    private static final Pattern COURT_NUMBER = Pattern.compile("\\bcourt\\s*(\\d+)\\b", Pattern.CASE_INSENSITIVE);

    private final String venue;
    private final String activity;
    private final Duration pollInterval;
    private final Duration retryWindow;
    private final LongSupplier nanoTime;
    private final Sleeper sleeper;

    /** Sleeps for a duration; test implementations advance a fake clock instead of waiting. */
    @FunctionalInterface
    interface Sleeper {
        void sleep(Duration duration) throws InterruptedException;
    }

    @Autowired
    public BookingFlow(
            @Value("${booking.venue:basingstoke-sports-centre}") String venue,
            @Value("${booking.activity:badminton-40min}") String activity,
            @Value("${booking.opening.poll-interval:500ms}") Duration pollInterval,
            @Value("${booking.opening.retry-window:2m}") Duration retryWindow) {
        this(venue, activity, pollInterval, retryWindow,
             System::nanoTime,
             duration -> Thread.sleep(duration.toMillis()));
    }

    BookingFlow(String venue, String activity, Duration pollInterval, Duration retryWindow,
                LongSupplier nanoTime, Sleeper sleeper) {
        if (pollInterval == null || pollInterval.toMillis() < 1) {
            throw new IllegalArgumentException("booking.opening.poll-interval must be at least 1ms");
        }
        if (retryWindow == null || retryWindow.compareTo(pollInterval) < 0) {
            throw new IllegalArgumentException("booking.opening.retry-window must not be shorter than the poll interval");
        }
        try {
            retryWindow.toNanos();
        } catch (ArithmeticException e) {
            throw new IllegalArgumentException("booking.opening.retry-window must be below 2^63 nanoseconds");
        }
        this.venue = venue;
        this.activity = activity;
        this.pollInterval = pollInterval;
        this.retryWindow = retryWindow;
        this.nanoTime = nanoTime;
        this.sleeper = sleeper;
    }

    /**
     * Executes one booking run. Failures propagate to the caller, which owns final run
     * status; an unbookable run throws {@link BookingUnavailableException} rather than
     * returning an empty, falsely "completed" result.
     */
    public List<BookingResult> execute(BetterApiClient client, boolean confirm, RunLog log,
                                       BookingStrategy strategy) throws Exception {
        LocalDate targetDate = strategy.targetDate();
        log.append("=== " + strategy.getName() + " ===");
        log.append("\nTarget date: " + targetDate);

        if (confirm) {
            preflightEmptyCart(client, log);
        }

        Deadline deadline = new Deadline(nanoTime.getAsLong(), retryWindow.toNanos());
        RunState state = new RunState();

        if (confirm) {
            return executeLive(client, log, strategy, targetDate, deadline, state);
        }
        return executeDryRun(client, log, strategy, targetDate, deadline, state);
    }

    /**
     * Confirmed runs must start from a provably empty cart. Missing or inconsistent cart
     * fields are treated as unsafe, never as empty; stale contents are not deleted here.
     */
    private void preflightEmptyCart(BetterApiClient client, RunLog log) throws Exception {
        log.append("\n=== Verifying cart is empty before booking ===");
        BetterApiClient.CartDetails details = client.getCart().data();
        String reason = describeCartNotDefinitelyEmpty(details);
        if (reason != null) {
            throw new BetterApiException("cart-preflight", -1, null,
                reason + "; aborting run without touching the cart");
        }
        log.append("\nCart verified empty.");
    }

    private List<BookingResult> executeLive(BetterApiClient client, RunLog log, BookingStrategy strategy,
                                            LocalDate targetDate, Deadline deadline, RunState state) throws Exception {
        Set<String> lostOccurrenceIds = new HashSet<>();

        while (true) {
            List<BetterApiClient.TimeSlot> candidateTimes = awaitCandidateTimes(client, log, strategy, targetDate, deadline, state);

            for (BetterApiClient.TimeSlot timeSlot : candidateTimes) {
                if (deadline.expired()) {
                    throw expiry(targetDate, state);
                }

                BetterApiClient.SlotsResponse slotsResponse;
                try {
                    slotsResponse = client.getSlots(venue, activity, targetDate.toString(),
                        timeSlot.starts_at().format_24_hour(),
                        timeSlot.ends_at().format_24_hour(),
                        timeSlot.composite_key());
                } catch (BetterApiException e) {
                    if (e.hasStatus(404, 409, 410)) {
                        log.appendf("\n  %s is stale (HTTP %d); trying next candidate time",
                            timeSlot.starts_at().format_24_hour(), e.getStatusCode());
                        continue;
                    }
                    if (e.hasStatus(429) || (e.getStatusCode() >= 500 && e.getStatusCode() <= 599)) {
                        log.appendf("\n  Slots lookup for %s hit HTTP %d; backing off for a fresh availability cycle",
                            timeSlot.starts_at().format_24_hour(), e.getStatusCode());
                        break;
                    }
                    throw e;
                } catch (IOException e) {
                    // Slots is a read: a transport failure is always safe to retry within the window.
                    log.appendf("\n  Slots lookup for %s got no response (%s); backing off for a fresh availability cycle",
                        timeSlot.starts_at().format_24_hour(), e.getClass().getSimpleName());
                    break;
                }

                List<BetterApiClient.CourtSlot> courts = orderedCandidateCourts(slotsResponse.data());
                for (BetterApiClient.CourtSlot court : courts) {
                    if (lostOccurrenceIds.contains(court.id())) {
                        continue;
                    }
                    if (deadline.expired()) {
                        throw expiry(targetDate, state);
                    }
                    requireLiveIdentity(court);

                    BetterApiClient.CartResponse cartResponse =
                        attemptCartAddWithRecovery(client, log, court, deadline, targetDate, state);
                    if (cartResponse == null) {
                        lostOccurrenceIds.add(court.id());
                        continue;
                    }

                    BookingResult result = new BookingResult(
                        court.starts_at().format_24_hour(),
                        court.location().name(),
                        cartResponse);
                    log.appendf("\n  Cart secured for %s at %s after %d ms",
                        court.location().name(), court.starts_at().format_24_hour(), deadline.elapsedMillis());

                    checkoutWithRecovery(client, log, court);
                    return List.of(result);
                }
                // Every court at this time is gone; move to the next candidate time immediately.
            }

            if (deadline.expired()) {
                throw expiry(targetDate, state);
            }
            sleepAtMostRemaining(deadline);
        }
    }

    private List<BookingResult> executeDryRun(BetterApiClient client, RunLog log, BookingStrategy strategy,
                                              LocalDate targetDate, Deadline deadline, RunState state) throws Exception {
        while (true) {
            List<BetterApiClient.TimeSlot> candidateTimes = awaitCandidateTimes(client, log, strategy, targetDate, deadline, state);

            for (BetterApiClient.TimeSlot timeSlot : candidateTimes) {
                if (deadline.expired()) {
                    throw expiry(targetDate, state);
                }

                BetterApiClient.SlotsResponse slotsResponse;
                try {
                    slotsResponse = client.getSlots(venue, activity, targetDate.toString(),
                        timeSlot.starts_at().format_24_hour(),
                        timeSlot.ends_at().format_24_hour(),
                        timeSlot.composite_key());
                } catch (BetterApiException e) {
                    if (e.hasStatus(404, 409, 410)) {
                        continue;
                    }
                    if (e.hasStatus(429) || (e.getStatusCode() >= 500 && e.getStatusCode() <= 599)) {
                        break;
                    }
                    throw e;
                } catch (IOException e) {
                    break;
                }

                List<BetterApiClient.CourtSlot> courts = orderedCandidateCourts(slotsResponse.data());
                if (!courts.isEmpty()) {
                    BetterApiClient.CourtSlot court = courts.get(0);
                    log.appendf("\n=== DRY RUN: would book %s at %s on %s ===",
                        court.location().name(), court.starts_at().format_24_hour(), targetDate);
                    log.append("\n(set booking.confirm=true to actually book)");
                    return List.of(new BookingResult(
                        court.starts_at().format_24_hour(),
                        court.location().name(),
                        null));
                }
            }

            if (deadline.expired()) {
                throw expiry(targetDate, state);
            }
            sleepAtMostRemaining(deadline);
        }
    }

    /**
     * Polls availability until the strategy reports at least one bookable candidate time or
     * the shared deadline expires. Pre-open 422s, 429s, 5xx, transport failures, and
     * successful-but-not-yet-bookable responses all wait; anything else is fatal.
     */
    private List<BetterApiClient.TimeSlot> awaitCandidateTimes(BetterApiClient client, RunLog log,
                                                               BookingStrategy strategy, LocalDate targetDate,
                                                               Deadline deadline, RunState state) throws Exception {
        while (true) {
            if (deadline.expired()) {
                throw expiry(targetDate, state);
            }
            state.availabilityAttempts++;
            int attempt = state.availabilityAttempts;
            try {
                BetterApiClient.AvailabilityResponse availability = client.getAvailability(venue, activity, targetDate);
                Map<String, BetterApiClient.TimeSlot> slotsByTime = mergeByStartTime(availability.data());
                List<BetterApiClient.TimeSlot> candidates = strategy.selectCandidateSlots(slotsByTime);
                if (!candidates.isEmpty()) {
                    log.appendf("\nAvailability attempt %d found %d candidate time(s) after %d ms",
                        attempt, candidates.size(), deadline.elapsedMillis());
                    return candidates;
                }
                state.lastWaitReason = "desired slots not bookable yet";
            } catch (BetterApiException e) {
                if (e.hasStatus(422)) {
                    state.lastWaitReason = "booking window not open yet (HTTP 422)";
                } else if (e.hasStatus(429)) {
                    state.lastWaitReason = "rate limited (HTTP 429)";
                } else if (e.getStatusCode() >= 500 && e.getStatusCode() <= 599) {
                    state.lastWaitReason = "server error (HTTP " + e.getStatusCode() + ")";
                } else {
                    throw e;
                }
            } catch (IOException e) {
                state.lastWaitReason = "transport failure (" + e.getClass().getSimpleName() + ")";
            }

            if (attempt == 1 || attempt % 10 == 0) {
                log.appendf("\n  Waiting for opening: attempt %d (%s)", attempt, state.lastWaitReason);
            }
            sleepAtMostRemaining(deadline);
        }
    }

    private enum CartState { DEFINITELY_EMPTY, HELD_BY_US, UNSAFE }

    private static final int MAX_CHECKOUT_ATTEMPTS = 5;

    /**
     * Sends cart-add for one court with impatient, never-blind retries: every failed or
     * unanswered send is reconciled against a fresh cart GET before anything else happens.
     * A cart already holding exactly this court means an earlier send landed and the court
     * is won. A provably empty cart after a timeout permits a re-send of the same court; a
     * provably empty cart after an application-level conflict means the court is lost.
     * Anything else is unsafe and aborts the run.
     *
     * @return the cart response when the court is secured (directly or discovered in the
     *         cart after a lost response), or null when the court is confirmed lost.
     */
    private BetterApiClient.CartResponse attemptCartAddWithRecovery(BetterApiClient client, RunLog log,
            BetterApiClient.CourtSlot court, Deadline deadline, LocalDate targetDate, RunState state) throws Exception {
        String courtName = court.location().name();
        while (true) {
            if (deadline.expired()) {
                throw expiry(targetDate, state);
            }
            log.appendf("\n=== Adding to cart: %s at %s ===", courtName, court.starts_at().format_24_hour());
            try {
                return client.addToCart(court);
            } catch (CourtUnavailableException conflict) {
                log.appendf("\n  %s reported unavailable (application status %d); verifying cart",
                    courtName, conflict.getEmbeddedStatus());
                BetterApiClient.CartDetails details = fetchCartForReconciliation(client, log, deadline);
                switch (classifyCartForCourt(details, court)) {
                    case HELD_BY_US -> {
                        log.appendf("\n  Cart already holds %s; proceeding to checkout", courtName);
                        return new BetterApiClient.CartResponse(null, details, null);
                    }
                    case DEFINITELY_EMPTY -> {
                        log.append("\n  Cart verified empty; conflict had no effect. Trying next court.");
                        return null;
                    }
                    default -> throw new BetterApiException("cart-reconcile", -1, null,
                        "cart in unexpected state after court conflict; aborting rather than risking a duplicate");
                }
            } catch (IOException e) {
                log.appendf("\n  Cart-add for %s got no response (%s); reconciling cart",
                    courtName, e.getClass().getSimpleName());
                BetterApiClient.CartDetails details = fetchCartForReconciliation(client, log, deadline);
                switch (classifyCartForCourt(details, court)) {
                    case HELD_BY_US -> {
                        log.appendf("\n  Cart-add had landed: cart holds %s; proceeding to checkout", courtName);
                        return new BetterApiClient.CartResponse(null, details, null);
                    }
                    case DEFINITELY_EMPTY -> log.append("\n  Cart still empty; re-sending cart-add.");
                    default -> throw new BetterApiException("cart-reconcile", -1, null,
                        "cart in unexpected state after cart-add timeout; aborting rather than risking a duplicate");
                }
            }
        }
    }

    /**
     * Runs checkout with the same reconciled-retry discipline: an emptied cart after an
     * unanswered send means the order completed on the server; a still-held cart makes the
     * send safe to repeat. Deliberately not gated on the opening deadline — a checkout
     * following a secured cart-add must always run to completion — but bounded twice over:
     * a capped number of checkout sends, and a fresh reconciliation window of the same
     * length as the opening window, so a dead network cannot loop forever.
     */
    private void checkoutWithRecovery(BetterApiClient client, RunLog log, BetterApiClient.CourtSlot court) throws Exception {
        Deadline reconcileWindow = new Deadline(nanoTime.getAsLong(), retryWindow.toNanos());
        for (int attempt = 1; ; attempt++) {
            try {
                client.checkout("Daily Racquets", 0, court, log);
                return;
            } catch (IOException e) {
                if (attempt >= MAX_CHECKOUT_ATTEMPTS) {
                    throw e;
                }
                log.appendf("\n  Checkout got no response (%s); reconciling cart", e.getClass().getSimpleName());
                BetterApiClient.CartDetails details = fetchCartForReconciliation(client, log, reconcileWindow);
                switch (classifyCartForCourt(details, court)) {
                    case DEFINITELY_EMPTY -> {
                        log.append("\n  Cart is now empty; checkout completed on the server.");
                        return;
                    }
                    case HELD_BY_US -> log.append("\n  Cart still holds the booking; re-sending checkout.");
                    default -> throw new BetterApiException("checkout", -1, null,
                        "cart in unexpected state after checkout timeout");
                }
            } catch (BetterApiException e) {
                if (attempt == 1) {
                    throw e;
                }
                // A re-sent checkout that finds an empty cart raced its own earlier send.
                BetterApiClient.CartDetails details = fetchCartForReconciliation(client, log, reconcileWindow);
                if (classifyCartForCourt(details, court) == CartState.DEFINITELY_EMPTY) {
                    log.append("\n  Cart is now empty; checkout completed on the server.");
                    return;
                }
                throw e;
            }
        }
    }

    /**
     * Fetches the cart for reconciliation, polling through transient failures: a cart read
     * is idempotent, so repeating it can never cause a duplicate, and its answer is what
     * decides whether a write may be repeated. Transport failures, 429s, 5xxs, and
     * malformed success bodies are retried on the poll interval until {@code deadline}
     * expires; any other failure, or an exhausted deadline, aborts the run because the cart
     * state is unknowable.
     */
    private BetterApiClient.CartDetails fetchCartForReconciliation(BetterApiClient client, RunLog log,
            Deadline deadline) throws Exception {
        for (int attempt = 1; ; attempt++) {
            try {
                return client.getCart().data();
            } catch (IOException | BetterApiException fetchFailure) {
                if (!isTransientCartFetchFailure(fetchFailure)) {
                    log.appendf("\n  Could not verify the cart (%s); aborting to avoid a duplicate booking",
                        fetchFailure.getClass().getSimpleName());
                    throw fetchFailure;
                }
                if (deadline.expired()) {
                    log.appendf("\n  Could not verify the cart before the window expired (%d attempt(s)); aborting to avoid a duplicate booking",
                        attempt);
                    throw fetchFailure;
                }
                if (attempt == 1 || attempt % 10 == 0) {
                    log.appendf("\n  Cart verify attempt %d failed (%s); continuing to poll",
                        attempt, fetchFailure.getClass().getSimpleName());
                }
                sleepAtMostRemaining(deadline);
            }
        }
    }

    /**
     * Transport failures and 429/5xx statuses can heal while the server is melting down at
     * release time; a 2xx status here means the body was unusable, which can equally be a
     * proxy under load. Any other status means the request itself is wrong and waiting
     * cannot fix it.
     */
    private static boolean isTransientCartFetchFailure(Exception failure) {
        if (failure instanceof IOException) {
            return true;
        }
        int status = ((BetterApiException) failure).getStatusCode();
        return status == 429
            || (status >= 500 && status <= 599)
            || (status >= 200 && status <= 299);
    }

    private CartState classifyCartForCourt(BetterApiClient.CartDetails details, BetterApiClient.CourtSlot court) {
        Integer count = details.item_count();
        List<BetterApiClient.CartItem> items = details.items();
        if (count == null || items == null) {
            return CartState.UNSAFE;
        }
        if (count == 0 && items.isEmpty()) {
            return CartState.DEFINITELY_EMPTY;
        }
        if (count == 1 && items.size() == 1 && cartItemMatchesCourt(items.get(0), court)) {
            return CartState.HELD_BY_US;
        }
        return CartState.UNSAFE;
    }

    /** Identity match on location ID, raw date, and both times — requireLiveIdentity guarantees the court side is populated. */
    private boolean cartItemMatchesCourt(BetterApiClient.CartItem item, BetterApiClient.CourtSlot court) {
        BetterApiClient.CartableResource resource = item == null ? null : item.cartable_resource();
        if (resource == null || resource.location() == null || resource.date() == null
                || resource.starts_at() == null || resource.ends_at() == null) {
            return false;
        }
        return court.location().id().equals(resource.location().id())
                && court.date().raw().equals(resource.date().raw())
                && court.starts_at().format_24_hour().equals(resource.starts_at().format_24_hour())
                && court.ends_at().format_24_hour().equals(resource.ends_at().format_24_hour());
    }

    /** @return null when the cart is definitely empty; otherwise a safe reason it is unsafe to proceed. */
    private String describeCartNotDefinitelyEmpty(BetterApiClient.CartDetails details) {
        Integer count = details.item_count();
        List<BetterApiClient.CartItem> items = details.items();
        if (count == null || items == null) {
            return "cart response is malformed (missing item_count or items)";
        }
        if (count != 0 && items.isEmpty()) {
            return "cart response is inconsistent (item_count=" + count + " but items list is empty)";
        }
        if (count != 0 || !items.isEmpty()) {
            return "cart already has contents (item_count=" + count + ", items=" + items.size() + ")";
        }
        return null;
    }

    /**
     * Filters to genuinely bookable courts and orders them Court 2, 3, 4, 5, 1, then
     * anything unrecognized in Better's original response order (stable sort).
     */
    private List<BetterApiClient.CourtSlot> orderedCandidateCourts(List<BetterApiClient.CourtSlot> courts) {
        List<BetterApiClient.CourtSlot> filtered = new ArrayList<>();
        for (BetterApiClient.CourtSlot court : courts) {
            if (court == null
                    || court.action_to_show() == null
                    || !"BOOK".equals(court.action_to_show().status())
                    || court.spaces() <= 0
                    || court.id() == null || court.id().isBlank()
                    || court.location() == null) {
                continue;
            }
            filtered.add(court);
        }
        filtered.sort(Comparator.comparingInt(this::courtRank));
        return filtered;
    }

    private int courtRank(BetterApiClient.CourtSlot court) {
        String name = court.location().name();
        if (name == null) {
            return 5;
        }
        Matcher matcher = COURT_NUMBER.matcher(name);
        if (!matcher.find()) {
            return 5;
        }
        return switch (matcher.group(1)) {
            case "2" -> 0;
            case "3" -> 1;
            case "4" -> 2;
            case "5" -> 3;
            case "1" -> 4;
            default -> 5;
        };
    }

    /** A live cart-add needs every identity field used by post-add cart verification. */
    private void requireLiveIdentity(BetterApiClient.CourtSlot court) throws BetterApiException {
        boolean complete = court.location() != null && notBlank(court.location().id())
                && court.date() != null && notBlank(court.date().raw())
                && court.starts_at() != null && notBlank(court.starts_at().format_24_hour())
                && court.ends_at() != null && notBlank(court.ends_at().format_24_hour());
        if (!complete) {
            throw new BetterApiException("cart-add", -1, null,
                "selected court is missing identity fields needed for post-add verification; aborting before cart-add");
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /**
     * Duplicate availability entries for one start time merge so that a bookable duplicate
     * wins over an earlier non-bookable one; otherwise the first entry is retained.
     */
    private Map<String, BetterApiClient.TimeSlot> mergeByStartTime(List<BetterApiClient.TimeSlot> data) {
        Map<String, BetterApiClient.TimeSlot> byTime = new LinkedHashMap<>();
        for (BetterApiClient.TimeSlot slot : data) {
            if (slot == null || slot.starts_at() == null || slot.starts_at().format_24_hour() == null) {
                continue;
            }
            byTime.merge(slot.starts_at().format_24_hour(), slot, (existing, candidate) ->
                !BookingStrategy.isBookableSlot(existing) && BookingStrategy.isBookableSlot(candidate)
                    ? candidate : existing);
        }
        return byTime;
    }

    private BookingUnavailableException expiry(LocalDate targetDate, RunState state) {
        return new BookingUnavailableException(String.format(
            "No booking made for %s: opening retry window expired after %d availability attempt(s); last status: %s",
            targetDate, state.availabilityAttempts, state.lastWaitReason));
    }

    /** Sleeps min(pollInterval, remaining); never past the deadline, never after expiry. */
    private void sleepAtMostRemaining(Deadline deadline) throws InterruptedException {
        long remainingNanos = deadline.remainingNanos();
        if (remainingNanos <= 0) {
            return;
        }
        Duration sleepFor = remainingNanos < pollInterval.toNanos()
            ? Duration.ofNanos(remainingNanos)
            : pollInterval;
        try {
            sleeper.sleep(sleepFor);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    /**
     * Monotonic deadline using signed elapsed subtraction, which is the wraparound-safe
     * {@code System.nanoTime()} comparison pattern for timeouts below 2^63 nanoseconds.
     * No absolute deadline is computed.
     */
    private final class Deadline {
        private final long startedNanos;
        private final long timeoutNanos;

        Deadline(long startedNanos, long timeoutNanos) {
            this.startedNanos = startedNanos;
            this.timeoutNanos = timeoutNanos;
        }

        boolean expired() {
            return nanoTime.getAsLong() - startedNanos >= timeoutNanos;
        }

        long remainingNanos() {
            return timeoutNanos - (nanoTime.getAsLong() - startedNanos);
        }

        long elapsedMillis() {
            return (nanoTime.getAsLong() - startedNanos) / 1_000_000;
        }
    }

    private static final class RunState {
        int availabilityAttempts = 0;
        String lastWaitReason = "no availability attempt made";
    }
}
