package domloge.courtbooker;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.client.WireMock;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;

import static com.github.tomakehurst.wiremock.client.WireMock.*;
import static org.junit.jupiter.api.Assertions.*;

public class BetterApiClientTest {

    private WireMockServer wireMockServer;

    @BeforeEach
    void setUp() {
        wireMockServer = new WireMockServer(0);
        wireMockServer.start();
        WireMock.configureFor("localhost", wireMockServer.port());
    }

    @AfterEach
    void tearDown() {
        if (wireMockServer != null) {
            wireMockServer.stop();
        }
    }

    private String baseUrl() {
        return "http://localhost:" + wireMockServer.port();
    }

    private BetterApiClient createClient() {
        return createClient(3);
    }

    private BetterApiClient createClient(int maxRetries) {
        return new BetterApiClient(baseUrl(), maxRetries,
            Duration.ofSeconds(2), Duration.ofSeconds(2), Duration.ZERO);
    }

    /** Client whose per-request timeout is far shorter than the stubbed response delay. */
    private BetterApiClient createShortTimeoutClient() {
        return new BetterApiClient(baseUrl(), 1,
            Duration.ofSeconds(2), Duration.ofMillis(250), Duration.ZERO);
    }

    private static final String LOGIN_SUCCESS_BODY = """
        {
            "status": "success",
            "user": {
                "first_name": "John",
                "last_name": "Doe",
                "email": "test@example.com",
                "reference": "REF123",
                "id": 12345,
                "uuid": "uuid-12345"
            },
            "token": "test-auth-token-abc123"
        }
        """;

    private void stubSuccessfulLogin() {
        WireMock.stubFor(post(urlEqualTo("/auth/customer/login"))
            .willReturn(aResponse()
                .withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody(LOGIN_SUCCESS_BODY)));
    }

    /**
     * The selected-court fixture mirrors the real structure in SLOTS_RESPONSE.json and
     * matches the cart resource in CART_EXAMPLE_RESPONSE.json: location 5232
     * (Sports Hall Court 4), 2026-04-18 09:00-09:40.
     */
    private static BetterApiClient.CourtSlot selectedCourt() {
        return courtWithIdentity("5232", "2026-04-18", "09:00", "09:40");
    }

    private static BetterApiClient.CourtSlot courtWithIdentity(String locationId, String rawDate, String start, String end) {
        return new BetterApiClient.CourtSlot(
            "AQGdhcNAN_70tzhG4uZ8v1cEiJjllogh4A",
            "Badminton 40min",
            "badminton-40min",
            "40min",
            new BetterApiClient.Location(locationId, "Sports Hall Court 4", "resource", "sports-hall-court-4", 90274, "basingstoke-sports-centre"),
            "Sports Hall Court 4",
            new BetterApiClient.SlotPrice(true, false, "£0.00", 0),
            new BetterApiClient.TimeFormat("9:00am", start),
            new BetterApiClient.TimeFormat("9:40am", end),
            new BetterApiClient.TimeFormat("9:10am", "09:10"),
            "Basingstoke Sports Centre",
            993,
            "purchasableOccurrence",
            "44d34d97",
            0,
            1,
            1,
            new BetterApiClient.ActionToShow("BOOK", null),
            null,
            "Daily Racquets",
            null,
            new BetterApiClient.SlotDate(rawDate, "18/04/2026", "Sat", "18 Apr", "Sat 18 April 2026", "18 April 2026", "4 days from now", "Europe/London"),
            List.of(),
            null,
            new BetterApiClient.Restrictions(null, null, null),
            false,
            false,
            List.of(),
            List.of(),
            false
        );
    }

    /** Cart body built from the sanitized real structure in CART_EXAMPLE_RESPONSE.json. */
    private static String cartBody(int itemCount, String itemsJson, String itemHash) {
        return """
            {
                "data": {
                    "id": 112086926,
                    "source": "activity-booking",
                    "total": 0,
                    "formattedTotal": "\\u00a30.00",
                    "item_count": %d,
                    "items": [%s],
                    "uuid": "53f20a9a-28b1-4206-9bd6-930aa34e6053",
                    "itemHash": %s
                }
            }
            """.formatted(itemCount, itemsJson, itemHash == null ? "null" : "\"" + itemHash + "\"");
    }

