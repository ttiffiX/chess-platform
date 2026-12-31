package chess.security.ratelimit;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RateLimitServiceTest {

    // Nạp lại rất chậm (1 token mỗi giờ) để xô không kịp hồi trong lúc test chạy.
    private final RateLimitService service = new RateLimitService(
            new RateLimitProperties(new RateLimitProperties.Policy(3, 1, Duration.ofHours(1)))
    );

    @Test
    void rejectsOnceBucketIsEmpty() {
        assertTrue(service.tryConsumeStompSend("user-a"));
        assertTrue(service.tryConsumeStompSend("user-a"));
        assertTrue(service.tryConsumeStompSend("user-a"));

        assertFalse(service.tryConsumeStompSend("user-a"));
    }

    @Test
    void logsRejectionOnlyOncePerMinute() {
        assertTrue(service.shouldLogRejection("user-a"));
        assertFalse(service.shouldLogRejection("user-a"));
    }

    @Test
    void eachUserHasOwnBucket() {
        for (int i = 0; i < 3; i++) {
            service.tryConsumeStompSend("user-a");
        }

        assertFalse(service.tryConsumeStompSend("user-a"));
        assertTrue(service.tryConsumeStompSend("user-b"));
    }
}
