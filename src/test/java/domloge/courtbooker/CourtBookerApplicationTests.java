package domloge.courtbooker;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest
@TestPropertySource(properties = {
    "USER_NAME=testuser",
    "PASSWORD=testpass"
})
class CourtBookerApplicationTests {

    @Test
    void contextLoads() {
    }
}
