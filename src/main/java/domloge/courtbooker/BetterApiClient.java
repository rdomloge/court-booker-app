package domloge.courtbooker;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Client for the Better.org.uk booking API.
 *
 * <p>This client provides methods to interact with the Better leisure centre booking system,
 * allowing users to check court availability, view specific time slots, and add bookings to cart.</p>
 *
 * <h2>Booking Flow</h2>
 * <ol>
 *   <li>{@link #getAvailability} - Get available time slots for a venue/activity/date</li>
 *   <li>{@link #getSlots} - Get individual court details for a specific time slot</li>
 *   <li>{@link #login} - Authenticate to obtain a session token</li>
 *   <li>{@link #addToCart} - Add a court booking to the shopping cart</li>
 * </ol>
 *
 * <p>Note: Steps 1 and 2 do not require authentication. Steps 3 and 4 require login.</p>
 *
 * <h2>HTTP semantics</h2>
 * <p>Safe/idempotent operations (login, availability, slots, cart-get) are retried on
 * transport failures, HTTP 429, and HTTP 5xx up to a bounded attempt count. Cart-add and
 * checkout POSTs receive exactly one network send per invocation: a transport failure there
 * is ambiguous (the server may have processed it) and must never be blindly retried.</p>
 *
 * @see <a href="https://bookings.better.org.uk">Better Bookings Website</a>
 */
@Service
public class BetterApiClient {

    private static final Logger logger = LoggerFactory.getLogger(BetterApiClient.class);

    private static final String DEFAULT_BASE_URL = "https://better-admin.org.uk/api";
    private static final String USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36";

    private static final int DEFAULT_MAX_RETRIES = 3;
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(3);
    // Deliberately impatient: at release time every waiting customer is hammering the API,
    // and a slot lost to a 5s wait is gone. The flow reconciles timed-out writes against a
    // fresh cart GET before ever re-sending, so short timeouts are safe. 2s proved too short:
    // slots lookups at release time timed out on every attempt.
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(3);
    private static final Duration DEFAULT_RETRY_DELAY = Duration.ofMillis(250);
    private static final Duration MAX_RETRY_AFTER_DELAY = Duration.ofSeconds(1);

    private final String loginUrl;
    private final String availabilityUrl;
    private final String slotsUrl;
    private final String cartAddUrl;
    private final String cartUrl;
    private final String checkoutUrl;

    private final int maxRetries;
    private final Duration requestTimeout;
    private final Duration retryDelay;

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private String authToken;

    /**
     * Creates a new BetterApiClient with default HTTP client, JSON mapper, and retry settings.
     */
    public BetterApiClient() {
        this(DEFAULT_BASE_URL, DEFAULT_MAX_RETRIES);
    }

    /**
     * Creates a new BetterApiClient with a custom base URL (useful for testing).
     */
    public BetterApiClient(String baseUrl) {
        this(baseUrl, DEFAULT_MAX_RETRIES);
    }

    /**
     * Creates a new BetterApiClient with a custom base URL and retry count.
     *
     * @param baseUrl    the API base URL
     * @param maxRetries maximum attempts for safe/idempotent requests, including the initial attempt
     */
    public BetterApiClient(String baseUrl, int maxRetries) {
        this(baseUrl, maxRetries, DEFAULT_CONNECT_TIMEOUT, DEFAULT_REQUEST_TIMEOUT, DEFAULT_RETRY_DELAY);
    }

    /**
     * Full-control constructor for tests: short timeouts and a zero retry delay keep the
     * suite from waiting real seconds between retries.
     */
    BetterApiClient(String baseUrl, int maxRetries, Duration connectTimeout, Duration requestTimeout, Duration retryDelay) {
        if (maxRetries < 1) {
            throw new IllegalArgumentException("maxRetries must be at least 1");
        }
        if (connectTimeout == null || connectTimeout.isZero() || connectTimeout.isNegative()) {
            throw new IllegalArgumentException("connectTimeout must be greater than zero");
        }
        if (requestTimeout == null || requestTimeout.isZero() || requestTimeout.isNegative()) {
            throw new IllegalArgumentException("requestTimeout must be greater than zero");
        }
        if (retryDelay == null || retryDelay.isNegative()) {
            throw new IllegalArgumentException("retryDelay must be zero or greater");
        }
        this.httpClient = HttpClient.newBuilder().connectTimeout(connectTimeout).build();
        this.objectMapper = new ObjectMapper();
        this.objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        this.maxRetries = maxRetries;
        this.requestTimeout = requestTimeout;
        this.retryDelay = retryDelay;
        this.loginUrl = baseUrl + "/auth/customer/login";
        this.availabilityUrl = baseUrl + "/activities/venue/%s/activity/%s/v2/times?date=%s";
        this.slotsUrl = baseUrl + "/activities/venue/%s/activity/%s/v2/slots?date=%s&start_time=%s&end_time=%s&composite_key=%s";
        this.cartAddUrl = baseUrl + "/activities/cart/add";
        this.cartUrl = baseUrl + "/activities/cart";
        this.checkoutUrl = baseUrl + "/checkout/complete";
    }

    /**
     * Authenticates with the Better API and stores the session token.
     *
     * <p>Any previously held token is discarded before the attempt; a failed login never
     * leaves a stale token behind. A non-success body is an exception, not a nominal return.</p>
     *
     * @param username the user's email address
     * @param password the user's password
     * @return the login response containing user details and token on success
     * @throws BetterApiException if the HTTP status or response body indicates failure
     * @throws IOException        if the request fails at the transport level after retries
     */
    public LoginResponse login(String username, String password) throws Exception {
        this.authToken = null;

        String jsonPayload = String.format("{\"username\":\"%s\",\"password\":\"%s\"}", username, password);

        HttpRequest request = baseRequest(loginUrl)
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        HttpResponse<String> response = send(request, "login", true);
        requireSuccess(response, "login");
        LoginResponse loginResponse = parse(response, LoginResponse.class, "login");

        if (loginResponse == null
                || !"success".equals(loginResponse.status())
                || loginResponse.token() == null
                || loginResponse.token().isBlank()
                || loginResponse.user() == null) {
            throw new BetterApiException("login", response.statusCode(), response.body(), "login response was not successful");
        }

        this.authToken = loginResponse.token();
        return loginResponse;
    }

    /**
     * Retrieves available time slots for a given venue, activity, and date.
     *
     * <p>This is typically the first step in the booking flow. Each returned {@link TimeSlot}
     * contains a {@code composite_key} needed for the subsequent {@link #getSlots} call.</p>
     *
     * <p>Does not require authentication, but including a bearer token allows
     * fetching availability further into the future.</p>
     *
     * <p>A pre-opening HTTP 422 surfaces as {@link BetterApiException} with status 422;
     * the caller decides whether that is retryable (it is, until the opening deadline).</p>
     *
     * @param venue    the venue slug (e.g., "basingstoke-sports-centre")
     * @param activity the activity slug (e.g., "badminton-40min")
     * @param date     the date to check availability for
     * @return response containing list of available time slots
     */
    public AvailabilityResponse getAvailability(String venue, String activity, LocalDate date) throws Exception {
        String url = String.format(availabilityUrl, venue, activity, date.toString());

        HttpRequest.Builder builder = baseRequest(url).GET();
        if (authToken != null) {
            builder.header("Authorization", "Bearer " + authToken);
        }

        HttpResponse<String> response = send(builder.build(), "availability", true);
        requireSuccess(response, "availability");
        AvailabilityResponse availability = parse(response, AvailabilityResponse.class, "availability");

        if (availability == null || availability.data() == null) {
            throw new BetterApiException("availability", response.statusCode(), response.body(), "availability response has no data");
        }
        return availability;
    }

    /**
     * Retrieves individual court/resource details for a specific time slot.
     *
     * <p>This is the second step in the booking flow. Use the {@code composite_key} from
     * a {@link TimeSlot} returned by {@link #getAvailability}. Each returned {@link CourtSlot}
     * represents a bookable court with its unique {@code id} needed for {@link #addToCart}.</p>
     *
     * <p>Does not require authentication, but including a bearer token grants preferential
     * treatment for the associated account.</p>
     *
     * @param venue        the venue slug (e.g., "basingstoke-sports-centre")
     * @param activity     the activity slug (e.g., "badminton-40min")
     * @param date         the date in ISO format (e.g., "2026-02-01")
     * @param startTime    the slot start time in 24-hour format (e.g., "17:00")
     * @param endTime      the slot end time in 24-hour format (e.g., "17:40")
     * @param compositeKey the composite key from the parent {@link TimeSlot}
     * @return response containing list of available courts for the time slot
     */
    public SlotsResponse getSlots(String venue, String activity, String date, String startTime, String endTime, String compositeKey) throws Exception {
        String url = String.format(slotsUrl, venue, activity, date, startTime, endTime, compositeKey);

        HttpRequest.Builder builder = baseRequest(url).GET();
        if (authToken != null) {
            builder.header("Authorization", "Bearer " + authToken);
        }

        HttpResponse<String> response = send(builder.build(), "slots", true);
        requireSuccess(response, "slots");
        SlotsResponse slots = parse(response, SlotsResponse.class, "slots");

        if (slots == null || slots.data() == null) {
            throw new BetterApiException("slots", response.statusCode(), response.body(), "slots response has no data");
        }
        return slots;
    }

    /**
     * Adds a court booking to the shopping cart.
     *
     * <p>Sends exactly one POST. Any non-2xx HTTP response throws {@link BetterApiException}
     * and is never safe grounds for fallback. For HTTP 2xx, the application body is inspected:
     * only the exact combination of null {@code data}, a non-blank {@code message}, and an
     * embedded status of 404/409/410 throws {@link CourtUnavailableException} (a confirmed
     * application-level race loss with no cart side effect claimed). Every other body error
     * throws {@link BetterApiException} and is fatal to fallback.</p>
     *
     * <p>Requires authentication.</p>
     *
     * @param slot the court slot to book, obtained from {@link #getSlots}
     * @return response containing cart details on success
     * @throws IllegalStateException     if not logged in (call {@link #login} first)
     * @throws CourtUnavailableException if Better reports the exact application-level unavailable shape
     * @throws BetterApiException        for every other HTTP or body failure
     */
    public CartResponse addToCart(CourtSlot slot) throws Exception {
        if (authToken == null) {
            throw new IllegalStateException("Must be logged in to add to cart");
        }

        String jsonPayload = String.format(
            "{\"items\":[{\"id\":\"%s\",\"type\":\"purchasableOccurrence\",\"pricing_option_id\":%d,\"apply_benefit\":true,\"activity_restriction_ids\":[]}],\"membership_user_id\":null,\"selected_user_id\":null}",
            slot.id(),
            slot.pricing_option_id()
        );

        HttpRequest request = baseRequest(cartAddUrl)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + authToken)
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        HttpResponse<String> response = send(request, "cart-add", false);
        requireSuccess(response, "cart-add");
        CartResponse cart = parse(response, CartResponse.class, "cart-add");

        if (cart != null
                && cart.data() != null
                && (cart.message() == null || cart.message().isBlank())
                && cart.status() == null) {
            return cart;
        }

        if (cart != null
                && cart.data() == null
                && cart.message() != null && !cart.message().isBlank()
                && cart.status() != null
                && (cart.status() == 404 || cart.status() == 409 || cart.status() == 410)) {
            throw new CourtUnavailableException(cart.status(), "cart-add reports the court is no longer available");
        }

        throw new BetterApiException("cart-add", response.statusCode(), response.body(), "cart-add response body indicates failure");
    }

    /**
     * Fetches the current cart contents for verification before checkout.
     *
     * <p>Requires authentication.</p>
     *
     * @return the cart details including items and itemHash
     * @throws IllegalStateException if not logged in
     */
    public CartDetailsResponse getCart() throws Exception {
        if (authToken == null) {
            throw new IllegalStateException("Must be logged in to get cart");
        }

        HttpRequest request = baseRequest(cartUrl)
            .header("Authorization", "Bearer " + authToken)
            .GET()
            .build();

        HttpResponse<String> response = send(request, "cart-get", true);
        requireSuccess(response, "cart-get");
        CartDetailsResponse cart = parse(response, CartDetailsResponse.class, "cart-get");

        if (cart == null || cart.data() == null) {
            throw new BetterApiException("cart-get", response.statusCode(), response.body(), "cart response has no data");
        }
        return cart;
    }

    /**
     * Completes the checkout process.
     *
     * <p>Sends exactly one POST; a transport failure is ambiguous and is never retried.</p>
     *
     * <p>Requires authentication.</p>
     *
     * @param itemHash the itemHash from the cart response
     * @return the checkout response containing the order ID
     * @throws IllegalStateException if not logged in
     */
    public CheckoutResponse completeCheckout(String itemHash) throws Exception {
        if (authToken == null) {
            throw new IllegalStateException("Must be logged in to checkout");
        }

        String jsonPayload = String.format(
            "{\"completed_waivers\":[],\"payments\":[],\"selected_user_id\":null,\"source\":\"activity-booking\",\"terms\":[1],\"item_hash\":\"%s\"}",
            itemHash
        );

        HttpRequest request = baseRequest(checkoutUrl)
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + authToken)
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        HttpResponse<String> response = send(request, "checkout", false);
        requireSuccess(response, "checkout");
        CheckoutResponse checkout = parse(response, CheckoutResponse.class, "checkout");

        if (checkout == null || checkout.complete_order_id() <= 0) {
            throw new BetterApiException("checkout", response.statusCode(), response.body(), "checkout response has no order id");
        }
        return checkout;
    }

    /**
     * Verifies the cart contains exactly the selected court booking, then completes checkout.
     *
     * <p>Every invariant is checked before the checkout POST; a mismatch aborts without
     * sending it. The cart item hash is used but never logged.</p>
     *
     * @param expectedBenefit  the expected benefit_applied string (e.g., "Daily Racquets")
     * @param expectedRawPrice the expected raw price value (e.g., 0)
     * @param expectedCourt    the court slot that was added to the cart
     * @param log              the run log to append progress to
     * @return the checkout response
     * @throws BetterApiException if the cart does not match the selected court exactly
     */
    public CheckoutResponse checkout(String expectedBenefit, int expectedRawPrice, CourtSlot expectedCourt, RunLog log) throws Exception {
        log.append("\n=== Fetching cart for verification ===");
        CartDetails details = getCart().data();

        if (details.item_count() == null || details.item_count() != 1) {
            throw new BetterApiException("checkout", -1, null,
                "cart item_count is " + details.item_count() + "; expected exactly 1");
        }
        List<CartItem> items = details.items();
        if (items == null || items.size() != 1) {
            throw new BetterApiException("checkout", -1, null,
                "cart items list " + (items == null ? "is missing" : "has " + items.size() + " entries") + "; expected exactly 1");
        }
        CartItem item = items.get(0);
        CartableResource resource = item.cartable_resource();
        if (resource == null) {
            throw new BetterApiException("checkout", -1, null, "cart item has no cartable_resource to verify identity");
        }

        String cartLocationId = resource.location() == null ? null : resource.location().id();
        String expectedLocationId = expectedCourt.location() == null ? null : expectedCourt.location().id();
        if (cartLocationId == null || !cartLocationId.equals(expectedLocationId)) {
            throw new BetterApiException("checkout", -1, null,
                String.format("cart location id '%s' does not match selected court '%s'", cartLocationId, expectedLocationId));
        }

        String cartDate = resource.date() == null ? null : resource.date().raw();
        String expectedDate = expectedCourt.date() == null ? null : expectedCourt.date().raw();
        if (cartDate == null || !cartDate.equals(expectedDate)) {
            throw new BetterApiException("checkout", -1, null,
                String.format("cart date '%s' does not match selected court '%s'", cartDate, expectedDate));
        }

        String cartStart = resource.starts_at() == null ? null : resource.starts_at().format_24_hour();
        String expectedStart = expectedCourt.starts_at() == null ? null : expectedCourt.starts_at().format_24_hour();
        if (cartStart == null || !cartStart.equals(expectedStart)) {
            throw new BetterApiException("checkout", -1, null,
                String.format("cart start time '%s' does not match selected court '%s'", cartStart, expectedStart));
        }

        String cartEnd = resource.ends_at() == null ? null : resource.ends_at().format_24_hour();
        String expectedEnd = expectedCourt.ends_at() == null ? null : expectedCourt.ends_at().format_24_hour();
        if (cartEnd == null || !cartEnd.equals(expectedEnd)) {
            throw new BetterApiException("checkout", -1, null,
                String.format("cart end time '%s' does not match selected court '%s'", cartEnd, expectedEnd));
        }

        if (item.price() == null || !Objects.equals(expectedBenefit, item.price().benefit_applied())) {
            throw new BetterApiException("checkout", -1, null,
                String.format("cart benefit '%s' does not match expected '%s'",
                    item.price() == null ? null : item.price().benefit_applied(), expectedBenefit));
        }
        if (item.price().raw() != expectedRawPrice) {
            throw new BetterApiException("checkout", -1, null,
                String.format("cart raw price %d does not match expected %d", item.price().raw(), expectedRawPrice));
        }

        String itemHash = details.itemHash();
        if (itemHash == null || itemHash.isBlank()) {
            throw new BetterApiException("checkout", -1, null, "cart itemHash is missing");
        }

        log.appendf("Verified cart: 1 item | %s | benefit=%s | raw=%d",
            item.name(), item.price().benefit_applied(), item.price().raw());

        log.append("\n=== Completing checkout ===");
        CheckoutResponse response = completeCheckout(itemHash);
        log.append("Checkout complete! Order ID: " + response.complete_order_id());

        return response;
    }

    /**
     * Returns the current authentication token.
     *
     * @return the auth token, or null if not logged in
     */
    public String getAuthToken() {
        return authToken;
    }

    /**
     * Checks if the client is currently authenticated.
     *
     * @return true if logged in with a valid token, false otherwise
     */
    public boolean isAuthenticated() {
        return authToken != null;
    }

    private HttpRequest.Builder baseRequest(String url) {
        return HttpRequest.newBuilder()
            .uri(URI.create(url))
            .timeout(requestTimeout)
            .header("Accept", "application/json")
            .header("User-Agent", USER_AGENT)
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/");
    }

    /**
     * Sends a request, retrying only when the operation is declared safe and the failure is
     * transient: IOException (including timeouts), HTTP 429, or HTTP 5xx. All other responses
     * are returned to the status validator after at most {@code maxRetries} attempts. There is
     * no sleep after the final attempt. Never-retry operations get exactly one network send.
     */
    private HttpResponse<String> send(HttpRequest request, String operation, boolean safeToRetry)
            throws IOException, InterruptedException {
        int maxAttempts = safeToRetry ? maxRetries : 1;
        try {
            for (int attempt = 1; ; attempt++) {
                long startedNanos = System.nanoTime();
                Instant requestStart = Instant.now();
                Duration delay;
                try {
                    HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());
                    long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000;
                    logAttempt(operation, attempt, response, requestStart, elapsedMillis);

                    int status = response.statusCode();
                    boolean retryableStatus = status == 429 || (status >= 500 && status <= 599);
                    if (!retryableStatus || attempt >= maxAttempts) {
                        return response;
                    }
                    delay = status == 429 ? retryAfterDelay(response) : retryDelay;
                } catch (IOException e) {
                    long elapsedMillis = (System.nanoTime() - startedNanos) / 1_000_000;
                    logger.info("http op={} attempt={} status=- elapsedMs={} transportError={}",
                        operation, attempt, elapsedMillis, e.getClass().getSimpleName());
                    if (attempt >= maxAttempts) {
                        throw e;
                    }
                    delay = retryDelay;
                }
                if (delay.toMillis() > 0) {
                    Thread.sleep(delay.toMillis());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw e;
        }
    }

    /** Accepts only HTTP 2xx; every other status becomes a typed exception carrying the body. */
    private void requireSuccess(HttpResponse<String> response, String operation) throws BetterApiException {
        int status = response.statusCode();
        if (status < 200 || status > 299) {
            throw new BetterApiException(operation, status, response.body());
        }
    }

    private <T> T parse(HttpResponse<String> response, Class<T> type, String operation) throws BetterApiException {
        try {
            return objectMapper.readValue(response.body(), type);
        } catch (JsonProcessingException e) {
            throw new BetterApiException(operation, response.statusCode(), response.body(), "malformed response body");
        }
    }

    private Duration retryAfterDelay(HttpResponse<String> response) {
        Optional<String> header = response.headers().firstValue("Retry-After");
        if (header.isEmpty()) {
            return retryDelay;
        }
        try {
            long seconds = Long.parseLong(header.get().trim());
            if (seconds < 0) {
                return retryDelay;
            }
            Duration parsed = Duration.ofSeconds(seconds);
            return parsed.compareTo(MAX_RETRY_AFTER_DELAY) > 0 ? MAX_RETRY_AFTER_DELAY : parsed;
        } catch (NumberFormatException e) {
            return retryDelay;
        }
    }

    private void logAttempt(String operation, int attempt, HttpResponse<String> response, Instant requestStart, long elapsedMillis) {
        Long offsetMillis = estimateServerOffsetMillis(response, requestStart, elapsedMillis);
        logger.info("http op={} attempt={} status={} elapsedMs={} serverOffsetMs={}",
            operation, attempt, response.statusCode(), elapsedMillis,
            offsetMillis == null ? "unknown" : offsetMillis);
    }

    /**
     * Estimates the Better server clock offset from the HTTP Date header: the header instant
     * minus the local midpoint of the request. HTTP Date has one-second precision, so the
     * value is diagnostic only, never authoritative clock synchronization. Parsing failure
     * must never fail a booking request.
     */
    private Long estimateServerOffsetMillis(HttpResponse<String> response, Instant requestStart, long elapsedMillis) {
        try {
            Optional<String> dateHeader = response.headers().firstValue("Date");
            if (dateHeader.isEmpty()) {
                logger.debug("No Date header on {} response", response.uri());
                return null;
            }
            Instant serverDate = ZonedDateTime.parse(dateHeader.get(), DateTimeFormatter.RFC_1123_DATE_TIME).toInstant();
            Instant localMidpoint = requestStart.plusMillis(elapsedMillis / 2);
            return Duration.between(localMidpoint, serverDate).toMillis();
        } catch (Exception e) {
            logger.debug("Unparseable Date header: {}", e.getMessage());
            return null;
        }
    }

    /**
     * Response from the login endpoint.
     *
     * @param status "success" on successful login, error message otherwise
     * @param user   the authenticated user's details
     * @param token  the session token for authenticated requests
     */
    public record LoginResponse(
        String status,
        User user,
        String token
    ) {}

    public record User(
        String first_name,
        String last_name,
        String email,
        String reference,
        long id,
        String uuid
    ) {}

    public record LoginRequest(
        String username,
        String password
    ) {}

    /** Response from the availability/times endpoint. */
    public record AvailabilityResponse(
        List<TimeSlot> data
    ) {}

    /**
     * A bookable time slot returned by the availability endpoint.
     *
     * @param starts_at      slot start time
     * @param ends_at        slot end time
     * @param duration       duration string (e.g., "40min")
     * @param price          pricing information
     * @param composite_key  unique key for this slot, used in {@link #getSlots}
     * @param timestamp      Unix timestamp for the slot start time
     * @param booking        existing booking details if already booked, null otherwise
     * @param action_to_show booking status ("BOOK" if available, null if full)
     * @param category_slug  activity category identifier
     * @param date           date string (ISO format)
     * @param venue_slug     venue identifier
     * @param location       location description (e.g., "Multiple" or specific court)
     * @param spaces         number of available spaces/courts
     * @param name           activity name
     * @param allows_anonymous_bookings whether anonymous booking is permitted
     */
    public record TimeSlot(
        TimeFormat starts_at,
        TimeFormat ends_at,
        String duration,
        Price price,
        String composite_key,
        long timestamp,
        Object booking,
        ActionToShow action_to_show,
        String category_slug,
        String date,
        String venue_slug,
        String location,
        int spaces,
        String name,
        boolean allows_anonymous_bookings
    ) {}

    public record TimeFormat(
        String format_12_hour,
        String format_24_hour
    ) {}

    public record Price(
        boolean is_estimated,
        String formatted_amount
    ) {}

    public record PriceNew(
        boolean benefit_applied,
        boolean package_applied,
        String formatted,
        int raw
    ) {}

    public record ActionToShow(
        String status,
        String reason
    ) {}

    /** Response from the slots endpoint containing individual court details. */
    public record SlotsResponse(
        List<CourtSlot> data
    ) {}

    /**
     * An individual court/resource available for booking.
     *
     * @param id                        unique identifier for this court slot, used in {@link #addToCart}
     * @param name                      activity name
     * @param category_slug             activity category identifier
     * @param duration                  duration string (e.g., "40min")
     * @param location                  court location details (name, slug, etc.)
     * @param slot_display_location     human-readable court display string
     * @param price                     pricing information
     * @param starts_at                 slot start time
     * @param ends_at                   slot end time
     * @param last_bookable_at          latest time to book
     * @param venue_name                human-readable venue name
     * @param pricing_option_id         pricing option ID, used in {@link #addToCart}
     * @param cart_type                 cart item type (typically "activity")
     * @param composite_key             parent time slot's composite key
     * @param bookings_count            number of existing bookings
     * @param spaces                    available spaces (typically 1 for a court)
     * @param capacity                  total capacity
     * @param action_to_show            booking status ("BOOK" if available)
     * @param waitlist_id               waitlist identifier if applicable
     * @param benefit_available         benefit that can be applied (e.g., "Daily Racquets")
     * @param root_activity_category    nested activity category details
     * @param date                      date information object
     * @param instructors               list of instructors
     * @param pre_booking_notice        pre-booking notice text
     * @param restrictions              booking restriction details
     * @param has_pre_purchase_restrictions whether pre-purchase restrictions apply
     * @param requires_induction        whether induction is required
     * @param restriction_ids           list of restriction IDs
     * @param tags                      activity tags
     * @param allows_anonymous_bookings whether anonymous booking is permitted
     */
    public record CourtSlot(
        String id,
        String name,
        String category_slug,
        String duration,
        Location location,
        String slot_display_location,
        SlotPrice price,
        TimeFormat starts_at,
        TimeFormat ends_at,
        TimeFormat last_bookable_at,
        String venue_name,
        int pricing_option_id,
        String cart_type,
        String composite_key,
        int bookings_count,
        int spaces,
        int capacity,
        ActionToShow action_to_show,
        String waitlist_id,
        String benefit_available,
        RootActivityCategory root_activity_category,
        SlotDate date,
        List<Object> instructors,
        String pre_booking_notice,
        Restrictions restrictions,
        boolean has_pre_purchase_restrictions,
        boolean requires_induction,
        List<Object> restriction_ids,
        List<Object> tags,
        boolean allows_anonymous_bookings
    ) {}

    public record Location(
        String id,
        String name,
        String type,
        String slug,
        long venue_id,
        String venue_slug
    ) {}

    public record RootActivityCategory(
        boolean v2,
        String id,
        String v2Id,
        String name,
        String slug,
        String v2_slug,
        String v1_slug,
        String path,
        Object v1_type,
        Object v2_type,
        String allocation_strategy,
        String image,
        String parent_slug,
        boolean has_children,
        boolean is_root
    ) {}

    public record SlotDate(
        String raw,
        String raw_pretty,
        String day_pretty,
        String date_pretty,
        String full_date_pretty,
        String full_date,
        String difference,
        String tz
    ) {}

    public record Restrictions(
        Object pre_waiver,
        Object pre_induction,
        Object criteria
    ) {}

    public record SlotPrice(
        boolean benefit_applied,
        boolean package_applied,
        String formatted,
        int raw
    ) {}

    /**
     * Response from the cart/add endpoint.
     *
     * @param message error message if request failed, null on success
     * @param data    cart details including items, total, and available credits
     * @param status  application-level status code for errors (e.g., 404, 409), null on success
     */
    public record CartResponse(
        String message,
        Object data,
        Integer status
    ) {}

    /** Response from GET /api/activities/cart. */
    public record CartDetailsResponse(CartDetails data) {}

    /**
     * Cart contents. {@code item_count} is a nullable Integer so that a malformed cart
     * response with a missing count is distinguishable from a genuinely empty cart —
     * Jackson's primitive default of 0 must never make a broken cart look empty.
     */
    public record CartDetails(
        long id,
        String source,
        int total,
        String formattedTotal,
        Integer item_count,
        List<CartItem> items,
        String itemHash
    ) {}

    public record CartItem(
        long id,
        String name,
        CartItemPrice price,
        CartableResource cartable_resource
    ) {}

    /**
     * The booked resource attached to a cart item, carrying the identity fields needed to
     * verify the cart holds exactly the selected court before checkout.
     */
    public record CartableResource(
        Location location,
        SlotDate date,
        TimeFormat starts_at,
        TimeFormat ends_at
    ) {}

    public record CartItemPrice(
        String benefit_applied,
        boolean package_applied,
        String formatted,
        int raw
    ) {}

    /** Response from POST /api/checkout/complete. */
    public record CheckoutResponse(
        long complete_order_id,
        List<Object> information_cards
    ) {}
}
