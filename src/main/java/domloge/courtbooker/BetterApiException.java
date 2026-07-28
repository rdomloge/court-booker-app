package domloge.courtbooker;

/**
 * Typed failure for a Better API operation.
 *
 * <p>Carries the operation name, the HTTP status of the response that caused the failure,
 * and the raw response body for later diagnosis. The body is deliberately kept out of the
 * exception message so that messages are safe to surface in logs, run output, and webhooks.
 * Authorization headers, credentials, and tokens are never stored here.</p>
 */
public class BetterApiException extends Exception {

    private final String operation;
    private final int statusCode;
    private final String responseBody;

    public BetterApiException(String operation, int statusCode, String responseBody) {
        this(operation, statusCode, responseBody, null);
    }

    public BetterApiException(String operation, int statusCode, String responseBody, String safeDetail) {
        super(safeDetail == null
                ? String.format("%s failed with HTTP status %d", operation, statusCode)
                : String.format("%s failed with HTTP status %d: %s", operation, statusCode, safeDetail));
        this.operation = operation;
        this.statusCode = statusCode;
        this.responseBody = responseBody;
    }

    public String getOperation() {
        return operation;
    }

    public int getStatusCode() {
        return statusCode;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public boolean hasStatus(int... statuses) {
        for (int status : statuses) {
            if (status == statusCode) {
                return true;
            }
        }
        return false;
    }
}
