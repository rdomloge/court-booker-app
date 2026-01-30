package domloge.courtbooker;

public record BookingResult(
    String time,
    String courtName,
    BetterApiClient.CartResponse cartResponse
) {}
