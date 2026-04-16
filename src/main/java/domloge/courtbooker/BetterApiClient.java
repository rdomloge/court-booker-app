package domloge.courtbooker;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.LocalDate;
import java.util.List;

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
 * @see <a href="https://bookings.better.org.uk">Better Bookings Website</a>
 */
@Service
public class BetterApiClient {

    private static final Logger logger = LoggerFactory.getLogger(BetterApiClient.class);

    private static final String BASE_URL = "https://better-admin.org.uk/api";
    private static final String LOGIN_URL = BASE_URL + "/auth/customer/login";
    private static final String AVAILABILITY_URL = BASE_URL + "/activities/venue/%s/activity/%s/times?date=%s";
    private static final String SLOTS_URL = BASE_URL + "/activities/venue/%s/activity/%s/slots?date=%s&start_time=%s&end_time=%s&composite_key=%s";
    private static final String CART_ADD_URL = BASE_URL + "/activities/cart/add";
    private static final String CART_URL = BASE_URL + "/activities/cart";
    private static final String CHECKOUT_URL = BASE_URL + "/checkout/complete";

    private final HttpClient httpClient;
    private final ObjectMapper objectMapper;
    private String authToken;

    /**
     * Creates a new BetterApiClient with default HTTP client and JSON mapper configuration.
     */
    public BetterApiClient() {
        this.httpClient = HttpClient.newHttpClient();
        this.objectMapper = new ObjectMapper();
        this.objectMapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    }

    /**
     * Authenticates with the Better API and stores the session token.
     *
     * <p>On successful login, the auth token is stored internally and used for
     * subsequent authenticated requests (e.g., {@link #addToCart}).</p>
     *
     * @param username the user's email address
     * @param password the user's password
     * @return the login response containing user details and token on success
     * @throws Exception if the HTTP request fails or response cannot be parsed
     */
    public LoginResponse login(String username, String password) throws Exception {
        String jsonPayload = String.format("{\"username\":\"%s\",\"password\":\"%s\"}", username, password);

        logger.debug("POST to: {}", LOGIN_URL);
        logger.debug("Payload: {}", jsonPayload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(LOGIN_URL))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/")
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        logger.debug("Response status: {}", response.statusCode());
        logger.debug("Response body: {}", response.body());

        LoginResponse loginResponse = objectMapper.readValue(response.body(), LoginResponse.class);

        if (loginResponse != null && "success".equals(loginResponse.status())) {
            this.authToken = loginResponse.token();
        }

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
     * @param venue    the venue slug (e.g., "basingstoke-sports-centre")
     * @param activity the activity slug (e.g., "badminton-40min")
     * @param date     the date to check availability for
     * @return response containing list of available time slots
     * @throws Exception if the HTTP request fails or response cannot be parsed
     */
    public AvailabilityResponse getAvailability(String venue, String activity, LocalDate date) throws Exception {
        String url = String.format(AVAILABILITY_URL, venue, activity, date.toString());

        logger.debug("GET: {}", url);

        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/")
            .GET();

        if (authToken != null) {
            builder.header("Authorization", "Bearer " + authToken);
        }

        HttpRequest request = builder.build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        logger.debug("Response status: {}", response.statusCode());
        logger.debug("Response body: {}", response.body());

        return objectMapper.readValue(response.body(), AvailabilityResponse.class);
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
     * @throws Exception if the HTTP request fails or response cannot be parsed
     */
    public SlotsResponse getSlots(String venue, String activity, String date, String startTime, String endTime, String compositeKey) throws Exception {
        String url = String.format(SLOTS_URL, venue, activity, date, startTime, endTime, compositeKey);

        logger.debug("GET: {}", url);

        HttpRequest.Builder builder = HttpRequest.newBuilder()
            .uri(URI.create(url))
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/")
            .GET();

        if (authToken != null) {
            builder.header("Authorization", "Bearer " + authToken);
        }

        HttpRequest request = builder.build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        logger.debug("Response status: {}", response.statusCode());
        logger.debug("Response body: {}", response.body());

        return objectMapper.readValue(response.body(), SlotsResponse.class);
    }

    /**
     * Adds a court booking to the shopping cart.
     *
     * <p>This is the third step in the booking flow. Requires prior authentication via
     * {@link #login}. After adding to cart, the booking must be confirmed/checked out
     * separately to complete the reservation.</p>
     *
     * <p>Requires authentication.</p>
     *
     * @param slot the court slot to book, obtained from {@link #getSlots}
     * @return response containing cart details including item count and total price
     * @throws IllegalStateException if not logged in (call {@link #login} first)
     * @throws Exception if the HTTP request fails or response cannot be parsed
     */
    public CartResponse addToCart(CourtSlot slot) throws Exception {
        if (authToken == null) {
            throw new IllegalStateException("Must be logged in to add to cart");
        }

        String jsonPayload = String.format(
            "{\"items\":[{\"id\":%d,\"type\":\"activity\",\"pricing_option_id\":%d,\"apply_benefit\":true,\"activity_restriction_ids\":[]}],\"membership_user_id\":null,\"selected_user_id\":null}",
            slot.id(),
            slot.pricing_option_id()
        );

        logger.debug("POST to: {}", CART_ADD_URL);
        logger.debug("Payload: {}", jsonPayload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(CART_ADD_URL))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer " + authToken)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/")
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        logger.debug("Response status: {}", response.statusCode());
        logger.debug("Response body: {}", response.body());

        return objectMapper.readValue(response.body(), CartResponse.class);
    }

    /**
     * Fetches the current cart contents for verification before checkout.
     *
     * <p>Requires authentication.</p>
     *
     * @return the cart details including items and itemHash
     * @throws IllegalStateException if not logged in
     * @throws Exception if the HTTP request fails or response cannot be parsed
     */
    public CartDetailsResponse getCart() throws Exception {
        if (authToken == null) {
            throw new IllegalStateException("Must be logged in to get cart");
        }

        logger.debug("GET: {}", CART_URL);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(CART_URL))
            .header("Accept", "application/json")
            .header("Authorization", "Bearer " + authToken)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/")
            .GET()
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        logger.debug("Response status: {}", response.statusCode());
        logger.debug("Response body: {}", response.body());

        return objectMapper.readValue(response.body(), CartDetailsResponse.class);
    }

