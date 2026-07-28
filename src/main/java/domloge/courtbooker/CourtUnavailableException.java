package domloge.courtbooker;

/**
 * Thrown only by {@link BetterApiClient#addToCart} when an HTTP 2xx cart-add response
 * carries Better's exact application-level "no longer available" shape: null {@code data},
 * a non-blank {@code message}, and an embedded status of 404, 409, or 410.
 *
 * <p>This is the only exception that may begin fallback reconciliation. It is never
 * created from a generic HTTP error, transport failure, timeout, malformed body,
 * authentication response, or server error — those are ambiguous and must abort the run.</p>
 */
public class CourtUnavailableException extends Exception {

    private final int embeddedStatus;

    public CourtUnavailableException(int embeddedStatus, String safeMessage) {
        super(safeMessage);
        this.embeddedStatus = embeddedStatus;
    }

    public int getEmbeddedStatus() {
        return embeddedStatus;
    }
}