    private static String cartItemJson(String locationId, String rawDate, String start, String end, String benefit, int raw) {
        return """
            {
                "id": 144193235,
                "cartable_id": 89641839,
                "cartable_type": "activity",
                "name": "Badminton 40min (Sat 18 Apr - 09:00)",
                "price": {
                    "benefit_applied": "%s",
                    "package_applied": false,
                    "formatted": "\\u00a30.00",
                    "raw": %d
                },
                "cartable_resource": {
                    "id": 89641839,
                    "name": "Badminton 40min",
                    "duration": "40min",
                    "venue_name": "Basingstoke Sports Centre",
                    "location": {
                        "id": "%s",
                        "name": "Sports Hall Court 4",
                        "type": "resource",
                        "slug": "sports-hall-court-4",
                        "venue_id": 90274,
                        "venue_slug": "basingstoke-sports-centre"
                    },
                    "date": {
                        "raw": "%s",
                        "raw_pretty": "18/04/2026",
                        "day_pretty": "Sat",
                        "date_pretty": "18 Apr",
                        "full_date_pretty": "Sat 18 April 2026",
                        "full_date": "18 April 2026",
                        "difference": "4 days from now",
                        "tz": "Europe/London"
                    },
                    "starts_at": {
                        "format_12_hour": "9:00am",
                        "format_24_hour": "%s"
                    },
                    "ends_at": {
                        "format_12_hour": "9:40am",
                        "format_24_hour": "%s"
                    }
                },
                "quantity": 1,
                "max_quantity": 1
            }
            """.formatted(benefit, raw, locationId, rawDate, start, end);
    }

    private static String matchingCartBody() {
        return cartBody(1, cartItemJson("5232", "2026-04-18", "09:00", "09:40", "Daily Racquets", 0), "MTQ0MTkzMjM1");
    }

    @Nested
    class LoginTests {

        @Test
        void login_success() throws Exception {
            WireMock.stubFor(post(urlEqualTo("/auth/customer/login"))
                .withRequestBody(containing("\"username\":\"test@example.com\""))
                .withRequestBody(containing("\"password\":\"secret123\""))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(LOGIN_SUCCESS_BODY)));

            BetterApiClient client = createClient();
            BetterApiClient.LoginResponse response = client.login("test@example.com", "secret123");

            assertNotNull(response);
            assertEquals("success", response.status());
            assertNotNull(response.user());
            assertEquals("John", response.user().first_name());
            assertEquals("test-auth-token-abc123", client.getAuthToken());
            assertTrue(client.isAuthenticated());
        }

