package domloge.courtbooker;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.CommandLineRunner;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

import java.util.List;

@SpringBootApplication
public class CourtBookerApplication implements CommandLineRunner {

    @Autowired
    private BetterApiClient betterApiClient;

    @Autowired
    private BookingStrategy bookingStrategy;

    @Value("${USER_NAME}")
    private String username;

    @Value("${PASSWORD}")
    private String password;

    @Value("${booking.confirm:false}")
    private boolean confirmBooking;

    public static void main(String[] args) {
        SpringApplication.run(CourtBookerApplication.class, args);
    }

    @Override
    public void run(String... args) {
        try {
            if (confirmBooking) {
                System.out.println("=== Logging in ===");
                BetterApiClient.LoginResponse loginResponse = betterApiClient.login(username, password);
                if (!"success".equals(loginResponse.status())) {
                    System.err.println("Login failed!");
                    System.exit(1);
                }
                System.out.println("Logged in as: " + loginResponse.user().first_name() + " " + loginResponse.user().last_name());
            }

            List<BookingResult> results = bookingStrategy.execute(betterApiClient, confirmBooking);

            System.out.println("\n=== Results ===");
            if (results.isEmpty()) {
                System.out.println("No bookings made.");
            } else {
                for (BookingResult result : results) {
                    System.out.printf("  %s - %s | Cart: %s%n",
                        result.time(),
                        result.courtName(),
                        result.cartResponse() != null ? result.cartResponse() : "dry-run");
                }
            }

            System.exit(0);
        } catch (Exception e) {
            System.err.println("Error: " + e.getMessage());
            e.printStackTrace();
            System.exit(1);
        }
    }
}