    /**
     * Completes the checkout process.
     *
     * <p>Requires authentication.</p>
     *
     * @param itemHash the itemHash from the cart response
     * @return the checkout response containing the order ID
     * @throws IllegalStateException if not logged in
     * @throws Exception if the HTTP request fails or response cannot be parsed
     */
    public CheckoutResponse completeCheckout(String itemHash) throws Exception {
        if (authToken == null) {
            throw new IllegalStateException("Must be logged in to checkout");
        }

        String jsonPayload = String.format(
            "{\"completed_waivers\":[],\"payments\":[],\"selected_user_id\":null,\"source\":\"activity-booking\",\"terms\":[1],\"item_hash\":\"%s\"}",
            itemHash
        );

        logger.debug("POST to: {}", CHECKOUT_URL);
        logger.debug("Payload: {}", jsonPayload);

        HttpRequest request = HttpRequest.newBuilder()
            .uri(URI.create(CHECKOUT_URL))
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .header("Authorization", "Bearer " + authToken)
            .header("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36")
            .header("Origin", "https://bookings.better.org.uk")
            .header("Referer", "https://bookings.better.org.uk/")
            .POST(HttpRequest.BodyPublishers.ofString(jsonPayload))
            .build();

        HttpResponse<String> response = httpClient.send(request, HttpResponse.BodyHandlers.ofString());

        logger.debug("Response status: {}", response.statusCode());
        logger.debug("Response body: {}", response.body());

        return objectMapper.readValue(response.body(), CheckoutResponse.class);
    }

    /**
     * Verifies the cart contents match expectations, then completes checkout.
     *
     * @param expectedBenefit the expected benefit_applied string (e.g., "Daily Racquets")
     * @param expectedRawPrice the expected raw price value (e.g., 0)
     * @param log the run log to append progress to
     * @return the checkout response
     * @throws Exception if verification fails or the HTTP requests fail
     */
    public CheckoutResponse checkout(String expectedBenefit, int expectedRawPrice, RunLog log) throws Exception {
        log.append("\n=== Fetching cart for verification ===");
        CartDetailsResponse cart = getCart();

        if (cart.data().items() == null || cart.data().items().isEmpty()) {
            throw new RuntimeException("Cart is empty - nothing to checkout");
        }

        for (CartItem item : cart.data().items()) {
            if (!expectedBenefit.equals(item.price().benefit_applied())) {
                throw new RuntimeException(String.format(
                    "Cart verification failed: expected benefit '%s' but got '%s' for item: %s",
                    expectedBenefit, item.price().benefit_applied(), item.name()));
            }
            if (item.price().raw() != expectedRawPrice) {
                throw new RuntimeException(String.format(
                    "Cart verification failed: expected raw price %d but got %d for item: %s",
                    expectedRawPrice, item.price().raw(), item.name()));
            }
            log.appendf("  Verified: %s | benefit=%s | raw=%d", item.name(), item.price().benefit_applied(), item.price().raw());
        }

        String itemHash = cart.data().itemHash();
        log.append("Item hash: " + itemHash);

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
     * @param id                unique identifier for this court slot, used in {@link #addToCart}
     * @param name              activity name
     * @param category_slug     activity category identifier
     * @param duration          duration string (e.g., "40min")
     * @param location          court location details (name, slug, etc.)
     * @param price             pricing information
     * @param starts_at         slot start time
     * @param ends_at           slot end time
     * @param venue_name        human-readable venue name
     * @param pricing_option_id pricing option ID, used in {@link #addToCart}
     * @param cart_type         cart item type (typically "activity")
     * @param composite_key     parent time slot's composite key
     * @param spaces            available spaces (typically 1 for a court)
     * @param capacity          total capacity
     * @param action_to_show    booking status ("BOOK" if available)
     */
    public record CourtSlot(
        long id,
        String name,
        String category_slug,
        String duration,
        Location location,
        SlotPrice price,
        TimeFormat starts_at,
        TimeFormat ends_at,
        String venue_name,
        int pricing_option_id,
        String cart_type,
        String composite_key,
        int spaces,
        int capacity,
        ActionToShow action_to_show
    ) {}

    public record Location(
        String id,
        String name,
        String type,
        String slug,
        long venue_id,
        String venue_slug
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
     * @param status  HTTP-like status code for errors (e.g., 401, 404), null on success
     */
    public record CartResponse(
        String message,
        Object data,
        Integer status
    ) {}

    /** Response from GET /api/activities/cart. */
    public record CartDetailsResponse(CartDetails data) {}

    public record CartDetails(
        long id,
        String source,
        int total,
        String formattedTotal,
        int item_count,
        List<CartItem> items,
        String itemHash
    ) {}

    public record CartItem(
        long id,
        String name,
        CartItemPrice price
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
        List<Object> informational_cards
    ) {}
}