        @Test
        void login_http401_throwsBetterApiExceptionAndClearsToken() throws Exception {
            WireMock.stubFor(post(urlEqualTo("/auth/customer/login")).inScenario("token-clearing")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(LOGIN_SUCCESS_BODY))
                .willSetStateTo("second-login"));
            WireMock.stubFor(post(urlEqualTo("/auth/customer/login")).inScenario("token-clearing")
                .whenScenarioStateIs("second-login")
                .willReturn(aResponse()
                    .withStatus(401)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"status\":\"error\",\"message\":\"Invalid credentials\"}")));

            BetterApiClient client = createClient();
            client.login("test@example.com", "secret123");
            assertEquals("test-auth-token-abc123", client.getAuthToken());

            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.login("test@example.com", "wrong"));

            assertTrue(exception.hasStatus(401));
            assertEquals("login", exception.getOperation());
            assertNull(client.getAuthToken());
            assertFalse(client.isAuthenticated());
        }

        @Test
        void login_nonSuccessBodyWithHttp200_throwsBetterApiException() {
            WireMock.stubFor(post(urlEqualTo("/auth/customer/login"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"status\":\"error\",\"message\":\"Invalid credentials\"}")));

            BetterApiClient client = createClient();
            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.login("wrong@example.com", "wrongpassword"));

            assertEquals("login", exception.getOperation());
            assertNull(client.getAuthToken());
            assertFalse(client.isAuthenticated());
        }

        @Test
        void login_transportFailure_retriesAndFails() {
            WireMock.stubFor(post(urlEqualTo("/auth/customer/login"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.RANDOM_DATA_THEN_CLOSE)));

            BetterApiClient client = createClient(3);

            assertThrows(IOException.class, () -> client.login("test@example.com", "password"));
            WireMock.verify(3, postRequestedFor(urlEqualTo("/auth/customer/login")));
        }
    }

    @Nested
    class GetAvailabilityTests {

        private static final String AVAILABILITY_BODY = """
            {
                "data": [
                    {
                        "starts_at": { "format_12_hour": "7:00pm", "format_24_hour": "19:00" },
                        "ends_at": { "format_12_hour": "7:40pm", "format_24_hour": "19:40" },
                        "duration": "40min",
                        "price": { "is_estimated": false, "formatted_amount": "£5.00" },
                        "composite_key": "slot-composite-key-123",
                        "timestamp": 1750452000,
                        "booking": null,
                        "action_to_show": { "status": "BOOK", "reason": null },
                        "category_slug": "badminton",
                        "date": "2026-06-20",
                        "venue_slug": "basingstoke-sports-centre",
                        "location": "Court 1",
                        "spaces": 2,
                        "name": "Badminton",
                        "allows_anonymous_bookings": true
                    }
                ]
            }
            """;

        @Test
        void getAvailability_success() throws Exception {
            String venue = "basingstoke-sports-centre";
            String activity = "badminton-40min";
            LocalDate date = LocalDate.of(2026, 6, 20);

            WireMock.stubFor(get(urlEqualTo("/activities/venue/" + venue + "/activity/" + activity + "/v2/times?date=2026-06-20"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(AVAILABILITY_BODY)));

            BetterApiClient client = createClient();
            BetterApiClient.AvailabilityResponse response = client.getAvailability(venue, activity, date);

            assertNotNull(response);
            assertNotNull(response.data());
            assertEquals(1, response.data().size());

            BetterApiClient.TimeSlot slot = response.data().get(0);
            assertEquals("19:00", slot.starts_at().format_24_hour());
            assertEquals("19:40", slot.ends_at().format_24_hour());
            assertEquals("40min", slot.duration());
            assertEquals("slot-composite-key-123", slot.composite_key());
            assertEquals("BOOK", slot.action_to_show().status());
        }

        @Test
        void getAvailability_emptyResults() throws Exception {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"data\": []}")));

            BetterApiClient client = createClient();
            BetterApiClient.AvailabilityResponse response = client.getAvailability("venue", "activity", LocalDate.now());

            assertNotNull(response);
            assertNotNull(response.data());
            assertTrue(response.data().isEmpty());
        }

        @Test
        void getAvailability_http422_throwsTypedExceptionWithoutGenericRetries() {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*"))
                .willReturn(aResponse()
                    .withStatus(422)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"message\":\"The date should be within the valid days you are able to view\"}")));

            BetterApiClient client = createClient(3);
            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.getAvailability("venue", "activity", LocalDate.now().plusDays(30)));

            assertTrue(exception.hasStatus(422));
            assertEquals("availability", exception.getOperation());
            WireMock.verify(1, getRequestedFor(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*")));
        }

        @Test
        void getAvailability_http500_retriesSafeRequestThenSucceeds() throws Exception {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*"))
                .inScenario("recover-500")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("recovered"));
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*"))
                .inScenario("recover-500")
                .whenScenarioStateIs("recovered")
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"data\": []}")));

            BetterApiClient client = createClient(3);
            BetterApiClient.AvailabilityResponse response = client.getAvailability("venue", "activity", LocalDate.now());

            assertNotNull(response.data());
            WireMock.verify(2, getRequestedFor(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*")));
        }

        @Test
        void getAvailability_delayedResponse_exceedsRequestTimeout() {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"data\": []}")
                    .withFixedDelay(1500)));

            BetterApiClient client = createShortTimeoutClient();

            assertThrows(IOException.class, () -> client.getAvailability("venue", "activity", LocalDate.now()));
        }

        @Test
        void getAvailability_transportFailure_retriesAndFails() {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.RANDOM_DATA_THEN_CLOSE)));

            BetterApiClient client = createClient(2);

            assertThrows(IOException.class, () -> client.getAvailability("venue", "activity", LocalDate.now()));
            WireMock.verify(2, getRequestedFor(urlMatching("/activities/venue/.*/activity/.*/v2/times\\?date=.*")));
        }
    }

    @Nested
    class GetSlotsTests {

        @Test
        void getSlots_success() throws Exception {
            String venue = "basingstoke-sports-centre";
            String activity = "badminton-40min";
            String date = "2026-06-20";
            String startTime = "19:00";
            String endTime = "19:40";
            String compositeKey = "slot-composite-key-123";

            WireMock.stubFor(get(urlEqualTo("/activities/venue/" + venue + "/activity/" + activity + "/v2/slots?" +
                "date=" + date + "&start_time=" + startTime + "&end_time=" + endTime + "&composite_key=" + compositeKey))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""
                        {
                            "data": [
                                {
                                    "id": "court-1-slot-123",
                                    "name": "Badminton",
                                    "category_slug": "badminton",
                                    "duration": "40min",
                                    "location": {
                                        "id": "court-1",
                                        "name": "Court 1",
                                        "type": "court",
                                        "slug": "court-1",
                                        "venue_id": 1,
                                        "venue_slug": "basingstoke-sports-centre"
                                    },
                                    "slot_display_location": "Court 1",
                                    "price": {
                                        "benefit_applied": false,
                                        "package_applied": false,
                                        "formatted": "£5.00",
                                        "raw": 500
                                    },
                                    "starts_at": { "format_12_hour": "7:00pm", "format_24_hour": "19:00" },
                                    "ends_at": { "format_12_hour": "7:40pm", "format_24_hour": "19:40" },
                                    "last_bookable_at": { "format_12_hour": "6:50pm", "format_24_hour": "18:50" },
                                    "venue_name": "Basingstoke Sports Centre",
                                    "pricing_option_id": 1,
                                    "cart_type": "activity",
                                    "composite_key": "slot-composite-key-123",
                                    "bookings_count": 0,
                                    "spaces": 1,
                                    "capacity": 1,
                                    "action_to_show": { "status": "BOOK", "reason": null },
                                    "benefit_available": "Daily Racquets",
                                    "allows_anonymous_bookings": true
                                }
                            ]
                        }
                        """)));

            BetterApiClient client = createClient();
            BetterApiClient.SlotsResponse response = client.getSlots(venue, activity, date, startTime, endTime, compositeKey);

            assertNotNull(response);
            assertNotNull(response.data());
            assertEquals(1, response.data().size());

            BetterApiClient.CourtSlot slot = response.data().get(0);
            assertEquals("court-1-slot-123", slot.id());
            assertEquals("Court 1", slot.location().name());
            assertEquals(500, slot.price().raw());
            assertEquals("Daily Racquets", slot.benefit_available());
        }

        @Test
        void getSlots_withAuthToken_includesAuthorizationHeader() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/slots.*"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"data\":[]}")));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");
            client.getSlots("venue", "activity", "2026-06-20", "19:00", "19:40", "slot-key");

            WireMock.verify(getRequestedFor(urlMatching("/activities/venue/.*/activity/.*/v2/slots.*"))
                .withHeader("Authorization", containing("Bearer ")));
        }

        @Test
        void getSlots_http409_throwsBetterApiException() {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/slots.*"))
                .willReturn(aResponse()
                    .withStatus(409)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"message\":\"conflict\"}")));

            BetterApiClient client = createClient();
            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.getSlots("venue", "activity", "2026-06-20", "19:00", "19:40", "key"));

            assertTrue(exception.hasStatus(409));
            assertEquals("slots", exception.getOperation());
        }

        @Test
        void getSlots_delayedResponse_exceedsRequestTimeout() {
            WireMock.stubFor(get(urlMatching("/activities/venue/.*/activity/.*/v2/slots.*"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"data\":[]}")
                    .withFixedDelay(1500)));

            BetterApiClient client = createShortTimeoutClient();

            assertThrows(IOException.class,
                () -> client.getSlots("venue", "activity", "2026-06-20", "19:00", "19:40", "key"));
        }
    }

    @Nested
    class AddToCartTests {

        @Test
        void addToCart_success() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(post(urlEqualTo("/activities/cart/add"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""
                        {
                            "message": null,
                            "data": {
                                "id": 456,
                                "total": 0,
                                "formattedTotal": "£0.00",
                                "item_count": 1
                            },
                            "status": null
                        }
                        """)));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiClient.CartResponse response = client.addToCart(selectedCourt());

            assertNotNull(response);
            assertNull(response.message());
            assertNotNull(response.data());
        }

        @Test
        void addToCart_notAuthenticated_throwsException() {
            BetterApiClient client = createClient();

            IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> client.addToCart(selectedCourt()));

            assertEquals("Must be logged in to add to cart", exception.getMessage());
        }

        @Test
        void addToCart_http409_throwsFatalBetterApiExceptionWithoutRetry() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(post(urlEqualTo("/activities/cart/add"))
                .willReturn(aResponse()
                    .withStatus(409)
                    .withHeader("Content-Type", "application/json")
                    .withBody("{\"message\":\"conflict\"}")));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.addToCart(selectedCourt()));

            assertTrue(exception.hasStatus(409));
            WireMock.verify(1, postRequestedFor(urlEqualTo("/activities/cart/add")));
        }

        @Test
        void addToCart_embedded404WithUnavailableShape_throwsCourtUnavailableException() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(post(urlEqualTo("/activities/cart/add"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""
                        {
                            "message": "This occurrence is no longer available",
                            "data": null,
                            "status": 404
                        }
                        """)));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            CourtUnavailableException exception = assertThrows(CourtUnavailableException.class,
                () -> client.addToCart(selectedCourt()));

            assertEquals(404, exception.getEmbeddedStatus());
        }

        @Test
        void addToCart_embedded404WithData_doesNotPermitFallback() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(post(urlEqualTo("/activities/cart/add"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""
                        {
                            "message": "This occurrence is no longer available",
                            "data": { "id": 456 },
                            "status": 404
                        }
                        """)));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            assertThrows(BetterApiException.class, () -> client.addToCart(selectedCourt()));
        }

        @Test
        void addToCart_transportFailure_sendsPostExactlyOnce() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(post(urlEqualTo("/activities/cart/add"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.RANDOM_DATA_THEN_CLOSE)));

            BetterApiClient client = createClient(3);
            client.login("user@example.com", "password");

            assertThrows(IOException.class, () -> client.addToCart(selectedCourt()));
            WireMock.verify(1, postRequestedFor(urlEqualTo("/activities/cart/add")));
        }
    }

    @Nested
    class GetCartTests {

        @Test
        void getCart_success() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(matchingCartBody())));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiClient.CartDetailsResponse response = client.getCart();

            assertNotNull(response);
            assertNotNull(response.data());
            assertEquals(1, response.data().item_count());
            assertEquals("MTQ0MTkzMjM1", response.data().itemHash());
            assertEquals(1, response.data().items().size());

            BetterApiClient.CartItem item = response.data().items().get(0);
            assertEquals("Daily Racquets", item.price().benefit_applied());
            assertNotNull(item.cartable_resource());
            assertEquals("5232", item.cartable_resource().location().id());
            assertEquals("2026-04-18", item.cartable_resource().date().raw());
            assertEquals("09:00", item.cartable_resource().starts_at().format_24_hour());
            assertEquals("09:40", item.cartable_resource().ends_at().format_24_hour());
        }

        @Test
        void getCart_notAuthenticated_throwsException() {
            BetterApiClient client = createClient();

            IllegalStateException exception = assertThrows(IllegalStateException.class, client::getCart);

            assertEquals("Must be logged in to get cart", exception.getMessage());
        }

        @Test
        void getCart_http500_retriesSafeRequest() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .inScenario("cart-500")
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
                .willSetStateTo("recovered"));
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .inScenario("cart-500")
                .whenScenarioStateIs("recovered")
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(cartBody(0, "", null))));

            BetterApiClient client = createClient(3);
            client.login("user@example.com", "password");

            BetterApiClient.CartDetailsResponse response = client.getCart();

            assertEquals(0, response.data().item_count());
            WireMock.verify(2, getRequestedFor(urlEqualTo("/activities/cart")));
        }

        @Test
        void getCart_itemCountMissing_preservesNullInsteadOfAssumingZero() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""
                        {
                            "data": {
                                "id": 112086926,
                                "source": "activity-booking",
                                "total": 0,
                                "formattedTotal": "£0.00",
                                "items": [],
                                "itemHash": null
                            }
                        }
                        """)));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiClient.CartDetailsResponse response = client.getCart();

            assertNull(response.data().item_count());
        }
    }

    @Nested
    class CheckoutTests {

        private void stubCheckoutComplete() {
            WireMock.stubFor(post(urlEqualTo("/checkout/complete"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody("""
                        {
                            "complete_order_id": 987654,
                            "information_cards": []
                        }
                        """)));
        }

        @Test
        void completeCheckout_success() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiClient.CheckoutResponse response = client.completeCheckout("cart-item-hash-123");

            assertNotNull(response);
            assertEquals(987654, response.complete_order_id());
            assertNotNull(response.information_cards());
        }

        @Test
        void completeCheckout_notAuthenticated_throwsException() {
            BetterApiClient client = createClient();

            IllegalStateException exception = assertThrows(IllegalStateException.class,
                () -> client.completeCheckout("hash"));

            assertEquals("Must be logged in to checkout", exception.getMessage());
        }

        @Test
        void completeCheckout_transportFailure_sendsPostExactlyOnce() throws Exception {
            stubSuccessfulLogin();
            WireMock.stubFor(post(urlEqualTo("/checkout/complete"))
                .willReturn(aResponse().withFault(com.github.tomakehurst.wiremock.http.Fault.RANDOM_DATA_THEN_CLOSE)));

            BetterApiClient client = createClient(3);
            client.login("user@example.com", "password");

            assertThrows(IOException.class, () -> client.completeCheckout("hash"));
            WireMock.verify(1, postRequestedFor(urlEqualTo("/checkout/complete")));
        }

        @Test
        void checkout_cartResourceMatchesLocationDateAndTime_sendsCheckoutPost() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(matchingCartBody())));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            RunLog log = new RunLog();
            BetterApiClient.CheckoutResponse response = client.checkout("Daily Racquets", 0, selectedCourt(), log);

            assertEquals(987654, response.complete_order_id());
            WireMock.verify(1, postRequestedFor(urlEqualTo("/checkout/complete")));
            assertFalse(log.toString().contains("MTQ0MTkzMjM1"), "cart item hash must never be logged");
        }

        @Test
        void checkout_multipleItemsPresent_doesNotSendCheckoutPost() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();
            String twoItems = cartItemJson("5232", "2026-04-18", "09:00", "09:40", "Daily Racquets", 0)
                + "," + cartItemJson("5232", "2026-04-18", "09:40", "10:20", "Daily Racquets", 0);
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(cartBody(2, twoItems, "MTQ0MTkzMjM1"))));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, selectedCourt(), new RunLog()));
            WireMock.verify(0, postRequestedFor(urlEqualTo("/checkout/complete")));
        }

        @Test
        void checkout_cartResourceDoesNotMatchSelectedCourt_doesNotSendCheckoutPost() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(matchingCartBody())));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiClient.CourtSlot differentLocation = courtWithIdentity("5230", "2026-04-18", "09:00", "09:40");
            assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, differentLocation, new RunLog()));

            BetterApiClient.CourtSlot differentDate = courtWithIdentity("5232", "2026-04-25", "09:00", "09:40");
            assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, differentDate, new RunLog()));

            BetterApiClient.CourtSlot differentStart = courtWithIdentity("5232", "2026-04-18", "09:40", "10:20");
            assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, differentStart, new RunLog()));

            WireMock.verify(0, postRequestedFor(urlEqualTo("/checkout/complete")));
        }

        @Test
        void checkout_benefitMismatch_doesNotSendCheckoutPost() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(cartBody(1, cartItemJson("5232", "2026-04-18", "09:00", "09:40", "Wrong Benefit", 0), "MTQ0MTkzMjM1"))));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, selectedCourt(), new RunLog()));

            assertTrue(exception.getMessage().contains("benefit"));
            WireMock.verify(0, postRequestedFor(urlEqualTo("/checkout/complete")));
        }

        @Test
        void checkout_priceMismatch_doesNotSendCheckoutPost() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(cartBody(1, cartItemJson("5232", "2026-04-18", "09:00", "09:40", "Daily Racquets", 600), "MTQ0MTkzMjM1"))));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            BetterApiException exception = assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, selectedCourt(), new RunLog()));

            assertTrue(exception.getMessage().contains("price"));
            WireMock.verify(0, postRequestedFor(urlEqualTo("/checkout/complete")));
        }

        @Test
        void checkout_emptyCart_doesNotSendCheckoutPost() throws Exception {
            stubSuccessfulLogin();
            stubCheckoutComplete();
            WireMock.stubFor(get(urlEqualTo("/activities/cart"))
                .willReturn(aResponse()
                    .withStatus(200)
                    .withHeader("Content-Type", "application/json")
                    .withBody(cartBody(0, "", null))));

            BetterApiClient client = createClient();
            client.login("user@example.com", "password");

            assertThrows(BetterApiException.class,
                () -> client.checkout("Daily Racquets", 0, selectedCourt(), new RunLog()));
            WireMock.verify(0, postRequestedFor(urlEqualTo("/checkout/complete")));
        }
    }

    @Nested
    class AuthenticationTests {

        @Test
        void isAuthenticated_beforeLogin_returnsFalse() {
            BetterApiClient client = createClient();
            assertFalse(client.isAuthenticated());
        }

        @Test
        void isAuthenticated_afterLogin_returnsTrue() throws Exception {
            stubSuccessfulLogin();

            BetterApiClient client = createClient();
            client.login("test@example.com", "password");

            assertTrue(client.isAuthenticated());
            assertEquals("test-auth-token-abc123", client.getAuthToken());
        }

        @Test
        void getAuthToken_returnsNullWhenNotLoggedIn() {
            BetterApiClient client = createClient();
            assertNull(client.getAuthToken());
        }
    }
}
