package domloge.courtbooker;

/**
 * Thrown when a booking run's overall opening timeout expired after repeated availability
 * polling and alternative-court exhaustion without adding an item to the cart.
 *
 * <p>Exhausting one fetched candidate set while time remains is not terminal; the flow
 * refreshes availability and keeps trying until the shared deadline. Only deadline expiry
 * produces this exception.</p>
 */
public class BookingUnavailableException extends Exception {

    public BookingUnavailableException(String message) {
        super(message);
    }
}
