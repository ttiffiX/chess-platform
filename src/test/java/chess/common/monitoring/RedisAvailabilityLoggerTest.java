
package chess.common.monitoring;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.RedisConnectionFailureException;

import static org.junit.jupiter.api.Assertions.*;

@ExtendWith(OutputCaptureExtension.class)
class RedisAvailabilityLoggerTest {

    @Test
    void onUnavailable_ShouldLogWarningOnlyOnceUntilRecovered(
            CapturedOutput output
    ) {
        RedisAvailabilityLogger logger = new RedisAvailabilityLogger();

        logger.onUnavailable(
                "worker",
                new RedisConnectionFailureException("Redis unavailable")
        );

        logger.onUnavailable(
                "scheduler",
                new QueryTimeoutException("Redis timeout")
        );

        logger.onUnavailable(
                "auth",
                new RedisConnectionFailureException("Redis unavailable")
        );

        String logs = output.getAll();

        assertEquals(
                1,
                countLines(logs, "Redis became unavailable")
        );

        // Chỉ nguồn phát hiện lỗi đầu tiên được ghi log.
        assertTrue(logs.contains("source=worker"));
        assertFalse(logs.contains("source=scheduler"));
        assertFalse(logs.contains("source=auth"));
    }

    @Test
    void onAvailable_ShouldLogRecoveryOnlyOnceAndAllowNextOutage(
            CapturedOutput output
    ) {
        RedisAvailabilityLogger logger = new RedisAvailabilityLogger();

        // Ban đầu đã được xem là available.
        logger.onAvailable("startup");

        logger.onUnavailable(
                "worker",
                new RedisConnectionFailureException("Redis unavailable")
        );

        // Lần đầu Redis phục hồi.
        logger.onAvailable("scheduler");

        // Không ghi recovery lần thứ hai.
        logger.onAvailable("auth");

        // Redis lại sập.
        logger.onUnavailable(
                "worker",
                new QueryTimeoutException("Redis timeout")
        );

        String logs = output.getAll();

        assertEquals(
                2,
                countLines(logs, "Redis became unavailable")
        );

        assertEquals(
                1,
                countLines(logs, "Redis connection recovered")
        );

        assertTrue(logs.contains("source=scheduler"));
    }

    private long countLines(String logs, String message) {
        return logs.lines()
                .filter(line -> line.contains(message))
                .count();
    }
}